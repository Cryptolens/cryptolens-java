package io.cryptolens.methods;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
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
import java.security.Signature;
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
        JsonObject signed = verifyEnvelope(responseJson, trustedPublicKeyPem, LICENSE_FORMAT);
        JsonObject claims = signed.getAsJsonObject("license");
        if (claims == null || !claims.get("ProductId").getAsJsonPrimitive().isNumber()
                || claims.get("ProductId").getAsBigDecimal().intValueExact() != productId
                || !claims.get("Key").getAsJsonPrimitive().isString()
                || !claims.get("Key").getAsString().equalsIgnoreCase(licenseKey)) {
            throw new SignatureException("The signed license claims do not match the request.");
        }
        return claims;
    }

    /** Verifies the pinned signature and returns the claims from a saved license response. */
    public static JsonObject verifySavedLicense(String responseJson, String trustedPublicKey)
            throws GeneralSecurityException, java.nio.charset.CharacterCodingException {
        JsonObject claims = verifyEnvelope(responseJson, trustedPublicKey, LICENSE_FORMAT).getAsJsonObject("license");
        if (claims == null || !claims.get("ProductId").getAsJsonPrimitive().isNumber()
                || !claims.get("Key").getAsJsonPrimitive().isString()) {
            throw new SignatureException("The signed license claims are invalid.");
        }
        claims.get("ProductId").getAsBigDecimal().intValueExact();
        return claims;
    }

    static JsonObject verifyEnvelope(String responseJson, String trustedPublicKeyPem, String expectedFormat)
            throws GeneralSecurityException, java.nio.charset.CharacterCodingException {
        JsonObject response = JsonParser.parseString(responseJson).getAsJsonObject();
        if (response.get("result").getAsInt() != 0 || !response.has("signedPayload") || !response.has("signature")) {
            throw new SignatureException("The response does not contain an ML-DSA license.");
        }

        Base64.Decoder base64 = Base64.getDecoder();
        byte[] payload = base64.decode(response.get("signedPayload").getAsString());
        byte[] signature = base64.decode(response.get("signature").getAsString());
        PublicKey key = readPublicKey(trustedPublicKeyPem);
        Signature verifier = Signature.getInstance(ALGORITHM);
        verifier.initVerify(key);
        verifier.update(payload);
        if (!verifier.verify(signature)) {
            throw new SignatureException("The ML-DSA signature is invalid.");
        }

        String json = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(payload)).toString();
        JsonObject signed = JsonParser.parseString(json).getAsJsonObject();
        String keyId = hex(MessageDigest.getInstance("SHA-256").digest(key.getEncoded()));
        if (!expectedFormat.equals(signed.get("format").getAsString())
                || !ALGORITHM.equals(signed.get("algorithm").getAsString())
                || !keyId.equals(signed.get("keyId").getAsString())) {
            throw new SignatureException("The signed ML-DSA format or key identifier is invalid.");
        }
        return signed;
    }

    static PublicKey readPublicKey(String trustedPublicKeyPem) throws GeneralSecurityException {
        Base64.Decoder base64 = Base64.getDecoder();
        String pem = trustedPublicKeyPem.trim();
        String start = "-----BEGIN PUBLIC KEY-----";
        String end = "-----END PUBLIC KEY-----";
        if (pem.startsWith(start)) {
            if (!pem.endsWith(end)) {
                throw new SignatureException("Invalid public key PEM.");
            }
            pem = pem.substring(start.length(), pem.length() - end.length()).replaceAll("\\s", "");
        }
        byte[] spki = base64.decode(pem);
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
