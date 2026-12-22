package com.comet.opik.domain;

import com.comet.opik.infrastructure.EncryptionUtils;
import com.comet.opik.infrastructure.OpikConfiguration;
import com.google.common.base.Preconditions;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import lombok.NonNull;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import ru.vyarus.dropwizard.guice.module.installer.feature.eager.EagerSingleton;

import javax.crypto.SecretKey;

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
@Slf4j
@Singleton
@EagerSingleton
class OptimizationJobCredentialEncryptor {

    private static final String VERSION_PREFIX = "v1:";

    private final SecretKey key;
    private final SecureRandom secureRandom;

    @Inject
    OptimizationJobCredentialEncryptor(@NonNull OpikConfiguration config, @NonNull SecureRandom secureRandom) {
        var credentialConfig = config.getOptimizerJobCredential();
        this.key = credentialConfig.isConfigured()
                ? EncryptionUtils.aesKey(Base64.getDecoder().decode(credentialConfig.key().strip()))
                : null;
        this.secureRandom = secureRandom;
        if (key == null && config.getAuthentication().isEnabled()) {
            log.warn("optimizerJobCredential.key (OPIK_OPTIMIZER_JOB_CREDENTIAL_KEY) is not set: "
                    + "Optimization Studio runs started with an API key will fail to start");
        }
    }

    boolean isConfigured() {
        return key != null;
    }

    String encrypt(@NonNull String opikApiKey, @NonNull UUID optimizationId, @NonNull String workspaceId) {
        Preconditions.checkArgument(StringUtils.isNotBlank(opikApiKey), "opikApiKey must not be blank");
        Preconditions.checkArgument(StringUtils.isNotBlank(workspaceId), "workspaceId must not be blank");
        Preconditions.checkState(isConfigured(), "The optimizer job credential key is not configured");
        try {
            byte[] payload = EncryptionUtils.sealGcm(key, opikApiKey.getBytes(StandardCharsets.UTF_8),
                    associatedData(optimizationId, workspaceId), secureRandom);
            return VERSION_PREFIX + Base64.getEncoder().encodeToString(payload);
        } catch (GeneralSecurityException exception) {
            // The cause carries no key material; the message stays generic on purpose.
            throw new IllegalStateException("Failed to encrypt the optimizer job credential", exception);
        }
    }

    private byte[] associatedData(UUID optimizationId, String workspaceId) {
        return "%s:%s".formatted(optimizationId, workspaceId).getBytes(StandardCharsets.UTF_8);
    }
}
