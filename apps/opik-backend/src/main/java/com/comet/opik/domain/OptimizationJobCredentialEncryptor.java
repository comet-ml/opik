package com.comet.opik.domain;

import com.comet.opik.infrastructure.OpikConfiguration;
import com.comet.opik.infrastructure.OptimizerJobCredentialConfig;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import lombok.NonNull;

import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.UUID;

/**
 * Encrypts the Opik API key carried by an Optimization Studio job, for opik-python-backend's
 * {@code job_credentials} to decrypt: AES-256-GCM, {@code v1:} + base64(IV || ciphertext || tag), with the job's
 * optimization and workspace ids as associated data, so a value only decrypts for the job it was written for.
 */
@Singleton
public class OptimizationJobCredentialEncryptor {

    static final String VERSION_PREFIX = "v1:";
    private static final String ALGORITHM = "AES/GCM/NoPadding";
    private static final int IV_BYTES = 12;
    private static final int TAG_BITS = 128;
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    private final SecretKey key;

    @Inject
    public OptimizationJobCredentialEncryptor(@NonNull OpikConfiguration config) {
        OptimizerJobCredentialConfig credentialConfig = config.getOptimizerJobCredential();
        this.key = credentialConfig.isConfigured()
                ? new SecretKeySpec(Base64.getDecoder().decode(credentialConfig.getKey().strip()), "AES")
                : null;
    }

    public boolean isConfigured() {
        return key != null;
    }

    public String encrypt(@NonNull String opikApiKey, @NonNull UUID optimizationId, @NonNull String workspaceId) {
        if (!isConfigured()) {
            throw new IllegalStateException("The optimizer job credential key is not configured");
        }
        try {
            byte[] iv = new byte[IV_BYTES];
            SECURE_RANDOM.nextBytes(iv);
            Cipher cipher = Cipher.getInstance(ALGORITHM);
            cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, iv));
            cipher.updateAAD(associatedData(optimizationId, workspaceId));
            byte[] sealed = cipher.doFinal(opikApiKey.getBytes(StandardCharsets.UTF_8));
            byte[] payload = new byte[iv.length + sealed.length];
            System.arraycopy(iv, 0, payload, 0, iv.length);
            System.arraycopy(sealed, 0, payload, iv.length, sealed.length);
            return VERSION_PREFIX + Base64.getEncoder().encodeToString(payload);
        } catch (GeneralSecurityException exception) {
            // The cause carries no key material; the message stays generic on purpose.
            throw new IllegalStateException("Failed to encrypt the optimizer job credential", exception);
        }
    }

    static byte[] associatedData(UUID optimizationId, String workspaceId) {
        return (optimizationId + ":" + workspaceId).getBytes(StandardCharsets.UTF_8);
    }
}
