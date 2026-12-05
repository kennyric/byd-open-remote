package com.bydwatch.companion.backup;

import org.json.JSONException;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;

import javax.crypto.Cipher;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Envelope + AES-256-GCM crypto for one {@code .bydbackup} file.
 *
 * <p>The outer JSON is cleartext so a restore can validate the file and reject a format from a
 * newer app before it ever asks for the passphrase. Everything that touches credentials lives in
 * the encrypted payload. The passphrase and the derived key bytes are wiped in {@code finally}
 * blocks on every path.
 */
public final class BackupCrypto {

    public static final String MAGIC = "BYDOR-BACKUP-1";
    public static final int FORMAT = 1;
    public static final int ITERATIONS = 210_000;
    public static final String KDF = "PBKDF2WithHmacSHA256";
    public static final String CIPHER = "AES/GCM/NoPadding";

    private static final int SALT_BYTES = 16;
    private static final int IV_BYTES = 12;
    private static final int TAG_BITS = 128;
    private static final int KEY_BITS = 256;

    /** Lower/upper bound for an iterations count accepted from a file (DoS guard). */
    private static final int MIN_ITERATIONS = 10_000;
    private static final int MAX_ITERATIONS = 1_000_000;

    private BackupCrypto() {
    }

    /** Header fields a caller needs to show an error before asking for a passphrase. */
    public static final class Header {
        public final int format;
        public final int iterations;
        public final byte[] salt;
        public final byte[] iv;
        public final String payloadBase64;

        Header(int format, int iterations, byte[] salt, byte[] iv, String payloadBase64) {
            this.format = format;
            this.iterations = iterations;
            this.salt = salt;
            this.iv = iv;
            this.payloadBase64 = payloadBase64;
        }
    }

    /** The file is not a backup this app understands. */
    public static class UnsupportedFormatException extends Exception {
        /** True when the file is valid but was written by a newer app format. */
        public final boolean newerVersion;

        public UnsupportedFormatException(String message) {
            this(message, false);
        }

        public UnsupportedFormatException(String message, boolean newerVersion) {
            super(message);
            this.newerVersion = newerVersion;
        }
    }

    /** Encrypt {@code plaintext} (already GZIP'd payload JSON) into the full file text. */
    public static String seal(byte[] plaintext, char[] passphrase)
            throws GeneralSecurityException, JSONException {
        SecureRandom random = new SecureRandom();
        byte[] salt = new byte[SALT_BYTES];
        byte[] iv = new byte[IV_BYTES];
        random.nextBytes(salt);
        random.nextBytes(iv);

        byte[] cipherText;
        try {
            cipherText = crypt(Cipher.ENCRYPT_MODE, plaintext, passphrase, salt, iv, ITERATIONS);
        } finally {
            Arrays.fill(passphrase, '\0');
        }

        JSONObject envelope = new JSONObject();
        envelope.put("magic", MAGIC);
        envelope.put("format", FORMAT);
        envelope.put("kdf", KDF);
        envelope.put("iterations", ITERATIONS);
        envelope.put("cipher", CIPHER);
        envelope.put("salt", Base64.getEncoder().encodeToString(salt));
        envelope.put("iv", Base64.getEncoder().encodeToString(iv));
        envelope.put("payload", Base64.getEncoder().encodeToString(cipherText));
        return envelope.toString();
    }

    /** Parse and validate the cleartext header. Does not touch the passphrase. */
    public static Header readHeader(String fileText)
            throws JSONException, UnsupportedFormatException {
        if (fileText == null || fileText.trim().isEmpty()) {
            throw new UnsupportedFormatException("Empty backup file");
        }
        JSONObject envelope = new JSONObject(fileText);
        if (!MAGIC.equals(envelope.optString("magic", ""))) {
            throw new UnsupportedFormatException("Not a BYD Open Remote backup");
        }
        int format = envelope.optInt("format", -1);
        if (format <= 0) {
            throw new UnsupportedFormatException("Backup format is missing");
        }
        if (format > FORMAT) {
            throw new UnsupportedFormatException("Backup needs a newer app version", true);
        }
        if (format != FORMAT) {
            throw new UnsupportedFormatException("Unsupported backup format " + format);
        }
        if (!KDF.equals(envelope.optString("kdf", ""))) {
            throw new UnsupportedFormatException("Unsupported key derivation");
        }
        if (!CIPHER.equals(envelope.optString("cipher", ""))) {
            throw new UnsupportedFormatException("Unsupported cipher");
        }
        int iterations = envelope.optInt("iterations", 0);
        if (iterations < MIN_ITERATIONS || iterations > MAX_ITERATIONS) {
            throw new UnsupportedFormatException("Unsupported iteration count");
        }
        String payload = envelope.optString("payload", "");
        if (payload.isEmpty()) {
            throw new UnsupportedFormatException("Backup payload is missing");
        }
        byte[] salt;
        byte[] iv;
        try {
            salt = Base64.getDecoder().decode(envelope.optString("salt", ""));
            iv = Base64.getDecoder().decode(envelope.optString("iv", ""));
        } catch (IllegalArgumentException malformed) {
            throw new UnsupportedFormatException("Backup header is damaged");
        }
        if (salt.length != SALT_BYTES || iv.length != IV_BYTES) {
            throw new UnsupportedFormatException("Backup header is damaged");
        }
        return new Header(format, iterations, salt, iv, payload);
    }

    /** Validate the header, decrypt, and return the GZIP'd payload bytes. */
    public static byte[] open(String fileText, char[] passphrase)
            throws GeneralSecurityException, JSONException, UnsupportedFormatException {
        try {
            Header header = readHeader(fileText);
            byte[] cipherText;
            try {
                cipherText = Base64.getDecoder().decode(header.payloadBase64);
            } catch (IllegalArgumentException malformed) {
                throw new UnsupportedFormatException("Backup payload is damaged");
            }
            return crypt(Cipher.DECRYPT_MODE, cipherText, passphrase, header.salt, header.iv,
                    header.iterations);
        } finally {
            Arrays.fill(passphrase, '\0');
        }
    }

    /** UTF-8 helper shared with the manager; keeps the byte conversion in one place. */
    static byte[] utf8(String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }

    private static byte[] crypt(int mode, byte[] input, char[] passphrase, byte[] salt, byte[] iv,
                                int iterations) throws GeneralSecurityException {
        PBEKeySpec spec = new PBEKeySpec(passphrase, salt, iterations, KEY_BITS);
        byte[] keyBytes = null;
        try {
            SecretKeyFactory factory = SecretKeyFactory.getInstance(KDF);
            keyBytes = factory.generateSecret(spec).getEncoded();
            SecretKeySpec key = new SecretKeySpec(keyBytes, "AES");
            Cipher cipher = Cipher.getInstance(CIPHER);
            cipher.init(mode, key, new GCMParameterSpec(TAG_BITS, iv));
            return cipher.doFinal(input);
        } finally {
            spec.clearPassword();
            if (keyBytes != null) {
                Arrays.fill(keyBytes, (byte) 0);
            }
        }
    }
}
