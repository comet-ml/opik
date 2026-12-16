package com.comet.opik.api.resources.v1.priv;

import com.comet.opik.api.ErrorInfo;
import com.comet.opik.api.OptimizationStatus;
import com.comet.opik.api.resources.utils.AuthTestUtils;
import com.comet.opik.api.resources.utils.ClientSupportUtils;
import com.comet.opik.api.resources.utils.OptimizationStudioJobTestUtils;
import com.comet.opik.api.resources.utils.TestContainersSetupWithMinIO;
import com.comet.opik.api.resources.utils.TestUtils;
import com.comet.opik.api.resources.utils.resources.OptimizationResourceClient;
import com.comet.opik.domain.OptimizationStudioJobMessage;
import com.comet.opik.extensions.DropwizardAppExtensionProvider;
import com.comet.opik.extensions.RegisterApp;
import com.comet.opik.podam.PodamFactoryUtils;
import org.apache.commons.lang3.RandomStringUtils;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.extension.ExtendWith;
import org.redisson.Redisson;
import org.redisson.api.RedissonClient;
import org.redisson.api.RedissonReactiveClient;
import org.redisson.config.Config;
import ru.vyarus.dropwizard.guice.test.ClientSupport;
import ru.vyarus.dropwizard.guice.test.jupiter.ext.TestDropwizardAppExtension;
import uk.co.jemos.podam.api.PodamFactory;

import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * Runs with the test config's empty {@code optimizerJobCredential.key}: an optimization that carries an API key fails
 * to start instead of being queued, and one without a key, as an install without authentication sends, still queues.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@DisplayName("Optimization Studio jobs without a job credential key")
@ExtendWith(DropwizardAppExtensionProvider.class)
class OptimizationsResourceJobCredentialKeyMissingTest {

    private final String user = "user-%s".formatted(RandomStringUtils.secure().nextAlphanumeric(32));

    private final TestContainersSetupWithMinIO setup = new TestContainersSetupWithMinIO();

    @RegisterApp
    private final TestDropwizardAppExtension APP = setup.APP;

    private final PodamFactory factory = PodamFactoryUtils.newPodamFactory();

    private OptimizationResourceClient optimizationResourceClient;
    private RedissonClient redisson;
    private RedissonReactiveClient redisClient;

    private final String apiKey = "api-key-%s".formatted(RandomStringUtils.secure().nextAlphanumeric(32));
    private final String workspaceName = "workspace-%s".formatted(RandomStringUtils.secure().nextAlphanumeric(32));
    private final String workspaceId = UUID.randomUUID().toString();

    @BeforeAll
    void setUpAll(ClientSupport client) {
        this.optimizationResourceClient = new OptimizationResourceClient(client, TestUtils.getBaseUrl(client),
                factory);
        ClientSupportUtils.config(client);
        AuthTestUtils.mockTargetWorkspace(setup.wireMock.server(), apiKey, workspaceName, workspaceId, user);

        Config redisConfig = new Config();
        redisConfig.useSingleServer().setAddress(setup.REDIS.getRedisURI()).setDatabase(0);
        this.redisson = Redisson.create(redisConfig);
        this.redisClient = redisson.reactive();
    }

    @AfterAll
    void tearDownAll() {
        redisson.shutdown();
        setup.wireMock.server().stop();
    }

    @Test
    @DisplayName("when the optimization carries an API key, then it fails to start and nothing is queued")
    void whenApiKeyIsSent__thenOptimizationFailsToStart() {
        var optimization = optimizationResourceClient.createPartialOptimization()
                .studioConfig(optimizationResourceClient.createStudioConfig())
                .build();

        var id = optimizationResourceClient.create(optimization, apiKey, workspaceName,
                "test-opik-api-key-%s".formatted(RandomStringUtils.secure().nextAlphanumeric(32)));

        var expectedErrorInfo = ErrorInfo.builder()
                .exceptionType("SystemDetectedFailure")
                .message("[System] Optimization failed to start: the run could not be queued.")
                .traceback("[System] No traceback: this failure was detected by the platform, not reported by the "
                        + "optimizer worker.")
                .build();
        await().atMost(5, TimeUnit.SECONDS)
                .pollInterval(100, TimeUnit.MILLISECONDS)
                .untilAsserted(() -> {
                    var actual = optimizationResourceClient.get(id, apiKey, workspaceName, 200);
                    assertThat(actual.status()).isEqualTo(OptimizationStatus.ERROR);
                    assertThat(actual.errorInfo()).isEqualTo(expectedErrorInfo);
                });
        assertThat(OptimizationStudioJobTestUtils.findJobHash(redisClient, id)).isEmpty();
    }

    @Test
    @DisplayName("when the optimization carries no API key, then it is queued as before")
    void whenNoApiKeyIsSent__thenJobIsQueued() {
        var studioConfig = optimizationResourceClient.createStudioConfig();
        var optimization = optimizationResourceClient.createPartialOptimization()
                .studioConfig(studioConfig)
                .build();

        var id = optimizationResourceClient.create(optimization, apiKey, workspaceName);

        var jobHash = await().atMost(5, TimeUnit.SECONDS)
                .pollInterval(100, TimeUnit.MILLISECONDS)
                .until(() -> OptimizationStudioJobTestUtils.findJobHash(redisClient, id), Optional::isPresent)
                .orElseThrow();
        var stored = optimizationResourceClient.get(id, apiKey, workspaceName, 200);
        assertThat((String) jobHash.get("data")).doesNotContain("\"opik_api_key\"");
        assertThat(OptimizationStudioJobTestUtils.jobMessage(jobHash))
                .usingRecursiveComparison()
                .isEqualTo(OptimizationStudioJobMessage.builder()
                        .optimizationId(id)
                        .workspaceId(workspaceId)
                        .workspaceName(workspaceName)
                        .config(studioConfig.toBuilder().opikApiKey(null).build())
                        .projectName(stored.projectName())
                        .build());
        assertThat(stored.status()).isNotEqualTo(OptimizationStatus.ERROR);
    }
}
