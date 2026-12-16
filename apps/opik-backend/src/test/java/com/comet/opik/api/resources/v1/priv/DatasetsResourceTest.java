package com.comet.opik.api.resources.v1.priv;

import com.comet.opik.api.AssertionResult;
import com.comet.opik.api.BatchDelete;
import com.comet.opik.api.Column;
import com.comet.opik.api.Comment;
import com.comet.opik.api.Dataset;
import com.comet.opik.api.DatasetExperimentItemStreamRequest;
import com.comet.opik.api.DatasetIdentifier;
import com.comet.opik.api.DatasetItem;
import com.comet.opik.api.DatasetItemBatch;
import com.comet.opik.api.DatasetItemBatchUpdate;
import com.comet.opik.api.DatasetItemChanges;
import com.comet.opik.api.DatasetItemSource;
import com.comet.opik.api.DatasetItemStreamRequest;
import com.comet.opik.api.DatasetItemUpdate;
import com.comet.opik.api.DatasetItemsDelete;
import com.comet.opik.api.DatasetLastExperimentCreated;
import com.comet.opik.api.DatasetLastOptimizationCreated;
import com.comet.opik.api.DatasetType;
import com.comet.opik.api.DatasetUpdate;
import com.comet.opik.api.DatasetVersion;
import com.comet.opik.api.EvaluationMethod;
import com.comet.opik.api.ExecutionPolicy;
import com.comet.opik.api.Experiment;
import com.comet.opik.api.ExperimentItem;
import com.comet.opik.api.ExperimentItemsBatch;
import com.comet.opik.api.ExperimentStatus;
import com.comet.opik.api.ExperimentType;
import com.comet.opik.api.FeedbackScoreBatchContainer;
import com.comet.opik.api.FeedbackScoreItem;
import com.comet.opik.api.Optimization;
import com.comet.opik.api.PageColumns;
import com.comet.opik.api.PercentageValues;
import com.comet.opik.api.Project;
import com.comet.opik.api.ProjectStats.AvgValueStat;
import com.comet.opik.api.ProjectStats.CountValueStat;
import com.comet.opik.api.ProjectStats.PercentageValueStat;
import com.comet.opik.api.ProjectStats.ProjectStatItem;
import com.comet.opik.api.Prompt;
import com.comet.opik.api.PromptVersion;
import com.comet.opik.api.ReactServiceErrorResponse;
import com.comet.opik.api.RunStatus;
import com.comet.opik.api.ScoreSource;
import com.comet.opik.api.Span;
import com.comet.opik.api.Trace;
import com.comet.opik.api.TraceUpdate;
import com.comet.opik.api.Visibility;
import com.comet.opik.api.VisibilityMode;
import com.comet.opik.api.error.ErrorMessage;
import com.comet.opik.api.events.TestSuiteEvaluation;
import com.comet.opik.api.events.TestSuiteTrial;
import com.comet.opik.api.filter.DatasetField;
import com.comet.opik.api.filter.DatasetFilter;
import com.comet.opik.api.filter.DatasetItemField;
import com.comet.opik.api.filter.DatasetItemFilter;
import com.comet.opik.api.filter.ExperimentsComparisonFilter;
import com.comet.opik.api.filter.ExperimentsComparisonValidKnownField;
import com.comet.opik.api.filter.FieldType;
import com.comet.opik.api.filter.Filter;
import com.comet.opik.api.filter.Operator;
import com.comet.opik.api.resources.utils.AuthTestUtils;
import com.comet.opik.api.resources.utils.ClickHouseContainerUtils;
import com.comet.opik.api.resources.utils.ClientSupportUtils;
import com.comet.opik.api.resources.utils.DurationUtils;
import com.comet.opik.api.resources.utils.MigrationUtils;
import com.comet.opik.api.resources.utils.MySQLContainerUtils;
import com.comet.opik.api.resources.utils.MySQLTextOrder;
import com.comet.opik.api.resources.utils.ProtectedEndpoint;
import com.comet.opik.api.resources.utils.RedisContainerUtils;
import com.comet.opik.api.resources.utils.StatsUtils;
import com.comet.opik.api.resources.utils.TestDropwizardAppExtensionUtils;
import com.comet.opik.api.resources.utils.TestUtils;
import com.comet.opik.api.resources.utils.WireMockUtils;
import com.comet.opik.api.resources.utils.resources.DatasetResourceClient;
import com.comet.opik.api.resources.utils.resources.ExperimentResourceClient;
import com.comet.opik.api.resources.utils.resources.OptimizationResourceClient;
import com.comet.opik.api.resources.utils.resources.ProjectResourceClient;
import com.comet.opik.api.resources.utils.resources.PromptResourceClient;
import com.comet.opik.api.resources.utils.resources.SpanResourceClient;
import com.comet.opik.api.resources.utils.resources.TraceResourceClient;
import com.comet.opik.api.resources.utils.traces.TraceAssertions;
import com.comet.opik.api.sorting.Direction;
import com.comet.opik.api.sorting.SortableFields;
import com.comet.opik.api.sorting.SortingField;
import com.comet.opik.domain.AssertionEvaluation;
import com.comet.opik.domain.AssertionResultDAO;
import com.comet.opik.domain.AssertionVerdictOrigin;
import com.comet.opik.domain.DatasetDAO;
import com.comet.opik.domain.DatasetVersionService;
import com.comet.opik.domain.EntityType;
import com.comet.opik.domain.FeedbackScoreMapper;
import com.comet.opik.domain.SpanType;
import com.comet.opik.domain.experiments.aggregations.ExperimentAggregatesService;
import com.comet.opik.domain.stats.StatsMapper;
import com.comet.opik.extensions.DropwizardAppExtensionProvider;
import com.comet.opik.extensions.RegisterApp;
import com.comet.opik.infrastructure.auth.RequestContext;
import com.comet.opik.infrastructure.auth.WorkspaceUserPermission;
import com.comet.opik.infrastructure.db.TransactionTemplateAsync;
import com.comet.opik.podam.PodamFactoryUtils;
import com.comet.opik.utils.JsonUtils;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.BigIntegerNode;
import com.fasterxml.jackson.databind.node.BooleanNode;
import com.fasterxml.jackson.databind.node.DoubleNode;
import com.fasterxml.jackson.databind.node.IntNode;
import com.fasterxml.jackson.databind.node.NullNode;
import com.fasterxml.jackson.databind.node.TextNode;
import com.fasterxml.uuid.Generators;
import com.fasterxml.uuid.impl.TimeBasedEpochGenerator;
import com.github.tomakehurst.wiremock.client.WireMock;
import com.google.common.collect.ImmutableMap;
import com.google.inject.Injector;
import com.redis.testcontainers.RedisContainer;
import jakarta.ws.rs.client.Entity;
import jakarta.ws.rs.client.WebTarget;
import jakarta.ws.rs.core.GenericType;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.apache.commons.collections4.CollectionUtils;
import org.apache.commons.collections4.ListUtils;
import org.apache.commons.lang3.RandomStringUtils;
import org.apache.commons.lang3.RandomUtils;
import org.apache.hc.core5.http.HttpStatus;
import org.assertj.core.api.recursive.comparison.RecursiveComparisonConfiguration;
import org.awaitility.Awaitility;
import org.glassfish.jersey.client.ChunkedInput;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Named;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.testcontainers.clickhouse.ClickHouseContainer;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.lifecycle.Startables;
import org.testcontainers.mysql.MySQLContainer;
import reactor.core.publisher.Flux;
import ru.vyarus.dropwizard.guice.test.ClientSupport;
import ru.vyarus.dropwizard.guice.test.jupiter.ext.TestDropwizardAppExtension;
import ru.vyarus.guicey.jdbi3.tx.TransactionTemplate;
import uk.co.jemos.podam.api.PodamFactory;
import uk.co.jemos.podam.api.PodamUtils;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.Spliterator;
import java.util.Spliterators;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;

import static com.comet.opik.api.Column.ColumnType;
import static com.comet.opik.api.DatasetItem.DatasetItemPage;
import static com.comet.opik.api.FeedbackScoreBatchContainer.FeedbackScoreBatch;
import static com.comet.opik.api.FeedbackScoreItem.FeedbackScoreBatchItem;
import static com.comet.opik.api.Visibility.PRIVATE;
import static com.comet.opik.api.Visibility.PUBLIC;
import static com.comet.opik.api.resources.utils.ClickHouseContainerUtils.DATABASE_NAME;
import static com.comet.opik.api.resources.utils.CommentAssertionUtils.IGNORED_FIELDS_COMMENTS;
import static com.comet.opik.api.resources.utils.FeedbackScoreAssertionUtils.assertFeedbackScoresIgnoredFieldsAndSetThemToNull;
import static com.comet.opik.api.resources.utils.TestHttpClientUtils.FAKE_API_KEY_MESSAGE;
import static com.comet.opik.api.resources.utils.TestHttpClientUtils.NO_API_KEY_RESPONSE;
import static com.comet.opik.api.resources.utils.TestHttpClientUtils.UNAUTHORIZED_RESPONSE;
import static com.comet.opik.api.resources.utils.TestUtils.getIdFromLocation;
import static com.comet.opik.api.resources.utils.TestUtils.toURLEncodedQueryParam;
import static com.comet.opik.api.resources.utils.WireMockUtils.WireMockRuntime;
import static com.comet.opik.api.resources.utils.datasets.DatasetItemAssertions.assertDatasetItem;
import static com.comet.opik.api.resources.utils.datasets.DatasetItemAssertions.assertDatasetItemsInOrder;
import static com.comet.opik.api.resources.utils.datasets.DatasetItemAssertions.ignoredFieldsPlus;
import static com.comet.opik.api.resources.v1.priv.OptimizationsResourceTest.OPTIMIZATION_IGNORED_FIELDS;
import static com.comet.opik.domain.ProjectService.DEFAULT_PROJECT;
import static com.comet.opik.infrastructure.auth.RequestContext.SESSION_COOKIE;
import static com.comet.opik.infrastructure.auth.RequestContext.WORKSPACE_HEADER;
import static com.comet.opik.infrastructure.auth.WorkspaceUserPermission.DATASET_CREATE;
import static com.comet.opik.infrastructure.auth.WorkspaceUserPermission.DATASET_DELETE;
import static com.comet.opik.infrastructure.auth.WorkspaceUserPermission.DATASET_EDIT;
import static com.comet.opik.infrastructure.auth.WorkspaceUserPermission.DATASET_VIEW;
import static com.comet.opik.infrastructure.auth.WorkspaceUserPermission.EXPERIMENT_VIEW;
import static com.comet.opik.infrastructure.auth.WorkspaceUserPermission.PROJECT_DATA_VIEW;
import static com.comet.opik.infrastructure.db.TransactionTemplateAsync.WRITE;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.matching;
import static com.github.tomakehurst.wiremock.client.WireMock.matchingJsonPath;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static java.util.stream.Collectors.flatMapping;
import static java.util.stream.Collectors.groupingBy;
import static java.util.stream.Collectors.mapping;
import static java.util.stream.Collectors.toCollection;
import static java.util.stream.Collectors.toList;
import static java.util.stream.Collectors.toMap;
import static java.util.stream.Collectors.toSet;
import static java.util.stream.Collectors.toUnmodifiableSet;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@DisplayName("Dataset Resource Test")
@ExtendWith(DropwizardAppExtensionProvider.class)
class DatasetsResourceTest {

    private static final String BASE_RESOURCE_URI = "%s/v1/private/datasets";
    private static final String EXPERIMENT_RESOURCE_URI = "%s/v1/private/experiments";
    private static final String DATASET_ITEMS_WITH_EXPERIMENT_ITEMS_PATH = "/items/experiments/items";

    private static final String URL_TEMPLATE_TRACES = "%s/v1/private/traces";

    public static final String[] IGNORED_FIELDS_LIST = {"feedbackScores", "createdAt", "lastUpdatedAt", "createdBy",
            "lastUpdatedBy", "comments", "projectName", "traceMetadata"};
    public static final String[] DATASET_IGNORED_FIELDS = {"id", "createdAt", "lastUpdatedAt", "createdBy",
            "lastUpdatedBy", "projectName", "experimentCount", "mostRecentExperimentAt", "lastCreatedExperimentAt",
            "datasetItemsCount", "lastCreatedOptimizationAt", "mostRecentOptimizationAt", "optimizationCount",
            "status", "latestVersion"};

    public static final String API_KEY = UUID.randomUUID().toString();
    private static final String USER = UUID.randomUUID().toString();
    private static final String WORKSPACE_ID = UUID.randomUUID().toString();
    private static final String TEST_WORKSPACE = UUID.randomUUID().toString();

    private static final TimeBasedEpochGenerator GENERATOR = Generators.timeBasedEpochGenerator();
    // The sub-microsecond part is dropped by ClickHouse, so the expected duration is the truncated literal
    private static final Duration TRACE_DURATION = Duration.ofNanos(1_500_250_700);
    private static final double EXPECTED_TRACE_DURATION_MILLIS = 1500.25;

    private final RedisContainer REDIS = RedisContainerUtils.newRedisContainer();
    private final MySQLContainer MYSQL = MySQLContainerUtils.newMySQLContainer();
    private final GenericContainer<?> ZOOKEEPER_CONTAINER = ClickHouseContainerUtils.newZookeeperContainer();
    private final ClickHouseContainer CLICKHOUSE = ClickHouseContainerUtils.newClickHouseContainer(ZOOKEEPER_CONTAINER);

    private final WireMockRuntime wireMock;

    @RegisterApp
    private final TestDropwizardAppExtension APP;

    {
        Startables.deepStart(REDIS, MYSQL, CLICKHOUSE, ZOOKEEPER_CONTAINER).join();

        wireMock = WireMockUtils.startWireMock();

        var databaseAnalyticsFactory = ClickHouseContainerUtils.newDatabaseAnalyticsFactory(
                CLICKHOUSE, DATABASE_NAME);

        MigrationUtils.runMysqlDbMigration(MYSQL);
        MigrationUtils.runClickhouseDbMigration(CLICKHOUSE);

        APP = TestDropwizardAppExtensionUtils.newTestDropwizardAppExtension(
                MYSQL.getJdbcUrl(),
                databaseAnalyticsFactory,
                wireMock.runtimeInfo(),
                REDIS.getRedisURI());
    }

    private final PodamFactory factory = PodamFactoryUtils.newPodamFactory();

    private String baseURI;
    private ClientSupport client;
    private PromptResourceClient promptResourceClient;
    private ExperimentResourceClient experimentResourceClient;
    private DatasetResourceClient datasetResourceClient;
    private TraceResourceClient traceResourceClient;
    private SpanResourceClient spanResourceClient;
    private TransactionTemplate mySqlTemplate;
    private OptimizationResourceClient optimizationResourceClient;
    private ProjectResourceClient projectResourceClient;
    private ExperimentAggregatesService experimentAggregatesService;
    private TransactionTemplateAsync clickHouseTemplate;
    private DatasetVersionService datasetVersionService;
    private AssertionResultDAO assertionResultDAO;

    @BeforeAll
    void setUpAll(ClientSupport client, TransactionTemplate mySqlTemplate, Injector injector) {

        this.baseURI = TestUtils.getBaseUrl(client);
        this.client = client;
        this.mySqlTemplate = mySqlTemplate;

        ClientSupportUtils.config(client);

        mockTargetWorkspace(API_KEY, TEST_WORKSPACE, WORKSPACE_ID);

        promptResourceClient = new PromptResourceClient(client, baseURI, factory);
        experimentResourceClient = new ExperimentResourceClient(client, baseURI, factory);
        datasetResourceClient = new DatasetResourceClient(client, baseURI);
        traceResourceClient = new TraceResourceClient(this.client, baseURI);
        spanResourceClient = new SpanResourceClient(this.client, baseURI);
        optimizationResourceClient = new OptimizationResourceClient(client, baseURI, factory);
        projectResourceClient = new ProjectResourceClient(client, baseURI, factory);
        experimentAggregatesService = injector.getInstance(ExperimentAggregatesService.class);
        clickHouseTemplate = injector.getInstance(TransactionTemplateAsync.class);
        datasetVersionService = injector.getInstance(DatasetVersionService.class);
        assertionResultDAO = injector.getInstance(AssertionResultDAO.class);
    }

    @AfterAll
    void tearDownAll() {
        wireMock.server().stop();
    }

    private void mockTargetWorkspace(String apiKey, String workspaceName, String workspaceId) {
        AuthTestUtils.mockTargetWorkspace(wireMock.server(), apiKey, workspaceName, workspaceId, USER);
    }

    private void mockSessionCookieTargetWorkspace(String sessionToken, String workspaceName,
            String workspaceId) {
        AuthTestUtils.mockSessionCookieTargetWorkspace(wireMock.server(), sessionToken, workspaceName, workspaceId,
                USER);
    }

    private UUID createAndAssert(Dataset dataset) {
        return createAndAssert(dataset, API_KEY, TEST_WORKSPACE);
    }

    private UUID createAndAssert(Dataset dataset, String apiKey, String workspaceName) {
        try (var actualResponse = client.target(BASE_RESOURCE_URI.formatted(baseURI))
                .request()
                .accept(MediaType.APPLICATION_JSON_TYPE)
                .header(HttpHeaders.AUTHORIZATION, apiKey)
                .header(WORKSPACE_HEADER, workspaceName)
                .post(Entity.json(dataset))) {

            assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(201);
            assertThat(actualResponse.hasEntity()).isFalse();

            var id = getIdFromLocation(actualResponse.getLocation());

            assertThat(id).isNotNull();
            assertThat(id.version()).isEqualTo(7);

            return id;
        }
    }

    private Dataset getAndAssertEquals(UUID id, Dataset expected, String workspaceName, String apiKey) {
        var actualResponse = client.target(BASE_RESOURCE_URI.formatted(baseURI))
                .path(id.toString())
                .request()
                .header(HttpHeaders.AUTHORIZATION, apiKey)
                .header(WORKSPACE_HEADER, workspaceName)
                .get();

        assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(200);
        var actualEntity = actualResponse.readEntity(Dataset.class);

        assertThat(actualEntity.id()).isEqualTo(id);
        assertThat(actualEntity).usingRecursiveComparison()
                .ignoringFields(DATASET_IGNORED_FIELDS)
                .isEqualTo(withDefaultProject(List.of(expected), workspaceName, apiKey).getFirst());

        assertThat(actualEntity.lastUpdatedBy()).isEqualTo(USER);
        assertThat(actualEntity.createdBy()).isEqualTo(USER);
        assertThat(actualEntity.createdAt()).isInThePast();
        assertThat(actualEntity.lastUpdatedAt()).isInThePast();
        assertThat(actualEntity.experimentCount()).isNotNull();
        assertThat(actualEntity.datasetItemsCount()).isNotNull();

        return actualEntity;
    }

    @Nested
    @DisplayName("Required permissions")
    class RequiredPermissionsTest {

        @Test
        @DisplayName("Delete dataset by id passes required permissions to auth endpoint")
        void deleteDatasetByIdPassesRequiredPermissionsToAuthEndpoint() {
            String apiKey = UUID.randomUUID().toString();
            String workspaceName = "test-workspace-" + UUID.randomUUID();
            String workspaceId = UUID.randomUUID().toString();
            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            var dataset = buildDataset();
            var id = datasetResourceClient.createDataset(dataset, apiKey, workspaceName);

            wireMock.server().resetRequests();
            datasetResourceClient.callDeleteDataset(id, apiKey, workspaceName).close();

            wireMock.server().verify(
                    postRequestedFor(urlPathEqualTo("/opik/auth"))
                            .withRequestBody(matchingJsonPath("$.requiredPermissions[0]",
                                    equalTo(WorkspaceUserPermission.DATASET_DELETE.getValue()))));
        }

        @Test
        @DisplayName("Delete dataset by name passes required permissions to auth endpoint")
        void deleteDatasetByNamePassesRequiredPermissionsToAuthEndpoint() {
            String apiKey = UUID.randomUUID().toString();
            String workspaceName = "test-workspace-" + UUID.randomUUID();
            String workspaceId = UUID.randomUUID().toString();
            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            var dataset = buildDataset();
            datasetResourceClient.createDataset(dataset, apiKey, workspaceName);

            wireMock.server().resetRequests();
            datasetResourceClient.deleteDatasetByName(dataset.name(), apiKey, workspaceName);

            wireMock.server().verify(
                    postRequestedFor(urlPathEqualTo("/opik/auth"))
                            .withRequestBody(matchingJsonPath("$.requiredPermissions[0]",
                                    equalTo(WorkspaceUserPermission.DATASET_DELETE.getValue()))));
        }

        @Test
        @DisplayName("Delete datasets batch passes required permissions to auth endpoint")
        void deleteDatasetsBatchPassesRequiredPermissionsToAuthEndpoint() {
            String apiKey = UUID.randomUUID().toString();
            String workspaceName = "test-workspace-" + UUID.randomUUID();
            String workspaceId = UUID.randomUUID().toString();
            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            var dataset = buildDataset();
            var id = datasetResourceClient.createDataset(dataset, apiKey, workspaceName);

            wireMock.server().resetRequests();
            datasetResourceClient.deleteDatasetsBatch(Set.of(id), apiKey, workspaceName);

            wireMock.server().verify(
                    postRequestedFor(urlPathEqualTo("/opik/auth"))
                            .withRequestBody(matchingJsonPath("$.requiredPermissions[0]",
                                    equalTo(WorkspaceUserPermission.DATASET_DELETE.getValue()))));
        }

        @Test
        @DisplayName("Delete dataset items passes required permissions to auth endpoint")
        void deleteDatasetItemsPassesRequiredPermissionsToAuthEndpoint() {
            String apiKey = UUID.randomUUID().toString();
            String workspaceName = "test-workspace-" + UUID.randomUUID();
            String workspaceId = UUID.randomUUID().toString();
            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            wireMock.server().resetRequests();
            datasetResourceClient.callDeleteDatasetItems(List.of(), apiKey, workspaceName).close();

            wireMock.server().verify(
                    postRequestedFor(urlPathEqualTo("/opik/auth"))
                            .withRequestBody(matchingJsonPath("$.requiredPermissions[0]",
                                    equalTo(WorkspaceUserPermission.DATASET_DELETE.getValue()))));
        }

        @Test
        @DisplayName("Create dataset passes required permissions to auth endpoint")
        void createDatasetPassesRequiredPermissionsToAuthEndpoint() {
            String apiKey = UUID.randomUUID().toString();
            String workspaceName = "test-workspace-" + UUID.randomUUID();
            String workspaceId = UUID.randomUUID().toString();
            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            wireMock.server().resetRequests();
            datasetResourceClient.callCreateDataset(buildDataset(), apiKey, workspaceName).close();

            wireMock.server().verify(
                    postRequestedFor(urlPathEqualTo("/opik/auth"))
                            .withRequestBody(matchingJsonPath("$.requiredPermissions[0]",
                                    equalTo(WorkspaceUserPermission.DATASET_CREATE.getValue()))));
        }

        @Test
        @DisplayName("Create dataset returns 403 when permission is denied")
        void createDatasetReturnsForbiddenWhenPermissionDenied() {
            String apiKey = UUID.randomUUID().toString();
            String workspaceName = "test-workspace-" + UUID.randomUUID();

            AuthTestUtils.mockTargetWorkspaceDenyPermission(wireMock.server(), apiKey, workspaceName,
                    WorkspaceUserPermission.DATASET_CREATE.getValue());

            try (var response = datasetResourceClient.callCreateDataset(buildDataset(), apiKey, workspaceName)) {
                assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_FORBIDDEN);
            }
        }

        @Test
        @DisplayName("Update dataset passes required permissions to auth endpoint")
        void updateDatasetPassesRequiredPermissionsToAuthEndpoint() {
            String apiKey = UUID.randomUUID().toString();
            String workspaceName = "test-workspace-" + UUID.randomUUID();
            String workspaceId = UUID.randomUUID().toString();
            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            var id = datasetResourceClient.createDataset(buildDataset(), apiKey, workspaceName);

            wireMock.server().resetRequests();
            datasetResourceClient.callUpdateDataset(id, factory.manufacturePojo(DatasetUpdate.class), apiKey,
                    workspaceName).close();

            wireMock.server().verify(
                    postRequestedFor(urlPathEqualTo("/opik/auth"))
                            .withRequestBody(matchingJsonPath("$.requiredPermissions[0]",
                                    equalTo(WorkspaceUserPermission.DATASET_EDIT.getValue()))));
        }

        @Test
        @DisplayName("Update dataset returns 403 when permission is denied")
        void updateDatasetReturnsForbiddenWhenPermissionDenied() {
            String apiKey = UUID.randomUUID().toString();
            String workspaceName = "test-workspace-" + UUID.randomUUID();

            AuthTestUtils.mockTargetWorkspaceDenyPermission(wireMock.server(), apiKey, workspaceName,
                    WorkspaceUserPermission.DATASET_EDIT.getValue());

            try (var response = datasetResourceClient.callUpdateDataset(UUID.randomUUID(),
                    factory.manufacturePojo(DatasetUpdate.class), apiKey, workspaceName)) {
                assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_FORBIDDEN);
            }
        }

        static Stream<ProtectedEndpoint> protectedEndpoints() {
            var base = "/v1/private/datasets";
            var datasetId = UUID.randomUUID();
            var itemId = UUID.randomUUID();
            var jobId = UUID.randomUUID();
            return Stream.of(
                    ProtectedEndpoint.get(base, DATASET_VIEW).withPublicFallback(),
                    ProtectedEndpoint.get(base + "/" + datasetId, DATASET_VIEW).withPublicFallback(),
                    ProtectedEndpoint.post(base, DATASET_CREATE),
                    ProtectedEndpoint.put(base + "/" + datasetId, DATASET_EDIT),
                    ProtectedEndpoint.delete(base + "/" + datasetId, DATASET_DELETE),
                    ProtectedEndpoint.post(base + "/delete", DATASET_DELETE),
                    ProtectedEndpoint.post(base + "/delete-batch", DATASET_DELETE),
                    ProtectedEndpoint.post(base + "/items/delete", DATASET_DELETE),
                    ProtectedEndpoint.put(base + "/items", DATASET_EDIT),
                    ProtectedEndpoint.patch(base + "/items/" + itemId, DATASET_EDIT),
                    ProtectedEndpoint.patch(base + "/items/batch", DATASET_EDIT),
                    ProtectedEndpoint.post(base + "/" + datasetId + "/items/changes", DATASET_EDIT),
                    ProtectedEndpoint.postMultipart(base + "/items/from-csv", DATASET_EDIT),
                    ProtectedEndpoint.postMultipart(base + "/items/from-json", DATASET_EDIT),
                    ProtectedEndpoint.post(base + "/" + datasetId + "/expansions", DATASET_EDIT),
                    ProtectedEndpoint.post(base + "/" + datasetId + "/items/from-traces", DATASET_EDIT,
                            PROJECT_DATA_VIEW),
                    ProtectedEndpoint.post(base + "/" + datasetId + "/items/from-spans", DATASET_EDIT,
                            PROJECT_DATA_VIEW),
                    ProtectedEndpoint.post(base + "/retrieve", DATASET_VIEW).withPublicFallback(),
                    ProtectedEndpoint.post(base + "/items/stream", DATASET_VIEW).withPublicFallback(),
                    ProtectedEndpoint.get(base + "/items/" + itemId, DATASET_VIEW).withPublicFallback(),
                    ProtectedEndpoint.get(base + "/" + datasetId + "/items", DATASET_VIEW).withPublicFallback(),
                    ProtectedEndpoint.post(base + "/" + datasetId + "/export", DATASET_VIEW),
                    ProtectedEndpoint.put(base + "/export-jobs/" + jobId + "/mark-viewed", DATASET_VIEW),
                    ProtectedEndpoint.get(base + "/export-jobs/" + jobId, DATASET_VIEW),
                    ProtectedEndpoint.get(base + "/export-jobs", DATASET_VIEW),
                    ProtectedEndpoint.get(base + "/export-jobs/" + jobId + "/download", DATASET_VIEW),
                    ProtectedEndpoint.get(base + "/" + datasetId + "/items/experiments/items", DATASET_VIEW,
                            EXPERIMENT_VIEW),
                    ProtectedEndpoint.get(base + "/" + datasetId + "/items/experiments/items/stats",
                            DATASET_VIEW, EXPERIMENT_VIEW),
                    ProtectedEndpoint.get(base + "/" + datasetId + "/items/experiments/items/output/columns",
                            DATASET_VIEW, EXPERIMENT_VIEW),
                    ProtectedEndpoint.post(base + "/items/experiments/items/stream", DATASET_VIEW,
                            EXPERIMENT_VIEW));
        }

        @ParameterizedTest
        @MethodSource("protectedEndpoints")
        @DisplayName("Dataset item and export endpoints pass exactly their required permissions to auth endpoint")
        void annotatedEndpointPassesExactlyItsRequiredPermissionsToAuthEndpoint(ProtectedEndpoint endpoint) {
            endpoint.assertSendsRequiredPermissions(wireMock.server(), client, baseURI);
        }

        @ParameterizedTest
        @MethodSource("permissionDenials")
        @DisplayName("Dataset item and export endpoints return 403 when a required permission is denied")
        void annotatedEndpointReturnsForbiddenWhenRequiredPermissionDenied(ProtectedEndpoint endpoint,
                WorkspaceUserPermission deniedPermission) {
            endpoint.assertForbiddenWhenDenied(wireMock.server(), client, baseURI, deniedPermission);
        }

        static Stream<Arguments> permissionDenials() {
            return ProtectedEndpoint.permissionDenials(protectedEndpoints());
        }

        @ParameterizedTest
        @MethodSource("publicFallbackDenials")
        @DisplayName("Public dataset reads fall back to the public-visitor lookup when a required permission is denied")
        void publicFallbackEndpointRetriesAsPublicVisitorWhenRequiredPermissionDenied(ProtectedEndpoint endpoint,
                WorkspaceUserPermission deniedPermission) {
            endpoint.assertPublicFallbackRejectedWhenDenied(wireMock.server(), client, baseURI, deniedPermission);
        }

        static Stream<Arguments> publicFallbackDenials() {
            return ProtectedEndpoint.publicFallbackDenials(protectedEndpoints());
        }
    }

    @Nested
    @DisplayName("Api Key Authentication:")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class ApiKey {

        private final String fakeApikey = UUID.randomUUID().toString();
        private final String okApikey = UUID.randomUUID().toString();
        // A workspace member whose role lacks dataset view; the auth service answers it with 401, as in production.
        private final String datasetViewDeniedApikey = UUID.randomUUID().toString();

        Stream<Arguments> credentials() {
            return Stream.of(
                    arguments(okApikey, true, null),
                    arguments(fakeApikey, false, UNAUTHORIZED_RESPONSE),
                    arguments("", false, NO_API_KEY_RESPONSE));
        }

        Stream<Arguments> publicCredentials() {
            return Stream.of(
                    arguments(okApikey, PRIVATE),
                    arguments(fakeApikey, PUBLIC),
                    arguments("", PUBLIC));
        }

        Stream<Arguments> getDatasetPublicCredentials() {
            return Stream.of(
                    arguments(okApikey, PRIVATE, 200),
                    arguments(okApikey, PUBLIC, 200),
                    arguments("", PRIVATE, 404),
                    arguments("", PUBLIC, 200),
                    arguments(fakeApikey, PRIVATE, 404),
                    arguments(fakeApikey, PUBLIC, 200),
                    arguments(datasetViewDeniedApikey, PRIVATE, 404),
                    arguments(datasetViewDeniedApikey, PUBLIC, 200));
        }

        @BeforeEach
        void setUp() {

            wireMock.server().stubFor(
                    post(urlPathEqualTo("/opik/auth"))
                            .withHeader(HttpHeaders.AUTHORIZATION, equalTo(fakeApikey))
                            .withRequestBody(matchingJsonPath("$.workspaceName", matching(".+")))
                            .willReturn(WireMock.unauthorized().withHeader("Content-Type", "application/json")
                                    .withJsonBody(JsonUtils.readTree(
                                            new ReactServiceErrorResponse(FAKE_API_KEY_MESSAGE,
                                                    401)))));

            wireMock.server().stubFor(
                    post(urlPathEqualTo("/opik/auth"))
                            .withHeader(HttpHeaders.AUTHORIZATION, equalTo(datasetViewDeniedApikey))
                            .withRequestBody(matchingJsonPath("$.workspaceName", equalTo(TEST_WORKSPACE)))
                            .withRequestBody(matchingJsonPath("$.requiredPermissions",
                                    equalToJson(JsonUtils.valueToTree(List.of(DATASET_VIEW.getValue())).toString())))
                            .willReturn(WireMock.unauthorized().withHeader("Content-Type", "application/json")
                                    .withJsonBody(JsonUtils.readTree(
                                            new ReactServiceErrorResponse(
                                                    RandomStringUtils.secure().nextAlphanumeric(32), 401)))));
        }

        @ParameterizedTest
        @MethodSource("credentials")
        @DisplayName("create dataset: when api key is present, then return proper response")
        void createDataset__whenApiKeyIsPresent__thenReturnProperResponse(String apiKey, boolean shouldSucceed,
                io.dropwizard.jersey.errors.ErrorMessage errorMessage) {
            var project = factory.manufacturePojo(Project.class).toBuilder()
                    .id(null)
                    .build();

            mockTargetWorkspace(okApikey, TEST_WORKSPACE, WORKSPACE_ID);

            try (var actualResponse = client.target(BASE_RESOURCE_URI.formatted(baseURI))
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, apiKey)
                    .header(WORKSPACE_HEADER, TEST_WORKSPACE)
                    .accept(MediaType.APPLICATION_JSON_TYPE)
                    .post(Entity.json(project))) {

                if (shouldSucceed) {
                    assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(201);
                    assertThat(actualResponse.hasEntity()).isFalse();
                } else {
                    assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(401);
                    assertThat(actualResponse.hasEntity()).isTrue();
                    assertThat(actualResponse.readEntity(io.dropwizard.jersey.errors.ErrorMessage.class))
                            .isEqualTo(errorMessage);
                }
            }
        }

        @ParameterizedTest
        @MethodSource("getDatasetPublicCredentials")
        @DisplayName("Get dataset by id: when api key is present, then return proper response")
        void getDatasetById__whenApiKeyIsPresent__thenReturnProperResponse(String apiKey, Visibility visibility,
                int expectedCode) {

            Dataset dataset = buildDataset().toBuilder()
                    .id(null)
                    .visibility(visibility)
                    .build();

            var id = createAndAssert(dataset);

            mockTargetWorkspace(okApikey, TEST_WORKSPACE, WORKSPACE_ID);
            mockGetWorkspaceIdByName(TEST_WORKSPACE, WORKSPACE_ID);

            try (var actualResponse = client.target(BASE_RESOURCE_URI.formatted(baseURI))
                    .path(id.toString())
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, apiKey)
                    .accept(MediaType.APPLICATION_JSON_TYPE)
                    .header(WORKSPACE_HEADER, TEST_WORKSPACE)
                    .get()) {

                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(expectedCode);
                assertThat(actualResponse.hasEntity()).isTrue();
                if (expectedCode == 200) {
                    var actualEntity = actualResponse.readEntity(Dataset.class);
                    assertThat(actualEntity.id()).isEqualTo(id);
                } else {
                    assertThat(actualResponse.readEntity(ErrorMessage.class).errors()).contains("Dataset not found");
                }
            }
        }

        @Test
        @DisplayName("Get dataset by name: when public access and a private dataset shares the name, then return the public one")
        void getDatasetByName__whenPublicAccessAndPrivateDatasetSharesName__thenReturnPublicDataset() {
            String name = "dataset-" + UUID.randomUUID();
            var privateProjectId = projectResourceClient.createProject("project-" + UUID.randomUUID(), okApikey,
                    TEST_WORKSPACE);
            var publicProjectId = projectResourceClient.createProject("project-" + UUID.randomUUID(), okApikey,
                    TEST_WORKSPACE);
            createAndAssert(buildDataset().toBuilder().id(null).name(name).projectId(privateProjectId)
                    .visibility(PRIVATE).build());
            var publicDataset = buildDataset().toBuilder().id(null).name(name).projectId(publicProjectId)
                    .visibility(PUBLIC).build();
            createAndAssert(publicDataset);

            mockTargetWorkspace(okApikey, TEST_WORKSPACE, WORKSPACE_ID);
            mockGetWorkspaceIdByName(TEST_WORKSPACE, WORKSPACE_ID);

            try (var actualResponse = client.target(BASE_RESOURCE_URI.formatted(baseURI))
                    .path("retrieve")
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, "")
                    .header(WORKSPACE_HEADER, TEST_WORKSPACE)
                    .accept(MediaType.APPLICATION_JSON_TYPE)
                    .post(Entity.json(DatasetIdentifier.builder().datasetName(name).build()))) {

                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(200);
                assertThat(actualResponse.readEntity(Dataset.class))
                        .usingRecursiveComparison()
                        .ignoringFields(DATASET_IGNORED_FIELDS)
                        .isEqualTo(publicDataset);
            }
        }

        @Test
        @DisplayName("Get dataset by name: when public access names a project whose dataset is private, then return not found")
        void getDatasetByName__whenPublicAccessAndNamedProjectDatasetIsPrivate__thenReturnNotFound() {
            String name = "dataset-" + UUID.randomUUID();
            String privateProjectName = "project-" + UUID.randomUUID();
            var privateProjectId = projectResourceClient.createProject(privateProjectName, okApikey, TEST_WORKSPACE);
            var publicProjectId = projectResourceClient.createProject("project-" + UUID.randomUUID(), okApikey,
                    TEST_WORKSPACE);
            createAndAssert(buildDataset().toBuilder().id(null).name(name).projectId(privateProjectId)
                    .visibility(PRIVATE).build());
            createAndAssert(buildDataset().toBuilder().id(null).name(name).projectId(publicProjectId)
                    .visibility(PUBLIC).build());

            mockTargetWorkspace(okApikey, TEST_WORKSPACE, WORKSPACE_ID);
            mockGetWorkspaceIdByName(TEST_WORKSPACE, WORKSPACE_ID);

            try (var actualResponse = client.target(BASE_RESOURCE_URI.formatted(baseURI))
                    .path("retrieve")
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, "")
                    .header(WORKSPACE_HEADER, TEST_WORKSPACE)
                    .accept(MediaType.APPLICATION_JSON_TYPE)
                    .post(Entity.json(DatasetIdentifier.builder().datasetName(name).projectName(privateProjectName)
                            .build()))) {

                DatasetResourceClient.assertErrorResponse(actualResponse, HttpStatus.SC_NOT_FOUND,
                        new ErrorMessage(List.of("Dataset not found")));
            }
        }

        @ParameterizedTest
        @MethodSource("getDatasetPublicCredentials")
        @DisplayName("Get dataset by name: when api key is present, then return proper response")
        void getDatasetByName__whenApiKeyIsPresent__thenReturnProperResponse(String apiKey, Visibility visibility,
                int expectedCode) {

            var dataset = buildDataset().toBuilder()
                    .id(null)
                    .visibility(visibility)
                    .build();

            var id = createAndAssert(dataset);

            mockTargetWorkspace(okApikey, TEST_WORKSPACE, WORKSPACE_ID);
            mockGetWorkspaceIdByName(TEST_WORKSPACE, WORKSPACE_ID);

            try (var actualResponse = client.target(BASE_RESOURCE_URI.formatted(baseURI))
                    .path("retrieve")
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, apiKey)
                    .header(WORKSPACE_HEADER, TEST_WORKSPACE)
                    .accept(MediaType.APPLICATION_JSON_TYPE)
                    .post(Entity.json(DatasetIdentifier.builder().datasetName(dataset.name()).build()))) {

                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(expectedCode);
                assertThat(actualResponse.hasEntity()).isTrue();
                if (expectedCode == 200) {
                    var actualEntity = actualResponse.readEntity(Dataset.class);
                    assertThat(actualEntity.id()).isEqualTo(id);
                } else {
                    assertThat(actualResponse.readEntity(ErrorMessage.class).errors()).contains("Dataset not found");
                }
            }
        }

        @ParameterizedTest
        @MethodSource("publicCredentials")
        @DisplayName("Get datasets: when api key is present, then return proper response")
        void getDatasets__whenApiKeyIsPresent__thenReturnProperResponse(String apiKey, Visibility visibility) {

            String workspaceName = UUID.randomUUID().toString();
            String workspaceId = UUID.randomUUID().toString();

            mockTargetWorkspace(okApikey, workspaceName, workspaceId);
            mockGetWorkspaceIdByName(workspaceName, workspaceId);

            List<Dataset> expected = prepareDatasetsListWithOnePublic();

            expected.forEach(dataset -> createAndAssert(dataset, okApikey, workspaceName));

            try (var actualResponse = client.target(BASE_RESOURCE_URI.formatted(baseURI))
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, apiKey)
                    .header(WORKSPACE_HEADER, workspaceName)
                    .get()) {

                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(200);
                assertThat(actualResponse.hasEntity()).isTrue();
                var actualEntity = actualResponse.readEntity(Dataset.DatasetPage.class);
                if (visibility == PRIVATE) {
                    assertThat(actualEntity.content()).hasSize(expected.size());
                } else {
                    assertThat(actualEntity.content()).hasSize(1);
                }
            }
        }

        @ParameterizedTest
        @MethodSource("credentials")
        @DisplayName("Update dataset: when api key is present, then return proper response")
        void updateDataset__whenApiKeyIsPresent__thenReturnProperResponse(String apiKey, boolean shouldSucceed,
                io.dropwizard.jersey.errors.ErrorMessage errorMessage) {

            mockTargetWorkspace(okApikey, TEST_WORKSPACE, WORKSPACE_ID);

            var dataset = buildDataset().toBuilder()
                    .id(null)
                    .build();

            var id = createAndAssert(dataset);

            var update = factory.manufacturePojo(DatasetUpdate.class);

            try (var actualResponse = client.target(BASE_RESOURCE_URI.formatted(baseURI))
                    .path(id.toString())
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, apiKey)
                    .accept(MediaType.APPLICATION_JSON_TYPE)
                    .header(WORKSPACE_HEADER, TEST_WORKSPACE)
                    .put(Entity.json(update))) {

                if (shouldSucceed) {
                    assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(204);
                    assertThat(actualResponse.hasEntity()).isFalse();
                } else {
                    assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(401);
                    assertThat(actualResponse.hasEntity()).isTrue();
                    assertThat(actualResponse.readEntity(io.dropwizard.jersey.errors.ErrorMessage.class))
                            .isEqualTo(errorMessage);
                }
            }
        }

        @ParameterizedTest
        @MethodSource("credentials")
        @DisplayName("Delete dataset: when api key is present, then return proper response")
        void deleteDataset__whenApiKeyIsPresent__thenReturnProperResponse(String apiKey, boolean shouldSucceed,
                io.dropwizard.jersey.errors.ErrorMessage errorMessage) {

            var dataset = buildDataset().toBuilder()
                    .id(null)
                    .build();

            var id = createAndAssert(dataset);

            mockTargetWorkspace(okApikey, TEST_WORKSPACE, WORKSPACE_ID);

            try (var actualResponse = client.target(BASE_RESOURCE_URI.formatted(baseURI))
                    .path(id.toString())
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, apiKey)
                    .accept(MediaType.APPLICATION_JSON_TYPE)
                    .header(WORKSPACE_HEADER, TEST_WORKSPACE)
                    .delete()) {

                if (shouldSucceed) {
                    assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(204);
                    assertThat(actualResponse.hasEntity()).isFalse();
                } else {
                    assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(401);
                    assertThat(actualResponse.hasEntity()).isTrue();
                    assertThat(actualResponse.readEntity(io.dropwizard.jersey.errors.ErrorMessage.class))
                            .isEqualTo(errorMessage);
                }
            }
        }

        @ParameterizedTest
        @MethodSource("credentials")
        @DisplayName("Create dataset items: when api key is present, then return proper response")
        void createDatasetItems__whenApiKeyIsPresent__thenReturnProperResponse(String apiKey, boolean shouldSucceed,
                io.dropwizard.jersey.errors.ErrorMessage errorMessage) {

            var items = PodamFactoryUtils.manufacturePojoList(factory, DatasetItem.class).stream()
                    .map(item -> item.toBuilder()
                            .id(null)
                            .build())
                    .toList();

            var batch = DatasetResourceClient.buildDatasetItemBatch(factory).toBuilder()
                    .items(items)
                    .datasetId(null)
                    .build();

            putAndAssert(batch, TEST_WORKSPACE, API_KEY);

            mockTargetWorkspace(okApikey, TEST_WORKSPACE, WORKSPACE_ID);

            try (var actualResponse = client.target(BASE_RESOURCE_URI.formatted(baseURI))
                    .path("items")
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, apiKey)
                    .header(WORKSPACE_HEADER, TEST_WORKSPACE)
                    .accept(MediaType.APPLICATION_JSON_TYPE)
                    .put(Entity.json(batch))) {

                if (shouldSucceed) {
                    assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(204);
                    assertThat(actualResponse.hasEntity()).isFalse();
                } else {
                    assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(401);
                    assertThat(actualResponse.hasEntity()).isTrue();
                    assertThat(actualResponse.readEntity(io.dropwizard.jersey.errors.ErrorMessage.class))
                            .isEqualTo(errorMessage);
                }
            }

        }

        @ParameterizedTest
        @MethodSource("getDatasetPublicCredentials")
        @DisplayName("Get dataset items by dataset id: when api key is present, then return proper response")
        void getDatasetItemsByDatasetId__whenApiKeyIsPresent__thenReturnProperResponse(String apiKey,
                Visibility visibility,
                int expectedCode) {

            var datasetId = createAndAssert(buildDataset().toBuilder()
                    .id(null)
                    .visibility(visibility)
                    .build());

            var items = PodamFactoryUtils.manufacturePojoList(factory, DatasetItem.class).stream()
                    .map(item -> item.toBuilder()
                            .id(null)
                            .build())
                    .toList();

            var batch = DatasetResourceClient.buildDatasetItemBatch(factory).toBuilder()
                    .items(items)
                    .datasetId(datasetId)
                    .datasetName(null)
                    .build();

            putAndAssert(batch, TEST_WORKSPACE, API_KEY);

            mockTargetWorkspace(okApikey, TEST_WORKSPACE, WORKSPACE_ID);
            mockGetWorkspaceIdByName(TEST_WORKSPACE, WORKSPACE_ID);

            try (var actualResponse = client.target(BASE_RESOURCE_URI.formatted(baseURI))
                    .path(datasetId.toString())
                    .path("items")
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, apiKey)
                    .accept(MediaType.APPLICATION_JSON_TYPE)
                    .header(WORKSPACE_HEADER, TEST_WORKSPACE)
                    .get()) {

                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(expectedCode);
                assertThat(actualResponse.hasEntity()).isTrue();
                if (expectedCode == 200) {
                    var actualEntity = actualResponse.readEntity(DatasetItemPage.class);
                    assertThat(actualEntity.content().size()).isEqualTo(items.size());
                } else {
                    assertThat(actualResponse.readEntity(ErrorMessage.class).errors()).contains("Dataset not found");
                }
            }
        }

        @ParameterizedTest
        @MethodSource("getDatasetPublicCredentials")
        @DisplayName("Stream dataset items: when api key is present, then return proper response")
        void streamDatasetItems__whenApiKeyIsPresent__thenReturnProperResponse(String apiKey, Visibility visibility,
                int expectedCode) {
            String name = UUID.randomUUID().toString();

            var datasetId = createAndAssert(buildDataset().toBuilder()
                    .id(null)
                    .name(name)
                    .visibility(visibility)
                    .build());

            var items = PodamFactoryUtils.manufacturePojoList(factory, DatasetItem.class).stream()
                    .map(item -> item.toBuilder()
                            .id(null)
                            .build())
                    .toList();

            var batch = DatasetResourceClient.buildDatasetItemBatch(factory).toBuilder()
                    .items(items)
                    .datasetId(datasetId)
                    .datasetName(null)
                    .build();

            putAndAssert(batch, TEST_WORKSPACE, API_KEY);

            mockTargetWorkspace(okApikey, TEST_WORKSPACE, WORKSPACE_ID);
            mockGetWorkspaceIdByName(TEST_WORKSPACE, WORKSPACE_ID);

            var request = DatasetItemStreamRequest.builder().datasetName(name).build();

            try (var actualResponse = client.target(BASE_RESOURCE_URI.formatted(baseURI))
                    .path("items")
                    .path("stream")
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, apiKey)
                    .header(WORKSPACE_HEADER, TEST_WORKSPACE)
                    .accept(MediaType.APPLICATION_OCTET_STREAM)
                    .post(Entity.json(request))) {

                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(200);
                if (expectedCode == 200) {
                    assertThat(actualResponse.hasEntity()).isTrue();
                    List<DatasetItem> actualItems = getStreamedItems(actualResponse);
                    assertThat(actualItems.size()).isEqualTo(items.size());

                } else {
                    assertThat(actualResponse.hasEntity()).isFalse();
                }
            }
        }

        @ParameterizedTest
        @MethodSource("credentials")
        @DisplayName("Delete dataset items: when api key is present, then return proper response")
        void deleteDatasetItems__whenApiKeyIsPresent__thenReturnProperResponse(String apiKey, boolean shouldSucceed,
                io.dropwizard.jersey.errors.ErrorMessage errorMessage) {

            var datasetId = createAndAssert(buildDataset().toBuilder()
                    .id(null)
                    .build());

            var items = PodamFactoryUtils.manufacturePojoList(factory, DatasetItem.class).stream()
                    .toList();

            var batch = DatasetResourceClient.buildDatasetItemBatch(factory).toBuilder()
                    .items(items)
                    .datasetId(datasetId)
                    .datasetName(null)
                    .build();

            putAndAssert(batch, TEST_WORKSPACE, API_KEY);

            mockTargetWorkspace(okApikey, TEST_WORKSPACE, WORKSPACE_ID);

            var delete = DatasetItemsDelete.builder()
                    .itemIds(items.stream().map(DatasetItem::id).collect(Collectors.toSet()))
                    .build();

            try (var actualResponse = client.target(BASE_RESOURCE_URI.formatted(baseURI))
                    .path("items")
                    .path("delete")
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, apiKey)
                    .header(WORKSPACE_HEADER, TEST_WORKSPACE)
                    .accept(MediaType.APPLICATION_JSON_TYPE)
                    .post(Entity.json(delete))) {

                if (shouldSucceed) {
                    assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(204);
                    assertThat(actualResponse.hasEntity()).isFalse();
                } else {
                    assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(401);
                    assertThat(actualResponse.hasEntity()).isTrue();
                    assertThat(actualResponse.readEntity(io.dropwizard.jersey.errors.ErrorMessage.class))
                            .isEqualTo(errorMessage);
                }
            }
        }

        @ParameterizedTest
        @MethodSource("getDatasetPublicCredentials")
        @DisplayName("Get dataset item by id: when api key is present, then return proper response")
        void getDatasetItemById__whenApiKeyIsPresent__thenReturnProperResponse(String apiKey,
                Visibility visibility,
                int expectedCode) {
            String name = UUID.randomUUID().toString();

            var datasetId = createAndAssert(buildDataset().toBuilder()
                    .id(null)
                    .name(name)
                    .visibility(visibility)
                    .build());

            var item = DatasetResourceClient.buildDatasetItem(factory);

            var batch = DatasetResourceClient.buildDatasetItemBatch(factory).toBuilder()
                    .items(List.of(item))
                    .datasetId(datasetId)
                    .datasetName(null)
                    .build();

            putAndAssert(batch, TEST_WORKSPACE, API_KEY);

            mockTargetWorkspace(okApikey, TEST_WORKSPACE, WORKSPACE_ID);
            mockGetWorkspaceIdByName(TEST_WORKSPACE, WORKSPACE_ID);

            try (var actualResponse = client.target(BASE_RESOURCE_URI.formatted(baseURI))
                    .path("items")
                    .path(item.id().toString())
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, apiKey)
                    .accept(MediaType.APPLICATION_JSON_TYPE)
                    .header(WORKSPACE_HEADER, TEST_WORKSPACE)
                    .get()) {

                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(expectedCode);
                assertThat(actualResponse.hasEntity()).isTrue();
                if (expectedCode == 200) {
                    var actualEntity = actualResponse.readEntity(DatasetItem.class);
                    assertThat(actualEntity.id()).isEqualTo(item.id());
                } else {
                    assertThat(actualResponse.readEntity(ErrorMessage.class).errors()).contains("Dataset not found");
                }
            }

        }

    }

    @Nested
    @DisplayName("Session Token Cookie Authentication:")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class SessionTokenCookie {

        private final String sessionToken = UUID.randomUUID().toString();
        private final String fakeSessionToken = UUID.randomUUID().toString();

        @BeforeAll
        void setUp() {
            wireMock.server().stubFor(
                    post(urlPathEqualTo("/opik/auth-session"))
                            .withCookie(SESSION_COOKIE, equalTo(sessionToken))
                            .withRequestBody(matchingJsonPath("$.workspaceName", matching(".+")))
                            .willReturn(okJson(AuthTestUtils.newWorkspaceAuthResponse(USER, WORKSPACE_ID))));

            wireMock.server().stubFor(
                    post(urlPathEqualTo("/opik/auth-session"))
                            .withCookie(SESSION_COOKIE, equalTo(fakeSessionToken))
                            .withRequestBody(matchingJsonPath("$.workspaceName", matching(".+")))
                            .willReturn(WireMock.unauthorized().withHeader("Content-Type", "application/json")
                                    .withJsonBody(JsonUtils.readTree(
                                            new ReactServiceErrorResponse(FAKE_API_KEY_MESSAGE,
                                                    401)))));
        }

        Stream<Arguments> credentials() {
            return Stream.of(
                    arguments(sessionToken, true, "OK_" + UUID.randomUUID()),
                    arguments(fakeSessionToken, false, UUID.randomUUID().toString()));
        }

        Stream<Arguments> publicCredentials() {
            return Stream.of(
                    arguments(sessionToken, PRIVATE, "OK_" + UUID.randomUUID()),
                    arguments(fakeSessionToken, PUBLIC, UUID.randomUUID().toString()));
        }

        Stream<Arguments> getDatasetPublicCredentials() {
            return Stream.of(
                    arguments(sessionToken, PRIVATE, "OK_" + UUID.randomUUID(), 200),
                    arguments(sessionToken, PUBLIC, "OK_" + UUID.randomUUID(), 200),
                    arguments(fakeSessionToken, PRIVATE, UUID.randomUUID().toString(), 404),
                    arguments(fakeSessionToken, PUBLIC, UUID.randomUUID().toString(), 200));
        }

        @ParameterizedTest
        @MethodSource("credentials")
        @DisplayName("create dataset: when session token is present, then return proper response")
        void createDataset__whenSessionTokenIsPresent__thenReturnProperResponse(String sessionToken,
                boolean shouldSucceed, String workspaceName) {

            var dataset = buildDataset().toBuilder()
                    .id(null)
                    .build();

            mockSessionCookieTargetWorkspace(this.sessionToken, workspaceName, WORKSPACE_ID);

            try (var actualResponse = client.target(BASE_RESOURCE_URI.formatted(baseURI))
                    .request()
                    .cookie(SESSION_COOKIE, sessionToken)
                    .header(WORKSPACE_HEADER, workspaceName)
                    .accept(MediaType.APPLICATION_JSON_TYPE)
                    .post(Entity.json(dataset))) {

                if (shouldSucceed) {
                    assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(201);
                    assertThat(actualResponse.hasEntity()).isFalse();
                } else {
                    assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(401);
                    assertThat(actualResponse.hasEntity()).isTrue();
                    assertThat(actualResponse.readEntity(io.dropwizard.jersey.errors.ErrorMessage.class))
                            .isEqualTo(UNAUTHORIZED_RESPONSE);
                }
            }
        }

        @ParameterizedTest
        @MethodSource("getDatasetPublicCredentials")
        @DisplayName("Get dataset by id: when session token is present, then return proper response")
        void getDatasetById__whenSessionTokenIsPresent__thenReturnProperResponse(String sessionToken,
                Visibility visibility,
                String workspaceName, int expectedCode) {

            Dataset dataset = buildDataset().toBuilder()
                    .id(null)
                    .visibility(visibility)
                    .build();

            mockGetWorkspaceIdByName(workspaceName, WORKSPACE_ID);

            var id = createAndAssert(dataset);

            try (var actualResponse = client.target(BASE_RESOURCE_URI.formatted(baseURI))
                    .path(id.toString())
                    .request()
                    .cookie(SESSION_COOKIE, sessionToken)
                    .accept(MediaType.APPLICATION_JSON_TYPE)
                    .header(WORKSPACE_HEADER, workspaceName)
                    .get()) {

                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(expectedCode);
                assertThat(actualResponse.hasEntity()).isTrue();
                if (expectedCode == 200) {
                    var actualEntity = actualResponse.readEntity(Dataset.class);
                    assertThat(actualEntity.id()).isEqualTo(id);
                } else {
                    assertThat(actualResponse.readEntity(ErrorMessage.class).errors()).contains("Dataset not found");
                }
            }
        }

        @ParameterizedTest
        @MethodSource("getDatasetPublicCredentials")
        @DisplayName("Get dataset by name: when session token is present, then return proper response")
        void getDatasetByName__whenSessionTokenIsPresent__thenReturnProperResponse(String sessionToken,
                Visibility visibility,
                String workspaceName, int expectedCode) {

            var dataset = buildDataset().toBuilder()
                    .id(null)
                    .visibility(visibility)
                    .build();

            var id = createAndAssert(dataset);

            mockSessionCookieTargetWorkspace(this.sessionToken, workspaceName, WORKSPACE_ID);
            mockGetWorkspaceIdByName(workspaceName, WORKSPACE_ID);

            try (var actualResponse = client.target(BASE_RESOURCE_URI.formatted(baseURI))
                    .path("retrieve")
                    .request()
                    .cookie(SESSION_COOKIE, sessionToken)
                    .header(WORKSPACE_HEADER, workspaceName)
                    .accept(MediaType.APPLICATION_JSON_TYPE)
                    .post(Entity.json(DatasetIdentifier.builder().datasetName(dataset.name()).build()))) {

                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(expectedCode);
                assertThat(actualResponse.hasEntity()).isTrue();

                if (expectedCode == 200) {
                    var actualEntity = actualResponse.readEntity(Dataset.class);
                    assertThat(actualEntity.id()).isEqualTo(id);
                } else {
                    assertThat(actualResponse.readEntity(ErrorMessage.class).errors()).contains("Dataset not found");
                }
            }
        }

        @ParameterizedTest
        @MethodSource("publicCredentials")
        @DisplayName("Get datasets: when session token is present, then return proper response")
        void getDatasets__whenSessionTokenIsPresent__thenReturnProperResponse(String sessionToken,
                Visibility visibility, String workspaceName) {

            String workspaceId = UUID.randomUUID().toString();
            String apiKey = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);
            mockGetWorkspaceIdByName(workspaceName, workspaceId);
            mockSessionCookieTargetWorkspace(this.sessionToken, workspaceName, workspaceId);

            List<Dataset> expected = prepareDatasetsListWithOnePublic();

            expected.forEach(dataset -> createAndAssert(dataset, apiKey, workspaceName));

            try (var actualResponse = client.target(BASE_RESOURCE_URI.formatted(baseURI))
                    .request()
                    .cookie(SESSION_COOKIE, sessionToken)
                    .header(WORKSPACE_HEADER, workspaceName)
                    .get()) {

                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(200);
                assertThat(actualResponse.hasEntity()).isTrue();
                var actualEntity = actualResponse.readEntity(Dataset.DatasetPage.class);
                if (visibility == PRIVATE) {
                    assertThat(actualEntity.content()).hasSize(expected.size());
                } else {
                    assertThat(actualEntity.content()).hasSize(1);
                }
            }
        }

        @ParameterizedTest
        @MethodSource("credentials")
        @DisplayName("Update dataset: when session token is present, then return proper response")
        void updateDataset__whenSessionTokenIsPresent__thenReturnProperResponse(String sessionToken,
                boolean shouldSucceed, String workspaceName) {

            var dataset = buildDataset().toBuilder()
                    .id(null)
                    .build();

            var id = createAndAssert(dataset);

            var update = factory.manufacturePojo(DatasetUpdate.class);

            try (var actualResponse = client.target(BASE_RESOURCE_URI.formatted(baseURI))
                    .path(id.toString())
                    .request()
                    .cookie(SESSION_COOKIE, sessionToken)
                    .header(WORKSPACE_HEADER, workspaceName)
                    .accept(MediaType.APPLICATION_JSON_TYPE)
                    .put(Entity.json(update))) {

                if (shouldSucceed) {
                    assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(204);
                    assertThat(actualResponse.hasEntity()).isFalse();
                } else {
                    assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(401);
                    assertThat(actualResponse.hasEntity()).isTrue();
                    assertThat(actualResponse.readEntity(io.dropwizard.jersey.errors.ErrorMessage.class))
                            .isEqualTo(UNAUTHORIZED_RESPONSE);
                }
            }
        }

        @ParameterizedTest
        @MethodSource("credentials")
        @DisplayName("Delete dataset: when session token is present, then return proper response")
        void deleteDataset__whenSessionTokenIsPresent__thenReturnProperResponse(String sessionToken,
                boolean shouldSucceed, String workspaceName) {

            var dataset = buildDataset().toBuilder()
                    .id(null)
                    .build();

            var id = createAndAssert(dataset);

            try (var actualResponse = client.target(BASE_RESOURCE_URI.formatted(baseURI))
                    .path(id.toString())
                    .request()
                    .cookie(SESSION_COOKIE, sessionToken)
                    .header(WORKSPACE_HEADER, workspaceName)
                    .accept(MediaType.APPLICATION_JSON_TYPE)
                    .delete()) {

                if (shouldSucceed) {
                    assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(204);
                    assertThat(actualResponse.hasEntity()).isFalse();
                } else {
                    assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(401);
                    assertThat(actualResponse.hasEntity()).isTrue();
                    assertThat(actualResponse.readEntity(io.dropwizard.jersey.errors.ErrorMessage.class))
                            .isEqualTo(UNAUTHORIZED_RESPONSE);
                }
            }
        }

        @ParameterizedTest
        @MethodSource("credentials")
        @DisplayName("Create dataset items: when session token is present, then return proper response")
        void createDatasetItems__whenSessionTokenIsPresent__thenReturnProperResponse(String sessionToken,
                boolean shouldSucceed, String workspaceName) {

            var items = PodamFactoryUtils.manufacturePojoList(factory, DatasetItem.class).stream()
                    .map(item -> item.toBuilder()
                            .id(null)
                            .build())
                    .toList();

            var batch = DatasetResourceClient.buildDatasetItemBatch(factory).toBuilder()
                    .items(items)
                    .datasetId(null)
                    .build();

            putAndAssert(batch, TEST_WORKSPACE, API_KEY);

            mockSessionCookieTargetWorkspace(this.sessionToken, workspaceName, WORKSPACE_ID);

            try (var actualResponse = client.target(BASE_RESOURCE_URI.formatted(baseURI))
                    .path("items")
                    .request()
                    .cookie(SESSION_COOKIE, sessionToken)
                    .header(WORKSPACE_HEADER, workspaceName)
                    .accept(MediaType.APPLICATION_JSON_TYPE)
                    .put(Entity.json(batch))) {

                if (shouldSucceed) {
                    assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(204);
                    assertThat(actualResponse.hasEntity()).isFalse();
                } else {
                    assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(401);
                    assertThat(actualResponse.hasEntity()).isTrue();
                    assertThat(actualResponse.readEntity(io.dropwizard.jersey.errors.ErrorMessage.class))
                            .isEqualTo(UNAUTHORIZED_RESPONSE);
                }
            }
        }

        @ParameterizedTest
        @MethodSource("getDatasetPublicCredentials")
        @DisplayName("Get dataset items by dataset id: when session token is present, then return proper response")
        void getDatasetItemsByDatasetId__whenSessionTokenIsPresent__thenReturnProperResponse(String sessionToken,
                Visibility visibility,
                String workspaceName, int expectedCode) {
            mockGetWorkspaceIdByName(workspaceName, WORKSPACE_ID);

            var datasetId = createAndAssert(buildDataset().toBuilder()
                    .id(null)
                    .visibility(visibility)
                    .build());

            var items = PodamFactoryUtils.manufacturePojoList(factory, DatasetItem.class).stream()
                    .map(item -> item.toBuilder()
                            .id(null)
                            .build())
                    .toList();

            var batch = DatasetResourceClient.buildDatasetItemBatch(factory).toBuilder()
                    .items(items)
                    .datasetId(datasetId)
                    .datasetName(null)
                    .build();

            putAndAssert(batch, TEST_WORKSPACE, API_KEY);

            try (var actualResponse = client.target(BASE_RESOURCE_URI.formatted(baseURI))
                    .path(datasetId.toString())
                    .path("items")
                    .request()
                    .cookie(SESSION_COOKIE, sessionToken)
                    .header(WORKSPACE_HEADER, workspaceName)
                    .accept(MediaType.APPLICATION_JSON_TYPE)
                    .get()) {

                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(expectedCode);
                assertThat(actualResponse.hasEntity()).isTrue();

                if (expectedCode == 200) {
                    var actualEntity = actualResponse.readEntity(DatasetItemPage.class);
                    assertThat(actualEntity.content().size()).isEqualTo(items.size());
                } else {
                    assertThat(actualResponse.readEntity(ErrorMessage.class).errors()).contains("Dataset not found");
                }
            }
        }

        @ParameterizedTest
        @MethodSource("getDatasetPublicCredentials")
        @DisplayName("Stream dataset items: when session token is present, then return proper response")
        void getDatasetItemsStream__whenSessionTokenIsPresent__thenReturnProperResponse(String sessionToken,
                Visibility visibility,
                String workspaceName, int expectedCode) {
            String name = UUID.randomUUID().toString();

            var datasetId = createAndAssert(buildDataset().toBuilder()
                    .name(name)
                    .visibility(visibility)
                    .build());

            var items = PodamFactoryUtils.manufacturePojoList(factory, DatasetItem.class);

            var batch = DatasetResourceClient.buildDatasetItemBatch(factory).toBuilder()
                    .items(items)
                    .datasetId(datasetId)
                    .datasetName(null)
                    .build();

            putAndAssert(batch, TEST_WORKSPACE, API_KEY);

            mockSessionCookieTargetWorkspace(this.sessionToken, workspaceName, WORKSPACE_ID);
            mockGetWorkspaceIdByName(workspaceName, WORKSPACE_ID);

            var request = DatasetItemStreamRequest.builder().datasetName(name).build();

            try (var actualResponse = client.target(BASE_RESOURCE_URI.formatted(baseURI))
                    .path("items")
                    .path("stream")
                    .request()
                    .cookie(SESSION_COOKIE, sessionToken)
                    .header(WORKSPACE_HEADER, workspaceName)
                    .accept(MediaType.APPLICATION_OCTET_STREAM)
                    .post(Entity.json(request))) {

                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(200);

                if (expectedCode == 200) {
                    assertThat(actualResponse.hasEntity()).isTrue();
                    List<DatasetItem> actualItems = getStreamedItems(actualResponse);
                    assertThat(actualItems.size()).isEqualTo(items.size());

                } else {
                    assertThat(actualResponse.hasEntity()).isFalse();
                }
            }
        }

        @ParameterizedTest
        @MethodSource("credentials")
        @DisplayName("Delete dataset items: when session token is present, then return proper response")
        void deleteDatasetItems__whenSessionTokenIsPresent__thenReturnProperResponse(String sessionToken,
                boolean shouldSucceed, String workspaceName) {

            var datasetId = createAndAssert(buildDataset().toBuilder()
                    .id(null)
                    .build());

            var items = PodamFactoryUtils.manufacturePojoList(factory, DatasetItem.class).stream()
                    .toList();

            var batch = DatasetResourceClient.buildDatasetItemBatch(factory).toBuilder()
                    .items(items)
                    .datasetId(datasetId)
                    .datasetName(null)
                    .build();

            putAndAssert(batch, TEST_WORKSPACE, API_KEY);

            mockSessionCookieTargetWorkspace(this.sessionToken, workspaceName, WORKSPACE_ID);

            var delete = DatasetItemsDelete.builder()
                    .itemIds(items.stream().map(DatasetItem::id).collect(Collectors.toSet()))
                    .build();

            try (var actualResponse = client.target(BASE_RESOURCE_URI.formatted(baseURI))
                    .path("items")
                    .path("delete")
                    .request()
                    .cookie(SESSION_COOKIE, sessionToken)
                    .header(WORKSPACE_HEADER, workspaceName)
                    .accept(MediaType.APPLICATION_JSON_TYPE)
                    .post(Entity.json(delete))) {

                if (shouldSucceed) {
                    assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(204);
                    assertThat(actualResponse.hasEntity()).isFalse();
                } else {
                    assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(401);
                    assertThat(actualResponse.hasEntity()).isTrue();
                    assertThat(actualResponse.readEntity(io.dropwizard.jersey.errors.ErrorMessage.class))
                            .isEqualTo(UNAUTHORIZED_RESPONSE);
                }
            }
        }

        @ParameterizedTest
        @MethodSource("getDatasetPublicCredentials")
        @DisplayName("Get dataset item by id: when session token is present, then return proper response")
        void getDatasetItemById__whenSessionTokenIsPresent__thenReturnProperResponse(String sessionToken,
                Visibility visibility,
                String workspaceName, int expectedCode) {

            mockGetWorkspaceIdByName(workspaceName, WORKSPACE_ID);

            String name = UUID.randomUUID().toString();

            var datasetId = createAndAssert(buildDataset().toBuilder()
                    .id(null)
                    .name(name)
                    .visibility(visibility)
                    .build());

            var item = DatasetResourceClient.buildDatasetItem(factory);

            var batch = DatasetResourceClient.buildDatasetItemBatch(factory).toBuilder()
                    .items(List.of(item))
                    .datasetId(datasetId)
                    .datasetName(null)
                    .build();

            putAndAssert(batch, TEST_WORKSPACE, API_KEY);

            try (var actualResponse = client.target(BASE_RESOURCE_URI.formatted(baseURI))
                    .path("items")
                    .path(item.id().toString())
                    .request()
                    .cookie(SESSION_COOKIE, sessionToken)
                    .header(WORKSPACE_HEADER, workspaceName)
                    .accept(MediaType.APPLICATION_JSON_TYPE)
                    .get()) {

                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(expectedCode);
                assertThat(actualResponse.hasEntity()).isTrue();
                if (expectedCode == 200) {
                    var actualEntity = actualResponse.readEntity(DatasetItem.class);
                    assertThat(actualEntity.id()).isEqualTo(item.id());
                } else {
                    assertThat(actualResponse.readEntity(ErrorMessage.class).errors()).contains("Dataset not found");
                }
            }

        }

    }

    @Nested
    @DisplayName("Create:")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class CreateDataset {

        @Test
        @DisplayName("Success")
        void create__success() {

            var dataset = buildDataset().toBuilder()
                    .id(null)
                    .build();

            createAndAssert(dataset);
        }

        @Test
        @DisplayName("when project name has leading whitespace, then datasets reuse the same project")
        void create__whenProjectNameHasLeadingWhitespace__thenReuseTheProject() {
            var projectName = "  project-" + UUID.randomUUID();
            var dataset1 = buildDataset().toBuilder().id(null).projectId(null).projectName(projectName).build();
            var dataset2 = buildDataset().toBuilder().id(null).projectId(null).projectName(projectName).build();

            var datasetId1 = datasetResourceClient.createDataset(dataset1, API_KEY, TEST_WORKSPACE);
            var datasetId2 = datasetResourceClient.createDataset(dataset2, API_KEY, TEST_WORKSPACE);

            var projectId = datasetResourceClient.getDatasetById(datasetId1, API_KEY, TEST_WORKSPACE).projectId();
            var expectedDataset = dataset2.toBuilder().id(datasetId2).projectId(projectId).build();
            var actualDataset = datasetResourceClient.getDatasetById(datasetId2, API_KEY, TEST_WORKSPACE);
            assertThat(projectId).isNotNull();
            assertThat(actualDataset).usingRecursiveComparison()
                    .ignoringFields(DATASET_IGNORED_FIELDS)
                    .isEqualTo(expectedDataset);
        }

        @Test
        @DisplayName("when description is multiline, then accept the request")
        void create__whenDescriptionIsMultiline__thenAcceptTheRequest() {

            var dataset = buildDataset().toBuilder()
                    .id(null)
                    .description("""
                            Test
                            Description
                            """)
                    .build();

            createAndAssert(dataset);
        }

        @Test
        @DisplayName("when creating datasets with same name in different workspaces, then accept the request")
        void create__whenCreatingDatasetsWithSameNameInDifferentWorkspaces__thenAcceptTheRequest() {

            var name = UUID.randomUUID().toString();
            String workspaceName = UUID.randomUUID().toString();
            String apiKey = UUID.randomUUID().toString();
            String workspaceId = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            var dataset1 = buildDataset().toBuilder()
                    .id(null)
                    .name(name)
                    .build();

            var dataset2 = buildDataset().toBuilder()
                    .id(null)
                    .name(name)
                    .build();

            createAndAssert(dataset1, apiKey, workspaceName);
            createAndAssert(dataset2);
        }

        @Test
        @DisplayName("when description is null, then accept the request")
        void create__whenDescriptionIsNull__thenAcceptNameCreate() {

            var dataset = buildDataset().toBuilder()
                    .description(null)
                    .build();

            createAndAssert(dataset);
        }

        @Test
        @DisplayName("when type is test_suite, then create and return type in response")
        void create__whenTypeIsTestSuite__thenReturnTypeInResponse() {
            var dataset = buildDataset().toBuilder()
                    .id(null)
                    .type(DatasetType.TEST_SUITE)
                    .build();

            var id = createAndAssert(dataset);
            getAndAssertEquals(id, dataset, TEST_WORKSPACE, API_KEY);
        }

        @Test
        @DisplayName("when type is null, then default to dataset")
        void create__whenTypeIsNull__thenDefaultToDataset() {
            var dataset = buildDataset().toBuilder()
                    .id(null)
                    .type(null)
                    .build();

            var id = createAndAssert(dataset);
            var expectedDataset = dataset.toBuilder().type(DatasetType.DATASET).build();
            getAndAssertEquals(id, expectedDataset, TEST_WORKSPACE, API_KEY);
        }

        private Stream<Arguments> invalidDataset() {
            return Stream.of(
                    arguments(buildDataset().toBuilder().name(null).build(),
                            "name must not be blank"),
                    arguments(buildDataset().toBuilder().name("").build(),
                            "name must not be blank"),
                    arguments(buildDataset().toBuilder().description("a".repeat(256)).build(),
                            "description cannot exceed 255 characters"));
        }

        @ParameterizedTest
        @MethodSource("invalidDataset")
        @DisplayName("when request is not valid, then return 422")
        void create__whenRequestIsNotValid__thenReturn422(Dataset dataset, String errorMessage) {

            try (var actualResponse = client.target(BASE_RESOURCE_URI.formatted(baseURI)).request()
                    .accept(MediaType.APPLICATION_JSON_TYPE)
                    .header(HttpHeaders.AUTHORIZATION, API_KEY)
                    .header(WORKSPACE_HEADER, TEST_WORKSPACE)
                    .post(Entity.json(dataset))) {

                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(422);
                assertThat(actualResponse.hasEntity()).isTrue();
                assertThat(actualResponse.readEntity(ErrorMessage.class).errors()).contains(errorMessage);
            }

        }

        @Test
        @DisplayName("when dataset name already exists, then reject the request")
        void create__whenDatasetNameAlreadyExists__thenRejectNameCreate() {

            var dataset = buildDataset().toBuilder()
                    .id(null)
                    .build();

            createAndAssert(dataset);

            createAndAssertConflict(dataset, "Dataset already exists with name '%s'".formatted(dataset.name()));
        }

        @Test
        @DisplayName("when dataset id already exists, then reject the request")
        void create__whenDatasetIdAlreadyExists__thenRejectNameCreate() {

            var dataset = buildDataset();
            var dataset2 = buildDataset().toBuilder()
                    .id(dataset.id())
                    .build();

            createAndAssert(dataset);

            createAndAssertConflict(dataset2, "Dataset already exists with name '%s'".formatted(dataset2.name()));
        }

        private void createAndAssertConflict(Dataset dataset, String conflictMessage) {
            try (var actualResponse = client.target(BASE_RESOURCE_URI.formatted(baseURI)).request()
                    .accept(MediaType.APPLICATION_JSON_TYPE)
                    .header(HttpHeaders.AUTHORIZATION, API_KEY)
                    .header(WORKSPACE_HEADER, TEST_WORKSPACE)
                    .post(Entity.entity(dataset, MediaType.APPLICATION_JSON_TYPE))) {

                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(409);
                assertThat(actualResponse.hasEntity()).isTrue();
                assertThat(actualResponse.readEntity(ErrorMessage.class).errors()).contains(conflictMessage);
            }
        }
    }

    @Nested
    @DisplayName("Get: {id, name}")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class GetDataset {

        @Test
        @DisplayName("Success")
        void getDatasetById() {
            var dataset = buildDataset().toBuilder()
                    .id(null)
                    .build();

            var id = createAndAssert(dataset);

            getAndAssertEquals(id, dataset, TEST_WORKSPACE, API_KEY);
        }

        @Test
        @DisplayName("when dataset not found, then return 404")
        void getDatasetById__whenDatasetNotFound__whenReturn404() {

            var id = UUID.randomUUID().toString();

            var actualResponse = client.target(BASE_RESOURCE_URI.formatted(baseURI))
                    .path(id)
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, API_KEY)
                    .header(WORKSPACE_HEADER, TEST_WORKSPACE)
                    .get();

            assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(404);
            assertThat(actualResponse.hasEntity()).isTrue();
            assertThat(actualResponse.readEntity(ErrorMessage.class).errors()).contains("Dataset not found");
        }

        @Test
        @DisplayName("when retrieving dataset by name, then return dataset")
        void getDatasetByIdentifier() {
            var dataset = buildDataset().toBuilder()
                    .id(null)
                    .build();

            createAndAssert(dataset);

            try (var actualResponse = client.target(BASE_RESOURCE_URI.formatted(baseURI))
                    .path("retrieve")
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, API_KEY)
                    .header(WORKSPACE_HEADER, TEST_WORKSPACE)
                    .post(Entity.json(DatasetIdentifier.builder().datasetName(dataset.name()).build()))) {

                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(200);
                assertThat(actualResponse.hasEntity()).isTrue();

                var actualEntity = actualResponse.readEntity(Dataset.class);
                assertThat(actualEntity).usingRecursiveComparison()
                        .ignoringFields(DATASET_IGNORED_FIELDS)
                        .isEqualTo(withDefaultProject(List.of(dataset), TEST_WORKSPACE, API_KEY).getFirst());
            }
        }

        @Test
        @DisplayName("when retrieving dataset by name with items, experiments and optimizations, then return enriched dataset")
        void getDatasetByIdentifier__whenDatasetHasItemsExperimentsAndOptimizations__thenReturnEnrichedDataset() {
            var dataset = buildDataset();
            createAndAssert(dataset);

            // Create dataset items
            var datasetItems = PodamFactoryUtils.manufacturePojoList(factory, DatasetItem.class);
            var batch = DatasetItemBatch.builder().datasetName(dataset.name()).items(datasetItems).build();
            putAndAssert(batch, TEST_WORKSPACE, API_KEY);

            // Create experiment and its items
            var experiment = experimentResourceClient.createPartialExperiment()
                    .datasetName(dataset.name())
                    .build();
            createAndAssert(experiment, API_KEY, TEST_WORKSPACE);

            var trace = factory.manufacturePojo(Trace.class);
            createTrace(trace, API_KEY, TEST_WORKSPACE);

            var experimentItem = factory.manufacturePojo(ExperimentItem.class).toBuilder()
                    .experimentId(experiment.id())
                    .traceId(trace.id())
                    .build();

            Instant beforeCreateExperimentItems = Instant.now();
            createAndAssert(ExperimentItemsBatch.builder()
                    .experimentItems(Set.of(experimentItem))
                    .build(), API_KEY, TEST_WORKSPACE);

            // Create optimizations
            Instant beforeCreateOptimizations = Instant.now();
            int optimizationCount = 3;
            for (int i = 0; i < optimizationCount; i++) {
                var optimization = optimizationResourceClient.createPartialOptimization()
                        .datasetName(dataset.name())
                        .build();
                optimizationResourceClient.create(optimization, API_KEY, TEST_WORKSPACE);
            }

            var identifier = DatasetIdentifier.builder().datasetName(dataset.name()).build();
            var actualEntity = datasetResourceClient.getDatasetByIdentifier(identifier, API_KEY, TEST_WORKSPACE);

            assertThat(actualEntity.datasetItemsCount()).isEqualTo(datasetItems.size());
            assertThat(actualEntity.experimentCount()).isEqualTo(1);
            assertThat(actualEntity.mostRecentExperimentAt()).isAfter(beforeCreateExperimentItems);
            assertThat(actualEntity.optimizationCount()).isEqualTo(optimizationCount);
            assertThat(actualEntity.mostRecentOptimizationAt()).isAfter(beforeCreateOptimizations);
        }

        @Test
        @DisplayName("when dataset not found by dataset name, then return 404")
        void getDatasetByIdentifier__whenDatasetItemNotFound__thenReturn404() {
            var name = UUID.randomUUID().toString();

            try (var actualResponse = client.target(BASE_RESOURCE_URI.formatted(baseURI))
                    .path("retrieve")
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, API_KEY)
                    .header(WORKSPACE_HEADER, TEST_WORKSPACE)
                    .post(Entity.json(DatasetIdentifier.builder().datasetName(name).build()))) {

                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(404);
                assertThat(actualResponse.hasEntity()).isTrue();
                assertThat(actualResponse.readEntity(ErrorMessage.class).errors()).contains("Dataset not found");
            }
        }

        @Test
        @DisplayName("when retrieving dataset by name with project_name filter, then return dataset")
        void getDatasetByIdentifier__whenProjectNameFilter__thenReturnDataset() {
            String apiKey = UUID.randomUUID().toString();
            String workspaceName = UUID.randomUUID().toString();
            String workspaceId = UUID.randomUUID().toString();
            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            String projectName = "project-" + UUID.randomUUID();
            var projectId = projectResourceClient.createProject(projectName, apiKey, workspaceName);

            var dataset = buildDataset().toBuilder()
                    .id(null)
                    .projectId(projectId)
                    .build();

            datasetResourceClient.createDataset(dataset, apiKey, workspaceName);

            var identifier = DatasetIdentifier.builder()
                    .datasetName(dataset.name())
                    .projectName(projectName)
                    .build();

            var actualEntity = datasetResourceClient.getDatasetByIdentifier(identifier, apiKey, workspaceName);
            assertThat(actualEntity).usingRecursiveComparison()
                    .ignoringFields(DATASET_IGNORED_FIELDS)
                    .isEqualTo(dataset.toBuilder().projectId(projectId).build());
        }

        @Test
        @DisplayName("when retrieving dataset by name with non-existing project_name, then return dataset without project scope")
        void getDatasetByIdentifier__whenNonExistingProjectName__thenReturnDatasetWithoutProjectScope() {
            var dataset = buildDataset().toBuilder()
                    .id(null)
                    .build();

            createAndAssert(dataset);

            var identifier = DatasetIdentifier.builder()
                    .datasetName(dataset.name())
                    .projectName("nonexistent-project-" + UUID.randomUUID())
                    .build();

            var actualEntity = datasetResourceClient.getDatasetByIdentifier(identifier, API_KEY, TEST_WORKSPACE);
            assertThat(actualEntity).usingRecursiveComparison()
                    .ignoringFields(DATASET_IGNORED_FIELDS)
                    .isEqualTo(withDefaultProject(List.of(dataset), TEST_WORKSPACE, API_KEY).getFirst());
        }

        @Test
        @DisplayName("when retrieving dataset by name with non-existing project_name, then return X-Opik-Deprecation header")
        void getDatasetByIdentifier__whenNonExistingProjectName__thenReturnDeprecationHeader() {
            var dataset = buildDataset().toBuilder()
                    .id(null)
                    .build();

            createAndAssert(dataset);

            var identifier = DatasetIdentifier.builder()
                    .datasetName(dataset.name())
                    .projectName("nonexistent-project-" + UUID.randomUUID())
                    .build();

            try (var actualResponse = datasetResourceClient.callGetDatasetByIdentifier(identifier, API_KEY,
                    TEST_WORKSPACE)) {
                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(200);
                assertThat(actualResponse.getHeaderString(RequestContext.WORKSPACE_FALLBACK_HEADER))
                        .isEqualTo(RequestContext.WORKSPACE_FALLBACK_MESSAGE_TEMPLATE.formatted("Dataset",
                                dataset.name()));
            }
        }

        @Test
        @DisplayName("when retrieving dataset by name with matching project_name, then no X-Opik-Deprecation header")
        void getDatasetByIdentifier__whenMatchingProjectName__thenNoDeprecationHeader() {
            String apiKey = UUID.randomUUID().toString();
            String workspaceName = UUID.randomUUID().toString();
            String workspaceId = UUID.randomUUID().toString();
            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            String projectName = "project-" + UUID.randomUUID();
            var projectId = projectResourceClient.createProject(projectName, apiKey, workspaceName);

            var dataset = buildDataset().toBuilder()
                    .id(null)
                    .projectId(projectId)
                    .build();

            datasetResourceClient.createDataset(dataset, apiKey, workspaceName);

            var identifier = DatasetIdentifier.builder()
                    .datasetName(dataset.name())
                    .projectName(projectName)
                    .build();

            try (var actualResponse = datasetResourceClient.callGetDatasetByIdentifier(identifier, apiKey,
                    workspaceName)) {
                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(200);
                assertThat(actualResponse.getHeaderString(RequestContext.WORKSPACE_FALLBACK_HEADER)).isNull();
            }
        }

        @Test
        @DisplayName("when dataset has optimizations linked to it, then return dataset with optimizations summary")
        void getDatasetById__whenDatasetHasOptimizationsLinkedToIt__thenReturnDatasetWithOptimizationSummary() {
            var dataset = buildDataset();
            createAndAssert(dataset);

            Instant beforeCreateOptimizations = Instant.now();
            int optimizationsCnt = 5;
            for (int i = 0; i < optimizationsCnt; i++) {
                var optimization = optimizationResourceClient.createPartialOptimization().datasetName(dataset.name())
                        .build();
                optimizationResourceClient.create(optimization, API_KEY, TEST_WORKSPACE);
            }

            var actualDataset = getAndAssertEquals(dataset.id(), dataset, TEST_WORKSPACE, API_KEY);

            assertThat(actualDataset.optimizationCount()).isEqualTo(optimizationsCnt);
            assertThat(actualDataset.mostRecentOptimizationAt()).isAfter(beforeCreateOptimizations);
            assertThat(actualDataset.lastCreatedOptimizationAt()).isAfter(beforeCreateOptimizations);
        }

        @Test
        @DisplayName("when dataset has experiments linked to it, then return dataset with experiment summary")
        void getDatasetById__whenDatasetHasExperimentsLinkedToIt__thenReturnDatasetWithExperimentSummary() {

            var dataset = buildDataset();

            createAndAssert(dataset);

            var experiment1 = experimentResourceClient.createPartialExperiment()
                    .datasetName(dataset.name())
                    .build();

            var experiment2 = experimentResourceClient.createPartialExperiment()
                    .datasetName(dataset.name())
                    .build();

            createAndAssert(experiment1, API_KEY, TEST_WORKSPACE);
            createAndAssert(experiment2, API_KEY, TEST_WORKSPACE);

            var datasetItems = PodamFactoryUtils.manufacturePojoList(factory, DatasetItem.class);

            DatasetItemBatch batch = DatasetItemBatch.builder().datasetName(dataset.name()).items(datasetItems).build();

            putAndAssert(batch, TEST_WORKSPACE, API_KEY);

            // Creating two traces with input, output and scores
            var trace1 = factory.manufacturePojo(Trace.class);
            createTrace(trace1, API_KEY, TEST_WORKSPACE);

            var trace2 = factory.manufacturePojo(Trace.class);
            createTrace(trace2, API_KEY, TEST_WORKSPACE);

            var traces = List.of(trace1, trace2);

            // Creating 5 scores peach each of the two traces above
            var scores1 = PodamFactoryUtils.manufacturePojoList(factory, FeedbackScoreBatchItem.class)
                    .stream()
                    .map(feedbackScoreBatchItem -> feedbackScoreBatchItem.toBuilder()
                            .id(trace1.id())
                            .projectName(trace1.projectName())
                            .build())
                    .toList();

            var scores2 = PodamFactoryUtils.manufacturePojoList(factory, FeedbackScoreBatchItem.class)
                    .stream()
                    .map(feedbackScoreBatchItem -> feedbackScoreBatchItem.toBuilder()
                            .id(trace2.id())
                            .projectName(trace2.projectName())
                            .build())
                    .toList();

            var traceIdToScoresMap = Stream.concat(scores1.stream(), scores2.stream())
                    .collect(groupingBy(FeedbackScoreItem::id));

            // When storing the scores in batch, adding some more unrelated random ones
            var feedbackScoreBatch = factory.manufacturePojo(FeedbackScoreBatch.class);
            feedbackScoreBatch = feedbackScoreBatch.toBuilder()
                    .scores(Stream.concat(
                            feedbackScoreBatch.scores().stream(),
                            traceIdToScoresMap.values().stream().flatMap(List::stream))
                            .toList())
                    .build();

            createScoreAndAssert(feedbackScoreBatch, API_KEY, TEST_WORKSPACE);

            var experimentItems = IntStream.range(0, 10)
                    .mapToObj(i -> factory.manufacturePojo(ExperimentItem.class).toBuilder()
                            .experimentId(List.of(experiment1, experiment2).get(i / 5).id())
                            .traceId(traces.get(i / 5).id())
                            .feedbackScores(traceIdToScoresMap.get(traces.get(i / 5).id()).stream()
                                    .map(FeedbackScoreMapper.INSTANCE::toFeedbackScore)
                                    .toList())
                            .build())
                    .toList();

            // When storing the experiment items in batch, adding some more unrelated random ones
            var experimentItemsBatch = factory.manufacturePojo(ExperimentItemsBatch.class);
            experimentItemsBatch = experimentItemsBatch.toBuilder()
                    .experimentItems(Stream.concat(
                            experimentItemsBatch.experimentItems().stream(),
                            experimentItems.stream())
                            .collect(toUnmodifiableSet()))
                    .build();

            Instant beforeCreateExperimentItems = Instant.now();

            createAndAssert(experimentItemsBatch, API_KEY, TEST_WORKSPACE);

            var actualDataset = getAndAssertEquals(dataset.id(), dataset, TEST_WORKSPACE, API_KEY);

            assertThat(actualDataset.experimentCount()).isEqualTo(2);
            assertThat(actualDataset.datasetItemsCount()).isEqualTo(datasetItems.size());
            assertThat(actualDataset.mostRecentExperimentAt()).isAfter(beforeCreateExperimentItems);
        }

        @Test
        @DisplayName("Get dataset by id passes required permissions to auth endpoint")
        void getDatasetByIdPassesRequiredPermissionsToAuthEndpoint() {
            String apiKey = UUID.randomUUID().toString();
            String workspaceName = "test-workspace-" + UUID.randomUUID();
            String workspaceId = UUID.randomUUID().toString();
            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            var dataset = buildDataset().toBuilder()
                    .id(null)
                    .build();
            var id = createAndAssert(dataset, apiKey, workspaceName);

            wireMock.server().resetRequests();
            datasetResourceClient.getDatasetById(id, apiKey, workspaceName);

            wireMock.server().verify(
                    postRequestedFor(urlPathEqualTo("/opik/auth"))
                            .withRequestBody(matchingJsonPath("$.requiredPermissions[0]",
                                    equalTo(WorkspaceUserPermission.DATASET_VIEW.getValue()))));
        }

    }

    private void createScoreAndAssert(FeedbackScoreBatchContainer feedbackScoreBatch, String apiKey,
            String workspaceName) {
        try (var actualResponse = client.target(getTracesPath())
                .path("feedback-scores")
                .request()
                .header(HttpHeaders.AUTHORIZATION, apiKey)
                .header(WORKSPACE_HEADER, workspaceName)
                .put(Entity.json(feedbackScoreBatch))) {

            assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(204);
            assertThat(actualResponse.hasEntity()).isFalse();
        }
    }

    private void createAndAssert(Experiment experiment, String apiKey, String workspaceName) {
        experimentResourceClient.create(experiment, apiKey, workspaceName);
    }

    /**
     * Creates an Experiment record with the correct datasetName linkage.
     * Note: ExperimentService.create() resolves the dataset from datasetName via getOrCreateDataset(),
     * so we must use datasetName (not datasetId) to properly link experiments to datasets.
     */
    private UUID createExperimentForDataset(Dataset dataset, String apiKey, String workspaceName) {
        var experiment = experimentResourceClient.createPartialExperiment()
                .datasetName(dataset.name())
                .status(ExperimentStatus.RUNNING)
                .build();
        return experimentResourceClient.create(experiment, apiKey, workspaceName);
    }

    @Nested
    @DisplayName("Experiment Summary Enrichment:")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class ExperimentSummaryEnrichment {

        private UUID createExperimentWithItems(Dataset dataset, int itemCount, String apiKey, String workspaceName) {
            var experimentId = createExperimentForDataset(dataset, apiKey, workspaceName);

            var experimentItems = IntStream.range(0, itemCount)
                    .mapToObj(i -> {
                        var trace = factory.manufacturePojo(Trace.class);
                        createTrace(trace, apiKey, workspaceName);
                        return factory.manufacturePojo(ExperimentItem.class).toBuilder()
                                .experimentId(experimentId)
                                .traceId(trace.id())
                                .build();
                    })
                    .collect(toUnmodifiableSet());

            createAndAssert(ExperimentItemsBatch.builder().experimentItems(experimentItems).build(), apiKey,
                    workspaceName);

            return experimentId;
        }

        private Map<String, Dataset> getDatasetsByName(String workspaceName, String apiKey) {
            return datasetResourceClient.getDatasets(workspaceName, apiKey).content().stream()
                    .collect(toMap(Dataset::name, Function.identity()));
        }

        @Test
        @DisplayName("when dataset has experiments spread across many experiment ids, then count every experiment")
        void experimentSummary__whenExperimentsSpreadAcrossManyIds__thenCountEveryExperiment() {
            String workspaceName = UUID.randomUUID().toString();
            String apiKey = UUID.randomUUID().toString();
            mockTargetWorkspace(apiKey, workspaceName, UUID.randomUUID().toString());

            var dataset = buildDataset();
            createAndAssert(dataset, apiKey, workspaceName);

            int experimentCount = 12;
            Instant beforeCreateExperimentItems = Instant.now();
            IntStream.range(0, experimentCount)
                    .forEach(i -> createExperimentWithItems(dataset, 2, apiKey, workspaceName));

            var actualDataset = getDatasetsByName(workspaceName, apiKey).get(dataset.name());

            assertThat(actualDataset.experimentCount()).isEqualTo(experimentCount);
            assertThat(actualDataset.mostRecentExperimentAt()).isAfter(beforeCreateExperimentItems);
        }

        @Test
        @DisplayName("when workspace experiments belong to other datasets, then dataset without experiments stays empty")
        void experimentSummary__whenExperimentsBelongToOtherDatasets__thenDatasetWithoutExperimentsStaysEmpty() {
            String workspaceName = UUID.randomUUID().toString();
            String apiKey = UUID.randomUUID().toString();
            mockTargetWorkspace(apiKey, workspaceName, UUID.randomUUID().toString());

            var busyDataset = buildDataset();
            createAndAssert(busyDataset, apiKey, workspaceName);
            IntStream.range(0, 5).forEach(i -> createExperimentWithItems(busyDataset, 4, apiKey, workspaceName));

            var emptyDataset = buildDataset();
            createAndAssert(emptyDataset, apiKey, workspaceName);

            var datasetsByName = getDatasetsByName(workspaceName, apiKey);

            assertThat(datasetsByName.get(emptyDataset.name()).experimentCount()).isZero();
            assertThat(datasetsByName.get(emptyDataset.name()).mostRecentExperimentAt()).isNull();
            assertThat(datasetsByName.get(busyDataset.name()).experimentCount()).isEqualTo(5);
        }

        @Test
        @DisplayName("when batch mixes datasets with and without experiments, then each gets its own summary")
        void experimentSummary__whenBatchMixesDatasetsWithAndWithoutExperiments__thenEachGetsItsOwnSummary() {
            String workspaceName = UUID.randomUUID().toString();
            String apiKey = UUID.randomUUID().toString();
            mockTargetWorkspace(apiKey, workspaceName, UUID.randomUUID().toString());

            var datasetWithThree = buildDataset();
            createAndAssert(datasetWithThree, apiKey, workspaceName);
            IntStream.range(0, 3).forEach(i -> createExperimentWithItems(datasetWithThree, 2, apiKey, workspaceName));

            var datasetWithOne = buildDataset();
            createAndAssert(datasetWithOne, apiKey, workspaceName);
            createExperimentWithItems(datasetWithOne, 1, apiKey, workspaceName);

            var datasetWithNone = buildDataset();
            createAndAssert(datasetWithNone, apiKey, workspaceName);

            var datasetsByName = getDatasetsByName(workspaceName, apiKey);

            assertThat(datasetsByName.get(datasetWithThree.name()).experimentCount()).isEqualTo(3);
            assertThat(datasetsByName.get(datasetWithOne.name()).experimentCount()).isEqualTo(1);
            assertThat(datasetsByName.get(datasetWithNone.name()).experimentCount()).isZero();
            assertThat(datasetsByName.get(datasetWithNone.name()).mostRecentExperimentAt()).isNull();
        }

        @Test
        @DisplayName("when another workspace has experiments for a same-named dataset, then counts stay isolated")
        void experimentSummary__whenAnotherWorkspaceHasExperiments__thenCountsStayIsolated() {
            String workspaceName = UUID.randomUUID().toString();
            String apiKey = UUID.randomUUID().toString();
            mockTargetWorkspace(apiKey, workspaceName, UUID.randomUUID().toString());

            String otherWorkspaceName = UUID.randomUUID().toString();
            String otherApiKey = UUID.randomUUID().toString();
            mockTargetWorkspace(otherApiKey, otherWorkspaceName, UUID.randomUUID().toString());

            String sharedDatasetName = "shared-dataset-" + UUID.randomUUID();

            var dataset = buildDataset().toBuilder().name(sharedDatasetName).build();
            createAndAssert(dataset, apiKey, workspaceName);

            var otherDataset = buildDataset().toBuilder().name(sharedDatasetName).build();
            createAndAssert(otherDataset, otherApiKey, otherWorkspaceName);

            IntStream.range(0, 4)
                    .forEach(i -> createExperimentWithItems(otherDataset, 3, otherApiKey, otherWorkspaceName));

            var actualDataset = getDatasetsByName(workspaceName, apiKey).get(sharedDatasetName);

            assertThat(actualDataset.experimentCount()).isZero();
            assertThat(actualDataset.mostRecentExperimentAt()).isNull();

            var actualOtherDataset = getDatasetsByName(otherWorkspaceName, otherApiKey).get(sharedDatasetName);

            assertThat(actualOtherDataset.experimentCount()).isEqualTo(4);
        }
    }

    @Nested
    @DisplayName("Get:")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class FindDatasets {

        @Test
        @DisplayName("Success")
        void getDatasets() {

            String workspaceName = UUID.randomUUID().toString();
            String apiKey = UUID.randomUUID().toString();
            String workspaceId = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            List<Dataset> expected1 = buildDatasets();
            List<Dataset> expected2 = buildDatasets();

            expected1.forEach(dataset -> createAndAssert(dataset, apiKey, workspaceName));
            expected2.forEach(dataset -> createAndAssert(dataset, apiKey, workspaceName));

            Dataset dataset = buildDataset().toBuilder()
                    .name("The most expressive LLM: " + UUID.randomUUID()
                            + " \uD83D\uDE05\uD83E\uDD23\uD83D\uDE02\uD83D\uDE42\uD83D\uDE43\uD83E\uDEE0")
                    .description("Emoji Test \uD83E\uDD13\uD83E\uDDD0")
                    .build();

            createAndAssert(dataset, apiKey, workspaceName);

            var actualResponse = client.target(BASE_RESOURCE_URI.formatted(baseURI))
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, apiKey)
                    .header(WORKSPACE_HEADER, workspaceName)
                    .get();

            int defaultPageSize = 10;

            var actualEntity = actualResponse.readEntity(Dataset.DatasetPage.class);
            assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(200);

            var expectedContent = new ArrayList<Dataset>();
            expectedContent.add(dataset);

            expected2.reversed()
                    .stream()
                    .filter(__ -> expectedContent.size() < defaultPageSize)
                    .forEach(expectedContent::add);

            expected1.reversed()
                    .stream()
                    .filter(__ -> expectedContent.size() < defaultPageSize)
                    .forEach(expectedContent::add);

            findAndAssertPage(actualEntity, workspaceName, apiKey, defaultPageSize, expectedContent.size() + 1, 1,
                    expectedContent);
        }

        @Test
        @DisplayName("when limit is 5 but there are N datasets, then return 5 datasets and total N")
        void getDatasets__whenLimitIs5ButThereAre10Datasets__thenReturn5DatasetsAndTotal10() {
            String workspaceName = UUID.randomUUID().toString();
            String apiKey = UUID.randomUUID().toString();
            String workspaceId = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            List<Dataset> expected1 = buildDatasets();
            List<Dataset> expected2 = buildDatasets();

            expected1.forEach(dataset -> createAndAssert(dataset, apiKey, workspaceName));
            expected2.forEach(dataset -> createAndAssert(dataset, apiKey, workspaceName));

            int pageSize = 5;
            var actualResponse = client.target(BASE_RESOURCE_URI.formatted(baseURI))
                    .queryParam("size", pageSize)
                    .queryParam("page", 1)
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, apiKey)
                    .header(WORKSPACE_HEADER, workspaceName)
                    .get();

            var actualEntity = actualResponse.readEntity(Dataset.DatasetPage.class);

            var expectedContent = new ArrayList<>(expected2.reversed().subList(0, pageSize));

            assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(200);

            findAndAssertPage(actualEntity, workspaceName, apiKey, pageSize, expected1.size() + expected2.size(), 1,
                    expectedContent);
        }

        @Test
        @DisplayName("when fetching all datasets, then return datasets sorted by created date")
        void getDatasets__whenFetchingAllDatasets__thenReturnDatasetsSortedByCreatedDate() {
            String workspaceName = UUID.randomUUID().toString();
            String apiKey = UUID.randomUUID().toString();
            String workspaceId = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            List<Dataset> expected = buildDatasets();

            expected.forEach(dataset -> createAndAssert(dataset, apiKey, workspaceName));

            var actualResponse = client.target(BASE_RESOURCE_URI.formatted(baseURI))
                    .queryParam("size", 5)
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, apiKey)
                    .header(WORKSPACE_HEADER, workspaceName)
                    .get();

            var actualEntity = actualResponse.readEntity(Dataset.DatasetPage.class);

            assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(200);

            findAndAssertPage(actualEntity, workspaceName, apiKey, expected.size(), expected.size(), 1,
                    expected.reversed());
        }

        @ParameterizedTest
        @MethodSource("sortDirectionProvider")
        @DisplayName("when fetching all datasets, then return datasets sorted by last_created_experiment_at")
        void getDatasets__whenFetchingAllDatasets__thenReturnDatasetsSortedByLastCreatedExperimentAt(
                Direction requestDirection, Direction expectedDirection) {
            String workspaceName = UUID.randomUUID().toString();
            String apiKey = UUID.randomUUID().toString();
            String workspaceId = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            List<Dataset> expected = buildDatasets();
            Set<DatasetLastExperimentCreated> datasetsLastExperimentCreated = new HashSet<>();

            expected.forEach(dataset -> {
                var id = createAndAssert(dataset, apiKey, workspaceName);
                datasetsLastExperimentCreated.add(new DatasetLastExperimentCreated(id, Instant.now()));
            });

            saveDatasetsLastExperimentCreated(datasetsLastExperimentCreated, workspaceId);

            if (expectedDirection == Direction.DESC) {
                expected = expected.reversed();
            }

            requestAndAssertDatasetsPage(workspaceName, apiKey, expected, requestDirection,
                    SortableFields.LAST_CREATED_EXPERIMENT_AT, null);
        }

        @ParameterizedTest
        @MethodSource
        @DisplayName("when fetching all datasets, then return datasets sorted by valid fields")
        void getDatasets__whenFetchingAllDatasets__thenReturnDatasetsSortedByByValidFields(
                Comparator<Dataset> comparator,
                SortingField sorting) {
            String workspaceName = UUID.randomUUID().toString();
            String apiKey = UUID.randomUUID().toString();
            String workspaceId = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            List<Dataset> datasets = buildDatasets().stream()
                    .map(d -> d.toBuilder()
                            .lastUpdatedBy(USER)
                            .createdBy(USER)
                            .build())
                    .toList();

            datasets.forEach(dataset -> {
                var id = createAndAssert(dataset, apiKey, workspaceName);

                saveDatasetsLastOptimizationCreated(Set.of(new DatasetLastOptimizationCreated(id, Instant.now())),
                        workspaceId);
                saveDatasetsLastExperimentCreated(Set.of(new DatasetLastExperimentCreated(id, Instant.now())),
                        workspaceId);
            });

            datasets = datasets.stream()
                    .sorted(comparator)
                    .toList();

            requestAndAssertDatasetsPage(workspaceName, apiKey, datasets, sorting.direction(),
                    sorting.field(), null);
        }

        static Stream<Arguments> getDatasets__whenFetchingAllDatasets__thenReturnDatasetsSortedByByValidFields() {
            // Comparators for all sortable fields
            Comparator<Dataset> idComparator = Comparator.comparing(Dataset::id);
            Comparator<Dataset> nameComparator = Comparator.comparing(Dataset::name, MySQLTextOrder.TEXT);
            Comparator<Dataset> descriptionComparator = Comparator.comparing(Dataset::description, MySQLTextOrder.TEXT);
            Comparator<Dataset> tagsComparator = Comparator.comparing(Dataset::tags, MySQLTextOrder.TAGS);
            Comparator<Dataset> createdAtComparator = Comparator.comparing(Dataset::createdAt);
            Comparator<Dataset> createdByComparator = Comparator.comparing(Dataset::createdBy,
                    String.CASE_INSENSITIVE_ORDER);
            Comparator<Dataset> lastUpdatedAtComparator = Comparator.comparing(Dataset::lastUpdatedAt);
            Comparator<Dataset> lastUpdatedByComparator = Comparator.comparing(Dataset::lastUpdatedBy,
                    String.CASE_INSENSITIVE_ORDER);
            Comparator<Dataset> lastCreatedExperimentAtComparator = Comparator.comparing(
                    Dataset::lastCreatedExperimentAt,
                    Comparator.nullsLast(Comparator.naturalOrder()));
            Comparator<Dataset> lastCreatedOptimizationAtComparator = Comparator.comparing(
                    Dataset::lastCreatedOptimizationAt,
                    Comparator.nullsLast(Comparator.naturalOrder()));
            Comparator<Dataset> idComparatorReversed = Comparator.comparing(Dataset::id).reversed();

            return Stream.of(
                    // ID field sorting
                    Arguments.of(
                            idComparator,
                            SortingField.builder().field(SortableFields.ID).direction(Direction.ASC).build()),
                    Arguments.of(
                            idComparator.reversed(),
                            SortingField.builder().field(SortableFields.ID).direction(Direction.DESC).build()),

                    // NAME field sorting
                    Arguments.of(
                            nameComparator.thenComparing(idComparatorReversed),
                            SortingField.builder().field(SortableFields.NAME).direction(Direction.ASC).build()),
                    Arguments.of(
                            nameComparator.reversed().thenComparing(idComparatorReversed),
                            SortingField.builder().field(SortableFields.NAME).direction(Direction.DESC).build()),

                    // DESCRIPTION field sorting
                    Arguments.of(
                            descriptionComparator,
                            SortingField.builder().field(SortableFields.DESCRIPTION).direction(Direction.ASC).build()),
                    Arguments.of(
                            descriptionComparator.reversed(),
                            SortingField.builder().field(SortableFields.DESCRIPTION).direction(Direction.DESC).build()),

                    // TAGS field sorting
                    Arguments.of(
                            tagsComparator,
                            SortingField.builder().field(SortableFields.TAGS).direction(Direction.ASC).build()),
                    Arguments.of(
                            tagsComparator.reversed(),
                            SortingField.builder().field(SortableFields.TAGS).direction(Direction.DESC).build()),

                    // CREATED_AT field sorting
                    Arguments.of(
                            createdAtComparator,
                            SortingField.builder().field(SortableFields.CREATED_AT).direction(Direction.ASC).build()),
                    Arguments.of(
                            createdAtComparator.reversed(),
                            SortingField.builder().field(SortableFields.CREATED_AT).direction(Direction.DESC).build()),

                    // CREATED_BY field sorting
                    Arguments.of(
                            createdByComparator.thenComparing(idComparatorReversed),
                            SortingField.builder().field(SortableFields.CREATED_BY).direction(Direction.ASC).build()),
                    Arguments.of(
                            createdByComparator.reversed().thenComparing(idComparatorReversed),
                            SortingField.builder().field(SortableFields.CREATED_BY).direction(Direction.DESC).build()),

                    // LAST_UPDATED_AT field sorting
                    Arguments.of(
                            lastUpdatedAtComparator,
                            SortingField.builder().field(SortableFields.LAST_UPDATED_AT).direction(Direction.ASC)
                                    .build()),
                    Arguments.of(
                            lastUpdatedAtComparator.reversed(),
                            SortingField.builder().field(SortableFields.LAST_UPDATED_AT).direction(Direction.DESC)
                                    .build()),

                    // LAST_UPDATED_BY field sorting
                    Arguments.of(
                            lastUpdatedByComparator.thenComparing(idComparatorReversed),
                            SortingField.builder().field(SortableFields.LAST_UPDATED_BY).direction(Direction.ASC)
                                    .build()),
                    Arguments.of(
                            lastUpdatedByComparator.reversed().thenComparing(idComparatorReversed),
                            SortingField.builder().field(SortableFields.LAST_UPDATED_BY).direction(Direction.DESC)
                                    .build()),

                    // LAST_CREATED_EXPERIMENT_AT field sorting
                    Arguments.of(
                            lastCreatedExperimentAtComparator,
                            SortingField.builder().field(SortableFields.LAST_CREATED_EXPERIMENT_AT)
                                    .direction(Direction.ASC).build()),
                    Arguments.of(
                            lastCreatedExperimentAtComparator.reversed(),
                            SortingField.builder().field(SortableFields.LAST_CREATED_EXPERIMENT_AT)
                                    .direction(Direction.DESC).build()),

                    // LAST_CREATED_OPTIMIZATION_AT field sorting
                    Arguments.of(
                            lastCreatedOptimizationAtComparator,
                            SortingField.builder().field(SortableFields.LAST_CREATED_OPTIMIZATION_AT)
                                    .direction(Direction.ASC).build()),
                    Arguments.of(
                            lastCreatedOptimizationAtComparator.reversed(),
                            SortingField.builder().field(SortableFields.LAST_CREATED_OPTIMIZATION_AT)
                                    .direction(Direction.DESC).build()));
        }

        @ParameterizedTest
        @MethodSource("sortDirectionProvider")
        @DisplayName("when fetching all datasets, then return datasets sorted by last_created_optimization_at")
        void getDatasets__whenFetchingAllDatasets__thenReturnDatasetsSortedByLastCreatedOptimizationAt(
                Direction requestDirection, Direction expectedDirection) {
            String workspaceName = UUID.randomUUID().toString();
            String apiKey = UUID.randomUUID().toString();
            String workspaceId = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            List<Dataset> expected = buildDatasets();
            Set<DatasetLastOptimizationCreated> datasetsLastOptimizationCreated = new HashSet<>();

            expected.forEach(dataset -> {
                var id = createAndAssert(dataset, apiKey, workspaceName);
                datasetsLastOptimizationCreated.add(new DatasetLastOptimizationCreated(id, Instant.now()));
            });

            saveDatasetsLastOptimizationCreated(datasetsLastOptimizationCreated, workspaceId);

            if (expectedDirection == Direction.DESC) {
                expected = expected.reversed();
            }

            requestAndAssertDatasetsPage(workspaceName, apiKey, expected, requestDirection,
                    SortableFields.LAST_CREATED_OPTIMIZATION_AT, null);
        }

        private void saveDatasetsLastOptimizationCreated(
                Set<DatasetLastOptimizationCreated> datasetsLastOptimizationCreated, String workspaceId) {
            mySqlTemplate.inTransaction(WRITE, handle -> {

                var dao = handle.attach(DatasetDAO.class);
                dao.recordOptimizations(workspaceId, datasetsLastOptimizationCreated);

                return null;
            });
        }

        private void saveDatasetsLastExperimentCreated(Set<DatasetLastExperimentCreated> datasetsLastExperimentCreated,
                String workspaceId) {
            mySqlTemplate.inTransaction(WRITE, handle -> {

                var dao = handle.attach(DatasetDAO.class);
                dao.recordExperiments(workspaceId, datasetsLastExperimentCreated);

                return null;
            });
        }

        public static Stream<Arguments> sortDirectionProvider() {
            return Stream.of(
                    Arguments.of(Named.of("non specified", null), Direction.ASC),
                    Arguments.of(Named.of("ascending", Direction.ASC), Direction.ASC),
                    Arguments.of(Named.of("descending", Direction.DESC), Direction.DESC));
        }

        private void requestAndAssertDatasetsPage(String workspaceName, String apiKey, List<Dataset> allDatasets,
                Direction request, String sortingField, List<DatasetFilter> filters) {

            WebTarget target = client.target(BASE_RESOURCE_URI.formatted(baseURI))
                    .queryParam("size", Math.max(1, allDatasets.size()));

            if (sortingField != null) {
                var sorting = List.of(SortingField.builder()
                        .field(sortingField)
                        .direction(request)
                        .build());
                target = target.queryParam("sorting", URLEncoder.encode(JsonUtils.writeValueAsString(sorting),
                        StandardCharsets.UTF_8));
            }

            if (CollectionUtils.isNotEmpty(filters)) {
                target = target.queryParam("filters", toURLEncodedQueryParam(filters));
            }

            var actualResponse = target
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, apiKey)
                    .header(WORKSPACE_HEADER, workspaceName)
                    .get();

            var actualEntity = actualResponse.readEntity(Dataset.DatasetPage.class);

            assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(200);
            assertThat(actualEntity.size()).isEqualTo(allDatasets.size());
            assertThat(actualEntity.total()).isEqualTo(allDatasets.size());
            assertThat(actualEntity.page()).isEqualTo(1);

            assertThat(actualEntity.content())
                    .usingRecursiveFieldByFieldElementComparatorIgnoringFields(DATASET_IGNORED_FIELDS)
                    .containsExactlyElementsOf(withDefaultProject(allDatasets, workspaceName, apiKey));
        }

        @ParameterizedTest
        @MethodSource("getValidFilters")
        @DisplayName("when fetching all datasets, then return datasets filtered datasets")
        void whenFilterDatasets__thenReturnDatasetsFiltered(Function<List<Dataset>, DatasetFilter> getFilter,
                Function<List<Dataset>, List<Dataset>> getExpectedDatasets) {
            String workspaceName = UUID.randomUUID().toString();
            String apiKey = UUID.randomUUID().toString();
            String workspaceId = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            List<Dataset> datasets = buildDatasets();

            Set<DatasetLastOptimizationCreated> datasetsLastOptimizationCreated = new HashSet<>();
            Set<DatasetLastExperimentCreated> datasetsLastExperimentCreated = new HashSet<>();

            datasets.forEach(dataset -> {
                var id = createAndAssert(dataset, apiKey, workspaceName);
                datasetsLastOptimizationCreated.add(new DatasetLastOptimizationCreated(id, Instant.now()));
                datasetsLastExperimentCreated.add(new DatasetLastExperimentCreated(id, Instant.now()));
            });

            saveDatasetsLastOptimizationCreated(datasetsLastOptimizationCreated, workspaceId);
            saveDatasetsLastExperimentCreated(datasetsLastExperimentCreated, workspaceId);

            List<Dataset> expectedDatasets = getExpectedDatasets.apply(datasets).reversed();
            DatasetFilter filter = getFilter.apply(datasets);

            requestAndAssertDatasetsPage(workspaceName, apiKey, expectedDatasets, null,
                    null, List.of(filter));
        }

        static Stream<Arguments> getValidFilters() {
            return Stream.of(
                    // TAGS field tests (existing)
                    Arguments.of(
                            (Function<List<Dataset>, DatasetFilter>) datasets -> DatasetFilter.builder()
                                    .field(DatasetField.TAGS)
                                    .operator(Operator.CONTAINS)
                                    .value(datasets.getFirst().tags().iterator().next())
                                    .build(),
                            (Function<List<Dataset>, List<Dataset>>) datasets -> List.of(datasets.getFirst())),
                    Arguments.of(
                            (Function<List<Dataset>, DatasetFilter>) datasets -> DatasetFilter.builder()
                                    .field(DatasetField.TAGS)
                                    .operator(Operator.NOT_CONTAINS)
                                    .value(datasets.getFirst().tags().iterator().next())
                                    .build(),
                            (Function<List<Dataset>, List<Dataset>>) datasets -> datasets.subList(1, datasets.size())),

                    // ID field tests
                    Arguments.of(
                            (Function<List<Dataset>, DatasetFilter>) datasets -> DatasetFilter.builder()
                                    .field(DatasetField.ID)
                                    .operator(Operator.EQUAL)
                                    .value(datasets.getFirst().id().toString())
                                    .build(),
                            (Function<List<Dataset>, List<Dataset>>) datasets -> List.of(datasets.getFirst())),
                    Arguments.of(
                            (Function<List<Dataset>, DatasetFilter>) datasets -> DatasetFilter.builder()
                                    .field(DatasetField.ID)
                                    .operator(Operator.NOT_EQUAL)
                                    .value(datasets.getFirst().id().toString())
                                    .build(),
                            (Function<List<Dataset>, List<Dataset>>) datasets -> datasets.subList(1, datasets.size())),

                    // NAME field tests
                    Arguments.of(
                            (Function<List<Dataset>, DatasetFilter>) datasets -> DatasetFilter.builder()
                                    .field(DatasetField.NAME)
                                    .operator(Operator.EQUAL)
                                    .value(datasets.getFirst().name())
                                    .build(),
                            (Function<List<Dataset>, List<Dataset>>) datasets -> List.of(datasets.getFirst())),
                    Arguments.of(
                            (Function<List<Dataset>, DatasetFilter>) datasets -> DatasetFilter.builder()
                                    .field(DatasetField.NAME)
                                    .operator(Operator.NOT_EQUAL)
                                    .value(datasets.getFirst().name())
                                    .build(),
                            (Function<List<Dataset>, List<Dataset>>) datasets -> datasets.subList(1, datasets.size())),
                    Arguments.of(
                            (Function<List<Dataset>, DatasetFilter>) datasets -> DatasetFilter.builder()
                                    .field(DatasetField.NAME)
                                    .operator(Operator.CONTAINS)
                                    .value(datasets.getFirst().name().substring(0, 3))
                                    .build(),
                            (Function<List<Dataset>, List<Dataset>>) datasets -> datasets.stream()
                                    .filter(dataset -> dataset.name()
                                            .contains(datasets.getFirst().name().substring(0, 3)))
                                    .toList()),

                    // DESCRIPTION field tests
                    Arguments.of(
                            (Function<List<Dataset>, DatasetFilter>) datasets -> DatasetFilter.builder()
                                    .field(DatasetField.DESCRIPTION)
                                    .operator(Operator.EQUAL)
                                    .value(datasets.getFirst().description())
                                    .build(),
                            (Function<List<Dataset>, List<Dataset>>) datasets -> List.of(datasets.getFirst())),
                    Arguments.of(
                            (Function<List<Dataset>, DatasetFilter>) datasets -> DatasetFilter.builder()
                                    .field(DatasetField.DESCRIPTION)
                                    .operator(Operator.NOT_EQUAL)
                                    .value(datasets.getFirst().description())
                                    .build(),
                            (Function<List<Dataset>, List<Dataset>>) datasets -> datasets.subList(1, datasets.size())),
                    Arguments.of(
                            (Function<List<Dataset>, DatasetFilter>) datasets -> DatasetFilter.builder()
                                    .field(DatasetField.DESCRIPTION)
                                    .operator(Operator.CONTAINS)
                                    .value(datasets.getFirst().description() != null
                                            ? datasets.getFirst().description().substring(0,
                                                    Math.min(3, datasets.getFirst().description().length()))
                                            : "test")
                                    .build(),
                            (Function<List<Dataset>, List<Dataset>>) datasets -> datasets.stream()
                                    .filter(dataset -> {
                                        String searchValue = datasets.getFirst().description() != null
                                                ? datasets.getFirst().description().substring(0,
                                                        Math.min(3, datasets.getFirst().description().length()))
                                                : "test";
                                        return dataset.description() != null
                                                && dataset.description().contains(searchValue);
                                    })
                                    .toList()),

                    // CREATED_AT field tests (following prompt test pattern)
                    Arguments.of(
                            (Function<List<Dataset>, DatasetFilter>) datasets -> DatasetFilter.builder()
                                    .field(DatasetField.CREATED_AT)
                                    .operator(Operator.NOT_EQUAL)
                                    .value(Instant.now().toString())
                                    .build(),
                            (Function<List<Dataset>, List<Dataset>>) datasets -> datasets),
                    Arguments.of(
                            (Function<List<Dataset>, DatasetFilter>) datasets -> DatasetFilter.builder()
                                    .field(DatasetField.CREATED_AT)
                                    .operator(Operator.GREATER_THAN)
                                    .value(Instant.now().minus(5, ChronoUnit.SECONDS).toString())
                                    .build(),
                            (Function<List<Dataset>, List<Dataset>>) datasets -> datasets),

                    // CREATED_BY field tests
                    Arguments.of(
                            (Function<List<Dataset>, DatasetFilter>) datasets -> DatasetFilter.builder()
                                    .field(DatasetField.CREATED_BY)
                                    .operator(Operator.EQUAL)
                                    .value(USER)
                                    .build(),
                            (Function<List<Dataset>, List<Dataset>>) datasets -> datasets),
                    Arguments.of(
                            (Function<List<Dataset>, DatasetFilter>) datasets -> DatasetFilter.builder()
                                    .field(DatasetField.CREATED_BY)
                                    .operator(Operator.NOT_EQUAL)
                                    .value(USER)
                                    .build(),
                            (Function<List<Dataset>, List<Dataset>>) datasets -> List.of()),
                    Arguments.of(
                            (Function<List<Dataset>, DatasetFilter>) datasets -> DatasetFilter.builder()
                                    .field(DatasetField.CREATED_BY)
                                    .operator(Operator.CONTAINS)
                                    .value(USER.substring(0, 3))
                                    .build(),
                            (Function<List<Dataset>, List<Dataset>>) datasets -> datasets),

                    // LAST_UPDATED_AT field tests (following prompt test pattern)
                    Arguments.of(
                            (Function<List<Dataset>, DatasetFilter>) datasets -> DatasetFilter.builder()
                                    .field(DatasetField.LAST_UPDATED_AT)
                                    .operator(Operator.GREATER_THAN_EQUAL)
                                    .value(Instant.now().toString())
                                    .build(),
                            (Function<List<Dataset>, List<Dataset>>) datasets -> List.of()),
                    Arguments.of(
                            (Function<List<Dataset>, DatasetFilter>) datasets -> DatasetFilter.builder()
                                    .field(DatasetField.LAST_UPDATED_AT)
                                    .operator(Operator.LESS_THAN)
                                    .value(Instant.now().toString())
                                    .build(),
                            (Function<List<Dataset>, List<Dataset>>) datasets -> datasets),

                    // LAST_UPDATED_BY field tests
                    Arguments.of(
                            (Function<List<Dataset>, DatasetFilter>) datasets -> DatasetFilter.builder()
                                    .field(DatasetField.LAST_UPDATED_BY)
                                    .operator(Operator.EQUAL)
                                    .value(USER)
                                    .build(),
                            (Function<List<Dataset>, List<Dataset>>) datasets -> datasets),
                    Arguments.of(
                            (Function<List<Dataset>, DatasetFilter>) datasets -> DatasetFilter.builder()
                                    .field(DatasetField.LAST_UPDATED_BY)
                                    .operator(Operator.NOT_EQUAL)
                                    .value(USER)
                                    .build(),
                            (Function<List<Dataset>, List<Dataset>>) datasets -> List.of()),
                    Arguments.of(
                            (Function<List<Dataset>, DatasetFilter>) datasets -> DatasetFilter.builder()
                                    .field(DatasetField.LAST_UPDATED_BY)
                                    .operator(Operator.CONTAINS)
                                    .value(USER.substring(0, 3))
                                    .build(),
                            (Function<List<Dataset>, List<Dataset>>) datasets -> datasets),

                    // LAST_CREATED_EXPERIMENT_AT field tests
                    Arguments.of(
                            (Function<List<Dataset>, DatasetFilter>) datasets -> DatasetFilter.builder()
                                    .field(DatasetField.LAST_CREATED_EXPERIMENT_AT)
                                    .operator(Operator.LESS_THAN)
                                    .value(Instant.now().toString())
                                    .build(),
                            (Function<List<Dataset>, List<Dataset>>) datasets -> datasets),

                    // LAST_CREATED_OPTIMIZATION_AT field tests
                    Arguments.of(
                            (Function<List<Dataset>, DatasetFilter>) datasets -> DatasetFilter.builder()
                                    .field(DatasetField.LAST_CREATED_OPTIMIZATION_AT)
                                    .operator(Operator.LESS_THAN)
                                    .value(Instant.now().toString())
                                    .build(),
                            (Function<List<Dataset>, List<Dataset>>) datasets -> datasets),

                    // TYPE field tests
                    Arguments.of(
                            (Function<List<Dataset>, DatasetFilter>) datasets -> DatasetFilter.builder()
                                    .field(DatasetField.TYPE)
                                    .operator(Operator.EQUAL)
                                    .value(datasets.getFirst().type().getValue())
                                    .build(),
                            (Function<List<Dataset>, List<Dataset>>) datasets -> datasets.stream()
                                    .filter(d -> d.type() == datasets.getFirst().type())
                                    .toList()),
                    Arguments.of(
                            (Function<List<Dataset>, DatasetFilter>) datasets -> DatasetFilter.builder()
                                    .field(DatasetField.TYPE)
                                    .operator(Operator.NOT_EQUAL)
                                    .value(datasets.getFirst().type().getValue())
                                    .build(),
                            (Function<List<Dataset>, List<Dataset>>) datasets -> datasets.stream()
                                    .filter(d -> d.type() != datasets.getFirst().type())
                                    .toList()));
        }

        @Test
        @DisplayName("when searching by dataset name, then return full text search result")
        void getDatasets__whenSearchingByDatasetName__thenReturnFullTextSearchResult() {
            UUID datasetSuffix = UUID.randomUUID();
            String workspaceName = UUID.randomUUID().toString();
            String apiKey = UUID.randomUUID().toString();
            String workspaceId = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            List<Dataset> datasets = List.of(
                    buildDataset().toBuilder()
                            .name("MySQL, realtime chatboot: " + datasetSuffix).build(),
                    buildDataset().toBuilder()
                            .name("Chatboot using mysql: " + datasetSuffix)
                            .build(),
                    buildDataset().toBuilder()
                            .name("Chatboot MYSQL expert: " + datasetSuffix)
                            .build(),
                    buildDataset().toBuilder()
                            .name("Chatboot expert (my SQL): " + datasetSuffix).build(),
                    buildDataset().toBuilder()
                            .name("Chatboot expert: " + datasetSuffix)
                            .build());

            datasets.forEach(dataset -> createAndAssert(dataset, apiKey, workspaceName));

            var actualResponse = client.target(BASE_RESOURCE_URI.formatted(baseURI))
                    .queryParam("size", 100)
                    .queryParam("name", "MySql")
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, apiKey)
                    .header(WORKSPACE_HEADER, workspaceName)
                    .get();

            var actualEntity = actualResponse.readEntity(Dataset.DatasetPage.class);

            assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(200);
            assertThat(actualEntity.total()).isEqualTo(3);
            assertThat(actualEntity.size()).isEqualTo(3);

            var actualDatasets = actualEntity.content();
            assertThat(actualDatasets.stream().map(Dataset::name).toList()).contains(
                    "MySQL, realtime chatboot: " + datasetSuffix,
                    "Chatboot using mysql: " + datasetSuffix,
                    "Chatboot MYSQL expert: " + datasetSuffix);
        }

        @Test
        @DisplayName("when searching by dataset name fragments, then return full text search result")
        void getDatasets__whenSearchingByDatasetNameFragments__thenReturnFullTextSearchResult() {

            UUID datasetSuffix = UUID.randomUUID();
            String workspaceName = UUID.randomUUID().toString();
            String workspaceId = UUID.randomUUID().toString();
            String apiKey = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            List<Dataset> datasets = List.of(
                    buildDataset().toBuilder()
                            .name("MySQL: " + datasetSuffix)
                            .build(),
                    buildDataset().toBuilder()
                            .name("Chat-boot using mysql: " + datasetSuffix)
                            .build(),
                    buildDataset().toBuilder()
                            .name("MYSQL CHATBOOT expert: " + datasetSuffix)
                            .build(),
                    buildDataset().toBuilder()
                            .name("Expert Chatboot: " + datasetSuffix)
                            .build(),
                    buildDataset().toBuilder()
                            .name("My chat expert: " + datasetSuffix)
                            .build());

            datasets.forEach(dataset -> createAndAssert(dataset, apiKey, workspaceName));

            var actualResponse = client.target(BASE_RESOURCE_URI.formatted(baseURI))
                    .queryParam("size", 100)
                    .queryParam("name", "cha")
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, apiKey)
                    .header(WORKSPACE_HEADER, workspaceName)
                    .get();

            var actualEntity = actualResponse.readEntity(Dataset.DatasetPage.class);

            assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(200);
            assertThat(actualEntity.total()).isEqualTo(4);
            assertThat(actualEntity.size()).isEqualTo(4);

            var actualDatasets = actualEntity.content();

            assertThat(actualDatasets.stream().map(Dataset::name).toList()).contains(
                    "Chat-boot using mysql: " + datasetSuffix,
                    "MYSQL CHATBOOT expert: " + datasetSuffix,
                    "Expert Chatboot: " + datasetSuffix,
                    "My chat expert: " + datasetSuffix);
        }

        @Test
        @DisplayName("when searching by dataset name and workspace name, then return full text search result")
        void getDatasets__whenSearchingByDatasetNameAndWorkspaceName__thenReturnFullTextSearchResult() {

            var name = UUID.randomUUID().toString();
            var workspaceName = UUID.randomUUID().toString();
            var apiKey = UUID.randomUUID().toString();
            var workspaceId = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            Dataset dataset1 = buildDataset().toBuilder()
                    .name(name)
                    .build();

            Dataset dataset2 = buildDataset().toBuilder()
                    .name(name)
                    .build();

            createAndAssert(dataset1, API_KEY, TEST_WORKSPACE);

            createAndAssert(dataset2, apiKey, workspaceName);

            var actualResponse = client.target(BASE_RESOURCE_URI.formatted(baseURI))
                    .queryParam("size", 100)
                    .queryParam("name", name)
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, API_KEY)
                    .header(WORKSPACE_HEADER, TEST_WORKSPACE)
                    .get();

            var actualEntity = actualResponse.readEntity(Dataset.DatasetPage.class);

            findAndAssertPage(actualEntity, TEST_WORKSPACE, API_KEY, 1, 1, 1, List.of(dataset1));
        }

        @Test
        @DisplayName("when searching by dataset name with different workspace name, then return no match")
        void getDatasets__whenSearchingByDatasetNameWithDifferentWorkspaceAndWorkspaceName__thenReturnNoMatch() {

            var name = UUID.randomUUID().toString();
            var workspaceName = UUID.randomUUID().toString();
            var workspaceId = UUID.randomUUID().toString();
            var apiKey = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            List<Dataset> datasets = List.of(
                    buildDataset().toBuilder()
                            .name(name)
                            .build());

            datasets.forEach(dataset -> createAndAssert(dataset, apiKey, workspaceName));

            var actualResponse = client.target(BASE_RESOURCE_URI.formatted(baseURI))
                    .queryParam("size", 100)
                    .queryParam("name", name)
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, API_KEY)
                    .header(WORKSPACE_HEADER, TEST_WORKSPACE)
                    .get();

            var actualEntity = actualResponse.readEntity(Dataset.DatasetPage.class);

            findAndAssertPage(actualEntity, workspaceName, apiKey, 0, 0, 1, List.of());
        }

        @Test
        @DisplayName("when datasets have experiments linked to them, then return datasets with experiment summary")
        void getDatasets__whenDatasetsHaveExperimentsLinkedToThem__thenReturnDatasetsWithExperimentSummary() {

            var workspaceName = UUID.randomUUID().toString();
            var workspaceId = UUID.randomUUID().toString();
            var apiKey = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            List<Dataset> datasets = buildDatasets();

            datasets.forEach(dataset -> createAndAssert(dataset, apiKey, workspaceName));

            AtomicInteger index = new AtomicInteger();

            var experiments = experimentResourceClient.generateExperimentList()
                    .stream()
                    .flatMap(experiment -> Stream.of(experiment.toBuilder()
                            .datasetName(datasets.get(index.getAndIncrement()).name())
                            .datasetId(null)
                            .build()))
                    .toList();

            experiments.forEach(experiment -> createAndAssert(experiment, apiKey, workspaceName));

            index.set(0);

            var datasetItems = PodamFactoryUtils.manufacturePojoList(factory, DatasetItem.class);

            datasetItems.forEach(datasetItem -> putAndAssert(
                    DatasetItemBatch.builder()
                            .datasetId(datasets.get(index.getAndIncrement()).id())
                            .items(List.of(datasetItem))
                            .build(),
                    workspaceName, apiKey));

            // Creating two traces with input, output and scores
            var traces = PodamFactoryUtils.manufacturePojoList(factory, Trace.class);

            traces.forEach(trace -> createTrace(trace, apiKey, workspaceName));

            index.set(0);

            // Creating 5 scores peach each of the two traces above
            var scores = PodamFactoryUtils.manufacturePojoList(factory, FeedbackScoreBatchItem.class)
                    .stream()
                    .map(feedbackScoreBatchItem -> feedbackScoreBatchItem.toBuilder()
                            .id(traces.get(index.get()).id())
                            .projectName(traces.get(index.getAndIncrement()).projectName())
                            .build())
                    .toList();

            var traceIdToScoresMap = scores.stream()
                    .collect(groupingBy(FeedbackScoreItem::id));

            // When storing the scores in batch, adding some more unrelated random ones
            var feedbackScoreBatch = factory.manufacturePojo(FeedbackScoreBatch.class);
            feedbackScoreBatch = feedbackScoreBatch.toBuilder()
                    .scores(Stream.concat(
                            feedbackScoreBatch.scores().stream(),
                            traceIdToScoresMap.values().stream().flatMap(List::stream))
                            .toList())
                    .build();

            createScoreAndAssert(feedbackScoreBatch, apiKey, workspaceName);

            index.set(0);

            var experimentItems = IntStream.range(0, 5)
                    .mapToObj(i -> factory.manufacturePojo(ExperimentItem.class).toBuilder()
                            .datasetItemId(datasetItems.get(index.get()).id())
                            .experimentId(experiments.get(index.get()).id())
                            .traceId(traces.get(index.get()).id())
                            .feedbackScores(traceIdToScoresMap.get(traces.get(index.getAndIncrement()).id()).stream()
                                    .map(FeedbackScoreMapper.INSTANCE::toFeedbackScore)
                                    .toList())
                            .build())
                    .collect(toSet());

            var experimentItemsBatch = factory.manufacturePojo(ExperimentItemsBatch.class).toBuilder()
                    .experimentItems(experimentItems)
                    .build();
            Instant beforeCreateExperimentItems = Instant.now();

            createAndAssert(experimentItemsBatch, apiKey, workspaceName);

            var actualResponse = client.target(BASE_RESOURCE_URI.formatted(baseURI))
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, apiKey)
                    .header(WORKSPACE_HEADER, workspaceName)
                    .get();

            var actualEntity = actualResponse.readEntity(Dataset.DatasetPage.class);

            assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(200);

            assertThat(actualEntity.content()).hasSize(datasets.size());
            assertThat(actualEntity.total()).isEqualTo(datasets.size());
            assertThat(actualEntity.page()).isEqualTo(1);
            assertThat(actualEntity.size()).isEqualTo(datasets.size());

            for (int i = 0; i < actualEntity.content().size(); i++) {
                var dataset = actualEntity.content().get(i);

                assertThat(dataset.experimentCount()).isEqualTo(1);
                assertThat(dataset.datasetItemsCount()).isEqualTo(1);
                assertThat(dataset.mostRecentExperimentAt()).isAfter(beforeCreateExperimentItems);
            }
        }

        @Test
        @DisplayName("when searching by dataset with experiments only but no experiment found, then return empty page")
        void getDatasets__whenSearchingByDatasetWithExperimentsOnlyButNoExperimentFound__thenReturnEmptyPage() {

            var workspaceName = UUID.randomUUID().toString();
            var workspaceId = UUID.randomUUID().toString();
            var apiKey = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            List<Dataset> datasets = buildDatasets();

            datasets.forEach(dataset -> createAndAssert(dataset, apiKey, workspaceName));

            var actualResponse = client.target(BASE_RESOURCE_URI.formatted(baseURI))
                    .queryParam("with_experiments_only", true)
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, apiKey)
                    .header(WORKSPACE_HEADER, workspaceName)
                    .get();

            var actualEntity = actualResponse.readEntity(Dataset.DatasetPage.class);

            findAndAssertPage(actualEntity, workspaceName, apiKey, 0, 0, 1, List.of());
        }

        @ParameterizedTest
        @MethodSource
        @DisplayName("when searching by dataset with experiments only and result having {} datasets, then return page")
        void getDatasets__whenSearchingByDatasetWithExperimentsOnlyAndResultHavingXDatasets__thenReturnPage(
                int datasetCount) {

            var workspaceName = UUID.randomUUID().toString();
            var workspaceId = UUID.randomUUID().toString();
            var apiKey = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            List<Dataset> expectedDatasets = IntStream.range(0, datasetCount)
                    .parallel()
                    .mapToObj(i -> createDatasetWithExperiment(apiKey, workspaceName, null))
                    .sorted(Comparator.comparing(Dataset::id))
                    .toList();

            var actualResponse = client.target(BASE_RESOURCE_URI.formatted(baseURI))
                    .queryParam("size", expectedDatasets.size())
                    .queryParam("with_experiments_only", true)
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, apiKey)
                    .header(WORKSPACE_HEADER, workspaceName)
                    .get();

            var actualEntity = actualResponse.readEntity(Dataset.DatasetPage.class);

            findAndAssertPage(actualEntity, workspaceName, apiKey, expectedDatasets.size(), expectedDatasets.size(), 1,
                    expectedDatasets.reversed());
        }

        Stream<Arguments> getDatasets__whenSearchingByDatasetWithExperimentsOnlyAndResultHavingXDatasets__thenReturnPage() {
            return Stream.of(
                    arguments(10),
                    arguments(100),
                    arguments(110));
        }

        @Test
        @DisplayName("when searching by dataset with optimizations only and result having {} datasets, then return page")
        void getDatasets__whenSearchingByDatasetWithOptimizationsOnlyAndResultHavingXDatasets__thenReturnPage() {

            var workspaceName = UUID.randomUUID().toString();
            var workspaceId = UUID.randomUUID().toString();
            var apiKey = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            List<Dataset> expectedDatasets = IntStream.range(0, 10)
                    .parallel()
                    .mapToObj(i -> createDatasetWithOptimization(apiKey, workspaceName))
                    .sorted(Comparator.comparing(Dataset::id))
                    .toList();

            Awaitility.await()
                    .atMost(Duration.ofSeconds(10))
                    .untilAsserted(() -> {
                        var actualResponse = client.target(BASE_RESOURCE_URI.formatted(baseURI))
                                .queryParam("size", expectedDatasets.size())
                                .queryParam("with_optimizations_only", true)
                                .request()
                                .header(HttpHeaders.AUTHORIZATION, apiKey)
                                .header(WORKSPACE_HEADER, workspaceName)
                                .get();

                        var actualEntity = actualResponse.readEntity(Dataset.DatasetPage.class);

                        findAndAssertPage(actualEntity, workspaceName, apiKey, expectedDatasets.size(),
                                expectedDatasets.size(), 1,
                                expectedDatasets.reversed());
                    });

        }

        @ParameterizedTest
        @MethodSource
        @DisplayName("when searching by dataset with experiments only, name {}, and result having {} datasets, then return page")
        void getDatasets__whenSearchingByDatasetWithExperimentsOnlyAndNameXAndResultHavingXDatasets__thenReturnPage(
                String datasetNamePrefix, int datasetCount, int expectedMatchCount) {

            var workspaceName = UUID.randomUUID().toString();
            var workspaceId = UUID.randomUUID().toString();
            var apiKey = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            int unexpectedDatasetCount = datasetCount - expectedMatchCount;

            IntStream.range(0, unexpectedDatasetCount)
                    .parallel()
                    .mapToObj(i -> createDatasetWithExperiment(apiKey, workspaceName, null))
                    .sorted(Comparator.comparing(Dataset::id))
                    .toList();

            List<Dataset> expectedMatchedDatasets = IntStream.range(0, expectedMatchCount)
                    .parallel()
                    .mapToObj(i -> createDatasetWithExperiment(apiKey, workspaceName, datasetNamePrefix))
                    .sorted(Comparator.comparing(Dataset::id))
                    .toList();

            Awaitility.await()
                    .atMost(Duration.ofSeconds(10))
                    .untilAsserted(() -> {
                        var actualResponse = client.target(BASE_RESOURCE_URI.formatted(baseURI))
                                .queryParam("size", expectedMatchedDatasets.size())
                                .queryParam("with_experiments_only", true)
                                .queryParam("name", datasetNamePrefix)
                                .request()
                                .header(HttpHeaders.AUTHORIZATION, apiKey)
                                .header(WORKSPACE_HEADER, workspaceName)
                                .get();

                        var actualEntity = actualResponse.readEntity(Dataset.DatasetPage.class);

                        findAndAssertPage(actualEntity, workspaceName, apiKey, expectedMatchedDatasets.size(),
                                expectedMatchedDatasets.size(),
                                1,
                                expectedMatchedDatasets.reversed());
                    });
        }

        Stream<Arguments> getDatasets__whenSearchingByDatasetWithExperimentsOnlyAndNameXAndResultHavingXDatasets__thenReturnPage() {
            return Stream.of(
                    arguments(UUID.randomUUID().toString(), 10, 5),
                    arguments(UUID.randomUUID().toString(), 100, 50),
                    arguments(UUID.randomUUID().toString(), 110, 10));
        }

        private Dataset createDatasetWithExperiment(String apiKey, String workspaceName, String datasetNamePrefix) {
            var dataset = buildDataset().toBuilder()
                    .name(datasetNamePrefix == null
                            ? UUID.randomUUID().toString()
                            : datasetNamePrefix + " " + UUID.randomUUID())
                    .build();

            createAndAssert(dataset, apiKey, workspaceName);

            Experiment experiment = experimentResourceClient.createPartialExperiment()
                    .datasetName(dataset.name())
                    .type(null)
                    .build();

            createAndAssert(
                    experiment,
                    apiKey,
                    workspaceName);

            experiment = getExperiment(apiKey, workspaceName, experiment);

            return dataset.toBuilder()
                    .experimentCount(1L)
                    .lastCreatedExperimentAt(experiment.createdAt())
                    .mostRecentExperimentAt(experiment.createdAt())
                    .build();
        }

        private Dataset createDatasetWithOptimization(String apiKey, String workspaceName) {
            var dataset = buildDataset();
            createAndAssert(dataset, apiKey, workspaceName);

            var optimization = optimizationResourceClient.createPartialOptimization().datasetName(dataset.name())
                    .build();
            optimizationResourceClient.create(optimization, apiKey, workspaceName);

            return dataset.toBuilder()
                    .optimizationCount(1L)
                    .build();
        }

        @ParameterizedTest
        @MethodSource
        @DisplayName("when searching by prompt id and result having {} datasets linked to experiments with prompt id, then return page")
        void getDatasets__whenSearchingByPromptIdAndResultHavingXDatasetsLinkedToExperimentsWithPromptId__thenReturnPage(
                int datasetCount, int expectedMatchCount) {

            var workspaceName = UUID.randomUUID().toString();
            var workspaceId = UUID.randomUUID().toString();
            var apiKey = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            IntStream.range(0, datasetCount - expectedMatchCount)
                    .parallel()
                    .forEach(i -> createDatasetWithExperiment(apiKey, workspaceName, null));

            Prompt prompt = buildPrompt().toBuilder().latestVersion(null).build();

            PromptVersion promptVersion = promptResourceClient.createPromptVersion(prompt, apiKey, workspaceName);

            List<Dataset> expectedDatasets = IntStream.range(0, expectedMatchCount)
                    .parallel()
                    .mapToObj(i -> {
                        var dataset = buildDataset().toBuilder()
                                .name(UUID.randomUUID().toString())
                                .build();

                        createAndAssert(dataset, apiKey, workspaceName);

                        Experiment experiment = experimentResourceClient.createPartialExperiment()
                                .datasetName(dataset.name())
                                .type(null)
                                .promptVersion(
                                        Experiment.PromptVersionLink.builder()
                                                .promptId(promptVersion.promptId())
                                                .id(promptVersion.id())
                                                .commit(promptVersion.commit())
                                                .versionNumber(promptVersion.versionNumber())
                                                .build())
                                .build();

                        createAndAssert(
                                experiment,
                                apiKey,
                                workspaceName);

                        experiment = getExperiment(apiKey, workspaceName, experiment);

                        // Create trial experiment for the same dataset, should not be included in experiment count
                        Experiment trial = experimentResourceClient.createPartialExperiment()
                                .datasetName(dataset.name())
                                .type(ExperimentType.TRIAL)
                                .build();

                        createAndAssert(
                                trial,
                                apiKey,
                                workspaceName);

                        return dataset.toBuilder()
                                .experimentCount(1L)
                                .lastCreatedExperimentAt(experiment.createdAt())
                                .mostRecentExperimentAt(experiment.createdAt())
                                .build();
                    })
                    .sorted(Comparator.comparing(Dataset::id))
                    .toList();

            var actualEntity = datasetResourceClient.getDatasetPage(apiKey, workspaceName, expectedDatasets.size(),
                    promptVersion);

            findAndAssertPage(actualEntity, workspaceName, apiKey, expectedDatasets.size(), expectedDatasets.size(), 1,
                    expectedDatasets.reversed());
        }

        @ParameterizedTest
        @MethodSource("getDatasets__whenSearchingByPromptIdAndResultHavingXDatasetsLinkedToExperimentsWithPromptId__thenReturnPage")
        @DisplayName("when searching by prompt id and result having {} datasets linked to experiments with list of prompt ids, then return page")
        void getDatasets__whenSearchingByPromptIdAndResultHavingXDatasetsLinkedToExperimentsWithListOfPromptIds__thenReturnPage(
                int datasetCount, int expectedMatchCount) {

            var workspaceName = UUID.randomUUID().toString();
            var workspaceId = UUID.randomUUID().toString();
            var apiKey = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            IntStream.range(0, datasetCount - expectedMatchCount)
                    .parallel()
                    .forEach(i -> createDatasetWithExperiment(apiKey, workspaceName, null));

            Prompt prompt = buildPrompt().toBuilder().latestVersion(null).build();

            PromptVersion promptVersion = promptResourceClient.createPromptVersion(prompt, apiKey, workspaceName);

            List<Dataset> expectedDatasets = IntStream.range(0, expectedMatchCount)
                    .parallel()
                    .mapToObj(i -> {
                        var dataset = buildDataset().toBuilder()
                                .name(UUID.randomUUID().toString())
                                .build();

                        createAndAssert(dataset, apiKey, workspaceName);

                        Experiment experiment = experimentResourceClient.createPartialExperiment()
                                .datasetName(dataset.name())
                                .type(null)
                                .promptVersions(List.of(
                                        Experiment.PromptVersionLink.builder()
                                                .promptId(promptVersion.promptId())
                                                .id(promptVersion.id())
                                                .commit(promptVersion.commit())
                                                .build()))
                                .build();

                        createAndAssert(
                                experiment,
                                apiKey,
                                workspaceName);

                        experiment = getExperiment(apiKey, workspaceName, experiment);

                        return dataset.toBuilder()
                                .experimentCount(1L)
                                .lastCreatedExperimentAt(experiment.createdAt())
                                .mostRecentExperimentAt(experiment.createdAt())
                                .build();
                    })
                    .sorted(Comparator.comparing(Dataset::id))
                    .toList();

            var actualEntity = datasetResourceClient.getDatasetPage(apiKey, workspaceName, expectedDatasets.size(),
                    promptVersion);

            findAndAssertPage(actualEntity, workspaceName, apiKey, expectedDatasets.size(), expectedDatasets.size(), 1,
                    expectedDatasets.reversed());
        }

        Stream<Arguments> getDatasets__whenSearchingByPromptIdAndResultHavingXDatasetsLinkedToExperimentsWithPromptId__thenReturnPage() {
            return Stream.of(
                    arguments(10, 0),
                    arguments(10, 5));
        }

        Stream<Arguments> filterByType() {
            return Stream.of(
                    arguments(DatasetType.DATASET, "dataset"),
                    arguments(DatasetType.TEST_SUITE, "evaluation_suite"));
        }

        @Test
        @DisplayName("when no type filter, then return all datasets regardless of type")
        void getDatasets__whenNoTypeFilter__thenReturnAllDatasets() {
            String workspaceName = UUID.randomUUID().toString();
            String apiKey = UUID.randomUUID().toString();
            String workspaceId = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            var regularDataset = buildDataset().toBuilder()
                    .type(DatasetType.DATASET)
                    .build();
            var testSuite = buildDataset().toBuilder()
                    .type(DatasetType.TEST_SUITE)
                    .build();

            createAndAssert(regularDataset, apiKey, workspaceName);
            createAndAssert(testSuite, apiKey, workspaceName);

            var actualResponse = client.target(BASE_RESOURCE_URI.formatted(baseURI))
                    .queryParam("size", 100)
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, apiKey)
                    .header(WORKSPACE_HEADER, workspaceName)
                    .get();

            var actualEntity = actualResponse.readEntity(Dataset.DatasetPage.class);
            assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(200);

            findAndAssertPage(actualEntity, workspaceName, apiKey, 2, 2, 1, List.of(testSuite, regularDataset));
        }

        @ParameterizedTest
        @MethodSource("filterByType")
        @DisplayName("when filtering by type via generic filters, then return only datasets of that type")
        void getDatasets__whenFilteringByTypeViaGenericFilters__thenReturnOnlyMatchingType(DatasetType filterType,
                String queryValue) {
            String workspaceName = UUID.randomUUID().toString();
            String apiKey = UUID.randomUUID().toString();
            String workspaceId = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            var regularDataset = buildDataset().toBuilder()
                    .type(DatasetType.DATASET)
                    .build();
            var testSuite = buildDataset().toBuilder()
                    .type(DatasetType.TEST_SUITE)
                    .build();

            createAndAssert(regularDataset, apiKey, workspaceName);
            createAndAssert(testSuite, apiKey, workspaceName);

            var expected = filterType == DatasetType.DATASET ? regularDataset : testSuite;

            var typeFilter = DatasetFilter.builder()
                    .field(DatasetField.TYPE)
                    .operator(Operator.EQUAL)
                    .value(queryValue)
                    .build();

            var actualResponse = client.target(BASE_RESOURCE_URI.formatted(baseURI))
                    .queryParam("size", 100)
                    .queryParam("filters", toURLEncodedQueryParam(List.of(typeFilter)))
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, apiKey)
                    .header(WORKSPACE_HEADER, workspaceName)
                    .get();

            var actualEntity = actualResponse.readEntity(Dataset.DatasetPage.class);
            assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(200);

            findAndAssertPage(actualEntity, workspaceName, apiKey, 1, 1, 1, List.of(expected));
        }

        @Test
        @DisplayName("Find datasets passes required permissions to auth endpoint")
        void findDatasetsPassesRequiredPermissionsToAuthEndpoint() {
            String apiKey = UUID.randomUUID().toString();
            String workspaceName = "test-workspace-" + UUID.randomUUID();
            String workspaceId = UUID.randomUUID().toString();
            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            wireMock.server().resetRequests();
            datasetResourceClient.getDatasets(workspaceName, apiKey);

            wireMock.server().verify(
                    postRequestedFor(urlPathEqualTo("/opik/auth"))
                            .withRequestBody(matchingJsonPath("$.requiredPermissions[0]",
                                    equalTo(WorkspaceUserPermission.DATASET_VIEW.getValue()))));
        }
    }

    private Prompt buildPrompt() {
        return PromptResourceClient.buildPrompt(factory);
    }

    private List<Dataset> buildDatasets() {
        return DatasetResourceClient.buildDatasetList(factory);
    }

    private Experiment getExperiment(String apiKey, String workspaceName, Experiment experiment) {

        try (var actualResponse = client.target(EXPERIMENT_RESOURCE_URI.formatted(baseURI))
                .path(experiment.id().toString())
                .request()
                .header(HttpHeaders.AUTHORIZATION, apiKey)
                .header(WORKSPACE_HEADER, workspaceName)
                .get()) {

            assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(200);
            assertThat(actualResponse.hasEntity()).isTrue();

            return actualResponse.readEntity(Experiment.class);
        }

    }

    /**
     * Datasets created without a project are created in the Default Project.
     */
    private List<Dataset> withDefaultProject(List<Dataset> expectedDatasets, String workspaceName, String apiKey) {
        if (expectedDatasets.stream().allMatch(dataset -> dataset.projectId() != null)) {
            return expectedDatasets;
        }
        var defaultProjectId = projectResourceClient.getByName(DEFAULT_PROJECT, apiKey, workspaceName).id();
        return expectedDatasets.stream()
                .map(dataset -> dataset.projectId() == null
                        ? dataset.toBuilder().projectId(defaultProjectId).build()
                        : dataset)
                .toList();
    }

    private void findAndAssertPage(Dataset.DatasetPage actualEntity, String workspaceName, String apiKey,
            int expected, int total, int page, List<Dataset> expectedContent) {
        expectedContent = withDefaultProject(expectedContent, workspaceName, apiKey);
        assertThat(actualEntity.size()).isEqualTo(expected);
        assertThat(actualEntity.content()).hasSize(expected);
        assertThat(actualEntity.page()).isEqualTo(page);
        assertThat(actualEntity.total()).isEqualTo(total);

        assertThat(actualEntity.content())
                .usingRecursiveFieldByFieldElementComparatorIgnoringFields(DATASET_IGNORED_FIELDS)
                .isEqualTo(expectedContent);
    }

    @Nested
    @DisplayName("Update:")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class UpdateDataset {

        public Stream<Arguments> invalidDataset() {
            return Stream.of(
                    arguments(factory.manufacturePojo(DatasetUpdate.class).toBuilder().name(null).build(),
                            "name must not be blank"),
                    arguments(factory.manufacturePojo(DatasetUpdate.class).toBuilder().name("").build(),
                            "name must not be blank"),
                    arguments(
                            factory.manufacturePojo(DatasetUpdate.class).toBuilder().description("").build(),
                            "description must not be blank"),
                    arguments(
                            factory.manufacturePojo(DatasetUpdate.class).toBuilder().description("a".repeat(256))
                                    .build(),
                            "description cannot exceed 255 characters"));
        }

        @ParameterizedTest
        @MethodSource
        @DisplayName("Success")
        void updateDataset(DatasetUpdate datasetUpdate) {
            var dataset = buildDataset().toBuilder()
                    .id(null)
                    .build();

            var id = createAndAssert(dataset);

            try (var actualResponse = client.target(BASE_RESOURCE_URI.formatted(baseURI))
                    .path(id.toString())
                    .request()
                    .accept(MediaType.APPLICATION_JSON_TYPE)
                    .header(HttpHeaders.AUTHORIZATION, API_KEY)
                    .header(WORKSPACE_HEADER, TEST_WORKSPACE)
                    .put(Entity.entity(datasetUpdate, MediaType.APPLICATION_JSON_TYPE))) {

                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(204);
                assertThat(actualResponse.hasEntity()).isFalse();
            }

            var expectedTags = datasetUpdate.tags() == null
                    ? dataset.tags() // if null, keep previous tags
                    : (datasetUpdate.tags().isEmpty() ? null : datasetUpdate.tags()); // if empty, clears tags
            var expectedDataset = dataset.toBuilder()
                    .name(datasetUpdate.name())
                    .description(datasetUpdate.description())
                    .visibility(datasetUpdate.visibility())
                    .tags(expectedTags)
                    .build();

            getAndAssertEquals(id, expectedDataset, TEST_WORKSPACE, API_KEY);
        }

        Stream<Arguments> updateDataset() {
            return Stream.of(
                    arguments(factory.manufacturePojo(DatasetUpdate.class)),
                    arguments(factory.manufacturePojo(DatasetUpdate.class).toBuilder().tags(Set.of()).build()),
                    arguments(factory.manufacturePojo(DatasetUpdate.class).toBuilder().tags(null).build()));
        }

        @Test
        @DisplayName("when dataset not found, then return 404")
        void updateDataset__whenDatasetNotFound__thenReturn404() {
            var datasetUpdate = factory.manufacturePojo(DatasetUpdate.class);
            var id = UUID.randomUUID().toString();

            try (var actualResponse = client.target(BASE_RESOURCE_URI.formatted(baseURI))
                    .path(id)
                    .request()
                    .accept(MediaType.APPLICATION_JSON_TYPE)
                    .header(HttpHeaders.AUTHORIZATION, API_KEY)
                    .header(WORKSPACE_HEADER, TEST_WORKSPACE)
                    .put(Entity.entity(datasetUpdate, MediaType.APPLICATION_JSON_TYPE))) {

                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(404);
                assertThat(actualResponse.hasEntity()).isTrue();
                assertThat(actualResponse.readEntity(ErrorMessage.class).errors()).contains("Dataset not found");
            }
        }

        @ParameterizedTest
        @MethodSource("invalidDataset")
        @DisplayName("when updating request is not valid, then return 422")
        void updateDataset__whenUpdatingRequestIsNotValid__thenReturn422(DatasetUpdate datasetUpdate,
                String errorMessage) {
            var id = buildDataset().id();

            try (var actualResponse = client.target(BASE_RESOURCE_URI.formatted(baseURI))
                    .path(id.toString())
                    .request()
                    .accept(MediaType.APPLICATION_JSON_TYPE)
                    .header(HttpHeaders.AUTHORIZATION, API_KEY)
                    .header(WORKSPACE_HEADER, TEST_WORKSPACE)
                    .put(Entity.entity(datasetUpdate, MediaType.APPLICATION_JSON_TYPE))) {

                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(422);
                assertThat(actualResponse.hasEntity()).isTrue();
                assertThat(actualResponse.readEntity(ErrorMessage.class).errors()).contains(errorMessage);
            }

        }

        @Test
        @DisplayName("when updating only name, then update only name")
        void updateDataset__whenUpdatingOnlyName__thenUpdateOnlyName() {
            var dataset = buildDataset().toBuilder()
                    .id(null)
                    .build();

            var id = createAndAssert(dataset);

            var datasetUpdate = factory.manufacturePojo(DatasetUpdate.class)
                    .toBuilder()
                    .description(null)
                    .visibility(null)
                    .tags(null)
                    .build();

            try (var actualResponse = client.target(BASE_RESOURCE_URI.formatted(baseURI))
                    .path(id.toString())
                    .request()
                    .accept(MediaType.APPLICATION_JSON_TYPE)
                    .header(HttpHeaders.AUTHORIZATION, API_KEY)
                    .header(WORKSPACE_HEADER, TEST_WORKSPACE)
                    .put(Entity.entity(datasetUpdate, MediaType.APPLICATION_JSON_TYPE))) {

                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(204);
                assertThat(actualResponse.hasEntity()).isFalse();
            }

            var expectedDataset = dataset.toBuilder().name(datasetUpdate.name())
                    .description(datasetUpdate.description()).build();
            getAndAssertEquals(id, expectedDataset, TEST_WORKSPACE, API_KEY);
        }
    }

    @Nested
    @DisplayName("Delete:")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class DeleteDataset {

        @Test
        @DisplayName("Success")
        void deleteDataset() {

            var dataset = buildDataset().toBuilder()
                    .id(null)
                    .build();

            var id = createAndAssert(dataset);

            try (var actualResponse = client.target(BASE_RESOURCE_URI.formatted(baseURI))
                    .path(id.toString())
                    .request()
                    .accept(MediaType.APPLICATION_JSON_TYPE)
                    .header(HttpHeaders.AUTHORIZATION, API_KEY)
                    .header(WORKSPACE_HEADER, TEST_WORKSPACE)
                    .delete()) {

                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(204);
                assertThat(actualResponse.hasEntity()).isFalse();
            }

            var actualResponse = client.target(BASE_RESOURCE_URI.formatted(baseURI))
                    .path(id.toString())
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, API_KEY)
                    .header(WORKSPACE_HEADER, TEST_WORKSPACE)
                    .get();

            assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(404);
            assertThat(actualResponse.hasEntity()).isTrue();
            assertThat(actualResponse.readEntity(ErrorMessage.class).errors()).contains("Dataset not found");
        }

        @Test
        @DisplayName("delete batch datasets")
        void deleteDatasetsBatch() {
            var apiKey = UUID.randomUUID().toString();
            var workspaceName = UUID.randomUUID().toString();
            var workspaceId = UUID.randomUUID().toString();
            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            var ids = buildDatasets().stream()
                    .map(dataset -> createAndAssert(dataset, apiKey, workspaceName)).toList();
            var idsToDelete = ids.subList(0, 3);
            var notDeletedIds = ids.subList(3, ids.size());

            try (var actualResponse = client.target(BASE_RESOURCE_URI.formatted(baseURI))
                    .path("delete-batch")
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, apiKey)
                    .header(WORKSPACE_HEADER, workspaceName)
                    .post(Entity.json(new BatchDelete(new HashSet<>(idsToDelete))))) {

                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_NO_CONTENT);
                assertThat(actualResponse.hasEntity()).isFalse();
            }

            var actualResponse = client.target(BASE_RESOURCE_URI.formatted(baseURI))
                    .queryParam("size", ids.size())
                    .queryParam("page", 1)
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, apiKey)
                    .header(WORKSPACE_HEADER, workspaceName)
                    .get();

            var actualEntity = actualResponse.readEntity(Dataset.DatasetPage.class);

            assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_OK);
            assertThat(actualEntity.size()).isEqualTo(notDeletedIds.size());
            assertThat(actualEntity.content().stream().map(Dataset::id).toList())
                    .usingRecursiveComparison()
                    .ignoringCollectionOrder()
                    .isEqualTo(notDeletedIds);
        }

        @Test
        @DisplayName("when dataset does not exists, then return no content")
        void deleteDataset__whenDatasetDoesNotExists__thenReturnNoContent() {
            var id = UUID.randomUUID().toString();

            try (var actualResponse = client.target(BASE_RESOURCE_URI.formatted(baseURI))
                    .path(id)
                    .request()
                    .accept(MediaType.APPLICATION_JSON_TYPE)
                    .header(HttpHeaders.AUTHORIZATION, API_KEY)
                    .header(WORKSPACE_HEADER, TEST_WORKSPACE)
                    .delete()) {

                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(204);
                assertThat(actualResponse.hasEntity()).isFalse();
            }
        }

        @Test
        @DisplayName("when deleting by dataset name, then return no content")
        void deleteDataset__whenDeletingByDatasetName__thenReturnNoContent() {
            var dataset = buildDataset();

            var id = createAndAssert(dataset);

            try (var actualResponse = client.target(BASE_RESOURCE_URI.formatted(baseURI))
                    .path("delete")
                    .request()
                    .accept(MediaType.APPLICATION_JSON_TYPE)
                    .header(HttpHeaders.AUTHORIZATION, API_KEY)
                    .header(WORKSPACE_HEADER, TEST_WORKSPACE)
                    .post(Entity.json(DatasetIdentifier.builder().datasetName(dataset.name()).build()))) {

                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(204);
                assertThat(actualResponse.hasEntity()).isFalse();
            }

            var actualResponse = client.target(BASE_RESOURCE_URI.formatted(baseURI))
                    .path(id.toString())
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, API_KEY)
                    .header(WORKSPACE_HEADER, TEST_WORKSPACE)
                    .get();

            assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(404);
            assertThat(actualResponse.hasEntity()).isTrue();
            assertThat(actualResponse.readEntity(ErrorMessage.class).errors()).contains("Dataset not found");
        }

        @Test
        @DisplayName("when deleting by dataset name and dataset does not exist, then return no content")
        void deleteDataset__whenDeletingByDatasetNameAndDatasetDoesNotExist__thenReturnNotFound() {
            var dataset = buildDataset();

            try (var actualResponse = client.target(BASE_RESOURCE_URI.formatted(baseURI))
                    .path("delete")
                    .request()
                    .accept(MediaType.APPLICATION_JSON_TYPE)
                    .header(HttpHeaders.AUTHORIZATION, API_KEY)
                    .header(WORKSPACE_HEADER, TEST_WORKSPACE)
                    .post(Entity.json(DatasetIdentifier.builder().datasetName(dataset.name()).build()))) {

                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(404);
                assertThat(actualResponse.hasEntity()).isTrue();
            }

        }

        @ParameterizedTest
        @MethodSource
        @DisplayName("when deleting dataset should update optimization dataset_deleted")
        void deletingDataset__shouldUpdateOptimizationDatasetDeleted__thenReturnNotFound(
                Consumer<Dataset> datasetDeleteAction) {
            var dataset = buildDataset();
            createAndAssert(dataset);

            var optimizations = IntStream.range(0, 10)
                    .mapToObj(i -> {
                        var optimization = optimizationResourceClient.createPartialOptimization()
                                .datasetName(dataset.name())
                                .build();
                        var optimizationId = optimizationResourceClient.create(optimization, API_KEY, TEST_WORKSPACE);

                        return optimization.toBuilder().id(optimizationId).datasetName(null).build();
                    })
                    .toList();

            // Check that we do not have optimizations with deleted datasets
            var page = optimizationResourceClient.find(API_KEY, TEST_WORKSPACE, 1, optimizations.size(), null, null,
                    true, 200);
            assertThat(page.size()).isEqualTo(0);

            // Delete dataset
            datasetDeleteAction.accept(dataset);

            // Check that now we have one optimization with deleted datasets
            Awaitility.await()
                    .atMost(Duration.ofSeconds(10))
                    .untilAsserted(() -> {
                        var pageWithDeleted = optimizationResourceClient.find(API_KEY, TEST_WORKSPACE, 1,
                                optimizations.size(), null,
                                null, true, 200);
                        assertThat(pageWithDeleted.size()).isEqualTo(optimizations.size());

                        assertThat(pageWithDeleted.content())
                                .usingRecursiveComparison()
                                .ignoringFields(OPTIMIZATION_IGNORED_FIELDS)
                                .withComparatorForType(StatsUtils::bigDecimalComparator, BigDecimal.class)
                                .isEqualTo(optimizations.reversed());
                    });

            // Clean up
            optimizationResourceClient.delete(optimizations.stream().map(Optimization::id).collect(toSet()), API_KEY,
                    TEST_WORKSPACE);
        }

        private Stream<Consumer<Dataset>> deletingDataset__shouldUpdateOptimizationDatasetDeleted__thenReturnNotFound() {
            return Stream.of(
                    dataset -> datasetResourceClient.deleteDataset(dataset.id(), API_KEY, TEST_WORKSPACE),
                    dataset -> datasetResourceClient.deleteDatasetByName(dataset.name(), API_KEY, TEST_WORKSPACE),
                    dataset -> datasetResourceClient.deleteDatasetsBatch(Set.of(dataset.id()), API_KEY,
                            TEST_WORKSPACE));
        }
    }

    @Nested
    @DisplayName("Create dataset items:")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class CreateDatasetItems {

        @Test
        @DisplayName("Success")
        void createDatasetItem() {
            var item1 = DatasetResourceClient.buildDatasetItem(factory).toBuilder()
                    .id(null)
                    .build();

            var item2 = DatasetResourceClient.buildDatasetItem(factory).toBuilder()
                    .id(null)
                    .build();

            var batch = DatasetResourceClient.buildDatasetItemBatch(factory).toBuilder()
                    .items(List.of(item1, item2))
                    .datasetId(null)
                    .build();

            putAndAssert(batch, TEST_WORKSPACE, API_KEY);
        }

        @Test
        @DisplayName("when item id is null, then return no content and create item")
        void createDatasetItem__whenItemIdIsNull__thenReturnNoContentAndCreateItem() {
            var item = DatasetResourceClient.buildDatasetItem(factory);

            var batch = DatasetResourceClient.buildDatasetItemBatch(factory).toBuilder()
                    .items(List.of(item))
                    .datasetId(null)
                    .build();

            putAndAssert(batch, TEST_WORKSPACE, API_KEY);

            getItemAndAssert(item, TEST_WORKSPACE, API_KEY);
        }

        @ParameterizedTest
        @MethodSource("invalidDatasetItemBatches")
        @DisplayName("when dataset item batch is not valid, then return 422")
        void createDatasetItem__whenDatasetItemIsNotValid__thenReturn422(DatasetItemBatch batch, String errorMessage) {
            try (var actualResponse = client.target(BASE_RESOURCE_URI.formatted(baseURI))
                    .path("items")
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, API_KEY)
                    .header(WORKSPACE_HEADER, TEST_WORKSPACE)
                    .put(Entity.json(batch))) {

                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(422);
                assertThat(actualResponse.hasEntity()).isTrue();
                assertThat(actualResponse.readEntity(ErrorMessage.class).errors()).contains(errorMessage);
            }
        }

        public Stream<Arguments> invalidDatasetItemBatches() {
            return Stream.of(
                    arguments(
                            DatasetResourceClient.buildDatasetItemBatch(factory).toBuilder()
                                    .items(List.of()).build(),
                            "items size must be between 1 and 1000"),
                    arguments(DatasetResourceClient.buildDatasetItemBatch(factory).toBuilder()
                            .items(null).build(),
                            "items must not be null"),
                    arguments(DatasetResourceClient.buildDatasetItemBatch(factory).toBuilder()
                            .datasetName(null)
                            .datasetId(null)
                            .build(),
                            "The request body must provide either a dataset_name or a dataset_id"),
                    arguments(DatasetResourceClient.buildDatasetItemBatch(factory).toBuilder()
                            .datasetName("")
                            .datasetId(null)
                            .build(),
                            "datasetName must not be blank"),
                    arguments(DatasetResourceClient.buildDatasetItemBatch(factory).toBuilder()
                            .datasetId(null)
                            .items(IntStream.range(0, 1001)
                                    .mapToObj(i -> DatasetResourceClient.buildDatasetItem(factory))
                                    .toList())
                            .build(),
                            "items size must be between 1 and 1000"));
        }

        @Test
        @DisplayName("when dataset id not found, then return 404")
        void createDatasetItem__whenDatasetIdNotFound__thenReturn404() {

            var batch = DatasetResourceClient.buildDatasetItemBatch(factory);

            try (var actualResponse = client.target(BASE_RESOURCE_URI.formatted(baseURI))
                    .path("items")
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, API_KEY)
                    .header(WORKSPACE_HEADER, TEST_WORKSPACE)
                    .put(Entity.entity(batch, MediaType.APPLICATION_JSON_TYPE))) {

                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(404);
                assertThat(actualResponse.hasEntity()).isTrue();
                assertThat(actualResponse.readEntity(ErrorMessage.class).errors()).contains("Dataset not found");
            }
        }

        @Test
        @DisplayName("when dataset item id not valid, then return bad request")
        void createDatasetItem__whenDatasetItemIdIsNotValid__thenReturnBadRequest() {

            var item = DatasetResourceClient.buildDatasetItem(factory).toBuilder()
                    .id(UUID.randomUUID())
                    .build();

            var batch = DatasetResourceClient.buildDatasetItemBatch(factory).toBuilder()
                    .items(List.of(item))
                    .datasetId(null)
                    .build();

            try (var actualResponse = client.target(BASE_RESOURCE_URI.formatted(baseURI))
                    .path("items")
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, API_KEY)
                    .header(WORKSPACE_HEADER, TEST_WORKSPACE)
                    .put(Entity.json(batch))) {

                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(400);
                assertThat(actualResponse.hasEntity()).isTrue();
                assertThat(actualResponse.readEntity(io.dropwizard.jersey.errors.ErrorMessage.class).getDetails())
                        .isEqualTo("dataset_item id must be a version 7 UUID");
            }
        }

        @Test
        @DisplayName("when dataset item already exists, then return no content and update item")
        void createDatasetItem__whenDatasetItemAlreadyExists__thenReturnNoContentAndUpdateItem() {
            var item = DatasetResourceClient.buildDatasetItem(factory);

            var batch = DatasetResourceClient.buildDatasetItemBatch(factory).toBuilder()
                    .items(List.of(item))
                    .datasetId(null)
                    .build();

            putAndAssert(batch, TEST_WORKSPACE, API_KEY);

            getItemAndAssert(item, TEST_WORKSPACE, API_KEY);

            var newItem = DatasetResourceClient.buildDatasetItem(factory)
                    .toBuilder()
                    .id(item.id())
                    .build();

            putAndAssert(batch.toBuilder()
                    .items(List.of(newItem))
                    .build(), TEST_WORKSPACE, API_KEY);

            getItemAndAssert(newItem, TEST_WORKSPACE, API_KEY);
        }

        @Test
        @DisplayName("when dataset item support null values for data fields, then return no content and create item")
        void createDatasetItem__whenDatasetItemSupportNullValuesForDataFields__thenReturnNoContentAndCreateItem() {
            var item = DatasetResourceClient.buildDatasetItem(factory).toBuilder()
                    .data(Map.of("test", NullNode.getInstance()))
                    .build();

            var batch = DatasetResourceClient.buildDatasetItemBatch(factory).toBuilder()
                    .items(List.of(item))
                    .datasetId(null)
                    .build();

            putAndAssert(batch, TEST_WORKSPACE, API_KEY);

            getItemAndAssert(item, TEST_WORKSPACE, API_KEY);
        }

        @ParameterizedTest
        @MethodSource("invalidDatasetItems")
        @DisplayName("when dataset item batch contains duplicate items, then return 422")
        void createDatasetItem__whenDatasetItemBatchContainsDuplicateItems__thenReturn422(DatasetItemBatch batch,
                String errorMessage) {

            try (var actualResponse = client.target(BASE_RESOURCE_URI.formatted(baseURI))
                    .path("items")
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, API_KEY)
                    .header(WORKSPACE_HEADER, TEST_WORKSPACE)
                    .put(Entity.entity(batch, MediaType.APPLICATION_JSON_TYPE))) {

                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(422);
                assertThat(actualResponse.hasEntity()).isTrue();
                assertThat(actualResponse.readEntity(ErrorMessage.class).errors()).contains(errorMessage);
            }
        }

        @Test
        @DisplayName("when dataset multiple items, then return no content and create items")
        void createDatasetItem__whenDatasetMultipleItems__thenReturnNoContentAndCreateItems() {
            var items = PodamFactoryUtils.manufacturePojoList(factory, DatasetItem.class);

            var batch = DatasetResourceClient.buildDatasetItemBatch(factory).toBuilder()
                    .items(items)
                    .datasetId(null)
                    .build();

            putAndAssert(batch, TEST_WORKSPACE, API_KEY);

            items.forEach(item -> DatasetsResourceTest.this.getItemAndAssert(item, TEST_WORKSPACE, API_KEY));
        }

        public Stream<Arguments> invalidDatasetItems() {
            return Stream.of(
                    arguments(DatasetResourceClient.buildDatasetItemBatch(factory).toBuilder()
                            .items(List.of(DatasetResourceClient.buildDatasetItem(factory).toBuilder()
                                    .data(null)
                                    .build()))
                            .build(),
                            "items[0].data must not be empty"),
                    arguments(DatasetResourceClient.buildDatasetItemBatch(factory).toBuilder()
                            .items(List.of(DatasetResourceClient.buildDatasetItem(factory).toBuilder()
                                    .data(Map.of())
                                    .build()))
                            .build(),
                            "items[0].data must not be empty"),
                    arguments(DatasetResourceClient.buildDatasetItemBatch(factory).toBuilder()
                            .items(List.of(DatasetResourceClient.buildDatasetItem(factory).toBuilder()
                                    .source(null)
                                    .build()))
                            .build(),
                            "items[0].source must not be null"),
                    arguments(DatasetResourceClient.buildDatasetItemBatch(factory).toBuilder()
                            .items(List.of(DatasetResourceClient.buildDatasetItem(factory).toBuilder()
                                    .source(DatasetItemSource.MANUAL)
                                    .spanId(factory.manufacturePojo(UUID.class))
                                    .traceId(null)
                                    .build()))
                            .build(),
                            "items[0].source when it is manual, span_id must be null"),
                    arguments(DatasetResourceClient.buildDatasetItemBatch(factory).toBuilder()
                            .items(List.of(DatasetResourceClient.buildDatasetItem(factory).toBuilder()
                                    .source(DatasetItemSource.MANUAL)
                                    .spanId(null)
                                    .traceId(factory.manufacturePojo(UUID.class))
                                    .build()))
                            .build(),
                            "items[0].source when it is manual, trace_id must be null"),
                    arguments(DatasetResourceClient.buildDatasetItemBatch(factory).toBuilder()
                            .items(List.of(DatasetResourceClient.buildDatasetItem(factory).toBuilder()
                                    .source(DatasetItemSource.SDK)
                                    .spanId(factory.manufacturePojo(UUID.class))
                                    .traceId(null)
                                    .build()))
                            .build(),
                            "items[0].source when it is sdk, span_id must be null"),
                    arguments(DatasetResourceClient.buildDatasetItemBatch(factory).toBuilder()
                            .items(List.of(DatasetResourceClient.buildDatasetItem(factory).toBuilder()
                                    .source(DatasetItemSource.SDK)
                                    .traceId(factory.manufacturePojo(UUID.class))
                                    .spanId(null)
                                    .build()))
                            .build(),
                            "items[0].source when it is sdk, trace_id must be null"),
                    arguments(DatasetResourceClient.buildDatasetItemBatch(factory).toBuilder()
                            .items(List.of(DatasetResourceClient.buildDatasetItem(factory).toBuilder()
                                    .source(DatasetItemSource.SPAN)
                                    .spanId(null)
                                    .traceId(factory.manufacturePojo(UUID.class))
                                    .build()))
                            .build(),
                            "items[0].source when it is span, span_id must not be null"),
                    arguments(DatasetResourceClient.buildDatasetItemBatch(factory).toBuilder()
                            .items(List.of(DatasetResourceClient.buildDatasetItem(factory).toBuilder()
                                    .source(DatasetItemSource.SPAN)
                                    .traceId(null)
                                    .spanId(factory.manufacturePojo(UUID.class))
                                    .build()))
                            .build(),
                            "items[0].source when it is span, trace_id must not be null"),
                    arguments(DatasetResourceClient.buildDatasetItemBatch(factory).toBuilder()
                            .items(List.of(DatasetResourceClient.buildDatasetItem(factory).toBuilder()
                                    .source(DatasetItemSource.TRACE)
                                    .spanId(factory.manufacturePojo(UUID.class))
                                    .traceId(factory.manufacturePojo(UUID.class))
                                    .build()))
                            .build(),
                            "items[0].source when it is trace, span_id must be null"),
                    arguments(DatasetResourceClient.buildDatasetItemBatch(factory).toBuilder()
                            .items(List.of(DatasetResourceClient.buildDatasetItem(factory).toBuilder()
                                    .source(DatasetItemSource.TRACE)
                                    .spanId(null)
                                    .traceId(null)
                                    .build()))
                            .build(),
                            "items[0].source when it is trace, trace_id must not be null"));
        }

        @Test
        @DisplayName("when dataset item batch has max size, then return no content and create")
        void createDatasetItem__whenDatasetItemBatchHasMaxSize__thenReturnNoContentAndCreate() {

            var dataset = buildDataset().toBuilder()
                    .id(null)
                    .build();

            UUID id = createAndAssert(dataset);

            var items = IntStream.range(0, 1000)
                    .mapToObj(__ -> DatasetResourceClient.buildDatasetItem(factory).toBuilder()
                            .experimentItems(null)
                            .createdAt(null)
                            .lastUpdatedAt(null)
                            .build())
                    .toList();

            var batch = DatasetResourceClient.buildDatasetItemBatch(factory).toBuilder()
                    .items(items)
                    .datasetId(id)
                    .datasetName(null)
                    .build();

            putAndAssert(batch, TEST_WORKSPACE, API_KEY);
        }

        @Test
        @DisplayName("when dataset item workspace and trace workspace does not match, then return conflict")
        void createDatasetItem__whenDatasetItemWorkspaceAndTraceWorkspaceDoesNotMatch__thenReturnConflict() {

            String workspaceName2 = UUID.randomUUID().toString();
            String workspaceId = UUID.randomUUID().toString();
            String apiKey = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName2, workspaceId);

            var dataset = buildDataset();

            var datasetId = createAndAssert(dataset, apiKey, workspaceName2);

            UUID traceId = createTrace(factory.manufacturePojo(Trace.class).toBuilder()
                    .projectName(UUID.randomUUID().toString())
                    .build(), API_KEY, TEST_WORKSPACE);

            var item = DatasetResourceClient.buildDatasetItem(factory).toBuilder()
                    .traceId(traceId)
                    .spanId(null)
                    .source(DatasetItemSource.TRACE)
                    .build();

            var batch = DatasetResourceClient.buildDatasetItemBatch(factory).toBuilder()
                    .items(List.of(item))
                    .datasetId(datasetId)
                    .build();

            try (var actualResponse = client.target(BASE_RESOURCE_URI.formatted(baseURI))
                    .path("items")
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, apiKey)
                    .header(WORKSPACE_HEADER, workspaceName2)
                    .put(Entity.entity(batch, MediaType.APPLICATION_JSON_TYPE))) {

                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(409);
                assertThat(actualResponse.hasEntity()).isTrue();
                assertThat(actualResponse.readEntity(ErrorMessage.class).errors()).contains(
                        "trace workspace and dataset item workspace does not match");
            }
        }

        @Test
        @DisplayName("when dataset item workspace and span workspace does not match, then return conflict")
        void createDatasetItem__whenDatasetItemWorkspaceAndSpanWorkspaceDoesNotMatch__thenReturnConflict() {

            String workspaceName1 = UUID.randomUUID().toString();
            String apiKey = UUID.randomUUID().toString();
            String workspaceId = UUID.randomUUID().toString();

            String projectName = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName1, workspaceId);

            var dataset = buildDataset();

            var datasetId = createAndAssert(dataset, apiKey, workspaceName1);

            UUID traceId = createTrace(factory.manufacturePojo(Trace.class).toBuilder()
                    .projectName(projectName)
                    .build(), apiKey, workspaceName1);

            UUID spanId = createSpan(factory.manufacturePojo(Span.class).toBuilder()
                    .projectName(projectName)
                    .build(), API_KEY, TEST_WORKSPACE);

            var item = DatasetResourceClient.buildDatasetItem(factory).toBuilder()
                    .spanId(spanId)
                    .traceId(traceId)
                    .source(DatasetItemSource.SPAN)
                    .build();

            var batch = DatasetResourceClient.buildDatasetItemBatch(factory).toBuilder()
                    .items(List.of(item))
                    .datasetId(datasetId)
                    .build();

            try (var actualResponse = client.target(BASE_RESOURCE_URI.formatted(baseURI))
                    .path("items")
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, apiKey)
                    .header(WORKSPACE_HEADER, workspaceName1)
                    .put(Entity.json(batch))) {

                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(409);
                assertThat(actualResponse.hasEntity()).isTrue();
                assertThat(actualResponse.readEntity(ErrorMessage.class).errors()).contains(
                        "span workspace and dataset item workspace does not match");
            }
        }
    }

    private UUID createTrace(Trace trace, String apiKey, String workspaceName) {
        return traceResourceClient.createTrace(trace, apiKey, workspaceName);
    }

    private UUID createSpan(Span span, String apiKey, String workspaceName) {
        return spanResourceClient.createSpan(span, apiKey, workspaceName);
    }

    @Nested
    @DisplayName("Get dataset items {id}:")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class GetDatasetItem {

        @Test
        @DisplayName("Success")
        void getDatasetItemById() {

            var item = DatasetResourceClient.buildDatasetItem(factory).toBuilder()
                    .build();

            var batch = DatasetResourceClient.buildDatasetItemBatch(factory).toBuilder()
                    .items(List.of(item))
                    .datasetId(null)
                    .build();

            putAndAssert(batch, TEST_WORKSPACE, API_KEY);

            getItemAndAssert(item, TEST_WORKSPACE, API_KEY);
        }

        @Test
        @DisplayName("when dataset item not found, then return 404")
        void getDatasetItemById__whenDatasetItemNotFound__thenReturn404() {
            String id = UUID.randomUUID().toString();

            var actualResponse = client.target(BASE_RESOURCE_URI.formatted(baseURI))
                    .path("items")
                    .path(id)
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, API_KEY)
                    .header(WORKSPACE_HEADER, TEST_WORKSPACE)
                    .get();

            assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(404);
            assertThat(actualResponse.hasEntity()).isTrue();
            assertThat(actualResponse.readEntity(ErrorMessage.class).errors()).contains("Dataset item not found");
        }

    }

    @Nested
    @DisplayName("Stream dataset items by {datasetId}:")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class StreamDatasetItems {

        @Test
        @DisplayName("when streaming dataset items, then return items sorted by created date")
        void streamDataItems__whenStreamingDatasetItems__thenReturnItemsSortedByCreatedDate() {

            var items = IntStream.range(0, 10)
                    .mapToObj(i -> DatasetResourceClient.buildDatasetItem(factory))
                    .toList();

            var batch = DatasetResourceClient.buildDatasetItemBatch(factory).toBuilder()
                    .items(items)
                    .datasetId(null)
                    .build();

            putAndAssert(batch, TEST_WORKSPACE, API_KEY);

            var streamRequest = DatasetItemStreamRequest.builder()
                    .datasetName(batch.datasetName())
                    .build();

            List<DatasetItem> actualItems = datasetResourceClient.streamDatasetItems(streamRequest, API_KEY,
                    TEST_WORKSPACE);

            assertPage(items.reversed(), actualItems);
        }

        @Test
        @DisplayName("when streaming dataset items with lastRetrievedId, then return items sorted by created date")
        void streamDataItems__whenStreamingDatasetItemsWithLastRetrievedId__thenReturnItemsSortedByCreatedDate() {

            var items = IntStream.range(0, 5)
                    .mapToObj(i -> DatasetResourceClient.buildDatasetItem(factory))
                    .toList();

            var batch = DatasetResourceClient.buildDatasetItemBatch(factory).toBuilder()
                    .items(items)
                    .datasetId(null)
                    .build();

            putAndAssert(batch, TEST_WORKSPACE, API_KEY);

            var streamRequest = DatasetItemStreamRequest.builder()
                    .datasetName(batch.datasetName())
                    .lastRetrievedId(items.reversed().get(1).id())
                    .build();

            List<DatasetItem> actualItems = datasetResourceClient.streamDatasetItems(streamRequest, API_KEY,
                    TEST_WORKSPACE);

            assertPage(items.reversed().subList(2, 5), actualItems);
        }

        private Stream<Arguments> singleFilterTestCases() {
            return Stream.of(
                    // Tag filter
                    Arguments.of(
                            "tag filter",
                            DatasetItemField.TAGS,
                            (BiFunction<String, String, List<DatasetItem>>) (searchKey, extraTag) -> List.of(
                                    createItemWithTags(Set.of(extraTag, searchKey)),
                                    createItemWithTags(Set.of(RandomStringUtils.insecure().nextAlphanumeric(5),
                                            searchKey))),
                            (Function<String, List<DatasetItem>>) searchKey -> List.of(
                                    createItemWithTags(
                                            Set.of(RandomStringUtils.insecure().nextAlphanumeric(5),
                                                    RandomStringUtils.insecure().nextAlphanumeric(5)))),
                            (Function<String, DatasetItemFilter>) searchKey -> new DatasetItemFilter(
                                    DatasetItemField.TAGS, Operator.CONTAINS, null, searchKey)),
                    // Data field filter
                    Arguments.of(
                            "data field filter",
                            DatasetItemField.DATA,
                            (BiFunction<String, String, List<DatasetItem>>) (searchKey, extraTag) -> List.of(
                                    createItemWithData(Map.of("query", new TextNode("search for " + searchKey))),
                                    createItemWithData(
                                            Map.of("query", new TextNode("another " + searchKey + " query")))),
                            (Function<String, List<DatasetItem>>) searchKey -> List.of(
                                    createItemWithData(Map.of("query", new TextNode("completely different")))),
                            (Function<String, DatasetItemFilter>) searchKey -> new DatasetItemFilter(
                                    DatasetItemField.DATA, Operator.CONTAINS, "query", searchKey)),
                    // Full data filter
                    Arguments.of(
                            "full data filter",
                            DatasetItemField.FULL_DATA,
                            (BiFunction<String, String, List<DatasetItem>>) (searchKey, extraTag) -> List.of(
                                    createItemWithData(Map.of(
                                            "query", new TextNode("search for " + searchKey),
                                            "type", new TextNode("question")))),
                            (Function<String, List<DatasetItem>>) searchKey -> List.of(
                                    createItemWithData(Map.of(
                                            "query", new TextNode("completely different"),
                                            "type", new TextNode("answer")))),
                            (Function<String, DatasetItemFilter>) searchKey -> new DatasetItemFilter(
                                    DatasetItemField.FULL_DATA, Operator.CONTAINS, null, searchKey)));
        }

        @ParameterizedTest(name = "when streaming dataset items with {0}, then return only matching items")
        @MethodSource("singleFilterTestCases")
        @DisplayName("Stream with single filter returns only matching items")
        void streamDataItemsWithSingleFilter(
                String filterDescription,
                DatasetItemField field,
                BiFunction<String, String, List<DatasetItem>> matchingItemsCreator,
                Function<String, List<DatasetItem>> nonMatchingItemsCreator,
                Function<String, DatasetItemFilter> filterCreator) {

            var searchKey = RandomStringUtils.secure().nextAlphabetic(8);
            var extraTag = RandomStringUtils.insecure().nextAlphanumeric(5);

            var matchingItems = matchingItemsCreator.apply(searchKey, extraTag);
            var nonMatchingItems = nonMatchingItemsCreator.apply(searchKey);

            var batch = createFilterTestBatch(matchingItems, nonMatchingItems);

            var filter = filterCreator.apply(searchKey);
            var streamRequest = DatasetItemStreamRequest.builder()
                    .datasetName(batch.datasetName())
                    .filters(JsonUtils.writeValueAsString(List.of(filter)))
                    .build();

            List<DatasetItem> actualItems = datasetResourceClient.streamDatasetItems(streamRequest, API_KEY,
                    TEST_WORKSPACE);

            assertThat(actualItems).hasSize(matchingItems.size());
            assertThat(actualItems).extracting(DatasetItem::id)
                    .containsExactlyInAnyOrderElementsOf(
                            matchingItems.stream().map(DatasetItem::id).toList());
        }

        @Test
        @DisplayName("when streaming dataset items with filter and lastRetrievedId, then return filtered items after cursor")
        void streamDataItems__whenStreamingWithFilterAndLastRetrievedId__thenReturnFilteredItemsAfterCursor() {
            // Create 5 items with includeTag
            var includeTag = RandomStringUtils.insecure().nextAlphanumeric(5);
            var excludeTag = RandomStringUtils.insecure().nextAlphanumeric(5);

            var items = IntStream.range(0, 5)
                    .mapToObj(i -> createItemWithTags(
                            Set.of(includeTag, RandomStringUtils.insecure().nextAlphanumeric(5))))
                    .toList();

            // Create 3 items without includeTag
            var excludedItems = IntStream.range(0, 3)
                    .mapToObj(i -> createItemWithTags(
                            Set.of(excludeTag, RandomStringUtils.insecure().nextAlphanumeric(5))))
                    .toList();

            var batch = createFilterTestBatch(items, excludedItems);

            // Filter by includeTag and use lastRetrievedId from second item (reversed order)
            var filter = new DatasetItemFilter(DatasetItemField.TAGS, Operator.CONTAINS, null, includeTag);
            var streamRequest = DatasetItemStreamRequest.builder()
                    .datasetName(batch.datasetName())
                    .filters(JsonUtils.writeValueAsString(List.of(filter)))
                    .lastRetrievedId(items.reversed().get(1).id())
                    .build();

            List<DatasetItem> actualItems = datasetResourceClient.streamDatasetItems(streamRequest, API_KEY,
                    TEST_WORKSPACE);

            // Should return only filtered items after the cursor (3 items)
            assertThat(actualItems).hasSize(3);
            assertThat(actualItems).extracting(DatasetItem::id)
                    .containsExactly(
                            items.reversed().get(2).id(),
                            items.reversed().get(3).id(),
                            items.reversed().get(4).id());
        }

        @Test
        @DisplayName("when streaming dataset items with filter matching no items, then return empty list")
        void streamDataItems__whenStreamingWithFilterMatchingNoItems__thenReturnEmptyList() {
            var tag1 = RandomStringUtils.insecure().nextAlphanumeric(5);
            var tag2 = RandomStringUtils.insecure().nextAlphanumeric(5);

            var items = IntStream.range(0, 3)
                    .mapToObj(i -> createItemWithTags(Set.of(tag1, tag2)))
                    .toList();

            var batch = createFilterTestBatch(List.of(), items);

            // Filter by non-existent tag
            var nonexistentTag = RandomStringUtils.insecure().nextAlphanumeric(5);
            var filter = new DatasetItemFilter(DatasetItemField.TAGS, Operator.CONTAINS, null, nonexistentTag);
            var streamRequest = DatasetItemStreamRequest.builder()
                    .datasetName(batch.datasetName())
                    .filters(JsonUtils.writeValueAsString(List.of(filter)))
                    .build();

            List<DatasetItem> actualItems = datasetResourceClient.streamDatasetItems(streamRequest, API_KEY,
                    TEST_WORKSPACE);

            assertThat(actualItems).isEmpty();
        }

        @Test
        @DisplayName("when streaming dataset items with multiple filters (AND logic), then return only items matching all filters")
        void streamDataItems__whenStreamingWithMultipleFilters__thenReturnItemsMatchingAllFilters() {
            // Create items with different tag combinations
            var tag1 = RandomStringUtils.insecure().nextAlphanumeric(5);
            var tag2 = RandomStringUtils.insecure().nextAlphanumeric(5);
            var tag3 = RandomStringUtils.insecure().nextAlphanumeric(5);
            var otherTag = RandomStringUtils.insecure().nextAlphanumeric(5);

            // Item 1: has both tag1 and tag2 - should be returned
            var item1 = createItemWithTagsAndNulls(Set.of(tag1, tag2));

            // Item 2: has both tag1 and tag2 - should be returned
            var item2 = createItemWithTagsAndNulls(Set.of(tag1, tag2, tag3));

            // Item 3: has only tag1 - should NOT be returned (missing tag2)
            var item3 = createItemWithTagsAndNulls(Set.of(tag1));

            // Item 4: has only tag2 - should NOT be returned (missing tag1)
            var item4 = createItemWithTagsAndNulls(Set.of(tag2));

            // Item 5: has neither tag - should NOT be returned
            var item5 = createItemWithTagsAndNulls(Set.of(otherTag));

            var batch = createFilterTestBatch(
                    List.of(item1, item2),
                    List.of(item3, item4, item5));

            // Create two filters - both must match (AND logic)
            var filter1 = new DatasetItemFilter(DatasetItemField.TAGS, Operator.CONTAINS, null, tag1);
            var filter2 = new DatasetItemFilter(DatasetItemField.TAGS, Operator.CONTAINS, null, tag2);

            var streamRequest = DatasetItemStreamRequest.builder()
                    .datasetName(batch.datasetName())
                    .filters(JsonUtils.writeValueAsString(List.of(filter1, filter2)))
                    .build();

            List<DatasetItem> actualItems = datasetResourceClient.streamDatasetItems(streamRequest, API_KEY,
                    TEST_WORKSPACE);

            // Should return only 2 items that have BOTH tag1 AND tag2
            assertThat(actualItems).hasSize(2);
            assertThat(actualItems).extracting(DatasetItem::id)
                    .containsExactlyInAnyOrder(item1.id(), item2.id());
            // Verify all returned items have both tags
            assertThat(actualItems).allSatisfy(item -> {
                assertThat(item.tags()).contains(tag1);
                assertThat(item.tags()).contains(tag2);
            });
        }

        @Test
        @DisplayName("when streaming dataset items with filter and steamLimit, then respect limit on filtered results")
        void streamDataItems__whenStreamingWithFilterAndSteamLimit__thenRespectLimitOnFilteredResults() {
            // Create 10 items with includeTag
            var includeTag = RandomStringUtils.insecure().nextAlphanumeric(5);
            var excludeTag = RandomStringUtils.insecure().nextAlphanumeric(5);

            var includedItems = IntStream.range(0, 10)
                    .mapToObj(i -> createItemWithTagsAndNulls(Set.of(includeTag)))
                    .toList();

            // Create 5 items without includeTag
            var excludedItems = IntStream.range(0, 5)
                    .mapToObj(i -> createItemWithTagsAndNulls(Set.of(excludeTag)))
                    .toList();

            var batch = createFilterTestBatch(includedItems, excludedItems);

            // Filter by includeTag with limit of 5
            var filter = new DatasetItemFilter(DatasetItemField.TAGS, Operator.CONTAINS, null, includeTag);
            var streamRequest = DatasetItemStreamRequest.builder()
                    .datasetName(batch.datasetName())
                    .filters(JsonUtils.writeValueAsString(List.of(filter)))
                    .steamLimit(5)
                    .build();

            List<DatasetItem> actualItems = datasetResourceClient.streamDatasetItems(streamRequest, API_KEY,
                    TEST_WORKSPACE);

            // Should return only 5 items (respecting steamLimit)
            assertThat(actualItems).hasSize(5);
            // All returned items should have includeTag
            assertThat(actualItems).allMatch(item -> item.tags().contains(includeTag));
        }

        @Test
        @DisplayName("when streaming has max steamLimit, then return items sorted by created date")
        void streamDataItems__whenStreamingHasMaxSize__thenReturnItemsSortedByCreatedDate() {

            // Create 3000 items total, but insert in batches of 1000 (max batch size)
            var allItems = IntStream.range(0, 3000)
                    .mapToObj(i -> DatasetResourceClient.buildDatasetItem(factory).toBuilder()
                            .experimentItems(null)
                            .createdAt(null)
                            .lastUpdatedAt(null)
                            .build())
                    .toList();

            String datasetName = UUID.randomUUID().toString();

            // Insert items in 3 batches of 1000 each
            for (int i = 0; i < 3; i++) {
                var batchItems = allItems.subList(i * 1000, (i + 1) * 1000);
                var batch = DatasetResourceClient.buildDatasetItemBatch(factory).toBuilder()
                        .datasetName(datasetName)
                        .items(batchItems)
                        .datasetId(null)
                        .batchGroupId(null)
                        .build();

                putAndAssert(batch, TEST_WORKSPACE, API_KEY);
            }

            List<DatasetItem> expectedFirstPage = allItems.reversed().subList(0, 2000);

            var streamRequest = DatasetItemStreamRequest.builder()
                    .datasetName(datasetName).build();

            List<DatasetItem> actualItems = datasetResourceClient.streamDatasetItems(streamRequest, API_KEY,
                    TEST_WORKSPACE);

            assertPage(expectedFirstPage, actualItems);

            streamRequest = DatasetItemStreamRequest.builder()
                    .datasetName(datasetName)
                    .lastRetrievedId(expectedFirstPage.get(1999).id())
                    .build();

            actualItems = datasetResourceClient.streamDatasetItems(streamRequest, API_KEY, TEST_WORKSPACE);

            assertPage(allItems.reversed().subList(2000, 3000), actualItems);
        }

        @Test
        @DisplayName("when streaming dataset items without filters, then return all items")
        void streamDataItems__whenStreamingWithoutFilters__thenReturnAllItems() {
            var items = IntStream.range(0, 5)
                    .mapToObj(i -> DatasetResourceClient.buildDatasetItem(factory))
                    .toList();

            var batch = DatasetResourceClient.buildDatasetItemBatch(factory).toBuilder()
                    .items(items)
                    .datasetId(null)
                    .build();

            putAndAssert(batch, TEST_WORKSPACE, API_KEY);

            // Request without filters (filters is null)
            var streamRequest = DatasetItemStreamRequest.builder()
                    .datasetName(batch.datasetName())
                    .build();

            List<DatasetItem> actualItems = datasetResourceClient.streamDatasetItems(streamRequest, API_KEY,
                    TEST_WORKSPACE);

            assertThat(actualItems).hasSize(items.size());
            assertPage(items.reversed(), actualItems);
        }

        @Test
        @DisplayName("when streaming dataset items with project_name filter, then return items")
        void streamDataItems__whenProjectNameFilter__thenReturnItems() {
            String apiKey = UUID.randomUUID().toString();
            String workspaceName = UUID.randomUUID().toString();
            String workspaceId = UUID.randomUUID().toString();
            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            String projectName = "project-" + UUID.randomUUID();
            var projectId = projectResourceClient.createProject(projectName, apiKey, workspaceName);

            var dataset = buildDataset().toBuilder().id(null).projectId(projectId).build();
            var datasetId = datasetResourceClient.createDataset(dataset, apiKey, workspaceName);

            var items = IntStream.range(0, 3)
                    .mapToObj(i -> DatasetResourceClient.buildDatasetItem(factory).toBuilder().id(null).build())
                    .toList();

            var batch = DatasetResourceClient.buildDatasetItemBatch(factory).toBuilder()
                    .items(items)
                    .datasetId(datasetId)
                    .datasetName(dataset.name())
                    .build();

            putAndAssert(batch, workspaceName, apiKey);

            var streamRequest = DatasetItemStreamRequest.builder()
                    .datasetName(dataset.name())
                    .projectName(projectName)
                    .build();

            List<DatasetItem> actualItems = datasetResourceClient.streamDatasetItems(streamRequest, apiKey,
                    workspaceName);

            assertThat(actualItems).hasSize(items.size());
        }

        @Test
        @DisplayName("when streaming dataset items with project_id filter, then return items")
        void streamDataItems__whenProjectIdFilter__thenReturnItems() {
            String apiKey = UUID.randomUUID().toString();
            String workspaceName = UUID.randomUUID().toString();
            String workspaceId = UUID.randomUUID().toString();
            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            String projectName = "project-" + UUID.randomUUID();
            var projectId = projectResourceClient.createProject(projectName, apiKey, workspaceName);

            var dataset = buildDataset().toBuilder().id(null).projectId(projectId).build();
            var datasetId = datasetResourceClient.createDataset(dataset, apiKey, workspaceName);

            var items = IntStream.range(0, 3)
                    .mapToObj(i -> DatasetResourceClient.buildDatasetItem(factory).toBuilder().id(null).build())
                    .toList();

            var batch = DatasetResourceClient.buildDatasetItemBatch(factory).toBuilder()
                    .items(items)
                    .datasetId(datasetId)
                    .datasetName(dataset.name())
                    .build();

            putAndAssert(batch, workspaceName, apiKey);

            var streamRequest = DatasetItemStreamRequest.builder()
                    .datasetName(dataset.name())
                    .projectId(projectId)
                    .build();

            List<DatasetItem> actualItems = datasetResourceClient.streamDatasetItems(streamRequest, apiKey,
                    workspaceName);

            assertThat(actualItems).hasSize(items.size());
        }

        @Test
        @DisplayName("when streaming dataset items with non-existing project_name, then return items without project scope")
        void streamDataItems__whenNonExistingProjectName__thenReturnItemsWithoutProjectScope() {
            var items = IntStream.range(0, 3)
                    .mapToObj(i -> DatasetResourceClient.buildDatasetItem(factory).toBuilder().id(null).build())
                    .toList();

            var batch = DatasetResourceClient.buildDatasetItemBatch(factory).toBuilder()
                    .items(items)
                    .datasetId(null)
                    .build();

            putAndAssert(batch, TEST_WORKSPACE, API_KEY);

            var streamRequest = DatasetItemStreamRequest.builder()
                    .datasetName(batch.datasetName())
                    .projectName("nonexistent-project-" + UUID.randomUUID())
                    .build();

            List<DatasetItem> actualItems = datasetResourceClient.streamDatasetItems(streamRequest, API_KEY,
                    TEST_WORKSPACE);

            assertThat(actualItems).hasSize(items.size());
        }

        @Test
        @DisplayName("when streaming dataset items with non-existing project_name, then return X-Opik-Deprecation header")
        void streamDataItems__whenNonExistingProjectName__thenReturnDeprecationHeader() {
            var batch = DatasetResourceClient.buildDatasetItemBatch(factory).toBuilder()
                    .items(List.of(DatasetResourceClient.buildDatasetItem(factory).toBuilder().id(null).build()))
                    .datasetId(null)
                    .build();

            putAndAssert(batch, TEST_WORKSPACE, API_KEY);

            var streamRequest = DatasetItemStreamRequest.builder()
                    .datasetName(batch.datasetName())
                    .projectName("nonexistent-project-" + UUID.randomUUID())
                    .build();

            try (var response = datasetResourceClient.callStreamDatasetItems(streamRequest, API_KEY, TEST_WORKSPACE)) {
                assertThat(response.getStatusInfo().getStatusCode()).isEqualTo(200);
                assertThat(response.getHeaderString(RequestContext.WORKSPACE_FALLBACK_HEADER))
                        .isEqualTo(RequestContext.WORKSPACE_FALLBACK_MESSAGE_TEMPLATE.formatted("Dataset",
                                batch.datasetName()));
            }
        }
    }

    private DatasetItem getItemAndAssert(DatasetItem expectedDatasetItem, String workspaceName, String apiKey) {
        var actualResponse = client.target(BASE_RESOURCE_URI.formatted(baseURI))
                .path("items")
                .path(expectedDatasetItem.id().toString())
                .request()
                .header(HttpHeaders.AUTHORIZATION, apiKey)
                .header(WORKSPACE_HEADER, workspaceName)
                .get();

        var actualEntity = actualResponse.readEntity(DatasetItem.class);
        assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(200);

        assertThat(actualEntity.id()).isEqualTo(expectedDatasetItem.id());
        assertDatasetItem(actualEntity, expectedDatasetItem);

        assertThat(actualEntity.createdAt()).isInThePast();
        assertThat(actualEntity.lastUpdatedAt()).isInThePast();

        return actualEntity;
    }

    /**
     * Fetches a dataset item by its stable dataset_item_id from the latest version.
     * This is necessary when dataset versioning is enabled, as the version-specific id
     * may return items from previous versions.
     */
    private DatasetItem getItemByStableId(UUID datasetId, UUID datasetItemId, String workspaceName, String apiKey) {
        var allItems = datasetResourceClient.getDatasetItems(datasetId, Map.of("size", 1000), apiKey, workspaceName);
        return allItems.content().stream()
                .filter(item -> item.datasetItemId().equals(datasetItemId))
                .findFirst()
                .orElseThrow(() -> new AssertionError(
                        "Dataset item not found with dataset_item_id: '%s'".formatted(datasetItemId)));
    }

    @Nested
    @DisplayName("Patch dataset item:")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class PatchDatasetItem {

        private Stream<Arguments> patchFieldScenarios() {
            return Stream.of(
                    // Test patching data field only
                    arguments("data field", (java.util.function.Function<DatasetItem, DatasetItem>) item -> {
                        var newData = Map.<String, JsonNode>of(
                                "updated_field", factory.manufacturePojo(JsonNode.class));
                        return DatasetItem.builder()
                                .data(newData)
                                .build();
                    }),
                    // Test patching source, traceId and spanId for SPAN source
                    arguments("source, traceId and spanId to SPAN",
                            (java.util.function.Function<DatasetItem, DatasetItem>) item -> DatasetItem
                                    .builder()
                                    .source(DatasetItemSource.SPAN)
                                    .traceId(GENERATOR.generate())
                                    .spanId(GENERATOR.generate())
                                    .build()),
                    // Test patching traceId only (keeping existing SPAN source and spanId)
                    arguments("traceId only",
                            (java.util.function.Function<DatasetItem, DatasetItem>) item -> DatasetItem
                                    .builder()
                                    .traceId(GENERATOR.generate())
                                    .build()),
                    // Test patching spanId only (keeping existing SPAN source and traceId)
                    arguments("spanId only", (java.util.function.Function<DatasetItem, DatasetItem>) item -> DatasetItem
                            .builder()
                            .spanId(GENERATOR.generate())
                            .build()));
        }

        @ParameterizedTest
        @MethodSource("patchFieldScenarios")
        @DisplayName("Success: patch different fields")
        void patchDatasetItem(String scenarioName, java.util.function.Function<DatasetItem, DatasetItem> patchBuilder) {
            // Create initial item with SPAN source
            var originalItem = DatasetResourceClient.buildDatasetItem(factory).toBuilder()
                    .source(DatasetItemSource.SPAN)
                    .traceId(GENERATOR.generate())
                    .spanId(GENERATOR.generate())
                    .tags(Set.of())
                    .build();

            var batch = DatasetResourceClient.buildDatasetItemBatch(factory).toBuilder()
                    .items(List.of(originalItem))
                    .datasetId(null)
                    .build();

            putAndAssert(batch, TEST_WORKSPACE, API_KEY);

            // Verify original item exists
            var retrievedOriginal = getItemAndAssert(originalItem, TEST_WORKSPACE, API_KEY);

            // Build patch with only the fields we want to update
            var patchItem = patchBuilder.apply(originalItem);

            // Apply patch
            datasetResourceClient.patchDatasetItem(originalItem.id(), patchItem, API_KEY, TEST_WORKSPACE);

            // Retrieve patched item
            var patchedItem = datasetResourceClient.getDatasetItem(originalItem.id(), API_KEY, TEST_WORKSPACE);

            // Verify patched fields were updated
            if (patchItem.data() != null) {
                assertThat(patchedItem.data()).isEqualTo(patchItem.data());
            } else {
                assertThat(patchedItem.data()).isEqualTo(retrievedOriginal.data());
            }

            if (patchItem.source() != null) {
                assertThat(patchedItem.source()).isEqualTo(patchItem.source());
            } else {
                assertThat(patchedItem.source()).isEqualTo(retrievedOriginal.source());
            }

            if (patchItem.traceId() != null) {
                assertThat(patchedItem.traceId()).isEqualTo(patchItem.traceId());
            } else {
                assertThat(patchedItem.traceId()).isEqualTo(retrievedOriginal.traceId());
            }

            if (patchItem.spanId() != null) {
                assertThat(patchedItem.spanId()).isEqualTo(patchItem.spanId());
            } else {
                assertThat(patchedItem.spanId()).isEqualTo(retrievedOriginal.spanId());
            }

            // Verify read-only fields remain unchanged
            assertThat(patchedItem.id()).isEqualTo(originalItem.id());
            assertThat(patchedItem.datasetId()).isEqualTo(retrievedOriginal.datasetId());
            assertThat(patchedItem.createdBy()).isEqualTo(retrievedOriginal.createdBy());
            // Note: createdAt and lastUpdatedAt will be updated by ClickHouse on INSERT
        }

        @Test
        @DisplayName("when dataset item not found, then return 404")
        void patchDatasetItem__whenDatasetItemNotFound__thenReturn404() {
            var itemId = GENERATOR.generate();
            var patchItem = DatasetItem.builder()
                    .data(Map.of("field", factory.manufacturePojo(JsonNode.class)))
                    .build();

            try (var actualResponse = datasetResourceClient.callPatchDatasetItem(itemId, patchItem, API_KEY,
                    TEST_WORKSPACE)) {

                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(404);
                assertThat(actualResponse.hasEntity()).isTrue();
                assertThat(actualResponse.readEntity(ErrorMessage.class).errors()).contains("Dataset item not found");
            }
        }

        @Test
        @DisplayName("Success: add tags to dataset item")
        void patchDatasetItem__whenAddingTags__thenSucceed() {
            // Create initial item without tags
            var originalItem = DatasetResourceClient.buildDatasetItem(factory).toBuilder()
                    .tags(Set.of())
                    .build();

            var batch = DatasetResourceClient.buildDatasetItemBatch(factory).toBuilder()
                    .items(List.of(originalItem))
                    .datasetId(null)
                    .build();

            putAndAssert(batch, TEST_WORKSPACE, API_KEY);

            // Verify original item has no tags
            var retrievedOriginal = datasetResourceClient.getDatasetItem(originalItem.id(), API_KEY, TEST_WORKSPACE);
            assertThat(retrievedOriginal.tags()).isEmpty();

            // Add tags via PATCH
            var tagsToAdd = Set.of("tag1", "tag2", "tag3");
            var patchItem = DatasetItem.builder()
                    .tags(tagsToAdd)
                    .build();

            datasetResourceClient.patchDatasetItem(originalItem.id(), patchItem, API_KEY, TEST_WORKSPACE);

            // Verify tags were added
            var patchedItem = datasetResourceClient.getDatasetItem(originalItem.id(), API_KEY, TEST_WORKSPACE);
            assertThat(patchedItem.tags()).containsExactlyInAnyOrderElementsOf(tagsToAdd);
        }

        @Test
        @DisplayName("Success: update tags on dataset item")
        void patchDatasetItem__whenUpdatingTags__thenSucceed() {
            // Create initial item with tags
            var initialTags = Set.of("tag1", "tag2");
            var originalItem = DatasetResourceClient.buildDatasetItem(factory).toBuilder()
                    .tags(initialTags)
                    .build();

            var batch = DatasetResourceClient.buildDatasetItemBatch(factory).toBuilder()
                    .items(List.of(originalItem))
                    .datasetId(null)
                    .build();

            putAndAssert(batch, TEST_WORKSPACE, API_KEY);

            // Verify original item has initial tags
            var retrievedOriginal = getItemAndAssert(originalItem, TEST_WORKSPACE, API_KEY);
            assertThat(retrievedOriginal.tags()).containsExactlyInAnyOrderElementsOf(initialTags);

            // Update tags via PATCH (add new tags)
            var updatedTags = Set.of("tag1", "tag2", "tag3", "tag4");
            var patchItem = DatasetItem.builder()
                    .tags(updatedTags)
                    .build();

            datasetResourceClient.patchDatasetItem(originalItem.id(), patchItem, API_KEY, TEST_WORKSPACE);

            // Verify tags were updated
            var patchedItem = datasetResourceClient.getDatasetItem(originalItem.id(), API_KEY, TEST_WORKSPACE);
            assertThat(patchedItem.tags()).containsExactlyInAnyOrderElementsOf(updatedTags);
        }

        @Test
        @DisplayName("Success: remove tags from dataset item")
        void patchDatasetItem__whenRemovingTags__thenSucceed() {
            // Create initial item with tags
            var initialTags = Set.of("tag1", "tag2", "tag3");
            var originalItem = DatasetResourceClient.buildDatasetItem(factory).toBuilder()
                    .tags(initialTags)
                    .build();

            var batch = DatasetResourceClient.buildDatasetItemBatch(factory).toBuilder()
                    .items(List.of(originalItem))
                    .datasetId(null)
                    .build();

            putAndAssert(batch, TEST_WORKSPACE, API_KEY);

            // Verify original item has initial tags
            var retrievedOriginal = getItemAndAssert(originalItem, TEST_WORKSPACE, API_KEY);
            assertThat(retrievedOriginal.tags()).containsExactlyInAnyOrderElementsOf(initialTags);

            // Remove some tags via PATCH
            var remainingTags = Set.of("tag1");
            var patchItem = DatasetItem.builder()
                    .tags(remainingTags)
                    .build();

            datasetResourceClient.patchDatasetItem(originalItem.id(), patchItem, API_KEY, TEST_WORKSPACE);

            // Verify tags were removed
            var patchedItem = datasetResourceClient.getDatasetItem(originalItem.id(), API_KEY, TEST_WORKSPACE);
            assertThat(patchedItem.tags()).containsExactlyInAnyOrderElementsOf(remainingTags);
        }

        @Test
        @DisplayName("Success: clear all tags from dataset item")
        void patchDatasetItem__whenClearingAllTags__thenSucceed() {
            // Create initial item with tags
            var initialTags = Set.of("tag1", "tag2", "tag3");
            var originalItem = DatasetResourceClient.buildDatasetItem(factory).toBuilder()
                    .tags(initialTags)
                    .build();

            var batch = DatasetResourceClient.buildDatasetItemBatch(factory).toBuilder()
                    .items(List.of(originalItem))
                    .datasetId(null)
                    .build();

            putAndAssert(batch, TEST_WORKSPACE, API_KEY);

            // Verify original item has initial tags
            var retrievedOriginal = getItemAndAssert(originalItem, TEST_WORKSPACE, API_KEY);
            assertThat(retrievedOriginal.tags()).containsExactlyInAnyOrderElementsOf(initialTags);

            // Clear all tags via PATCH
            var patchItem = DatasetItem.builder()
                    .tags(Set.of())
                    .build();

            datasetResourceClient.patchDatasetItem(originalItem.id(), patchItem, API_KEY, TEST_WORKSPACE);

            // Verify all tags were cleared
            var patchedItem = datasetResourceClient.getDatasetItem(originalItem.id(), API_KEY, TEST_WORKSPACE);
            assertThat(patchedItem.tags()).isEmpty();
        }
    }

    @Nested
    @DisplayName("Batch update dataset items:")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class BatchUpdateDatasetItems {

        @Test
        @DisplayName("Success: batch add tags with merge")
        void batchUpdateDatasetItems__whenAddingTagsWithMerge__thenSucceed() {
            // Create items with different initial tags
            var item1 = DatasetResourceClient.buildDatasetItem(factory).toBuilder()
                    .tags(Set.of("existing1"))
                    .build();
            var item2 = DatasetResourceClient.buildDatasetItem(factory).toBuilder()
                    .tags(Set.of("existing2"))
                    .build();
            var item3 = DatasetResourceClient.buildDatasetItem(factory).toBuilder()
                    .tags(Set.of())
                    .build();

            var batch = DatasetResourceClient.buildDatasetItemBatch(factory).toBuilder()
                    .items(List.of(item1, item2, item3))
                    .datasetId(null)
                    .build();

            putAndAssert(batch, TEST_WORKSPACE, API_KEY);

            // Verify initial state - fetch by stable ID
            var retrieved1 = datasetResourceClient.getDatasetItem(item1.id(), API_KEY, TEST_WORKSPACE);
            var retrieved2 = datasetResourceClient.getDatasetItem(item2.id(), API_KEY, TEST_WORKSPACE);
            var retrieved3 = datasetResourceClient.getDatasetItem(item3.id(), API_KEY, TEST_WORKSPACE);
            var datasetId = retrieved1.datasetId();
            assertThat(retrieved1.tags()).containsExactlyInAnyOrder("existing1");
            assertThat(retrieved2.tags()).containsExactlyInAnyOrder("existing2");
            assertThat(retrieved3.tags()).isEmpty();

            // Batch add tags with merge
            var batchUpdate = DatasetItemBatchUpdate.builder()
                    .ids(Set.of(item1.id(), item2.id(), item3.id()))
                    .update(DatasetItemUpdate.builder()
                            .tags(Set.of("newtag"))
                            .build())
                    .mergeTags(true)
                    .build();

            datasetResourceClient.batchUpdateDatasetItems(batchUpdate, API_KEY, TEST_WORKSPACE);

            // Verify tags were merged - fetch by stable dataset_item_id
            var updated1 = getItemByStableId(datasetId, retrieved1.datasetItemId(), TEST_WORKSPACE, API_KEY);
            var updated2 = getItemByStableId(datasetId, retrieved2.datasetItemId(), TEST_WORKSPACE, API_KEY);
            var updated3 = getItemByStableId(datasetId, retrieved3.datasetItemId(), TEST_WORKSPACE, API_KEY);
            assertThat(updated1.tags()).containsExactlyInAnyOrder("existing1", "newtag");
            assertThat(updated2.tags()).containsExactlyInAnyOrder("existing2", "newtag");
            assertThat(updated3.tags()).containsExactlyInAnyOrder("newtag");
        }

        @Test
        @DisplayName("Success: batch replace tags without merge")
        void batchUpdateDatasetItems__whenReplacingTagsWithoutMerge__thenSucceed() {
            // Create items with initial tags
            var item1 = DatasetResourceClient.buildDatasetItem(factory).toBuilder()
                    .tags(Set.of("old1", "old2"))
                    .build();
            var item2 = DatasetResourceClient.buildDatasetItem(factory).toBuilder()
                    .tags(Set.of("old3", "old4"))
                    .build();

            var batch = DatasetResourceClient.buildDatasetItemBatch(factory).toBuilder()
                    .items(List.of(item1, item2))
                    .datasetId(null)
                    .build();

            putAndAssert(batch, TEST_WORKSPACE, API_KEY);

            // Verify initial state
            var retrieved1 = datasetResourceClient.getDatasetItem(item1.id(), API_KEY, TEST_WORKSPACE);
            var retrieved2 = datasetResourceClient.getDatasetItem(item2.id(), API_KEY, TEST_WORKSPACE);
            var datasetId = retrieved1.datasetId();
            assertThat(retrieved1.tags()).containsExactlyInAnyOrder("old1", "old2");
            assertThat(retrieved2.tags()).containsExactlyInAnyOrder("old3", "old4");

            // Batch replace tags without merge
            var batchUpdate = DatasetItemBatchUpdate.builder()
                    .ids(Set.of(item1.id(), item2.id()))
                    .update(DatasetItemUpdate.builder()
                            .tags(Set.of("new1", "new2"))
                            .build())
                    .mergeTags(false)
                    .build();

            datasetResourceClient.batchUpdateDatasetItems(batchUpdate, API_KEY, TEST_WORKSPACE);

            // Verify tags were replaced - fetch by stable dataset_item_id
            var updated1 = getItemByStableId(datasetId, retrieved1.datasetItemId(), TEST_WORKSPACE, API_KEY);
            var updated2 = getItemByStableId(datasetId, retrieved2.datasetItemId(), TEST_WORKSPACE, API_KEY);
            assertThat(updated1.tags()).containsExactlyInAnyOrder("new1", "new2");
            assertThat(updated2.tags()).containsExactlyInAnyOrder("new1", "new2");
        }

        @Test
        @DisplayName("Error: batch update with empty ids")
        void batchUpdateDatasetItems__whenEmptyIds__thenBadRequest() {
            var batchUpdate = DatasetItemBatchUpdate.builder()
                    .ids(Set.of())
                    .update(DatasetItemUpdate.builder()
                            .tags(Set.of("tag"))
                            .build())
                    .mergeTags(true)
                    .build();

            try (var actualResponse = datasetResourceClient.callBatchUpdateDatasetItems(batchUpdate, API_KEY,
                    TEST_WORKSPACE)) {
                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(422);
            }
        }

        @Test
        @DisplayName("Error: batch update with an operator the field's type does not support")
        void batchUpdateDatasetItems__whenFilterOperatorUnsupportedForFieldType__thenBadRequest() {
            // The dataset has to exist, or the request is refused before it ever reaches the query builder.
            var item = DatasetResourceClient.buildDatasetItem(factory).toBuilder()
                    .tags(Set.of("tag1"))
                    .build();
            var batch = DatasetResourceClient.buildDatasetItemBatch(factory).toBuilder()
                    .items(List.of(item))
                    .datasetId(null)
                    .build();
            putAndAssert(batch, TEST_WORKSPACE, API_KEY);
            var datasetId = datasetResourceClient.getDatasetItem(item.id(), API_KEY, TEST_WORKSPACE).datasetId();

            // STARTS_WITH has no template for a LIST field, so nothing renders it into the update query.
            var filter = new DatasetItemFilter(DatasetItemField.TAGS, Operator.STARTS_WITH, null, "tag");

            var batchUpdate = DatasetItemBatchUpdate.builder()
                    .datasetId(datasetId)
                    .filters(List.of(filter))
                    .update(DatasetItemUpdate.builder()
                            .tags(Set.of("tag"))
                            .build())
                    .build();

            try (var actualResponse = datasetResourceClient.callBatchUpdateDatasetItems(batchUpdate, API_KEY,
                    TEST_WORKSPACE)) {
                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_BAD_REQUEST);
                assertThat(actualResponse.readEntity(io.dropwizard.jersey.errors.ErrorMessage.class).getMessage())
                        .isEqualTo("Invalid operator '%s' for field '%s' of type '%s'".formatted(
                                filter.operator().getQueryParamOperator(),
                                filter.field().getQueryParamField(),
                                filter.field().getType()));
            }
        }

        @Test
        @DisplayName("Error: batch update exceeds max size")
        void batchUpdateDatasetItems__whenExceedsMaxSize__thenBadRequest() {
            // Create more than 1000 IDs
            var tooManyIds = new HashSet<UUID>();
            for (int i = 0; i < 1001; i++) {
                tooManyIds.add(UUID.randomUUID());
            }

            var batchUpdate = DatasetItemBatchUpdate.builder()
                    .ids(tooManyIds)
                    .update(DatasetItemUpdate.builder()
                            .tags(Set.of("tag"))
                            .build())
                    .mergeTags(true)
                    .build();

            try (var actualResponse = datasetResourceClient.callBatchUpdateDatasetItems(batchUpdate, API_KEY,
                    TEST_WORKSPACE)) {
                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(422);
            }
        }

        @Test
        @DisplayName("Success: batch update by filters with merge tags")
        void batchUpdateDatasetItems__whenUsingFiltersWithMerge__thenSucceed() {
            // Create items with different tags
            var item1 = DatasetResourceClient.buildDatasetItem(factory).toBuilder()
                    .tags(Set.of("include", "tag1"))
                    .build();
            var item2 = DatasetResourceClient.buildDatasetItem(factory).toBuilder()
                    .tags(Set.of("include", "tag2"))
                    .build();
            var item3 = DatasetResourceClient.buildDatasetItem(factory).toBuilder()
                    .tags(Set.of("exclude", "tag3"))
                    .build();

            var batch = DatasetResourceClient.buildDatasetItemBatch(factory).toBuilder()
                    .items(List.of(item1, item2, item3))
                    .datasetId(null)
                    .build();

            putAndAssert(batch, TEST_WORKSPACE, API_KEY);

            // Get the dataset ID
            var retrieved1 = datasetResourceClient.getDatasetItem(item1.id(), API_KEY, TEST_WORKSPACE);
            UUID datasetId = retrieved1.datasetId();

            // Verify initial state
            var retrieved2 = datasetResourceClient.getDatasetItem(item2.id(), API_KEY, TEST_WORKSPACE);
            var retrieved3 = datasetResourceClient.getDatasetItem(item3.id(), API_KEY, TEST_WORKSPACE);
            assertThat(retrieved1.tags()).containsExactlyInAnyOrder("include", "tag1");
            assertThat(retrieved2.tags()).containsExactlyInAnyOrder("include", "tag2");
            assertThat(retrieved3.tags()).containsExactlyInAnyOrder("exclude", "tag3");

            // Create filter to match items with "include" tag
            var filter = new DatasetItemFilter(DatasetItemField.TAGS, Operator.CONTAINS, null, "include");

            // Batch update by filters with merge
            var batchUpdate = DatasetItemBatchUpdate.builder()
                    .datasetId(datasetId)
                    .filters(List.of(filter))
                    .update(DatasetItemUpdate.builder()
                            .tags(Set.of("newtag"))
                            .build())
                    .mergeTags(true)
                    .build();

            datasetResourceClient.batchUpdateDatasetItems(batchUpdate, API_KEY, TEST_WORKSPACE);

            // Verify only items matching filters were updated - fetch by stable dataset_item_id
            var updated1 = getItemByStableId(datasetId, retrieved1.datasetItemId(), TEST_WORKSPACE, API_KEY);
            var updated2 = getItemByStableId(datasetId, retrieved2.datasetItemId(), TEST_WORKSPACE, API_KEY);
            var updated3 = getItemByStableId(datasetId, retrieved3.datasetItemId(), TEST_WORKSPACE, API_KEY);
            assertThat(updated1.tags()).containsExactlyInAnyOrder("include", "tag1", "newtag");
            assertThat(updated2.tags()).containsExactlyInAnyOrder("include", "tag2", "newtag");
            assertThat(updated3.tags()).containsExactlyInAnyOrder("exclude", "tag3"); // unchanged
        }

        @Test
        @DisplayName("Success: batch update by filters automatically merges tags even when mergeTags is false")
        void batchUpdateDatasetItems__whenUsingFiltersWithMergeFalse__thenAutoMerges() {
            // Create items with different tags
            var item1 = DatasetResourceClient.buildDatasetItem(factory).toBuilder()
                    .tags(Set.of("include", "tag1"))
                    .build();
            var item2 = DatasetResourceClient.buildDatasetItem(factory).toBuilder()
                    .tags(Set.of("include", "tag2"))
                    .build();
            var item3 = DatasetResourceClient.buildDatasetItem(factory).toBuilder()
                    .tags(Set.of("other"))
                    .build();

            var batch = DatasetResourceClient.buildDatasetItemBatch(factory).toBuilder()
                    .items(List.of(item1, item2, item3))
                    .datasetId(null)
                    .build();

            putAndAssert(batch, TEST_WORKSPACE, API_KEY);

            // Get the dataset ID
            var retrieved1 = datasetResourceClient.getDatasetItem(item1.id(), API_KEY, TEST_WORKSPACE);
            UUID datasetId = retrieved1.datasetId();

            // Verify initial state
            var retrieved2 = datasetResourceClient.getDatasetItem(item2.id(), API_KEY, TEST_WORKSPACE);
            var retrieved3 = datasetResourceClient.getDatasetItem(item3.id(), API_KEY, TEST_WORKSPACE);
            assertThat(retrieved1.tags()).containsExactlyInAnyOrder("include", "tag1");
            assertThat(retrieved2.tags()).containsExactlyInAnyOrder("include", "tag2");
            assertThat(retrieved3.tags()).containsExactlyInAnyOrder("other");

            // Create filter to match items with "include" tag
            var filter = new DatasetItemFilter(DatasetItemField.TAGS, Operator.CONTAINS, null, "include");

            // Batch update by filters with mergeTags=false (should auto-set to true)
            var batchUpdate = DatasetItemBatchUpdate.builder()
                    .datasetId(datasetId)
                    .filters(List.of(filter))
                    .update(DatasetItemUpdate.builder()
                            .tags(Set.of("newtag"))
                            .build())
                    .mergeTags(false) // This will be automatically set to true
                    .build();

            datasetResourceClient.batchUpdateDatasetItems(batchUpdate, API_KEY, TEST_WORKSPACE);

            // Verify tags were merged (not replaced) for items matching filters - fetch by stable dataset_item_id
            var updated1 = getItemByStableId(datasetId, retrieved1.datasetItemId(), TEST_WORKSPACE, API_KEY);
            var updated2 = getItemByStableId(datasetId, retrieved2.datasetItemId(), TEST_WORKSPACE, API_KEY);
            var updated3 = getItemByStableId(datasetId, retrieved3.datasetItemId(), TEST_WORKSPACE, API_KEY);
            assertThat(updated1.tags()).containsExactlyInAnyOrder("include", "tag1", "newtag");
            assertThat(updated2.tags()).containsExactlyInAnyOrder("include", "tag2", "newtag");
            assertThat(updated3.tags()).containsExactlyInAnyOrder("other"); // Unchanged
        }

        @Test
        @DisplayName("Error: batch update with both ids and filters")
        void batchUpdateDatasetItems__whenBothIdsAndFilters__thenBadRequest() {
            var filter = new DatasetItemFilter(DatasetItemField.TAGS, Operator.CONTAINS, null, "tag");

            var batchUpdate = DatasetItemBatchUpdate.builder()
                    .ids(Set.of(UUID.randomUUID()))
                    .filters(List.of(filter))
                    .update(DatasetItemUpdate.builder()
                            .tags(Set.of("tag"))
                            .build())
                    .mergeTags(true)
                    .build();

            try (var actualResponse = datasetResourceClient.callBatchUpdateDatasetItems(batchUpdate, API_KEY,
                    TEST_WORKSPACE)) {
                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(422);
            }
        }

        @Test
        @DisplayName("Error: batch update with neither ids nor filters")
        void batchUpdateDatasetItems__whenNeitherIdsNorFilters__thenBadRequest() {
            var batchUpdate = DatasetItemBatchUpdate.builder()
                    .update(DatasetItemUpdate.builder()
                            .tags(Set.of("tag"))
                            .build())
                    .mergeTags(true)
                    .build();

            try (var actualResponse = datasetResourceClient.callBatchUpdateDatasetItems(batchUpdate, API_KEY,
                    TEST_WORKSPACE)) {
                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(422);
            }
        }

        @Test
        @DisplayName("Success: batch update with empty filters updates all items")
        void batchUpdateDatasetItems__whenEmptyFilters__thenUpdatesAllItems() {
            // Create items with different tags
            var item1 = DatasetResourceClient.buildDatasetItem(factory).toBuilder()
                    .tags(Set.of("tag1"))
                    .build();
            var item2 = DatasetResourceClient.buildDatasetItem(factory).toBuilder()
                    .tags(Set.of("tag2"))
                    .build();
            var item3 = DatasetResourceClient.buildDatasetItem(factory).toBuilder()
                    .tags(Set.of("tag3"))
                    .build();

            var batch = DatasetResourceClient.buildDatasetItemBatch(factory).toBuilder()
                    .items(List.of(item1, item2, item3))
                    .datasetId(null)
                    .build();

            putAndAssert(batch, TEST_WORKSPACE, API_KEY);

            // Get the dataset ID
            var retrieved1 = datasetResourceClient.getDatasetItem(item1.id(), API_KEY, TEST_WORKSPACE);
            UUID datasetId = retrieved1.datasetId();

            // Verify initial state
            var retrieved2 = datasetResourceClient.getDatasetItem(item2.id(), API_KEY, TEST_WORKSPACE);
            var retrieved3 = datasetResourceClient.getDatasetItem(item3.id(), API_KEY, TEST_WORKSPACE);
            assertThat(retrieved1.tags()).containsExactlyInAnyOrder("tag1");
            assertThat(retrieved2.tags()).containsExactlyInAnyOrder("tag2");
            assertThat(retrieved3.tags()).containsExactlyInAnyOrder("tag3");

            // Batch update with empty filters - should update ALL items
            var batchUpdate = DatasetItemBatchUpdate.builder()
                    .datasetId(datasetId)
                    .filters(List.of())
                    .update(DatasetItemUpdate.builder()
                            .tags(Set.of("newtag"))
                            .build())
                    .mergeTags(true)
                    .build();

            datasetResourceClient.batchUpdateDatasetItems(batchUpdate, API_KEY, TEST_WORKSPACE);

            // Verify ALL items were updated (empty filters = select all) - fetch by stable dataset_item_id
            var updated1 = getItemByStableId(datasetId, retrieved1.datasetItemId(), TEST_WORKSPACE, API_KEY);
            var updated2 = getItemByStableId(datasetId, retrieved2.datasetItemId(), TEST_WORKSPACE, API_KEY);
            var updated3 = getItemByStableId(datasetId, retrieved3.datasetItemId(), TEST_WORKSPACE, API_KEY);
            assertThat(updated1.tags()).containsExactlyInAnyOrder("tag1", "newtag");
            assertThat(updated2.tags()).containsExactlyInAnyOrder("tag2", "newtag");
            assertThat(updated3.tags()).containsExactlyInAnyOrder("tag3", "newtag");
        }

        @Test
        @DisplayName("Success: batch update by filters with dataset_id only affects specified dataset")
        void batchUpdateDatasetItems__whenFilterWithDatasetId__thenAffectsOnlySpecifiedDataset() {
            // Create two separate datasets with items that have similar tags
            var dataset1 = DatasetResourceClient.buildDatasetItemBatch(factory).toBuilder()
                    .datasetId(null)
                    .datasetName("dataset-1")
                    .build();

            var dataset2 = DatasetResourceClient.buildDatasetItemBatch(factory).toBuilder()
                    .datasetId(null)
                    .datasetName("dataset-2")
                    .build();

            // Create items with matching tags in both datasets
            var dataset1Item1 = DatasetResourceClient.buildDatasetItem(factory).toBuilder()
                    .tags(Set.of("target-tag"))
                    .build();
            var dataset1Item2 = DatasetResourceClient.buildDatasetItem(factory).toBuilder()
                    .tags(Set.of("other-tag"))
                    .build();

            var dataset2Item1 = DatasetResourceClient.buildDatasetItem(factory).toBuilder()
                    .tags(Set.of("target-tag"))
                    .build();
            var dataset2Item2 = DatasetResourceClient.buildDatasetItem(factory).toBuilder()
                    .tags(Set.of("other-tag"))
                    .build();

            var batch1 = dataset1.toBuilder()
                    .items(List.of(dataset1Item1, dataset1Item2))
                    .build();

            var batch2 = dataset2.toBuilder()
                    .items(List.of(dataset2Item1, dataset2Item2))
                    .build();

            // Save both datasets
            putAndAssert(batch1, TEST_WORKSPACE, API_KEY);
            putAndAssert(batch2, TEST_WORKSPACE, API_KEY);

            // Get the actual dataset IDs that were created
            var retrievedDataset1Item1 = datasetResourceClient.getDatasetItem(dataset1Item1.id(), API_KEY,
                    TEST_WORKSPACE);
            UUID dataset1Id = retrievedDataset1Item1.datasetId();

            // Verify initial state
            var retrievedDataset1Item2 = datasetResourceClient.getDatasetItem(dataset1Item2.id(), API_KEY,
                    TEST_WORKSPACE);
            var retrievedDataset2Item1 = datasetResourceClient.getDatasetItem(dataset2Item1.id(), API_KEY,
                    TEST_WORKSPACE);
            var retrievedDataset2Item2 = datasetResourceClient.getDatasetItem(dataset2Item2.id(), API_KEY,
                    TEST_WORKSPACE);
            UUID dataset2Id = retrievedDataset2Item1.datasetId();

            assertThat(retrievedDataset1Item1.tags()).containsExactlyInAnyOrder("target-tag");
            assertThat(retrievedDataset1Item2.tags()).containsExactlyInAnyOrder("other-tag");
            assertThat(retrievedDataset2Item1.tags()).containsExactlyInAnyOrder("target-tag");
            assertThat(retrievedDataset2Item2.tags()).containsExactlyInAnyOrder("other-tag");

            // Create a filter that targets items with "target-tag"
            var filter = DatasetItemFilter.builder()
                    .field(DatasetItemField.TAGS)
                    .operator(Operator.CONTAINS)
                    .value("target-tag")
                    .build();

            // Batch update by filter WITH dataset_id specified - should only affect dataset1
            var batchUpdate = DatasetItemBatchUpdate.builder()
                    .datasetId(dataset1Id)
                    .filters(List.of(filter))
                    .update(DatasetItemUpdate.builder()
                            .tags(Set.of("updated-tag"))
                            .build())
                    .mergeTags(true)
                    .build();

            datasetResourceClient.batchUpdateDatasetItems(batchUpdate, API_KEY, TEST_WORKSPACE);

            // Verify: Only dataset1 items were updated, dataset2 items remain unchanged - fetch by stable dataset_item_id
            var updatedDataset1Item1 = getItemByStableId(dataset1Id, retrievedDataset1Item1.datasetItemId(),
                    TEST_WORKSPACE, API_KEY);
            var updatedDataset1Item2 = getItemByStableId(dataset1Id, retrievedDataset1Item2.datasetItemId(),
                    TEST_WORKSPACE, API_KEY);
            var updatedDataset2Item1 = getItemByStableId(dataset2Id, retrievedDataset2Item1.datasetItemId(),
                    TEST_WORKSPACE, API_KEY);
            var updatedDataset2Item2 = getItemByStableId(dataset2Id, retrievedDataset2Item2.datasetItemId(),
                    TEST_WORKSPACE, API_KEY);

            // Dataset1 items with target-tag should be updated
            assertThat(updatedDataset1Item1.tags()).containsExactlyInAnyOrder("target-tag", "updated-tag");
            assertThat(updatedDataset1Item2.tags()).containsExactlyInAnyOrder("other-tag"); // unchanged

            // Dataset2 items should NOT be updated (different dataset)
            assertThat(updatedDataset2Item1.tags()).containsExactlyInAnyOrder("target-tag"); // NOT updated
            assertThat(updatedDataset2Item2.tags()).containsExactlyInAnyOrder("other-tag"); // unchanged
        }

        @Test
        @DisplayName("Error: batch update by filters without dataset_id should fail")
        void batchUpdateDatasetItems__whenFilterWithoutDatasetId__thenFails() {
            // Create a dataset with items
            var item = DatasetResourceClient.buildDatasetItem(factory).toBuilder()
                    .tags(Set.of("some-tag"))
                    .build();

            var batch = DatasetResourceClient.buildDatasetItemBatch(factory).toBuilder()
                    .items(List.of(item))
                    .datasetId(null)
                    .build();

            putAndAssert(batch, TEST_WORKSPACE, API_KEY);

            // Create a filter
            var filter = DatasetItemFilter.builder()
                    .field(DatasetItemField.TAGS)
                    .operator(Operator.CONTAINS)
                    .value("some-tag")
                    .build();

            // Attempt to batch update by filter WITHOUT dataset_id - should fail
            var batchUpdate = DatasetItemBatchUpdate.builder()
                    .filters(List.of(filter))
                    .update(DatasetItemUpdate.builder()
                            .tags(Set.of("new-tag"))
                            .build())
                    .mergeTags(true)
                    .build();

            // Should fail with validation error requiring dataset_id
            try (var actualResponse = datasetResourceClient.callBatchUpdateDatasetItems(batchUpdate, API_KEY,
                    TEST_WORKSPACE)) {
                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(422);
                var errorBody = actualResponse.readEntity(String.class);
                assertThat(errorBody).contains("dataset_id");
            }
        }
    }

    @Nested
    @DisplayName("Delete items:")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class DeleteDatasetItems {

        @Test
        @DisplayName("Success: delete by IDs")
        void deleteDatasetItem() {
            var items = PodamFactoryUtils.manufacturePojoList(factory, DatasetItem.class);

            var batch = DatasetResourceClient.buildDatasetItemBatch(factory).toBuilder()
                    .items(items)
                    .datasetId(null)
                    .build();

            putAndAssert(batch, TEST_WORKSPACE, API_KEY);

            // Get the dataset ID from one of the created items
            var firstItem = datasetResourceClient.getDatasetItem(items.get(0).id(), API_KEY, TEST_WORKSPACE);
            var datasetId = firstItem.datasetId();

            var deleteRequest = DatasetItemsDelete.builder()
                    .itemIds(items.stream().map(DatasetItem::id).collect(Collectors.toSet()))
                    .build();

            try (var actualResponse = client.target(BASE_RESOURCE_URI.formatted(baseURI))
                    .path("items")
                    .path("delete")
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, API_KEY)
                    .header(WORKSPACE_HEADER, TEST_WORKSPACE)
                    .post(Entity.json(deleteRequest))) {

                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(204);
            }

            // Fetch all items from the dataset and verify deleted items are not present
            var allItems = datasetResourceClient.getDatasetItems(datasetId, Map.of("size", 1000), API_KEY,
                    TEST_WORKSPACE);

            // Verify that none of the deleted item IDs are in the current dataset version
            var deletedItemIds = items.stream().map(DatasetItem::id).collect(Collectors.toSet());
            var currentItemIds = allItems.content().stream().map(DatasetItem::id).collect(Collectors.toSet());

            assertThat(currentItemIds).doesNotContainSequence(deletedItemIds);
        }

        @Test
        @DisplayName("when dataset item does not exists, then return no content")
        void deleteDatasetItem__whenDatasetItemDoesNotExists__thenReturnNoContent() {
            var id = UUID.randomUUID();

            var deleteRequest = DatasetItemsDelete.builder()
                    .itemIds(Set.of(id))
                    .build();

            try (var actualResponse = client.target(BASE_RESOURCE_URI.formatted(baseURI))
                    .path("items")
                    .path("delete")
                    .request()
                    .accept(MediaType.APPLICATION_JSON_TYPE)
                    .header(HttpHeaders.AUTHORIZATION, API_KEY)
                    .header(WORKSPACE_HEADER, TEST_WORKSPACE)
                    .post(Entity.json(deleteRequest))) {

                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(204);
                assertThat(actualResponse.hasEntity()).isFalse();
            }
        }

        @Test
        @DisplayName("Error: delete with both ids and filters")
        void deleteDatasetItems__whenBothIdsAndFilters__thenBadRequest() {
            var filter = new DatasetItemFilter(DatasetItemField.TAGS, Operator.CONTAINS, null, "tag");

            var deleteRequest = DatasetItemsDelete.builder()
                    .itemIds(Set.of(UUID.randomUUID()))
                    .filters(List.of(filter))
                    .build();

            try (var actualResponse = client.target(BASE_RESOURCE_URI.formatted(baseURI))
                    .path("items")
                    .path("delete")
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, API_KEY)
                    .header(WORKSPACE_HEADER, TEST_WORKSPACE)
                    .post(Entity.json(deleteRequest))) {

                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(422);
            }
        }

        @Test
        @DisplayName("Error: delete with an operator the field's type does not support")
        void deleteDatasetItems__whenFilterOperatorUnsupportedForFieldType__thenBadRequest() {
            // These body filters used to skip FiltersFactory validation, so the pair reached the query builder
            // with no operator template behind it and failed as a 500 instead of naming the bad filter.
            // The dataset has to exist, or the request is refused before it ever reaches the query builder.
            var item = DatasetResourceClient.buildDatasetItem(factory).toBuilder()
                    .tags(Set.of("tag1"))
                    .build();
            var batch = DatasetResourceClient.buildDatasetItemBatch(factory).toBuilder()
                    .items(List.of(item))
                    .datasetId(null)
                    .build();
            putAndAssert(batch, TEST_WORKSPACE, API_KEY);
            var datasetId = datasetResourceClient.getDatasetItem(item.id(), API_KEY, TEST_WORKSPACE).datasetId();

            // STARTS_WITH has no template for a LIST field, so nothing renders it into the delete query.
            var filter = new DatasetItemFilter(DatasetItemField.TAGS, Operator.STARTS_WITH, null, "tag");

            var deleteRequest = DatasetItemsDelete.builder()
                    .datasetId(datasetId)
                    .filters(List.of(filter))
                    .build();

            try (var actualResponse = client.target(BASE_RESOURCE_URI.formatted(baseURI))
                    .path("items")
                    .path("delete")
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, API_KEY)
                    .header(WORKSPACE_HEADER, TEST_WORKSPACE)
                    .post(Entity.json(deleteRequest))) {

                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_BAD_REQUEST);
                assertThat(actualResponse.readEntity(io.dropwizard.jersey.errors.ErrorMessage.class).getMessage())
                        .isEqualTo("Invalid operator '%s' for field '%s' of type '%s'".formatted(
                                filter.operator().getQueryParamOperator(),
                                filter.field().getQueryParamField(),
                                filter.field().getType()));
            }
        }

        @Test
        @DisplayName("Error: delete with neither ids nor filters")
        void deleteDatasetItems__whenNeitherIdsNorFilters__thenBadRequest() {
            var deleteRequest = DatasetItemsDelete.builder().build();

            try (var actualResponse = client.target(BASE_RESOURCE_URI.formatted(baseURI))
                    .path("items")
                    .path("delete")
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, API_KEY)
                    .header(WORKSPACE_HEADER, TEST_WORKSPACE)
                    .post(Entity.json(deleteRequest))) {

                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(422);
            }
        }

        @Test
        @DisplayName("Error: delete with too many ids")
        void deleteDatasetItems__whenTooManyIds__thenBadRequest() {
            var ids = IntStream.range(0, 1001).mapToObj(__ -> UUID.randomUUID()).collect(Collectors.toSet());

            var deleteRequest = DatasetItemsDelete.builder()
                    .itemIds(ids)
                    .build();

            try (var actualResponse = client.target(BASE_RESOURCE_URI.formatted(baseURI))
                    .path("items")
                    .path("delete")
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, API_KEY)
                    .header(WORKSPACE_HEADER, TEST_WORKSPACE)
                    .post(Entity.json(deleteRequest))) {

                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(422);
                assertThat(actualResponse.hasEntity()).isTrue();
                assertThat(actualResponse.readEntity(ErrorMessage.class).errors())
                        .contains("itemIds size must be between 1 and 1000");
            }
        }

        @Test
        @DisplayName("Success: delete by filters")
        void deleteDatasetItems__whenUsingFilters__thenSucceed() {
            // Create items with different tags
            var item1 = DatasetResourceClient.buildDatasetItem(factory).toBuilder()
                    .tags(Set.of("delete-me", "tag1"))
                    .build();
            var item2 = DatasetResourceClient.buildDatasetItem(factory).toBuilder()
                    .tags(Set.of("delete-me", "tag2"))
                    .build();
            var item3 = DatasetResourceClient.buildDatasetItem(factory).toBuilder()
                    .tags(Set.of("keep-me", "tag3"))
                    .build();

            var batch = DatasetResourceClient.buildDatasetItemBatch(factory).toBuilder()
                    .items(List.of(item1, item2, item3))
                    .datasetId(null)
                    .build();

            putAndAssert(batch, TEST_WORKSPACE, API_KEY);

            // Verify initial state
            var retrieved1 = datasetResourceClient.getDatasetItem(item1.id(), API_KEY, TEST_WORKSPACE);
            var retrieved2 = datasetResourceClient.getDatasetItem(item2.id(), API_KEY, TEST_WORKSPACE);
            var retrieved3 = datasetResourceClient.getDatasetItem(item3.id(), API_KEY, TEST_WORKSPACE);
            assertThat(retrieved1.tags()).containsExactlyInAnyOrder("delete-me", "tag1");
            assertThat(retrieved2.tags()).containsExactlyInAnyOrder("delete-me", "tag2");
            assertThat(retrieved3.tags()).containsExactlyInAnyOrder("keep-me", "tag3");

            // Get dataset ID from one of the items
            var datasetId = retrieved1.datasetId();

            // Create filter to match items with "delete-me" tag
            var tagFilter = new DatasetItemFilter(DatasetItemField.TAGS, Operator.CONTAINS, null, "delete-me");

            // Delete by filters with explicit dataset_id
            var deleteRequest = DatasetItemsDelete.builder()
                    .datasetId(datasetId)
                    .filters(List.of(tagFilter))
                    .build();

            try (var actualResponse = client.target(BASE_RESOURCE_URI.formatted(baseURI))
                    .path("items")
                    .path("delete")
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, API_KEY)
                    .header(WORKSPACE_HEADER, TEST_WORKSPACE)
                    .post(Entity.json(deleteRequest))) {

                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(204);
            }

            // Verify items matching filters were deleted - check by fetching all items and looking for stable IDs
            var allItems = datasetResourceClient.getDatasetItems(datasetId, Map.of("size", 1000), API_KEY,
                    TEST_WORKSPACE);
            var item1StillExists = allItems.content().stream()
                    .anyMatch(item -> item.datasetItemId().equals(retrieved1.datasetItemId()));
            var item2StillExists = allItems.content().stream()
                    .anyMatch(item -> item.datasetItemId().equals(retrieved2.datasetItemId()));

            assertThat(item1StillExists).isFalse();
            assertThat(item2StillExists).isFalse();

            // Verify item not matching filter was NOT deleted
            var stillExists = getItemByStableId(datasetId, retrieved3.datasetItemId(), TEST_WORKSPACE, API_KEY);
            assertThat(stillExists.tags()).containsExactlyInAnyOrder("keep-me", "tag3");
        }

        @Test
        @DisplayName("Success: delete by filters with dataset_id prevents cross-dataset deletion")
        void deleteDatasetItems__whenUsingFiltersWithDatasetId__thenOnlyDeletesFromTargetDataset() {
            // Create two different datasets
            var dataset1Id = createAndAssert(buildDataset().toBuilder()
                    .id(null)
                    .build());
            var dataset2Id = createAndAssert(buildDataset().toBuilder()
                    .id(null)
                    .build());

            // Create items with identical tags in both datasets
            var item1Dataset1 = DatasetResourceClient.buildDatasetItem(factory).toBuilder()
                    .tags(Set.of("delete-me", "dataset1"))
                    .build();
            var item2Dataset1 = DatasetResourceClient.buildDatasetItem(factory).toBuilder()
                    .tags(Set.of("delete-me", "dataset1"))
                    .build();
            var item3Dataset1 = DatasetResourceClient.buildDatasetItem(factory).toBuilder()
                    .tags(Set.of("keep-me", "dataset1"))
                    .build();

            var item1Dataset2 = DatasetResourceClient.buildDatasetItem(factory).toBuilder()
                    .tags(Set.of("delete-me", "dataset2"))
                    .build();
            var item2Dataset2 = DatasetResourceClient.buildDatasetItem(factory).toBuilder()
                    .tags(Set.of("delete-me", "dataset2"))
                    .build();

            // Insert items into dataset 1
            var batch1 = DatasetResourceClient.buildDatasetItemBatch(factory).toBuilder()
                    .items(List.of(item1Dataset1, item2Dataset1, item3Dataset1))
                    .datasetId(dataset1Id)
                    .datasetName(null)
                    .build();
            putAndAssert(batch1, TEST_WORKSPACE, API_KEY);

            // Insert items into dataset 2
            var batch2 = DatasetResourceClient.buildDatasetItemBatch(factory).toBuilder()
                    .items(List.of(item1Dataset2, item2Dataset2))
                    .datasetId(dataset2Id)
                    .datasetName(null)
                    .build();
            putAndAssert(batch2, TEST_WORKSPACE, API_KEY);

            // Verify initial state and get stable IDs
            var retrieved1Dataset1 = datasetResourceClient.getDatasetItem(item1Dataset1.id(), API_KEY, TEST_WORKSPACE);
            var retrieved2Dataset1 = datasetResourceClient.getDatasetItem(item2Dataset1.id(), API_KEY, TEST_WORKSPACE);
            var retrieved3Dataset1 = datasetResourceClient.getDatasetItem(item3Dataset1.id(), API_KEY, TEST_WORKSPACE);
            var retrieved1Dataset2 = datasetResourceClient.getDatasetItem(item1Dataset2.id(), API_KEY, TEST_WORKSPACE);
            var retrieved2Dataset2 = datasetResourceClient.getDatasetItem(item2Dataset2.id(), API_KEY, TEST_WORKSPACE);

            // Create filter to delete items with "delete-me" tag
            var tagFilter = new DatasetItemFilter(DatasetItemField.TAGS, Operator.CONTAINS, null, "delete-me");

            // Delete by filters with explicit dataset_id (only from dataset1)
            var deleteRequest = DatasetItemsDelete.builder()
                    .datasetId(dataset1Id)
                    .filters(List.of(tagFilter))
                    .build();

            try (var actualResponse = client.target(BASE_RESOURCE_URI.formatted(baseURI))
                    .path("items")
                    .path("delete")
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, API_KEY)
                    .header(WORKSPACE_HEADER, TEST_WORKSPACE)
                    .post(Entity.json(deleteRequest))) {

                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(204);
            }

            // Verify items from dataset1 with "delete-me" tag were deleted - check by fetching all items
            var dataset1Items = datasetResourceClient.getDatasetItems(dataset1Id, Map.of("size", 1000), API_KEY,
                    TEST_WORKSPACE);
            var item1Dataset1StillExists = dataset1Items.content().stream()
                    .anyMatch(item -> item.datasetItemId().equals(retrieved1Dataset1.datasetItemId()));
            var item2Dataset1StillExists = dataset1Items.content().stream()
                    .anyMatch(item -> item.datasetItemId().equals(retrieved2Dataset1.datasetItemId()));

            assertThat(item1Dataset1StillExists).isFalse();
            assertThat(item2Dataset1StillExists).isFalse();

            // Verify item from dataset1 without "delete-me" tag was NOT deleted
            var stillExistsDataset1 = getItemByStableId(dataset1Id, retrieved3Dataset1.datasetItemId(), TEST_WORKSPACE,
                    API_KEY);
            assertThat(stillExistsDataset1.tags()).containsExactlyInAnyOrder("keep-me", "dataset1");

            // CRITICAL: Verify ALL items from dataset2 remain untouched (proves dataset_id filter works)
            var stillExistsDataset2Item1 = getItemByStableId(dataset2Id, retrieved1Dataset2.datasetItemId(),
                    TEST_WORKSPACE, API_KEY);
            assertThat(stillExistsDataset2Item1.tags()).containsExactlyInAnyOrder("delete-me", "dataset2");

            var stillExistsDataset2Item2 = getItemByStableId(dataset2Id, retrieved2Dataset2.datasetItemId(),
                    TEST_WORKSPACE, API_KEY);
            assertThat(stillExistsDataset2Item2.tags()).containsExactlyInAnyOrder("delete-me", "dataset2");
        }

        @Test
        @DisplayName("Success: delete all items in dataset using dataset_id filter only")
        void deleteDatasetItems__whenOnlyDatasetIdFilter__thenDeletesAllItemsInDataset() {
            // Create items
            var item1 = DatasetResourceClient.buildDatasetItem(factory).toBuilder()
                    .tags(Set.of("tag1"))
                    .build();
            var item2 = DatasetResourceClient.buildDatasetItem(factory).toBuilder()
                    .tags(Set.of("tag2"))
                    .build();
            var item3 = DatasetResourceClient.buildDatasetItem(factory).toBuilder()
                    .tags(Set.of("tag3"))
                    .build();

            var batch = DatasetResourceClient.buildDatasetItemBatch(factory).toBuilder()
                    .items(List.of(item1, item2, item3))
                    .datasetId(null)
                    .build();

            putAndAssert(batch, TEST_WORKSPACE, API_KEY);

            // Verify initial state
            var retrieved1 = datasetResourceClient.getDatasetItem(item1.id(), API_KEY, TEST_WORKSPACE);
            var retrieved2 = datasetResourceClient.getDatasetItem(item2.id(), API_KEY, TEST_WORKSPACE);
            var retrieved3 = datasetResourceClient.getDatasetItem(item3.id(), API_KEY, TEST_WORKSPACE);
            assertThat(retrieved1).isNotNull();
            assertThat(retrieved2).isNotNull();
            assertThat(retrieved3).isNotNull();

            // Get dataset ID
            var datasetId = retrieved1.datasetId();

            // Delete with only dataset_id - should delete ALL items in that dataset
            var deleteRequest = DatasetItemsDelete.builder()
                    .datasetId(datasetId)
                    .build();

            try (var actualResponse = client.target(BASE_RESOURCE_URI.formatted(baseURI))
                    .path("items")
                    .path("delete")
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, API_KEY)
                    .header(WORKSPACE_HEADER, TEST_WORKSPACE)
                    .post(Entity.json(deleteRequest))) {

                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(204);
            }

            // Verify ALL items were deleted - check by fetching all items
            var allItems = datasetResourceClient.getDatasetItems(datasetId, Map.of("size", 1000), API_KEY,
                    TEST_WORKSPACE);
            assertThat(allItems.content()).isEmpty();
        }
    }

    @Nested
    @DisplayName("Get dataset items by dataset id:")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class GetDatasetItemsByDatasetId {

        @Test
        @DisplayName("Success")
        void getDatasetItemsByDatasetId() {

            UUID datasetId = createAndAssert(buildDataset().toBuilder()
                    .id(null)
                    .build());

            var items = PodamFactoryUtils.manufacturePojoList(factory, DatasetItem.class);

            var batch = DatasetResourceClient.buildDatasetItemBatch(factory).toBuilder()
                    .items(items)
                    .datasetId(datasetId)
                    .build();

            List<Map<String, JsonNode>> data = batch.items()
                    .stream()
                    .map(DatasetItem::data)
                    .toList();

            Set<Column> columns = getColumns(data);

            putAndAssert(batch, TEST_WORKSPACE, API_KEY);

            var actualEntity = datasetResourceClient.getDatasetItems(datasetId, Map.of(), API_KEY, TEST_WORKSPACE);

            assertDatasetItemPage(actualEntity, items.reversed(), columns, 1);
        }

        @Test
        @DisplayName("when defining page size, then return page with limit respected")
        void getDatasetItemsByDatasetId__whenDefiningPageSize__thenReturnPageWithLimitRespected() {

            UUID datasetId = createAndAssert(buildDataset().toBuilder()
                    .id(null)
                    .build());

            var items = PodamFactoryUtils.manufacturePojoList(factory, DatasetItem.class);

            var batch = DatasetResourceClient.buildDatasetItemBatch(factory).toBuilder()
                    .items(items)
                    .datasetId(datasetId)
                    .build();

            List<Map<String, JsonNode>> data = batch.items()
                    .stream()
                    .map(DatasetItem::data)
                    .toList();

            Set<Column> columns = getColumns(data);

            putAndAssert(batch, TEST_WORKSPACE, API_KEY);

            var actualEntity = datasetResourceClient.getDatasetItems(datasetId, Map.of("size", 1), API_KEY,
                    TEST_WORKSPACE);

            List<DatasetItem> expectedContent = List.of(items.reversed().getFirst());

            assertDatasetItemPage(actualEntity, expectedContent, 5, columns, 1);
        }

        @Test
        @DisplayName("when items were updated, then return correct items count")
        void getDatasetItemsByDatasetId__whenItemsWereUpdated__thenReturnCorrectItemsCount() {

            UUID datasetId = createAndAssert(buildDataset().toBuilder()
                    .id(null)
                    .build());

            var items = PodamFactoryUtils.manufacturePojoList(factory, DatasetItem.class);

            var batch = DatasetResourceClient.buildDatasetItemBatch(factory).toBuilder()
                    .items(items)
                    .datasetId(datasetId)
                    .build();

            putAndAssert(batch, TEST_WORKSPACE, API_KEY);

            var updatedItems = items
                    .stream()
                    .map(item -> item.toBuilder()
                            .data(Map.of(factory.manufacturePojo(String.class),
                                    factory.manufacturePojo(JsonNode.class)))
                            .build())
                    .toList();

            var updatedBatch = batch.toBuilder()
                    .items(updatedItems)
                    .build();

            putAndAssert(updatedBatch, TEST_WORKSPACE, API_KEY);

            List<Map<String, JsonNode>> data = updatedBatch.items()
                    .stream()
                    .map(DatasetItem::data)
                    .toList();

            Set<Column> columns = getColumns(data);

            var actualEntity = datasetResourceClient.getDatasetItems(datasetId, Map.of(), API_KEY, TEST_WORKSPACE);

            assertDatasetItemPage(actualEntity, updatedItems.reversed(), columns, 1);
        }

        @Test
        @DisplayName("when items have data with same keys and different types, then return columns types and count")
        void getDatasetItemsByDatasetId__whenItemsHaveDataWithSameKeysAndDifferentTypes__thenReturnColumnsTypesAndCount() {

            UUID datasetId = createAndAssert(buildDataset().toBuilder()
                    .id(null)
                    .build());

            var item = DatasetResourceClient.buildDatasetItem(factory);

            var item2 = item.toBuilder()
                    .id(factory.manufacturePojo(UUID.class))
                    .data(item.data()
                            .keySet()
                            .stream()
                            .map(key -> Map.entry(key, NullNode.getInstance()))
                            .collect(toMap(Map.Entry::getKey, Map.Entry::getValue)))
                    .build();

            var item3 = item.toBuilder()
                    .id(factory.manufacturePojo(UUID.class))
                    .data(item.data()
                            .keySet()
                            .stream()
                            .map(key -> Map.entry(key, TextNode.valueOf(RandomStringUtils.randomAlphanumeric(10))))
                            .collect(toMap(Map.Entry::getKey, Map.Entry::getValue)))
                    .build();

            var batch = DatasetResourceClient.buildDatasetItemBatch(factory).toBuilder()
                    .items(List.of(item, item2, item3))
                    .datasetId(datasetId)
                    .build();

            List<Map<String, JsonNode>> data = batch.items()
                    .stream()
                    .map(DatasetItem::data)
                    .toList();

            Set<Column> columns = getColumns(data);

            putAndAssert(batch, TEST_WORKSPACE, API_KEY);

            var actualEntity = datasetResourceClient.getDatasetItems(datasetId, Map.of(), API_KEY, TEST_WORKSPACE);

            assertDatasetItemPage(actualEntity, batch.items().reversed(), columns, 1);

        }

        @ParameterizedTest
        @MethodSource("com.comet.opik.api.resources.utils.ImageTruncationArgProvider#provideTestArguments")
        void getDatasetItemsByDatasetId_withTruncation(JsonNode original, JsonNode expected, boolean truncate) {

            UUID datasetId = createAndAssert(buildDataset().toBuilder()
                    .id(null)
                    .build());

            var items = PodamFactoryUtils.manufacturePojoList(factory, DatasetItem.class).stream()
                    .map(item -> item.toBuilder().data(ImmutableMap.of("image", original)).build())
                    .toList();

            var batch = DatasetResourceClient.buildDatasetItemBatch(factory).toBuilder()
                    .items(items)
                    .datasetId(datasetId)
                    .build();

            List<Map<String, JsonNode>> data = batch.items()
                    .stream()
                    .map(DatasetItem::data)
                    .toList();

            Set<Column> columns = getColumns(data);

            putAndAssert(batch, TEST_WORKSPACE, API_KEY);

            var expectedDatasetItems = items.stream()
                    .map(item -> item.toBuilder().data(ImmutableMap.of("image", expected)).build())
                    .toList().reversed();

            var actualEntity = datasetResourceClient.getDatasetItems(datasetId, Map.of("truncate", truncate), API_KEY,
                    TEST_WORKSPACE);

            assertDatasetItemPage(actualEntity, expectedDatasetItems, columns, 1);
        }

        Stream<Arguments> dataFieldFilterOperators() {
            return Stream.of(
                    // CONTAINS - matches when value contains the search term
                    Arguments.of(
                            Named.of("CONTAINS operator", Operator.CONTAINS),
                            (Function<String, Map<String, JsonNode>>) searchKey -> Map.of(
                                    "query", new TextNode("search for " + searchKey + " model"),
                                    "type", new TextNode("question")),
                            (Function<String, Map<String, JsonNode>>) searchKey -> Map.of(
                                    "query", new TextNode("completely different content"),
                                    "type", new TextNode("recipe"))),

                    // NOT_CONTAINS - matches when value does NOT contain the search term
                    Arguments.of(
                            Named.of("NOT_CONTAINS operator", Operator.NOT_CONTAINS),
                            (Function<String, Map<String, JsonNode>>) searchKey -> Map.of(
                                    "query", new TextNode("completely different content"),
                                    "type", new TextNode("recipe")),
                            (Function<String, Map<String, JsonNode>>) searchKey -> Map.of(
                                    "query", new TextNode("search for " + searchKey + " model"),
                                    "type", new TextNode("question"))),

                    // STARTS_WITH - matches when value starts with the search term
                    Arguments.of(
                            Named.of("STARTS_WITH operator", Operator.STARTS_WITH),
                            (Function<String, Map<String, JsonNode>>) searchKey -> Map.of(
                                    "query", new TextNode(searchKey + " is the beginning"),
                                    "type", new TextNode("question")),
                            (Function<String, Map<String, JsonNode>>) searchKey -> Map.of(
                                    "query", new TextNode("this does not start with " + searchKey),
                                    "type", new TextNode("recipe"))),

                    // ENDS_WITH - matches when value ends with the search term
                    Arguments.of(
                            Named.of("ENDS_WITH operator", Operator.ENDS_WITH),
                            (Function<String, Map<String, JsonNode>>) searchKey -> Map.of(
                                    "query", new TextNode("this ends with " + searchKey),
                                    "type", new TextNode("question")),
                            (Function<String, Map<String, JsonNode>>) searchKey -> Map.of(
                                    "query", new TextNode(searchKey + " is at the start not end"),
                                    "type", new TextNode("recipe"))),

                    // EQUAL - matches when value equals the search term (case insensitive)
                    Arguments.of(
                            Named.of("EQUAL operator", Operator.EQUAL),
                            (Function<String, Map<String, JsonNode>>) searchKey -> Map.of(
                                    "query", new TextNode(searchKey),
                                    "type", new TextNode("question")),
                            (Function<String, Map<String, JsonNode>>) searchKey -> Map.of(
                                    "query", new TextNode(searchKey + " extra text"),
                                    "type", new TextNode("recipe"))),

                    // NOT_EQUAL - matches when value does NOT equal the search term
                    Arguments.of(
                            Named.of("NOT_EQUAL operator", Operator.NOT_EQUAL),
                            (Function<String, Map<String, JsonNode>>) searchKey -> Map.of(
                                    "query", new TextNode(searchKey + " extra text"),
                                    "type", new TextNode("question")),
                            (Function<String, Map<String, JsonNode>>) searchKey -> Map.of(
                                    "query", new TextNode(searchKey),
                                    "type", new TextNode("recipe"))));
        }

        @ParameterizedTest
        @MethodSource("dataFieldFilterOperators")
        @DisplayName("when filtering data field with operator, then return matching items")
        void getDatasetItemsByDatasetId__whenFilteringDataFieldWithOperator__thenReturnMatchingItems(
                Operator operator,
                Function<String, Map<String, JsonNode>> matchingDataSupplier,
                Function<String, Map<String, JsonNode>> nonMatchingDataSupplier) {

            UUID datasetId = createAndAssert(buildDataset().toBuilder()
                    .id(null)
                    .build());

            var searchKey = RandomStringUtils.secure().nextAlphabetic(8);
            var matchingItem = DatasetResourceClient.buildDatasetItem(factory).toBuilder()
                    .data(matchingDataSupplier.apply(searchKey))
                    .build();

            var nonMatchingItem = DatasetResourceClient.buildDatasetItem(factory).toBuilder()
                    .data(nonMatchingDataSupplier.apply(searchKey))
                    .build();

            var items = List.of(matchingItem, nonMatchingItem);
            var batch = DatasetResourceClient.buildDatasetItemBatch(factory).toBuilder()
                    .items(items)
                    .datasetId(datasetId)
                    .build();

            List<Map<String, JsonNode>> data = batch.items()
                    .stream()
                    .map(DatasetItem::data)
                    .toList();

            Set<Column> columns = getColumns(data);

            putAndAssert(batch, TEST_WORKSPACE, API_KEY);

            var filter = new DatasetItemFilter(DatasetItemField.DATA, operator, "query", searchKey);

            var actualEntity = datasetResourceClient.getDatasetItems(datasetId,
                    Map.of("filters", toURLEncodedQueryParam(List.of(filter))), API_KEY, TEST_WORKSPACE);

            assertDatasetItemPage(actualEntity, List.of(matchingItem), columns, 1);
        }

        Stream<Arguments> fullDataFieldFilterOperators() {
            return Stream.of(
                    // CONTAINS - matches when entire data contains the search term
                    Arguments.of(
                            Named.of("CONTAINS operator", Operator.CONTAINS),
                            (Function<String, Map<String, JsonNode>>) searchKey -> Map.of(
                                    "query", new TextNode("search for " + searchKey + " model"),
                                    "type", new TextNode("question"),
                                    "priority", new TextNode("high")),
                            (Function<String, Map<String, JsonNode>>) searchKey -> Map.of(
                                    "query", new TextNode("completely different content"),
                                    "type", new TextNode("recipe"),
                                    "priority", new TextNode("low"))),

                    // NOT_CONTAINS - matches when entire data does NOT contain the search term
                    Arguments.of(
                            Named.of("NOT_CONTAINS operator", Operator.NOT_CONTAINS),
                            (Function<String, Map<String, JsonNode>>) searchKey -> Map.of(
                                    "query", new TextNode("completely different content"),
                                    "type", new TextNode("recipe"),
                                    "priority", new TextNode("low")),
                            (Function<String, Map<String, JsonNode>>) searchKey -> Map.of(
                                    "query", new TextNode("search for " + searchKey + " model"),
                                    "type", new TextNode("question"),
                                    "priority", new TextNode("high"))));
        }

        @ParameterizedTest
        @MethodSource("fullDataFieldFilterOperators")
        @DisplayName("when filtering full data field with operator, then return matching items")
        void getDatasetItemsByDatasetId__whenFilteringFullDataFieldWithOperator__thenReturnMatchingItems(
                Operator operator,
                Function<String, Map<String, JsonNode>> matchingDataSupplier,
                Function<String, Map<String, JsonNode>> nonMatchingDataSupplier) {

            UUID datasetId = createAndAssert(buildDataset().toBuilder()
                    .id(null)
                    .build());

            var searchKey = RandomStringUtils.secure().nextAlphabetic(8);
            var matchingItem = DatasetResourceClient.buildDatasetItem(factory).toBuilder()
                    .data(matchingDataSupplier.apply(searchKey))
                    .build();

            var nonMatchingItem = DatasetResourceClient.buildDatasetItem(factory).toBuilder()
                    .data(nonMatchingDataSupplier.apply(searchKey))
                    .build();

            var items = List.of(matchingItem, nonMatchingItem);
            var batch = DatasetResourceClient.buildDatasetItemBatch(factory).toBuilder()
                    .items(items)
                    .datasetId(datasetId)
                    .build();

            List<Map<String, JsonNode>> data = batch.items()
                    .stream()
                    .map(DatasetItem::data)
                    .toList();

            Set<Column> columns = getColumns(data);

            putAndAssert(batch, TEST_WORKSPACE, API_KEY);

            // FULL_DATA doesn't need a key - it filters by the entire data column (toString(data))
            var filter = new DatasetItemFilter(DatasetItemField.FULL_DATA, operator, null, searchKey);

            var actualEntity = datasetResourceClient.getDatasetItems(datasetId,
                    Map.of("filters", toURLEncodedQueryParam(List.of(filter))), API_KEY, TEST_WORKSPACE);

            assertDatasetItemPage(actualEntity, List.of(matchingItem), columns, 1);
        }

        // Helper method to create dataset items with content
        private DatasetItem createDatasetItem(String content) {
            return DatasetResourceClient.buildDatasetItem(factory).toBuilder()
                    .data(Map.of("content", new TextNode(content)))
                    .build();
        }

        // Record to hold test scenario data
        private record SearchTestScenario(
                List<DatasetItem> items,
                String searchTerm,
                int page,
                int size,
                int expectedTotalCount,
                List<DatasetItem> expectedItems) {
        }

        @Test
        @DisplayName("Success: filter dataset items by tags")
        void getDatasetItemsByDatasetId__whenFilteringByTags__thenSucceed() {
            UUID datasetId = createAndAssert(buildDataset().toBuilder()
                    .id(null)
                    .build());

            // Create items with different tags
            var item1 = DatasetResourceClient.buildDatasetItem(factory).toBuilder()
                    .tags(Set.of("tag1", "tag2"))
                    .build();
            var item2 = DatasetResourceClient.buildDatasetItem(factory).toBuilder()
                    .tags(Set.of("tag2", "tag3"))
                    .build();
            var item3 = DatasetResourceClient.buildDatasetItem(factory).toBuilder()
                    .tags(Set.of("tag3", "tag4"))
                    .build();
            var item4 = DatasetResourceClient.buildDatasetItem(factory).toBuilder()
                    .tags(Set.of("tag5"))
                    .build();

            var batch = DatasetResourceClient.buildDatasetItemBatch(factory).toBuilder()
                    .items(List.of(item1, item2, item3, item4))
                    .datasetId(datasetId)
                    .build();

            putAndAssert(batch, TEST_WORKSPACE, API_KEY);

            // Filter by tag2 - should return item1 and item2
            var filter = new DatasetItemFilter(DatasetItemField.TAGS, Operator.CONTAINS, null, "tag2");
            var actualEntity = datasetResourceClient.getDatasetItems(datasetId,
                    Map.of("filters", toURLEncodedQueryParam(List.of(filter))), API_KEY, TEST_WORKSPACE);

            List<DatasetItem> expectedContent = List.of(item2, item1); // reversed order

            assertThat(actualEntity.content()).hasSize(2);
            assertThat(actualEntity.total()).isEqualTo(2);
            assertThat(actualEntity.content().getFirst().id()).isEqualTo(expectedContent.getFirst().id());
            assertThat(actualEntity.content().get(1).id()).isEqualTo(expectedContent.get(1).id());
        }

        @Test
        @DisplayName("Success: filter dataset items by multiple tags")
        void getDatasetItemsByDatasetId__whenFilteringByMultipleTags__thenSucceed() {
            UUID datasetId = createAndAssert(buildDataset().toBuilder()
                    .id(null)
                    .build());

            // Create items with different tags
            var item1 = DatasetResourceClient.buildDatasetItem(factory).toBuilder()
                    .tags(Set.of("tag1", "tag2"))
                    .build();
            var item2 = DatasetResourceClient.buildDatasetItem(factory).toBuilder()
                    .tags(Set.of("tag2", "tag3"))
                    .build();
            var item3 = DatasetResourceClient.buildDatasetItem(factory).toBuilder()
                    .tags(Set.of("tag3", "tag4"))
                    .build();

            var batch = DatasetResourceClient.buildDatasetItemBatch(factory).toBuilder()
                    .items(List.of(item1, item2, item3))
                    .datasetId(datasetId)
                    .build();

            putAndAssert(batch, TEST_WORKSPACE, API_KEY);

            // Filter by tag3 - should return item2 and item3
            var filter = new DatasetItemFilter(DatasetItemField.TAGS, Operator.CONTAINS, null, "tag3");
            var actualEntity = datasetResourceClient.getDatasetItems(datasetId,
                    Map.of("filters", toURLEncodedQueryParam(List.of(filter))), API_KEY, TEST_WORKSPACE);

            assertThat(actualEntity.content()).hasSize(2);
            assertThat(actualEntity.total()).isEqualTo(2);
        }

        @Test
        @DisplayName("Success: filter dataset items by non-existent tag")
        void getDatasetItemsByDatasetId__whenFilteringByNonExistentTag__thenReturnEmpty() {
            UUID datasetId = createAndAssert(buildDataset().toBuilder()
                    .id(null)
                    .build());

            // Create items with different tags
            var item1 = DatasetResourceClient.buildDatasetItem(factory).toBuilder()
                    .tags(Set.of("tag1", "tag2"))
                    .build();
            var item2 = DatasetResourceClient.buildDatasetItem(factory).toBuilder()
                    .tags(Set.of("tag3", "tag4"))
                    .build();

            var batch = DatasetResourceClient.buildDatasetItemBatch(factory).toBuilder()
                    .items(List.of(item1, item2))
                    .datasetId(datasetId)
                    .build();

            putAndAssert(batch, TEST_WORKSPACE, API_KEY);

            // Filter by non-existent tag
            var filter = new DatasetItemFilter(DatasetItemField.TAGS, Operator.CONTAINS, null, "nonexistent");
            var actualEntity = datasetResourceClient.getDatasetItems(datasetId,
                    Map.of("filters", toURLEncodedQueryParam(List.of(filter))), API_KEY, TEST_WORKSPACE);

            assertThat(actualEntity.content()).isEmpty();
            assertThat(actualEntity.total()).isEqualTo(0);
        }

        @Test
        @DisplayName("Success: filter dataset items without tags")
        void getDatasetItemsByDatasetId__whenFilteringItemsWithoutTags__thenSucceed() {
            UUID datasetId = createAndAssert(buildDataset().toBuilder()
                    .id(null)
                    .build());

            // Create items, some with tags and some without
            var item1 = DatasetResourceClient.buildDatasetItem(factory).toBuilder()
                    .tags(Set.of("tag1"))
                    .build();
            var item2 = DatasetResourceClient.buildDatasetItem(factory).toBuilder()
                    .tags(null)
                    .build();
            var item3 = DatasetResourceClient.buildDatasetItem(factory).toBuilder()
                    .tags(Set.of())
                    .build();

            var batch = DatasetResourceClient.buildDatasetItemBatch(factory).toBuilder()
                    .items(List.of(item1, item2, item3))
                    .datasetId(datasetId)
                    .build();

            putAndAssert(batch, TEST_WORKSPACE, API_KEY);

            // Get all items without filtering - should return all 3
            var allItems = datasetResourceClient.getDatasetItems(datasetId, Map.of(), API_KEY, TEST_WORKSPACE);
            assertThat(allItems.content()).hasSize(3);

            // Filter by tag1 - should return only item1
            var filter = new DatasetItemFilter(DatasetItemField.TAGS, Operator.CONTAINS, null, "tag1");
            var filteredItems = datasetResourceClient.getDatasetItems(datasetId,
                    Map.of("filters", toURLEncodedQueryParam(List.of(filter))), API_KEY, TEST_WORKSPACE);

            assertThat(filteredItems.content()).hasSize(1);
            assertThat(filteredItems.content().getFirst().id()).isEqualTo(item1.id());
        }
    }

    private void assertDatasetItemPage(DatasetItemPage actualPage, List<DatasetItem> expected, Set<Column> columns,
            int page) {
        assertDatasetItemPage(actualPage, expected, expected.size(), columns, page);
    }

    private void assertDatasetItemPage(DatasetItemPage actualPage, List<DatasetItem> expected, int total,
            Set<Column> columns, int page) {
        assertThat(actualPage.size()).isEqualTo(expected.size());
        assertThat(actualPage.content()).hasSize(expected.size());
        assertThat(actualPage.page()).isEqualTo(page);
        assertThat(actualPage.total()).isEqualTo(total);
        assertThat(actualPage.columns()).isEqualTo(columns);

        assertPage(expected, actualPage.content());
    }

    private void assertPage(List<DatasetItem> expectedItems, List<DatasetItem> actualItems) {

        assertThat(actualItems)
                .usingRecursiveFieldByFieldElementComparatorIgnoringFields(ignoredFieldsPlus("data"))
                .isEqualTo(expectedItems);

        assertThat(actualItems).hasSize(expectedItems.size());
        for (int i = 0; i < actualItems.size(); i++) {
            var actualDatasetItem = actualItems.get(i);
            var expectedDatasetItem = expectedItems.get(i);

            assertThat(actualDatasetItem.data()).isEqualTo(expectedDatasetItem.data());
        }
    }

    @Nested
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class FindDatasetItemsWithExperimentItems {

        @Test
        void find() {
            var workspaceName = UUID.randomUUID().toString();
            var apiKey = UUID.randomUUID().toString();
            var workspaceId = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            // Creating two traces with input, output and scores
            var trace1 = factory.manufacturePojo(Trace.class);
            createAndAssert(trace1, workspaceName, apiKey);

            var trace2 = factory.manufacturePojo(Trace.class);
            createAndAssert(trace2, workspaceName, apiKey);
            var traces = List.of(trace1, trace2);

            // Creating 5 scores peach each of the two traces above
            var scores1 = PodamFactoryUtils.manufacturePojoList(factory, FeedbackScoreBatchItem.class)
                    .stream()
                    .map(feedbackScoreBatchItem -> feedbackScoreBatchItem.toBuilder()
                            .id(trace1.id())
                            .projectName(trace1.projectName())
                            .value(factory.manufacturePojo(BigDecimal.class))
                            .build())
                    .toList();

            var scores2 = PodamFactoryUtils.manufacturePojoList(factory, FeedbackScoreBatchItem.class)
                    .stream()
                    .map(feedbackScoreBatchItem -> feedbackScoreBatchItem.toBuilder()
                            .id(trace2.id())
                            .projectName(trace2.projectName())
                            .value(factory.manufacturePojo(BigDecimal.class))
                            .build())
                    .toList();

            var traceIdToScoresMap = Stream.concat(scores1.stream(), scores2.stream())
                    .collect(groupingBy(FeedbackScoreItem::id));

            // When storing the scores in batch, adding some more unrelated random ones
            var feedbackScoreBatch = factory.manufacturePojo(FeedbackScoreBatch.class);
            feedbackScoreBatch = feedbackScoreBatch.toBuilder()
                    .scores(Stream.concat(
                            feedbackScoreBatch.scores().stream(),
                            traceIdToScoresMap.values().stream().flatMap(List::stream)).toList())
                    .build();

            createScoreAndAssert(feedbackScoreBatch, apiKey, workspaceName);

            // Add comments to random trace
            List<Comment> expectedComments = IntStream.range(0, 5)
                    .mapToObj(i -> traceResourceClient.generateAndCreateComment(trace1.id(), apiKey, workspaceName,
                            201))
                    .toList();

            // Creating a trace without input, output and scores
            var traceMissingFields = factory.manufacturePojo(Trace.class).toBuilder()
                    .input(null)
                    .output(null)
                    .build();
            createAndAssert(traceMissingFields, workspaceName, apiKey);

            // Creating the dataset
            var dataset = buildDataset();
            var datasetId = createAndAssert(dataset, apiKey, workspaceName);

            // Creating 5 dataset items for the dataset above
            var datasetItemBatch = DatasetResourceClient.buildDatasetItemBatch(factory).toBuilder()
                    .datasetId(datasetId)
                    .build();

            putAndAssert(datasetItemBatch, workspaceName, apiKey);

            // Creating 5 different experiment ids
            var expectedDatasetItems = datasetItemBatch.items().subList(0, 4).reversed();

            // Create actual Experiment records for versioning support and collect their IDs
            // Note: Use datasetName instead of datasetId because ExperimentService.create
            // resolves the dataset from datasetName via getOrCreateDataset()
            var experimentIds = IntStream.range(0, 5)
                    .mapToObj(__ -> {
                        var experiment = experimentResourceClient.createPartialExperiment()
                                .datasetName(dataset.name())
                                .build();
                        return experimentResourceClient.create(experiment, apiKey, workspaceName);
                    })
                    .toList();

            // Dataset items 0 and 1 cover the general case.
            // Per each dataset item there are 10 experiment items, so 2 experiment items per each of the 5 experiments.
            // The first 5 experiment items are related to trace 1, the other 5 to trace 2.
            var datasetItemIdToExperimentItemMap = expectedDatasetItems.subList(0, 2).stream()
                    .flatMap(datasetItem -> IntStream.range(0, 10)
                            .mapToObj(i -> factory.manufacturePojo(ExperimentItem.class).toBuilder()
                                    .experimentId(experimentIds.get(i / 2))
                                    .datasetItemId(datasetItem.id())
                                    .traceId(traces.get(i / 5).id())
                                    .input(traces.get(i / 5).input())
                                    .output(traces.get(i / 5).output())
                                    .duration(DurationUtils.getDurationInMillisWithSubMilliPrecision(
                                            traces.get(i / 5).startTime(), traces.get(i / 5).endTime()))
                                    .feedbackScores(traceIdToScoresMap.get(traces.get(i / 5).id()).stream()
                                            .map(FeedbackScoreMapper.INSTANCE::toFeedbackScore)
                                            .toList())
                                    .usage(null)
                                    .totalEstimatedCost(null)
                                    .executionPolicy(ExecutionPolicy.DEFAULT)
                                    .description(datasetItem.description())
                                    .build()))
                    .collect(groupingBy(ExperimentItem::datasetItemId));

            // Dataset item 2 covers the case of experiments items related to a trace without input, output and scores.
            // It also has 2 experiment items per each of the 5 experiments.
            datasetItemIdToExperimentItemMap.put(expectedDatasetItems.get(2).id(), experimentIds.stream()
                    .flatMap(experimentId -> IntStream.range(0, 2)
                            .mapToObj(i -> factory.manufacturePojo(ExperimentItem.class).toBuilder()
                                    .experimentId(experimentId)
                                    .datasetItemId(expectedDatasetItems.get(2).id())
                                    .traceId(traceMissingFields.id())
                                    .input(traceMissingFields.input())
                                    .output(traceMissingFields.output())
                                    .duration(DurationUtils.getDurationInMillisWithSubMilliPrecision(
                                            traceMissingFields.startTime(), traceMissingFields.endTime()))
                                    .feedbackScores(null)
                                    .usage(null)
                                    .totalEstimatedCost(null)
                                    .executionPolicy(ExecutionPolicy.DEFAULT)
                                    .description(expectedDatasetItems.get(2).description())
                                    .build()))
                    .toList());

            // Dataset item 3 covers the case of experiments items related to an un-existing trace id.
            // It also has 2 experiment items per each of the 5 experiments.
            datasetItemIdToExperimentItemMap.put(expectedDatasetItems.get(3).id(), experimentIds.stream()
                    .flatMap(experimentId -> IntStream.range(0, 2)
                            .mapToObj(i -> factory.manufacturePojo(ExperimentItem.class).toBuilder()
                                    .experimentId(experimentId)
                                    .datasetItemId(expectedDatasetItems.get(3).id())
                                    .input(null)
                                    .output(null)
                                    .feedbackScores(null)
                                    .usage(null)
                                    .totalEstimatedCost(null)
                                    .duration(null)
                                    .traceVisibilityMode(null)
                                    .executionPolicy(ExecutionPolicy.DEFAULT)
                                    .description(expectedDatasetItems.get(3).description())
                                    .build()))
                    .toList());

            // Dataset item 4 covers the case of not matching experiment items.

            // When storing the experiment items in batch, adding some more unrelated random ones
            var experimentItemsBatch = factory.manufacturePojo(ExperimentItemsBatch.class);
            experimentItemsBatch = experimentItemsBatch.toBuilder()
                    .experimentItems(Stream.concat(experimentItemsBatch.experimentItems().stream()
                            .map(item -> item.toBuilder()
                                    .usage(null)
                                    .totalEstimatedCost(null)
                                    .duration(null)
                                    .traceVisibilityMode(null)
                                    .build()),
                            datasetItemIdToExperimentItemMap.values().stream().flatMap(Collection::stream))
                            .collect(toUnmodifiableSet()))
                    .build();
            createAndAssert(experimentItemsBatch, apiKey, workspaceName);

            List<Map<String, JsonNode>> data = datasetItemBatch.items().stream()
                    .map(DatasetItem::data)
                    .toList();

            Set<Column> columns = getColumns(data);

            var page = 1;
            var pageSize = 5;
            // Filtering by experiments 1 and 3.
            var experimentIdsQueryParm = JsonUtils
                    .writeValueAsString(List.of(experimentIds.get(1), experimentIds.get(3)));

            try (var actualResponse = client.target(BASE_RESOURCE_URI.formatted(baseURI))
                    .path(datasetId.toString())
                    .path(DATASET_ITEMS_WITH_EXPERIMENT_ITEMS_PATH)
                    .queryParam("page", page)
                    .queryParam("size", pageSize)
                    .queryParam("experiment_ids", experimentIdsQueryParm)
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, apiKey)
                    .header(WORKSPACE_HEADER, workspaceName)
                    .get()) {

                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(200);
                var actualPage = actualResponse.readEntity(DatasetItemPage.class);

                assertThat(actualPage.page()).isEqualTo(page);
                assertThat(actualPage.size()).isEqualTo(expectedDatasetItems.size());
                assertThat(actualPage.total()).isEqualTo(expectedDatasetItems.size());
                assertThat(actualPage.columns()).isEqualTo(columns);

                var actualDatasetItems = actualPage.content();

                assertPage(expectedDatasetItems, actualPage.content());

                for (var i = 0; i < actualDatasetItems.size(); i++) {
                    var actualDatasetItem = actualDatasetItems.get(i);
                    var expectedDatasetItem = expectedDatasetItems.get(i);

                    // Filtering by those related to experiments 1 and 3
                    var experimentItems = datasetItemIdToExperimentItemMap.get(expectedDatasetItem.id());
                    var expectedExperimentItems = List.of(
                            experimentItems.get(2),
                            experimentItems.get(3),
                            experimentItems.get(6),
                            experimentItems.get(7)).reversed();

                    assertThat(actualDatasetItem.experimentItems())
                            .usingRecursiveComparison()
                            .withComparatorForType(StatsUtils::bigDecimalComparator, BigDecimal.class)
                            .withComparatorForFields(StatsUtils::closeToEpsilonComparator, "duration")
                            .ignoringFields(IGNORED_FIELDS_LIST)
                            .isEqualTo(expectedExperimentItems);

                    for (var j = 0; j < actualDatasetItem.experimentItems().size(); j++) {
                        var actualExperimentItem = assertFeedbackScoresIgnoredFieldsAndSetThemToNull(
                                actualDatasetItem.experimentItems().get(j), USER);
                        var expectedExperimentItem = expectedExperimentItems.get(j);

                        assertThat(actualExperimentItem.feedbackScores())
                                .usingRecursiveComparison()
                                .withComparatorForType(StatsUtils::bigDecimalComparator, BigDecimal.class)
                                .ignoringCollectionOrder()
                                .isEqualTo(expectedExperimentItem.feedbackScores());

                        assertThat(actualExperimentItem.createdAt())
                                .isAfter(expectedExperimentItem.createdAt());
                        assertThat(actualExperimentItem.lastUpdatedAt())
                                .isAfter(expectedExperimentItem.lastUpdatedAt());

                        assertThat(actualExperimentItem.createdBy())
                                .isEqualTo(USER);
                        assertThat(actualExperimentItem.lastUpdatedBy())
                                .isEqualTo(USER);

                        // Check comments
                        if (actualExperimentItem.traceId().equals(trace1.id())) {
                            assertThat(expectedComments)
                                    .usingRecursiveComparison()
                                    .ignoringFields(IGNORED_FIELDS_COMMENTS)
                                    .isEqualTo(actualExperimentItem.comments());
                        }
                    }

                    if (expectedDatasetItem.createdAt() == null) {
                        assertThat(actualDatasetItem.createdAt()).isNull();
                    } else {
                        assertThat(actualDatasetItem.createdAt()).isAfter(expectedDatasetItem.createdAt());
                    }
                    if (expectedDatasetItem.lastUpdatedAt() == null) {
                        assertThat(actualDatasetItem.lastUpdatedAt()).isNull();
                    } else {
                        assertThat(actualDatasetItem.lastUpdatedAt()).isAfter(expectedDatasetItem.lastUpdatedAt());
                    }
                }
            }
        }

        @Test
        void find__whenExperimentsHaveSpansWithLLMCalls__thenIncludeSpanData() {
            var workspaceName = UUID.randomUUID().toString();
            var apiKey = UUID.randomUUID().toString();
            var workspaceId = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            // Creating two traces with input, output and scores

            var trace1 = factory.manufacturePojo(Trace.class);
            createAndAssert(trace1, workspaceName, apiKey);

            var trace2 = factory.manufacturePojo(Trace.class);
            createAndAssert(trace2, workspaceName, apiKey);

            var traces = List.of(trace1, trace2);

            Map<UUID, List<Span>> spansMap = traces.stream().map(trace -> {
                Span span1 = createSpan(trace, apiKey, workspaceName);
                Span span2 = createSpan(trace, apiKey, workspaceName);

                return Map.entry(trace.id(), List.of(span1, span2));
            }).collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));

            // Creating dataset and experiment items

            var dataset = buildDataset();

            var datasetId = createAndAssert(dataset, apiKey, workspaceName);

            // Creating 5 dataset items for the dataset above
            var datasetItemBatch = DatasetResourceClient.buildDatasetItemBatch(factory).toBuilder()
                    .datasetName(dataset.name())
                    .datasetId(datasetId)
                    .build();

            putAndAssert(datasetItemBatch, workspaceName, apiKey);

            var experiment = experimentResourceClient.createPartialExperiment()
                    .datasetName(dataset.name())
                    .build();

            createAndAssert(experiment, apiKey, workspaceName);

            // Creating 5 different experiment ids
            var experimentItems = IntStream
                    .range(0, 2).mapToObj(i -> factory.manufacturePojo(ExperimentItem.class).toBuilder()
                            .experimentId(experiment.id())
                            .traceId(traces.get(i).id())
                            .input(traces.get(i).input())
                            .output(traces.get(i).output())
                            .usage(getUsage(spansMap, traces.get(i)))
                            .totalEstimatedCost(getTotalEstimatedCost(spansMap, traces.get(i)))
                            .duration(DurationUtils.getDurationInMillisWithSubMilliPrecision(
                                    traces.get(i).startTime(), traces.get(i).endTime()))
                            .datasetItemId(datasetItemBatch.items().get(i).id())
                            .comments(null)
                            .feedbackScores(null)
                            .executionPolicy(ExecutionPolicy.DEFAULT)
                            .description(datasetItemBatch.items().get(i).description())
                            .build())
                    .toList();

            createAndAssert(new ExperimentItemsBatch(Set.copyOf(experimentItems)), apiKey, workspaceName);

            var otherExperimentItems = IntStream.range(0, 3)
                    .mapToObj(i -> factory.manufacturePojo(ExperimentItem.class).toBuilder()
                            .experimentId(experiment.id())
                            .usage(null)
                            .totalEstimatedCost(null)
                            .duration(null)
                            .datasetItemId(datasetItemBatch.items().get(i + 2).id())
                            .comments(null)
                            .feedbackScores(null)
                            .output(null)
                            .input(null)
                            .traceVisibilityMode(null)
                            .executionPolicy(ExecutionPolicy.DEFAULT)
                            .description(datasetItemBatch.items().get(i + 2).description())
                            .build())
                    .toList();

            createAndAssert(new ExperimentItemsBatch(Set.copyOf(otherExperimentItems)), apiKey, workspaceName);

            Set<Column> columns = datasetItemBatch.items()
                    .stream()
                    .flatMap(item -> item.data().entrySet().stream())
                    .map(column -> new Column(column.getKey(), Set.of(getType(column)), "data"))
                    .collect(toSet());

            List<DatasetItem> datasetItems = datasetItemBatch.items()
                    .stream()
                    .sorted(Comparator.comparing(DatasetItem::id).reversed())
                    .toList();

            List<ExperimentItem> expectedExperimentItems = new ArrayList<>();

            expectedExperimentItems.addAll(otherExperimentItems.reversed());
            expectedExperimentItems.addAll(experimentItems.reversed());

            assertPageAndContent(datasetId, List.of(experiment.id()), apiKey, workspaceName, expectedExperimentItems,
                    columns, datasetItems);
        }

        private void assertPageAndContent(UUID datasetId, List<UUID> experimentIds, String apiKey, String workspaceName,
                List<ExperimentItem> expectedExperimentItems, Set<Column> columns, List<DatasetItem> datasetItems) {
            var actualPage = datasetResourceClient.getDatasetItemsWithExperimentItems(datasetId, experimentIds, apiKey,
                    workspaceName);

            assertThat(actualPage.page()).isEqualTo(1);
            assertThat(actualPage.size()).isEqualTo(datasetItems.size());
            assertThat(actualPage.total()).isEqualTo(datasetItems.size());
            assertThat(actualPage.columns()).isEqualTo(columns);

            var actualDatasetItems = actualPage.content();

            assertPage(datasetItems, actualPage.content());

            for (var i = 0; i < actualDatasetItems.size(); i++) {
                var actualDatasetItem = actualDatasetItems.get(i);
                var expectedDatasetItem = datasetItems.get(i);
                var expectedExperimentItem = expectedExperimentItems.get(i);

                assertThat(actualDatasetItem.experimentItems())
                        .usingRecursiveComparison()
                        .ignoringFields(IGNORED_FIELDS_LIST)
                        .withComparatorForType(StatsUtils::bigDecimalComparator, BigDecimal.class)
                        .withComparatorForFields(StatsUtils::closeToEpsilonComparator, "duration")
                        .isEqualTo(List.of(expectedExperimentItem));

                for (var j = 0; j < actualDatasetItem.experimentItems().size(); j++) {
                    var actualExperimentItem = assertFeedbackScoresIgnoredFieldsAndSetThemToNull(
                            actualDatasetItem.experimentItems().get(j), USER);

                    assertThat(actualExperimentItem.feedbackScores())
                            .usingRecursiveComparison()
                            .withComparatorForType(BigDecimal::compareTo, BigDecimal.class)
                            .ignoringCollectionOrder()
                            .isEqualTo(expectedExperimentItem.feedbackScores());

                    assertThat(actualExperimentItem.createdAt())
                            .isAfter(expectedExperimentItem.createdAt());
                    assertThat(actualExperimentItem.lastUpdatedAt())
                            .isAfter(expectedExperimentItem.lastUpdatedAt());

                    assertThat(actualExperimentItem.createdBy())
                            .isEqualTo(USER);
                    assertThat(actualExperimentItem.lastUpdatedBy())
                            .isEqualTo(USER);
                }

                if (expectedDatasetItem.createdAt() == null) {
                    assertThat(actualDatasetItem.createdAt()).isNull();
                } else {
                    assertThat(actualDatasetItem.createdAt()).isAfter(expectedDatasetItem.createdAt());
                }
                if (expectedDatasetItem.lastUpdatedAt() == null) {
                    assertThat(actualDatasetItem.lastUpdatedAt()).isNull();
                } else {
                    assertThat(actualDatasetItem.lastUpdatedAt()).isAfter(expectedDatasetItem.lastUpdatedAt());
                }
            }
        }

        private Span createSpan(Trace trace, String apiKey, String workspaceName) {
            Span span = factory.manufacturePojo(Span.class).toBuilder()
                    .totalEstimatedCost(BigDecimal.valueOf(PodamUtils.getIntegerInRange(0, 10)))
                    .feedbackScores(null)
                    .totalEstimatedCostVersion(null)
                    .type(SpanType.llm)
                    .errorInfo(null)
                    .comments(null)
                    .traceId(trace.id())
                    .projectName(trace.projectName())
                    .build();

            spanResourceClient.createSpan(span, apiKey, workspaceName);

            return span;
        }

        private BigDecimal getTotalEstimatedCost(Map<UUID, List<Span>> spansMap, Trace trace) {
            return Optional.ofNullable(spansMap.get(trace.id()))
                    .stream()
                    .flatMap(List::stream)
                    .map(Span::totalEstimatedCost)
                    .reduce(BigDecimal::add)
                    .filter(v -> v.compareTo(BigDecimal.ZERO) > 0)
                    .orElse(null);
        }

        private static Map<String, Long> getUsage(Map<UUID, List<Span>> spansMap, Trace trace) {
            return Optional.ofNullable(spansMap.get(trace.id()))
                    .map(spans -> StatsUtils.calculateUsage(
                            spans.stream()
                                    .map(it -> it.usage().entrySet()
                                            .stream()
                                            .collect(Collectors.toMap(
                                                    Map.Entry::getKey,
                                                    entry -> entry.getValue().longValue())))
                                    .toList()))
                    .orElse(null);
        }

        @ParameterizedTest
        @MethodSource("com.comet.opik.api.resources.utils.ImageTruncationArgProvider#provideTestArguments")
        void findWithImageTruncation(JsonNode original, JsonNode expected, boolean truncate) {
            var workspaceName = UUID.randomUUID().toString();
            var apiKey = UUID.randomUUID().toString();
            var workspaceId = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            // Creating traces with images to be truncated
            var traces = PodamFactoryUtils.manufacturePojoList(factory, Trace.class).stream()
                    .map(trace -> trace.toBuilder()
                            .input(original)
                            .output(original)
                            .metadata(original)
                            .build())
                    .toList();

            traceResourceClient.batchCreateTraces(traces, apiKey, workspaceName);

            // Creating the dataset
            var dataset = buildDataset();
            var datasetId = createAndAssert(dataset, apiKey, workspaceName);

            // Creating 5 dataset items for the dataset above
            var datasetItemBatch = DatasetResourceClient.buildDatasetItemBatch(factory).toBuilder()
                    .datasetId(datasetId)
                    .build();
            var datasetItemBatchWithImage = datasetItemBatch.toBuilder()
                    .items(datasetItemBatch.items().stream()
                            .map(item -> item.toBuilder()
                                    .data(ImmutableMap.of("image", original)).build())
                            .toList())
                    .build();

            putAndAssert(datasetItemBatchWithImage, workspaceName, apiKey);

            // Create actual Experiment records for versioning support and collect their IDs
            // Note: Use datasetName instead of datasetId because ExperimentService.create
            // resolves the dataset from datasetName via getOrCreateDataset()
            var experimentIds = IntStream.range(0, 5)
                    .mapToObj(__ -> {
                        var experiment = experimentResourceClient.createPartialExperiment()
                                .datasetName(dataset.name())
                                .build();
                        return experimentResourceClient.create(experiment, apiKey, workspaceName);
                    })
                    .toList();

            List<ExperimentItem> experimentItems = IntStream.range(0, 5)
                    .mapToObj(i -> factory.manufacturePojo(ExperimentItem.class).toBuilder()
                            .experimentId(experimentIds.get(i))
                            .traceId(traces.get(i).id())
                            .usage(null)
                            .totalEstimatedCost(null)
                            .duration(DurationUtils.getDurationInMillisWithSubMilliPrecision(
                                    traces.get(i).startTime(), traces.get(i).endTime()))
                            .datasetItemId(datasetItemBatchWithImage.items().get(i).id())
                            .executionPolicy(ExecutionPolicy.DEFAULT)
                            .description(datasetItemBatchWithImage.items().get(i).description())
                            .build())
                    .toList();

            var experimentItemsBatch = ExperimentItemsBatch.builder()
                    .experimentItems(Set.copyOf(experimentItems)).build();

            createAndAssert(experimentItemsBatch, apiKey, workspaceName);

            List<List<ExperimentItem>> expectedExperimentItems = experimentItems.stream()
                    .map(item -> List.of(item.toBuilder()
                            .input(expected)
                            .output(expected).build()))
                    .toList();
            var expectedDatasetItems = IntStream.range(0, 5).mapToObj(i -> datasetItemBatchWithImage.items().get(i)
                    .toBuilder()
                    .data(ImmutableMap.of("image", expected))
                    .experimentItems(expectedExperimentItems.get(i))
                    .build()).toList().reversed();

            var page = 1;
            var pageSize = 5;
            var experimentIdsQueryParm = JsonUtils.writeValueAsString(experimentIds);

            try (var actualResponse = client.target(BASE_RESOURCE_URI.formatted(baseURI))
                    .path(datasetId.toString())
                    .path(DATASET_ITEMS_WITH_EXPERIMENT_ITEMS_PATH)
                    .queryParam("page", page)
                    .queryParam("size", pageSize)
                    .queryParam("experiment_ids", experimentIdsQueryParm)
                    .queryParam("truncate", truncate)
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, apiKey)
                    .header(WORKSPACE_HEADER, workspaceName)
                    .get()) {

                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_OK);
                var actualPage = actualResponse.readEntity(DatasetItemPage.class);

                assertThat(actualPage.page()).isEqualTo(page);
                assertThat(actualPage.size()).isEqualTo(expectedDatasetItems.size());
                assertThat(actualPage.total()).isEqualTo(expectedDatasetItems.size());

                assertPage(expectedDatasetItems, actualPage.content());

                assertThat(actualPage.content()).hasSize(expectedDatasetItems.size());
                for (int i = 0; i < expectedExperimentItems.size(); i++) {
                    assertThat(actualPage.content().get(i).experimentItems())
                            .usingRecursiveComparison()
                            .withComparatorForType(StatsUtils::bigDecimalComparator, BigDecimal.class)
                            .withComparatorForFields(StatsUtils::closeToEpsilonComparator, "duration")
                            .ignoringFields(IGNORED_FIELDS_LIST)
                            .isEqualTo(expectedExperimentItems.reversed().get(i));
                }
            }
        }

        @ParameterizedTest
        @ValueSource(strings = {"[wrong_payload]", "[0191377d-06ee-7026-8f63-cc5309d1f54b]"})
        void findInvalidExperimentIds(String experimentIds) {
            var expectedErrorMessage = new io.dropwizard.jersey.errors.ErrorMessage(
                    400, "Invalid query param ids '%s'".formatted(experimentIds));

            var datasetId = GENERATOR.generate();
            try (var actualResponse = client.target(BASE_RESOURCE_URI.formatted(baseURI))
                    .path(datasetId.toString())
                    .path(DATASET_ITEMS_WITH_EXPERIMENT_ITEMS_PATH)
                    .queryParam("experiment_ids", experimentIds)
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, API_KEY)
                    .header(WORKSPACE_HEADER, TEST_WORKSPACE)
                    .get()) {

                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(400);

                var actualErrorMessage = actualResponse.readEntity(io.dropwizard.jersey.errors.ErrorMessage.class);

                assertThat(actualErrorMessage).isEqualTo(expectedErrorMessage);
            }
        }

        @Test
        void find__whenNoMatchFound__thenReturnEmptyPageWithAlColumnsFromDataset() {
            var workspaceName = UUID.randomUUID().toString();
            var apiKey = UUID.randomUUID().toString();
            var workspaceId = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            var dataset = buildDataset();
            var datasetId = createAndAssert(dataset, apiKey, workspaceName);

            List<DatasetItem> items = PodamFactoryUtils.manufacturePojoList(factory, DatasetItem.class);

            var batch = DatasetItemBatch.builder()
                    .items(items)
                    .datasetId(datasetId)
                    .build();
            putAndAssert(batch, workspaceName, apiKey);

            String projectName = RandomStringUtils.randomAlphanumeric(20);
            List<Trace> traces = new ArrayList<>();
            createTraces(items, projectName, workspaceName, apiKey, traces);

            UUID experimentId = GENERATOR.generate();

            List<FeedbackScoreBatchItem> scores = new ArrayList<>();
            createScores(traces, projectName, scores);
            createScoreAndAssert(FeedbackScoreBatch.builder().scores(scores).build(), apiKey, workspaceName);

            List<ExperimentItem> experimentItems = new ArrayList<>();
            createExperimentItems(items, traces, scores, experimentId, experimentItems);

            createAndAssert(
                    ExperimentItemsBatch.builder()
                            .experimentItems(Set.copyOf(experimentItems))
                            .build(),
                    apiKey,
                    workspaceName);

            Set<Column> columns = getColumns(items.stream().map(DatasetItem::data).toList());

            List<Filter> filters = List.of(ExperimentsComparisonFilter.builder()
                    .type(FieldType.STRING)
                    .value(RandomStringUtils.randomAlphanumeric(16))
                    .field(RandomStringUtils.randomAlphanumeric(22))
                    .operator(Operator.EQUAL)
                    .build());

            assertDatasetExperimentPage(datasetId, experimentId, filters, apiKey, workspaceName, columns, List.of());
        }

        @ParameterizedTest
        @ValueSource(strings = {"$..test", "$meta_field", "[", "]", "[..]",})
        void findInvalidJsonPaths(String path) {

            Dataset dataset = Dataset.builder().name(GENERATOR.generate().toString()).build();

            var datasetId = createAndAssert(dataset);

            Experiment experiment = Experiment.builder()
                    .id(GENERATOR.generate())
                    .name(GENERATOR.generate().toString())
                    .datasetName(dataset.name())
                    .build();

            createAndAssert(experiment, API_KEY, TEST_WORKSPACE);

            var field = RandomStringUtils.randomAlphanumeric(5);

            var filters = List
                    .of(new ExperimentsComparisonFilter(field, FieldType.DICTIONARY, Operator.EQUAL, path, "10"));
            try (var actualResponse = client.target(BASE_RESOURCE_URI.formatted(baseURI))
                    .path(datasetId.toString())
                    .path(DATASET_ITEMS_WITH_EXPERIMENT_ITEMS_PATH)
                    .queryParam("experiment_ids", JsonUtils.writeValueAsString(List.of(experiment.id())))
                    .queryParam("filters", toURLEncodedQueryParam(filters))
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, API_KEY)
                    .header(WORKSPACE_HEADER, TEST_WORKSPACE)
                    .get()) {

                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(200);

                var datasetItemPage = actualResponse.readEntity(DatasetItemPage.class);

                assertThat(datasetItemPage.content()).isEmpty();
                assertThat(datasetItemPage.total()).isZero();
                assertThat(datasetItemPage.size()).isZero();
                assertThat(datasetItemPage.page()).isOne();
            }
        }

        @ParameterizedTest
        @MethodSource
        void find__whenFilteringBySupportedFields__thenReturnMatchingRows(Filter filter) {
            var workspaceName = UUID.randomUUID().toString();
            var apiKey = UUID.randomUUID().toString();
            var workspaceId = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            var dataset = buildDataset();
            var datasetId = createAndAssert(dataset, apiKey, workspaceName);

            List<DatasetItem> datasetItems = new ArrayList<>();
            createDatasetItems(datasetItems);
            var batch = DatasetItemBatch.builder()
                    .items(datasetItems)
                    .datasetId(datasetId)
                    .build();
            putAndAssert(batch, workspaceName, apiKey);

            String projectName = RandomStringUtils.secure().nextAlphabetic(20);
            List<Trace> traces = new ArrayList<>();
            createTraces(datasetItems, projectName, workspaceName, apiKey, traces);

            UUID experimentId = createExperimentForDataset(dataset, apiKey, workspaceName);

            List<FeedbackScoreBatchItem> scores = new ArrayList<>();
            createScores(traces, projectName, scores);
            createScoreAndAssert(FeedbackScoreBatch.builder().scores(scores).build(), apiKey, workspaceName);

            List<ExperimentItem> experimentItems = new ArrayList<>();
            createExperimentItems(datasetItems, traces, scores, experimentId, experimentItems);

            createAndAssert(
                    ExperimentItemsBatch.builder()
                            .experimentItems(Set.copyOf(experimentItems))
                            .build(),
                    apiKey,
                    workspaceName);

            Set<Column> columns = getColumns(datasetItems.stream().map(DatasetItem::data).toList());

            List<Filter> filters = List.of(filter);

            var expectedDatasetItems = filter.operator() != Operator.NOT_EQUAL
                    ? List.of(datasetItems.getFirst())
                    : datasetItems.subList(1, datasetItems.size()).reversed();
            var expectedExperimentItems = filter.operator() != Operator.NOT_EQUAL
                    ? List.of(experimentItems.getFirst())
                    : experimentItems.subList(1, experimentItems.size()).reversed();

            var actualPage = assertDatasetExperimentPage(datasetId, experimentId, filters, apiKey, workspaceName,
                    columns, expectedDatasetItems);

            assertDatasetItemExperiments(actualPage, expectedDatasetItems, expectedExperimentItems);
        }

        Stream<Arguments> find__whenFilteringBySupportedFields__thenReturnMatchingRows() {
            return Stream.of(
                    arguments(new ExperimentsComparisonFilter("sql_tag",
                            FieldType.STRING, Operator.EQUAL, null, "sql_test")),
                    arguments(new ExperimentsComparisonFilter("sql_tag",
                            FieldType.STRING, Operator.NOT_EQUAL, null, "sql_test")),
                    arguments(new ExperimentsComparisonFilter("sql_tag",
                            FieldType.STRING, Operator.CONTAINS, null, "sql_")),
                    arguments(new ExperimentsComparisonFilter("sql_urls",
                            FieldType.LIST, Operator.CONTAINS, null, "sql_match")),
                    arguments(new ExperimentsComparisonFilter("json_node",
                            FieldType.DICTIONARY, Operator.EQUAL, "test2", "12338")),
                    arguments(new ExperimentsComparisonFilter("json_node",
                            FieldType.DICTIONARY, Operator.NOT_EQUAL, "test2", "12338")),
                    arguments(new ExperimentsComparisonFilter("sql_rate",
                            FieldType.NUMBER, Operator.LESS_THAN, null, "101")),
                    arguments(new ExperimentsComparisonFilter("sql_rate",
                            FieldType.NUMBER, Operator.GREATER_THAN, null, "99")),
                    arguments(new ExperimentsComparisonFilter("feedback_scores",
                            FieldType.FEEDBACK_SCORES_NUMBER, Operator.EQUAL, "sql_cost", "10")),
                    arguments(new ExperimentsComparisonFilter("feedback_scores",
                            FieldType.FEEDBACK_SCORES_NUMBER, Operator.NOT_EQUAL, "sql_cost", "10")),
                    arguments(new ExperimentsComparisonFilter("output",
                            FieldType.STRING, Operator.CONTAINS, null, "sql_cost")),
                    arguments(new ExperimentsComparisonFilter("expected_output",
                            FieldType.DICTIONARY, Operator.CONTAINS, "output", "sql_cost")),
                    arguments(new ExperimentsComparisonFilter("metadata",
                            FieldType.DICTIONARY, Operator.EQUAL, "sql_cost", "10")),
                    arguments(new ExperimentsComparisonFilter("meta_field",
                            FieldType.DICTIONARY, Operator.CONTAINS, "version[*]", "10")),
                    arguments(new ExperimentsComparisonFilter("releases",
                            FieldType.DICTIONARY, Operator.CONTAINS, "$[1].version", "1.1")),
                    arguments(new ExperimentsComparisonFilter("meta_field",
                            FieldType.DICTIONARY, Operator.CONTAINS, ".version[1]", "11")));

        }

        @Test
        void findWithDeletedDatasetItems() {
            var workspaceName = UUID.randomUUID().toString();
            var apiKey = UUID.randomUUID().toString();
            var workspaceId = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            // Creating a trace with input and output
            var trace = factory.manufacturePojo(Trace.class);
            createAndAssert(trace, workspaceName, apiKey);

            // Creating the dataset
            var dataset = buildDataset();
            var datasetId = createAndAssert(dataset, apiKey, workspaceName);

            // Creating a dataset item
            var datasetItem = DatasetResourceClient.buildDatasetItem(factory);
            var datasetItemBatch = DatasetItemBatch.builder()
                    .datasetId(datasetId)
                    .items(List.of(datasetItem))
                    .build();

            putAndAssert(datasetItemBatch, workspaceName, apiKey);

            var experimentId = createExperimentForDataset(dataset, apiKey, workspaceName);

            var experimentItem = factory.manufacturePojo(ExperimentItem.class).toBuilder()
                    .experimentId(experimentId)
                    .datasetItemId(datasetItem.id())
                    .traceId(trace.id())
                    .input(trace.input())
                    .output(trace.output())
                    .executionPolicy(ExecutionPolicy.DEFAULT)
                    .build();

            var experimentItemsBatch = ExperimentItemsBatch.builder()
                    .experimentItems(Set.of(experimentItem))
                    .build();
            createAndAssert(experimentItemsBatch, apiKey, workspaceName);

            // Delete the dataset item using the correct POST endpoint
            var deleteRequest = DatasetItemsDelete.builder()
                    .itemIds(Set.of(datasetItem.id()))
                    .build();

            try (var actualResponse = client.target(BASE_RESOURCE_URI.formatted(baseURI))
                    .path("items")
                    .path("delete")
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, apiKey)
                    .header(WORKSPACE_HEADER, workspaceName)
                    .post(Entity.json(deleteRequest))) {

                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(204);
            }

            // Create expected dataset item with null source and empty data since it was deleted
            var expectedDatasetItem = datasetItem.toBuilder()
                    .source(null)
                    .data(Map.of()) // Data should be empty when dataset item is deleted
                    .traceId(null) // NULL because dataset item was hard-deleted
                    .spanId(null) // NULL because dataset item was hard-deleted
                    .build();

            // Create expected experiment item with adjusted fields to match API response
            var expectedExperimentItem = experimentItem.toBuilder()
                    .feedbackScores(null) // API returns null for feedback scores in this context
                    .comments(null) // API returns null for comments in this context
                    .totalEstimatedCost(null) // API returns null for totalEstimatedCost in this context
                    .usage(null) // API returns null for usage in this context
                    // Don't set duration - let it be compared as-is from the API response
                    .description(null) // NULL because dataset item was hard-deleted
                    .build();

            // Query for dataset items with experiment items using assertion helper
            var actualPage = assertDatasetExperimentPage(datasetId, experimentId, List.of(),
                    apiKey, workspaceName, Set.of(), List.of(expectedDatasetItem));

            // Get the actual duration from the API response to use in expected experiment item
            var actualExperimentItem = actualPage.content().get(0).experimentItems().get(0);
            var expectedExperimentItemWithActualDuration = expectedExperimentItem.toBuilder()
                    .duration(actualExperimentItem.duration()) // Use actual duration from API
                    .build();

            // Verify the experiment items are properly associated using assertion helper
            assertDatasetItemExperiments(actualPage, List.of(expectedDatasetItem),
                    List.of(expectedExperimentItemWithActualDuration));
        }

        /**
         * Pins where the target projects come from: the traces, not the denormalized
         * {@code experiment_items.project_id}. Reading them off the experiment item loses the project of any
         * item written before its trace existed, and the compare view then returns that item with no trace
         * data at all instead of failing.
         */
        @Test
        void find__whenExperimentItemHasNoProjectId__thenTraceDataIsResolvedFromTheTrace() {
            var workspaceName = UUID.randomUUID().toString();
            var apiKey = UUID.randomUUID().toString();
            var workspaceId = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            var dataset = buildDataset();
            var datasetId = createAndAssert(dataset, apiKey, workspaceName);

            var datasetItems = PodamFactoryUtils.manufacturePojoList(factory, DatasetItem.class).subList(0, 2);
            putAndAssert(DatasetItemBatch.builder().items(datasetItems).datasetId(datasetId).build(), workspaceName,
                    apiKey);

            // This trace exists when its experiment item is written, so the item carries its project_id.
            var existingTrace = factory.manufacturePojo(Trace.class).toBuilder()
                    .projectName(RandomStringUtils.secure().nextAlphabetic(20))
                    .build();
            createAndAssert(existingTrace, workspaceName, apiKey);

            // This one is written afterwards, and into another project, so its experiment item ends up with no
            // project_id of its own.
            var lateTrace = factory.manufacturePojo(Trace.class).toBuilder()
                    .projectName(RandomStringUtils.secure().nextAlphabetic(20))
                    .build();

            var experimentId = createExperimentForDataset(dataset, apiKey, workspaceName);

            var experimentItems = Set.of(
                    buildExperimentItem(experimentId, datasetItems.getFirst(), existingTrace),
                    buildExperimentItem(experimentId, datasetItems.getLast(), lateTrace));

            createAndAssert(ExperimentItemsBatch.builder().experimentItems(experimentItems).build(), apiKey,
                    workspaceName);

            createAndAssert(lateTrace, workspaceName, apiKey);

            var actualPage = datasetResourceClient.getDatasetItemsWithExperimentItems(datasetId,
                    List.of(experimentId), apiKey, workspaceName);

            // The page comes back ordered by id descending, so line the expectations up the same way.
            var expectedByItemId = Map.of(
                    datasetItems.getFirst().id(), expectedFrom(experimentItems, datasetItems.getFirst(),
                            existingTrace, actualPage),
                    datasetItems.getLast().id(), expectedFrom(experimentItems, datasetItems.getLast(),
                            lateTrace, actualPage));
            var expectedDatasetItems = actualPage.content().stream()
                    .map(item -> datasetItems.stream().filter(di -> di.id().equals(item.id())).findFirst()
                            .orElseThrow())
                    .toList();

            assertDatasetItemExperiments(actualPage, expectedDatasetItems,
                    expectedDatasetItems.stream().map(di -> expectedByItemId.get(di.id())).toList());
        }

        /**
         * The experiment item as the API returns it: the one the fixture wrote, with the trace data the read
         * resolves onto it. Duration is taken from the response because it is computed from the trace's
         * timestamps rather than stored.
         */
        private ExperimentItem expectedFrom(Set<ExperimentItem> written, DatasetItem datasetItem, Trace trace,
                DatasetItemPage actualPage) {
            var item = written.stream().filter(ei -> ei.datasetItemId().equals(datasetItem.id())).findFirst()
                    .orElseThrow();
            var actual = actualPage.content().stream().filter(di -> di.id().equals(datasetItem.id())).findFirst()
                    .orElseThrow().experimentItems().getFirst();
            return item.toBuilder()
                    .input(trace.input())
                    .output(trace.output())
                    .duration(actual.duration())
                    .totalEstimatedCost(actual.totalEstimatedCost())
                    .usage(actual.usage())
                    .traceVisibilityMode(actual.traceVisibilityMode())
                    .build();
        }

        private ExperimentItem buildExperimentItem(UUID experimentId, DatasetItem datasetItem, Trace trace) {
            return factory.manufacturePojo(ExperimentItem.class).toBuilder()
                    .id(GENERATOR.generate())
                    .datasetItemId(datasetItem.id())
                    .traceId(trace.id())
                    .experimentId(experimentId)
                    .traceVisibilityMode(VisibilityMode.DEFAULT)
                    .executionPolicy(ExecutionPolicy.DEFAULT)
                    .feedbackScores(null)
                    .comments(null)
                    .build();
        }

        private void createExperimentItems(List<DatasetItem> items, List<Trace> traces,
                List<FeedbackScoreBatchItem> scores, UUID experimentId, List<ExperimentItem> experimentItems) {
            for (int i = 0; i < items.size(); i++) {
                experimentItems.add(expectedExperimentItem(experimentId, items.get(i), traces.get(i), scores.get(i)));
            }
        }

        private void createScores(List<Trace> traces, String projectName, List<FeedbackScoreBatchItem> scores) {
            for (int i = 0; i < traces.size(); i++) {
                scores.add(factory.manufacturePojo(FeedbackScoreBatchItem.class).toBuilder()
                        .id(traces.get(i).id())
                        .projectName(projectName)
                        .projectId(null)
                        .name("sql_cost")
                        .value(BigDecimal.valueOf(i == 0 ? 10 : i))
                        .source(ScoreSource.SDK)
                        .build());
            }
        }

        private void createTraces(List<DatasetItem> items, String projectName, String workspaceName, String apiKey,
                List<Trace> traces) {
            for (var item : items) {
                var startTime = Instant.now().truncatedTo(ChronoUnit.MICROS);
                var trace = factory.manufacturePojo(Trace.class).toBuilder()
                        .input(item.data().get("input"))
                        .output(item.data().get("expected_output"))
                        .projectName(projectName)
                        .startTime(startTime)
                        .endTime(startTime.plus(TRACE_DURATION))
                        .build();
                createAndAssert(trace, workspaceName, apiKey);
                traces.add(trace);
            }
        }

        private void createDatasetItems(List<DatasetItem> items) {
            for (int i = 0; i < 5; i++) {
                if (i == 0) {
                    DatasetItem item = DatasetResourceClient.buildDatasetItem(factory)
                            .toBuilder()
                            .source(DatasetItemSource.SDK)
                            .data(new HashMap<>() {
                                {
                                    put("sql_tag", JsonUtils.readTree("sql_test"));
                                    put("sql_rate", JsonUtils.readTree(100));
                                    put("sql_urls", JsonUtils.readTree(List.of("https://example.com",
                                            "https://test.org", "https://sql_match.io")));
                                    put("input", JsonUtils
                                            .getJsonNodeFromString(
                                                    JsonUtils.writeValueAsString(Map.of("input", "sql_cost"))));
                                    put("expected_output", JsonUtils
                                            .getJsonNodeFromString(
                                                    JsonUtils.writeValueAsString(Map.of("output", "sql_cost"))));
                                    put("metadata", JsonUtils
                                            .getJsonNodeFromString(
                                                    JsonUtils.writeValueAsString(Map.of("sql_cost", 10))));
                                    put("meta_field",
                                            JsonUtils.readTree(Map.of("version", new String[]{"10", "11", "12"})));
                                    put("releases", JsonUtils.readTree(
                                            List.of(
                                                    Map.of("fixes", new String[]{"10", "11", "12"}, "version", "1.0"),
                                                    Map.of("fixes", new String[]{"10", "11", "12"}, "version", "1.1"),
                                                    Map.of("fixes", new String[]{"10", "45", "30"}, "version",
                                                            "1.2"))));
                                    put("json_node", JsonUtils.readTree(Map.of("test", "1233", "test2", "12338")));
                                    put(RandomStringUtils.randomAlphanumeric(5),
                                            BigIntegerNode.valueOf(new BigInteger("18446744073709551615")));
                                    put(RandomStringUtils.randomAlphanumeric(5), DoubleNode.valueOf(132432432.79995));
                                    put(RandomStringUtils.randomAlphanumeric(5),
                                            DoubleNode.valueOf(1.1844674407370955444555));
                                    put(RandomStringUtils.randomAlphanumeric(5), IntNode.valueOf(100000000));
                                    put(RandomStringUtils.randomAlphanumeric(5), BooleanNode.valueOf(true));
                                }
                            })
                            .traceId(null)
                            .spanId(null)
                            .build();

                    items.add(item);
                } else {
                    var item = DatasetResourceClient.buildDatasetItem(factory);

                    items.add(item);
                }
            }
        }

        private void createScoreAndAssert(FeedbackScoreBatchContainer feedbackScoreBatch, String apiKey,
                String workspaceName) {
            try (var actualResponse = client.target(getTracesPath())
                    .path("feedback-scores")
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, apiKey)
                    .header(WORKSPACE_HEADER, workspaceName)
                    .put(Entity.json(feedbackScoreBatch))) {

                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(204);
                assertThat(actualResponse.hasEntity()).isFalse();
            }
        }

        @Test
        void find__whenFilteringFeedbackScoresEmpty__thenReturnMatchingRows() {
            var workspaceName = UUID.randomUUID().toString();
            var apiKey = UUID.randomUUID().toString();
            var workspaceId = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            var dataset = buildDataset();
            var datasetId = createAndAssert(dataset, apiKey, workspaceName);

            List<DatasetItem> datasetItems = new ArrayList<>();
            createDatasetItems(datasetItems);
            var batch = DatasetItemBatch.builder()
                    .items(datasetItems)
                    .datasetId(datasetId)
                    .build();
            putAndAssert(batch, workspaceName, apiKey);

            String projectName = RandomStringUtils.randomAlphanumeric(20);
            List<Trace> traces = new ArrayList<>();
            createTraces(datasetItems, projectName, workspaceName, apiKey, traces);

            UUID experimentId = createExperimentForDataset(dataset, apiKey, workspaceName);

            List<FeedbackScoreBatchItem> scores = new ArrayList<>();
            createScores(traces.subList(0, traces.size() - 1), projectName, scores);
            scores = scores.stream()
                    .map(score -> score.toBuilder()
                            .name(factory.manufacturePojo(String.class))
                            .build())
                    .collect(toList());
            createScoreAndAssert(FeedbackScoreBatch.builder().scores(scores).build(), apiKey, workspaceName);

            List<ExperimentItem> experimentItems = new ArrayList<>();
            createExperimentItems(datasetItems, traces, Stream.concat(scores.stream(),
                    Stream.of((FeedbackScoreBatchItem) null)).toList(),
                    experimentId, experimentItems);

            createAndAssert(
                    ExperimentItemsBatch.builder()
                            .experimentItems(Set.copyOf(experimentItems))
                            .build(),
                    apiKey,
                    workspaceName);

            Set<Column> columns = getColumns(datasetItems.stream().map(DatasetItem::data).toList());

            var isNotEmptyFilter = List.of(
                    ExperimentsComparisonFilter.builder()
                            .field(ExperimentsComparisonValidKnownField.FEEDBACK_SCORES.getQueryParamField())
                            .operator(Operator.IS_NOT_EMPTY)
                            .key(scores.getFirst().name())
                            .value("")
                            .build());

            var actualPageIsNotEmpty = assertDatasetExperimentPage(datasetId, experimentId, isNotEmptyFilter, apiKey,
                    workspaceName, columns, List.of(datasetItems.getFirst()));

            assertDatasetItemExperiments(actualPageIsNotEmpty, List.of(datasetItems.getFirst()),
                    List.of(experimentItems.getFirst()));

            var isEmptyFilter = List.of(
                    ExperimentsComparisonFilter.builder()
                            .field(ExperimentsComparisonValidKnownField.FEEDBACK_SCORES.getQueryParamField())
                            .operator(Operator.IS_EMPTY)
                            .key(scores.getFirst().name())
                            .value("")
                            .build());

            var actualPageIsEmpty = assertDatasetExperimentPage(datasetId, experimentId, isEmptyFilter, apiKey,
                    workspaceName, columns, datasetItems.subList(1, datasetItems.size()).reversed());

            assertDatasetItemExperiments(actualPageIsEmpty, datasetItems.subList(1, datasetItems.size()).reversed(),
                    experimentItems.subList(1, datasetItems.size()).reversed());
        }

        @ParameterizedTest
        @MethodSource
        void find__whenFilterInvalidOperatorForFieldType__thenReturn400(ExperimentsComparisonFilter filter) {
            var workspaceName = UUID.randomUUID().toString();
            var apiKey = UUID.randomUUID().toString();
            var workspaceId = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            var expectedError = new io.dropwizard.jersey.errors.ErrorMessage(
                    400,
                    "Invalid operator '%s' for field '%s' of type '%s'".formatted(
                            filter.operator().getQueryParamOperator(),
                            filter.field().getQueryParamField(),
                            filter.field().getType()));

            var datasetId = GENERATOR.generate();
            var experimentId = GENERATOR.generate();
            var filters = List.of(filter);

            try (var actualResponse = client.target(BASE_RESOURCE_URI.formatted(baseURI))
                    .path(datasetId.toString())
                    .path(DATASET_ITEMS_WITH_EXPERIMENT_ITEMS_PATH)
                    .queryParam("experiment_ids", JsonUtils.writeValueAsString(List.of(experimentId)))
                    .queryParam("filters", toURLEncodedQueryParam(filters))
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, apiKey)
                    .header(WORKSPACE_HEADER, workspaceName)
                    .get()) {

                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(400);
                assertThat(actualResponse.hasEntity()).isTrue();

                var actualError = actualResponse.readEntity(io.dropwizard.jersey.errors.ErrorMessage.class);
                assertThat(actualError).isEqualTo(expectedError);
            }

        }

        static Stream<Arguments> find__whenFilterInvalidOperatorForFieldType__thenReturn400() {
            return Stream.of(
                    Arguments.of(ExperimentsComparisonFilter.builder()
                            .field("feedback_scores")
                            .type(FieldType.FEEDBACK_SCORES_NUMBER)
                            .operator(Operator.CONTAINS)
                            .value(RandomStringUtils.randomAlphanumeric(10))
                            .build()),
                    Arguments.of(ExperimentsComparisonFilter.builder()
                            .field("feedback_scores")
                            .type(FieldType.FEEDBACK_SCORES_NUMBER)
                            .operator(Operator.NOT_CONTAINS)
                            .value(RandomStringUtils.randomAlphanumeric(10))
                            .build()),
                    Arguments.of(ExperimentsComparisonFilter.builder()
                            .field("feedback_scores")
                            .type(FieldType.FEEDBACK_SCORES_NUMBER)
                            .operator(Operator.STARTS_WITH)
                            .value(RandomStringUtils.randomAlphanumeric(10))
                            .build()),
                    Arguments.of(ExperimentsComparisonFilter.builder()
                            .field("feedback_scores")
                            .type(FieldType.FEEDBACK_SCORES_NUMBER)
                            .operator(Operator.ENDS_WITH)
                            .value(RandomStringUtils.randomAlphanumeric(10))
                            .build()),
                    Arguments.of(ExperimentsComparisonFilter.builder()
                            .field("input")
                            .type(FieldType.STRING)
                            .operator(Operator.GREATER_THAN_EQUAL)
                            .value(RandomStringUtils.randomNumeric(3))
                            .build()),
                    Arguments.of(ExperimentsComparisonFilter.builder()
                            .field("input")
                            .type(FieldType.STRING)
                            .operator(Operator.LESS_THAN_EQUAL)
                            .value(RandomStringUtils.randomNumeric(3))
                            .build()),
                    Arguments.of(ExperimentsComparisonFilter.builder()
                            .field("output")
                            .type(FieldType.STRING)
                            .operator(Operator.GREATER_THAN_EQUAL)
                            .value(RandomStringUtils.randomNumeric(3))
                            .build()),
                    Arguments.of(ExperimentsComparisonFilter.builder()
                            .field("output")
                            .type(FieldType.STRING)
                            .operator(Operator.LESS_THAN_EQUAL)
                            .value(RandomStringUtils.randomNumeric(3))
                            .build()),
                    Arguments.of(ExperimentsComparisonFilter.builder()
                            .field("expected_output")
                            .type(FieldType.STRING)
                            .operator(Operator.GREATER_THAN_EQUAL)
                            .value(RandomStringUtils.randomNumeric(3))
                            .build()),
                    Arguments.of(ExperimentsComparisonFilter.builder()
                            .field("expected_output")
                            .type(FieldType.STRING)
                            .operator(Operator.LESS_THAN_EQUAL)
                            .value(RandomStringUtils.randomNumeric(3))
                            .build()));
        }

        @ParameterizedTest
        @MethodSource
        void find__whenFilterInvalidFieldTypeForDynamicFields__thenReturn400(String filters) {
            var workspaceName = UUID.randomUUID().toString();
            var apiKey = UUID.randomUUID().toString();
            var workspaceId = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            var expectedError = new io.dropwizard.jersey.errors.ErrorMessage(
                    400,
                    "Invalid filters query parameter '%s'".formatted(filters));

            var datasetId = GENERATOR.generate();
            var experimentId = GENERATOR.generate();

            try (var actualResponse = client.target(BASE_RESOURCE_URI.formatted(baseURI))
                    .path(datasetId.toString())
                    .path(DATASET_ITEMS_WITH_EXPERIMENT_ITEMS_PATH)
                    .queryParam("experiment_ids", JsonUtils.writeValueAsString(List.of(experimentId)))
                    .queryParam("filters", URLEncoder.encode(filters, StandardCharsets.UTF_8))
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, apiKey)
                    .header(WORKSPACE_HEADER, workspaceName)
                    .get()) {

                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(400);
                assertThat(actualResponse.hasEntity()).isTrue();

                var actualError = actualResponse.readEntity(io.dropwizard.jersey.errors.ErrorMessage.class);
                assertThat(actualError).isEqualTo(expectedError);
            }

        }

        static Stream<Arguments> find__whenFilterInvalidFieldTypeForDynamicFields__thenReturn400() {
            String template = "[{\"field\":\"%s\",\"type\":\"%s\",\"operator\":\"%s\",\"value\":\"%s\"}]";
            String field = RandomStringUtils.randomAlphanumeric(5);
            return Stream.of(
                    Arguments.of(template.formatted(
                            field,
                            FieldType.FEEDBACK_SCORES_NUMBER.getQueryParamType(),
                            Operator.EQUAL.getQueryParamOperator(),
                            RandomStringUtils.randomAlphanumeric(10))),
                    Arguments.of(template.formatted(
                            field,
                            FieldType.DATE_TIME.getQueryParamType(),
                            Operator.EQUAL.getQueryParamOperator(),
                            Instant.now().toString())));
        }

        @ParameterizedTest
        @MethodSource
        @DisplayName("when search parameter matches field, then return filtered items")
        void find__whenSearchParameterMatches__thenReturnFilteredItems(String searchField) {
            var workspaceName = UUID.randomUUID().toString();
            var apiKey = UUID.randomUUID().toString();
            var workspaceId = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            // Create unique search term
            var uniqueSearchTerm = "SEARCH_" + searchField.toUpperCase() + "_" + UUID.randomUUID();

            // Create traces with conditional search term placement
            var trace1Builder = factory.manufacturePojo(Trace.class).toBuilder();
            var trace2Builder = factory.manufacturePojo(Trace.class).toBuilder();

            if ("trace_input".equals(searchField)) {
                trace1Builder
                        .input(JsonUtils.getJsonNodeFromString("{\"content\": \"%s\"}".formatted(uniqueSearchTerm)));
                trace2Builder.input(JsonUtils.getJsonNodeFromString("{\"content\": \"no_match\"}"));
            } else if ("trace_output".equals(searchField)) {
                trace1Builder
                        .output(JsonUtils.getJsonNodeFromString("{\"result\": \"%s\"}".formatted(uniqueSearchTerm)));
                trace2Builder.output(JsonUtils.getJsonNodeFromString("{\"result\": \"no_match\"}"));
            }

            var trace1 = trace1Builder.build();
            var trace2 = trace2Builder.build();

            createAndAssert(trace1, workspaceName, apiKey);
            createAndAssert(trace2, workspaceName, apiKey);

            // Create the dataset
            var dataset = buildDataset();
            var datasetId = createAndAssert(dataset, apiKey, workspaceName);

            // Create dataset items with conditional search term placement
            var datasetItem1Builder = DatasetResourceClient.buildDatasetItem(factory).toBuilder()
                    .datasetId(datasetId);
            var datasetItem2Builder = DatasetResourceClient.buildDatasetItem(factory).toBuilder()
                    .datasetId(datasetId);

            if ("dataset_item_data".equals(searchField)) {
                datasetItem1Builder.data(Map.of("field1",
                        JsonUtils.getJsonNodeFromString("\"%s\"".formatted(uniqueSearchTerm))));
                datasetItem2Builder.data(Map.of("field1", JsonUtils.getJsonNodeFromString("\"no_match\"")));
            }

            var datasetItem1 = datasetItem1Builder.build();
            var datasetItem2 = datasetItem2Builder.build();

            var datasetItemBatch = DatasetItemBatch.builder()
                    .datasetId(datasetId)
                    .items(List.of(datasetItem1, datasetItem2))
                    .build();

            putAndAssert(datasetItemBatch, workspaceName, apiKey);

            // Create experiment
            var experiment = experimentResourceClient.createPartialExperiment()
                    .datasetName(dataset.name())
                    .build();

            var experimentId = experimentResourceClient.create(experiment, apiKey, workspaceName);

            // Create experiment items linking dataset items to traces
            var experimentItem1 = factory.manufacturePojo(ExperimentItem.class).toBuilder()
                    .experimentId(experimentId)
                    .datasetItemId(datasetItem1.id())
                    .traceId(trace1.id())
                    .build();
            var experimentItem2 = factory.manufacturePojo(ExperimentItem.class).toBuilder()
                    .experimentId(experimentId)
                    .datasetItemId(datasetItem2.id())
                    .traceId(trace2.id())
                    .build();

            createAndAssert(new ExperimentItemsBatch(Set.of(experimentItem1, experimentItem2)), apiKey, workspaceName);

            // Test: Search should return only the item with matching content
            var searchResult = datasetResourceClient.getDatasetItemsWithExperimentItems(
                    datasetId, List.of(experimentId), uniqueSearchTerm, apiKey, workspaceName);

            assertThat(searchResult.content()).hasSize(1);
            assertThat(searchResult.content().getFirst().id()).isEqualTo(datasetItem1.id());
            assertThat(searchResult.total()).isEqualTo(1);

            // Test: Search with no matching term should return empty
            var noMatchResult = datasetResourceClient.getDatasetItemsWithExperimentItems(
                    datasetId, List.of(experimentId), "NON_EXISTENT_TERM_12345", apiKey, workspaceName);

            assertThat(noMatchResult.content()).isEmpty();
            assertThat(noMatchResult.total()).isEqualTo(0);

            // Test: Without search parameter should return all items
            var allResult = datasetResourceClient.getDatasetItemsWithExperimentItems(
                    datasetId, List.of(experimentId), apiKey, workspaceName);

            assertThat(allResult.content()).hasSize(2);
            assertThat(allResult.total()).isEqualTo(2);
        }

        static Stream<Arguments> find__whenSearchParameterMatches__thenReturnFilteredItems() {
            return Stream.of(
                    Arguments.of("trace_input"),
                    Arguments.of("trace_output"),
                    Arguments.of("dataset_item_data"));
        }

        @Test
        @DisplayName("when test suite is deleted, then experiment items should still be retrievable")
        void find__whenTestSuiteIsDeleted__thenExperimentItemsShouldStillBeRetrievable() {
            var apiKey = UUID.randomUUID().toString();
            var workspaceName = UUID.randomUUID().toString();
            var workspaceId = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            // Create test suite
            var testSuite = buildDataset().toBuilder()
                    .id(null)
                    .type(DatasetType.TEST_SUITE)
                    .build();
            var datasetId = createAndAssert(testSuite, apiKey, workspaceName);

            // Create trace
            var trace = factory.manufacturePojo(Trace.class);
            createAndAssert(trace, workspaceName, apiKey);

            // Create dataset item linked to that trace
            var datasetItemBatch = DatasetResourceClient.buildDatasetItemBatch(factory).toBuilder()
                    .datasetId(datasetId)
                    .items(List.of(DatasetResourceClient.buildDatasetItem(factory).toBuilder()
                            .datasetId(datasetId)
                            .build()))
                    .build();
            putAndAssert(datasetItemBatch, workspaceName, apiKey);

            var datasetItem = datasetItemBatch.items().getFirst();

            // Create experiment linked to the test suite
            var experiment = experimentResourceClient.createPartialExperiment()
                    .datasetName(testSuite.name())
                    .build();
            var experimentId = experimentResourceClient.create(experiment, apiKey, workspaceName);

            // Create experiment item
            var experimentItem = factory.manufacturePojo(ExperimentItem.class).toBuilder()
                    .experimentId(experimentId)
                    .datasetItemId(datasetItem.id())
                    .traceId(trace.id())
                    .build();
            createAndAssert(new ExperimentItemsBatch(Set.of(experimentItem)), apiKey, workspaceName);

            // Delete the test suite
            datasetResourceClient.deleteDatasetItems(DatasetItemsDelete.builder()
                    .datasetId(datasetId)
                    .build(), workspaceName, apiKey);
            datasetResourceClient.deleteDataset(datasetId, apiKey, workspaceName);

            // Since the test suite (and its versions) was deleted, the dataset_items data is gone.
            // The legacy fallback query returns synthetic items from experiment_items with null dataset item fields.
            var expectedItem = datasetItem.toBuilder()
                    .traceId(null)
                    .spanId(null)
                    .source(null)
                    .description(null)
                    .evaluators(null)
                    .executionPolicy(null)
                    .data(Map.of())
                    .createdAt(null)
                    .lastUpdatedAt(null)
                    .build();

            // The experiment item should still reference the original trace
            var expectedExperimentItem = experimentItem.toBuilder()
                    .input(trace.input())
                    .output(trace.output())
                    .feedbackScores(null)
                    .comments(null)
                    .totalEstimatedCost(null)
                    .duration(DurationUtils.getDurationInMillisWithSubMilliPrecision(
                            trace.startTime(), trace.endTime()))
                    .usage(null)
                    .traceVisibilityMode(trace.visibilityMode())
                    .executionPolicy(ExecutionPolicy.DEFAULT)
                    .description(null)
                    .build();

            assertPageAndContent(datasetId, List.of(experimentId), apiKey, workspaceName,
                    List.of(expectedExperimentItem), Set.of(), List.of(expectedItem));
        }

        @Test
        @DisplayName("when test suite is deleted and has assertion scores, then experiment items still return with assertionResults")
        void find__whenTestSuiteDeletedWithAssertionScores__thenReturnAssertionResults() {
            var apiKey = UUID.randomUUID().toString();
            var workspaceName = UUID.randomUUID().toString();
            var workspaceId = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            var testSuite = buildDataset().toBuilder()
                    .id(null)
                    .type(DatasetType.TEST_SUITE)
                    .build();
            var datasetId = createAndAssert(testSuite, apiKey, workspaceName);

            var trace = factory.manufacturePojo(Trace.class);
            createAndAssert(trace, workspaceName, apiKey);

            var datasetItemBatch = DatasetResourceClient.buildDatasetItemBatch(factory).toBuilder()
                    .datasetId(datasetId)
                    .items(List.of(DatasetResourceClient.buildDatasetItem(factory).toBuilder()
                            .datasetId(datasetId)
                            .build()))
                    .build();
            putAndAssert(datasetItemBatch, workspaceName, apiKey);

            var datasetItem = datasetItemBatch.items().getFirst();

            var experiment = experimentResourceClient.createPartialExperiment()
                    .evaluationMethod(EvaluationMethod.TEST_SUITE)
                    .datasetName(testSuite.name())
                    .optimizationId(null)
                    .build();
            var experimentId = experimentResourceClient.create(experiment, apiKey, workspaceName);

            var experimentItem = factory.manufacturePojo(ExperimentItem.class).toBuilder()
                    .experimentId(experimentId)
                    .datasetItemId(datasetItem.id())
                    .traceId(trace.id())
                    .build();
            createAndAssert(new ExperimentItemsBatch(Set.of(experimentItem)), apiKey, workspaceName);

            var assertionScore = factory.manufacturePojo(FeedbackScoreBatchItem.class).toBuilder()
                    .id(trace.id())
                    .projectName(trace.projectName())
                    .name("Should be accurate")
                    .categoryName("suite_assertion")
                    .value(BigDecimal.ONE)
                    .reason("Accurate")
                    .source(ScoreSource.SDK)
                    .build();
            createScoreAndAssert(FeedbackScoreBatch.builder().scores(List.of(assertionScore)).build(), apiKey,
                    workspaceName);

            datasetResourceClient.deleteDataset(datasetId, apiKey, workspaceName);

            var expectedAssertionResult = AssertionResult.builder()
                    .value("Should be accurate")
                    .passed(true)
                    .reason("Accurate")
                    .build();

            var expectedExperimentItem = experimentItem.toBuilder()
                    .input(trace.input())
                    .output(trace.output())
                    .feedbackScores(null)
                    .comments(null)
                    .totalEstimatedCost(null)
                    .duration(DurationUtils.getDurationInMillisWithSubMilliPrecision(
                            trace.startTime(), trace.endTime()))
                    .usage(null)
                    .traceVisibilityMode(trace.visibilityMode())
                    .executionPolicy(ExecutionPolicy.DEFAULT)
                    .description(null)
                    .assertionResults(List.of(expectedAssertionResult))
                    .status(RunStatus.PASSED)
                    .build();

            assertPageAndContent(datasetId, List.of(experimentId), apiKey, workspaceName,
                    List.of(expectedExperimentItem), Set.of(), List.of(datasetItem));
        }
    }

    private Dataset buildDataset() {
        return DatasetResourceClient.buildDataset(factory);
    }

    private DatasetItemPage assertDatasetExperimentPage(UUID datasetId, UUID experimentId,
            List<? extends Filter> filters,
            String apiKey, String workspaceName, Set<Column> columns, List<DatasetItem> datasetItems) {
        try (var actualResponse = client.target(BASE_RESOURCE_URI.formatted(baseURI))
                .path(datasetId.toString())
                .path(DATASET_ITEMS_WITH_EXPERIMENT_ITEMS_PATH)
                .queryParam("experiment_ids", JsonUtils.writeValueAsString(List.of(experimentId)))
                .queryParam("filters", toURLEncodedQueryParam(filters))
                .request()
                .header(HttpHeaders.AUTHORIZATION, apiKey)
                .header(WORKSPACE_HEADER, workspaceName)
                .get()) {

            assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(200);
            assertThat(actualResponse.hasEntity()).isTrue();

            var actualPage = actualResponse.readEntity(DatasetItemPage.class);

            assertDatasetItemPage(actualPage, datasetItems, columns, 1);

            return actualPage;
        }
    }

    @Nested
    @DisplayName("Assertion Results in Compare Endpoint:")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class FindDatasetItemsWithExperimentItemsAssertionResults {

        private FeedbackScoreBatchItem regularScore(Trace trace, String name, BigDecimal value) {
            return factory.manufacturePojo(FeedbackScoreBatchItem.class).toBuilder()
                    .id(trace.id())
                    .projectName(trace.projectName())
                    .name(name)
                    .value(value)
                    .categoryName(null)
                    .source(ScoreSource.SDK)
                    .build();
        }

        private FeedbackScoreBatchItem assertionScore(Trace trace, String name, BigDecimal value, String reason) {
            return factory.manufacturePojo(FeedbackScoreBatchItem.class).toBuilder()
                    .id(trace.id())
                    .projectName(trace.projectName())
                    .name(name)
                    .categoryName("suite_assertion")
                    .value(value)
                    .reason(reason)
                    .source(ScoreSource.SDK)
                    .build();
        }

        @Test
        @DisplayName("when suite experiment has assertion scores, then compare returns assertionResults and status")
        void find__suiteExperimentWithAssertions__thenReturnAssertionResultsAndStatus() {
            var workspaceName = UUID.randomUUID().toString();
            var apiKey = UUID.randomUUID().toString();
            var workspaceId = UUID.randomUUID().toString();
            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            var dataset = buildDataset();
            var datasetId = createAndAssert(dataset, apiKey, workspaceName);

            var datasetItem = DatasetResourceClient.buildDatasetItem(factory).toBuilder()
                    .datasetId(datasetId)
                    .build();
            datasetResourceClient.createDatasetItems(
                    DatasetItemBatch.builder()
                            .datasetName(dataset.name())
                            .items(List.of(datasetItem))
                            .build(),
                    workspaceName, apiKey);

            var experiment = experimentResourceClient.createPartialExperiment()
                    .evaluationMethod(EvaluationMethod.TEST_SUITE)
                    .datasetName(dataset.name())
                    .optimizationId(null)
                    .build();
            var experimentId = experimentResourceClient.create(experiment, apiKey, workspaceName);

            var trace = factory.manufacturePojo(Trace.class);
            traceResourceClient.batchCreateTraces(List.of(trace), apiKey, workspaceName);

            var experimentItem = ExperimentItem.builder()
                    .experimentId(experimentId)
                    .datasetItemId(datasetItem.id())
                    .traceId(trace.id())
                    .build();
            experimentResourceClient.createExperimentItem(Set.of(experimentItem), apiKey, workspaceName);

            var scores = List.of(
                    regularScore(trace, "accuracy", BigDecimal.valueOf(0.85)),
                    assertionScore(trace, "Should link to docs", BigDecimal.ONE, "Links found"),
                    assertionScore(trace, "Should be concise", BigDecimal.ONE, "Under 200 words"));
            createScoreAndAssert(FeedbackScoreBatch.builder().scores(scores).build(), apiKey, workspaceName);

            var actualPage = datasetResourceClient.getDatasetItemsWithExperimentItems(
                    datasetId, List.of(experimentId), apiKey, workspaceName);

            assertThat(actualPage.content()).hasSize(1);
            var actualDatasetItem = actualPage.content().getFirst();
            assertThat(actualDatasetItem.id()).isEqualTo(datasetItem.id());
            assertThat(actualDatasetItem.experimentItems()).hasSize(1);

            var actualExpItem = actualDatasetItem.experimentItems().getFirst();
            assertThat(actualExpItem.experimentId()).isEqualTo(experimentId);

            assertThat(actualExpItem.assertionResults()).hasSize(2);
            assertThat(actualExpItem.assertionResults()).allMatch(AssertionResult::passed);
            assertThat(actualExpItem.status()).isEqualTo(RunStatus.PASSED);

            assertThat(actualExpItem.feedbackScores()).hasSize(1);
            assertThat(actualExpItem.feedbackScores().getFirst().name()).isEqualTo("accuracy");
        }

        @Test
        @DisplayName("when suite experiment has failing assertion, then status=failed")
        void find__suiteExperimentWithFailingAssertion__thenStatusFailed() {
            var workspaceName = UUID.randomUUID().toString();
            var apiKey = UUID.randomUUID().toString();
            var workspaceId = UUID.randomUUID().toString();
            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            var dataset = buildDataset();
            var datasetId = createAndAssert(dataset, apiKey, workspaceName);

            var datasetItem = DatasetResourceClient.buildDatasetItem(factory).toBuilder()
                    .datasetId(datasetId)
                    .build();
            datasetResourceClient.createDatasetItems(
                    DatasetItemBatch.builder()
                            .datasetName(dataset.name())
                            .items(List.of(datasetItem))
                            .build(),
                    workspaceName, apiKey);

            var experiment = experimentResourceClient.createPartialExperiment()
                    .evaluationMethod(EvaluationMethod.TEST_SUITE)
                    .datasetName(dataset.name())
                    .optimizationId(null)
                    .build();
            var experimentId = experimentResourceClient.create(experiment, apiKey, workspaceName);

            var trace = factory.manufacturePojo(Trace.class);
            traceResourceClient.batchCreateTraces(List.of(trace), apiKey, workspaceName);

            var experimentItem = ExperimentItem.builder()
                    .experimentId(experimentId)
                    .datasetItemId(datasetItem.id())
                    .traceId(trace.id())
                    .build();
            experimentResourceClient.createExperimentItem(Set.of(experimentItem), apiKey, workspaceName);

            var scores = List.of(
                    assertionScore(trace, "Should link to docs", BigDecimal.ONE, "Links found"),
                    assertionScore(trace, "Should be concise", BigDecimal.ZERO, "Too long"));
            createScoreAndAssert(FeedbackScoreBatch.builder().scores(scores).build(), apiKey, workspaceName);

            var actualPage = datasetResourceClient.getDatasetItemsWithExperimentItems(
                    datasetId, List.of(experimentId), apiKey, workspaceName);

            assertThat(actualPage.content()).hasSize(1);
            var actualDatasetItem = actualPage.content().getFirst();
            assertThat(actualDatasetItem.id()).isEqualTo(datasetItem.id());
            var actualExpItem = actualDatasetItem.experimentItems().getFirst();
            assertThat(actualExpItem.experimentId()).isEqualTo(experimentId);

            assertThat(actualExpItem.assertionResults()).hasSize(2);
            assertThat(actualExpItem.status()).isEqualTo(RunStatus.FAILED);
            assertThat(actualExpItem.feedbackScores()).isNull();
        }

        @Test
        @DisplayName("when comparing suite and regular experiments, then only suite items have assertionResults")
        void find__suiteAndRegularExperiments__thenOnlySuiteHasAssertionResults() {
            var workspaceName = UUID.randomUUID().toString();
            var apiKey = UUID.randomUUID().toString();
            var workspaceId = UUID.randomUUID().toString();
            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            var dataset = buildDataset();
            var datasetId = createAndAssert(dataset, apiKey, workspaceName);

            var datasetItem = DatasetResourceClient.buildDatasetItem(factory).toBuilder()
                    .datasetId(datasetId)
                    .build();
            datasetResourceClient.createDatasetItems(
                    DatasetItemBatch.builder()
                            .datasetName(dataset.name())
                            .items(List.of(datasetItem))
                            .build(),
                    workspaceName, apiKey);

            // Suite experiment
            var suiteExperiment = experimentResourceClient.createPartialExperiment()
                    .evaluationMethod(EvaluationMethod.TEST_SUITE)
                    .datasetName(dataset.name())
                    .optimizationId(null)
                    .build();
            var suiteExperimentId = experimentResourceClient.create(suiteExperiment, apiKey, workspaceName);

            // Regular experiment
            var regularExperiment = experimentResourceClient.createPartialExperiment()
                    .datasetName(dataset.name())
                    .optimizationId(null)
                    .build();
            var regularExperimentId = experimentResourceClient.create(regularExperiment, apiKey, workspaceName);

            var suiteTrace = factory.manufacturePojo(Trace.class);
            var regularTrace = factory.manufacturePojo(Trace.class);
            traceResourceClient.batchCreateTraces(List.of(suiteTrace, regularTrace), apiKey, workspaceName);

            experimentResourceClient.createExperimentItem(Set.of(
                    ExperimentItem.builder()
                            .experimentId(suiteExperimentId)
                            .datasetItemId(datasetItem.id())
                            .traceId(suiteTrace.id())
                            .build(),
                    ExperimentItem.builder()
                            .experimentId(regularExperimentId)
                            .datasetItemId(datasetItem.id())
                            .traceId(regularTrace.id())
                            .build()),
                    apiKey, workspaceName);

            // Suite assertion scores for suite experiment trace
            var suiteScores = List.of(
                    assertionScore(suiteTrace, "Should be accurate", BigDecimal.ONE, "Accurate"));
            createScoreAndAssert(FeedbackScoreBatch.builder().scores(suiteScores).build(), apiKey, workspaceName);

            // Regular score for regular experiment trace
            var regularScores = List.of(
                    regularScore(regularTrace, "accuracy", BigDecimal.valueOf(0.9)));
            createScoreAndAssert(FeedbackScoreBatch.builder().scores(regularScores).build(), apiKey, workspaceName);

            var actualPage = datasetResourceClient.getDatasetItemsWithExperimentItems(
                    datasetId, List.of(suiteExperimentId, regularExperimentId), apiKey, workspaceName);

            assertThat(actualPage.content()).hasSize(1);
            var actualDatasetItem = actualPage.content().getFirst();
            assertThat(actualDatasetItem.experimentItems()).hasSize(2);

            var suiteItem = actualDatasetItem.experimentItems().stream()
                    .filter(ei -> ei.experimentId().equals(suiteExperimentId))
                    .findFirst().orElseThrow();
            var regularItem = actualDatasetItem.experimentItems().stream()
                    .filter(ei -> ei.experimentId().equals(regularExperimentId))
                    .findFirst().orElseThrow();

            // Suite experiment item has assertion results and status
            assertThat(suiteItem.assertionResults()).hasSize(1);
            assertThat(suiteItem.assertionResults().getFirst().passed()).isTrue();
            assertThat(suiteItem.status()).isEqualTo(RunStatus.PASSED);
            assertThat(suiteItem.feedbackScores()).isNull();

            // Regular experiment item has no assertion results and no status
            assertThat(regularItem.assertionResults()).isNull();
            assertThat(regularItem.status()).isNull();
            assertThat(regularItem.feedbackScores()).hasSize(1);
            assertThat(regularItem.feedbackScores().getFirst().name()).isEqualTo("accuracy");
        }

        @Test
        @DisplayName("when multi-run suite experiment meets pass_threshold, then runSummaries show passed")
        void find__multiRunSuiteExperiment__passThresholdMet__thenRunSummariesPassed() {
            var workspaceName = UUID.randomUUID().toString();
            var apiKey = UUID.randomUUID().toString();
            var workspaceId = UUID.randomUUID().toString();
            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            var dataset = buildDataset();
            var datasetId = createAndAssert(dataset, apiKey, workspaceName);

            var datasetItem = DatasetResourceClient.buildDatasetItem(factory).toBuilder()
                    .datasetId(datasetId)
                    .build();
            datasetResourceClient.createDatasetItems(
                    DatasetItemBatch.builder()
                            .datasetName(dataset.name())
                            .items(List.of(datasetItem))
                            .build(),
                    workspaceName, apiKey);

            // Set execution_policy with passThreshold=2
            var versions = datasetResourceClient.listVersions(datasetId, apiKey, workspaceName);
            var version1 = versions.content().getFirst();
            var changes = DatasetItemChanges.builder()
                    .baseVersion(version1.id())
                    .executionPolicy(new ExecutionPolicy(3, 2))
                    .build();
            datasetResourceClient.applyDatasetItemChanges(datasetId, changes, false, apiKey, workspaceName);

            var experiment = experimentResourceClient.createPartialExperiment()
                    .evaluationMethod(EvaluationMethod.TEST_SUITE)
                    .datasetName(dataset.name())
                    .optimizationId(null)
                    .build();
            var experimentId = experimentResourceClient.create(experiment, apiKey, workspaceName);

            // 3 runs (traces) for the same dataset item
            var trace1 = factory.manufacturePojo(Trace.class);
            var trace2 = factory.manufacturePojo(Trace.class);
            var trace3 = factory.manufacturePojo(Trace.class);
            traceResourceClient.batchCreateTraces(List.of(trace1, trace2, trace3), apiKey, workspaceName);

            experimentResourceClient.createExperimentItem(Set.of(
                    ExperimentItem.builder().experimentId(experimentId)
                            .datasetItemId(datasetItem.id()).traceId(trace1.id()).build(),
                    ExperimentItem.builder().experimentId(experimentId)
                            .datasetItemId(datasetItem.id()).traceId(trace2.id()).build(),
                    ExperimentItem.builder().experimentId(experimentId)
                            .datasetItemId(datasetItem.id()).traceId(trace3.id()).build()),
                    apiKey, workspaceName);

            // Run 1 passes (all assertions pass), Run 2 passes, Run 3 fails
            var scores = List.of(
                    assertionScore(trace1, "check1", BigDecimal.ONE, "ok"),
                    assertionScore(trace2, "check1", BigDecimal.ONE, "ok"),
                    assertionScore(trace3, "check1", BigDecimal.ZERO, "failed"));
            createScoreAndAssert(FeedbackScoreBatch.builder().scores(scores).build(), apiKey, workspaceName);

            var actualPage = datasetResourceClient.getDatasetItemsWithExperimentItems(
                    datasetId, List.of(experimentId), apiKey, workspaceName);

            assertThat(actualPage.content()).hasSize(1);
            var actualDatasetItem = actualPage.content().getFirst();
            assertThat(actualDatasetItem.experimentItems()).hasSize(3);

            // Verify runSummariesByExperiment
            assertThat(actualDatasetItem.runSummariesByExperiment()).isNotNull();
            assertThat(actualDatasetItem.runSummariesByExperiment()).containsKey(experimentId.toString());

            var summary = actualDatasetItem.runSummariesByExperiment().get(experimentId.toString());
            assertThat(summary.totalRuns()).isEqualTo(3);
            assertThat(summary.passedRuns()).isEqualTo(2);
            assertThat(summary.status()).isEqualTo(RunStatus.PASSED); // 2 >= passThreshold(2)
        }

        @Test
        @DisplayName("when multi-run suite experiment fails pass_threshold, then runSummaries show failed")
        void find__multiRunSuiteExperiment__passThresholdNotMet__thenRunSummariesFailed() {
            var workspaceName = UUID.randomUUID().toString();
            var apiKey = UUID.randomUUID().toString();
            var workspaceId = UUID.randomUUID().toString();
            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            var dataset = buildDataset();
            var datasetId = createAndAssert(dataset, apiKey, workspaceName);

            var datasetItem = DatasetResourceClient.buildDatasetItem(factory).toBuilder()
                    .datasetId(datasetId)
                    .build();
            datasetResourceClient.createDatasetItems(
                    DatasetItemBatch.builder()
                            .datasetName(dataset.name())
                            .items(List.of(datasetItem))
                            .build(),
                    workspaceName, apiKey);

            // Set execution_policy with passThreshold=3 (all 3 must pass)
            var versions = datasetResourceClient.listVersions(datasetId, apiKey, workspaceName);
            var version1 = versions.content().getFirst();
            var changes = DatasetItemChanges.builder()
                    .baseVersion(version1.id())
                    .executionPolicy(new ExecutionPolicy(3, 3))
                    .build();
            datasetResourceClient.applyDatasetItemChanges(datasetId, changes, false, apiKey, workspaceName);

            var experiment = experimentResourceClient.createPartialExperiment()
                    .evaluationMethod(EvaluationMethod.TEST_SUITE)
                    .datasetName(dataset.name())
                    .optimizationId(null)
                    .build();
            var experimentId = experimentResourceClient.create(experiment, apiKey, workspaceName);

            var trace1 = factory.manufacturePojo(Trace.class);
            var trace2 = factory.manufacturePojo(Trace.class);
            var trace3 = factory.manufacturePojo(Trace.class);
            traceResourceClient.batchCreateTraces(List.of(trace1, trace2, trace3), apiKey, workspaceName);

            experimentResourceClient.createExperimentItem(Set.of(
                    ExperimentItem.builder().experimentId(experimentId)
                            .datasetItemId(datasetItem.id()).traceId(trace1.id()).build(),
                    ExperimentItem.builder().experimentId(experimentId)
                            .datasetItemId(datasetItem.id()).traceId(trace2.id()).build(),
                    ExperimentItem.builder().experimentId(experimentId)
                            .datasetItemId(datasetItem.id()).traceId(trace3.id()).build()),
                    apiKey, workspaceName);

            // Only 2 of 3 runs pass → passedRuns=2 < passThreshold=3
            var scores = List.of(
                    assertionScore(trace1, "check1", BigDecimal.ONE, "ok"),
                    assertionScore(trace2, "check1", BigDecimal.ONE, "ok"),
                    assertionScore(trace3, "check1", BigDecimal.ZERO, "failed"));
            createScoreAndAssert(FeedbackScoreBatch.builder().scores(scores).build(), apiKey, workspaceName);

            var actualPage = datasetResourceClient.getDatasetItemsWithExperimentItems(
                    datasetId, List.of(experimentId), apiKey, workspaceName);

            assertThat(actualPage.content()).hasSize(1);
            var actualDatasetItem = actualPage.content().getFirst();

            // Verify runSummariesByExperiment
            assertThat(actualDatasetItem.runSummariesByExperiment()).isNotNull();
            var summary = actualDatasetItem.runSummariesByExperiment().get(experimentId.toString());
            assertThat(summary.totalRuns()).isEqualTo(3);
            assertThat(summary.passedRuns()).isEqualTo(2);
            assertThat(summary.status()).isEqualTo(RunStatus.FAILED); // 2 < passThreshold(3)
        }

        @Test
        @DisplayName("when comparing two suite experiments with different results, then each has independent runSummaries")
        void find__twoSuiteExperiments__thenIndependentRunSummaries() {
            var workspaceName = UUID.randomUUID().toString();
            var apiKey = UUID.randomUUID().toString();
            var workspaceId = UUID.randomUUID().toString();
            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            var dataset = buildDataset();
            var datasetId = createAndAssert(dataset, apiKey, workspaceName);

            var datasetItem = DatasetResourceClient.buildDatasetItem(factory).toBuilder()
                    .datasetId(datasetId)
                    .build();
            datasetResourceClient.createDatasetItems(
                    DatasetItemBatch.builder()
                            .datasetName(dataset.name())
                            .items(List.of(datasetItem))
                            .build(),
                    workspaceName, apiKey);

            // Suite experiment A
            var experimentA = experimentResourceClient.createPartialExperiment()
                    .evaluationMethod(EvaluationMethod.TEST_SUITE)
                    .datasetName(dataset.name())
                    .optimizationId(null)
                    .build();
            var experimentIdA = experimentResourceClient.create(experimentA, apiKey, workspaceName);

            // Suite experiment B
            var experimentB = experimentResourceClient.createPartialExperiment()
                    .evaluationMethod(EvaluationMethod.TEST_SUITE)
                    .datasetName(dataset.name())
                    .optimizationId(null)
                    .build();
            var experimentIdB = experimentResourceClient.create(experimentB, apiKey, workspaceName);

            var traceA = factory.manufacturePojo(Trace.class);
            var traceB = factory.manufacturePojo(Trace.class);
            traceResourceClient.batchCreateTraces(List.of(traceA, traceB), apiKey, workspaceName);

            experimentResourceClient.createExperimentItem(Set.of(
                    ExperimentItem.builder().experimentId(experimentIdA)
                            .datasetItemId(datasetItem.id()).traceId(traceA.id()).build(),
                    ExperimentItem.builder().experimentId(experimentIdB)
                            .datasetItemId(datasetItem.id()).traceId(traceB.id()).build()),
                    apiKey, workspaceName);

            // Experiment A: assertion passes
            var scoresA = List.of(
                    assertionScore(traceA, "check1", BigDecimal.ONE, "ok"));
            createScoreAndAssert(FeedbackScoreBatch.builder().scores(scoresA).build(), apiKey, workspaceName);

            // Experiment B: assertion fails
            var scoresB = List.of(
                    assertionScore(traceB, "check1", BigDecimal.ZERO, "failed"));
            createScoreAndAssert(FeedbackScoreBatch.builder().scores(scoresB).build(), apiKey, workspaceName);

            var actualPage = datasetResourceClient.getDatasetItemsWithExperimentItems(
                    datasetId, List.of(experimentIdA, experimentIdB), apiKey, workspaceName);

            assertThat(actualPage.content()).hasSize(1);
            var actualDatasetItem = actualPage.content().getFirst();
            assertThat(actualDatasetItem.experimentItems()).hasSize(2);

            // Verify each experiment item has its own status
            var itemA = actualDatasetItem.experimentItems().stream()
                    .filter(ei -> ei.experimentId().equals(experimentIdA))
                    .findFirst().orElseThrow();
            var itemB = actualDatasetItem.experimentItems().stream()
                    .filter(ei -> ei.experimentId().equals(experimentIdB))
                    .findFirst().orElseThrow();

            assertThat(itemA.assertionResults()).hasSize(1);
            assertThat(itemA.assertionResults().getFirst().passed()).isTrue();
            assertThat(itemA.status()).isEqualTo(RunStatus.PASSED);

            assertThat(itemB.assertionResults()).hasSize(1);
            assertThat(itemB.assertionResults().getFirst().passed()).isFalse();
            assertThat(itemB.status()).isEqualTo(RunStatus.FAILED);

            // Each suite experiment has its own independent run summary (passThreshold defaults to 1)
            assertThat(actualDatasetItem.runSummariesByExperiment()).isNotNull().hasSize(2);

            var summaryA = actualDatasetItem.runSummariesByExperiment().get(experimentIdA.toString());
            assertThat(summaryA).isNotNull();
            assertThat(summaryA.totalRuns()).isEqualTo(1);
            assertThat(summaryA.passedRuns()).isEqualTo(1);
            assertThat(summaryA.status()).isEqualTo(RunStatus.PASSED);

            var summaryB = actualDatasetItem.runSummariesByExperiment().get(experimentIdB.toString());
            assertThat(summaryB).isNotNull();
            assertThat(summaryB.totalRuns()).isEqualTo(1);
            assertThat(summaryB.passedRuns()).isEqualTo(0);
            assertThat(summaryB.status()).isEqualTo(RunStatus.FAILED);
        }

        @Test
        @DisplayName("when comparing two experiments on different dataset versions, then return single row with merged experiment items")
        void find__twoExperimentsOnDifferentDatasetVersions__thenSingleMergedRow() {
            var workspaceName = UUID.randomUUID().toString();
            var apiKey = UUID.randomUUID().toString();
            var workspaceId = UUID.randomUUID().toString();
            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            var dataset = buildDataset();
            var datasetId = createAndAssert(dataset, apiKey, workspaceName);

            var datasetItemV1 = DatasetResourceClient.buildDatasetItem(factory).toBuilder()
                    .datasetId(datasetId)
                    .build();
            datasetResourceClient.createDatasetItems(
                    DatasetItemBatch.builder()
                            .datasetName(dataset.name())
                            .items(List.of(datasetItemV1))
                            .batchGroupId(UUID.randomUUID())
                            .build(),
                    workspaceName, apiKey);

            var experimentA = experimentResourceClient.createPartialExperiment()
                    .evaluationMethod(EvaluationMethod.TEST_SUITE)
                    .datasetName(dataset.name())
                    .optimizationId(null)
                    .build();
            var experimentIdA = experimentResourceClient.create(experimentA, apiKey, workspaceName);

            var datasetItemV2 = datasetItemV1.toBuilder()
                    .data(Map.of("query", new TextNode("v2-edited")))
                    .build();
            datasetResourceClient.createDatasetItems(
                    DatasetItemBatch.builder()
                            .datasetName(dataset.name())
                            .items(List.of(datasetItemV2))
                            .batchGroupId(UUID.randomUUID())
                            .build(),
                    workspaceName, apiKey);

            var experimentB = experimentResourceClient.createPartialExperiment()
                    .evaluationMethod(EvaluationMethod.TEST_SUITE)
                    .datasetName(dataset.name())
                    .optimizationId(null)
                    .build();
            var experimentIdB = experimentResourceClient.create(experimentB, apiKey, workspaceName);

            var traceA = factory.manufacturePojo(Trace.class);
            var traceB = factory.manufacturePojo(Trace.class);
            traceResourceClient.batchCreateTraces(List.of(traceA, traceB), apiKey, workspaceName);

            experimentResourceClient.createExperimentItem(Set.of(
                    ExperimentItem.builder().experimentId(experimentIdA)
                            .datasetItemId(datasetItemV1.id()).traceId(traceA.id()).build(),
                    ExperimentItem.builder().experimentId(experimentIdB)
                            .datasetItemId(datasetItemV1.id()).traceId(traceB.id()).build()),
                    apiKey, workspaceName);

            createScoreAndAssert(FeedbackScoreBatch.builder().scores(List.of(
                    assertionScore(traceA, "check1", BigDecimal.ONE, "ok"))).build(), apiKey, workspaceName);
            createScoreAndAssert(FeedbackScoreBatch.builder().scores(List.of(
                    assertionScore(traceB, "check1", BigDecimal.ZERO, "failed"))).build(), apiKey, workspaceName);

            var actualPage = datasetResourceClient.getDatasetItemsWithExperimentItems(
                    datasetId, List.of(experimentIdA, experimentIdB), apiKey, workspaceName);

            assertThat(actualPage.content()).hasSize(1);
            var actualDatasetItem = actualPage.content().getFirst();
            assertThat(actualDatasetItem.datasetItemId()).isEqualTo(datasetItemV1.id());
            assertThat(actualDatasetItem.data()).isEqualTo(datasetItemV2.data());
            assertThat(actualDatasetItem.experimentItems()).hasSize(2);

            var itemA = actualDatasetItem.experimentItems().stream()
                    .filter(ei -> ei.experimentId().equals(experimentIdA))
                    .findFirst().orElseThrow();
            var itemB = actualDatasetItem.experimentItems().stream()
                    .filter(ei -> ei.experimentId().equals(experimentIdB))
                    .findFirst().orElseThrow();

            assertThat(itemA.assertionResults()).hasSize(1);
            assertThat(itemA.assertionResults().getFirst().passed()).isTrue();
            assertThat(itemA.status()).isEqualTo(RunStatus.PASSED);

            assertThat(itemB.assertionResults()).hasSize(1);
            assertThat(itemB.assertionResults().getFirst().passed()).isFalse();
            assertThat(itemB.status()).isEqualTo(RunStatus.FAILED);

            assertThat(actualDatasetItem.runSummariesByExperiment()).isNotNull().hasSize(2);

            var summaryA = actualDatasetItem.runSummariesByExperiment().get(experimentIdA.toString());
            assertThat(summaryA.totalRuns()).isEqualTo(1);
            assertThat(summaryA.passedRuns()).isEqualTo(1);
            assertThat(summaryA.status()).isEqualTo(RunStatus.PASSED);

            var summaryB = actualDatasetItem.runSummariesByExperiment().get(experimentIdB.toString());
            assertThat(summaryB.totalRuns()).isEqualTo(1);
            assertThat(summaryB.passedRuns()).isEqualTo(0);
            assertThat(summaryB.status()).isEqualTo(RunStatus.FAILED);
        }

        @Test
        @DisplayName("OPIK-6177: when one experiment is in experiment_aggregates and another is not, then return single row with merged experiment items")
        void find__oneExperimentAggregatedOneRaw__thenSingleMergedRow() {
            var workspaceName = UUID.randomUUID().toString();
            var apiKey = UUID.randomUUID().toString();
            var workspaceId = UUID.randomUUID().toString();
            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            var dataset = buildDataset();
            var datasetId = createAndAssert(dataset, apiKey, workspaceName);

            int sharedItemCount = 5;
            var sharedItems = IntStream.range(0, sharedItemCount)
                    .mapToObj(i -> DatasetResourceClient.buildDatasetItem(factory).toBuilder()
                            .datasetId(datasetId)
                            .build())
                    .toList();
            datasetResourceClient.createDatasetItems(
                    DatasetItemBatch.builder()
                            .datasetName(dataset.name())
                            .items(sharedItems)
                            .build(),
                    workspaceName, apiKey);

            var experimentAggregated = experimentResourceClient.createPartialExperiment()
                    .datasetName(dataset.name())
                    .optimizationId(null)
                    .build();
            var experimentAggregatedId = experimentResourceClient.create(experimentAggregated, apiKey, workspaceName);

            var experimentRaw = experimentResourceClient.createPartialExperiment()
                    .datasetName(dataset.name())
                    .optimizationId(null)
                    .build();
            var experimentRawId = experimentResourceClient.create(experimentRaw, apiKey, workspaceName);

            var tracesAggregated = IntStream.range(0, sharedItemCount)
                    .mapToObj(i -> factory.manufacturePojo(Trace.class))
                    .toList();
            var tracesRaw = IntStream.range(0, sharedItemCount)
                    .mapToObj(i -> factory.manufacturePojo(Trace.class))
                    .toList();
            var allTraces = new ArrayList<Trace>();
            allTraces.addAll(tracesAggregated);
            allTraces.addAll(tracesRaw);
            traceResourceClient.batchCreateTraces(allTraces, apiKey, workspaceName);

            var experimentItems = new HashSet<ExperimentItem>();
            for (int i = 0; i < sharedItemCount; i++) {
                experimentItems.add(ExperimentItem.builder()
                        .experimentId(experimentAggregatedId)
                        .datasetItemId(sharedItems.get(i).id())
                        .traceId(tracesAggregated.get(i).id())
                        .build());
                experimentItems.add(ExperimentItem.builder()
                        .experimentId(experimentRawId)
                        .datasetItemId(sharedItems.get(i).id())
                        .traceId(tracesRaw.get(i).id())
                        .build());
            }
            experimentResourceClient.createExperimentItem(experimentItems, apiKey, workspaceName);

            // Move ONLY experimentAggregated into experiment_aggregates; experimentRaw stays raw.
            // This is the cross-branch state hasAggregated=true && hasRaw=true.
            experimentAggregatesService.populateAggregations(experimentAggregatedId)
                    .contextWrite(ctx -> ctx
                            .put(RequestContext.USER_NAME, USER)
                            .put(RequestContext.WORKSPACE_ID, workspaceId))
                    .block();

            var actualPage = datasetResourceClient.getDatasetItemsWithExperimentItems(
                    datasetId, List.of(experimentAggregatedId, experimentRawId), apiKey, workspaceName);

            // Without the outer GROUP BY across UNION ALL, each shared id surfaces twice
            // (once per branch with one experiment_item each) → 2 * sharedItemCount rows.
            // With the fix: sharedItemCount rows, each carrying both experiments' items.
            assertThat(actualPage.total()).isEqualTo(sharedItemCount);
            assertThat(actualPage.content()).hasSize(sharedItemCount);

            var expectedIds = sharedItems.stream().map(DatasetItem::id).collect(toSet());
            assertThat(actualPage.content())
                    .extracting(DatasetItem::id)
                    .containsExactlyInAnyOrderElementsOf(expectedIds);

            for (var row : actualPage.content()) {
                assertThat(row.experimentItems())
                        .as("merged row should carry one item per experiment (aggregated + raw)")
                        .hasSize(2)
                        .extracting(ExperimentItem::experimentId)
                        .containsExactlyInAnyOrder(experimentAggregatedId, experimentRawId);
            }
        }

        @Test
        @DisplayName("when a raw experiment trace has several versions, then return the latest trace payload")
        void find__rawExperimentTraceUpdated__thenReturnLatestTracePayload() {
            var workspaceName = UUID.randomUUID().toString();
            var apiKey = UUID.randomUUID().toString();
            var workspaceId = UUID.randomUUID().toString();
            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            var trace = factory.manufacturePojo(Trace.class);
            createAndAssert(trace, workspaceName, apiKey);

            var updatedPayload = factory.manufacturePojo(Trace.class);
            traceResourceClient.updateTrace(trace.id(), TraceUpdate.builder()
                    .projectName(trace.projectName())
                    .input(updatedPayload.input())
                    .output(updatedPayload.output())
                    .metadata(updatedPayload.metadata())
                    .build(), apiKey, workspaceName);

            var dataset = buildDataset();
            var datasetId = createAndAssert(dataset, apiKey, workspaceName);

            var datasetItem = DatasetResourceClient.buildDatasetItem(factory).toBuilder()
                    .datasetId(datasetId)
                    .build();
            datasetResourceClient.createDatasetItems(
                    DatasetItemBatch.builder()
                            .datasetName(dataset.name())
                            .items(List.of(datasetItem))
                            .build(),
                    workspaceName, apiKey);

            var experimentId = experimentResourceClient.create(experimentResourceClient.createPartialExperiment()
                    .datasetName(dataset.name())
                    .optimizationId(null)
                    .build(), apiKey, workspaceName);

            var experimentItem = factory.manufacturePojo(ExperimentItem.class).toBuilder()
                    .experimentId(experimentId)
                    .datasetItemId(datasetItem.id())
                    .traceId(trace.id())
                    .feedbackScores(null)
                    .usage(null)
                    .totalEstimatedCost(null)
                    .executionPolicy(ExecutionPolicy.DEFAULT)
                    .build();
            experimentResourceClient.createExperimentItem(Set.of(experimentItem), apiKey, workspaceName);

            var expectedExperimentItems = List.of(experimentItem.toBuilder()
                    .input(updatedPayload.input())
                    .output(updatedPayload.output())
                    .traceMetadata(updatedPayload.metadata())
                    .duration(DurationUtils.getDurationInMillisWithSubMilliPrecision(
                            trace.startTime(), trace.endTime()))
                    .description(datasetItem.description())
                    .build());

            var actualPage = datasetResourceClient.getDatasetItemsWithExperimentItems(
                    datasetId, List.of(experimentId), apiKey, workspaceName);

            assertThat(actualPage.content()).hasSize(1);
            assertThat(actualPage.content().getFirst().experimentItems())
                    .usingRecursiveComparison()
                    .withComparatorForFields(StatsUtils::closeToEpsilonComparator, "duration")
                    .ignoringFields("feedbackScores", "createdAt", "lastUpdatedAt", "createdBy", "lastUpdatedBy",
                            "comments", "projectName")
                    .isEqualTo(expectedExperimentItems);
        }

    }

    @DisplayName("Find dataset items with experiment items across all dataset experiments")
    @Nested
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class FindDatasetItemsWithAllDatasetExperimentItems {

        private String apiKey;
        private String workspaceName;
        private String workspaceId;

        @BeforeAll
        void setUp() {
            apiKey = UUID.randomUUID().toString();
            workspaceName = UUID.randomUUID().toString();
            workspaceId = UUID.randomUUID().toString();
            mockTargetWorkspace(apiKey, workspaceName, workspaceId);
        }

        private Dataset createDatasetWithItems(List<DatasetItem> items) {
            var dataset = buildDataset();
            dataset = dataset.toBuilder().id(createAndAssert(dataset, apiKey, workspaceName)).build();
            datasetResourceClient.createDatasetItems(
                    DatasetItemBatch.builder().datasetName(dataset.name()).items(items).build(),
                    workspaceName, apiKey);
            return dataset;
        }

        private UUID createExperiment(Dataset dataset) {
            return createExperiment(dataset, ExperimentType.REGULAR);
        }

        private UUID createExperiment(Dataset dataset, ExperimentType type) {
            return experimentResourceClient.create(
                    experimentResourceClient.createPartialExperiment().datasetName(dataset.name()).type(type).build(),
                    apiKey, workspaceName);
        }

        private ExperimentItem createExperimentItem(UUID experimentId, DatasetItem datasetItem) {
            var projectName = RandomStringUtils.secure().nextAlphabetic(20);
            var startTime = Instant.now().truncatedTo(ChronoUnit.MICROS);
            var trace = factory.manufacturePojo(Trace.class).toBuilder()
                    .projectName(projectName)
                    .startTime(startTime)
                    .endTime(startTime.plus(TRACE_DURATION))
                    .build();
            createAndAssert(trace, workspaceName, apiKey);

            var score = factory.manufacturePojo(FeedbackScoreBatchItem.class).toBuilder()
                    .id(trace.id())
                    .projectName(projectName)
                    .projectId(null)
                    .value(BigDecimal.valueOf(RandomUtils.secure().randomInt(0, 100)))
                    .build();
            createScoreAndAssert(FeedbackScoreBatch.builder().scores(List.of(score)).build(), apiKey, workspaceName);

            return expectedExperimentItem(experimentId, datasetItem, trace, score);
        }

        private void createExperimentItems(ExperimentItem... experimentItems) {
            createAndAssert(new ExperimentItemsBatch(Set.of(experimentItems)), apiKey, workspaceName);
        }

        private DatasetVersion firstVersion(UUID datasetId) {
            return datasetResourceClient.listVersions(datasetId, apiKey, workspaceName).content().getFirst();
        }

        private DatasetVersion createVersion(UUID datasetId, DatasetVersion baseVersion) {
            return datasetResourceClient.applyDatasetItemChanges(datasetId,
                    DatasetItemChanges.builder()
                            .baseVersion(baseVersion.id())
                            .addedItems(List.of(DatasetResourceClient.buildDatasetItem(factory)))
                            .build(),
                    false, apiKey, workspaceName);
        }

        private List<ExperimentsComparisonFilter> idFilter(UUID datasetItemId) {
            return List.of(new ExperimentsComparisonFilter(
                    "id", FieldType.STRING_EXACT, Operator.EQUAL, null, datasetItemId.toString()));
        }

        private DatasetItemPage getPage(UUID datasetId, List<String> datasetVersions,
                List<ExperimentsComparisonFilter> filters) {
            var datasetVersionsParam = datasetVersions == null ? null : JsonUtils.writeValueAsString(datasetVersions);
            try (var response = datasetResourceClient.callGetDatasetItemsWithExperimentItems(
                    datasetId, null, datasetVersionsParam, 100, filters, apiKey, workspaceName)) {
                assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_OK);
                return response.readEntity(DatasetItemPage.class);
            }
        }

        private void assertItemWithExperimentItems(DatasetItemPage actualPage, DatasetItem expectedItem,
                ExperimentItem... expectedExperimentItems) {
            assertPage(List.of(expectedItem), actualPage.content());
            assertExperimentItems(actualPage.content().getFirst().experimentItems(), expectedExperimentItems);
        }

        private void assertStreamedExperimentItems(List<ExperimentItem> actualExperimentItems,
                List<DatasetItem> datasetItems, ExperimentItem... expectedExperimentItems) {
            var dataByItemId = datasetItems.stream().collect(toMap(DatasetItem::id, DatasetItem::data));
            assertExperimentItems(actualExperimentItems, Arrays.stream(expectedExperimentItems)
                    .map(item -> item.toBuilder().datasetItemData(dataByItemId.get(item.datasetItemId())).build())
                    .toArray(ExperimentItem[]::new));
        }

        private void assertExperimentItems(List<ExperimentItem> actualExperimentItems,
                ExperimentItem... expectedExperimentItems) {
            assertThat(actualExperimentItems)
                    .usingRecursiveFieldByFieldElementComparatorIgnoringFields(IGNORED_FIELDS_LIST)
                    .containsExactlyInAnyOrder(expectedExperimentItems);

            var expectedById = Arrays.stream(expectedExperimentItems)
                    .collect(toMap(ExperimentItem::id, Function.identity()));
            for (var actualExperimentItem : actualExperimentItems) {
                var actualFeedbackScores = assertFeedbackScoresIgnoredFieldsAndSetThemToNull(
                        actualExperimentItem, USER).feedbackScores();
                assertThat(actualFeedbackScores)
                        .usingRecursiveFieldByFieldElementComparator(RecursiveComparisonConfiguration.builder()
                                .withComparatorForType(BigDecimal::compareTo, BigDecimal.class)
                                .build())
                        .isEqualTo(expectedById.get(actualExperimentItem.id()).feedbackScores());
            }
        }

        @Test
        @DisplayName("when experiment_ids is omitted, then return results from every experiment on the dataset")
        void findWhenExperimentIdsOmitted() {
            var targetItem = DatasetResourceClient.buildDatasetItem(factory);
            var otherItem = DatasetResourceClient.buildDatasetItem(factory);
            var dataset = createDatasetWithItems(List.of(targetItem, otherItem));

            var experimentId1 = createExperiment(dataset);
            var experimentId2 = createExperiment(dataset);
            var otherDatasetExperimentId = createExperiment(
                    createDatasetWithItems(List.of(DatasetResourceClient.buildDatasetItem(factory))));

            var expectedExperimentItem1 = createExperimentItem(experimentId1, targetItem);
            var expectedExperimentItem2 = createExperimentItem(experimentId2, targetItem);
            createExperimentItems(
                    expectedExperimentItem1,
                    expectedExperimentItem2,
                    createExperimentItem(experimentId1, otherItem),
                    createExperimentItem(otherDatasetExperimentId, targetItem));

            var actualPage = getPage(dataset.id(), null, idFilter(targetItem.id()));

            assertItemWithExperimentItems(actualPage, targetItem, expectedExperimentItem1, expectedExperimentItem2);
        }

        @ParameterizedTest
        @EnumSource(value = ExperimentType.class, names = "REGULAR", mode = EnumSource.Mode.EXCLUDE)
        @DisplayName("when experiment_ids is omitted, then exclude optimizer experiments")
        void findWhenExperimentIdsOmittedThenExcludeOptimizerExperiments(ExperimentType optimizerType) {
            var targetItem = DatasetResourceClient.buildDatasetItem(factory);
            var dataset = createDatasetWithItems(List.of(targetItem));
            var regularExperimentId = createExperiment(dataset);
            var optimizerExperimentId = createExperiment(dataset, optimizerType);

            var expectedExperimentItem = createExperimentItem(regularExperimentId, targetItem);
            createExperimentItems(expectedExperimentItem, createExperimentItem(optimizerExperimentId, targetItem));

            var actualPage = getPage(dataset.id(), null, idFilter(targetItem.id()));

            assertItemWithExperimentItems(actualPage, targetItem, expectedExperimentItem);
        }

        @Test
        @DisplayName("when dataset_versions is set, then return results only from experiments run against them")
        void findWhenDatasetVersionsSet() {
            var targetItem = DatasetResourceClient.buildDatasetItem(factory);
            var dataset = createDatasetWithItems(List.of(targetItem));
            var datasetId = dataset.id();
            var experimentOnVersion1 = createExperiment(dataset);
            var version1 = firstVersion(datasetId);
            var version2 = createVersion(datasetId, version1);
            var experimentOnVersion2 = createExperiment(dataset);
            createVersion(datasetId, version2);
            var experimentOnVersion3 = createExperiment(dataset);

            var expectedOnVersion1 = createExperimentItem(experimentOnVersion1, targetItem);
            var expectedOnVersion2 = createExperimentItem(experimentOnVersion2, targetItem);
            var expectedOnVersion3 = createExperimentItem(experimentOnVersion3, targetItem);
            createExperimentItems(expectedOnVersion1, expectedOnVersion2, expectedOnVersion3);

            var filters = idFilter(targetItem.id());
            assertItemWithExperimentItems(getPage(datasetId, List.of(version1.versionHash()), filters),
                    targetItem, expectedOnVersion1);
            assertItemWithExperimentItems(
                    getPage(datasetId, List.of(version1.versionHash(), version2.versionHash()), filters),
                    targetItem, expectedOnVersion1, expectedOnVersion2);
            assertItemWithExperimentItems(
                    getPage(datasetId, List.of(version2.versionHash(), DatasetVersionService.LATEST_TAG), filters),
                    targetItem, expectedOnVersion2, expectedOnVersion3);
            assertItemWithExperimentItems(getPage(datasetId, null, filters),
                    targetItem, expectedOnVersion1, expectedOnVersion2, expectedOnVersion3);
        }

        @ParameterizedTest
        @ValueSource(strings = {"[\"unknown-version\"]", "[\"latest\", \"unknown-version\"]"})
        @DisplayName("when any of dataset_versions does not exist, then return not found")
        void findWhenDatasetVersionNotFound(String datasetVersions) {
            var dataset = createDatasetWithItems(List.of(DatasetResourceClient.buildDatasetItem(factory)));

            try (var response = datasetResourceClient.callGetDatasetItemsWithExperimentItems(
                    dataset.id(), null, datasetVersions, null, null, apiKey, workspaceName)) {
                assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_NOT_FOUND);
            }
        }

        @Test
        @DisplayName("when the dataset has no experiments, then return an empty page")
        void findWhenDatasetHasNoExperiments() {
            var dataset = createDatasetWithItems(List.of(DatasetResourceClient.buildDatasetItem(factory)));
            var datasetId = dataset.id();

            var actualPage = getPage(datasetId, null, null);

            assertThat(actualPage.content()).isEmpty();
            assertThat(actualPage.total()).isZero();
        }

        @Test
        @DisplayName("when experiment_ids is set, then size is not bound by the all-experiments cap")
        void findWhenExperimentIdsSetThenSizeAboveAllExperimentsCapAccepted() {
            var targetItem = DatasetResourceClient.buildDatasetItem(factory);
            var dataset = createDatasetWithItems(List.of(targetItem));
            var experimentId = createExperiment(dataset);
            var expectedExperimentItem = createExperimentItem(experimentId, targetItem);
            createExperimentItems(expectedExperimentItem);

            // The SDK pages this endpoint at 2000 with explicit experiment_ids
            try (var response = datasetResourceClient.callGetDatasetItemsWithExperimentItems(
                    dataset.id(), JsonUtils.writeValueAsString(List.of(experimentId)), null, 2000, null,
                    apiKey, workspaceName)) {
                assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_OK);
                assertItemWithExperimentItems(response.readEntity(DatasetItemPage.class), targetItem,
                        expectedExperimentItem);
            }
        }

        Stream<Arguments> findWhenInvalidParams() {
            return Stream.of(
                    arguments("[]", null, null, "experiment_ids cannot be empty"),
                    arguments(" ", null, null, "experiment_ids cannot be empty"),
                    arguments(JsonUtils.writeValueAsString(List.of(GENERATOR.generate())), "[\"v1\"]", null,
                            "dataset_versions can only be used when experiment_ids is omitted"),
                    arguments(null, "[]", null, "dataset_versions cannot be empty"),
                    arguments(null, "[\" \"]", null, "dataset_versions must not contain blank values"),
                    arguments(null, JsonUtils.writeValueAsString(IntStream.rangeClosed(0, 20)
                            .mapToObj(i -> "v" + i).toList()), null, "dataset_versions must have at most 20 values"),
                    arguments(null, "v1", null, "Invalid query param dataset_versions 'v1'"),
                    arguments(null, null, 101, "size must be at most 100 when experiment_ids is omitted"));
        }

        @ParameterizedTest
        @MethodSource
        @DisplayName("when params are invalid, then return bad request")
        void findWhenInvalidParams(String experimentIds, String datasetVersions, Integer size,
                String expectedError) {
            try (var response = datasetResourceClient.callGetDatasetItemsWithExperimentItems(
                    GENERATOR.generate(), experimentIds, datasetVersions, size, null, apiKey, workspaceName)) {
                assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_BAD_REQUEST);
                assertThat(response.readEntity(io.dropwizard.jersey.errors.ErrorMessage.class).getMessage())
                        .isEqualTo(expectedError);
            }
        }

        // Reads every page the way a generic stream client does: sends only the last row's id, until a page comes back
        // shorter than the limit
        private List<ExperimentItem> streamAll(DatasetExperimentItemStreamRequest request) {
            var allItems = new ArrayList<ExperimentItem>();
            var pageRequest = request;
            for (int pageCount = 0; pageCount < 50; pageCount++) {
                var page = datasetResourceClient.streamDatasetExperimentItems(pageRequest, apiKey, workspaceName);
                allItems.addAll(page);
                if (page.size() < pageRequest.limit()) {
                    return allItems;
                }
                pageRequest = pageRequest.toBuilder()
                        .lastRetrievedId(page.getLast().id())
                        .build();
            }
            throw new AssertionError("stream did not end within 50 pages");
        }

        private List<UUID> inStreamOrder(List<ExperimentItem> experimentItems) {
            return experimentItems.stream()
                    .sorted(Comparator.comparing((ExperimentItem item) -> item.experimentId().toString())
                            .thenComparing(item -> item.datasetItemId().toString())
                            .thenComparing(item -> item.id().toString())
                            .reversed())
                    .map(ExperimentItem::id)
                    .toList();
        }

        @ParameterizedTest
        @CsvSource({"5, 1", "3, 3"})
        @DisplayName("when streaming by dataset name, then return every experiment item exactly once in key order")
        void streamWhenPagedThenEveryItemOnceInKeyOrder(int itemCount, int experimentCount) {
            var datasetItems = IntStream.range(0, itemCount)
                    .mapToObj(i -> DatasetResourceClient.buildDatasetItem(factory))
                    .toList();
            var dataset = createDatasetWithItems(datasetItems);
            var otherDatasetExperimentId = createExperiment(
                    createDatasetWithItems(List.of(DatasetResourceClient.buildDatasetItem(factory))));

            var expectedExperimentItems = new ArrayList<ExperimentItem>();
            for (int i = 0; i < experimentCount; i++) {
                var experimentId = createExperiment(dataset);
                datasetItems.forEach(item -> expectedExperimentItems.add(createExperimentItem(experimentId, item)));
            }
            var allExperimentItems = new ArrayList<>(expectedExperimentItems);
            allExperimentItems.add(createExperimentItem(otherDatasetExperimentId, datasetItems.getFirst()));
            createExperimentItems(allExperimentItems.toArray(ExperimentItem[]::new));

            var actualExperimentItems = streamAll(DatasetExperimentItemStreamRequest.builder()
                    .datasetName(dataset.name())
                    .limit(2)
                    .build());

            assertThat(actualExperimentItems)
                    .extracting(ExperimentItem::id)
                    .containsExactlyElementsOf(inStreamOrder(expectedExperimentItems));
            assertStreamedExperimentItems(actualExperimentItems, datasetItems,
                    expectedExperimentItems.toArray(ExperimentItem[]::new));
        }

        @Test
        @DisplayName("when aggregated and raw experiments are mixed, then stream the same items the paged mode returns")
        void streamWhenAggregatedAndRawExperimentsThenMatchPagedMode() {
            var datasetItems = IntStream.range(0, 3)
                    .mapToObj(i -> DatasetResourceClient.buildDatasetItem(factory))
                    .toList();
            var dataset = createDatasetWithItems(datasetItems);
            var aggregatedExperimentId = createExperiment(dataset);
            var version1 = firstVersion(dataset.id());
            var version2 = createVersion(dataset.id(), version1);
            var rawExperimentId = createExperiment(dataset);
            createVersion(dataset.id(), version2);
            var outOfScopeExperimentId = createExperiment(dataset);
            var expectedExperimentItems = datasetItems.stream()
                    .flatMap(item -> Stream.of(createExperimentItem(aggregatedExperimentId, item),
                            createExperimentItem(rawExperimentId, item)))
                    .toList();
            var allExperimentItems = new ArrayList<>(expectedExperimentItems);
            datasetItems.forEach(item -> allExperimentItems.add(createExperimentItem(outOfScopeExperimentId, item)));
            createExperimentItems(allExperimentItems.toArray(ExperimentItem[]::new));
            experimentAggregatesService.populateAggregations(aggregatedExperimentId)
                    .contextWrite(ctx -> ctx
                            .put(RequestContext.USER_NAME, USER)
                            .put(RequestContext.WORKSPACE_ID, workspaceId))
                    .block();

            var datasetVersions = List.of(version1.versionHash(), version2.versionHash());
            var actualExperimentItems = streamAll(DatasetExperimentItemStreamRequest.builder()
                    .datasetId(dataset.id())
                    .datasetVersions(Set.copyOf(datasetVersions))
                    .limit(2)
                    .build());

            var pagedItems = getPage(dataset.id(), datasetVersions, null).content();
            var pagedExperimentItems = pagedItems.stream()
                    .flatMap(item -> item.experimentItems().stream())
                    .toList();
            assertThat(pagedExperimentItems)
                    .extracting(ExperimentItem::id)
                    .containsExactlyInAnyOrderElementsOf(inStreamOrder(expectedExperimentItems));
            assertThat(actualExperimentItems)
                    .extracting(ExperimentItem::id)
                    .containsExactlyElementsOf(inStreamOrder(expectedExperimentItems));
            assertThat(actualExperimentItems)
                    .usingRecursiveFieldByFieldElementComparator(RecursiveComparisonConfiguration.builder()
                            .withComparatorForType(BigDecimal::compareTo, BigDecimal.class)
                            .withIgnoredFields("datasetItemData")
                            .build())
                    .containsExactlyInAnyOrderElementsOf(pagedExperimentItems);
            var pagedDataByItemId = pagedItems.stream().collect(toMap(DatasetItem::id, DatasetItem::data));
            assertThat(actualExperimentItems).allSatisfy(item -> assertThat(item.datasetItemData())
                    .isNotEmpty()
                    .isEqualTo(pagedDataByItemId.get(item.datasetItemId())));
        }

        @Test
        @DisplayName("when every experiment is aggregated and its items point at legacy version row ids, then page every item exactly once")
        void streamWhenAllExperimentsAggregatedWithLegacyItemIdsThenEveryItemOnce() {
            var datasetItems = IntStream.range(0, 5)
                    .mapToObj(i -> DatasetResourceClient.buildDatasetItem(factory))
                    .toList();
            var dataset = createDatasetWithItems(datasetItems);
            // A delta rewrites the version and mints a new row id per item, so each row id differs from its stable
            // dataset_item_id: the id a legacy experiment item stores
            var latestVersion = createVersion(dataset.id(), firstVersion(dataset.id()));
            var rowIdByStableId = readRowIdsByStableId(dataset.id(), latestVersion.id());
            assertThat(datasetItems)
                    .as("every item needs a row id different from its stable id, or there is no legacy id to page")
                    .allSatisfy(item -> assertThat(rowIdByStableId.get(item.id())).isNotEqualTo(item.id()));

            var experimentId = createExperiment(dataset);
            var experimentItems = datasetItems.stream()
                    .map(item -> createExperimentItem(experimentId, item).toBuilder()
                            .datasetItemId(rowIdByStableId.get(item.id()))
                            .build())
                    .toList();
            createExperimentItems(experimentItems.toArray(ExperimentItem[]::new));
            var expectedIds = experimentItems.stream().map(ExperimentItem::id).toList();
            var request = DatasetExperimentItemStreamRequest.builder().datasetId(dataset.id()).limit(1).build();

            assertThat(streamAll(request))
                    .as("raw experiment with legacy item ids")
                    .extracting(ExperimentItem::id)
                    .containsExactlyInAnyOrderElementsOf(expectedIds);

            // Aggregation stores the stable id in experiment_item_aggregates while experiment_items keeps the legacy
            // row id, so the two tables disagree on the cursor row's dataset_item_id. With the only experiment
            // aggregated, the raw branch (the only one that reads traces) isn't rendered at all
            experimentAggregatesService.populateAggregations(experimentId)
                    .contextWrite(ctx -> ctx
                            .put(RequestContext.USER_NAME, USER)
                            .put(RequestContext.WORKSPACE_ID, workspaceId))
                    .block();

            assertThat(streamAll(request))
                    .as("the same experiment, aggregated")
                    .extracting(ExperimentItem::id)
                    .containsExactlyInAnyOrderElementsOf(expectedIds);
        }

        private Map<UUID, UUID> readRowIdsByStableId(UUID datasetId, UUID versionId) {
            return clickHouseTemplate.nonTransaction(connection -> Flux
                    .from(connection.createStatement("""
                            SELECT dataset_item_id, id
                            FROM dataset_item_versions FINAL
                            WHERE workspace_id = :workspace_id
                            AND dataset_id = :dataset_id
                            AND dataset_version_id = :version_id
                            """)
                            .bind("workspace_id", workspaceId)
                            .bind("dataset_id", datasetId.toString())
                            .bind("version_id", versionId.toString())
                            .execute())
                    .flatMap(result -> result.map((row, metadata) -> Map.entry(
                            row.get("dataset_item_id", UUID.class), row.get("id", UUID.class))))
                    .collectMap(Map.Entry::getKey, Map.Entry::getValue))
                    .block();
        }

        @Test
        @DisplayName("when dataset_versions and an id filter are set, then stream only those experiment items")
        void streamWhenDatasetVersionsAndIdFilterSet() {
            var targetItem = DatasetResourceClient.buildDatasetItem(factory);
            var otherItem = DatasetResourceClient.buildDatasetItem(factory);
            var dataset = createDatasetWithItems(List.of(targetItem, otherItem));
            var datasetId = dataset.id();
            var experimentOnVersion1 = createExperiment(dataset);
            var version1 = firstVersion(datasetId);
            var version2 = createVersion(datasetId, version1);
            var experimentOnVersion2 = createExperiment(dataset);
            createVersion(datasetId, version2);
            var experimentOnVersion3 = createExperiment(dataset);

            var expectedOnVersion1 = createExperimentItem(experimentOnVersion1, targetItem);
            var expectedOnVersion2 = createExperimentItem(experimentOnVersion2, targetItem);
            var expectedOnVersion3 = createExperimentItem(experimentOnVersion3, targetItem);
            createExperimentItems(expectedOnVersion1, expectedOnVersion2, expectedOnVersion3,
                    createExperimentItem(experimentOnVersion1, otherItem),
                    createExperimentItem(experimentOnVersion2, otherItem));

            var request = DatasetExperimentItemStreamRequest.builder()
                    .datasetId(datasetId)
                    .filters(JsonUtils.writeValueAsString(idFilter(targetItem.id())))
                    .build();

            var targetItems = List.of(targetItem);
            assertStreamedExperimentItems(
                    streamAll(request.toBuilder().datasetVersions(Set.of(version1.versionHash())).build()),
                    targetItems, expectedOnVersion1);
            assertStreamedExperimentItems(
                    streamAll(request.toBuilder()
                            .datasetVersions(Set.of(version1.versionHash(), version2.versionHash())).build()),
                    targetItems, expectedOnVersion1, expectedOnVersion2);
            assertStreamedExperimentItems(
                    streamAll(request.toBuilder()
                            .datasetVersions(Set.of(version2.versionHash(), DatasetVersionService.LATEST_TAG))
                            .build()),
                    targetItems, expectedOnVersion2, expectedOnVersion3);
            assertStreamedExperimentItems(streamAll(request), targetItems, expectedOnVersion1, expectedOnVersion2,
                    expectedOnVersion3);
        }

        @ParameterizedTest
        @EnumSource(value = ExperimentType.class, names = "REGULAR", mode = EnumSource.Mode.EXCLUDE)
        @DisplayName("when streaming, then exclude optimizer experiments")
        void streamWhenOptimizerExperimentsThenExclude(ExperimentType optimizerType) {
            var targetItem = DatasetResourceClient.buildDatasetItem(factory);
            var dataset = createDatasetWithItems(List.of(targetItem));
            var regularExperimentId = createExperiment(dataset);
            var optimizerExperimentId = createExperiment(dataset, optimizerType);

            var expectedExperimentItem = createExperimentItem(regularExperimentId, targetItem);
            createExperimentItems(expectedExperimentItem, createExperimentItem(optimizerExperimentId, targetItem));

            assertStreamedExperimentItems(
                    streamAll(DatasetExperimentItemStreamRequest.builder().datasetId(dataset.id()).build()),
                    List.of(targetItem), expectedExperimentItem);
        }

        @ParameterizedTest
        @ValueSource(booleans = {true, false})
        @DisplayName("when the cursor's experiment item was deleted, then resume from its experiment with the hint, or restart without it")
        void streamWhenCursorItemDeleted(boolean withExperimentHint) {
            var datasetItems = IntStream.range(0, 2)
                    .mapToObj(i -> DatasetResourceClient.buildDatasetItem(factory))
                    .toList();
            var dataset = createDatasetWithItems(datasetItems);
            var olderExperimentId = createExperiment(dataset);
            var newerExperimentId = createExperiment(dataset);
            var experimentItems = Stream.of(olderExperimentId, newerExperimentId)
                    .flatMap(experimentId -> datasetItems.stream()
                            .map(item -> createExperimentItem(experimentId, item)))
                    .toList();
            createExperimentItems(experimentItems.toArray(ExperimentItem[]::new));
            var request = DatasetExperimentItemStreamRequest.builder().datasetId(dataset.id()).limit(1).build();

            // The newer experiment streams first, so the first row of the older one sits after it
            var streamOrder = streamAll(request);
            var cursorItem = streamOrder.stream()
                    .filter(item -> item.experimentId().equals(olderExperimentId))
                    .findFirst()
                    .orElseThrow();
            experimentResourceClient.deleteExperimentItems(Set.of(cursorItem.id()), apiKey, workspaceName);

            var remainingExperimentItems = streamAll(request.toBuilder()
                    .lastRetrievedExperimentId(withExperimentHint ? olderExperimentId : null)
                    .lastRetrievedId(cursorItem.id())
                    .build());

            var expectedRemaining = experimentItems.stream()
                    .filter(item -> !item.id().equals(cursorItem.id()))
                    .filter(item -> !withExperimentHint || item.experimentId().equals(olderExperimentId))
                    .toArray(ExperimentItem[]::new);
            assertStreamedExperimentItems(remainingExperimentItems, datasetItems, expectedRemaining);
        }

        @Test
        @DisplayName("when the dataset has no experiments, then stream nothing")
        void streamWhenDatasetHasNoExperiments() {
            var dataset = createDatasetWithItems(List.of(DatasetResourceClient.buildDatasetItem(factory)));

            assertThat(streamAll(DatasetExperimentItemStreamRequest.builder().datasetId(dataset.id()).build()))
                    .isEmpty();
        }

        Stream<Arguments> streamWhenNotFound() {
            return Stream.of(
                    arguments(DatasetExperimentItemStreamRequest.builder().datasetId(GENERATOR.generate()).build()),
                    arguments(DatasetExperimentItemStreamRequest.builder()
                            .datasetName(RandomStringUtils.secure().nextAlphanumeric(20)).build()));
        }

        @ParameterizedTest
        @MethodSource
        @DisplayName("when the dataset does not exist, then return not found")
        void streamWhenNotFound(DatasetExperimentItemStreamRequest request) {
            try (var response = datasetResourceClient.callStreamDatasetExperimentItems(request, apiKey,
                    workspaceName)) {
                assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_NOT_FOUND);
            }
        }

        @Test
        @DisplayName("when any of dataset_versions does not exist, then return not found")
        void streamWhenDatasetVersionNotFound() {
            var dataset = createDatasetWithItems(List.of(DatasetResourceClient.buildDatasetItem(factory)));
            var request = DatasetExperimentItemStreamRequest.builder()
                    .datasetId(dataset.id())
                    .datasetVersions(Set.of(DatasetVersionService.LATEST_TAG, "unknown-version"))
                    .build();

            try (var response = datasetResourceClient.callStreamDatasetExperimentItems(request, apiKey,
                    workspaceName)) {
                assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_NOT_FOUND);
            }
        }

        Stream<Arguments> streamWhenInvalidRequest() {
            var datasetId = GENERATOR.generate();
            var valid = DatasetExperimentItemStreamRequest.builder().datasetId(datasetId).build();
            return Stream.of(
                    arguments(valid.toBuilder().limit(2001).build(), "limit must be less than or equal to 2000"),
                    arguments(valid.toBuilder().limit(0).build(), "limit must be greater than or equal to 1"),
                    arguments(valid.toBuilder().lastRetrievedExperimentId(GENERATOR.generate()).build(),
                            "cursorComplete last_retrieved_experiment_id requires last_retrieved_id"),
                    arguments(valid.toBuilder().datasetId(null).build(),
                            "datasetIdentified exactly one of dataset_id or dataset_name must be set"),
                    arguments(valid.toBuilder().datasetName("dataset").build(),
                            "datasetIdentified exactly one of dataset_id or dataset_name must be set"),
                    arguments(valid.toBuilder().datasetId(null).datasetName(" ").build(),
                            "datasetName must not be blank"),
                    arguments(valid.toBuilder().projectName("").build(), "projectName must not be blank"),
                    arguments(valid.toBuilder().datasetVersions(Set.of()).build(),
                            "datasetVersions size must be between 1 and 20"),
                    arguments(valid.toBuilder().datasetVersions(IntStream.rangeClosed(0, 20)
                            .mapToObj(i -> "v" + i).collect(Collectors.toSet())).build(),
                            "datasetVersions size must be between 1 and 20"),
                    arguments(valid.toBuilder().datasetVersions(Set.of(" ")).build(),
                            "datasetVersions[].<iterable element> must not be blank"));
        }

        @ParameterizedTest
        @MethodSource
        @DisplayName("when the request is invalid, then return unprocessable entity")
        void streamWhenInvalidRequest(DatasetExperimentItemStreamRequest request, String expectedError) {
            try (var response = datasetResourceClient.callStreamDatasetExperimentItems(request, apiKey,
                    workspaceName)) {
                assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_UNPROCESSABLE_ENTITY);
                // The endpoint produces octet-stream, so the error body has to be parsed by hand
                var errorMessage = JsonUtils.readValue(response.readEntity(String.class), ErrorMessage.class);
                assertThat(errorMessage.errors()).containsExactly(expectedError);
            }
        }
    }

    @DisplayName("Find dataset items with experiment items sorting test")
    @Nested
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class FindDatasetItemsWithExperimentItemsSortingTest {

        @ParameterizedTest
        @MethodSource
        @DisplayName("when sorting dataset items with experiment items, then return items sorted by valid fields")
        void findDatasetItemsWithExperimentItems__whenSorting__thenReturnItemsSortedByValidFields(
                SortingField sorting) {

            String workspaceName = UUID.randomUUID().toString();
            String apiKey = UUID.randomUUID().toString();
            String workspaceId = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            // Create dataset
            var dataset = buildDataset().toBuilder().id(null).build();
            var datasetId = createAndAssert(dataset, apiKey, workspaceName);

            // Create project and traces
            String projectName = GENERATOR.generate().toString();
            List<Trace> traces = IntStream.range(0, 5)
                    .mapToObj(i -> factory.manufacturePojo(Trace.class).toBuilder()
                            .projectName(projectName)
                            .build())
                    .toList();

            traces.forEach(trace -> createAndAssert(trace, workspaceName, apiKey));

            // Create dataset items
            var datasetItemBatch = DatasetResourceClient.buildDatasetItemBatch(factory).toBuilder()
                    .datasetId(datasetId)
                    .items(traces.stream()
                            .map(trace -> DatasetResourceClient.buildDatasetItem(factory).toBuilder()
                                    .datasetId(datasetId)
                                    .traceId(trace.id())
                                    .spanId(null)
                                    .source(DatasetItemSource.TRACE)
                                    .build())
                            .toList())
                    .build();

            putAndAssert(datasetItemBatch, workspaceName, apiKey);

            // Create experiment
            var experiment = experimentResourceClient.createPartialExperiment()
                    .datasetName(dataset.name())
                    .build();

            createAndAssert(experiment, apiKey, workspaceName);

            // Create experiment items
            var experimentItems = IntStream.range(0, traces.size())
                    .mapToObj(i -> factory.manufacturePojo(ExperimentItem.class).toBuilder()
                            .experimentId(experiment.id())
                            .datasetItemId(datasetItemBatch.items().get(i).id())
                            .traceId(traces.get(i).id())
                            .build())
                    .collect(Collectors.toSet());

            createAndAssert(new ExperimentItemsBatch(experimentItems), apiKey, workspaceName);

            // Fetch dataset items with sorting (first call)
            var sortingParam = URLEncoder.encode(JsonUtils.writeValueAsString(List.of(sorting)),
                    StandardCharsets.UTF_8);
            var experimentIdsParam = JsonUtils.writeValueAsString(List.of(experiment.id()));

            List<UUID> firstFetchIds;
            try (var actualResponse = client.target(BASE_RESOURCE_URI.formatted(baseURI))
                    .path(datasetId.toString())
                    .path(DATASET_ITEMS_WITH_EXPERIMENT_ITEMS_PATH)
                    .queryParam("page", 1)
                    .queryParam("size", 10)
                    .queryParam("experiment_ids", experimentIdsParam)
                    .queryParam("sorting", sortingParam)
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, apiKey)
                    .header(WORKSPACE_HEADER, workspaceName)
                    .get()) {

                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(200);
                assertThat(actualResponse.hasEntity()).isTrue();

                var actualPage = actualResponse.readEntity(DatasetItemPage.class);
                assertThat(actualPage.content()).isNotEmpty();
                assertThat(actualPage.content()).hasSize(5);

                firstFetchIds = actualPage.content().stream().map(DatasetItem::id).toList();
            }

            // Fetch again to verify deterministic ordering (second call)
            List<UUID> secondFetchIds;
            try (var actualResponse = client.target(BASE_RESOURCE_URI.formatted(baseURI))
                    .path(datasetId.toString())
                    .path(DATASET_ITEMS_WITH_EXPERIMENT_ITEMS_PATH)
                    .queryParam("page", 1)
                    .queryParam("size", 10)
                    .queryParam("experiment_ids", experimentIdsParam)
                    .queryParam("sorting", sortingParam)
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, apiKey)
                    .header(WORKSPACE_HEADER, workspaceName)
                    .get()) {

                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(200);
                assertThat(actualResponse.hasEntity()).isTrue();

                var actualPage = actualResponse.readEntity(DatasetItemPage.class);
                assertThat(actualPage.content()).isNotEmpty();

                secondFetchIds = actualPage.content().stream().map(DatasetItem::id).toList();
            }

            // Verify sorting is deterministic - both fetches should return the same order
            assertThat(firstFetchIds).containsExactlyElementsOf(secondFetchIds);
        }

        @ParameterizedTest
        @ValueSource(strings = {
                "output.x'",
                "output.a'b",
                "input.k\"v",
                "metadata.m\\path",
                "output.o';"
        })
        @DisplayName("when sorting by a JSON key containing special characters, then items are sorted by that key")
        void findDatasetItemsWithExperimentItems__whenSortingByJsonKeyWithSpecialCharacters__thenSortedByThatKey(
                String jsonKeyField) {

            String workspaceName = UUID.randomUUID().toString();
            String apiKey = UUID.randomUUID().toString();
            String workspaceId = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            var dataset = buildDataset().toBuilder().id(null).build();
            var datasetId = createAndAssert(dataset, apiKey, workspaceName);

            // Namespace (output/input/metadata) and the JSON key (with special characters) being sorted on.
            String namespace = jsonKeyField.substring(0, jsonKeyField.indexOf('.'));
            String jsonKey = jsonKeyField.substring(jsonKeyField.indexOf('.') + 1);

            // Seed each trace with a DISTINCT, sortable value stored under exactly that key, so the
            // assertions below prove the key is actually used for ordering (not ignored/missing/constant).
            // Values 10..50 are assigned to item indices 0..4 (equal-length numeric strings sort in
            // numeric order under JSONExtractRaw's raw-string comparison).
            String projectName = GENERATOR.generate().toString();
            int count = 5;
            List<Trace> traces = IntStream.range(0, count)
                    .mapToObj(i -> {
                        var value = JsonUtils.valueToTree(Map.of(jsonKey, (i + 1) * 10));
                        var builder = factory.manufacturePojo(Trace.class).toBuilder().projectName(projectName);
                        switch (namespace) {
                            case "output" -> builder.output(value);
                            case "input" -> builder.input(value);
                            case "metadata" -> builder.metadata(value);
                            default -> throw new IllegalStateException("Unexpected namespace: " + namespace);
                        }
                        return builder.build();
                    })
                    .toList();

            traces.forEach(trace -> createAndAssert(trace, workspaceName, apiKey));

            var datasetItemBatch = DatasetResourceClient.buildDatasetItemBatch(factory).toBuilder()
                    .datasetId(datasetId)
                    .items(traces.stream()
                            .map(trace -> DatasetResourceClient.buildDatasetItem(factory).toBuilder()
                                    .datasetId(datasetId)
                                    .traceId(trace.id())
                                    .spanId(null)
                                    .source(DatasetItemSource.TRACE)
                                    .build())
                            .toList())
                    .build();

            putAndAssert(datasetItemBatch, workspaceName, apiKey);

            var experiment = experimentResourceClient.createPartialExperiment()
                    .datasetName(dataset.name())
                    .build();

            createAndAssert(experiment, apiKey, workspaceName);

            var experimentItems = IntStream.range(0, traces.size())
                    .mapToObj(i -> factory.manufacturePojo(ExperimentItem.class).toBuilder()
                            .experimentId(experiment.id())
                            .datasetItemId(datasetItemBatch.items().get(i).id())
                            .traceId(traces.get(i).id())
                            .build())
                    .collect(Collectors.toSet());

            createAndAssert(new ExperimentItemsBatch(experimentItems), apiKey, workspaceName);

            var experimentIdsParam = JsonUtils.writeValueAsString(List.of(experiment.id()));

            // Baseline fetch (no sorting) to capture the full DatasetItem objects exactly as the API returns them.
            List<DatasetItem> baselineItems = fetchDatasetItems(datasetId, experimentIdsParam, null, null,
                    apiKey, workspaceName);
            assertThat(baselineItems).hasSize(count);

            // Item index i was seeded with value (i+1)*10; order the full objects by that value.
            Map<UUID, Integer> valueByItemId = IntStream.range(0, count).boxed()
                    .collect(Collectors.toMap(i -> datasetItemBatch.items().get(i).id(), i -> (i + 1) * 10));

            List<DatasetItem> expectedAsc = baselineItems.stream()
                    .sorted(Comparator.comparingInt(item -> valueByItemId.get(item.id())))
                    .toList();
            List<DatasetItem> expectedDesc = baselineItems.stream()
                    .sorted(Comparator.comparingInt((DatasetItem item) -> valueByItemId.get(item.id())).reversed())
                    .toList();

            assertSortedByKey(datasetId, experimentIdsParam, jsonKeyField, Direction.ASC, apiKey, workspaceName,
                    expectedAsc);
            assertSortedByKey(datasetId, experimentIdsParam, jsonKeyField, Direction.DESC, apiKey, workspaceName,
                    expectedDesc);
        }

        private void assertSortedByKey(UUID datasetId, String experimentIdsParam, String sortField,
                Direction direction, String apiKey, String workspaceName, List<DatasetItem> expectedItems) {
            List<DatasetItem> actualItems = fetchDatasetItems(datasetId, experimentIdsParam, sortField, direction,
                    apiKey, workspaceName);

            // Compare the whole DatasetItem objects, in order - not just their ids - so the assertion proves
            // the bound key actually drives the ordering. Volatile/derived fields are ignored per suite convention.
            assertDatasetItemsInOrder(actualItems, expectedItems);
        }

        private List<DatasetItem> fetchDatasetItems(UUID datasetId, String experimentIdsParam, String sortField,
                Direction direction, String apiKey, String workspaceName) {
            var target = client.target(BASE_RESOURCE_URI.formatted(baseURI))
                    .path(datasetId.toString())
                    .path(DATASET_ITEMS_WITH_EXPERIMENT_ITEMS_PATH)
                    .queryParam("page", 1)
                    .queryParam("size", 10)
                    .queryParam("experiment_ids", experimentIdsParam);

            if (sortField != null) {
                var sorting = SortingField.builder().field(sortField).direction(direction).build();
                var sortingParam = URLEncoder.encode(JsonUtils.writeValueAsString(List.of(sorting)),
                        StandardCharsets.UTF_8);
                target = target.queryParam("sorting", sortingParam);
            }

            try (var actualResponse = target
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, apiKey)
                    .header(WORKSPACE_HEADER, workspaceName)
                    .get()) {

                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(200);
                assertThat(actualResponse.hasEntity()).isTrue();

                return actualResponse.readEntity(DatasetItemPage.class).content();
            }
        }

        private Stream<Arguments> findDatasetItemsWithExperimentItems__whenSorting__thenReturnItemsSortedByValidFields() {
            return Stream.of(
                    // ID field sorting
                    Arguments.of(SortingField.builder().field(SortableFields.ID).direction(Direction.ASC).build()),
                    Arguments.of(SortingField.builder().field(SortableFields.ID).direction(Direction.DESC).build()),

                    // CREATED_AT field sorting
                    Arguments.of(
                            SortingField.builder().field(SortableFields.CREATED_AT).direction(Direction.ASC).build()),
                    Arguments.of(
                            SortingField.builder().field(SortableFields.CREATED_AT).direction(Direction.DESC).build()),

                    // LAST_UPDATED_AT field sorting
                    Arguments.of(SortingField.builder().field(SortableFields.LAST_UPDATED_AT).direction(Direction.ASC)
                            .build()),
                    Arguments.of(SortingField.builder().field(SortableFields.LAST_UPDATED_AT).direction(Direction.DESC)
                            .build()),

                    // CREATED_BY field sorting
                    Arguments.of(
                            SortingField.builder().field(SortableFields.CREATED_BY).direction(Direction.ASC).build()),
                    Arguments.of(
                            SortingField.builder().field(SortableFields.CREATED_BY).direction(Direction.DESC).build()),

                    // LAST_UPDATED_BY field sorting
                    Arguments.of(SortingField.builder().field(SortableFields.LAST_UPDATED_BY).direction(Direction.ASC)
                            .build()),
                    Arguments.of(SortingField.builder().field(SortableFields.LAST_UPDATED_BY).direction(Direction.DESC)
                            .build()),

                    // Dynamic dataset fields (data.*) - Using explicit prefix notation
                    // Users must explicitly use "data." prefix for dataset columns
                    Arguments.of(SortingField.builder().field("data.expected_answer").direction(Direction.ASC).build()),
                    Arguments
                            .of(SortingField.builder().field("data.expected_answer").direction(Direction.DESC).build()),
                    Arguments.of(SortingField.builder().field("data.input").direction(Direction.ASC).build()),
                    Arguments.of(SortingField.builder().field("data.input").direction(Direction.DESC).build()),
                    // Output fields
                    Arguments.of(SortingField.builder().field("output.translation").direction(Direction.ASC).build()),
                    Arguments
                            .of(SortingField.builder().field("output.translation").direction(Direction.DESC).build()),
                    Arguments.of(SortingField.builder().field("output.quality_score").direction(Direction.ASC).build()),
                    Arguments
                            .of(SortingField.builder().field("output.quality_score").direction(Direction.DESC).build()),
                    // Input fields
                    Arguments.of(SortingField.builder().field("input.text").direction(Direction.ASC).build()),
                    Arguments.of(SortingField.builder().field("input.text").direction(Direction.DESC).build()),
                    Arguments.of(SortingField.builder().field("input.language").direction(Direction.ASC).build()),
                    Arguments.of(SortingField.builder().field("input.language").direction(Direction.DESC).build()),
                    // Metadata fields
                    Arguments.of(SortingField.builder().field("metadata.task_type").direction(Direction.ASC).build()),
                    Arguments
                            .of(SortingField.builder().field("metadata.task_type").direction(Direction.DESC).build()),
                    Arguments.of(SortingField.builder().field("metadata.model").direction(Direction.ASC).build()),
                    Arguments.of(SortingField.builder().field("metadata.model").direction(Direction.DESC).build()));
        }

        @Test
        @DisplayName("when sorting with invalid field, then ignore and return success")
        void findDatasetItemsWithExperimentItems__whenSortingWithInvalidField__thenIgnoreAndReturnSuccess() {
            String workspaceName = UUID.randomUUID().toString();
            String apiKey = UUID.randomUUID().toString();
            String workspaceId = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            var dataset = buildDataset().toBuilder().id(null).build();
            var datasetId = createAndAssert(dataset, apiKey, workspaceName);

            String projectName = GENERATOR.generate().toString();
            var trace = factory.manufacturePojo(Trace.class).toBuilder()
                    .projectName(projectName)
                    .build();
            createAndAssert(trace, workspaceName, apiKey);

            var datasetItem = DatasetResourceClient.buildDatasetItem(factory).toBuilder()
                    .datasetId(datasetId)
                    .traceId(trace.id())
                    .spanId(null)
                    .source(DatasetItemSource.TRACE)
                    .build();

            var datasetItemBatch = DatasetResourceClient.buildDatasetItemBatch(factory).toBuilder()
                    .datasetId(datasetId)
                    .items(List.of(datasetItem))
                    .build();

            putAndAssert(datasetItemBatch, workspaceName, apiKey);

            var experiment = experimentResourceClient.createPartialExperiment()
                    .datasetName(dataset.name())
                    .build();

            createAndAssert(experiment, apiKey, workspaceName);

            var experimentItem = factory.manufacturePojo(ExperimentItem.class).toBuilder()
                    .experimentId(experiment.id())
                    .datasetItemId(datasetItem.id())
                    .traceId(trace.id())
                    .build();

            createAndAssert(new ExperimentItemsBatch(Set.of(experimentItem)), apiKey, workspaceName);

            // Use invalid sorting field - should be gracefully ignored
            var invalidSorting = SortingField.builder()
                    .field("invalid_field")
                    .direction(Direction.ASC)
                    .build();
            var sortingParam = URLEncoder.encode(JsonUtils.writeValueAsString(List.of(invalidSorting)),
                    StandardCharsets.UTF_8);
            var experimentIdsParam = JsonUtils.writeValueAsString(List.of(experiment.id()));

            try (var actualResponse = client.target(BASE_RESOURCE_URI.formatted(baseURI))
                    .path(datasetId.toString())
                    .path(DATASET_ITEMS_WITH_EXPERIMENT_ITEMS_PATH)
                    .queryParam("page", 1)
                    .queryParam("size", 10)
                    .queryParam("experiment_ids", experimentIdsParam)
                    .queryParam("sorting", sortingParam)
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, apiKey)
                    .header(WORKSPACE_HEADER, workspaceName)
                    .get()) {

                // Verify graceful degradation: request succeeds with invalid sorting
                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(200);
                assertThat(actualResponse.hasEntity()).isTrue();

                var actualPage = actualResponse.readEntity(DatasetItemPage.class);
                assertThat(actualPage).isNotNull();
                // Verify data is returned despite invalid sorting field
                assertThat(actualPage.content()).isNotEmpty();
                assertThat(actualPage.content()).hasSize(1);
            }
        }

        @Test
        @DisplayName("when sorting without sorting parameter, then return unsorted items")
        void findDatasetItemsWithExperimentItems__whenNoSortingParameter__thenReturnUnsortedItems() {
            String workspaceName = UUID.randomUUID().toString();
            String apiKey = UUID.randomUUID().toString();
            String workspaceId = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            var dataset = buildDataset().toBuilder().id(null).build();
            var datasetId = createAndAssert(dataset, apiKey, workspaceName);

            String projectName = GENERATOR.generate().toString();
            var trace = factory.manufacturePojo(Trace.class).toBuilder()
                    .projectName(projectName)
                    .build();
            createAndAssert(trace, workspaceName, apiKey);

            var datasetItem = DatasetResourceClient.buildDatasetItem(factory).toBuilder()
                    .datasetId(datasetId)
                    .traceId(trace.id())
                    .spanId(null)
                    .source(DatasetItemSource.TRACE)
                    .build();

            var datasetItemBatch = DatasetResourceClient.buildDatasetItemBatch(factory).toBuilder()
                    .datasetId(datasetId)
                    .items(List.of(datasetItem))
                    .build();

            putAndAssert(datasetItemBatch, workspaceName, apiKey);

            var experiment = experimentResourceClient.createPartialExperiment()
                    .datasetName(dataset.name())
                    .build();

            createAndAssert(experiment, apiKey, workspaceName);

            var experimentItem = factory.manufacturePojo(ExperimentItem.class).toBuilder()
                    .experimentId(experiment.id())
                    .datasetItemId(datasetItem.id())
                    .traceId(trace.id())
                    .build();

            createAndAssert(new ExperimentItemsBatch(Set.of(experimentItem)), apiKey, workspaceName);

            // Fetch without sorting parameter
            var experimentIdsParam = JsonUtils.writeValueAsString(List.of(experiment.id()));

            try (var actualResponse = client.target(BASE_RESOURCE_URI.formatted(baseURI))
                    .path(datasetId.toString())
                    .path(DATASET_ITEMS_WITH_EXPERIMENT_ITEMS_PATH)
                    .queryParam("page", 1)
                    .queryParam("size", 10)
                    .queryParam("experiment_ids", experimentIdsParam)
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, apiKey)
                    .header(WORKSPACE_HEADER, workspaceName)
                    .get()) {

                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(200);
                assertThat(actualResponse.hasEntity()).isTrue();

                var actualPage = actualResponse.readEntity(DatasetItemPage.class);
                assertThat(actualPage.content()).isNotEmpty();
            }
        }

        @Test
        @DisplayName("when workspace allows dynamic sorting, then sortableBy fields are present in response")
        void findDatasetItemsWithExperimentItems__whenWorkspaceAllowsDynamicSorting__thenSortableByFieldsPresent() {
            String workspaceName = UUID.randomUUID().toString();
            String apiKey = UUID.randomUUID().toString();
            String workspaceId = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            var dataset = buildDataset().toBuilder().id(null).build();
            var datasetId = createAndAssert(dataset, apiKey, workspaceName);

            String projectName = GENERATOR.generate().toString();
            var trace = factory.manufacturePojo(Trace.class).toBuilder()
                    .projectName(projectName)
                    .build();
            createAndAssert(trace, workspaceName, apiKey);

            var datasetItem = DatasetResourceClient.buildDatasetItem(factory).toBuilder()
                    .datasetId(datasetId)
                    .traceId(trace.id())
                    .spanId(null)
                    .source(DatasetItemSource.TRACE)
                    .build();

            var datasetItemBatch = DatasetResourceClient.buildDatasetItemBatch(factory).toBuilder()
                    .datasetId(datasetId)
                    .items(List.of(datasetItem))
                    .build();

            putAndAssert(datasetItemBatch, workspaceName, apiKey);

            var experiment = experimentResourceClient.createPartialExperiment()
                    .datasetName(dataset.name())
                    .build();

            createAndAssert(experiment, apiKey, workspaceName);

            var experimentItem = factory.manufacturePojo(ExperimentItem.class).toBuilder()
                    .experimentId(experiment.id())
                    .datasetItemId(datasetItem.id())
                    .traceId(trace.id())
                    .build();

            createAndAssert(new ExperimentItemsBatch(Set.of(experimentItem)), apiKey, workspaceName);

            // Test configuration has maxSizeToAllowSorting: -1 (no limit), so dynamic sorting is enabled
            var experimentIdsParam = JsonUtils.writeValueAsString(List.of(experiment.id()));

            try (var actualResponse = client.target(BASE_RESOURCE_URI.formatted(baseURI))
                    .path(datasetId.toString())
                    .path(DATASET_ITEMS_WITH_EXPERIMENT_ITEMS_PATH)
                    .queryParam("page", 1)
                    .queryParam("size", 10)
                    .queryParam("experiment_ids", experimentIdsParam)
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, apiKey)
                    .header(WORKSPACE_HEADER, workspaceName)
                    .get()) {

                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(200);
                assertThat(actualResponse.hasEntity()).isTrue();

                var actualPage = actualResponse.readEntity(DatasetItemPage.class);
                assertThat(actualPage.content()).isNotEmpty();

                // Verify sortableBy fields are present (workspace allows dynamic sorting)
                assertThat(actualPage.sortableBy()).isNotNull();
                assertThat(actualPage.sortableBy()).isNotEmpty();

                // Verify it contains expected sortable fields
                assertThat(actualPage.sortableBy()).contains(
                        "id",
                        "created_at",
                        "last_updated_at",
                        "created_by",
                        "last_updated_by",
                        "data.*",
                        "output.*",
                        "input.*",
                        "metadata.*",
                        "duration",
                        "feedback_scores.*",
                        "comments");
            }
        }

        @Test
        @DisplayName("dynamic sorting is always enabled for dataset items with experiment items")
        void findDatasetItemsWithExperimentItems__dynamicSortingEnabled() {
            String workspaceName = UUID.randomUUID().toString();
            String apiKey = UUID.randomUUID().toString();
            String workspaceId = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            var dataset = buildDataset().toBuilder().id(null).build();
            var datasetId = createAndAssert(dataset, apiKey, workspaceName);

            String projectName = GENERATOR.generate().toString();

            // Create multiple traces
            List<Trace> traces = IntStream.range(0, 10)
                    .mapToObj(i -> factory.manufacturePojo(Trace.class).toBuilder()
                            .projectName(projectName)
                            .input(JsonUtils.getJsonNodeFromString(
                                    "{\"text\": \"Test input " + i + " with some content\"}"))
                            .output(JsonUtils.getJsonNodeFromString(
                                    "{\"result\": \"Test output " + i + " with some content\"}"))
                            .build())
                    .toList();

            traces.forEach(trace -> createAndAssert(trace, workspaceName, apiKey));

            var datasetItems = traces.stream()
                    .map(trace -> DatasetResourceClient.buildDatasetItem(factory).toBuilder()
                            .datasetId(datasetId)
                            .traceId(trace.id())
                            .spanId(null)
                            .source(DatasetItemSource.TRACE)
                            .build())
                    .toList();

            var datasetItemBatch = DatasetItemBatch.builder()
                    .datasetId(datasetId)
                    .items(datasetItems)
                    .build();

            putAndAssert(datasetItemBatch, workspaceName, apiKey);

            var experiment = experimentResourceClient.createPartialExperiment()
                    .datasetName(dataset.name())
                    .build();

            createAndAssert(experiment, apiKey, workspaceName);

            var experimentItems = IntStream.range(0, traces.size())
                    .mapToObj(i -> factory.manufacturePojo(ExperimentItem.class).toBuilder()
                            .experimentId(experiment.id())
                            .datasetItemId(datasetItems.get(i).id())
                            .traceId(traces.get(i).id())
                            .input(traces.get(i).input())
                            .output(traces.get(i).output())
                            .build())
                    .collect(Collectors.toSet());

            createAndAssert(new ExperimentItemsBatch(experimentItems), apiKey, workspaceName);

            // Make request with sorting parameter
            var sorting = SortingField.builder()
                    .field("data.expected_output")
                    .direction(Direction.ASC)
                    .build();
            var sortingParam = URLEncoder.encode(JsonUtils.writeValueAsString(List.of(sorting)),
                    StandardCharsets.UTF_8);
            var experimentIdsParam = JsonUtils.writeValueAsString(List.of(experiment.id()));

            try (var actualResponse = client.target(BASE_RESOURCE_URI.formatted(baseURI))
                    .path(datasetId.toString())
                    .path(DATASET_ITEMS_WITH_EXPERIMENT_ITEMS_PATH)
                    .queryParam("page", 1)
                    .queryParam("size", 10)
                    .queryParam("experiment_ids", experimentIdsParam)
                    .queryParam("sorting", sortingParam)
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, apiKey)
                    .header(WORKSPACE_HEADER, workspaceName)
                    .get()) {

                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(200);
                assertThat(actualResponse.hasEntity()).isTrue();

                var actualPage = actualResponse.readEntity(DatasetItemPage.class);
                assertThat(actualPage.content()).isNotEmpty();

                // Dynamic sorting is always enabled, sortableBy should be present
                assertThat(actualPage.sortableBy()).isNotNull();
                assertThat(actualPage.sortableBy()).isNotEmpty();
            }
        }
    }

    @DisplayName("Get experiment items output columns test")
    @Nested
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class GetExperimentItemsOutputColumnsTest {

        private List<Trace> createTrace() {
            var trace = factory.manufacturePojo(Trace.class)
                    .toBuilder()
                    .metadata(JsonUtils
                            .getJsonNodeFromString(JsonUtils.writeValueAsString(Map.of("sql_cost", 10))))
                    .output(JsonUtils.readTree(Map.of(
                            "sql_tag", JsonUtils.readTree("sql_test"),
                            "sql_rate", JsonUtils.readTree(100),
                            "meta_field", JsonUtils.readTree(Map.of("version", new String[]{"10", "11", "12"})),
                            "releases", JsonUtils.readTree(
                                    List.of(
                                            Map.of("fixes", new String[]{"10", "11", "12"}, "version", "1.0"),
                                            Map.of("fixes", new String[]{"10", "11", "12"}, "version", "1.1"),
                                            Map.of("fixes", new String[]{"10", "45", "30"}, "version", "1.2"))),
                            "json_node", JsonUtils.readTree(Map.of("test", "1233", "test2", "12338")),
                            RandomStringUtils.randomAlphanumeric(5),
                            BigIntegerNode.valueOf(new BigInteger("18446744073709551615")),
                            RandomStringUtils.randomAlphanumeric(5), DoubleNode.valueOf(132432432.79995),
                            RandomStringUtils.randomAlphanumeric(5),
                            DoubleNode.valueOf(1.1844674407370955444555),
                            RandomStringUtils.randomAlphanumeric(5), IntNode.valueOf(100000000),
                            RandomStringUtils.randomAlphanumeric(5), BooleanNode.valueOf(true))))

                    .build();

            var trace2 = factory.manufacturePojo(Trace.class)
                    .toBuilder()
                    .metadata(JsonUtils
                            .getJsonNodeFromString(JsonUtils.writeValueAsString(Map.of("sql_cost", 10))))
                    .output(JsonUtils.readTree(Map.of(
                            "sql_tag", JsonUtils.readTree(Set.of(
                                    RandomStringUtils.randomAlphanumeric(5),
                                    RandomStringUtils.randomAlphanumeric(5),
                                    RandomStringUtils.randomAlphanumeric(5),
                                    RandomStringUtils.randomAlphanumeric(5),
                                    RandomStringUtils.randomAlphanumeric(5))),
                            "sql_rate", JsonUtils.readTree("100"),
                            "meta_field", JsonUtils.readTree("version"),
                            "json_node", JsonUtils.readTree(Map.of("test", "1233", "test2", "12338")),
                            "releases", DoubleNode.valueOf(132432432.79995))))
                    .build();

            var trace3 = factory.manufacturePojo(Trace.class)
                    .toBuilder()
                    .output(JsonUtils.readTree(RandomStringUtils.randomAlphanumeric(10)))
                    .build();

            var trace4 = factory.manufacturePojo(Trace.class)
                    .toBuilder()
                    .output(null)
                    .build();

            var trace5 = factory.manufacturePojo(Trace.class)
                    .toBuilder()
                    .output(JsonUtils.readTree(Set.of("test", "1233", "test2", "12338")))
                    .build();

            return List.of(trace, trace2, trace3, trace4, trace5);
        }

        @Test
        void getExperimentItemsOutputColumns__whenFetchingByDatasetId__thenReturnColumns() {
            var workspaceName = UUID.randomUUID().toString();
            var apiKey = UUID.randomUUID().toString();
            var workspaceId = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            String projectName = RandomStringUtils.randomAlphanumeric(20);

            List<Trace> traces = createTrace().stream()
                    .map(trace -> trace.toBuilder()
                            .projectName(projectName)
                            .build())
                    .toList();

            traces.parallelStream().forEach(trace -> createAndAssert(trace, workspaceName, apiKey));

            var dataset = buildDataset();
            var datasetId = createAndAssert(dataset, apiKey, workspaceName);

            var datasetItemBatch = DatasetResourceClient.buildDatasetItemBatch(factory).toBuilder()
                    .datasetId(datasetId)
                    .build();

            putAndAssert(datasetItemBatch, workspaceName, apiKey);

            // Create 5 experiments linked to the dataset
            List<UUID> experimentIds = IntStream.range(0, 5)
                    .mapToObj(i -> {
                        var experiment = experimentResourceClient.createPartialExperiment()
                                .datasetName(dataset.name())
                                .build();
                        return experimentResourceClient.create(experiment, apiKey, workspaceName);
                    })
                    .toList();

            List<ExperimentItem> experimentItems = IntStream.range(0, 5)
                    .mapToObj(i -> factory.manufacturePojo(ExperimentItem.class).toBuilder()
                            .experimentId(experimentIds.get(i))
                            .traceId(traces.get(i).id())
                            .datasetItemId(datasetItemBatch.items().get(i).id()).build())
                    .toList();

            var experimentItemsBatch = ExperimentItemsBatch.builder()
                    .experimentItems(Set.copyOf(experimentItems)).build();

            createAndAssert(experimentItemsBatch, apiKey, workspaceName);

            Set<Column> expectedOutput = getOutputDynamicColumns(traces);

            assertColumns(datasetId, apiKey, workspaceName, null, expectedOutput);

        }

        @Test
        void getExperimentItemsOutputColumns__whenFetchingByDatasetIdAndExperimentIds__thenReturnColumns() {
            var workspaceName = UUID.randomUUID().toString();
            var apiKey = UUID.randomUUID().toString();
            var workspaceId = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            String projectName = RandomStringUtils.randomAlphanumeric(20);

            List<Trace> traces = createTrace().stream()
                    .map(trace -> trace.toBuilder()
                            .projectName(projectName)
                            .build())
                    .toList();

            traces.parallelStream().forEach(trace -> createAndAssert(trace, workspaceName, apiKey));

            var dataset = buildDataset();
            var datasetId = createAndAssert(dataset, apiKey, workspaceName);

            var datasetItemBatch = DatasetResourceClient.buildDatasetItemBatch(factory).toBuilder()
                    .datasetId(datasetId)
                    .build();

            putAndAssert(datasetItemBatch, workspaceName, apiKey);

            // Create 2 experiments linked to the dataset
            List<UUID> experimentIds = IntStream.range(0, 2)
                    .mapToObj(i -> {
                        var experiment = experimentResourceClient.createPartialExperiment()
                                .datasetName(dataset.name())
                                .build();
                        return experimentResourceClient.create(experiment, apiKey, workspaceName);
                    })
                    .toList();

            List<ExperimentItem> experimentItems = IntStream.range(0, 2)
                    .mapToObj(i -> factory.manufacturePojo(ExperimentItem.class).toBuilder()
                            .experimentId(experimentIds.get(i))
                            .traceId(traces.get(i).id())
                            .datasetItemId(datasetItemBatch.items().get(i).id()).build())
                    .toList();

            var experimentItemsBatch = ExperimentItemsBatch.builder()
                    .experimentItems(Set.copyOf(experimentItems)).build();

            createAndAssert(experimentItemsBatch, apiKey, workspaceName);

            List<Trace> otherTraces = IntStream.range(0, 3)
                    .mapToObj(trace -> factory.manufacturePojo(Trace.class).toBuilder()
                            .projectName(projectName)
                            .build())
                    .toList();

            otherTraces.parallelStream().forEach(trace -> createAndAssert(trace, workspaceName, apiKey));

            // Create 3 more experiments linked to the dataset
            List<UUID> otherExperimentIds = IntStream.range(0, 3)
                    .mapToObj(i -> {
                        var experiment = experimentResourceClient.createPartialExperiment()
                                .datasetName(dataset.name())
                                .build();
                        return experimentResourceClient.create(experiment, apiKey, workspaceName);
                    })
                    .toList();

            List<DatasetItem> otherDatasetItems = datasetItemBatch.items().subList(2, 5);

            List<ExperimentItem> otherExperimentItems = IntStream.range(0, 3)
                    .mapToObj(i -> factory.manufacturePojo(ExperimentItem.class).toBuilder()
                            .experimentId(otherExperimentIds.get(i))
                            .traceId(otherTraces.get(i).id())
                            .datasetItemId(otherDatasetItems.get(i).id()).build())
                    .toList();

            var otherExperimentItemsBatch = ExperimentItemsBatch.builder()
                    .experimentItems(Set.copyOf(otherExperimentItems)).build();

            createAndAssert(otherExperimentItemsBatch, apiKey, workspaceName);

            Set<Column> expectedOutput = getOutputDynamicColumns(traces);

            assertColumns(datasetId, apiKey, workspaceName, Set.copyOf(experimentIds), expectedOutput);
        }

        @Test
        void getExperimentItemsOutputColumns__whenNoMatchingExperimentItems__thenReturnEmptyColumns() {
            var workspaceName = UUID.randomUUID().toString();
            var apiKey = UUID.randomUUID().toString();
            var workspaceId = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            // Create dataset without any experiment items
            var dataset = buildDataset();
            var datasetId = createAndAssert(dataset, apiKey, workspaceName);

            var datasetItemBatch = DatasetResourceClient.buildDatasetItemBatch(factory).toBuilder()
                    .datasetId(datasetId)
                    .build();

            putAndAssert(datasetItemBatch, workspaceName, apiKey);

            // Create experiments but no experiment items (no traces linked)
            List<UUID> experimentIds = IntStream.range(0, 2)
                    .mapToObj(i -> {
                        var experiment = experimentResourceClient.createPartialExperiment()
                                .datasetName(dataset.name())
                                .build();
                        return experimentResourceClient.create(experiment, apiKey, workspaceName);
                    })
                    .toList();

            // Verify empty columns are returned (not null)
            assertColumns(datasetId, apiKey, workspaceName, Set.copyOf(experimentIds), Set.of());
        }

        private void assertColumns(UUID datasetId, String apiKey, String workspaceName, Set<UUID> experimentIds,
                Set<Column> expectedOutput) {

            WebTarget request = client.target(BASE_RESOURCE_URI.formatted(baseURI))
                    .path(datasetId.toString())
                    .path(DATASET_ITEMS_WITH_EXPERIMENT_ITEMS_PATH)
                    .path("output/columns");

            if (experimentIds != null) {
                request = request.queryParam("experiment_ids", JsonUtils.writeValueAsString(experimentIds));
            }

            try (var actualResponse = request
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, apiKey)
                    .header(WORKSPACE_HEADER, workspaceName)
                    .get()) {

                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_OK);
                assertThat(actualResponse.hasEntity()).isTrue();

                var actualColumns = actualResponse.readEntity(PageColumns.class);

                assertThat(actualColumns.columns())
                        .containsExactlyInAnyOrderElementsOf(expectedOutput);
            }
        }

    }

    private Set<Column> getOutputDynamicColumns(List<Trace> traces) {
        Map<String, List<JsonNode>> outputProperties = traces
                .stream()
                .map(Trace::output)
                .filter(Objects::nonNull)
                .filter(JsonNode::isObject)
                .map(JsonNode::fields)
                .flatMap(sourceIterator -> StreamSupport
                        .stream(Spliterators.spliteratorUnknownSize(sourceIterator, Spliterator.ORDERED), false))
                .collect(groupingBy(Map.Entry::getKey, mapping(Map.Entry::getValue, toList())));

        return outputProperties
                .entrySet()
                .stream()
                .map(entry -> {
                    Set<ColumnType> types = entry.getValue()
                            .stream()
                            .map(value -> getType(Map.entry(entry.getKey(), value)))
                            .collect(toSet());

                    return Column.builder().name(entry.getKey()).types(types).filterFieldPrefix("output").build();
                })
                .collect(toSet());
    }

    private Set<Column> getColumns(List<Map<String, JsonNode>> data) {

        HashSet<Column> columns = data
                .stream()
                .map(Map::entrySet)
                .flatMap(Collection::stream)
                .map(entry -> Column.builder()
                        .name(entry.getKey())
                        .types(Set.of(getType(entry)))
                        .filterFieldPrefix("data")
                        .build())
                .collect(toCollection(HashSet::new));

        Map<String, Set<ColumnType>> results = columns.stream()
                .collect(groupingBy(Column::name, mapping(Column::types, flatMapping(Set::stream, toSet()))));

        return results.entrySet()
                .stream()
                .map(entry -> Column.builder().name(entry.getKey()).types(entry.getValue()).filterFieldPrefix("data")
                        .build())
                .collect(toSet());
    }

    private ColumnType getType(Map.Entry<String, JsonNode> entry) {
        return switch (entry.getValue().getNodeType()) {
            case NUMBER -> ColumnType.NUMBER;
            case STRING -> ColumnType.STRING;
            case BOOLEAN -> ColumnType.BOOLEAN;
            case ARRAY -> ColumnType.ARRAY;
            case OBJECT -> ColumnType.OBJECT;
            case NULL -> ColumnType.NULL;
            default -> ColumnType.NULL;
        };
    }

    private ExperimentItem expectedExperimentItem(UUID experimentId, DatasetItem datasetItem, Trace trace,
            FeedbackScoreBatchItem score) {
        return factory.manufacturePojo(ExperimentItem.class).toBuilder()
                .experimentId(experimentId)
                .datasetItemId(datasetItem.id())
                .traceId(trace.id())
                .projectId(null)
                .projectName(null)
                .input(trace.input())
                .output(trace.output())
                .traceMetadata(null)
                .feedbackScores(score == null ? null : List.of(FeedbackScoreMapper.INSTANCE.toFeedbackScore(score)))
                .comments(null)
                .totalEstimatedCost(null)
                .usage(null)
                .duration(EXPECTED_TRACE_DURATION_MILLIS)
                .traceVisibilityMode(VisibilityMode.DEFAULT)
                .description(datasetItem.description())
                .executionPolicy(ExecutionPolicy.DEFAULT)
                .assertionResults(null)
                .status(null)
                .build();
    }

    private void assertDatasetItemExperiments(DatasetItemPage actualPage, List<DatasetItem> datasetItems,
            List<ExperimentItem> experimentItems) {

        var actualDatasetItems = actualPage.content();
        assertPage(datasetItems, actualDatasetItems);
        assertThat(actualDatasetItems.size()).isEqualTo(experimentItems.size());

        for (int i = 0; i < actualDatasetItems.size(); i++) {
            var actualExperimentItems = actualDatasetItems.get(i).experimentItems();
            assertThat(actualExperimentItems).hasSize(1);
            assertThat(actualExperimentItems.getFirst())
                    .usingRecursiveComparison()
                    .ignoringFields(IGNORED_FIELDS_LIST)
                    .isEqualTo(experimentItems.get(i));

            var actualFeedbackScores = assertFeedbackScoresIgnoredFieldsAndSetThemToNull(
                    actualExperimentItems.getFirst(), USER).feedbackScores();

            if (ListUtils.emptyIfNull(experimentItems.get(i).feedbackScores()).isEmpty()) {
                assertThat(actualFeedbackScores).isNull();
                continue;
            }

            assertThat(actualFeedbackScores).hasSize(1);

            assertThat(actualFeedbackScores.getFirst())
                    .usingRecursiveComparison()
                    .withComparatorForType(BigDecimal::compareTo, BigDecimal.class)
                    .isEqualTo(experimentItems.get(i).feedbackScores().getFirst());
        }
    }

    private void putAndAssert(DatasetItemBatch batch, String workspaceName, String apiKey) {
        try (var actualResponse = client.target(BASE_RESOURCE_URI.formatted(baseURI))
                .path("items")
                .request()
                .accept(MediaType.APPLICATION_JSON_TYPE)
                .header(HttpHeaders.AUTHORIZATION, apiKey)
                .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON)
                .header(WORKSPACE_HEADER, workspaceName)
                .put(Entity.json(batch))) {

            assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(204);
            assertThat(actualResponse.hasEntity()).isFalse();
        }
    }

    private void createAndAssert(ExperimentItemsBatch request, String apiKey, String workspaceName) {
        experimentResourceClient.createExperimentItem(request.experimentItems(), apiKey, workspaceName);
    }

    private void createAndAssert(Trace trace, String workspaceName, String apiKey) {
        traceResourceClient.createTrace(trace, apiKey, workspaceName);
    }

    private String getTracesPath() {
        return URL_TEMPLATE_TRACES.formatted(baseURI);
    }

    private List<DatasetItem> getStreamedItems(Response response) {
        List<DatasetItem> items = new ArrayList<>();
        try (var inputStream = response.readEntity(new GenericType<ChunkedInput<String>>() {
        })) {
            while (true) {
                var item = inputStream.read();
                if (null == item) {
                    break;
                }
                items.add(JsonUtils.readValue(item, new TypeReference<DatasetItem>() {
                }));
            }
        }

        return items;
    }

    /**
     * Creates a dataset batch with matching and non-matching items for filter tests.
     *
     * @param matchingItems List of items that should match the filter
     * @param nonMatchingItems List of items that should not match the filter
     * @return The created DatasetItemBatch
     */
    private DatasetItemBatch createFilterTestBatch(List<DatasetItem> matchingItems,
            List<DatasetItem> nonMatchingItems) {
        var allItems = new ArrayList<DatasetItem>();
        allItems.addAll(matchingItems);
        allItems.addAll(nonMatchingItems);

        var batch = DatasetResourceClient.buildDatasetItemBatch(factory).toBuilder()
                .items(allItems)
                .datasetId(null)
                .build();

        putAndAssert(batch, TEST_WORKSPACE, API_KEY);

        return batch;
    }

    /**
     * Creates a DatasetItem with specified tags, using PODAM for other fields.
     *
     * @param tags Set of tags to assign to the item
     * @return DatasetItem with specified tags
     */
    private DatasetItem createItemWithTags(Set<String> tags) {
        return DatasetResourceClient.buildDatasetItem(factory).toBuilder()
                .tags(tags)
                .build();
    }

    /**
     * Creates a DatasetItem with specified data, using PODAM for other fields.
     *
     * @param data Map of data fields to assign to the item
     * @return DatasetItem with specified data
     */
    private DatasetItem createItemWithData(Map<String, JsonNode> data) {
        return DatasetResourceClient.buildDatasetItem(factory).toBuilder()
                .data(data)
                .build();
    }

    /**
     * Creates a DatasetItem with specified tags and nullified fields.
     * Useful for tests that need specific null values.
     *
     * @param tags Set of tags to assign to the item
     * @return DatasetItem with specified tags and null experimentItems, createdAt, lastUpdatedAt
     */
    private DatasetItem createItemWithTagsAndNulls(Set<String> tags) {
        return DatasetResourceClient.buildDatasetItem(factory).toBuilder()
                .tags(tags)
                .experimentItems(null)
                .createdAt(null)
                .lastUpdatedAt(null)
                .build();
    }

    private void mockGetWorkspaceIdByName(String workspaceName, String workspaceId) {
        AuthTestUtils.mockGetWorkspaceIdByName(wireMock.server(), workspaceName, workspaceId);
    }

    private List<Dataset> prepareDatasetsListWithOnePublic() {
        var datasets = buildDatasets().stream()
                .map(project -> project.toBuilder()
                        .visibility(PRIVATE)
                        .build())
                .collect(Collectors.toCollection(ArrayList::new));
        datasets.set(0, datasets.getFirst().toBuilder().visibility(PUBLIC).build());

        return datasets;
    }

    @Nested
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    @DisplayName("Get Dataset Experiment Items Stats")
    class GetDatasetExperimentItemsStats {

        @Test
        @DisplayName("Success: Get experiment items stats without filters")
        void getExperimentItemsStats__happyFlow() {
            var workspaceName = UUID.randomUUID().toString();
            var workspaceId = UUID.randomUUID().toString();
            var apiKey = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            var dataset = buildDataset();
            var datasetId = datasetResourceClient.createDataset(dataset, apiKey, workspaceName);

            // Note: Use datasetName instead of datasetId because ExperimentService.create
            // resolves the dataset from datasetName via getOrCreateDataset()
            var experiment1 = experimentResourceClient.createPartialExperiment()
                    .datasetName(dataset.name())
                    .build();
            createAndAssert(experiment1, apiKey, workspaceName);

            var experiment2 = experimentResourceClient.createPartialExperiment()
                    .datasetName(dataset.name())
                    .build();
            createAndAssert(experiment2, apiKey, workspaceName);

            var datasetItem1 = DatasetResourceClient.buildDatasetItem(factory);
            var datasetItem2 = DatasetResourceClient.buildDatasetItem(factory);

            datasetResourceClient.createDatasetItems(
                    DatasetItemBatch.builder()
                            .items(List.of(datasetItem1, datasetItem2))
                            .datasetId(datasetId)
                            .build(),
                    workspaceName,
                    apiKey);

            var trace1 = factory.manufacturePojo(Trace.class).toBuilder()
                    .projectName(experiment1.name())
                    .build();
            traceResourceClient.createTrace(trace1, apiKey, workspaceName);

            var experimentItem1 = ExperimentItem.builder()
                    .experimentId(experiment1.id())
                    .datasetItemId(datasetItem1.id())
                    .traceId(trace1.id())
                    .output(JsonUtils.readTree(Map.of("result", "output1")))
                    .build();

            var trace2 = factory.manufacturePojo(Trace.class).toBuilder()
                    .projectName(experiment2.name())
                    .build();
            traceResourceClient.createTrace(trace2, apiKey, workspaceName);

            var experimentItem2 = ExperimentItem.builder()
                    .experimentId(experiment2.id())
                    .datasetItemId(datasetItem2.id())
                    .traceId(trace2.id())
                    .output(JsonUtils.readTree(Map.of("result", "output2")))
                    .build();

            var experimentItemsBatch = new ExperimentItemsBatch(Set.of(experimentItem1, experimentItem2));

            DatasetsResourceTest.this.createAndAssert(experimentItemsBatch, apiKey, workspaceName);

            // Create spans with usage (tokens) and cost data for trace1
            var span1Cost = new BigDecimal("10.50");
            var span1TotalTokens = 150;
            var span1 = factory.manufacturePojo(Span.class).toBuilder()
                    .projectName(experiment1.name())
                    .traceId(trace1.id())
                    .usage(Map.of("completion_tokens", 50, "prompt_tokens", 100, "total_tokens", span1TotalTokens))
                    .totalEstimatedCost(span1Cost)
                    .build();
            spanResourceClient.createSpan(span1, apiKey, workspaceName);

            // Create spans with usage (tokens) and cost data for trace2
            var span2Cost = new BigDecimal("25.75");
            var span2TotalTokens = 300;
            var span2 = factory.manufacturePojo(Span.class).toBuilder()
                    .projectName(experiment2.name())
                    .traceId(trace2.id())
                    .usage(Map.of("completion_tokens", 100, "prompt_tokens", 200, "total_tokens", span2TotalTokens))
                    .totalEstimatedCost(span2Cost)
                    .build();
            spanResourceClient.createSpan(span2, apiKey, workspaceName);

            // Generate fixed feedback scores for predictable percentile testing
            // NOTE: projectName must match the trace's project for the feedback score to be associated correctly
            var feedbackScore1 = factory.manufacturePojo(FeedbackScoreBatchItem.class).toBuilder()
                    .id(trace1.id())
                    .projectName(experiment1.name())
                    .name("accuracy")
                    .value(new BigDecimal("0.75"))
                    .source(ScoreSource.SDK)
                    .build();

            var feedbackScore2 = factory.manufacturePojo(FeedbackScoreBatchItem.class).toBuilder()
                    .id(trace2.id())
                    .projectName(experiment2.name())
                    .name("accuracy")
                    .value(new BigDecimal("0.95"))
                    .source(ScoreSource.SDK)
                    .build();

            var feedbackScores = List.of(feedbackScore1, feedbackScore2);
            traceResourceClient.feedbackScores(feedbackScores, apiKey, workspaceName);

            // Fetch traces to get actual durations
            var createdTrace1 = traceResourceClient.getById(trace1.id(), workspaceName, apiKey);
            var createdTrace2 = traceResourceClient.getById(trace2.id(), workspaceName, apiKey);
            var traceDurations = List.of(createdTrace1.duration(), createdTrace2.duration())
                    .stream()
                    .filter(Objects::nonNull)
                    .toList();

            // Calculate expected values from test data
            var experimentItemsCount = (long) experimentItemsBatch.experimentItems().size();
            var traceCount = (long) feedbackScores.size(); // One trace per feedback score

            // Calculate expected feedback score avg
            var expectedFeedbackScoreAvg = feedbackScores.stream()
                    .map(FeedbackScoreItem::value)
                    .reduce(BigDecimal.ZERO, BigDecimal::add)
                    .divide(BigDecimal.valueOf(feedbackScores.size()), java.math.RoundingMode.HALF_UP);

            // Calculate expected cost avg: (10.50 + 25.75) / 2 = 18.125
            var expectedCostAvg = span1Cost.add(span2Cost)
                    .divide(BigDecimal.valueOf(2), 12, java.math.RoundingMode.HALF_UP);

            // Calculate duration percentiles from actual trace durations
            var durationPercentiles = StatsUtils.calculateQuantiles(traceDurations, List.of(0.50, 0.90, 0.99));

            // Calculate feedback score percentiles from test data (0.75, 0.95)
            var feedbackScoreValues = feedbackScores.stream()
                    .map(FeedbackScoreItem::value)
                    .map(BigDecimal::doubleValue)
                    .toList();
            var feedbackScorePercentiles = StatsUtils.calculateQuantiles(feedbackScoreValues,
                    List.of(0.50, 0.90, 0.99));

            // Calculate cost percentiles from test data (10.50, 25.75)
            var costValues = List.of(span1Cost.doubleValue(), span2Cost.doubleValue());
            var costPercentiles = StatsUtils.calculateQuantiles(costValues, List.of(0.50, 0.90, 0.99));

            // Calculate total_tokens percentiles from test data (150, 300)
            var totalTokensValues = List.of((double) span1TotalTokens, (double) span2TotalTokens);
            var totalTokensPercentiles = StatsUtils.calculateQuantiles(totalTokensValues, List.of(0.50, 0.90, 0.99));

            var stats = datasetResourceClient.getDatasetExperimentItemsStats(
                    datasetId,
                    List.of(experiment1.id(), experiment2.id()),
                    apiKey,
                    workspaceName,
                    null);

            // Calculate expected usage averages
            var expectedCompletionTokensAvg = (50 + 100) / 2.0; // 75.0
            var expectedPromptTokensAvg = (100 + 200) / 2.0; // 150.0
            var expectedTotalTokensAvg = (span1TotalTokens + span2TotalTokens) / 2.0; // 225.0

            // Build complete expected stats list from calculated values
            List<ProjectStatItem<?>> expectedStats = List.of(
                    new CountValueStat(StatsMapper.EXPERIMENT_ITEMS_COUNT, experimentItemsCount),
                    new CountValueStat(StatsMapper.TRACE_COUNT, traceCount),
                    new AvgValueStat(StatsMapper.TOTAL_ESTIMATED_COST, expectedCostAvg.doubleValue()),
                    new PercentageValueStat(StatsMapper.TOTAL_ESTIMATED_COST,
                            PercentageValues.builder().p50(costPercentiles.get(0)).p90(costPercentiles.get(1))
                                    .p99(costPercentiles.get(2)).build()),
                    new PercentageValueStat(StatsMapper.DURATION,
                            PercentageValues.builder().p50(durationPercentiles.get(0)).p90(durationPercentiles.get(1))
                                    .p99(durationPercentiles.get(2)).build()),
                    new AvgValueStat("feedback_scores.accuracy", expectedFeedbackScoreAvg.doubleValue()),
                    new AvgValueStat("usage.completion_tokens", expectedCompletionTokensAvg),
                    new AvgValueStat("usage.prompt_tokens", expectedPromptTokensAvg),
                    new AvgValueStat("usage.total_tokens", expectedTotalTokensAvg),
                    new PercentageValueStat("feedback_scores.accuracy",
                            PercentageValues.builder().p50(feedbackScorePercentiles.get(0))
                                    .p90(feedbackScorePercentiles.get(1)).p99(feedbackScorePercentiles.get(2)).build()),
                    new PercentageValueStat("usage.total_tokens",
                            PercentageValues.builder().p50(totalTokensPercentiles.get(0))
                                    .p90(totalTokensPercentiles.get(1)).p99(totalTokensPercentiles.get(2)).build())); // p99

            // Assert the whole ProjectStats object using TraceAssertions
            TraceAssertions.assertStats(stats.stats(), expectedStats);
        }

        // The stats query renders the same dataset-item filters as the items query, against a
        // subquery of its own — so tags has to be projected there or the filter cannot resolve.
        @Test
        void getExperimentItemsStats__withTagsFilter() {
            var workspaceName = UUID.randomUUID().toString();
            var workspaceId = UUID.randomUUID().toString();
            var apiKey = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            var dataset = buildDataset();
            var datasetId = datasetResourceClient.createDataset(dataset, apiKey, workspaceName);

            var experiment = experimentResourceClient.createPartialExperiment()
                    .datasetName(dataset.name())
                    .build();
            createAndAssert(experiment, apiKey, workspaceName);

            var taggedItem = DatasetResourceClient.buildDatasetItem(factory).toBuilder()
                    .tags(Set.of("rare"))
                    .build();
            var otherItem = DatasetResourceClient.buildDatasetItem(factory).toBuilder()
                    .tags(Set.of("common"))
                    .build();

            datasetResourceClient.createDatasetItems(
                    DatasetItemBatch.builder()
                            .items(List.of(taggedItem, otherItem))
                            .datasetId(datasetId)
                            .build(),
                    workspaceName,
                    apiKey);

            var experimentItems = Stream.of(taggedItem, otherItem)
                    .map(item -> {
                        var trace = factory.manufacturePojo(Trace.class).toBuilder()
                                .projectName(experiment.name())
                                .build();
                        traceResourceClient.createTrace(trace, apiKey, workspaceName);
                        return ExperimentItem.builder()
                                .experimentId(experiment.id())
                                .datasetItemId(item.id())
                                .traceId(trace.id())
                                .output(JsonUtils.readTree(Map.of("result", "output")))
                                .build();
                    })
                    .collect(Collectors.toSet());

            DatasetsResourceTest.this.createAndAssert(new ExperimentItemsBatch(experimentItems), apiKey,
                    workspaceName);

            var stats = datasetResourceClient.getDatasetExperimentItemsStats(
                    datasetId,
                    List.of(experiment.id()),
                    apiKey,
                    workspaceName,
                    List.of(new ExperimentsComparisonFilter("tags", FieldType.LIST, Operator.CONTAINS, null, "rare")));

            assertThat(stats.stats())
                    .filteredOn(stat -> StatsMapper.EXPERIMENT_ITEMS_COUNT.equals(stat.getName()))
                    .singleElement()
                    .extracting(ProjectStatItem::getValue)
                    .isEqualTo(1L);
        }

        @Test
        @DisplayName("Success: Get experiment items stats with output filter")
        void getExperimentItemsStats__withOutputFilter() {
            var workspaceName = UUID.randomUUID().toString();
            var workspaceId = UUID.randomUUID().toString();
            var apiKey = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            var dataset = buildDataset();
            var datasetId = datasetResourceClient.createDataset(dataset, apiKey, workspaceName);

            // Note: Use datasetName instead of datasetId because ExperimentService.create
            // resolves the dataset from datasetName via getOrCreateDataset()
            var experiment1 = experimentResourceClient.createPartialExperiment()
                    .datasetName(dataset.name())
                    .build();
            createAndAssert(experiment1, apiKey, workspaceName);

            var datasetItem1 = DatasetResourceClient.buildDatasetItem(factory);
            var datasetItem2 = DatasetResourceClient.buildDatasetItem(factory);

            datasetResourceClient.createDatasetItems(
                    DatasetItemBatch.builder()
                            .items(List.of(datasetItem1, datasetItem2))
                            .datasetId(datasetId)
                            .build(),
                    workspaceName,
                    apiKey);

            var trace1 = factory.manufacturePojo(Trace.class).toBuilder()
                    .projectName(experiment1.name())
                    .output(JsonUtils.readTree(Map.of("result", "success")))
                    .build();
            traceResourceClient.createTrace(trace1, apiKey, workspaceName);

            var experimentItem1 = ExperimentItem.builder()
                    .experimentId(experiment1.id())
                    .datasetItemId(datasetItem1.id())
                    .traceId(trace1.id())
                    .build();

            var trace2 = factory.manufacturePojo(Trace.class).toBuilder()
                    .projectName(experiment1.name())
                    .output(JsonUtils.readTree(Map.of("result", "failure")))
                    .build();
            traceResourceClient.createTrace(trace2, apiKey, workspaceName);

            var experimentItem2 = ExperimentItem.builder()
                    .experimentId(experiment1.id())
                    .datasetItemId(datasetItem2.id())
                    .traceId(trace2.id())
                    .build();

            var experimentItemsBatch = new ExperimentItemsBatch(Set.of(experimentItem1, experimentItem2));

            DatasetsResourceTest.this.createAndAssert(experimentItemsBatch, apiKey, workspaceName);

            // Generate random feedback scores using PODAM
            var feedbackScore1 = factory.manufacturePojo(FeedbackScoreBatchItem.class).toBuilder()
                    .id(trace1.id())
                    .projectName(trace1.projectName())
                    .name("accuracy")
                    .source(ScoreSource.SDK)
                    .build();

            var feedbackScore2 = factory.manufacturePojo(FeedbackScoreBatchItem.class).toBuilder()
                    .id(trace2.id())
                    .projectName(trace2.projectName())
                    .name("accuracy")
                    .source(ScoreSource.SDK)
                    .build();

            traceResourceClient.feedbackScores(List.of(feedbackScore1, feedbackScore2), apiKey,
                    workspaceName);

            // Fetch traces to get actual durations
            var createdTrace1 = traceResourceClient.getById(trace1.id(), workspaceName, apiKey);
            var createdTrace2 = traceResourceClient.getById(trace2.id(), workspaceName, apiKey);

            var outputFilter = List.of(ExperimentsComparisonFilter.builder()
                    .field(ExperimentsComparisonValidKnownField.OUTPUT.getQueryParamField())
                    .operator(Operator.CONTAINS)
                    .value("success")
                    .build());

            // Calculate expected values from test data
            // Expected: Only trace1 matches filter (output contains "success")
            var matchingExperimentItems = List.of(experimentItem1); // Only experimentItem1 has trace1 which has "success"
            var matchingFeedbackScores = List.of(feedbackScore1); // Only feedbackScore1 for trace1
            var experimentItemsCount = (long) matchingExperimentItems.size();
            var traceCount = (long) matchingFeedbackScores.size();
            var expectedAvgValue = matchingFeedbackScores.stream()
                    .map(FeedbackScoreItem::value)
                    .reduce(BigDecimal.ZERO, BigDecimal::add)
                    .divide(BigDecimal.valueOf(matchingFeedbackScores.size()), java.math.RoundingMode.HALF_UP);

            // Calculate duration percentiles from trace1 only (trace2 is filtered out)
            var traceDurations = List.of(createdTrace1.duration())
                    .stream()
                    .filter(Objects::nonNull)
                    .toList();
            var durationPercentiles = StatsUtils.calculateQuantiles(traceDurations, List.of(0.50, 0.90, 0.99));

            var stats = datasetResourceClient.getDatasetExperimentItemsStats(
                    datasetId,
                    List.of(experiment1.id()),
                    apiKey,
                    workspaceName,
                    outputFilter);

            // Assert the whole ProjectStats object - filter matches only trace1
            assertThat(stats).isNotNull();
            assertThat(stats.stats()).hasSizeGreaterThanOrEqualTo(4);

            // Verify required stat names are present
            assertThat(stats.stats())
                    .extracting(ProjectStatItem::getName)
                    .contains(StatsMapper.EXPERIMENT_ITEMS_COUNT, StatsMapper.TRACE_COUNT,
                            StatsMapper.TOTAL_ESTIMATED_COST, StatsMapper.DURATION, "feedback_scores.accuracy");

            // Calculate feedback score percentiles from matching feedback scores only
            var feedbackScoreValues = matchingFeedbackScores.stream()
                    .map(FeedbackScoreItem::value)
                    .map(BigDecimal::doubleValue)
                    .toList();
            var feedbackScorePercentiles = StatsUtils.calculateQuantiles(feedbackScoreValues,
                    List.of(0.50, 0.90, 0.99));

            // Build complete expected stats list from calculated values
            List<ProjectStatItem<?>> expectedStats = List.of(
                    new CountValueStat(StatsMapper.EXPERIMENT_ITEMS_COUNT, experimentItemsCount),
                    new CountValueStat(StatsMapper.TRACE_COUNT, traceCount),
                    new AvgValueStat(StatsMapper.TOTAL_ESTIMATED_COST, 0.0), // No costs in test data
                    new PercentageValueStat(StatsMapper.TOTAL_ESTIMATED_COST,
                            PercentageValues.builder().p50(BigDecimal.ZERO).p90(BigDecimal.ZERO).p99(BigDecimal.ZERO)
                                    .build()),
                    new PercentageValueStat(StatsMapper.DURATION,
                            PercentageValues.builder().p50(durationPercentiles.get(0)).p90(durationPercentiles.get(1))
                                    .p99(durationPercentiles.get(2)).build()),
                    new AvgValueStat("feedback_scores.accuracy", expectedAvgValue.doubleValue()),
                    new PercentageValueStat("feedback_scores.accuracy",
                            PercentageValues.builder().p50(feedbackScorePercentiles.get(0))
                                    .p90(feedbackScorePercentiles.get(1)).p99(feedbackScorePercentiles.get(2)).build()),
                    new PercentageValueStat("usage.total_tokens",
                            PercentageValues.builder().p50(BigDecimal.ZERO).p90(BigDecimal.ZERO).p99(BigDecimal.ZERO)
                                    .build()));

            // Assert the whole ProjectStats object using TraceAssertions
            TraceAssertions.assertStats(stats.stats(), expectedStats);
        }

        @Test
        @DisplayName("Success: Get experiment items stats with multiple experiments")
        void getExperimentItemsStats__multipleExperiments() {
            var workspaceName = UUID.randomUUID().toString();
            var workspaceId = UUID.randomUUID().toString();
            var apiKey = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            var dataset = buildDataset();
            var datasetId = datasetResourceClient.createDataset(dataset, apiKey, workspaceName);

            // Note: Use datasetName instead of datasetId because ExperimentService.create
            // resolves the dataset from datasetName via getOrCreateDataset()
            var experiment1 = experimentResourceClient.createPartialExperiment()
                    .datasetName(dataset.name())
                    .build();
            createAndAssert(experiment1, apiKey, workspaceName);

            var experiment2 = experimentResourceClient.createPartialExperiment()
                    .datasetName(dataset.name())
                    .build();
            createAndAssert(experiment2, apiKey, workspaceName);

            var experiment3 = experimentResourceClient.createPartialExperiment()
                    .datasetName(dataset.name())
                    .build();
            createAndAssert(experiment3, apiKey, workspaceName);

            var datasetItem1 = DatasetResourceClient.buildDatasetItem(factory);
            var datasetItem2 = DatasetResourceClient.buildDatasetItem(factory);
            var datasetItem3 = DatasetResourceClient.buildDatasetItem(factory);

            datasetResourceClient.createDatasetItems(
                    DatasetItemBatch.builder()
                            .items(List.of(datasetItem1, datasetItem2, datasetItem3))
                            .datasetId(datasetId)
                            .build(),
                    workspaceName,
                    apiKey);

            // Fetch created items to get their actual row IDs (needed for dataset versioning)
            var createdItemsPage = datasetResourceClient.getDatasetItems(datasetId, Map.of("size", 3), apiKey,
                    workspaceName);
            var createdItems = createdItemsPage.content();
            assertThat(createdItems).hasSize(3);

            var trace1 = factory.manufacturePojo(Trace.class).toBuilder()
                    .projectName(experiment1.name())
                    .build();
            traceResourceClient.createTrace(trace1, apiKey, workspaceName);

            var trace2 = factory.manufacturePojo(Trace.class).toBuilder()
                    .projectName(experiment2.name())
                    .build();
            traceResourceClient.createTrace(trace2, apiKey, workspaceName);

            var trace3 = factory.manufacturePojo(Trace.class).toBuilder()
                    .projectName(experiment3.name())
                    .build();
            traceResourceClient.createTrace(trace3, apiKey, workspaceName);

            var experimentItem1 = ExperimentItem.builder()
                    .experimentId(experiment1.id())
                    .datasetItemId(createdItems.get(0).id())
                    .traceId(trace1.id())
                    .output(JsonUtils.readTree(Map.of("result", "output1")))
                    .build();

            var experimentItem2 = ExperimentItem.builder()
                    .experimentId(experiment2.id())
                    .datasetItemId(createdItems.get(1).id())
                    .traceId(trace2.id())
                    .output(JsonUtils.readTree(Map.of("result", "output2")))
                    .build();

            var experimentItem3 = ExperimentItem.builder()
                    .experimentId(experiment3.id())
                    .datasetItemId(createdItems.get(2).id())
                    .traceId(trace3.id())
                    .output(JsonUtils.readTree(Map.of("result", "output3")))
                    .build();

            var experimentItemsBatch = new ExperimentItemsBatch(
                    Set.of(experimentItem1, experimentItem2, experimentItem3));

            DatasetsResourceTest.this.createAndAssert(experimentItemsBatch, apiKey, workspaceName);

            // Generate random feedback scores using PODAM
            var feedbackScore1 = factory.manufacturePojo(FeedbackScoreBatchItem.class).toBuilder()
                    .id(trace1.id())
                    .name("quality")
                    .projectName(trace1.projectName())
                    .source(ScoreSource.SDK)
                    .build();

            var feedbackScore2 = factory.manufacturePojo(FeedbackScoreBatchItem.class).toBuilder()
                    .id(trace2.id())
                    .name("quality")
                    .projectName(trace2.projectName())
                    .source(ScoreSource.SDK)
                    .build();

            var feedbackScore3 = factory.manufacturePojo(FeedbackScoreBatchItem.class).toBuilder()
                    .id(trace3.id())
                    .name("quality")
                    .projectName(trace3.projectName())
                    .source(ScoreSource.SDK)
                    .build();

            var allExperimentItems = List.of(experimentItem1, experimentItem2, experimentItem3);
            var feedbackScores = List.of(feedbackScore1, feedbackScore2, feedbackScore3);

            traceResourceClient.feedbackScores(feedbackScores, apiKey, workspaceName);

            // Fetch traces to get actual durations
            var createdTrace1 = traceResourceClient.getById(trace1.id(), workspaceName, apiKey);
            var createdTrace2 = traceResourceClient.getById(trace2.id(), workspaceName, apiKey);
            var createdTrace3 = traceResourceClient.getById(trace3.id(), workspaceName, apiKey);

            // Calculate expected values from test data
            var experimentItemsCount = (long) allExperimentItems.size();
            var traceCount = (long) feedbackScores.size();
            var expectedAvgValue = feedbackScores.stream()
                    .map(FeedbackScoreItem::value)
                    .reduce(BigDecimal.ZERO, BigDecimal::add)
                    .divide(BigDecimal.valueOf(feedbackScores.size()), java.math.RoundingMode.HALF_UP);

            // Calculate duration percentiles from all three traces
            var traceDurations = List.of(createdTrace1.duration(), createdTrace2.duration(), createdTrace3.duration())
                    .stream()
                    .filter(Objects::nonNull)
                    .toList();
            var durationPercentiles = StatsUtils.calculateQuantiles(traceDurations, List.of(0.50, 0.90, 0.99));

            // Calculate feedback score percentiles from test data
            var feedbackScoreValues = feedbackScores.stream()
                    .map(FeedbackScoreItem::value)
                    .map(BigDecimal::doubleValue)
                    .toList();
            var feedbackScorePercentiles = StatsUtils.calculateQuantiles(feedbackScoreValues,
                    List.of(0.50, 0.90, 0.99));

            var stats = datasetResourceClient.getDatasetExperimentItemsStats(
                    datasetId,
                    List.of(experiment1.id(), experiment2.id(), experiment3.id()),
                    apiKey,
                    workspaceName,
                    null);

            // Build complete expected stats list from calculated values
            List<ProjectStatItem<?>> expectedStats = List.of(
                    new CountValueStat(StatsMapper.EXPERIMENT_ITEMS_COUNT, experimentItemsCount),
                    new CountValueStat(StatsMapper.TRACE_COUNT, traceCount),
                    new AvgValueStat(StatsMapper.TOTAL_ESTIMATED_COST, 0.0), // No costs in test data
                    new PercentageValueStat(StatsMapper.TOTAL_ESTIMATED_COST,
                            PercentageValues.builder()
                                    .p50(BigDecimal.ZERO) // p50 - no cost data
                                    .p90(BigDecimal.ZERO) // p90
                                    .p99(BigDecimal.ZERO) // p99
                                    .build()),
                    new PercentageValueStat(StatsMapper.DURATION,
                            PercentageValues.builder()
                                    .p50(durationPercentiles.get(0)) // p50
                                    .p90(durationPercentiles.get(1)) // p90
                                    .p99(durationPercentiles.get(2)) // p99
                                    .build()),
                    new AvgValueStat("feedback_scores.quality", expectedAvgValue.doubleValue()),
                    new PercentageValueStat("feedback_scores.quality",
                            PercentageValues.builder()
                                    .p50(feedbackScorePercentiles.get(0)) // p50
                                    .p90(feedbackScorePercentiles.get(1)) // p90
                                    .p99(feedbackScorePercentiles.get(2)) // p99
                                    .build()),
                    new PercentageValueStat("usage.total_tokens",
                            PercentageValues.builder()
                                    .p50(BigDecimal.ZERO) // p50 - no usage data
                                    .p90(BigDecimal.ZERO) // p90
                                    .p99(BigDecimal.ZERO) // p99
                                    .build()));

            // Assert the whole ProjectStats object using TraceAssertions
            TraceAssertions.assertStats(stats.stats(), expectedStats);
        }

        @Test
        @DisplayName("Success: Get experiment items stats with is_not_empty feedback scores filter")
        void getExperimentItemsStats__withFeedbackScoresIsNotEmptyFilter() {
            var workspaceName = UUID.randomUUID().toString();
            var workspaceId = UUID.randomUUID().toString();
            var apiKey = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            var dataset = buildDataset();
            var datasetId = datasetResourceClient.createDataset(dataset, apiKey, workspaceName);

            // Note: Use datasetName instead of datasetId because ExperimentService.create
            // resolves the dataset from datasetName via getOrCreateDataset()
            var experiment = experimentResourceClient.createPartialExperiment()
                    .datasetName(dataset.name())
                    .build();
            createAndAssert(experiment, apiKey, workspaceName);

            // Create dataset items
            var datasetItem1 = DatasetResourceClient.buildDatasetItem(factory);
            var datasetItem2 = DatasetResourceClient.buildDatasetItem(factory);
            datasetResourceClient.createDatasetItems(
                    DatasetItemBatch.builder()
                            .items(List.of(datasetItem1, datasetItem2))
                            .datasetId(datasetId)
                            .build(),
                    workspaceName,
                    apiKey);

            // Create trace WITH feedback score
            var trace1 = factory.manufacturePojo(Trace.class).toBuilder()
                    .projectName(experiment.name())
                    .build();
            traceResourceClient.createTrace(trace1, apiKey, workspaceName);

            // Create trace WITHOUT feedback score
            var trace2 = factory.manufacturePojo(Trace.class).toBuilder()
                    .projectName(experiment.name())
                    .build();
            traceResourceClient.createTrace(trace2, apiKey, workspaceName);

            // Create experiment items
            var experimentItem1 = ExperimentItem.builder()
                    .experimentId(experiment.id())
                    .datasetItemId(datasetItem1.id())
                    .traceId(trace1.id())
                    .build();
            var experimentItem2 = ExperimentItem.builder()
                    .experimentId(experiment.id())
                    .datasetItemId(datasetItem2.id())
                    .traceId(trace2.id())
                    .build();

            var experimentItemsBatch = new ExperimentItemsBatch(Set.of(experimentItem1, experimentItem2));
            DatasetsResourceTest.this.createAndAssert(experimentItemsBatch, apiKey, workspaceName);

            // Add feedback score to trace1 only
            var feedbackScoreName = "UserFeedback"; // Use name without spaces to avoid URL encoding issues
            var feedbackScore1 = factory.manufacturePojo(FeedbackScoreBatchItem.class).toBuilder()
                    .id(trace1.id())
                    .projectName(experiment.name())
                    .name(feedbackScoreName)
                    .value(BigDecimal.valueOf(4.5))
                    .build();
            traceResourceClient.feedbackScores(List.of(feedbackScore1), apiKey, workspaceName);

            // Create filter for is_not_empty on feedback score
            var filters = List.of(
                    ExperimentsComparisonFilter.builder()
                            .field(ExperimentsComparisonValidKnownField.FEEDBACK_SCORES.getQueryParamField())
                            .operator(Operator.IS_NOT_EMPTY)
                            .key(feedbackScoreName)
                            .value("")
                            .build());

            // Query with is_not_empty filter - should return only trace1 stats
            var stats = datasetResourceClient.getDatasetExperimentItemsStats(
                    datasetId,
                    List.of(experiment.id()),
                    apiKey,
                    workspaceName,
                    filters);

            // Fetch the trace with feedback score to get actual duration
            var createdTrace1 = traceResourceClient.getById(trace1.id(), workspaceName, apiKey);

            // Calculate expected values - should only include trace1 which has feedback score
            var experimentItemsCount = 1L; // Only experiment item 1 has feedback score
            var traceCount = 1L; // Only trace1 has feedback score
            var expectedAvgValue = feedbackScore1.value();

            var durationPercentiles = StatsUtils.calculateQuantiles(
                    List.of(createdTrace1.duration()),
                    List.of(0.50, 0.90, 0.99));

            // Calculate feedback score percentiles from test data (single value)
            var feedbackScorePercentiles = StatsUtils.calculateQuantiles(
                    List.of(feedbackScore1.value().doubleValue()),
                    List.of(0.50, 0.90, 0.99));

            // Build complete expected stats list
            List<ProjectStatItem<?>> expectedStats = List.of(
                    new CountValueStat(StatsMapper.EXPERIMENT_ITEMS_COUNT, experimentItemsCount),
                    new CountValueStat(StatsMapper.TRACE_COUNT, traceCount),
                    new AvgValueStat(StatsMapper.TOTAL_ESTIMATED_COST, 0.0), // No costs in test data
                    new PercentageValueStat(StatsMapper.TOTAL_ESTIMATED_COST,
                            PercentageValues.builder()
                                    .p50(BigDecimal.ZERO) // p50 - no cost data
                                    .p90(BigDecimal.ZERO) // p90
                                    .p99(BigDecimal.ZERO) // p99
                                    .build()),
                    new PercentageValueStat(StatsMapper.DURATION,
                            PercentageValues.builder()
                                    .p50(durationPercentiles.get(0)) // p50
                                    .p90(durationPercentiles.get(1)) // p90
                                    .p99(durationPercentiles.get(2)) // p99
                                    .build()),
                    new AvgValueStat("feedback_scores.%s".formatted(feedbackScoreName),
                            expectedAvgValue.doubleValue()),
                    new PercentageValueStat("feedback_scores.%s".formatted(feedbackScoreName),
                            PercentageValues.builder()
                                    .p50(feedbackScorePercentiles.get(0)) // p50
                                    .p90(feedbackScorePercentiles.get(1)) // p90
                                    .p99(feedbackScorePercentiles.get(2)) // p99
                                    .build()),
                    new PercentageValueStat("usage.total_tokens",
                            PercentageValues.builder()
                                    .p50(BigDecimal.ZERO) // p50 - no usage data
                                    .p90(BigDecimal.ZERO) // p90
                                    .p99(BigDecimal.ZERO) // p99
                                    .build()));

            // Assert the whole ProjectStats object using TraceAssertions
            TraceAssertions.assertStats(stats.stats(), expectedStats);
        }

        @ParameterizedTest(name = "Duration filter: {0} {1}ms")
        @MethodSource("durationFilterTestCases")
        @DisplayName("Success: Get experiment items with duration filter")
        void getExperimentItems__withDurationFilter__thenReturnFilteredItems(
                Operator operator,
                long filterValueMs,
                List<Integer> expectedTraceIndices) {

            var workspaceName = UUID.randomUUID().toString();
            var workspaceId = UUID.randomUUID().toString();
            var apiKey = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            var dataset = buildDataset();
            var datasetId = datasetResourceClient.createDataset(dataset, apiKey, workspaceName);

            // Note: Use datasetName instead of datasetId because ExperimentService.create
            // resolves the dataset from datasetName via getOrCreateDataset()
            var experiment = experimentResourceClient.createPartialExperiment()
                    .datasetName(dataset.name())
                    .build();
            createAndAssert(experiment, apiKey, workspaceName);

            // Create dataset items
            var datasetItem1 = DatasetResourceClient.buildDatasetItem(factory);
            var datasetItem2 = DatasetResourceClient.buildDatasetItem(factory);
            var datasetItem3 = DatasetResourceClient.buildDatasetItem(factory);
            datasetResourceClient.createDatasetItems(
                    DatasetItemBatch.builder()
                            .items(List.of(datasetItem1, datasetItem2, datasetItem3))
                            .datasetId(datasetId)
                            .build(),
                    workspaceName,
                    apiKey);

            // Create traces with KNOWN, CONTROLLED durations
            // Using explicit start and end times to ensure predictable durations
            var baseTime = Instant.now().truncatedTo(ChronoUnit.SECONDS);

            // Trace 1: Duration = 500ms
            var trace1 = factory.manufacturePojo(Trace.class).toBuilder()
                    .projectName(experiment.name())
                    .startTime(baseTime)
                    .endTime(baseTime.plusMillis(500))
                    .build();
            traceResourceClient.createTrace(trace1, apiKey, workspaceName);

            // Trace 2: Duration = 1500ms
            var trace2 = factory.manufacturePojo(Trace.class).toBuilder()
                    .projectName(experiment.name())
                    .startTime(baseTime)
                    .endTime(baseTime.plusMillis(1500))
                    .build();
            traceResourceClient.createTrace(trace2, apiKey, workspaceName);

            // Trace 3: Duration = 2500ms
            var trace3 = factory.manufacturePojo(Trace.class).toBuilder()
                    .projectName(experiment.name())
                    .startTime(baseTime)
                    .endTime(baseTime.plusMillis(2500))
                    .build();
            traceResourceClient.createTrace(trace3, apiKey, workspaceName);

            // Create experiment items linking dataset items to traces
            var experimentItem1 = ExperimentItem.builder()
                    .experimentId(experiment.id())
                    .datasetItemId(datasetItem1.id())
                    .traceId(trace1.id())
                    .build();
            var experimentItem2 = ExperimentItem.builder()
                    .experimentId(experiment.id())
                    .datasetItemId(datasetItem2.id())
                    .traceId(trace2.id())
                    .build();
            var experimentItem3 = ExperimentItem.builder()
                    .experimentId(experiment.id())
                    .datasetItemId(datasetItem3.id())
                    .traceId(trace3.id())
                    .build();

            var experimentItemsBatch = new ExperimentItemsBatch(
                    Set.of(experimentItem1, experimentItem2, experimentItem3));
            DatasetsResourceTest.this.createAndAssert(experimentItemsBatch, apiKey, workspaceName);

            // Apply duration filter
            var filters = List.of(
                    ExperimentsComparisonFilter.builder()
                            .field(ExperimentsComparisonValidKnownField.DURATION.getQueryParamField())
                            .operator(operator)
                            .value(String.valueOf(filterValueMs))
                            .build());

            // Query stats with duration filter
            var stats = datasetResourceClient.getDatasetExperimentItemsStats(
                    datasetId,
                    List.of(experiment.id()),
                    apiKey,
                    workspaceName,
                    filters);

            // Verify experiment items count matches expected filtered results
            var expectedItemsCount = (long) expectedTraceIndices.size();

            // Assert: Verify experiment items count and trace count match expected filtered results
            // Using direct assertion since we only care about the count matching the expected filter results
            assertThat(stats.stats()).isNotNull();

            var experimentItemsCountStat = stats.stats().stream()
                    .filter(stat -> StatsMapper.EXPERIMENT_ITEMS_COUNT.equals(stat.getName()))
                    .findFirst()
                    .orElseThrow(() -> new AssertionError("Expected EXPERIMENT_ITEMS_COUNT stat to be present"));

            assertThat(((CountValueStat) experimentItemsCountStat).getValue())
                    .as("Duration filter %s %dms should return %d items (traces %s)",
                            operator, filterValueMs, expectedItemsCount, expectedTraceIndices)
                    .isEqualTo(expectedItemsCount);

            // Verify trace count matches expected filtered results
            var traceCountStat = stats.stats().stream()
                    .filter(stat -> StatsMapper.TRACE_COUNT.equals(stat.getName()))
                    .findFirst()
                    .orElseThrow(() -> new AssertionError("Expected TRACE_COUNT stat to be present"));

            assertThat(((CountValueStat) traceCountStat).getValue())
                    .isEqualTo(expectedItemsCount);
        }

        /**
         * Test cases for duration filtering with different operators.
         * Parameters: operator, filter value in ms, expected trace indices (0-based)
         *
         * Test data:
         * - Trace 0: 500ms
         * - Trace 1: 1500ms
         * - Trace 2: 2500ms
         */
        static Stream<Arguments> durationFilterTestCases() {
            return Stream.of(
                    // GREATER_THAN: Return traces with duration > threshold
                    Arguments.of(Operator.GREATER_THAN, 1000L, List.of(1, 2)), // > 1000ms: 1500ms, 2500ms
                    Arguments.of(Operator.GREATER_THAN, 2000L, List.of(2)), // > 2000ms: 2500ms
                    Arguments.of(Operator.GREATER_THAN, 3000L, List.of()), // > 3000ms: none

                    // GREATER_THAN_EQUAL: Return traces with duration >= threshold
                    Arguments.of(Operator.GREATER_THAN_EQUAL, 1500L, List.of(1, 2)), // >= 1500ms: 1500ms, 2500ms
                    Arguments.of(Operator.GREATER_THAN_EQUAL, 2500L, List.of(2)), // >= 2500ms: 2500ms

                    // LESS_THAN: Return traces with duration < threshold
                    Arguments.of(Operator.LESS_THAN, 1000L, List.of(0)), // < 1000ms: 500ms
                    Arguments.of(Operator.LESS_THAN, 2000L, List.of(0, 1)), // < 2000ms: 500ms, 1500ms
                    Arguments.of(Operator.LESS_THAN, 400L, List.of()), // < 400ms: none

                    // LESS_THAN_EQUAL: Return traces with duration <= threshold
                    Arguments.of(Operator.LESS_THAN_EQUAL, 500L, List.of(0)), // <= 500ms: 500ms
                    Arguments.of(Operator.LESS_THAN_EQUAL, 1500L, List.of(0, 1)), // <= 1500ms: 500ms, 1500ms

                    // EQUAL: Return traces with duration = threshold
                    Arguments.of(Operator.EQUAL, 500L, List.of(0)), // = 500ms: 500ms
                    Arguments.of(Operator.EQUAL, 1500L, List.of(1)), // = 1500ms: 1500ms
                    Arguments.of(Operator.EQUAL, 1000L, List.of()), // = 1000ms: none

                    // NOT_EQUAL: Return traces with duration != threshold
                    Arguments.of(Operator.NOT_EQUAL, 1500L, List.of(0, 2)), // != 1500ms: 500ms, 2500ms
                    Arguments.of(Operator.NOT_EQUAL, 1000L, List.of(0, 1, 2)) // != 1000ms: all
            );
        }
    }

    @Nested
    @DisplayName("OPIK-2469: Cross-Project Traces Duplicate Test")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class CrossProjectTracesDuplicateTest {

        @Test
        @DisplayName("Should return unique experiment items when trace has spans in multiple projects")
        void findDatasetItemsWithExperimentItems__whenTraceHasSpansInMultipleProjects__thenReturnUniqueItems() {

            var workspaceName = UUID.randomUUID().toString();
            var apiKey = UUID.randomUUID().toString();
            var workspaceId = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            // Create dataset
            var dataset = buildDataset();
            var datasetId = createAndAssert(dataset, apiKey, workspaceName);

            // Create dataset item
            var datasetItem = DatasetResourceClient.buildDatasetItem(factory);
            var datasetItemBatch = DatasetItemBatch.builder()
                    .datasetId(datasetId)
                    .items(List.of(datasetItem))
                    .build();
            putAndAssert(datasetItemBatch, workspaceName, apiKey);

            // Create Project A and Project B
            var projectA = UUID.randomUUID().toString();
            var projectB = UUID.randomUUID().toString();

            // Create trace in Project A
            var trace1 = factory.manufacturePojo(Trace.class).toBuilder()
                    .projectName(projectA)
                    .build();
            createAndAssert(trace1, workspaceName, apiKey);

            // Create span in Project A for trace1
            var span1InProjectA = factory.manufacturePojo(Span.class).toBuilder()
                    .projectName(projectA)
                    .traceId(trace1.id())
                    .build();
            createSpan(span1InProjectA, apiKey, workspaceName);

            // ROOT CAUSE SIMULATION: Create span in Project B for the SAME trace (trace1)
            // This creates a cross-project trace scenario through the API
            var span1InProjectB = factory.manufacturePojo(Span.class).toBuilder()
                    .projectName(projectB)
                    .traceId(trace1.id())
                    .build();
            createSpan(span1InProjectB, apiKey, workspaceName);

            // Create another trace in Project A (no cross-project issue)
            var trace2 = factory.manufacturePojo(Trace.class).toBuilder()
                    .projectName(projectA)
                    .build();
            createAndAssert(trace2, workspaceName, apiKey);

            // Create experiment items for both traces
            var experimentId = createExperimentForDataset(dataset, apiKey, workspaceName);

            var experimentItem1 = factory.manufacturePojo(ExperimentItem.class).toBuilder()
                    .experimentId(experimentId)
                    .datasetItemId(datasetItem.id())
                    .traceId(trace1.id())
                    .input(trace1.input())
                    .output(trace1.output())
                    .build();

            var experimentItem2 = factory.manufacturePojo(ExperimentItem.class).toBuilder()
                    .experimentId(experimentId)
                    .datasetItemId(datasetItem.id())
                    .traceId(trace2.id())
                    .input(trace2.input())
                    .output(trace2.output())
                    .build();

            var experimentItemsBatch = ExperimentItemsBatch.builder()
                    .experimentItems(Set.of(experimentItem1, experimentItem2))
                    .build();
            createAndAssert(experimentItemsBatch, apiKey, workspaceName);

            // Query the endpoint
            var result = datasetResourceClient.getDatasetItemsWithExperimentItems(
                    datasetId,
                    List.of(experimentId),
                    apiKey,
                    workspaceName);

            // Assert results
            assertThat(result).isNotNull();
            assertThat(result.content()).hasSize(1);

            var datasetItemResult = result.content().get(0);
            assertThat(datasetItemResult.id()).isEqualTo(datasetItem.id());

            // CRITICAL ASSERTION: Should have exactly 2 unique experiment items (no duplicates)
            // Without the fix, trace1 appears twice because it has spans in 2 projects
            var experimentItems = datasetItemResult.experimentItems();
            assertThat(experimentItems).isNotNull();

            // Count experiment items by their ID to detect duplicates
            var experimentItemIds = experimentItems.stream()
                    .map(ExperimentItem::id)
                    .collect(Collectors.toList());

            var uniqueIds = new HashSet<>(experimentItemIds);

            // THIS IS THE KEY ASSERTION - Verifies fix for OPIK-2469
            assertThat(experimentItemIds)
                    .as("Should not contain duplicate experiment item IDs - trace1 has spans in 2 projects but should appear once")
                    .hasSameSizeAs(uniqueIds)
                    .as("Should have exactly 2 unique experiment items")
                    .hasSize(2);

            // Verify the correct experiment items are present
            assertThat(uniqueIds).containsExactlyInAnyOrder(experimentItem1.id(), experimentItem2.id());

            // Verify each experiment item appears only once
            experimentItemIds.forEach(id -> {
                long count = experimentItemIds.stream().filter(i -> i.equals(id)).count();
                assertThat(count)
                        .as("Experiment item '%s' should appear exactly once, but appears '%d' times", id, count)
                        .isEqualTo(1);
            });
        }
    }

    @Nested
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    @DisplayName("Experiment Items Sorting and Filtering: OPIK-2936")
    class ExperimentItemsSortingAndFiltering {

        @Test
        @DisplayName("should sort experiment items by avg(total_estimated_cost) across trials in descending order: OPIK-4611")
        void sortByTotalEstimatedCost__whenDescendingOrder__thenReturnSortedByAverage() {
            var apiKey = UUID.randomUUID().toString();
            var workspaceName = UUID.randomUUID().toString();
            var workspaceId = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            var projectName = RandomStringUtils.randomAlphanumeric(10);

            var dataset = buildDataset();
            var datasetId = createAndAssert(dataset, apiKey, workspaceName);

            var datasetItemBatch = DatasetResourceClient.buildDatasetItemBatch(factory).toBuilder()
                    .datasetId(datasetId)
                    .items(IntStream.range(0, 3)
                            .mapToObj(i -> DatasetResourceClient.buildDatasetItem(factory))
                            .toList())
                    .build();
            putAndAssert(datasetItemBatch, workspaceName, apiKey);
            var datasetItems = datasetItemBatch.items();

            // 6 traces (2 trials per dataset item)
            var traces = IntStream.range(0, 6)
                    .mapToObj(i -> factory.manufacturePojo(Trace.class).toBuilder()
                            .projectName(projectName).build())
                    .toList();
            var traceIds = traces.stream()
                    .map(trace -> createTrace(trace, apiKey, workspaceName))
                    .toList();

            var experimentId = createExperimentForDataset(dataset, apiKey, workspaceName);

            // Batch 1 (earlier trials): A=40, B=10, C=30
            var batch1Costs = List.of(BigDecimal.valueOf(40), BigDecimal.valueOf(10), BigDecimal.valueOf(30));
            var batch1Spans = IntStream.range(0, 3)
                    .mapToObj(i -> factory.manufacturePojo(Span.class).toBuilder()
                            .projectName(projectName)
                            .traceId(traceIds.get(i))
                            .totalEstimatedCost(batch1Costs.get(i))
                            .build())
                    .toList();
            spanResourceClient.batchCreateSpans(batch1Spans, apiKey, workspaceName);

            var batch1Items = IntStream.range(0, 3)
                    .mapToObj(i -> factory.manufacturePojo(ExperimentItem.class).toBuilder()
                            .experimentId(experimentId)
                            .datasetItemId(datasetItems.get(i).id())
                            .traceId(traceIds.get(i))
                            .build())
                    .toList();
            createAndAssert(ExperimentItemsBatch.builder()
                    .experimentItems(new HashSet<>(batch1Items)).build(), apiKey, workspaceName);

            // Batch 2 (later trials): A=5, B=30, C=2
            // avg: A=(40+5)/2=22.5, B=(10+30)/2=20, C=(30+2)/2=16
            // DESC by avg: A(22.5), B(20), C(16)
            var batch2Costs = List.of(BigDecimal.valueOf(5), BigDecimal.valueOf(30), BigDecimal.valueOf(2));
            var batch2Spans = IntStream.range(0, 3)
                    .mapToObj(i -> factory.manufacturePojo(Span.class).toBuilder()
                            .projectName(projectName)
                            .traceId(traceIds.get(i + 3))
                            .totalEstimatedCost(batch2Costs.get(i))
                            .build())
                    .toList();
            spanResourceClient.batchCreateSpans(batch2Spans, apiKey, workspaceName);

            var batch2Items = IntStream.range(0, 3)
                    .mapToObj(i -> factory.manufacturePojo(ExperimentItem.class).toBuilder()
                            .experimentId(experimentId)
                            .datasetItemId(datasetItems.get(i).id())
                            .traceId(traceIds.get(i + 3))
                            .build())
                    .toList();
            createAndAssert(ExperimentItemsBatch.builder()
                    .experimentItems(new HashSet<>(batch2Items)).build(), apiKey, workspaceName);

            var sorting = toURLEncodedQueryParam(
                    List.of(new SortingField("total_estimated_cost", Direction.DESC)));
            var experimentIdsParam = JsonUtils.writeValueAsString(List.of(experimentId));

            try (var actualResponse = client.target(BASE_RESOURCE_URI.formatted(baseURI))
                    .path(datasetId.toString())
                    .path(DATASET_ITEMS_WITH_EXPERIMENT_ITEMS_PATH)
                    .queryParam("experiment_ids", experimentIdsParam)
                    .queryParam("sorting", sorting)
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, apiKey)
                    .header(WORKSPACE_HEADER, workspaceName)
                    .get()) {

                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_OK);
                var actualPage = actualResponse.readEntity(DatasetItemPage.class);

                // Verify sorted by avg cost DESC: A(22.5), B(20), C(16)
                assertThat(actualPage.content())
                        .extracting(DatasetItem::id)
                        .containsExactly(
                                datasetItems.get(0).id(),
                                datasetItems.get(1).id(),
                                datasetItems.get(2).id());
            }
        }

        @Test
        @DisplayName("should sort experiment items by avgMap(usage.total_tokens) across trials in ascending order: OPIK-4611")
        void sortByUsageTotalTokens__whenAscendingOrder__thenReturnSortedByAverage() {
            var apiKey = UUID.randomUUID().toString();
            var workspaceName = UUID.randomUUID().toString();
            var workspaceId = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            var projectName = RandomStringUtils.randomAlphanumeric(10);

            var dataset = buildDataset();
            var datasetId = createAndAssert(dataset, apiKey, workspaceName);

            var datasetItemBatch = DatasetResourceClient.buildDatasetItemBatch(factory).toBuilder()
                    .datasetId(datasetId)
                    .items(IntStream.range(0, 3)
                            .mapToObj(i -> DatasetResourceClient.buildDatasetItem(factory))
                            .toList())
                    .build();
            putAndAssert(datasetItemBatch, workspaceName, apiKey);
            var datasetItems = datasetItemBatch.items();

            // 6 traces (2 trials per dataset item)
            var traces = IntStream.range(0, 6)
                    .mapToObj(i -> factory.manufacturePojo(Trace.class).toBuilder()
                            .projectName(projectName).build())
                    .toList();
            var traceIds = traces.stream()
                    .map(trace -> createTrace(trace, apiKey, workspaceName))
                    .toList();

            var experimentId = createExperimentForDataset(dataset, apiKey, workspaceName);

            // Batch 1 (earlier trials): A=200, B=40, C=120
            var batch1Usage = List.of(
                    Map.of("total_tokens", 200, "prompt_tokens", 100, "completion_tokens", 100),
                    Map.of("total_tokens", 40, "prompt_tokens", 20, "completion_tokens", 20),
                    Map.of("total_tokens", 120, "prompt_tokens", 60, "completion_tokens", 60));
            var batch1Spans = IntStream.range(0, 3)
                    .mapToObj(i -> factory.manufacturePojo(Span.class).toBuilder()
                            .projectName(projectName)
                            .traceId(traceIds.get(i))
                            .usage(batch1Usage.get(i))
                            .build())
                    .toList();
            spanResourceClient.batchCreateSpans(batch1Spans, apiKey, workspaceName);

            var batch1Items = IntStream.range(0, 3)
                    .mapToObj(i -> factory.manufacturePojo(ExperimentItem.class).toBuilder()
                            .experimentId(experimentId)
                            .datasetItemId(datasetItems.get(i).id())
                            .traceId(traceIds.get(i))
                            .build())
                    .toList();
            createAndAssert(ExperimentItemsBatch.builder()
                    .experimentItems(new HashSet<>(batch1Items)).build(), apiKey, workspaceName);

            // Batch 2 (later trials): A=20, B=160, C=10
            // avgMap: A=(200+20)/2=110, B=(40+160)/2=100, C=(120+10)/2=65
            // ASC by avgMap: C(65), B(100), A(110)
            var batch2Usage = List.of(
                    Map.of("total_tokens", 20, "prompt_tokens", 10, "completion_tokens", 10),
                    Map.of("total_tokens", 160, "prompt_tokens", 80, "completion_tokens", 80),
                    Map.of("total_tokens", 10, "prompt_tokens", 5, "completion_tokens", 5));
            var batch2Spans = IntStream.range(0, 3)
                    .mapToObj(i -> factory.manufacturePojo(Span.class).toBuilder()
                            .projectName(projectName)
                            .traceId(traceIds.get(i + 3))
                            .usage(batch2Usage.get(i))
                            .build())
                    .toList();
            spanResourceClient.batchCreateSpans(batch2Spans, apiKey, workspaceName);

            var batch2Items = IntStream.range(0, 3)
                    .mapToObj(i -> factory.manufacturePojo(ExperimentItem.class).toBuilder()
                            .experimentId(experimentId)
                            .datasetItemId(datasetItems.get(i).id())
                            .traceId(traceIds.get(i + 3))
                            .build())
                    .toList();
            createAndAssert(ExperimentItemsBatch.builder()
                    .experimentItems(new HashSet<>(batch2Items)).build(), apiKey, workspaceName);

            var sorting = toURLEncodedQueryParam(
                    List.of(new SortingField("usage.total_tokens", Direction.ASC)));
            var experimentIdsParam = JsonUtils.writeValueAsString(List.of(experimentId));

            try (var actualResponse = client.target(BASE_RESOURCE_URI.formatted(baseURI))
                    .path(datasetId.toString())
                    .path(DATASET_ITEMS_WITH_EXPERIMENT_ITEMS_PATH)
                    .queryParam("experiment_ids", experimentIdsParam)
                    .queryParam("sorting", sorting)
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, apiKey)
                    .header(WORKSPACE_HEADER, workspaceName)
                    .get()) {

                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_OK);
                var actualPage = actualResponse.readEntity(DatasetItemPage.class);

                // Verify sorted by avg usage ASC: C(65), B(100), A(110)
                assertThat(actualPage.content())
                        .extracting(DatasetItem::id)
                        .containsExactly(
                                datasetItems.get(2).id(),
                                datasetItems.get(1).id(),
                                datasetItems.get(0).id());
            }
        }

        @Test
        @DisplayName("should filter experiment items by dataset item ID - regression test for AMBIGUOUS_IDENTIFIER fix")
        void filterById__whenFilteringByDatasetItemId__thenReturnMatchingItem() {
            var apiKey = UUID.randomUUID().toString();
            var workspaceName = UUID.randomUUID().toString();
            var workspaceId = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            // Create project name for traces
            var projectName = RandomStringUtils.randomAlphanumeric(10);

            // Create dataset
            var dataset = buildDataset();
            var datasetId = createAndAssert(dataset, apiKey, workspaceName);

            // Create 3 dataset items
            var datasetItemBatch = DatasetResourceClient.buildDatasetItemBatch(factory).toBuilder()
                    .datasetId(datasetId)
                    .items(IntStream.range(0, 3)
                            .mapToObj(i -> DatasetResourceClient.buildDatasetItem(factory))
                            .toList())
                    .build();
            putAndAssert(datasetItemBatch, workspaceName, apiKey);
            var datasetItems = datasetItemBatch.items();

            // Create traces
            var traces = PodamFactoryUtils.manufacturePojoList(factory, Trace.class).stream()
                    .limit(3)
                    .map(trace -> trace.toBuilder().projectName(projectName).build())
                    .toList();

            var traceIds = traces.stream()
                    .map(trace -> createTrace(trace, apiKey, workspaceName))
                    .toList();

            var experimentId = createExperimentForDataset(dataset, apiKey, workspaceName);

            // Create experiment items linked to traces
            var experimentItems = IntStream.range(0, 3)
                    .mapToObj(i -> factory.manufacturePojo(ExperimentItem.class).toBuilder()
                            .experimentId(experimentId)
                            .datasetItemId(datasetItems.get(i).id())
                            .traceId(traceIds.get(i))
                            .build())
                    .toList();

            var experimentItemsBatch = ExperimentItemsBatch.builder()
                    .experimentItems(new HashSet<>(experimentItems))
                    .build();
            createAndAssert(experimentItemsBatch, apiKey, workspaceName);

            // Filter by the ID of the second dataset item
            var targetItemId = datasetItems.get(1).id();
            var filters = List.of(new ExperimentsComparisonFilter("id",
                    FieldType.STRING, Operator.EQUAL, null, targetItemId.toString()));
            var experimentIdsParam = JsonUtils.writeValueAsString(List.of(experimentId));

            try (var actualResponse = client.target(BASE_RESOURCE_URI.formatted(baseURI))
                    .path(datasetId.toString())
                    .path(DATASET_ITEMS_WITH_EXPERIMENT_ITEMS_PATH)
                    .queryParam("experiment_ids", experimentIdsParam)
                    .queryParam("filters", toURLEncodedQueryParam(filters))
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, apiKey)
                    .header(WORKSPACE_HEADER, workspaceName)
                    .get()) {

                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_OK);
                var actualPage = actualResponse.readEntity(DatasetItemPage.class);

                // Should return only 1 item matching the ID filter
                assertThat(actualPage.content()).hasSize(1);
                assertThat(actualPage.content().getFirst().id()).isEqualTo(targetItemId);
            }
        }
    }

    @Nested
    @DisplayName("OPIK-6696: copy_from_dataset_id + copy_from_version_id on PUT /items and POST /items/changes")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class CopyFromSourceVersion {

        @Test
        @DisplayName("createOrUpdateDatasetItems: when copy_from points at a separate source dataset's version, unchanged rows are copied from there (not destination)")
        void createOrUpdate__copyFromSource__unchangedRowsCopiedFromSource() {
            var workspaceName = UUID.randomUUID().toString();
            var apiKey = UUID.randomUUID().toString();
            var workspaceId = UUID.randomUUID().toString();
            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            // Build the "source" dataset as a stable upstream (analog of source v_i in migrate replay)
            var sourceDataset = buildDataset();
            var sourceDatasetId = createAndAssert(sourceDataset, apiKey, workspaceName);

            var sourceItemA = DatasetResourceClient.buildDatasetItem(factory).toBuilder().datasetId(sourceDatasetId)
                    .build();
            var sourceItemB = DatasetResourceClient.buildDatasetItem(factory).toBuilder().datasetId(sourceDatasetId)
                    .build();
            var sourceItemC = DatasetResourceClient.buildDatasetItem(factory).toBuilder().datasetId(sourceDatasetId)
                    .build();
            datasetResourceClient.createDatasetItems(
                    DatasetItemBatch.builder()
                            .datasetName(sourceDataset.name())
                            .items(List.of(sourceItemA, sourceItemB, sourceItemC))
                            .batchGroupId(UUID.randomUUID())
                            .build(),
                    workspaceName, apiKey);
            var sourceVersionId = datasetResourceClient.listVersions(sourceDatasetId, apiKey, workspaceName)
                    .content().getFirst().id();

            // Build the destination dataset and seed v1 with just one item (analog of dest v_(i-1)).
            var destDataset = buildDataset();
            var destDatasetId = createAndAssert(destDataset, apiKey, workspaceName);
            var destSeedItem = DatasetResourceClient.buildDatasetItem(factory).toBuilder().datasetId(destDatasetId)
                    .build();
            datasetResourceClient.createDatasetItems(
                    DatasetItemBatch.builder()
                            .datasetName(destDataset.name())
                            .items(List.of(destSeedItem))
                            .batchGroupId(UUID.randomUUID())
                            .build(),
                    workspaceName, apiKey);

            // OPIK-6696: submit a tiny "delta" payload to destination v_2, with copy_from pointing at
            // the source dataset's version. The COPY of unchanged rows reads from the source, so the
            // resulting destination v_2 should contain (delta) ∪ (source minus delta IDs).
            var deltaItem = DatasetResourceClient.buildDatasetItem(factory).toBuilder().datasetId(destDatasetId)
                    .build();
            datasetResourceClient.createDatasetItems(
                    DatasetItemBatch.builder()
                            .datasetName(destDataset.name())
                            .items(List.of(deltaItem))
                            .batchGroupId(UUID.randomUUID())
                            .copyFromDatasetId(sourceDatasetId)
                            .copyFromVersionId(sourceVersionId)
                            .build(),
                    workspaceName, apiKey);

            var destVersions = datasetResourceClient.listVersions(destDatasetId, apiKey, workspaceName);
            assertThat(destVersions.content()).hasSize(2);

            // newest-first → v2
            var destV2 = destVersions.content().getFirst();
            var destV2Items = datasetResourceClient.getDatasetItems(
                    destDatasetId, 1, 100, destV2.versionHash(), apiKey, workspaceName);
            assertThat(destV2Items.content())
                    .extracting(DatasetItem::id)
                    .containsExactlyInAnyOrder(
                            deltaItem.id(),
                            sourceItemA.id(), sourceItemB.id(), sourceItemC.id());
        }

        @Test
        @DisplayName("createOrUpdateDatasetItems: when copy_from is null, unchanged rows carry forward from destination prior version (regression)")
        void createOrUpdate__noCopyFrom__carriesForwardFromDestination() {
            var workspaceName = UUID.randomUUID().toString();
            var apiKey = UUID.randomUUID().toString();
            var workspaceId = UUID.randomUUID().toString();
            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            var dataset = buildDataset();
            var datasetId = createAndAssert(dataset, apiKey, workspaceName);

            var itemA = DatasetResourceClient.buildDatasetItem(factory).toBuilder().datasetId(datasetId).build();
            var itemB = DatasetResourceClient.buildDatasetItem(factory).toBuilder().datasetId(datasetId).build();
            datasetResourceClient.createDatasetItems(
                    DatasetItemBatch.builder()
                            .datasetName(dataset.name())
                            .items(List.of(itemA, itemB))
                            .batchGroupId(UUID.randomUUID())
                            .build(),
                    workspaceName, apiKey);

            var itemC = DatasetResourceClient.buildDatasetItem(factory).toBuilder().datasetId(datasetId).build();
            datasetResourceClient.createDatasetItems(
                    DatasetItemBatch.builder()
                            .datasetName(dataset.name())
                            .items(List.of(itemC))
                            .batchGroupId(UUID.randomUUID())
                            .build(),
                    workspaceName, apiKey);

            var v2 = datasetResourceClient.listVersions(datasetId, apiKey, workspaceName).content().getFirst();
            var v2Items = datasetResourceClient.getDatasetItems(
                    datasetId, 1, 100, v2.versionHash(), apiKey, workspaceName);
            assertThat(v2Items.content())
                    .extracting(DatasetItem::id)
                    .containsExactlyInAnyOrder(itemA.id(), itemB.id(), itemC.id());
        }

        @Test
        @DisplayName("applyDatasetItemChanges: when copy_from points at a source version, COPY + edit-via-SELECT-INSERT both read from there")
        void applyChanges__copyFromSource__readsFromSource() {
            var workspaceName = UUID.randomUUID().toString();
            var apiKey = UUID.randomUUID().toString();
            var workspaceId = UUID.randomUUID().toString();
            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            // Source dataset: stable v1 with {A, B, C}.
            var sourceDataset = buildDataset();
            var sourceDatasetId = createAndAssert(sourceDataset, apiKey, workspaceName);
            var sourceItemA = DatasetResourceClient.buildDatasetItem(factory).toBuilder().datasetId(sourceDatasetId)
                    .build();
            var sourceItemB = DatasetResourceClient.buildDatasetItem(factory).toBuilder().datasetId(sourceDatasetId)
                    .build();
            var sourceItemC = DatasetResourceClient.buildDatasetItem(factory).toBuilder().datasetId(sourceDatasetId)
                    .build();
            datasetResourceClient.createDatasetItems(
                    DatasetItemBatch.builder()
                            .datasetName(sourceDataset.name())
                            .items(List.of(sourceItemA, sourceItemB, sourceItemC))
                            .batchGroupId(UUID.randomUUID())
                            .build(),
                    workspaceName, apiKey);
            var sourceVersionId = datasetResourceClient.listVersions(sourceDatasetId, apiKey, workspaceName)
                    .content().getFirst().id();

            // Destination: empty (no prior version). First call mirrors source v1 via applyDatasetItemChanges,
            // but with copy_from coords pointing at source. Result should be {A, B, C} in the destination.
            var destDataset = buildDataset();
            var destDatasetId = createAndAssert(destDataset, apiKey, workspaceName);

            // Seed destination v1 with one row, so we have a base version on the destination side that
            // applyDatasetItemChanges can chain onto.
            var destSeed = DatasetResourceClient.buildDatasetItem(factory).toBuilder().datasetId(destDatasetId).build();
            datasetResourceClient.createDatasetItems(
                    DatasetItemBatch.builder()
                            .datasetName(destDataset.name())
                            .items(List.of(destSeed))
                            .batchGroupId(UUID.randomUUID())
                            .build(),
                    workspaceName, apiKey);
            var destV1Id = datasetResourceClient.listVersions(destDatasetId, apiKey, workspaceName)
                    .content().getFirst().id();

            // Apply delta: delete the seed item, add one new "delta" item, copy unchanged from source.
            var deltaItem = DatasetResourceClient.buildDatasetItem(factory).toBuilder().datasetId(destDatasetId)
                    .build();
            var changes = com.comet.opik.api.DatasetItemChanges.builder()
                    .baseVersion(destV1Id)
                    .addedItems(List.of(deltaItem))
                    .deletedIds(Set.of(destSeed.id()))
                    .copyFromDatasetId(sourceDatasetId)
                    .copyFromVersionId(sourceVersionId)
                    .build();
            datasetResourceClient.applyDatasetItemChanges(destDatasetId, changes, false, apiKey, workspaceName);

            var destV2 = datasetResourceClient.listVersions(destDatasetId, apiKey, workspaceName).content().getFirst();
            var destV2Items = datasetResourceClient.getDatasetItems(
                    destDatasetId, 1, 100, destV2.versionHash(), apiKey, workspaceName);

            // applyDatasetItemChanges' prepareAddedItems regenerates the stable ID for added items, so
            // we can't predict the delta item's final id. Assert: the destination contains source's
            // three items (carry-forward from source COPY worked) plus exactly one extra (the new
            // delta); destSeed was deleted; the COPY did NOT read from destination v_1 (it would have
            // returned destSeed instead of source's items).
            assertThat(destV2Items.content())
                    .extracting(DatasetItem::id)
                    .contains(sourceItemA.id(), sourceItemB.id(), sourceItemC.id())
                    .doesNotContain(destSeed.id())
                    .hasSize(4);
        }

        @Test
        @DisplayName("createOrUpdateDatasetItems: when copy_from points at a non-existent version, returns 404 instead of silently writing an empty version")
        void createOrUpdate__copyFromMissingVersion__returns404() {
            var workspaceName = UUID.randomUUID().toString();
            var apiKey = UUID.randomUUID().toString();
            var workspaceId = UUID.randomUUID().toString();
            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            var dataset = buildDataset();
            var datasetId = createAndAssert(dataset, apiKey, workspaceName);

            // Seed v1 so the codepath reaches createVersionWithDelta (not createFirstVersion).
            var seedItem = DatasetResourceClient.buildDatasetItem(factory).toBuilder().datasetId(datasetId).build();
            datasetResourceClient.createDatasetItems(
                    DatasetItemBatch.builder()
                            .datasetName(dataset.name())
                            .items(List.of(seedItem))
                            .batchGroupId(UUID.randomUUID())
                            .build(),
                    workspaceName, apiKey);

            var deltaItem = DatasetResourceClient.buildDatasetItem(factory).toBuilder().datasetId(datasetId).build();
            var bogusVersionId = UUID.randomUUID();

            try (var response = client.target(BASE_RESOURCE_URI.formatted(baseURI))
                    .path("items")
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, apiKey)
                    .header(WORKSPACE_HEADER, workspaceName)
                    .put(jakarta.ws.rs.client.Entity.json(
                            DatasetItemBatch.builder()
                                    .datasetName(dataset.name())
                                    .items(List.of(deltaItem))
                                    .batchGroupId(UUID.randomUUID())
                                    .copyFromDatasetId(datasetId)
                                    .copyFromVersionId(bogusVersionId)
                                    .build()))) {
                assertThat(response.getStatusInfo().getStatusCode()).isEqualTo(404);
            }
        }
    }

    @Nested
    @DisplayName("OPIK-5269: Trace metadata exposed on experiment-item compare")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class TraceMetadataOnExperimentItemCompareTest {

        Stream<Arguments> traceMetadataCases() {
            // Value is opaque to the BE; the projection should pass it
            // through verbatim, or surface ``null`` when the trace has none.
            var populated = JsonUtils.readTree(
                    Map.of("_opik_evaluation_pending", false, "other_key", "other_value"));
            return Stream.of(
                    arguments("populated metadata round-trips", populated, populated),
                    arguments("null metadata stays null", null, null));
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("traceMetadataCases")
        @DisplayName("Trace.metadata projects onto ExperimentItem.traceMetadata via the compare endpoint")
        void findDatasetItemsWithExperimentItems__projectsTraceMetadata(
                String displayName, JsonNode traceMetadata, JsonNode expectedTraceMetadata) {
            var workspaceName = UUID.randomUUID().toString();
            var apiKey = UUID.randomUUID().toString();
            var workspaceId = UUID.randomUUID().toString();
            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            var dataset = buildDataset();
            var datasetId = createAndAssert(dataset, apiKey, workspaceName);
            var datasetItem = DatasetResourceClient.buildDatasetItem(factory);
            putAndAssert(DatasetItemBatch.builder()
                    .datasetId(datasetId)
                    .items(List.of(datasetItem))
                    .build(), workspaceName, apiKey);

            var trace = factory.manufacturePojo(Trace.class).toBuilder()
                    .metadata(traceMetadata)
                    .build();
            createAndAssert(trace, workspaceName, apiKey);

            var experimentId = createExperimentForDataset(dataset, apiKey, workspaceName);
            var experimentItem = factory.manufacturePojo(ExperimentItem.class).toBuilder()
                    .experimentId(experimentId)
                    .datasetItemId(datasetItem.id())
                    .traceId(trace.id())
                    .build();
            createAndAssert(ExperimentItemsBatch.builder()
                    .experimentItems(Set.of(experimentItem))
                    .build(), apiKey, workspaceName);

            var result = datasetResourceClient.getDatasetItemsWithExperimentItems(
                    datasetId, List.of(experimentId), apiKey, workspaceName);

            assertThat(result.content()).hasSize(1);
            var experimentItems = result.content().get(0).experimentItems();
            assertThat(experimentItems).hasSize(1);
            assertThat(experimentItems.get(0).traceMetadata()).isEqualTo(expectedTraceMetadata);
        }
    }

    @Nested
    class TestSuitePairItemsTest {

        private static final ExecutionPolicy TWO_PASSES = ExecutionPolicy.builder()
                .runsPerItem(2)
                .passThreshold(2)
                .build();

        @ParameterizedTest
        @CsvSource({"false,false", "false,true", "true,false", "true,true"})
        void countsCompleteCasesBeforePagingAndKeepsRunsWhenOnlyOneMatches(
                boolean aggregateBaseline, boolean aggregateCandidate) {
            var apiKey = UUID.randomUUID().toString();
            var workspaceName = UUID.randomUUID().toString();
            var workspaceId = UUID.randomUUID().toString();
            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            var suite = buildDataset().toBuilder().type(DatasetType.TEST_SUITE).build();
            var datasetId = createAndAssert(suite, apiKey, workspaceName);
            var regression = DatasetResourceClient.buildDatasetItem(factory).toBuilder()
                    .executionPolicy(TWO_PASSES).build();
            var stable = DatasetResourceClient.buildDatasetItem(factory).toBuilder()
                    .executionPolicy(TWO_PASSES).build();
            var judgeError = DatasetResourceClient.buildDatasetItem(factory).toBuilder()
                    .executionPolicy(TWO_PASSES).build();
            putAndAssert(DatasetItemBatch.builder().datasetId(datasetId)
                    .items(List.of(regression, stable, judgeError)).build(), workspaceName, apiKey);
            var versionId = datasetVersionService.getLatestVersion(datasetId, workspaceId).orElseThrow().id();
            var experiment = experimentResourceClient.createPartialExperiment()
                    .status(ExperimentStatus.COMPLETED)
                    .evaluationMethod(EvaluationMethod.TEST_SUITE)
                    .datasetName(suite.name())
                    .datasetVersionId(versionId)
                    .projectName("pair-experiment-project")
                    .build();
            var baseline = experimentResourceClient.create(experiment.toBuilder().id(null).build(), apiKey,
                    workspaceName);
            var candidate = experimentResourceClient.create(experiment.toBuilder().id(null).build(), apiKey,
                    workspaceName);

            var experimentItems = new HashSet<ExperimentItem>();
            var scores = new ArrayList<FeedbackScoreBatchItem>();
            for (var item : List.of(regression, stable, judgeError)) {
                for (var experimentId : List.of(baseline, candidate)) {
                    for (int ordinal = 0; ordinal < TWO_PASSES.runsPerItem(); ordinal++) {
                        boolean candidateFirstRun = experimentId.equals(candidate) && ordinal == 0;
                        boolean match = candidateFirstRun && item.id().equals(regression.id());
                        boolean judgeFailed = candidateFirstRun && item.id().equals(judgeError.id());
                        var trace = factory.manufacturePojo(Trace.class).toBuilder()
                                .projectName("pair-trace-project")
                                .output(JsonUtils.valueToTree(Map.of("result", match ? "unique-pair-search" : "plain")))
                                .build();
                        traceResourceClient.createTrace(trace, apiKey, workspaceName);
                        var persistedTrace = traceResourceClient.getById(trace.id(), workspaceName, apiKey);
                        experimentItems.add(ExperimentItem.builder()
                                .experimentId(experimentId).datasetItemId(item.id())
                                .traceId(trace.id())
                                .projectName(match ? "pair-experiment-project" : persistedTrace.projectName())
                                .build());
                        var trial = TestSuiteTrial.builder().experimentId(experimentId)
                                .datasetItemId(item.id()).versionId(versionId).ordinal(ordinal).policy(TWO_PASSES)
                                .build();
                        var context = TestSuiteEvaluation.builder().trial(trial).versionId(versionId)
                                .expectedAssertions(List.of("accuracy")).build();
                        scores.add(FeedbackScoreBatchItem.builder().id(trace.id())
                                .projectId(persistedTrace.projectId()).name("accuracy")
                                .source(ScoreSource.ONLINE_SCORING)
                                .value(match || judgeFailed ? BigDecimal.ZERO : BigDecimal.ONE)
                                .assertionEvaluation(AssertionEvaluation.builder()
                                        .origin(judgeFailed
                                                ? AssertionVerdictOrigin.JUDGE_ERROR
                                                : AssertionVerdictOrigin.EVALUATED)
                                        .context(context)
                                        .fingerprint("fixture")
                                        .build())
                                .build());
                    }
                }
            }
            experimentResourceClient.createExperimentItem(experimentItems, apiKey, workspaceName);
            assertionResultDAO.insertBatch(EntityType.TRACE, scores)
                    .contextWrite(ctx -> ctx.put(RequestContext.USER_NAME, USER)
                            .put(RequestContext.WORKSPACE_ID, workspaceId))
                    .block();
            if (aggregateBaseline) {
                aggregate(baseline, workspaceId);
            }
            if (aggregateCandidate) {
                aggregate(candidate, workspaceId);
            }

            var pair = client.target(BASE_RESOURCE_URI.formatted(baseURI))
                    .path(datasetId.toString()).path("items/experiments/pair")
                    .queryParam("baseline_experiment_id", baseline)
                    .queryParam("candidate_experiment_id", candidate);
            try (var response = pair.queryParam("view", "unsupported").request()
                    .header(HttpHeaders.AUTHORIZATION, apiKey)
                    .header(WORKSPACE_HEADER, workspaceName)
                    .get()) {
                assertThat(response.getStatus()).isEqualTo(400);
            }
            var all = getPair(pair.queryParam("size", 1), workspaceName, apiKey);
            assertThat(all.path("total").asLong()).isEqualTo(3);
            assertThat(all.path("counts").path("new_failures").asLong()).isEqualTo(1);
            assertThat(all.path("counts").path("comparable").asLong()).isEqualTo(2);
            assertThat(all.path("counts").path("excluded").asLong()).isEqualTo(1);

            var matching = getPair(pair.queryParam("view", "new_failures")
                    .queryParam("search", "unique-pair-search"), workspaceName, apiKey);
            assertThat(matching.path("counts").path("comparable").asLong()).isEqualTo(1);
            assertThat(matching.path("counts").path("excluded").asLong()).isZero();
            assertThat(matching.path("total").asLong()).isEqualTo(1);
            var matchedCase = matching.path("content").get(0);
            assertThat(matchedCase.path("id").asText()).isEqualTo(regression.id().toString());
            var verdicts = new ArrayList<Boolean>();
            var candidateTrialVerdicts = new HashMap<Integer, Boolean>();
            for (var run : matchedCase.path("experiment_items")) {
                var assertions = run.path("assertion_results");
                assertThat(assertions.size()).isEqualTo(1);
                assertThat(assertions.get(0).path("value").asText()).isEqualTo("accuracy");
                var passed = assertions.get(0).path("passed").asBoolean();
                verdicts.add(passed);
                if (candidate.toString().equals(run.path("experiment_id").asText())) {
                    candidateTrialVerdicts.put(run.path("trial_ordinal").asInt(-1), passed);
                }
            }
            assertThat(verdicts).containsExactlyInAnyOrder(true, true, true, false);
            assertThat(candidateTrialVerdicts).containsExactlyInAnyOrderEntriesOf(Map.of(0, false, 1, true));
            assertThat(matchedCase.toString()).doesNotContain("verdict_origin", "evaluation_fingerprint");

            var details = getPair(pair.queryParam("view", "new_failures")
                    .queryParam("filters", toURLEncodedQueryParam(List.of(Map.of(
                            "field", "id", "operator", "=", "value", regression.id().toString())))),
                    workspaceName, apiKey);
            assertThat(details.path("total").asLong()).isEqualTo(1);
            assertThat(details.path("content").get(0).path("experiment_items").size()).isEqualTo(4);

            var truncated = getPair(pair.queryParam("view", "new_failures").queryParam("truncate", true)
                    .queryParam("search", "unique-pair-search"), workspaceName, apiKey);
            assertThat(truncated.path("total")).isEqualTo(matching.path("total"));
            assertThat(truncated.path("counts")).isEqualTo(matching.path("counts"));

            var empty = getPair(pair.queryParam("view", "new_failures")
                    .queryParam("size", 1).queryParam("page", 2), workspaceName, apiKey);
            assertThat(empty.path("content").isEmpty()).isTrue();
            assertThat(empty.path("total").asLong()).isEqualTo(1);
            assertThat(empty.path("counts")).isEqualTo(all.path("counts"));

            var noMatches = getPair(pair.queryParam("search", "missing-pair-case"), workspaceName, apiKey);
            assertThat(noMatches.path("content").isEmpty()).isTrue();
            assertThat(noMatches.path("total").asLong()).isZero();
            assertThat(noMatches.path("counts").path("new_failures").asLong()).isZero();
            assertThat(noMatches.path("counts").path("comparable").asLong()).isZero();
            assertThat(noMatches.path("counts").path("excluded").asLong()).isZero();
        }

        private void aggregate(UUID experimentId, String workspaceId) {
            experimentAggregatesService.populateAggregations(experimentId)
                    .contextWrite(ctx -> ctx.put(RequestContext.USER_NAME, USER)
                            .put(RequestContext.WORKSPACE_ID, workspaceId))
                    .block();
        }

        private JsonNode getPair(WebTarget target, String workspaceName, String apiKey) {
            try (var response = target.request()
                    .header(HttpHeaders.AUTHORIZATION, apiKey)
                    .header(WORKSPACE_HEADER, workspaceName)
                    .get()) {
                assertThat(response.getStatus()).isEqualTo(200);
                return response.readEntity(JsonNode.class);
            }
        }
    }

}
