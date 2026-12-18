package com.bydwatch.companion.ble;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/**
 * AES-128-CBC (zero IV) and MD5/SHA1 helpers for the BYD Watch API.
 *
 * <p>Ported from PoorGrammerA/BydBleAutoLock (MIT).
 */
public class CryptoUtils {
    private static final byte[] ZERO_IV = new byte[16];

    public static String md5Hex(String value) {
        try {
            MessageDigest md = MessageDigest.getInstance("MD5");
            byte[] hashInBytes = md.digest(value.getBytes(StandardCharsets.UTF_8));
            return bytesToHex(hashInBytes).toUpperCase(java.util.Locale.US);
        } catch (Exception e) {
            throw new RuntimeException("MD5 hashing failed", e);
        }
    }

    public static String pwdLoginKey(String password) {
        return md5Hex(md5Hex(password));
    }

    public static String sha1Mixed(String value) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-1");
            byte[] digest = md.digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < digest.length; i++) {
                String hexStr = Integer.toHexString(digest[i] & 0xFF);
                if (i % 2 == 0) {
                    sb.append(hexStr.toUpperCase(java.util.Locale.US));
                } else {
                    sb.append(hexStr.toLowerCase(java.util.Locale.US));
                }
            }
            return sb.toString();
        } catch (Exception e) {
            throw new RuntimeException("SHA1 mixed hashing failed", e);
        }
    }

    public static String computeCheckcode(String jsonStr) {
        String md5 = md5Hex(jsonStr).toLowerCase(java.util.Locale.US);
        return md5.substring(24, 32)
                + md5.substring(8, 16)
                + md5.substring(16, 24)
                + md5.substring(0, 8);
    }

    public static String aesEncryptHex(String plaintext, String keyHex) {
        try {
            byte[] keyBytes = hexToBytes(keyHex);
            SecretKeySpec secretKey = new SecretKeySpec(keyBytes, "AES");
            IvParameterSpec ivSpec = new IvParameterSpec(ZERO_IV);
            Cipher cipher = Cipher.getInstance("AES/CBC/PKCS5Padding");
            cipher.init(Cipher.ENCRYPT_MODE, secretKey, ivSpec);
            byte[] encryptedBytes = cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
            return bytesToHex(encryptedBytes).toUpperCase(java.util.Locale.US);
        } catch (Exception e) {
            throw new RuntimeException("AES encryption failed", e);
        }
    }

    public static String aesDecryptUtf8(String cipherHex, String keyHex) {
        try {
            byte[] keyBytes = hexToBytes(keyHex);
            byte[] cipherBytes = hexToBytes(cipherHex);
            SecretKeySpec secretKey = new SecretKeySpec(keyBytes, "AES");
            IvParameterSpec ivSpec = new IvParameterSpec(ZERO_IV);
            Cipher cipher = Cipher.getInstance("AES/CBC/PKCS5Padding");
            cipher.init(Cipher.DECRYPT_MODE, secretKey, ivSpec);
            byte[] decryptedBytes = cipher.doFinal(cipherBytes);
            return new String(decryptedBytes, StandardCharsets.UTF_8);
        } catch (Exception e) {
            throw new RuntimeException("AES decryption failed", e);
        }
    }

    public static String buildSignString(java.util.Map<String, String> fields, String password) {
        java.util.List<String> sortedKeys = new java.util.ArrayList<>(fields.keySet());
        java.util.Collections.sort(sortedKeys);
        StringBuilder sb = new StringBuilder();
        for (String key : sortedKeys) {
            if (sb.length() > 0) sb.append("&");
            String val = fields.get(key);
            sb.append(key).append("=").append(val == null ? "null" : val);
        }
        sb.append("&password=").append(password);
        return sb.toString();
    }

    public static byte[] hexToBytes(String hex) {
        int len = hex.length();
        byte[] data = new byte[len / 2];
        for (int i = 0; i < len; i += 2) {
            data[i / 2] = (byte) ((Character.digit(hex.charAt(i), 16) << 4)
                    + Character.digit(hex.charAt(i + 1), 16));
        }
        return data;
    }

    public static String bytesToHex(byte[] bytes) {
        StringBuilder sb = new StringBuilder();
        for (byte b : bytes) {
            sb.append(String.format(java.util.Locale.US, "%02x", b));
        }
        return sb.toString();
    }
}
