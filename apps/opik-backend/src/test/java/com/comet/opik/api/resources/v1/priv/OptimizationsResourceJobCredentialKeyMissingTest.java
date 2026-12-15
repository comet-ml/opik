package com.comet.opik.api.resources.v1.priv;

import com.comet.opik.api.OptimizationStatus;
import com.comet.opik.api.resources.utils.AuthTestUtils;
import com.comet.opik.api.resources.utils.ClientSupportUtils;
import com.comet.opik.api.resources.utils.TestContainersSetupWithMinIO;
import com.comet.opik.api.resources.utils.TestUtils;
import com.comet.opik.api.resources.utils.resources.OptimizationResourceClient;
import com.comet.opik.extensions.DropwizardAppExtensionProvider;
import com.comet.opik.extensions.RegisterApp;
import com.comet.opik.infrastructure.queues.Queue;
import com.comet.opik.podam.PodamFactoryUtils;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.extension.ExtendWith;
import org.redisson.Redisson;
import org.redisson.api.RQueueReactive;
import org.redisson.api.RedissonReactiveClient;
import org.redisson.client.codec.StringCodec;
import org.redisson.config.Config;
import ru.vyarus.dropwizard.guice.test.ClientSupport;
import ru.vyarus.dropwizard.guice.test.jupiter.ext.TestDropwizardAppExtension;
import uk.co.jemos.podam.api.PodamFactory;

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

    private static final String USER = UUID.randomUUID().toString();

    private final TestContainersSetupWithMinIO setup = new TestContainersSetupWithMinIO();

    @RegisterApp
    private final TestDropwizardAppExtension APP = setup.APP;

    private final PodamFactory factory = PodamFactoryUtils.newPodamFactory();

    private OptimizationResourceClient optimizationResourceClient;
    private RQueueReactive<String> queue;

    private final String apiKey = UUID.randomUUID().toString();
    private final String workspaceName = UUID.randomUUID().toString();
    private final String workspaceId = UUID.randomUUID().toString();

    @BeforeAll
    void setUpAll(ClientSupport client) {
        this.optimizationResourceClient = new OptimizationResourceClient(client, TestUtils.getBaseUrl(client),
                factory);
        ClientSupportUtils.config(client);
        AuthTestUtils.mockTargetWorkspace(setup.wireMock.server(), apiKey, workspaceName, workspaceId, USER);

        Config redisConfig = new Config();
        redisConfig.useSingleServer().setAddress(setup.REDIS.getRedisURI()).setDatabase(0);
        RedissonReactiveClient redisClient = Redisson.create(redisConfig).reactive();
        this.queue = redisClient.getQueue("rq:queue:" + Queue.OPTIMIZER_CLOUD, StringCodec.INSTANCE);
    }

    @AfterAll
    void tearDownAll() {
        setup.wireMock.server().stop();
    }

    @Test
    @DisplayName("when the optimization carries an API key, then it fails to start and nothing is queued")
    void whenApiKeyIsSent__thenOptimizationFailsToStart() {
        var optimization = optimizationResourceClient.createPartialOptimization()
                .studioConfig(optimizationResourceClient.createStudioConfig())
                .build();
        Integer initialSize = queue.size().block();

        var id = optimizationResourceClient.create(optimization, apiKey, workspaceName,
                "test-opik-api-key-" + UUID.randomUUID());

        await().atMost(5, TimeUnit.SECONDS)
                .pollInterval(100, TimeUnit.MILLISECONDS)
                .untilAsserted(() -> assertThat(optimizationResourceClient.get(id, apiKey, workspaceName, 200)
                        .status()).isEqualTo(OptimizationStatus.ERROR));
        assertThat(queue.size().block()).isEqualTo(initialSize);
    }

    @Test
    @DisplayName("when the optimization carries no API key, then it is queued")
    void whenNoApiKeyIsSent__thenJobIsQueued() {
        var optimization = optimizationResourceClient.createPartialOptimization()
                .studioConfig(optimizationResourceClient.createStudioConfig())
                .build();
        Integer initialSize = queue.size().block();

        var id = optimizationResourceClient.create(optimization, apiKey, workspaceName);

        await().atMost(5, TimeUnit.SECONDS)
                .pollInterval(100, TimeUnit.MILLISECONDS)
                .untilAsserted(() -> assertThat(queue.size().block()).isGreaterThan(initialSize));
        assertThat(optimizationResourceClient.get(id, apiKey, workspaceName, 200).status())
                .isNotEqualTo(OptimizationStatus.ERROR);
    }
}
