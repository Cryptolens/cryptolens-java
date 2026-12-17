package io.cryptolens.methods;

import com.google.gson.JsonObject;
import io.cryptolens.internal.SignedLicense;
import io.cryptolens.legacy.HttpsURLConnectionRequestHandler;
import io.cryptolens.legacy.Shared;
import java.net.URI;
import java.security.PublicKey;
import java.util.HashMap;
import java.util.Map;

/** Activates or retrieves licenses with a pinned signing key. */
public final class ConfiguredKey {
    public enum Algorithm { RSA, ML_DSA_44 }

    private final String publicKey;
    private final Algorithm algorithm;
    private final String serverUrl;

    public ConfiguredKey(String publicKey) {
        this(publicKey, Algorithm.RSA, "https://api.cryptolens.io");
    }

    public ConfiguredKey(String publicKey, Algorithm algorithm, String serverUrl) {
        URI address = URI.create(serverUrl);
        if (address.getHost() == null || !("http".equals(address.getScheme()) || "https".equals(address.getScheme()))
                || address.getUserInfo() != null || address.getQuery() != null || address.getFragment() != null
                || algorithm == null || publicKey == null || publicKey.trim().isEmpty()) {
            throw new IllegalArgumentException("Supply an algorithm, trusted public key and HTTP or HTTPS base URL.");
        }
        this.algorithm = algorithm;
        this.publicKey = publicKey;
        this.serverUrl = serverUrl.replaceFirst("/+$", "");
    }

    public JsonObject activate(String token, int productId, String licenseKey, String machineCode) throws Exception {
        return activate(token, productId, licenseKey, machineCode, 0);
    }

    public JsonObject activate(String token, int productId, String licenseKey, String machineCode,
            int floatingTimeInterval) throws Exception {
        Map<String, String> parameters = new HashMap<>();
        parameters.put("MachineCode", machineCode);
        parameters.put("FloatingTimeInterval", Integer.toString(floatingTimeInterval));
        return request("Activate", token, productId, licenseKey, parameters);
    }

    public JsonObject getKey(String token, int productId, String licenseKey) throws Exception {
        return request("GetKey", token, productId, licenseKey, new HashMap<>());
    }

    private JsonObject request(String action, String token, int productId, String licenseKey,
            Map<String, String> parameters) throws Exception {
        parameters.put("token", token);
        parameters.put("ProductId", Integer.toString(productId));
        parameters.put("Key", licenseKey);
        PublicKey rsaKey = null;
        if (algorithm == Algorithm.ML_DSA_44) {
            LicenseServerMlDsa.readPublicKey(publicKey);
            parameters.put("LicenseFormat", LicenseServerMlDsa.LICENSE_FORMAT);
        } else {
            rsaKey = Shared.readRsaPublicKey(publicKey);
            parameters.put("Sign", "true");
            parameters.put("SignMethod", "1");
            parameters.put("ModelVersion", "3");
        }

        String response = new HttpsURLConnectionRequestHandler().makePostRequest(serverUrl + "/api/key/" + action, parameters);
        if (algorithm == Algorithm.ML_DSA_44) {
            return LicenseServerMlDsa.verify(response, publicKey, productId, licenseKey);
        }

        JsonObject claims = SignedLicense.verifyRsa(response, rsaKey, true);
        SignedLicense.checkIdentity(claims, productId, licenseKey);
        return claims;
    }
}
