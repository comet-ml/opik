package com.comet.opik.api.resources.v1.priv;

import com.comet.opik.api.ProjectTopics;
import com.comet.opik.api.ProjectTopics.DayCount;
import com.comet.opik.api.ProjectTopics.OtherStats;
import com.comet.opik.api.ProjectTopics.TopicStats;
import com.comet.opik.api.Source;
import com.comet.opik.api.TraceSummary;
import com.comet.opik.api.VisibilityMode;
import com.comet.opik.api.resources.utils.AiLabelsTestUtils;
import com.comet.opik.api.resources.utils.AuthTestUtils;
import com.comet.opik.api.resources.utils.ClickHouseContainerUtils;
import com.comet.opik.api.resources.utils.ConfigOverrides;
import com.comet.opik.api.resources.utils.MySQLContainerUtils;
import com.comet.opik.api.resources.utils.PostCutoverTraces;
import com.comet.opik.api.resources.utils.PostCutoverTraces.TraceRow;
import com.comet.opik.api.resources.utils.RedisContainerUtils;
import com.comet.opik.api.resources.utils.TestDropwizardAppExtensionUtils;
import com.comet.opik.api.resources.utils.TestDropwizardAppExtensionUtils.AppContextConfig;
import com.comet.opik.api.resources.utils.TestDropwizardAppExtensionUtils.CustomConfig;
import com.comet.opik.api.resources.utils.TestUtils;
import com.comet.opik.api.resources.utils.TopicsReadTestUtils;
import com.comet.opik.api.resources.utils.TopicsReadTestUtils.Caller;
import com.comet.opik.api.resources.utils.TopicsTraces;
import com.comet.opik.api.resources.utils.WireMockUtils;
import com.comet.opik.api.resources.utils.resources.ProjectResourceClient;
import com.comet.opik.domain.IdGenerator;
import com.comet.opik.domain.TestIdGeneratorFactory;
import com.comet.opik.domain.topics.Topic;
import com.comet.opik.domain.topics.TopicDAO;
import com.comet.opik.domain.topics.TopicEmbedding;
import com.comet.opik.domain.topics.TopicProject;
import com.comet.opik.domain.topics.TopicProjectDAO;
import com.comet.opik.domain.topics.TopicVector;
import com.comet.opik.domain.topics.TopicVectorsDAO;
import com.comet.opik.domain.topics.TopicsMetricsReader;
import com.comet.opik.domain.topics.TopicsTestClock;
import com.comet.opik.domain.topics.TopicsTestContainers;
import com.comet.opik.domain.topics.TopicsTestData;
import com.comet.opik.domain.topics.TraceTopic;
import com.comet.opik.domain.topics.TraceTopicsDAO;
import com.comet.opik.extensions.DropwizardAppExtensionProvider;
import com.comet.opik.extensions.RegisterApp;
import com.comet.opik.infrastructure.OpikConfiguration;
import com.comet.opik.infrastructure.TopicsStage;
import com.comet.opik.infrastructure.auth.RequestContext;
import com.comet.opik.infrastructure.auth.WorkspaceUserPermission;
import com.comet.opik.infrastructure.cache.CacheManager;
import com.comet.opik.infrastructure.db.TransactionTemplateAsync;
import com.comet.opik.podam.PodamFactoryUtils;
import com.comet.opik.utils.JsonUtils;
import com.fasterxml.jackson.databind.JsonNode;
import com.google.inject.AbstractModule;
import com.google.inject.Injector;
import com.redis.testcontainers.RedisContainer;
import io.dropwizard.util.Duration;
import io.opentelemetry.sdk.testing.exporter.InMemoryMetricReader;
import io.r2dbc.spi.ConnectionFactory;
import io.r2dbc.spi.Result;
import jakarta.ws.rs.core.HttpHeaders;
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
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.testcontainers.clickhouse.ClickHouseContainer;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.Network;
import org.testcontainers.mysql.MySQLContainer;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import ru.vyarus.dropwizard.guice.test.ClientSupport;
import ru.vyarus.dropwizard.guice.test.jupiter.ext.TestDropwizardAppExtension;
import ru.vyarus.guicey.jdbi3.tx.TransactionTemplate;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import static com.comet.opik.api.resources.utils.ClickHouseContainerUtils.DATABASE_NAME;
import static com.comet.opik.api.resources.utils.TopicsReadTestUtils.saveRun;
import static com.comet.opik.api.resources.utils.TopicsReadTestUtils.topic;
import static com.comet.opik.infrastructure.RateLimitConfig.LimitConfig;
import static com.comet.opik.infrastructure.db.TransactionTemplateAsync.WRITE;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@code GET /v1/private/topics} and its {@code /trace-summaries} against real MySQL, ClickHouse and Redis, with the
 * day-count caches on. The app's clock is the test's: each test starts at the wall clock's now, so traces the API
 * creates fall on its today, and a test can move it to a day boundary. The app's Topics metrics record into
 * {@link #metricReader}, read as deltas.
 * <p>
 * A saved list, its topics and the {@code trace_topics} rows come from fixtures: only a run writes them, through an LLM
 * call, and a past-day trace needs a {@code created_at} the API sets itself.
 */
@DisplayName("topics read API")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(DropwizardAppExtensionProvider.class)
class TopicsReadResourceTest {

    private static final String RATE_LIMIT_BUCKET = "getProjectTopics";
    private static final int RATE_LIMIT = 3;
    private static final int WINDOW_DAYS = 30;
    private static final String API_DURATION = "topics.api.duration_seconds";
    private static final IdGenerator ID_GENERATOR = TestIdGeneratorFactory.create();

    private final InMemoryMetricReader metricReader = InMemoryMetricReader.createDelta();
    private final TopicsTestClock clock = new TopicsTestClock(Instant.now());

    private final RedisContainer redis = RedisContainerUtils.newRedisContainer();
    // Not reusable, on its own network: the cut-over below changes the traces topology, and a reused container would
    // hand it to the next test class (inserts into a Distributed traces are asynchronous).
    private final Network network = Network.newNetwork();
    private final GenericContainer<?> zookeeper = ClickHouseContainerUtils.newZookeeperContainer(false, network);
    private final ClickHouseContainer clickHouse = ClickHouseContainerUtils.newClickHouseContainer(false, network,
            zookeeper);
    private final MySQLContainer mysql = MySQLContainerUtils.newMySQLContainer();
    private final WireMockUtils.WireMockRuntime wireMock;

    @RegisterApp
    private final TestDropwizardAppExtension app;

    {
        wireMock = WireMockUtils.startWireMock();
        // topics.enabled needs ai-labels, which reads only the cut-over traces table.
        TopicsTestContainers.startAndMigrate(redis, mysql, clickHouse, PostCutoverTraces::migrate);
        app = TestDropwizardAppExtensionUtils.newTestDropwizardAppExtension(AppContextConfig.builder()
                .jdbcUrl(mysql.getJdbcUrl())
                .databaseAnalyticsFactory(ClickHouseContainerUtils.newDatabaseAnalyticsFactory(clickHouse,
                        DATABASE_NAME))
                .runtimeInfo(wireMock.runtimeInfo())
                .redisUrl(redis.getRedisURI())
                .rateLimitEnabled(true)
                .limit(10_000L)
                .workspaceLimit(10_000L)
                .limitDurationInSeconds(60L)
                .customLimits(Map.of(RATE_LIMIT_BUCKET, new LimitConfig("Get-Project-Topics", "get_project_topics",
                        RATE_LIMIT, 60, "You have exceeded the rate limit for this operation.")))
                .modules(List.of(TopicsMetricsReader.module(metricReader), new AbstractModule() {
                    @Override
                    protected void configure() {
                        bind(Clock.class).toInstance(clock);
                    }
                }))
                .customConfigs(List.of(
                        new CustomConfig("databaseAnalyticsDataModel.traceColumnsNonNullable", "true"),
                        // A short async-insert busy window: each small insert would otherwise wait out the buffer
                        // window from config-test.yml. The inserts stay async and waited-for.
                        new CustomConfig("databaseAnalytics.asyncInsertBusyTimeoutMaxMs", "5"),
                        new CustomConfig("databaseAnalytics.asyncInsertBusyTimeoutMinMs", "1"),
                        new CustomConfig("databaseAnalyticsDataModel.tracesDistributedWrapEnabled", "true"),
                        new CustomConfig("aiLabels.enabled", "true"),
                        new CustomConfig("inference.url", wireMock.server().baseUrl()),
                        new CustomConfig("inference.credential", "test-credential"),
                        new CustomConfig("aiLabels.tickInterval", "1h"),
                        new CustomConfig("aiLabels.healthInterval", "1h"),
                        new CustomConfig("topics.enabled", "true"),
                        new CustomConfig("topics.run.windowDays", String.valueOf(WINDOW_DAYS)),
                        new CustomConfig("topics.vectors.tickInterval", "1h"),
                        new CustomConfig("topics.discovery.enabled", "false"),
                        new CustomConfig("cacheManager.enabled", "true"),
                        new CustomConfig("cacheManager.caches.topics_day_counts", "PT5M"),
                        new CustomConfig("cacheManager.caches.topics_vector_counts", "PT5M")))
                .build());
    }

    private String baseUrl;
    private ClientSupport client;
    private TopicsReadTestUtils topics;
    private TransactionTemplate template;
    private TraceTopicsDAO traceTopicsDAO;
    private TopicVectorsDAO vectorsDAO;
    private TopicsTestData data;
    private OpikConfiguration opikConfig;
    private final ConfigOverrides overrides = new ConfigOverrides();
    private ConnectionFactory connectionFactory;
    private CacheManager cacheManager;

    @BeforeAll
    void setUpAll(ClientSupport client, Injector injector, OpikConfiguration opikConfig) {
        this.client = client;
        this.baseUrl = TestUtils.getBaseUrl(client);
        this.template = injector.getInstance(TransactionTemplate.class);
        this.traceTopicsDAO = injector.getInstance(TraceTopicsDAO.class);
        this.vectorsDAO = injector.getInstance(TopicVectorsDAO.class);
        // Only for its tombstones, which need no seeded traces.
        this.data = new TopicsTestData(template, injector.getInstance(TransactionTemplateAsync.class), vectorsDAO,
                new TopicsTestData.Traces(List.of(), List.of(), new String[0], new float[0], Instant.now()));
        this.connectionFactory = injector.getInstance(ConnectionFactory.class);
        this.cacheManager = injector.getInstance(CacheManager.class);
        this.opikConfig = opikConfig;
        this.topics = new TopicsReadTestUtils(wireMock.server(), client, baseUrl,
                new ProjectResourceClient(client, baseUrl, PodamFactoryUtils.newPodamFactory()), opikConfig);
    }

    @AfterAll
    void afterAll() {
        wireMock.server().stop();
        clickHouse.stop();
        zookeeper.stop();
        network.close();
    }

    @BeforeEach
    void setUp() {
        clock.set(Instant.now());
        // The reader is a delta one: this drops what earlier tests recorded.
        metricReader.collectAllMetrics();
    }

    @AfterEach
    void tearDown() {
        overrides.restoreAll();
        opikConfig.getTopics().setEnabled(true);
    }

    @Test
    @DisplayName("ready: per topic counts, shares, ranks, series and New as seeded; a retired topic's rows count as "
            + "Other; rows outside the window do not count; a run's rows count without its topic_runs row")
    void ready() {
        var caller = topics.caller();
        var projectId = topics.project(caller);
        topics.optIn(caller.workspaceId());
        var today = today();
        var discovery = today.minusDays(20);
        var first = topic(caller.workspaceId(), projectId, discovery);
        var newborn = topic(caller.workspaceId(), projectId, today.minusDays(3));
        var largest = topic(caller.workspaceId(), projectId, discovery);
        // Retired since: no topics row, its trace_topics rows remain.
        var retired = topic(caller.workspaceId(), projectId, discovery);
        var lastRun = Instant.now().truncatedTo(ChronoUnit.MICROS);
        var saved = ID_GENERATOR.generateId();
        template.inTransaction(WRITE, handle -> {
            var firstRun = ID_GENERATOR.generateId();
            saveRun(handle, caller.workspaceId(), projectId, firstRun,
                    discovery.atTime(2, 0).toInstant(ZoneOffset.UTC));
            handle.attach(TopicProjectDAO.class).saveList(caller.workspaceId(), projectId, firstRun, saved, lastRun,
                    startOf(today), null);
            handle.attach(TopicDAO.class).insertTopics(List.of(first, newborn, largest));
            return null;
        });
        var rows = new ArrayList<TraceTopic>();
        rows.addAll(run(caller.workspaceId(), projectId, first.id(), today.minusDays(25), 1, saved));
        rows.addAll(run(caller.workspaceId(), projectId, first.id(), today.minusDays(1), 3, saved));
        rows.addAll(run(caller.workspaceId(), projectId, first.id(), today, 2, saved));
        rows.addAll(run(caller.workspaceId(), projectId, newborn.id(), today, 4, saved));
        rows.add(arrival(caller.workspaceId(), projectId, ID_GENERATOR.generateId(), noon(today), newborn.id()));
        rows.addAll(run(caller.workspaceId(), projectId, largest.id(), today.minusDays(1), 10, saved));
        rows.addAll(run(caller.workspaceId(), projectId, retired.id(), today.minusDays(1), 2, saved));
        rows.addAll(run(caller.workspaceId(), projectId, TraceTopic.OTHER, today, 1, saved));
        rows.addAll(run(caller.workspaceId(), projectId, first.id(), today.minusDays(30), 5, saved));
        insertShown(rows);

        var body = topics.get(caller, projectId);

        long total = 24;
        assertThat(body).isEqualTo(readyBody(lastRun, total, today.minusDays(25),
                Map.of(today.minusDays(1), 2L, today, 1L),
                stats(largest, 1, total, false, Map.of(today.minusDays(1), 10L)),
                stats(first, 2, total, false, Map.of(today.minusDays(25), 1L, today.minusDays(1), 3L, today, 2L)),
                stats(newborn, 3, total, true, Map.of(today, 5L))));
        assertThat(durationStatuses()).containsExactly("ready");
        assertThat(topicsCounts(caller.workspaceId())).isPositive();
    }

    @ParameterizedTest
    @CsvSource({"0, 0", "86399999, 0", "-1, -1"})
    @DisplayName("today is the UTC date of the request, from its first to its last millisecond")
    void today(long millisAfterMidnight, long dayOffset) {
        var caller = topics.caller();
        var projectId = topics.project(caller);
        var midnight = startOf(today());
        var expectedToday = today().plusDays(dayOffset);
        clock.set(midnight.plusMillis(millisAfterMidnight));

        var body = topics.get(caller, projectId);

        assertThat(body).isEqualTo(window(expectedToday).status(ProjectTopics.Status.DISABLED).build());
        assertThat(durationStatuses()).containsExactly("disabled");
        assertThat(topicsCounts(caller.workspaceId())).isZero();
    }

    @Test
    @DisplayName("collecting, queued: no live topic and no run; the window's vectors and the discovery run's minimum, "
            + "without the ready fields, attempt or last_run_at")
    void collecting() {
        var caller = topics.caller();
        var projectId = topics.project(caller);
        topics.optIn(caller.workspaceId());
        var today = today();
        vectorsDAO.insert(List.of(
                vector(caller.workspaceId(), projectId, today),
                vector(caller.workspaceId(), projectId, today.minusDays(29)),
                vector(caller.workspaceId(), projectId, today.minusDays(30)))).block();

        assertBody(caller, projectId, collecting(2L).build());
        assertThat(durationStatuses()).containsExactly("collecting");
    }

    @Test
    @DisplayName("collecting, building: the project's attempt is running, so attempt is running; the failed attempt "
            + "before it does not count")
    void collectingBuilding() {
        var caller = topics.caller();
        var projectId = topics.project(caller);
        topics.optIn(caller.workspaceId());
        var startedAt = Instant.now().truncatedTo(ChronoUnit.MICROS);
        attempt(caller.workspaceId(), projectId, TopicProject.RunStatus.FAILED, startedAt.minus(1, ChronoUnit.DAYS));
        attempt(caller.workspaceId(), projectId, TopicProject.RunStatus.RUNNING, startedAt);

        assertBody(caller, projectId, collecting(0L).attempt(attempt(ProjectTopics.Attempt.Status.RUNNING)).build());
    }

    @Test
    @DisplayName("collecting, failed: the project's attempt failed, so attempt is failed")
    void collectingFailed() {
        var caller = topics.caller();
        var projectId = topics.project(caller);
        topics.optIn(caller.workspaceId());
        attempt(caller.workspaceId(), projectId, TopicProject.RunStatus.FAILED,
                Instant.now().truncatedTo(ChronoUnit.MICROS));

        assertBody(caller, projectId, collecting(0L).attempt(attempt(ProjectTopics.Attempt.Status.FAILED)).build());
    }

    @Test
    @DisplayName("collecting, built with no topics: the project's attempt saved and left no live topic, so no attempt "
            + "and last_run_at set; the failed attempt before it does not count")
    void collectingBuiltWithNoTopics() {
        var caller = topics.caller();
        var projectId = topics.project(caller);
        topics.optIn(caller.workspaceId());
        var savedAt = Instant.now().truncatedTo(ChronoUnit.MICROS);
        attempt(caller.workspaceId(), projectId, TopicProject.RunStatus.FAILED, savedAt.minus(1, ChronoUnit.DAYS));
        savedRun(caller.workspaceId(), projectId, ID_GENERATOR.generateId(), savedAt);

        assertBody(caller, projectId, collecting(0L).lastRunAt(savedAt).build());
    }

    @Test
    @DisplayName("collecting, failed after saved: a run saved and left no live topic, then the project's attempt "
            + "failed, so attempt is failed and last_run_at is set")
    void collectingFailedAfterSaved() {
        var caller = topics.caller();
        var projectId = topics.project(caller);
        topics.optIn(caller.workspaceId());
        var startedAt = Instant.now().truncatedTo(ChronoUnit.MICROS);
        var savedAt = startedAt.minus(1, ChronoUnit.DAYS);
        savedRun(caller.workspaceId(), projectId, ID_GENERATOR.generateId(), savedAt);
        attempt(caller.workspaceId(), projectId, TopicProject.RunStatus.FAILED, startedAt);

        assertBody(caller, projectId, collecting(0L).lastRunAt(savedAt)
                .attempt(attempt(ProjectTopics.Attempt.Status.FAILED)).build());
    }

    @Test
    @DisplayName("disabled, also with live topics: no topics, other, vectors_in_window or attempt; ready has no "
            + "attempt either, also while the project's attempt is running")
    void noAttemptUnlessCollecting() {
        var caller = topics.caller();
        var projectId = topics.project(caller);
        var live = topic(caller.workspaceId(), projectId, today().minusDays(1));
        var savedAt = Instant.now().truncatedTo(ChronoUnit.MICROS);
        template.inTransaction(WRITE, handle -> {
            handle.attach(TopicDAO.class).insertTopics(List.of(live));
            saveRun(handle, caller.workspaceId(), projectId, ID_GENERATOR.generateId(), savedAt);
            return null;
        });
        // In ai-labels, not yet in topics.enabledWorkspaces: disabled.
        AiLabelsTestUtils.setEnabled(opikConfig.getAiLabels(), caller.workspaceId(), true);
        attempt(caller.workspaceId(), projectId, TopicProject.RunStatus.RUNNING,
                Instant.now().truncatedTo(ChronoUnit.MICROS));

        assertBody(caller, projectId, window(today()).status(ProjectTopics.Status.DISABLED).build());
        assertThat(topicsCounts(caller.workspaceId())).isZero();
        topics.optIn(caller.workspaceId());
        assertBody(caller, projectId, readyBody(savedAt, 0, null, Map.of(), stats(live, 1, 0, false, Map.of())));
    }

    @Test
    @DisplayName("too_large without Retry-After when the counts read hits its rows limit (max_rows_to_read); a read "
            + "after the limit is back is not served from the cache")
    void clickHouseRowsLimitIsTooLarge() {
        var caller = topics.caller();
        var ready = readyProject(caller);
        var read = opikConfig.getTopics().getRead();
        overrides.set(read::getMaxRowsToRead, read::setMaxRowsToRead, 1L);
        try (var response = topics.request(caller, ready.projectId()).get()) {
            assertTooLarge(response);
        }
        assertThat(durationStatuses()).containsExactly("too_large");

        // The limit back: the read is not served from the cache.
        overrides.restoreAll();
        assertThat(topics.get(caller, ready.projectId())).isEqualTo(readyBody(ready.savedAt(), 3, today(), Map.of(),
                stats(ready.topic(), 1, 3, false, Map.of(today(), 3L))));
    }

    @Test
    @DisplayName("too_large without Retry-After when the collecting count hits its memory limit (max_memory_usage)")
    void clickHouseMemoryLimitIsTooLarge() {
        var caller = topics.caller();
        var projectId = topics.project(caller);
        topics.optIn(caller.workspaceId());
        vectorsDAO.insert(List.of(vector(caller.workspaceId(), projectId, today()))).block();
        var read = opikConfig.getTopics().getRead();
        overrides.set(read::getMaxMemoryUsage, read::setMaxMemoryUsage, 1L);

        try (var response = topics.request(caller, projectId).get()) {
            assertTooLarge(response);
        }
    }

    @Test
    @DisplayName("a spent read budget is a 503 with Retry-After, status error")
    void spentBudgetIsBusy() {
        var caller = topics.caller();
        var ready = readyProject(caller);
        var read = opikConfig.getTopics().getRead();
        overrides.set(read::getBudget, read::setBudget, Duration.milliseconds(1));

        try (var response = topics.request(caller, ready.projectId()).get()) {
            assertThat(response.getStatus()).isEqualTo(503);
            assertThat(response.getHeaderString(HttpHeaders.RETRY_AFTER)).isEqualTo("5");
        }
        assertThat(durationStatuses()).containsExactly("error");
    }

    @Test
    @DisplayName("window edges: the first instant is in, one microsecond before it and the end are out; the last "
            + "microsecond of a day counts on that day")
    void windowEdges() {
        var caller = topics.caller();
        var live = liveProject(caller, 1);
        var topicId = live.topics().getFirst().id();
        var from = startOf(today().minusDays(WINDOW_DAYS - 1L));
        var to = startOf(today().plusDays(1));
        insertShown(Stream.of(from, from.minus(1, ChronoUnit.MICROS), to, to.minus(1, ChronoUnit.MICROS))
                .map(createdAt -> arrival(caller.workspaceId(), live.projectId(), ID_GENERATOR.generateId(),
                        createdAt, topicId))
                .toList());

        assertThat(topics.get(caller, live.projectId())).isEqualTo(readyBody(live.savedAt(), 2,
                today().minusDays(WINDOW_DAYS - 1L), Map.of(), stats(live.topics().getFirst(), 1, 2, false,
                        Map.of(today().minusDays(WINDOW_DAYS - 1L), 1L, today(), 1L))));
    }

    @Test
    @DisplayName("a trace counts once, by its latest row: a run after an arrival wins, an arrival after a run wins; a "
            + "later run's row wins over an earlier one's, and a trace only an earlier run labelled keeps its topic")
    void latestRowWins() {
        var caller = topics.caller();
        var live = liveProject(caller, 3);
        var arrivalTopic = live.topics().getFirst();
        var runTopic = live.topics().get(1);
        var laterTopic = live.topics().getLast();
        var arrivalThenRun = ID_GENERATOR.generateId();
        var runThenArrival = ID_GENERATOR.generateId();
        var relabelled = ID_GENERATOR.generateId();
        var noon = noon(today());
        insertShown(List.of(
                arrival(caller.workspaceId(), live.projectId(), arrivalThenRun, noon, arrivalTopic.id()),
                run(caller.workspaceId(), live.projectId(), runThenArrival, noon, runTopic.id(), live.runId()),
                run(caller.workspaceId(), live.projectId(), relabelled, noon, runTopic.id(), live.runId()),
                run(caller.workspaceId(), live.projectId(), ID_GENERATOR.generateId(), noon, runTopic.id(),
                        live.runId())));
        insertShown(List.of(
                run(caller.workspaceId(), live.projectId(), arrivalThenRun, noon, runTopic.id(), live.runId()),
                arrival(caller.workspaceId(), live.projectId(), runThenArrival, noon, arrivalTopic.id()),
                run(caller.workspaceId(), live.projectId(), relabelled, noon, laterTopic.id(),
                        ID_GENERATOR.generateId())));

        // Each trace once: runThenArrival in arrivalTopic; arrivalThenRun and the unrelabelled one in runTopic;
        // relabelled in laterTopic. Ties rank by born, then id: all three were born the same day.
        long total = 4;
        var sameCount = Stream.of(arrivalTopic, laterTopic)
                .sorted(Comparator.comparing(topic -> topic.id().toString()))
                .toList();
        assertThat(topics.get(caller, live.projectId())).isEqualTo(readyBody(live.savedAt(), total, today(), Map.of(),
                stats(runTopic, 1, total, false, Map.of(today(), 2L)),
                stats(sameCount.getFirst(), 2, total, false, Map.of(today(), 1L)),
                stats(sameCount.getLast(), 3, total, false, Map.of(today(), 1L))));
    }

    @Test
    @DisplayName("a trace whose latest row is a tombstone counts nowhere, not in its topic, not in Other; a trace whose "
            + "tombstone is older than its live row counts")
    void tombstoneCountsNowhere() {
        var caller = topics.caller();
        var live = liveProject(caller, 1);
        var topic = live.topics().getFirst();
        var deleted = ID_GENERATOR.generateId();
        var revived = ID_GENERATOR.generateId();
        var noon = noon(today());
        insertShown(List.of(
                run(caller.workspaceId(), live.projectId(), deleted, noon, topic.id(), live.runId()),
                run(caller.workspaceId(), live.projectId(), ID_GENERATOR.generateId(), noon, topic.id(),
                        live.runId())));
        TopicsTraces.tombstone(connectionFactory, caller.workspaceId(), live.projectId(), deleted, noon, topic.id());
        TopicsTraces.tombstone(connectionFactory, caller.workspaceId(), live.projectId(), revived, noon, topic.id());
        // TopicsTraces stamps a tombstone a day ahead: a live row stamped after it is the trace's latest row.
        insertShown(List.of(run(caller.workspaceId(), live.projectId(), revived, noon, topic.id(), live.runId())
                .toBuilder().lastUpdatedAt(Instant.now().plus(2, ChronoUnit.DAYS)).build()));

        assertThat(topics.get(caller, live.projectId())).isEqualTo(readyBody(live.savedAt(), 2, today(), Map.of(),
                stats(topic, 1, 2, false, Map.of(today(), 2L))));
    }

    @Test
    @DisplayName("a trace's run row wins over its arrival row stamped at the same time")
    void runRowWinsATie() {
        var caller = topics.caller();
        var live = liveProject(caller, 2);
        var runTopic = live.topics().getFirst();
        var arrivalTopic = live.topics().getLast();
        var traceId = ID_GENERATOR.generateId();
        var noon = noon(today());
        var stamped = Instant.now().truncatedTo(ChronoUnit.MICROS);
        insertShown(List.of(
                arrival(caller.workspaceId(), live.projectId(), traceId, noon, arrivalTopic.id()).toBuilder()
                        .lastUpdatedAt(stamped).build(),
                run(caller.workspaceId(), live.projectId(), traceId, noon, runTopic.id(), live.runId()).toBuilder()
                        .lastUpdatedAt(stamped).build()));

        assertThat(topics.get(caller, live.projectId())).isEqualTo(readyBody(live.savedAt(), 1, today(), Map.of(),
                stats(runTopic, 1, 1, false, Map.of(today(), 1L)),
                stats(arrivalTopic, 2, 1, false, Map.of())));
    }

    @Test
    @DisplayName("only the traces Logs shows count: source sdk, or unknown from before sources, with visibility "
            + "default; experiment, playground, optimization, evaluator and hidden traces have rows but do not count")
    void onlyTracesLogsShows() {
        var caller = topics.caller();
        var live = liveProject(caller, 1);
        var topic = live.topics().getFirst();
        var noon = noon(today());
        var kinds = List.of(
                List.of(Source.SDK.getValue(), VisibilityMode.DEFAULT.getValue()),
                List.of(Source.UNKNOWN_VALUE, VisibilityMode.DEFAULT.getValue()),
                List.of(Source.EXPERIMENT.getValue(), VisibilityMode.DEFAULT.getValue()),
                List.of(Source.PLAYGROUND.getValue(), VisibilityMode.DEFAULT.getValue()),
                List.of(Source.OPTIMIZATION.getValue(), VisibilityMode.DEFAULT.getValue()),
                List.of(Source.EVALUATOR.getValue(), VisibilityMode.HIDDEN.getValue()),
                List.of(Source.EXPERIMENT.getValue(), VisibilityMode.HIDDEN.getValue()),
                List.of(Source.SDK.getValue(), VisibilityMode.HIDDEN.getValue()));
        var rows = new ArrayList<TraceTopic>();
        var traces = new ArrayList<TraceRow>();
        for (var kind : kinds) {
            var row = arrival(caller.workspaceId(), live.projectId(), ID_GENERATOR.generateId(), noon, topic.id());
            rows.add(row);
            traces.add(new TraceRow(caller.workspaceId(), live.projectId(), row.traceId(), noon, kind.getFirst(),
                    kind.getLast()));
        }
        traceTopicsDAO.insert(rows).block();
        PostCutoverTraces.insertTraces(connectionFactory, traces);

        assertThat(topics.get(caller, live.projectId())).isEqualTo(readyBody(live.savedAt(), 2, today(), Map.of(),
                stats(topic, 1, 2, false, Map.of(today(), 2L))));
    }

    @Test
    @DisplayName("the same project id under another workspace is not counted")
    void otherWorkspace() {
        var caller = topics.caller();
        var live = liveProject(caller, 1);
        var topic = live.topics().getFirst();
        var noon = noon(today());
        var otherWorkspaceId = ID_GENERATOR.generateId().toString();
        insertShown(List.of(
                arrival(caller.workspaceId(), live.projectId(), ID_GENERATOR.generateId(), noon, topic.id()),
                arrival(otherWorkspaceId, live.projectId(), ID_GENERATOR.generateId(), noon, topic.id())));

        assertThat(topics.get(caller, live.projectId())).isEqualTo(readyBody(live.savedAt(), 1, today(), Map.of(),
                stats(topic, 1, 1, false, Map.of(today(), 1L))));
    }

    @Test
    @DisplayName("a second read of a ready project is served from the cache: rows written since do not show until a "
            + "new saved run, whose read counts them")
    void readyCountsAreCachedUntilANewRun() {
        var caller = topics.caller();
        var ready = readyProject(caller);
        var first = topics.get(caller, ready.projectId());
        awaitCached("topics_day_counts:-%s-%s-%s-%s".formatted(caller.workspaceId(), ready.projectId(),
                ready.runId(), startOf(today().minusDays(WINDOW_DAYS - 1L))));
        insertShown(run(caller.workspaceId(), ready.projectId(), ready.topic().id(), today(), 2, ready.runId()));

        assertThat(topics.get(caller, ready.projectId())).isEqualTo(first);

        var nextRun = ID_GENERATOR.generateId();
        var nextSavedAt = Instant.now().truncatedTo(ChronoUnit.MICROS);
        template.inTransaction(WRITE, handle -> handle.attach(TopicProjectDAO.class).saveList(caller.workspaceId(),
                ready.projectId(), ready.runId(), nextRun, nextSavedAt, startOf(today()), null));
        assertThat(topics.get(caller, ready.projectId())).isEqualTo(readyBody(nextSavedAt, 5, today(), Map.of(),
                stats(ready.topic(), 1, 5, false, Map.of(today(), 5L))));
    }

    @Test
    @DisplayName("a second read of a collecting project counts its vectors from the cache")
    void collectingCountIsCached() {
        var caller = topics.caller();
        var projectId = topics.project(caller);
        topics.optIn(caller.workspaceId());
        vectorsDAO.insert(List.of(vector(caller.workspaceId(), projectId, today()))).block();
        assertBody(caller, projectId, collecting(1L).build());
        awaitCached("topics_vector_counts:-%s-%s-%s".formatted(caller.workspaceId(), projectId,
                startOf(today().minusDays(WINDOW_DAYS - 1L))));
        vectorsDAO.insert(List.of(vector(caller.workspaceId(), projectId, today()))).block();

        assertBody(caller, projectId, collecting(1L).build());
    }

    @Test
    @DisplayName("404 for a project of another workspace, with no ClickHouse read and no duration")
    void otherWorkspacesProject() {
        var caller = topics.caller();
        var projectId = topics.project(topics.caller());

        try (var response = topics.request(caller, projectId).get()) {
            assertThat(response.getStatus()).isEqualTo(404);
        }
        assertThat(durationStatuses()).isEmpty();
        assertThat(topicsCounts(caller.workspaceId())).isZero();
    }

    @Test
    @DisplayName("400 without project_id")
    void noProjectId() {
        var caller = topics.caller();

        try (var response = client.target(TopicsReadTestUtils.RESOURCE_PATH.formatted(baseUrl)).request()
                .header(HttpHeaders.AUTHORIZATION, caller.apiKey())
                .header(RequestContext.WORKSPACE_HEADER, caller.workspaceName())
                .get()) {
            assertThat(response.getStatus()).isEqualTo(400);
        }
    }

    @Test
    @DisplayName("501 with no body when topics are off, before the project check")
    void topicsOff() {
        var caller = topics.caller();
        opikConfig.getTopics().setEnabled(false);

        try (var response = topics.request(caller, ID_GENERATOR.generateId()).get()) {
            assertThat(response.getStatus()).isEqualTo(501);
            assertThat(response.hasEntity()).isFalse();
        }
    }

    @ParameterizedTest
    @CsvSource({
            "true, unstaged, true", "true, vectors, false", "true, nightly, false", "true, unlisted, false",
            "true, ai-labels-off, false", "false, unstaged, false", "false, vectors, false",
            "false, unlisted, false"})
    @DisplayName("the toggles' topics_enabled is topics.enabled and the caller's workspace eligible at the ui stage, "
            + "which a workspace listed without a stage is, while it is enabled for ai-labels; when false, the API "
            + "answers 501 or status disabled")
    void togglesTopicsEnabled(boolean enabled, String listed, boolean expected) {
        var caller = topics.caller();
        var projectId = topics.project(caller);
        switch (listed) {
            case "unlisted" -> {
            }
            case "unstaged" -> topics.optIn(caller.workspaceId());
            case "ai-labels-off" -> {
                topics.optIn(caller.workspaceId());
                AiLabelsTestUtils.setEnabled(opikConfig.getAiLabels(), caller.workspaceId(), false);
            }
            default -> topics.optIn(caller.workspaceId(), TopicsStage.fromConfigName(listed).orElseThrow());
        }
        opikConfig.getTopics().setEnabled(enabled);

        try (var response = client.target("%s/v1/private/toggles/".formatted(baseUrl))
                .request()
                .header(HttpHeaders.AUTHORIZATION, caller.apiKey())
                .header(RequestContext.WORKSPACE_HEADER, caller.workspaceName())
                .get()) {
            assertThat(response.getStatus()).isEqualTo(200);
            assertThat(response.readEntity(JsonNode.class).get("topics_enabled").asBoolean()).isEqualTo(expected);
        }
        try (var response = topics.request(caller, projectId).get()) {
            if (!enabled) {
                assertThat(response.getStatus()).isEqualTo(501);
                return;
            }
            assertThat(response.getStatus()).isEqualTo(200);
            assertThat(response.readEntity(ProjectTopics.class)).isEqualTo(expected
                    ? collecting(0L).build()
                    : window(today()).status(ProjectTopics.Status.DISABLED).build());
        }
    }

    @Test
    @DisplayName("403 without the project data view permission")
    void forbidden() {
        var caller = new Caller(RandomStringUtils.secure().nextAlphanumeric(32),
                RandomStringUtils.secure().nextAlphanumeric(20), ID_GENERATOR.generateId().toString());
        AuthTestUtils.mockTargetWorkspaceDenyPermission(wireMock.server(), caller.apiKey(), caller.workspaceName(),
                WorkspaceUserPermission.PROJECT_DATA_VIEW.getValue());

        try (var response = topics.request(caller, ID_GENERATOR.generateId()).get()) {
            assertThat(response.getStatus()).isEqualTo(403);
        }
    }

    @Test
    @DisplayName("429 after the workspace's limit of requests")
    void rateLimited() {
        var caller = topics.caller();
        var projectId = topics.project(caller);

        for (int i = 0; i < RATE_LIMIT; i++) {
            try (var response = topics.request(caller, projectId).get()) {
                assertThat(response.getStatus()).isEqualTo(200);
            }
        }
        try (var response = topics.request(caller, projectId).get()) {
            assertThat(response.getStatus()).isEqualTo(429);
        }
    }

    @Test
    @DisplayName("summaries: the stored text of each asked trace of the project, of its highest live task version; a "
            + "trace not asked for, with no summary, deleted, or of another project, workspace or task is left out")
    void traceSummaries() {
        var caller = topics.caller();
        var projectId = topics.project(caller);
        topics.optIn(caller.workspaceId());
        var labelledOnce = vector(caller.workspaceId(), projectId, today());
        var labelledTwice = vector(caller.workspaceId(), projectId, today().minusDays(8));
        var relabelled = otherText(labelledTwice).taskVersion(labelledTwice.taskVersion() + 1).build();
        var oldestAsked = vector(caller.workspaceId(), projectId, today().minusDays(16));
        var notAsked = vector(caller.workspaceId(), projectId, today());
        var deleted = vector(caller.workspaceId(), projectId, today());
        var otherProjects = vector(caller.workspaceId(), topics.project(caller), today());
        var otherWorkspaces = vector(ID_GENERATOR.generateId().toString(), projectId, today());
        var otherTasks = vector(caller.workspaceId(), projectId, today()).toBuilder()
                .task(RandomStringUtils.secure().nextAlphanumeric(10)).build();
        vectorsDAO.insert(List.of(labelledOnce, relabelled, labelledTwice, oldestAsked, notAsked, deleted,
                otherProjects, otherWorkspaces, otherTasks)).block();
        data.insertVectorTombstones(caller.workspaceId(), projectId, List.of(deleted.traceId()), 60);

        var actual = topics.summaries(caller, projectId, Stream.concat(
                Stream.of(labelledOnce, labelledTwice, oldestAsked, deleted, otherProjects, otherWorkspaces,
                        otherTasks).map(TopicVector::traceId),
                Stream.of(ID_GENERATOR.generateId())).toList());

        assertThat(actual).containsExactlyInAnyOrder(summary(labelledOnce), summary(relabelled),
                summary(oldestAsked));
    }

    @Test
    @DisplayName("summaries: a vector written again under the same task version answers with its latest text")
    void traceSummariesLatestRowWins() {
        var caller = topics.caller();
        var projectId = topics.project(caller);
        topics.optIn(caller.workspaceId());
        var first = vector(caller.workspaceId(), projectId, today());
        var latest = otherText(first).build();
        vectorsDAO.insert(List.of(first)).block();
        vectorsDAO.insert(List.of(latest)).block();

        assertThat(topics.summaries(caller, projectId, List.of(first.traceId()))).containsExactly(summary(latest));
    }

    @Test
    @DisplayName("summaries: none for a workspace not at the ui stage, and for an empty list of ids")
    void traceSummariesEmpty() {
        var caller = topics.caller();
        var projectId = topics.project(caller);
        topics.optIn(caller.workspaceId(), TopicsStage.NIGHTLY);
        var vector = vector(caller.workspaceId(), projectId, today());
        vectorsDAO.insert(List.of(vector)).block();

        assertThat(topics.summaries(caller, projectId, List.of(vector.traceId()))).isEmpty();
        topics.optIn(caller.workspaceId());
        assertThat(topics.summaries(caller, projectId, List.of())).isEmpty();
        assertThat(topics.summaries(caller, projectId, List.of(vector.traceId()))).containsExactly(summary(vector));
    }

    @Test
    @DisplayName("summaries: 503 with Retry-After when the read hits its memory limit")
    void traceSummariesBusy() {
        var caller = topics.caller();
        var projectId = topics.project(caller);
        topics.optIn(caller.workspaceId());
        var vector = vector(caller.workspaceId(), projectId, today());
        vectorsDAO.insert(List.of(vector)).block();
        var read = opikConfig.getTopics().getRead();
        overrides.set(read::getMaxMemoryUsage, read::setMaxMemoryUsage, 1L);

        try (var response = topics.summariesRequest(caller, projectId,
                JsonUtils.writeValueAsString(List.of(vector.traceId()))).get()) {
            assertThat(response.getStatus()).isEqualTo(503);
            assertThat(response.getHeaderString(HttpHeaders.RETRY_AFTER)).isEqualTo("5");
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "tulips", "[\"tulips\"]", "[null]"})
    @DisplayName("summaries: 400 for trace_ids that are not a JSON array of ids")
    void traceSummariesInvalidIds(String traceIds) {
        var caller = topics.caller();

        try (var response = topics.summariesRequest(caller, topics.project(caller), traceIds).get()) {
            assertThat(response.getStatus()).isEqualTo(400);
        }
    }

    @Test
    @DisplayName("summaries: 200 for 20 ids, 400 for 21")
    void traceSummariesTooManyIds() {
        var caller = topics.caller();
        var projectId = topics.project(caller);
        topics.optIn(caller.workspaceId());

        try (var response = topics.summariesRequest(caller, projectId, traceIds(20)).get()) {
            assertThat(response.getStatus()).isEqualTo(200);
        }
        try (var response = topics.summariesRequest(caller, projectId, traceIds(21)).get()) {
            assertThat(response.getStatus()).isEqualTo(400);
        }
    }

    @Test
    @DisplayName("summaries: 404 for a project of another workspace")
    void traceSummariesOtherWorkspacesProject() {
        var caller = topics.caller();
        topics.optIn(caller.workspaceId());

        try (var response = topics.summariesRequest(caller, topics.project(topics.caller()), traceIds(1)).get()) {
            assertThat(response.getStatus()).isEqualTo(404);
        }
    }

    @Test
    @DisplayName("summaries: 501 when topics are off")
    void traceSummariesTopicsOff() {
        var caller = topics.caller();
        opikConfig.getTopics().setEnabled(false);

        try (var response = topics.summariesRequest(caller, ID_GENERATOR.generateId(), traceIds(1)).get()) {
            assertThat(response.getStatus()).isEqualTo(501);
        }
    }

    @Test
    @DisplayName("summaries: 403 without the project data view permission")
    void traceSummariesForbidden() {
        var caller = new Caller(RandomStringUtils.secure().nextAlphanumeric(32),
                RandomStringUtils.secure().nextAlphanumeric(20), ID_GENERATOR.generateId().toString());
        AuthTestUtils.mockTargetWorkspaceDenyPermission(wireMock.server(), caller.apiKey(), caller.workspaceName(),
                WorkspaceUserPermission.PROJECT_DATA_VIEW.getValue());

        try (var response = topics.summariesRequest(caller, ID_GENERATOR.generateId(), traceIds(1)).get()) {
            assertThat(response.getStatus()).isEqualTo(403);
        }
    }

    /** {@code count} new trace ids as the {@code trace_ids} param. */
    private static String traceIds(int count) {
        return JsonUtils.writeValueAsString(Stream.generate(ID_GENERATOR::generateId).limit(count).toList());
    }

    private static TraceSummary summary(TopicVector vector) {
        return TraceSummary.builder().traceId(vector.traceId()).summary(vector.text()).build();
    }

    private static TopicVector.TopicVectorBuilder otherText(TopicVector vector) {
        return vector.toBuilder().text(RandomStringUtils.secure().nextAlphanumeric(20));
    }

    /** A project's saved list: its run, when it saved, and its live topics. */
    private record LiveProject(UUID projectId, UUID runId, Instant savedAt, List<Topic> topics) {
    }

    /** A ready project with one live topic and three of today's traces, created through the API. */
    private record ReadyProject(UUID projectId, UUID runId, Instant savedAt, Topic topic) {
    }

    /** An opted-in project whose list, saved by a discovery run 20 days ago, has {@code count} live topics. */
    private LiveProject liveProject(Caller caller, int count) {
        var projectId = topics.project(caller);
        topics.optIn(caller.workspaceId());
        var born = today().minusDays(20);
        var live = Stream.generate(() -> topic(caller.workspaceId(), projectId, born)).limit(count).toList();
        var runId = ID_GENERATOR.generateId();
        var savedAt = born.atTime(2, 0).toInstant(ZoneOffset.UTC);
        template.inTransaction(WRITE, handle -> {
            handle.attach(TopicDAO.class).insertTopics(live);
            saveRun(handle, caller.workspaceId(), projectId, runId, savedAt);
            return null;
        });
        return new LiveProject(projectId, runId, savedAt, live);
    }

    /** A ready project: one live topic with three of today's traces, created through the API. */
    private ReadyProject readyProject(Caller caller) {
        var live = liveProject(caller, 1);
        var topic = live.topics().getFirst();
        traceTopicsDAO.insert(topics.createTraces(caller, live.projectId(), 3).stream()
                .map(trace -> run(caller.workspaceId(), live.projectId(), trace.id(), trace.createdAt(), topic.id(),
                        live.runId()))
                .toList()).block();
        return new ReadyProject(live.projectId(), live.runId(), live.savedAt(), topic);
    }

    private LocalDate today() {
        return LocalDate.ofInstant(clock.instant(), ZoneOffset.UTC);
    }

    private static Instant startOf(LocalDate day) {
        return day.atStartOfDay().toInstant(ZoneOffset.UTC);
    }

    private static Instant noon(LocalDate day) {
        return day.atTime(12, 0).toInstant(ZoneOffset.UTC);
    }

    /** The body's window fields for {@code today}, with no topics. */
    private static ProjectTopics.ProjectTopicsBuilder window(LocalDate today) {
        return ProjectTopics.builder()
                .today(today)
                .windowFrom(today.minusDays(WINDOW_DAYS - 1L))
                .topics(List.of());
    }

    private ProjectTopics.ProjectTopicsBuilder collecting(long vectorsInWindow) {
        return window(today())
                .status(ProjectTopics.Status.COLLECTING)
                .vectorsInWindow(vectorsInWindow)
                .minVectors((long) opikConfig.getTopics().getRun().getMinVectors());
    }

    private static ProjectTopics.Attempt attempt(ProjectTopics.Attempt.Status status) {
        return ProjectTopics.Attempt.builder().status(status).build();
    }

    private ProjectTopics readyBody(Instant lastRunAt, long totalTraces, LocalDate labelledFrom,
            Map<LocalDate, Long> other, TopicStats... stats) {
        return window(today())
                .status(ProjectTopics.Status.READY)
                .lastRunAt(lastRunAt)
                .totalTraces(totalTraces)
                .labelledFrom(labelledFrom)
                .topics(List.of(stats))
                .other(OtherStats.builder().series(days(other)).build())
                .build();
    }

    private TopicStats stats(Topic topic, int rank, long total, boolean isNew, Map<LocalDate, Long> counts) {
        long count = counts.values().stream().mapToLong(Long::longValue).sum();
        return TopicStats.builder()
                .id(topic.id())
                .name(topic.name())
                .definition(topic.definition())
                .born(topic.born())
                .isNew(isNew)
                .count(count)
                .share(total == 0 ? 0 : (double) count / total)
                .rank(rank)
                .series(days(counts))
                .build();
    }

    /** The window's days, oldest first, with {@code counts} and 0 for the other days. */
    private List<DayCount> days(Map<LocalDate, Long> counts) {
        var today = today();
        return today.minusDays(WINDOW_DAYS - 1L).datesUntil(today.plusDays(1))
                .map(day -> DayCount.builder().day(day).count(counts.getOrDefault(day, 0L)).build())
                .toList();
    }

    /** The body as the client gets it, fields left out included. */
    private void assertBody(Caller caller, UUID projectId, ProjectTopics expected) {
        try (var response = topics.request(caller, projectId).get()) {
            assertThat(response.getStatus()).isEqualTo(Response.Status.OK.getStatusCode());
            assertThat(response.readEntity(JsonNode.class)).isEqualTo(json(expected));
        }
    }

    private void assertTooLarge(Response response) {
        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(response.getHeaderString(HttpHeaders.RETRY_AFTER)).isNull();
        assertThat(response.readEntity(JsonNode.class))
                .isEqualTo(json(window(today()).status(ProjectTopics.Status.TOO_LARGE).build()));
    }

    /** The body as the server writes it: serialized, then parsed as the response is. */
    private static JsonNode json(ProjectTopics body) {
        return JsonUtils.getJsonNodeFromString(JsonUtils.writeValueAsString(body));
    }

    /** The statuses of the read API's durations recorded since the last read of the metrics. */
    private List<String> durationStatuses() {
        return TopicsMetricsReader.points(metricReader, API_DURATION).stream()
                .map(point -> point.get("status"))
                .toList();
    }

    /** The Topics count queries ClickHouse finished for the workspace, read from its query log. */
    private long topicsCounts(String workspaceId) {
        return Mono.from(connectionFactory.create())
                .flatMapMany(connection -> Flux.from(connection.createStatement("SYSTEM FLUSH LOGS").execute())
                        .flatMap(Result::getRowsUpdated)
                        .thenMany(Flux.from(connection.createStatement("""
                                SELECT count() AS reads FROM system.query_log
                                WHERE type = 'QueryFinish' AND is_initial_query
                                AND log_comment LIKE '%topics:count%'
                                AND position(log_comment, :workspace_id) > 0
                                """).bind("workspace_id", workspaceId).execute()))
                        .flatMap(result -> result.map((row, metadata) -> row.get("reads", Long.class))))
                .blockLast();
    }

    /** The cache put is asynchronous: waits until the entry is readable, before the test changes what it caches. */
    private void awaitCached(String key) {
        Awaitility.await().atMost(5, TimeUnit.SECONDS)
                .until(() -> Boolean.TRUE.equals(cacheManager.contains(key).block()));
    }

    /**
     * The rows, and a trace Logs shows for each of their traces: the API counts only those. Written straight into the
     * table, as the rows fall on past days and the API sets {@code created_at} itself.
     */
    private void insertShown(List<TraceTopic> rows) {
        traceTopicsDAO.insert(rows).block();
        PostCutoverTraces.insertTraces(connectionFactory, rows.stream()
                .map(row -> TraceRow.shown(row.workspaceId(), row.projectId(), row.traceId(), row.traceCreatedAt()))
                .distinct()
                .toList());
    }

    /** What run {@code runId} leaves in the project's row when it saves at {@code savedAt}. */
    private void savedRun(String workspaceId, UUID projectId, UUID runId, Instant savedAt) {
        template.inTransaction(WRITE, handle -> {
            saveRun(handle, workspaceId, projectId, runId, savedAt);
            return null;
        });
    }

    /** A new attempt of the project started at {@code startedAt}, left running or failed. */
    private void attempt(String workspaceId, UUID projectId, TopicProject.RunStatus status, Instant startedAt) {
        var runId = ID_GENERATOR.generateId();
        template.inTransaction(WRITE, handle -> {
            TopicsReadTestUtils.startRun(handle, workspaceId, projectId, runId, startedAt);
            if (status == TopicProject.RunStatus.FAILED) {
                handle.attach(TopicProjectDAO.class).markFailed(workspaceId, projectId, runId,
                        startedAt.plus(5, ChronoUnit.MINUTES),
                        TopicProject.RunError.ABANDONED);
            }
            return null;
        });
    }

    /** {@code count} traces created at noon of {@code day}, labelled by run {@code runId}. */
    private static List<TraceTopic> run(String workspaceId, UUID projectId, UUID topicId, LocalDate day, int count,
            UUID runId) {
        return Collections.nCopies(count, 0).stream()
                .map(i -> run(workspaceId, projectId, ID_GENERATOR.generateId(), noon(day), topicId, runId))
                .toList();
    }

    private static TraceTopic run(String workspaceId, UUID projectId, UUID traceId, Instant createdAt, UUID topicId,
            UUID runId) {
        return TraceTopic.builder()
                .workspaceId(workspaceId)
                .projectId(projectId)
                .traceId(traceId)
                .traceCreatedAt(createdAt)
                .topicId(topicId)
                .source(TraceTopic.Source.RUN)
                .runId(runId)
                .build();
    }

    private static TraceTopic arrival(String workspaceId, UUID projectId, UUID traceId, Instant createdAt,
            UUID topicId) {
        return TraceTopic.builder()
                .workspaceId(workspaceId)
                .projectId(projectId)
                .traceId(traceId)
                .traceCreatedAt(createdAt)
                .topicId(topicId)
                .source(TraceTopic.Source.ARRIVAL)
                .build();
    }

    /** A vector of a trace of {@code day}, with a random text; its values do not matter to the reads. */
    private static TopicVector vector(String workspaceId, UUID projectId, LocalDate day) {
        return TopicVector.builder()
                .workspaceId(workspaceId)
                .projectId(projectId)
                .task(TopicEmbedding.SUMMARY_TASK)
                .traceId(ID_GENERATOR.generateId(noon(day)))
                .traceCreatedAt(noon(day))
                .taskVersion(1)
                .embedModel(TopicEmbedding.MODEL)
                .embedDimensions(3)
                .text(RandomStringUtils.secure().nextAlphanumeric(20))
                .vector(new float[]{0.1f, 0.2f, 0.3f})
                .build();
    }
}
