package com.comet.opik.infrastructure;

import com.google.common.primitives.Bytes;
import lombok.NonNull;
import lombok.experimental.UtilityClass;
import org.apache.commons.lang3.StringUtils;

import javax.crypto.BadPaddingException;
import javax.crypto.Cipher;
import javax.crypto.IllegalBlockSizeException;
import javax.crypto.NoSuchPaddingException;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.InvalidKeyException;
import java.security.Key;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;

@UtilityClass
public class EncryptionUtils {

    private static final String ALGO = "AES";
    // AES-GCM for larger, structured payloads (e.g. auth_config JSON): the legacy no-IV mode is
    // deterministic, which is acceptable for short random keys but not for predictable plaintext.
    private static final String GCM_ALGO = "AES/GCM/NoPadding";
    private static final int GCM_IV_LENGTH = 12;
    private static final int GCM_TAG_BITS = 128;
    private static final byte[] NO_ASSOCIATED_DATA = new byte[0];
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();
    private static final Base64.Encoder mimeEncoder = Base64.getMimeEncoder();
    private static final Base64.Decoder mimeDecoder = Base64.getMimeDecoder();
    private static Key key;

    public static void setConfig(@NonNull OpikConfiguration config) {
        byte[] keyBytes = config.getEncryption().getKey().getBytes(StandardCharsets.UTF_8);
        key = aesKey(keyBytes);
    }

    public static String encrypt(@NonNull String data) {
        try {
            Cipher c = Cipher.getInstance(ALGO);
            c.init(Cipher.ENCRYPT_MODE, key);
            byte[] encVal = c.doFinal(data.getBytes());
            return mimeEncoder.encodeToString(encVal);
        } catch (NoSuchPaddingException | NoSuchAlgorithmException | InvalidKeyException | IllegalBlockSizeException
                | BadPaddingException ex) {
            throw new SecurityException("Failed to encrypt. " + ex.getMessage(), ex);
        }
    }

    public static String decrypt(@NonNull String encryptedData) {
        try {
            Cipher c = Cipher.getInstance(ALGO);
            c.init(Cipher.DECRYPT_MODE, key);
            byte[] decordedValue = mimeDecoder.decode(encryptedData);
            byte[] decValue = c.doFinal(decordedValue);
            return new String(decValue);
        } catch (BadPaddingException | NoSuchAlgorithmException | NoSuchPaddingException | InvalidKeyException
                | IllegalBlockSizeException ex) {
            throw new SecurityException("Failed to decrypt. " + ex.getMessage(), ex);
        }
    }

    public static String encryptGcm(@NonNull String data) {
        try {
            return Base64.getEncoder().encodeToString(
                    sealGcm(key, data.getBytes(StandardCharsets.UTF_8), NO_ASSOCIATED_DATA, SECURE_RANDOM));
        } catch (GeneralSecurityException ex) {
            throw new SecurityException("Failed to encrypt. " + ex.getMessage(), ex);
        }
    }

    public static String decryptGcm(@NonNull String encryptedData) {
        try {
            byte[] decrypted = openGcm(key, Base64.getDecoder().decode(encryptedData), NO_ASSOCIATED_DATA);
            return new String(decrypted, StandardCharsets.UTF_8);
        } catch (GeneralSecurityException | IllegalArgumentException ex) {
            throw new SecurityException("Failed to decrypt. " + ex.getMessage(), ex);
        }
    }

    public static SecretKey aesKey(@NonNull byte[] keyBytes) {
        return new SecretKeySpec(keyBytes, ALGO);
    }

    /**
     * AES-GCM with a fresh random IV, returning IV || ciphertext || tag. The associated data is authenticated, not
     * encrypted, so the value only opens with the same associated data.
     */
    public static byte[] sealGcm(@NonNull Key gcmKey, @NonNull byte[] plaintext, @NonNull byte[] associatedData,
            @NonNull SecureRandom random) throws GeneralSecurityException {
        byte[] iv = new byte[GCM_IV_LENGTH];
        random.nextBytes(iv);
        Cipher cipher = Cipher.getInstance(GCM_ALGO);
        cipher.init(Cipher.ENCRYPT_MODE, gcmKey, new GCMParameterSpec(GCM_TAG_BITS, iv));
        cipher.updateAAD(associatedData);
        return Bytes.concat(iv, cipher.doFinal(plaintext));
    }

    public static byte[] openGcm(@NonNull Key gcmKey, @NonNull byte[] payload, @NonNull byte[] associatedData)
            throws GeneralSecurityException {
        Cipher cipher = Cipher.getInstance(GCM_ALGO);
        cipher.init(Cipher.DECRYPT_MODE, gcmKey, new GCMParameterSpec(GCM_TAG_BITS, payload, 0, GCM_IV_LENGTH));
        cipher.updateAAD(associatedData);
        return cipher.doFinal(payload, GCM_IV_LENGTH, payload.length - GCM_IV_LENGTH);
    }

    public static String maskApiKey(@NonNull String apiKey) {
        return apiKey.length() <= 12
                ? StringUtils.repeat('*', apiKey.length())
                : apiKey.substring(0, 3) + StringUtils.repeat('*', apiKey.length() - 6)
                        + apiKey.substring(apiKey.length() - 3);
    }
}
