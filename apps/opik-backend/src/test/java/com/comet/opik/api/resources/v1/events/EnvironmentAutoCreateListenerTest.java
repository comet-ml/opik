package com.comet.opik.api.resources.v1.events;

import com.comet.opik.api.Environment;
import com.comet.opik.api.Trace;
import com.comet.opik.api.events.TracesCreated;
import com.comet.opik.api.resources.utils.AuthTestUtils;
import com.comet.opik.api.resources.utils.ClientSupportUtils;
import com.comet.opik.api.resources.utils.MigrationUtils;
import com.comet.opik.api.resources.utils.MySQLContainerUtils;
import com.comet.opik.api.resources.utils.RedisContainerUtils;
import com.comet.opik.api.resources.utils.TestDropwizardAppExtensionUtils;
import com.comet.opik.api.resources.utils.TestUtils;
import com.comet.opik.api.resources.utils.WireMockUtils;
import com.comet.opik.api.resources.utils.resources.EnvironmentsResourceClient;
import com.comet.opik.domain.EnvironmentService;
import com.comet.opik.extensions.DropwizardAppExtensionProvider;
import com.comet.opik.extensions.RegisterApp;
import com.comet.opik.infrastructure.lock.LockService;
import com.comet.opik.podam.PodamFactoryUtils;
import com.google.common.eventbus.AsyncEventBus;
import com.redis.testcontainers.RedisContainer;
import org.apache.commons.lang3.RandomStringUtils;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.extension.ExtendWith;
import org.testcontainers.lifecycle.Startables;
import org.testcontainers.mysql.MySQLContainer;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;
import reactor.core.scheduler.Scheduler;
import reactor.core.scheduler.Schedulers;
import ru.vyarus.dropwizard.guice.test.ClientSupport;
import ru.vyarus.dropwizard.guice.test.jupiter.ext.TestDropwizardAppExtension;
import uk.co.jemos.podam.api.PodamFactory;

import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * OPIK-9508: the listener ran {@code bulkCreate} on {@code boundedElastic}, where it blocked on an insert that needs
 * a thread of the same pool. More batches at once than the pool has threads deadlocked the pool, and with it every
 * span and trace write.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@DisplayName("Environment auto-create listener")
@ExtendWith(DropwizardAppExtensionProvider.class)
class EnvironmentAutoCreateListenerTest {

    private static final String[] IGNORED_FIELDS = {"id", "createdAt", "lastUpdatedAt"};

    private static final String USER = "user-" + RandomStringUtils.secure().nextAlphanumeric(12);

    private final RedisContainer REDIS = RedisContainerUtils.newRedisContainer();
    private final MySQLContainer MYSQL = MySQLContainerUtils.newMySQLContainer();
    private final WireMockUtils.WireMockRuntime wireMock;

    @RegisterApp
    private final TestDropwizardAppExtension APP;

    {
        Startables.deepStart(REDIS, MYSQL).join();

        wireMock = WireMockUtils.startWireMock();

        MigrationUtils.runMysqlDbMigration(MYSQL);

        APP = TestDropwizardAppExtensionUtils.newTestDropwizardAppExtension(MYSQL.getJdbcUrl(), null,
                wireMock.runtimeInfo(), REDIS.getRedisURI());
    }

    private final PodamFactory podamFactory = PodamFactoryUtils.newPodamFactory();

    private EnvironmentsResourceClient environmentsClient;
    private EnvironmentAutoCreateListener listener;
    private LockService lockService;

    @BeforeAll
    void setUpAll(ClientSupport client, EnvironmentAutoCreateListener listener, LockService lockService) {
        ClientSupportUtils.config(client);

        this.environmentsClient = new EnvironmentsResourceClient(client, TestUtils.getBaseUrl(client));
        this.listener = listener;
        this.lockService = lockService;
    }

    @AfterAll
    void tearDownAll() {
        wireMock.server().stop();
    }

    @Test
    @DisplayName("when more batches with a new environment arrive at once than the pool has threads, "
            + "then the pool stays free and the environment is created once")
    void onTracesCreatedWhenBurstExceedsPoolKeepsPoolFree() throws InterruptedException {
        var batches = 100;
        var poolThreads = 8;

        var apiKey = UUID.randomUUID().toString();
        var workspaceName = UUID.randomUUID().toString();
        var workspaceId = UUID.randomUUID().toString();
        AuthTestUtils.mockTargetWorkspace(wireMock.server(), apiKey, workspaceName, workspaceId, USER);

        var environmentName = "env-" + RandomStringUtils.secure().nextAlphanumeric(12);
        var events = IntStream.range(0, batches)
                .mapToObj(batch -> tracesCreated(environmentName, workspaceId))
                .toList();

        // Delivers events as EventModule does: each listener call on its own virtual thread
        var executor = Executors.newVirtualThreadPerTaskExecutor();
        var eventBus = new AsyncEventBus("opik-event-bus", executor);
        eventBus.register(listener);

        // The default pool has 10 threads per core, more than a test can fill on a developer machine
        var schedulers = Schedulers.setFactoryWithSnapshot(new Schedulers.Factory() {
            @Override
            public Scheduler newBoundedElastic(int threadCap, int queuedTaskCap, ThreadFactory threadFactory,
                    int ttlSeconds) {
                return Schedulers.Factory.super.newBoundedElastic(poolThreads, queuedTaskCap, threadFactory,
                        ttlSeconds);
            }
        });
        try {
            events.forEach(eventBus::post);
            executor.shutdown();

            var actualAllBatchesHandled = executor.awaitTermination(30, TimeUnit.SECONDS);
            assertThat(actualAllBatchesHandled).isTrue();

            // In a deadlocked pool no task ever runs, this one included
            var actualPoolFree = Mono.fromCallable(() -> true)
                    .subscribeOn(Schedulers.boundedElastic())
                    .timeout(Duration.ofSeconds(5), Mono.just(false))
                    .block();
            assertThat(actualPoolFree).isTrue();
        } finally {
            Schedulers.resetFrom(schedulers);
            executor.shutdownNow();
        }

        var expectedEnvironment = autoCreatedEnvironment(environmentName);
        var actualEnvironments = findEnvironments(apiKey, workspaceName);

        assertThat(actualEnvironments)
                .usingRecursiveFieldByFieldElementComparatorIgnoringFields(IGNORED_FIELDS)
                .containsExactly(expectedEnvironment);
    }

    @Test
    @DisplayName("when every environment of a batch exists, then the batch doesn't wait for the create lock")
    void onTracesCreatedWhenEnvironmentExistsSkipsCreateLock() throws Exception {
        var apiKey = UUID.randomUUID().toString();
        var workspaceName = UUID.randomUUID().toString();
        var workspaceId = UUID.randomUUID().toString();
        AuthTestUtils.mockTargetWorkspace(wireMock.server(), apiKey, workspaceName, workspaceId, USER);

        var existingName = "env-" + RandomStringUtils.secure().nextAlphanumeric(12);
        environmentsClient.createEnvironment(Environment.builder().name(existingName).build(), apiKey, workspaceName);
        var newName = "env-" + RandomStringUtils.secure().nextAlphanumeric(12);

        // The lock name is the service's own. The batch with a new name below proves it is the right one: it waits
        var createLock = new LockService.Lock(workspaceId, "environment_create");
        var lockHeld = new CountDownLatch(1);
        var releaseLock = Sinks.<Void>empty();
        var lockHolder = lockService.executeWithLockCustomExpire(createLock,
                Mono.fromRunnable(lockHeld::countDown).then(releaseLock.asMono()), Duration.ofMinutes(1))
                .subscribe();
        var executor = Executors.newVirtualThreadPerTaskExecutor();
        try {
            assertThat(lockHeld.await(5, TimeUnit.SECONDS)).isTrue();

            var existingNameBatch = executor
                    .submit(() -> listener.onTracesCreated(tracesCreated(existingName, workspaceId)));
            var newNameBatch = executor.submit(() -> listener.onTracesCreated(tracesCreated(newName, workspaceId)));

            existingNameBatch.get(5, TimeUnit.SECONDS);
            assertThatThrownBy(() -> newNameBatch.get(1, TimeUnit.SECONDS))
                    .isExactlyInstanceOf(TimeoutException.class);

            releaseLock.tryEmitEmpty();
            newNameBatch.get(5, TimeUnit.SECONDS);
        } finally {
            lockHolder.dispose();
            executor.shutdownNow();
        }

        var expectedEnvironments = List.of(autoCreatedEnvironment(existingName), autoCreatedEnvironment(newName));
        var actualEnvironments = findEnvironments(apiKey, workspaceName);

        assertThat(actualEnvironments)
                .usingRecursiveFieldByFieldElementComparatorIgnoringFields(IGNORED_FIELDS)
                .containsExactlyInAnyOrderElementsOf(expectedEnvironments);
    }

    private TracesCreated tracesCreated(String environmentName, String workspaceId) {
        var trace = podamFactory.manufacturePojo(Trace.class).toBuilder()
                .environment(environmentName)
                .build();
        return new TracesCreated(List.of(trace), workspaceId, USER);
    }

    /** What the registry holds for a name nobody configured: a palette color, the first position, no description. */
    private Environment autoCreatedEnvironment(String name) {
        return Environment.builder()
                .name(name)
                .color(EnvironmentService.pickAutoColor(name))
                .position(0)
                .createdBy(USER)
                .lastUpdatedBy(USER)
                .build();
    }

    private List<Environment> findEnvironments(String apiKey, String workspaceName) {
        try (var response = environmentsClient.callFind(apiKey, workspaceName)) {
            return response.readEntity(Environment.EnvironmentPage.class).content();
        }
    }
}
