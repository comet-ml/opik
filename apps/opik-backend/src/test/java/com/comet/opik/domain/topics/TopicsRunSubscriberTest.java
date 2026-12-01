package com.comet.opik.domain.topics;

import com.comet.opik.TestConfigUtils;
import com.comet.opik.api.resources.utils.ClickHouseContainerUtils;
import com.comet.opik.api.resources.utils.LogCaptureUtils;
import com.comet.opik.api.resources.utils.MigrationUtils;
import com.comet.opik.api.resources.utils.MySQLContainerUtils;
import com.comet.opik.api.resources.utils.PostCutoverTraces;
import com.comet.opik.api.resources.utils.RedisContainerUtils;
import com.comet.opik.api.resources.utils.TestDropwizardAppExtensionUtils;
import com.comet.opik.api.resources.utils.TestDropwizardAppExtensionUtils.AppContextConfig;
import com.comet.opik.api.resources.utils.TestDropwizardAppExtensionUtils.CustomConfig;
import com.comet.opik.domain.topics.TopicProject.RunError;
import com.comet.opik.extensions.DropwizardAppExtensionProvider;
import com.comet.opik.extensions.RegisterApp;
import com.comet.opik.infrastructure.OpikConfiguration;
import com.comet.opik.infrastructure.db.TransactionTemplateAsync;
import com.comet.opik.infrastructure.lock.LockService;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.junit5.WireMockRuntimeInfo;
import com.redis.testcontainers.RedisContainer;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.extension.ExtendWith;
import org.redisson.api.RedissonReactiveClient;
import org.testcontainers.clickhouse.ClickHouseContainer;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.Network;
import org.testcontainers.lifecycle.Startables;
import org.testcontainers.mysql.MySQLContainer;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;
import ru.vyarus.dropwizard.guice.test.ClientSupport;
import ru.vyarus.dropwizard.guice.test.jupiter.ext.TestDropwizardAppExtension;
import ru.vyarus.dropwizard.guice.test.jupiter.param.Jit;
import ru.vyarus.guicey.jdbi3.tx.TransactionTemplate;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static com.comet.opik.api.resources.utils.ClickHouseContainerUtils.DATABASE_NAME;
import static com.comet.opik.domain.topics.TopicsRunsTestSupport.WAIT;
import static com.comet.opik.domain.topics.TopicsRunsTestSupport.tomorrow;
import static com.comet.opik.domain.topics.TopicsRunsTestSupport.tomorrowStart;
import static com.comet.opik.domain.topics.TopicsTestData.GENERATE_PATH;
import static com.comet.opik.infrastructure.db.TransactionTemplateAsync.WRITE;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The run subscriber's heartbeat and stop against real MySQL, ClickHouse and Redis, with opik-inference's
 * {@code /v1/generate} stubbed in WireMock, in the faults no entry point can produce: the CPU threads held busy, a
 * row changed under a run's heartbeat, and a pod stopped mid-run, made with subscribers of the test's own on a stream
 * of their own. The error under the stream's {@code onErrorContinue} is driven on mocks.
 */
@DisplayName("topics run subscriber")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(DropwizardAppExtensionProvider.class)
class TopicsRunSubscriberTest {

    private static final TopicsFixture FIXTURE = TopicsFixture.load();

    private final RedisContainer redis = RedisContainerUtils.newRedisContainer();
    private final MySQLContainer mysql = MySQLContainerUtils.newMySQLContainer(false);
    private final Network network = Network.newNetwork();
    private final GenericContainer<?> zookeeper = ClickHouseContainerUtils.newZookeeperContainer(false, network);
    private final ClickHouseContainer clickHouse = ClickHouseContainerUtils.newClickHouseContainer(false, network,
            zookeeper);
    private final WireMockServer wireMock;

    @RegisterApp
    private final TestDropwizardAppExtension app;

    {
        Startables.deepStart(redis, mysql, zookeeper, clickHouse).join();
        wireMock = new WireMockServer(wireMockConfig().dynamicPort());
        wireMock.start();
        MigrationUtils.runMysqlDbMigration(mysql);
        PostCutoverTraces.migrate(clickHouse);

        app = TestDropwizardAppExtensionUtils.newTestDropwizardAppExtension(AppContextConfig.builder()
                .jdbcUrl(mysql.getJdbcUrl())
                .databaseAnalyticsFactory(ClickHouseContainerUtils.newDatabaseAnalyticsFactory(clickHouse,
                        DATABASE_NAME))
                .runtimeInfo(new WireMockRuntimeInfo(wireMock))
                .redisUrl(redis.getRedisURI())
                .customConfigs(List.of(
                        new CustomConfig("databaseAnalyticsDataModel.traceColumnsNonNullable", "true"),
                        new CustomConfig("databaseAnalyticsDataModel.tracesDistributedWrapEnabled", "true"),
                        new CustomConfig("aiLabels.enabled", "true"),
                        new CustomConfig("inference.url", wireMock.baseUrl()),
                        new CustomConfig("inference.credential", "test-credential"),
                        new CustomConfig("aiLabels.tickInterval", "1h"),
                        new CustomConfig("aiLabels.healthInterval", "1h"),
                        new CustomConfig("topics.enabled", "true"),
                        new CustomConfig("topics.vectors.tickInterval", "1h"),
                        new CustomConfig("topics.runs.planInterval", "1h"),
                        new CustomConfig("topics.runs.poolingInterval", "200ms"),
                        new CustomConfig("topics.runs.longPollingDuration", "200ms"),
                        new CustomConfig("topics.runs.heartbeatInterval", "1s"),
                        new CustomConfig("topics.arrival.timeout", "1s"),
                        new CustomConfig("topics.arrival.minStepTime", "100ms"),
                        new CustomConfig("topics.runs.abandonGrace", "5s")))
                .build());
    }

    private OpikConfiguration opikConfig;
    private TransactionTemplate template;
    private TopicsRunPlanner planner;
    private TopicRunStore store;
    private TopicsTestData data;
    private TopicsRunsTestSupport support;

    @BeforeAll
    void beforeAll(ClientSupport client, OpikConfiguration opikConfig, TransactionTemplate template,
            TransactionTemplateAsync clickHouseTemplate, LockService lockService, @Jit TopicsRunPlanner planner,
            @Jit TopicVectorsDAO vectorsDAO, @Jit TopicRunStore store) {
        this.opikConfig = opikConfig;
        this.template = template;
        this.planner = planner;
        this.store = store;
        this.data = new TopicsTestData(template, clickHouseTemplate, vectorsDAO, FIXTURE.traces());
        this.support = new TopicsRunsTestSupport(opikConfig, template, data, client, wireMock, lockService);
    }

    @AfterAll
    void afterAll() {
        wireMock.stop();
        clickHouse.stop();
        zookeeper.stop();
        mysql.stop();
        network.close();
    }

    @BeforeEach
    void setUp() {
        support.failRunsInFlight();
        opikConfig.getTopics().setEnabledWorkspaces("");
        wireMock.resetAll();
        wireMock.stubFor(post(urlEqualTo(GENERATE_PATH)).willReturn(TopicsTestData.answer(FIXTURE.discoveryAnswer(),
                0)));
    }

    @Test
    @DisplayName("an error thrown in a map of the run, under the stream's onErrorContinue, fails the row internal at "
            + "once and logs no error message")
    void errorInARunFailsItAtOnce() {
        var store = mock(TopicRunStore.class);
        var labelService = mock(TopicWindowLabelService.class);
        var planner = mock(TopicsRunPlanner.class);
        var subscriber = new TopicsRunSubscriber(TestConfigUtils.loadConfigTest().getTopics(),
                mock(RedissonReactiveClient.class), store, mock(TopicsRunService.class), labelService,
                planner, mock(TopicsRunPublisher.class));
        var message = TopicsRunMessage.builder().runId(TopicsTestData.newId()).workspaceId("workspace")
                .projectId(TopicsTestData.newId()).mode(TopicProject.RunMode.LABELS).build();
        var workspace = new TopicsMetrics.Workspace("workspace", "name");
        var secret = "SECRET-" + UUID.randomUUID();
        when(store.claim(eq(message), any())).thenReturn(Mono.just(true));
        when(store.resolveWorkspace("workspace")).thenReturn(Mono.just(workspace));
        when(store.heartbeat(message)).thenReturn(Mono.just(true));
        when(store.endCancelled(any(), any(), any())).thenReturn(Mono.empty());
        when(store.fail(message.runId(), workspace, message.projectId(), RunError.INTERNAL))
                .thenReturn(Mono.just(true));
        when(labelService.labelWindow(eq(message.projectId()), any(), eq(LabelTrigger.RESUME)))
                .thenReturn(Mono.just(LabelPassOutcome.COMPLETE).map(outcome -> {
                    throw new IllegalStateException(secret);
                }));
        when(planner.planAfterRun()).thenReturn(Mono.empty());
        var dropped = new ArrayList<Object>();

        // As BaseRedisSubscriber runs it: in a flatMap, under onErrorContinue.
        var logs = LogCaptureUtils.logEventsOf(() -> Flux.just(message)
                .flatMap(subscriber::processEvent)
                .onErrorContinue((error, element) -> dropped.add(element))
                .blockLast());

        verify(store).fail(message.runId(), workspace, message.projectId(), RunError.INTERNAL);
        verify(planner).planAfterRun();
        assertThat(dropped).isEmpty();
        assertThat(logs).noneMatch(line -> line.contains(secret));
        assertThat(logs).anyMatch(line -> line.startsWith("Topics run '%s' failed, project '%s', mode 'labels', "
                .formatted(message.runId(), message.projectId()) + "code 'internal', marked 'true', errors "
                + "'[java.lang.IllegalStateException]'"));
    }

    @Test
    @DisplayName("a run whose CPU steps wait behind busy parallel() threads for twice topics.runs.abandonGrace keeps "
            + "its heartbeat: the plans meanwhile do not record it abandoned, and it saves once the threads are free")
    void heartbeatWhileTheCpuThreadsAreBusy() throws InterruptedException {
        var workspaceId = support.enabledWorkspace();
        var projectId = TopicsTestData.newId();
        data.seed(workspaceId, projectId, 0, FIXTURE.size(), tomorrowStart());
        var abandonGrace = opikConfig.getTopics().getRuns().getAbandonGrace().toJavaDuration();
        var release = new CountDownLatch(1);
        // One task per parallel() thread: the scheduler hands its tasks to its threads in turn.
        var held = new CountDownLatch(Schedulers.DEFAULT_POOL_SIZE);
        for (int i = 0; i < Schedulers.DEFAULT_POOL_SIZE; i++) {
            Schedulers.parallel().schedule(() -> {
                held.countDown();
                try {
                    release.await();
                } catch (InterruptedException exception) {
                    Thread.currentThread().interrupt();
                }
            });
        }
        try {
            assertThat(held.await(10, TimeUnit.SECONDS)).isTrue();
            assertThat(planner.plan(Instant.now()).block()).isEqualTo(1);
            Awaitility.await().atMost(WAIT).untilAsserted(() -> assertThat(data.topicProject(projectId).runStatus())
                    .isEqualTo(TopicProject.RunStatus.RUNNING));
            var started = data.topicProject(projectId).runStartedAt();
            // A plan every second, as the leader's would settle the run.
            var heldUntil = Instant.now().plus(abandonGrace.multipliedBy(2));
            while (Instant.now().isBefore(heldUntil)) {
                planner.plan(Instant.now()).block();
                Thread.sleep(1_000);
            }
            var running = data.topicProject(projectId);
            assertThat(running.runStatus()).isEqualTo(TopicProject.RunStatus.RUNNING);
            assertThat(running.heartbeatAt()).isAfter(started.plus(abandonGrace));
        } finally {
            release.countDown();
        }
        support.awaitSaved(projectId);
        assertThat(data.topicProject(projectId).failedRuns()).isZero();
    }

    @Test
    @DisplayName("a heartbeat keeps a run going after the run saved its row, so the trace_topics insert and the "
            + "labels run after the save are not cut off; a cancelled run's heartbeat stops it")
    void heartbeatAfterTheSave() {
        var workspaceId = support.enabledWorkspace();
        var saved = TopicsTestData.newId();
        var cancelled = TopicsTestData.newId();
        var savedRun = TopicsTestData.newId();
        var cancelledRun = TopicsTestData.newId();
        var now = Instant.now();
        template.inTransaction(WRITE, handle -> {
            var dao = handle.attach(TopicProjectDAO.class);
            TopicsTestData.startRun(dao, workspaceId, saved, savedRun, TopicProject.RunMode.DISCOVERY, now);
            TopicsTestData.startRun(dao, workspaceId, cancelled, cancelledRun, TopicProject.RunMode.DISCOVERY, now);
            dao.cancel(workspaceId, cancelled, cancelledRun, TopicProject.CancelReason.PROJECT_DELETED);
            return dao.markSaved(workspaceId, saved, savedRun, now);
        });

        assertThat(store.heartbeat(message(workspaceId, saved, savedRun)).block()).isTrue();
        assertThat(store.heartbeat(message(workspaceId, cancelled, cancelledRun)).block()).isFalse();
        assertThat(store.heartbeat(message(workspaceId, saved, TopicsTestData.newId())).block()).isFalse();
    }

    @Test
    @DisplayName("a pod that stops mid-run puts the run back to queued, with its run id, and counts no failure; it "
            + "publishes the run again, so another pod runs it without waiting for republishAfter")
    void stopMidRunRequeues(RedissonReactiveClient redisson, @Jit TopicsRunService runService,
            @Jit TopicWindowLabelService labelService) {
        var workspaceId = support.enabledWorkspace();
        var projectId = TopicsTestData.newId();
        data.seed(workspaceId, projectId, 0, FIXTURE.size(), tomorrowStart());
        // The model answers after the stop: the run is mid-call when its pod stops.
        wireMock.stubFor(post(urlEqualTo(GENERATE_PATH)).willReturn(TopicsTestData.answer(FIXTURE.discoveryAnswer(),
                60_000)));
        // A pod of its own, on a stream of its own, so the app's subscriber does not take the run.
        var runs = spy(opikConfig.getTopics().getRuns());
        doReturn("topics-runs-stop-" + UUID.randomUUID()).when(runs).getStreamName();
        var config = spy(opikConfig.getTopics());
        doReturn(runs).when(config).getRuns();
        var publisher = new TopicsRunPublisher(redisson, config);
        var pod = new TopicsRunSubscriber(config, redisson, store, runService, labelService, planner, publisher);
        var other = new TopicsRunSubscriber(config, redisson, store, runService, labelService, planner, publisher);
        pod.start();
        try {
            var runId = store.queue(workspaceId, projectId, TopicProject.RunMode.DISCOVERY).block();
            publisher.publish(TopicsRunMessage.builder().runId(runId)
                    .workspaceId(workspaceId).projectId(projectId).mode(TopicProject.RunMode.DISCOVERY)
                    .night(tomorrow()).windowTraces(FIXTURE.size()).build()).block();
            Awaitility.await().atMost(WAIT).untilAsserted(() -> assertThat(wireMock.findAll(
                    postRequestedFor(urlEqualTo(GENERATE_PATH)))).isNotEmpty());
            assertThat(data.topicProject(projectId).runStatus()).isEqualTo(TopicProject.RunStatus.RUNNING);

            pod.stop();

            support.assertProject(projectId, TopicProject.builder().workspaceId(workspaceId).projectId(projectId)
                    .runId(runId).runMode(TopicProject.RunMode.DISCOVERY).runStatus(TopicProject.RunStatus.QUEUED)
                    .build());

            // The pod that starts next takes the message published at the stop, well before republishAfter.
            wireMock.resetAll();
            wireMock.stubFor(post(urlEqualTo(GENERATE_PATH)).willReturn(TopicsTestData.answer(
                    FIXTURE.discoveryAnswer(), 0)));
            other.start();
            assertThat(support.awaitSaved(projectId)).isEqualTo(runId);
        } finally {
            pod.stop();
            other.stop();
        }
    }

    private static TopicsRunMessage message(String workspaceId, UUID projectId, UUID runId) {
        return TopicsRunMessage.builder().runId(runId).workspaceId(workspaceId).projectId(projectId)
                .mode(TopicProject.RunMode.DISCOVERY).windowTraces(0).build();
    }
}
