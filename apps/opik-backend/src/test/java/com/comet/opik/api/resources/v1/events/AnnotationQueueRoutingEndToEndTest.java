package com.comet.opik.api.resources.v1.events;

import com.comet.opik.api.AnnotationQueue;
import com.comet.opik.api.AnnotationQueue.AnnotationScope;
import com.comet.opik.api.AnnotationQueueAutomation;
import com.comet.opik.api.AnnotationQueueItem;
import com.comet.opik.api.AnnotationQueueItemSource;
import com.comet.opik.api.FeedbackScoreItem.FeedbackScoreBatchItem;
import com.comet.opik.api.Project;
import com.comet.opik.api.ScoreSource;
import com.comet.opik.api.Source;
import com.comet.opik.api.Trace;
import com.comet.opik.api.TraceUpdate;
import com.comet.opik.api.annotationqueue.AutomationFilter;
import com.comet.opik.api.filter.Operator;
import com.comet.opik.api.resources.utils.AuthTestUtils;
import com.comet.opik.api.resources.utils.ClickHouseContainerUtils;
import com.comet.opik.api.resources.utils.ClientSupportUtils;
import com.comet.opik.api.resources.utils.MigrationUtils;
import com.comet.opik.api.resources.utils.MySQLContainerUtils;
import com.comet.opik.api.resources.utils.RedisContainerUtils;
import com.comet.opik.api.resources.utils.TestDropwizardAppExtensionUtils;
import com.comet.opik.api.resources.utils.TestDropwizardAppExtensionUtils.AppContextConfig;
import com.comet.opik.api.resources.utils.TestDropwizardAppExtensionUtils.CustomConfig;
import com.comet.opik.api.resources.utils.TestUtils;
import com.comet.opik.api.resources.utils.WireMockUtils;
import com.comet.opik.api.resources.utils.resources.AnnotationQueuesResourceClient;
import com.comet.opik.api.resources.utils.resources.ProjectResourceClient;
import com.comet.opik.api.resources.utils.resources.TraceResourceClient;
import com.comet.opik.domain.AnnotationQueueAutomationService;
import com.comet.opik.extensions.DropwizardAppExtensionProvider;
import com.comet.opik.extensions.RegisterApp;
import com.comet.opik.podam.PodamFactoryUtils;
import com.fasterxml.uuid.Generators;
import com.fasterxml.uuid.impl.TimeBasedEpochGenerator;
import com.redis.testcontainers.RedisContainer;
import org.apache.commons.lang3.RandomStringUtils;
import org.apache.http.HttpStatus;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.extension.ExtendWith;
import org.testcontainers.clickhouse.ClickHouseContainer;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.lifecycle.Startables;
import org.testcontainers.mysql.MySQLContainer;
import ru.vyarus.dropwizard.guice.test.ClientSupport;
import ru.vyarus.dropwizard.guice.test.jupiter.ext.TestDropwizardAppExtension;
import uk.co.jemos.podam.api.PodamFactory;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import static com.comet.opik.api.resources.utils.ClickHouseContainerUtils.DATABASE_NAME;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

/**
 * Which traces and threads an automation adds to its queue, end to end: data is written through the public API,
 * and the listener, the Redis buffer, the flush job and the routing consumer all run as deployed.
 *
 * <p>Each case writes the entities it expects to be routed and the ones it expects to be left out in one request,
 * so they travel in one routing message: once the expected ones are in the queue, the others have been decided too.
 * The buffer delay and the flush interval are shortened so a case waits seconds rather than the deployed 20.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(DropwizardAppExtensionProvider.class)
@DisplayName("Annotation Queue Routing End To End Test")
class AnnotationQueueRoutingEndToEndTest {

    private static final String API_KEY = UUID.randomUUID().toString();
    private static final String USER = UUID.randomUUID().toString();
    private static final String WORKSPACE_ID = UUID.randomUUID().toString();
    private static final String WORKSPACE_NAME = "workspace-" + RandomStringUtils.secure().nextAlphanumeric(20);
    private static final TimeBasedEpochGenerator GENERATOR = Generators.timeBasedEpochGenerator();
    private static final Duration ROUTING_TIMEOUT = Duration.ofSeconds(30);

    private final RedisContainer redis = RedisContainerUtils.newRedisContainer();
    private final MySQLContainer mysql = MySQLContainerUtils.newMySQLContainer();
    private final GenericContainer<?> zookeeper = ClickHouseContainerUtils.newZookeeperContainer();
    private final ClickHouseContainer clickHouse = ClickHouseContainerUtils.newClickHouseContainer(zookeeper);
    private final WireMockUtils.WireMockRuntime wireMock;

    @RegisterApp
    private final TestDropwizardAppExtension APP;

    {
        Startables.deepStart(redis, mysql, clickHouse, zookeeper).join();

        wireMock = WireMockUtils.startWireMock();

        var databaseAnalyticsFactory = ClickHouseContainerUtils.newDatabaseAnalyticsFactory(clickHouse, DATABASE_NAME);

        MigrationUtils.runMysqlDbMigration(mysql);
        MigrationUtils.runClickhouseDbMigration(clickHouse);

        APP = TestDropwizardAppExtensionUtils.newTestDropwizardAppExtension(AppContextConfig.builder()
                .jdbcUrl(mysql.getJdbcUrl())
                .databaseAnalyticsFactory(databaseAnalyticsFactory)
                .runtimeInfo(wireMock.runtimeInfo())
                .redisUrl(redis.getRedisURI())
                .customConfigs(List.of(
                        new CustomConfig("annotationQueueRouting.debounceDelay", "500ms"),
                        new CustomConfig("annotationQueueRouting.jobInterval", "1s"),
                        new CustomConfig("annotationQueueRouting.jobLockTime", "800ms")))
                .build());
    }

    private final PodamFactory factory = PodamFactoryUtils.newPodamFactory();

    private ProjectResourceClient projectResourceClient;
    private TraceResourceClient traceResourceClient;
    private AnnotationQueuesResourceClient annotationQueuesResourceClient;
    private AnnotationQueueAutomationService automationService;

    @BeforeAll
    void setUpAll(ClientSupport client, AnnotationQueueAutomationService automationService) {
        this.automationService = automationService;

        ClientSupportUtils.config(client);
        AuthTestUtils.mockTargetWorkspace(wireMock.server(), API_KEY, WORKSPACE_NAME, WORKSPACE_ID, USER);

        String baseUrl = TestUtils.getBaseUrl(client);
        projectResourceClient = new ProjectResourceClient(client, baseUrl, factory);
        traceResourceClient = new TraceResourceClient(client, baseUrl);
        annotationQueuesResourceClient = new AnnotationQueuesResourceClient(client, baseUrl);
    }

    @AfterAll
    void tearDownAll() {
        wireMock.server().stop();
    }

    /** A Playground run is a developer trying things out, not traffic to review, so it is left out too. */
    @Test
    @DisplayName("a scored SDK trace is added when the automation's filters match it")
    void routesTheScoredTracesTheFiltersMatch() {
        var project = createProject();
        String scoreName = randomName("score");
        UUID queueId = createQueue(project, AnnotationScope.TRACE,
                List.of(List.of(filter("feedback_scores", Operator.LESS_THAN, scoreName, "0.5"))));

        UUID low = createTrace(project, Source.SDK);
        UUID high = createTrace(project, Source.SDK);
        UUID lowFromPlayground = createTrace(project, Source.PLAYGROUND);
        score(project, scoreName, Map.of(low, "0.1", high, "0.9", lowFromPlayground, "0.1"));

        awaitRouted(queueId, Set.of(low, high, lowFromPlayground), Set.of(low));
    }

    @Test
    @DisplayName("filter groups are OR-ed, over the traces of the queue's own project only")
    void routesWhatAnyFilterGroupMatchesInTheAutomationsProject() {
        var project = createProject();
        var otherProject = createProject();
        String firstTag = randomName("tag");
        String secondTag = randomName("tag");
        UUID queueId = createQueue(project, AnnotationScope.TRACE, List.of(
                List.of(filter("tags", Operator.CONTAINS, null, firstTag)),
                List.of(filter("tags", Operator.CONTAINS, null, secondTag))));

        var first = trace(project, Set.of(firstTag));
        var second = trace(project, Set.of(secondTag));
        var neither = trace(project, Set.of(randomName("tag")));
        var otherProjects = trace(otherProject, Set.of(firstTag));
        createTraces(first, second, neither, otherProjects);

        awaitRouted(queueId, Set.of(first.id(), second.id(), neither.id(), otherProjects.id()),
                Set.of(first.id(), second.id()));
    }

    /** A trace logged when it starts is judged once its SDK ends it, not on its half-written state. */
    @Test
    @DisplayName("a trace is added once it is finished, not while it is still running")
    void routesATraceOnceFinished() {
        var project = createProject();
        String tag = randomName("tag");
        UUID queueId = createQueue(project, AnnotationScope.TRACE,
                List.of(List.of(filter("tags", Operator.CONTAINS, null, tag))));

        var finished = trace(project, Set.of(tag));
        var running = trace(project, Set.of(tag)).toBuilder().endTime(null).build();
        createTraces(finished, running);

        awaitRouted(queueId, Set.of(finished.id(), running.id()), Set.of(finished.id()));

        traceResourceClient.updateTrace(running.id(), TraceUpdate.builder()
                .projectName(project.name())
                .endTime(Instant.now())
                .build(), API_KEY, WORKSPACE_NAME);

        awaitRouted(queueId, Set.of(finished.id(), running.id()), Set.of(finished.id(), running.id()));
    }

    @Test
    @DisplayName("a trace id reused in two projects is added to each project's queue")
    void routesATraceIdReusedAcrossProjectsInEachProject() {
        var project = createProject();
        var otherProject = createProject();
        String tag = randomName("tag");
        var filterGroups = List.of(List.of(filter("tags", Operator.CONTAINS, null, tag)));
        UUID queueId = createQueue(project, AnnotationScope.TRACE, filterGroups);
        UUID otherQueueId = createQueue(otherProject, AnnotationScope.TRACE, filterGroups);

        // Two requests: one batch keeps a single trace per id.
        UUID traceId = GENERATOR.generate();
        createTraces(trace(project, Set.of(tag)).toBuilder().id(traceId).build());
        createTraces(trace(otherProject, Set.of(tag)).toBuilder().id(traceId).build());

        awaitRouted(queueId, Set.of(traceId), Set.of(traceId));
        awaitRouted(otherQueueId, Set.of(traceId), Set.of(traceId));
    }

    /**
     * Threads are named by their own id in the threads filters and by their model id in a queue, so routing maps
     * one to the other.
     */
    @Test
    @DisplayName("a thread is added by its model id when the thread filters match it")
    void routesTheThreadsTheFiltersMatch() {
        var project = createProject();
        // A trace is two messages, the input and the output: this matches threads of two traces or more.
        UUID queueId = createQueue(project, AnnotationScope.THREAD,
                List.of(List.of(filter("number_of_messages", Operator.GREATER_THAN_EQUAL, null, "3"))));

        String longThread = randomName("thread");
        String shortThread = randomName("thread");
        createTraces(threadTrace(project, longThread), threadTrace(project, longThread),
                threadTrace(project, shortThread));
        UUID longThreadModelId = awaitThreadModelId(project, longThread);
        UUID shortThreadModelId = awaitThreadModelId(project, shortThread);

        traceResourceClient.closeTraceThreads(Set.of(longThread, shortThread), project.id(), project.name(),
                API_KEY, WORKSPACE_NAME);

        awaitRouted(queueId, Set.of(longThreadModelId, shortThreadModelId), Set.of(longThreadModelId));
    }

    private void awaitRouted(UUID queueId, Set<UUID> candidates, Set<UUID> expected) {
        Awaitility.await()
                .atMost(ROUTING_TIMEOUT)
                .pollInterval(Duration.ofMillis(500))
                .untilAsserted(() -> assertThat(annotationQueuesResourceClient
                        .searchAnnotationQueueItems(queueId, candidates, API_KEY, WORKSPACE_NAME, HttpStatus.SC_OK)
                        .content())
                        .extracting(AnnotationQueueItem::id, AnnotationQueueItem::source)
                        .containsExactlyInAnyOrderElementsOf(expected.stream()
                                .map(id -> tuple(id, AnnotationQueueItemSource.AUTOMATED))
                                .toList()));
    }

    private UUID awaitThreadModelId(Project project, String threadId) {
        return Awaitility.await()
                .atMost(ROUTING_TIMEOUT)
                .until(() -> traceResourceClient.getTraceThread(threadId, project.id(), API_KEY, WORKSPACE_NAME)
                        .threadModelId(), modelId -> modelId != null);
    }

    /**
     * Waits until the listener's guard sees the new automation, so the writes that follow are routed.
     */
    private UUID createQueue(Project project, AnnotationScope scope, List<List<AutomationFilter>> filterGroups) {
        var queue = factory.manufacturePojo(AnnotationQueue.class).toBuilder()
                .projectId(project.id())
                .projectName(project.name())
                .scope(scope)
                .annotatorsPerItem(1)
                .lockTimeoutSeconds(300)
                .automation(AnnotationQueueAutomation.builder()
                        .enabled(true)
                        .filterGroups(filterGroups)
                        .build())
                .build();
        annotationQueuesResourceClient.createAnnotationQueueBatch(new LinkedHashSet<>(List.of(queue)), API_KEY,
                WORKSPACE_NAME, HttpStatus.SC_NO_CONTENT);

        Awaitility.await()
                .atMost(ROUTING_TIMEOUT)
                .until(() -> automationService.hasEnabledAutomation(WORKSPACE_ID, project.id(), scope));

        return queue.id();
    }

    private Project createProject() {
        var project = factory.manufacturePojo(Project.class);
        UUID projectId = projectResourceClient.createProject(project, API_KEY, WORKSPACE_NAME);
        return project.toBuilder().id(projectId).build();
    }

    private UUID createTrace(Project project, Source source) {
        return traceResourceClient.createTrace(trace(project, Set.of()).toBuilder().source(source).build(), API_KEY,
                WORKSPACE_NAME);
    }

    private void createTraces(Trace... traces) {
        traceResourceClient.batchCreateTraces(List.of(traces), API_KEY, WORKSPACE_NAME);
    }

    private Trace trace(Project project, Set<String> tags) {
        return factory.manufacturePojo(Trace.class).toBuilder()
                .id(GENERATOR.generate())
                .projectName(project.name())
                .projectId(null)
                .threadId(null)
                .tags(tags)
                .source(Source.SDK)
                .startTime(Instant.now())
                .endTime(Instant.now())
                .feedbackScores(null)
                .usage(null)
                .build();
    }

    private Trace threadTrace(Project project, String threadId) {
        return trace(project, Set.of()).toBuilder().threadId(threadId).build();
    }

    /** One request, so the scores reach routing as one event. */
    private void score(Project project, String name, Map<UUID, String> valueByTrace) {
        traceResourceClient.feedbackScores(valueByTrace.entrySet().stream()
                .map(entry -> FeedbackScoreBatchItem.builder()
                        .id(entry.getKey())
                        .projectName(project.name())
                        .name(name)
                        .value(new BigDecimal(entry.getValue()))
                        .source(ScoreSource.SDK)
                        .build())
                .collect(Collectors.toList()), API_KEY, WORKSPACE_NAME);
    }

    private static AutomationFilter filter(String field, Operator operator, String key, String value) {
        return AutomationFilter.builder().field(field).operator(operator).key(key).value(value).build();
    }

    private static String randomName(String prefix) {
        return "%s-%s".formatted(prefix, RandomStringUtils.secure().nextAlphanumeric(20));
    }
}
