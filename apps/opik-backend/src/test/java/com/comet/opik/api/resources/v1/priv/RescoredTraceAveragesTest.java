package com.comet.opik.api.resources.v1.priv;

import com.comet.opik.api.Dataset;
import com.comet.opik.api.DatasetItem;
import com.comet.opik.api.DatasetItemBatch;
import com.comet.opik.api.DatasetItemSource;
import com.comet.opik.api.Experiment;
import com.comet.opik.api.ExperimentItem;
import com.comet.opik.api.FeedbackScoreAverage;
import com.comet.opik.api.FeedbackScoreItem.FeedbackScoreBatchItem;
import com.comet.opik.api.PercentageValues;
import com.comet.opik.api.Project;
import com.comet.opik.api.ProjectStats;
import com.comet.opik.api.ProjectStats.AvgValueStat;
import com.comet.opik.api.ProjectStats.PercentageValueStat;
import com.comet.opik.api.ProjectStats.ProjectStatItem;
import com.comet.opik.api.ScoreSource;
import com.comet.opik.api.Span;
import com.comet.opik.api.Trace;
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
import com.comet.opik.api.resources.utils.resources.DatasetResourceClient;
import com.comet.opik.api.resources.utils.resources.ExperimentResourceClient;
import com.comet.opik.api.resources.utils.resources.ProjectResourceClient;
import com.comet.opik.api.resources.utils.resources.SpanResourceClient;
import com.comet.opik.api.resources.utils.resources.TraceResourceClient;
import com.comet.opik.domain.experiments.aggregations.ExperimentAggregatesService;
import com.comet.opik.extensions.DropwizardAppExtensionProvider;
import com.comet.opik.extensions.RegisterApp;
import com.comet.opik.infrastructure.auth.RequestContext;
import com.comet.opik.podam.PodamFactoryUtils;
import com.redis.testcontainers.RedisContainer;
import org.apache.commons.lang3.RandomStringUtils;
import org.apache.commons.lang3.RandomUtils;
import org.assertj.core.api.recursive.comparison.RecursiveComparisonConfiguration;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.extension.ExtendWith;
import org.testcontainers.clickhouse.ClickHouseContainer;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.Network;
import org.testcontainers.lifecycle.Startables;
import org.testcontainers.mysql.MySQLContainer;
import reactor.core.publisher.Mono;
import ru.vyarus.dropwizard.guice.test.ClientSupport;
import ru.vyarus.dropwizard.guice.test.jupiter.ext.TestDropwizardAppExtension;
import uk.co.jemos.podam.api.PodamFactory;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.SQLException;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static com.comet.opik.api.resources.utils.ClickHouseContainerUtils.DATABASE_NAME;
import static com.comet.opik.api.resources.utils.WireMockUtils.WireMockRuntime;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Averages of a trace that was scored again under the same name and author: only the latest value counts.
 *
 * <p>ClickHouse drops the replaced row when it merges parts, at a time it chooses. Merges are stopped here, so both rows
 * are there when the averages are read.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@DisplayName("Averages of a rescored trace")
@ExtendWith(DropwizardAppExtensionProvider.class)
class RescoredTraceAveragesTest {

    private static final String WORKSPACE_ID = UUID.randomUUID().toString();
    private static final String WORKSPACE_NAME = UUID.randomUUID().toString();
    private static final String API_KEY = UUID.randomUUID().toString();
    private static final String USER = UUID.randomUUID().toString();
    private static final String OTHER_API_KEY = UUID.randomUUID().toString();
    private static final String OTHER_USER = UUID.randomUUID().toString();

    private final Network network = Network.newNetwork();
    private final RedisContainer redis = RedisContainerUtils.newRedisContainer();
    private final MySQLContainer mysql = MySQLContainerUtils.newMySQLContainer();
    private final GenericContainer<?> zookeeper = ClickHouseContainerUtils.newZookeeperContainer(false, network);
    private final ClickHouseContainer clickHouse = ClickHouseContainerUtils.newClickHouseContainer(false, network,
            zookeeper);
    private final WireMockRuntime wireMock;

    @RegisterApp
    private final TestDropwizardAppExtension app;

    {
        Startables.deepStart(redis, mysql, clickHouse, zookeeper).join();
        wireMock = WireMockUtils.startWireMock();
        MigrationUtils.runMysqlDbMigration(mysql);
        MigrationUtils.runClickhouseDbMigration(clickHouse);
        app = TestDropwizardAppExtensionUtils.newTestDropwizardAppExtension(
                AppContextConfig.builder()
                        .jdbcUrl(mysql.getJdbcUrl())
                        .databaseAnalyticsFactory(
                                ClickHouseContainerUtils.newDatabaseAnalyticsFactory(clickHouse, DATABASE_NAME))
                        .runtimeInfo(wireMock.runtimeInfo())
                        .redisUrl(redis.getRedisURI())
                        // The dataset item stats under test are the ones read without dataset versioning.
                        .customConfigs(List.of(new CustomConfig("serviceToggles.datasetVersioningEnabled", "false")))
                        .build());
    }

    private final PodamFactory factory = PodamFactoryUtils.newPodamFactory();
    private final String scoreName = RandomStringUtils.secure().nextAlphanumeric(32);

    private ProjectResourceClient projectClient;
    private TraceResourceClient traceClient;
    private SpanResourceClient spanClient;
    private DatasetResourceClient datasetClient;
    private ExperimentResourceClient experimentClient;
    private ExperimentAggregatesService experimentAggregatesService;

    @BeforeAll
    void setUpAll(ClientSupport client, ExperimentAggregatesService experimentAggregatesService) throws SQLException {
        var baseUrl = TestUtils.getBaseUrl(client);
        ClientSupportUtils.config(client);
        AuthTestUtils.mockTargetWorkspace(wireMock.server(), API_KEY, WORKSPACE_NAME, WORKSPACE_ID, USER);
        AuthTestUtils.mockTargetWorkspace(wireMock.server(), OTHER_API_KEY, WORKSPACE_NAME, WORKSPACE_ID, OTHER_USER);
        this.projectClient = new ProjectResourceClient(client, baseUrl, factory);
        this.traceClient = new TraceResourceClient(client, baseUrl);
        this.spanClient = new SpanResourceClient(client, baseUrl);
        this.datasetClient = new DatasetResourceClient(client, baseUrl);
        this.experimentClient = new ExperimentResourceClient(client, baseUrl, factory);
        this.experimentAggregatesService = experimentAggregatesService;

        try (var connection = clickHouse.createConnection(""); var statement = connection.createStatement()) {
            statement.execute("SYSTEM STOP MERGES %s.authored_feedback_scores".formatted(DATABASE_NAME));
        }
    }

    @AfterAll
    void tearDownAll() {
        wireMock.server().stop();
        clickHouse.stop();
        zookeeper.stop();
        network.close();
    }

    @Test
    void datasetItemStatsUseTheLatestScores() {
        var project = createProject();
        var trace = createTrace(project);
        var experiment = createExperiment(trace);
        scoreTrace(project, trace);
        var expectedAverage = scoreTrace(project, trace);

        assertDatasetItemStats(experiment, expectedAverage);
    }

    @Test
    void datasetItemStatsCountTheLatestScoreOfEachQueue() {
        var project = createProject();
        var trace = createTrace(project);
        var experiment = createExperiment(trace);
        var expectedAverage = scoreTraceFromTwoQueues(project, trace);

        assertDatasetItemStats(experiment, expectedAverage);
    }

    @Test
    void experimentAggregatesUseTheLatestScores() throws SQLException {
        var project = createProject();
        var trace = createTrace(project);
        createSpan(project, trace);
        var experiment = createExperiment(trace);
        scoreTrace(project, trace);
        var expectedAverage = scoreTrace(project, trace);

        assertExperimentAggregates(experiment, expectedAverage);
    }

    @Test
    void experimentAggregatesCountTheLatestScoreOfEachQueue() throws SQLException {
        var project = createProject();
        var trace = createTrace(project);
        createSpan(project, trace);
        var experiment = createExperiment(trace);
        var expectedAverage = scoreTraceFromTwoQueues(project, trace);

        assertExperimentAggregates(experiment, expectedAverage);
    }

    /** The experiment has one trace, so its percentiles are that trace's average. */
    private void assertDatasetItemStats(Experiment experiment, BigDecimal expectedAverage) {
        var actualStats = datasetClient.getDatasetExperimentItemsStats(experiment.datasetId(),
                List.of(experiment.id()), API_KEY, WORKSPACE_NAME, null);

        assertThat(scoreStats(actualStats))
                .usingRecursiveFieldByFieldElementComparator(RecursiveComparisonConfiguration.builder()
                        .withComparatorForType(BigDecimal::compareTo, BigDecimal.class)
                        .build())
                .containsExactlyInAnyOrder(averageStat("feedback_scores", expectedAverage),
                        new PercentageValueStat("feedback_scores.%s".formatted(scoreName),
                                new PercentageValues(expectedAverage, expectedAverage, expectedAverage)));
    }

    /** The experiment has one trace, so its percentiles are that trace's average. */
    private void assertExperimentAggregates(Experiment experiment, BigDecimal expectedAverage) throws SQLException {
        inWorkspace(experimentAggregatesService.populateAggregations(experiment.id()));
        var actualExperiment = inWorkspace(experimentAggregatesService.getExperimentFromAggregates(experiment.id()));

        assertThat(actualExperiment.feedbackScores())
                .usingRecursiveFieldByFieldElementComparator(RecursiveComparisonConfiguration.builder()
                        .withComparatorForType(BigDecimal::compareTo, BigDecimal.class)
                        .build())
                .containsExactly(new FeedbackScoreAverage(scoreName, expectedAverage));
        assertThat(savedPercentiles(experiment)).containsExactly(expectedAverage.doubleValue(),
                expectedAverage.doubleValue(), expectedAverage.doubleValue());
    }

    /** Read from the table because no endpoint returns the saved percentiles: the items stats calculate their own. */
    private List<Double> savedPercentiles(Experiment experiment) throws SQLException {
        try (var connection = clickHouse.createConnection("");
                var statement = connection.prepareStatement("""
                        SELECT percentiles['p50'], percentiles['p90'], percentiles['p99']
                        FROM (
                            SELECT feedback_scores_percentiles[?] AS percentiles
                            FROM %s.experiment_aggregates FINAL
                            WHERE workspace_id = ? AND id = ?
                        )
                        """.formatted(DATABASE_NAME))) {
            statement.setString(1, scoreName);
            statement.setString(2, WORKSPACE_ID);
            statement.setString(3, experiment.id().toString());
            try (var result = statement.executeQuery()) {
                assertThat(result.next()).isTrue();
                return List.of(result.getDouble(1), result.getDouble(2), result.getDouble(3));
            }
        }
    }

    private Project createProject() {
        var project = factory.manufacturePojo(Project.class);
        var projectId = projectClient.createProject(project.name(), API_KEY, WORKSPACE_NAME);
        return project.toBuilder().id(projectId).build();
    }

    private Trace createTrace(Project project) {
        var trace = factory.manufacturePojo(Trace.class).toBuilder()
                .projectName(project.name())
                .feedbackScores(null)
                .build();
        traceClient.createTrace(trace, API_KEY, WORKSPACE_NAME);
        return trace;
    }

    private Span createSpan(Project project, Trace trace) {
        var span = factory.manufacturePojo(Span.class).toBuilder()
                .projectName(project.name())
                .traceId(trace.id())
                .parentSpanId(null)
                .feedbackScores(null)
                .build();
        spanClient.createSpan(span, API_KEY, WORKSPACE_NAME);
        return span;
    }

    /** An experiment whose only item is the trace. */
    private Experiment createExperiment(Trace trace) {
        var dataset = factory.manufacturePojo(Dataset.class).toBuilder()
                .id(null)
                .projectId(null)
                .projectName(null)
                .build();
        var datasetId = datasetClient.createDataset(dataset, API_KEY, WORKSPACE_NAME);
        var datasetItem = factory.manufacturePojo(DatasetItem.class).toBuilder()
                .source(DatasetItemSource.SDK)
                .traceId(null)
                .spanId(null)
                .build();
        datasetClient.createDatasetItems(
                DatasetItemBatch.builder().datasetId(datasetId).items(List.of(datasetItem)).build(),
                WORKSPACE_NAME, API_KEY);
        var experiment = experimentClient.createPartialExperiment().datasetName(dataset.name()).build();
        var experimentId = experimentClient.create(experiment, API_KEY, WORKSPACE_NAME);
        experimentClient.createExperimentItem(Set.of(factory.manufacturePojo(ExperimentItem.class).toBuilder()
                .experimentId(experimentId)
                .datasetItemId(datasetItem.id())
                .traceId(trace.id())
                .build()), API_KEY, WORKSPACE_NAME);
        return experiment.toBuilder().id(experimentId).datasetId(datasetId).build();
    }

    /** Scores the trace as two authors, whose values are both kept, and returns their average. */
    private BigDecimal scoreTrace(Project project, Trace trace) {
        var score = score(project, trace.id());
        var otherScore = score(project, trace.id());
        traceClient.feedbackScores(List.of(score), API_KEY, WORKSPACE_NAME);
        traceClient.feedbackScores(List.of(otherScore), OTHER_API_KEY, WORKSPACE_NAME);
        return average(score, otherScore);
    }

    /**
     * Scores the trace from two annotation queues as one author, then again from the first. Both queues count, so it
     * returns the average of the first one's new value and the second one's.
     */
    private BigDecimal scoreTraceFromTwoQueues(Project project, Trace trace) {
        var replacedScore = score(project, trace.id()).toBuilder().sourceQueueId(factory.manufacturePojo(UUID.class))
                .build();
        var otherQueueScore = score(project, trace.id()).toBuilder()
                .sourceQueueId(factory.manufacturePojo(UUID.class))
                .build();
        var latestScore = score(project, trace.id()).toBuilder().sourceQueueId(replacedScore.sourceQueueId()).build();
        List.of(replacedScore, otherQueueScore, latestScore)
                .forEach(score -> traceClient.feedbackScores(List.of(score), API_KEY, WORKSPACE_NAME));
        return average(latestScore, otherQueueScore);
    }

    private FeedbackScoreBatchItem score(Project project, UUID entityId) {
        return factory.manufacturePojo(FeedbackScoreBatchItem.class).toBuilder()
                .id(entityId)
                .projectName(project.name())
                .projectId(project.id())
                .name(scoreName)
                .value(BigDecimal.valueOf(RandomUtils.secure().randomInt(0, 100)))
                .source(ScoreSource.ONLINE_SCORING)
                .sourceQueueId(null)
                .build();
    }

    private static BigDecimal average(FeedbackScoreBatchItem first, FeedbackScoreBatchItem second) {
        return first.value().add(second.value()).divide(BigDecimal.TWO, 9, RoundingMode.HALF_UP);
    }

    private static <T> T inWorkspace(Mono<T> mono) {
        return mono.contextWrite(context -> context
                .put(RequestContext.USER_NAME, USER)
                .put(RequestContext.WORKSPACE_ID, WORKSPACE_ID))
                .block();
    }

    private AvgValueStat averageStat(String prefix, BigDecimal average) {
        return new AvgValueStat("%s.%s".formatted(prefix, scoreName), average.doubleValue());
    }

    private List<ProjectStatItem<?>> scoreStats(ProjectStats stats) {
        return stats.stats().stream().filter(stat -> stat.getName().endsWith(scoreName)).toList();
    }
}
