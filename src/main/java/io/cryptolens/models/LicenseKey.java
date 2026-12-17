package io.cryptolens.models;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.annotations.SerializedName;
import io.cryptolens.internal.SignedLicense;
import io.cryptolens.legacy.Shared;
import io.cryptolens.methods.Helpers;
import io.cryptolens.methods.LicenseServerMlDsa;

import java.security.GeneralSecurityException;
import java.util.List;

/**
 * Represents a license returned by Key.Activate.
 */
public class LicenseKey {
    public int ProductId;
    @SerializedName(value = "Id", alternate = {"ID"})
    public long Id;
    public String Key;
    public long Created;
    public long Expires;
    public int Period;
    public boolean F1;
    public boolean F2;
    public boolean F3;
    public boolean F4;
    public boolean F5;
    public boolean F6;
    public boolean F7;
    public boolean F8;
    public String Notes;
    public boolean Block;
    public long GlobalId;
    public Customer Customer;
    public List<ActivatedMachine> ActivatedMachines;
    public boolean TrialActivation;
    /** For ML-DSA licenses, zero means unlimited and -1 means the access token hides the limit. */
    public int MaxNoOfMachines;
    //  private int AllowedMachines;
    public List<DataObject> DataObjects;
    public Reseller Reseller;
    public long SignDate;

    /**
     * Internal variable used to store the response.
     */
    protected String RawResponse;

    /**
     * Save the current license object as a string. Load it again using {@link #LoadFromString(String, String)}.
     * @return The original signed license response.
     */
    public String SaveAsString() {
        return RawResponse;
    }


    /**
     * Load a license string created with {@link #SaveAsString()}.
     * Note, signature verification will be performed under the hood.
     * @param publicKey The trusted RSA public key (XML) or ML-DSA-44 public key (one-line Base64 or PEM).
     * @param licenseString The license key object stored as a string.
     * @return A license key object from the 'licenseString'.
     */
    public static LicenseKey LoadFromString(String publicKey, String licenseString) {
        return LoadFromString(publicKey, licenseString, -1);
    }

    /**
     * Load a license string created with {@link #SaveAsString()}.
     * Note, signature verification will be performed under the hood.
     * @param publicKey The trusted RSA public key (XML) or ML-DSA-44 public key (one-line Base64 or PEM).
     * @param licenseString The license key object stored as a string.
     * @param signatureExpirationInterval If the license key was signed, this method
     *                                    will check so that no more than "signatureExpirationInterval"
     *                                    days have passed since the last activation.
     * @return A new license key object or null (if an error has occurred).
     */
    public static LicenseKey LoadFromString(String publicKey, String licenseString, int signatureExpirationInterval) {
        boolean mlDsa = publicKey != null && !Shared.isRsaXmlPublicKey(publicKey);
        try {
            JsonObject claims = mlDsa
                    ? LicenseServerMlDsa.verifySavedLicense(licenseString, publicKey)
                    : SignedLicense.verifyRsa(licenseString, Shared.readRsaPublicKey(publicKey), false);
            if (mlDsa) {
                JsonElement block = claims.get("Block");
                JsonElement expires = claims.get("Expires");
                if (block == null || !block.isJsonPrimitive() || !block.getAsJsonPrimitive().isBoolean()
                        || expires == null || !expires.isJsonPrimitive() || !expires.getAsJsonPrimitive().isNumber()) {
                    return null;
                }
                if (claims.has("MaxNoOfMachines") && SignedLicense.requireInt(claims.get("MaxNoOfMachines")) < 0) {
                    return null;
                }
            }

            LicenseKey license = new Gson().fromJson(claims, LicenseKey.class);
            if (mlDsa && !claims.has("MaxNoOfMachines")) {
                // A restricted response must not default to zero (unlimited).
                license.MaxNoOfMachines = -1;
            }
            if (signatureExpirationInterval > 0 && (license.SignDate <= 0 ||
                    license.SignDate + 86400L * signatureExpirationInterval < System.currentTimeMillis() / 1000L)) {
                return null;
            }
            license.RawResponse = licenseString;
            return license;
        } catch (GeneralSecurityException | java.nio.charset.CharacterCodingException | RuntimeException invalidLicense) {
            return null;
        }
    }

    /**
     * Check if the current license has expired.
     * @return True if it has expired and false otherwise.
     */
    public boolean HasExpired() {
        return Helpers.HasExpired(this);
    }

    /**
     * Check if the current license has not expired.
     * @return True if it has not expired and false otherwise.
     */
    public boolean HasNotExpired() {
        return Helpers.HasNotExpired(this);
    }

    /**
     * Check if this license has a certain feature enabled (i.e. set to true).
     * @param feature The feature, eg 1 to 8.
     * @return If the feature is set to true, true is returned and false otherwise.
     */
    public boolean HasFeature(int feature) {
        return Helpers.HasFeature(this, feature);
    }

}
