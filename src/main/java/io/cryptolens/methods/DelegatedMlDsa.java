package io.cryptolens.methods;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Provider;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.SignatureException;
import java.security.spec.AlgorithmParameterSpec;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;

/** ML-DSA-44 delegated browser approval and signed license collections. */
public final class DelegatedMlDsa {
    private static final String ALGORITHM = "ML-DSA-44";
    private static final byte[] CONTEXT = "DevolensDelegatedAccessTokenV1".getBytes(StandardCharsets.UTF_8);
    private static final int MAX_RESPONSE = 8 * 1024 * 1024;

    private DelegatedMlDsa() {}

    @FunctionalInterface
    public interface Signer {
        byte[] sign(byte[] message, byte[] context) throws Exception;
    }

    /** Creates an ephemeral signing key using a context-capable Bouncy Castle provider. */
    public static Approval begin(String parentToken, String machineCode, String appName, int expires,
            Provider provider) throws Exception {
        KeyPair keys = KeyPairGenerator.getInstance(ALGORITHM, provider).generateKeyPair();
        byte[] spki = keys.getPublic().getEncoded();
        if (spki.length != 1334) {
            throw new SignatureException("Unexpected ML-DSA-44 public key encoding.");
        }
        Class<?> contextSpec = Class.forName("org.bouncycastle.jcajce.spec.ContextParameterSpec",
                true, provider.getClass().getClassLoader());
        return begin(parentToken, machineCode, appName, expires, Arrays.copyOfRange(spki, 22, spki.length),
                (message, context) -> {
                    Signature signature = Signature.getInstance(ALGORITHM, provider);
                    signature.initSign(keys.getPrivate(), new SecureRandom());
                    signature.setParameter((AlgorithmParameterSpec) contextSpec.getConstructor(byte[].class)
                            .newInstance((Object) context));
                    signature.update(message);
                    return signature.sign();
                });
    }

    /** Creates browser approval using a caller-supplied ML-DSA-44 signer. */
    public static Approval begin(String parentToken, String machineCode, String appName, int expires,
            byte[] rawPublicKey, Signer signer) throws IOException {
        int tokenId = JsonParser.parseString(new String(Base64.getDecoder().decode(parentToken), StandardCharsets.UTF_8))
                .getAsJsonArray().get(0).getAsInt();
        if (tokenId <= 0 || machineCode == null || machineCode.isEmpty() || appName == null || appName.isEmpty()
                || expires <= 0 || rawPublicKey == null || rawPublicKey.length != 1312 || signer == null) {
            throw new IllegalArgumentException("Invalid delegated authorization settings.");
        }

        byte[] nonce = new byte[30];
        new SecureRandom().nextBytes(nonce);
        String authorization = Base64.getEncoder().encodeToString(nonce);
        Map<String, String> fields = new HashMap<>();
        fields.put("Algorithm", "1");
        fields.put("TokenId", Integer.toString(tokenId));
        fields.put("MachineCode", machineCode);
        fields.put("VendorAppName", appName);
        fields.put("Expires", Integer.toString(expires));
        fields.put("PublicKey", Base64.getEncoder().encodeToString(rawPublicKey));
        fields.put("AuthorizationToken", authorization);
        fields.put("Scope", "{\"GetLicenseKeys\":true}");
        return new Approval("https://app.cryptolens.io/User/AuthorizeApp?" + form(fields), parentToken, authorization, signer);
    }

    public static final class Approval {
        public final String approvalUrl;
        private final String parentToken;
        private final String authorization;
        private final Signer signer;
        private boolean consumed;

        private Approval(String approvalUrl, String parentToken, String authorization, Signer signer) {
            this.approvalUrl = approvalUrl;
            this.parentToken = parentToken;
            this.authorization = authorization;
            this.signer = signer;
        }

        /** Redeems an approved request. Returns null while approval is pending. */
        public synchronized String complete() throws Exception {
            if (consumed) throw new IllegalStateException("The authorization approval was already used.");
            Map<String, String> fields = new HashMap<>();
            fields.put("AuthorizationToken", authorization);
            JsonObject challenge = request("auth/GetChallenge", parentToken, fields);
            int result = challenge.get("result").getAsInt();
            if (result == 1 && challenge.has("message")
                    && "The authorization request could not be found.".equals(challenge.get("message").getAsString())) {
                return null;
            }
            if (result != 0 || challenge.get("algorithm").getAsInt() != 1) {
                throw new SignatureException("Invalid ML-DSA approval challenge.");
            }
            byte[] raw = Base64.getDecoder().decode(challenge.get("challenge").getAsString());
            if (raw.length != 30) throw new SignatureException("Invalid ML-DSA approval challenge.");

            long date = Instant.now().getEpochSecond();
            byte[] proof = ByteBuffer.allocate(38).order(ByteOrder.LITTLE_ENDIAN).put(raw).putLong(date).array();
            byte[] signature = signer.sign(proof, CONTEXT.clone());
            if (signature == null || signature.length != 2420) throw new SignatureException("Invalid ML-DSA approval signature.");
            fields.put("Date", Long.toString(date));
            fields.put("SignedChallenge", Base64.getEncoder().encodeToString(signature));
            JsonObject issued = request("auth/GetToken", parentToken, fields);
            if (issued.get("result").getAsInt() != 0 || !issued.has("token") || issued.get("token").getAsString().isEmpty()) {
                throw new IOException("Delegated authorization failed.");
            }
            consumed = true;
            return issued.get("token").getAsString();
        }
    }

    public static JsonArray getLicenses(String token, String publisherPem, String machineCode) throws Exception {
        Map<String, String> fields = new HashMap<>();
        fields.put("MachineCode", machineCode);
        fields.put("LicenseFormat", LicenseServerMlDsa.LICENSE_FORMAT);
        return verifyLicenses(request("user/GetLicenseKeys", token, fields).toString(), publisherPem, machineCode);
    }

    public static JsonArray verifyLicenses(String response, String publisherPem, String machineCode) throws Exception {
        JsonObject claims = LicenseServerMlDsa.verifyEnvelope(response, publisherPem, "MLDsaLicenseKeysV1");
        long date = claims.get("signDate").getAsBigDecimal().longValueExact();
        long now = Instant.now().getEpochSecond();
        JsonArray devices = claims.getAsJsonArray("activatedMachineCodes");
        JsonArray licenses = claims.getAsJsonArray("licenses");
        if (date < now - 300 || date > now + 30 || devices == null || licenses == null) {
            throw new SignatureException("Invalid or unauthorized signed license collection.");
        }

        boolean matches = devices.size() == 0;
        for (JsonElement device : devices) {
            if (!device.isJsonPrimitive() || !device.getAsJsonPrimitive().isString()) {
                throw new SignatureException("Invalid signed device identity.");
            }
            matches |= device.getAsString().equals(machineCode);
        }
        if (!matches) throw new SignatureException("This machine has not been authorized.");

        for (JsonElement license : licenses) {
            JsonObject identity = license.getAsJsonObject();
            if (!identity.getAsJsonPrimitive("ProductId").isNumber()
                    || identity.get("ProductId").getAsBigDecimal().intValueExact() <= 0
                    || !identity.getAsJsonPrimitive("Key").isString()
                    || identity.get("Key").getAsString().trim().isEmpty()) {
                throw new SignatureException("Invalid license identity in the signed collection.");
            }
        }
        return licenses;
    }

    private static JsonObject request(String endpoint, String token, Map<String, String> fields) throws IOException {
        fields.put("token", token);
        HttpURLConnection connection = (HttpURLConnection) new URL("https://api.cryptolens.io/api/" + endpoint).openConnection();
        connection.setInstanceFollowRedirects(false);
        connection.setConnectTimeout(15000);
        connection.setReadTimeout(15000);
        connection.setRequestMethod("POST");
        connection.setDoOutput(true);
        connection.setRequestProperty("Content-Type","application/x-www-form-urlencoded");
        try {
            try (OutputStream out = connection.getOutputStream()) {
                out.write(form(fields).getBytes(StandardCharsets.US_ASCII));
            }
            if (connection.getResponseCode() != 200) throw new IOException("The delegated request failed.");
            try (InputStream input = connection.getInputStream(); ByteArrayOutputStream output = new ByteArrayOutputStream()) {
                byte[] buffer = new byte[4096];
                for (int count; (count = input.read(buffer)) != -1;) {
                    if (output.size() + count > MAX_RESPONSE) throw new IOException("The delegated response exceeds 8 MiB.");
                    output.write(buffer,0,count);
                }
                return JsonParser.parseString(output.toString("UTF-8")).getAsJsonObject();
            }
        } finally {
            connection.disconnect();
        }
    }

    private static String form(Map<String, String> values) throws IOException {
        StringBuilder text = new StringBuilder();
        for (Map.Entry<String, String> value : values.entrySet()) {
            if (text.length() > 0) text.append('&');
            text.append(URLEncoder.encode(value.getKey(), "UTF-8")).append('=')
                    .append(URLEncoder.encode(value.getValue(), "UTF-8"));
        }
        return text.toString();
    }
}
