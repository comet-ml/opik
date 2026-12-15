package com.comet.opik.api.resources.v1.jobs;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.comet.opik.TestConfigUtils;
import com.comet.opik.api.BatchDeleteByProject;
import com.comet.opik.api.Source;
import com.comet.opik.api.Trace;
import com.comet.opik.api.events.TracesDeleted;
import com.comet.opik.api.filter.Operator;
import com.comet.opik.api.filter.TraceField;
import com.comet.opik.api.filter.TraceFilter;
import com.comet.opik.api.resources.utils.ClickHouseContainerUtils;
import com.comet.opik.api.resources.utils.ConfigOverrides;
import com.comet.opik.api.resources.utils.MySQLContainerUtils;
import com.comet.opik.api.resources.utils.PostCutoverTraces;
import com.comet.opik.api.resources.utils.RedisContainerUtils;
import com.comet.opik.api.resources.utils.TestDropwizardAppExtensionUtils;
import com.comet.opik.api.resources.utils.TestDropwizardAppExtensionUtils.AppContextConfig;
import com.comet.opik.api.resources.utils.TestDropwizardAppExtensionUtils.CustomConfig;
import com.comet.opik.api.resources.utils.TestUtils;
import com.comet.opik.api.resources.utils.TopicsReadTestUtils;
import com.comet.opik.api.resources.utils.TopicsReadTestUtils.Caller;
import com.comet.opik.api.resources.utils.resources.ProjectResourceClient;
import com.comet.opik.api.resources.utils.resources.TraceResourceClient;
import com.comet.opik.api.resources.utils.traces.TraceAssertions;
import com.comet.opik.domain.ailabels.AiLabelStatusDAO;
import com.comet.opik.domain.ailabels.AiLabelsDAO;
import com.comet.opik.domain.topics.SkipReason;
import com.comet.opik.domain.topics.TickResult;
import com.comet.opik.domain.topics.TopicBackfill;
import com.comet.opik.domain.topics.TopicEmbedStub;
import com.comet.opik.domain.topics.TopicEmbedding;
import com.comet.opik.domain.topics.TopicVector;
import com.comet.opik.domain.topics.TopicVectorBackfillService;
import com.comet.opik.domain.topics.TopicVectorsDAO;
import com.comet.opik.domain.topics.TopicVectorsFind;
import com.comet.opik.domain.topics.TopicVectorsFixtures;
import com.comet.opik.domain.topics.TopicVectorsTestSupport;
import com.comet.opik.domain.topics.TopicVectorsTickService;
import com.comet.opik.domain.topics.TopicWorkspaceService;
import com.comet.opik.domain.topics.TopicsMetricsReader;
import com.comet.opik.domain.topics.TopicsTestContainers;
import com.comet.opik.domain.topics.TopicsTestData;
import com.comet.opik.domain.topics.TraceTopic;
import com.comet.opik.extensions.DropwizardAppExtensionProvider;
import com.comet.opik.extensions.RegisterApp;
import com.comet.opik.infrastructure.OpikConfiguration;
import com.comet.opik.infrastructure.TopicsConfig;
import com.comet.opik.infrastructure.TopicsStage;
import com.comet.opik.infrastructure.bi.OpikGuiceyLifecycleEventListener;
import com.comet.opik.infrastructure.db.TransactionTemplateAsync;
import com.comet.opik.infrastructure.lock.LockService;
import com.comet.opik.podam.PodamFactoryUtils;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.junit5.WireMockRuntimeInfo;
import com.google.common.eventbus.EventBus;
import com.google.inject.Injector;
import com.redis.testcontainers.RedisContainer;
import io.dropwizard.jobs.GuiceJobManager;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.metrics.LongCounter;
import io.opentelemetry.api.metrics.LongCounterBuilder;
import io.opentelemetry.api.metrics.Meter;
import io.opentelemetry.sdk.testing.exporter.InMemoryMetricReader;
import org.apache.commons.lang3.RandomStringUtils;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.extension.ExtendWith;
import org.quartz.JobKey;
import org.quartz.Scheduler;
import org.quartz.SchedulerException;
import org.quartz.SimpleTrigger;
import org.quartz.UnableToInterruptJobException;
import org.quartz.impl.matchers.GroupMatcher;
import org.redisson.api.RedissonReactiveClient;
import org.slf4j.LoggerFactory;
import org.testcontainers.clickhouse.ClickHouseContainer;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.Network;
import org.testcontainers.mysql.MySQLContainer;
import reactor.core.publisher.Mono;
import ru.vyarus.dropwizard.guice.module.lifecycle.GuiceyLifecycle;
import ru.vyarus.dropwizard.guice.module.lifecycle.event.GuiceyLifecycleEvent;
import ru.vyarus.dropwizard.guice.module.lifecycle.event.InjectorPhaseEvent;
import ru.vyarus.dropwizard.guice.test.ClientSupport;
import ru.vyarus.dropwizard.guice.test.jupiter.ext.TestDropwizardAppExtension;
import ru.vyarus.dropwizard.guice.test.jupiter.param.Jit;
import ru.vyarus.guicey.jdbi3.tx.TransactionTemplate;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static com.comet.opik.api.resources.utils.ClickHouseContainerUtils.DATABASE_NAME;
import static com.comet.opik.domain.topics.TopicVectorsFixtures.assertVectors;
import static com.comet.opik.domain.topics.TopicVectorsFixtures.expectedVectors;
import static com.comet.opik.domain.topics.TopicVectorsFixtures.outputLabel;
import static com.comet.opik.domain.topics.TopicVectorsFixtures.vector;
import static com.comet.opik.domain.topics.TopicVectorsTestSupport.intent;
import static com.comet.opik.domain.topics.TopicVectorsTestSupport.others;
import static com.comet.opik.domain.topics.TopicVectorsTestSupport.topic;
import static com.comet.opik.domain.topics.TopicsMetricsReader.sum;
import static com.comet.opik.infrastructure.db.TransactionTemplateAsync.WRITE;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.RETURNS_SELF;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doCallRealMethod;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

/**
 * The topic vectors job against real ClickHouse, MySQL and Redis, with opik-inference's {@code /v1/embed} stubbed in
 * WireMock by {@link TopicEmbedStub}. A test labels traces as ai-labels writes them, fires the job and reads what the
 * tick left: the vectors, the {@code topics.vectors.*} metrics of its workspaces, the backfill rows, and the traces
 * the topic filter keeps. The job fires once at startup, before any workspace is listed, and then only every hour; its
 * tick lock lasts most of that hour, so {@link #fire} frees it first. The class's own config makes a cap of 4 traces
 * and chunks of 2 the rule, so every case runs on a few traces.
 */
@DisplayName("topic vectors job")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(DropwizardAppExtensionProvider.class)
class TopicVectorsJobTest {

    private static final Duration WAIT = Duration.ofSeconds(60);
    private static final int CAP = 4;
    private static final int BATCH = 2;
    private static final int MAX_EXCLUDED = 2;

    private final InMemoryMetricReader metricReader = InMemoryMetricReader.create();
    private final RedisContainer redis = RedisContainerUtils.newRedisContainer();
    // Not reused: the traces cutover is destructive.
    private final MySQLContainer mysql = MySQLContainerUtils.newMySQLContainer(false);
    private final Network network = Network.newNetwork();
    private final GenericContainer<?> zookeeper = ClickHouseContainerUtils.newZookeeperContainer(false, network);
    private final ClickHouseContainer clickHouse = ClickHouseContainerUtils.newClickHouseContainer(false, network,
            zookeeper);
    private final TopicEmbedStub embedStub = new TopicEmbedStub();
    private final ConfigOverrides overrides = new ConfigOverrides();
    private final WireMockServer wireMock;

    @RegisterApp
    private final TestDropwizardAppExtension app;

    {
        wireMock = new WireMockServer(wireMockConfig().dynamicPort().extensions(embedStub));
        wireMock.start();
        wireMock.stubFor(TopicEmbedStub.mapping());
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
                        // A short async-insert busy window: each small insert would otherwise wait out the buffer window from
                        // config-test.yml. The inserts stay async and waited-for.
                        new CustomConfig("databaseAnalytics.asyncInsertBusyTimeoutMaxMs", "5"),
                        new CustomConfig("databaseAnalytics.asyncInsertBusyTimeoutMinMs", "1"),
                        new CustomConfig("databaseAnalyticsDataModel.tracesDistributedWrapEnabled", "true"),
                        new CustomConfig("aiLabels.enabled", "true"),
                        new CustomConfig("inference.url", wireMock.baseUrl()),
                        new CustomConfig("inference.credential", "test-credential"),
                        new CustomConfig("aiLabels.tasksDir", TopicVectorsTestSupport.writeTasks().toString()),
                        new CustomConfig("aiLabels.tickInterval", "1h"),
                        new CustomConfig("aiLabels.healthInterval", "1h"),
                        new CustomConfig("topics.enabled", "true"),
                        new CustomConfig("topics.nightly.enabled", "false"),
                        new CustomConfig("topics.discovery.enabled", "false"),
                        new CustomConfig("topics.vectors.tickInterval", "1h"),
                        new CustomConfig("topics.vectors.tickBudget", "30s"),
                        new CustomConfig("topics.vectors.maxTracesPerTick", String.valueOf(CAP)),
                        new CustomConfig("topics.vectors.embedBatchSize", String.valueOf(BATCH)),
                        new CustomConfig("topics.vectors.embedConcurrency", "2"),
                        new CustomConfig("topics.vectors.embedTimeout", "2s"),
                        new CustomConfig("topics.vectors.maxExcludedProjects", String.valueOf(MAX_EXCLUDED))))
                .build());
    }

    private OpikConfiguration opikConfig;
    private TopicVectorsJob job;
    private LockService lockService;
    private GuiceJobManager jobManager;
    private TopicVectorBackfillService backfillService;
    private TopicVectorsTestSupport support;
    private TopicsReadTestUtils readUtils;
    private TraceResourceClient traceClient;
    private ProjectResourceClient projectClient;
    private TransactionTemplateAsync templateAsync;
    private TransactionTemplate template;
    private Injector injector;
    private TopicVectorsTickService tickService;
    private TopicVectorsDAO vectorsDAO;
    private AiLabelsDAO labelsDAO;
    private AiLabelStatusDAO statusDAO;
    private TopicWorkspaceService workspaceService;
    private EventBus eventBus;
    private RedissonReactiveClient redisClient;

    @BeforeAll
    void beforeAll(ClientSupport client, OpikConfiguration opikConfig, TransactionTemplate template,
            TransactionTemplateAsync templateAsync, GuiceJobManager jobManager, LockService lockService,
            @Jit TopicVectorsJob job, @Jit AiLabelsDAO labelsDAO, @Jit AiLabelStatusDAO statusDAO,
            @Jit TopicVectorBackfillService backfillService, @Jit TopicWorkspaceService workspaceService,
            Injector injector, @Jit TopicVectorsTickService tickService, @Jit TopicVectorsDAO vectorsDAO,
            EventBus eventBus, RedissonReactiveClient redisClient) {
        this.template = template;
        this.injector = injector;
        this.tickService = tickService;
        this.vectorsDAO = vectorsDAO;
        this.labelsDAO = labelsDAO;
        this.statusDAO = statusDAO;
        this.workspaceService = workspaceService;
        this.eventBus = eventBus;
        this.redisClient = redisClient;
        this.opikConfig = opikConfig;
        this.job = job;
        this.lockService = lockService;
        this.jobManager = jobManager;
        this.backfillService = backfillService;
        this.templateAsync = templateAsync;
        var baseUrl = TestUtils.getBaseUrl(client);
        this.projectClient = new ProjectResourceClient(client, baseUrl, PodamFactoryUtils.newPodamFactory());
        this.traceClient = new TraceResourceClient(client, baseUrl);
        this.readUtils = new TopicsReadTestUtils(wireMock, client, baseUrl, projectClient, template, opikConfig);
        this.support = new TopicVectorsTestSupport(opikConfig, template, templateAsync, readUtils, labelsDAO,
                statusDAO, backfillService, workspaceService);
        // The mocked-job tests' config, loaded once: a test that changes it restores it through overrides.
        this.mockConfig = TestConfigUtils.loadConfigTest().getTopics();
        this.mockConfig.setEnabled(true);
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
        // Each test lists its own workspaces: the earlier tests' are read no more.
        opikConfig.getTopics().setEnabledWorkspaces("");
        embedStub.reset();
    }

    /** A test's config changes and its stub hook, which would otherwise run on the next test's calls. */
    @AfterEach
    void tearDown() {
        overrides.restoreAll();
        embedStub.beforeAnswer(null);
    }

    @Test
    @DisplayName("enabled, the tick job is scheduled every tickInterval, and every tick outcome is published from the "
            + "start")
    void doJobIsScheduledEveryTickInterval() throws SchedulerException {
        var scheduler = jobManager.getScheduler();
        var jobKeys = new ArrayList<JobKey>();
        for (var key : scheduler.getJobKeys(GroupMatcher.anyGroup())) {
            if (scheduler.getJobDetail(key).getJobClass() == TopicVectorsJob.class) {
                jobKeys.add(key);
            }
        }

        assertThat(jobKeys).singleElement().satisfies(key -> assertThat(scheduler.getTriggersOfJob(key))
                .singleElement()
                .isInstanceOfSatisfying(SimpleTrigger.class, trigger -> assertThat(trigger.getRepeatInterval())
                        .isEqualTo(Duration.ofHours(1).toMillis())));
        assertThat(TopicsMetricsReader.points(metricReader, "topics.vectors.ticks"))
                .map(point -> point.get("outcome"))
                .containsExactlyInAnyOrder("ran", "not_due", "lock_held", "failed");
    }

    @Test
    @DisplayName("a fire within the interval of the last tick skips, counted as not_due, and embeds nothing")
    void doJobWhenTickRanWithinIntervalSkipsAsNotDue() {
        var caller = support.enabledWorkspace();
        support.labelTraces(caller, 1, 1);
        assertThat(fire(caller)).isEqualTo(written(1));

        var later = support.labelTraces(caller, 1, 1);
        var notDue = sum(metricReader, "topics.vectors.ticks", "outcome", "not_due");
        job.doJob(null);

        Awaitility.await().atMost(WAIT).untilAsserted(() -> assertThat(
                sum(metricReader, "topics.vectors.ticks", "outcome", "not_due")).isEqualTo(notDue + 1));
        assertThat(support.vectors(caller.workspaceId(), later)).isEmpty();
    }

    @Test
    @DisplayName("a fire while another pod holds the leader lock skips, counted as lock_held, and embeds nothing")
    void doJobWhenLeaderLockHeldSkipsAsLockHeld() {
        var caller = support.enabledWorkspace();
        var traceIds = support.labelTraces(caller, 1, 1);
        // The tick lock is left as the last fire took it: a fire after the other pod lets go is not_due, so no tick
        // of this test runs into the next one.
        var lockHeld = sum(metricReader, "topics.vectors.ticks", "outcome", "lock_held");
        var release = new CountDownLatch(1);
        var otherPod = lockService.bestEffortLock(TopicVectorsJob.LEADER_LOCK,
                Mono.fromCallable(() -> release.await(30, TimeUnit.SECONDS)), Mono.empty(), Duration.ofSeconds(30),
                Duration.ZERO).subscribe();
        try {
            Awaitility.await().atMost(WAIT).pollInterval(Duration.ofMillis(100)).until(() -> {
                job.doJob(null);
                return sum(metricReader, "topics.vectors.ticks", "outcome", "lock_held") > lockHeld;
            });
        } finally {
            release.countDown();
            otherPod.dispose();
        }

        assertThat(support.vectors(caller.workspaceId(), traceIds)).isEmpty();
    }

    @Test
    @DisplayName("a workspace needs both opt-ins: the topics list alone or ai-labels alone gets no vectors, every "
            + "embed call is an enabled workspace's with cache off, and taking it off either one drops it on the next "
            + "tick")
    void doJobWhenWorkspaceLacksAnOptInEmbedsNothingForIt() {
        var both = support.enabledWorkspace();
        var other = support.enabledWorkspace();
        var aiLabelsOnly = support.workspaceWith(true, false);
        var listedOnly = support.workspaceWith(false, true);
        var listedWithoutAiLabelsRow = support.listedWithoutAiLabelsRow();
        var callers = List.of(both, other, aiLabelsOnly, listedOnly, listedWithoutAiLabelsRow);
        var projects = support.projects(callers);
        var labeled = new LinkedHashMap<String, List<UUID>>();
        for (var caller : callers) {
            var workspaceId = caller.workspaceId();
            labeled.put(workspaceId, support.labelTraces(workspaceId, projects.get(workspaceId), 2, 1));
        }

        assertThat(fire(callers.toArray(Caller[]::new))).isEqualTo(written(4));

        for (var caller : List.of(both, other)) {
            var workspaceId = caller.workspaceId();
            assertVectors(support.vectors(workspaceId, labeled.get(workspaceId)),
                    expectedVectors(workspaceId, projects.get(workspaceId), labeled.get(workspaceId), 1));
        }
        for (var caller : List.of(aiLabelsOnly, listedOnly, listedWithoutAiLabelsRow)) {
            assertThat(support.vectors(caller.workspaceId(), labeled.get(caller.workspaceId()))).isEmpty();
        }
        var enabled = Set.of(both.workspaceId(), other.workspaceId());
        assertThat(embedStub.requests()).isNotEmpty().allSatisfy(request -> {
            assertThat(enabled).contains(request.path("org_id").asText());
            assertThat(request.path("cache").asBoolean(true)).isFalse();
        });

        // Taken off the list (a deploy) or off ai-labels (no deploy): the next tick drops it; its vectors stay.
        support.setListed(both.workspaceId(), false);
        support.workspaceOptOut(other.workspaceId());
        var later = Map.of(
                both.workspaceId(), support.labelTraces(both.workspaceId(), projects.get(both.workspaceId()), 2, 1),
                other.workspaceId(),
                support.labelTraces(other.workspaceId(), projects.get(other.workspaceId()), 2, 1));
        assertThat(fire(both, other)).isEqualTo(written(0));
        for (var caller : List.of(both, other)) {
            var workspaceId = caller.workspaceId();
            assertThat(support.vectors(workspaceId, later.get(workspaceId))).isEmpty();
            assertVectors(support.vectors(workspaceId, labeled.get(workspaceId)),
                    expectedVectors(workspaceId, projects.get(workspaceId), labeled.get(workspaceId), 1));
        }
    }

    @Test
    @DisplayName("a trace id reused in two projects gets each project's own summary")
    void doJobWhenTraceIdReusedInTwoProjectsWritesOneVectorEach() {
        var caller = support.enabledWorkspace();
        var workspaceId = caller.workspaceId();
        var first = support.project(caller);
        var second = support.project(caller);
        var traceId = support.labelTraces(workspaceId, first, 1, 1).getFirst();
        // The same trace id in another project, with another summary (the text depends on the task version).
        support.label(workspaceId, second, List.of(traceId), 2);

        assertThat(fire(caller)).isEqualTo(written(2));

        assertVectors(support.vectors(workspaceId, List.of(traceId)),
                List.of(vector(workspaceId, first, traceId, 1), vector(workspaceId, second, traceId, 2)));
    }

    @Test
    @DisplayName("a workspace's old traces are embedded project by project in one tick, and each project is marked "
            + "drained with its counts; a new trace of a drained project is the next tick's workspace read's")
    void doJobWhenProjectsAreNewBackfillsAndDrainsEach() {
        var caller = support.enabledWorkspace();
        var workspaceId = caller.workspaceId();
        var first = support.project(caller);
        var second = support.project(caller);
        var firstTraces = support.oldStatuses(workspaceId, first, 3, 2);
        var secondTraces = support.oldStatuses(workspaceId, second, 2, 2);

        var before = Instant.now().truncatedTo(ChronoUnit.MICROS);
        assertThat(fire(caller)).isEqualTo(written(5));

        assertVectors(support.vectors(workspaceId, firstTraces), expectedVectors(workspaceId, first, firstTraces, 1));
        assertVectors(support.vectors(workspaceId, secondTraces),
                expectedVectors(workspaceId, second, secondTraces, 1));
        var rows = backfillService.findByKeys(workspaceId, List.of(first, second));
        var start = rows.get(first).backfillStartedAt();
        assertThat(start).isBetween(before, Instant.now());
        assertThat(rows.values()).usingRecursiveFieldByFieldElementComparatorIgnoringFields("backfillLastDoneAt")
                .containsExactlyInAnyOrder(
                        drained(workspaceId, first, start, 3),
                        drained(workspaceId, second, start, 2));
        // The latest status of each project: written two days ago, the last one a second after the first.
        assertThat(rows.get(first).backfillLastDoneAt())
                .isCloseTo(before.minus(2, ChronoUnit.DAYS).plusSeconds(2), within(1, ChronoUnit.MINUTES));
        assertThat(backfillService.findUndrained(List.of(workspaceId))).isEmpty();

        var later = support.labelTraces(workspaceId, first, 1, 1);
        assertThat(fire(caller)).isEqualTo(written(1));
        assertVectors(support.vectors(workspaceId, later), expectedVectors(workspaceId, first, later, 1));
    }

    private static TopicBackfill drained(String workspaceId, UUID projectId, Instant start, long traces) {
        return TopicBackfill.builder().workspaceId(workspaceId).projectId(projectId)
                .backfillStartedAt(start).backfillDrainedAt(start).backfillTracesTotal(traces)
                .backfillTracesDone(traces)
                // Compared without it: the project's latest status, which ClickHouse stamps.
                .backfillLastDoneAt(start).build();
    }

    @Test
    @DisplayName("a workspace's backfill takes the projects in order, one turn each: those that drain in one read "
            + "first, smallest first, then the large ones, the most recently active first; a project whose read stops "
            + "at the cap takes the next turn too, and every project's progress is recorded")
    void doJobWhenBackfillingTakesProjectsInTurnOrder() {
        var caller = support.enabledWorkspace();
        var workspaceId = caller.workspaceId();
        var projects = support.projects(caller, 4);
        var small = projects.get(0);
        var smallest = projects.get(1);
        var largeRecent = projects.get(2);
        var largeOlder = projects.get(3);
        var traces = new LinkedHashMap<UUID, List<UUID>>();
        traces.put(small, support.labelTraces(workspaceId, small, 3, 1));
        traces.put(smallest, support.labelTraces(workspaceId, smallest, 1, 1));
        traces.put(largeRecent, support.oldStatuses(workspaceId, largeRecent, CAP + 2, 1));
        traces.put(largeOlder, support.oldStatuses(workspaceId, largeOlder, CAP + 2, 2));
        var projectOfSummary = new HashMap<String, UUID>();
        traces.forEach((projectId, traceIds) -> traceIds.forEach(
                traceId -> projectOfSummary.put(TopicVectorsFixtures.summaryOf(traceId, 1), projectId)));

        assertThat(fire(caller)).isEqualTo(written(3 + 1 + 2 * (CAP + 2)));

        // Each call is one chunk of a turn: a turn of 3 traces is two calls, a read stopped at the cap two, its next
        // turn one.
        var calls = embedStub.requests().stream()
                .map(request -> projectOfSummary.get(request.path("inputs").get(0).asText()))
                .toList();
        assertThat(calls).containsExactly(smallest, small, small, largeRecent, largeRecent, largeRecent, largeOlder,
                largeOlder, largeOlder);
        var rows = backfillService.findByKeys(workspaceId, traces.keySet());
        var start = rows.get(small).backfillStartedAt();
        assertThat(rows.values()).usingRecursiveFieldByFieldElementComparatorIgnoringFields("backfillLastDoneAt")
                .containsExactlyInAnyOrderElementsOf(traces.entrySet().stream()
                        .map(entry -> drained(workspaceId, entry.getKey(), start, entry.getValue().size()))
                        .toList());
    }

    @Test
    @DisplayName("a workspace with maxExcludedProjects projects in backfill is read without them; with more, its "
            + "workspace read is skipped that tick, counted as over_excluded, and its traces wait for the next tick")
    void doJobWhenOverMaxExcludedProjectsSkipsTheWorkspaceRead() {
        var caller = support.enabledWorkspace();
        var workspaceId = caller.workspaceId();
        var drained = support.project(caller);
        support.markDrained(workspaceId, drained);
        support.startBackfills(workspaceId, support.projects(caller, MAX_EXCLUDED));
        var atLimit = support.labelTraces(workspaceId, drained, 1, 1);

        assertThat(fire(caller)).isEqualTo(written(1));
        assertVectors(support.vectors(workspaceId, atLimit), expectedVectors(workspaceId, drained, atLimit, 1));

        support.startBackfills(workspaceId, support.projects(caller, MAX_EXCLUDED + 1));
        var overLimit = support.labelTraces(workspaceId, drained, 1, 1);

        assertThat(fire(caller)).isEqualTo(written(0));
        assertThat(sum(metricReader, "topics.vectors.workspaces_not_read_total", "reason", "over_excluded",
                "workspace_id", workspaceId)).isOne();
        // The backfill drained the empty projects in that tick: the next one reads the workspace.
        assertThat(fire(caller)).isEqualTo(written(1));
        assertVectors(support.vectors(workspaceId, overLimit), expectedVectors(workspaceId, drained, overLimit, 1));
    }

    @Test
    @DisplayName("with embedConcurrency 2, two workspaces are embedded at the same time, and every chunk's vectors are "
            + "written")
    void doJobWhenEmbedConcurrencyTwoEmbedsWorkspacesInParallel() {
        var callers = List.of(support.enabledWorkspace(), support.enabledWorkspace());
        var projects = new HashMap<String, UUID>();
        var labeled = new LinkedHashMap<String, List<UUID>>();
        for (var caller : callers) {
            var projectId = support.project(caller);
            projects.put(caller.workspaceId(), projectId);
            labeled.put(caller.workspaceId(), support.labelTraces(caller.workspaceId(), projectId, 3, 1));
        }
        // The first two calls each wait for the other: calls made one after another leave the first waiting alone.
        var bothInFlight = new CountDownLatch(2);
        var waitedAlone = new AtomicBoolean();
        embedStub.beforeAnswer(() -> {
            bothInFlight.countDown();
            try {
                if (!bothInFlight.await(5, TimeUnit.SECONDS)) {
                    waitedAlone.set(true);
                }
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
            }
        });

        TickResult result;
        try {
            result = fire(callers.toArray(Caller[]::new));
        } finally {
            while (bothInFlight.getCount() > 0) {
                bothInFlight.countDown();
            }
        }

        assertThat(waitedAlone).isFalse();
        assertThat(result).isEqualTo(written(6));
        labeled.forEach((workspaceId, traceIds) -> assertVectors(support.vectors(workspaceId, traceIds),
                expectedVectors(workspaceId, projects.get(workspaceId), traceIds, 1)));
    }

    @Test
    @DisplayName("a rejected chunk (a non-retryable 4xx) is sent again in single inputs, and costs only the inputs "
            + "refused on their own: they get a status row, the workspace's next chunk, its backfill and its next "
            + "project are still sent, the watermark moves past them, and the projects drain")
    void doJobWhenChunkRejectedRefusesOnlyItsBadInputs() {
        var caller = support.enabledWorkspace();
        var workspaceId = caller.workspaceId();
        // Drained, so its traces are the workspace read's; the two new projects are the backfill's.
        var drained = support.project(caller);
        support.markDrained(workspaceId, drained);
        // Fewer than the cap, so the read ends the window and the watermark moves to the tick's read bound.
        var before = Instant.now().truncatedTo(ChronoUnit.MICROS);
        var traceIds = new ArrayList<>(support.labelTraces(workspaceId, drained, CAP - 1, 1));
        traceIds.addAll(support.labelTraces(caller, 2, 1));
        traceIds.addAll(support.labelTraces(caller, 2, 1));
        embedStub.refuseAll(workspaceId);

        var result = fire(caller);

        // Chunks of 2, 1, 2 and 2: a chunk of 2 is its call then each input alone, a chunk of 1 its one call.
        assertThat(embedStub.callsFor(workspaceId)).isEqualTo(10);
        assertThat(result).isEqualTo(skipped(SkipReason.EMBED_REFUSED, 7));
        assertThat(support.watermark(workspaceId)).isBetween(before, Instant.now());
        assertThat(backfillService.findUndrained(List.of(workspaceId))).isEmpty();
        assertThat(support.statuses(workspaceId, traceIds)).isEqualTo(traceIds.stream()
                .collect(Collectors.toMap(traceId -> traceId, traceId -> "embed_refused")));
    }

    @Test
    @DisplayName("an answer of the wrong dimensions leaves the traces for a later tick: the project stays in backfill")
    void doJobWhenAnswerHasWrongDimensionsSkipsAsInvalidVector() {
        var caller = support.enabledWorkspace();
        support.labelTraces(caller, 2, 1);
        embedStub.dimensions(8);

        assertThat(fire(caller)).isEqualTo(skipped(SkipReason.INVALID_VECTOR, 2));
        assertThat(backfillService.findUndrained(List.of(caller.workspaceId()))).isNotEmpty();
    }

    @Test
    @DisplayName("an embed timeout writes nothing and escapes nothing: its traces are embed_failed")
    void doJobWhenEmbedTimesOutSkipsAsEmbedFailed() {
        var vectors = support.config();
        overrides.set(vectors::getEmbedTimeout, vectors::setEmbedTimeout, TestConfigUtils.duration("100ms"));
        var caller = support.enabledWorkspace();
        support.labelTraces(caller, 4, 1);
        embedStub.delay(Duration.ofMillis(200));

        assertThat(fire(caller)).isEqualTo(skipped(SkipReason.EMBED_FAILED, 4));
        assertThat(support.countRows(caller.workspaceId())).isZero();
        // WireMock journals a request only after the stub's delay ends. Wait for it, so the entry cannot land in the
        // next test's journal.
        Awaitility.await().atMost(10, TimeUnit.SECONDS).pollInterval(Duration.ofMillis(100))
                .untilAsserted(() -> assertThat(wireMock.getAllServeEvents()).hasSizeGreaterThanOrEqualTo(
                        embedStub.calls()));
    }

    @Test
    @DisplayName("done statuses without an output row or with a blank summary are not found or counted; the rest are "
            + "written")
    void doJobWhenSummaryUnusableSkipsTheTrace() {
        var caller = support.enabledWorkspace();
        var workspaceId = caller.workspaceId();
        var projectId = support.project(caller);
        var withoutOutput = TopicsTestData.newId();
        support.statusOnly(workspaceId, projectId, withoutOutput);
        var blank = TopicsTestData.newId();
        support.labelWith(workspaceId, projectId, blank, " \t\n");
        var traceIds = support.labelTraces(workspaceId, projectId, 2, 1);

        assertThat(fire(caller)).isEqualTo(written(2));
        assertThat(support.vectors(workspaceId, List.of(withoutOutput, blank))).isEmpty();
        assertVectors(support.vectors(workspaceId, traceIds), expectedVectors(workspaceId, projectId, traceIds, 1));
    }

    @Test
    @DisplayName("a zero vector costs only its own trace: it is counted as invalid_vector and gets a status row, the "
            + "rest of the chunk is written")
    void doJobWhenVectorIsZeroWritesAStatusRow() {
        var caller = support.enabledWorkspace();
        var workspaceId = caller.workspaceId();
        var projectId = support.project(caller);
        var zero = TopicsTestData.newId();
        var zeroText = intent(7);
        embedStub.zeroes(zeroText);
        support.labelWith(workspaceId, projectId, zero, zeroText);
        var traceIds = support.labelTraces(workspaceId, projectId, 1, 1);

        assertThat(fire(caller)).isEqualTo(new TickResult(1, Map.of(SkipReason.INVALID_VECTOR, 1)));
        assertThat(support.vectors(workspaceId, List.of(zero))).isEmpty();
        assertThat(support.statuses(workspaceId, List.of(zero))).isEqualTo(Map.of(zero, "invalid_vector"));
        assertVectors(support.vectors(workspaceId, traceIds), expectedVectors(workspaceId, projectId, traceIds, 1));
    }

    @Test
    @DisplayName("two task versions of one trace give two rows, both kept")
    void doJobWhenTraceRelabeledKeepsBothVersions() {
        var caller = support.enabledWorkspace();
        var workspaceId = caller.workspaceId();
        var projectId = support.project(caller);
        var traceId = support.labelTraces(workspaceId, projectId, 1, 1).getFirst();
        assertThat(fire(caller)).isEqualTo(written(1));

        // A relabel: the new version's label, then its status, as ai-labels writes them.
        support.label(workspaceId, projectId, List.of(traceId), 2);
        assertThat(fire(caller)).isEqualTo(written(1));

        assertVectors(support.vectors(workspaceId, List.of(traceId)),
                List.of(vector(workspaceId, projectId, traceId, 1), vector(workspaceId, projectId, traceId, 2)));
    }

    @Test
    @DisplayName("with a cap of 4, one tick writes 4 of a drained project's 8 traces, oldest status first, two ticks "
            + "write all, and a third neither writes nor embeds")
    void doJobWhenOverTheCapWritesOneCapPerTick() {
        var caller = support.enabledWorkspace();
        var workspaceId = caller.workspaceId();
        var projectId = support.project(caller);
        // A drained project: the workspace read serves it, one cap per tick. In backfill it would take turn after turn.
        support.markDrained(workspaceId, projectId);
        // Two batches, labeled in this order. The first batch's ids are generated after the second's, so trace id order
        // is the reverse of status order: the ticks can only follow status order if they sort by updated_at.
        var batches = new ArrayList<List<UUID>>();
        for (int i = 0; i < 2; i++) {
            batches.addFirst(IntStream.range(0, CAP).mapToObj(j -> TopicsTestData.newId()).toList());
        }
        for (var batch : batches) {
            support.label(workspaceId, projectId, batch, 1);
        }

        var written = new HashSet<UUID>();
        for (var batch : batches) {
            assertThat(fire(caller)).isEqualTo(written(CAP));
            written.addAll(batch);
            assertThat(Set.copyOf(support.writtenTraceIds(workspaceId))).isEqualTo(written);
        }

        assertThat(support.countRows(workspaceId)).isEqualTo(2L * CAP);
        int calls = embedStub.calls();
        assertThat(fire(caller)).isEqualTo(written(0));
        assertThat(embedStub.calls()).isEqualTo(calls);
    }

    @Test
    @DisplayName("the cap is per workspace, and a 429 backs off only its workspace after one call; the other statuses "
            + "that back off are TopicEmbedderTest's")
    void doJobWhenWorkspaceBacksOffSkipsOnlyThatWorkspace() {
        var throttled = support.enabledWorkspace();
        var healthy = support.enabledWorkspace();
        var throttledProject = support.project(throttled);
        var healthyProject = support.project(healthy);
        // Drained projects: the workspace read's cap applies, not the backfill's turns.
        support.markDrained(throttled.workspaceId(), throttledProject);
        support.markDrained(healthy.workspaceId(), healthyProject);
        var throttledTraces = support.labelTraces(throttled.workspaceId(), throttledProject, 6, 1);
        var healthyTraces = support.labelTraces(healthy.workspaceId(), healthyProject, 6, 1);
        embedStub.fail(throttled.workspaceId(), 429, "{\"error\":{\"code\":\"rate_limited\",\"message\":\"m\"}}");

        var result = fire(throttled, healthy);

        assertThat(embedStub.callsFor(throttled.workspaceId())).isOne();
        assertThat(result).isEqualTo(new TickResult(CAP, Map.of(SkipReason.EMBED_FAILED, CAP)));
        assertVectors(support.vectors(healthy.workspaceId(), healthyTraces),
                expectedVectors(healthy.workspaceId(), healthyProject, oldest(healthyTraces), 1));
        assertThat(support.vectors(throttled.workspaceId(), throttledTraces)).isEmpty();

        embedStub.reset();
        assertThat(fire(throttled, healthy)).isEqualTo(written(6));
        assertVectors(support.vectors(throttled.workspaceId(), throttledTraces),
                expectedVectors(throttled.workspaceId(), throttledProject, oldest(throttledTraces), 1));
        assertVectors(support.vectors(healthy.workspaceId(), healthyTraces),
                expectedVectors(healthy.workspaceId(), healthyProject, healthyTraces, 1));
    }

    /**
     * The {@link #CAP} of one labelTraces call's traces a capped read takes: its statuses are one insert, so they
     * share {@code updated_at}, and the read's tie-break is the trace id.
     */
    private static List<UUID> oldest(List<UUID> traceIds) {
        return traceIds.stream().sorted(Comparator.comparing(UUID::toString)).limit(CAP).toList();
    }

    @Test
    @DisplayName("a project delete through the projects API removes that project's backfill row, in its workspace only")
    void deleteProjectRemovesItsBackfillRow() {
        var caller = support.enabledWorkspace();
        var workspaceId = caller.workspaceId();
        var deleted = support.project(caller);
        var kept = support.project(caller);
        var otherWorkspaceId = TopicsTestData.newId().toString();
        support.markDrained(workspaceId, deleted);
        support.markDrained(workspaceId, kept);
        support.markDrained(otherWorkspaceId, deleted);

        projectClient.deleteProject(deleted, caller.apiKey(), caller.workspaceName());

        Awaitility.await().atMost(WAIT).pollInterval(Duration.ofMillis(100))
                .untilAsserted(() -> assertThat(backfillService.findByKeys(workspaceId, List.of(deleted, kept)))
                        .containsOnlyKeys(kept));
        assertThat(backfillService.findByKeys(otherWorkspaceId, List.of(deleted))).containsOnlyKeys(deleted);
    }

    @Test
    @DisplayName("a trace delete through the traces API deletes the trace's ai-labels, vectors and status rows, in its "
            + "own partition, and leaves other traces, the same id in another project, and other workspaces")
    void deleteTracesRemovesTheirVectorsAndStatuses() {
        var caller = support.enabledWorkspace();
        var workspaceId = caller.workspaceId();
        var projectId = support.project(caller);
        var otherProjectId = support.project(caller);
        var traces = createTraces(caller, projectId, 3);
        var deleted = traces.get(0).id();
        var deletedUnembeddable = traces.get(1).id();
        var kept = traces.get(2).id();
        var zeroText = intent(3);
        embedStub.zeroes(zeroText);
        support.label(workspaceId, projectId, List.of(deleted, kept), 1);
        support.labelWith(workspaceId, projectId, deletedUnembeddable, zeroText);
        support.label(workspaceId, otherProjectId, List.of(deleted), 1);
        var other = support.enabledWorkspace();
        var otherWorkspaceProject = support.project(other);
        support.label(other.workspaceId(), otherWorkspaceProject, List.of(deleted), 1);
        assertThat(fire(caller, other)).isEqualTo(new TickResult(4, Map.of(SkipReason.INVALID_VECTOR, 1)));

        traceClient.deleteTraces(new BatchDeleteByProject(Set.of(deleted, deletedUnembeddable), projectId),
                caller.workspaceName(), caller.apiKey());

        // The same trace id under another project of the workspace keeps its vector.
        Awaitility.await().atMost(WAIT).pollInterval(Duration.ofMillis(100)).untilAsserted(() -> {
            assertVectors(support.vectors(workspaceId, Set.of(deleted, deletedUnembeddable, kept)),
                    List.of(vector(workspaceId, projectId, kept, 1), vector(workspaceId, otherProjectId, deleted, 1)));
            assertThat(support.statuses(workspaceId, List.of(deletedUnembeddable))).isEmpty();
            assertThat(support.aiLabelStatuses(workspaceId, projectId, List.of(deleted, deletedUnembeddable, kept)))
                    .containsExactly(kept);
        });
        assertVectors(support.vectors(other.workspaceId(), List.of(deleted)),
                List.of(vector(other.workspaceId(), otherWorkspaceProject, deleted, 1)));
        // Scoped to the trace's partition, so the mutation does not visit every part. The rows are gone as soon as
        // the delete's mask is written, which is a moment before the server logs the query as finished.
        Awaitility.await().atMost(WAIT).pollInterval(Duration.ofMillis(300))
                .untilAsserted(() -> assertThat(partitionScopedDeletes(workspaceId)).isPositive());
    }

    private long partitionScopedDeletes(String workspaceId) {
        return templateAsync.nonTransaction(connection -> Mono
                .from(connection.createStatement("SYSTEM FLUSH LOGS").execute())
                .flatMap(result -> Mono.from(result.getRowsUpdated()))
                .then(Mono.from(connection.createStatement("""
                        SELECT count() AS cnt
                        FROM system.query_log
                        WHERE type = 'QueryFinish'
                        AND log_comment LIKE concat('topics:delete_by_trace_ids_topic_vectors:', :workspace_id, ':%')
                        AND query LIKE '%IN PARTITION%'
                        """)
                        .bind("workspace_id", workspaceId)
                        .execute()))
                .flatMap(result -> Mono.from(result.map((row, metadata) -> row.get("cnt", Long.class)))))
                .block();
    }

    @Nested
    @DisplayName("topic on arrival")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class Arrival {

        @Test
        @DisplayName("a trace gets its nearest saved prototype's topic at cosine 0.75 or more, else Other, as an arrival "
                + "row with no run id; the traces filter keeps it under that topic")
        void doJobWhenListSavedLabelsArrivalsByNearestPrototype() {
            assertThat(TopicVectorsTestSupport.cosine(intent(10), intent(0))).isGreaterThan(0.95);
            assertThat(TopicVectorsTestSupport.cosine(intent(340), intent(333))).isGreaterThan(0.95);
            assertThat(TopicVectorsTestSupport.cosine(intent(667), intent(0))).isLessThan(0.75);
            assertThat(TopicVectorsTestSupport.cosine(intent(667), intent(333))).isLessThan(0.75);
            var caller = support.enabledWorkspace();
            var workspaceId = caller.workspaceId();
            var projectId = support.project(caller);
            var billing = topic(workspaceId, projectId, 0, intent(0));
            var refunds = topic(workspaceId, projectId, 1, intent(333));
            support.saveList(workspaceId, projectId, List.of(billing, refunds), null);
            var traces = arrive(caller, projectId, List.of(intent(10), intent(340), intent(667)));

            assertThat(fire(caller)).isEqualTo(written(3));

            assertTopicTraces(caller, projectId, billing.id().toString(), List.of(traces.get(0)));
            assertTopicTraces(caller, projectId, refunds.id().toString(), List.of(traces.get(1)));
            assertTopicTraces(caller, projectId, TraceTopic.OTHER.toString(), List.of(traces.get(2)));
            assertThat(support.traceTopics(workspaceId, projectId))
                    .containsExactlyInAnyOrderElementsOf(support.expectedArrivalRows(workspaceId, projectId, Map.of(
                            traces.get(0).id(), billing.id(),
                            traces.get(1).id(), refunds.id(),
                            traces.get(2).id(), TraceTopic.OTHER)));
            // The tick's own name lookup: in tests the name is the id.
            assertThat(sum(metricReader, "topics.arrival.labelled", "outcome", "topic", "workspace_id", workspaceId,
                    "workspace_name", workspaceId)).isEqualTo(2);
            assertThat(sum(metricReader, "topics.arrival.labelled", "outcome", "other", "workspace_id", workspaceId))
                    .isEqualTo(1);
            assertThat(sum(metricReader, "topics.arrival.failures", "workspace_id", workspaceId)).isZero();
            assertThat(TopicsMetricsReader.points(metricReader, "topics.arrival.duration_seconds"))
                    .anySatisfy(point -> assertThat(point.get("workspace_id")).isEqualTo(workspaceId));
        }

        @Test
        @DisplayName("a project with no saved list, or a saved list with known-Other vectors only, gets no rows, and its "
                + "traces count as no_prototypes")
        void doJobWhenNoTopicsWritesNoArrivalRows() {
            var caller = support.enabledWorkspace();
            var workspaceId = caller.workspaceId();
            var noList = support.project(caller);
            var otherOnly = support.project(caller);
            support.saveList(workspaceId, otherOnly, List.of(), others(intent(0)));
            arrive(caller, noList, List.of(intent(0), intent(5), intent(10)));
            arrive(caller, otherOnly, List.of(intent(0), intent(5)));

            assertThat(fire(caller)).isEqualTo(written(5));

            assertThat(support.traceTopics(workspaceId, noList)).isEmpty();
            assertThat(support.traceTopics(workspaceId, otherOnly)).isEmpty();
            assertTopicTraces(caller, otherOnly, TraceTopic.OTHER.toString(), List.of());
            assertThat(sum(metricReader, "topics.arrival.labelled", "outcome", "no_prototypes", "workspace_id",
                    workspaceId)).isEqualTo(5);
            assertThat(sum(metricReader, "topics.arrival.labelled", "outcome", "topic", "workspace_id", workspaceId))
                    .isZero();
            assertThat(sum(metricReader, "topics.arrival.failures", "workspace_id", workspaceId)).isZero();
        }

        @Test
        @DisplayName("a known-Other vector within cosine 0.95 of a topic prototype is gated; one farther takes its "
                + "traces to Other")
        void doJobWhenOtherVectorNearPrototypeGatesIt() {
            assertThat(TopicVectorsTestSupport.cosine(intent(1), intent(0))).isGreaterThanOrEqualTo(0.95);
            assertThat(TopicVectorsTestSupport.cosine(intent(150), intent(0))).isBetween(0.75, 0.95);
            var caller = support.enabledWorkspace();
            var workspaceId = caller.workspaceId();
            var projectId = support.project(caller);
            var billing = topic(workspaceId, projectId, 0, intent(0));
            support.saveList(workspaceId, projectId, List.of(billing), others(intent(1), intent(150)));
            var traces = arrive(caller, projectId, List.of(intent(1), intent(150)));

            assertThat(fire(caller)).isEqualTo(written(2));

            assertTopicTraces(caller, projectId, billing.id().toString(), List.of(traces.get(0)));
            assertTopicTraces(caller, projectId, TraceTopic.OTHER.toString(), List.of(traces.get(1)));
        }

        @Test
        @DisplayName("a workspace listed below the arrival stage gets its vectors and no arrival row; one listed at it "
                + "gets both")
        void doJobWhenStageBelowArrivalWritesVectorsOnly() {
            var below = support.enabledWorkspace();
            var at = support.enabledWorkspace();
            readUtils.optIn(below.workspaceId(), TopicsStage.VECTORS);
            readUtils.optIn(at.workspaceId(), TopicsStage.ARRIVAL);
            var belowProject = support.project(below);
            var atProject = support.project(at);
            var belowTopic = topic(below.workspaceId(), belowProject, 0, intent(0));
            var atTopic = topic(at.workspaceId(), atProject, 0, intent(0));
            support.saveList(below.workspaceId(), belowProject, List.of(belowTopic), null);
            support.saveList(at.workspaceId(), atProject, List.of(atTopic), null);
            var belowTraces = arrive(below, belowProject, List.of(intent(0), intent(5)));
            var atTraces = arrive(at, atProject, List.of(intent(0), intent(5)));

            assertThat(fire(below, at)).isEqualTo(written(4));

            var texts = List.of(intent(0), intent(5));
            assertVectors(support.vectors(below.workspaceId(), ids(belowTraces)),
                    support.intentVectors(below.workspaceId(), belowProject, ids(belowTraces), texts));
            assertVectors(support.vectors(at.workspaceId(), ids(atTraces)),
                    support.intentVectors(at.workspaceId(), atProject, ids(atTraces), texts));
            assertThat(support.traceTopics(below.workspaceId(), belowProject)).isEmpty();
            // Listed below the UI stage, neither workspace's traces filter reads topics: the rows are checked.
            assertThat(support.traceTopics(at.workspaceId(), atProject))
                    .containsExactlyInAnyOrderElementsOf(support.expectedArrivalRows(at.workspaceId(), atProject,
                            ids(atTraces).stream().collect(Collectors.toMap(id -> id, id -> atTopic.id()))));
        }

        @Test
        @DisplayName("each tick reads the saved lists again: a list saved between two ticks labels the second tick's "
                + "traces, and no trace gets a second row")
        void doJobWhenListSavedBetweenTicksLabelsOnlyLaterTraces() {
            var caller = support.enabledWorkspace();
            var workspaceId = caller.workspaceId();
            var projectId = support.project(caller);
            arrive(caller, projectId, List.of(intent(0), intent(5), intent(500)));
            assertThat(fire(caller)).isEqualTo(written(3));
            assertThat(support.traceTopics(workspaceId, projectId)).isEmpty();

            var billing = topic(workspaceId, projectId, 0, intent(0));
            support.saveList(workspaceId, projectId, List.of(billing), null);
            var second = arrive(caller, projectId, List.of(intent(1), intent(2)));

            assertThat(fire(caller)).isEqualTo(written(2));

            assertTopicTraces(caller, projectId, billing.id().toString(), second);
            assertThat(support.traceTopics(workspaceId, projectId))
                    .containsExactlyInAnyOrderElementsOf(support.expectedArrivalRows(workspaceId, projectId, Map.of(
                            second.get(0).id(), billing.id(),
                            second.get(1).id(), billing.id())));
            assertThat(sum(metricReader, "topics.arrival.labelled", "outcome", "no_prototypes", "workspace_id",
                    workspaceId)).isEqualTo(3);
        }

        /** One trace per text, created through the traces API and labeled with the text as its summary. */
        private List<Trace> arrive(Caller caller, UUID projectId, List<String> texts) {
            var traces = createTraces(caller, projectId, texts.size());
            support.labelIntents(caller.workspaceId(), projectId, ids(traces), texts);
            return traces;
        }

        /** The traces the traces API keeps with a topic filter of {@code topicId}, in any order. */
        private void assertTopicTraces(Caller caller, UUID projectId, String topicId, List<Trace> expected) {
            var filter = TraceFilter.builder().field(TraceField.TOPIC_ID).operator(Operator.EQUAL).value(topicId)
                    .build();
            var page = traceClient.getTraces(null, projectId, caller.apiKey(), caller.workspaceName(), List.of(filter),
                    List.of(), 100, Map.of());
            assertThat(page.content()).as("topic '%s'", topicId)
                    .usingRecursiveComparison()
                    .ignoringCollectionOrder()
                    .ignoringFields(TraceAssertions.IGNORED_FIELDS_TRACES)
                    .isEqualTo(expected);
        }

    }

    /**
     * The tick's edge cases, which no job fire reaches on its own: the long-window pass and its retry across ticks
     * and leaders, the 429 watermark, the find guards, backfill pages of unembeddable traces, deletes while an embed
     * call is in flight, and a failing arrival stage read or vector insert. They run the tick themselves, for a known
     * start or a tick with a failing part. Each test starts from the tick settings of config-test.yml, which these
     * cases are written against, sets what it changes, and the class's own settings come back after it.
     */
    @Nested
    @DisplayName("tick edge cases")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class TickEdges {

        private static final String ZERO_TEXT = "a summary the stub embeds as zeros";
        private static final String USER = RandomStringUtils.secure().nextAlphanumeric(20);
        private static final String LONG_WINDOW_DUE = """
                UPDATE topic_vector_watermarks SET long_window_read_at = NULL WHERE workspace_id IN (<workspaceIds>)
                """;

        private final Map<String, Caller> callers = new HashMap<>();
        private TopicsConfig.VectorsConfig classSettings;
        private TopicsConfig.VectorsConfig testDefaults;

        @BeforeAll
        void loadTestDefaults() {
            // Only read, so one load serves every test.
            testDefaults = TestConfigUtils.loadConfigTest().getTopics().getVectors();
        }

        @BeforeEach
        void setUpTickSettings() {
            var vectors = support.config();
            classSettings = copy(vectors);
            vectors.setTickInterval(testDefaults.getTickInterval());
            vectors.setTickBudget(testDefaults.getTickBudget());
            vectors.setMaxTracesPerTick(testDefaults.getMaxTracesPerTick());
            vectors.setEmbedBatchSize(testDefaults.getEmbedBatchSize());
            vectors.setEmbedConcurrency(testDefaults.getEmbedConcurrency());
            vectors.setEmbedTimeout(testDefaults.getEmbedTimeout());
            vectors.setMaxExcludedProjects(testDefaults.getMaxExcludedProjects());
            vectors.getFind().setMaxRowsToRead(testDefaults.getFind().getMaxRowsToRead());
        }

        @AfterEach
        void restoreClassSettings() {
            var vectors = support.config();
            vectors.setTickInterval(classSettings.getTickInterval());
            vectors.setTickBudget(classSettings.getTickBudget());
            vectors.setMaxTracesPerTick(classSettings.getMaxTracesPerTick());
            vectors.setEmbedBatchSize(classSettings.getEmbedBatchSize());
            vectors.setEmbedConcurrency(classSettings.getEmbedConcurrency());
            vectors.setEmbedTimeout(classSettings.getEmbedTimeout());
            vectors.setMaxExcludedProjects(classSettings.getMaxExcludedProjects());
            vectors.getFind().setMaxRowsToRead(classSettings.getFind().getMaxRowsToRead());
        }

        @Test
        @DisplayName("a drained project's status older than the short window is found only by the tick on which the daily "
                + "long-window pass is due")
        void longWindowPass() {
            var workspaceId = enabledWorkspace();
            var traceId = TopicsTestData.newId();
            var projectId = project(workspaceId);
            // Not drained, the project would be the backfill's, on any tick.
            markDrained(workspaceId, projectId);
            labelsDAO.insert(List.of(outputLabel(workspaceId, projectId, traceId, 1))).block();
            support.tables().insertStatusAt(workspaceId, projectId, traceId, 1,
                    Instant.now().minus(2, ChronoUnit.DAYS));

            assertThat(tick()).isEqualTo(written(0));
            assertThat(support.tables().vectors(workspaceId, List.of(traceId))).isEmpty();

            makeLongWindowPassDue(workspaceId);
            assertThat(tick()).isEqualTo(written(1));
            assertVectors(support.tables().vectors(workspaceId, List.of(traceId)),
                    List.of(vector(workspaceId, projectId, traceId, 1)));
        }

        @Test
        @DisplayName("a workspace's long read that reaches the cap is tried again after one fresh read, until one finds "
                + "fewer; then it is not due for longWindowInterval")
        void longWindowUntilDrained() {
            support.config().setMaxTracesPerTick(2);
            var workspaceId = enabledWorkspace();
            var projectId = project(workspaceId);
            // A drained project: its old statuses are the long-window pass's, not the backfill's.
            markDrained(workspaceId, projectId);
            var traceIds = oldStatuses(workspaceId, projectId, 5);
            support.config().setTickInterval(io.dropwizard.util.Duration.seconds(2));
            // A fresh tick first gives the workspace its watermark row; every status is older than its short window.
            assertThat(tick()).isEqualTo(written(0));
            makeLongWindowPassDue(workspaceId);
            var ticks = new ArrayList<TickResult>();
            for (int pass = 0; pass < 3; pass++) {
                if (pass > 0) {
                    endRetryKey(workspaceId);
                }
                ticks.add(tick());
                ticks.add(tick());
            }

            // Long, fresh (its retry key), long, fresh, long (drained), and then not due.
            assertThat(ticks).containsExactly(written(2), written(0), written(2),
                    written(0), written(1), written(0));
            assertVectors(support.tables().vectors(workspaceId, traceIds),
                    expectedVectors(workspaceId, projectId, traceIds, 1));
        }

        @Test
        @DisplayName("a workspace whose long read does not finish tries again by itself: the workspace whose long read "
                + "finished is not read again for longWindowInterval")
        void longWindowAcrossTicks() {
            support.config().setMaxTracesPerTick(2);
            support.config().setTickInterval(io.dropwizard.util.Duration.seconds(2));
            var capped = enabledWorkspace();
            var cappedProject = project(capped);
            var read = enabledWorkspace();
            var readProject = project(read);
            // Drained projects: their old statuses are the long-window pass's, not the backfill's.
            markDrained(capped, cappedProject);
            markDrained(read, readProject);
            var cappedTraces = oldStatuses(capped, cappedProject, 3);
            var readTraces = oldStatuses(read, readProject, 1);
            // A short tick first: the daily pass's marks are kept on the watermark rows a fresh read creates.
            assertThat(tick()).isEqualTo(written(0));

            makeLongWindowPassDue(capped, read);
            assertThat(tick()).isEqualTo(written(3));

            // Found only by a long read of the workspace the first tick already read in full.
            var lateTraces = oldStatuses(read, readProject, 1);
            // The capped workspace's fresh read while its retry key lasts, then its long read again; the other is not due.
            assertThat(tick()).isEqualTo(written(0));
            endRetryKey(capped);
            assertThat(tick()).isEqualTo(written(1));
            assertThat(tick()).isEqualTo(written(0));

            assertVectors(support.tables().vectors(capped, cappedTraces),
                    expectedVectors(capped, cappedProject, cappedTraces, 1));
            assertVectors(support.tables().vectors(read, readTraces),
                    expectedVectors(read, readProject, readTraces, 1));
            assertThat(support.tables().vectors(read, lateTraces)).isEmpty();
        }

        @Test
        @DisplayName("during a rolling deploy, the old pods' cluster-wide long-window key does not stop a due workspace's "
                + "long read, and the tick does not set that key, so an old pod still finds its pass due")
        void longWindowWithTheOldPodsKey() {
            support.config().setMaxTracesPerTick(1);
            support.config().setTickInterval(io.dropwizard.util.Duration.seconds(2));
            var workspaceId = enabledWorkspace();
            var projectId = project(workspaceId);
            markDrained(workspaceId, projectId);
            var traceIds = oldStatuses(workspaceId, projectId, 2);
            assertThat(tick()).isEqualTo(written(0));
            var oldPodsKey = new LockService.Lock("topics:vectors:long_window");
            // An old pod's pass ran a moment ago: the key says not due.
            lockService.lockUsingToken(oldPodsKey, Duration.ofHours(1)).block();

            makeLongWindowPassDue(workspaceId);
            // At the cap: the long read does not finish and sets the workspace's retry key.
            assertThat(tick()).isEqualTo(written(1));
            assertThat(tick()).isEqualTo(written(0));
            endRetryKey(workspaceId);
            assertThat(tick()).isEqualTo(written(1));
            assertVectors(support.tables().vectors(workspaceId, traceIds),
                    expectedVectors(workspaceId, projectId, traceIds, 1));

            // Without the old key, as when it expires, an old pod takes it and runs its pass: no tick set it, and the
            // workspace's retry key, set again by the capped read, is another key.
            lockService.unlockUsingToken(oldPodsKey).block();
            assertThat(tick()).isEqualTo(written(0));
            assertThat(lockService.lockUsingToken(oldPodsKey, Duration.ofSeconds(1)).block()).isTrue();
        }

        @Test
        @DisplayName("the pace of a long read that did not finish survives a change of leader: it is kept in Redis")
        void longReadRetryAcrossLeaders() {
            support.config().setMaxTracesPerTick(2);
            support.config().setTickInterval(io.dropwizard.util.Duration.seconds(2));
            var workspaceId = enabledWorkspace();
            var projectId = project(workspaceId);
            markDrained(workspaceId, projectId);
            var traceIds = oldStatuses(workspaceId, projectId, 3);
            assertThat(tick()).isEqualTo(written(0));
            makeLongWindowPassDue(workspaceId);
            assertThat(tick()).isEqualTo(written(2));

            // A new leader: another tick service on the same Redis and MySQL.
            var newLeader = TopicVectorsTestSupport.newTick(injector, workspaceService, vectorsDAO);
            assertThat(newLeader.tick(Instant.now()).block()).isEqualTo(written(0));
            // The one wait for a real expiry: the key's TTL of 1.5 tick intervals is what paces the retry.
            waitForRetryKeyExpiry(workspaceId);
            assertThat(newLeader.tick(Instant.now()).block()).isEqualTo(written(1));
            assertVectors(support.tables().vectors(workspaceId, traceIds),
                    expectedVectors(workspaceId, projectId, traceIds, 1));
        }

        /** {@code count} traces with output rows and done statuses written two days ago, older than the short window. */
        private List<UUID> oldStatuses(String workspaceId, UUID projectId, int count) {
            return support.oldStatuses(workspaceId, projectId, count, 2);
        }

        @Test
        @DisplayName("a 429 on the second chunk: the first chunk is written and the watermark stays behind the second, "
                + "which the next tick completes, moving the watermark to its start")
        void throttledSecondChunk() {
            support.config().setEmbedBatchSize(10);
            var workspaceId = enabledWorkspace();
            var projectId = project(workspaceId);
            // Drained, so its traces are the workspace read's, which keeps the watermark.
            markDrained(workspaceId, projectId);
            var traceIds = labelTraces(workspaceId, projectId, 15, 1);
            embedStub.throttle(2);

            // MySQL keeps microseconds.
            var first = Instant.now().truncatedTo(ChronoUnit.MICROS);
            assertThat(tickService.tick(first).block())
                    .isEqualTo(new TickResult(10, Map.of(SkipReason.EMBED_FAILED, 5)));
            assertThat(support.countRows(workspaceId)).isEqualTo(10);
            assertThat(support.watermark(workspaceId)).isBefore(first);

            var second = Instant.now().truncatedTo(ChronoUnit.MICROS);
            assertThat(tickService.tick(second).block()).isEqualTo(written(5));
            assertVectors(support.tables().vectors(workspaceId, traceIds),
                    expectedVectors(workspaceId, projectId, traceIds, 1));
            assertThat(support.watermark(workspaceId)).isEqualTo(second);
        }

        @Test
        @DisplayName("the find guards reach the discovery and the window read: max_rows_to_read 1 trips both and the tick "
                + "writes and skips nothing; the default reads it")
        void findGuardsReachTheWindowRead() {
            var workspaceId = enabledWorkspace();
            labelTraces(workspaceId, 3, 1);
            var find = support.config().getFind();
            overrides.set(find::getMaxRowsToRead, find::setMaxRowsToRead, 1L);
            // ClickHouse's TOO_MANY_ROWS: the guard, not some other failure, fails the read.
            assertThatThrownBy(() -> vectorsDAO.findUnvectored(TopicVectorsFind.builder()
                    .workspaceId(workspaceId)
                    .task(TopicEmbedding.SUMMARY_TASK)
                    .lowerBound(Instant.now().minus(1, ChronoUnit.HOURS))
                    .upperBound(Instant.now())
                    .createdAfter(Instant.EPOCH)
                    .limit(100)
                    .maxExecutionSeconds(10)
                    .build()).collectList().block())
                    .hasStackTraceContaining("Code: 158");
            var tripped = tick();

            assertThat(tripped).isEqualTo(written(0));
            assertThat(support.countRows(workspaceId)).isZero();

            // The guard back: the next tick reads the window.
            overrides.restoreAll();
            assertThat(tick()).isEqualTo(written(3));
        }

        @Test
        @DisplayName("a backfill project read page by page sends an invalid vector's trace once: it gets a status row, "
                + "and the next page's read leaves it out")
        void backfillPagesSkipSettledKeys() {
            support.config().setMaxTracesPerTick(2);
            var workspaceId = enabledWorkspace();
            var projectId = project(workspaceId);
            var zero = TopicsTestData.newId();
            embedStub.zeroes(ZERO_TEXT);
            labelsDAO.insert(List.of(outputLabel(workspaceId, projectId, zero, 1, ZERO_TEXT))).block();
            // The oldest status, so every page of the project's read starts with it.
            support.tables().insertStatusAt(workspaceId, projectId, zero, 1, Instant.now().minus(3, ChronoUnit.DAYS));
            var traceIds = oldStatuses(workspaceId, projectId, 2);

            assertThat(tick()).isEqualTo(new TickResult(2, Map.of(SkipReason.INVALID_VECTOR, 1)));
            assertThat(embedStub.calls()).isEqualTo(2);
            assertVectors(support.tables().vectors(workspaceId, traceIds),
                    expectedVectors(workspaceId, projectId, traceIds, 1));
            assertThat(backfillService.findUndrained(List.of(workspaceId))).isEmpty();
        }

        @Test
        @DisplayName("a full backfill page of traces that can never get a vector is read and sent once: they get status "
                + "rows, the next read moves past them in the same tick, and the project drains")
        void unembeddablePageReadOnce() {
            support.config().setMaxTracesPerTick(2);
            var workspaceId = enabledWorkspace();
            var projectId = project(workspaceId);
            embedStub.zeroes(ZERO_TEXT);
            var zeros = List.of(TopicsTestData.newId(), TopicsTestData.newId());
            labelsDAO.insert(zeros.stream().map(zero -> outputLabel(workspaceId, projectId, zero, 1, ZERO_TEXT))
                    .toList()).block();
            // The oldest statuses, so the first page is only them.
            var oldest = Instant.now().minus(3, ChronoUnit.DAYS);
            support.tables().insertStatusesAt(workspaceId, projectId, 1,
                    Map.of(zeros.get(0), oldest, zeros.get(1), oldest.plusSeconds(1)));
            var traceIds = oldStatuses(workspaceId, projectId, 2);

            assertThat(tick()).isEqualTo(new TickResult(2, Map.of(SkipReason.INVALID_VECTOR, 2)));
            assertThat(embedStub.calls()).isEqualTo(2);
            assertThat(support.tables().statuses(workspaceId, zeros)).containsOnlyKeys(zeros)
                    .containsValue("invalid_vector");
            assertVectors(support.tables().vectors(workspaceId, traceIds),
                    expectedVectors(workspaceId, projectId, traceIds, 1));
            assertThat(backfillService.findUndrained(List.of(workspaceId))).isEmpty();

            makeLongWindowPassDue(workspaceId);
            assertThat(tick()).isEqualTo(written(0));
            assertThat(embedStub.calls()).isEqualTo(2);
        }

        @Test
        @DisplayName("a trace deleted while its embed call is in flight, after the cascade found no vector, has no vector "
                + "after the tick; the other trace of the chunk keeps its own")
        void traceDeletedDuringEmbed() {
            var workspaceId = enabledWorkspace();
            var projectId = project(workspaceId);
            var traceIds = labelTraces(workspaceId, projectId, 2, 1);
            var deleted = traceIds.getFirst();
            // The call waits for the cascade, so it gets the time for that.
            support.config().setEmbedTimeout(io.dropwizard.util.Duration.seconds(20));
            embedStub.beforeAnswer(() -> {
                eventBus.post(new TracesDeleted(Set.of(deleted), projectId, workspaceId, USER));
                // The topics part of the cascade ends with the status table's delete: by then it found no vector.
                Awaitility.await().atMost(15, TimeUnit.SECONDS).pollInterval(Duration.ofMillis(100))
                        .until(() -> finishedDeletes(workspaceId, "topic_vector_status") > 0);
            });

            tick();

            assertVectors(support.tables().vectors(workspaceId, traceIds), expectedVectors(workspaceId, projectId,
                    List.of(traceIds.getLast()), 1));
        }

        @Test
        @DisplayName("a trace id two projects of one chunk share, deleted in one of them while its embed call is in "
                + "flight, has no vector there after the tick; the other project's trace keeps its own")
        void sharedTraceIdDeletedInOneProjectDuringEmbed() {
            var workspaceId = enabledWorkspace();
            var deletedIn = project(workspaceId);
            var keptIn = project(workspaceId);
            // Drained projects: both traces are the workspace read's, so they are embedded in one chunk.
            markDrained(workspaceId, deletedIn);
            markDrained(workspaceId, keptIn);
            var traceId = TopicsTestData.newId();
            label(workspaceId, deletedIn, List.of(traceId), 1);
            label(workspaceId, keptIn, List.of(traceId), 1);
            support.config().setEmbedTimeout(io.dropwizard.util.Duration.seconds(20));
            embedStub.beforeAnswer(() -> {
                eventBus.post(new TracesDeleted(Set.of(traceId), deletedIn, workspaceId, USER));
                Awaitility.await().atMost(15, TimeUnit.SECONDS).pollInterval(Duration.ofMillis(100))
                        .until(() -> finishedDeletes(workspaceId, "topic_vector_status") > 0);
            });

            tick();

            assertVectors(support.tables().vectors(workspaceId, List.of(traceId)),
                    List.of(vector(workspaceId, keptIn, traceId, 1)));
        }

        private long finishedDeletes(String workspaceId, String table) {
            return templateAsync.nonTransaction(connection -> Mono
                    .from(connection.createStatement("SYSTEM FLUSH LOGS").execute())
                    .flatMap(result -> Mono.from(result.getRowsUpdated()))
                    .then(Mono.from(connection.createStatement("""
                            SELECT count() AS cnt
                            FROM system.query_log
                            WHERE type = 'QueryFinish'
                            AND log_comment LIKE concat('topics:delete_by_trace_ids_', :table, ':', :workspace_id, ':%')
                            """)
                            .bind("table", table)
                            .bind("workspace_id", workspaceId)
                            .execute()))
                    .flatMap(result -> Mono.from(result.map((row, metadata) -> row.get("cnt", Long.class)))))
                    .block();
        }

        @Test
        @DisplayName("a failed read of the arrival stages writes no arrival row that tick; the vectors go on")
        void stageReadFails() {
            var failing = spy(workspaceService);
            doThrow(new IllegalStateException("stages down")).when(failing)
                    .enabledWorkspaceIds(TopicsStage.ARRIVAL);
            var tick = TopicVectorsTestSupport.newTick(injector, failing, vectorsDAO);
            var workspaceId = enabledWorkspace();
            var projectId = project(workspaceId);
            support.saveList(workspaceId, projectId, List.of(topic(workspaceId, projectId, 0, intent(0))), null);
            var texts = List.of(intent(0), intent(5));
            var traceIds = labelIntents(workspaceId, projectId, texts);

            assertThat(tick.tick(Instant.now()).block().written()).isEqualTo(2);

            assertVectors(support.tables().vectors(workspaceId, traceIds),
                    support.intentVectors(workspaceId, projectId, traceIds, texts));
            assertThat(support.traceTopics(workspaceId, projectId)).isEmpty();
        }

        @Test
        @DisplayName("a read whose later chunk fails to insert its vectors still labels the chunks written before and "
                + "after it, in one insert; the failed chunk's traces count as insert_failed and get no row")
        void laterChunkFails() {
            var failingDAO = spy(vectorsDAO);
            doCallRealMethod().doReturn(Mono.error(new IllegalStateException("topic_vectors down")))
                    .doCallRealMethod().when(failingDAO).insert(any());
            var tick = TopicVectorsTestSupport.newTick(injector, workspaceService, failingDAO);
            support.config().setEmbedBatchSize(2);
            var workspaceId = enabledWorkspace();
            var projectId = project(workspaceId);
            var billing = topic(workspaceId, projectId, 0, intent(0));
            support.saveList(workspaceId, projectId, List.of(billing), null);
            var texts = List.of(intent(0), intent(1), intent(2), intent(3), intent(4));
            var traceIds = labelIntents(workspaceId, projectId, texts);

            var result = tick.tick(Instant.now()).block();

            // Chunks of 2: the second chunk's vectors insert fails.
            assertThat(result.written()).isEqualTo(3);
            assertThat(result.skipped()).isEqualTo(Map.of(SkipReason.INSERT_FAILED, 2));
            var written = support.tables().vectors(workspaceId, traceIds).stream().map(TopicVector::traceId).toList();
            assertThat(written).hasSize(3);
            assertThat(support.traceTopics(workspaceId, projectId))
                    .containsExactlyInAnyOrderElementsOf(support.expectedArrivalRows(
                            workspaceId, projectId,
                            written.stream().collect(Collectors.toMap(id -> id, id -> billing.id()))));
            assertThat(sum(metricReader, "topics.arrival.failures", "workspace_id", workspaceId)).isZero();
        }

        private TickResult tick() {
            return tickService.tick(Instant.now()).block();
        }

        /** An enabled workspace, its caller kept for the projects API. */
        private String enabledWorkspace() {
            var caller = support.enabledWorkspace();
            callers.put(caller.workspaceId(), caller);
            return caller.workspaceId();
        }

        private UUID project(String workspaceId) {
            return support.project(callers.get(workspaceId));
        }

        private void markDrained(String workspaceId, UUID projectId) {
            support.markDrained(workspaceId, projectId);
        }

        private List<UUID> labelTraces(String workspaceId, int count, int taskVersion) {
            return support.labelTraces(workspaceId, project(workspaceId), count, taskVersion);
        }

        private List<UUID> labelTraces(String workspaceId, UUID projectId, int count, int taskVersion) {
            return support.labelTraces(workspaceId, projectId, count, taskVersion);
        }

        private void label(String workspaceId, UUID projectId, List<UUID> traceIds, int taskVersion) {
            support.label(workspaceId, projectId, traceIds, taskVersion);
        }

        private List<UUID> labelIntents(String workspaceId, UUID projectId, List<String> texts) {
            return support.labelIntents(workspaceId, projectId, texts);
        }

        /**
         * Ends the workspace's long-read retry key now, as its expiry would. A raw delete, as
         * {@link #makeLongWindowPassDue} is a raw update, so the test does not wait out the key's TTL.
         */
        private void endRetryKey(String workspaceId) {
            redisClient.getBucket(TopicVectorsTestSupport.longReadRetryKey(workspaceId)).delete().block();
        }

        /** Waits until the workspace's long-read retry key expires: with a 2s tick interval, it lasts 3s. */
        private void waitForRetryKeyExpiry(String workspaceId) {
            var key = redisClient.getBucket(TopicVectorsTestSupport.longReadRetryKey(workspaceId));
            Awaitility.await().atMost(10, TimeUnit.SECONDS).pollDelay(Duration.ZERO)
                    .pollInterval(Duration.ofMillis(100)).until(() -> !key.isExists().block());
        }

        /**
         * Clears the workspaces' daily pass marks: each with a watermark row reads its long window next tick. A raw
         * update, as no write path clears the mark short of waiting {@code longWindowInterval} (a day).
         */
        private void makeLongWindowPassDue(String... workspaceIds) {
            template.inTransaction(WRITE, handle -> handle.createUpdate(LONG_WINDOW_DUE)
                    .bindList("workspaceIds", List.of(workspaceIds))
                    .execute());
        }
    }

    /**
     * {@code count} SDK traces created in one batch through the traces API, read back in creation order once the
     * project's trace list holds all of them: the API writes through the Distributed traces table, which ships rows in
     * the background.
     */
    private List<Trace> createTraces(Caller caller, UUID projectId, int count) {
        var projectName = projectClient.getProject(projectId, caller.apiKey(), caller.workspaceName()).name();
        var podam = PodamFactoryUtils.newPodamFactory();
        var created = IntStream.range(0, count)
                .mapToObj(i -> podam.manufacturePojo(Trace.class).toBuilder()
                        .id(TopicsTestData.newId())
                        .projectId(null)
                        .projectName(projectName)
                        .source(Source.SDK)
                        .usage(null)
                        .feedbackScores(null)
                        .comments(null)
                        .build())
                .toList();
        traceClient.batchCreateTraces(created, caller.apiKey(), caller.workspaceName());
        var read = Awaitility.await().atMost(WAIT).pollInterval(Duration.ofMillis(100))
                .until(() -> traceClient.getTraces(null, projectId, caller.apiKey(), caller.workspaceName(),
                        List.of(), List.of(), 100, Map.of()).content(),
                        page -> page.stream().map(Trace::id).collect(Collectors.toSet()).containsAll(ids(created)));
        var byId = read.stream().collect(Collectors.toMap(Trace::id, trace -> trace));
        return created.stream().map(trace -> byId.get(trace.id())).toList();
    }

    /**
     * Fires the job until one fire ticks, and returns what that tick wrote and skipped for the callers' workspaces,
     * from their {@code topics.vectors.*} metrics. It first frees the tick lock, which the last tick holds for most of
     * the interval; a fire while the last tick still holds the leader lock skips as lock_held, so it fires again, and
     * only then: one fire in flight at a time, so none outlives the call.
     */
    private TickResult fire(Caller... callers) {
        var workspaceIds = Arrays.stream(callers).map(Caller::workspaceId).toList();
        var before = counts(workspaceIds);
        var ran = sum(metricReader, "topics.vectors.ticks", "outcome", "ran");
        var lockHeld = new AtomicReference<>(sum(metricReader, "topics.vectors.ticks", "outcome", "lock_held"));
        lockService.unlockUsingToken(TopicVectorsJob.TICK_LOCK).block();
        job.doJob(null);
        Awaitility.await().atMost(WAIT).pollDelay(Duration.ZERO).pollInterval(Duration.ofMillis(100)).until(() -> {
            if (sum(metricReader, "topics.vectors.ticks", "outcome", "ran") > ran) {
                return true;
            }
            var held = sum(metricReader, "topics.vectors.ticks", "outcome", "lock_held");
            if (held > lockHeld.get()) {
                lockHeld.set(held);
                job.doJob(null);
            }
            return false;
        });
        var after = counts(workspaceIds);
        var skipped = new HashMap<SkipReason, Integer>();
        after.skipped().forEach((reason, traces) -> {
            int delta = traces - before.skipped().getOrDefault(reason, 0);
            if (delta > 0) {
                skipped.put(reason, delta);
            }
        });
        return new TickResult(after.written() - before.written(), Map.copyOf(skipped));
    }

    private static List<UUID> ids(List<Trace> traces) {
        return traces.stream().map(Trace::id).toList();
    }

    /** The workspaces' vectors written and traces skipped by reason, over every tick so far. */
    private TickResult counts(List<String> workspaceIds) {
        int written = (int) workspaceIds.stream()
                .mapToDouble(id -> sum(metricReader, "topics.vectors.written_total", "workspace_id", id))
                .sum();
        var skipped = new HashMap<SkipReason, Integer>();
        for (var reason : SkipReason.values()) {
            int traces = (int) workspaceIds.stream()
                    .mapToDouble(id -> sum(metricReader, "topics.vectors.skipped_total", "reason", reason.getValue(),
                            "workspace_id", id))
                    .sum();
            if (traces > 0) {
                skipped.put(reason, traces);
            }
        }
        return new TickResult(written, Map.copyOf(skipped));
    }

    /** The tick settings the edge cases change, copied so they can be put back. */
    private static TopicsConfig.VectorsConfig copy(TopicsConfig.VectorsConfig vectors) {
        var find = new TopicsConfig.FindConfig();
        find.setMaxRowsToRead(vectors.getFind().getMaxRowsToRead());
        var copy = new TopicsConfig.VectorsConfig();
        copy.setFind(find);
        copy.setTickInterval(vectors.getTickInterval());
        copy.setTickBudget(vectors.getTickBudget());
        copy.setMaxTracesPerTick(vectors.getMaxTracesPerTick());
        copy.setEmbedBatchSize(vectors.getEmbedBatchSize());
        copy.setEmbedConcurrency(vectors.getEmbedConcurrency());
        copy.setEmbedTimeout(vectors.getEmbedTimeout());
        copy.setMaxExcludedProjects(vectors.getMaxExcludedProjects());
        return copy;
    }

    private static TickResult written(int rows) {
        return new TickResult(rows, Map.of());
    }

    private static TickResult skipped(SkipReason reason, int traces) {
        return new TickResult(0, Map.of(reason, traces));
    }

    /*
     * The job's own outcomes on a mocked tick and lock service: the interrupt races, the failures the lock service
     * and the tick can give, and the lease's cut. None of these can be made to happen on the app's real services.
     */
    // config-test.yml's embedTimeout 10s + find.maxExecutionTime 30s + leaseSlack 5s, with a 50s tickBudget.
    private static final Duration LEASE = Duration.ofSeconds(95);

    private TopicsConfig mockConfig;
    private final TopicVectorsTickService mockTick = mock(TopicVectorsTickService.class);
    private final LockService mockLock = mock(LockService.class);
    private final LongCounter ticks = mock(LongCounter.class);
    private final ListAppender<ILoggingEvent> appender = new ListAppender<>();
    private final Logger logger = (Logger) LoggerFactory.getLogger(TopicVectorsJob.class);
    private TopicVectorsJob mockedJob;

    @BeforeEach
    void setUpMocks() {
        // The class's one instance keeps these across tests: each test starts from clean mocks and an empty log, so a
        // log assertion sees only its own test's events. A test that changes mockConfig does it through overrides.
        reset(mockTick, mockLock, ticks);
        mockedJob = new TopicVectorsJob(mockConfig, mockTick, mockLock, meterOf(ticks));
        // Only the firings' own counts matter below.
        clearInvocations(ticks);
        appender.list.clear();
        appender.start();
        logger.addAppender(appender);
        logger.setLevel(Level.DEBUG);
    }

    @AfterEach
    void tearDownLogger() {
        logger.detachAppender(appender);
        logger.setLevel(null);
    }

    @Test
    @DisplayName("an interrupt that lands while the tick is being subscribed still disposes it")
    void interruptWhenDuringSubscribeDisposesTheTick() {
        var cancelled = new AtomicBoolean();
        when(leaderLock()).thenReturn(Mono.defer(() -> {
            // The interrupt arrives after subscribe() started and before doJob() stored the subscription.
            interrupt(mockedJob);
            return Mono.never();
        }).doOnCancel(() -> cancelled.set(true)));

        mockedJob.doJob(null);

        assertThat(cancelled).isTrue();
    }

    @Test
    @DisplayName("an interrupt after the subscription is stored disposes it")
    void interruptWhenAfterSubscribeDisposesTheTick() {
        var cancelled = new AtomicBoolean();
        when(leaderLock()).thenReturn(Mono.never().doOnCancel(() -> cancelled.set(true)));

        mockedJob.doJob(null);
        assertThat(cancelled).isFalse();
        interrupt(mockedJob);

        assertThat(cancelled).isTrue();
    }

    @Test
    @DisplayName("with topics off the job publishes no tick outcome")
    void constructorWhenTopicsDisabledPublishesNoOutcome() {
        var disabledTicks = mock(LongCounter.class);
        overrides.set(mockConfig::isEnabled, mockConfig::setEnabled, false);

        new TopicVectorsJob(mockConfig, mockTick, mockLock, meterOf(disabledTicks));

        verifyNoInteractions(disabledTicks);
    }

    @Test
    @DisplayName("a tick that fails is counted once as failed and logged at ERROR; the lock fallback does not run")
    void doJobWhenTickFailsCountsFailed() {
        var fallbackRan = new AtomicBoolean();
        when(leaderLock()).thenAnswer(invocation -> {
            Mono<Object> action = invocation.getArgument(1);
            Mono<Void> fallback = invocation.getArgument(2);
            // The lock service runs the fallback when the action fails with a Redis error.
            return action.onErrorResume(
                    error -> fallback.doOnSuccess(__ -> fallbackRan.set(true)).then(Mono.empty()));
        });
        when(mockLock.lockUsingToken(TopicVectorsJob.TICK_LOCK, Duration.ofSeconds(59)))
                .thenReturn(Mono.just(true));
        // The tick's start is the job's own clock reading, so only its type is known here.
        when(mockTick.tick(any(Instant.class)))
                .thenReturn(Mono.error(new IllegalStateException("ai-labels has no task 'trace_summary'")));

        mockedJob.doJob(null);

        verify(ticks).add(1, outcome(TopicVectorsJob.FAILED));
        verifyNoMoreInteractions(ticks);
        assertThat(fallbackRan).isFalse();
        assertThat(appender.list).anySatisfy(event -> {
            assertThat(event.getLevel()).isEqualTo(Level.ERROR);
            assertThat(event.getFormattedMessage()).isEqualTo("Topic vectors tick failed");
        });
    }

    @Test
    @DisplayName("a tick lock that can't be read, or a lock service error, is counted as failed")
    void doJobWhenLockServiceFailsCountsFailed() {
        when(leaderLock()).thenAnswer(invocation -> invocation.getArgument(1));
        when(mockLock.lockUsingToken(TopicVectorsJob.TICK_LOCK, Duration.ofSeconds(59)))
                .thenReturn(Mono.error(new IllegalStateException("redis down")));

        mockedJob.doJob(null);

        verifyNoInteractions(mockTick);
        verify(ticks).add(1, outcome(TopicVectorsJob.FAILED));

        when(leaderLock()).thenReturn(Mono.error(new IllegalStateException("lock service broke")));

        mockedJob.doJob(null);

        verify(ticks, times(2)).add(1, outcome(TopicVectorsJob.FAILED));
        verifyNoMoreInteractions(ticks);
    }

    @Test
    @DisplayName("a tick still running when the lease ends is cancelled, counted once as failed and logged at ERROR")
    void doJobWhenTickOutlivesLeaseCancelsIt() {
        var vectors = mockConfig.getVectors();
        var find = vectors.getFind();
        overrides.set(vectors::getTickBudget, vectors::setTickBudget, TestConfigUtils.duration("200ms"));
        overrides.set(vectors::getEmbedTimeout, vectors::setEmbedTimeout, TestConfigUtils.duration("0ms"));
        overrides.set(find::getMaxExecutionTime, find::setMaxExecutionTime, TestConfigUtils.duration("0ms"));
        overrides.set(vectors::getLeaseSlack, vectors::setLeaseSlack, TestConfigUtils.duration("0ms"));
        var cancelled = new AtomicBoolean();
        when(mockLock.bestEffortLock(eq(TopicVectorsJob.LEADER_LOCK), any(Mono.class), any(Mono.class),
                eq(Duration.ofMillis(200)), eq(Duration.ZERO))).thenAnswer(invocation -> invocation.getArgument(1));
        when(mockLock.lockUsingToken(eq(TopicVectorsJob.TICK_LOCK), any())).thenReturn(Mono.just(true));
        when(mockTick.tick(any(Instant.class))).thenReturn(Mono.<TickResult>never()
                .doOnCancel(() -> cancelled.set(true)));

        mockedJob.doJob(null);

        Awaitility.await().atMost(Duration.ofSeconds(5)).untilAsserted(() -> assertThat(cancelled).isTrue());
        Awaitility.await().atMost(Duration.ofSeconds(5))
                .untilAsserted(() -> verify(ticks).add(1, outcome(TopicVectorsJob.FAILED)));
        verifyNoMoreInteractions(ticks);
        assertThat(appender.list).anySatisfy(event -> {
            assertThat(event.getLevel()).isEqualTo(Level.ERROR);
            assertThat(event.getFormattedMessage()).isEqualTo("Topic vectors tick failed");
        });
    }

    @Test
    @DisplayName("the tick slot is the interval less 1 s, or less a tenth of a short interval")
    void tickSlot() {
        assertThat(TopicVectorsJob.tickSlot(Duration.ofMinutes(1))).isEqualTo(Duration.ofSeconds(59));
        assertThat(TopicVectorsJob.tickSlot(Duration.ofSeconds(5))).isEqualTo(Duration.ofMillis(4_500));
    }

    /**
     * The leader lock call as the job makes it: the lock, the lease and no wait are exact; the action and the
     * fallback are the job's own Monos, so only their type is known here.
     */
    @SuppressWarnings("unchecked")
    private Mono<Object> leaderLock() {
        return mockLock.bestEffortLock(eq(TopicVectorsJob.LEADER_LOCK), any(Mono.class), any(Mono.class),
                eq(LEASE), eq(Duration.ZERO));
    }

    /**
     * A pod shutdown through the lifecycle listener's {@code ApplicationShutdown} event, with a tick in flight on the
     * app's real Redis lock. The tick is detached from its Quartz fire, so only the listener's interrupt reaches it.
     */
    @Nested
    @DisplayName("on shutdown")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class Shutdown {

        private OpikConfiguration shutdownConfig;
        private TopicVectorsTickService tickService;
        private LockService spiedLock;
        private TopicVectorsJob shutdownJob;
        private Injector injector;
        private Scheduler scheduler;
        private OpikGuiceyLifecycleEventListener listener;

        @BeforeAll
        void loadConfig() {
            // Loaded once: a test that changes it restores it through overrides.
            shutdownConfig = TestConfigUtils.loadConfigTest();
            shutdownConfig.getTopics().setEnabled(true);
        }

        @BeforeEach
        void setUp() throws Exception {
            spiedLock = spy(lockService);
            tickService = mock(TopicVectorsTickService.class);
            shutdownJob = new TopicVectorsJob(shutdownConfig.getTopics(), tickService, spiedLock,
                    meterOf(mock(LongCounter.class)));
            lockService.unlockUsingToken(TopicVectorsJob.TICK_LOCK).block();

            injector = mock(Injector.class);
            var jobManager = mock(GuiceJobManager.class);
            scheduler = mock(Scheduler.class);
            when(injector.getInstance(GuiceJobManager.class)).thenReturn(jobManager);
            when(injector.getInstance(OpikConfiguration.class)).thenReturn(shutdownConfig);
            when(injector.getInstance(TopicVectorsJob.class)).thenReturn(shutdownJob);
            when(jobManager.getScheduler()).thenReturn(scheduler);
            when(scheduler.getJobKeys(any())).thenReturn(Set.of());

            listener = new OpikGuiceyLifecycleEventListener();
            var run = mock(InjectorPhaseEvent.class);
            when(run.getType()).thenReturn(GuiceyLifecycle.ApplicationRun);
            when(run.getInjector()).thenReturn(injector);
            listener.onEvent(run);
        }

        @AfterEach
        void tearDown() throws Exception {
            shutdownJob.interrupt();
        }

        @Test
        @DisplayName("cancels the tick in flight, frees the leader lock at once and starts no new tick; a fire during the "
                + "tick does not detach it")
        void interruptWhenShutdownCancelsTheTickInFlight() throws Exception {
            var started = new CountDownLatch(1);
            var cancelled = new CountDownLatch(1);
            // The lease (95s) is far longer than any wait below: a lock still held after the shutdown fails the test.
            when(tickService.tick(any())).thenReturn(Mono.<TickResult>never()
                    .doOnSubscribe(__ -> started.countDown())
                    .doOnCancel(cancelled::countDown));

            shutdownJob.doJob(null);
            assertThat(started.await(10, TimeUnit.SECONDS)).isTrue();
            // A fire during the tick skips on the leader lock: it must not take the tick's place in the job.
            shutdownJob.doJob(null);
            assertThat(tryLeaderLock()).isFalse();

            shutdown();

            assertThat(cancelled.await(10, TimeUnit.SECONDS)).isTrue();
            Awaitility.await().atMost(Duration.ofSeconds(5)).untilAsserted(() -> assertThat(tryLeaderLock()).isTrue());
            verify(scheduler).shutdown(false);

            // A fire Quartz still delivers after the shutdown takes no lock and starts no tick.
            verify(tickService).tick(any());
            clearInvocations(spiedLock, tickService);
            shutdownJob.doJob(null);
            verify(spiedLock, never()).bestEffortLock(any(), any(), any(), any(), any());
            verify(tickService, never()).tick(any());
        }

        @Test
        @DisplayName("disabled topics do not create the job at shutdown, and the scheduler still shuts down")
        void interruptWhenTopicsDisabledJobIsNotCreated() throws Exception {
            var topics = shutdownConfig.getTopics();
            overrides.set(topics::isEnabled, topics::setEnabled, false);

            shutdown();

            verify(injector, never()).getInstance(TopicVectorsJob.class);
            verify(scheduler).shutdown(false);
        }

        private void shutdown() {
            var event = mock(GuiceyLifecycleEvent.class);
            when(event.getType()).thenReturn(GuiceyLifecycle.ApplicationShutdown);
            listener.onEvent(event);
        }

        private boolean tryLeaderLock() {
            return Boolean.TRUE.equals(lockService.bestEffortLock(TopicVectorsJob.LEADER_LOCK, Mono.just(true),
                    Mono.empty(), Duration.ofSeconds(5), Duration.ZERO).block());
        }
    }

    private static void interrupt(TopicVectorsJob job) {
        try {
            job.interrupt();
        } catch (UnableToInterruptJobException exception) {
            throw new IllegalStateException(exception);
        }
    }

    private static Attributes outcome(String outcome) {
        return Attributes.of(TopicVectorsJob.OUTCOME, outcome);
    }

    private static Meter meterOf(LongCounter counter) {
        var meter = mock(Meter.class);
        var builder = mock(LongCounterBuilder.class, RETURNS_SELF);
        when(builder.build()).thenReturn(counter);
        when(meter.counterBuilder("topics.vectors.ticks")).thenReturn(builder);
        return meter;
    }
}
