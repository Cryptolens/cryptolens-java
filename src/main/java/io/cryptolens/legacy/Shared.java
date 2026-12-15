package io.cryptolens.legacy;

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

    public static byte[] defaultBase64Decoder(String str) {
        return Base64.getDecoder().decode(str); // standard Base64
    }
}
