package io.cryptolens.legacy;

import java.math.BigInteger;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.spec.InvalidKeySpecException;
import java.security.spec.RSAPublicKeySpec;
import java.util.Base64;

public class Shared {

    /** Detects the legacy RSA XML format, including text decoded from a file with a BOM. */
    public static boolean isRsaXmlPublicKey(String publicKey) {
        if (publicKey == null) {
            return false;
        }
        String text = publicKey.trim();
        if (text.startsWith("\uFEFF")) {
            text = text.substring(1).trim();
        }
        return text.startsWith("<");
    }

    /** Read the RSA XML key used by the legacy licensing API. */
    public static PublicKey readRsaPublicKey(String publicKey) throws GeneralSecurityException {
        BigInteger modulus = readRsaXmlParameter(publicKey, "Modulus");
        BigInteger exponent = readRsaXmlParameter(publicKey, "Exponent");
        return KeyFactory.getInstance("RSA").generatePublic(new RSAPublicKeySpec(modulus, exponent));
    }

    private static BigInteger readRsaXmlParameter(String publicKey, String name) throws InvalidKeySpecException {
        String open = "<" + name + ">";
        String close = "</" + name + ">";
        int start = publicKey == null ? -1 : publicKey.indexOf(open);
        int end = start < 0 ? -1 : publicKey.indexOf(close, start + open.length());
        if (start < 0 || end <= start + open.length()) {
            throw new InvalidKeySpecException("A trusted RSA XML public key is required.");
        }

        try {
            return new BigInteger(1, defaultBase64Decoder(publicKey.substring(start + open.length(), end)));
        } catch (IllegalArgumentException invalidBase64) {
            throw new InvalidKeySpecException("A trusted RSA XML public key is required.", invalidBase64);
        }
    }

    public static byte[] defaultBase64Decoder(String str) {
        return Base64.getDecoder().decode(str); // standard Base64
    }
}
