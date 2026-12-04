package io.cryptolens.methods;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.PublicKey;
import java.security.Signature;
import java.security.SignatureException;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;

/** Verifies on-premises License Server responses with an ML-DSA-capable JCA provider. */
public final class LicenseServerMlDsa {
    public static final String LICENSE_FORMAT = "MLDsaV1";
    private static final String ALGORITHM = "ML-DSA-44";

    private LicenseServerMlDsa() {}

    /**
     * Verifies the response against a trusted SubjectPublicKeyInfo public key in PEM format.
     * Callers must also apply their machine, expiry and lease rules to the returned claims.
     */
    public static JsonObject verify(String responseJson, String trustedPublicKeyPem, int productId, String licenseKey)
            throws GeneralSecurityException, java.nio.charset.CharacterCodingException {
        JsonObject response = JsonParser.parseString(responseJson).getAsJsonObject();
        if (response.get("result").getAsInt() != 0 || !response.has("signedPayload") || !response.has("signature")) {
            throw new SignatureException("The response does not contain an ML-DSA license.");
        }

        Base64.Decoder base64 = Base64.getDecoder();
        byte[] payload = base64.decode(response.get("signedPayload").getAsString());
        byte[] signature = base64.decode(response.get("signature").getAsString());
        String pem = trustedPublicKeyPem.trim();
        String start = "-----BEGIN PUBLIC KEY-----";
        String end = "-----END PUBLIC KEY-----";
        if (!pem.startsWith(start) || !pem.endsWith(end)) {
            throw new SignatureException("A trusted ML-DSA-44 public key is required.");
        }
        byte[] spki = base64.decode(pem.substring(start.length(), pem.length() - end.length()).replaceAll("\\s", ""));
        PublicKey key = KeyFactory.getInstance(ALGORITHM).generatePublic(new X509EncodedKeySpec(spki));
        Signature verifier = Signature.getInstance(ALGORITHM);
        verifier.initVerify(key);
        verifier.update(payload);
        if (!verifier.verify(signature)) {
            throw new SignatureException("The ML-DSA signature is invalid.");
        }

        String json = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(payload)).toString();
        JsonObject signed = JsonParser.parseString(json).getAsJsonObject();
        JsonObject claims = signed.getAsJsonObject("license");
        String keyId = hex(MessageDigest.getInstance("SHA-256").digest(key.getEncoded()));
        if (!LICENSE_FORMAT.equals(signed.get("format").getAsString())
                || !ALGORITHM.equals(signed.get("algorithm").getAsString())
                || !keyId.equals(signed.get("keyId").getAsString())
                || !claims.get("ProductId").getAsJsonPrimitive().isNumber()
                || claims.get("ProductId").getAsBigDecimal().intValueExact() != productId
                || !claims.get("Key").getAsJsonPrimitive().isString()
                || !claims.get("Key").getAsString().equals(licenseKey)) {
            throw new SignatureException("The signed license claims do not match the request.");
        }
        return claims;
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
