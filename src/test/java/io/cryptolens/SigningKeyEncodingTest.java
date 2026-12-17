package io.cryptolens;

import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpServer;
import io.cryptolens.methods.ConfiguredKey;
import io.cryptolens.methods.Key;
import io.cryptolens.methods.LicenseServerMlDsa;
import io.cryptolens.models.APIError;
import io.cryptolens.models.ActivateModel;
import io.cryptolens.models.ErrorType;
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
import java.security.SignatureException;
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
    private static final String MIXED_CASE_LICENSE = "bom-Fixture";
    private static final Base64.Encoder BASE64 = Base64.getEncoder();

    private static KeyPair rsaKeyPair() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        return generator.generateKeyPair();
    }

    private static String rsaXml(KeyPair pair) {
        RSAPublicKey publicKey = (RSAPublicKey) pair.getPublic();
        return "\uFEFF\n<RSAKeyValue><Modulus>" + BASE64.encodeToString(publicKey.getModulus().toByteArray())
                + "</Modulus><Exponent>" + BASE64.encodeToString(publicKey.getPublicExponent().toByteArray())
                + "</Exponent></RSAKeyValue>";
    }

    @Test
    public void verifiesBomPrefixedRsaKey() throws Exception {
        KeyPair pair = rsaKeyPair();
        String key = rsaXml(pair);
        String response = signedResponse(pair, "SHA256withRSA", "licenseKey", licenseClaims());
        assertLicense(LicenseKey.LoadFromString(key, response));
        checkRequests(key, response, false, 2);
    }

    @Test
    public void rejectsAmbiguousRsaEnvelopes() throws Exception {
        KeyPair pair = rsaKeyPair();
        String key = rsaXml(pair);
        String valid = signedResponse(pair, "SHA256withRSA", "licenseKey", licenseClaims());
        JsonObject envelope = JsonParser.parseString(valid).getAsJsonObject();
        JsonObject alternate = new JsonObject();
        alternate.add("LicenseKey", envelope.get("licenseKey"));
        alternate.add("Signature", envelope.get("signature"));
        assertLicense(LicenseKey.LoadFromString(key, alternate.toString()));
        alternate.addProperty("Result", 0);
        checkRequests(key, alternate.toString(), false, 2);

        for (String field : new String[] { "LicenseKey", "Signature", "Result" }) {
            JsonObject ambiguous = envelope.deepCopy();
            ambiguous.add(field, alternate.get(field));
            assertRejectedRsaEnvelope(key, ambiguous.toString());
        }
        assertRejectedRsaEnvelope(key, "{\"result\":0," + valid.substring(1));
    }

    private static void assertRejectedRsaEnvelope(String key, String response) throws Exception {
        assertNull(LicenseKey.LoadFromString(key, response));
        HttpServer server = serveResponse(response, false);
        try {
            String url = "http://127.0.0.1:" + server.getAddress().getPort();
            ConfiguredKey client = new ConfiguredKey(key, ConfiguredKey.Algorithm.RSA, url);
            assertThrows(SignatureException.class, () -> client.getKey("fixture", PRODUCT_ID, LICENSE));
        } finally {
            server.stop(0);
        }
    }

    @Test
    public void configuredRsaOnlyReturnsAuthenticatedClaims() throws Exception {
        KeyPair pair = rsaKeyPair();
        String key = rsaXml(pair);
        JsonObject claims = licenseClaims();
        claims.addProperty("AdditionalField", "preserved");
        String raw = signedResponse(pair, "SHA256withRSA", "licenseKey", claims);
        HttpServer server = serveResponse(raw, false);
        try {
            String url = "http://127.0.0.1:" + server.getAddress().getPort();
            ConfiguredKey client = new ConfiguredKey(key, ConfiguredKey.Algorithm.RSA, url);
            assertEquals(claims, client.getKey("fixture", PRODUCT_ID, LICENSE));
        } finally {
            server.stop(0);
        }

        JsonObject changed = JsonParser.parseString(raw).getAsJsonObject();
        claims.addProperty("AdditionalField", "changed");
        changed.addProperty("licenseKey", BASE64.encodeToString(claims.toString().getBytes(StandardCharsets.UTF_8)));
        assertRejectedRsaEnvelope(key, changed.toString());
    }

    @Test
    public void acceptsRsaWithHiddenKeyOnlyForTheRequestedProduct() throws Exception {
        KeyPair pair = rsaKeyPair();
        String key = rsaXml(pair);
        JsonObject claims = licenseClaims();
        claims.remove("Key");
        for (boolean explicitNull : new boolean[] { false, true }) {
            if (explicitNull) claims.add("Key", JsonNull.INSTANCE);
            String response = signedResponse(pair, "SHA256withRSA", "licenseKey", claims);
            HttpServer server = serveResponse(response, false);
            try {
                String url = "http://127.0.0.1:" + server.getAddress().getPort();
                ActivateModel activate = new ActivateModel(PRODUCT_ID, LICENSE, "device");
                activate.LicenseServerUrl = url;
                GetKeyModel getKey = new GetKeyModel(PRODUCT_ID, LICENSE);
                getKey.LicenseServerUrl = url;
                assertNotNull(Key.Activate("fixture", key, activate));
                assertNotNull(Key.GetKey("fixture", key, getKey));
                activate.ProductId++;
                getKey.ProductId++;
                assertNull(Key.Activate("fixture", key, activate));
                assertNull(Key.GetKey("fixture", key, getKey));
            } finally {
                server.stop(0);
            }
        }
    }

    @Test
    public void verifiesMlDsaKey() throws Exception {
        KeyPair pair = mlDsaKeyPair();
        String key = BASE64.encodeToString(pair.getPublic().getEncoded());
        String response = signedMlDsaResponse(pair, licenseClaims());

        assertLicense(LicenseKey.LoadFromString(key, response));
        String wrongKey = BASE64.encodeToString(mlDsaKeyPair().getPublic().getEncoded());
        assertNull(LicenseKey.LoadFromString(wrongKey, response));
        String pem = "-----BEGIN PUBLIC KEY-----\n" + key + "\n-----END PUBLIC KEY-----";
        assertLicense(LicenseKey.LoadFromString(pem, response));
        Path file = Files.createTempFile("cryptolens-mldsa-", ".skm");
        try {
            Files.write(file, response.getBytes(StandardCharsets.UTF_8));
            assertEquals(LICENSE, LicenseServerMlDsa.verifyActivationFile(file, key, PRODUCT_ID, MIXED_CASE_LICENSE)
                    .get("Key").getAsString());
        } finally {
            Files.deleteIfExists(file);
        }
        checkRequests(key, response, true, 2);
    }

    @Test
    public void malformedMlDsaFilesFailVerification() throws Exception {
        KeyPair pair = mlDsaKeyPair();
        String key = BASE64.encodeToString(pair.getPublic().getEncoded());
        JsonObject missingKey = licenseClaims();
        missingKey.remove("Key");
        JsonObject invalidId = licenseClaims();
        invalidId.addProperty("ProductId", 1.5);
        JsonObject invalidBase64 = JsonParser.parseString(signedMlDsaResponse(pair, licenseClaims())).getAsJsonObject();
        invalidBase64.addProperty("signedPayload", "invalid!");
        Path file = Files.createTempFile("cryptolens-invalid-", ".skm");
        try {
            for (String raw : new String[] { "", "{", "{}", "[]", "null", invalidBase64.toString(),
                    signedMlDsaResponse(pair, missingKey), signedMlDsaResponse(pair, invalidId),
                    signedResponse(pair, "ML-DSA-44", "signedPayload", new JsonObject()) }) {
                Files.write(file, raw.getBytes(StandardCharsets.UTF_8));
                assertThrows(SignatureException.class,
                        () -> LicenseServerMlDsa.verifyActivationFile(file, key, PRODUCT_ID, LICENSE));
                assertNull(LicenseKey.LoadFromString(key, raw));
            }
        } finally {
            Files.deleteIfExists(file);
        }
    }

    @Test
    public void distinguishesRestrictedAndUnlimitedMlDsaLicenses() throws Exception {
        KeyPair pair = mlDsaKeyPair();
        String key = BASE64.encodeToString(pair.getPublic().getEncoded());
        JsonObject claims = licenseClaims();
        claims.remove("MaxNoOfMachines");
        String response = signedMlDsaResponse(pair, claims);

        checkRequests(key, response, true, -1);
        LicenseKey restricted = LicenseKey.LoadFromString(key, response);
        assertLicense(restricted);
        assertEquals(-1, restricted.MaxNoOfMachines);
        assertEquals(response, restricted.SaveAsString());
        assertEquals(-1, LicenseKey.LoadFromString(key, restricted.SaveAsString()).MaxNoOfMachines);

        claims.addProperty("MaxNoOfMachines", 0);
        LicenseKey unlimited = LicenseKey.LoadFromString(key, signedMlDsaResponse(pair, claims));
        assertLicense(unlimited);
        assertEquals(0, unlimited.MaxNoOfMachines);
    }

    @Test
    public void rejectsInvalidMlDsaMachineLimits() throws Exception {
        KeyPair pair = mlDsaKeyPair();
        String key = BASE64.encodeToString(pair.getPublic().getEncoded());
        JsonObject claims = licenseClaims();
        for (Number invalid : new Number[] { -1, 1.5, 2147483648L }) {
            claims.addProperty("MaxNoOfMachines", invalid);
            assertNull(LicenseKey.LoadFromString(key, signedMlDsaResponse(pair, claims)));
        }
        claims.addProperty("MaxNoOfMachines", "0");
        assertNull(LicenseKey.LoadFromString(key, signedMlDsaResponse(pair, claims)));
        claims.add("MaxNoOfMachines", JsonNull.INSTANCE);
        assertNull(LicenseKey.LoadFromString(key, signedMlDsaResponse(pair, claims)));
    }

    private static KeyPair mlDsaKeyPair() throws Exception {
        try {
            return KeyPairGenerator.getInstance("ML-DSA-44").generateKeyPair();
        } catch (NoSuchAlgorithmException unavailable) {
            Assume.assumeNoException(unavailable);
            return null;
        }
    }

    private static String signedMlDsaResponse(KeyPair pair, JsonObject claims) throws Exception {
        byte[] der = pair.getPublic().getEncoded();
        JsonObject payload = new JsonObject();
        payload.addProperty("format", "MLDsaV1");
        payload.addProperty("algorithm", "ML-DSA-44");
        StringBuilder keyId = new StringBuilder();
        for (byte value : MessageDigest.getInstance("SHA-256").digest(der)) {
            keyId.append(String.format("%02x", value & 0xff));
        }
        payload.addProperty("keyId", keyId.toString());
        payload.add("license", claims);
        return signedResponse(pair, "ML-DSA-44", "signedPayload", payload);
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

    private static HttpServer serveResponse(String response, boolean mlDsa) throws Exception {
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
        return server;
    }

    private static void checkRequests(String publicKey, String response, boolean mlDsa, int expectedLimit)
            throws Exception {
        HttpServer server = serveResponse(response, mlDsa);
        try {
            String url = "http://127.0.0.1:" + server.getAddress().getPort();
            ActivateModel activate = new ActivateModel(PRODUCT_ID, MIXED_CASE_LICENSE, "device");
            activate.LicenseServerUrl = url;
            GetKeyModel getKey = new GetKeyModel(PRODUCT_ID, MIXED_CASE_LICENSE);
            getKey.LicenseServerUrl = url;
            LicenseKey activated = Key.Activate("fixture", publicKey, activate);
            LicenseKey retrieved = Key.GetKey("fixture", publicKey, getKey);
            assertLicense(activated);
            assertLicense(retrieved);
            assertEquals(expectedLimit, activated.MaxNoOfMachines);
            assertEquals(expectedLimit, retrieved.MaxNoOfMachines);

            // The server still returns a valid signature for PRODUCT_ID and the same license key.
            activate.ProductId = PRODUCT_ID + 1;
            getKey.ProductId = PRODUCT_ID + 1;
            APIError activationError = new APIError();
            APIError lookupError = new APIError();
            assertNull(Key.Activate("fixture", publicKey, activate, activationError));
            assertNull(Key.GetKey("fixture", publicKey, getKey, lookupError));
            assertEquals(ErrorType.WebAPIError, activationError.errorType);
            assertEquals(ErrorType.WebAPIError, lookupError.errorType);

            activate.ProductId = PRODUCT_ID;
            activate.Key = "DIFFERENT";
            getKey.ProductId = PRODUCT_ID;
            getKey.Key = "DIFFERENT";
            assertNull(Key.Activate("fixture", publicKey, activate));
            assertNull(Key.GetKey("fixture", publicKey, getKey));

            ConfiguredKey configured = new ConfiguredKey(publicKey,
                    mlDsa ? ConfiguredKey.Algorithm.ML_DSA_44 : ConfiguredKey.Algorithm.RSA, url);
            assertEquals(LICENSE, configured.activate("fixture", PRODUCT_ID, MIXED_CASE_LICENSE, "device")
                    .get("Key").getAsString());
            assertEquals(LICENSE, configured.getKey("fixture", PRODUCT_ID, MIXED_CASE_LICENSE).get("Key").getAsString());
            assertThrows(SignatureException.class, () -> configured.getKey("fixture", PRODUCT_ID, "DIFFERENT"));
            assertThrows(SignatureException.class, () -> configured.getKey("fixture", PRODUCT_ID + 1, LICENSE));
        } finally {
            server.stop(0);
        }
    }

    private static JsonObject licenseClaims() {
        JsonObject claims = new JsonObject();
        claims.addProperty("ProductId", PRODUCT_ID);
        claims.addProperty("ID", 394);
        claims.addProperty("GlobalId", 3102);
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
        assertEquals(394, license.Id);
        assertEquals(3102, license.GlobalId);
        assertEquals(LICENSE, license.Key);
    }
}
