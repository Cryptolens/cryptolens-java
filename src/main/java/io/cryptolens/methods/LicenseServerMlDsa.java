package io.cryptolens.methods;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import io.cryptolens.internal.SignedLicense;
import io.cryptolens.legacy.HttpsURLConnectionRequestHandler;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.PublicKey;
import java.security.SignatureException;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;

/** Requests hosted ML-DSA licenses and verifies licenses with an ML-DSA-capable JCA provider. */
public final class LicenseServerMlDsa {
    public static final String LICENSE_FORMAT = "MLDsaV1";
    private static final String ALGORITHM = "ML-DSA-44";

    private LicenseServerMlDsa() {}

    /** Activates a hosted license and returns its verified claims. */
    public static JsonObject activateHosted(String token, String trustedPublisherKeyPem, int productId,
            String licenseKey, String machineCode) throws Exception {
        Map<String, String> parameters = new HashMap<>();
        parameters.put("MachineCode", machineCode);
        return requestHosted("Activate", token, trustedPublisherKeyPem, productId, licenseKey, parameters);
    }

    /** Retrieves and verifies a hosted license without activating a device. */
    public static JsonObject getHostedKey(String token, String trustedPublisherKeyPem, int productId,
            String licenseKey) throws Exception {
        return requestHosted("GetKey", token, trustedPublisherKeyPem, productId, licenseKey, new HashMap<>());
    }

    private static JsonObject requestHosted(String action, String token, String trustedPublisherKeyPem,
            int productId, String licenseKey, Map<String, String> parameters) throws Exception {
        readPublicKey(trustedPublisherKeyPem);
        parameters.put("token", token);
        parameters.put("ProductId", Integer.toString(productId));
        parameters.put("Key", licenseKey);
        parameters.put("LicenseFormat", LICENSE_FORMAT);

        String response = new HttpsURLConnectionRequestHandler().makePostRequest(
                "https://api.cryptolens.io/api/key/" + action, parameters);
        return verify(response, trustedPublisherKeyPem, productId, licenseKey);
    }

    /**
     * Verifies the response against a trusted ML-DSA-44 public key in one-line Base64 or PEM format.
     * Callers must also apply their machine, expiry and lease rules to the returned claims.
     */
    public static JsonObject verify(String responseJson, String trustedPublicKeyPem, int productId, String licenseKey)
            throws GeneralSecurityException, java.nio.charset.CharacterCodingException {
        JsonObject claims = verifySavedLicense(responseJson, trustedPublicKeyPem);
        SignedLicense.checkIdentity(claims, productId, licenseKey);
        return claims;
    }

    /** Verifies the pinned signature and returns the claims from a saved license response. */
    public static JsonObject verifySavedLicense(String responseJson, String trustedPublicKey)
            throws GeneralSecurityException, java.nio.charset.CharacterCodingException {
        PublicKey key = readPublicKey(trustedPublicKey);
        JsonObject signed = SignedLicense.verifyMlDsa(responseJson, key);
        String keyId = hex(MessageDigest.getInstance("SHA-256").digest(key.getEncoded()));
        if (!LICENSE_FORMAT.equals(SignedLicense.requireString(signed.get("format")))
                || !ALGORITHM.equals(SignedLicense.requireString(signed.get("algorithm")))
                || !keyId.equals(SignedLicense.requireString(signed.get("keyId")))) {
            throw new SignatureException("The signed ML-DSA format or key identifier is invalid.");
        }

        JsonElement license = signed.get("license");
        if (license == null || !license.isJsonObject()) {
            throw new SignatureException("Missing or invalid signed license.");
        }
        JsonObject claims = license.getAsJsonObject();
        SignedLicense.requireInt(claims.get("ProductId"));
        SignedLicense.requireString(claims.get("Key"));
        return claims;
    }

    static PublicKey readPublicKey(String trustedPublicKeyPem) throws GeneralSecurityException {
        if (trustedPublicKeyPem == null) {
            throw new SignatureException("An ML-DSA-44 public key is required.");
        }
        String pem = trustedPublicKeyPem.trim();
        String start = "-----BEGIN PUBLIC KEY-----";
        String end = "-----END PUBLIC KEY-----";
        if (pem.startsWith(start)) {
            if (!pem.endsWith(end)) {
                throw new SignatureException("Invalid public key PEM.");
            }
            pem = pem.substring(start.length(), pem.length() - end.length()).replaceAll("\\s", "");
        }
        byte[] spki = Base64.getDecoder().decode(pem);
        return KeyFactory.getInstance(ALGORITHM).generatePublic(new X509EncodedKeySpec(spki));
    }

    /**
     * Reads a hosted .skm file and verifies it with the trusted publisher key.
     * Apply expiry, machine and other license rules to the returned claims.
     */
    public static JsonObject verifyActivationFile(Path path, String trustedPublisherKeyPem, int productId,
            String licenseKey) throws IOException, GeneralSecurityException {
        final int maxSize = 8 * 1024 * 1024;
        try (InputStream input = Files.newInputStream(path);
                ByteArrayOutputStream buffer = new ByteArrayOutputStream()) {
            byte[] chunk = new byte[8192];
            int length;
            while ((length = input.read(chunk)) != -1) {
                if (buffer.size() + length > maxSize) {
                    throw new IOException("The activation file exceeds 8 MiB.");
                }
                buffer.write(chunk, 0, length);
            }

            String json = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(buffer.toByteArray())).toString();
            return verify(json, trustedPublisherKeyPem, productId, licenseKey);
        }
    }

    private static String hex(byte[] bytes) {
        StringBuilder text = new StringBuilder(bytes.length * 2);
        for (byte value : bytes) {
            text.append(Character.forDigit((value & 0xFF) >>> 4, 16));
            text.append(Character.forDigit(value & 0x0F, 16));
        }
        return text.toString();
    }
}
