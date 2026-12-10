package com.comet.opik.api.resources.v1.internal;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.comet.opik.TestConfigUtils;
import com.comet.opik.api.resources.utils.ClickHouseContainerUtils;
import com.comet.opik.api.resources.utils.ClientSupportUtils;
import com.comet.opik.api.resources.utils.ConfigOverrides;
import com.comet.opik.api.resources.utils.MySQLContainerUtils;
import com.comet.opik.api.resources.utils.PostCutoverTraces;
import com.comet.opik.api.resources.utils.RedisContainerUtils;
import com.comet.opik.api.resources.utils.TestDropwizardAppExtensionUtils;
import com.comet.opik.api.resources.utils.TestDropwizardAppExtensionUtils.AppContextConfig;
import com.comet.opik.api.resources.utils.TestDropwizardAppExtensionUtils.CustomConfig;
import com.comet.opik.api.resources.utils.TestUtils;
import com.comet.opik.api.resources.v1.jobs.TopicsDiscoveryJob;
import com.comet.opik.domain.topics.PrototypeVectors;
import com.comet.opik.domain.topics.Topic;
import com.comet.opik.domain.topics.TopicAlgorithm;
import com.comet.opik.domain.topics.TopicEmbedding;
import com.comet.opik.domain.topics.TopicProject;
import com.comet.opik.domain.topics.TopicProjectDAO;
import com.comet.opik.domain.topics.TopicVector;
import com.comet.opik.domain.topics.TopicVectorsDAO;
import com.comet.opik.domain.topics.TopicsFixture;
import com.comet.opik.domain.topics.TopicsMetricsReader;
import com.comet.opik.domain.topics.TopicsRunSubscriber;
import com.comet.opik.domain.topics.TopicsRunsTestSupport;
import com.comet.opik.domain.topics.TopicsTestContainers;
import com.comet.opik.domain.topics.TopicsTestData;
import com.comet.opik.domain.topics.TraceTopic;
import com.comet.opik.domain.topics.TraceTopicsDAO;
import com.comet.opik.extensions.DropwizardAppExtensionProvider;
import com.comet.opik.extensions.RegisterApp;
import com.comet.opik.infrastructure.OpikConfiguration;
import com.comet.opik.infrastructure.db.TransactionTemplateAsync;
import com.comet.opik.infrastructure.inference.InferenceJson;
import com.comet.opik.infrastructure.lock.LockService;
import com.comet.opik.utils.JsonUtils;
import com.fasterxml.jackson.databind.JsonNode;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.junit5.WireMockRuntimeInfo;
import com.redis.testcontainers.RedisContainer;
import io.opentelemetry.sdk.testing.exporter.InMemoryMetricReader;
import jakarta.ws.rs.client.Entity;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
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
import org.slf4j.LoggerFactory;
import org.testcontainers.clickhouse.ClickHouseContainer;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.Network;
import org.testcontainers.mysql.MySQLContainer;
import ru.vyarus.dropwizard.guice.test.ClientSupport;
import ru.vyarus.dropwizard.guice.test.jupiter.ext.TestDropwizardAppExtension;
import ru.vyarus.dropwizard.guice.test.jupiter.param.Jit;
import ru.vyarus.guicey.jdbi3.tx.TransactionTemplate;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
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
import static com.comet.opik.infrastructure.db.TransactionTemplateAsync.READ_ONLY;
import static com.comet.opik.infrastructure.db.TransactionTemplateAsync.WRITE;
import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * The internal topics endpoints ({@link TopicsResource}) against real MySQL, ClickHouse and Redis, with
 * opik-inference's {@code /v1/generate} stubbed in WireMock: a run by hand or a nightly update by hand, which the app's
 * pods run from the stream, and the project and workspace resets. Tests seed {@code topic_vectors} with the fixture's
 * traces moved to end at tomorrow's start.
 */
@DisplayName("topics internal resource")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(DropwizardAppExtensionProvider.class)
class TopicsResourceTest {

    private static final TopicsFixture FIXTURE = TopicsFixture.load();
    /**
     * How long the stub holds a run's LLM call for a delete: the time to delete the project meanwhile, and the run's
     * next 1 s heartbeat (topics.runs.heartbeatInterval's floor) that finds its row gone.
     */
    private static final Duration DELETE_HELD = Duration.ofSeconds(2);
    /** How long the stub holds a run's LLM call for one row write meanwhile. */
    private static final Duration WRITE_HELD = Duration.ofMillis(500);
    private static final String RESET_WAITING = """
            SELECT COUNT(*) FROM information_schema.PROCESSLIST
            WHERE COMMAND = 'Query' AND INFO LIKE '%UPDATE topic_projects%' AND ID <> CONNECTION_ID()
            """;

    private final InMemoryMetricReader metricReader = InMemoryMetricReader.create();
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
        wireMock = new WireMockServer(wireMockConfig().dynamicPort());
        wireMock.start();
        TopicsTestContainers.startAndMigrate(redis, mysql, clickHouse, PostCutoverTraces::migrate);

        app = TestDropwizardAppExtensionUtils.newTestDropwizardAppExtension(AppContextConfig.builder()
                .jdbcUrl(mysql.getJdbcUrl())
                .databaseAnalyticsFactory(ClickHouseContainerUtils.newDatabaseAnalyticsFactory(clickHouse,
                        DATABASE_NAME))
                .runtimeInfo(new WireMockRuntimeInfo(wireMock))
                .redisUrl(redis.getRedisURI())
                .modules(List.of(TopicsMetricsReader.module(metricReader)))
                .customConfigs(List.of(
                        new CustomConfig("databaseAnalyticsDataModel.traceColumnsNonNullable", "true"),
                        // A short async-insert busy window: each small insert would otherwise wait out the buffer
                        // window from config-test.yml. The inserts stay async and waited-for.
                        new CustomConfig("databaseAnalytics.asyncInsertBusyTimeoutMaxMs", "5"),
                        new CustomConfig("databaseAnalytics.asyncInsertBusyTimeoutMinMs", "1"),
                        new CustomConfig("databaseAnalyticsDataModel.tracesDistributedWrapEnabled", "true"),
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
                        new CustomConfig("topics.runs.abandonGrace", "5s")))
                .build());
    }

    private OpikConfiguration opikConfig;
    private TransactionTemplate template;
    private TopicsTestData data;
    private TopicsRunsTestSupport support;
    private final ConfigOverrides overrides = new ConfigOverrides();
    private TopicsDiscoveryJob job;
    private TraceTopicsDAO traceTopicsDAO;
    private TopicVectorsDAO vectorsDAO;
    private TopicAlgorithm algorithm;
    private ClientSupport client;
    private String baseUrl;

    @BeforeAll
    void beforeAll(ClientSupport client, OpikConfiguration opikConfig, TransactionTemplate template,
            TransactionTemplateAsync clickHouseTemplate, LockService lockService, @Jit TopicVectorsDAO vectorsDAO,
            @Jit TopicsDiscoveryJob job, @Jit TraceTopicsDAO traceTopicsDAO, @Jit TopicAlgorithm algorithm) {
        ClientSupportUtils.config(client);
        this.client = client;
        this.baseUrl = TestUtils.getBaseUrl(client);
        this.opikConfig = opikConfig;
        this.template = template;
        this.job = job;
        this.traceTopicsDAO = traceTopicsDAO;
        this.vectorsDAO = vectorsDAO;
        this.algorithm = algorithm;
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

    @AfterEach
    void tearDown() {
        overrides.restoreAll();
        support.releaseAll();
    }

    @Test
    @DisplayName("the run endpoint queues a discovery run and returns its run id, which a pod runs; a second call is "
            + "refused (409) with the planner's reason, and a bad night is refused (400)")
    void runByHand() {
        var workspaceId = support.enabledWorkspace();
        var projectId = TopicsTestData.newId();
        data.seed(workspaceId, projectId, 0, FIXTURE.size(), tomorrowStart());

        var runId = support.runByHand(workspaceId, projectId, tomorrow(), false);

        assertThat(support.awaitSaved(projectId)).isEqualTo(runId);
        assertConflict(support.runProject(workspaceId, projectId, tomorrow().toString(), false),
                "has a topic list");
        assertConflict(support.runProject(support.aiLabelsOnlyWorkspace(), projectId, tomorrow().toString(),
                false), "not opted in");
        for (var night : List.of("yesterday", LocalDate.now(ZoneOffset.UTC).plusDays(2).toString(),
                "-999999999-01-05")) {
            try (var response = support.runProject(workspaceId, TopicsTestData.newId(), night, false)) {
                assertThat(response.getStatus()).isEqualTo(400);
            }
        }
    }

    @Test
    @DisplayName("a run by hand whose window count hits the topics.run.read rows limit is refused (409) as too large, "
            + "and queues nothing")
    void windowCountOverItsGuardIsAConflict() {
        var workspaceId = support.enabledWorkspace();
        var read = opikConfig.getTopics().getRun().getRead();
        var projectId = TopicsTestData.newId();
        // A few rows: the count reads more than the guard's 1 row.
        data.seed(workspaceId, projectId, 0, 10, tomorrowStart());
        var before = data.topicProject(projectId);
        overrides.set(read::getMaxRowsToRead, read::setMaxRowsToRead, 1L);

        assertConflict(support.runProject(workspaceId, projectId, tomorrow().toString(), false),
                "too large to count");

        assertThat(data.topicProject(projectId)).isEqualTo(before);
    }

    @Test
    @DisplayName("an LLM call the service refuses fails the run by hand with llm_error and saves nothing")
    void refusedCallFailsTheRun() {
        var workspaceId = support.enabledWorkspace();
        var projectId = TopicsTestData.newId();
        data.seed(workspaceId, projectId, 0, FIXTURE.size(), tomorrowStart());
        wireMock.stubFor(post(urlEqualTo(GENERATE_PATH)).willReturn(aResponse().withStatus(429)
                .withHeader("Content-Type", "application/json")
                .withBody("{\"error\":{\"code\":\"quota_exceeded\",\"message\":\"over quota\","
                        + "\"retryable\":true}}")));

        var runId = support.runByHand(workspaceId, projectId, tomorrow(), false);

        support.awaitFailed(projectId);
        support.assertProject(projectId, TopicProject.builder().workspaceId(workspaceId).projectId(projectId)
                .runId(runId).runMode(TopicProject.RunMode.DISCOVERY).runStatus(TopicProject.RunStatus.FAILED)
                .runErrorCode(TopicProject.RunError.LLM_ERROR).failedRuns(1).build());
        assertThat(data.topics(projectId)).isEmpty();
        assertThat(data.traceTopics(workspaceId, projectId)).isEmpty();
        assertThat(sum(metricReader, "topics.runs", "status", "failed", "error_code",
                TopicProject.RunError.LLM_ERROR.getValue(), "workspace_id", workspaceId)).isEqualTo(1);
        assertThat(sum(metricReader, "topics.llm.calls", "outcome", "error", "workspace_id", workspaceId))
                .isEqualTo(1);
    }

    @Test
    @DisplayName("a discovery run by hand whose project gets a list while its LLM call is out fails its save with save, "
            + "and leaves that list as it was")
    void listSavedDuringTheRunIsAConflict() {
        var workspaceId = support.enabledWorkspace();
        var projectId = TopicsTestData.newId();
        data.seed(workspaceId, projectId, 0, FIXTURE.size(), tomorrowStart());
        holdTheCall(WRITE_HELD);

        var runId = support.runByHand(workspaceId, projectId, tomorrow(), false);
        awaitCallOut();
        // The endpoint refuses a discovery run on a project with a list: here the list comes after the claim,
        // written as another run's save would write it.
        var listRunId = TopicsTestData.newId();
        template.inTransaction(WRITE, handle -> handle.attach(TopicProjectDAO.class).saveList(workspaceId,
                projectId, null, listRunId, Instant.now(), tomorrowStart(),
                new PrototypeVectors(List.of(TopicsTestData.unit(1)))));
        var before = data.topics(projectId);

        support.awaitFailed(projectId);
        support.assertProject(projectId, TopicProject.builder().workspaceId(workspaceId).projectId(projectId)
                .savedRuns(1).listRunId(listRunId).runId(runId).runMode(TopicProject.RunMode.DISCOVERY)
                .runStatus(TopicProject.RunStatus.FAILED).runErrorCode(TopicProject.RunError.SAVE).failedRuns(1)
                .build());
        TopicsTestData.assertRecursively(data.topics(projectId), before);
        assertThat(sum(metricReader, "topics.runs", "status", "failed", "error_code", "save", "workspace_id",
                workspaceId)).isEqualTo(1);
    }

    @Test
    @DisplayName("a run by hand whose project is deleted while its LLM call is out is stopped by its heartbeat once the "
            + "delete removes its row, is not counted as a failure, and keeps no topics and inserts no trace_topics")
    void projectDeletedDuringTheRun() {
        var workspaceId = support.enabledWorkspace();
        var projectId = support.createProject(workspaceId);
        data.seed(workspaceId, projectId, 0, FIXTURE.size(), tomorrowStart());
        holdTheCall(DELETE_HELD);

        var appender = new ListAppender<ILoggingEvent>();
        var logger = (Logger) LoggerFactory.getLogger(TopicsRunSubscriber.class);
        appender.start();
        logger.addAppender(appender);
        overrides.onRestore(() -> logger.detachAppender(appender));
        var runId = support.runByHand(workspaceId, projectId, tomorrow(), false);
        awaitCallOut();
        support.deleteProject(workspaceId, projectId);

        // The delete removes the project's row: the run's next heartbeat finds it gone and stops the run.
        var stopped = "Topics run '%s' stops, project '%s': its row is no longer running".formatted(runId,
                projectId);
        Awaitility.await().atMost(WAIT).untilAsserted(() -> assertThat(List.copyOf(appender.list))
                .extracting(ILoggingEvent::getFormattedMessage).contains(stopped));
        // The stopped run writes nothing, for a second after its stop.
        Awaitility.await().atMost(WAIT).during(Duration.ofSeconds(1)).pollInterval(Duration.ofMillis(100))
                .untilAsserted(() -> {
                    assertThat(data.topicProject(projectId)).isNull();
                    assertThat(sum(metricReader, "topics.runs", "status", "failed", "workspace_id", workspaceId))
                            .isZero();
                    assertThat(data.topics(projectId)).isEmpty();
                    assertThat(data.traceTopics(workspaceId, projectId)).isEmpty();
                    assertThat(sum(metricReader, "topics.trace_topics.inserts", "workspace_id", workspaceId))
                            .isZero();
                });
    }

    @Test
    @DisplayName("""
            a run by hand's labelling pass gives every live window trace the topic the saved list's labeller \
            gives its stored vector, whatever its keys hold: a relabelled trace (two task versions), a tombstoned \
            one (none), traces tied on a slice bound, traces with an older run's or an arrival row; a trace after \
            the window gets none, and every read runs under its guards""")
    void runLabelsTheWindow() {
        var workspaceId = support.enabledWorkspace();
        var projectId = TopicsTestData.newId();
        data.seed(workspaceId, projectId, 0, FIXTURE.size(), tomorrowStart());
        var traceIds = FIXTURE.traces().traceIds();
        data.relabel(workspaceId, projectId, traceIds.subList(40, 45));
        var tombstoned = traceIds.subList(50, 55);
        data.insertVectorTombstones(workspaceId, projectId, tombstoned, 1);
        // Trace 19 is the first slice's bound: five traces tied on it, and one after the window, with its vector.
        var tied = IntStream.range(0, 5).mapToObj(i -> TopicsTestData.newId()).toList();
        var afterWindow = TopicsTestData.newId();
        vectorsDAO.insert(Stream.concat(tied.stream().map(traceId -> fixtureVector(workspaceId, projectId, 19, traceId,
                createdAt(19))), Stream.of(fixtureVector(workspaceId, projectId, 19, afterWindow,
                        tomorrowStart().plus(Duration.ofHours(1)))))
                .toList()).block();
        // Rows an older run and arrival wrote, each with a topic no list has.
        traceTopicsDAO.insert(IntStream.of(60, 61, 62, 63, 64, 70, 71, 72, 73, 74)
                .mapToObj(i -> TraceTopic.builder()
                        .workspaceId(workspaceId)
                        .projectId(projectId)
                        .traceId(traceIds.get(i))
                        .traceCreatedAt(createdAt(i))
                        .topicId(TopicsTestData.newId())
                        .source(i < 70 ? TraceTopic.Source.RUN : TraceTopic.Source.ARRIVAL)
                        .runId(i < 70 ? TopicsTestData.newId() : null)
                        .build())
                .toList()).block();
        var live = new LinkedHashMap<UUID, float[]>();
        IntStream.range(0, FIXTURE.size()).filter(i -> !tombstoned.contains(traceIds.get(i)))
                .forEach(i -> live.put(traceIds.get(i), vector(i)));
        tied.forEach(traceId -> live.put(traceId, vector(19)));

        support.runByHand(workspaceId, projectId, tomorrow(), false);

        support.awaitLabelsSaved(projectId);
        var project = data.topicProject(projectId);
        var topics = data.topics(projectId);
        assertThat(data.latestTopics(workspaceId, projectId)).isEqualTo(labelled(topics, project, live));
        assertThat(project.labelsFingerprint()).isEqualTo(algorithm.labellerFingerprint(topics,
                project.otherVectors()));
        var run = opikConfig.getTopics().getRun();
        var read = run.getRead();
        for (var page : List.of("topics:read_relabel", "topics:read_stale")) {
            assertThat(data.queryGuards(page, workspaceId)).containsExactly(List.of(
                    String.valueOf(read.getMaxThreads()), String.valueOf(read.getMaxRowsToRead()),
                    String.valueOf(read.getPriority()), String.valueOf(run.getReadTimeout().toSeconds())));
            // A page's memory is mostly the vector column, read in blocks of this size.
            assertThat(data.queryLogSettings(page, workspaceId, "optimize_read_in_order", "max_block_size",
                    "join_use_nulls")).containsExactly(List.of("0", String.valueOf(read.getMaxBlockSize()), "1"));
        }
        assertThat(data.queryGuards("topics:count_and_bounds", workspaceId)).containsExactly(List.of(
                String.valueOf(read.getMaxThreads()), String.valueOf(read.getMaxRowsToRead()),
                String.valueOf(read.getPriority()), String.valueOf(run.getCountTimeout().toSeconds())));
    }

    @Test
    @DisplayName("""
            the night endpoint's nightly update of a saved list runs on a pod and saves the list under its own \
            run with the topics' ids; its labelling pass writes one row of the update only for a trace whose topic \
            changes or is stale: one vectored with no topic, one re-vectored since its topic, one whose topic row is \
            a tombstone; a night that is not a date is refused (400)""")
    void runsANightlyUpdate() {
        var workspaceId = support.enabledWorkspace();
        var projectId = TopicsTestData.newId();
        data.seed(workspaceId, projectId, 0, FIXTURE.size(), tomorrowStart());
        // A list of the night before the update's: the night endpoint refuses a night the list already covers.
        support.runByHand(workspaceId, projectId, tomorrow().minusDays(1), false);
        support.awaitSaved(projectId);
        support.awaitLabelsSaved(projectId);
        var before = data.topics(projectId);
        var labelsBefore = data.latestTopics(workspaceId, projectId);
        var traceIds = FIXTURE.traces().traceIds();
        var unlabelled = TopicsTestData.newId();
        vectorsDAO.insert(List.of(fixtureVector(workspaceId, projectId, 0, unlabelled, createdAt(0)))).block();
        var revectored = traceIds.get(2);
        data.relabel(workspaceId, projectId, List.of(revectored));
        var tombstoned = traceIds.get(5);
        data.insertTraceTopic(workspaceId, projectId, tombstoned, createdAt(5), labelsBefore.get(tombstoned),
                Instant.now(), 1);
        var live = new LinkedHashMap<UUID, float[]>();
        IntStream.range(0, FIXTURE.size()).forEach(i -> live.put(traceIds.get(i), vector(i)));
        live.put(unlabelled, vector(0));
        wireMock.stubFor(post(urlEqualTo(GENERATE_PATH)).willReturn(TopicsTestData.answer(emptyNaming(), 0)));

        try (var response = support.night(workspaceId, projectId, RandomStringUtils.secure().nextAlphabetic(10))) {
            assertThat(response.getStatus()).isEqualTo(400);
        }
        var updateRunId = support.runNight(workspaceId, projectId);

        Awaitility.await().atMost(WAIT).untilAsserted(() -> assertThat(data.topicProject(projectId).listRunId())
                .isEqualTo(updateRunId));
        support.awaitLabelsSaved(projectId);
        var project = data.topicProject(projectId);
        assertThat(project.savedRuns()).isEqualTo(2);
        assertThat(project.runMode()).isEqualTo(TopicProject.RunMode.LABELS);
        var topics = data.topics(projectId);
        // An empty naming keeps each topic's name, definition and birth; the night recounts its size and streak and
        // moves its prototypes.
        assertThat(topics).usingRecursiveFieldByFieldElementComparatorIgnoringFields("lowNights", "size", "vectors")
                .containsExactlyInAnyOrderElementsOf(before);
        var expected = labelled(topics, project, live);
        assertThat(data.latestTopics(workspaceId, projectId)).isEqualTo(expected);
        var written = new HashSet<>(List.of(unlabelled, revectored, tombstoned));
        expected.forEach((traceId, topicId) -> {
            if (!topicId.equals(labelsBefore.get(traceId))) {
                written.add(traceId);
            }
        });
        assertThat(data.rowsOfRun(workspaceId, projectId, updateRunId)).containsOnlyKeys(written)
                .allSatisfy((traceId, rows) -> assertThat(rows).isEqualTo(1));
    }

    @Test
    @DisplayName("the night endpoint's nightly update that leaves no live topic deletes every topic, clears the list, "
            + "keeps the traces' last rows and queues no labelling pass; the next job fire queues a discovery run")
    void nightlyUpdateClearsAnEmptyList() {
        var workspaceId = support.enabledWorkspace();
        var projectId = TopicsTestData.newId();
        data.seed(workspaceId, projectId, 0, FIXTURE.size(), tomorrowStart());
        // One topic whose only vector is far from every trace: no trace tonight, so it retires.
        // A list of the night before the update's: the night endpoint refuses a night the list already covers.
        data.savedList(workspaceId, projectId, tomorrowStart().minus(Duration.ofDays(1)), FIXTURE.size());
        var listRows = insertListRows(workspaceId, projectId);
        support.markLabelsComplete(workspaceId, projectId);
        wireMock.stubFor(post(urlEqualTo(GENERATE_PATH)).willReturn(TopicsTestData.answer(emptyNaming(), 0)));

        var updateRunId = support.runNight(workspaceId, projectId);

        Awaitility.await().atMost(WAIT).untilAsserted(() -> assertThat(data.topicProject(projectId).runStatus())
                .isEqualTo(TopicProject.RunStatus.SAVED));
        var project = data.topicProject(projectId);
        assertThat(project.runId()).isEqualTo(updateRunId);
        assertThat(project.listRunId()).isNull();
        assertThat(project.savedRuns()).isEqualTo(2);
        assertThat(data.topics(projectId)).isEmpty();
        assertThat(data.traceTopics(workspaceId, projectId)).containsExactlyInAnyOrderElementsOf(listRows);

        support.plan(job);

        assertThat(data.topicProject(projectId)).satisfies(planned -> {
            assertThat(planned.runId()).isNotEqualTo(updateRunId);
            assertThat(planned.runMode()).isEqualTo(TopicProject.RunMode.DISCOVERY);
        });
    }

    @Test
    @DisplayName("the project reset forgets a saved list and deletes its topics, so a new discovery run builds one; "
            + "with a run in flight it is refused (409) and changes nothing")
    void resetByHand() {
        var workspaceId = support.enabledWorkspace();
        var projectId = TopicsTestData.newId();
        var inFlight = TopicsTestData.newId();
        data.seed(workspaceId, projectId, 0, FIXTURE.size(), tomorrowStart());
        for (var saved : List.of(projectId, inFlight)) {
            data.savedList(workspaceId, saved, tomorrowStart(), FIXTURE.size());
        }
        queueInFlightUpdate(workspaceId, inFlight);
        var firstRun = data.topicProject(projectId).listRunId();

        try (var response = resetProject(workspaceId, projectId)) {
            assertThat(response.getStatus()).isEqualTo(204);
        }
        assertThat(data.topics(projectId)).isEmpty();
        assertThat(data.topicProject(projectId).listRunId()).isNull();
        support.runByHand(workspaceId, projectId, tomorrow(), false);
        assertThat(support.awaitSaved(projectId)).isNotEqualTo(firstRun);

        var inFlightRow = data.topicProject(inFlight);
        var inFlightTopics = data.topics(inFlight);
        assertConflict(resetProject(workspaceId, inFlight), "a run in flight");
        assertConflict(resetProject(support.aiLabelsOnlyWorkspace(), inFlight), "not opted in");
        TopicsTestData.assertRecursively(data.topicProject(inFlight), inFlightRow);
        TopicsTestData.assertRecursively(data.topics(inFlight), inFlightTopics);
        support.dropQueued(workspaceId, inFlight);
    }

    @Test
    @DisplayName("the workspace reset forgets every saved list of the workspace and deletes its topics, skips and lists "
            + "the projects with a run in flight, and keeps another workspace's lists; a workspace not opted in is "
            + "refused (409)")
    void resetWorkspaceByHand() {
        var workspaceId = support.enabledWorkspace();
        var otherWorkspace = support.enabledWorkspace();
        var first = TopicsTestData.newId();
        var second = TopicsTestData.newId();
        var inFlight = TopicsTestData.newId();
        for (var projectId : List.of(first, second, inFlight)) {
            data.savedList(workspaceId, projectId, tomorrowStart(), FIXTURE.size());
        }
        queueInFlightUpdate(workspaceId, inFlight);
        var otherProject = TopicsTestData.newId();
        data.savedList(otherWorkspace, otherProject, tomorrowStart(), FIXTURE.size());
        var kept = List.of(inFlight, otherProject);
        var keptRows = kept.stream().map(data::topicProject).toList();
        var keptTopics = kept.stream().map(data::topics).toList();

        try (var response = resetWorkspace(workspaceId)) {
            assertThat(response.getStatus()).isEqualTo(200);
            assertThat(response.readEntity(JsonNode.class)).isEqualTo(resetAnswer(2, List.of(inFlight)));
        }
        for (var projectId : List.of(first, second)) {
            assertThat(data.topics(projectId)).isEmpty();
            assertThat(data.topicProject(projectId).listRunId()).isNull();
        }
        TopicsTestData.assertRecursively(kept.stream().map(data::topicProject).toList(), keptRows);
        TopicsTestData.assertRecursively(kept.stream().map(data::topics).toList(), keptTopics);

        assertConflict(resetWorkspace(support.aiLabelsOnlyWorkspace()), "not opted in");
        support.dropQueued(workspaceId, inFlight);
    }

    @Test
    @DisplayName("a project whose row a delete removes while the workspace reset runs is neither reset nor reported in "
            + "flight: the reset waits for the delete")
    void resetWorkspaceWaitsForADelete() throws Exception {
        var workspaceId = support.enabledWorkspace();
        var deleted = TopicsTestData.newId();
        data.savedList(workspaceId, deleted, tomorrowStart(), FIXTURE.size());
        var deleting = new CountDownLatch(1);
        var reset = new CompletableFuture<JsonNode>();
        // Deletes the row and holds its lock, as a project delete can, until the reset waits on it (or ended).
        var delete = CompletableFuture.runAsync(() -> template.inTransaction(WRITE, handle -> {
            handle.attach(TopicProjectDAO.class).deleteByProjects(workspaceId, List.of(deleted));
            deleting.countDown();
            Awaitility.await().atMost(WAIT).pollInterval(Duration.ofMillis(100))
                    .until(() -> reset.isDone() || resetWaiting());
            return null;
        }));
        assertThat(deleting.await(30, TimeUnit.SECONDS)).isTrue();

        CompletableFuture.runAsync(() -> {
            try (var response = resetWorkspace(workspaceId)) {
                assertThat(response.getStatus()).isEqualTo(200);
                reset.complete(response.readEntity(JsonNode.class));
            }
        }).whenComplete((done, error) -> {
            if (error != null) {
                reset.completeExceptionally(error);
            }
        });

        delete.get(30, TimeUnit.SECONDS);
        assertThat(reset.get(30, TimeUnit.SECONDS)).isEqualTo(resetAnswer(0, List.of()));
    }

    /** Another connection's {@code topic_projects} update is executing: the reset waits on the delete's lock. */
    private boolean resetWaiting() {
        return template.inTransaction(READ_ONLY, handle -> handle.createQuery(RESET_WAITING).mapTo(Integer.class)
                .one()) > 0;
    }

    /** Each trace's topic by the saved list's labeller over its stored vector. */
    private Map<UUID, UUID> labelled(List<Topic> topics, TopicProject project, Map<UUID, float[]> vectors) {
        var traceIds = List.copyOf(vectors.keySet());
        var topicIds = algorithm.labeller(topics, project.otherVectors()).label(List.copyOf(vectors.values()));
        return IntStream.range(0, traceIds.size()).boxed()
                .collect(Collectors.toMap(traceIds::get, i -> topicIds[i]));
    }

    /** The fixture's trace {@code i}'s vector. */
    private static float[] vector(int i) {
        int dimensions = TopicEmbedding.DIMENSIONS;
        return Arrays.copyOfRange(FIXTURE.traces().vectors(), i * dimensions, (i + 1) * dimensions);
    }

    /** The fixture's trace {@code i}'s creation time, as seeded to end at tomorrow's start. */
    private static Instant createdAt(int i) {
        var traces = FIXTURE.traces();
        return traces.createdAt().get(i).plus(Duration.between(traces.night(), tomorrowStart()));
    }

    /** A vector row for {@code traceId} created at {@code createdAt}, with the fixture's trace {@code i}'s text and vector. */
    private static TopicVector fixtureVector(String workspaceId, UUID projectId, int i, UUID traceId,
            Instant createdAt) {
        return TopicVector.builder()
                .workspaceId(workspaceId)
                .projectId(projectId)
                .task(TopicEmbedding.SUMMARY_TASK)
                .traceId(traceId)
                .traceCreatedAt(createdAt)
                .taskVersion(1)
                .embedModel(TopicEmbedding.MODEL)
                .embedDimensions(TopicEmbedding.DIMENSIONS)
                .text(FIXTURE.traces().texts()[i])
                .vector(vector(i))
                .build();
    }

    private Response resetProject(String workspaceId, UUID projectId) {
        return client.target("%s/v1/internal/topics/projects/%s/reset".formatted(baseUrl, projectId))
                .queryParam("workspace_id", workspaceId)
                .request(MediaType.APPLICATION_JSON_TYPE)
                .post(Entity.json(""));
    }

    private Response resetWorkspace(String workspaceId) {
        return client.target("%s/v1/internal/topics/reset".formatted(baseUrl))
                .queryParam("workspace_id", workspaceId)
                .request(MediaType.APPLICATION_JSON_TYPE)
                .post(Entity.json(""));
    }

    private static JsonNode resetAnswer(int reset, List<UUID> inFlight) {
        return JsonUtils.valueToTree(Map.of("reset", reset, "skipped_in_flight", inFlight.size(),
                "in_flight_project_ids", inFlight));
    }

    /** A nightly update of the project queued and not yet claimed: a run in flight. */
    private void queueInFlightUpdate(String workspaceId, UUID projectId) {
        template.inTransaction(WRITE, handle -> handle.attach(TopicProjectDAO.class).queue(workspaceId, projectId,
                TopicsTestData.newId(), TopicProject.RunMode.UPDATE, Instant.now()));
    }

    /** Stubs the run's LLM call to answer after {@code held}, so the test changes the project meanwhile. */
    private void holdTheCall(Duration held) {
        wireMock.stubFor(post(urlEqualTo(GENERATE_PATH)).willReturn(TopicsTestData.answer(FIXTURE.discoveryAnswer(),
                0).withFixedDelay((int) held.toMillis())));
    }

    /** Waits until the run's LLM call reached opik-inference, held there by the stub's delay. */
    private void awaitCallOut() {
        Awaitility.await().atMost(WAIT).until(() -> !wireMock.findAll(postRequestedFor(urlEqualTo(GENERATE_PATH)))
                .isEmpty());
    }

    /** A naming answer that changes nothing. */
    private static JsonNode emptyNaming() {
        var naming = InferenceJson.MAPPER.createObjectNode();
        naming.putArray("assign");
        naming.putArray("new");
        naming.putArray("other");
        return naming;
    }

    /**
     * The rows the saved list's run left: every trace seeded for tomorrow's start on the list's first topic, as that
     * run's.
     */
    private List<TraceTopic> insertListRows(String workspaceId, UUID projectId) {
        var listRunId = data.topicProject(projectId).listRunId();
        var topicId = data.topics(projectId).getFirst().id();
        var traces = FIXTURE.traces();
        var shift = Duration.between(traces.night(), tomorrowStart());
        var rows = IntStream.range(0, FIXTURE.size())
                .mapToObj(i -> TraceTopic.builder()
                        .workspaceId(workspaceId)
                        .projectId(projectId)
                        .traceId(traces.traceIds().get(i))
                        .traceCreatedAt(traces.createdAt().get(i).plus(shift))
                        .topicId(topicId)
                        .source(TraceTopic.Source.RUN)
                        .runId(listRunId)
                        .build())
                .toList();
        traceTopicsDAO.insert(rows).block();
        return rows;
    }
}
