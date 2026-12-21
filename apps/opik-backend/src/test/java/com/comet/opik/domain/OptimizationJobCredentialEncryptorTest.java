package com.comet.opik.domain;

import com.comet.opik.api.resources.utils.OptimizationStudioJobTestUtils;
import com.comet.opik.infrastructure.OpikConfiguration;
import com.comet.opik.infrastructure.OptimizerJobCredentialConfig;
import org.apache.commons.lang3.RandomStringUtils;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.security.SecureRandom;
import java.util.Base64;
import java.util.UUID;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class OptimizationJobCredentialEncryptorTest {

    // The fixture opik-python-backend's tests/unit/test_job_credentials.py decrypts: a change to the token layout or
    // the associated data on either side fails one of the two suites.
    private static final String FIXTURE_TOKEN = "v1:oKGio6SlpqeoqaqrgHEEWTC5Z5IDFe7+bB+5T89/PLgUMXXgp4pBWK3uow==";
    private static final UUID FIXTURE_OPTIMIZATION_ID = UUID.fromString("0193b5c2-7f1e-7a3b-9c4d-5e6f7a8b9c0d");
    private static final String FIXTURE_WORKSPACE_ID = "0190a1b2-c3d4-7e5f-8a9b-0c1d2e3f4a5b";
    private static final String FIXTURE_API_KEY = "fixture-api-key";

    private final String opikApiKey = "api-key-%s".formatted(RandomStringUtils.secure().nextAlphanumeric(32));
    private final UUID optimizationId = TestIdGeneratorFactory.create().generateId();
    private final String workspaceId = UUID.randomUUID().toString();

    @Test
    void encryptsTheTokenThePythonWorkerDecrypts() {
        byte[] fixtureKey = new byte[OptimizerJobCredentialConfig.KEY_BYTES];
        IntStream.range(0, fixtureKey.length).forEach(i -> fixtureKey[i] = (byte) i);
        var encryptor = newEncryptor(Base64.getEncoder().encodeToString(fixtureKey), new FixedIvRandom());

        assertThat(encryptor.encrypt(FIXTURE_API_KEY, FIXTURE_OPTIMIZATION_ID, FIXTURE_WORKSPACE_ID))
                .isEqualTo(FIXTURE_TOKEN);
    }

    @Test
    void usesAFreshIvPerValue() {
        var encryptor = newEncryptor(
                Base64.getEncoder().encodeToString(OptimizationStudioJobTestUtils.randomJobCredentialKey()),
                new SecureRandom());

        assertThat(encryptor.encrypt(opikApiKey, optimizationId, workspaceId))
                .isNotEqualTo(encryptor.encrypt(opikApiKey, optimizationId, workspaceId));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "   "})
    void refusesToEncryptWithoutAKey(String configuredKey) {
        var unconfigured = newEncryptor(configuredKey, new SecureRandom());

        assertThat(unconfigured.isConfigured()).isFalse();
        assertThatThrownBy(() -> unconfigured.encrypt(opikApiKey, optimizationId, workspaceId))
                .isExactlyInstanceOf(IllegalStateException.class)
                .hasMessageNotContaining(opikApiKey);
    }

    private OptimizationJobCredentialEncryptor newEncryptor(String configuredKey, SecureRandom random) {
        var config = new OpikConfiguration();
        config.setOptimizerJobCredential(OptimizerJobCredentialConfig.builder().key(configuredKey).build());
        return new OptimizationJobCredentialEncryptor(config, random);
    }

    /** Yields the fixture's IV, the bytes 0xA0..0xAB. */
    private static class FixedIvRandom extends SecureRandom {
        @Override
        public void nextBytes(byte[] bytes) {
            IntStream.range(0, bytes.length).forEach(i -> bytes[i] = (byte) (0xA0 + i));
        }
    }
}
