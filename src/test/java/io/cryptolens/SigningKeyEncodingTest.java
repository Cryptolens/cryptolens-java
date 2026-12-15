package io.cryptolens;

import com.google.gson.JsonObject;
import com.sun.net.httpserver.HttpServer;
import io.cryptolens.methods.ConfiguredKey;
import io.cryptolens.methods.Key;
import io.cryptolens.methods.LicenseServerMlDsa;
import io.cryptolens.models.ActivateModel;
import io.cryptolens.models.GetKeyModel;
import io.cryptolens.models.LicenseKey;
import org.junit.Assume;
import org.junit.Test;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.Signature;
import java.security.interfaces.RSAPublicKey;
import java.util.Base64;
import java.util.Scanner;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;

public class SigningKeyEncodingTest {
    private static final int PRODUCT_ID = 7;
    private static final String LICENSE = "BOM-FIXTURE";
    private static final Base64.Encoder BASE64 = Base64.getEncoder();

    @Test
    public void verifiesBomPrefixedRsaKey() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        KeyPair pair = generator.generateKeyPair();
        RSAPublicKey publicKey = (RSAPublicKey) pair.getPublic();
        String key = "\uFEFF\n<RSAKeyValue><Modulus>" + BASE64.encodeToString(publicKey.getModulus().toByteArray())
                + "</Modulus><Exponent>" + BASE64.encodeToString(publicKey.getPublicExponent().toByteArray())
                + "</Exponent></RSAKeyValue>";
        String response = signedResponse(pair, "SHA256withRSA", "licenseKey", licenseClaims());
        assertLicense(LicenseKey.LoadFromString(key, response));
        checkRequests(key, response, false);
    }

    @Test
    public void verifiesMlDsaKey() throws Exception {
        KeyPair pair;
        try {
            pair = KeyPairGenerator.getInstance("ML-DSA-44").generateKeyPair();
        } catch (NoSuchAlgorithmException unavailable) {
            Assume.assumeNoException(unavailable);
            return;
        }
        byte[] der = pair.getPublic().getEncoded();
        String key = BASE64.encodeToString(der);
        JsonObject payload = new JsonObject();
        payload.addProperty("format", "MLDsaV1");
        payload.addProperty("algorithm", "ML-DSA-44");
        StringBuilder keyId = new StringBuilder();
        for (byte value : MessageDigest.getInstance("SHA-256").digest(der)) {
            keyId.append(String.format("%02x", value & 0xff));
        }
        payload.addProperty("keyId", keyId.toString());
        payload.add("license", licenseClaims());
        String response = signedResponse(pair, "ML-DSA-44", "signedPayload", payload);

        assertLicense(LicenseKey.LoadFromString(key, response));
        Path file = Files.createTempFile("cryptolens-mldsa-", ".skm");
        try {
            Files.write(file, response.getBytes(StandardCharsets.UTF_8));
            assertEquals(LICENSE, LicenseServerMlDsa.verifyActivationFile(file, key, PRODUCT_ID, LICENSE)
                    .get("Key").getAsString());
        } finally {
            Files.deleteIfExists(file);
        }
        checkRequests(key, response, true);
    }

    @Test
    public void rejectsInvalidKeysBeforeActivation() throws Exception {
        AtomicInteger requests = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            requests.incrementAndGet();
            exchange.sendResponseHeaders(400, -1);
            exchange.close();
        });
        server.start();
        try {
            String url = "http://127.0.0.1:" + server.getAddress().getPort();
            ActivateModel activate = new ActivateModel(PRODUCT_ID, LICENSE, "device");
            activate.LicenseServerUrl = url;
            String invalidRsa = "<RSAKeyValue/>";
            String invalidMlDsa = "invalid-key";
            assertNull(Key.Activate("fixture", invalidRsa, activate));
            assertNull(Key.Activate("fixture", invalidMlDsa, activate));

            ConfiguredKey rsa = new ConfiguredKey(invalidRsa, ConfiguredKey.Algorithm.RSA, url);
            assertThrows(java.security.GeneralSecurityException.class,
                    () -> rsa.activate("fixture", PRODUCT_ID, LICENSE, "device"));
            ConfiguredKey mlDsa = new ConfiguredKey(invalidMlDsa, ConfiguredKey.Algorithm.ML_DSA_44, url);
            assertThrows(IllegalArgumentException.class,
                    () -> mlDsa.activate("fixture", PRODUCT_ID, LICENSE, "device"));
            assertThrows(IllegalArgumentException.class,
                    () -> LicenseServerMlDsa.activateHosted("fixture", invalidMlDsa, PRODUCT_ID, LICENSE, "device"));
            assertEquals(0, requests.get());
        } finally {
            server.stop(0);
        }
    }

    private static void checkRequests(String publicKey, String response, boolean mlDsa) throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        for (String action : new String[] {"activate", "getkey", "Activate", "GetKey"}) {
            server.createContext("/api/key/" + action, exchange -> {
                String body;
                try (Scanner scanner = new Scanner(exchange.getRequestBody(), "UTF-8")) {
                    scanner.useDelimiter("\\A");
                    body = scanner.hasNext() ? scanner.next() : "";
                }
                boolean formatMatches = mlDsa ? body.contains("LicenseFormat=MLDsaV1")
                        : !body.contains("LicenseFormat=");
                byte[] reply = (formatMatches ? response : "{\"result\":1}").getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, reply.length);
                try (OutputStream output = exchange.getResponseBody()) {
                    output.write(reply);
                }
            });
        }
        server.start();
        try {
            String url = "http://127.0.0.1:" + server.getAddress().getPort();
            ActivateModel activate = new ActivateModel(PRODUCT_ID, LICENSE, "device");
            activate.LicenseServerUrl = url;
            GetKeyModel getKey = new GetKeyModel(PRODUCT_ID, LICENSE);
            getKey.LicenseServerUrl = url;
            assertLicense(Key.Activate("fixture", publicKey, activate));
            assertLicense(Key.GetKey("fixture", publicKey, getKey));

            ConfiguredKey configured = new ConfiguredKey(publicKey,
                    mlDsa ? ConfiguredKey.Algorithm.ML_DSA_44 : ConfiguredKey.Algorithm.RSA, url);
            assertEquals(LICENSE, configured.activate("fixture", PRODUCT_ID, LICENSE, "device").get("Key").getAsString());
            assertEquals(LICENSE, configured.getKey("fixture", PRODUCT_ID, LICENSE).get("Key").getAsString());
        } finally {
            server.stop(0);
        }
    }

    private static JsonObject licenseClaims() {
        JsonObject claims = new JsonObject();
        claims.addProperty("ProductId", PRODUCT_ID);
        claims.addProperty("Key", LICENSE);
        claims.addProperty("Block", false);
        claims.addProperty("Expires", 2000000000);
        claims.addProperty("MaxNoOfMachines", 2);
        return claims;
    }

    private static String signedResponse(KeyPair pair, String algorithm, String field, JsonObject claims)
            throws Exception {
        byte[] payload = claims.toString().getBytes(StandardCharsets.UTF_8);
        Signature signer = Signature.getInstance(algorithm);
        signer.initSign(pair.getPrivate());
        signer.update(payload);
        JsonObject response = new JsonObject();
        response.addProperty("result", 0);
        response.addProperty(field, BASE64.encodeToString(payload));
        response.addProperty("signature", BASE64.encodeToString(signer.sign()));
        return response.toString();
    }

    private static void assertLicense(LicenseKey license) {
        assertNotNull(license);
        assertEquals(PRODUCT_ID, license.ProductId);
        assertEquals(LICENSE, license.Key);
    }
}
