package com.comet.opik.api.resources.v1.jobs;

import com.comet.opik.TestConfigUtils;
import com.comet.opik.api.resources.utils.AuthTestUtils;
import com.comet.opik.api.resources.utils.ClickHouseContainerUtils;
import com.comet.opik.api.resources.utils.ConfigOverrides;
import com.comet.opik.api.resources.utils.LogCaptureUtils;
import com.comet.opik.api.resources.utils.MySQLContainerUtils;
import com.comet.opik.api.resources.utils.PostCutoverTraces;
import com.comet.opik.api.resources.utils.RedisContainerUtils;
import com.comet.opik.api.resources.utils.TestDropwizardAppExtensionUtils;
import com.comet.opik.api.resources.utils.TestDropwizardAppExtensionUtils.AppContextConfig;
import com.comet.opik.api.resources.utils.TestDropwizardAppExtensionUtils.CustomConfig;
import com.comet.opik.api.resources.utils.TestUtils;
import com.comet.opik.api.resources.utils.resources.ProjectResourceClient;
import com.comet.opik.domain.topics.PrototypeVectors;
import com.comet.opik.domain.topics.Topic;
import com.comet.opik.domain.topics.TopicAlgorithm;
import com.comet.opik.domain.topics.TopicDAO;
import com.comet.opik.domain.topics.TopicEmbedding;
import com.comet.opik.domain.topics.TopicProject;
import com.comet.opik.domain.topics.TopicProjectDAO;
import com.comet.opik.domain.topics.TopicVectorsDAO;
import com.comet.opik.domain.topics.TopicWindowDAO;
import com.comet.opik.domain.topics.TopicsFixture;
import com.comet.opik.domain.topics.TopicsMetricsReader;
import com.comet.opik.domain.topics.TopicsNightlyFixture;
import com.comet.opik.domain.topics.TopicsRunPlanner;
import com.comet.opik.domain.topics.TopicsRunsTestSupport;
import com.comet.opik.domain.topics.TopicsTestContainers;
import com.comet.opik.domain.topics.TopicsTestData;
import com.comet.opik.domain.topics.TraceTopic;
import com.comet.opik.domain.topics.TraceTopicsDAO;
import com.comet.opik.extensions.DropwizardAppExtensionProvider;
import com.comet.opik.extensions.RegisterApp;
import com.comet.opik.infrastructure.OpikConfiguration;
import com.comet.opik.infrastructure.TopicsStage;
import com.comet.opik.infrastructure.auth.RequestContext;
import com.comet.opik.infrastructure.bi.BiEvent;
import com.comet.opik.infrastructure.db.TransactionTemplateAsync;
import com.comet.opik.infrastructure.inference.InferenceJson;
import com.comet.opik.infrastructure.lock.LockService;
import com.comet.opik.infrastructure.lock.LockService.Lock;
import com.comet.opik.podam.PodamFactoryUtils;
import com.comet.opik.utils.JsonUtils;
import com.comet.opik.utils.Offload;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder;
import com.github.tomakehurst.wiremock.extension.ResponseTransformerV2;
import com.github.tomakehurst.wiremock.http.Response;
import com.github.tomakehurst.wiremock.junit5.WireMockRuntimeInfo;
import com.github.tomakehurst.wiremock.stubbing.ServeEvent;
import com.redis.testcontainers.RedisContainer;
import io.dropwizard.jobs.GuiceJobManager;
import io.opentelemetry.sdk.testing.exporter.InMemoryMetricReader;
import org.apache.commons.lang3.RandomStringUtils;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.extension.ExtendWith;
import org.quartz.JobKey;
import org.quartz.SchedulerException;
import org.quartz.SimpleTrigger;
import org.quartz.Trigger;
import org.quartz.impl.matchers.GroupMatcher;
import org.testcontainers.clickhouse.ClickHouseContainer;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.Network;
import org.testcontainers.mysql.MySQLContainer;
import reactor.core.publisher.Flux;
import ru.vyarus.dropwizard.guice.test.ClientSupport;
import ru.vyarus.dropwizard.guice.test.jupiter.ext.TestDropwizardAppExtension;
import ru.vyarus.dropwizard.guice.test.jupiter.param.Jit;
import ru.vyarus.guicey.jdbi3.tx.TransactionTemplate;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static com.comet.opik.api.resources.utils.ClickHouseContainerUtils.DATABASE_NAME;
import static com.comet.opik.domain.topics.TopicsMetricsReader.sum;
import static com.comet.opik.domain.topics.TopicsRunsTestSupport.WAIT;
import static com.comet.opik.domain.topics.TopicsRunsTestSupport.assertConflict;
import static com.comet.opik.domain.topics.TopicsRunsTestSupport.tomorrow;
import static com.comet.opik.domain.topics.TopicsRunsTestSupport.tomorrowStart;
import static com.comet.opik.domain.topics.TopicsTestData.GENERATE_PATH;
import static com.comet.opik.infrastructure.db.TransactionTemplateAsync.WRITE;
import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.matching;
import static com.github.tomakehurst.wiremock.client.WireMock.matchingJsonPath;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

/**
 * The discovery job and the project delete against real ClickHouse, MySQL and Redis, with opik-inference's
 * {@code /v1/generate} stubbed in WireMock: a fire plans the runs ({@link TopicsRunPlanner#plan}), and the app's pods
 * run them from the stream. Tests seed {@code topic_vectors} with the fixture's traces moved to end at tomorrow's
 * start, the plan's window end. The scheduled job fires at startup, before any workspace is opted in, which holds its
 * plan and sweep locks; a test that fires the job frees the lock it needs first.
 */
@DisplayName("topics discovery job")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(DropwizardAppExtensionProvider.class)
class TopicsDiscoveryJobTest {

    private static final TopicsFixture FIXTURE = TopicsFixture.load();
    private static final int SMALL = 50;
    /**
     * topics.run.minVectors in config-test.yml: enough to plan a project, for the runs that fail at their first LLM
     * call.
     */
    private static final int MIN_VECTORS = 100;
    private static final Lock PLAN_LOCK = new Lock("topics:discovery:plan");

    private static final TopicsNightlyFixture NIGHTLY = TopicsNightlyFixture.load();
    private static final String NEW_THEME = RandomStringUtils.secure().nextAlphanumeric(20);
    private static final String NEW_THEME_DEFINITION = RandomStringUtils.secure().nextAlphanumeric(40);
    /** A run's own ids and times, and its prototypes: new on every run. */
    private static final String[] RUN_FIELDS = {"runId", "listRunId", "otherVectors", "labelsFingerprint",
            "lastSuccessAt", "runStartedAt", "runFinishedAt", "runQueuedAt", "deadlineAt", "heartbeatAt"};
    /** A {@code /v1/generate} body, read as the map it is on the wire. */
    private static final TypeReference<Map<String, Object>> GENERATE_BODY = new TypeReference<>() {
    };

    /** Where the app sends its product analytics events. */
    private static final String EVENTS_PATH = "/v1/notify/event";

    private final InMemoryMetricReader metricReader = InMemoryMetricReader.create();
    private final RedisContainer redis = RedisContainerUtils.newRedisContainer();
    private final MySQLContainer mysql = MySQLContainerUtils.newMySQLContainer(false);
    private final Network network = Network.newNetwork();
    private final GenericContainer<?> zookeeper = ClickHouseContainerUtils.newZookeeperContainer(false, network);
    private final ClickHouseContainer clickHouse = ClickHouseContainerUtils.newClickHouseContainer(false, network,
            zookeeper);
    private final HeldAnswer heldAnswer = new HeldAnswer();
    private final WireMockServer wireMock;

    @RegisterApp
    private final TestDropwizardAppExtension app;

    {
        wireMock = new WireMockServer(wireMockConfig().dynamicPort().extensions(heldAnswer));
        wireMock.start();
        TopicsTestContainers.startAndMigrate(redis, mysql, clickHouse, PostCutoverTraces::migrate);

        app = TestDropwizardAppExtensionUtils.newTestDropwizardAppExtension(AppContextConfig.builder()
                .jdbcUrl(mysql.getJdbcUrl())
                .databaseAnalyticsFactory(ClickHouseContainerUtils.newDatabaseAnalyticsFactory(clickHouse,
                        DATABASE_NAME))
                .runtimeInfo(new WireMockRuntimeInfo(wireMock))
                .redisUrl(redis.getRedisURI())
                .modules(List.of(TopicsMetricsReader.module(metricReader)))
                .usageReportEnabled(true)
                .usageReportUrl(wireMock.baseUrl() + EVENTS_PATH)
                .customConfigs(List.of(
                        new CustomConfig("databaseAnalyticsDataModel.traceColumnsNonNullable", "true"),
                        // A short async-insert busy window: each small insert would otherwise wait out the buffer
                        // window from config-test.yml. The inserts stay async and waited-for.
                        new CustomConfig("databaseAnalytics.asyncInsertBusyTimeoutMaxMs", "5"),
                        new CustomConfig("databaseAnalytics.asyncInsertBusyTimeoutMinMs", "1"),
                        new CustomConfig("databaseAnalyticsDataModel.tracesDistributedWrapEnabled", "true"),
                        new CustomConfig("analytics.enabled", "true"),
                        new CustomConfig("aiLabels.enabled", "true"),
                        new CustomConfig("inference.url", wireMock.baseUrl()),
                        new CustomConfig("inference.credential", RandomStringUtils.secure().nextAlphanumeric(32)),
                        new CustomConfig("aiLabels.tickInterval", "1h"),
                        new CustomConfig("aiLabels.healthInterval", "1h"),
                        new CustomConfig("topics.enabled", "true"),
                        new CustomConfig("topics.vectors.tickInterval", "1h"),
                        new CustomConfig("topics.runs.planInterval", "1h"),
                        new CustomConfig("topics.runs.poolingInterval", "200ms"),
                        new CustomConfig("topics.runs.longPollingDuration", "200ms"),
                        new CustomConfig("topics.runs.heartbeatInterval", "1s"),
                        new CustomConfig("topics.arrival.minStepTime", "100ms"),
                        // No test here is about paging: a labelling pass reads its window in one page.
                        new CustomConfig("topics.run.labelPageTraces", "1000"),
                        new CustomConfig("topics.run.labelSliceTraces", "100000"),
                        new CustomConfig("topics.runs.abandonGrace", "5s"),
                        new CustomConfig("topics.nightly.schedule", "0 0 0 * * ?")))
                .build());
    }

    private OpikConfiguration opikConfig;
    private TransactionTemplate template;
    private TopicsTestData data;
    private TopicsRunsTestSupport support;
    private final ConfigOverrides overrides = new ConfigOverrides();
    private GuiceJobManager jobManager;
    private TopicsDiscoveryJob job;
    private TopicsSweepJob sweepJob;
    private TopicsRunPlanner planner;
    private LockService lockService;
    private ProjectResourceClient projectClient;
    private TopicWindowDAO windowDAO;
    private TopicAlgorithm algorithm;
    private TopicVectorsDAO vectorsDAO;
    private TraceTopicsDAO traceTopicsDAO;

    @BeforeAll
    void beforeAll(ClientSupport client, OpikConfiguration opikConfig, TransactionTemplate template,
            TransactionTemplateAsync clickHouseTemplate, GuiceJobManager jobManager, LockService lockService,
            @Jit TopicsDiscoveryJob job, @Jit TopicsSweepJob sweepJob, @Jit TopicsRunPlanner planner,
            @Jit TopicVectorsDAO vectorsDAO, @Jit TopicWindowDAO windowDAO, @Jit TopicAlgorithm algorithm,
            @Jit TraceTopicsDAO traceTopicsDAO) {
        this.vectorsDAO = vectorsDAO;
        this.traceTopicsDAO = traceTopicsDAO;
        this.opikConfig = opikConfig;
        this.template = template;
        this.jobManager = jobManager;
        this.job = job;
        this.sweepJob = sweepJob;
        this.planner = planner;
        this.lockService = lockService;
        this.windowDAO = windowDAO;
        this.algorithm = algorithm;
        this.projectClient = new ProjectResourceClient(client, TestUtils.getBaseUrl(client),
                PodamFactoryUtils.newPodamFactory());
        this.data = new TopicsTestData(template, clickHouseTemplate, vectorsDAO, FIXTURE.traces());
        this.support = new TopicsRunsTestSupport(opikConfig, template, data, client, wireMock, lockService);
        // Below its 1s floor, as no arrival step runs here: each labelling pass after a save waits it.
        opikConfig.getTopics().getArrival().setTimeout(TestConfigUtils.duration("100ms"));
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
        wireMock.resetAll();
        wireMock.stubFor(post(urlEqualTo(GENERATE_PATH)).willReturn(TopicsTestData.answer(FIXTURE.discoveryAnswer(),
                0)));
    }

    /** The run's one {@code opik_topics_run_finished} event, its times and measured counts aside. */
    private void assertRunFinished(UUID runId, Map<String, String> expected) {
        Awaitility.await().atMost(WAIT).untilAsserted(() -> assertThat(wireMock.findAll(postRequestedFor(
                urlEqualTo(EVENTS_PATH)).withRequestBody(
                        matchingJsonPath("$.event_type", equalTo(
                                "opik_topics_run_finished")))
                .withRequestBody(matchingJsonPath("$.event_properties.run_id", equalTo(runId.toString()))))
                .stream()
                .map(request -> JsonUtils.readValue(request.getBodyAsString(), BiEvent.class).eventProperties())
                .toList())
                .singleElement().satisfies(properties -> {
                    var exact = new HashMap<>(properties);
                    exact.keySet().removeAll(Set.of("duration_ms", "window_traces", "other_share", "environment"));
                    assertThat(exact).isEqualTo(expected);
                }));
    }

    @AfterEach
    void tearDown() {
        overrides.restoreAll();
        support.releaseAll();
    }

    @Test
    @DisplayName("a slot is one interval less a tenth of it, at most 1s")
    void slot() {
        assertThat(TopicsDiscoveryJob.slot(Duration.ofMinutes(5))).isEqualTo(Duration.ofMinutes(5).minusSeconds(1));
        assertThat(TopicsDiscoveryJob.slot(Duration.ofSeconds(5))).isEqualTo(Duration.ofMillis(4_500));
    }

    @Test
    @DisplayName("with topics on, the discovery job is scheduled on topics.runs.planInterval and the sweep job on "
            + "topics.storage.sweepInterval")
    void jobsAreScheduled() throws SchedulerException {
        assertThat(triggers(TopicsDiscoveryJob.class)).singleElement().isInstanceOfSatisfying(SimpleTrigger.class,
                trigger -> assertThat(trigger.getRepeatInterval()).isEqualTo(Duration.ofHours(1).toMillis()));
        assertThat(triggers(TopicsSweepJob.class)).singleElement().isInstanceOfSatisfying(SimpleTrigger.class,
                trigger -> assertThat(trigger.getRepeatInterval()).isEqualTo(Duration.ofHours(24).toMillis()));
    }

    @Test
    @DisplayName("an interrupted discovery job plans nothing, even when a plan is due: it takes no lock")
    void interruptedJobPlansNothing() throws Exception {
        var stoppedPlanner = mock(TopicsRunPlanner.class);
        var stoppedLocks = mock(LockService.class);
        var stopped = new TopicsDiscoveryJob(opikConfig.getTopics(), stoppedPlanner, stoppedLocks, Clock.systemUTC());

        stopped.interrupt();
        stopped.doJob(null);

        verifyNoInteractions(stoppedPlanner, stoppedLocks);
    }

    @Test
    @DisplayName("a job fire plans: the opted-in project's discovery run is queued and run; another plan within the "
            + "interval plans nothing")
    void jobPlans() {
        var workspaceId = support.enabledWorkspace();
        var projectId = TopicsTestData.newId();
        var other = TopicsTestData.newId();
        data.seed(workspaceId, projectId, 0, FIXTURE.size(), tomorrowStart());

        fireUntilPlanned(projectId);
        var savedRun = support.awaitSaved(projectId);

        data.seed(workspaceId, other, 0, FIXTURE.size(), tomorrowStart());
        job.planIfDue(Instant.now()).block();
        support.assertNoRun(other);
        assertThat(data.topicProject(projectId).listRunId()).isEqualTo(savedRun);
    }

    @Test
    @DisplayName("a fire queues the discovery run of the opted-in project with minVectors in tomorrow's window; a pod "
            + "runs it, then its labelling pass; a project with a list, one under minVectors, one with no trace in "
            + "the window, one of another workspace and a deleted one get no run; the next fire queues nothing")
    void plansAndRunsADiscovery() {
        var workspaceId = support.enabledWorkspace();
        var built = TopicsTestData.newId();
        var withList = TopicsTestData.newId();
        var small = TopicsTestData.newId();
        // Created through the API with no trace written: its vectors are in the window, its last trace time is not.
        var quiet = support.createProject(workspaceId);
        var notOptedIn = TopicsTestData.newId();
        var deleted = TopicsTestData.newId();
        var notOptedInWorkspace = support.aiLabelsOnlyWorkspace();
        inParallel(
                () -> seed(workspaceId, List.of(built, withList, deleted), FIXTURE.size()),
                () -> data.seedVectors(workspaceId, quiet, 0, FIXTURE.size(), tomorrowStart()),
                () -> data.seed(workspaceId, small, 0, SMALL, tomorrowStart()),
                () -> data.seed(notOptedInWorkspace, notOptedIn, 0, FIXTURE.size(), tomorrowStart()));
        data.savedList(workspaceId, withList, tomorrowStart(), FIXTURE.size());
        support.markLabelsComplete(workspaceId, withList);
        var withListRun = data.topicProject(withList).runId();
        support.deleteProject(workspaceId, deleted);
        var skipped = List.of(small, quiet, notOptedIn, deleted);

        fireUntilPlanned(built);

        var buildRun = support.awaitSaved(built);
        // The saved list's labelling pass ran as its own run: nothing was left, so it marked the labels complete.
        Awaitility.await().atMost(WAIT).untilAsserted(() -> assertThat(data.topicProject(built).runMode())
                .isEqualTo(TopicProject.RunMode.LABELS));
        Awaitility.await().atMost(WAIT).untilAsserted(() -> support.assertProject(built, TopicProject.builder()
                .workspaceId(workspaceId).projectId(built).savedRuns(1).listRunId(buildRun).labelsComplete(true)
                .runId(data.topicProject(built).runId())
                .labelsFingerprint(algorithm.labellerFingerprint(data.topics(built),
                        data.topicProject(built).otherVectors()))
                .runMode(TopicProject.RunMode.LABELS).runStatus(TopicProject.RunStatus.SAVED).build()));
        assertThat(data.topicProject(built).windowUntil()).isEqualTo(tomorrowStart());
        // The topics and labels depend on the bound algorithm: TopicsRunServiceTest.savedRun pins them.
        var topics = data.topics(built);
        assertThat(sum(metricReader, "topics.save.rows", "table", "trace_topics", "workspace_id", workspaceId))
                .isEqualTo(FIXTURE.size());
        assertThat(sum(metricReader, "topics.save.rows", "table", "topics", "workspace_id", workspaceId))
                .isEqualTo(topics.size());
        assertThat(sum(metricReader, "topics.trace_topics.inserts", "result", "success", "workspace_id",
                workspaceId)).isEqualTo(1);
        data.assertArrivalEqualsTheLabels(windowDAO, algorithm, workspaceId, built,
                tomorrowStart().minus(Duration.ofDays(opikConfig.getTopics().getRun().getWindowDays())),
                tomorrowStart());
        skipped.forEach(support::assertNoRun);
        assertThat(data.topicProject(withList).runId()).isEqualTo(withListRun);
        var labelsRun = data.topicProject(built).runId();

        support.plan(job);

        assertThat(data.topicProject(built).runId()).isEqualTo(labelsRun);
        assertThat(data.topicProject(built).savedRuns()).isEqualTo(1);
        assertThat(data.topicProject(withList).runId()).isEqualTo(withListRun);
        assertThat(data.topicProject(withList).savedRuns()).isEqualTo(1);
        skipped.forEach(support::assertNoRun);
    }

    @Test
    @DisplayName("a fire queues no more than topics.runs.maxInFlight runs across the cluster; a later fire queues the "
            + "rest once the runs end and free their slots")
    void capsTheRunsInFlight() {
        var runs = opikConfig.getTopics().getRuns();
        var workspaceId = support.enabledWorkspace();
        overrides.set(runs::getMaxInFlight, runs::setMaxInFlight, 2);
        var projects = List.of(TopicsTestData.newId(), TopicsTestData.newId(), TopicsTestData.newId());
        seed(workspaceId, projects, MIN_VECTORS);
        refuseTheCalls();
        // The cap counts every run in flight, of any workspace: none may take a slot here.
        assertThat(support.runsInFlight()).isEmpty();

        support.plan(job);

        var first = support.withRun(projects);
        assertThat(first).hasSize(2);
        first.forEach(support::awaitFailed);
        support.plan(job);
        assertThat(support.withRun(projects)).containsExactlyElementsOf(projects);
    }

    @Test
    @DisplayName("the discovery phase counts a workspace only when its turn comes: with five workspaces of two "
            + "projects and two free slots, a fire counts two of them and queues one run in each")
    void discoveryCountsLazily() {
        var runs = opikConfig.getTopics().getRuns();
        var workspaces = IntStream.range(0, 5).mapToObj(i -> support.enabledWorkspace()).toList();
        overrides.set(runs::getMaxInFlight, runs::setMaxInFlight, 2);
        var projects = new HashMap<UUID, String>();
        for (var workspaceId : workspaces) {
            for (int i = 0; i < 2; i++) {
                projects.put(TopicsTestData.newId(), workspaceId);
            }
        }
        projects.entrySet().parallelStream().forEach(project -> data.seed(project.getValue(), project.getKey(),
                0, MIN_VECTORS, tomorrowStart()));
        refuseTheCalls();
        assertThat(support.runsInFlight()).isEmpty();

        support.plan(job);

        assertThat(data.finishedQueries("topics:count_window", workspaces)).isEqualTo(2);
        assertThat(support.withRun(List.copyOf(projects.keySet())).stream().map(projects::get).toList())
                .hasSize(2).doesNotHaveDuplicates();
    }

    @Test
    @DisplayName("a run that ends frees its slot at once: with one slot, one fire queues the first project's run, and "
            + "the plan its end starts queues the second's, well within one interval")
    void endedRunPlansAgain() {
        var runs = opikConfig.getTopics().getRuns();
        var workspaceId = support.enabledWorkspace();
        overrides.set(runs::getMaxInFlight, runs::setMaxInFlight, 1);
        overrides.set(runs::isPlanAfterRun, runs::setPlanAfterRun, true);
        var projects = List.of(TopicsTestData.newId(), TopicsTestData.newId());
        seed(workspaceId, projects, MIN_VECTORS);
        refuseTheCalls();
        assertThat(support.runsInFlight()).isEmpty();

        support.plan(job);

        var first = support.withRun(projects);
        assertThat(first).hasSize(1);
        // No fire from here: the first run's end plans the other project's run.
        Awaitility.await().atMost(WAIT).pollInterval(Duration.ofMillis(100))
                .untilAsserted(() -> assertThat(support.withRun(projects)).containsExactlyElementsOf(projects));
    }

    @Test
    @DisplayName("an author answer that is text, or an object off the schema, fails its run llm_bad_answer at once, "
            + "with no plan between, and the answer's text reaches no log line")
    void badAnswerFailsTheRunAtOnce() {
        var workspaceId = support.enabledWorkspace();
        var marker = "SECRET-" + RandomStringUtils.secure().nextAlphanumeric(32);
        var offSchema = InferenceJson.MAPPER.createObjectNode().put("topics", marker);
        offSchema.putArray("assignment");
        var answers = List.<JsonNode>of(
                InferenceJson.MAPPER.getNodeFactory().textNode("Here are the topics: " + marker),
                offSchema);
        for (var answer : answers) {
            var projectId = TopicsTestData.newId();
            data.seed(workspaceId, projectId, 0, FIXTURE.size(), tomorrowStart());
            wireMock.stubFor(post(urlEqualTo(GENERATE_PATH)).willReturn(TopicsTestData.answer(answer, 0)));

            var logs = LogCaptureUtils.logEventsOf(() -> {
                fireUntilPlanned(projectId);
                // The job fires hourly, so no reconciler can end the row: the run's pod ends it.
                support.awaitFailed(projectId);
            });

            var failed = data.topicProject(projectId);
            support.assertProject(projectId, TopicProject.builder().workspaceId(workspaceId).projectId(projectId)
                    .runId(failed.runId()).runMode(TopicProject.RunMode.DISCOVERY)
                    .runStatus(TopicProject.RunStatus.FAILED).runErrorCode(TopicProject.RunError.LLM_BAD_ANSWER)
                    .failedRuns(1).build());
            assertThat(logs).noneMatch(line -> line.contains(marker));
            assertRunFinished(failed.runId(), Map.of("workspace_id", workspaceId, "project_id", projectId.toString(),
                    "run_id", failed.runId().toString(), "mode", "discovery", "status", "failed", "error_code",
                    "llm_bad_answer"));
            assertThat(sum(metricReader, "topics.llm.calls", "call", "author", "outcome", "bad_answer",
                    "workspace_id", workspaceId)).isEqualTo(answers.indexOf(answer) + 1);
            assertThat(logs).anyMatch(line -> line.startsWith("Topics run '%s' failed, project '%s', code "
                    .formatted(failed.runId(), projectId) + "'llm_bad_answer'"));
        }
    }

    @Test
    @DisplayName("a failed discovery run waits 1 h before the next fire queues it again; a run by hand does not wait")
    void retriesAfterAFailure() {
        var workspaceId = support.enabledWorkspace();
        var failedRecently = TopicsTestData.newId();
        var failedAnHourAgo = TopicsTestData.newId();
        seed(workspaceId, List.of(failedRecently, failedAnHourAgo), FIXTURE.size());
        var failedRecentlyRun = insertFailedRun(workspaceId, failedRecently, Duration.ofMinutes(30));
        insertFailedRun(workspaceId, failedAnHourAgo, Duration.ofMinutes(70));

        fireUntilPlanned(failedAnHourAgo);

        support.awaitSaved(failedAnHourAgo);
        assertThat(data.topicProject(failedAnHourAgo).failedRuns()).isZero();
        assertThat(data.topicProject(failedAnHourAgo).lastFailedAt()).isNull();
        support.assertProject(failedRecently, TopicProject.builder().workspaceId(workspaceId)
                .projectId(failedRecently).runId(failedRecentlyRun).runMode(TopicProject.RunMode.DISCOVERY)
                .runStatus(TopicProject.RunStatus.FAILED).runErrorCode(TopicProject.RunError.LLM_ERROR)
                .failedRuns(1).build());

        var runId = support.runByHand(workspaceId, failedRecently, tomorrow(), false);

        assertThat(support.awaitSaved(failedRecently)).isEqualTo(runId);
    }

    @Test
    @DisplayName("a first build that names no topic leaves the project without a list: the next fire waits the retry "
            + "delay, a second such build counts again, then a new build saves the topics")
    void buildWithoutTopicsIsTriedAgain() {
        var discovery = opikConfig.getTopics().getDiscovery();
        var workspaceId = support.enabledWorkspace();
        var projectId = TopicsTestData.newId();
        data.seed(workspaceId, projectId, 0, FIXTURE.size(), tomorrowStart());
        wireMock.stubFor(post(urlEqualTo(GENERATE_PATH)).willReturn(TopicsTestData.answer(noTopics(), 0)));

        fireUntilPlanned(projectId);

        Awaitility.await().atMost(WAIT).untilAsserted(() -> assertThat(data.topicProject(projectId).runStatus())
                .isEqualTo(TopicProject.RunStatus.SAVED));
        var emptyRun = data.topicProject(projectId).runId();
        var empty = TopicProject.builder().workspaceId(workspaceId).projectId(projectId).savedRuns(1).runId(emptyRun)
                .runMode(TopicProject.RunMode.DISCOVERY).runStatus(TopicProject.RunStatus.SAVED).failedRuns(1).build();
        support.assertProject(projectId, empty);
        assertThat(data.topicProject(projectId).lastSuccessAt()).isNotNull();

        planAt(Instant.now());

        support.assertProject(projectId, empty);

        var configured = discovery.retryDelays().stream().map(delay -> delay.toSeconds() + "s")
                .collect(Collectors.joining(","));
        overrides.set(() -> configured, discovery::setRetryDelays, "1ms");
        planAt(Instant.now());

        Awaitility.await().atMost(WAIT).untilAsserted(() -> assertThat(data.topicProject(projectId))
                .satisfies(project -> assertThat(project.runId()).isNotEqualTo(emptyRun))
                .satisfies(project -> assertThat(project.runStatus()).isEqualTo(TopicProject.RunStatus.SAVED)));
        var secondEmptyRun = data.topicProject(projectId).runId();
        support.assertProject(projectId,
                empty.toBuilder().savedRuns(2).runId(secondEmptyRun).failedRuns(2).build());
        assertThat(data.topics(projectId)).isEmpty();

        wireMock.stubFor(post(urlEqualTo(GENERATE_PATH)).willReturn(TopicsTestData.answer(FIXTURE.discoveryAnswer(),
                0)));
        planAt(Instant.now());

        assertThat(support.awaitSaved(projectId)).isNotIn(emptyRun, secondEmptyRun);
        assertThat(data.topics(projectId)).isNotEmpty();
        assertThat(data.topicProject(projectId).failedRuns()).isZero();
    }

    @Test
    @DisplayName("a project whose vectors backfill has not drained is not planned and is refused by hand, while a "
            + "drained one is built; ignore_backfill builds it by hand; a project under minVectors, of another "
            + "workspace, or with a run in flight is refused")
    void backfillGateAndRunsByHand() {
        var workspaceId = support.enabledWorkspace();
        var otherWorkspace = support.enabledWorkspace();
        var waiting = TopicsTestData.newId();
        var drained = TopicsTestData.newId();
        var small = TopicsTestData.newId();
        inParallel(
                () -> data.seed(workspaceId, waiting, 0, FIXTURE.size(), tomorrowStart()),
                () -> data.seed(workspaceId, drained, 0, MIN_VECTORS, tomorrowStart()),
                () -> data.seed(workspaceId, small, 0, SMALL, tomorrowStart()));
        support.backfill(workspaceId, waiting, false);
        support.backfill(workspaceId, drained, true);
        refuseTheCalls();

        fireUntilPlanned(drained);

        support.assertNoRun(waiting);

        assertRefused(workspaceId, waiting, false, "vectors backfill");
        assertRefused(workspaceId, small, false, "vectors in the window");
        assertRefused(otherWorkspace, waiting, false, "");
        assertRefused(support.aiLabelsOnlyWorkspace(), waiting, false, "not opted in");
        support.assertNoRun(waiting);

        // A build this time, so its run is still in flight at the second call.
        wireMock.stubFor(post(urlEqualTo(GENERATE_PATH)).willReturn(TopicsTestData.answer(
                FIXTURE.discoveryAnswer(), 0)));
        var runId = support.runByHand(workspaceId, waiting, tomorrow(), true);
        assertRefused(workspaceId, waiting, true, "");

        assertThat(support.awaitSaved(waiting)).isEqualTo(runId);
    }

    @Test
    @DisplayName("a fire settles the runs in flight: a stale heartbeat is abandoned and counts, a run past its "
            + "deadline is cancelled, a queued run of a deleted project fails as cancelled and does not count, and a "
            + "run queued long ago is published again and runs")
    void settlesTheRunsInFlight() {
        var workspaceId = support.enabledWorkspace();
        var stale = TopicsTestData.newId();
        var late = TopicsTestData.newId();
        var deleted = TopicsTestData.newId();
        var lost = TopicsTestData.newId();
        // The stale and late runs never run: their projects need no vectors.
        data.project(workspaceId, stale);
        data.project(workspaceId, late);
        data.seed(workspaceId, lost, 0, FIXTURE.size(), tomorrowStart());
        var now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        var staleRun = TopicsTestData.newId();
        var lateRun = TopicsTestData.newId();
        var deletedRun = TopicsTestData.newId();
        var lostRun = TopicsTestData.newId();
        template.inTransaction(WRITE, handle -> {
            var dao = handle.attach(TopicProjectDAO.class);
            TopicsTestData.startRun(dao, workspaceId, stale, staleRun, TopicProject.RunMode.DISCOVERY,
                    now.minus(Duration.ofMinutes(10)));
            TopicsTestData.startRun(dao, workspaceId, late, lateRun, TopicProject.RunMode.DISCOVERY,
                    now.minus(Duration.ofHours(2)));
            dao.heartbeat(workspaceId, late, lateRun, now);
            dao.ensureRow(workspaceId, deleted);
            dao.queue(workspaceId, deleted, deletedRun, TopicProject.RunMode.DISCOVERY, now);
            dao.ensureRow(workspaceId, lost);
            dao.queue(workspaceId, lost, lostRun, TopicProject.RunMode.DISCOVERY, now.minus(Duration.ofHours(1)));
            return null;
        });
        // A job whose clock stands at now, so the silence it logs is exact.
        var atNow = new TopicsDiscoveryJob(opikConfig.getTopics(), planner, lockService, Clock.fixed(now,
                ZoneOffset.UTC));

        var logs = LogCaptureUtils.logEventsOf(() -> support.plan(atNow));

        var project = TopicProject.builder().workspaceId(workspaceId).runMode(TopicProject.RunMode.DISCOVERY);
        support.assertProject(stale, project.projectId(stale).runId(staleRun)
                .runStatus(TopicProject.RunStatus.FAILED).runErrorCode(TopicProject.RunError.ABANDONED)
                .failedRuns(1).build());
        assertThat(logs).anyMatch(line -> line.startsWith("Topics run '%s' abandoned, workspace '%s', project "
                .formatted(staleRun, workspaceId) + "'%s', mode 'discovery', silent for 'PT10M'".formatted(stale)));
        // Runs no pod ends itself are reported too.
        assertRunFinished(staleRun, Map.of("workspace_id", workspaceId, "project_id", stale.toString(), "run_id",
                staleRun.toString(), "mode", "discovery", "status", "failed", "error_code", "abandoned"));
        assertRunFinished(deletedRun, Map.of("workspace_id", workspaceId, "project_id", deleted.toString(), "run_id",
                deletedRun.toString(), "mode", "discovery", "status", "failed", "error_code", "cancelled",
                "cancel_reason", "project_deleted"));
        support.assertProject(late, project.projectId(late).runId(lateRun)
                .runStatus(TopicProject.RunStatus.CANCELLING).runErrorCode(null).failedRuns(0)
                .cancelReason(TopicProject.CancelReason.DEADLINE).build());
        // A delete whose topic_projects cleanup failed: the planner still drops its queued run, not counted.
        support.assertProject(deleted, project.projectId(deleted).runId(deletedRun)
                .runStatus(TopicProject.RunStatus.FAILED).runErrorCode(TopicProject.RunError.CANCELLED)
                .failedRuns(0).cancelReason(TopicProject.CancelReason.PROJECT_DELETED).build());
        assertThat(support.awaitSaved(lost)).isEqualTo(lostRun);
        // No pod runs the late run: end it as its pod would.
        template.inTransaction(WRITE, handle -> handle.attach(TopicProjectDAO.class).endCancelled(workspaceId,
                late, lateRun, Instant.now()));
    }

    @Test
    @DisplayName("a fire queues the labelling pass of a saved list whose labels are not complete; a pod finishes it "
            + "and marks the labels complete; a workspace not opted in is left as it is")
    void resumesAnUnfinishedPass() {
        var workspaceId = support.enabledWorkspace();
        var unfinished = TopicsTestData.newId();
        var notOptedInWorkspace = support.aiLabelsOnlyWorkspace();
        var notOptedIn = TopicsTestData.newId();
        inParallel(
                () -> data.seed(workspaceId, unfinished, 0, FIXTURE.size(), tomorrowStart()),
                () -> data.seed(notOptedInWorkspace, notOptedIn, 0, FIXTURE.size(), tomorrowStart()));
        data.savedList(workspaceId, unfinished, tomorrowStart(), FIXTURE.size());
        data.savedList(notOptedInWorkspace, notOptedIn, tomorrowStart(), FIXTURE.size());
        var runId = data.topicProject(unfinished).listRunId();
        var notOptedInRow = data.topicProject(notOptedIn);

        support.plan(job);

        assertThat(data.topicProject(unfinished).runMode()).isEqualTo(TopicProject.RunMode.LABELS);
        support.awaitLabelsComplete(unfinished);
        var rows = data.traceTopics(workspaceId, unfinished);
        assertThat(rows).extracting(TraceTopic::traceId)
                .containsExactlyInAnyOrderElementsOf(FIXTURE.traces().traceIds());
        assertThat(rows).allSatisfy(row -> assertThat(row.runId()).isEqualTo(runId));
        assertThat(data.topicProject(unfinished).runMode()).isEqualTo(TopicProject.RunMode.LABELS);
        TopicsTestData.assertRecursively(data.topicProject(notOptedIn), notOptedInRow);
        assertThat(data.traceTopics(notOptedInWorkspace, notOptedIn)).isEmpty();
    }

    @Test
    @DisplayName("a sweep job fire deletes the topics of projects that no longer exist, with their prototype vectors, in "
            + "batches, and keeps an existing project's")
    void jobSweepsDeletedProjects() {
        var workspaceId = support.enabledWorkspace();
        // More than topics.storage.deleteBatchSize (2 in the tests), so the sweep deletes in two transactions.
        var deleted = List.of(TopicsTestData.newId(), TopicsTestData.newId(), TopicsTestData.newId());
        var kept = TopicsTestData.newId();
        data.project(workspaceId, kept);
        deleted.forEach(projectId -> data.savedList(workspaceId, projectId, tomorrowStart(), FIXTURE.size()));
        data.savedList(workspaceId, kept, tomorrowStart(), FIXTURE.size());
        var keptTopics = data.topics(kept);
        // A fire can skip while the startup fire still holds the lock: fire until one sweeps.
        Awaitility.await().atMost(WAIT).pollInterval(Duration.ofMillis(200)).untilAsserted(() -> {
            sweepJob.doJob(null);
            assertThat(deleted).allSatisfy(projectId -> assertThat(data.topics(projectId)).isEmpty());
        });
        TopicsTestData.assertRecursively(data.topics(kept), keptTopics);
    }

    @Test
    @DisplayName("deleting projects deletes their topics, with their prototype vectors, in batches, and keeps another "
            + "project's")
    void projectDeleteDeletesItsTopics() {
        var workspaceId = support.enabledWorkspace();
        var apiKey = RandomStringUtils.secure().nextAlphanumeric(32);
        var workspaceName = RandomStringUtils.secure().nextAlphanumeric(20);
        AuthTestUtils.mockTargetWorkspace(wireMock, apiKey, workspaceName, workspaceId,
                RandomStringUtils.secure().nextAlphanumeric(20));
        // More than topics.storage.deleteBatchSize (2 in the tests), so the listener deletes in two transactions.
        var deleted = Stream.generate(() -> projectClient.createProject(
                RandomStringUtils.secure().nextAlphanumeric(20), apiKey, workspaceName)).limit(3).toList();
        var kept = projectClient.createProject(RandomStringUtils.secure().nextAlphanumeric(20), apiKey,
                workspaceName);
        deleted.forEach(projectId -> data.savedList(workspaceId, projectId, tomorrowStart(), FIXTURE.size()));
        data.savedList(workspaceId, kept, tomorrowStart(), FIXTURE.size());
        var keptTopics = data.topics(kept);

        projectClient.deleteProjectsBatch(Set.copyOf(deleted), apiKey, workspaceName);

        Awaitility.await().atMost(WAIT).untilAsserted(() -> assertThat(deleted)
                .allSatisfy(projectId -> assertThat(data.topics(projectId)).isEmpty()));
        TopicsTestData.assertRecursively(data.topics(kept), keptTopics);
    }

    @Test
    @DisplayName("a workspace listed at a stage before build gets no run from a job fire and is refused by hand (409); "
            + "one listed at build gets its run")
    void stageBeforeBuildIsSkipped() {
        var vectorsOnly = support.aiLabelsOnlyWorkspace();
        var atBuild = support.aiLabelsOnlyWorkspace();
        support.optIn(vectorsOnly, TopicsStage.VECTORS);
        support.optIn(atBuild, TopicsStage.BUILD);
        var skipped = TopicsTestData.newId();
        var planned = TopicsTestData.newId();
        inParallel(
                () -> data.seed(vectorsOnly, skipped, 0, MIN_VECTORS, tomorrowStart()),
                () -> data.seed(atBuild, planned, 0, MIN_VECTORS, tomorrowStart()));
        support.backfill(vectorsOnly, TopicsTestData.newId(), true);
        support.backfill(atBuild, TopicsTestData.newId(), true);
        refuseTheCalls();

        fireUntilPlanned(planned);
        support.assertNoRun(skipped);
        assertRefused(vectorsOnly, skipped, false, "not opted in");
    }

    @Test
    @DisplayName("a fire at the night's start queues one nightly update per project with a list and skips a small "
            + "window, a project looked at tonight and one with a run in flight; a pod makes the update's naming, "
            + "verify and second naming calls in turn, each tagged and with its deadline, births the planted theme, "
            + "retires a topic that holds no trace and saves; its labelling pass labels the window and a trace "
            + "vectored after it, as topic on arrival does, and leaves the rows of traces before the window; no line "
            + "logs trace text or a topic name at DEBUG; traces deleted while the update names keep no trace_topics "
            + "row; a workspace at a stage before nightly gets no update and is refused one by hand; a second fire of "
            + "the night queues nothing")
    void nightlyUpdate() {
        var today = LocalDate.now(ZoneOffset.UTC);
        var todayStart = today.atStartOfDay(ZoneOffset.UTC).toInstant();
        var run = opikConfig.getTopics().getRun();
        var windowFrom = today.minusDays(run.getWindowDays()).atStartOfDay(ZoneOffset.UTC).toInstant();
        var workspaceId = support.enabledWorkspace();
        var beforeNightly = support.aiLabelsOnlyWorkspace();
        support.optIn(beforeNightly, TopicsStage.ARRIVAL);
        var projectId = TopicsTestData.newId();
        var small = TopicsTestData.newId();
        var lookedAt = TopicsTestData.newId();
        var running = TopicsTestData.newId();
        var runningRun = TopicsTestData.newId();
        var notNightly = TopicsTestData.newId();
        Flux.just(projectId, small, lookedAt, running, notNightly)
                .flatMap(id -> Offload.blocking(() -> {
                    if (id.equals(projectId)) {
                        data.seed(workspaceId, id, 0, FIXTURE.size(), todayStart.minus(Duration.ofDays(1)));
                        return;
                    }
                    var workspace = id.equals(notNightly) ? beforeNightly : workspaceId;
                    data.seed(workspace, id, 0, id.equals(small) ? SMALL : FIXTURE.size(), todayStart);
                    data.savedList(workspace, id, todayStart.minus(Duration.ofDays(1)), FIXTURE.size());
                    support.markLabelsComplete(workspace, id);
                }), 5)
                .blockLast();
        // As an earlier plan of tonight and a pod leave them: no entry point holds these states on cue. The run starts
        // in tonight's first minutes, so its heartbeat is fresh and its deadline ahead at both plans below, whatever
        // the wall clock.
        template.inTransaction(WRITE, handle -> {
            var dao = handle.attach(TopicProjectDAO.class);
            dao.markLooked(workspaceId, List.of(lookedAt), today);
            TopicsTestData.startRun(dao, workspaceId, running, runningRun, TopicProject.RunMode.UPDATE,
                    todayStart.plus(Duration.ofMinutes(5)));
            return null;
        });
        // No pod runs the hand-started run: end it, as the reconciler would once it is silent.
        overrides.onRestore(() -> template.inTransaction(WRITE, handle -> handle.attach(TopicProjectDAO.class)
                .markFailed(workspaceId, running, runningRun, Instant.now(), TopicProject.RunError.ABANDONED)));
        var listRun = support.runByHand(workspaceId, projectId, today.minusDays(1), true);
        Awaitility.await().atMost(WAIT).untilAsserted(() -> assertThat(data.topicProject(projectId))
                .satisfies(project -> {
                    assertThat(project.listRunId()).isEqualTo(listRun);
                    assertThat(project.labelsComplete()).isTrue();
                    assertThat(project.runStatus()).isEqualTo(TopicProject.RunStatus.SAVED);
                }));
        var row = data.topicProject(projectId);
        var before = data.topics(projectId);
        var retiring = before.getFirst();
        var buildLabels = data.traceTopics(workspaceId, projectId);
        var deleted = buildLabels.stream().filter(label -> !label.traceCreatedAt().isBefore(windowFrom))
                .map(TraceTopic::traceId).limit(5).collect(Collectors.toUnmodifiableSet());
        assertThat(deleted).hasSize(5);
        // Its prototype points along an axis no trace is near, so it holds no trace tonight: no API moves one.
        template.inTransaction(WRITE, handle -> handle.attach(TopicDAO.class).updateTopics(List.of(retiring
                .toBuilder()
                .vectors(new PrototypeVectors(List.of(TopicsTestData.unit(TopicEmbedding.DIMENSIONS - 1))))
                .build())));
        // A trace after the night's window ends, with the arrival row of the retiring topic.
        var late = NIGHTLY.vector(workspaceId, projectId, 0,
                todayStart.plusMillis((Instant.now().toEpochMilli() - todayStart.toEpochMilli()) / 2));
        vectorsDAO.insert(Stream.concat(Stream.of(late), NIGHTLY.planted(workspaceId, projectId, 0,
                TopicsNightlyFixture.PLANTED, today.minusDays(1)).stream()).toList()).block();
        traceTopicsDAO.insert(List.of(TraceTopic.builder().workspaceId(workspaceId).projectId(projectId)
                .traceId(late.traceId()).traceCreatedAt(late.traceCreatedAt()).topicId(retiring.id())
                .source(TraceTopic.Source.ARRIVAL).runId(row.listRunId()).build())).block();
        wireMock.resetAll();
        // The naming answer is held while the test deletes traces the update read, until that delete is done.
        heldAnswer.hold();
        overrides.onRestore(heldAnswer::release);
        stubCall("naming", TopicsTestData.answer(assignAll(), 0).withTransformers(HeldAnswer.NAME));
        stubCall("verify_naming", TopicsTestData.answer(verifyAnswer(), 0));
        stubCall("naming_new", TopicsTestData.answer(named(), 0));
        var untouched = Map.of(lookedAt, data.topicProject(lookedAt), running, data.topicProject(running),
                notNightly, data.topicProject(notNightly));
        // Skipped tonight: only its night is recorded.
        var smallSkipped = data.topicProject(small).toBuilder().lastNight(today).build();
        long started = System.nanoTime();

        var logs = LogCaptureUtils.logEventsOf(() -> {
            planAt(todayStart.plusSeconds(60));
            // The update has read its window; while it names the groups, the delete cascade runs for some of them.
            Awaitility.await().atMost(WAIT).pollInterval(Duration.ofMillis(100)).until(heldAnswer::arrived);
            vectorsDAO.deleteByTraceIds(deleted, projectId)
                    .then(traceTopicsDAO.deleteByTraceIds(deleted, projectId))
                    .contextWrite(context -> context.put(RequestContext.WORKSPACE_ID, workspaceId)
                            .put(RequestContext.USER_NAME, RequestContext.SYSTEM_USER))
                    .block();
            assertThat(data.topicProject(projectId)).satisfies(project -> {
                assertThat(project.runMode()).isEqualTo(TopicProject.RunMode.UPDATE);
                assertThat(project.runStatus()).isEqualTo(TopicProject.RunStatus.RUNNING);
            });
            heldAnswer.release();
            Awaitility.await().atMost(WAIT).untilAsserted(() -> assertThat(data.topicProject(projectId))
                    .satisfies(project -> {
                        assertThat(project.listRunId()).isNotEqualTo(listRun);
                        assertThat(project.runMode()).isEqualTo(TopicProject.RunMode.LABELS);
                        assertThat(project.runStatus()).isEqualTo(TopicProject.RunStatus.SAVED);
                        assertThat(project.labelsComplete()).isTrue();
                    }));
        });

        long elapsedMillis = Duration.ofNanos(System.nanoTime() - started).toMillis();
        var update = data.topicProject(projectId).listRunId();
        assertThat(data.topicProject(projectId)).usingRecursiveComparison().ignoringFields(RUN_FIELDS)
                .isEqualTo(row.toBuilder().savedRuns(row.savedRuns() + 1).windowUntil(todayStart)
                        .runMode(TopicProject.RunMode.LABELS).runStatus(TopicProject.RunStatus.SAVED)
                        .labelsComplete(true).lastNight(today).build());
        var requests = wireMock.findAll(postRequestedFor(urlEqualTo(GENERATE_PATH))).stream()
                .map(request -> JsonUtils.readValue(request.getBodyAsString(), GENERATE_BODY)).toList();
        // The prompt, its schema and its token cap come from the task files and the night's groups; the deadline is
        // the time left, checked below.
        assertThat(requests)
                .usingRecursiveFieldByFieldElementComparatorIgnoringFields("messages", "schema", "max_tokens",
                        "deadline_ms")
                .containsExactly(generateCall(workspaceId, update, "naming"),
                        generateCall(workspaceId, update, "verify_naming"),
                        generateCall(workspaceId, update, "naming_new"));
        var deadlines = List.of(run.getNamingDeadline(), run.getVerifyDeadline(), run.getNamingDeadline());
        for (int i = 0; i < requests.size(); i++) {
            var deadline = deadlines.get(i).toMilliseconds();
            assertThat(((Number) requests.get(i).get("deadline_ms")).longValue())
                    .isBetween(deadline - elapsedMillis, deadline);
        }
        var live = data.topics(projectId);
        var beforeIds = before.stream().map(Topic::id).collect(Collectors.toUnmodifiableSet());
        // The theme's id is the app's: the one live topic that was not there before.
        var bornIds = live.stream().map(Topic::id).filter(id -> !beforeIds.contains(id)).toList();
        assertThat(bornIds).hasSize(1);
        // Only id, name, definition and born are compared: the rest is the retiring topic's.
        var theme = retiring.toBuilder().id(bornIds.getFirst()).name(NEW_THEME).definition(NEW_THEME_DEFINITION)
                .born(today).build();
        var expected = Stream.concat(before.stream().filter(topic -> !topic.id().equals(retiring.id())),
                Stream.of(theme)).toList();
        assertThat(live).usingRecursiveFieldByFieldElementComparatorOnFields("id", "name", "definition", "born")
                .containsExactlyInAnyOrderElementsOf(expected);
        assertThat(sum(metricReader, "topics.nightly.decisions", "workspace_id", workspaceId, "decision", "update"))
                .isEqualTo(1);
        assertThat(sum(metricReader, "topics.nightly.decisions", "workspace_id", workspaceId, "decision", "skip"))
                .isEqualTo(1);
        assertThat(sum(metricReader, "topics.nightly.decisions", "workspace_id", workspaceId, "reason", "small"))
                .isEqualTo(1);
        assertThat(sum(metricReader, "topics.topics.born", "workspace_id", workspaceId)).isEqualTo(1);
        assertThat(sum(metricReader, "topics.topics.retired", "workspace_id", workspaceId, "reason", "low_share"))
                .isEqualTo(1);
        assertThat(sum(metricReader, "topics.topics.retired", "workspace_id", workspaceId)).isEqualTo(1);
        assertRunFinished(update, Map.of("workspace_id", workspaceId, "project_id", projectId.toString(), "run_id",
                update.toString(), "mode", "update", "status", "saved", "topics", String.valueOf(live.size()),
                "born", "1", "retired", "1"));
        // Deleted while the update named, the traces have no vector and no row left.
        assertThat(data.traceTopics(workspaceId, projectId)).containsExactlyInAnyOrderElementsOf(data
                .labelsAfterUpdate(windowDAO, algorithm, workspaceId, projectId, buildLabels, windowFrom, todayStart,
                        update));
        assertThat(logs).filteredOn(line -> line.contains("prompt, call 'naming'")).isNotEmpty()
                .allSatisfy(line -> assertThat(line).containsPattern("chars '\\d+', sha256 '[0-9a-f]{64}'"));
        assertThat(logs).noneMatch(line -> line.contains(NEW_THEME))
                .noneMatch(line -> NIGHTLY.intents().stream().anyMatch(line::contains));
        untouched.forEach((id, expectedRow) -> assertThat(data.topicProject(id)).isEqualTo(expectedRow));
        assertThat(data.topicProject(small)).isEqualTo(smallSkipped);
        assertConflict(support.night(beforeNightly, notNightly, today.toString()), "stage 'nightly'");
        var labelsRun = data.topicProject(projectId).runId();

        planAt(todayStart.plusSeconds(120));

        assertThat(data.topicProject(projectId).runId()).isEqualTo(labelsRun);
        assertThat(sum(metricReader, "topics.nightly.decisions", "workspace_id", workspaceId)).isEqualTo(2);
    }

    /** A {@code /v1/generate} call of the run, as the client sends it. */
    private static Map<String, Object> generateCall(String workspaceId, UUID runId, String tag) {
        return Map.of("org_id", workspaceId, "workspace_id", workspaceId, "request_id", "%s:%s".formatted(runId, tag),
                "cache", true, "lane", "batch", "temperature", 0.0);
    }

    /** Answers {@code answer} to the call whose request id ends with {@code :tag}, whatever its run. */
    private void stubCall(String tag, ResponseDefinitionBuilder answer) {
        wireMock.stubFor(post(urlEqualTo(GENERATE_PATH))
                .withRequestBody(matchingJsonPath("$.request_id", matching(".*:%s".formatted(tag))))
                .willReturn(answer));
    }

    /** A naming answer that assigns every group the night can have to the prompt's first live topic. */
    private static JsonNode assignAll() {
        var naming = JsonUtils.createObjectNode();
        var assign = naming.putArray("assign");
        for (int group = 0; group < 20; group++) {
            assign.addObject().put("cluster", group).put("topic", 1);
        }
        naming.putArray("new");
        naming.putArray("other");
        return naming;
    }

    /** A verify answer that rejects every pair the night can have. */
    private static JsonNode verifyAnswer() {
        var answer = JsonUtils.createObjectNode();
        var answers = answer.putArray("answers");
        for (int pair = 0; pair < 20; pair++) {
            answers.addObject().put("pair", pair).put("same", false);
        }
        return answer;
    }

    /** A naming answer with every group the night can have as one new topic; it keeps only the night's groups. */
    private static JsonNode named() {
        var answer = JsonUtils.createObjectNode();
        answer.putArray("assign");
        var clusters = answer.putArray("new").addObject().put("name", NEW_THEME)
                .put("definition", NEW_THEME_DEFINITION).putArray("clusters");
        for (int group = 0; group < 100; group++) {
            clusters.add(group);
        }
        answer.putArray("other");
        return answer;
    }

    /** The fixture's discovery answer with every group "-1": no group is a real request. */
    private static JsonNode noTopics() {
        ObjectNode answer = FIXTURE.discoveryAnswer().deepCopy();
        answer.putArray("topics");
        answer.get("assignment").forEach(group -> ((ObjectNode) group).put("topic", "-1"));
        return answer;
    }

    /**
     * Frees the plan lock and plans as a job fire at {@code start} does: the night's decisions follow {@code start},
     * not the wall clock. Its queue writes are done when it returns.
     */
    private void planAt(Instant start) {
        lockService.unlockUsingToken(PLAN_LOCK).block();
        job.planIfDue(start).block();
    }

    /**
     * Frees the plan lock and fires the job until the project has a run: a fire skips while the startup fire still
     * holds the leader lock.
     */
    private void fireUntilPlanned(UUID projectId) {
        lockService.unlockUsingToken(PLAN_LOCK).block();
        Awaitility.await().atMost(WAIT).pollInterval(Duration.ofMillis(100)).untilAsserted(() -> {
            job.doJob(null);
            assertThat(data.topicProject(projectId)).isNotNull()
                    .satisfies(project -> assertThat(project.runId()).isNotNull());
        });
    }

    /** Seeds each project with the fixture's first {@code count} traces, in parallel. */
    private void seed(String workspaceId, List<UUID> projectIds, int count) {
        projectIds.parallelStream().forEach(projectId -> data.seed(workspaceId, projectId, 0, count,
                tomorrowStart()));
    }

    /** Runs independent seeds at once: each writes its own project's rows. */
    private static void inParallel(Runnable... seeds) {
        Stream.of(seeds).parallel().forEach(Runnable::run);
    }

    /**
     * Stubs opik-inference to refuse every call, so a run fails at its first call: for the tests about which runs are
     * queued, which need no build.
     */
    private void refuseTheCalls() {
        wireMock.stubFor(post(urlEqualTo(GENERATE_PATH)).willReturn(aResponse().withStatus(429)
                .withHeader("Content-Type", "application/json")
                .withBody("{\"error\":{\"code\":\"quota_exceeded\",\"message\":\"over quota\","
                        + "\"retryable\":true}}")));
    }

    /** The internal endpoint refuses the project's run by hand (409), its answer holding {@code text}. */
    private void assertRefused(String workspaceId, UUID projectId, boolean ignoreBackfill, String text) {
        assertConflict(support.runProject(workspaceId, projectId, tomorrow().toString(), ignoreBackfill), text);
    }

    /** A failed discovery run of the project, started a minute before it finished {@code finishedAgo} ago. */
    private UUID insertFailedRun(String workspaceId, UUID projectId, Duration finishedAgo) {
        var finishedAt = Instant.now().minus(finishedAgo);
        var runId = TopicsTestData.newId();
        template.inTransaction(WRITE, handle -> {
            var dao = handle.attach(TopicProjectDAO.class);
            TopicsTestData.startRun(dao, workspaceId, projectId, runId, TopicProject.RunMode.DISCOVERY,
                    finishedAt.minus(Duration.ofMinutes(1)));
            return dao.markFailed(workspaceId, projectId, runId, finishedAt, TopicProject.RunError.LLM_ERROR);
        });
        return runId;
    }

    private Class<?> jobClass(JobKey key) {
        try {
            return jobManager.getScheduler().getJobDetail(key).getJobClass();
        } catch (SchedulerException exception) {
            throw new IllegalStateException(exception);
        }
    }

    private List<? extends Trigger> triggers(Class<?> jobClass) throws SchedulerException {
        return jobManager.getScheduler().getJobKeys(GroupMatcher.anyGroup()).stream()
                .filter(key -> jobClass(key) == jobClass)
                .flatMap(key -> triggers(key).stream())
                .toList();
    }

    private List<? extends Trigger> triggers(JobKey key) {
        try {
            return jobManager.getScheduler().getTriggersOfJob(key);
        } catch (SchedulerException exception) {
            throw new IllegalStateException(exception);
        }
    }

    /**
     * Holds the answers of the stubs that name it until the test releases them. WireMock builds an answer on its own
     * thread before it journals the call, so {@link #arrived()}, not the journal, tells that the call came.
     */
    private static final class HeldAnswer implements ResponseTransformerV2 {

        static final String NAME = "held-answer";

        private volatile CountDownLatch arrived = new CountDownLatch(0);
        private volatile CountDownLatch released = new CountDownLatch(0);

        /** Holds the next answer until {@link #release()}. */
        void hold() {
            arrived = new CountDownLatch(1);
            released = new CountDownLatch(1);
        }

        boolean arrived() {
            return arrived.getCount() == 0;
        }

        void release() {
            released.countDown();
        }

        @Override
        public Response transform(Response response, ServeEvent serveEvent) {
            arrived.countDown();
            try {
                // A cap only: the test releases the answer once its race is done, or when it ends.
                released.await(WAIT.toMillis(), TimeUnit.MILLISECONDS);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
            }
            return response;
        }

        @Override
        public String getName() {
            return NAME;
        }

        @Override
        public boolean applyGlobally() {
            return false;
        }
    }
}
