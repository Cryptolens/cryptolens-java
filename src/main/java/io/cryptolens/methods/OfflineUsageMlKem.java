package io.cryptolens.methods;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.spec.X509EncodedKeySpec;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

public final class OfflineUsageMlKem {
    private static final String FORMAT = "MLKem768Aes256GcmV1";
    private static final SecureRandom RANDOM = new SecureRandom();

    private OfflineUsageMlKem() {}

    public static final class Entry {
        public final long dataObjectId;
        public final int increment;

        public Entry(long dataObjectId, int increment) {
            this.dataObjectId = dataObjectId;
            this.increment = increment;
        }
    }

    /** Builds a batch that can be retained and submitted again after a failed request. */
    public static JsonObject createUpload(String publicKeyPem, int productId, String licenseKey,
            UUID batchId, List<Entry> entries) throws GeneralSecurityException {
        if (productId <= 0 || licenseKey == null || licenseKey.trim().isEmpty()
                || batchId == null || batchId.equals(new UUID(0, 0))
                || entries == null || entries.isEmpty() || entries.size() > 1000) {
            throw new IllegalArgumentException("Invalid offline usage batch.");
        }
        JsonArray values = new JsonArray();
        for (Entry entry : entries) {
            if (entry == null || entry.dataObjectId <= 0 || entry.increment == Integer.MIN_VALUE) {
                throw new IllegalArgumentException("Invalid offline usage entry.");
            }
            JsonObject value = new JsonObject();
            value.addProperty("dataObjectId", entry.dataObjectId);
            value.addProperty("increment", entry.increment);
            values.add(value);
        }
        JsonObject batch = new JsonObject();
        batch.addProperty("batchId", batchId.toString());
        batch.add("entries", values);

        String pem = publicKeyPem.trim();
        String begin = "-----BEGIN PUBLIC KEY-----";
        String end = "-----END PUBLIC KEY-----";
        if (!pem.startsWith(begin) || !pem.endsWith(end)) {
            throw new IllegalArgumentException("Expected an ML-KEM-768 public key in PEM format.");
        }
        byte[] der = Base64.getDecoder().decode(
                pem.substring(begin.length(), pem.length() - end.length()).replaceAll("\\s", ""));
        PublicKey publicKey = KeyFactory.getInstance("ML-KEM-768").generatePublic(new X509EncodedKeySpec(der));

        // Use the JDK 24 KEM provider without raising the baseline for existing SDK callers.
        byte[] secret;
        byte[] encapsulation;
        try {
            Class<?> kemClass = Class.forName("javax.crypto.KEM");
            Object kem = kemClass.getMethod("getInstance", String.class).invoke(null, "ML-KEM");
            Object encapsulator = kemClass.getMethod("newEncapsulator", PublicKey.class).invoke(kem, publicKey);
            Object result = Class.forName("javax.crypto.KEM$Encapsulator")
                    .getMethod("encapsulate").invoke(encapsulator);
            Class<?> resultClass = Class.forName("javax.crypto.KEM$Encapsulated");
            encapsulation = (byte[]) resultClass.getMethod("encapsulation").invoke(result);
            secret = ((SecretKey) resultClass.getMethod("key").invoke(result)).getEncoded();
        } catch (ReflectiveOperationException e) {
            throw new GeneralSecurityException("Offline usage requires a JDK with ML-KEM support.", e);
        }

        byte[] plaintext = batch.toString().getBytes(StandardCharsets.UTF_8);
        try {
            if (secret.length != 32 || encapsulation.length != 1088) {
                throw new GeneralSecurityException("Invalid ML-KEM-768 encapsulation.");
            }
            byte[] nonce = new byte[12];
            RANDOM.nextBytes(nonce);
            Cipher aes = Cipher.getInstance("AES/GCM/NoPadding");
            aes.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(secret, "AES"), new GCMParameterSpec(128, nonce));
            aes.updateAAD((FORMAT + "\n" + productId + "\n" + licenseKey).getBytes(StandardCharsets.UTF_8));
            byte[] ciphertext = aes.doFinal(plaintext);
            byte[] envelope = ByteBuffer.allocate(encapsulation.length + nonce.length + ciphertext.length)
                    .put(encapsulation).put(nonce).put(ciphertext).array();

            JsonObject upload = new JsonObject();
            upload.addProperty("ProductId", productId);
            upload.addProperty("Key", licenseKey);
            upload.addProperty("DataFormat", FORMAT);
            upload.addProperty("Data", Base64.getEncoder().encodeToString(envelope));
            return upload;
        } finally {
            Arrays.fill(secret, (byte) 0);
            Arrays.fill(plaintext, (byte) 0);
        }
    }

    public static JsonObject uploadValues(String token, JsonObject upload) throws IOException {
        String body = "token=" + encode(token) + "&ProductId=" + encode(upload.get("ProductId").getAsString())
                + "&Key=" + encode(upload.get("Key").getAsString()) + "&DataFormat=" + FORMAT
                + "&Data=" + encode(upload.get("Data").getAsString());
        HttpURLConnection connection = (HttpURLConnection) new URL(
                "https://api.cryptolens.io/api/data/UploadValuesToKey").openConnection();
        connection.setRequestMethod("POST");
        connection.setInstanceFollowRedirects(false);
        connection.setConnectTimeout(15000);
        connection.setReadTimeout(15000);
        connection.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
        connection.setDoOutput(true);
        try {
            try (java.io.OutputStream stream = connection.getOutputStream()) {
                stream.write(body.getBytes(StandardCharsets.UTF_8));
            }
            int status = connection.getResponseCode();
            if (status < 200 || status >= 300) {
                throw new IOException("Offline usage upload returned HTTP " + status + ".");
            }
            try (InputStreamReader reader = new InputStreamReader(connection.getInputStream(), StandardCharsets.UTF_8)) {
                return JsonParser.parseReader(reader).getAsJsonObject();
            }
        } finally {
            connection.disconnect();
        }
    }

    private static String encode(String value) throws IOException {
        return URLEncoder.encode(value, StandardCharsets.UTF_8.name());
    }
}
