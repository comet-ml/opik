package com.comet.opik.domain.topics;

import com.comet.opik.api.resources.utils.ClickHouseContainerUtils;
import com.comet.opik.api.resources.utils.MigrationUtils;
import com.comet.opik.api.resources.utils.MySQLContainerUtils;
import com.comet.opik.api.resources.utils.PostCutoverTraces;
import com.comet.opik.api.resources.utils.RedisContainerUtils;
import com.comet.opik.api.resources.utils.TestDropwizardAppExtensionUtils;
import com.comet.opik.api.resources.utils.TestDropwizardAppExtensionUtils.AppContextConfig;
import com.comet.opik.api.resources.utils.TestDropwizardAppExtensionUtils.CustomConfig;
import com.comet.opik.extensions.DropwizardAppExtensionProvider;
import com.comet.opik.extensions.RegisterApp;
import com.comet.opik.infrastructure.OpikConfiguration;
import com.comet.opik.infrastructure.db.TransactionTemplateAsync;
import com.comet.opik.infrastructure.lock.LockService;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.junit5.WireMockRuntimeInfo;
import com.redis.testcontainers.RedisContainer;
import jakarta.ws.rs.ServiceUnavailableException;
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
import reactor.core.publisher.Mono;
import ru.vyarus.dropwizard.guice.test.ClientSupport;
import ru.vyarus.dropwizard.guice.test.jupiter.ext.TestDropwizardAppExtension;
import ru.vyarus.dropwizard.guice.test.jupiter.param.Jit;
import ru.vyarus.guicey.jdbi3.tx.TransactionTemplate;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.function.Function;

import static com.comet.opik.api.resources.utils.ClickHouseContainerUtils.DATABASE_NAME;
import static com.comet.opik.domain.topics.TopicsRunsTestSupport.tomorrow;
import static com.comet.opik.domain.topics.TopicsRunsTestSupport.tomorrowStart;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

/**
 * The planner's runs by hand and its reconciler against real MySQL, ClickHouse and Redis, in the races no entry point
 * can produce: a publish that fails after another pod claimed, requeued or cancelled the run, made with a planner whose
 * publisher fails on cue, and a stale nightly update reconciled on a day the schedule did not fire.
 */
@DisplayName("topics run planner")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(DropwizardAppExtensionProvider.class)
class TopicsRunPlannerTest {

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
    private TopicRunStore store;
    private TopicsNightPass nightPass;
    private TopicsTestData data;
    private TopicsRunsTestSupport support;

    @BeforeAll
    void beforeAll(ClientSupport client, OpikConfiguration opikConfig, TransactionTemplate template,
            TransactionTemplateAsync clickHouseTemplate, LockService lockService, @Jit TopicVectorsDAO vectorsDAO,
            @Jit TopicRunStore store, @Jit TopicsNightPass nightPass) {
        this.opikConfig = opikConfig;
        this.template = template;
        this.store = store;
        this.nightPass = nightPass;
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
    }

    @Test
    @DisplayName("a run by hand whose publish fails after a pod claimed it and then stopped is reported as started, "
            + "and stays queued for another pod")
    void runByHandClaimedThenRequeuedDuringAFailedPublish(RedissonReactiveClient redisson,
            @Jit TopicWorkspaceService workspaceService, @Jit TopicsRunReconciler reconciler,
            @Jit TopicsDiscoveryCandidates candidates) {
        var workspaceId = support.enabledWorkspace();
        var projectId = TopicsTestData.newId();
        data.seed(workspaceId, projectId, 0, FIXTURE.size(), tomorrowStart());
        // The stream took the run and a pod claimed it, then that pod stopped, before the publish call failed.
        var planner = plannerWithFailingPublish(redisson, workspaceService, reconciler, candidates,
                message -> store.claim(message, Instant.now().plus(Duration.ofMinutes(30)))
                        .then(store.requeue(message)).then());

        var runId = planner.runByHand(workspaceId, projectId, tomorrow(), true).block();

        support.assertProject(projectId, TopicProject.builder().workspaceId(workspaceId).projectId(projectId)
                .runId(runId).runMode(TopicProject.RunMode.DISCOVERY).runStatus(TopicProject.RunStatus.QUEUED)
                .build());
        assertThat(data.topicProject(projectId).runStartedAt()).isNotNull();
    }

    @Test
    @DisplayName("a run by hand whose publish fails before any pod saw it is dropped as cancelled, not counted, and the "
            + "caller gets an error")
    void runByHandUnpublishedIsDropped(RedissonReactiveClient redisson, @Jit TopicWorkspaceService workspaceService,
            @Jit TopicsRunReconciler reconciler, @Jit TopicsDiscoveryCandidates candidates) {
        var workspaceId = support.enabledWorkspace();
        var projectId = TopicsTestData.newId();
        data.seed(workspaceId, projectId, 0, FIXTURE.size(), tomorrowStart());
        var planner = plannerWithFailingPublish(redisson, workspaceService, reconciler, candidates,
                message -> Mono.empty());

        assertThatThrownBy(() -> planner.runByHand(workspaceId, projectId, tomorrow(), true).block())
                .isInstanceOf(ServiceUnavailableException.class);

        support.assertProject(projectId, TopicProject.builder().workspaceId(workspaceId).projectId(projectId)
                .runId(data.topicProject(projectId).runId()).runMode(TopicProject.RunMode.DISCOVERY)
                .runStatus(TopicProject.RunStatus.FAILED).runErrorCode(TopicProject.RunError.CANCELLED).build());
    }

    @Test
    @DisplayName("a run by hand cancelled while queued, during its failed publish, gives the caller an error and stays "
            + "cancelled")
    void runByHandCancelledDuringAFailedPublish(RedissonReactiveClient redisson,
            @Jit TopicWorkspaceService workspaceService, @Jit TopicsRunReconciler reconciler,
            @Jit TopicsDiscoveryCandidates candidates) {
        var workspaceId = support.enabledWorkspace();
        var projectId = TopicsTestData.newId();
        data.seed(workspaceId, projectId, 0, FIXTURE.size(), tomorrowStart());
        // The planner of another pod dropped the queued run, its project deleted, before the publish call failed.
        var planner = plannerWithFailingPublish(redisson, workspaceService, reconciler, candidates,
                message -> store.dropQueued(message.workspaceId(), message.projectId(), message.runId(),
                        TopicProject.CancelReason.PROJECT_DELETED).then());

        assertThatThrownBy(() -> planner.runByHand(workspaceId, projectId, tomorrow(), true).block())
                .isInstanceOf(ServiceUnavailableException.class);

        support.assertProject(projectId, TopicProject.builder().workspaceId(workspaceId).projectId(projectId)
                .runId(data.topicProject(projectId).runId()).runMode(TopicProject.RunMode.DISCOVERY)
                .runStatus(TopicProject.RunStatus.FAILED).runErrorCode(TopicProject.RunError.CANCELLED)
                .cancelReason(TopicProject.CancelReason.PROJECT_DELETED).build());
    }

    @Test
    @DisplayName("a stale queued nightly update on a day the schedule did not fire is dropped, not published again")
    void staleNightlyUpdateWithNoCurrentNightIsDropped(@Jit TopicsRunReconciler reconciler) {
        var workspaceId = support.enabledWorkspace();
        var projectId = TopicsTestData.newId();
        data.seed(workspaceId, projectId, 0, FIXTURE.size(), tomorrowStart());
        data.savedList(workspaceId, projectId, tomorrowStart().minus(Duration.ofDays(1)), FIXTURE.size());
        var runId = store.queue(workspaceId, projectId, TopicProject.RunMode.UPDATE).block();
        var nightly = opikConfig.getTopics().getNightly();
        var schedule = nightly.getSchedule();
        // Only the weekday after tomorrow: neither today nor yesterday is a night.
        nightly.setSchedule("0 0 2 ? * " + LocalDate.now(ZoneOffset.UTC).plusDays(2).getDayOfWeek().name()
                .substring(0, 3));
        try {
            var later = Instant.now().plus(opikConfig.getTopics().getRuns().getRepublishAfter().toJavaDuration())
                    .plusSeconds(60);
            var inFlight = reconciler.reconcile(store.findInFlight().block(), List.of(workspaceId), tomorrow(), later)
                    .block();

            assertThat(inFlight).extracting(InFlightRun::runId).doesNotContain(runId);
        } finally {
            nightly.setSchedule(schedule);
        }
        assertThat(data.topicProject(projectId)).satisfies(project -> {
            assertThat(project.runId()).isEqualTo(runId);
            assertThat(project.runStatus()).isEqualTo(TopicProject.RunStatus.FAILED);
            assertThat(project.cancelReason()).isEqualTo(TopicProject.CancelReason.DEADLINE);
        });
    }

    /** The app's planner with a publisher that does {@code meanwhile}, then fails as a publish timeout does. */
    private TopicsRunPlanner plannerWithFailingPublish(RedissonReactiveClient redisson,
            TopicWorkspaceService workspaceService, TopicsRunReconciler reconciler,
            TopicsDiscoveryCandidates candidates, Function<TopicsRunMessage, Mono<Void>> meanwhile) {
        var config = opikConfig.getTopics();
        var publisher = new TopicsRunPublisher(redisson, config) {
            @Override
            Mono<Void> publish(TopicsRunMessage message) {
                return meanwhile.apply(message).then(Mono.error(new IllegalStateException("publish timed out")));
            }
        };
        return new TopicsRunPlanner(config, template, workspaceService, store, reconciler, candidates, publisher,
                new TopicsBackfillGate(config), nightPass, mock(LockService.class));
    }
}
