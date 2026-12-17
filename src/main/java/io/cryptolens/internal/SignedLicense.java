package io.cryptolens.internal;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.TypeAdapter;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;

import java.io.IOException;
import java.io.StringReader;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.PublicKey;
import java.security.Signature;
import java.security.SignatureException;
import java.util.Base64;

/** Returns claims parsed from the exact bytes that passed signature verification. */
public final class SignedLicense {
    private static final TypeAdapter<JsonElement> ELEMENT = new Gson().getAdapter(JsonElement.class);

    private SignedLicense() {}

    public static JsonObject verifyRsa(String response, PublicKey key, boolean requireResult)
            throws GeneralSecurityException {
        return verify(response, key, "SHA256withRSA", "licenseKey", requireResult);
    }

    public static JsonObject verifyMlDsa(String response, PublicKey key) throws GeneralSecurityException {
        return verify(response, key, "ML-DSA-44", "signedPayload", true);
    }

    private static JsonObject verify(String response, PublicKey key, String algorithm, String payloadField,
            boolean requireResult) throws GeneralSecurityException {
        try {
            JsonObject fields = readObject(response);
            JsonElement result = field(fields, "result");
            // Older saved RSA files may consist of just the payload and signature.
            if ((requireResult || result != null) && requireInt(result) != 0) {
                throw new SignatureException("The license request failed.");
            }
            byte[] payload = Base64.getDecoder().decode(requireString(field(fields, payloadField)));
            byte[] signature = Base64.getDecoder().decode(requireString(field(fields, "signature")));
            Signature verifier = Signature.getInstance(algorithm);
            verifier.initVerify(key);
            verifier.update(payload);
            if (!verifier.verify(signature)) {
                throw new SignatureException("Invalid license signature.");
            }
            String json = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(payload)).toString();
            return readObject(json);
        } catch (IOException | JsonParseException | IllegalArgumentException | IllegalStateException malformed) {
            throw new SignatureException("Malformed license response.", malformed);
        }
    }

    // Reject duplicate fields before a JSON object can silently replace the first value.
    private static JsonObject readObject(String json) throws IOException, SignatureException {
        if (json == null) {
            throw new SignatureException("Missing license response.");
        }
        try (JsonReader reader = new JsonReader(new StringReader(json))) {
            if (reader.peek() != JsonToken.BEGIN_OBJECT) {
                throw new SignatureException("Expected a license object.");
            }
            JsonObject fields = new JsonObject();
            reader.beginObject();
            while (reader.hasNext()) {
                String name = reader.nextName();
                if (fields.has(name)) {
                    throw new SignatureException("Duplicate license field.");
                }
                fields.add(name, ELEMENT.read(reader));
            }
            reader.endObject();
            if (reader.peek() != JsonToken.END_DOCUMENT) {
                throw new SignatureException("Unexpected data after license object.");
            }
            return fields;
        }
    }

    private static JsonElement field(JsonObject fields, String name) throws SignatureException {
        String alternate = Character.toUpperCase(name.charAt(0)) + name.substring(1);
        if (fields.has(name) && fields.has(alternate)) {
            throw new SignatureException("Ambiguous license response field: " + name);
        }
        return fields.has(name) ? fields.get(name) : fields.get(alternate);
    }

    public static String requireString(JsonElement value) throws SignatureException {
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) {
            throw new SignatureException("Missing or invalid license string.");
        }
        return value.getAsString();
    }

    public static int requireInt(JsonElement value) throws SignatureException {
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber()) {
            throw new SignatureException("Missing or invalid license number.");
        }
        try {
            return value.getAsBigDecimal().intValueExact();
        } catch (ArithmeticException | NumberFormatException invalid) {
            throw new SignatureException("Invalid license integer.", invalid);
        }
    }

    public static void checkIdentity(JsonObject claims, int productId, String licenseKey) throws SignatureException {
        if (requireInt(claims.get("ProductId")) != productId || !requireString(claims.get("Key")).equalsIgnoreCase(licenseKey)) {
            throw new SignatureException("The signed license claims do not match the request.");
        }
    }
}
