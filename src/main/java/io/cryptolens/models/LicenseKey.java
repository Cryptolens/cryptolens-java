package io.cryptolens.models;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import io.cryptolens.internal.ActivateResult;
import io.cryptolens.legacy.JavaSecuritySignatureVerifier;
import io.cryptolens.legacy.Shared;
import io.cryptolens.methods.Helpers;
import io.cryptolens.methods.LicenseServerMlDsa;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;

/**
 * Represents a license returned by Key.Activate.
 */
public class LicenseKey {
    public int ProductId;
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
     * Save the current license object as a string. You can load it again using @see LoadFromString.
     * @return A string representing this license object object.
     */
    public String SaveAsString() {
        return RawResponse;
    }


    /**
     * Load a license string (created with @see SaveAsString) into a license object.
     * Note, signature verification will be performed under the hood.
     * @param RSAPubKey Your RSA Public Key, which can be found <a href="https://app.cryptolens.io/docs/api/v3/QuickStart">here</a>.
     * @param licenseString The license key object stored as a string.
     * @return A license key object from the 'licenseString'.
     */
    public static LicenseKey LoadFromString(String RSAPubKey, String licenseString) {
        return LoadFromString(RSAPubKey, licenseString, -1);
    }

    /**
     * Load a license string (created with @see SaveAsString) into a license object.
     * Note, signature verification will be performed under the hood.
     * @param RSAPubKey Your RSA Public Key, which can be found <a href="https://app.cryptolens.io/docs/api/v3/QuickStart">here</a>.
     * @param licenseString The license key object stored as a string.
     * @param signatureExpirationInterval If the license key was signed, this method
     *                                    will check so that no more than "signatureExpirationInterval"
     *                                    days have passed since the last activation.
     * @return A new license key object or null (if an error has occurred).
     */
    public static LicenseKey LoadFromString(String RSAPubKey, String licenseString, int signatureExpirationInterval) {
        if (RSAPubKey != null && !Shared.isRsaXmlPublicKey(RSAPubKey)) {
            try {
                JsonObject claims = LicenseServerMlDsa.verifySavedLicense(licenseString, RSAPubKey);
                // The legacy model uses primitives and cannot represent missing policy fields.
                if (!claims.get("Block").getAsJsonPrimitive().isBoolean()
                        || !claims.get("Expires").getAsJsonPrimitive().isNumber()
                        || !claims.get("MaxNoOfMachines").getAsJsonPrimitive().isNumber()) {
                    return null;
                }
                LicenseKey license = new Gson().fromJson(claims, LicenseKey.class);
                if (signatureExpirationInterval > 0 && (license.SignDate <= 0 ||
                        license.SignDate + 86400L * signatureExpirationInterval < System.currentTimeMillis() / 1000L)) {
                    return null;
                }
                license.RawResponse = licenseString;
                return license;
            } catch (Exception invalidLicense) {
                return null;
            }
        }

        ActivateResult result = null;
        byte[] licenseKey;
        byte[] signature;
        try{
            result = new Gson().fromJson(licenseString, ActivateResult.class);
            licenseKey = Shared.defaultBase64Decoder(result.licenseKey);
            signature = Shared.defaultBase64Decoder(result.signature);
        } catch (Exception ex) {
            ex.printStackTrace();
            return null;
        }

        try {

            JavaSecuritySignatureVerifier signatureVerifier = new JavaSecuritySignatureVerifier();
            int mstart = RSAPubKey.indexOf("<Modulus>");
            int mend = RSAPubKey.indexOf("</Modulus>");
            int estart = RSAPubKey.indexOf("<Exponent>");
            int eend = RSAPubKey.indexOf("</Exponent>");
            signatureVerifier.setModulusBase64(RSAPubKey.substring(mstart + 9, mend));
            signatureVerifier.setExponentBase64(RSAPubKey.substring(estart + 10, eend));

            if (!signatureVerifier.verify(licenseKey, signature)) {
                System.err.println("Signature check failed");
                return null;
            }
        } catch(Exception ex) {ex.printStackTrace(); return null;}

        String s = new String(licenseKey, StandardCharsets.UTF_8);
        LicenseKey license = new Gson().fromJson(s, LicenseKey.class);
        license.RawResponse = licenseString;

        if(signatureExpirationInterval > 0) {
            long unixTime = System.currentTimeMillis() / 1000L;

            if(license.SignDate + 0x15180*signatureExpirationInterval < unixTime) {
                // the license file has expired.
                System.err.println("The license file has expired.");
                return  null;
            }
        }

        return license;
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
