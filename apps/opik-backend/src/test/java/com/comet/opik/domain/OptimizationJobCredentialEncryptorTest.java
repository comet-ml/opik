package com.comet.opik.domain;

import com.comet.opik.infrastructure.OpikConfiguration;
import com.comet.opik.infrastructure.OptimizerJobCredentialConfig;
import org.apache.commons.lang3.RandomStringUtils;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import javax.crypto.AEADBadTagException;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class OptimizationJobCredentialEncryptorTest {

    private static final SecureRandom RANDOM = new SecureRandom();

    private final byte[] key = randomKey();
    private final OptimizationJobCredentialEncryptor encryptor = newEncryptor(Base64.getEncoder().encodeToString(key));

    private final String opikApiKey = RandomStringUtils.secure().nextAlphanumeric(32);
    private final UUID optimizationId = UUID.randomUUID();
    private final String workspaceId = UUID.randomUUID().toString();

    /**
     * Pins the layout opik-python-backend's {@code job_credentials} reads: {@code v1:} + base64 of a 12-byte IV, then
     * the ciphertext and a 16-byte tag, with {@code <optimization id>:<workspace id>} as associated data.
     */
    @Test
    void encryptsInTheLayoutThePythonWorkerReads() throws Exception {
        String token = encryptor.encrypt(opikApiKey, optimizationId, workspaceId);

        assertThat(token).startsWith("v1:");
        byte[] payload = Base64.getDecoder().decode(token.substring("v1:".length()));
        assertThat(payload).hasSize(12 + opikApiKey.length() + 16);
        assertThat(decrypt(payload, optimizationId + ":" + workspaceId)).isEqualTo(opikApiKey);
        assertThat(token).doesNotContain(opikApiKey);
    }

    @Test
    void doesNotDecryptForAnotherJob() {
        byte[] payload = Base64.getDecoder()
                .decode(encryptor.encrypt(opikApiKey, optimizationId, workspaceId).substring("v1:".length()));

        assertThatThrownBy(() -> decrypt(payload, UUID.randomUUID() + ":" + workspaceId))
                .isInstanceOf(AEADBadTagException.class);
        assertThatThrownBy(() -> decrypt(payload, optimizationId + ":" + UUID.randomUUID()))
                .isInstanceOf(AEADBadTagException.class);
    }

    @Test
    void usesAFreshIvPerValue() {
        assertThat(encryptor.encrypt(opikApiKey, optimizationId, workspaceId))
                .isNotEqualTo(encryptor.encrypt(opikApiKey, optimizationId, workspaceId));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "   "})
    void refusesToEncryptWithoutAKey(String configuredKey) {
        var unconfigured = newEncryptor(configuredKey);

        assertThat(unconfigured.isConfigured()).isFalse();
        assertThatThrownBy(() -> unconfigured.encrypt(opikApiKey, optimizationId, workspaceId))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageNotContaining(opikApiKey);
    }

    private String decrypt(byte[] payload, String associatedData) throws Exception {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, payload, 0, 12));
        cipher.updateAAD(associatedData.getBytes(StandardCharsets.UTF_8));
        return new String(cipher.doFinal(payload, 12, payload.length - 12), StandardCharsets.UTF_8);
    }

    private static byte[] randomKey() {
        byte[] bytes = new byte[OptimizerJobCredentialConfig.KEY_BYTES];
        RANDOM.nextBytes(bytes);
        return bytes;
    }

    private static OptimizationJobCredentialEncryptor newEncryptor(String configuredKey) {
        var credentialConfig = new OptimizerJobCredentialConfig();
        credentialConfig.setKey(configuredKey);
        var config = new OpikConfiguration();
        config.setOptimizerJobCredential(credentialConfig);
        return new OptimizationJobCredentialEncryptor(config);
    }
}
