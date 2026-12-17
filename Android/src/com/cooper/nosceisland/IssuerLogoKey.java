package com.cooper.nosceisland;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Locale;

/** Same market-qualified issuer filename as the web chart and Apple clients. */
final class IssuerLogoKey {
    private static final String HEX = "0123456789abcdef";

    static String filename(String id) {
        String key;
        if (id.startsWith("stock:NASDAQ:") || id.startsWith("stock:NYSE:")) {
            key = "us:" + id.substring(id.lastIndexOf(':') + 1).toUpperCase(Locale.ROOT);
        } else if (id.startsWith("stock:HKEX:")) {
            String code = id.substring(11);
            if (!code.matches("[0-9]{1,5}") || Integer.parseInt(code) == 0) return null;
            key = "hk:" + "00000".substring(code.length()) + code;
        } else return null;

        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(key.getBytes(StandardCharsets.UTF_8));
            StringBuilder name = new StringBuilder("issuer-");
            for (int i = 0; i < 12; i++) {
                name.append(HEX.charAt((hash[i] & 255) >>> 4)).append(HEX.charAt(hash[i] & 15));
            }
            return name.append(".png").toString();
        } catch (NoSuchAlgorithmException unavailable) {
            return null;
        }
    }
}
