package com.comet.opik.api.resources.v1.priv;

import com.comet.opik.api.AssertionResult;
import com.comet.opik.api.AssertionScoreAverage;
import com.comet.opik.api.Comment;
import com.comet.opik.api.Dataset;
import com.comet.opik.api.DatasetIdentifier;
import com.comet.opik.api.DatasetItem;
import com.comet.opik.api.DatasetItemBatch;
import com.comet.opik.api.DatasetItemChanges;
import com.comet.opik.api.DeleteIdsHolder;
import com.comet.opik.api.EvaluationMethod;
import com.comet.opik.api.ExecutionPolicy;
import com.comet.opik.api.Experiment;
import com.comet.opik.api.ExperimentExecutionRequest;
import com.comet.opik.api.ExperimentItem;
import com.comet.opik.api.ExperimentItemBulkRecord;
import com.comet.opik.api.ExperimentItemBulkUpload;
import com.comet.opik.api.ExperimentItemStreamRequest;
import com.comet.opik.api.ExperimentItemsBatch;
import com.comet.opik.api.ExperimentItemsDelete;
import com.comet.opik.api.ExperimentScore;
import com.comet.opik.api.ExperimentStatus;
import com.comet.opik.api.ExperimentStreamRequest;
import com.comet.opik.api.ExperimentType;
import com.comet.opik.api.ExperimentUpdate;
import com.comet.opik.api.FeedbackScore;
import com.comet.opik.api.FeedbackScoreAverage;
import com.comet.opik.api.FeedbackScoreItem;
import com.comet.opik.api.FeedbackScoreNames;
import com.comet.opik.api.PercentageValues;
import com.comet.opik.api.Project;
import com.comet.opik.api.Prompt;
import com.comet.opik.api.PromptVersion;
import com.comet.opik.api.ReactServiceErrorResponse;
import com.comet.opik.api.RunStatus;
import com.comet.opik.api.ScoreSource;
import com.comet.opik.api.Span;
import com.comet.opik.api.SpanUpdate;
import com.comet.opik.api.Trace;
import com.comet.opik.api.VisibilityMode;
import com.comet.opik.api.events.ExperimentCreated;
import com.comet.opik.api.events.ExperimentsDeleted;
import com.comet.opik.api.events.TracesDeleted;
import com.comet.opik.api.filter.ExperimentField;
import com.comet.opik.api.filter.ExperimentFilter;
import com.comet.opik.api.filter.FieldType;
import com.comet.opik.api.filter.Operator;
import com.comet.opik.api.grouping.GroupBy;
import com.comet.opik.api.resources.utils.AuthTestUtils;
import com.comet.opik.api.resources.utils.ClickHouseContainerUtils;
import com.comet.opik.api.resources.utils.ClientSupportUtils;
import com.comet.opik.api.resources.utils.CommentAssertionUtils;
import com.comet.opik.api.resources.utils.DurationUtils;
import com.comet.opik.api.resources.utils.ExperimentsTestUtils;
import com.comet.opik.api.resources.utils.ListComparators;
import com.comet.opik.api.resources.utils.MigrationUtils;
import com.comet.opik.api.resources.utils.MySQLContainerUtils;
import com.comet.opik.api.resources.utils.ProtectedEndpoint;
import com.comet.opik.api.resources.utils.RedisContainerUtils;
import com.comet.opik.api.resources.utils.StatsUtils;
import com.comet.opik.api.resources.utils.TestUtils;
import com.comet.opik.api.resources.utils.WireMockUtils;
import com.comet.opik.api.resources.utils.resources.DatasetResourceClient;
import com.comet.opik.api.resources.utils.resources.ExperimentResourceClient;
import com.comet.opik.api.resources.utils.resources.ExperimentTestAssertions;
import com.comet.opik.api.resources.utils.resources.ProjectResourceClient;
import com.comet.opik.api.resources.utils.resources.PromptResourceClient;
import com.comet.opik.api.resources.utils.resources.SpanResourceClient;
import com.comet.opik.api.resources.utils.resources.TraceResourceClient;
import com.comet.opik.api.resources.v1.events.TraceDeletedListener;
import com.comet.opik.api.sorting.Direction;
import com.comet.opik.api.sorting.ExperimentSortingFactory;
import com.comet.opik.api.sorting.SortableFields;
import com.comet.opik.api.sorting.SortingField;
import com.comet.opik.domain.DatasetEventInfoHolder;
import com.comet.opik.domain.FeedbackScoreMapper;
import com.comet.opik.domain.ProjectService;
import com.comet.opik.domain.SpanType;
import com.comet.opik.extensions.DropwizardAppExtensionProvider;
import com.comet.opik.extensions.RegisterApp;
import com.comet.opik.infrastructure.auth.RequestContext;
import com.comet.opik.infrastructure.auth.WorkspaceUserPermission;
import com.comet.opik.infrastructure.db.TransactionTemplateAsync;
import com.comet.opik.infrastructure.usagelimit.Quota;
import com.comet.opik.podam.PodamFactoryUtils;
import com.comet.opik.utils.JsonUtils;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.TextNode;
import com.fasterxml.uuid.Generators;
import com.fasterxml.uuid.impl.TimeBasedEpochGenerator;
import com.github.tomakehurst.wiremock.client.WireMock;
import com.google.common.base.Suppliers;
import com.google.common.eventbus.EventBus;
import com.redis.testcontainers.RedisContainer;
import io.dropwizard.jersey.errors.ErrorMessage;
import io.r2dbc.spi.Statement;
import jakarta.ws.rs.client.Entity;
import jakarta.ws.rs.client.WebTarget;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.Response;
import org.apache.commons.collections4.CollectionUtils;
import org.apache.commons.collections4.MapUtils;
import org.apache.commons.lang3.RandomStringUtils;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.tuple.Pair;
import org.apache.http.HttpStatus;
import org.assertj.core.api.recursive.comparison.RecursiveComparisonConfiguration;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.testcontainers.clickhouse.ClickHouseContainer;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.lifecycle.Startables;
import org.testcontainers.mysql.MySQLContainer;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;
import ru.vyarus.dropwizard.guice.test.ClientSupport;
import ru.vyarus.dropwizard.guice.test.jupiter.ext.TestDropwizardAppExtension;
import uk.co.jemos.podam.api.PodamFactory;
import uk.co.jemos.podam.api.PodamUtils;

import java.math.BigDecimal;
import java.math.RoundingMode;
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
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static com.comet.opik.api.Experiment.ExperimentPage;
import static com.comet.opik.api.Experiment.PromptVersionLink;
import static com.comet.opik.api.FeedbackScoreBatchContainer.FeedbackScoreBatch;
import static com.comet.opik.api.FeedbackScoreItem.FeedbackScoreBatchItem;
import static com.comet.opik.api.grouping.GroupingFactory.DATASET_ID;
import static com.comet.opik.api.grouping.GroupingFactory.METADATA;
import static com.comet.opik.api.grouping.GroupingFactory.PROJECT_ID;
import static com.comet.opik.api.grouping.GroupingFactory.TAGS;
import static com.comet.opik.api.resources.utils.ClickHouseContainerUtils.DATABASE_NAME;
import static com.comet.opik.api.resources.utils.ExperimentsTestUtils.getQuantities;
import static com.comet.opik.api.resources.utils.FeedbackScoreAssertionUtils.assertFeedbackScoreNames;
import static com.comet.opik.api.resources.utils.FeedbackScoreAssertionUtils.assertFeedbackScores;
import static com.comet.opik.api.resources.utils.FeedbackScoreAssertionUtils.expectedFeedbackScore;
import static com.comet.opik.api.resources.utils.QuotaLimitTestUtils.ERR_USAGE_LIMIT_EXCEEDED;
import static com.comet.opik.api.resources.utils.TestDropwizardAppExtensionUtils.AppContextConfig;
import static com.comet.opik.api.resources.utils.TestDropwizardAppExtensionUtils.newTestDropwizardAppExtension;
import static com.comet.opik.api.resources.utils.TestHttpClientUtils.FAKE_API_KEY_MESSAGE;
import static com.comet.opik.api.resources.utils.TestHttpClientUtils.NO_API_KEY_RESPONSE;
import static com.comet.opik.api.resources.utils.TestHttpClientUtils.UNAUTHORIZED_RESPONSE;
import static com.comet.opik.api.resources.utils.TestUtils.getIdFromLocation;
import static com.comet.opik.api.resources.utils.TestUtils.toURLEncodedQueryParam;
import static com.comet.opik.api.resources.utils.resources.ExperimentTestAssertions.EXPERIMENT_IGNORED_FIELDS;
import static com.comet.opik.infrastructure.auth.RequestContext.SESSION_COOKIE;
import static com.comet.opik.infrastructure.auth.RequestContext.WORKSPACE_HEADER;
import static com.comet.opik.infrastructure.auth.WorkspaceUserPermission.EXPERIMENT_CREATE;
import static com.comet.opik.infrastructure.auth.WorkspaceUserPermission.EXPERIMENT_VIEW;
import static com.comet.opik.infrastructure.auth.WorkspaceUserPermission.TRACE_SPAN_THREAD_LOG;
import static com.comet.opik.utils.ValidationUtils.SCALE;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.matching;
import static com.github.tomakehurst.wiremock.client.WireMock.matchingJsonPath;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static java.util.stream.Collectors.averagingLong;
import static java.util.stream.Collectors.groupingBy;
import static java.util.stream.Collectors.mapping;
import static java.util.stream.Collectors.toList;
import static java.util.stream.Collectors.toMap;
import static java.util.stream.Collectors.toSet;
import static java.util.stream.Collectors.toUnmodifiableSet;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.assertj.core.api.Assertions.within;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(DropwizardAppExtensionProvider.class)
class ExperimentsResourceTest {

    private static final String URL_TEMPLATE = "%s/v1/private/experiments";
    private static final String ITEMS_PATH = "/items";

    private static final String API_KEY = UUID.randomUUID().toString();

    private static final String WORKSPACE_ID = UUID.randomUUID().toString();
    private static final String USER = "user-" + RandomStringUtils.secure().nextAlphanumeric(36);
    private static final String TEST_WORKSPACE = "workspace" + RandomStringUtils.secure().nextAlphanumeric(36);

    private static final TimeBasedEpochGenerator GENERATOR = Generators.timeBasedEpochGenerator();

    private final RedisContainer REDIS = RedisContainerUtils.newRedisContainer();
    private final MySQLContainer MYSQL_CONTAINER = MySQLContainerUtils.newMySQLContainer();
    private final GenericContainer<?> ZOOKEEPER_CONTAINER = ClickHouseContainerUtils.newZookeeperContainer();
    private final ClickHouseContainer CLICK_HOUSE_CONTAINER = ClickHouseContainerUtils
            .newClickHouseContainer(ZOOKEEPER_CONTAINER);

    private final WireMockUtils.WireMockRuntime wireMock;
    private final AppContextConfig contextConfig;

    @RegisterApp
    private final TestDropwizardAppExtension APP;

    {
        Startables.deepStart(REDIS, MYSQL_CONTAINER, CLICK_HOUSE_CONTAINER, ZOOKEEPER_CONTAINER).join();

        wireMock = WireMockUtils.startWireMock();

        var databaseAnalyticsFactory = ClickHouseContainerUtils.newDatabaseAnalyticsFactory(
                CLICK_HOUSE_CONTAINER, DATABASE_NAME);

        MigrationUtils.runMysqlDbMigration(MYSQL_CONTAINER);
        MigrationUtils.runClickhouseDbMigration(CLICK_HOUSE_CONTAINER);

        contextConfig = AppContextConfig.builder()
                .jdbcUrl(MYSQL_CONTAINER.getJdbcUrl())
                .databaseAnalyticsFactory(databaseAnalyticsFactory)
                .runtimeInfo(wireMock.runtimeInfo())
                .redisUrl(REDIS.getRedisURI())
                .authCacheTtlInSeconds(null)
                .mockEventBus(Mockito.mock(EventBus.class))
                .build();

        APP = newTestDropwizardAppExtension(contextConfig);
    }

    private final PodamFactory podamFactory = PodamFactoryUtils.newPodamFactory();

    private String baseURI;
    private ClientSupport client;
    private EventBus defaultEventBus;
    private PromptResourceClient promptResourceClient;
    private ExperimentResourceClient experimentResourceClient;
    private ProjectResourceClient projectResourceClient;
    private TraceResourceClient traceResourceClient;
    private DatasetResourceClient datasetResourceClient;
    private SpanResourceClient spanResourceClient;
    private TraceDeletedListener traceDeletedListener;
    private TransactionTemplateAsync clickHouseTemplate;

    @BeforeAll
    void beforeAll(ClientSupport client, TraceDeletedListener traceDeletedListener,
            TransactionTemplateAsync clickHouseTemplate) {

        this.baseURI = TestUtils.getBaseUrl(client);
        this.client = client;
        this.traceDeletedListener = traceDeletedListener;
        this.clickHouseTemplate = clickHouseTemplate;

        ClientSupportUtils.config(client);
        defaultEventBus = contextConfig.mockEventBus();

        mockTargetWorkspace(API_KEY, TEST_WORKSPACE, WORKSPACE_ID);

        this.promptResourceClient = new PromptResourceClient(client, baseURI, podamFactory);
        this.projectResourceClient = new ProjectResourceClient(this.client, baseURI, podamFactory);
        this.experimentResourceClient = new ExperimentResourceClient(this.client, baseURI, podamFactory);
        this.traceResourceClient = new TraceResourceClient(this.client, baseURI);
        this.datasetResourceClient = new DatasetResourceClient(this.client, baseURI);
        this.spanResourceClient = new SpanResourceClient(this.client, baseURI);
    }

    private void mockTargetWorkspace(String apiKey, String workspaceName, String workspaceId) {
        AuthTestUtils.mockTargetWorkspace(wireMock.server(), apiKey, workspaceName, workspaceId, USER);
    }

    private void mockSessionCookieTargetWorkspace(
            String sessionToken, String workspaceName, String workspaceId) {
        AuthTestUtils.mockSessionCookieTargetWorkspace(
                wireMock.server(), sessionToken, workspaceName, workspaceId, USER);
    }

    @AfterAll
    void tearDownAll() {
        wireMock.server().stop();
    }

    @Nested
    @DisplayName("Required permissions")
    class RequiredPermissions {

        @Test
        @DisplayName("Find experiments passes required permissions to auth endpoint")
        void findExperimentsPassesRequiredPermissionsToAuthEndpoint() {
            String apiKey = UUID.randomUUID().toString();
            String workspaceName = "test-workspace-" + UUID.randomUUID();
            String workspaceId = UUID.randomUUID().toString();
            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            wireMock.server().resetRequests();
            experimentResourceClient.findExperiments(1, 10, null, apiKey, workspaceName);

            wireMock.server().verify(
                    postRequestedFor(urlPathEqualTo("/opik/auth"))
                            .withRequestBody(matchingJsonPath("$.requiredPermissions[0]",
                                    equalTo(WorkspaceUserPermission.EXPERIMENT_VIEW.getValue()))));
        }

        @Test
        @DisplayName("Get experiment by id passes required permissions to auth endpoint")
        void getExperimentByIdPassesRequiredPermissionsToAuthEndpoint() {
            String apiKey = UUID.randomUUID().toString();
            String workspaceName = "test-workspace-" + UUID.randomUUID();
            String workspaceId = UUID.randomUUID().toString();
            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            var experiment = experimentResourceClient.createPartialExperiment().build();
            var id = experimentResourceClient.create(experiment, apiKey, workspaceName);

            wireMock.server().resetRequests();
            experimentResourceClient.getExperiment(id, apiKey, workspaceName);

            wireMock.server().verify(
                    postRequestedFor(urlPathEqualTo("/opik/auth"))
                            .withRequestBody(matchingJsonPath("$.requiredPermissions[0]",
                                    equalTo(WorkspaceUserPermission.EXPERIMENT_VIEW.getValue()))));
        }

        @Test
        @DisplayName("Create experiment passes required permissions to auth endpoint")
        void createExperimentPassesRequiredPermissionsToAuthEndpoint() {
            String apiKey = UUID.randomUUID().toString();
            String workspaceName = "test-workspace-" + UUID.randomUUID();
            String workspaceId = UUID.randomUUID().toString();
            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            var experiment = experimentResourceClient.createPartialExperiment().build();

            wireMock.server().resetRequests();
            experimentResourceClient.callCreate(experiment, apiKey, workspaceName).close();

            wireMock.server().verify(
                    postRequestedFor(urlPathEqualTo("/opik/auth"))
                            .withRequestBody(matchingJsonPath("$.requiredPermissions[0]",
                                    equalTo(WorkspaceUserPermission.EXPERIMENT_CREATE.getValue()))));
        }

        // Running creates experiment records and queues provider calls, so it asks for the same
        // permission as creating one directly rather than the read it used to settle for.
        @Test
        @DisplayName("Execute experiment passes required permissions to auth endpoint")
        void executeExperimentPassesRequiredPermissionsToAuthEndpoint() {
            String apiKey = UUID.randomUUID().toString();
            String workspaceName = "test-workspace-" + UUID.randomUUID();
            String workspaceId = UUID.randomUUID().toString();
            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            wireMock.server().resetRequests();
            experimentResourceClient.callExecute(buildExecutionRequest(), apiKey, workspaceName).close();

            wireMock.server().verify(
                    postRequestedFor(urlPathEqualTo("/opik/auth"))
                            .withRequestBody(matchingJsonPath("$.requiredPermissions[0]",
                                    equalTo(WorkspaceUserPermission.EXPERIMENT_CREATE.getValue()))));
        }

        @Test
        @DisplayName("Execute experiment returns 403 when permission is denied")
        void executeExperimentReturnsForbiddenWhenPermissionDenied() {
            String apiKey = UUID.randomUUID().toString();
            String workspaceName = "test-workspace-" + UUID.randomUUID();

            AuthTestUtils.mockTargetWorkspaceDenyPermission(wireMock.server(), apiKey, workspaceName,
                    WorkspaceUserPermission.EXPERIMENT_CREATE.getValue());

            try (var response = experimentResourceClient.callExecute(buildExecutionRequest(), apiKey,
                    workspaceName)) {
                assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_FORBIDDEN);
            }
        }

        private ExperimentExecutionRequest buildExecutionRequest() {
            return ExperimentExecutionRequest.builder()
                    .datasetId(UUID.randomUUID())
                    .datasetName("dataset-" + UUID.randomUUID())
                    .prompts(List.of(ExperimentExecutionRequest.PromptVariant.builder()
                            .model("gpt-4o")
                            .messages(List.of(ExperimentExecutionRequest.PromptVariant.Message.builder()
                                    .role("user")
                                    .content(TextNode.valueOf("hello"))
                                    .build()))
                            .build()))
                    .build();
        }

        @Test
        @DisplayName("Create experiment returns 403 when permission is denied")
        void createExperimentReturnsForbiddenWhenPermissionDenied() {
            String apiKey = UUID.randomUUID().toString();
            String workspaceName = "test-workspace-" + UUID.randomUUID();

            AuthTestUtils.mockTargetWorkspaceDenyPermission(wireMock.server(), apiKey, workspaceName,
                    WorkspaceUserPermission.EXPERIMENT_CREATE.getValue());

            var experiment = experimentResourceClient.createPartialExperiment().build();

            try (var response = experimentResourceClient.callCreate(experiment, apiKey, workspaceName)) {
                assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_FORBIDDEN);
            }
        }

        static Stream<ProtectedEndpoint> protectedEndpoints() {
            var base = "/v1/private/experiments";
            var id = UUID.randomUUID();
            return Stream.of(
                    ProtectedEndpoint.get(base, EXPERIMENT_VIEW),
                    ProtectedEndpoint.get(base + "/" + id, EXPERIMENT_VIEW),
                    ProtectedEndpoint.post(base, EXPERIMENT_CREATE),
                    ProtectedEndpoint.put(base + "/cancel", EXPERIMENT_CREATE),
                    ProtectedEndpoint.post(base + "/execute", EXPERIMENT_CREATE),
                    ProtectedEndpoint.patch(base + "/" + id, EXPERIMENT_CREATE),
                    ProtectedEndpoint.patch(base + "/batch", EXPERIMENT_CREATE),
                    ProtectedEndpoint.post(base + "/delete", EXPERIMENT_CREATE),
                    ProtectedEndpoint.post(base + "/finish", EXPERIMENT_CREATE),
                    ProtectedEndpoint.post(base + "/items", EXPERIMENT_CREATE),
                    ProtectedEndpoint.post(base + "/items/delete", EXPERIMENT_CREATE),
                    ProtectedEndpoint.put(base + "/items/bulk", EXPERIMENT_CREATE, TRACE_SPAN_THREAD_LOG),
                    ProtectedEndpoint.get(base + "/groups", EXPERIMENT_VIEW),
                    ProtectedEndpoint.get(base + "/groups/aggregations", EXPERIMENT_VIEW),
                    ProtectedEndpoint.post(base + "/stream", EXPERIMENT_VIEW),
                    ProtectedEndpoint.get(base + "/items/" + id, EXPERIMENT_VIEW),
                    ProtectedEndpoint.post(base + "/items/stream", EXPERIMENT_VIEW),
                    ProtectedEndpoint.get(base + "/feedback-scores/names", EXPERIMENT_VIEW));
        }

        @ParameterizedTest
        @MethodSource("protectedEndpoints")
        @DisplayName("Experiment endpoints pass exactly their required permissions to auth endpoint")
        void annotatedEndpointPassesExactlyItsRequiredPermissionsToAuthEndpoint(ProtectedEndpoint endpoint) {
            endpoint.assertSendsRequiredPermissions(wireMock.server(), client, baseURI);
        }

        @ParameterizedTest
        @MethodSource("permissionDenials")
        @DisplayName("Experiment endpoints return 403 when a required permission is denied")
        void annotatedEndpointReturnsForbiddenWhenRequiredPermissionDenied(ProtectedEndpoint endpoint,
                WorkspaceUserPermission deniedPermission) {
            endpoint.assertForbiddenWhenDenied(wireMock.server(), client, baseURI, deniedPermission);
        }

        static Stream<Arguments> permissionDenials() {
            return ProtectedEndpoint.permissionDenials(protectedEndpoints());
        }
    }

    @Nested
    @DisplayName("Api Key Authentication:")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class ApiKey {

        private final String fakeApikey = UUID.randomUUID().toString();
        private final String okApikey = UUID.randomUUID().toString();

        Stream<Arguments> credentials() {
            return Stream.of(
                    arguments(okApikey, true, null),
                    arguments(fakeApikey, false, UNAUTHORIZED_RESPONSE),
                    arguments("", false, NO_API_KEY_RESPONSE));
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
                                                    HttpStatus.SC_UNAUTHORIZED)))));
        }

        @ParameterizedTest
        @MethodSource("credentials")
        void getById__whenApiKeyIsPresent__thenReturnProperResponse(String apiKey, boolean success,
                io.dropwizard.jersey.errors.ErrorMessage errorMessage) {
            var workspaceName = UUID.randomUUID().toString();

            mockTargetWorkspace(okApikey, workspaceName, WORKSPACE_ID);

            var expectedExperiment = generateExperiment().toBuilder().optimizationId(null).build();

            createAndAssert(expectedExperiment, okApikey, workspaceName);

            try (var actualResponse = client.target(getExperimentsPath())
                    .path(expectedExperiment.id().toString())
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, apiKey)
                    .header(WORKSPACE_HEADER, workspaceName)
                    .get()) {

                if (success) {
                    assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_OK);
                    var actualEntity = actualResponse.readEntity(Experiment.class);
                    assertThat(actualEntity.id()).isEqualTo(expectedExperiment.id());
                } else {
                    assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_UNAUTHORIZED);
                    assertThat(actualResponse.readEntity(ErrorMessage.class)).isEqualTo(errorMessage);
                }
            }
        }

        @Test
        @DisplayName("when getting experiment with experiment_scores, then scores are returned")
        void getExperimentById_whenExperimentHasScores_thenScoresReturned() {
            var workspaceName = UUID.randomUUID().toString();
            mockTargetWorkspace(okApikey, workspaceName, WORKSPACE_ID);

            var experimentScores = List.of(
                    ExperimentScore.builder()
                            .name("accuracy")
                            .value(new BigDecimal("0.95"))
                            .build(),
                    ExperimentScore.builder()
                            .name("latency")
                            .value(new BigDecimal("120.5"))
                            .build());

            var expectedExperiment = generateExperiment().toBuilder()
                    .optimizationId(null)
                    .experimentScores(experimentScores)
                    .build();

            var experimentId = createAndAssert(expectedExperiment, okApikey, workspaceName);

            var retrievedExperiment = getExperiment(experimentId, workspaceName, okApikey);
            assertThat(retrievedExperiment).isNotNull();
            assertThat(retrievedExperiment.experimentScores())
                    .isNotNull()
                    .hasSize(2)
                    .extracting(ExperimentScore::name, ExperimentScore::value)
                    .containsExactlyInAnyOrder(
                            tuple("accuracy", new BigDecimal("0.95")),
                            tuple("latency", new BigDecimal("120.5")));
        }

        @ParameterizedTest
        @MethodSource("credentials")
        void create__whenApiKeyIsPresent__thenReturnProperResponse(String apiKey, boolean success,
                io.dropwizard.jersey.errors.ErrorMessage errorMessage) {
            var expectedExperiment = generateExperiment();

            var workspaceName = UUID.randomUUID().toString();

            mockTargetWorkspace(okApikey, workspaceName, WORKSPACE_ID);

            try (var actualResponse = client.target(getExperimentsPath())
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, apiKey)
                    .header(WORKSPACE_HEADER, workspaceName)
                    .post(Entity.json(expectedExperiment))) {

                if (success) {
                    assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_CREATED);
                } else {
                    assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_UNAUTHORIZED);
                    assertThat(actualResponse.readEntity(ErrorMessage.class)).isEqualTo(errorMessage);
                }
            }
        }

        @Test
        @DisplayName("when creating experiment with experiment_scores, then scores are saved and retrieved correctly")
        void createExperiment_whenExperimentScoresProvided_thenScoresSavedAndRetrieved() {
            var workspaceName = UUID.randomUUID().toString();
            mockTargetWorkspace(okApikey, workspaceName, WORKSPACE_ID);

            var experimentScores = List.of(
                    ExperimentScore.builder()
                            .name("accuracy")
                            .value(new BigDecimal("0.95"))
                            .build(),
                    ExperimentScore.builder()
                            .name("latency")
                            .value(new BigDecimal("120.5"))
                            .build());

            var expectedExperiment = generateExperiment().toBuilder()
                    .experimentScores(experimentScores)
                    .build();

            var experimentId = createAndAssert(expectedExperiment, okApikey, workspaceName);

            var retrievedExperiment = getAndAssert(experimentId, expectedExperiment, workspaceName, okApikey);
            assertThat(retrievedExperiment.experimentScores())
                    .isNotNull()
                    .hasSize(2)
                    .extracting(ExperimentScore::name, ExperimentScore::value)
                    .containsExactlyInAnyOrder(
                            tuple("accuracy", new BigDecimal("0.95")),
                            tuple("latency", new BigDecimal("120.5")));
        }

        @ParameterizedTest
        @MethodSource("credentials")
        void find__whenApiKeyIsPresent__thenReturnProperResponse(String apiKey, boolean success,
                io.dropwizard.jersey.errors.ErrorMessage errorMessage) {
            var workspaceName = UUID.randomUUID().toString();
            var workspaceId = UUID.randomUUID().toString();

            var expectedExperiment = generateExperiment();

            mockTargetWorkspace(okApikey, workspaceName, workspaceId);

            UUID id = createAndAssert(expectedExperiment, okApikey, workspaceName);

            Experiment experiment = getAndAssert(id, expectedExperiment, workspaceName, okApikey);

            try (var actualResponse = client.target(getExperimentsPath())
                    .queryParam("page", 1)
                    .queryParam("size", 1)
                    .queryParam("datasetId", experiment.datasetId())
                    .queryParam("name", expectedExperiment.name())
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, apiKey)
                    .header(WORKSPACE_HEADER, workspaceName)
                    .get()) {

                if (success) {
                    assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_OK);
                    var actualEntity = actualResponse.readEntity(ExperimentPage.class);
                    assertThat(actualEntity.content()).hasSize(1);
                } else {
                    assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_UNAUTHORIZED);
                    assertThat(actualResponse.readEntity(ErrorMessage.class)).isEqualTo(errorMessage);
                }
            }
        }

        @ParameterizedTest
        @MethodSource("credentials")
        void deleteExperimentsById_whenApiKeyIsPresent__thenReturnProperResponse(String apiKey, boolean success,
                io.dropwizard.jersey.errors.ErrorMessage errorMessage) {
            var workspaceName = UUID.randomUUID().toString();

            mockTargetWorkspace(okApikey, workspaceName, WORKSPACE_ID);

            var experiments = experimentResourceClient.generateExperimentList();

            experiments.forEach(experiment -> createAndAssert(experiment, okApikey, workspaceName));

            Set<UUID> ids = experiments.stream().map(Experiment::id).collect(toSet());

            var deleteRequest = new DeleteIdsHolder(ids);

            try (var actualResponse = client.target(getExperimentsPath())
                    .path("delete")
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, apiKey)
                    .header(WORKSPACE_HEADER, workspaceName)
                    .post(Entity.json(deleteRequest))) {

                if (success) {
                    assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_NO_CONTENT);
                    assertThat(actualResponse.hasEntity()).isFalse();
                } else {
                    assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_UNAUTHORIZED);
                    assertThat(actualResponse.readEntity(ErrorMessage.class)).isEqualTo(errorMessage);
                }
            }
        }

        @ParameterizedTest
        @MethodSource("credentials")
        void deleteExperimentItems__whenApiKeyIsPresent__thenReturnProperResponse(String apiKey, boolean success,
                io.dropwizard.jersey.errors.ErrorMessage errorMessage) {
            var workspaceName = UUID.randomUUID().toString();

            mockTargetWorkspace(okApikey, workspaceName, WORKSPACE_ID);

            // Create project and experiment first
            var project = podamFactory.manufacturePojo(Project.class);
            var projectId = projectResourceClient.createProject(project, okApikey, workspaceName);

            var experimentName = "experiment-" + RandomStringUtils.secure().nextAlphanumeric(32);
            var experimentId = createAndAssert(experimentResourceClient.createPartialExperiment()
                    .name(experimentName)
                    .build(), okApikey, workspaceName);

            // Create experiment items for the experiment
            var itemsBatch = podamFactory.manufacturePojo(ExperimentItemsBatch.class);
            List<ExperimentItem> expectedExperimentItems = itemsBatch.experimentItems().stream()
                    .map(item -> item.toBuilder()
                            .experimentId(experimentId)
                            .projectName(project.name())
                            .totalEstimatedCost(null)
                            .usage(null)
                            .duration(null)
                            .comments(null)
                            .createdBy(USER)
                            .lastUpdatedBy(USER)
                            .projectId(projectId)
                            .feedbackScores(null)
                            .input(null)
                            .output(null)
                            .traceVisibilityMode(null)
                            .executionPolicy(ExecutionPolicy.DEFAULT)
                            .build())
                    .sorted(Comparator.comparing(ExperimentItem::id).reversed())
                    .toList();

            var createRequest = itemsBatch.toBuilder()
                    .experimentItems(new HashSet<>(expectedExperimentItems))
                    .build();

            createAndAssert(createRequest, okApikey, workspaceName);

            // Fetch created items to verify they were created with resolved projectIds
            var createdItems = getExperimentItems(experimentName, okApikey, workspaceName);

            assertExperimentItems(createdItems, expectedExperimentItems);

            var ids = createRequest.experimentItems().stream().map(ExperimentItem::id).collect(toSet());
            var deleteRequest = ExperimentItemsDelete.builder().ids(ids).build();

            try (var actualResponse = client.target(getExperimentItemsPath())
                    .path("delete")
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, apiKey)
                    .header(WORKSPACE_HEADER, workspaceName)
                    .post(Entity.json(deleteRequest))) {

                if (success) {
                    assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_NO_CONTENT);
                    assertThat(actualResponse.hasEntity()).isFalse();
                } else {
                    assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_UNAUTHORIZED);
                    assertThat(actualResponse.readEntity(ErrorMessage.class)).isEqualTo(errorMessage);
                }
            }
        }

        @ParameterizedTest
        @MethodSource("credentials")
        void createExperimentItems__whenApiKeyIsPresent__thenReturnProperResponse(String apiKey, boolean success,
                io.dropwizard.jersey.errors.ErrorMessage errorMessage) {
            var workspaceName = UUID.randomUUID().toString();

            mockTargetWorkspace(okApikey, workspaceName, WORKSPACE_ID);

            var request = podamFactory.manufacturePojo(ExperimentItemsBatch.class).toBuilder()
                    .build();

            try (var actualResponse = client.target(getExperimentItemsPath())
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, apiKey)
                    .header(WORKSPACE_HEADER, workspaceName)
                    .post(Entity.json(request))) {

                if (success) {
                    assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_NO_CONTENT);
                    assertThat(actualResponse.hasEntity()).isFalse();
                } else {
                    assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_UNAUTHORIZED);
                    assertThat(actualResponse.readEntity(ErrorMessage.class)).isEqualTo(errorMessage);
                }
            }
        }

        @ParameterizedTest
        @MethodSource("credentials")
        void getExperimentItemById__whenApiKeyIsPresent__thenReturnProperResponse(String apiKey, boolean success,
                io.dropwizard.jersey.errors.ErrorMessage errorMessage) {
            var workspaceName = UUID.randomUUID().toString();
            var expectedExperimentItem = podamFactory.manufacturePojo(ExperimentItem.class);
            var id = expectedExperimentItem.id();

            mockTargetWorkspace(okApikey, workspaceName, WORKSPACE_ID);

            createAndAssert(ExperimentItemsBatch.builder()
                    .experimentItems(Set.of(expectedExperimentItem))
                    .build(), okApikey, workspaceName);

            try (var actualResponse = client.target(getExperimentItemsPath())
                    .path(id.toString())
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, apiKey)
                    .header(WORKSPACE_HEADER, workspaceName)
                    .get()) {

                if (success) {
                    assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_OK);

                    var actualEntity = actualResponse.readEntity(ExperimentItem.class);
                    assertThat(actualEntity.id()).isEqualTo(id);
                } else {
                    assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_UNAUTHORIZED);
                    assertThat(actualResponse.readEntity(ErrorMessage.class)).isEqualTo(errorMessage);
                }
            }
        }
    }

    @Nested
    @DisplayName("Session Token Authentication:")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class SessionTokenCookie {

        private final String sessionToken = UUID.randomUUID().toString();
        private final String fakeSessionToken = UUID.randomUUID().toString();

        Stream<Arguments> credentials() {
            return Stream.of(
                    arguments(sessionToken, true, "OK_" + UUID.randomUUID()),
                    arguments(fakeSessionToken, false, UUID.randomUUID().toString()));
        }

        @BeforeEach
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
                                                    HttpStatus.SC_UNAUTHORIZED)))));
        }

        @ParameterizedTest
        @MethodSource("credentials")
        void getById__whenSessionTokenIsPresent__thenReturnProperResponse(
                String currentSessionToken, boolean success, String workspaceName) {
            var expectedExperiment = generateExperiment();

            mockTargetWorkspace(API_KEY, workspaceName, WORKSPACE_ID);
            createAndAssert(expectedExperiment, API_KEY, workspaceName);

            try (var actualResponse = client.target(getExperimentsPath())
                    .path(expectedExperiment.id().toString())
                    .request()
                    .cookie(SESSION_COOKIE, currentSessionToken)
                    .header(WORKSPACE_HEADER, workspaceName)
                    .get()) {

                if (success) {
                    assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_OK);
                } else {
                    assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_UNAUTHORIZED);
                    assertThat(actualResponse.readEntity(ErrorMessage.class)).isEqualTo(UNAUTHORIZED_RESPONSE);
                }
            }
        }

        @ParameterizedTest
        @MethodSource("credentials")
        void create__whenSessionTokenIsPresent__thenReturnProperResponse(
                String sessionToken, boolean success, String workspaceName) {
            var expectedExperiment = generateExperiment();

            mockTargetWorkspace(API_KEY, sessionToken, WORKSPACE_ID);

            try (var actualResponse = client.target(getExperimentsPath())
                    .request()
                    .cookie(SESSION_COOKIE, sessionToken)
                    .header(WORKSPACE_HEADER, workspaceName)
                    .post(Entity.json(expectedExperiment))) {

                if (success) {
                    assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_CREATED);
                } else {
                    assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_UNAUTHORIZED);
                    assertThat(actualResponse.readEntity(ErrorMessage.class)).isEqualTo(UNAUTHORIZED_RESPONSE);
                }
            }
        }

        @ParameterizedTest
        @MethodSource("credentials")
        void find__whenSessionTokenIsPresent__thenReturnProperResponse(
                String sessionToken, boolean success, String workspaceName) {

            var workspaceId = UUID.randomUUID().toString();
            var apiKey = UUID.randomUUID().toString();

            var expectedExperiment = generateExperiment();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            UUID id = createAndAssert(expectedExperiment, apiKey, workspaceName);

            Experiment experiment = getAndAssert(id, expectedExperiment, workspaceName, apiKey);

            mockSessionCookieTargetWorkspace(this.sessionToken, workspaceName, workspaceId);

            try (var actualResponse = client.target(getExperimentsPath())
                    .queryParam("page", 1)
                    .queryParam("size", 1)
                    .queryParam("datasetId", experiment.datasetId())
                    .queryParam("name", expectedExperiment.name())
                    .request()
                    .cookie(SESSION_COOKIE, sessionToken)
                    .header(WORKSPACE_HEADER, workspaceName)
                    .get()) {

                if (success) {
                    assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_OK);
                    var actualEntity = actualResponse.readEntity(ExperimentPage.class);
                    assertThat(actualEntity.content()).hasSize(1);
                } else {
                    assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_UNAUTHORIZED);
                    assertThat(actualResponse.readEntity(ErrorMessage.class)).isEqualTo(UNAUTHORIZED_RESPONSE);
                }
            }
        }

        @ParameterizedTest
        @MethodSource("credentials")
        void deleteExperimentsById_whenSessionTokenIsPresent__thenReturnProperResponse(
                String sessionToken, boolean success, String workspaceName) {

            mockTargetWorkspace(API_KEY, workspaceName, WORKSPACE_ID);

            var experiments = experimentResourceClient.generateExperimentList();

            experiments.forEach(experiment -> createAndAssert(experiment, API_KEY, workspaceName));

            Set<UUID> ids = experiments.stream().map(Experiment::id).collect(toSet());

            var deleteRequest = new DeleteIdsHolder(ids);

            try (var actualResponse = client.target(getExperimentsPath())
                    .path("delete")
                    .request()
                    .cookie(SESSION_COOKIE, sessionToken)
                    .header(WORKSPACE_HEADER, workspaceName)
                    .post(Entity.json(deleteRequest))) {

                if (success) {
                    assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_NO_CONTENT);
                    assertThat(actualResponse.hasEntity()).isFalse();
                } else {
                    assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_UNAUTHORIZED);
                    assertThat(actualResponse.readEntity(ErrorMessage.class)).isEqualTo(UNAUTHORIZED_RESPONSE);
                }
            }
        }

        @ParameterizedTest
        @MethodSource("credentials")
        void deleteExperimentItems__whenSessionTokenIsPresent__thenReturnProperResponse(
                String sessionToken, boolean success, String workspaceName) {

            mockTargetWorkspace(API_KEY, workspaceName, WORKSPACE_ID);

            var createRequest = createItemsWithoutTrace(API_KEY, workspaceName);

            createAndAssert(createRequest, API_KEY, workspaceName);
            createRequest.experimentItems().forEach(item -> getAndAssert(item, workspaceName, API_KEY));

            var ids = createRequest.experimentItems().stream().map(ExperimentItem::id).collect(toSet());
            var deleteRequest = ExperimentItemsDelete.builder().ids(ids).build();

            try (var actualResponse = client.target(getExperimentItemsPath())
                    .path("delete")
                    .request()
                    .cookie(SESSION_COOKIE, sessionToken)
                    .header(WORKSPACE_HEADER, workspaceName)
                    .post(Entity.json(deleteRequest))) {

                if (success) {
                    assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_NO_CONTENT);
                    assertThat(actualResponse.hasEntity()).isFalse();
                } else {
                    assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_UNAUTHORIZED);
                    assertThat(actualResponse.readEntity(ErrorMessage.class)).isEqualTo(UNAUTHORIZED_RESPONSE);
                }
            }
        }

        @ParameterizedTest
        @MethodSource("credentials")
        void createExperimentItems__whenSessionTokenIsPresent__thenReturnProperResponse(
                String sessionToken, boolean success, String workspaceName) {

            var request = podamFactory.manufacturePojo(ExperimentItemsBatch.class);

            try (var actualResponse = client.target(getExperimentItemsPath())
                    .request()
                    .cookie(SESSION_COOKIE, sessionToken)
                    .header(WORKSPACE_HEADER, workspaceName)
                    .post(Entity.json(request))) {

                if (success) {
                    assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_NO_CONTENT);
                    assertThat(actualResponse.hasEntity()).isFalse();
                } else {
                    assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_UNAUTHORIZED);
                    assertThat(actualResponse.readEntity(ErrorMessage.class)).isEqualTo(UNAUTHORIZED_RESPONSE);
                }
            }
        }

        @ParameterizedTest
        @MethodSource("credentials")
        void getExperimentItemById__whenSessionTokenIsPresent__thenReturnProperResponse(
                String sessionToken, boolean success, String workspaceName) {

            mockTargetWorkspace(API_KEY, workspaceName, WORKSPACE_ID);

            var expectedExperiment = podamFactory.manufacturePojo(ExperimentItem.class);

            ExperimentItemsBatch batch = ExperimentItemsBatch.builder()
                    .experimentItems(Set.of(expectedExperiment))
                    .build();

            createAndAssert(batch, API_KEY, workspaceName);

            try (var actualResponse = client.target(getExperimentItemsPath())
                    .path(expectedExperiment.id().toString())
                    .request()
                    .cookie(SESSION_COOKIE, sessionToken)
                    .header(WORKSPACE_HEADER, workspaceName)
                    .get()) {

                if (success) {
                    assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_OK);
                    var actualEntity = actualResponse.readEntity(ExperimentItem.class);
                    assertThat(actualEntity.id()).isEqualTo(expectedExperiment.id());
                } else {
                    assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_UNAUTHORIZED);
                    assertThat(actualResponse.readEntity(ErrorMessage.class)).isEqualTo(UNAUTHORIZED_RESPONSE);
                }
            }
        }
    }

    private ExperimentItemsBatch getExperimentItemsBatch() {
        var itemsBatch = podamFactory.manufacturePojo(ExperimentItemsBatch.class);

        return itemsBatch.toBuilder()
                .experimentItems(itemsBatch.experimentItems().stream()
                        .map(item -> item.toBuilder()
                                .usage(null)
                                .duration(null)
                                .output(null)
                                .feedbackScores(null)
                                .input(null)
                                .totalEstimatedCost(null)
                                .comments(null)
                                .lastUpdatedBy(USER)
                                .createdBy(USER)
                                .build())
                        .collect(toSet()))
                .build();
    }

    private Experiment generateExperiment() {
        return experimentResourceClient.createPartialExperiment().build();
    }

    static Stream<Arguments> experimentSortingFields() {
        return Stream.of(
                arguments(
                        Comparator.comparing(Experiment::name),
                        SortingField.builder().field(SortableFields.NAME).direction(Direction.ASC).build()),
                arguments(
                        Comparator.comparing(Experiment::name).reversed(),
                        SortingField.builder().field(SortableFields.NAME).direction(Direction.DESC).build()),
                arguments(
                        Comparator.comparing(Experiment::createdAt)
                                .thenComparing(Comparator.comparing(Experiment::id).reversed())
                                .thenComparing(Comparator.comparing(Experiment::lastUpdatedAt).reversed()),
                        SortingField.builder().field(SortableFields.CREATED_AT).direction(Direction.ASC).build()),
                arguments(
                        Comparator.comparing(Experiment::createdAt).reversed()
                                .thenComparing(Comparator.comparing(Experiment::id).reversed())
                                .thenComparing(Comparator.comparing(Experiment::lastUpdatedAt).reversed()),
                        SortingField.builder().field(SortableFields.CREATED_AT).direction(Direction.DESC).build()),
                arguments(
                        Comparator.comparing(Experiment::lastUpdatedAt)
                                .thenComparing(Comparator.comparing(Experiment::id).reversed())
                                .thenComparing(Comparator.comparing(Experiment::lastUpdatedAt).reversed()),
                        SortingField.builder().field(SortableFields.LAST_UPDATED_AT).direction(Direction.ASC)
                                .build()),
                arguments(
                        Comparator.comparing(Experiment::lastUpdatedAt).reversed()
                                .thenComparing(Comparator.comparing(Experiment::id).reversed())
                                .thenComparing(Comparator.comparing(Experiment::lastUpdatedAt).reversed()),
                        SortingField.builder().field(SortableFields.LAST_UPDATED_AT).direction(Direction.DESC)
                                .build()),
                arguments(
                        Comparator.comparing(Experiment::createdBy)
                                .thenComparing(Comparator.comparing(Experiment::id).reversed())
                                .thenComparing(Comparator.comparing(Experiment::lastUpdatedAt).reversed()),
                        SortingField.builder().field(SortableFields.CREATED_BY).direction(Direction.ASC).build()),
                arguments(
                        Comparator.comparing(Experiment::createdBy).reversed()
                                .thenComparing(Comparator.comparing(Experiment::id).reversed())
                                .thenComparing(Comparator.comparing(Experiment::lastUpdatedAt).reversed()),
                        SortingField.builder().field(SortableFields.CREATED_BY).direction(Direction.DESC).build()),
                arguments(
                        Comparator.comparing(Experiment::traceCount)
                                .thenComparing(Comparator.comparing(Experiment::id).reversed())
                                .thenComparing(Comparator.comparing(Experiment::lastUpdatedAt).reversed()),
                        SortingField.builder().field(SortableFields.TRACE_COUNT).direction(Direction.ASC).build()),
                arguments(
                        Comparator.comparing(Experiment::traceCount).reversed()
                                .thenComparing(Comparator.comparing(Experiment::id).reversed())
                                .thenComparing(Comparator.comparing(Experiment::lastUpdatedAt).reversed()),
                        SortingField.builder().field(SortableFields.TRACE_COUNT).direction(Direction.DESC)
                                .build()),
                arguments(
                        Comparator.comparing((Experiment e) -> e.duration().p50())
                                .thenComparing(Comparator.comparing(Experiment::id).reversed())
                                .thenComparing(Comparator.comparing(Experiment::lastUpdatedAt).reversed()),
                        SortingField.builder().field("duration.p50").direction(Direction.ASC).build()),
                arguments(
                        Comparator.comparing((Experiment e) -> e.duration().p50()).reversed()
                                .thenComparing(Comparator.comparing(Experiment::id).reversed())
                                .thenComparing(Comparator.comparing(Experiment::lastUpdatedAt).reversed()),
                        SortingField.builder().field("duration.p50").direction(Direction.DESC)
                                .build()),
                arguments(
                        Comparator.comparing((Experiment e) -> e.tags().stream().toList(),
                                ListComparators.ascending())
                                .thenComparing(Comparator.comparing(Experiment::id).reversed())
                                .thenComparing(Comparator.comparing(Experiment::lastUpdatedAt).reversed()),
                        SortingField.builder().field(SortableFields.TAGS).direction(Direction.ASC).build()),
                arguments(
                        Comparator.comparing((Experiment e) -> e.tags().stream().toList(),
                                ListComparators.descending())
                                .thenComparing(Comparator.comparing(Experiment::id).reversed())
                                .thenComparing(Comparator.comparing(Experiment::lastUpdatedAt).reversed()),
                        SortingField.builder().field(SortableFields.TAGS).direction(Direction.DESC).build()));
    }

    static Stream<Arguments> getValidFilters() {
        return Stream.of(
                Arguments.of(
                        (Function<Experiment, ExperimentFilter>) experiment -> ExperimentFilter.builder()
                                .field(ExperimentField.DATASET_ID)
                                .operator(Operator.EQUAL)
                                .value(experiment.datasetId().toString())
                                .build()),
                Arguments.of(
                        (Function<Experiment, ExperimentFilter>) experiment -> ExperimentFilter.builder()
                                .field(ExperimentField.PROMPT_IDS)
                                .operator(Operator.CONTAINS)
                                .value(experiment.promptVersion().promptId().toString())
                                .build()));
    }

    @Nested
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class FindExperiments {

        @BeforeEach
        void setUp() {
            Mockito.reset(defaultEventBus);
        }

        @Test
        void findByDatasetId() {
            var workspaceName = UUID.randomUUID().toString();
            var workspaceId = UUID.randomUUID().toString();
            var apiKey = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            var datasetName = RandomStringUtils.secure().nextAlphanumeric(10);
            var experiments = experimentResourceClient.generateExperimentList()
                    .stream()
                    .map(experiment -> experiment.toBuilder()
                            .datasetName(datasetName)
                            .build())
                    .toList();
            experiments.forEach(experiment -> experimentResourceClient.create(experiment, apiKey, workspaceName));

            var unexpectedExperiments = List.of(generateExperiment());

            unexpectedExperiments
                    .forEach(experiment -> experimentResourceClient.create(experiment, apiKey, workspaceName));

            var pageSize = experiments.size() - 2;
            var datasetId = getAndAssert(experiments.getFirst().id(), experiments.getFirst(), workspaceName, apiKey)
                    .datasetId();
            String name = null;
            var expectedExperiments1 = experiments.subList(pageSize - 1, experiments.size()).reversed();
            var expectedExperiments2 = experiments.subList(0, pageSize - 1).reversed();
            var expectedTotal = experiments.size();

            findAndAssert(workspaceName, 1, pageSize, datasetId, name, expectedExperiments1, expectedTotal,
                    unexpectedExperiments, apiKey, false, Map.of(), null);
            findAndAssert(workspaceName, 2, pageSize, datasetId, name, expectedExperiments2, expectedTotal,
                    unexpectedExperiments, apiKey, false, Map.of(), null);
        }

        Stream<Arguments> findByName() {
            var exactName = RandomStringUtils.secure().nextAlphanumeric(10);
            var exactNameIgnoreCase = RandomStringUtils.secure().nextAlphanumeric(10);
            var partialName = RandomStringUtils.secure().nextAlphanumeric(10);
            var partialNameIgnoreCase = RandomStringUtils.secure().nextAlphanumeric(10);
            return Stream.of(
                    arguments(exactName, exactName),
                    arguments(exactNameIgnoreCase, exactNameIgnoreCase.toLowerCase()),
                    arguments(partialName, partialName.substring(1, partialName.length() - 1)),
                    arguments(partialNameIgnoreCase,
                            partialNameIgnoreCase.substring(1, partialNameIgnoreCase.length() - 1).toLowerCase()));
        }

        @MethodSource
        @ParameterizedTest
        void findByName(String name, String nameQueryParam) {
            var workspaceName = UUID.randomUUID().toString();
            var workspaceId = UUID.randomUUID().toString();
            var apiKey = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            var experiments = experimentResourceClient.generateExperimentList()
                    .stream()
                    .map(experiment -> experiment.toBuilder()
                            .name(name)
                            .build())
                    .toList();
            experiments.forEach(expectedExperiment -> experimentResourceClient.create(expectedExperiment,
                    apiKey, workspaceName));

            var unexpectedExperiments = List.of(generateExperiment());

            unexpectedExperiments
                    .forEach(expectedExperiment -> experimentResourceClient.create(expectedExperiment, apiKey,
                            workspaceName));

            var pageSize = experiments.size() - 2;
            UUID datasetId = null;
            var expectedExperiments1 = experiments.subList(pageSize - 1, experiments.size()).reversed();
            var expectedExperiments2 = experiments.subList(0, pageSize - 1).reversed();
            var expectedTotal = experiments.size();

            findAndAssert(workspaceName, 1, pageSize, datasetId, nameQueryParam, expectedExperiments1, expectedTotal,
                    unexpectedExperiments, apiKey, false, Map.of(), null);
            findAndAssert(workspaceName, 2, pageSize, datasetId, nameQueryParam, expectedExperiments2, expectedTotal,
                    unexpectedExperiments, apiKey, false, Map.of(), null);
        }

        @Test
        void findByDatasetIdAndName() {
            var workspaceName = UUID.randomUUID().toString();
            var workspaceId = UUID.randomUUID().toString();
            var apiKey = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            var datasetName = RandomStringUtils.secure().nextAlphanumeric(10);
            var name = RandomStringUtils.secure().nextAlphanumeric(10);

            var experiments = experimentResourceClient.generateExperimentList()
                    .stream()
                    .map(experiment -> experiment.toBuilder()
                            .datasetName(datasetName)
                            .name(name)
                            .metadata(null)
                            .build())
                    .toList();
            experiments.forEach(expectedExperiment -> experimentResourceClient.create(expectedExperiment,
                    apiKey, workspaceName));

            var unexpectedExperiments = List.of(generateExperiment());

            unexpectedExperiments
                    .forEach(expectedExperiment -> experimentResourceClient.create(expectedExperiment, apiKey,
                            workspaceName));

            var pageSize = experiments.size() - 2;
            var datasetId = getAndAssert(experiments.getFirst().id(), experiments.getFirst(), workspaceName, apiKey)
                    .datasetId();
            var expectedExperiments1 = experiments.subList(pageSize - 1, experiments.size()).reversed();
            var expectedExperiments2 = experiments.subList(0, pageSize - 1).reversed();
            var expectedTotal = experiments.size();

            findAndAssert(workspaceName, 1, pageSize, datasetId, name, expectedExperiments1, expectedTotal,
                    unexpectedExperiments, apiKey, false, Map.of(), null);
            findAndAssert(workspaceName, 2, pageSize, datasetId, name, expectedExperiments2, expectedTotal,
                    unexpectedExperiments, apiKey, false, Map.of(), null);
        }

        /** Created once: the metadata filter cases only read it. */
        private final Supplier<MetadataFilterData> metadataFilterData = Suppliers
                .memoize(this::createMetadataFilterData);

        private record MetadataFilterData(String workspaceName, String apiKey, String name, UUID datasetId,
                List<Experiment> experiments,
                List<Experiment> unexpectedExperiments) {
        }

        private MetadataFilterData createMetadataFilterData() {
            var workspaceName = UUID.randomUUID().toString();
            var workspaceId = UUID.randomUUID().toString();
            var apiKey = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            var datasetName = RandomStringUtils.secure().nextAlphanumeric(10);
            var name = RandomStringUtils.secure().nextAlphanumeric(10);

            var experiments = experimentResourceClient.generateExperimentList()
                    .stream()
                    .map(experiment -> experiment.toBuilder()
                            .datasetName(datasetName)
                            .name(name)
                            .metadata(JsonUtils
                                    .getJsonNodeFromString("{\"model\":[{\"year\":2024,\"version\":\"OpenAI, " +
                                            "Chat-GPT 4.0\",\"trueFlag\":true,\"nullField\":null}]}"))
                            .build())
                    .toList();
            experiments.forEach(expectedExperiment -> experimentResourceClient.create(expectedExperiment,
                    apiKey, workspaceName));

            var unexpectedExperiments = List.of(generateExperiment());

            unexpectedExperiments
                    .forEach(unexpectedExperiment -> experimentResourceClient.create(unexpectedExperiment, apiKey,
                            workspaceName));

            var datasetId = getAndAssert(experiments.getFirst().id(), experiments.getFirst(), workspaceName, apiKey)
                    .datasetId();

            return new MetadataFilterData(workspaceName, apiKey, name, datasetId, experiments, unexpectedExperiments);
        }

        @ParameterizedTest
        @MethodSource
        void findByFilterMetadata(Operator operator, String key, String value) {
            var data = metadataFilterData.get();

            var pageSize = data.experiments().size() - 2;
            var expectedExperiments1 = data.experiments().subList(pageSize - 1, data.experiments().size()).reversed();
            var expectedExperiments2 = data.experiments().subList(0, pageSize - 1).reversed();
            var expectedTotal = data.experiments().size();

            var filters = List.of(ExperimentFilter.builder()
                    .field(ExperimentField.METADATA)
                    .operator(operator)
                    .key(key)
                    .value(value)
                    .build());

            findAndAssert(data.workspaceName(), 1, pageSize, data.datasetId(), data.name(), expectedExperiments1,
                    expectedTotal,
                    data.unexpectedExperiments(), data.apiKey(), false, Map.of(), null, null, null, null, filters);
            findAndAssert(data.workspaceName(), 2, pageSize, data.datasetId(), data.name(), expectedExperiments2,
                    expectedTotal,
                    data.unexpectedExperiments(), data.apiKey(), false, Map.of(), null, null, null, null, filters);
        }

        private Stream<Arguments> findByFilterMetadata() {
            return Stream.of(
                    Arguments.of(
                            Operator.EQUAL,
                            "$.model[0].version",
                            "OPENAI, CHAT-GPT 4.0"),
                    Arguments.of(
                            Operator.NOT_EQUAL,
                            "$.model[0].version",
                            "OPENAI, CHAT-GPT Something"),
                    Arguments.of(
                            Operator.EQUAL,
                            "model[0].year",
                            "2024"),
                    Arguments.of(
                            Operator.NOT_EQUAL,
                            "model[0].year",
                            "2023"),
                    Arguments.of(
                            Operator.EQUAL,
                            "model[0].trueFlag",
                            "TRUE"),
                    Arguments.of(
                            Operator.NOT_EQUAL,
                            "model[0].trueFlag",
                            "FALSE"),
                    Arguments.of(
                            Operator.EQUAL,
                            "model[0].nullField",
                            "NULL"),
                    Arguments.of(
                            Operator.NOT_EQUAL,
                            "model[0].version",
                            "NULL"),
                    Arguments.of(
                            Operator.CONTAINS,
                            "$.model[0].version",
                            "CHAT-GPT"),
                    Arguments.of(
                            Operator.CONTAINS,
                            "$.model[0].year",
                            "02"),
                    Arguments.of(
                            Operator.CONTAINS,
                            "$.model[0].trueFlag",
                            "TRU"),
                    Arguments.of(
                            Operator.CONTAINS,
                            "$.model[0].nullField",
                            "NUL"),
                    Arguments.of(
                            Operator.NOT_CONTAINS,
                            "$.model[0].version",
                            "OPENAI, CHAT-GPT 2.0"),
                    Arguments.of(
                            Operator.STARTS_WITH,
                            "$.model[0].version",
                            "OPENAI, CHAT-GPT"),
                    Arguments.of(
                            Operator.ENDS_WITH,
                            "$.model[0].version",
                            "Chat-GPT 4.0"),
                    Arguments.of(
                            Operator.GREATER_THAN,
                            "model[0].year",
                            "2021"),
                    Arguments.of(
                            Operator.LESS_THAN,
                            "model[0].year",
                            "2031"));
        }

        @ParameterizedTest
        @MethodSource
        void findByFilterTags(Operator operator, String value) {
            var workspaceName = UUID.randomUUID().toString();
            var workspaceId = UUID.randomUUID().toString();
            var apiKey = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            var datasetName = RandomStringUtils.secure().nextAlphanumeric(10);
            var name = RandomStringUtils.secure().nextAlphanumeric(10);

            var experiments = experimentResourceClient.generateExperimentList()
                    .stream()
                    .map(experiment -> experiment.toBuilder()
                            .datasetName(datasetName)
                            .name(name)
                            .tags(Set.of("tag1", "tag2", "tag3"))
                            .build())
                    .toList();
            experiments.forEach(expectedExperiment -> experimentResourceClient.create(expectedExperiment,
                    apiKey, workspaceName));

            var unexpectedExperiments = List.of(generateExperiment().toBuilder().tags(Set.of("other")).build());

            unexpectedExperiments
                    .forEach(unexpectedExperiment -> experimentResourceClient.create(unexpectedExperiment, apiKey,
                            workspaceName));

            var pageSize = experiments.size() - 2;
            var datasetId = getAndAssert(experiments.getFirst().id(), experiments.getFirst(), workspaceName, apiKey)
                    .datasetId();
            var expectedExperiments1 = experiments.subList(pageSize - 1, experiments.size()).reversed();
            var expectedExperiments2 = experiments.subList(0, pageSize - 1).reversed();
            var expectedTotal = experiments.size();

            var filters = List.of(ExperimentFilter.builder()
                    .field(ExperimentField.TAGS)
                    .operator(operator)
                    .value(value)
                    .build());

            findAndAssert(workspaceName, 1, pageSize, datasetId, name, expectedExperiments1, expectedTotal,
                    unexpectedExperiments, apiKey, false, Map.of(), null, null, null, null, filters);
            findAndAssert(workspaceName, 2, pageSize, datasetId, name, expectedExperiments2, expectedTotal,
                    unexpectedExperiments, apiKey, false, Map.of(), null, null, null, null, filters);
        }

        private Stream<Arguments> findByFilterTags() {
            return Stream.of(
                    Arguments.of(Operator.EQUAL, "tag1"),
                    Arguments.of(Operator.NOT_EQUAL, "other"),
                    Arguments.of(Operator.CONTAINS, "tag"),
                    Arguments.of(Operator.NOT_CONTAINS, "other"));
        }

        @ParameterizedTest
        @MethodSource("tagsEmptyOperators")
        @DisplayName("when filtering by tags with IS_EMPTY/IS_NOT_EMPTY, then return correct experiments")
        void findByFilterTagsEmpty(Operator operator, boolean expectExperimentWithTags) {
            var workspaceName = UUID.randomUUID().toString();
            var workspaceId = UUID.randomUUID().toString();
            var apiKey = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            // Create two experiments: one with tags, one without
            var experimentWithTags = generateExperiment().toBuilder()
                    .tags(Set.of("tag1", "tag2"))
                    .build();
            var experimentWithoutTags = generateExperiment().toBuilder()
                    .tags(null)
                    .build();

            experimentResourceClient.create(experimentWithTags, apiKey, workspaceName);
            experimentResourceClient.create(experimentWithoutTags, apiKey, workspaceName);

            // Filter by tags with IS_EMPTY or IS_NOT_EMPTY
            var filters = List.of(ExperimentFilter.builder()
                    .field(ExperimentField.TAGS)
                    .operator(operator)
                    .value("")
                    .build());

            try (var actualResponse = findExperiment(workspaceName, apiKey, 1, 10, null, null, false, null, null,
                    null, null, filters)) {

                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_OK);
                var actualPage = actualResponse.readEntity(ExperimentPage.class);

                assertThat(actualPage.total()).isEqualTo(1);
                assertThat(actualPage.content()).hasSize(1);

                var expectedExperimentId = expectExperimentWithTags
                        ? experimentWithTags.id()
                        : experimentWithoutTags.id();
                assertThat(actualPage.content().getFirst().id()).isEqualTo(expectedExperimentId);
            }
        }

        private Stream<Arguments> tagsEmptyOperators() {
            return Stream.of(
                    Arguments.of(Operator.IS_NOT_EMPTY, true),
                    Arguments.of(Operator.IS_EMPTY, false));
        }

        @ParameterizedTest
        @MethodSource
        @DisplayName("when filtering by evaluation method, then find, groups and group aggregations return only matching experiments")
        void findByFilterEvaluationMethod(Operator operator, EvaluationMethod expectedMethod) {
            var workspaceName = UUID.randomUUID().toString();
            var workspaceId = UUID.randomUUID().toString();
            var apiKey = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            var datasetExperiment = generateExperiment().toBuilder()
                    .evaluationMethod(EvaluationMethod.DATASET)
                    .build();
            var testSuiteExperiment = generateExperiment().toBuilder()
                    .evaluationMethod(EvaluationMethod.TEST_SUITE)
                    .build();
            experimentResourceClient.create(datasetExperiment, apiKey, workspaceName);
            experimentResourceClient.create(testSuiteExperiment, apiKey, workspaceName);

            var expectedExperiment = expectedMethod == EvaluationMethod.TEST_SUITE
                    ? testSuiteExperiment
                    : datasetExperiment;
            var expectedDatasetId = getAndAssert(expectedExperiment.id(), expectedExperiment, workspaceName, apiKey)
                    .datasetId()
                    .toString();

            var filters = List.of(ExperimentFilter.builder()
                    .field(ExperimentField.EVALUATION_METHOD)
                    .operator(operator)
                    .value(EvaluationMethod.TEST_SUITE.getValue())
                    .build());
            var groups = List.of(GroupBy.builder().field(DATASET_ID).type(FieldType.STRING).build());

            var actualPage = experimentResourceClient.findExperiments(1, 10, null, null, null, null, false, null,
                    null, filters, apiKey, workspaceName, HttpStatus.SC_OK);
            assertThat(actualPage.total()).isEqualTo(1);
            assertThat(actualPage.content()).extracting(Experiment::id).containsExactly(expectedExperiment.id());

            var actualGroups = experimentResourceClient.findGroups(groups, Set.of(ExperimentType.REGULAR), filters,
                    null,
                    apiKey,
                    workspaceName, HttpStatus.SC_OK);
            assertThat(actualGroups.content()).containsOnlyKeys(expectedDatasetId);

            var actualAggregations = experimentResourceClient.findGroupsAggregations(groups,
                    Set.of(ExperimentType.REGULAR),
                    filters, null,
                    apiKey, workspaceName, HttpStatus.SC_OK);
            assertThat(actualAggregations.content()).containsOnlyKeys(expectedDatasetId);
            assertThat(actualAggregations.content().get(expectedDatasetId).aggregations().experimentCount())
                    .isEqualTo(1L);
        }

        private Stream<Arguments> findByFilterEvaluationMethod() {
            return Stream.of(
                    Arguments.of(Operator.EQUAL, EvaluationMethod.TEST_SUITE),
                    Arguments.of(Operator.NOT_EQUAL, EvaluationMethod.DATASET));
        }

        @ParameterizedTest
        @MethodSource("com.comet.opik.api.resources.v1.priv.ExperimentsResourceTest#getValidFilters")
        void findByFiltering(Function<Experiment, ExperimentFilter> getFilter) {
            var workspaceName = UUID.randomUUID().toString();
            var workspaceId = UUID.randomUUID().toString();
            var apiKey = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            var datasetName = RandomStringUtils.secure().nextAlphanumeric(10);

            var prompt = buildPrompt();
            PromptVersion promptVersion = promptResourceClient.createPromptVersion(prompt, apiKey, workspaceName);
            PromptVersionLink versionLink = buildVersionLink(promptVersion, prompt.name());

            var experiments = experimentResourceClient.generateExperimentList()
                    .stream()
                    .map(experiment -> experiment.toBuilder()
                            .datasetName(datasetName)
                            .promptVersion(versionLink)
                            .promptVersions(List.of(versionLink))
                            .build())
                    .toList();
            experiments.forEach(expectedExperiment -> experimentResourceClient.create(expectedExperiment,
                    apiKey, workspaceName));

            var unexpectedExperiments = List.of(generateExperiment());

            unexpectedExperiments
                    .forEach(unexpectedExperiment -> experimentResourceClient.create(unexpectedExperiment, apiKey,
                            workspaceName));

            var pageSize = experiments.size() - 2;
            var experiment = getAndAssert(experiments.getFirst().id(), experiments.getFirst(), workspaceName, apiKey);
            var expectedExperiments1 = experiments.subList(pageSize - 1, experiments.size()).reversed();
            var expectedExperiments2 = experiments.subList(0, pageSize - 1).reversed();
            var expectedTotal = experiments.size();

            var filters = List.of(getFilter.apply(experiment));

            findAndAssert(workspaceName, 1, pageSize, null, null, expectedExperiments1, expectedTotal,
                    unexpectedExperiments, apiKey, false, Map.of(), null, null, null, null, filters);
            findAndAssert(workspaceName, 2, pageSize, null, null, expectedExperiments2, expectedTotal,
                    unexpectedExperiments, apiKey, false, Map.of(), null, null, null, null, filters);
        }

        @ParameterizedTest
        @MethodSource
        void findByOptimizationIdAndType(ExperimentType type) {
            var workspaceName = UUID.randomUUID().toString();
            var workspaceId = UUID.randomUUID().toString();
            var apiKey = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);
            UUID optimizationId = GENERATOR.generate();

            var experiments = experimentResourceClient.generateExperimentList()
                    .stream()
                    .map(experiment -> experiment.toBuilder()
                            .optimizationId(optimizationId)
                            .type(type)
                            .build())
                    .toList();
            experiments.forEach(expectedExperiment -> experimentResourceClient.create(expectedExperiment,
                    apiKey, workspaceName));

            var unexpectedExperiments = List.of(generateExperiment());

            unexpectedExperiments
                    .forEach(expectedExperiment -> experimentResourceClient.create(expectedExperiment, apiKey,
                            workspaceName));

            var pageSize = experiments.size() - 2;
            var expectedExperiments1 = experiments.subList(pageSize - 1, experiments.size()).reversed();
            var expectedExperiments2 = experiments.subList(0, pageSize - 1).reversed();
            var expectedTotal = experiments.size();

            findAndAssert(workspaceName, 1, pageSize, null, null, expectedExperiments1, expectedTotal,
                    unexpectedExperiments, apiKey, false, Map.of(), null, optimizationId, Set.of(type));
            findAndAssert(workspaceName, 2, pageSize, null, null, expectedExperiments2, expectedTotal,
                    unexpectedExperiments, apiKey, false, Map.of(), null, optimizationId, Set.of(type));
        }

        private Stream<ExperimentType> findByOptimizationIdAndType() {
            return Stream.of(ExperimentType.TRIAL, ExperimentType.MINI_BATCH);
        }

        @Test
        @DisplayName("when filtering by experiment_ids, then return only matching experiments")
        void findByExperimentIds() {
            var workspaceName = UUID.randomUUID().toString();
            var workspaceId = UUID.randomUUID().toString();
            var apiKey = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            // Create 5 experiments
            var allExperiments = IntStream.range(0, 5)
                    .mapToObj(i -> generateExperiment())
                    .toList();
            allExperiments.forEach(experiment -> experimentResourceClient.create(experiment, apiKey, workspaceName));

            // Select 2 experiments to filter by
            var experimentIdsToFilter = Set.of(allExperiments.get(1).id(), allExperiments.get(3).id());
            var unexpectedExperiments = allExperiments.stream()
                    .filter(e -> !experimentIdsToFilter.contains(e.id()))
                    .toList();

            // Build experiment_ids query param as comma-separated UUIDs
            var experimentIdsParam = JsonUtils.writeValueAsString(experimentIdsToFilter);

            try (var actualResponse = client.target(getExperimentsPath())
                    .queryParam("page", 1)
                    .queryParam("size", 10)
                    .queryParam("experiment_ids", experimentIdsParam)
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, apiKey)
                    .header(WORKSPACE_HEADER, workspaceName)
                    .get()) {

                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_OK);
                var actualPage = actualResponse.readEntity(ExperimentPage.class);

                assertThat(actualPage.page()).isEqualTo(1);
                assertThat(actualPage.total()).isEqualTo(2);
                assertThat(actualPage.content()).hasSize(2);

                // Verify the returned experiments match the requested IDs
                var actualIds = actualPage.content().stream()
                        .map(Experiment::id)
                        .collect(Collectors.toSet());
                assertThat(actualIds).isEqualTo(experimentIdsToFilter);

                // Verify unexpected experiments are not in the response
                var unexpectedIds = unexpectedExperiments.stream()
                        .map(Experiment::id)
                        .collect(Collectors.toSet());
                assertThat(actualIds).doesNotContainAnyElementsOf(unexpectedIds);
            }
        }

        @Test
        @DisplayName("when filtering by feedback_scores, then return only experiments with matching scores")
        void findByFeedbackScoresFilter() {
            var workspaceName = UUID.randomUUID().toString();
            var workspaceId = UUID.randomUUID().toString();
            var apiKey = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            // Create experiments with feedback scores
            var scoreName = "test_score_" + UUID.randomUUID().toString().substring(0, 8);
            var experimentScores = List.of(
                    new BigDecimal("0.8"),
                    new BigDecimal("0.5"),
                    new BigDecimal("0.3"));

            var experiments = new ArrayList<Experiment>();
            var traces = new ArrayList<Trace>();
            var experimentItems = new ArrayList<ExperimentItem>();
            var scores = new ArrayList<FeedbackScoreBatchItem>();

            for (int i = 0; i < experimentScores.size(); i++) {
                var experiment = generateExperiment();
                var trace = podamFactory.manufacturePojo(Trace.class);

                experiments.add(experiment);
                traces.add(trace);

                experimentResourceClient.create(experiment, apiKey, workspaceName);

                experimentItems.add(podamFactory.manufacturePojo(ExperimentItem.class).toBuilder()
                        .experimentId(experiment.id())
                        .traceId(trace.id())
                        .build());

                scores.add(FeedbackScoreBatchItem.builder()
                        .id(trace.id())
                        .projectName(trace.projectName())
                        .name(scoreName)
                        .value(experimentScores.get(i))
                        .source(ScoreSource.SDK)
                        .build());
            }

            traceResourceClient.batchCreateTraces(traces, apiKey, workspaceName);
            createAndAssert(new ExperimentItemsBatch(Set.copyOf(experimentItems)), apiKey, workspaceName);
            createScoreAndAssert(FeedbackScoreBatch.builder().scores(scores).build(), apiKey, workspaceName);

            // Test different filter operators
            var filterTestCases = List.of(
                    new FilterTestCase(Operator.GREATER_THAN, "0.7", experiments.get(0).id(), 1),
                    new FilterTestCase(Operator.EQUAL, "0.5", experiments.get(1).id(), 1),
                    new FilterTestCase(Operator.LESS_THAN, "0.4", experiments.get(2).id(), 1),
                    new FilterTestCase(Operator.GREATER_THAN_EQUAL, "0.5", null, 2),
                    new FilterTestCase(Operator.LESS_THAN_EQUAL, "0.5", null, 2));

            for (var testCase : filterTestCases) {
                var filters = List.of(ExperimentFilter.builder()
                        .field(ExperimentField.FEEDBACK_SCORES)
                        .operator(testCase.operator)
                        .key(scoreName)
                        .value(testCase.filterValue)
                        .build());

                try (var actualResponse = findExperiment(workspaceName, apiKey, 1, 10, null, null, false, null, null,
                        null, null, filters)) {

                    assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_OK);
                    var actualPage = actualResponse.readEntity(ExperimentPage.class);

                    assertThat(actualPage.total()).isEqualTo(testCase.expectedCount);
                    assertThat(actualPage.content()).hasSize(testCase.expectedCount);

                    if (testCase.expectedExperimentId != null) {
                        assertThat(actualPage.content().getFirst().id()).isEqualTo(testCase.expectedExperimentId);
                    }
                }
            }
        }

        private record FilterTestCase(Operator operator, String filterValue, UUID expectedExperimentId,
                int expectedCount) {
        }

        @ParameterizedTest
        @MethodSource("feedbackScoresEmptyOperators")
        @DisplayName("when filtering by feedback_scores with IS_EMPTY/IS_NOT_EMPTY, then return correct experiments")
        void findByFeedbackScoresEmptyFilter(Operator operator, boolean expectExperimentWithScores) {
            var workspaceName = UUID.randomUUID().toString();
            var workspaceId = UUID.randomUUID().toString();
            var apiKey = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            // Create 2 experiments
            var experimentWithScores = generateExperiment();
            var experimentWithoutScores = generateExperiment();

            experimentResourceClient.create(experimentWithScores, apiKey, workspaceName);
            experimentResourceClient.create(experimentWithoutScores, apiKey, workspaceName);

            // Create traces
            var traceWithScores = podamFactory.manufacturePojo(Trace.class);
            var traceWithoutScores = podamFactory.manufacturePojo(Trace.class);

            traceResourceClient.batchCreateTraces(List.of(traceWithScores, traceWithoutScores), apiKey, workspaceName);

            // Create experiment items
            var experimentItemWithScores = podamFactory.manufacturePojo(ExperimentItem.class).toBuilder()
                    .experimentId(experimentWithScores.id())
                    .traceId(traceWithScores.id())
                    .build();
            var experimentItemWithoutScores = podamFactory.manufacturePojo(ExperimentItem.class).toBuilder()
                    .experimentId(experimentWithoutScores.id())
                    .traceId(traceWithoutScores.id())
                    .build();

            createAndAssert(new ExperimentItemsBatch(Set.of(experimentItemWithScores, experimentItemWithoutScores)),
                    apiKey, workspaceName);

            // Create feedback score only for one trace
            var scoreName = "empty_test_score_" + UUID.randomUUID().toString().substring(0, 8);
            var score = FeedbackScoreBatchItem.builder()
                    .id(traceWithScores.id())
                    .projectName(traceWithScores.projectName())
                    .name(scoreName)
                    .value(new BigDecimal("0.9"))
                    .source(ScoreSource.SDK)
                    .build();

            createScoreAndAssert(FeedbackScoreBatch.builder()
                    .scores(List.of(score))
                    .build(), apiKey, workspaceName);

            // Filter by feedback_scores with IS_EMPTY or IS_NOT_EMPTY
            var filters = List.of(ExperimentFilter.builder()
                    .field(ExperimentField.FEEDBACK_SCORES)
                    .operator(operator)
                    .key(scoreName)
                    .value("")
                    .build());

            try (var actualResponse = findExperiment(workspaceName, apiKey, 1, 10, null, null, false, null, null,
                    null, null, filters)) {

                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_OK);
                var actualPage = actualResponse.readEntity(ExperimentPage.class);

                assertThat(actualPage.total()).isEqualTo(1);
                assertThat(actualPage.content()).hasSize(1);

                var expectedExperimentId = expectExperimentWithScores
                        ? experimentWithScores.id()
                        : experimentWithoutScores.id();
                assertThat(actualPage.content().getFirst().id()).isEqualTo(expectedExperimentId);
            }
        }

        private Stream<Arguments> feedbackScoresEmptyOperators() {
            return Stream.of(
                    Arguments.of(Operator.IS_NOT_EMPTY, true),
                    Arguments.of(Operator.IS_EMPTY, false));
        }

        @Test
        @DisplayName("when filtering by experiment_scores, then return only experiments with matching scores")
        void findByExperimentScoresFilter() {
            var workspaceName = UUID.randomUUID().toString();
            var workspaceId = UUID.randomUUID().toString();
            var apiKey = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            // Create experiments with experiment_scores
            var scoreName = "exp_score_" + UUID.randomUUID().toString().substring(0, 8);
            var experimentScores = List.of(
                    new BigDecimal("0.85"),
                    new BigDecimal("0.60"),
                    new BigDecimal("0.35"));

            var experiments = new ArrayList<Experiment>();

            for (int i = 0; i < experimentScores.size(); i++) {
                var experimentScore = ExperimentScore.builder()
                        .name(scoreName)
                        .value(experimentScores.get(i))
                        .build();

                var experiment = generateExperiment().toBuilder()
                        .experimentScores(List.of(experimentScore))
                        .build();

                experiments.add(experiment);
                experimentResourceClient.create(experiment, apiKey, workspaceName);
            }

            // Test different filter operators
            var filterTestCases = List.of(
                    new FilterTestCase(Operator.GREATER_THAN, "0.75", experiments.get(0).id(), 1),
                    new FilterTestCase(Operator.EQUAL, "0.60", experiments.get(1).id(), 1),
                    new FilterTestCase(Operator.LESS_THAN, "0.40", experiments.get(2).id(), 1),
                    new FilterTestCase(Operator.GREATER_THAN_EQUAL, "0.60", null, 2),
                    new FilterTestCase(Operator.LESS_THAN_EQUAL, "0.60", null, 2));

            for (var testCase : filterTestCases) {
                var filters = List.of(ExperimentFilter.builder()
                        .field(ExperimentField.EXPERIMENT_SCORES)
                        .operator(testCase.operator)
                        .key(scoreName)
                        .value(testCase.filterValue)
                        .build());

                try (var actualResponse = findExperiment(workspaceName, apiKey, 1, 10, null, null, false, null, null,
                        null, null, filters)) {

                    assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_OK);
                    var actualPage = actualResponse.readEntity(ExperimentPage.class);

                    assertThat(actualPage.total()).isEqualTo(testCase.expectedCount);
                    assertThat(actualPage.content()).hasSize(testCase.expectedCount);

                    if (testCase.expectedExperimentId != null) {
                        assertThat(actualPage.content().getFirst().id()).isEqualTo(testCase.expectedExperimentId);
                    }
                }
            }
        }

        @ParameterizedTest
        @MethodSource("experimentScoresEmptyOperators")
        @DisplayName("when filtering by experiment_scores with IS_EMPTY/IS_NOT_EMPTY, then return correct experiments")
        void findByExperimentScoresEmptyFilter(Operator operator, boolean expectExperimentWithScores) {
            var workspaceName = UUID.randomUUID().toString();
            var workspaceId = UUID.randomUUID().toString();
            var apiKey = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            // Create experiment with experiment_scores
            var scoreName = "empty_exp_score_" + UUID.randomUUID().toString().substring(0, 8);
            var experimentScoreWithScore = ExperimentScore.builder()
                    .name(scoreName)
                    .value(new BigDecimal("0.95"))
                    .build();

            var experimentWithScores = generateExperiment().toBuilder()
                    .experimentScores(List.of(experimentScoreWithScore))
                    .build();

            experimentResourceClient.create(experimentWithScores, apiKey, workspaceName);

            // Create experiment without experiment_scores
            var experimentWithoutScores = generateExperiment().toBuilder()
                    .experimentScores(null)
                    .build();

            experimentResourceClient.create(experimentWithoutScores, apiKey, workspaceName);

            // Filter by experiment_scores with IS_EMPTY or IS_NOT_EMPTY
            var filters = List.of(ExperimentFilter.builder()
                    .field(ExperimentField.EXPERIMENT_SCORES)
                    .operator(operator)
                    .key(scoreName)
                    .value("")
                    .build());

            try (var actualResponse = findExperiment(workspaceName, apiKey, 1, 10, null, null, false, null, null,
                    null, null, filters)) {

                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_OK);
                var actualPage = actualResponse.readEntity(ExperimentPage.class);

                assertThat(actualPage.total()).isEqualTo(1);
                assertThat(actualPage.content()).hasSize(1);

                var expectedExperimentId = expectExperimentWithScores
                        ? experimentWithScores.id()
                        : experimentWithoutScores.id();
                assertThat(actualPage.content().getFirst().id()).isEqualTo(expectedExperimentId);
            }
        }

        private Stream<Arguments> experimentScoresEmptyOperators() {
            return Stream.of(
                    Arguments.of(Operator.IS_NOT_EMPTY, true),
                    Arguments.of(Operator.IS_EMPTY, false));
        }

        @Test
        void findAll() {
            var workspaceName = UUID.randomUUID().toString();
            var apiKey = UUID.randomUUID().toString();
            var workspaceId = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            var experiments = experimentResourceClient.generateExperimentList();

            experiments.forEach(
                    expectedExperiment -> experimentResourceClient.create(expectedExperiment, apiKey, workspaceName));

            var page = 1;
            var pageSize = experiments.size();

            try (var actualResponse = client.target(getExperimentsPath())
                    .queryParam("page", page)
                    .queryParam("size", pageSize)
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, apiKey)
                    .header(WORKSPACE_HEADER, workspaceName)
                    .get()) {
                var actualPage = actualResponse.readEntity(ExperimentPage.class);
                var actualExperiments = actualPage.content();

                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_OK);

                assertThat(actualPage.page()).isEqualTo(page);
                assertThat(actualPage.size()).isEqualTo(pageSize);
                assertThat(actualPage.total()).isEqualTo(pageSize);

                assertThat(actualExperiments).hasSize(pageSize);
            }
        }

        @Test
        @DisplayName("when filtering by project_id, then return only experiments with traces in that project")
        void findByProjectId() {
            var workspaceName = UUID.randomUUID().toString();
            var workspaceId = UUID.randomUUID().toString();
            var apiKey = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            // Create two projects
            var project1 = podamFactory.manufacturePojo(Project.class);
            var project1Id = projectResourceClient.createProject(project1, apiKey, workspaceName);

            var project2 = podamFactory.manufacturePojo(Project.class);
            var project2Id = projectResourceClient.createProject(project2, apiKey, workspaceName);

            // Create a dataset for the experiments
            var dataset = buildDataset();
            datasetResourceClient.createDataset(dataset, apiKey, workspaceName);

            // Create two experiments
            var experiment1 = experimentResourceClient.createPartialExperiment()
                    .datasetId(dataset.id())
                    .build();
            var experiment1Id = experimentResourceClient.create(experiment1, apiKey, workspaceName);

            var experiment2 = experimentResourceClient.createPartialExperiment()
                    .datasetId(dataset.id())
                    .build();
            var experiment2Id = experimentResourceClient.create(experiment2, apiKey, workspaceName);

            // Create traces linked to different projects using projectName (not projectId)
            // The backend resolves projectName to projectId
            var trace1 = podamFactory.manufacturePojo(Trace.class).toBuilder()
                    .projectName(project1.name())
                    .build();
            var trace2 = podamFactory.manufacturePojo(Trace.class).toBuilder()
                    .projectName(project2.name())
                    .build();

            traceResourceClient.batchCreateTraces(List.of(trace1, trace2), apiKey, workspaceName);

            // Create experiment items linking experiments to traces
            var experimentItem1 = podamFactory.manufacturePojo(ExperimentItem.class).toBuilder()
                    .experimentId(experiment1Id)
                    .traceId(trace1.id())
                    .build();
            var experimentItem2 = podamFactory.manufacturePojo(ExperimentItem.class).toBuilder()
                    .experimentId(experiment2Id)
                    .traceId(trace2.id())
                    .build();

            createAndAssert(new ExperimentItemsBatch(Set.of(experimentItem1, experimentItem2)), apiKey, workspaceName);

            // Filter by project1 - should only return experiment1
            var response1 = experimentResourceClient.findExperiments(
                    1, 10, null, null, Set.of(ExperimentType.REGULAR), null,
                    false, null, null, false, null, project1Id, false, apiKey, workspaceName, HttpStatus.SC_OK);

            assertThat(response1.content()).hasSize(1);
            assertThat(response1.content().get(0).id()).isEqualTo(experiment1Id);

            // Filter by project2 - should only return experiment2
            var response2 = experimentResourceClient.findExperiments(
                    1, 10, null, null, Set.of(ExperimentType.REGULAR), null,
                    false, null, null, false, null, project2Id, false, apiKey, workspaceName, HttpStatus.SC_OK);

            assertThat(response2.content()).hasSize(1);
            assertThat(response2.content().get(0).id()).isEqualTo(experiment2Id);

            // No project filter - should return both experiments
            var responseAll = experimentResourceClient.findExperiments(
                    1, 10, null, null, Set.of(ExperimentType.REGULAR), null,
                    false, null, null, false, null, null, false, apiKey, workspaceName, HttpStatus.SC_OK);

            assertThat(responseAll.content()).hasSize(2);
        }

        @Test
        @DisplayName("when getting experiments with project, then projectName is returned")
        void getExperiments_whenExperimentHasProject_thenProjectNameReturned() {
            var workspaceName = UUID.randomUUID().toString();
            var workspaceId = UUID.randomUUID().toString();
            var apiKey = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            // Create a project
            var project = podamFactory.manufacturePojo(Project.class);
            var projectId = projectResourceClient.createProject(project, apiKey, workspaceName);

            // Create a dataset for the experiment
            var dataset = buildDataset();
            datasetResourceClient.createDataset(dataset, apiKey, workspaceName);

            // Create an experiment
            var experiment = experimentResourceClient.createPartialExperiment()
                    .datasetName(dataset.name())
                    .build();
            var experimentId = experimentResourceClient.create(experiment, apiKey, workspaceName);

            // Create a trace linked to the project
            var trace = podamFactory.manufacturePojo(Trace.class).toBuilder()
                    .projectName(project.name())
                    .build();
            traceResourceClient.batchCreateTraces(List.of(trace), apiKey, workspaceName);

            // Create experiment item linking experiment to trace
            var experimentItem = podamFactory.manufacturePojo(ExperimentItem.class).toBuilder()
                    .experimentId(experimentId)
                    .traceId(trace.id())
                    .build();
            createAndAssert(new ExperimentItemsBatch(Set.of(experimentItem)), apiKey, workspaceName);

            List<BigDecimal> quantities = getQuantities(Stream.of(trace));
            var expectedExperiment = experiment.toBuilder()
                    .id(experimentId)
                    .projectId(projectId)
                    .projectName(project.name())
                    .duration(new PercentageValues(quantities.get(0), quantities.get(1), quantities.get(2)))
                    .build();
            getAndAssert(experimentId, expectedExperiment, workspaceName, apiKey);

            // Also verify when finding experiments
            var response = experimentResourceClient.findExperiments(
                    1, 10, null, null, Set.of(ExperimentType.REGULAR), null,
                    false, null, null, false, null, null, false, apiKey, workspaceName, HttpStatus.SC_OK);

            assertExperiments(dataset.id(), List.of(expectedExperiment), List.of(), Map.of(),
                    response.content());
        }

        @Test
        @DisplayName("when creating experiment with project_id, then project_id is stored directly")
        void createExperimentWithProjectId() {
            var workspaceName = UUID.randomUUID().toString();
            var workspaceId = UUID.randomUUID().toString();
            var apiKey = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            var project = podamFactory.manufacturePojo(Project.class);
            var projectId = projectResourceClient.createProject(project, apiKey, workspaceName);

            var dataset = buildDataset();
            datasetResourceClient.createDataset(dataset, apiKey, workspaceName);

            var experiment = experimentResourceClient.createPartialExperiment()
                    .datasetId(dataset.id())
                    .projectId(projectId)
                    .build();
            var experimentId = experimentResourceClient.create(experiment, apiKey, workspaceName);

            var actual = getAndAssert(experimentId, experiment, workspaceName, apiKey);
            assertThat(actual.projectId()).isEqualTo(projectId);
            assertThat(actual.projectName()).isEqualTo(project.name());
        }

        @Test
        @DisplayName("when creating experiment with project_name, then project_id is resolved from project_name")
        void createExperimentWithProjectName() {
            var workspaceName = UUID.randomUUID().toString();
            var workspaceId = UUID.randomUUID().toString();
            var apiKey = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            var project = podamFactory.manufacturePojo(Project.class);
            var projectId = projectResourceClient.createProject(project, apiKey, workspaceName);

            var dataset = buildDataset();
            datasetResourceClient.createDataset(dataset, apiKey, workspaceName);

            var experiment = experimentResourceClient.createPartialExperiment()
                    .datasetId(dataset.id())
                    .projectName(project.name())
                    .build();
            var experimentId = experimentResourceClient.create(experiment, apiKey, workspaceName);

            var expectedExperiment = experiment.toBuilder()
                    .projectId(projectId)
                    .build();
            getAndAssert(experimentId, expectedExperiment, workspaceName, apiKey);
        }

        @Test
        @DisplayName("when creating experiment with project_name for new project, then project is created and linked")
        void createExperimentWithNewProjectName() {
            var workspaceName = UUID.randomUUID().toString();
            var workspaceId = UUID.randomUUID().toString();
            var apiKey = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            var dataset = buildDataset();
            datasetResourceClient.createDataset(dataset, apiKey, workspaceName);

            var newProjectName = "new-project-" + UUID.randomUUID().toString().substring(0, 8);
            var experiment = experimentResourceClient.createPartialExperiment()
                    .datasetId(dataset.id())
                    .projectName(newProjectName)
                    .build();
            var experimentId = experimentResourceClient.create(experiment, apiKey, workspaceName);

            var createdProject = projectResourceClient.getByName(newProjectName, apiKey, workspaceName);
            var expectedExperiment = experiment.toBuilder()
                    .projectId(createdProject.id())
                    .build();
            getAndAssert(experimentId, expectedExperiment, workspaceName, apiKey);
        }

        @Test
        @DisplayName("when filtering by project_id with direct project_id on experiment, then return matching experiments")
        void findByDirectProjectId() {
            var workspaceName = UUID.randomUUID().toString();
            var workspaceId = UUID.randomUUID().toString();
            var apiKey = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            var project1 = podamFactory.manufacturePojo(Project.class);
            var project1Id = projectResourceClient.createProject(project1, apiKey, workspaceName);

            var project2 = podamFactory.manufacturePojo(Project.class);
            var project2Id = projectResourceClient.createProject(project2, apiKey, workspaceName);

            var dataset = buildDataset();
            datasetResourceClient.createDataset(dataset, apiKey, workspaceName);

            var experiment1 = experimentResourceClient.createPartialExperiment()
                    .datasetId(dataset.id())
                    .projectId(project1Id)
                    .build();
            experimentResourceClient.create(experiment1, apiKey, workspaceName);

            var experiment2 = experimentResourceClient.createPartialExperiment()
                    .datasetId(dataset.id())
                    .projectId(project2Id)
                    .build();
            experimentResourceClient.create(experiment2, apiKey, workspaceName);

            // Filter by project1 - should only return experiment1
            var response1 = experimentResourceClient.findExperiments(
                    1, 10, null, null, Set.of(ExperimentType.REGULAR), null,
                    false, null, null, false, null, project1Id, false, apiKey, workspaceName, HttpStatus.SC_OK);

            assertExperiments(null, List.of(experiment1), List.of(experiment2), null, response1.content());

            // Filter by project2 - should only return experiment2
            var response2 = experimentResourceClient.findExperiments(
                    1, 10, null, null, Set.of(ExperimentType.REGULAR), null,
                    false, null, null, false, null, project2Id, false, apiKey, workspaceName, HttpStatus.SC_OK);

            assertExperiments(null, List.of(experiment2), List.of(experiment1), null, response2.content());

            // No project filter - should return both experiments
            var responseAll = experimentResourceClient.findExperiments(
                    1, 10, null, null, Set.of(ExperimentType.REGULAR), null,
                    false, null, null, false, null, null, false, apiKey, workspaceName, HttpStatus.SC_OK);

            assertExperiments(null, List.of(experiment2, experiment1), List.of(), null, responseAll.content());
        }

        @Test
        void findAllAndCalculateFeedbackAvg() {
            var workspaceName = UUID.randomUUID().toString();
            var apiKey = UUID.randomUUID().toString();
            var workspaceId = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            var experiments = experimentResourceClient.generateExperimentList().stream()
                    .map(experiment -> experiment.toBuilder()
                            .feedbackScores(null)
                            .build())
                    .toList();

            experiments.forEach(
                    expectedExperiment -> experimentResourceClient.create(expectedExperiment, apiKey, workspaceName));

            var noScoreExperiment = generateExperiment();

            experimentResourceClient.create(noScoreExperiment, apiKey, workspaceName);

            var noItemExperiment = generateExperiment();

            experimentResourceClient.create(noItemExperiment, apiKey, workspaceName);

            // Creating three traces with input, output and scores
            var trace1 = podamFactory.manufacturePojo(Trace.class);

            var trace2 = podamFactory.manufacturePojo(Trace.class);

            var trace3 = podamFactory.manufacturePojo(Trace.class);

            var trace4 = podamFactory.manufacturePojo(Trace.class);

            var trace5 = podamFactory.manufacturePojo(Trace.class);

            var trace6 = podamFactory.manufacturePojo(Trace.class);

            var traces = List.of(trace1, trace2, trace3, trace4, trace5);

            traceResourceClient.batchCreateTraces(traces, apiKey, workspaceName);

            // Creating 5 scores peach each of the three traces above
            var scoreForTrace1 = makeTraceScores(trace1);

            var scoreForTrace2 = makeTraceScores(trace2);

            var scoreForTrace3 = makeTraceScores(trace3);

            var scoreForTrace4 = copyScoresFrom(scoreForTrace1, trace4);

            var scoreForTrace5 = copyScoresFrom(scoreForTrace2, trace5);

            var traceIdToScoresMap = Stream
                    .of(scoreForTrace1.stream(), scoreForTrace2.stream(), scoreForTrace3.stream(),
                            scoreForTrace4.stream(), scoreForTrace5.stream())
                    .flatMap(Function.identity())
                    .collect(groupingBy(FeedbackScoreItem::id));

            // When storing the scores in batch, adding some more unrelated random ones
            var feedbackScoreBatch = podamFactory.manufacturePojo(FeedbackScoreBatch.class);
            feedbackScoreBatch = feedbackScoreBatch.toBuilder()
                    .scores(Stream.concat(
                            feedbackScoreBatch.scores().stream(),
                            traceIdToScoresMap.values().stream().flatMap(List::stream))
                            .toList())
                    .build();

            createScoreAndAssert(feedbackScoreBatch, apiKey, workspaceName);

            int totalNumberOfScores = traceIdToScoresMap.size();
            int totalNumberOfScoresPerTrace = totalNumberOfScores / traces.size(); // This will be 3 if traces.size() == 5

            var experimentItems = IntStream.range(0, totalNumberOfScores)
                    .mapToObj(i -> podamFactory.manufacturePojo(ExperimentItem.class).toBuilder()
                            .experimentId(experiments.get(i % totalNumberOfScoresPerTrace).id())
                            .traceId(traces.get(i % traces.size()).id())
                            .feedbackScores(
                                    traceIdToScoresMap.get(traces.get(i % traces.size()).id()).stream()
                                            .map(FeedbackScoreMapper.INSTANCE::toFeedbackScore)
                                            .toList())
                            .build())
                    .toList();

            var noScoreItem = podamFactory.manufacturePojo(ExperimentItem.class).toBuilder()
                    .experimentId(noScoreExperiment.id())
                    .traceId(trace6.id())
                    .feedbackScores(null)
                    .build();

            createAndAssert(new ExperimentItemsBatch(Set.of(noScoreItem)), apiKey, workspaceName);

            var experimentItemsBatch = addRandomExperiments(experimentItems);

            createAndAssert(experimentItemsBatch, apiKey, workspaceName);

            Map<UUID, Map<String, BigDecimal>> expectedScoresPerExperiment = getExpectedScoresPerExperiment(experiments,
                    experimentItems);

            // Add comments to trace
            List<Comment> comments = IntStream.range(0, 5)
                    .mapToObj(i -> traceResourceClient.generateAndCreateComment(
                            trace1.id(), apiKey, workspaceName, HttpStatus.SC_CREATED))
                    .toList();

            Set<UUID> expectedExperimentIdsWithComments = getExpectedExperimentIdsWithComments(experiments,
                    experimentItems, trace1.id());

            var page = 1;
            var pageSize = experiments.size() + 2; // +2 for the noScoreExperiment and noItemExperiment

            try (var actualResponse = client.target(getExperimentsPath())
                    .queryParam("page", page)
                    .queryParam("size", pageSize)
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, apiKey)
                    .header(WORKSPACE_HEADER, workspaceName)
                    .get()) {

                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_OK);
                var actualPage = actualResponse.readEntity(ExperimentPage.class);
                var actualExperiments = actualPage.content();

                assertThat(actualPage.page()).isEqualTo(page);
                assertThat(actualPage.size()).isEqualTo(pageSize);
                assertThat(actualPage.total()).isEqualTo(pageSize);
                assertThat(actualExperiments).hasSize(pageSize);

                for (Experiment experiment : actualExperiments) {
                    var expectedScores = expectedScoresPerExperiment.get(experiment.id());
                    var actualScores = getScoresMap(experiment);

                    assertThat(actualScores)
                            .usingRecursiveComparison(RecursiveComparisonConfiguration.builder()
                                    .withComparatorForType(StatsUtils::bigDecimalComparator,
                                            BigDecimal.class)
                                    .build())
                            .isEqualTo(expectedScores);

                    var expectedComments = expectedExperimentIdsWithComments.contains(experiment.id())
                            ? comments
                            : null;

                    CommentAssertionUtils.assertComments(expectedComments, experiment.comments());
                }
            }
        }

        @Test
        void findAllAndTraceDeleted() {
            var workspaceName = UUID.randomUUID().toString();
            var apiKey = UUID.randomUUID().toString();
            var workspaceId = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            var expectedExperiment = experimentResourceClient.createPartialExperiment()
                    .feedbackScores(null)
                    .build();

            experimentResourceClient.create(expectedExperiment, apiKey, workspaceName);

            // Creating three traces with input, output and scores
            var trace1 = podamFactory.manufacturePojo(Trace.class);

            var trace2 = podamFactory.manufacturePojo(Trace.class);

            var trace3 = podamFactory.manufacturePojo(Trace.class);

            var trace4 = podamFactory.manufacturePojo(Trace.class);

            var trace5 = podamFactory.manufacturePojo(Trace.class);

            var trace6 = podamFactory.manufacturePojo(Trace.class);

            var traces = List.of(trace1, trace2, trace3, trace4, trace5, trace6);

            traceResourceClient.batchCreateTraces(traces, apiKey, workspaceName);

            // Creating 5 scores peach each of the three traces above
            var scoreForTrace1 = makeTraceScores(trace1);

            var scoreForTrace2 = makeTraceScores(trace2);

            var scoreForTrace3 = makeTraceScores(trace3);

            var scoreForTrace4 = copyScoresFrom(scoreForTrace1, trace4);

            var scoreForTrace5 = copyScoresFrom(scoreForTrace2, trace5);

            var scoreForTrace6 = copyScoresFrom(scoreForTrace1, trace6);

            var traceIdToScoresMap = Stream
                    .of(scoreForTrace1.stream(), scoreForTrace2.stream(), scoreForTrace3.stream(),
                            scoreForTrace4.stream(), scoreForTrace5.stream(), scoreForTrace6.stream())
                    .flatMap(Function.identity())
                    .collect(groupingBy(FeedbackScoreItem::id));

            // When storing the scores in batch, adding some more unrelated random ones
            var feedbackScoreBatch = podamFactory.manufacturePojo(FeedbackScoreBatch.class);
            feedbackScoreBatch = feedbackScoreBatch.toBuilder()
                    .scores(Stream.concat(
                            feedbackScoreBatch.scores().stream(),
                            traceIdToScoresMap.values().stream().flatMap(List::stream))
                            .toList())
                    .build();

            createScoreAndAssert(feedbackScoreBatch, apiKey, workspaceName);

            int totalNumberOfScores = traceIdToScoresMap.size();

            var experimentItems = IntStream.range(0, totalNumberOfScores)
                    .mapToObj(i -> podamFactory.manufacturePojo(ExperimentItem.class).toBuilder()
                            .experimentId(expectedExperiment.id())
                            .traceId(traces.get(i % traces.size()).id())
                            .feedbackScores(
                                    traceIdToScoresMap.get(traces.get(i % traces.size()).id()).stream()
                                            .map(FeedbackScoreMapper.INSTANCE::toFeedbackScore)
                                            .toList())
                            .build())
                    .toList();

            var experimentItemsBatch = addRandomExperiments(experimentItems);

            createAndAssert(experimentItemsBatch, apiKey, workspaceName);

            deleteTrace(trace6.id(), apiKey, workspaceName);

            // Since we mock the EventBus, we need to manually trigger the deletion of the trace items
            ArgumentCaptor<TracesDeleted> experimentCaptor = ArgumentCaptor.forClass(TracesDeleted.class);
            Mockito.verify(defaultEventBus).post(experimentCaptor.capture());
            assertThat(experimentCaptor.getValue().traceIds()).isEqualTo(Set.of(trace6.id()));
            assertThat(experimentCaptor.getValue().workspaceId()).isEqualTo(workspaceId);

            // Replay the captured event rather than rebuilding it: a hand-assembled copy silently drifts from what
            // production actually posts, which is how this lost the project id the real event has always carried.
            traceDeletedListener.onTracesDeleted(experimentCaptor.getValue());

            List<ExperimentItem> experimentExpected = experimentItems
                    .stream()
                    .filter(item -> !item.traceId().equals(trace6.id()))
                    .toList();

            Map<UUID, Map<String, BigDecimal>> expectedScoresPerExperiment = getExpectedScoresPerExperiment(
                    List.of(expectedExperiment), experimentExpected);

            var page = 1;
            var pageSize = 1;

            try (var actualResponse = client.target(getExperimentsPath())
                    .queryParam("page", page)
                    .queryParam("size", pageSize)
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, apiKey)
                    .header(WORKSPACE_HEADER, workspaceName)
                    .get()) {

                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_OK);
                var actualPage = actualResponse.readEntity(ExperimentPage.class);
                var actualExperiments = actualPage.content();

                assertThat(actualPage.page()).isEqualTo(page);
                assertThat(actualPage.size()).isEqualTo(pageSize);
                assertThat(actualPage.total()).isEqualTo(pageSize);
                assertThat(actualExperiments).hasSize(pageSize);

                for (Experiment experiment : actualExperiments) {
                    var expectedScores = expectedScoresPerExperiment.get(experiment.id());
                    var actualScores = getScoresMap(experiment);

                    assertThat(actualScores)
                            .usingRecursiveComparison(RecursiveComparisonConfiguration.builder()
                                    .withComparatorForType(StatsUtils::bigDecimalComparator, BigDecimal.class)
                                    .build())
                            .isEqualTo(expectedScores);
                }
            }
        }

        @Test
        @DisplayName("when searching by dataset deleted when there is none, then return empty page")
        void find__whenSearchingByDatasetDeletedWhenThereIsNone__thenReturnEmptyPage() {
            var workspaceName = UUID.randomUUID().toString();
            var workspaceId = UUID.randomUUID().toString();
            var apiKey = UUID.randomUUID().toString();
            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            var datasets = getDatasets();
            datasets.forEach(dataset -> {
                datasetResourceClient.createDataset(dataset, apiKey, workspaceName);

                experimentResourceClient.create(experimentResourceClient.createPartialExperiment()
                        .datasetName(dataset.name())
                        .build(), apiKey, workspaceName);
            });

            findAndAssert(workspaceName, 1, 10, null, null, List.of(), 0, List.of(), apiKey, true, Map.of(), null);
        }

        @Test
        void find__whenSearchingByDatasetDeletedAndResultHavingExperiments__thenReturnPage() {
            var workspaceName = "workspace-" + UUID.randomUUID();
            var workspaceId = UUID.randomUUID().toString();
            var apiKey = "apiKey-" + UUID.randomUUID();
            mockTargetWorkspace(apiKey, workspaceName, workspaceId);
            var datasets = new CopyOnWriteArrayList<Dataset>();
            var experiments = new CopyOnWriteArrayList<Experiment>();
            var experimentCount = 11;
            IntStream.range(0, experimentCount)
                    .parallel()
                    .forEach(i -> {
                        var dataset = buildDataset();
                        datasetResourceClient.createDataset(dataset, apiKey, workspaceName);
                        datasets.add(dataset);
                        var experimentId = experimentResourceClient.create(
                                experimentResourceClient.createPartialExperiment().datasetName(dataset.name()).build(),
                                apiKey,
                                workspaceName);
                        experiments.add(getExperiment(experimentId, workspaceName, apiKey).toBuilder()
                                .datasetName(null)
                                .build());
                    });

            datasetResourceClient.deleteDatasets(datasets, apiKey, workspaceName);

            experiments.sort(Comparator.comparing(Experiment::id).reversed());
            findAndAssert(
                    workspaceName,
                    1,
                    experimentCount,
                    null,
                    null,
                    experiments,
                    experimentCount,
                    List.of(),
                    apiKey,
                    true,
                    Map.of(),
                    null);
        }

        @Test
        void find__whenSearchingByDatasetDeletedHavingFeedbackScoresAndResultHavingDatasets__thenReturnPage() {
            var workspaceName = "workspace-" + UUID.randomUUID();
            var workspaceId = UUID.randomUUID().toString();
            var apiKey = "apiKey-" + UUID.randomUUID();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            var project = podamFactory.manufacturePojo(Project.class);
            var projectId = projectResourceClient.createProject(project, apiKey, workspaceName);

            var experimentCount = 11;
            var expectedMatchCount = 5;
            var unexpectedDatasetCount = experimentCount - expectedMatchCount;

            IntStream.range(0, unexpectedDatasetCount)
                    .parallel()
                    .forEach(i -> {
                        var dataset = buildDataset();
                        datasetResourceClient.createDataset(dataset, apiKey, workspaceName);
                        createAndAssert(
                                experimentResourceClient.createPartialExperiment().datasetName(dataset.name()).build(),
                                apiKey,
                                workspaceName);
                    });
            var datasets = new CopyOnWriteArrayList<Dataset>();
            var experiments = new CopyOnWriteArrayList<Experiment>();
            IntStream.range(0, expectedMatchCount)
                    .parallel()
                    .forEach(experiment -> {
                        var dataset = buildDataset();
                        datasetResourceClient.createDataset(dataset, apiKey, workspaceName);
                        datasets.add(dataset);
                        var expectedExperiment = createExperimentWithFeedbackScores(
                                apiKey, workspaceName, dataset.name(), project.name(), projectId);
                        experiments.add(expectedExperiment);
                    });

            datasetResourceClient.deleteDatasets(datasets, apiKey, workspaceName);

            experiments.sort(Comparator.comparing(Experiment::id).reversed());
            var expectedScoresPerExperiment = experiments.stream()
                    .collect(toMap(Experiment::id, experiment -> experiment.feedbackScores().stream()
                            .collect(toMap(FeedbackScoreAverage::name, FeedbackScoreAverage::value))));
            findAndAssert(
                    workspaceName,
                    1,
                    expectedMatchCount,
                    null,
                    null,
                    experiments,
                    expectedMatchCount,
                    List.of(),
                    apiKey,
                    true,
                    expectedScoresPerExperiment,
                    null);
        }

        @Test
        void find__whenExperimentsHaveSpanData__thenReturnPage() {
            var workspaceName = UUID.randomUUID().toString();
            var workspaceId = UUID.randomUUID().toString();
            var apiKey = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            var project = podamFactory.manufacturePojo(Project.class);
            var projectId = projectResourceClient.createProject(project, apiKey, workspaceName);

            var dataset = buildDataset();
            datasetResourceClient.createDataset(dataset, apiKey, workspaceName);

            var experiment = experimentResourceClient.createPartialExperiment()
                    .datasetName(dataset.name())
                    .usage(null)
                    .build();

            experimentResourceClient.create(experiment, apiKey, workspaceName);

            List<Span> spans = new ArrayList<>();
            List<Trace> traces = new ArrayList<>();

            IntStream.range(0, 5).forEach(i -> {
                var trace = podamFactory.manufacturePojo(Trace.class).toBuilder()
                        .projectName(project.name())
                        .build();
                traceResourceClient.createTrace(trace, apiKey, workspaceName);

                var span = podamFactory.manufacturePojo(Span.class).toBuilder()
                        .traceId(trace.id())
                        .projectName(trace.projectName())
                        .type(SpanType.llm)
                        .totalEstimatedCost(BigDecimal.valueOf(PodamUtils.getIntegerInRange(0, 10)))
                        .build();

                spanResourceClient.createSpan(span, apiKey, workspaceName);

                var experimentItem = podamFactory.manufacturePojo(ExperimentItem.class).toBuilder()
                        .experimentId(experiment.id())
                        .usage(null)
                        .traceId(trace.id())
                        .feedbackScores(null)
                        .build();

                experimentResourceClient.createExperimentItem(Set.of(experimentItem), apiKey, workspaceName);

                traces.add(trace);
                spans.add(span);
            });

            List<BigDecimal> quantiles = getQuantities(traces.stream());

            var expectedExperiment = experiment.toBuilder()
                    .projectId(projectId)
                    .duration(new PercentageValues(quantiles.get(0), quantiles.get(1), quantiles.get(2)))
                    .totalEstimatedCost(getTotalEstimatedCost(spans))
                    .totalEstimatedCostAvg(getTotalEstimatedCostAvg(spans))
                    .usage(getUsage(spans))
                    .build();

            findAndAssert(workspaceName, 1, 1, null, null, List.of(expectedExperiment), 1,
                    List.of(), apiKey, false, Map.of(), null);
        }

        @Test
        void find__whenSpanParentSpanIdChangedAcrossVersions__thenCountsSpanCostOnce() {
            var workspaceName = UUID.randomUUID().toString();
            var workspaceId = UUID.randomUUID().toString();
            var apiKey = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            var project = podamFactory.manufacturePojo(Project.class);
            var projectId = projectResourceClient.createProject(project, apiKey, workspaceName);

            var dataset = buildDataset();
            datasetResourceClient.createDataset(dataset, apiKey, workspaceName);

            var experiment = experimentResourceClient.createPartialExperiment()
                    .datasetName(dataset.name())
                    .usage(null)
                    .build();

            experimentResourceClient.create(experiment, apiKey, workspaceName);

            var trace = podamFactory.manufacturePojo(Trace.class).toBuilder()
                    .projectName(project.name())
                    .build();
            traceResourceClient.createTrace(trace, apiKey, workspaceName);

            var cost = BigDecimal.valueOf(PodamUtils.getIntegerInRange(1, 10));
            var usage = Map.of("completion_tokens", 100, "prompt_tokens", 200, "total_tokens", 300);
            var spanId = GENERATOR.generate();

            // Patch-before-post stores an empty parent_span_id, then the post supplies a real one. The upsert's
            // parent guard only fires when the stored parent is already non-empty, so this writes a second physical
            // row that differs only by parent_span_id — a column in the live sorting key, so the two never merge.
            var spanUpdate = podamFactory.manufacturePojo(SpanUpdate.class).toBuilder()
                    .projectId(null)
                    .projectName(project.name())
                    .traceId(trace.id())
                    .parentSpanId(null)
                    .totalEstimatedCost(cost)
                    .usage(usage)
                    .build();
            spanResourceClient.updateSpan(spanId, spanUpdate, apiKey, workspaceName);

            var span = podamFactory.manufacturePojo(Span.class).toBuilder()
                    .id(spanId)
                    .traceId(trace.id())
                    .projectName(project.name())
                    .parentSpanId(GENERATOR.generate())
                    .type(SpanType.llm)
                    .totalEstimatedCost(cost)
                    .usage(usage)
                    .feedbackScores(null)
                    .build();
            spanResourceClient.createSpan(span, apiKey, workspaceName);

            var experimentItem = podamFactory.manufacturePojo(ExperimentItem.class).toBuilder()
                    .experimentId(experiment.id())
                    .usage(null)
                    .traceId(trace.id())
                    .feedbackScores(null)
                    .build();
            experimentResourceClient.createExperimentItem(Set.of(experimentItem), apiKey, workspaceName);

            List<BigDecimal> quantiles = getQuantities(Stream.of(trace));

            // The span must be rolled up once, not once per distinct parent_span_id it has been written with.
            var expectedExperiment = experiment.toBuilder()
                    .projectId(projectId)
                    .duration(new PercentageValues(quantiles.get(0), quantiles.get(1), quantiles.get(2)))
                    .totalEstimatedCost(getTotalEstimatedCost(List.of(span)))
                    .totalEstimatedCostAvg(getTotalEstimatedCostAvg(List.of(span)))
                    .usage(getUsage(List.of(span)))
                    .build();

            findAndAssert(workspaceName, 1, 1, null, null, List.of(expectedExperiment), 1,
                    List.of(), apiKey, false, Map.of(), null);
        }

        @ParameterizedTest
        @ValueSource(booleans = {true, false})
        void find__whenDatasetDeleted__shouldReturnNullDatasetIdAndName(boolean datasetDeleted) {
            var workspaceName = UUID.randomUUID().toString();
            var workspaceId = UUID.randomUUID().toString();
            var apiKey = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            var dataset = buildDataset();
            datasetResourceClient.createDataset(dataset, apiKey, workspaceName);
            var experiment = experimentResourceClient.createPartialExperiment()
                    .datasetName(dataset.name())
                    .build();
            var expectedExperimentId = experimentResourceClient.create(experiment, apiKey, workspaceName);
            var expectedExperiment = experiment.toBuilder()
                    .datasetName(null)
                    .datasetId(null)
                    .build();
            datasetResourceClient.deleteDatasets(List.of(dataset), apiKey, workspaceName);

            getAndAssert(expectedExperimentId, expectedExperiment, workspaceName, apiKey);

            findAndAssert(workspaceName, 1, 1, null, null, List.of(expectedExperiment),
                    1, List.of(), apiKey, datasetDeleted, Map.of(), null);
        }

        @ParameterizedTest
        @MethodSource
        @DisplayName("when searching by prompt id and result having {} experiments, then return page")
        void find__whenSearchingByPromptIdAndResultHavingXExperiments__thenReturnPage(int experimentCount,
                int expectedMatchCount) {

            var workspaceName = UUID.randomUUID().toString();
            var workspaceId = UUID.randomUUID().toString();
            var apiKey = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            var dataset = initDataset(experimentCount, expectedMatchCount, apiKey, workspaceName);

            var prompt = buildPrompt();

            PromptVersion promptVersion = promptResourceClient.createPromptVersion(prompt, apiKey, workspaceName);

            List<Experiment> expectedExperiments = IntStream.range(0, expectedMatchCount)
                    .parallel()
                    .mapToObj(i -> {
                        PromptVersionLink versionLink = buildVersionLink(promptVersion, prompt.name());
                        var experiment = experimentResourceClient.createPartialExperiment()
                                .datasetName(dataset.name())
                                .promptVersion(versionLink)
                                .promptVersions(List.of(versionLink))
                                .feedbackScores(null)
                                .build();

                        experimentResourceClient.create(experiment, apiKey, workspaceName);

                        return getExperiment(experiment.id(), workspaceName, apiKey);
                    })
                    .sorted(Comparator.comparing(Experiment::id).reversed())
                    .toList();

            findAndAssert(workspaceName, 1, expectedExperiments.size(), null, null, expectedExperiments,
                    expectedExperiments.size(), List.of(), apiKey, false, Map.of(), promptVersion.promptId());
        }

        @ParameterizedTest
        @MethodSource("find__whenSearchingByPromptIdAndResultHavingXExperiments__thenReturnPage")
        @DisplayName("when searching by prompt id using new prompt version field and result having {} experiments, then return page")
        void find__whenSearchingByPromptIdUsingNewPromptVersionFieldAndResultHavingXExperiments__thenReturnPage(
                int experimentCount,
                int expectedMatchCount) {

            var workspaceName = UUID.randomUUID().toString();
            var workspaceId = UUID.randomUUID().toString();
            var apiKey = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            var dataset = initDataset(experimentCount, expectedMatchCount, apiKey, workspaceName);

            var prompt = buildPrompt();
            var prompt2 = buildPrompt();

            PromptVersion promptVersion = promptResourceClient.createPromptVersion(prompt, apiKey, workspaceName);
            PromptVersion promptVersion2 = promptResourceClient.createPromptVersion(prompt2, apiKey, workspaceName);

            List<Experiment> expectedExperiments = IntStream.range(0, expectedMatchCount)
                    .parallel()
                    .mapToObj(i -> {
                        PromptVersionLink versionLink = buildVersionLink(promptVersion, prompt.name());
                        PromptVersionLink versionLink2 = buildVersionLink(promptVersion2, prompt2.name());

                        var experiment = experimentResourceClient.createPartialExperiment()
                                .datasetName(dataset.name())
                                .promptVersion(versionLink)
                                .promptVersions(List.of(versionLink, versionLink2))
                                .feedbackScores(null)
                                .build();

                        experimentResourceClient.create(experiment, apiKey, workspaceName);

                        return getExperiment(experiment.id(), workspaceName, apiKey);
                    })
                    .sorted(Comparator.comparing(Experiment::id).reversed())
                    .toList();

            findAndAssert(workspaceName, 1, expectedExperiments.size(), null, null, expectedExperiments,
                    expectedExperiments.size(), List.of(), apiKey, false, Map.of(), promptVersion.promptId());

            findAndAssert(workspaceName, 1, expectedExperiments.size(), null, null, expectedExperiments,
                    expectedExperiments.size(), List.of(), apiKey, false, Map.of(), promptVersion2.promptId());
        }

        Stream<Arguments> find__whenSearchingByPromptIdAndResultHavingXExperiments__thenReturnPage() {
            return Stream.of(
                    arguments(10, 0),
                    arguments(10, 5));
        }

        /** Created once: the sorting cases only read it. */
        private final Supplier<SortingData> sortingData = Suppliers.memoize(this::createSortingData);

        private record SortingData(String workspaceName, String apiKey, List<Experiment> experiments) {
        }

        private SortingData createSortingData() {
            var workspaceName = UUID.randomUUID().toString();
            var workspaceId = UUID.randomUUID().toString();
            var apiKey = UUID.randomUUID().toString();
            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            var project = podamFactory.manufacturePojo(Project.class);
            var projectId = projectResourceClient.createProject(project, apiKey, workspaceName);

            var scoreForTrace = PodamFactoryUtils.manufacturePojoList(podamFactory,
                    FeedbackScoreBatchItem.class);
            var experiments = IntStream.range(0, 5)
                    .mapToObj(i -> experimentResourceClient.createPartialExperiment()
                            .lastUpdatedBy(USER)
                            .createdBy(USER)
                            .build())
                    .map(experiment -> generateFullExperiment(apiKey, workspaceName, experiment, scoreForTrace,
                            project.name(), projectId))
                    .toList();

            return new SortingData(workspaceName, apiKey, experiments);
        }

        @ParameterizedTest
        @MethodSource("com.comet.opik.api.resources.v1.priv.ExperimentsResourceTest#experimentSortingFields")
        @DisplayName("when sorting by field and direction, then return page")
        void whenSortingByFieldAndDirection__thenReturnPage(
                Comparator<Experiment> comparator, SortingField sortingField) {
            var data = sortingData.get();

            var expectedExperiments = data.experiments()
                    .stream()
                    .sorted(comparator)
                    .toList();
            var expectedScores = expectedExperiments
                    .stream()
                    .map(experiment -> Map.entry(experiment.id(), experiment.feedbackScores()
                            .stream()
                            .collect(toMap(FeedbackScoreAverage::name, FeedbackScoreAverage::value))))
                    .collect(toMap(Map.Entry::getKey, Map.Entry::getValue));
            findAndAssert(data.workspaceName(), 1, expectedExperiments.size(), null, null, expectedExperiments,
                    expectedExperiments.size(), List.of(), data.apiKey(), false, expectedScores, null,
                    List.of(sortingField),
                    null, null, null);
        }

        @ParameterizedTest
        @EnumSource(Direction.class)
        @DisplayName("when sorting by feedback scores, then return page")
        void whenSortingByFeedbackScores__thenReturnPage(Direction direction) {
            var workspaceName = UUID.randomUUID().toString();
            var workspaceId = UUID.randomUUID().toString();
            var apiKey = UUID.randomUUID().toString();
            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            var project = podamFactory.manufacturePojo(Project.class);
            var projectId = projectResourceClient.createProject(project, apiKey, workspaceName);

            var scoreForTrace = PodamFactoryUtils.manufacturePojoList(podamFactory,
                    FeedbackScoreBatchItem.class);
            var experiments = IntStream.range(0, 5)
                    .mapToObj(i -> experimentResourceClient.createPartialExperiment()
                            .lastUpdatedBy(USER)
                            .createdBy(USER)
                            .build())
                    .map(experiment -> generateFullExperiment(apiKey, workspaceName, experiment, scoreForTrace,
                            project.name(), projectId))
                    .toList();

            var sortingField = new SortingField(
                    "feedback_scores.%s".formatted(scoreForTrace.getFirst().name()),
                    direction);

            Comparator<Experiment> comparing = Comparator.comparing(
                    (Experiment experiment) -> experiment.feedbackScores()
                            .stream()
                            .filter(score -> score.name().equals(scoreForTrace.getFirst().name()))
                            .findFirst()
                            .map(FeedbackScoreAverage::value)
                            .orElse(null),
                    direction == Direction.ASC
                            ? Comparator.nullsFirst(Comparator.naturalOrder())
                            : Comparator.nullsLast(Comparator.reverseOrder()))
                    .thenComparing(Comparator.comparing(Experiment::id).reversed());

            var expectedExperiments = experiments
                    .stream()
                    .sorted(comparing)
                    .toList();

            var expectedScores = expectedExperiments
                    .stream()
                    .map(experiment -> Map.entry(experiment.id(), experiment.feedbackScores()
                            .stream()
                            .collect(toMap(FeedbackScoreAverage::name, FeedbackScoreAverage::value))))
                    .collect(toMap(Map.Entry::getKey, Map.Entry::getValue));

            findAndAssert(workspaceName, 1, expectedExperiments.size(), null, null, expectedExperiments,
                    expectedExperiments.size(), List.of(), apiKey, false, expectedScores, null, List.of(sortingField),
                    null, null, null);
        }

        @ParameterizedTest
        @ValueSource(strings = {"feedback_scores", "feedback_score.dsfsdfd", "feedback_scores."})
        void whenSortingByInvalidFeedbackScoresPattern__thenIgnoreAndReturnPage(String field) {

            var workspaceName = UUID.randomUUID().toString();
            var workspaceId = UUID.randomUUID().toString();
            var apiKey = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            try (Response response = findExperiment(
                    workspaceName,
                    apiKey,
                    1,
                    10,
                    UUID.randomUUID(),
                    null,
                    false,
                    UUID.randomUUID(),
                    List.of(new SortingField(field, Direction.ASC)),
                    null,
                    null,
                    null)) {
                assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_OK);
            }
        }

        @ParameterizedTest
        @EnumSource(Direction.class)
        @DisplayName("when sorting by experiment scores, then return page")
        void whenSortingByExperimentScores__thenReturnPage(Direction direction) {
            var workspaceName = UUID.randomUUID().toString();
            var workspaceId = UUID.randomUUID().toString();
            var apiKey = UUID.randomUUID().toString();
            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            var scoreName = "accuracy";
            var experiments = IntStream.range(0, 5)
                    .mapToObj(i -> {
                        var experiment = experimentResourceClient.createPartialExperiment()
                                .lastUpdatedBy(USER)
                                .createdBy(USER)
                                .build();
                        var experimentId = experimentResourceClient.create(experiment, apiKey, workspaceName);
                        // Set different experiment_scores values for each experiment
                        var scoreValue = new BigDecimal(String.valueOf(0.90 + i * 0.01)); // 0.90, 0.91, 0.92, 0.93, 0.94
                        var experimentScores = List.of(
                                ExperimentScore.builder()
                                        .name(scoreName)
                                        .value(scoreValue)
                                        .build());
                        experimentResourceClient.updateExperiment(experimentId,
                                ExperimentUpdate.builder().experimentScores(experimentScores).build(),
                                apiKey, workspaceName, HttpStatus.SC_NO_CONTENT);
                        return getExperiment(experimentId, workspaceName, apiKey);
                    })
                    .toList();

            var sortingField = new SortingField(
                    "experiment_scores.%s".formatted(scoreName),
                    direction);

            Comparator<Experiment> comparing = Comparator.comparing(
                    (Experiment experiment) -> experiment.experimentScores()
                            .stream()
                            .filter(score -> score.name().equals(scoreName))
                            .findFirst()
                            .map(ExperimentScore::value)
                            .orElse(null),
                    direction == Direction.ASC
                            ? Comparator.nullsFirst(Comparator.naturalOrder())
                            : Comparator.nullsLast(Comparator.reverseOrder()))
                    .thenComparing(Comparator.comparing(Experiment::id).reversed());

            var expectedExperiments = experiments
                    .stream()
                    .sorted(comparing)
                    .toList();

            findAndAssert(workspaceName, 1, expectedExperiments.size(), null, null, expectedExperiments,
                    expectedExperiments.size(), List.of(), apiKey, false, Map.of(), null, List.of(sortingField),
                    null, null, null);
        }

        @ParameterizedTest
        @ValueSource(strings = {"experiment_scores", "experiment_score.invalid", "experiment_scores."})
        @DisplayName("when sorting by experiment scores with invalid field, then ignore and return success")
        void whenSortingByExperimentScoresWithInvalidField_thenIgnoreAndReturnSuccess(String field) {
            var workspaceName = UUID.randomUUID().toString();
            var workspaceId = UUID.randomUUID().toString();
            var apiKey = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            try (Response response = findExperiment(
                    workspaceName,
                    apiKey,
                    1,
                    10,
                    UUID.randomUUID(),
                    null,
                    false,
                    UUID.randomUUID(),
                    List.of(new SortingField(field, Direction.ASC)),
                    null,
                    null,
                    null)) {
                assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_OK);
            }
        }

        @Test
        @DisplayName("legacy experiments with unknown status should show up as completed")
        void testUnknownStatusExperimentCanBeRetrieved() {
            var workspaceName = UUID.randomUUID().toString();
            var workspaceId = UUID.randomUUID().toString();
            var apiKey = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            var experiment = experimentResourceClient.createPartialExperiment().build();

            // simulate legacy experiment insertion with 'unknown' status directly in ClickHouse
            Mono<Void> insertResult = clickHouseTemplate.nonTransaction(connection -> {
                String insertSql = """
                        INSERT INTO experiments (
                            id,
                            dataset_id,
                            name,
                            workspace_id,
                            metadata,
                            created_by,
                            last_updated_by,
                            prompt_version_id,
                            prompt_id,
                            prompt_versions,
                            type,
                            optimization_id,
                            status
                        ) VALUES (
                            :id, :dataset_id, :name, :workspace_id, :metadata, :created_by, :last_updated_by,
                            :prompt_version_id, :prompt_id, :prompt_versions, :type, :optimization_id, 'unknown'
                        )
                        """;

                Statement statement = connection.createStatement(insertSql)
                        .bind("id", experiment.id())
                        .bind("dataset_id", experiment.datasetId())
                        .bind("name", experiment.name())
                        .bind("workspace_id", workspaceId)
                        .bind("metadata", experiment.metadata().toString())
                        .bind("created_by", USER)
                        .bind("last_updated_by", USER)
                        .bindNull("prompt_version_id", UUID.class)
                        .bindNull("prompt_id", UUID.class)
                        .bind("prompt_versions", new UUID[]{})
                        .bind("type", ExperimentType.REGULAR)
                        .bind("optimization_id", "");

                return Mono.from(statement.execute())
                        .then();
            });

            // Execute the insertion
            StepVerifier.create(insertResult)
                    .verifyComplete();

            var actual = experimentResourceClient.streamExperiments(ExperimentStreamRequest.builder()
                    .limit(5).name(experiment.name()).build(), apiKey, workspaceName);
            assertThat(actual).hasSize(1);
            assertThat(actual.getFirst().status()).isEqualTo(ExperimentStatus.COMPLETED);
        }
    }

    private Prompt buildPrompt() {
        return PromptResourceClient.buildPrompt(podamFactory);
    }

    private Dataset buildDataset() {
        return DatasetResourceClient.buildDataset(podamFactory);
    }

    @Nested
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class GroupExperimentsAggregations {

        /** Created once: the grouping cases only read it. */
        private final Supplier<GroupingData> groupingData = Suppliers.memoize(this::createGroupingData);

        private record GroupingData(String workspaceName, String apiKey, List<Experiment> experiments,
                Map<UUID, List<ExperimentItem>> experimentToItems, Map<UUID, List<Span>> traceToSpans,
                List<Trace> traces, Map<UUID, Project> projects) {
        }

        private GroupingData createGroupingData() {
            var workspaceName = UUID.randomUUID().toString();
            var workspaceId = UUID.randomUUID().toString();
            var apiKey = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            var datasets = getDatasets();
            Random random = new Random();

            List<String> metadatas = List.of("{\"provider\":\"openai\",\"model\":\"gpt-4\"}",
                    "{\"provider\":\"anthropic\",\"model\":\"claude-3\"}",
                    "{\"provider\":\"openai\",\"model\":\"gpt-3.5\"}");

            List<Set<String>> tagsList = List.of(
                    PodamFactoryUtils.manufacturePojoSet(podamFactory, String.class),
                    PodamFactoryUtils.manufacturePojoSet(podamFactory, String.class),
                    PodamFactoryUtils.manufacturePojoSet(podamFactory, String.class));

            // Create projects for PROJECT_ID grouping tests
            // We need to capture the actual IDs assigned by the backend, not the PODAM-generated IDs
            var projects = PodamFactoryUtils.manufacturePojoList(podamFactory, Project.class).stream()
                    .map(project -> {
                        UUID actualId = projectResourceClient.createProject(project, apiKey, workspaceName);
                        return project.toBuilder().id(actualId).build();
                    })
                    .toList();

            Map<UUID, List<ExperimentItem>> experimentToItems = new HashMap<>();
            List<Trace> tracesAll = new ArrayList<>();
            Map<UUID, List<Span>> traceToSpans = new HashMap<>();

            var allExperiments = datasets.stream().flatMap(dataset -> {
                datasetResourceClient.createDataset(dataset, apiKey, workspaceName);

                var prompt = buildPrompt();
                PromptVersion promptVersion = promptResourceClient.createPromptVersion(prompt, apiKey, workspaceName);
                PromptVersionLink versionLink = buildVersionLink(promptVersion, prompt.name());

                // Map to hold the assigned projectId per experiment (set after creation)
                Map<UUID, UUID> experimentProjectIds = new HashMap<>();

                var experiments = experimentResourceClient.generateExperimentList()
                        .stream()
                        .map(experiment -> {
                            var project = projects.get(random.nextInt(projects.size()));
                            experimentProjectIds.put(experiment.id(), project.id());
                            return experiment.toBuilder()
                                    .datasetId(dataset.id())
                                    .datasetName(dataset.name())
                                    .promptVersion(versionLink)
                                    .promptVersions(List.of(versionLink))
                                    .metadata(JsonUtils
                                            .getJsonNodeFromString(metadatas.get(random.nextInt(metadatas.size()))))
                                    .tags(tagsList.get(random.nextInt(tagsList.size())))
                                    .build();
                        })
                        .toList();
                experiments.forEach(experiment -> experimentResourceClient.create(experiment, apiKey, workspaceName));

                // Create traces with different durations and setup spans with cost
                // Link traces to the same project as their experiment
                var traces = IntStream.range(0, 10)
                        .mapToObj(i -> {
                            var experiment = experiments.get(i % experiments.size());
                            var assignedProjectId = experimentProjectIds.get(experiment.id());
                            var project = projects.stream()
                                    .filter(p -> p.id().equals(assignedProjectId))
                                    .findFirst()
                                    .orElseThrow();
                            return createTraceWithDuration(random.nextInt(300)).toBuilder()
                                    .projectName(project.name())
                                    .build();
                        })
                        .toList();
                tracesAll.addAll(traces);
                traceResourceClient.batchCreateTraces(traces, apiKey, workspaceName);

                // Create spans with cost for each trace
                var spans = traces.stream().map(trace -> {
                    var span = createSpanWithCost(trace, BigDecimal.valueOf(random.nextDouble()));
                    traceToSpans.put(trace.id(), List.of(span));
                    return span;
                }).toList();
                spanResourceClient.batchCreateSpans(spans, apiKey, workspaceName);

                // Create feedback scores
                List<List<FeedbackScoreBatchItem>> allScores = traces.stream()
                        .map(trace -> makeTraceScoresWithSpecificValues(trace,
                                List.of(BigDecimal.valueOf(random.nextDouble()),
                                        BigDecimal.valueOf(random.nextDouble()))))
                        .toList();

                var feedbackScoreBatch = podamFactory.manufacturePojo(FeedbackScoreBatch.class)
                        .toBuilder()
                        .scores(allScores.stream().flatMap(List::stream).collect(Collectors.toList()))
                        .build();

                createScoreAndAssert(feedbackScoreBatch, apiKey, workspaceName);

                Set<ExperimentItem> experimentItems = IntStream.range(0, traces.size())
                        .mapToObj(i -> {
                            var experimentId = experiments.get(i % experiments.size()).id();
                            List<ExperimentItem> experimentItemList = experimentToItems.computeIfAbsent(
                                    experimentId, k -> new ArrayList<>());
                            ExperimentItem experimentItem = createExperimentItemWithFeedbackScores(
                                    experimentId,
                                    traces.get(i).id(),
                                    allScores.get(i));
                            experimentItemList.add(experimentItem);
                            return experimentItem;
                        })
                        .collect(Collectors.toSet());

                var experimentItemsBatch = ExperimentItemsBatch.builder()
                        .experimentItems(experimentItems)
                        .build();

                createAndAssert(experimentItemsBatch, apiKey, workspaceName);

                // Return experiments with projectId set for expected grouping
                return experiments.stream()
                        .map(exp -> exp.toBuilder()
                                .projectId(experimentProjectIds.get(exp.id()))
                                .build());
            }).toList();

            var projectMap = projects.stream()
                    .collect(Collectors.toMap(Project::id, Function.identity()));

            return new GroupingData(workspaceName, apiKey, allExperiments, experimentToItems, traceToSpans, tracesAll,
                    projectMap);
        }

        @ParameterizedTest
        @MethodSource
        void findGroupsAggregationsWithFilter__happyFlow(boolean withFilter, List<GroupBy> groups,
                Function<Experiment, ExperimentFilter> filterFunction,
                Function<Experiment, Predicate<Experiment>> predicateFunction) {
            var data = groupingData.get();

            // Call the aggregations endpoint
            var response = experimentResourceClient.findGroupsAggregations(
                    groups,
                    Set.of(ExperimentType.REGULAR),
                    withFilter ? List.of(filterFunction.apply(data.experiments().getFirst())) : null,
                    null,
                    data.apiKey(),
                    data.workspaceName(),
                    200);

            var expectedExperiments = withFilter
                    ? data.experiments().stream()
                            .filter(predicateFunction.apply(data.experiments().getFirst()))
                            .toList()
                    : data.experiments();

            // Build expected response
            var expectedResponse = ExperimentsTestUtils.buildExpectedGroupAggregationsResponse(
                    groups,
                    expectedExperiments,
                    data.experimentToItems(),
                    data.traceToSpans(),
                    data.traces(),
                    data.projects());

            assertThat(response)
                    .usingRecursiveComparison(RecursiveComparisonConfiguration.builder()
                            .withComparatorForType(StatsUtils::bigDecimalComparator, BigDecimal.class)
                            .withIgnoredCollectionOrderInFieldsMatchingRegexes(".*experimentScores")
                            .build())
                    .isEqualTo(expectedResponse);
        }

        private Stream<Arguments> findGroupsAggregationsWithFilter__happyFlow() {
            return Stream.of(
                    Arguments.of(false, List.of(GroupBy.builder().field(DATASET_ID).type(FieldType.STRING).build(),
                            GroupBy.builder().field(METADATA).key("provider").type(FieldType.DICTIONARY).build()),
                            null, null),
                    Arguments.of(true, List.of(GroupBy.builder().field(DATASET_ID).type(FieldType.STRING).build(),
                            GroupBy.builder().field(METADATA).key("provider").type(FieldType.DICTIONARY).build()),
                            (Function<Experiment, ExperimentFilter>) experiment -> ExperimentFilter.builder()
                                    .field(ExperimentField.DATASET_ID)
                                    .operator(Operator.EQUAL)
                                    .value(experiment.datasetId().toString())
                                    .build(),
                            (Function<Experiment, Predicate<Experiment>>) experiment -> exp -> exp.datasetId()
                                    .equals(experiment.datasetId())),
                    Arguments.of(true, List.of(GroupBy.builder().field(DATASET_ID).type(FieldType.STRING).build()),
                            (Function<Experiment, ExperimentFilter>) experiment -> ExperimentFilter.builder()
                                    .field(ExperimentField.DATASET_ID)
                                    .operator(Operator.EQUAL)
                                    .value(experiment.datasetId().toString())
                                    .build(),
                            (Function<Experiment, Predicate<Experiment>>) experiment -> exp -> exp.datasetId()
                                    .equals(experiment.datasetId())),
                    Arguments.of(true, List
                            .of(GroupBy.builder().field(METADATA).key("provider").type(FieldType.DICTIONARY).build()),
                            (Function<Experiment, ExperimentFilter>) experiment -> ExperimentFilter.builder()
                                    .field(ExperimentField.PROMPT_IDS)
                                    .operator(Operator.CONTAINS)
                                    .value(experiment.promptVersion().promptId().toString())
                                    .build(),
                            (Function<Experiment, Predicate<Experiment>>) experiment -> exp -> exp.promptVersion()
                                    .equals(experiment.promptVersion())),
                    Arguments.of(true,
                            List.of(GroupBy.builder().field(DATASET_ID).type(FieldType.STRING).build(),
                                    GroupBy.builder().field(METADATA).key("something").type(FieldType.DICTIONARY)
                                            .build()),
                            (Function<Experiment, ExperimentFilter>) experiment -> ExperimentFilter.builder()
                                    .field(ExperimentField.PROMPT_IDS)
                                    .operator(Operator.CONTAINS)
                                    .value(experiment.promptVersion().promptId().toString())
                                    .build(),
                            (Function<Experiment, Predicate<Experiment>>) experiment -> exp -> exp.promptVersion()
                                    .equals(experiment.promptVersion())),
                    // Test grouping by TAGS without filter
                    Arguments.of(false, List.of(GroupBy.builder().field(TAGS).type(FieldType.LIST).build()),
                            null, null),
                    // Test grouping by TAGS with DATASET_ID, no filter
                    Arguments.of(false, List.of(GroupBy.builder().field(DATASET_ID).type(FieldType.STRING).build(),
                            GroupBy.builder().field(TAGS).type(FieldType.LIST).build()),
                            null, null),
                    // Test grouping by TAGS with filter on TAGS using CONTAINS
                    Arguments.of(true, List.of(GroupBy.builder().field(TAGS).type(FieldType.LIST).build()),
                            (Function<Experiment, ExperimentFilter>) experiment -> ExperimentFilter.builder()
                                    .field(ExperimentField.TAGS)
                                    .operator(Operator.CONTAINS)
                                    .value(experiment.tags().iterator().next())
                                    .build(),
                            (Function<Experiment, Predicate<Experiment>>) experiment -> exp -> exp.tags() != null
                                    && exp.tags().contains(experiment.tags().stream().sorted().findFirst().orElse(""))),
                    // Test grouping by DATASET_ID and TAGS with filter on TAGS using CONTAINS
                    Arguments.of(true,
                            List.of(GroupBy.builder().field(DATASET_ID).type(FieldType.STRING).build(),
                                    GroupBy.builder().field(TAGS).type(FieldType.LIST).build()),
                            (Function<Experiment, ExperimentFilter>) experiment -> ExperimentFilter.builder()
                                    .field(ExperimentField.TAGS)
                                    .operator(Operator.CONTAINS)
                                    .value(experiment.tags().iterator().next())
                                    .build(),
                            (Function<Experiment, Predicate<Experiment>>) experiment -> exp -> exp.tags() != null
                                    && exp.tags()
                                            .contains(experiment.tags().stream().sorted().findFirst().orElse(""))),
                    // Test grouping by PROJECT_ID without filter
                    Arguments.of(false, List.of(GroupBy.builder().field(PROJECT_ID).type(FieldType.STRING).build()),
                            null, null),
                    // Test grouping by PROJECT_ID with DATASET_ID, no filter
                    Arguments.of(false, List.of(GroupBy.builder().field(PROJECT_ID).type(FieldType.STRING).build(),
                            GroupBy.builder().field(DATASET_ID).type(FieldType.STRING).build()),
                            null, null));
        }

        @ParameterizedTest
        @MethodSource
        void groupExperimentsAggregationsInvalidGroupingsShouldFail(List<GroupBy> groups) {
            var workspaceName = UUID.randomUUID().toString();
            var workspaceId = UUID.randomUUID().toString();
            var apiKey = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            experimentResourceClient.findGroupsAggregations(
                    groups,
                    Set.of(ExperimentType.REGULAR), null, null, apiKey, workspaceName, 400);
        }

        private Stream<Arguments> groupExperimentsAggregationsInvalidGroupingsShouldFail() {
            return Stream.of(
                    Arguments.of(List.of(GroupBy.builder().field("NOT_SUPPORTED").type(FieldType.STRING).build(),
                            GroupBy.builder().field(METADATA).key("model[0].year").type(FieldType.DICTIONARY).build())),
                    Arguments.of(List.of(GroupBy.builder().field(DATASET_ID).type(FieldType.LIST).build())),
                    Arguments.of(List.of(GroupBy.builder().field(METADATA).type(FieldType.DICTIONARY).build())),
                    Arguments.of(List.of(GroupBy.builder().field(TAGS).type(FieldType.DATE_TIME).build())),
                    // PROJECT_ID with invalid type should fail
                    Arguments.of(List.of(GroupBy.builder().field(PROJECT_ID).type(FieldType.LIST).build())),
                    Arguments.of(List.of(GroupBy.builder().field(PROJECT_ID).type(FieldType.DICTIONARY).build())));
        }

        @Test
        void groupExperimentsAggregationsMissingGroupingsShouldFail() {
            var workspaceName = UUID.randomUUID().toString();
            var workspaceId = UUID.randomUUID().toString();
            var apiKey = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            experimentResourceClient.findGroupsAggregations(
                    null,
                    Set.of(ExperimentType.REGULAR), null, null, apiKey, workspaceName, 400);
        }

        @Test
        @DisplayName("when grouping by tags including experiments with empty tags, then empty tags appear as separate group")
        void groupByTagsIncludingEmptyTags() {
            var workspaceName = UUID.randomUUID().toString();
            var workspaceId = UUID.randomUUID().toString();
            var apiKey = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            // Create experiments: some with tags, some without
            var experimentWithTags1 = generateExperiment().toBuilder()
                    .tags(Set.of("tag1", "tag2"))
                    .build();
            var experimentWithTags2 = generateExperiment().toBuilder()
                    .tags(Set.of("tag1", "tag3"))
                    .build();
            var experimentWithoutTags1 = generateExperiment().toBuilder()
                    .tags(null)
                    .build();
            var experimentWithoutTags2 = generateExperiment().toBuilder()
                    .tags(null)
                    .build();

            experimentResourceClient.create(experimentWithTags1, apiKey, workspaceName);
            experimentResourceClient.create(experimentWithTags2, apiKey, workspaceName);
            experimentResourceClient.create(experimentWithoutTags1, apiKey, workspaceName);
            experimentResourceClient.create(experimentWithoutTags2, apiKey, workspaceName);

            // Group by tags
            var groups = List.of(GroupBy.builder().field(TAGS).type(FieldType.LIST).build());

            var response = experimentResourceClient.findGroupsAggregations(
                    groups,
                    Set.of(ExperimentType.REGULAR),
                    null,
                    null,
                    apiKey,
                    workspaceName,
                    200);

            // Verify response contains groups for each tag and empty string for experiments without tags
            assertThat(response).isNotNull();
            assertThat(response.content()).isNotEmpty();

            // Find the empty tag group
            var emptyTagGroup = response.content().values().stream()
                    .filter(group -> "".equals(group.label()))
                    .findFirst();

            assertThat(emptyTagGroup).isPresent();
            assertThat(emptyTagGroup.get().aggregations().experimentCount()).isEqualTo(2L); // Two experiments without tags

            // Verify tag groups exist
            var tag1Group = response.content().values().stream()
                    .filter(group -> "tag1".equals(group.label()))
                    .findFirst();
            assertThat(tag1Group).isPresent();
            assertThat(tag1Group.get().aggregations().experimentCount()).isEqualTo(2L); // Two experiments have tag1

            var tag2Group = response.content().values().stream()
                    .filter(group -> "tag2".equals(group.label()))
                    .findFirst();
            assertThat(tag2Group).isPresent();
            assertThat(tag2Group.get().aggregations().experimentCount()).isEqualTo(1L); // One experiment has tag2

            var tag3Group = response.content().values().stream()
                    .filter(group -> "tag3".equals(group.label()))
                    .findFirst();
            assertThat(tag3Group).isPresent();
            assertThat(tag3Group.get().aggregations().experimentCount()).isEqualTo(1L); // One experiment has tag3
        }

        private Trace createTraceWithDuration(long durationMillis) {
            var startTime = Instant.now();
            return podamFactory.manufacturePojo(Trace.class).toBuilder()
                    .startTime(startTime)
                    .endTime(startTime.plusMillis(durationMillis))
                    .build();
        }

        private Span createSpanWithCost(Trace trace, BigDecimal cost) {
            return podamFactory.manufacturePojo(Span.class).toBuilder()
                    .traceId(trace.id())
                    .projectName(trace.projectName())
                    .type(SpanType.llm)
                    .totalEstimatedCost(cost)
                    .build();
        }

        private List<FeedbackScoreBatchItem> makeTraceScoresWithSpecificValues(Trace trace, List<BigDecimal> values) {
            var scoreNames = List.of("accuracy", "helpfulness");
            return IntStream.range(0, Math.min(scoreNames.size(), values.size()))
                    .<FeedbackScoreBatchItem>mapToObj(i -> FeedbackScoreBatchItem.builder()
                            .id(trace.id())
                            .projectName(trace.projectName())
                            .name(scoreNames.get(i))
                            .value(values.get(i))
                            .source(ScoreSource.SDK)
                            .build())
                    .collect(toList());
        }

        private ExperimentItem createExperimentItemWithFeedbackScores(UUID experimentId, UUID traceId,
                List<FeedbackScoreBatchItem> scores) {
            return podamFactory.manufacturePojo(ExperimentItem.class).toBuilder()
                    .experimentId(experimentId)
                    .traceId(traceId)
                    .feedbackScores(scores.stream()
                            .map(FeedbackScoreMapper.INSTANCE::toFeedbackScore)
                            .toList())
                    .build();
        }

        @Test
        @DisplayName("when filtering by project_deleted, then return only experiments with deleted projects")
        void groupByProjectDeleted() {
            var workspaceName = UUID.randomUUID().toString();
            var workspaceId = UUID.randomUUID().toString();
            var apiKey = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            // Create a project that will be DELETED
            var projectToDelete = podamFactory.manufacturePojo(Project.class);
            var projectToDeleteId = projectResourceClient.createProject(projectToDelete, apiKey, workspaceName);

            // Create a project that will remain VALID
            var validProject = podamFactory.manufacturePojo(Project.class);
            var validProjectId = projectResourceClient.createProject(validProject, apiKey, workspaceName);

            // Create datasets for experiments
            var dataset1 = buildDataset();
            var dataset2 = buildDataset();
            datasetResourceClient.createDataset(dataset1, apiKey, workspaceName);
            datasetResourceClient.createDataset(dataset2, apiKey, workspaceName);

            // Create experiment 1 with traces linked to project that will be deleted
            var experiment1 = generateExperiment().toBuilder()
                    .datasetId(dataset1.id())
                    .datasetName(dataset1.name())
                    .build();
            var experiment1Id = experimentResourceClient.create(experiment1, apiKey, workspaceName);

            // Create traces with the project that will be deleted
            var trace1 = createTraceWithDuration(100).toBuilder()
                    .projectName(projectToDelete.name())
                    .build();
            var trace2 = createTraceWithDuration(200).toBuilder()
                    .projectName(projectToDelete.name())
                    .build();

            traceResourceClient.batchCreateTraces(List.of(trace1, trace2), apiKey, workspaceName);

            // Create spans with cost for traces
            var span1 = createSpanWithCost(trace1, BigDecimal.valueOf(0.001));
            var span2 = createSpanWithCost(trace2, BigDecimal.valueOf(0.002));
            spanResourceClient.batchCreateSpans(List.of(span1, span2), apiKey, workspaceName);

            // Create feedback scores for traces
            var scores1 = makeTraceScoresWithSpecificValues(trace1,
                    List.of(BigDecimal.valueOf(0.8), BigDecimal.valueOf(0.9)));
            var scores2 = makeTraceScoresWithSpecificValues(trace2,
                    List.of(BigDecimal.valueOf(0.7), BigDecimal.valueOf(0.85)));

            var feedbackBatch1 = podamFactory.manufacturePojo(FeedbackScoreBatch.class)
                    .toBuilder()
                    .scores(Stream.concat(scores1.stream(), scores2.stream()).collect(toList()))
                    .build();
            createScoreAndAssert(feedbackBatch1, apiKey, workspaceName);

            // Link traces to experiment 1
            var experimentItem1 = createExperimentItemWithFeedbackScores(experiment1Id, trace1.id(), scores1);
            var experimentItem2 = createExperimentItemWithFeedbackScores(experiment1Id, trace2.id(), scores2);
            createAndAssert(new ExperimentItemsBatch(Set.of(experimentItem1, experimentItem2)), apiKey, workspaceName);

            // Create experiment 2 with traces linked to valid project
            var experiment2 = generateExperiment().toBuilder()
                    .datasetId(dataset2.id())
                    .datasetName(dataset2.name())
                    .build();
            var experiment2Id = experimentResourceClient.create(experiment2, apiKey, workspaceName);

            // Create traces with valid project
            var trace3 = createTraceWithDuration(150).toBuilder()
                    .projectName(validProject.name())
                    .build();
            var trace4 = createTraceWithDuration(250).toBuilder()
                    .projectName(validProject.name())
                    .build();

            traceResourceClient.batchCreateTraces(List.of(trace3, trace4), apiKey, workspaceName);

            // Create spans with cost for valid project traces
            var span3 = createSpanWithCost(trace3, BigDecimal.valueOf(0.003));
            var span4 = createSpanWithCost(trace4, BigDecimal.valueOf(0.004));
            spanResourceClient.batchCreateSpans(List.of(span3, span4), apiKey, workspaceName);

            // Create feedback scores for valid project traces
            var scores3 = makeTraceScoresWithSpecificValues(trace3,
                    List.of(BigDecimal.valueOf(0.95), BigDecimal.valueOf(0.88)));
            var scores4 = makeTraceScoresWithSpecificValues(trace4,
                    List.of(BigDecimal.valueOf(0.92), BigDecimal.valueOf(0.91)));

            var feedbackBatch2 = podamFactory.manufacturePojo(FeedbackScoreBatch.class)
                    .toBuilder()
                    .scores(Stream.concat(scores3.stream(), scores4.stream()).collect(toList()))
                    .build();
            createScoreAndAssert(feedbackBatch2, apiKey, workspaceName);

            // Link traces to experiment 2
            var experimentItem3 = createExperimentItemWithFeedbackScores(experiment2Id, trace3.id(), scores3);
            var experimentItem4 = createExperimentItemWithFeedbackScores(experiment2Id, trace4.id(), scores4);
            createAndAssert(new ExperimentItemsBatch(Set.of(experimentItem3, experimentItem4)), apiKey, workspaceName);

            // Delete the traces themselves - this causes LEFT JOIN to fail, resulting in empty project_id
            traceResourceClient.deleteTrace(trace1.id(), workspaceName, apiKey);
            traceResourceClient.deleteTrace(trace2.id(), workspaceName, apiKey);

            // Group by DATASET_ID with project_deleted=true - should only return experiment1
            var groups = List.of(GroupBy.builder().field(DATASET_ID).type(FieldType.STRING).build());

            var response = experimentResourceClient.findGroupsAggregations(
                    groups,
                    Set.of(ExperimentType.REGULAR),
                    null, // filters
                    null, // name
                    null, // projectId
                    true, // projectDeleted=true
                    apiKey,
                    workspaceName,
                    200);

            // Verify response
            assertThat(response).isNotNull();
            assertThat(response.content()).isNotNull();
            assertThat(response.content())
                    .as("Response should contain experiment1 whose traces reference the deleted project")
                    .isNotEmpty();

            // Verify dataset1 group exists (with deleted project)
            var dataset1Group = response.content().get(dataset1.id().toString());
            assertThat(dataset1Group)
                    .as("Dataset1 group should exist for experiment with deleted project")
                    .isNotNull();
            assertThat(dataset1Group.label()).isNotNull();

            // Verify aggregations for deleted project experiment
            var aggregations = dataset1Group.aggregations();
            assertThat(aggregations.experimentCount()).isGreaterThan(0L);
            assertThat(aggregations.traceCount()).isGreaterThan(0L);

            // When traces are deleted, aggregations based on trace data will be null or zero
            // This is expected because the LEFT JOIN fails to find the deleted traces
            assertThat(aggregations.totalEstimatedCost())
                    .as("Total cost should be null when traces are deleted")
                    .isNull();

            assertThat(aggregations.feedbackScores())
                    .as("Feedback scores should be null when traces are deleted")
                    .isNull();

            // Duration should exist but may have zero values
            assertThat(aggregations.duration()).isNotNull();

            // Verify expected values
            assertThat(aggregations.experimentCount()).isEqualTo(1L);
            assertThat(aggregations.traceCount()).isEqualTo(2L);

            // Verify dataset2 (with valid project) is NOT in the response when filtering by projectDeleted
            var dataset2Group = response.content().get(dataset2.id().toString());
            assertThat(dataset2Group)
                    .as("Dataset2 with valid project should not be in response when filtering by projectDeleted")
                    .isNull();
        }
    }

    private List<Dataset> getDatasets() {
        return DatasetResourceClient.buildDatasetList(podamFactory);
    }

    @Nested
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class GroupExperiments {

        /** Created once: the grouping cases only read it. */
        private final Supplier<GroupsData> groupsData = Suppliers.memoize(this::createGroupsData);

        private record GroupsData(String workspaceName, String apiKey, List<Experiment> experiments,
                Map<UUID, Project> projects) {
        }

        private GroupsData createGroupsData() {
            var workspaceName = UUID.randomUUID().toString();
            var workspaceId = UUID.randomUUID().toString();
            var apiKey = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            Random random = new Random();

            var datasets = getDatasets();

            List<Set<String>> tagsList = List.of(
                    PodamFactoryUtils.manufacturePojoSet(podamFactory, String.class),
                    PodamFactoryUtils.manufacturePojoSet(podamFactory, String.class),
                    PodamFactoryUtils.manufacturePojoSet(podamFactory, String.class));

            // Create projects for PROJECT_ID grouping tests
            // We need to capture the actual IDs assigned by the backend, not the PODAM-generated IDs
            var projects = PodamFactoryUtils.manufacturePojoList(podamFactory, Project.class).stream()
                    .map(project -> {
                        UUID actualId = projectResourceClient.createProject(project, apiKey, workspaceName);
                        return project.toBuilder().id(actualId).build();
                    })
                    .toList();

            var allExperiments = datasets.stream().flatMap(dataset -> {
                datasetResourceClient.createDataset(dataset, apiKey, workspaceName);

                // Map to hold the assigned projectId per experiment (set after creation)
                Map<UUID, UUID> experimentProjectIds = new HashMap<>();

                var experiments = experimentResourceClient.generateExperimentList()
                        .stream()
                        .map(experiment -> {
                            var assignedProjectId = projects.get(random.nextInt(projects.size())).id();
                            var built = experiment.toBuilder()
                                    .datasetId(dataset.id())
                                    .datasetName(dataset.name())
                                    .metadata(JsonUtils
                                            .getJsonNodeFromString(
                                                    "{\"provider\":\"openai\",\"model\":[{\"year\":%s,\"version\":\"OpenAI, "
                                                            .formatted(random.nextBoolean() ? "2024" : "2025") +
                                                            "Chat-GPT 4.0\",\"trueFlag\":true,\"nullField\":null}]}"))
                                    .tags(tagsList.get(random.nextInt(tagsList.size())))
                                    .build();
                            experimentProjectIds.put(built.id(), assignedProjectId);
                            return built;
                        })
                        .toList();

                // Create experiments and collect traces/items for batch creation
                experiments.forEach(experiment -> experimentResourceClient.create(experiment, apiKey, workspaceName));

                List<Trace> allTraces = new ArrayList<>();
                List<ExperimentItem> allItems = new ArrayList<>();

                experiments.forEach(experiment -> {
                    var assignedProjectId = experimentProjectIds.get(experiment.id());
                    var project = projects.stream()
                            .filter(p -> p.id().equals(assignedProjectId))
                            .findFirst()
                            .orElseThrow();
                    var trace = podamFactory.manufacturePojo(Trace.class).toBuilder()
                            .projectName(project.name())
                            .build();
                    allTraces.add(trace);

                    var experimentItem = podamFactory.manufacturePojo(ExperimentItem.class).toBuilder()
                            .experimentId(experiment.id())
                            .traceId(trace.id())
                            .build();
                    allItems.add(experimentItem);
                });

                traceResourceClient.batchCreateTraces(allTraces, apiKey, workspaceName);
                createAndAssert(new ExperimentItemsBatch(new HashSet<>(allItems)), apiKey, workspaceName);

                // Return experiments with projectId set for expected grouping
                return experiments.stream()
                        .map(exp -> exp.toBuilder()
                                .projectId(experimentProjectIds.get(exp.id()))
                                .build());
            }).toList();

            var projectMap = projects.stream()
                    .collect(Collectors.toMap(Project::id, Function.identity()));

            return new GroupsData(workspaceName, apiKey, allExperiments, projectMap);
        }

        @ParameterizedTest
        @MethodSource
        void groupExperiments(List<GroupBy> groups) {
            var data = groupsData.get();

            var response = experimentResourceClient.findGroups(
                    groups,
                    Set.of(ExperimentType.REGULAR), null, null, data.apiKey(), data.workspaceName(), 200);

            var expectedResponse = ExperimentsTestUtils.buildExpectedGroupResponse(
                    groups,
                    data.experiments(),
                    data.projects());
            assertThat(response).isEqualTo(expectedResponse);
        }

        /** Created once: the filtered grouping cases only read it. */
        private final Supplier<FilteredGroupsData> filteredGroupsData = Suppliers
                .memoize(this::createFilteredGroupsData);

        private record FilteredGroupsData(String workspaceName, String apiKey, List<Experiment> experiments) {
        }

        private FilteredGroupsData createFilteredGroupsData() {
            var workspaceName = UUID.randomUUID().toString();
            var workspaceId = UUID.randomUUID().toString();
            var apiKey = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            Random random = new Random();

            var datasets = getDatasets();

            List<Set<String>> tagsList = List.of(
                    PodamFactoryUtils.manufacturePojoSet(podamFactory, String.class),
                    PodamFactoryUtils.manufacturePojoSet(podamFactory, String.class),
                    PodamFactoryUtils.manufacturePojoSet(podamFactory, String.class));

            var allExperiments = datasets.stream().flatMap(dataset -> {
                datasetResourceClient.createDataset(dataset, apiKey, workspaceName);

                var prompt = buildPrompt();
                PromptVersion promptVersion = promptResourceClient.createPromptVersion(prompt, apiKey, workspaceName);
                PromptVersionLink versionLink = buildVersionLink(promptVersion, prompt.name());

                var experiments = experimentResourceClient.generateExperimentList()
                        .stream()
                        .map(experiment -> experiment.toBuilder()
                                .datasetId(dataset.id())
                                .promptVersion(versionLink)
                                .promptVersions(List.of(versionLink))
                                .datasetName(dataset.name())
                                .metadata(JsonUtils
                                        .getJsonNodeFromString(
                                                "{\"provider\":\"openai\",\"model\":[{\"year\":%s,\"version\":\"OpenAI, "
                                                        .formatted(random.nextBoolean() ? "2024" : "2025") +
                                                        "Chat-GPT 4.0\",\"trueFlag\":true,\"nullField\":null}]}"))
                                .tags(tagsList.get(random.nextInt(tagsList.size())))
                                .build())
                        .toList();
                experiments.forEach(experiment -> experimentResourceClient.create(experiment, apiKey, workspaceName));

                return experiments.stream();
            }).toList();

            return new FilteredGroupsData(workspaceName, apiKey, allExperiments);
        }

        @ParameterizedTest
        @MethodSource
        void groupExperimentsWithFilter(List<GroupBy> groups, Function<Experiment, ExperimentFilter> filterFunction,
                Function<Experiment, Predicate<Experiment>> predicateFunction) {
            var data = filteredGroupsData.get();

            var response = experimentResourceClient.findGroups(
                    groups,
                    Set.of(ExperimentType.REGULAR), List.of(filterFunction.apply(data.experiments().getFirst())), null,
                    data.apiKey(), data.workspaceName(), 200);

            var expectedExperiments = data.experiments().stream()
                    .filter(predicateFunction.apply(data.experiments().getFirst()))
                    .toList();

            var expectedResponse = ExperimentsTestUtils.buildExpectedGroupResponse(
                    groups,
                    expectedExperiments,
                    Map.of());
            assertThat(response).isEqualTo(expectedResponse);
        }

        @Test
        void groupExperimentsWithDeletedDataset() {
            var workspaceName = UUID.randomUUID().toString();
            var workspaceId = UUID.randomUUID().toString();
            var apiKey = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            Random random = new Random();

            var datasets = getDatasets();

            var allExperiments = datasets.stream().flatMap(dataset -> {
                datasetResourceClient.createDataset(dataset, apiKey, workspaceName);

                var experiments = experimentResourceClient.generateExperimentList()
                        .stream()
                        .map(experiment -> experiment.toBuilder()
                                .datasetId(dataset.id())
                                .datasetName(dataset.name())
                                .metadata(JsonUtils
                                        .getJsonNodeFromString(
                                                "{\"provider\":\"openai\",\"model\":[{\"year\":%s,\"version\":\"OpenAI, "
                                                        .formatted(random.nextBoolean() ? "2024" : "2025") +
                                                        "Chat-GPT 4.0\",\"trueFlag\":true,\"nullField\":null}]}"))
                                .build())
                        .toList();
                experiments.forEach(experiment -> experimentResourceClient.create(experiment, apiKey, workspaceName));

                return experiments.stream();
            }).toList();

            datasetResourceClient.deleteDataset(datasets.get(0).id(), apiKey, workspaceName);

            var groups = List.of(GroupBy.builder().field(DATASET_ID).type(FieldType.STRING).build(),
                    GroupBy.builder().field(METADATA).key("model[0].year").type(FieldType.DICTIONARY).build());

            var response = experimentResourceClient.findGroups(
                    groups,
                    Set.of(ExperimentType.REGULAR), null, null, apiKey, workspaceName, 200);

            allExperiments = allExperiments.stream()
                    .map(experiment -> experiment.datasetId() == datasets.get(0).id()
                            ? experiment.toBuilder().datasetName(null).build()
                            : experiment)
                    .toList();

            var expectedResponse = ExperimentsTestUtils.buildExpectedGroupResponse(
                    groups,
                    allExperiments,
                    Map.of());
            assertThat(response).isEqualTo(expectedResponse);
        }

        @ParameterizedTest
        @MethodSource
        void groupExperimentsInvalidGroupingsShouldFail(List<GroupBy> groups) {
            var workspaceName = UUID.randomUUID().toString();
            var workspaceId = UUID.randomUUID().toString();
            var apiKey = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            experimentResourceClient.findGroups(
                    groups,
                    Set.of(ExperimentType.REGULAR), null, null, apiKey, workspaceName, 400);
        }

        @Test
        void groupExperimentsMissingGroupingsShouldFail() {
            var workspaceName = UUID.randomUUID().toString();
            var workspaceId = UUID.randomUUID().toString();
            var apiKey = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            experimentResourceClient.findGroups(
                    null,
                    Set.of(ExperimentType.REGULAR), null, null, apiKey, workspaceName, 400);
        }

        private Stream<Arguments> groupExperimentsInvalidGroupingsShouldFail() {
            return Stream.of(
                    Arguments.of(List.of(GroupBy.builder().field("NOT_SUPPORTED").type(FieldType.STRING).build(),
                            GroupBy.builder().field(METADATA).key("model[0].year").type(FieldType.DICTIONARY).build())),
                    Arguments.of(List.of(GroupBy.builder().field(DATASET_ID).type(FieldType.LIST).build())),
                    Arguments.of(List.of(GroupBy.builder().field(METADATA).type(FieldType.DICTIONARY).build())),
                    Arguments.of(List.of(GroupBy.builder().field(TAGS).type(FieldType.DICTIONARY).build())),
                    Arguments.of(List.of(GroupBy.builder().field(TAGS).type(FieldType.DATE_TIME).build())),
                    // PROJECT_ID with invalid type should fail
                    Arguments.of(List.of(GroupBy.builder().field(PROJECT_ID).type(FieldType.LIST).build())),
                    Arguments.of(List.of(GroupBy.builder().field(PROJECT_ID).type(FieldType.DICTIONARY).build())));
        }

        private Stream<Arguments> groupExperiments() {
            return Stream.of(
                    Arguments.of(List.of(GroupBy.builder().field(DATASET_ID).type(FieldType.STRING).build(),
                            GroupBy.builder().field(METADATA).key("model[0].year").type(FieldType.DICTIONARY).build())),
                    Arguments.of(List.of(GroupBy.builder().field(DATASET_ID).type(FieldType.STRING).build())),
                    Arguments.of(List
                            .of(GroupBy.builder().field(METADATA).key("provider").type(FieldType.DICTIONARY).build())),
                    Arguments.of(List
                            .of(GroupBy.builder().field(METADATA).key("invalid key").type(FieldType.DICTIONARY)
                                    .build())),
                    Arguments.of(List.of(GroupBy.builder().field(DATASET_ID).type(FieldType.STRING).build(),
                            GroupBy.builder().field(METADATA).key("something").type(FieldType.DICTIONARY).build())),
                    // Test grouping by TAGS
                    Arguments.of(List.of(GroupBy.builder().field(TAGS).type(FieldType.LIST).build())),
                    // Test grouping by TAGS with DATASET_ID
                    Arguments.of(List.of(GroupBy.builder().field(DATASET_ID).type(FieldType.STRING).build(),
                            GroupBy.builder().field(TAGS).type(FieldType.LIST).build())),
                    // Test grouping by PROJECT_ID
                    Arguments.of(List.of(GroupBy.builder().field(PROJECT_ID).type(FieldType.STRING).build())),
                    // Test grouping by PROJECT_ID with DATASET_ID
                    Arguments.of(List.of(GroupBy.builder().field(PROJECT_ID).type(FieldType.STRING).build(),
                            GroupBy.builder().field(DATASET_ID).type(FieldType.STRING).build())));
        }

        private Stream<Arguments> groupExperimentsWithFilter() {
            return Stream.of(
                    Arguments.of(List.of(GroupBy.builder().field(DATASET_ID).type(FieldType.STRING).build(),
                            GroupBy.builder().field(METADATA).key("model[0].year").type(FieldType.DICTIONARY).build()),
                            (Function<Experiment, ExperimentFilter>) experiment -> ExperimentFilter.builder()
                                    .field(ExperimentField.DATASET_ID)
                                    .operator(Operator.EQUAL)
                                    .value(experiment.datasetId().toString())
                                    .build(),
                            (Function<Experiment, Predicate<Experiment>>) experiment -> exp -> exp.datasetId()
                                    .equals(experiment.datasetId())),
                    Arguments.of(List.of(GroupBy.builder().field(DATASET_ID).type(FieldType.STRING).build()),
                            (Function<Experiment, ExperimentFilter>) experiment -> ExperimentFilter.builder()
                                    .field(ExperimentField.DATASET_ID)
                                    .operator(Operator.EQUAL)
                                    .value(experiment.datasetId().toString())
                                    .build(),
                            (Function<Experiment, Predicate<Experiment>>) experiment -> exp -> exp.datasetId()
                                    .equals(experiment.datasetId())),
                    Arguments.of(List
                            .of(GroupBy.builder().field(METADATA).key("provider").type(FieldType.DICTIONARY).build()),
                            (Function<Experiment, ExperimentFilter>) experiment -> ExperimentFilter.builder()
                                    .field(ExperimentField.PROMPT_IDS)
                                    .operator(Operator.CONTAINS)
                                    .value(experiment.promptVersion().promptId().toString())
                                    .build(),
                            (Function<Experiment, Predicate<Experiment>>) experiment -> exp -> exp.promptVersion()
                                    .equals(experiment.promptVersion())),
                    Arguments.of(
                            List.of(GroupBy.builder().field(DATASET_ID).type(FieldType.STRING).build(),
                                    GroupBy.builder().field(METADATA).key("something").type(FieldType.DICTIONARY)
                                            .build()),
                            (Function<Experiment, ExperimentFilter>) experiment -> ExperimentFilter.builder()
                                    .field(ExperimentField.PROMPT_IDS)
                                    .operator(Operator.CONTAINS)
                                    .value(experiment.promptVersion().promptId().toString())
                                    .build(),
                            (Function<Experiment, Predicate<Experiment>>) experiment -> exp -> exp.promptVersion()
                                    .equals(experiment.promptVersion())),
                    Arguments.of(List.of(GroupBy.builder().field(TAGS).type(FieldType.LIST).build()),
                            (Function<Experiment, ExperimentFilter>) experiment -> ExperimentFilter.builder()
                                    .field(ExperimentField.TAGS)
                                    .operator(Operator.CONTAINS)
                                    .value(experiment.tags().iterator().next())
                                    .build(),
                            (Function<Experiment, Predicate<Experiment>>) experiment -> exp -> exp.tags()
                                    .contains(experiment.tags().iterator().next())),
                    Arguments.of(
                            List.of(GroupBy.builder().field(TAGS).type(FieldType.LIST).build(),
                                    GroupBy.builder().field(DATASET_ID).type(FieldType.STRING).build()),
                            (Function<Experiment, ExperimentFilter>) experiment -> ExperimentFilter.builder()
                                    .field(ExperimentField.DATASET_ID)
                                    .operator(Operator.EQUAL)
                                    .value(experiment.datasetId().toString())
                                    .build(),
                            (Function<Experiment, Predicate<Experiment>>) experiment -> exp -> exp.datasetId()
                                    .equals(experiment.datasetId())),
                    Arguments.of(
                            List.of(GroupBy.builder().field(TAGS).type(FieldType.LIST).build(),
                                    GroupBy.builder().field(METADATA).key("provider").type(FieldType.DICTIONARY)
                                            .build()),
                            (Function<Experiment, ExperimentFilter>) experiment -> ExperimentFilter.builder()
                                    .field(ExperimentField.TAGS)
                                    .operator(Operator.CONTAINS)
                                    .value(experiment.tags().iterator().next())
                                    .build(),
                            (Function<Experiment, Predicate<Experiment>>) experiment -> exp -> exp.tags()
                                    .contains(experiment.tags().iterator().next())));
        }
    }

    private Experiment generateFullExperiment(
            String apiKey,
            String workspaceName,
            Experiment expectedExperiment,
            List<FeedbackScoreBatchItem> scoreForTrace) {
        return generateFullExperiment(apiKey, workspaceName, expectedExperiment, scoreForTrace, null, null);
    }

    private Experiment generateFullExperiment(
            String apiKey,
            String workspaceName,
            Experiment expectedExperiment,
            List<FeedbackScoreBatchItem> scoreForTrace,
            String projectName,
            UUID projectId) {

        createAndAssert(expectedExperiment, apiKey, workspaceName);

        int tracesNumber = PodamUtils.getIntegerInRange(1, 10);

        List<Trace> traces = IntStream.range(0, tracesNumber)
                .mapToObj(i -> {
                    var builder = podamFactory.manufacturePojo(Trace.class).toBuilder()
                            .startTime(Instant.now())
                            .endTime(Instant.now().plus(PodamUtils.getIntegerInRange(100, 2000), ChronoUnit.MILLIS));
                    if (projectName != null) {
                        builder.projectName(projectName);
                    }
                    return builder.build();
                })
                .toList();

        traceResourceClient.batchCreateTraces(traces, apiKey, workspaceName);

        Map<UUID, List<FeedbackScoreBatchItem>> traceIdToScoresMap = new HashMap<>();
        for (Trace trace : traces) {
            List<FeedbackScoreBatchItem> scores = copyScoresFrom(scoreForTrace, trace);
            for (FeedbackScoreBatchItem item : scores) {

                if (traces.getLast().equals(trace) && scores.getFirst().equals(item)) {
                    continue;
                }

                traceIdToScoresMap.computeIfAbsent(item.id(), k -> new ArrayList<>()).add(item);
            }
        }

        var feedbackScoreBatch = podamFactory.manufacturePojo(FeedbackScoreBatch.class);
        feedbackScoreBatch = feedbackScoreBatch.toBuilder()
                .scores(Stream.concat(
                        feedbackScoreBatch.scores().stream(),
                        traceIdToScoresMap.values().stream().flatMap(List::stream))
                        .toList())
                .build();

        createScoreAndAssert(feedbackScoreBatch, apiKey, workspaceName);

        int totalNumberOfScores = traceIdToScoresMap.size();

        var experimentItems = IntStream.range(0, totalNumberOfScores)
                .mapToObj(i -> podamFactory.manufacturePojo(ExperimentItem.class).toBuilder()
                        .experimentId(expectedExperiment.id())
                        .traceId(traces.get(i % traces.size()).id())
                        .feedbackScores(
                                traceIdToScoresMap.get(traces.get(i % traces.size()).id()).stream()
                                        .map(FeedbackScoreMapper.INSTANCE::toFeedbackScore)
                                        .toList())
                        .build())
                .toList();

        var experimentItemsBatch = addRandomExperiments(experimentItems);

        createAndAssert(experimentItemsBatch, apiKey, workspaceName);

        Map<UUID, Map<String, BigDecimal>> expectedScoresPerExperiment = getExpectedScoresPerExperiment(
                List.of(expectedExperiment), experimentItems);

        List<BigDecimal> quantities = getQuantities(traces.stream());

        var resultBuilder = expectedExperiment.toBuilder()
                .traceCount((long) traces.size())
                .duration(new PercentageValues(quantities.get(0), quantities.get(1), quantities.get(2)))
                .totalEstimatedCost(null)
                .usage(null)
                .feedbackScores(
                        expectedScoresPerExperiment.get(expectedExperiment.id())
                                .entrySet()
                                .stream()
                                .map(e -> FeedbackScoreAverage.builder()
                                        .name(e.getKey())
                                        .value(avgFromList(List.of(e.getValue())))
                                        .build())
                                .toList());
        if (projectId != null) {
            resultBuilder.projectId(projectId);
        }
        return resultBuilder.build();
    }

    private static PromptVersionLink buildVersionLink(PromptVersion promptVersion, String promptName) {
        return PromptVersionLink.builder()
                .id(promptVersion.id())
                .commit(promptVersion.commit())
                .versionNumber(promptVersion.versionNumber())
                .promptId(promptVersion.promptId())
                .promptName(promptName)
                .build();
    }

    private Dataset initDataset(int experimentCount, int expectedMatchCount, String apiKey, String workspaceName) {
        var dataset = buildDataset();
        datasetResourceClient.createDataset(dataset, apiKey, workspaceName);

        IntStream.range(0, experimentCount - expectedMatchCount)
                .parallel()
                .forEach(i -> {
                    var experiment = experimentResourceClient.createPartialExperiment()
                            .datasetName(dataset.name())
                            .build();

                    createAndAssert(experiment, apiKey, workspaceName);
                });
        return dataset;
    }

    private void deleteTrace(UUID id, String apiKey, String workspaceName) {
        traceResourceClient.deleteTrace(id, workspaceName, apiKey);
    }

    private Map<UUID, Map<String, BigDecimal>> getExpectedScoresPerExperiment(
            List<Experiment> experiments, List<ExperimentItem> experimentItems) {
        return experiments.stream()
                .map(experiment -> Map.entry(experiment.id(), experimentItems
                        .stream()
                        .filter(item -> item.experimentId().equals(experiment.id()))
                        .map(ExperimentItem::feedbackScores)
                        .flatMap(Collection::stream)
                        .collect(groupingBy(
                                FeedbackScore::name,
                                mapping(FeedbackScore::value, toList())))
                        .entrySet()
                        .stream()
                        .map(e -> Map.entry(e.getKey(), avgFromList(e.getValue())))
                        .collect(toMap(Map.Entry::getKey, Map.Entry::getValue))))
                .filter(entry -> !entry.getValue().isEmpty())
                .collect(toMap(Map.Entry::getKey, Map.Entry::getValue));
    }

    private Set<UUID> getExpectedExperimentIdsWithComments(
            List<Experiment> experiments, List<ExperimentItem> experimentItems, UUID traceId) {
        return experiments.stream()
                .map(Experiment::id)
                .filter(id -> experimentItems.stream()
                        .filter(experimentItem -> experimentItem.experimentId().equals(id))
                        .map(ExperimentItem::traceId)
                        .collect(toSet())
                        .contains(traceId))
                .collect(toSet());
    }

    private void findAndAssert(
            String workspaceName,
            int page,
            int pageSize,
            UUID datasetId,
            String name,
            List<Experiment> expectedExperiments,
            long expectedTotal,
            List<Experiment> unexpectedExperiments, String apiKey,
            boolean datasetDeleted,
            Map<UUID, Map<String, BigDecimal>> expectedScoresPerExperiment,
            UUID promptId) {
        findAndAssert(workspaceName, page, pageSize, datasetId, name, expectedExperiments, expectedTotal,
                unexpectedExperiments, apiKey, datasetDeleted, expectedScoresPerExperiment, promptId, null, null, null,
                null);
    }

    private void findAndAssert(
            String workspaceName,
            int page,
            int pageSize,
            UUID datasetId,
            String name,
            List<Experiment> expectedExperiments,
            long expectedTotal,
            List<Experiment> unexpectedExperiments, String apiKey,
            boolean datasetDeleted,
            Map<UUID, Map<String, BigDecimal>> expectedScoresPerExperiment,
            UUID promptId,
            UUID optimizationId,
            Set<ExperimentType> types) {
        findAndAssert(workspaceName, page, pageSize, datasetId, name, expectedExperiments, expectedTotal,
                unexpectedExperiments, apiKey, datasetDeleted, expectedScoresPerExperiment, promptId, null,
                optimizationId, types, null);
    }

    public Response findExperiment(String workspaceName,
            String apiKey,
            int page,
            int pageSize,
            UUID datasetId,
            String name,
            boolean datasetDeleted,
            UUID promptId,
            List<SortingField> sortingFields,
            UUID optimizationId,
            Set<ExperimentType> types,
            List<? extends ExperimentFilter> filters) {

        WebTarget webTarget = client.target(getExperimentsPath())
                .queryParam("page", page)
                .queryParam("name", name)
                .queryParam("dataset_deleted", datasetDeleted);

        if (pageSize > 0) {
            webTarget = webTarget.queryParam("size", pageSize);
        }

        if (datasetId != null) {
            webTarget = webTarget.queryParam("datasetId", datasetId);
        }

        if (optimizationId != null) {
            webTarget = webTarget.queryParam("optimization_id", optimizationId);
        }

        if (CollectionUtils.isNotEmpty(types)) {
            webTarget = webTarget.queryParam("types", JsonUtils.writeValueAsString(types));
        }

        if (promptId != null) {
            webTarget = webTarget.queryParam("prompt_id", promptId);
        }

        if (CollectionUtils.isNotEmpty(sortingFields)) {
            webTarget = webTarget.queryParam("sorting", toURLEncodedQueryParam(sortingFields));
        }

        if (CollectionUtils.isNotEmpty(filters)) {
            webTarget = webTarget.queryParam("filters", toURLEncodedQueryParam(filters));
        }

        return webTarget
                .request()
                .header(HttpHeaders.AUTHORIZATION, apiKey)
                .header(WORKSPACE_HEADER, workspaceName)
                .get();
    }

    private void findAndAssert(
            String workspaceName,
            int page,
            int pageSize,
            UUID datasetId,
            String name,
            List<Experiment> expectedExperiments,
            long expectedTotal,
            List<Experiment> unexpectedExperiments,
            String apiKey,
            boolean datasetDeleted,
            Map<UUID, Map<String, BigDecimal>> expectedScoresPerExperiment,
            UUID promptId,
            List<SortingField> sortingFields,
            UUID optimizationId,
            Set<ExperimentType> types,
            List<? extends ExperimentFilter> filters) {
        try (var actualResponse = findExperiment(
                workspaceName, apiKey, page, pageSize, datasetId, name, datasetDeleted, promptId, sortingFields,
                optimizationId, types, filters)) {
            assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_OK);
            var actualPage = actualResponse.readEntity(ExperimentPage.class);
            assertThat(actualPage.page()).isEqualTo(page);
            assertThat(actualPage.size()).isEqualTo(expectedExperiments.size());
            assertThat(actualPage.total()).isEqualTo(expectedTotal);
            assertThat(actualPage.sortableBy())
                    .containsExactlyElementsOf(ExperimentSortingFactory.EXPERIMENT_SORTABLE_FIELDS);
            assertExperiments(
                    datasetId,
                    expectedExperiments,
                    unexpectedExperiments,
                    expectedScoresPerExperiment,
                    actualPage.content());
        }
    }

    private void assertExperiments(
            UUID datasetId,
            List<Experiment> expectedExperiments,
            List<Experiment> unexpectedExperiments,
            Map<UUID, Map<String, BigDecimal>> expectedScoresPerExperiment,
            List<Experiment> actualExperiments) {

        assertThat(actualExperiments).hasSize(expectedExperiments.size());

        assertThat(actualExperiments)
                .usingRecursiveComparison(
                        RecursiveComparisonConfiguration.builder()
                                .withComparatorForType(StatsUtils::bigDecimalComparator, BigDecimal.class)
                                .build())
                .ignoringFields(EXPERIMENT_IGNORED_FIELDS)
                .isEqualTo(expectedExperiments);

        assertIgnoredFields(actualExperiments, expectedExperiments, datasetId);

        if (!unexpectedExperiments.isEmpty()) {
            assertThat(actualExperiments)
                    .usingRecursiveFieldByFieldElementComparatorIgnoringFields(EXPERIMENT_IGNORED_FIELDS)
                    .doesNotContainAnyElementsOf(unexpectedExperiments);
        }

        if (MapUtils.isNotEmpty(expectedScoresPerExperiment)) {
            for (Experiment experiment : actualExperiments) {
                var expectedScores = expectedScoresPerExperiment.get(experiment.id());
                var actualScores = getScoresMap(experiment);

                assertThat(actualScores)
                        .usingRecursiveComparison(RecursiveComparisonConfiguration.builder()
                                .withComparatorForType(StatsUtils::bigDecimalComparator,
                                        BigDecimal.class)
                                .build())
                        .isEqualTo(expectedScores);
            }
        }
    }

    private void createScoreAndAssert(FeedbackScoreBatch feedbackScoreBatch) {
        createScoreAndAssert(feedbackScoreBatch, API_KEY, TEST_WORKSPACE);
    }

    private void createScoreAndAssert(FeedbackScoreBatch batch, String apiKey, String workspaceName) {
        traceResourceClient.feedbackScores(batch.scores(), apiKey, workspaceName);
    }

    @Nested
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class GroupingKeyHandling {

        @Test
        @DisplayName("group by a dictionary key written in bracket notation")
        void groupByDictionaryKeyInBracketNotation() {
            var workspaceName = UUID.randomUUID().toString();
            var workspaceId = UUID.randomUUID().toString();
            var apiKey = UUID.randomUUID().toString();
            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            var experiment = generateExperiment().toBuilder()
                    .metadata(JsonUtils.getJsonNodeFromString("{\"model-name\":\"gpt-4o\"}"))
                    .build();
            experimentResourceClient.create(experiment, apiKey, workspaceName);

            var key = "$['model-name']";
            var groups = List.of(GroupBy.builder().field(METADATA).key(key).type(FieldType.DICTIONARY).build());

            var groupsResponse = experimentResourceClient.findGroups(groups, Set.of(ExperimentType.REGULAR),
                    null, null, apiKey, workspaceName, HttpStatus.SC_OK);
            var aggregationsResponse = experimentResourceClient.findGroupsAggregations(groups,
                    Set.of(ExperimentType.REGULAR), null, null, apiKey, workspaceName, HttpStatus.SC_OK);

            assertThat(groupsResponse.content()).hasSize(1).containsKey("gpt-4o");
            assertThat(aggregationsResponse.content()).hasSize(1).containsKey("gpt-4o");
        }
    }

    @Nested
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class StreamExperiments {

        @Test
        void streamWithCursorBasedPagination() {
            var datasetName1 = "dataset1-" + RandomStringUtils.secure().nextAlphanumeric(36);
            var datasetName2 = "dataset2-" + RandomStringUtils.secure().nextAlphanumeric(36);
            var nameCommon = RandomStringUtils.secure().nextAlphanumeric(12);
            // Creating 6 experiments with the same common name in the middle
            var experiments = IntStream.range(0, 6)
                    .mapToObj(i -> {
                        // First 3 experiments are created with datasetName1, the next 2 with datasetName2
                        var datasetName = i < 3 ? datasetName1 : datasetName2;
                        var namePrefix = RandomStringUtils.secure().nextAlphanumeric(12);
                        var nameSuffix = RandomStringUtils.secure().nextAlphanumeric(12);
                        var experiment = experimentResourceClient.createPartialExperiment()
                                .datasetName(datasetName)
                                // Using the same common name for all experiments with random prefix and suffix
                                .name("experiment-%s-%s-%s".formatted(namePrefix, nameCommon, nameSuffix))
                                .build();
                        experimentResourceClient.create(experiment, API_KEY, TEST_WORKSPACE);
                        return experiment;
                    })
                    .toList();

            // As experiments are returned in most recent order, the last 3 go to the first dataset
            var expectedDatasetId1 = getExperiment(experiments.getLast().id(), TEST_WORKSPACE, API_KEY).datasetId();
            var expectedDatasetId2 = getExperiment(experiments.getFirst().id(), TEST_WORKSPACE, API_KEY).datasetId();

            var expectedExperiments1 = experiments.reversed().subList(0, 3);
            var expectedExperiments2 = experiments.reversed().subList(3, experiments.size());

            // An unrelated experiment is created to ensure that the stream only returns the expected ones
            var unexpectedExperiments = List.of(generateExperiment());
            unexpectedExperiments.forEach(experiment -> experimentResourceClient.create(
                    experiment, API_KEY, TEST_WORKSPACE));

            // Search is case-insensitive and by partial name
            var name = nameCommon.toLowerCase();

            // Retrieving the first page of 3 experiments
            var request1 = ExperimentStreamRequest.builder()
                    .name(name)
                    .limit(3)
                    .build();
            var actualExperiments1 = experimentResourceClient.streamExperiments(request1, API_KEY, TEST_WORKSPACE);
            assertExperiments(
                    expectedDatasetId1, expectedExperiments1, unexpectedExperiments, null, actualExperiments1);

            // Retrieving the next page with default limit
            var request2 = ExperimentStreamRequest.builder()
                    .name(name)
                    .lastRetrievedId(actualExperiments1.getLast().id())
                    .build();
            var actualExperiments2 = experimentResourceClient.streamExperiments(request2, API_KEY, TEST_WORKSPACE);
            assertExperiments(
                    expectedDatasetId2, expectedExperiments2, unexpectedExperiments, null, actualExperiments2);

            // Retrieving the last page which should be empty
            var request3 = ExperimentStreamRequest.builder()
                    .name(name)
                    .lastRetrievedId(actualExperiments2.getLast().id())
                    .build();
            var actualExperiments3 = experimentResourceClient.streamExperiments(request3, API_KEY, TEST_WORKSPACE);
            assertThat(actualExperiments3).isEmpty();
        }

        @Test
        void streamFullExperimentWithScoresPromptVersionsAndComments() {
            var datasetName = "dataset-" + RandomStringUtils.secure().nextAlphanumeric(36);
            var name = "experiment-" + RandomStringUtils.secure().nextAlphanumeric(36);

            // Create a shared project for all traces
            var project = podamFactory.manufacturePojo(Project.class);
            var projectId = projectResourceClient.createProject(project, API_KEY, TEST_WORKSPACE);

            // Only 2 experiments is enough for this test
            var experiments = IntStream.range(0, 2)
                    .mapToObj(i -> {
                        // Only 2 prompt versions per experiment is enough for this test
                        var promptVersions = IntStream.range(0, 2)
                                .mapToObj(j -> {
                                    var prompt = buildPrompt();
                                    var promptVersion = promptResourceClient.createPromptVersion(prompt, API_KEY,
                                            TEST_WORKSPACE);
                                    return buildVersionLink(promptVersion, prompt.name());
                                })
                                .toList();
                        var experiment = experimentResourceClient.createPartialExperiment()
                                .datasetName(datasetName)
                                .name(name)
                                .promptVersion(promptVersions.getFirst())
                                .promptVersions(promptVersions)
                                .build();
                        // Only 2 scores per experiment is enough for this test
                        var scores = IntStream.range(0, 2)
                                .mapToObj(j -> podamFactory.manufacturePojo(FeedbackScoreBatchItem.class))
                                .toList();
                        return generateFullExperiment(API_KEY, TEST_WORKSPACE, experiment, scores,
                                project.name(), projectId);
                    })
                    .toList();

            // Only 1 trace per experiment is enough for this test
            var traces = IntStream.range(0, 2)
                    .mapToObj(i -> podamFactory.manufacturePojo(Trace.class).toBuilder()
                            .projectName(project.name())
                            .build())
                    .toList();
            traceResourceClient.batchCreateTraces(traces, API_KEY, TEST_WORKSPACE);

            // Attaching 2 comments to each trace.
            // As experiments are later returned in most recent order, the last comments go to the first trace.
            var commentsLast = IntStream.range(0, 2)
                    .mapToObj(i -> traceResourceClient.generateAndCreateComment(
                            traces.getFirst().id(), API_KEY, TEST_WORKSPACE, HttpStatus.SC_CREATED))
                    .toList();
            var commentsFirst = IntStream.range(0, 2)
                    .mapToObj(i -> traceResourceClient.generateAndCreateComment(
                            traces.getLast().id(), API_KEY, TEST_WORKSPACE, HttpStatus.SC_CREATED))
                    .toList();

            // Linking an experiment item to each trace and experiment
            var experimentItemFirst = podamFactory.manufacturePojo(ExperimentItem.class).toBuilder()
                    .experimentId(experiments.getFirst().id())
                    .traceId(traces.getFirst().id())
                    .build();
            var experimentItemLast = podamFactory.manufacturePojo(ExperimentItem.class).toBuilder()
                    .experimentId(experiments.getLast().id())
                    .traceId(traces.getLast().id())
                    .build();
            experimentResourceClient.createExperimentItem(
                    Set.of(experimentItemFirst, experimentItemLast), API_KEY, TEST_WORKSPACE);

            // Determining the expected datasetId
            var expectedDatasetId = getExperiment(experiments.getFirst().id(), TEST_WORKSPACE, API_KEY).datasetId();

            var expectedExperiments = experiments.reversed().stream()
                    .map(experiment -> {
                        List<UUID> traceIds = experimentResourceClient
                                .getExperimentItems(experiment.name(), API_KEY, TEST_WORKSPACE)
                                .stream()
                                .filter(item -> item.experimentId().equals(experiment.id()))
                                .map(ExperimentItem::traceId)
                                .distinct()
                                .toList();

                        List<BigDecimal> quantities = getQuantities(traceIds
                                .parallelStream()
                                .map(traceId -> traceResourceClient.getById(traceId, TEST_WORKSPACE, API_KEY))
                                .sequential());

                        return experiment.toBuilder()
                                .projectId(projectId)
                                .duration(new PercentageValues(quantities.get(0), quantities.get(1), quantities.get(2)))
                                .build();
                    })
                    .toList();

            // An unrelated experiment is created to ensure that the stream only returns the expected ones
            var unexpectedExperiments = List.of(generateExperiment());
            unexpectedExperiments.forEach(experiment -> experimentResourceClient.create(
                    experiment, API_KEY, TEST_WORKSPACE));

            // The expected scores are calculated for each experiment
            var expectedScores = expectedExperiments.stream()
                    .map(experiment -> Map.entry(experiment.id(), experiment.feedbackScores()
                            .stream()
                            .collect(toMap(FeedbackScoreAverage::name, FeedbackScoreAverage::value))))
                    .collect(toMap(Map.Entry::getKey, Map.Entry::getValue));

            var request = ExperimentStreamRequest.builder().name(name).build();
            var actualExperiments = experimentResourceClient.streamExperiments(request, API_KEY, TEST_WORKSPACE);

            assertExperiments(
                    expectedDatasetId, expectedExperiments, unexpectedExperiments, expectedScores, actualExperiments);
            CommentAssertionUtils.assertComments(commentsFirst, actualExperiments.getFirst().comments());
            CommentAssertionUtils.assertComments(commentsLast, actualExperiments.getLast().comments());
        }

        @Test
        void streamHandlesDatasetDeletion() {
            var name = "experiment-" + RandomStringUtils.secure().nextAlphanumeric(36);
            // Creating 2 experiments with the same name
            var experiments = IntStream.range(0, 2)
                    .mapToObj(i -> {
                        // Each experiment is created with a different dataset name
                        var datasetName = "dataset-" + RandomStringUtils.secure().nextAlphanumeric(36);
                        var experiment = experimentResourceClient.createPartialExperiment()
                                .datasetName(datasetName)
                                .name(name)
                                .build();
                        experimentResourceClient.create(experiment, API_KEY, TEST_WORKSPACE);
                        return experiment;
                    })
                    .toList();

            // Resolving the datasetId of the first experiment, in order to delete it later
            var datasetIdToDelete = getExperiment(experiments.getFirst().id(), TEST_WORKSPACE, API_KEY).datasetId();

            // Experiments are returned in most recent order.
            var expectedExperiments = List.of(
                    experiments.getLast(), experiments.getFirst().toBuilder().datasetName(null).build());

            // An unrelated experiment is created to ensure that the stream only returns the expected ones
            var unexpectedExperiments = List.of(generateExperiment());
            unexpectedExperiments.forEach(experiment -> experimentResourceClient.create(
                    experiment, API_KEY, TEST_WORKSPACE));

            // Deleting the dataset of the first experiment
            var datasets = List.of(Dataset.builder().id(datasetIdToDelete).build());
            datasetResourceClient.deleteDatasets(datasets, API_KEY, TEST_WORKSPACE);

            var request = ExperimentStreamRequest.builder().name(name).build();
            var actualExperiments = experimentResourceClient.streamExperiments(request, API_KEY, TEST_WORKSPACE);

            assertExperiments(
                    null, expectedExperiments, unexpectedExperiments, null, actualExperiments);
        }

        @Test
        void streamByProjectName_whenProjectExists_thenReturnOnlyExperimentsForThatProject() {
            var name = "experiment-" + RandomStringUtils.secure().nextAlphanumeric(36);

            var project1 = podamFactory.manufacturePojo(Project.class);
            var project1Id = projectResourceClient.createProject(project1, API_KEY, TEST_WORKSPACE);

            var project2 = podamFactory.manufacturePojo(Project.class);
            projectResourceClient.createProject(project2, API_KEY, TEST_WORKSPACE);

            // experiment1 belongs to project1
            var experiment1 = experimentResourceClient.createPartialExperiment()
                    .name(name)
                    .projectName(project1.name())
                    .build();
            experimentResourceClient.create(experiment1, API_KEY, TEST_WORKSPACE);

            // experiment2 belongs to project2
            var experiment2 = experimentResourceClient.createPartialExperiment()
                    .name(name)
                    .projectName(project2.name())
                    .build();
            experimentResourceClient.create(experiment2, API_KEY, TEST_WORKSPACE);

            var request = ExperimentStreamRequest.builder()
                    .name(name)
                    .projectName(project1.name())
                    .build();
            var actualExperiments = experimentResourceClient.streamExperiments(request, API_KEY, TEST_WORKSPACE);

            assertThat(actualExperiments).hasSize(1);
            assertThat(actualExperiments.getFirst().projectId()).isEqualTo(project1Id);
        }

        @Test
        void streamByProjectName_whenProjectNotFound_thenReturnEmpty() {
            var name = "experiment-" + RandomStringUtils.secure().nextAlphanumeric(36);

            var experiment = experimentResourceClient.createPartialExperiment()
                    .name(name)
                    .build();
            experimentResourceClient.create(experiment, API_KEY, TEST_WORKSPACE);

            var request = ExperimentStreamRequest.builder()
                    .name(name)
                    .projectName(RandomStringUtils.secure().nextAlphanumeric(20))
                    .build();
            var actualExperiments = experimentResourceClient.streamExperiments(request, API_KEY, TEST_WORKSPACE);

            assertThat(actualExperiments).isEmpty();
        }
    }

    @Nested
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class CreateAndGetExperiments {

        @Test
        void createAndGet() {
            var expectedExperiment = experimentResourceClient.createPartialExperiment()
                    .traceCount(3L)
                    .build();

            createAndAssert(expectedExperiment, API_KEY, TEST_WORKSPACE);

            // Create a shared project for all traces
            var project = podamFactory.manufacturePojo(Project.class);
            var projectId = projectResourceClient.createProject(project, API_KEY, TEST_WORKSPACE);

            // Creating three traces with input, output and scores
            var trace1 = podamFactory.manufacturePojo(Trace.class).toBuilder()
                    .projectName(project.name()).build();

            var trace2 = podamFactory.manufacturePojo(Trace.class).toBuilder()
                    .projectName(project.name()).build();

            var trace3 = podamFactory.manufacturePojo(Trace.class).toBuilder()
                    .projectName(project.name()).build();

            var traces = List.of(trace1, trace2, trace3);

            traceResourceClient.batchCreateTraces(traces, API_KEY, TEST_WORKSPACE);

            // Creating 5 scores peach each of the three traces above
            var scoreForTrace1 = makeTraceScores(trace1);

            var scoreForTrace2 = makeTraceScores(trace2);

            var scoreForTrace3 = makeTraceScores(trace3);

            var traceIdToScoresMap = Stream
                    .concat(Stream.concat(scoreForTrace1.stream(), scoreForTrace2.stream()), scoreForTrace3.stream())
                    .collect(groupingBy(FeedbackScoreItem::id));

            // When storing the scores in batch, adding some more unrelated random ones
            var feedbackScoreBatch = podamFactory.manufacturePojo(FeedbackScoreBatch.class);
            feedbackScoreBatch = feedbackScoreBatch.toBuilder()
                    .scores(Stream.concat(
                            feedbackScoreBatch.scores().stream(),
                            traceIdToScoresMap.values().stream().flatMap(List::stream))
                            .toList())
                    .build();

            createScoreAndAssert(feedbackScoreBatch);

            int totalNumberOfScores = 15;
            int totalNumberOfScoresPerTrace = 5;

            var experimentItems = assignScoresAndTracesToExperimentItems(totalNumberOfScores,
                    totalNumberOfScoresPerTrace, expectedExperiment, traces, traceIdToScoresMap);

            var experimentItemsBatch = addRandomExperiments(experimentItems);

            Map<String, BigDecimal> expectedScores = getExpectedScores(traceIdToScoresMap);

            createAndAssert(experimentItemsBatch, API_KEY, TEST_WORKSPACE);

            List<BigDecimal> quantities = getQuantities(Stream.of(trace1, trace2, trace3));

            expectedExperiment = expectedExperiment.toBuilder()
                    .projectId(projectId)
                    .duration(new PercentageValues(quantities.get(0), quantities.get(1), quantities.get(2)))
                    .build();

            Experiment experiment = getAndAssert(expectedExperiment.id(), expectedExperiment, TEST_WORKSPACE, API_KEY);

            assertThat(experiment.traceCount()).isEqualTo(expectedExperiment.traceCount());
            assertThat(experiment.feedbackScores()).hasSize(totalNumberOfScores);

            Map<String, BigDecimal> actualScores = getScoresMap(experiment);

            assertThat(actualScores)
                    .usingRecursiveComparison(RecursiveComparisonConfiguration.builder()
                            .withComparatorForType(StatsUtils::bigDecimalComparator, BigDecimal.class)
                            .build())
                    .isEqualTo(expectedScores);

        }

        @Test
        void createAndGetFeedbackAvgAndComments() {
            var expectedExperiment = experimentResourceClient.createPartialExperiment()
                    .traceCount(3L)
                    .build();

            createAndAssert(expectedExperiment, API_KEY, TEST_WORKSPACE);

            // Create a shared project for all traces
            var project = podamFactory.manufacturePojo(Project.class);
            var projectId = projectResourceClient.createProject(project, API_KEY, TEST_WORKSPACE);

            // Creating three traces with input, output, and scores
            var trace1 = podamFactory.manufacturePojo(Trace.class).toBuilder()
                    .projectName(project.name()).build();

            var trace2 = podamFactory.manufacturePojo(Trace.class).toBuilder()
                    .projectName(project.name()).build();

            var trace3 = podamFactory.manufacturePojo(Trace.class).toBuilder()
                    .projectName(project.name()).build();

            // Same workspace and project, but no experiment item points at it: its comments must not reach
            // the experiment.
            var unrelatedTrace = podamFactory.manufacturePojo(Trace.class).toBuilder()
                    .projectName(project.name()).build();

            var traces = List.of(trace1, trace2, trace3);

            traceResourceClient.batchCreateTraces(
                    Stream.concat(traces.stream(), Stream.of(unrelatedTrace)).toList(), API_KEY, TEST_WORKSPACE);

            IntStream.range(0, 3)
                    .forEach(i -> traceResourceClient.generateAndCreateComment(
                            unrelatedTrace.id(), API_KEY, TEST_WORKSPACE, HttpStatus.SC_CREATED));

            // Creating 5 scores peach each of the three traces above
            var scoreForTrace1 = makeTraceScores(trace1);

            // copying the scores for trace 1 to trace
            var scoreForTrace2 = copyScoresFrom(scoreForTrace1, trace2);

            var scoreForTrace3 = copyScoresFrom(scoreForTrace1, trace3);

            var traceIdToScoresMap = Stream
                    .concat(Stream.concat(scoreForTrace1.stream(), scoreForTrace2.stream()), scoreForTrace3.stream())
                    .collect(groupingBy(FeedbackScoreItem::id));

            // When storing the scores in batch, adding some more unrelated random ones
            var feedbackScoreBatch = podamFactory.manufacturePojo(FeedbackScoreBatch.class);
            feedbackScoreBatch = feedbackScoreBatch.toBuilder()
                    .scores(Stream.concat(
                            feedbackScoreBatch.scores().stream(),
                            traceIdToScoresMap.values().stream().flatMap(List::stream))
                            .toList())
                    .build();

            createScoreAndAssert(feedbackScoreBatch);

            // Add comments to trace
            List<Comment> expectedComments = IntStream.range(0, 5)
                    .mapToObj(i -> traceResourceClient.generateAndCreateComment(trace1.id(), API_KEY, TEST_WORKSPACE,
                            HttpStatus.SC_CREATED))
                    .toList();

            int totalNumberOfScores = 15;
            int totalNumberOfScoresPerTrace = 5;

            List<BigDecimal> quantities = getQuantities(Stream.of(trace1, trace2, trace3));

            expectedExperiment = expectedExperiment.toBuilder()
                    .projectId(projectId)
                    .duration(new PercentageValues(quantities.get(0), quantities.get(1), quantities.get(2)))
                    .build();

            var experimentItems = assignScoresAndTracesToExperimentItems(totalNumberOfScores,
                    totalNumberOfScoresPerTrace, expectedExperiment, traces, traceIdToScoresMap);

            // When storing the experiment items in batch, adding some more unrelated random ones
            var experimentItemsBatch = addRandomExperiments(experimentItems);

            // Calculating expected scores average
            Map<String, BigDecimal> expectedScores = getExpectedScores(traceIdToScoresMap);

            createAndAssert(experimentItemsBatch, API_KEY, TEST_WORKSPACE);

            Experiment experiment = getAndAssert(expectedExperiment.id(), expectedExperiment, TEST_WORKSPACE, API_KEY);

            assertThat(experiment.traceCount()).isEqualTo(expectedExperiment.traceCount());

            Map<String, BigDecimal> actual = getScoresMap(experiment);

            assertThat(actual)
                    .usingRecursiveComparison(RecursiveComparisonConfiguration.builder()
                            .withComparatorForType(StatsUtils::bigDecimalComparator, BigDecimal.class)
                            .build())
                    .isEqualTo(expectedScores);

            CommentAssertionUtils.assertComments(expectedComments, experiment.comments());
        }

        @Test
        void createExperimentWithPromptVersionLink() {

            String promptName = RandomStringUtils.secure().nextAlphanumeric(10);
            Prompt prompt = Prompt.builder()
                    .name(promptName)
                    .build();

            var promptVersion = promptResourceClient.createPromptVersion(prompt, API_KEY, TEST_WORKSPACE);

            var versionLink = new PromptVersionLink(promptVersion.id(), promptVersion.commit(),
                    promptVersion.versionNumber(), promptVersion.promptId(), promptName);

            var expectedExperiment = experimentResourceClient.createPartialExperiment()
                    .promptVersion(versionLink)
                    .promptVersions(List.of(versionLink))
                    .build();

            var expectedId = createAndAssert(expectedExperiment, API_KEY, TEST_WORKSPACE);

            getAndAssert(expectedId, expectedExperiment, TEST_WORKSPACE, API_KEY);
        }

        @ParameterizedTest
        @NullAndEmptySource
        @ValueSource(strings = {"   "})
        void createWithoutOptionalFieldsAndGet(String name) {
            var expectedExperiment = experimentResourceClient.createPartialExperiment()
                    .id(null)
                    .name(name)
                    .metadata(null)
                    .build();
            var expectedId = createAndAssert(expectedExperiment, API_KEY, TEST_WORKSPACE);

            getAndAssert(expectedId, expectedExperiment, TEST_WORKSPACE, API_KEY);
        }

        @ParameterizedTest
        @MethodSource
        void createWithOptimizationIdTypeAndGet(ExperimentType type) {
            var expectedExperiment = experimentResourceClient.createPartialExperiment()
                    .type(type)
                    .optimizationId(GENERATOR.generate())
                    .build();
            var expectedId = createAndAssert(expectedExperiment, API_KEY, TEST_WORKSPACE);

            getAndAssert(expectedId, expectedExperiment, TEST_WORKSPACE, API_KEY);
        }

        Stream<ExperimentType> createWithOptimizationIdTypeAndGet() {
            return Stream.of(
                    ExperimentType.REGULAR,
                    ExperimentType.TRIAL,
                    ExperimentType.MINI_BATCH);
        }

        @Test
        void createWithSameIdIsIdempotent() {
            var expectedExperiment = generateExperiment();
            createAndAssert(expectedExperiment, API_KEY, TEST_WORKSPACE);

            var unexpectedExperiment = experimentResourceClient.createPartialExperiment()
                    .id(expectedExperiment.id())
                    .build();
            var actualId = experimentResourceClient.create(unexpectedExperiment, API_KEY, TEST_WORKSPACE);

            // The event isn't posted when the experiment already exists.
            Mockito.verifyNoMoreInteractions(defaultEventBus);
            assertThat(actualId).isEqualTo(expectedExperiment.id());
            var actualExperiment = getAndAssert(expectedExperiment.id(), expectedExperiment, TEST_WORKSPACE, API_KEY);
            assertThat(actualExperiment)
                    .usingRecursiveComparison()
                    .ignoringFields(EXPERIMENT_IGNORED_FIELDS)
                    .isNotEqualTo(unexpectedExperiment);
        }

        @Test
        void createWithInvalidPromptVersionId() {
            var experiment = experimentResourceClient.createPartialExperiment()
                    .promptVersion(
                            new PromptVersionLink(GENERATOR.generate(), null, null, GENERATOR.generate(), null))
                    .datasetVersionId(null)
                    .datasetVersionSummary(null)
                    .build();

            var expectedError = new ErrorMessage(HttpStatus.SC_CONFLICT, "Prompt version not found");

            try (var actualResponse = client.target(getExperimentsPath())
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, API_KEY)
                    .header(WORKSPACE_HEADER, TEST_WORKSPACE)
                    .post(Entity.json(experiment))) {

                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_CONFLICT);
                var actualError = actualResponse.readEntity(ErrorMessage.class);

                assertThat(actualError).isEqualTo(expectedError);
            }
        }

        @Test
        void createInvalidId() {
            var experiment = experimentResourceClient.createPartialExperiment()
                    .id(UUID.randomUUID())
                    .build();
            var expectedError = new ErrorMessage(HttpStatus.SC_BAD_REQUEST, "Invalid UUID for id",
                    "Experiment id must be a version 7 UUID");

            try (var actualResponse = client.target(getExperimentsPath())
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, API_KEY)
                    .header(WORKSPACE_HEADER, TEST_WORKSPACE)
                    .post(Entity.json(experiment))) {

                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_BAD_REQUEST);

                var actualError = actualResponse.readEntity(ErrorMessage.class);

                assertThat(actualError).isEqualTo(expectedError);
            }
        }

        @Test
        void getNotFound() {
            UUID id = GENERATOR.generate();
            var expectedError = new ErrorMessage(HttpStatus.SC_NOT_FOUND,
                    "Not found experiment with id '%s'".formatted(id));
            try (var actualResponse = client.target(getExperimentsPath())
                    .path(id.toString())
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, API_KEY)
                    .header(WORKSPACE_HEADER, TEST_WORKSPACE)
                    .get()) {

                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_NOT_FOUND);

                var actualError = actualResponse.readEntity(ErrorMessage.class);

                assertThat(actualError).isEqualTo(expectedError);
            }
        }

        @Test
        void createAndGetWithDeletedTrace() {
            var workspaceName = UUID.randomUUID().toString();
            var apiKey = UUID.randomUUID().toString();
            var workspaceId = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            var project = podamFactory.manufacturePojo(Project.class);
            var projectId = projectResourceClient.createProject(project, apiKey, workspaceName);

            var experiment = experimentResourceClient.createPartialExperiment()
                    .feedbackScores(null)
                    .build();

            createAndAssert(experiment, apiKey, workspaceName);

            // Creating traces with input, output and scores
            var trace1 = podamFactory.manufacturePojo(Trace.class).toBuilder()
                    .projectName(project.name()).build();

            var trace2 = podamFactory.manufacturePojo(Trace.class).toBuilder()
                    .projectName(project.name()).build();

            var trace3 = podamFactory.manufacturePojo(Trace.class).toBuilder()
                    .projectName(project.name()).build();

            var trace4 = podamFactory.manufacturePojo(Trace.class).toBuilder()
                    .projectName(project.name()).build();

            var trace5 = podamFactory.manufacturePojo(Trace.class).toBuilder()
                    .projectName(project.name()).build();

            var trace6 = podamFactory.manufacturePojo(Trace.class).toBuilder()
                    .projectName(project.name()).build();

            var traces = List.of(trace1, trace2, trace3, trace4, trace5, trace6);

            traceResourceClient.batchCreateTraces(traces, apiKey, workspaceName);

            // Creating 5 scores peach each of the three traces above
            var scoreForTrace1 = makeTraceScores(trace1);

            var scoreForTrace2 = makeTraceScores(trace2);

            var scoreForTrace3 = makeTraceScores(trace3);

            var scoreForTrace4 = copyScoresFrom(scoreForTrace1, trace4);

            var scoreForTrace5 = copyScoresFrom(scoreForTrace2, trace5);

            var scoreForTrace6 = copyScoresFrom(scoreForTrace1, trace6);

            var traceIdToScoresMap = Stream
                    .of(scoreForTrace1.stream(), scoreForTrace2.stream(), scoreForTrace3.stream(),
                            scoreForTrace4.stream(), scoreForTrace5.stream(), scoreForTrace6.stream())
                    .flatMap(Function.identity())
                    .collect(groupingBy(FeedbackScoreItem::id));

            // When storing the scores in batch, adding some more unrelated random ones
            var feedbackScoreBatch = podamFactory.manufacturePojo(FeedbackScoreBatch.class);
            feedbackScoreBatch = feedbackScoreBatch.toBuilder()
                    .scores(Stream.concat(
                            feedbackScoreBatch.scores().stream(),
                            traceIdToScoresMap.values().stream().flatMap(List::stream))
                            .toList())
                    .build();

            createScoreAndAssert(feedbackScoreBatch, apiKey, workspaceName);

            int totalNumberOfScores = traceIdToScoresMap.size();

            var experimentItems = IntStream.range(0, totalNumberOfScores)
                    .mapToObj(i -> podamFactory.manufacturePojo(ExperimentItem.class).toBuilder()
                            .experimentId(experiment.id())
                            .traceId(traces.get(i % traces.size()).id())
                            .feedbackScores(
                                    traceIdToScoresMap.get(traces.get(i % traces.size()).id()).stream()
                                            .map(FeedbackScoreMapper.INSTANCE::toFeedbackScore)
                                            .toList())
                            .build())
                    .toList();

            var experimentItemsBatch = addRandomExperiments(experimentItems);

            createAndAssert(experimentItemsBatch, apiKey, workspaceName);

            deleteTrace(trace6.id(), apiKey, workspaceName);

            // Since we mock the EventBus, we need to manually trigger the deletion of the trace items
            ArgumentCaptor<TracesDeleted> experimentCaptor = ArgumentCaptor.forClass(TracesDeleted.class);
            Mockito.verify(defaultEventBus).post(experimentCaptor.capture());
            assertThat(experimentCaptor.getValue().traceIds()).isEqualTo(Set.of(trace6.id()));
            assertThat(experimentCaptor.getValue().workspaceId()).isEqualTo(workspaceId);

            // Replay the captured event rather than rebuilding it: a hand-assembled copy silently drifts from what
            // production actually posts, which is how this lost the project id the real event has always carried.
            traceDeletedListener.onTracesDeleted(experimentCaptor.getValue());

            List<BigDecimal> quantities = getQuantities(Stream.of(trace1, trace2, trace3, trace4, trace5));

            var expectedExperiment = experiment.toBuilder()
                    .projectId(projectId)
                    .duration(new PercentageValues(quantities.get(0), quantities.get(1), quantities.get(2)))
                    .build();

            Map<String, BigDecimal> expectedScores = getExpectedScores(
                    traceIdToScoresMap.entrySet()
                            .stream()
                            .filter(e -> !e.getKey().equals(trace6.id()))
                            .collect(toMap(Map.Entry::getKey, Map.Entry::getValue)));

            Experiment actualExperiment = getAndAssert(experiment.id(), expectedExperiment, workspaceName, apiKey);

            assertThat(actualExperiment.traceCount()).isEqualTo(traces.size()); // decide if we should count deleted traces

            Map<String, BigDecimal> actual = getScoresMap(actualExperiment);

            assertThat(actual)
                    .usingRecursiveComparison(RecursiveComparisonConfiguration.builder()
                            .withComparatorForType(StatsUtils::bigDecimalComparator, BigDecimal.class)
                            .build())
                    .isEqualTo(expectedScores);
        }

        @Test
        void getExperimentById__whenDatasetDeleted__shouldReturnNullDatasetIdAndName() {
            var workspaceName = UUID.randomUUID().toString();
            var workspaceId = UUID.randomUUID().toString();
            var apiKey = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            var dataset = buildDataset();
            datasetResourceClient.createDataset(dataset, apiKey, workspaceName);
            var experiment = experimentResourceClient.createPartialExperiment()
                    .datasetName(dataset.name())
                    .build();
            var expectedExperimentId = experimentResourceClient.create(experiment, apiKey, workspaceName);
            var expectedExperiment = experiment.toBuilder()
                    .datasetName(null)
                    .datasetId(null)
                    .build();
            datasetResourceClient.deleteDatasets(List.of(dataset), apiKey, workspaceName);

            getAndAssert(expectedExperimentId, expectedExperiment, workspaceName, apiKey);
        }
    }

    private ExperimentItemsBatch addRandomExperiments(List<ExperimentItem> experimentItems) {
        // When storing the experiment items in batch, adding some more unrelated random ones
        var experimentItemsBatch = podamFactory.manufacturePojo(ExperimentItemsBatch.class);
        experimentItemsBatch = experimentItemsBatch.toBuilder()
                .experimentItems(Stream.concat(
                        experimentItemsBatch.experimentItems().stream(),
                        experimentItems.stream())
                        .collect(toUnmodifiableSet()))
                .build();
        return experimentItemsBatch;
    }

    private Map<String, BigDecimal> getScoresMap(Experiment experiment) {
        List<FeedbackScoreAverage> feedbackScores = experiment.feedbackScores();
        if (feedbackScores != null) {
            return feedbackScores
                    .stream()
                    .collect(toMap(FeedbackScoreAverage::name, FeedbackScoreAverage::value));
        }
        return null;
    }

    private Map<String, BigDecimal> getExpectedScores(
            Map<UUID, List<FeedbackScoreBatchItem>> traceIdToScoresMap) {
        return traceIdToScoresMap
                .values()
                .stream()
                .flatMap(Collection::stream)
                .collect(groupingBy(
                        FeedbackScoreItem::name,
                        mapping(FeedbackScoreItem::value, toList())))
                .entrySet()
                .stream()
                .map(e -> Map.entry(e.getKey(), avgFromList(e.getValue())))
                .collect(toMap(Map.Entry::getKey, Map.Entry::getValue));
    }

    private BigDecimal avgFromList(List<BigDecimal> values) {
        return values.stream()
                .reduce(BigDecimal.ZERO, BigDecimal::add)
                .divide(BigDecimal.valueOf(values.size()), SCALE, RoundingMode.HALF_EVEN);
    }

    private List<ExperimentItem> assignScoresAndTracesToExperimentItems(
            int totalNumberOfScores, int totalNumberOfScoresPerTrace, Experiment expectedExperiment, List<Trace> traces,
            Map<UUID, List<FeedbackScoreBatchItem>> traceIdToScoresMap) {

        return IntStream.range(0, totalNumberOfScores)
                .mapToObj(i -> podamFactory.manufacturePojo(ExperimentItem.class).toBuilder()
                        .experimentId(expectedExperiment.id())
                        .traceId(traces.get(i / totalNumberOfScoresPerTrace).id())
                        .feedbackScores(
                                traceIdToScoresMap.get(traces.get(i / totalNumberOfScoresPerTrace).id())
                                        .stream()

                                        .map(FeedbackScoreMapper.INSTANCE::toFeedbackScore)
                                        .toList())
                        .build())
                .toList();
    }

    private List<FeedbackScoreBatchItem> copyScoresFrom(List<FeedbackScoreBatchItem> scoreForTrace,
            Trace trace) {
        return scoreForTrace
                .stream()
                .map(feedbackScoreBatchItem -> feedbackScoreBatchItem.toBuilder()
                        .id(trace.id())
                        .projectName(trace.projectName())
                        .value(podamFactory.manufacturePojo(BigDecimal.class).abs())
                        .build())
                .collect(toList());
    }

    private List<FeedbackScoreBatchItem> makeTraceScores(Trace trace) {
        return copyScoresFrom(
                PodamFactoryUtils.manufacturePojoList(podamFactory, FeedbackScoreBatchItem.class),
                trace);
    }

    private synchronized UUID createAndAssert(Experiment expectedExperiment, String apiKey, String workspaceName) {
        Mockito.reset(defaultEventBus);
        try (var actualResponse = client.target(getExperimentsPath())
                .request()
                .header(HttpHeaders.AUTHORIZATION, apiKey)
                .header(WORKSPACE_HEADER, workspaceName)
                .post(Entity.json(expectedExperiment))) {

            assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_CREATED);

            var actualId = getIdFromLocation(actualResponse.getLocation());

            assertThat(actualResponse.hasEntity()).isFalse();

            if (expectedExperiment.id() != null) {
                assertThat(actualId).isEqualTo(expectedExperiment.id());
            } else {
                assertThat(actualId).isNotNull();
            }

            Experiment actualExperiment = getAndAssert(actualId, expectedExperiment, workspaceName, apiKey);

            ArgumentCaptor<ExperimentCreated> experimentCaptor = ArgumentCaptor.forClass(ExperimentCreated.class);
            Mockito.verify(defaultEventBus).post(experimentCaptor.capture());

            assertThat(experimentCaptor.getValue().experimentId()).isEqualTo(actualId);
            assertThat(experimentCaptor.getValue().datasetId()).isEqualTo(actualExperiment.datasetId());
            assertThat(experimentCaptor.getValue().createdAt())
                    .isCloseTo(actualExperiment.createdAt(), within(2, ChronoUnit.SECONDS));

            return actualId;
        }
    }

    private Experiment getExperiment(UUID id, String workspaceName, String apiKey) {
        try (var actualResponse = client.target(getExperimentsPath())
                .path(id.toString())
                .request()
                .header(HttpHeaders.AUTHORIZATION, apiKey)
                .header(WORKSPACE_HEADER, workspaceName)
                .get()) {

            if (actualResponse.getStatus() == HttpStatus.SC_NOT_FOUND) {
                return null;
            }

            assertThat(actualResponse.getStatus()).isEqualTo(HttpStatus.SC_OK);
            return actualResponse.readEntity(Experiment.class);
        }
    }

    private Experiment getAndAssert(UUID id, Experiment expectedExperiment, String workspaceName, String apiKey) {
        try (var actualResponse = client.target(getExperimentsPath())
                .path(id.toString())
                .request()
                .header(HttpHeaders.AUTHORIZATION, apiKey)
                .header(WORKSPACE_HEADER, workspaceName)
                .get()) {

            var actualExperiment = actualResponse.readEntity(Experiment.class);

            assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_OK);

            assertThat(actualExperiment)
                    .usingRecursiveComparison()
                    .ignoringFields(EXPERIMENT_IGNORED_FIELDS)
                    .withComparatorForType(StatsUtils::bigDecimalComparator, BigDecimal.class)
                    .isEqualTo(expectedExperiment);

            if (expectedExperiment.promptVersion() != null) {
                assertThat(actualExperiment.promptVersion()).isEqualTo(expectedExperiment.promptVersion());
            }

            if (expectedExperiment.promptVersions() != null) {
                assertThat(actualExperiment.promptVersions())
                        .usingRecursiveComparison()
                        .ignoringCollectionOrder()
                        .isEqualTo(expectedExperiment.promptVersions());
            }

            UUID expectedDatasetId = null;
            assertIgnoredFields(actualExperiment, expectedExperiment.toBuilder().id(id).build(), expectedDatasetId);

            return actualExperiment;
        }
    }

    private void assertIgnoredFields(
            List<Experiment> actualExperiments, List<Experiment> expectedExperiments, UUID expectedDatasetId) {
        for (int i = 0; i < actualExperiments.size(); i++) {
            var actualExperiment = actualExperiments.get(i);
            var expectedExperiment = expectedExperiments.get(i);
            assertIgnoredFields(actualExperiment, expectedExperiment, expectedDatasetId);
        }
    }

    private void assertIgnoredFields(
            Experiment actualExperiment, Experiment expectedExperiment, UUID expectedDatasetId) {
        assertThat(actualExperiment.id()).isEqualTo(expectedExperiment.id());
        if (null != expectedDatasetId) {
            assertThat(actualExperiment.datasetId()).isEqualTo(expectedDatasetId);
        } else {
            assertThat(actualExperiment.datasetId()).isNotNull();
        }
        if (StringUtils.isNotBlank(expectedExperiment.name())) {
            assertThat(actualExperiment.name()).isEqualTo(expectedExperiment.name());
        } else {
            assertThat(actualExperiment.name()).matches("[a-zA-Z]+_[a-zA-Z]+_\\d+");
        }
        assertThat(actualExperiment.traceCount()).isNotNull();

        assertThat(actualExperiment.createdAt()).isBetween(expectedExperiment.createdAt(), Instant.now());
        assertThat(actualExperiment.lastUpdatedAt()).isBetween(expectedExperiment.createdAt(), Instant.now());
        assertThat(actualExperiment.createdBy()).isEqualTo(USER);
        assertThat(actualExperiment.lastUpdatedBy()).isEqualTo(USER);
    }

    @Nested
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class GetExperimentItems {

        @Test
        void getById() {
            var id = GENERATOR.generate();
            getAndAssertNotFound(id, API_KEY, TEST_WORKSPACE);
        }
    }

    @Nested
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class DeleteExperimentItems {

        @Test
        @DisplayName("Success")
        void delete() {
            var createRequest = createItemsWithoutTrace();

            createAndAssert(createRequest, API_KEY, TEST_WORKSPACE);
            createRequest.experimentItems()
                    .forEach(item -> getAndAssert(item, TEST_WORKSPACE, API_KEY));

            var ids = createRequest.experimentItems().stream().map(ExperimentItem::id).collect(toSet());
            var deleteRequest = ExperimentItemsDelete.builder().ids(ids).build();
            try (var actualResponse = client.target(getExperimentItemsPath())
                    .path("delete")
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, API_KEY)
                    .header(WORKSPACE_HEADER, TEST_WORKSPACE)
                    .post(Entity.json(deleteRequest))) {

                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_NO_CONTENT);
                assertThat(actualResponse.hasEntity()).isFalse();
            }

            ids.forEach(id -> getAndAssertNotFound(id, API_KEY, TEST_WORKSPACE));
        }

    }

    private ExperimentItemsBatch createItemsWithoutTrace() {
        return createItemsWithoutTrace(API_KEY, TEST_WORKSPACE);
    }

    private ExperimentItemsBatch createItemsWithoutTrace(String apiKey, String workspaceName) {
        // Create a project to get a valid projectId (overriding PODAM's null default)
        var project = podamFactory.manufacturePojo(Project.class);
        var projectId = projectResourceClient.createProject(project, apiKey, workspaceName);

        ExperimentItemsBatch itemsBatch = getExperimentItemsBatch();
        return itemsBatch.toBuilder()
                .experimentItems(itemsBatch.experimentItems().stream()
                        .map(experimentItem -> experimentItem.toBuilder()
                                .traceVisibilityMode(null)
                                .projectName(project.name())
                                .projectId(projectId) // Override PODAM's null default with valid projectId
                                .build())
                        .collect(toSet()))
                .build();
    }

    @Nested
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class DeleteExperiments {

        private void deleteExperimentAndAssert(Set<UUID> ids, String apiKey, String workspaceName) {

            Set<UUID> datasetIds = ids.parallelStream()
                    .map(id -> getExperiment(id, workspaceName, apiKey))
                    .filter(Objects::nonNull)
                    .map(Experiment::datasetId)
                    .collect(toSet());

            Mockito.reset(defaultEventBus);

            try (var actualResponse = client.target(getExperimentsPath())
                    .path("delete")
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, apiKey)
                    .header(WORKSPACE_HEADER, workspaceName)
                    .post(Entity.json(new DeleteIdsHolder(ids)))) {

                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_NO_CONTENT);

                if (datasetIds.isEmpty()) {

                    ArgumentCaptor<ExperimentsDeleted> experimentCaptor = ArgumentCaptor
                            .forClass(ExperimentsDeleted.class);
                    Mockito.verify(defaultEventBus).post(experimentCaptor.capture());

                    assertThat(experimentCaptor.getValue().datasetInfo().stream().map(DatasetEventInfoHolder::datasetId)
                            .collect(toSet())).isEqualTo(datasetIds);
                }
            }

            ids.parallelStream().forEach(id -> getExperimentAndAssertNotFound(id, apiKey, workspaceName));
        }

        private void getExperimentAndAssertNotFound(UUID id, String apiKey, String workspaceName) {
            try (var actualResponse = client.target(getExperimentsPath())
                    .path(id.toString())
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, apiKey)
                    .header(WORKSPACE_HEADER, workspaceName)
                    .get()) {

                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_NOT_FOUND);
            }
        }

        @Test
        void deleteExperimentsById__whenExperimentDoesNotExist__thenReturnNoContent() {
            var experiment = generateExperiment();

            getExperimentAndAssertNotFound(experiment.id(), API_KEY, TEST_WORKSPACE);

            deleteExperimentAndAssert(Set.of(experiment.id()), API_KEY, TEST_WORKSPACE);
        }

        @Test
        void deleteExperimentsById__whenExperimentHasItems__thenReturnNoContent() {
            var experiment = generateExperiment();

            createAndAssert(experiment, API_KEY, TEST_WORKSPACE);

            getAndAssert(experiment.id(), experiment, TEST_WORKSPACE, API_KEY);

            var experimentItems = PodamFactoryUtils.manufacturePojoList(podamFactory, ExperimentItem.class).stream()
                    .map(experimentItem -> experimentItem.toBuilder().experimentId(experiment.id()).build())
                    .collect(toUnmodifiableSet());

            var createRequest = ExperimentItemsBatch.builder().experimentItems(experimentItems).build();

            createAndAssert(createRequest, API_KEY, TEST_WORKSPACE);

            deleteExperimentAndAssert(Set.of(experiment.id()), API_KEY, TEST_WORKSPACE);

            experimentItems
                    .parallelStream()
                    .forEach(experimentItem -> getAndAssertNotFound(experimentItem.id(), API_KEY, TEST_WORKSPACE));
        }

        @Test
        void deleteExperimentsById__whenDeletingMultipleExperiments__thenReturnNoContent() {
            var experiments = experimentResourceClient.generateExperimentList();

            experiments.forEach(experiment -> createAndAssert(experiment, API_KEY, TEST_WORKSPACE));
            experiments.parallelStream()
                    .forEach(experiment -> getAndAssert(experiment.id(), experiment, TEST_WORKSPACE, API_KEY));

            Set<UUID> ids = experiments.stream().map(Experiment::id).collect(toSet());

            deleteExperimentAndAssert(ids, API_KEY, TEST_WORKSPACE);
        }
    }

    @Nested
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class StreamExperimentItems {

        @Test
        void streamByExperimentName() {
            var apiKey = UUID.randomUUID().toString();
            var workspaceName = RandomStringUtils.secure().nextAlphanumeric(10);
            var workspaceId = UUID.randomUUID().toString();
            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            // Create a project first
            var project = podamFactory.manufacturePojo(Project.class);
            var projectId = projectResourceClient.createProject(project, apiKey, workspaceName);

            // Creating two traces with input, output and scores using the same project
            var traceWithScores1 = createTraceWithScores(project.name(), apiKey, workspaceName);
            var traceWithScores2 = createTraceWithScores(project.name(), apiKey, workspaceName);

            var traceIdToScoresMap = Stream
                    .concat(traceWithScores1.getRight().stream(), traceWithScores2.getRight().stream())
                    .collect(groupingBy(FeedbackScoreItem::id));

            // When storing the scores in batch, adding some more unrelated random ones
            var feedbackScoreBatch = podamFactory.manufacturePojo(FeedbackScoreBatch.class);
            feedbackScoreBatch = feedbackScoreBatch.toBuilder()
                    .scores(Stream.concat(feedbackScoreBatch.scores().stream(),
                            traceIdToScoresMap.values().stream().flatMap(List::stream)).toList())
                    .build();

            Instant scoreCreatedAt = Instant.now();

            createScoreAndAssert(feedbackScoreBatch, apiKey, workspaceName);

            // Add comments to trace
            List<Comment> expectedComments = IntStream.range(0, 5)
                    .mapToObj(i -> {
                        Instant commentCreatedAt = Instant.now();
                        return traceResourceClient.generateAndCreateComment(traceWithScores2.getKey().id(), apiKey,
                                workspaceName, HttpStatus.SC_CREATED).toBuilder()
                                .createdBy(USER)
                                .lastUpdatedBy(USER)
                                .createdAt(commentCreatedAt)
                                .lastUpdatedAt(commentCreatedAt)
                                .build();
                    })
                    .toList();

            var experiment1 = generateExperiment();

            createAndAssert(experiment1, apiKey, workspaceName);

            var experiment2 = experimentResourceClient.createPartialExperiment()
                    .name(experiment1.name().substring(1, experiment1.name().length() - 1).toLowerCase())
                    .build();
            createAndAssert(experiment2, apiKey, workspaceName);

            var experiment3 = generateExperiment();

            createAndAssert(experiment3, apiKey, workspaceName);

            var experimentItems1 = PodamFactoryUtils.manufacturePojoList(podamFactory, ExperimentItem.class).stream()
                    .map(experimentItem -> experimentItem.toBuilder()
                            .experimentId(experiment1.id())
                            .traceId(traceWithScores1.getLeft().id())
                            .projectId(projectId)
                            .projectName(project.name())
                            .totalEstimatedCost(null)
                            .usage(null)
                            .duration(DurationUtils.getDurationInMillisWithSubMilliPrecision(
                                    traceWithScores1.getLeft().startTime(), traceWithScores1.getLeft().endTime()))
                            .executionPolicy(ExecutionPolicy.DEFAULT)
                            .build())
                    .collect(toUnmodifiableSet());
            var createRequest1 = ExperimentItemsBatch.builder().experimentItems(experimentItems1).build();
            createAndAssert(createRequest1, apiKey, workspaceName);

            var experimentItems2 = PodamFactoryUtils.manufacturePojoList(podamFactory, ExperimentItem.class).stream()
                    .map(experimentItem -> experimentItem.toBuilder().experimentId(experiment2.id())
                            .traceId(traceWithScores2.getLeft().id())
                            .projectId(projectId)
                            .projectName(project.name())
                            .totalEstimatedCost(null)
                            .usage(null)
                            .duration(DurationUtils.getDurationInMillisWithSubMilliPrecision(
                                    traceWithScores1.getLeft().startTime(), traceWithScores1.getLeft().endTime()))
                            .executionPolicy(ExecutionPolicy.DEFAULT)
                            .build())
                    .collect(toUnmodifiableSet());
            var createRequest2 = ExperimentItemsBatch.builder().experimentItems(experimentItems2).build();
            createAndAssert(createRequest2, apiKey, workspaceName);

            var experimentItems3 = PodamFactoryUtils.manufacturePojoList(podamFactory, ExperimentItem.class).stream()
                    .map(experimentItem -> experimentItem.toBuilder().experimentId(experiment3.id())
                            .totalEstimatedCost(null)
                            .usage(null)
                            .duration(null)
                            .executionPolicy(ExecutionPolicy.DEFAULT)
                            .build())
                    .collect(toUnmodifiableSet());
            var createRequest3 = ExperimentItemsBatch.builder().experimentItems(experimentItems3).build();
            createAndAssert(createRequest3, apiKey, workspaceName);

            var size = experimentItems1.size() + experimentItems2.size();
            var limit = size / 2;

            var expectedExperimentItems = Stream.concat(experimentItems1.stream(), experimentItems2.stream())
                    .sorted(Comparator.comparing(ExperimentItem::experimentId).thenComparing(ExperimentItem::id))
                    .toList()
                    .reversed();

            var expectedExperimentItems1 = expectedExperimentItems.subList(0, limit).stream()
                    .map(experimentItem -> experimentItem.toBuilder()
                            .input(traceWithScores2.getLeft().input())
                            .output(traceWithScores2.getLeft().output())
                            .feedbackScores(traceWithScores2.getRight().stream()
                                    .map(FeedbackScoreMapper.INSTANCE::toFeedbackScore)
                                    .map(score -> score.toBuilder()
                                            .createdBy(USER)
                                            .lastUpdatedBy(USER)
                                            .lastUpdatedAt(scoreCreatedAt)
                                            .createdAt(scoreCreatedAt)
                                            .build())
                                    .toList())
                            .comments(expectedComments)
                            .totalEstimatedCost(null)
                            .usage(null)
                            .createdBy(USER)
                            .lastUpdatedBy(USER)
                            .duration(DurationUtils.getDurationInMillisWithSubMilliPrecision(
                                    traceWithScores2.getLeft().startTime(), traceWithScores2.getLeft().endTime()))
                            .build())
                    .toList();
            var expectedExperimentItems2 = expectedExperimentItems.subList(limit, size).stream()
                    .map(experimentItem -> experimentItem.toBuilder()
                            .input(traceWithScores1.getLeft().input())
                            .output(traceWithScores1.getLeft().output())
                            .feedbackScores(traceWithScores1.getRight().stream()
                                    .map(FeedbackScoreMapper.INSTANCE::toFeedbackScore)
                                    .map(score -> score.toBuilder()
                                            .createdBy(USER)
                                            .lastUpdatedBy(USER)
                                            .lastUpdatedAt(scoreCreatedAt)
                                            .createdAt(scoreCreatedAt)
                                            .build())
                                    .toList())
                            .comments(null)
                            .totalEstimatedCost(null)
                            .usage(null)
                            .createdBy(USER)
                            .lastUpdatedBy(USER)
                            .duration(DurationUtils.getDurationInMillisWithSubMilliPrecision(
                                    traceWithScores1.getLeft().startTime(), traceWithScores1.getLeft().endTime()))
                            .build())
                    .toList();

            var streamRequest1 = ExperimentItemStreamRequest.builder()
                    .experimentName(experiment2.name())
                    .limit(limit)
                    .build();
            var unexpectedExperimentItems1 = Stream.concat(expectedExperimentItems2.stream(), experimentItems3.stream())
                    .toList();
            streamAndAssert(
                    streamRequest1, expectedExperimentItems1, unexpectedExperimentItems1, apiKey, workspaceName);

            var streamRequest2 = ExperimentItemStreamRequest.builder()
                    .experimentName(experiment2.name())
                    .lastRetrievedId(expectedExperimentItems1.getLast().id())
                    .build();
            var unexpectedExperimentItems2 = Stream.concat(expectedExperimentItems1.stream(), experimentItems3.stream())
                    .toList();
            streamAndAssert(
                    streamRequest2, expectedExperimentItems2, unexpectedExperimentItems2, apiKey, workspaceName);
        }

        @Test
        void streamByExperimentNameWithNoItems() {
            var apiKey = UUID.randomUUID().toString();
            var workspaceName = RandomStringUtils.secure().nextAlphanumeric(10);
            var workspaceId = UUID.randomUUID().toString();
            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            var experiment = generateExperiment();

            createAndAssert(experiment, apiKey, workspaceName);

            var streamRequest = ExperimentItemStreamRequest.builder().experimentName(experiment.name()).build();
            var expectedExperimentItems = List.<ExperimentItem>of();
            var unexpectedExperimentItems1 = List.<ExperimentItem>of();
            streamAndAssert(streamRequest, expectedExperimentItems, unexpectedExperimentItems1, apiKey, workspaceName);
        }

        @Test
        void streamByExperimentNameWithoutExperiments() {
            var apiKey = UUID.randomUUID().toString();
            var workspaceName = RandomStringUtils.secure().nextAlphanumeric(10);
            var workspaceId = UUID.randomUUID().toString();
            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            var streamRequest = ExperimentItemStreamRequest.builder()
                    .experimentName(RandomStringUtils.secure().nextAlphanumeric(10))
                    .build();
            var expectedExperimentItems = List.<ExperimentItem>of();
            var unexpectedExperimentItems1 = List.<ExperimentItem>of();
            streamAndAssert(streamRequest, expectedExperimentItems, unexpectedExperimentItems1, apiKey, workspaceName);
        }

        @Test
        void streamByExperimentNameWithSpanData() {
            var apiKey = UUID.randomUUID().toString();
            var workspaceName = RandomStringUtils.secure().nextAlphanumeric(10);
            var workspaceId = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            // Create a project first
            var project = podamFactory.manufacturePojo(Project.class);
            var projectId = projectResourceClient.createProject(project, apiKey, workspaceName);

            // Creating two traces with input, output and scores using the same project
            var traceWithScores1 = createTraceWithScores(project.name(), apiKey, workspaceName);
            var traceWithScores2 = createTraceWithScores(project.name(), apiKey, workspaceName);

            Trace trace1 = traceWithScores1.getLeft();
            Trace trace2 = traceWithScores2.getLeft();

            // Creating Span Data
            var span1 = createSpan(trace1, apiKey, workspaceName);
            var span2 = createSpan(trace2, apiKey, workspaceName);

            var span3 = createSpan(trace1, apiKey, workspaceName);
            var span4 = createSpan(trace2, apiKey, workspaceName);

            // Streaming by experiment name

            var experiment = experimentResourceClient.createPartialExperiment().build();

            createAndAssert(experiment, apiKey, workspaceName);

            var experimentItem = podamFactory.manufacturePojo(ExperimentItem.class).toBuilder()
                    .experimentId(experiment.id())
                    .traceId(trace1.id())
                    .projectId(projectId)
                    .projectName(project.name())
                    .totalEstimatedCost(getTotalEstimatedCost(List.of(span1, span3)))
                    .usage(getUsage(List.of(span1, span3)))
                    .duration(DurationUtils.getDurationInMillisWithSubMilliPrecision(trace1.startTime(),
                            trace1.endTime()))
                    .output(trace1.output())
                    .input(trace1.input())
                    .comments(null)
                    .feedbackScores(null)
                    .createdBy(USER)
                    .lastUpdatedBy(USER)
                    .executionPolicy(ExecutionPolicy.DEFAULT)
                    .build();

            var experimentItem2 = podamFactory.manufacturePojo(ExperimentItem.class).toBuilder()
                    .experimentId(experiment.id())
                    .traceId(trace2.id())
                    .projectId(projectId)
                    .projectName(project.name())
                    .totalEstimatedCost(getTotalEstimatedCost(List.of(span2, span4)))
                    .usage(getUsage(List.of(span2, span4)))
                    .duration(DurationUtils.getDurationInMillisWithSubMilliPrecision(trace2.startTime(),
                            trace2.endTime()))
                    .output(trace2.output())
                    .input(trace2.input())
                    .comments(null)
                    .feedbackScores(null)
                    .createdBy(USER)
                    .lastUpdatedBy(USER)
                    .executionPolicy(ExecutionPolicy.DEFAULT)
                    .build();

            var createRequest1 = ExperimentItemsBatch.builder().experimentItems(Set.of(experimentItem, experimentItem2))
                    .build();

            createAndAssert(createRequest1, apiKey, workspaceName);

            var streamRequest = ExperimentItemStreamRequest.builder()
                    .experimentName(experiment.name())
                    .build();
            var expectedExperimentItems = List.of(experimentItem2, experimentItem);
            var unexpectedExperimentItems1 = List.<ExperimentItem>of();
            streamAndAssert(streamRequest, expectedExperimentItems, unexpectedExperimentItems1, apiKey, workspaceName);
        }

        private static Map<String, Long> getUsage(List<Span> spans) {
            return StatsUtils.calculateUsage(
                    spans.stream()
                            .map(it -> it.usage().entrySet()
                                    .stream()
                                    .collect(toMap(
                                            Map.Entry::getKey,
                                            entry -> entry.getValue().longValue())))
                            .toList());
        }

        private BigDecimal getTotalEstimatedCost(List<Span> spans) {
            return spans.stream()
                    .map(Span::totalEstimatedCost)
                    .reduce(BigDecimal::add)
                    .filter(value -> value.compareTo(BigDecimal.ZERO) > 0)
                    .orElse(null);
        }

        private Span createSpan(Trace trace, String apiKey, String workspaceName) {
            Span span = podamFactory.manufacturePojo(Span.class).toBuilder()
                    .projectName(trace.projectName())
                    .traceId(trace.id())
                    .totalEstimatedCost(BigDecimal.valueOf(PodamUtils.getIntegerInRange(0, 10)))
                    .feedbackScores(null)
                    .totalEstimatedCostVersion(null)
                    .type(SpanType.llm)
                    .build();

            spanResourceClient.createSpan(span, apiKey, workspaceName);

            return span;
        }

        private Pair<Trace, List<FeedbackScoreBatchItem>> createTraceWithScores(String projectName, String apiKey,
                String workspaceName) {
            var trace = podamFactory.manufacturePojo(Trace.class).toBuilder()
                    .projectName(projectName)
                    .build();
            traceResourceClient.createTrace(trace, apiKey, workspaceName);

            // Creating 5 scores peach each of the two traces above
            return Pair.of(trace,
                    PodamFactoryUtils.manufacturePojoList(podamFactory, FeedbackScoreBatchItem.class)
                            .stream()
                            .map(feedbackScoreBatchItem -> feedbackScoreBatchItem.toBuilder()
                                    .id(trace.id())
                                    .projectName(trace.projectName())
                                    .value(podamFactory.manufacturePojo(BigDecimal.class))
                                    .build())
                            .collect(toList()));
        }

        @Test
        void streamByExperimentNameAndProjectName_whenProjectExists_thenReturnOnlyItemsForThatProject() {
            var apiKey = UUID.randomUUID().toString();
            var workspaceName = RandomStringUtils.secure().nextAlphanumeric(10);
            var workspaceId = UUID.randomUUID().toString();
            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            var project1 = podamFactory.manufacturePojo(Project.class);
            var project1Id = projectResourceClient.createProject(project1, apiKey, workspaceName);

            var project2 = podamFactory.manufacturePojo(Project.class);
            var project2Id = projectResourceClient.createProject(project2, apiKey, workspaceName);

            var traceProject1 = podamFactory.manufacturePojo(Trace.class).toBuilder()
                    .projectName(project1.name())
                    .build();
            traceResourceClient.createTrace(traceProject1, apiKey, workspaceName);

            var traceProject2 = podamFactory.manufacturePojo(Trace.class).toBuilder()
                    .projectName(project2.name())
                    .build();
            traceResourceClient.createTrace(traceProject2, apiKey, workspaceName);

            // Both experiments share the same name but belong to different projects
            var experimentName = "experiment-" + RandomStringUtils.secure().nextAlphanumeric(36);
            var experiment1 = experimentResourceClient.createPartialExperiment().name(experimentName)
                    .projectId(project1Id).build();
            experimentResourceClient.create(experiment1, apiKey, workspaceName);

            var experiment2 = experimentResourceClient.createPartialExperiment().name(experimentName)
                    .projectId(project2Id).build();
            experimentResourceClient.create(experiment2, apiKey, workspaceName);

            // Items in experiment1 belong to project1
            var itemsProject1 = PodamFactoryUtils.manufacturePojoList(podamFactory, ExperimentItem.class).stream()
                    .map(item -> item.toBuilder()
                            .experimentId(experiment1.id())
                            .traceId(traceProject1.id())
                            .projectId(project1Id)
                            .projectName(project1.name())
                            .totalEstimatedCost(null)
                            .usage(null)
                            .duration(null)
                            .build())
                    .collect(toUnmodifiableSet());
            experimentResourceClient.createExperimentItem(itemsProject1, apiKey, workspaceName);

            // Items in experiment2 belong to project2
            var itemsProject2 = PodamFactoryUtils.manufacturePojoList(podamFactory, ExperimentItem.class).stream()
                    .map(item -> item.toBuilder()
                            .experimentId(experiment2.id())
                            .traceId(traceProject2.id())
                            .projectId(project2Id)
                            .projectName(project2.name())
                            .totalEstimatedCost(null)
                            .usage(null)
                            .duration(null)
                            .build())
                    .collect(toUnmodifiableSet());
            experimentResourceClient.createExperimentItem(itemsProject2, apiKey, workspaceName);

            var expectedItemsProject1 = List.copyOf(itemsProject1).stream()
                    .map(item -> item.toBuilder()
                            .input(traceProject1.input())
                            .output(traceProject1.output())
                            .feedbackScores(null)
                            .comments(null)
                            .createdBy(USER)
                            .lastUpdatedBy(USER)
                            .executionPolicy(ExecutionPolicy.DEFAULT)
                            .duration(DurationUtils.getDurationInMillisWithSubMilliPrecision(
                                    traceProject1.startTime(), traceProject1.endTime()))
                            .build())
                    .sorted(Comparator.comparing(ExperimentItem::id).reversed())
                    .toList();

            var expectedItemsProject2 = List.copyOf(itemsProject2).stream()
                    .map(item -> item.toBuilder()
                            .input(traceProject2.input())
                            .output(traceProject2.output())
                            .feedbackScores(null)
                            .comments(null)
                            .createdBy(USER)
                            .lastUpdatedBy(USER)
                            .executionPolicy(ExecutionPolicy.DEFAULT)
                            .duration(DurationUtils.getDurationInMillisWithSubMilliPrecision(
                                    traceProject2.startTime(), traceProject2.endTime()))
                            .build())
                    .sorted(Comparator.comparing(ExperimentItem::id).reversed())
                    .toList();

            var request = ExperimentItemStreamRequest.builder()
                    .experimentName(experimentName)
                    .projectName(project1.name())
                    .build();
            streamAndAssert(request, expectedItemsProject1, expectedItemsProject2, apiKey, workspaceName);
        }

        @Test
        void streamByExperimentNameAndProjectName_whenProjectNotFound_thenReturnEmpty() {
            var apiKey = UUID.randomUUID().toString();
            var workspaceName = RandomStringUtils.secure().nextAlphanumeric(10);
            var workspaceId = UUID.randomUUID().toString();
            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            var experiment = generateExperiment();
            experimentResourceClient.create(experiment, apiKey, workspaceName);

            var request = ExperimentItemStreamRequest.builder()
                    .experimentName(experiment.name())
                    .projectName(RandomStringUtils.secure().nextAlphanumeric(20))
                    .build();
            streamAndAssert(request, List.of(), List.of(), apiKey, workspaceName);
        }

        @Test
        void streamWithEvaluatorRevision() {
            var apiKey = UUID.randomUUID().toString();
            var workspaceName = RandomStringUtils.secure().nextAlphanumeric(10);
            var workspaceId = UUID.randomUUID().toString();
            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            var experiment = experimentResourceClient.createPartialExperiment().build();
            experimentResourceClient.create(experiment, apiKey, workspaceName);

            var trace = podamFactory.manufacturePojo(Trace.class);
            traceResourceClient.batchCreateTraces(List.of(trace), apiKey, workspaceName);

            var item = podamFactory.manufacturePojo(ExperimentItem.class).toBuilder()
                    .experimentId(experiment.id())
                    .traceId(trace.id())
                    .build();
            experimentResourceClient.createExperimentItem(Set.of(item), apiKey, workspaceName);

            var withRevision = FeedbackScoreBatchItem.builder()
                    .id(trace.id())
                    .projectName(trace.projectName())
                    .name("with_revision")
                    .value(BigDecimal.ONE)
                    .source(ScoreSource.SDK)
                    .evaluatorRevision(RandomStringUtils.secure().nextAlphanumeric(10))
                    .build();
            var withoutRevision = withRevision.toBuilder()
                    .name("without_revision")
                    .evaluatorRevision(null)
                    .build();
            createScoreAndAssert(FeedbackScoreBatch.builder().scores(List.of(withRevision, withoutRevision)).build(),
                    apiKey, workspaceName);

            var streamedItems = getExperimentItems(experiment.name(), apiKey, workspaceName);
            assertThat(streamedItems).hasSize(1);

            assertFeedbackScores(streamedItems.getFirst().feedbackScores(), Stream.of(withRevision, withoutRevision)
                    .map(score -> expectedFeedbackScore(score, USER))
                    .toList());
        }

    }

    private List<ExperimentItem> getExperimentItems(String experimentName, String apiKey, String workspaceName) {

        var streamRequest = ExperimentItemStreamRequest.builder()
                .experimentName(experimentName)
                .build();

        return experimentResourceClient.streamExperimentItems(streamRequest, apiKey, workspaceName);
    }

    @Nested
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class CreateExperimentsItems {

        @ParameterizedTest(name = "Create and get experiment items with project: {0}")
        @MethodSource("projectTestCases")
        void createAndGetExperimentItems(boolean includeProject) {
            var experimentName = "experiment-" + RandomStringUtils.secure().nextAlphanumeric(32);

            // Create project if includeProject is true
            UUID projectId = null;
            String projectName = null;
            if (includeProject) {
                projectName = "project-" + RandomStringUtils.secure().nextAlphanumeric(32);
                projectId = projectResourceClient.createProject(projectName, API_KEY, TEST_WORKSPACE);
            }

            UUID experimentId = createAndAssert(experimentResourceClient.createPartialExperiment()
                    .name(experimentName)
                    .build(), API_KEY, TEST_WORKSPACE);

            var itemsBatch = podamFactory.manufacturePojo(ExperimentItemsBatch.class);

            // Build expected items with or without project fields
            final UUID finalProjectId = projectId;
            final String finalProjectName = projectName;
            List<ExperimentItem> expectedItems = itemsBatch.experimentItems().stream()
                    .map(item -> item.toBuilder()
                            .totalEstimatedCost(null)
                            .usage(null)
                            .duration(null)
                            .comments(null)
                            .createdBy(USER)
                            .lastUpdatedBy(USER)
                            .feedbackScores(null)
                            .experimentId(experimentId)
                            .projectName(finalProjectName)
                            .projectId(finalProjectId)
                            .input(null)
                            .output(null)
                            .traceVisibilityMode(null)
                            .executionPolicy(ExecutionPolicy.DEFAULT)
                            .build())
                    .sorted(Comparator.comparing(ExperimentItem::id).reversed())
                    .toList();

            var request = itemsBatch.toBuilder()
                    .experimentItems(new HashSet<>(expectedItems))
                    .build();

            createAndAssert(request, API_KEY, TEST_WORKSPACE);

            List<ExperimentItem> actualExperimentItems = getExperimentItems(experimentName, API_KEY, TEST_WORKSPACE);

            assertExperimentItems(actualExperimentItems, expectedItems);
        }

        static Stream<Arguments> projectTestCases() {
            return Stream.of(
                    Arguments.of(true), // With project
                    Arguments.of(false) // Without project
            );
        }

        @Test
        void insertInvalidDatasetItemWorkspace() {
            var workspaceName = UUID.randomUUID().toString();
            var apiKey = UUID.randomUUID().toString();

            var workspaceId = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            UUID datasetItemId = createDatasetItem(TEST_WORKSPACE, API_KEY);

            var experimentItem = podamFactory.manufacturePojo(ExperimentItem.class).toBuilder()
                    .datasetItemId(datasetItemId)
                    .build();

            var request = podamFactory.manufacturePojo(ExperimentItemsBatch.class).toBuilder()
                    .experimentItems(Set.of(experimentItem))
                    .build();

            try (var actualResponse = client.target(getExperimentItemsPath())
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, apiKey)
                    .header(WORKSPACE_HEADER, workspaceName)
                    .post(Entity.json(request))) {

                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_CONFLICT);
                assertThat(actualResponse.hasEntity()).isTrue();
                assertThat(actualResponse.readEntity(ErrorMessage.class).getMessage())
                        .isEqualTo("Upserting experiment item with 'dataset_item_id' not belonging to the workspace");
            }
        }

        @Test
        void insertInvalidExperimentWorkspace() {
            var workspaceName = UUID.randomUUID().toString();
            var apiKey = UUID.randomUUID().toString();
            var workspaceId = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            Experiment experiment = generateExperiment();

            UUID experimentId = createAndAssert(experiment, API_KEY, TEST_WORKSPACE);

            var experimentItem = podamFactory.manufacturePojo(ExperimentItem.class).toBuilder()
                    .experimentId(experimentId)
                    .build();

            var request = podamFactory.manufacturePojo(ExperimentItemsBatch.class).toBuilder()
                    .experimentItems(Set.of(experimentItem))
                    .build();

            try (var actualResponse = client.target(getExperimentItemsPath())
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, apiKey)
                    .header(WORKSPACE_HEADER, workspaceName)
                    .post(Entity.json(request))) {

                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_CONFLICT);
                assertThat(actualResponse.hasEntity()).isTrue();
                assertThat(actualResponse.readEntity(ErrorMessage.class).getMessage())
                        .isEqualTo("Upserting experiment item with 'experiment_id' not belonging to the workspace");
            }
        }

        // The workspace checks query the database and the id checks do not, so only an item failing
        // both says which runs first. Without it the ordering is free to invert unnoticed: an id
        // check reporting first reads as a malformed request rather than one aimed elsewhere.
        @Test
        void insertInvalidExperimentWorkspaceAndInvalidId() {
            var workspaceName = UUID.randomUUID().toString();
            var apiKey = UUID.randomUUID().toString();
            var workspaceId = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            UUID experimentId = createAndAssert(generateExperiment(), API_KEY, TEST_WORKSPACE);

            var experimentItem = podamFactory.manufacturePojo(ExperimentItem.class).toBuilder()
                    .experimentId(experimentId)
                    .id(UUID.randomUUID())
                    .build();

            var request = podamFactory.manufacturePojo(ExperimentItemsBatch.class).toBuilder()
                    .experimentItems(Set.of(experimentItem))
                    .build();

            var expectedError = new ErrorMessage(HttpStatus.SC_CONFLICT,
                    "Upserting experiment item with 'experiment_id' not belonging to the workspace");

            try (var actualResponse = client.target(getExperimentItemsPath())
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, apiKey)
                    .header(WORKSPACE_HEADER, workspaceName)
                    .post(Entity.json(request))) {

                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_CONFLICT);
                assertThat(actualResponse.hasEntity()).isTrue();
                assertThat(actualResponse.readEntity(ErrorMessage.class)).isEqualTo(expectedError);
            }
        }

        private UUID createDatasetItem(String workspaceName, String apiKey) {
            var item = DatasetResourceClient.buildDatasetItem(podamFactory);

            var batch = DatasetResourceClient.buildDatasetItemBatch(podamFactory).toBuilder()
                    .items(List.of(item))
                    .datasetId(null)
                    .build();

            try (var actualResponse = client.target("%s/v1/private/datasets".formatted(baseURI))
                    .path("items")
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, apiKey)
                    .header(WORKSPACE_HEADER, workspaceName)
                    .put(Entity.json(batch))) {

                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_NO_CONTENT);
            }

            return item.id();
        }

        Stream<Arguments> insertInvalidId() {
            return Stream.of(
                    arguments(
                            podamFactory.manufacturePojo(ExperimentItem.class).toBuilder()
                                    .id(UUID.randomUUID())
                                    .build(),
                            "Experiment Item"),
                    arguments(
                            podamFactory.manufacturePojo(ExperimentItem.class).toBuilder()
                                    .experimentId(UUID.randomUUID())
                                    .build(),
                            "Experiment Item experiment"),
                    arguments(
                            podamFactory.manufacturePojo(ExperimentItem.class).toBuilder()
                                    .datasetItemId(UUID.randomUUID())
                                    .build(),
                            "Experiment Item datasetItem"),
                    arguments(
                            podamFactory.manufacturePojo(ExperimentItem.class).toBuilder()
                                    .traceId(UUID.randomUUID())
                                    .build(),
                            "Experiment Item trace"));
        }

        @ParameterizedTest
        @MethodSource
        void insertInvalidId(ExperimentItem experimentItem, String expectedErrorMessage) {
            var request = ExperimentItemsBatch.builder()
                    .experimentItems(Set.of(experimentItem)).build();
            var expectedError = new ErrorMessage(HttpStatus.SC_BAD_REQUEST, "Invalid UUID for id",
                    expectedErrorMessage + " id must be a version 7 UUID");

            try (var actualResponse = client.target(getExperimentItemsPath())
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, API_KEY)
                    .header(WORKSPACE_HEADER, TEST_WORKSPACE)
                    .post(Entity.json(request))) {

                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_BAD_REQUEST);

                var actualError = actualResponse.readEntity(ErrorMessage.class);

                assertThat(actualError).isEqualTo(expectedError);
            }
        }

        @ParameterizedTest
        @MethodSource("com.comet.opik.api.resources.utils.QuotaLimitTestUtils#quotaLimitsTestProvider")
        void testQuotasLimit_whenLimitIsEmptyOrNotReached_thenAcceptCreation(
                List<Quota> quotas, boolean isLimitReached) {
            var workspaceName = RandomStringUtils.secure().nextAlphanumeric(10);
            var workspaceId = UUID.randomUUID().toString();

            AuthTestUtils.mockTargetWorkspace(wireMock.server(), API_KEY, workspaceName, workspaceId, USER, quotas);

            var experimentItem = podamFactory.manufacturePojo(ExperimentItem.class);

            try (var actualResponse = experimentResourceClient.callCreateExperimentItem(Set.of(experimentItem), API_KEY,
                    workspaceName)) {
                if (isLimitReached) {
                    assertThat(actualResponse.getStatus()).isEqualTo(HttpStatus.SC_PAYMENT_REQUIRED);
                    var expectedError = new io.dropwizard.jersey.errors.ErrorMessage(HttpStatus.SC_PAYMENT_REQUIRED,
                            ERR_USAGE_LIMIT_EXCEEDED);
                    var actualError = actualResponse.readEntity(io.dropwizard.jersey.errors.ErrorMessage.class);
                    assertThat(actualError).isEqualTo(expectedError);
                } else {
                    assertThat(actualResponse.getStatus()).isEqualTo(HttpStatus.SC_NO_CONTENT);
                }
            }
        }
    }

    private void assertExperimentItems(List<ExperimentItem> actualExperimentItems, List<ExperimentItem> expectedItems) {
        String[] ignoringFields = Stream.concat(
                Arrays.stream(ExperimentTestAssertions.EXPERIMENT_ITEMS_IGNORED_FIELDS),
                Stream.of("id", "experimentId"))
                .toArray(String[]::new);

        ExperimentTestAssertions.assertExperimentResultsIgnoringFields(actualExperimentItems, expectedItems,
                ignoringFields);
    }

    @Nested
    @DisplayName("Get Feedback Score names")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class GetFeedbackScoreNames {

        @ParameterizedTest
        @ValueSource(booleans = {true, false})
        @DisplayName("when get feedback score names, then return feedback score names")
        void getFeedbackScoreNames__whenGetFeedbackScoreNames__thenReturnFeedbackScoreNames(boolean userExperimentId) {
            var apiKey = "apiKey-" + UUID.randomUUID();
            var workspaceName = "workspace-" + UUID.randomUUID();
            var workspaceId = UUID.randomUUID().toString();
            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            var project = podamFactory.manufacturePojo(Project.class);
            var projectId = projectResourceClient.createProject(project, apiKey, workspaceName);
            project = project.toBuilder().id(projectId).build();
            var names = PodamFactoryUtils.manufacturePojoList(podamFactory, String.class);
            var otherNames = PodamFactoryUtils.manufacturePojoList(podamFactory, String.class);

            // Create multiple values feedback scores
            var multipleValuesFeedbackScores = names.subList(0, names.size() - 1);
            var multipleValuesFeedbackScoreList = traceResourceClient.createMultiValueScores(
                    multipleValuesFeedbackScores, project, apiKey, workspaceName);
            var singleValueScores = traceResourceClient.createMultiValueScores(
                    List.of(names.getLast()), project, apiKey, workspaceName);

            // Create experiment, including experiment feedback scores
            var experiment = createExperimentsItems(
                    apiKey, workspaceName, multipleValuesFeedbackScoreList, singleValueScores);

            // Create unexpected feedback scores, both feedback and experiment scores
            var unexpectedProject = podamFactory.manufacturePojo(Project.class);
            var unexpectedScores = traceResourceClient.createMultiValueScores(
                    otherNames, unexpectedProject, apiKey, workspaceName);
            createExperimentsItems(apiKey, workspaceName, unexpectedScores, List.of());

            fetchAndAssertResponse(userExperimentId, experiment, names, otherNames, apiKey, workspaceName);
        }

        @Test
        @DisplayName("when test suite experiment has no feedback scores and no experiment_scores, then return empty")
        void getFeedbackScoreNames__testSuiteNoScores__thenReturnEmpty() {
            var apiKey = "apiKey-" + UUID.randomUUID();
            var workspaceName = "workspace-" + UUID.randomUUID();
            var workspaceId = UUID.randomUUID().toString();
            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            var experiment = experimentResourceClient.createPartialExperiment()
                    .evaluationMethod(EvaluationMethod.TEST_SUITE)
                    .experimentScores(null)
                    .optimizationId(null)
                    .build();
            experimentResourceClient.create(experiment, apiKey, workspaceName);

            var trace = podamFactory.manufacturePojo(Trace.class);
            traceResourceClient.batchCreateTraces(List.of(trace), apiKey, workspaceName);

            var item = podamFactory.manufacturePojo(ExperimentItem.class).toBuilder()
                    .experimentId(experiment.id())
                    .traceId(trace.id())
                    .build();
            experimentResourceClient.createExperimentItem(Set.of(item), apiKey, workspaceName);

            var actualEntity = experimentResourceClient.getFeedbackScoreNames(
                    List.of(experiment.id()), apiKey, workspaceName);
            assertThat(actualEntity.scores()).isEmpty();
        }

        @Test
        @DisplayName("when test suite experiment has experiment_scores but no feedback scores, then return experiment_scores only")
        void getFeedbackScoreNames__testSuiteWithExperimentScores__thenReturnExperimentScoresOnly() {
            var apiKey = "apiKey-" + UUID.randomUUID();
            var workspaceName = "workspace-" + UUID.randomUUID();
            var workspaceId = UUID.randomUUID().toString();
            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            var experimentScores = List.of(
                    ExperimentScore.builder().name("accuracy").value(new BigDecimal("0.95")).build(),
                    ExperimentScore.builder().name("latency").value(new BigDecimal("120.5")).build());

            var experiment = experimentResourceClient.createPartialExperiment()
                    .evaluationMethod(EvaluationMethod.TEST_SUITE)
                    .experimentScores(experimentScores)
                    .optimizationId(null)
                    .build();
            experimentResourceClient.create(experiment, apiKey, workspaceName);

            var trace = podamFactory.manufacturePojo(Trace.class);
            traceResourceClient.batchCreateTraces(List.of(trace), apiKey, workspaceName);

            var item = podamFactory.manufacturePojo(ExperimentItem.class).toBuilder()
                    .experimentId(experiment.id())
                    .traceId(trace.id())
                    .build();
            experimentResourceClient.createExperimentItem(Set.of(item), apiKey, workspaceName);

            var actualEntity = experimentResourceClient.getFeedbackScoreNames(
                    List.of(experiment.id()), apiKey, workspaceName);
            assertThat(actualEntity.scores())
                    .allMatch(score -> "experiment_scores".equals(score.type()));
            assertThat(actualEntity.scores())
                    .extracting(FeedbackScoreNames.ScoreName::name)
                    .containsExactlyInAnyOrder("accuracy", "latency");
        }

        @Test
        @DisplayName("when mixed experiment types, then return feedback scores from regular and experiment_scores from both")
        void getFeedbackScoreNames__mixedExperimentTypes__thenReturnCorrectScoreNames() {
            var apiKey = "apiKey-" + UUID.randomUUID();
            var workspaceName = "workspace-" + UUID.randomUUID();
            var workspaceId = UUID.randomUUID().toString();
            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            // Create regular experiment with feedback scores
            var regularExperiment = experimentResourceClient.createPartialExperiment()
                    .optimizationId(null)
                    .build();
            experimentResourceClient.create(regularExperiment, apiKey, workspaceName);

            var regularTrace = podamFactory.manufacturePojo(Trace.class);
            traceResourceClient.batchCreateTraces(List.of(regularTrace), apiKey, workspaceName);

            var regularItem = podamFactory.manufacturePojo(ExperimentItem.class).toBuilder()
                    .experimentId(regularExperiment.id())
                    .traceId(regularTrace.id())
                    .build();
            experimentResourceClient.createExperimentItem(Set.of(regularItem), apiKey, workspaceName);

            var feedbackScore = FeedbackScoreBatchItem.builder()
                    .id(regularTrace.id())
                    .projectName(regularTrace.projectName())
                    .name("hallucination")
                    .value(BigDecimal.ONE)
                    .source(ScoreSource.SDK)
                    .build();
            createScoreAndAssert(FeedbackScoreBatch.builder().scores(List.of(feedbackScore)).build(),
                    apiKey, workspaceName);

            // Create test suite experiment with no feedback scores
            var testSuiteExperiment = experimentResourceClient.createPartialExperiment()
                    .evaluationMethod(EvaluationMethod.TEST_SUITE)
                    .experimentScores(null)
                    .optimizationId(null)
                    .build();
            experimentResourceClient.create(testSuiteExperiment, apiKey, workspaceName);

            var evalTrace = podamFactory.manufacturePojo(Trace.class);
            traceResourceClient.batchCreateTraces(List.of(evalTrace), apiKey, workspaceName);

            var evalItem = podamFactory.manufacturePojo(ExperimentItem.class).toBuilder()
                    .experimentId(testSuiteExperiment.id())
                    .traceId(evalTrace.id())
                    .build();
            experimentResourceClient.createExperimentItem(Set.of(evalItem), apiKey, workspaceName);

            // Query both experiment IDs
            var actualEntity = experimentResourceClient.getFeedbackScoreNames(
                    List.of(regularExperiment.id(), testSuiteExperiment.id()), apiKey, workspaceName);
            var feedbackScoreNames = actualEntity.scores().stream()
                    .filter(score -> "feedback_scores".equals(score.type()))
                    .map(FeedbackScoreNames.ScoreName::name)
                    .toList();
            assertThat(feedbackScoreNames).containsExactly("hallucination");
        }

        @Test
        @DisplayName("when filtered by project_id, then return only scores from that project")
        void getFeedbackScoreNames__whenFilteredByProjectId__thenReturnOnlyProjectScores() {
            var apiKey = "apiKey-" + UUID.randomUUID();
            var workspaceName = "workspace-" + UUID.randomUUID();
            var workspaceId = UUID.randomUUID().toString();
            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            var projectA = podamFactory.manufacturePojo(Project.class);
            var projectAId = projectResourceClient.createProject(projectA, apiKey, workspaceName);
            projectA = projectA.toBuilder().id(projectAId).build();

            var projectB = podamFactory.manufacturePojo(Project.class);
            var projectBId = projectResourceClient.createProject(projectB, apiKey, workspaceName);
            projectB = projectB.toBuilder().id(projectBId).build();

            var scoreNamesA = PodamFactoryUtils.manufacturePojoList(podamFactory, String.class);
            var scoresA = traceResourceClient.createMultiValueScores(scoreNamesA, projectA, apiKey, workspaceName);
            createExperimentsItems(apiKey, workspaceName, scoresA, List.of());

            var scoreNamesB = PodamFactoryUtils.manufacturePojoList(podamFactory, String.class);
            var scoresB = traceResourceClient.createMultiValueScores(scoreNamesB, projectB, apiKey, workspaceName);
            createExperimentsItems(apiKey, workspaceName, scoresB, List.of());

            var actualEntity = experimentResourceClient.getFeedbackScoreNames(null, projectAId, apiKey, workspaceName);
            assertFeedbackScoreNames(actualEntity, scoreNamesA);
        }

    }

    private void fetchAndAssertResponse(
            boolean userExperimentId,
            Experiment experiment,
            List<String> names,
            List<String> otherNames,
            String apiKey,
            String workspaceName) {
        var webTarget = client.target(URL_TEMPLATE.formatted(baseURI))
                .path("feedback-scores")
                .path("names");
        if (userExperimentId) {
            var ids = JsonUtils.writeValueAsString(List.of(experiment.id()));
            webTarget = webTarget.queryParam("experiment_ids", ids);
        }
        try (var actualResponse = webTarget.request()
                .header(HttpHeaders.AUTHORIZATION, apiKey)
                .header(WORKSPACE_HEADER, workspaceName)
                .get()) {
            assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_OK);
            var actualEntity = actualResponse.readEntity(FeedbackScoreNames.class);
            if (userExperimentId) {
                var actualExperimentScores = actualEntity.scores().stream()
                        .filter(score -> "experiment_scores".equals(score.type()))
                        .map(FeedbackScoreNames.ScoreName::name)
                        .toList();
                var expectedExperimentScores = experiment.experimentScores().stream()
                        .map(ExperimentScore::name)
                        .toList();
                assertThat(actualExperimentScores).containsExactlyInAnyOrderElementsOf(expectedExperimentScores);
            }
            var expectedNames = userExperimentId
                    ? names
                    : Stream.of(names, otherNames).flatMap(List::stream).toList();
            assertFeedbackScoreNames(actualEntity, expectedNames);
        }
    }

    private Experiment createExperimentsItems(String apiKey,
            String workspaceName,
            List<List<FeedbackScoreBatchItem>> multipleValuesFeedbackScoreList,
            List<List<FeedbackScoreBatchItem>> singleValueScores) {
        var experiment = experimentResourceClient.createPartialExperiment().build();
        experimentResourceClient.create(experiment, apiKey, workspaceName);
        var experimentId = experiment.id();
        var experimentItems = Stream.of(multipleValuesFeedbackScoreList, singleValueScores)
                .flatMap(List::stream)
                .flatMap(List::stream)
                .map(FeedbackScoreItem::id)
                .distinct()
                .map(traceId -> podamFactory.manufacturePojo(ExperimentItem.class).toBuilder()
                        .traceId(traceId)
                        .experimentId(experimentId)
                        .build())
                .collect(Collectors.toSet());
        experimentResourceClient.createExperimentItem(experimentItems, apiKey, workspaceName);
        return experiment;
    }

    private void createAndAssert(ExperimentItemsBatch request, String apiKey, String workspaceName) {
        experimentResourceClient.createExperimentItem(request.experimentItems(), apiKey, workspaceName);
    }

    private void getAndAssert(ExperimentItem expectedExperimentItem, String workspaceName, String apiKey) {
        var id = expectedExperimentItem.id();
        try (var actualResponse = client.target(getExperimentItemsPath())
                .path(id.toString())
                .request()
                .header(HttpHeaders.AUTHORIZATION, apiKey)
                .header(WORKSPACE_HEADER, workspaceName)
                .get()) {

            assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_OK);

            var actualExperimentItem = actualResponse.readEntity(ExperimentItem.class);

            ExperimentTestAssertions.assertExperimentResults(actualExperimentItem, expectedExperimentItem, USER);
        }
    }

    private void getAndAssertNotFound(UUID id, String apiKey, String workspaceName) {
        var expectedError = new ErrorMessage(HttpStatus.SC_NOT_FOUND,
                "Not found experiment item with id '%s'".formatted(id));
        try (var actualResponse = client.target(getExperimentItemsPath())
                .path(id.toString())
                .request()
                .header(HttpHeaders.AUTHORIZATION, apiKey)
                .header(WORKSPACE_HEADER, workspaceName)
                .get()) {

            assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_NOT_FOUND);

            var actualError = actualResponse.readEntity(ErrorMessage.class);

            assertThat(actualError).isEqualTo(expectedError);
        }
    }

    private void streamAndAssert(
            ExperimentItemStreamRequest request,
            List<ExperimentItem> expectedExperimentItems,
            List<ExperimentItem> unexpectedExperimentItems,
            String apiKey,
            String workspaceName) {
        var actualExperimentItems = experimentResourceClient.streamExperimentItems(request, apiKey, workspaceName);
        ExperimentTestAssertions.assertExperimentResults(actualExperimentItems, expectedExperimentItems,
                unexpectedExperimentItems, USER);
    }

    private String getExperimentsPath() {
        return URL_TEMPLATE.formatted(baseURI);
    }

    private String getExperimentItemsPath() {
        return URL_TEMPLATE.formatted(baseURI) + ITEMS_PATH;
    }

    @Nested
    @DisplayName("Bulk Upload:")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class BulkUpload {

        @Test
        void experimentItemsBulk__whenProcessingValidBatch__thenReturnNoContent() {
            // given
            var dataset = buildDataset();
            var datasetId = datasetResourceClient.createDataset(dataset, API_KEY, TEST_WORKSPACE);
            var datasetItem = podamFactory.manufacturePojo(DatasetItem.class).toBuilder()
                    .datasetId(datasetId)
                    .build();

            datasetResourceClient.createDatasetItems(
                    DatasetItemBatch.builder()
                            .datasetName(dataset.name())
                            .items(List.of(datasetItem))
                            .build(),
                    TEST_WORKSPACE,
                    API_KEY);

            // Create a bulk upload request with a single item
            var trace = createTrace();
            UUID projectId = projectResourceClient.createProject(trace.projectName(), API_KEY, TEST_WORKSPACE);

            trace = trace.toBuilder()
                    .projectId(projectId)
                    .build();

            var span = creatrSpan().toBuilder()
                    .traceId(trace.id())
                    .projectName(trace.projectName())
                    .projectId(projectId)
                    .build();

            var feedbackScore = createScore();

            List<ExperimentItem> expectedItems = getExpectedItem(datasetItem, trace, feedbackScore, null);

            var experimentName = "Test Experiment " + RandomStringUtils.secure().nextAlphanumeric(20);
            var bulkRecord = ExperimentItemBulkRecord.builder()
                    .datasetItemId(datasetItem.id())
                    .trace(trace)
                    .spans(List.of(span))
                    .feedbackScores(List.of(feedbackScore))
                    .build();

            var bulkUpload = ExperimentItemBulkUpload.builder()
                    .experimentName(experimentName)
                    .datasetName(dataset.name())
                    .items(List.of(bulkRecord))
                    .build();

            // when
            experimentResourceClient.bulkUploadExperimentItem(bulkUpload, API_KEY, TEST_WORKSPACE);

            // then
            List<ExperimentItem> actualExperimentItems = experimentResourceClient.getExperimentItems(experimentName,
                    API_KEY, TEST_WORKSPACE);

            assertExperimentItems(actualExperimentItems, expectedItems);
        }

        @Test
        @DisplayName("when an item has a trace but spans is omitted, then the request succeeds without an NPE")
        void experimentItemsBulk__whenTraceProvidedButSpansOmitted__thenReturnNoContent() {
            // given
            var datasetWithItem = createDatasetWithItem();

            var trace = createTrace();
            UUID projectId = projectResourceClient.createProject(trace.projectName(), API_KEY, TEST_WORKSPACE);
            trace = trace.toBuilder()
                    .projectId(projectId)
                    .build();

            var feedbackScore = createScore();

            List<ExperimentItem> expectedItems = getExpectedItem(datasetWithItem.item(), trace, feedbackScore, null);

            var experimentName = newExperimentName();
            var bulkRecord = ExperimentItemBulkRecord.builder()
                    .datasetItemId(datasetWithItem.item().id())
                    .trace(trace)
                    .feedbackScores(List.of(feedbackScore))
                    .build();

            var bulkUpload = ExperimentItemBulkUpload.builder()
                    .experimentName(experimentName)
                    .datasetName(datasetWithItem.datasetName())
                    .items(List.of(bulkRecord))
                    .build();

            // when
            experimentResourceClient.bulkUploadExperimentItem(bulkUpload, API_KEY, TEST_WORKSPACE);

            // then
            List<ExperimentItem> actualExperimentItems = experimentResourceClient.getExperimentItems(experimentName,
                    API_KEY, TEST_WORKSPACE);

            assertExperimentItems(actualExperimentItems, expectedItems);
        }

        private List<ExperimentItem> getExpectedItem(DatasetItem datasetItem, Trace trace,
                FeedbackScore feedbackScore, JsonNode evaluateTaskResult) {
            return List.of(
                    ExperimentItem.builder()
                            .datasetItemId(datasetItem.id())
                            .traceId(Optional.ofNullable(trace).map(Trace::id).orElse(null))
                            .projectId(Optional.ofNullable(trace).map(Trace::projectId).orElse(null))
                            .duration(Optional.ofNullable(trace)
                                    .map(t -> DurationUtils.getDurationInMillisWithSubMilliPrecision(t.startTime(),
                                            t.endTime()))
                                    .orElse(0.0))
                            .input(Optional.ofNullable(trace).map(Trace::input).orElse(null))
                            .output(Optional.ofNullable(trace).map(Trace::output).orElse(evaluateTaskResult))
                            .feedbackScores(List.of(feedbackScore))
                            .createdAt(Optional.ofNullable(trace).map(Trace::createdAt).orElse(null))
                            .lastUpdatedAt(Optional.ofNullable(trace).map(Trace::lastUpdatedAt).orElse(null))
                            .createdBy(USER)
                            .lastUpdatedBy(USER)
                            .traceVisibilityMode(trace == null ? VisibilityMode.HIDDEN : VisibilityMode.DEFAULT)
                            .executionPolicy(ExecutionPolicy.DEFAULT)
                            .build());
        }

        private FeedbackScore createScore() {
            return podamFactory.manufacturePojo(FeedbackScore.class).toBuilder()
                    .createdBy(USER)
                    .lastUpdatedBy(USER)
                    .build();
        }

        private record BulkDataset(String datasetName, DatasetItem item) {
        }

        private BulkDataset createDatasetWithItem() {
            var dataset = buildDataset();
            var datasetId = datasetResourceClient.createDataset(dataset, API_KEY, TEST_WORKSPACE);
            var datasetItem = podamFactory.manufacturePojo(DatasetItem.class).toBuilder()
                    .datasetId(datasetId)
                    .build();
            datasetResourceClient.createDatasetItems(
                    DatasetItemBatch.builder().datasetName(dataset.name())
                            .items(List.of(datasetItem)).build(),
                    TEST_WORKSPACE, API_KEY);
            return new BulkDataset(dataset.name(), datasetItem);
        }

        /**
         * An experiment created without a {@code project_name} stores no project of its own, and its effective
         * project comes from the traces its items point at. Bulk ingestion reads that project back to decide two things:
         * whether an explicit {@code project_name} agrees with the experiment, and - when none is given - which
         * project the new traces land in. Reading the bare stored column instead makes such an experiment look
         * projectless, which turns the correct {@code project_name} into a 409.
         */
        @Test
        void experimentItemsBulk__whenEffectiveProjectComesFromTrace__thenMatchingProjectNameIsAccepted() {
            var datasetWithItem = createDatasetWithItem();
            var projectName = newProjectName();
            var experimentName = newExperimentName();

            // createPartialExperiment already leaves projectName and projectId null, so the experiment stores
            // no project of its own.
            var experimentId = experimentResourceClient.create(
                    experimentResourceClient.createPartialExperiment()
                            .datasetName(datasetWithItem.datasetName())
                            .name(experimentName)
                            .build(),
                    API_KEY, TEST_WORKSPACE);

            // Its only item's trace lives in projectName, so that is the experiment's effective project.
            var trace = createTrace().toBuilder().projectName(projectName).build();
            traceResourceClient.batchCreateTraces(List.of(trace), API_KEY, TEST_WORKSPACE);
            experimentResourceClient.createExperimentItem(Set.of(ExperimentItem.builder()
                    .experimentId(experimentId)
                    .datasetItemId(datasetWithItem.item().id())
                    .traceId(trace.id())
                    .build()), API_KEY, TEST_WORKSPACE);

            var bulkUpload = ExperimentItemBulkUpload.builder()
                    .experimentName(experimentName)
                    .datasetName(datasetWithItem.datasetName())
                    .experimentId(experimentId)
                    .projectName(projectName)
                    .items(List.of(ExperimentItemBulkRecord.builder()
                            .datasetItemId(datasetWithItem.item().id())
                            .trace(createTrace().toBuilder().projectName(projectName).build())
                            .build()))
                    .build();

            try (var response = experimentResourceClient.callExperimentItemBulkUpload(bulkUpload, API_KEY,
                    TEST_WORKSPACE)) {
                var body = response.hasEntity() ? response.readEntity(String.class) : "";
                assertThat(response.getStatus())
                        .as("the request names the experiment's own effective project, so it is not a mismatch: %s",
                                body)
                        .isEqualTo(HttpStatus.SC_NO_CONTENT);
            }
        }

        /**
         * The effective project comes from the item's <b>trace</b>, not from the denormalized
         * {@code experiment_items.project_id}. The two differ when an item names one project while its trace was
         * logged in another, and the read model derives from the traces, so reading the column instead inverts
         * which {@code project_name} bulk ingestion accepts.
         */
        @Test
        void experimentItemsBulk__whenItemNamesADifferentProjectThanItsTrace__thenTheTracesProjectWins() {
            var datasetWithItem = createDatasetWithItem();
            var itemNamedProject = newProjectName();
            var traceProject = newProjectName();
            var experimentName = newExperimentName();

            var experimentId = experimentResourceClient.create(
                    experimentResourceClient.createPartialExperiment()
                            .datasetName(datasetWithItem.datasetName())
                            .name(experimentName)
                            .build(),
                    API_KEY, TEST_WORKSPACE);

            var trace = createTrace().toBuilder().projectName(traceProject).build();
            traceResourceClient.batchCreateTraces(List.of(trace), API_KEY, TEST_WORKSPACE);
            experimentResourceClient.createExperimentItem(Set.of(ExperimentItem.builder()
                    .experimentId(experimentId)
                    .datasetItemId(datasetWithItem.item().id())
                    .traceId(trace.id())
                    .projectName(itemNamedProject)
                    .build()), API_KEY, TEST_WORKSPACE);

            // Accepted, and the trace is persisted under the project it named - a 204 alone would not see
            // where it landed.
            var ingested = createTrace().toBuilder().projectName(traceProject).build();
            experimentResourceClient.bulkUploadExperimentItem(
                    bulkUpload(experimentId, experimentName, datasetWithItem.datasetName(),
                            datasetWithItem.item().id(), traceProject, ingested),
                    API_KEY, TEST_WORKSPACE);
            assertThat(traceResourceClient.getById(ingested.id(), TEST_WORKSPACE, API_KEY).projectId())
                    .as("the trace's project is the experiment's effective project")
                    .isEqualTo(seedProjectId(trace));

            assertThat(bulkStatus(experimentId, experimentName, datasetWithItem, itemNamedProject))
                    .as("the project the item merely named is not")
                    .isEqualTo(HttpStatus.SC_CONFLICT);
        }

        /**
         * With traces in several projects both this query and the read model pick arbitrarily - the read model
         * takes {@code groupUniqArrayIf(...)[1]} off a set whose order is undefined - so the property to pin is
         * that the answer is one of the experiment's own trace projects, never something else.
         */
        @Test
        void experimentItemsBulk__whenTracesSpanTwoProjects__thenOneOfThemIsTheEffectiveProject() {
            var dataset = buildDataset();
            var datasetId = datasetResourceClient.createDataset(dataset, API_KEY, TEST_WORKSPACE);
            var datasetItems = PodamFactoryUtils.manufacturePojoList(podamFactory, DatasetItem.class).subList(0, 2)
                    .stream().map(item -> item.toBuilder().datasetId(datasetId).build()).toList();
            datasetResourceClient.createDatasetItems(DatasetItemBatch.builder().datasetName(dataset.name())
                    .items(datasetItems).build(), TEST_WORKSPACE, API_KEY);

            var projectA = newProjectName();
            var projectB = newProjectName();
            var experimentName = newExperimentName();
            var experimentId = experimentResourceClient.create(
                    experimentResourceClient.createPartialExperiment()
                            .datasetName(dataset.name()).name(experimentName).build(),
                    API_KEY, TEST_WORKSPACE);

            var traceA = createTrace().toBuilder().projectName(projectA).build();
            var traceB = createTrace().toBuilder().projectName(projectB).build();
            traceResourceClient.batchCreateTraces(List.of(traceA, traceB), API_KEY, TEST_WORKSPACE);
            experimentResourceClient.createExperimentItem(Set.of(
                    ExperimentItem.builder().experimentId(experimentId)
                            .datasetItemId(datasetItems.getFirst().id()).traceId(traceA.id()).build(),
                    ExperimentItem.builder().experimentId(experimentId)
                            .datasetItemId(datasetItems.getLast().id()).traceId(traceB.id()).build()),
                    API_KEY, TEST_WORKSPACE);

            // An unrelated project always conflicts, and the message names whichever project was resolved.
            var unrelated = newProjectName();
            try (var response = experimentResourceClient.callExperimentItemBulkUpload(
                    bulkUpload(experimentId, experimentName, dataset.name(), datasetItems.getFirst().id(), unrelated),
                    API_KEY, TEST_WORKSPACE)) {
                assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_CONFLICT);
                assertThat(response.readEntity(io.dropwizard.jersey.errors.ErrorMessage.class).getMessage())
                        .as("the resolved project is one of the experiment's own trace projects")
                        .containsAnyOf("'%s'".formatted(projectA), "'%s'".formatted(projectB));
            }
        }

        /**
         * Nothing to derive the project from, so nothing to conflict with: an explicit project_name is accepted,
         * as it is on the read model.
         */
        @Test
        void experimentItemsBulk__whenExperimentHasNoItemsYet__thenAnyProjectNameIsAccepted() {
            var datasetWithItem = createDatasetWithItem();
            var experimentName = newExperimentName();
            var experimentId = experimentResourceClient.create(
                    experimentResourceClient.createPartialExperiment()
                            .datasetName(datasetWithItem.datasetName()).name(experimentName).build(),
                    API_KEY, TEST_WORKSPACE);

            assertThat(bulkStatus(experimentId, experimentName, datasetWithItem, newProjectName()))
                    .isEqualTo(HttpStatus.SC_NO_CONTENT);
        }

        /**
         * A stored project short-circuits the fallback entirely, so it still decides the match.
         */
        @Test
        void experimentItemsBulk__whenExperimentStoresItsOwnProject__thenThatProjectDecidesTheMatch() {
            var datasetWithItem = createDatasetWithItem();
            var storedProject = newProjectName();
            var experimentName = newExperimentName();
            var experimentId = experimentResourceClient.create(
                    experimentResourceClient.createPartialExperiment()
                            .datasetName(datasetWithItem.datasetName())
                            .name(experimentName)
                            .projectName(storedProject)
                            .build(),
                    API_KEY, TEST_WORKSPACE);

            assertThat(bulkStatus(experimentId, experimentName, datasetWithItem, storedProject))
                    .isEqualTo(HttpStatus.SC_NO_CONTENT);
            assertThat(bulkStatus(experimentId, experimentName, datasetWithItem, newProjectName()))
                    .isEqualTo(HttpStatus.SC_CONFLICT);
        }

        /**
         * The other half of the effective project: with no {@code project_name} on the request the project is
         * reused from the experiment, so the ingested trace must land in the experiment's own project rather
         * than in the default one. A status code cannot see that - it is asserted on the persisted trace.
         */
        @Test
        void experimentItemsBulk__whenNoProjectNameIsGiven__thenTheTraceLandsInTheExperimentsProject() {
            var datasetWithItem = createDatasetWithItem();
            var traceProject = newProjectName();
            var experimentName = newExperimentName();

            var experimentId = experimentResourceClient.create(
                    experimentResourceClient.createPartialExperiment()
                            .datasetName(datasetWithItem.datasetName()).name(experimentName).build(),
                    API_KEY, TEST_WORKSPACE);

            var seedTrace = createTrace().toBuilder().projectName(traceProject).build();
            traceResourceClient.batchCreateTraces(List.of(seedTrace), API_KEY, TEST_WORKSPACE);
            experimentResourceClient.createExperimentItem(Set.of(ExperimentItem.builder()
                    .experimentId(experimentId)
                    .datasetItemId(datasetWithItem.item().id())
                    .traceId(seedTrace.id())
                    .build()), API_KEY, TEST_WORKSPACE);

            var ingested = createTrace().toBuilder().projectName(null).build();
            experimentResourceClient.bulkUploadExperimentItem(
                    bulkUpload(experimentId, experimentName, datasetWithItem.datasetName(),
                            datasetWithItem.item().id(), null, ingested),
                    API_KEY, TEST_WORKSPACE);

            assertThat(traceResourceClient.getById(ingested.id(), TEST_WORKSPACE, API_KEY).projectId())
                    .as("reused into the experiment's own project, not re-homed to the default one")
                    .isEqualTo(seedProjectId(seedTrace));
        }

        private int bulkStatus(UUID experimentId, String experimentName, BulkDataset dataset, String projectName) {
            try (var response = experimentResourceClient.callExperimentItemBulkUpload(
                    bulkUpload(experimentId, experimentName, dataset.datasetName(), dataset.item().id(), projectName),
                    API_KEY, TEST_WORKSPACE)) {
                return response.getStatus();
            }
        }

        private ExperimentItemBulkUpload bulkUpload(UUID experimentId, String experimentName, String datasetName,
                UUID datasetItemId, String projectName) {
            return bulkUpload(experimentId, experimentName, datasetName, datasetItemId, projectName,
                    createTrace().toBuilder().projectName(projectName).build());
        }

        private ExperimentItemBulkUpload bulkUpload(UUID experimentId, String experimentName, String datasetName,
                UUID datasetItemId, String projectName, Trace trace) {
            return ExperimentItemBulkUpload.builder()
                    .experimentName(experimentName)
                    .datasetName(datasetName)
                    .experimentId(experimentId)
                    .projectName(projectName)
                    .items(List.of(ExperimentItemBulkRecord.builder()
                            .datasetItemId(datasetItemId)
                            .trace(trace)
                            .build()))
                    .build();
        }

        /**
         * The project the experiment's seed trace was logged in, read back so assertions compare ids rather
         * than assuming how a name resolves.
         */
        private UUID seedProjectId(Trace seedTrace) {
            return traceResourceClient.getById(seedTrace.id(), TEST_WORKSPACE, API_KEY).projectId();
        }

        private String newExperimentName() {
            return "Test Experiment " + RandomStringUtils.secure().nextAlphanumeric(20);
        }

        private String newProjectName() {
            return "project-" + RandomStringUtils.secure().nextAlphanumeric(20);
        }

        private Span creatrSpan() {
            Instant now = Instant.now();
            return podamFactory.manufacturePojo(Span.class).toBuilder()
                    .startTime(now)
                    .endTime(now.plusSeconds(1))
                    .usage(null)
                    .totalEstimatedCost(null)
                    .createdBy(USER)
                    .lastUpdatedBy(USER)
                    .build();
        }

        private Trace createTrace() {
            Instant now = Instant.now();
            return podamFactory.manufacturePojo(Trace.class).toBuilder()
                    .startTime(now)
                    .endTime(now.plusSeconds(1))
                    .usage(null)
                    .totalEstimatedCost(null)
                    .createdBy(USER)
                    .lastUpdatedBy(USER)
                    .build();
        }

        @Test
        void experimentItemsBulk__whenProcessingBatchWithNoTraceButWithFeedbackScores__thenReturnNoContent() {
            // given
            var datasetWithItem = createDatasetWithItem();

            var feedbackScore = createScore();

            List<ExperimentItem> expectedItems = getExpectedItem(datasetWithItem.item(), null, feedbackScore, null);

            var experimentName = newExperimentName();
            var bulkItemRecord = ExperimentItemBulkRecord.builder()
                    .datasetItemId(datasetWithItem.item().id())
                    .feedbackScores(List.of(feedbackScore))
                    .build();

            var bulkUploadRequest = ExperimentItemBulkUpload.builder()
                    .experimentName(experimentName)
                    .datasetName(datasetWithItem.datasetName())
                    .items(List.of(bulkItemRecord))
                    .build();

            // when
            experimentResourceClient.bulkUploadExperimentItem(bulkUploadRequest, API_KEY, TEST_WORKSPACE);

            // then
            List<ExperimentItem> actualExperimentItems = experimentResourceClient.getExperimentItems(experimentName,
                    API_KEY, TEST_WORKSPACE);

            // No project_name on the request: the auto-created trace and its experiment item land in the default project.
            UUID defaultProjectId = projectResourceClient.getByName(ProjectService.DEFAULT_PROJECT, API_KEY,
                    TEST_WORKSPACE).id();
            expectedItems = expectedItems.stream()
                    .map(item -> item.toBuilder().projectId(defaultProjectId).build())
                    .toList();

            ExperimentTestAssertions.assertExperimentResultsIgnoringFields(actualExperimentItems, expectedItems,
                    ExperimentTestAssertions.BULK_EXPERIMENT_ITEMS_IGNORED_FIELDS);

            Trace trace = traceResourceClient.getById(actualExperimentItems.getFirst().traceId(), TEST_WORKSPACE,
                    API_KEY);

            assertThat(trace).isNotNull();
            assertThat(trace.visibilityMode()).isEqualTo(VisibilityMode.HIDDEN);
        }

        @Test
        @DisplayName("when items have no trace and project_name is provided, then auto-created traces use that project without a deprecation header")
        void experimentItemsBulk__whenNoTraceAndProjectNameProvided__thenTracesUseProjectAndNoDeprecationHeader() {
            // given
            var datasetWithItem = createDatasetWithItem();

            var projectName = newProjectName();
            UUID projectId = projectResourceClient.createProject(projectName, API_KEY, TEST_WORKSPACE);

            var experimentName = newExperimentName();
            var bulkItemRecord = ExperimentItemBulkRecord.builder()
                    .datasetItemId(datasetWithItem.item().id())
                    .evaluateTaskResult(JsonUtils.readTree("{\"answer\": \"42\"}"))
                    .feedbackScores(List.of(createScore()))
                    .build();
            var bulkUploadRequest = ExperimentItemBulkUpload.builder()
                    .experimentName(experimentName)
                    .datasetName(datasetWithItem.datasetName())
                    .projectName(projectName)
                    .items(List.of(bulkItemRecord))
                    .build();

            // when
            try (var response = experimentResourceClient.callExperimentItemBulkUpload(bulkUploadRequest, API_KEY,
                    TEST_WORKSPACE)) {
                // then
                assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_NO_CONTENT);
                assertThat(response.getHeaderString(RequestContext.WORKSPACE_FALLBACK_HEADER)).isNull();
            }

            List<ExperimentItem> actualExperimentItems = experimentResourceClient.getExperimentItems(experimentName,
                    API_KEY, TEST_WORKSPACE);
            assertThat(actualExperimentItems).hasSize(1);

            Trace trace = traceResourceClient.getById(actualExperimentItems.getFirst().traceId(), TEST_WORKSPACE,
                    API_KEY);
            assertThat(trace.projectId()).isEqualTo(projectId);
            assertThat(trace.visibilityMode()).isEqualTo(VisibilityMode.HIDDEN);
        }

        @Test
        @DisplayName("when items have no trace and no project_name, then auto-created traces use the default project and a deprecation header is returned")
        void experimentItemsBulk__whenNoTraceAndNoProjectName__thenDefaultProjectAndDeprecationHeader() {
            // given
            var datasetWithItem = createDatasetWithItem();

            var experimentName = newExperimentName();
            var bulkItemRecord = ExperimentItemBulkRecord.builder()
                    .datasetItemId(datasetWithItem.item().id())
                    .evaluateTaskResult(JsonUtils.readTree("{\"answer\": \"42\"}"))
                    .feedbackScores(List.of(createScore()))
                    .build();
            var bulkUploadRequest = ExperimentItemBulkUpload.builder()
                    .experimentName(experimentName)
                    .datasetName(datasetWithItem.datasetName())
                    .items(List.of(bulkItemRecord))
                    .build();

            // when
            try (var response = experimentResourceClient.callExperimentItemBulkUpload(bulkUploadRequest, API_KEY,
                    TEST_WORKSPACE)) {
                // then
                assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_NO_CONTENT);
                assertThat(response.getHeaderString(RequestContext.WORKSPACE_FALLBACK_HEADER))
                        .isNotNull()
                        .contains(ProjectService.DEFAULT_PROJECT);
            }

            List<ExperimentItem> actualExperimentItems = experimentResourceClient.getExperimentItems(experimentName,
                    API_KEY, TEST_WORKSPACE);
            assertThat(actualExperimentItems).hasSize(1);

            Project defaultProject = projectResourceClient.getByName(ProjectService.DEFAULT_PROJECT, API_KEY,
                    TEST_WORKSPACE);
            Trace trace = traceResourceClient.getById(actualExperimentItems.getFirst().traceId(), TEST_WORKSPACE,
                    API_KEY);
            assertThat(trace.projectId()).isEqualTo(defaultProject.id());
        }

        @Test
        @DisplayName("when project_name is provided on the request but not on an item trace, then the trace inherits the request project")
        void experimentItemsBulk__whenProjectNameOnRequestButNotOnTrace__thenTraceInheritsRequestProject() {
            // given
            var datasetWithItem = createDatasetWithItem();

            var projectName = newProjectName();
            UUID projectId = projectResourceClient.createProject(projectName, API_KEY, TEST_WORKSPACE);

            // explicit trace without its own project_name
            var trace = createTrace().toBuilder()
                    .projectName(null)
                    .projectId(null)
                    .build();

            var experimentName = newExperimentName();
            var bulkItemRecord = ExperimentItemBulkRecord.builder()
                    .datasetItemId(datasetWithItem.item().id())
                    .trace(trace)
                    .feedbackScores(List.of(createScore()))
                    .build();
            var bulkUploadRequest = ExperimentItemBulkUpload.builder()
                    .experimentName(experimentName)
                    .datasetName(datasetWithItem.datasetName())
                    .projectName(projectName)
                    .items(List.of(bulkItemRecord))
                    .build();

            // when
            try (var response = experimentResourceClient.callExperimentItemBulkUpload(bulkUploadRequest, API_KEY,
                    TEST_WORKSPACE)) {
                // then
                assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_NO_CONTENT);
                assertThat(response.getHeaderString(RequestContext.WORKSPACE_FALLBACK_HEADER)).isNull();
            }

            List<ExperimentItem> actualExperimentItems = experimentResourceClient.getExperimentItems(experimentName,
                    API_KEY, TEST_WORKSPACE);
            assertThat(actualExperimentItems).hasSize(1);

            Trace actualTrace = traceResourceClient.getById(actualExperimentItems.getFirst().traceId(), TEST_WORKSPACE,
                    API_KEY);
            assertThat(actualTrace.projectId()).isEqualTo(projectId);
        }

        @Test
        @DisplayName("when an item trace project_name differs from the request project_name, then return unprocessable entity")
        void experimentItemsBulk__whenTraceProjectNameMismatchesRequestProjectName__thenReturnUnprocessableEntity() {
            // given
            var requestProjectName = newProjectName();
            var trace = createTrace().toBuilder()
                    .projectName("other-" + RandomStringUtils.secure().nextAlphanumeric(20))
                    .build();

            var bulkUploadRequest = ExperimentItemBulkUpload.builder()
                    .experimentName(newExperimentName())
                    .datasetName("Test Dataset")
                    .projectName(requestProjectName)
                    .items(List.of(ExperimentItemBulkRecord.builder()
                            .datasetItemId(podamFactory.manufacturePojo(UUID.class))
                            .trace(trace)
                            .build()))
                    .build();

            // when
            try (var response = experimentResourceClient.callExperimentItemBulkUpload(bulkUploadRequest, API_KEY,
                    TEST_WORKSPACE)) {
                // then
                assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_UNPROCESSABLE_ENTITY);
                var errorMessage = response.readEntity(com.comet.opik.api.error.ErrorMessage.class);
                assertThat(errorMessage.errors())
                        .contains("items trace project_name must match the request project_name");
            }
        }

        @Test
        @DisplayName("when no project_name and an item trace has no project, then the trace lands in the default project with a deprecation header")
        void experimentItemsBulk__whenNoProjectNameAndTraceWithoutProject__thenDefaultProjectAndDeprecationHeader() {
            // given
            var datasetWithItem = createDatasetWithItem();

            // explicit trace without its own project_name and no request-level project_name
            var trace = createTrace().toBuilder()
                    .projectName(null)
                    .projectId(null)
                    .build();

            var experimentName = newExperimentName();
            var bulkUploadRequest = ExperimentItemBulkUpload.builder()
                    .experimentName(experimentName)
                    .datasetName(datasetWithItem.datasetName())
                    .items(List.of(ExperimentItemBulkRecord.builder()
                            .datasetItemId(datasetWithItem.item().id())
                            .trace(trace)
                            .feedbackScores(List.of(createScore()))
                            .build()))
                    .build();

            // when
            try (var response = experimentResourceClient.callExperimentItemBulkUpload(bulkUploadRequest, API_KEY,
                    TEST_WORKSPACE)) {
                // then
                assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_NO_CONTENT);
                assertThat(response.getHeaderString(RequestContext.WORKSPACE_FALLBACK_HEADER))
                        .isNotNull()
                        .contains(ProjectService.DEFAULT_PROJECT);
            }

            List<ExperimentItem> actualExperimentItems = experimentResourceClient.getExperimentItems(experimentName,
                    API_KEY, TEST_WORKSPACE);
            assertThat(actualExperimentItems).hasSize(1);

            Project defaultProject = projectResourceClient.getByName(ProjectService.DEFAULT_PROJECT, API_KEY,
                    TEST_WORKSPACE);
            Trace actualTrace = traceResourceClient.getById(actualExperimentItems.getFirst().traceId(), TEST_WORKSPACE,
                    API_KEY);
            assertThat(actualTrace.projectId()).isEqualTo(defaultProject.id());
        }

        @Test
        @DisplayName("when no project_name but an item trace has its own project, then the trace keeps its project and no deprecation header is returned")
        void experimentItemsBulk__whenNoProjectNameButTraceHasOwnProject__thenTraceKeepsProjectAndNoDeprecationHeader() {
            // given
            var datasetWithItem = createDatasetWithItem();

            var projectName = newProjectName();
            UUID projectId = projectResourceClient.createProject(projectName, API_KEY, TEST_WORKSPACE);

            // trace carries its own project and there is no request-level project_name -> no fallback, no warning
            var trace = createTrace().toBuilder()
                    .projectName(projectName)
                    .projectId(null)
                    .build();

            var experimentName = newExperimentName();
            var bulkUploadRequest = ExperimentItemBulkUpload.builder()
                    .experimentName(experimentName)
                    .datasetName(datasetWithItem.datasetName())
                    .items(List.of(ExperimentItemBulkRecord.builder()
                            .datasetItemId(datasetWithItem.item().id())
                            .trace(trace)
                            .feedbackScores(List.of(createScore()))
                            .build()))
                    .build();

            // when
            try (var response = experimentResourceClient.callExperimentItemBulkUpload(bulkUploadRequest, API_KEY,
                    TEST_WORKSPACE)) {
                // then
                assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_NO_CONTENT);
                assertThat(response.getHeaderString(RequestContext.WORKSPACE_FALLBACK_HEADER)).isNull();
            }

            List<ExperimentItem> actualExperimentItems = experimentResourceClient.getExperimentItems(experimentName,
                    API_KEY, TEST_WORKSPACE);
            assertThat(actualExperimentItems).hasSize(1);

            Trace actualTrace = traceResourceClient.getById(actualExperimentItems.getFirst().traceId(), TEST_WORKSPACE,
                    API_KEY);
            assertThat(actualTrace.projectId()).isEqualTo(projectId);
        }

        @Test
        @DisplayName("when project_name is provided and the experiment and dataset don't exist, then both are created in that project")
        void experimentItemsBulk__whenProjectNameProvidedAndExperimentAndDatasetDoNotExist__thenBothCreatedInProject() {
            // given — project exists (so we know its id), but dataset and experiment do not
            var projectName = newProjectName();
            UUID projectId = projectResourceClient.createProject(projectName, API_KEY, TEST_WORKSPACE);

            var datasetName = "dataset-" + RandomStringUtils.secure().nextAlphanumeric(20);
            var experimentName = newExperimentName();

            var bulkUploadRequest = ExperimentItemBulkUpload.builder()
                    .experimentName(experimentName)
                    .datasetName(datasetName)
                    .projectName(projectName)
                    .items(List.of(ExperimentItemBulkRecord.builder()
                            .datasetItemId(podamFactory.manufacturePojo(UUID.class))
                            .evaluateTaskResult(JsonUtils.readTree("{\"answer\": \"42\"}"))
                            .feedbackScores(List.of(createScore()))
                            .build()))
                    .build();

            // when
            try (var response = experimentResourceClient.callExperimentItemBulkUpload(bulkUploadRequest, API_KEY,
                    TEST_WORKSPACE)) {
                // then
                assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_NO_CONTENT);
                assertThat(response.getHeaderString(RequestContext.WORKSPACE_FALLBACK_HEADER)).isNull();
            }

            List<ExperimentItem> actualExperimentItems = experimentResourceClient.getExperimentItems(experimentName,
                    API_KEY, TEST_WORKSPACE);
            assertThat(actualExperimentItems).hasSize(1);

            // the experiment was created in the requested project
            Experiment experiment = experimentResourceClient.getExperiment(
                    actualExperimentItems.getFirst().experimentId(), API_KEY, TEST_WORKSPACE);
            assertThat(experiment.projectId()).isEqualTo(projectId);

            // the dataset was created in the requested project
            Dataset dataset = datasetResourceClient.getDatasetByIdentifier(
                    DatasetIdentifier.builder().datasetName(datasetName).build(), API_KEY, TEST_WORKSPACE);
            assertThat(dataset).isNotNull();
            assertThat(dataset.name()).isEqualTo(datasetName);
            assertThat(dataset.projectId()).isEqualTo(projectId);

            // and the auto-created trace landed in the same project
            Trace trace = traceResourceClient.getById(actualExperimentItems.getFirst().traceId(), TEST_WORKSPACE,
                    API_KEY);
            assertThat(trace.projectId()).isEqualTo(projectId);
        }

        @Test
        @DisplayName("when project_name is provided and an item has spans, then the spans land in the request project (same as their trace)")
        void experimentItemsBulk__whenProjectNameProvidedAndItemHasSpans__thenSpansLandInRequestProject() {
            // given
            var datasetWithItem = createDatasetWithItem();

            var projectName = newProjectName();
            UUID projectId = projectResourceClient.createProject(projectName, API_KEY, TEST_WORKSPACE);

            // trace and span without their own project — both should inherit the request project
            var trace = createTrace().toBuilder()
                    .projectName(null)
                    .projectId(null)
                    .build();
            var span = creatrSpan().toBuilder()
                    .traceId(trace.id())
                    .projectName(null)
                    .projectId(null)
                    .build();

            var experimentName = newExperimentName();
            var bulkUploadRequest = ExperimentItemBulkUpload.builder()
                    .experimentName(experimentName)
                    .datasetName(datasetWithItem.datasetName())
                    .projectName(projectName)
                    .items(List.of(ExperimentItemBulkRecord.builder()
                            .datasetItemId(datasetWithItem.item().id())
                            .trace(trace)
                            .spans(List.of(span))
                            .build()))
                    .build();

            // when
            try (var response = experimentResourceClient.callExperimentItemBulkUpload(bulkUploadRequest, API_KEY,
                    TEST_WORKSPACE)) {
                // then
                assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_NO_CONTENT);
                assertThat(response.getHeaderString(RequestContext.WORKSPACE_FALLBACK_HEADER)).isNull();
            }

            // both the trace and its span land in the request project
            Trace actualTrace = traceResourceClient.getById(trace.id(), TEST_WORKSPACE, API_KEY);
            assertThat(actualTrace.projectId()).isEqualTo(projectId);

            Span actualSpan = spanResourceClient.getById(span.id(), TEST_WORKSPACE, API_KEY);
            assertThat(actualSpan.projectId()).isEqualTo(projectId);
        }

        @Test
        @DisplayName("when experimentId points to an existing experiment and a different project_name is provided, then return conflict")
        void experimentItemsBulk__whenExistingExperimentAndMismatchedProjectName__thenReturnConflict() {
            // given
            var datasetWithItem = createDatasetWithItem();

            var projectA = newProjectName();
            var projectB = newProjectName();
            projectResourceClient.createProject(projectB, API_KEY, TEST_WORKSPACE);

            var experimentId = podamFactory.manufacturePojo(UUID.class);
            var experimentName = newExperimentName();

            // create the experiment in project A via a first bulk upload
            experimentResourceClient.bulkUploadExperimentItem(
                    ExperimentItemBulkUpload.builder()
                            .experimentId(experimentId)
                            .experimentName(experimentName)
                            .datasetName(datasetWithItem.datasetName())
                            .projectName(projectA)
                            .items(List.of(ExperimentItemBulkRecord.builder()
                                    .datasetItemId(datasetWithItem.item().id())
                                    .evaluateTaskResult(JsonUtils.readTree("{\"answer\": \"42\"}"))
                                    .build()))
                            .build(),
                    API_KEY, TEST_WORKSPACE);

            // when — upload again to the same experiment but with a different project_name
            var mismatched = ExperimentItemBulkUpload.builder()
                    .experimentId(experimentId)
                    .experimentName(experimentName)
                    .datasetName(datasetWithItem.datasetName())
                    .projectName(projectB)
                    .items(List.of(ExperimentItemBulkRecord.builder()
                            .datasetItemId(datasetWithItem.item().id())
                            .evaluateTaskResult(JsonUtils.readTree("{\"answer\": \"43\"}"))
                            .build()))
                    .build();

            try (var response = experimentResourceClient.callExperimentItemBulkUpload(mismatched, API_KEY,
                    TEST_WORKSPACE)) {
                // then
                assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_CONFLICT);
            }
        }

        @Test
        @DisplayName("when project_name is provided but the dataset already belongs to a different project, then return conflict")
        void experimentItemsBulk__whenProjectNameMismatchesDatasetProject__thenReturnConflict() {
            // given — a dataset that already belongs to one project
            var datasetProjectName = newProjectName();
            projectResourceClient.createProject(datasetProjectName, API_KEY, TEST_WORKSPACE);
            var dataset = buildDataset().toBuilder().projectName(datasetProjectName).build();
            datasetResourceClient.createDataset(dataset, API_KEY, TEST_WORKSPACE);

            // the request asks for a different project
            var requestProjectName = newProjectName();
            projectResourceClient.createProject(requestProjectName, API_KEY, TEST_WORKSPACE);

            var bulkUploadRequest = ExperimentItemBulkUpload.builder()
                    .experimentName(newExperimentName())
                    .datasetName(dataset.name())
                    .projectName(requestProjectName)
                    .items(List.of(ExperimentItemBulkRecord.builder()
                            .datasetItemId(podamFactory.manufacturePojo(UUID.class))
                            .evaluateTaskResult(JsonUtils.readTree("{\"answer\": \"42\"}"))
                            .build()))
                    .build();

            // when / then
            try (var response = experimentResourceClient.callExperimentItemBulkUpload(bulkUploadRequest, API_KEY,
                    TEST_WORKSPACE)) {
                assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_CONFLICT);
            }
        }

        @Test
        @DisplayName("when no project_name and experiment_id points to an existing experiment with a project, then traces use the experiment's project")
        void experimentItemsBulk__whenNoProjectNameAndExistingExperimentHasProject__thenUseExperimentProject() {
            // given
            var datasetWithItem = createDatasetWithItem();
            var projectName = newProjectName();
            UUID projectId = projectResourceClient.createProject(projectName, API_KEY, TEST_WORKSPACE);

            var experimentId = podamFactory.manufacturePojo(UUID.class);
            var experimentName = newExperimentName();

            // create the experiment in the project via a first bulk upload (with project_name)
            experimentResourceClient.bulkUploadExperimentItem(
                    ExperimentItemBulkUpload.builder()
                            .experimentId(experimentId)
                            .experimentName(experimentName)
                            .datasetName(datasetWithItem.datasetName())
                            .projectName(projectName)
                            .items(List.of(ExperimentItemBulkRecord.builder()
                                    .datasetItemId(datasetWithItem.item().id())
                                    .evaluateTaskResult(JsonUtils.readTree("{\"answer\": \"42\"}"))
                                    .build()))
                            .build(),
                    API_KEY, TEST_WORKSPACE);

            // when — second upload to the same experiment WITHOUT project_name (derive from the experiment)
            var bulkUploadRequest = ExperimentItemBulkUpload.builder()
                    .experimentId(experimentId)
                    .experimentName(experimentName)
                    .datasetName(datasetWithItem.datasetName())
                    .items(List.of(ExperimentItemBulkRecord.builder()
                            .datasetItemId(datasetWithItem.item().id())
                            .evaluateTaskResult(JsonUtils.readTree("{\"answer\": \"43\"}"))
                            .build()))
                    .build();

            try (var response = experimentResourceClient.callExperimentItemBulkUpload(bulkUploadRequest, API_KEY,
                    TEST_WORKSPACE)) {
                // then — derived from the experiment, no fallback
                assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_NO_CONTENT);
                assertThat(response.getHeaderString(RequestContext.WORKSPACE_FALLBACK_HEADER)).isNull();
            }

            List<ExperimentItem> actualExperimentItems = experimentResourceClient.getExperimentItems(experimentName,
                    API_KEY, TEST_WORKSPACE);
            // every auto-created trace lands in the experiment's project
            for (ExperimentItem item : actualExperimentItems) {
                Trace trace = traceResourceClient.getById(item.traceId(), TEST_WORKSPACE, API_KEY);
                assertThat(trace.projectId()).isEqualTo(projectId);
            }
        }

        @Test
        @DisplayName("when no project_name and no existing experiment but the dataset already has a project, then traces use the dataset's project")
        void experimentItemsBulk__whenNoProjectNameAndDatasetHasProject__thenUseDatasetProject() {
            // given — a dataset that already belongs to a project
            var projectName = newProjectName();
            UUID projectId = projectResourceClient.createProject(projectName, API_KEY, TEST_WORKSPACE);

            var dataset = buildDataset().toBuilder().projectName(projectName).build();
            datasetResourceClient.createDataset(dataset, API_KEY, TEST_WORKSPACE);

            var experimentName = newExperimentName();
            var bulkUploadRequest = ExperimentItemBulkUpload.builder()
                    .experimentName(experimentName)
                    .datasetName(dataset.name())
                    .items(List.of(ExperimentItemBulkRecord.builder()
                            .datasetItemId(podamFactory.manufacturePojo(UUID.class))
                            .evaluateTaskResult(JsonUtils.readTree("{\"answer\": \"42\"}"))
                            .build()))
                    .build();

            // when
            try (var response = experimentResourceClient.callExperimentItemBulkUpload(bulkUploadRequest, API_KEY,
                    TEST_WORKSPACE)) {
                // then — derived from the dataset (workspace-wide), which is a deprecated implicit fallback
                assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_NO_CONTENT);
                assertThat(response.getHeaderString(RequestContext.WORKSPACE_FALLBACK_HEADER)).isNotNull();
            }

            List<ExperimentItem> actualExperimentItems = experimentResourceClient.getExperimentItems(experimentName,
                    API_KEY, TEST_WORKSPACE);
            assertThat(actualExperimentItems).hasSize(1);

            // the experiment was created in the dataset's project
            Experiment experiment = experimentResourceClient.getExperiment(
                    actualExperimentItems.getFirst().experimentId(), API_KEY, TEST_WORKSPACE);
            assertThat(experiment.projectId()).isEqualTo(projectId);

            // the auto-created trace landed in the dataset's project
            Trace trace = traceResourceClient.getById(actualExperimentItems.getFirst().traceId(), TEST_WORKSPACE,
                    API_KEY);
            assertThat(trace.projectId()).isEqualTo(projectId);
        }

        @Test
        void experimentItemsBulk__whenProcessingBatchWithExceedLimit__thenReturnBadRequest() {
            // given
            var dataset = buildDataset();
            var datasetId = datasetResourceClient.createDataset(dataset, API_KEY, TEST_WORKSPACE);
            var datasetItem = podamFactory.manufacturePojo(DatasetItem.class).toBuilder()
                    .datasetId(datasetId)
                    .build();
            datasetResourceClient.createDatasetItems(
                    DatasetItemBatch.builder().datasetName(dataset.name())
                            .items(List.of(datasetItem)).build(),
                    TEST_WORKSPACE,
                    API_KEY);

            // Create a large string that will cause the request to exceed the max size
            // Each item will have a large input and output to exceed the 4MB limit
            String largeString = generateLargeString(1024 * 1024); // 1MB string

            // Create multiple items with large inputs and outputs
            List<ExperimentItemBulkRecord> items = PodamFactoryUtils.manufacturePojoList(podamFactory, Trace.class)
                    .stream()
                    .map(trace -> trace.toBuilder()
                            .id(null)
                            .startTime(Instant.now())
                            .endTime(Instant.now().plusSeconds(1))
                            .input(JsonUtils.readTree("{\"text\": \"" + largeString + "\"}"))
                            .output(JsonUtils.readTree("{\"text\": \"" + largeString + "\"}"))
                            .build())
                    .map(trace -> ExperimentItemBulkRecord.builder()
                            .datasetItemId(datasetItem.id())
                            .trace(trace)
                            .build())
                    .toList();
            // 5 items with large data should exceed 4MB

            var bulkUpload = ExperimentItemBulkUpload.builder()
                    .experimentName("Test Experiment " + RandomStringUtils.secure().nextAlphanumeric(8))
                    .datasetName(dataset.name())
                    .items(items)
                    .build();

            // when
            try (var response = experimentResourceClient.callExperimentItemBulkUpload(bulkUpload, API_KEY,
                    TEST_WORKSPACE)) {

                // then
                assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_UNPROCESSABLE_ENTITY);
                var errorMessage = response.readEntity(com.comet.opik.api.error.ErrorMessage.class);

                assertThat(errorMessage.errors())
                        .contains("The request body Request size exceeds the maximum allowed size of 4MB");
            }
        }

        @ParameterizedTest
        @MethodSource
        void experimentItemsBulk__whenProcessingBatchWithEmptyItems__thenReturnBadRequest(ExperimentItemBulkUpload bulk,
                String expectedErrorMessage) {

            // when
            try (var response = experimentResourceClient.callExperimentItemBulkUpload(bulk, API_KEY, TEST_WORKSPACE)) {

                // then
                assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_UNPROCESSABLE_ENTITY);
                var errorMessage = response.readEntity(com.comet.opik.api.error.ErrorMessage.class);

                assertThat(errorMessage.errors()).contains(expectedErrorMessage);
            }
        }

        Stream<Arguments> experimentItemsBulk__whenProcessingBatchWithEmptyItems__thenReturnBadRequest() {
            return Stream.of(
                    arguments(
                            ExperimentItemBulkUpload.builder()
                                    .experimentName("Test Experiment " + RandomStringUtils.secure().nextAlphanumeric(8))
                                    .datasetName("Test Dataset")
                                    .items(null)
                                    .build(),
                            "items must not be null"),
                    arguments(
                            ExperimentItemBulkUpload.builder()
                                    .experimentName("Test Experiment " + RandomStringUtils.secure().nextAlphanumeric(8))
                                    .datasetName("Test Dataset")
                                    .items(List.of())
                                    .build(),
                            "items Experiment items list size must be between 1 and 1000"));
        }

        @Test
        void experimentItemsBulk__whenProcessingBatchSizeIsHigherThanLimit__thenReturnBadRequest() {
            // given
            var bulkUpload = ExperimentItemBulkUpload.builder()
                    .experimentName("Test Experiment " + RandomStringUtils.secure().nextAlphanumeric(8))
                    .datasetName("Test Dataset")
                    .items(IntStream.range(0, 1001)
                            .mapToObj(i -> ExperimentItemBulkRecord.builder()
                                    .datasetItemId(UUID.randomUUID())
                                    .trace(Trace.builder()
                                            .id(UUID.randomUUID())
                                            .startTime(Instant.now())
                                            .endTime(Instant.now().plusSeconds(1))
                                            .build())
                                    .spans(List.of())
                                    .build())
                            .toList())
                    .build();

            // when
            try (var response = experimentResourceClient.callExperimentItemBulkUpload(bulkUpload, API_KEY,
                    TEST_WORKSPACE)) {

                // then
                assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_UNPROCESSABLE_ENTITY);
                var errorMessage = response.readEntity(com.comet.opik.api.error.ErrorMessage.class);

                assertThat(errorMessage.errors())
                        .contains("items Experiment items list size must be between 1 and 1000");
            }
        }

        @Test
        void experimentItemsBulk__whenProcessingBatchHasSpansAndNoTrace__thenReturnBadRequest() {
            // given
            var bulkUpload = ExperimentItemBulkUpload.builder()
                    .experimentName("Test Experiment " + RandomStringUtils.secure().nextAlphanumeric(8))
                    .datasetName("Test Dataset")
                    .items(List.of(ExperimentItemBulkRecord.builder()
                            .datasetItemId(UUID.randomUUID())
                            .trace(null)
                            .spans(List.of(Span.builder()
                                    .id(UUID.randomUUID())
                                    .traceId(UUID.randomUUID())
                                    .startTime(Instant.now())
                                    .endTime(Instant.now().plusSeconds(1))
                                    .name(UUID.randomUUID().toString())
                                    .type(SpanType.llm)
                                    .build()))
                            .build()))
                    .build();

            // when
            try (var response = experimentResourceClient.callExperimentItemBulkUpload(bulkUpload, API_KEY,
                    TEST_WORKSPACE)) {

                // then
                assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_BAD_REQUEST);
                var errorMessage = response.readEntity(ErrorMessage.class);

                assertThat(errorMessage.getMessage()).contains("Trace is required when spans are provided");
            }
        }

        private String generateLargeString(int size) {
            return "a".repeat(Math.max(0, size));
        }

        @Test
        void experimentItemsBulk__whenBothEvaluateTaskResultAndTraceProvided__thenReturnBadRequest() {
            // given
            var dataset = buildDataset();
            var datasetId = datasetResourceClient.createDataset(dataset, API_KEY, TEST_WORKSPACE);
            var datasetItem = podamFactory.manufacturePojo(DatasetItem.class).toBuilder()
                    .datasetId(datasetId)
                    .build();

            datasetResourceClient.createDatasetItems(
                    DatasetItemBatch.builder().datasetName(dataset.name())
                            .items(List.of(datasetItem)).build(),
                    TEST_WORKSPACE,
                    API_KEY);

            // Create a bulk upload request with both evaluateTaskResult and trace
            var trace = createTrace();
            var evaluateTaskResult = podamFactory.manufacturePojo(JsonNode.class);

            var bulkItemRecord = ExperimentItemBulkRecord.builder()
                    .datasetItemId(datasetItem.id())
                    .trace(trace)
                    .evaluateTaskResult(evaluateTaskResult)
                    .build();

            var bulkUploadRequest = ExperimentItemBulkUpload.builder()
                    .experimentName("Test Experiment " + RandomStringUtils.secure().nextAlphanumeric(20))
                    .datasetName(dataset.name())
                    .items(List.of(bulkItemRecord))
                    .build();

            // when
            try (var response = experimentResourceClient.callExperimentItemBulkUpload(bulkUploadRequest, API_KEY,
                    TEST_WORKSPACE)) {
                // then
                assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_UNPROCESSABLE_ENTITY);
                var errorMessage = response.readEntity(com.comet.opik.api.error.ErrorMessage.class);

                assertThat(errorMessage.errors()).contains(
                        "items[0].<list element> cannot provide both evaluate_task_result and trace together");
            }
        }

        @Test
        void experimentItemsBulk__whenOnlyEvaluateTaskResultProvided__thenSucceed() {
            // given
            var datasetWithItem = createDatasetWithItem();

            // Create a bulk upload request with only evaluateTaskResult
            var evaluateTaskResult = podamFactory.manufacturePojo(JsonNode.class);
            var experimentName = newExperimentName();

            var feedbackScore = createScore();

            var bulkItemRecord = ExperimentItemBulkRecord.builder()
                    .datasetItemId(datasetWithItem.item().id())
                    .evaluateTaskResult(evaluateTaskResult)
                    .feedbackScores(List.of(feedbackScore))
                    .build();

            var bulkUploadRequest = ExperimentItemBulkUpload.builder()
                    .experimentName(experimentName)
                    .datasetName(datasetWithItem.datasetName())
                    .items(List.of(bulkItemRecord))
                    .build();

            List<ExperimentItem> expectedItems = getExpectedItem(datasetWithItem.item(), null, feedbackScore,
                    evaluateTaskResult);

            // when
            experimentResourceClient.bulkUploadExperimentItem(bulkUploadRequest, API_KEY, TEST_WORKSPACE);

            // then
            List<ExperimentItem> actualExperimentItems = experimentResourceClient.getExperimentItems(experimentName,
                    API_KEY, TEST_WORKSPACE);

            // No project_name on the request: the auto-created trace and its experiment item land in the default project.
            UUID defaultProjectId = projectResourceClient.getByName(ProjectService.DEFAULT_PROJECT, API_KEY,
                    TEST_WORKSPACE).id();
            expectedItems = expectedItems.stream()
                    .map(item -> item.toBuilder().projectId(defaultProjectId).build())
                    .toList();

            ExperimentTestAssertions.assertExperimentResultsIgnoringFields(actualExperimentItems, expectedItems,
                    ExperimentTestAssertions.BULK_EXPERIMENT_ITEMS_IGNORED_FIELDS);

            Trace trace = traceResourceClient.getById(actualExperimentItems.getFirst().traceId(), TEST_WORKSPACE,
                    API_KEY);

            assertThat(trace).isNotNull();
            assertThat(trace.visibilityMode()).isEqualTo(VisibilityMode.HIDDEN);
        }

        @Test
        @DisplayName("Should add items to same experiment when same experiment ID used across multiple uploads")
        void experimentItemsBulk__whenUsingSameExperimentIdAcrossMultipleUploads__thenAllItemsAddedToSameExperiment() {
            // given
            var dataset = buildDataset();
            var datasetId = datasetResourceClient.createDataset(dataset, API_KEY, TEST_WORKSPACE);

            // Create multiple dataset items for the test
            var datasetItem1 = podamFactory.manufacturePojo(DatasetItem.class).toBuilder()
                    .datasetId(datasetId)
                    .build();
            var datasetItem2 = podamFactory.manufacturePojo(DatasetItem.class).toBuilder()
                    .datasetId(datasetId)
                    .build();

            datasetResourceClient.createDatasetItems(
                    DatasetItemBatch.builder().datasetName(dataset.name())
                            .items(List.of(datasetItem1, datasetItem2)).build(),
                    TEST_WORKSPACE,
                    API_KEY);

            // Generate a UUID v7 for the experiment
            var experimentId = podamFactory.manufacturePojo(UUID.class);
            var experimentName = "Test Experiment " + RandomStringUtils.secure().nextAlphanumeric(20);

            // Create first bulk upload with the experiment ID
            var trace1 = createTrace();
            var span1 = creatrSpan();
            var feedbackScore1 = createScore();

            var bulkRecord1 = ExperimentItemBulkRecord.builder()
                    .datasetItemId(datasetItem1.id())
                    .trace(trace1)
                    .spans(List.of(span1))
                    .feedbackScores(List.of(feedbackScore1))
                    .build();

            var bulkUpload1 = ExperimentItemBulkUpload.builder()
                    .experimentName(experimentName)
                    .datasetName(dataset.name())
                    .experimentId(experimentId) // Use the generated experiment ID
                    .items(List.of(bulkRecord1))
                    .build();

            // Create second bulk upload with the same experiment ID
            var trace2 = createTrace();
            var span2 = creatrSpan();
            var feedbackScore2 = createScore();

            var bulkRecord2 = ExperimentItemBulkRecord.builder()
                    .datasetItemId(datasetItem2.id())
                    .trace(trace2)
                    .spans(List.of(span2))
                    .feedbackScores(List.of(feedbackScore2))
                    .build();

            var bulkUpload2 = ExperimentItemBulkUpload.builder()
                    .experimentName(experimentName)
                    .datasetName(dataset.name())
                    .experimentId(experimentId) // Use the same experiment ID
                    .items(List.of(bulkRecord2))
                    .build();

            // when - upload both batches
            experimentResourceClient.bulkUploadExperimentItem(bulkUpload1, API_KEY, TEST_WORKSPACE);
            experimentResourceClient.bulkUploadExperimentItem(bulkUpload2, API_KEY, TEST_WORKSPACE);

            // then - verify both items were added to the same experiment
            List<ExperimentItem> actualExperimentItems = experimentResourceClient.getExperimentItems(experimentName,
                    API_KEY, TEST_WORKSPACE);

            assertThat(actualExperimentItems).hasSize(2);

            // Verify all items belong to the same experiment
            assertThat(actualExperimentItems)
                    .allSatisfy(item -> assertThat(item.experimentId()).isEqualTo(experimentId));

            // Verify the correct dataset items are present
            var datasetItemIds = actualExperimentItems.stream()
                    .map(ExperimentItem::datasetItemId)
                    .collect(Collectors.toSet());
            assertThat(datasetItemIds).containsExactlyInAnyOrder(datasetItem1.id(), datasetItem2.id());

            // Verify the correct traces are present
            var traceIds = actualExperimentItems.stream()
                    .map(ExperimentItem::traceId)
                    .collect(Collectors.toSet());
            assertThat(traceIds).containsExactlyInAnyOrder(trace1.id(), trace2.id());
        }

        @Test
        @DisplayName("Should fail when using same experiment ID with different dataset")
        void experimentItemsBulk__whenUsingSameExperimentIdWithDifferentDataset__thenReturnConflict() {
            // given - Create first dataset and experiment
            var dataset1 = buildDataset();
            var dataset1Id = datasetResourceClient.createDataset(dataset1, API_KEY, TEST_WORKSPACE);

            var datasetItem1 = podamFactory.manufacturePojo(DatasetItem.class).toBuilder()
                    .datasetId(dataset1Id)
                    .build();

            datasetResourceClient.createDatasetItems(
                    DatasetItemBatch.builder().datasetName(dataset1.name())
                            .items(List.of(datasetItem1)).build(),
                    TEST_WORKSPACE,
                    API_KEY);

            // Generate a UUID v7 for the experiment
            var experimentId = podamFactory.manufacturePojo(UUID.class);
            var experimentName = "Test Experiment " + RandomStringUtils.secure().nextAlphanumeric(20);

            var trace1 = createTrace();
            var span1 = creatrSpan();
            var feedbackScore1 = createScore();

            var bulkRecord1 = ExperimentItemBulkRecord.builder()
                    .datasetItemId(datasetItem1.id())
                    .trace(trace1)
                    .spans(List.of(span1))
                    .feedbackScores(List.of(feedbackScore1))
                    .build();

            var bulkUpload1 = ExperimentItemBulkUpload.builder()
                    .experimentName(experimentName)
                    .datasetName(dataset1.name())
                    .experimentId(experimentId) // Use the generated experiment ID
                    .items(List.of(bulkRecord1))
                    .build();

            // Create second dataset
            var dataset2 = buildDataset();
            var dataset2Id = datasetResourceClient.createDataset(dataset2, API_KEY, TEST_WORKSPACE);

            var datasetItem2 = podamFactory.manufacturePojo(DatasetItem.class).toBuilder()
                    .datasetId(dataset2Id)
                    .build();

            datasetResourceClient.createDatasetItems(
                    DatasetItemBatch.builder().datasetName(dataset2.name())
                            .items(List.of(datasetItem2)).build(),
                    TEST_WORKSPACE,
                    API_KEY);

            // Create second bulk upload with the same experiment ID but different dataset
            var trace2 = createTrace();
            var span2 = creatrSpan();
            var feedbackScore2 = createScore();
            var bulkRecord2 = ExperimentItemBulkRecord.builder()
                    .datasetItemId(datasetItem2.id())
                    .trace(trace2)
                    .spans(List.of(span2))
                    .feedbackScores(List.of(feedbackScore2))
                    .build();

            var bulkUpload2 = ExperimentItemBulkUpload.builder()
                    .experimentName(experimentName)
                    .datasetName(dataset2.name()) // Different dataset!
                    .experimentId(experimentId) // Same experiment ID
                    .items(List.of(bulkRecord2))
                    .build();

            // when - upload first batch successfully
            experimentResourceClient.bulkUploadExperimentItem(bulkUpload1, API_KEY, TEST_WORKSPACE);

            // then - second upload should fail with conflict
            try (var response = experimentResourceClient.callExperimentItemBulkUpload(bulkUpload2, API_KEY,
                    TEST_WORKSPACE)) {
                assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_CONFLICT);

                var errorMessage = response.readEntity(io.dropwizard.jersey.errors.ErrorMessage.class);
                assertThat(errorMessage.getMessage()).contains(
                        "Experiment '%s' belongs to dataset '%s', but request specifies dataset '%s'"
                                .formatted(experimentId, dataset1.name(), dataset2.name()));
            }

            // Verify only the first experiment items were created
            List<ExperimentItem> actualExperimentItems = experimentResourceClient.getExperimentItems(experimentName,
                    API_KEY, TEST_WORKSPACE);

            assertThat(actualExperimentItems).hasSize(1);
            assertThat(actualExperimentItems.getFirst().experimentId()).isEqualTo(experimentId);
            assertThat(actualExperimentItems.getFirst().datasetItemId()).isEqualTo(datasetItem1.id());
            assertThat(actualExperimentItems.getFirst().traceId()).isEqualTo(trace1.id());
        }

        @Test
        @DisplayName("Should ignore different name when using same experiment ID with a different experiment name")
        void experimentItemsBulk__whenUsingSameExperimentIdWithDifferentName__ignoreTheNewName() {
            // given
            var dataset = buildDataset();
            var datasetId = datasetResourceClient.createDataset(dataset, API_KEY, TEST_WORKSPACE);

            // Create multiple dataset items for the test
            var datasetItem1 = podamFactory.manufacturePojo(DatasetItem.class).toBuilder()
                    .datasetId(datasetId)
                    .build();
            var datasetItem2 = podamFactory.manufacturePojo(DatasetItem.class).toBuilder()
                    .datasetId(datasetId)
                    .build();

            datasetResourceClient.createDatasetItems(
                    DatasetItemBatch.builder().datasetName(dataset.name())
                            .items(List.of(datasetItem1, datasetItem2)).build(),
                    TEST_WORKSPACE,
                    API_KEY);

            // Generate a UUID v7 for the experiment
            var experimentId = podamFactory.manufacturePojo(UUID.class);
            var experimentName = "Test Experiment " + RandomStringUtils.secure().nextAlphanumeric(20);

            // Create first bulk upload with the experiment ID
            var trace1 = createTrace();
            var span1 = creatrSpan();
            var feedbackScore1 = createScore();

            var bulkRecord1 = ExperimentItemBulkRecord.builder()
                    .datasetItemId(datasetItem1.id())
                    .trace(trace1)
                    .spans(List.of(span1))
                    .feedbackScores(List.of(feedbackScore1))
                    .build();

            var bulkUpload1 = ExperimentItemBulkUpload.builder()
                    .experimentName(experimentName)
                    .datasetName(dataset.name())
                    .experimentId(experimentId) // Use the generated experiment ID
                    .items(List.of(bulkRecord1))
                    .build();

            // Create second bulk upload with the same experiment ID
            var trace2 = createTrace();
            var span2 = creatrSpan();
            var feedbackScore2 = createScore();

            var bulkRecord2 = ExperimentItemBulkRecord.builder()
                    .datasetItemId(datasetItem2.id())
                    .trace(trace2)
                    .spans(List.of(span2))
                    .feedbackScores(List.of(feedbackScore2))
                    .build();

            var anotherExperimentName = "Another Experiment " + RandomStringUtils.secure().nextAlphanumeric(20);
            var bulkUpload2 = ExperimentItemBulkUpload.builder()
                    .experimentName(anotherExperimentName)
                    .datasetName(dataset.name())
                    .experimentId(experimentId) // Use the same experiment ID
                    .items(List.of(bulkRecord2))
                    .build();

            // when - upload both batches
            experimentResourceClient.bulkUploadExperimentItem(bulkUpload1, API_KEY, TEST_WORKSPACE);
            experimentResourceClient.bulkUploadExperimentItem(bulkUpload2, API_KEY, TEST_WORKSPACE);

            // then - verify both items were added to the same experiment
            List<ExperimentItem> actualExperimentItems = experimentResourceClient.getExperimentItems(experimentName,
                    API_KEY, TEST_WORKSPACE);

            assertThat(actualExperimentItems).hasSize(2);

            // Verify all items belong to the same experiment
            assertThat(actualExperimentItems)
                    .allSatisfy(item -> assertThat(item.experimentId()).isEqualTo(experimentId));

            // Verify the correct dataset items are present
            var datasetItemIds = actualExperimentItems.stream()
                    .map(ExperimentItem::datasetItemId)
                    .collect(Collectors.toSet());
            assertThat(datasetItemIds).containsExactlyInAnyOrder(datasetItem1.id(), datasetItem2.id());

            // Verify the correct traces are present
            var traceIds = actualExperimentItems.stream()
                    .map(ExperimentItem::traceId)
                    .collect(Collectors.toSet());
            assertThat(traceIds).containsExactlyInAnyOrder(trace1.id(), trace2.id());

            assertThat(experimentResourceClient.getExperimentItems(anotherExperimentName, API_KEY, TEST_WORKSPACE))
                    .isEmpty();
        }
    }

    @Nested
    @DisplayName("Update Experiments:")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class UpdateExperiments {

        @ParameterizedTest
        @MethodSource("updateExperimentTestCases")
        @DisplayName("when updating experiment with valid data, then experiment is updated correctly")
        void updateExperiment_whenValidUpdate_thenExperimentUpdatedCorrectly(
                ExperimentUpdate updateRequest,
                Function<Experiment, Experiment> experimentSetter) {
            // given
            var originalMetadata = JsonUtils.getJsonNodeFromString("{\"original\": \"value\"}");
            var initialExperiment = experimentResourceClient.createPartialExperiment()
                    .name("Original Name")
                    .metadata(originalMetadata)
                    .type(ExperimentType.REGULAR)
                    .build();
            var experimentId = experimentResourceClient.create(initialExperiment, API_KEY, TEST_WORKSPACE);

            // when
            experimentResourceClient.updateExperiment(experimentId, updateRequest, API_KEY, TEST_WORKSPACE,
                    HttpStatus.SC_NO_CONTENT);

            // then
            getAndAssert(experimentId, experimentSetter.apply(initialExperiment), TEST_WORKSPACE, API_KEY);
        }

        Stream<Arguments> updateExperimentTestCases() {
            var updatedMetadata = JsonUtils.getJsonNodeFromString("{\"temperature\": 0.7, \"max_tokens\": 100}");

            return Stream.of(
                    // Update all fields
                    arguments(
                            ExperimentUpdate.builder()
                                    .name("Updated Experiment")
                                    .metadata(updatedMetadata)
                                    .type(ExperimentType.TRIAL)
                                    .status(ExperimentStatus.RUNNING)
                                    .build(),
                            (Function<Experiment, Experiment>) initialExperiment -> initialExperiment.toBuilder()
                                    .name("Updated Experiment")
                                    .metadata(updatedMetadata)
                                    .type(ExperimentType.TRIAL)
                                    .status(ExperimentStatus.RUNNING)
                                    .build()),
                    // Update only name
                    arguments(
                            ExperimentUpdate.builder()
                                    .name("New Name Only")
                                    .build(),
                            (Function<Experiment, Experiment>) initialExperiment -> initialExperiment.toBuilder()
                                    .name("New Name Only")
                                    .build()),
                    // Update only metadata
                    arguments(
                            ExperimentUpdate.builder()
                                    .metadata(updatedMetadata)
                                    .build(),
                            (Function<Experiment, Experiment>) initialExperiment -> initialExperiment.toBuilder()
                                    .metadata(updatedMetadata)
                                    .build()),
                    // Update only type
                    arguments(
                            ExperimentUpdate.builder()
                                    .type(ExperimentType.MINI_BATCH)
                                    .build(),
                            (Function<Experiment, Experiment>) initialExperiment -> initialExperiment.toBuilder()
                                    .type(ExperimentType.MINI_BATCH)
                                    .build()),
                    // Update only status
                    arguments(
                            ExperimentUpdate.builder()
                                    .status(ExperimentStatus.COMPLETED)
                                    .build(),
                            (Function<Experiment, Experiment>) initialExperiment -> initialExperiment.toBuilder()
                                    .status(ExperimentStatus.COMPLETED)
                                    .build()),
                    // Update only experiment_scores
                    arguments(
                            ExperimentUpdate.builder()
                                    .experimentScores(List.of(
                                            ExperimentScore.builder()
                                                    .name("accuracy")
                                                    .value(new BigDecimal("0.95"))
                                                    .build()))
                                    .build(),
                            (Function<Experiment, Experiment>) initialExperiment -> initialExperiment.toBuilder()
                                    .experimentScores(List.of(
                                            ExperimentScore.builder()
                                                    .name("accuracy")
                                                    .value(new BigDecimal("0.95"))
                                                    .build()))
                                    .build()),
                    // Empty update
                    arguments(ExperimentUpdate.builder().build(),
                            (Function<Experiment, Experiment>) initialExperiment -> initialExperiment));
        }

        @Test
        @DisplayName("when updating non-existent experiment, then return 404")
        void updateExperiment_whenNonExistentExperiment_thenReturn404() {
            // given
            var nonExistentId = UUID.randomUUID();
            var experimentUpdate = ExperimentUpdate.builder()
                    .name("Non-existent")
                    .build();

            // when & then
            experimentResourceClient.updateExperiment(nonExistentId, experimentUpdate, API_KEY, TEST_WORKSPACE,
                    HttpStatus.SC_NOT_FOUND);
        }

        @Test
        @DisplayName("when updating experiment with experiment_scores, then scores are saved and retrieved correctly")
        void updateExperiment_whenExperimentScoresProvided_thenScoresSavedAndRetrieved() {
            // given
            var experiment = experimentResourceClient.createPartialExperiment()
                    .name("Test Experiment")
                    .build();
            var experimentId = experimentResourceClient.create(experiment, API_KEY, TEST_WORKSPACE);

            var experimentScores = List.of(
                    ExperimentScore.builder()
                            .name("accuracy")
                            .value(new BigDecimal("0.95"))
                            .build(),
                    ExperimentScore.builder()
                            .name("latency")
                            .value(new BigDecimal("120.5"))
                            .build());

            var updateRequest = ExperimentUpdate.builder()
                    .experimentScores(experimentScores)
                    .build();

            // when
            experimentResourceClient.updateExperiment(experimentId, updateRequest, API_KEY, TEST_WORKSPACE,
                    HttpStatus.SC_NO_CONTENT);

            // then
            var updatedExperiment = getExperiment(experimentId, TEST_WORKSPACE, API_KEY);
            assertThat(updatedExperiment.experimentScores())
                    .isNotNull()
                    .hasSize(2)
                    .extracting(ExperimentScore::name, ExperimentScore::value)
                    .containsExactlyInAnyOrder(
                            tuple("accuracy", new BigDecimal("0.95")),
                            tuple("latency", new BigDecimal("120.5")));
        }

        @Test
        @DisplayName("when overriding experiment_scores, then new scores replace old ones")
        void updateExperiment_whenOverridingExperimentScores_thenNewScoresReplaceOld() {
            // given
            var experiment = experimentResourceClient.createPartialExperiment()
                    .name("Test Experiment")
                    .build();
            var experimentId = experimentResourceClient.create(experiment, API_KEY, TEST_WORKSPACE);

            var initialScores = List.of(
                    ExperimentScore.builder()
                            .name("accuracy")
                            .value(new BigDecimal("0.90"))
                            .build());

            experimentResourceClient.updateExperiment(experimentId,
                    ExperimentUpdate.builder().experimentScores(initialScores).build(),
                    API_KEY, TEST_WORKSPACE, HttpStatus.SC_NO_CONTENT);

            // when - update with new scores
            var newScores = List.of(
                    ExperimentScore.builder()
                            .name("accuracy")
                            .value(new BigDecimal("0.95"))
                            .build(),
                    ExperimentScore.builder()
                            .name("f1_score")
                            .value(new BigDecimal("0.88"))
                            .build());

            experimentResourceClient.updateExperiment(experimentId,
                    ExperimentUpdate.builder().experimentScores(newScores).build(),
                    API_KEY, TEST_WORKSPACE, HttpStatus.SC_NO_CONTENT);

            // then
            var updatedExperiment = getExperiment(experimentId, TEST_WORKSPACE, API_KEY);
            assertThat(updatedExperiment.experimentScores())
                    .isNotNull()
                    .hasSize(2)
                    .extracting(ExperimentScore::name, ExperimentScore::value)
                    .containsExactlyInAnyOrder(
                            tuple("accuracy", new BigDecimal("0.95")),
                            tuple("f1_score", new BigDecimal("0.88")));
        }

        @Test
        @DisplayName("when updating experiment with empty experiment_scores, then scores are cleared")
        void updateExperiment_whenEmptyExperimentScores_thenScoresCleared() {
            // given
            var experiment = experimentResourceClient.createPartialExperiment()
                    .name("Test Experiment")
                    .build();
            var experimentId = experimentResourceClient.create(experiment, API_KEY, TEST_WORKSPACE);

            var initialScores = List.of(
                    ExperimentScore.builder()
                            .name("accuracy")
                            .value(new BigDecimal("0.95"))
                            .build());

            experimentResourceClient.updateExperiment(experimentId,
                    ExperimentUpdate.builder().experimentScores(initialScores).build(),
                    API_KEY, TEST_WORKSPACE, HttpStatus.SC_NO_CONTENT);

            // when - update with empty list
            experimentResourceClient.updateExperiment(experimentId,
                    ExperimentUpdate.builder().experimentScores(List.of()).build(),
                    API_KEY, TEST_WORKSPACE, HttpStatus.SC_NO_CONTENT);

            // then
            var updatedExperiment = getExperiment(experimentId, TEST_WORKSPACE, API_KEY);
            assertThat(updatedExperiment.experimentScores()).isNull();
        }

        @ParameterizedTest
        @MethodSource
        @DisplayName("when updating experiment with invalid values, then return 400")
        void updateExperiment_whenInvalidUpdate_thenReturn400(ExperimentUpdate experimentUpdate) {
            // given
            var experiment = experimentResourceClient.createPartialExperiment()
                    .name("Original Name")
                    .build();
            var experimentId = experimentResourceClient.create(experiment, API_KEY, TEST_WORKSPACE);

            // when & then
            experimentResourceClient.updateExperiment(experimentId, experimentUpdate, API_KEY, TEST_WORKSPACE,
                    HttpStatus.SC_UNPROCESSABLE_ENTITY);
        }

        private Stream<Arguments> updateExperiment_whenInvalidUpdate_thenReturn400() {
            return Stream.of(
                    arguments(named("blank name", ExperimentUpdate.builder().name("   ").build())));
        }

        @ParameterizedTest
        @MethodSource
        @DisplayName("when updating experiment with invalid experiment_scores, then return 400")
        void updateExperiment_whenInvalidExperimentScores_thenReturn400(List<ExperimentScore> invalidScores) {
            // given
            var experiment = experimentResourceClient.createPartialExperiment()
                    .name("Test Experiment")
                    .build();
            var experimentId = experimentResourceClient.create(experiment, API_KEY, TEST_WORKSPACE);

            var updateRequest = ExperimentUpdate.builder()
                    .experimentScores(invalidScores)
                    .build();

            // when & then
            experimentResourceClient.updateExperiment(experimentId, updateRequest, API_KEY, TEST_WORKSPACE,
                    HttpStatus.SC_UNPROCESSABLE_ENTITY);
        }

        private Stream<Arguments> updateExperiment_whenInvalidExperimentScores_thenReturn400() {
            return Stream.of(
                    arguments(named("blank name", List.of(ExperimentScore.builder()
                            .name("") // blank name
                            .value(new BigDecimal("0.95"))
                            .build()))),
                    arguments(named("null value", List.of(ExperimentScore.builder()
                            .name("accuracy")
                            .value(null) // null value
                            .build()))));
        }

        @Test
        @DisplayName("when updating experiment multiple times with partial updates, then latest values are preserved")
        void updateExperiment_whenMultiplePartialUpdates_thenLatestValuesPreserved() {
            var originalName = "original-" + RandomStringUtils.secure().nextAlphanumeric(32);
            var originalMetadata = podamFactory.manufacturePojo(JsonNode.class);
            var initialExperiment = experimentResourceClient.createPartialExperiment()
                    .name(originalName)
                    .metadata(originalMetadata)
                    .build();
            var experimentId = experimentResourceClient.create(initialExperiment, API_KEY, TEST_WORKSPACE);

            // First update: Change both name and metadata with random values
            var firstUpdateName = "first-update-" + RandomStringUtils.secure().nextAlphanumeric(32);
            var firstUpdateMetadata = podamFactory.manufacturePojo(JsonNode.class);
            var firstUpdate = ExperimentUpdate.builder()
                    .name(firstUpdateName)
                    .metadata(firstUpdateMetadata)
                    .build();
            experimentResourceClient.updateExperiment(
                    experimentId, firstUpdate, API_KEY, TEST_WORKSPACE, HttpStatus.SC_NO_CONTENT);

            // Second update: Change only the name with random value
            var secondUpdateName = "second-update-" + RandomStringUtils.secure().nextAlphanumeric(32);
            var secondUpdate = ExperimentUpdate.builder()
                    .name(secondUpdateName)
                    .build();
            experimentResourceClient.updateExperiment(
                    experimentId, secondUpdate, API_KEY, TEST_WORKSPACE, HttpStatus.SC_NO_CONTENT);

            // Verify that metadata from first update is preserved (not from original)
            var expectedExperiment = initialExperiment.toBuilder()
                    .name(secondUpdateName)
                    .metadata(firstUpdateMetadata)
                    .build();
            getAndAssert(experimentId, expectedExperiment, TEST_WORKSPACE, API_KEY);

            // Third update: Change only the metadata with random value
            var thirdUpdateMetadata = podamFactory.manufacturePojo(JsonNode.class);
            var thirdUpdate = ExperimentUpdate.builder()
                    .metadata(thirdUpdateMetadata)
                    .build();
            experimentResourceClient.updateExperiment(
                    experimentId, thirdUpdate, API_KEY, TEST_WORKSPACE, HttpStatus.SC_NO_CONTENT);

            // Verify that name from second update is preserved (not from first or original)
            var finalExpectedExperiment = initialExperiment.toBuilder()
                    .name(secondUpdateName)
                    .metadata(thirdUpdateMetadata)
                    .build();
            getAndAssert(experimentId, finalExpectedExperiment, TEST_WORKSPACE, API_KEY);
        }

        @Test
        @DisplayName("when updating experiment with scores, then dataset_version_id is preserved")
        void updateExperiment_whenExperimentScoresUpdated_thenDatasetVersionIdPreserved() {
            // given - create a dataset with items so a version exists
            var dataset = buildDataset();
            var datasetId = datasetResourceClient.createDataset(dataset, API_KEY, TEST_WORKSPACE);

            var datasetItem = podamFactory.manufacturePojo(DatasetItem.class).toBuilder()
                    .datasetId(datasetId)
                    .build();
            datasetResourceClient.createDatasetItems(
                    DatasetItemBatch.builder()
                            .datasetName(dataset.name())
                            .items(List.of(datasetItem))
                            .build(),
                    TEST_WORKSPACE, API_KEY);

            var experiment = experimentResourceClient.createPartialExperiment()
                    .name("test-version-id-preserved-" + RandomStringUtils.secure().nextAlphanumeric(10))
                    .datasetName(dataset.name())
                    .build();
            var experimentId = experimentResourceClient.create(experiment, API_KEY, TEST_WORKSPACE);

            var createdExperiment = getExperiment(experimentId, TEST_WORKSPACE, API_KEY);
            var originalDatasetVersionId = createdExperiment.datasetVersionId();
            assertThat(originalDatasetVersionId).isNotNull();

            // when - update experiment with scores (this triggers the UPDATE INSERT-SELECT path)
            var experimentScores = List.of(
                    ExperimentScore.builder()
                            .name("accuracy")
                            .value(new BigDecimal("0.95"))
                            .build());
            experimentResourceClient.updateExperiment(experimentId,
                    ExperimentUpdate.builder().experimentScores(experimentScores).build(),
                    API_KEY, TEST_WORKSPACE, HttpStatus.SC_NO_CONTENT);

            // then - dataset_version_id must still be present and unchanged
            var updatedExperiment = getExperiment(experimentId, TEST_WORKSPACE, API_KEY);
            assertThat(updatedExperiment.datasetVersionId())
                    .isNotNull()
                    .isEqualTo(originalDatasetVersionId);
            assertThat(updatedExperiment.experimentScores())
                    .hasSize(1)
                    .extracting(ExperimentScore::name, ExperimentScore::value)
                    .containsExactly(tuple("accuracy", new BigDecimal("0.95")));
        }
    }

    @Nested
    @DisplayName("Experiment Tags:")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class ExperimentTags {

        @ParameterizedTest
        @MethodSource("createExperimentTagsProvider")
        @DisplayName("when creating experiment with various tag inputs, then tags are handled correctly")
        void createExperimentWithVariousTags_thenTagsHandledCorrectly(Set<String> inputTags, Set<String> expectedTags) {
            // given
            var experiment = experimentResourceClient.createPartialExperiment()
                    .tags(inputTags)
                    .build();

            // when
            var experimentId = experimentResourceClient.create(experiment, API_KEY, TEST_WORKSPACE);

            // then
            var expectedExperiment = experiment.toBuilder().tags(expectedTags).build();
            getAndAssert(experimentId, expectedExperiment, TEST_WORKSPACE, API_KEY);
        }

        private Stream<Arguments> createExperimentTagsProvider() {
            var testRandomTags = PodamFactoryUtils.manufacturePojoSet(podamFactory, String.class);
            return Stream.of(
                    Arguments.of(testRandomTags, testRandomTags),
                    Arguments.of(Set.of(), null),
                    Arguments.of(null, null));
        }

        @Test
        @DisplayName("when updating experiment tags, then tags are replaced correctly")
        void updateExperimentTags_thenTagsReplacedCorrectly() {
            // given - create experiment with initial tags
            Set<String> initialTags = Set.of("initial1", "initial2");
            var experiment = experimentResourceClient.createPartialExperiment()
                    .tags(initialTags)
                    .build();
            var experimentId = experimentResourceClient.create(experiment, API_KEY, TEST_WORKSPACE);

            // when - update with new tags
            Set<String> updatedTags = Set.of("updated1", "updated2", "updated3");
            var updateRequest = ExperimentUpdate.builder()
                    .tags(updatedTags)
                    .build();
            experimentResourceClient.updateExperiment(experimentId, updateRequest, API_KEY, TEST_WORKSPACE,
                    HttpStatus.SC_NO_CONTENT);

            // then - verify tags are replaced
            var expectedExperiment = experiment.toBuilder()
                    .tags(updatedTags)
                    .build();
            getAndAssert(experimentId, expectedExperiment, TEST_WORKSPACE, API_KEY);
        }

        @Test
        @DisplayName("when updating experiment to remove tags, then tags are cleared correctly")
        void updateExperimentToRemoveTags_thenTagsClearedCorrectly() {
            // given - create experiment with tags
            var initialTags = PodamFactoryUtils.manufacturePojoSet(podamFactory, String.class);
            var experiment = experimentResourceClient.createPartialExperiment()
                    .tags(initialTags)
                    .build();
            var experimentId = experimentResourceClient.create(experiment, API_KEY, TEST_WORKSPACE);

            // when - update with empty tags
            var updateRequest = ExperimentUpdate.builder()
                    .tags(Set.of())
                    .build();
            experimentResourceClient.updateExperiment(experimentId, updateRequest, API_KEY, TEST_WORKSPACE,
                    HttpStatus.SC_NO_CONTENT);

            // then - verify tags are cleared (backend returns null for empty tags)
            var expectedExperiment = experiment.toBuilder()
                    .tags(null)
                    .build();
            getAndAssert(experimentId, expectedExperiment, TEST_WORKSPACE, API_KEY);
        }

        @Test
        @DisplayName("when updating experiment with null tags, then existing tags are preserved")
        void updateExperimentWithNullTags_thenExistingTagsPreserved() {
            // given - create experiment with tags
            var initialTags = PodamFactoryUtils.manufacturePojoSet(podamFactory, String.class);
            var experiment = experimentResourceClient.createPartialExperiment()
                    .tags(initialTags)
                    .build();
            var experimentId = experimentResourceClient.create(experiment, API_KEY, TEST_WORKSPACE);

            // when - update with null tags (should preserve existing tags)
            var updateRequest = ExperimentUpdate.builder()
                    .name("Updated Name")
                    .tags(null)
                    .build();
            experimentResourceClient.updateExperiment(experimentId, updateRequest, API_KEY, TEST_WORKSPACE,
                    HttpStatus.SC_NO_CONTENT);

            // then - verify existing tags are preserved
            var expectedExperiment = experiment.toBuilder()
                    .name("Updated Name")
                    .tags(initialTags)
                    .build();
            getAndAssert(experimentId, expectedExperiment, TEST_WORKSPACE, API_KEY);
        }

        @Test
        @DisplayName("when updating only experiment name, then tags are preserved")
        void updateExperimentName_thenTagsPreserved() {
            // given - create experiment with tags
            Set<String> initialTags = Set.of("preserve1", "preserve2");
            var experiment = experimentResourceClient.createPartialExperiment()
                    .name("Original Name")
                    .tags(initialTags)
                    .build();
            var experimentId = experimentResourceClient.create(experiment, API_KEY, TEST_WORKSPACE);

            // when - update only the name
            var updateRequest = ExperimentUpdate.builder()
                    .name("New Name")
                    .build();
            experimentResourceClient.updateExperiment(experimentId, updateRequest, API_KEY, TEST_WORKSPACE,
                    HttpStatus.SC_NO_CONTENT);

            // then - verify tags are preserved
            var expectedExperiment = experiment.toBuilder()
                    .name("New Name")
                    .tags(initialTags)
                    .build();
            getAndAssert(experimentId, expectedExperiment, TEST_WORKSPACE, API_KEY);
        }

        @Test
        @DisplayName("when updating experiment with multiple fields including tags, then all fields are updated correctly")
        void updateExperimentWithMultipleFieldsIncludingTags_thenAllFieldsUpdatedCorrectly() {
            // given
            var originalMetadata = JsonUtils.getJsonNodeFromString("{\"original\": \"value\"}");
            Set<String> initialTags = Set.of("initial");
            var experiment = experimentResourceClient.createPartialExperiment()
                    .name("Original Name")
                    .metadata(originalMetadata)
                    .tags(initialTags)
                    .type(ExperimentType.REGULAR)
                    .build();
            var experimentId = experimentResourceClient.create(experiment, API_KEY, TEST_WORKSPACE);

            // when - update multiple fields including tags
            var updatedMetadata = JsonUtils.getJsonNodeFromString("{\"updated\": \"value\"}");
            Set<String> updatedTags = Set.of("updated1", "updated2");
            var updateRequest = ExperimentUpdate.builder()
                    .name("Updated Name")
                    .metadata(updatedMetadata)
                    .tags(updatedTags)
                    .type(ExperimentType.TRIAL)
                    .status(ExperimentStatus.RUNNING)
                    .build();
            experimentResourceClient.updateExperiment(experimentId, updateRequest, API_KEY, TEST_WORKSPACE,
                    HttpStatus.SC_NO_CONTENT);

            // then - verify all fields are updated
            var expectedExperiment = experiment.toBuilder()
                    .name("Updated Name")
                    .metadata(updatedMetadata)
                    .tags(updatedTags)
                    .type(ExperimentType.TRIAL)
                    .status(ExperimentStatus.RUNNING)
                    .build();
            getAndAssert(experimentId, expectedExperiment, TEST_WORKSPACE, API_KEY);
        }

        @Test
        @DisplayName("when creating multiple experiments with different tags, then each experiment has correct tags")
        void createMultipleExperimentsWithDifferentTags_thenEachHasCorrectTags() {
            // given
            Set<String> tags1 = Set.of("experiment1", "common");
            Set<String> tags2 = Set.of("experiment2", "common");
            Set<String> tags3 = Set.of("experiment3");

            var experiment1 = experimentResourceClient.createPartialExperiment()
                    .tags(tags1)
                    .build();
            var experiment2 = experimentResourceClient.createPartialExperiment()
                    .tags(tags2)
                    .build();
            var experiment3 = experimentResourceClient.createPartialExperiment()
                    .tags(tags3)
                    .build();

            // when
            var experimentId1 = experimentResourceClient.create(experiment1, API_KEY, TEST_WORKSPACE);
            var experimentId2 = experimentResourceClient.create(experiment2, API_KEY, TEST_WORKSPACE);
            var experimentId3 = experimentResourceClient.create(experiment3, API_KEY, TEST_WORKSPACE);

            // then - verify each experiment has its own tags
            getAndAssert(experimentId1, experiment1, TEST_WORKSPACE, API_KEY);
            getAndAssert(experimentId2, experiment2, TEST_WORKSPACE, API_KEY);
            getAndAssert(experimentId3, experiment3, TEST_WORKSPACE, API_KEY);
        }

        @Test
        @DisplayName("when sequentially updating tags multiple times, then latest tags are applied")
        void sequentiallyUpdateTags_thenLatestTagsApplied() {
            // given - create experiment with initial tags
            Set<String> initialTags = Set.of("initial");
            var experiment = experimentResourceClient.createPartialExperiment()
                    .tags(initialTags)
                    .build();
            var experimentId = experimentResourceClient.create(experiment, API_KEY, TEST_WORKSPACE);

            // when - first update
            Set<String> firstUpdateTags = Set.of("first", "first_update");
            var firstUpdate = ExperimentUpdate.builder()
                    .tags(firstUpdateTags)
                    .build();
            experimentResourceClient.updateExperiment(experimentId, firstUpdate, API_KEY, TEST_WORKSPACE,
                    HttpStatus.SC_NO_CONTENT);

            // then - verify the first update
            var expectedExperiment = experiment.toBuilder().tags(firstUpdateTags).build();
            var afterFirstUpdate = getAndAssert(experimentId, expectedExperiment,
                    TEST_WORKSPACE, API_KEY);
            assertThat(afterFirstUpdate.tags()).containsExactlyInAnyOrderElementsOf(firstUpdateTags);

            // when - second update
            Set<String> secondUpdateTags = Set.of("second", "second_update", "tags");
            var secondUpdate = ExperimentUpdate.builder()
                    .tags(secondUpdateTags)
                    .build();
            experimentResourceClient.updateExperiment(experimentId, secondUpdate, API_KEY, TEST_WORKSPACE,
                    HttpStatus.SC_NO_CONTENT);

            // then - verify the second update (should replace first update tags)
            expectedExperiment = experiment.toBuilder().tags(secondUpdateTags).build();
            getAndAssert(experimentId, expectedExperiment, TEST_WORKSPACE, API_KEY);
        }
    }

    @Nested
    @DisplayName("Pass Rate for Test Suite Experiments:")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class PassRate {

        @BeforeEach
        void setUp() {
            Mockito.reset(defaultEventBus);
        }

        private FeedbackScoreBatchItem score(Trace trace, String name, BigDecimal value) {
            return FeedbackScoreBatchItem.builder()
                    .id(trace.id())
                    .projectName(trace.projectName())
                    .name(name)
                    .categoryName("suite_assertion")
                    .value(value)
                    .source(ScoreSource.SDK)
                    .build();
        }

        @Test
        @DisplayName("when experiment is test_suite with assertion scores, then return pass rate")
        void findTestSuiteExperiment__thenReturnPassRate() {
            var workspaceName = UUID.randomUUID().toString();
            var workspaceId = UUID.randomUUID().toString();
            var apiKey = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            var project = podamFactory.manufacturePojo(Project.class);
            var projectId = projectResourceClient.createProject(project, apiKey, workspaceName);

            var experiment = experimentResourceClient.createPartialExperiment()
                    .evaluationMethod(EvaluationMethod.TEST_SUITE)
                    .optimizationId(null)
                    .build();
            createAndAssert(experiment, apiKey, workspaceName);

            var trace1 = podamFactory.manufacturePojo(Trace.class).toBuilder()
                    .projectName(project.name()).build();
            var trace2 = podamFactory.manufacturePojo(Trace.class).toBuilder()
                    .projectName(project.name()).build();
            var trace3 = podamFactory.manufacturePojo(Trace.class).toBuilder()
                    .projectName(project.name()).build();
            traceResourceClient.batchCreateTraces(List.of(trace1, trace2, trace3), apiKey, workspaceName);

            var item1 = podamFactory.manufacturePojo(ExperimentItem.class).toBuilder()
                    .experimentId(experiment.id())
                    .traceId(trace1.id())
                    .build();
            var item2 = podamFactory.manufacturePojo(ExperimentItem.class).toBuilder()
                    .experimentId(experiment.id())
                    .traceId(trace2.id())
                    .build();
            var item3 = podamFactory.manufacturePojo(ExperimentItem.class).toBuilder()
                    .experimentId(experiment.id())
                    .traceId(trace3.id())
                    .build();
            createAndAssert(new ExperimentItemsBatch(Set.of(item1, item2, item3)), apiKey, workspaceName);

            // trace1: assertion passes (1.0), trace2: assertion fails (0.0), trace3: assertion passes (1.0)
            var scoreName = UUID.randomUUID().toString();
            var scores = List.of(
                    score(trace1, scoreName, BigDecimal.ONE),
                    score(trace2, scoreName, BigDecimal.ZERO),
                    score(trace3, scoreName, BigDecimal.ONE));
            createScoreAndAssert(FeedbackScoreBatch.builder().scores(scores).build(), apiKey, workspaceName);

            var actual = experimentResourceClient.getExperiment(experiment.id(), apiKey, workspaceName);
            var expectedExperiment = experiment.toBuilder()
                    .duration(actual.duration())
                    .projectId(projectId)
                    .passedCount(2L)
                    .totalCount(3L)
                    .passRate(BigDecimal.valueOf(2).divide(BigDecimal.valueOf(3), 9, RoundingMode.HALF_UP))
                    .build();
            var asserted = getAndAssert(experiment.id(), expectedExperiment, workspaceName, apiKey);
            assertThat(asserted.assertionScores())
                    .usingRecursiveFieldByFieldElementComparator(RecursiveComparisonConfiguration.builder()
                            .withComparatorForType(StatsUtils::bigDecimalComparator, BigDecimal.class)
                            .build())
                    .containsExactly(AssertionScoreAverage.builder()
                            .name(scoreName)
                            .value(BigDecimal.valueOf(2).divide(BigDecimal.valueOf(3), 9, RoundingMode.HALF_UP))
                            .build());
        }

        @Test
        @DisplayName("when experiment is regular (not test_suite), then pass rate is null")
        void findRegularExperiment__thenPassRateIsNull() {
            var workspaceName = UUID.randomUUID().toString();
            var workspaceId = UUID.randomUUID().toString();
            var apiKey = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            var project = podamFactory.manufacturePojo(Project.class);
            var projectId = projectResourceClient.createProject(project, apiKey, workspaceName);

            var experiment = experimentResourceClient.createPartialExperiment()
                    .optimizationId(null)
                    .build();
            createAndAssert(experiment, apiKey, workspaceName);

            var trace = podamFactory.manufacturePojo(Trace.class).toBuilder()
                    .projectName(project.name()).build();
            traceResourceClient.batchCreateTraces(List.of(trace), apiKey, workspaceName);

            var item = podamFactory.manufacturePojo(ExperimentItem.class).toBuilder()
                    .experimentId(experiment.id())
                    .traceId(trace.id())
                    .build();
            createAndAssert(new ExperimentItemsBatch(Set.of(item)), apiKey, workspaceName);

            var scoreName = UUID.randomUUID().toString();
            createScoreAndAssert(FeedbackScoreBatch.builder()
                    .scores(List.of(score(trace, scoreName, BigDecimal.ONE))).build(), apiKey, workspaceName);

            var actual = experimentResourceClient.getExperiment(experiment.id(), apiKey, workspaceName);
            var expectedExperiment = experiment.toBuilder()
                    .duration(actual.duration())
                    .projectId(projectId)
                    .build();
            getAndAssert(experiment.id(), expectedExperiment, workspaceName, apiKey);
        }

        @Test
        @DisplayName("when test_suite has multiple assertions per run, then all must pass for run to pass")
        void findTestSuiteExperiment__multipleAssertions__thenAllMustPass() {
            var workspaceName = UUID.randomUUID().toString();
            var workspaceId = UUID.randomUUID().toString();
            var apiKey = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            var project = podamFactory.manufacturePojo(Project.class);
            var projectId = projectResourceClient.createProject(project, apiKey, workspaceName);

            var experiment = experimentResourceClient.createPartialExperiment()
                    .evaluationMethod(EvaluationMethod.TEST_SUITE)
                    .optimizationId(null)
                    .build();
            createAndAssert(experiment, apiKey, workspaceName);

            var trace1 = podamFactory.manufacturePojo(Trace.class).toBuilder()
                    .projectName(project.name()).build();
            var trace2 = podamFactory.manufacturePojo(Trace.class).toBuilder()
                    .projectName(project.name()).build();
            traceResourceClient.batchCreateTraces(List.of(trace1, trace2), apiKey, workspaceName);

            var item1 = podamFactory.manufacturePojo(ExperimentItem.class).toBuilder()
                    .experimentId(experiment.id())
                    .traceId(trace1.id())
                    .build();
            var item2 = podamFactory.manufacturePojo(ExperimentItem.class).toBuilder()
                    .experimentId(experiment.id())
                    .traceId(trace2.id())
                    .build();
            createAndAssert(new ExperimentItemsBatch(Set.of(item1, item2)), apiKey, workspaceName);

            // trace1: both assertions pass → run passes → item passes
            // trace2: one assertion passes, one fails → run fails → item fails
            var scoreName1 = UUID.randomUUID().toString();
            var scoreName2 = UUID.randomUUID().toString();
            var scores = List.of(
                    score(trace1, scoreName1, BigDecimal.ONE),
                    score(trace1, scoreName2, BigDecimal.ONE),
                    score(trace2, scoreName1, BigDecimal.ONE),
                    score(trace2, scoreName2, BigDecimal.ZERO));
            createScoreAndAssert(FeedbackScoreBatch.builder().scores(scores).build(), apiKey, workspaceName);

            var actual = experimentResourceClient.getExperiment(experiment.id(), apiKey, workspaceName);
            var expectedExperiment = experiment.toBuilder()
                    .duration(actual.duration())
                    .projectId(projectId)
                    .passedCount(1L)
                    .totalCount(2L)
                    .passRate(BigDecimal.valueOf(0.5))
                    .build();
            var asserted = getAndAssert(experiment.id(), expectedExperiment, workspaceName, apiKey);
            assertThat(asserted.assertionScores())
                    .usingRecursiveFieldByFieldElementComparator(RecursiveComparisonConfiguration.builder()
                            .withComparatorForType(StatsUtils::bigDecimalComparator, BigDecimal.class)
                            .build())
                    .containsExactlyInAnyOrder(
                            AssertionScoreAverage.builder().name(scoreName1).value(BigDecimal.ONE).build(),
                            AssertionScoreAverage.builder().name(scoreName2).value(BigDecimal.valueOf(0.5)).build());
        }

        @Test
        @DisplayName("when test_suite experiment has no items, then pass rate is null")
        void findTestSuiteExperiment__noItems__thenPassRateIsNull() {
            var workspaceName = UUID.randomUUID().toString();
            var workspaceId = UUID.randomUUID().toString();
            var apiKey = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            var experiment = experimentResourceClient.createPartialExperiment()
                    .evaluationMethod(EvaluationMethod.TEST_SUITE)
                    .optimizationId(null)
                    .build();
            createAndAssert(experiment, apiKey, workspaceName);

            getAndAssert(experiment.id(), experiment, workspaceName, apiKey);
        }

        @Test
        @DisplayName("when test_suite has items but no scores, then all items are skipped and pass_rate=null")
        void findTestSuiteExperiment__itemsNoScores__thenPassRateIsNull() {
            var workspaceName = UUID.randomUUID().toString();
            var workspaceId = UUID.randomUUID().toString();
            var apiKey = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            var project = podamFactory.manufacturePojo(Project.class);
            var projectId = projectResourceClient.createProject(project, apiKey, workspaceName);

            var experiment = experimentResourceClient.createPartialExperiment()
                    .evaluationMethod(EvaluationMethod.TEST_SUITE)
                    .optimizationId(null)
                    .build();
            createAndAssert(experiment, apiKey, workspaceName);

            var trace1 = podamFactory.manufacturePojo(Trace.class).toBuilder()
                    .projectName(project.name()).build();
            var trace2 = podamFactory.manufacturePojo(Trace.class).toBuilder()
                    .projectName(project.name()).build();
            traceResourceClient.batchCreateTraces(List.of(trace1, trace2), apiKey, workspaceName);

            var item1 = podamFactory.manufacturePojo(ExperimentItem.class).toBuilder()
                    .experimentId(experiment.id())
                    .traceId(trace1.id())
                    .build();
            var item2 = podamFactory.manufacturePojo(ExperimentItem.class).toBuilder()
                    .experimentId(experiment.id())
                    .traceId(trace2.id())
                    .build();
            createAndAssert(new ExperimentItemsBatch(Set.of(item1, item2)), apiKey, workspaceName);

            var actual = experimentResourceClient.getExperiment(experiment.id(), apiKey, workspaceName);
            var expectedExperiment = experiment.toBuilder()
                    .duration(actual.duration())
                    .projectId(projectId)
                    .passedCount(0L)
                    .totalCount(0L)
                    .build();
            getAndAssert(experiment.id(), expectedExperiment, workspaceName, apiKey);
        }

        @Test
        @DisplayName("when test_suite has mix of scored and unscored items, then skipped items are excluded from pass_rate")
        void findTestSuiteExperiment__someSkipped__thenExcludedFromPassRate() {
            var workspaceName = UUID.randomUUID().toString();
            var workspaceId = UUID.randomUUID().toString();
            var apiKey = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            var project = podamFactory.manufacturePojo(Project.class);
            var projectId = projectResourceClient.createProject(project, apiKey, workspaceName);

            var experiment = experimentResourceClient.createPartialExperiment()
                    .evaluationMethod(EvaluationMethod.TEST_SUITE)
                    .optimizationId(null)
                    .build();
            createAndAssert(experiment, apiKey, workspaceName);

            // 4 traces: trace1=passed, trace2=skipped (no scores), trace3=failed, trace4=skipped (no scores)
            var trace1 = podamFactory.manufacturePojo(Trace.class).toBuilder()
                    .projectName(project.name()).build();
            var trace2 = podamFactory.manufacturePojo(Trace.class).toBuilder()
                    .projectName(project.name()).build();
            var trace3 = podamFactory.manufacturePojo(Trace.class).toBuilder()
                    .projectName(project.name()).build();
            var trace4 = podamFactory.manufacturePojo(Trace.class).toBuilder()
                    .projectName(project.name()).build();
            traceResourceClient.batchCreateTraces(List.of(trace1, trace2, trace3, trace4), apiKey, workspaceName);

            var item1 = podamFactory.manufacturePojo(ExperimentItem.class).toBuilder()
                    .experimentId(experiment.id()).traceId(trace1.id()).build();
            var item2 = podamFactory.manufacturePojo(ExperimentItem.class).toBuilder()
                    .experimentId(experiment.id()).traceId(trace2.id()).build();
            var item3 = podamFactory.manufacturePojo(ExperimentItem.class).toBuilder()
                    .experimentId(experiment.id()).traceId(trace3.id()).build();
            var item4 = podamFactory.manufacturePojo(ExperimentItem.class).toBuilder()
                    .experimentId(experiment.id()).traceId(trace4.id()).build();
            createAndAssert(new ExperimentItemsBatch(Set.of(item1, item2, item3, item4)), apiKey, workspaceName);

            // Only score trace1 (pass) and trace3 (fail); trace2 and trace4 have no assertions
            var scoreName = UUID.randomUUID().toString();
            var scores = List.of(
                    score(trace1, scoreName, BigDecimal.ONE),
                    score(trace3, scoreName, BigDecimal.ZERO));
            createScoreAndAssert(FeedbackScoreBatch.builder().scores(scores).build(), apiKey, workspaceName);

            // pass_rate = 1 passed / (1 passed + 1 failed) = 0.5; skipped items excluded
            var actual = experimentResourceClient.getExperiment(experiment.id(), apiKey, workspaceName);
            var expectedExperiment = experiment.toBuilder()
                    .duration(actual.duration())
                    .projectId(projectId)
                    .passedCount(1L)
                    .totalCount(2L)
                    .passRate(BigDecimal.valueOf(0.5))
                    .build();
            getAndAssert(experiment.id(), expectedExperiment, workspaceName, apiKey);
        }

        @Test
        @DisplayName("when suite-level pass_threshold=2 and 2 of 3 runs pass, then item passes and pass_rate=1.0")
        void findTestSuiteExperiment__suiteThreshold__passThresholdMet() {
            var workspaceName = UUID.randomUUID().toString();
            var workspaceId = UUID.randomUUID().toString();
            var apiKey = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            var project = podamFactory.manufacturePojo(Project.class);
            var projectId = projectResourceClient.createProject(project, apiKey, workspaceName);

            // Create dataset with one item
            var dataset = buildDataset().toBuilder()
                    .id(null)
                    .build();
            var datasetId = datasetResourceClient.createDataset(dataset, apiKey, workspaceName);

            var datasetItem = podamFactory.manufacturePojo(DatasetItem.class).toBuilder()
                    .datasetId(datasetId)
                    .build();
            datasetResourceClient.createDatasetItems(
                    DatasetItemBatch.builder()
                            .datasetName(dataset.name())
                            .items(List.of(datasetItem))
                            .build(),
                    workspaceName, apiKey);
            var datasetItemId = datasetItem.id();

            // Create version 2 with execution_policy pass_threshold=2
            var versions = datasetResourceClient.listVersions(datasetId, apiKey, workspaceName);
            var version1 = versions.content().getFirst();

            var changes = DatasetItemChanges.builder()
                    .baseVersion(version1.id())
                    .executionPolicy(new ExecutionPolicy(3, 2))
                    .build();
            datasetResourceClient.applyDatasetItemChanges(
                    datasetId, changes, false, apiKey, workspaceName);

            // Create experiment linked to same dataset (auto-resolves to latest version = version2 with pass_threshold=2)
            var experiment = experimentResourceClient.createPartialExperiment()
                    .evaluationMethod(EvaluationMethod.TEST_SUITE)
                    .datasetName(dataset.name())
                    .optimizationId(null)
                    .build();
            var experimentId = experimentResourceClient.create(experiment, apiKey, workspaceName);

            // Create 3 traces (3 runs for the same dataset item)
            var trace1 = podamFactory.manufacturePojo(Trace.class).toBuilder()
                    .projectName(project.name()).build();
            var trace2 = podamFactory.manufacturePojo(Trace.class).toBuilder()
                    .projectName(project.name()).build();
            var trace3 = podamFactory.manufacturePojo(Trace.class).toBuilder()
                    .projectName(project.name()).build();
            traceResourceClient.batchCreateTraces(List.of(trace1, trace2, trace3), apiKey, workspaceName);

            // Create 3 experiment items all pointing to the same dataset_item_id
            var item1 = ExperimentItem.builder()
                    .experimentId(experimentId)
                    .datasetItemId(datasetItemId)
                    .traceId(trace1.id())
                    .build();
            var item2 = ExperimentItem.builder()
                    .experimentId(experimentId)
                    .datasetItemId(datasetItemId)
                    .traceId(trace2.id())
                    .build();
            var item3 = ExperimentItem.builder()
                    .experimentId(experimentId)
                    .datasetItemId(datasetItemId)
                    .traceId(trace3.id())
                    .build();
            experimentResourceClient.createExperimentItem(Set.of(item1, item2, item3), apiKey, workspaceName);

            // Score: 2 runs pass, 1 fails → runs_passed=2 >= pass_threshold=2 → item passes
            var scoreName = UUID.randomUUID().toString();
            var scores = List.of(
                    score(trace1, scoreName, BigDecimal.ONE),
                    score(trace2, scoreName, BigDecimal.ONE),
                    score(trace3, scoreName, BigDecimal.ZERO));
            createScoreAndAssert(FeedbackScoreBatch.builder().scores(scores).build(), apiKey, workspaceName);

            var actual = experimentResourceClient.getExperiment(experimentId, apiKey, workspaceName);
            var expectedExperiment = experiment.toBuilder()
                    .duration(actual.duration())
                    .datasetVersionId(actual.datasetVersionId())
                    .datasetVersionSummary(actual.datasetVersionSummary())
                    .projectId(projectId)
                    .passedCount(1L)
                    .totalCount(1L)
                    .passRate(BigDecimal.ONE)
                    .build();
            getAndAssert(experimentId, expectedExperiment, workspaceName, apiKey);
        }

        @Test
        @DisplayName("when suite-level pass_threshold=2 and only 1 of 3 runs pass, then item fails and pass_rate=0.0")
        void findTestSuiteExperiment__suiteThreshold__passThresholdNotMet() {
            var workspaceName = UUID.randomUUID().toString();
            var workspaceId = UUID.randomUUID().toString();
            var apiKey = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            var project = podamFactory.manufacturePojo(Project.class);
            var projectId = projectResourceClient.createProject(project, apiKey, workspaceName);

            // Create dataset with one item
            var dataset = buildDataset().toBuilder()
                    .id(null)
                    .build();
            var datasetId = datasetResourceClient.createDataset(dataset, apiKey, workspaceName);

            var datasetItem = podamFactory.manufacturePojo(DatasetItem.class).toBuilder()
                    .datasetId(datasetId)
                    .build();
            datasetResourceClient.createDatasetItems(
                    DatasetItemBatch.builder()
                            .datasetName(dataset.name())
                            .items(List.of(datasetItem))
                            .build(),
                    workspaceName, apiKey);
            var datasetItemId = datasetItem.id();

            // Create version 2 with execution_policy pass_threshold=2
            var versions = datasetResourceClient.listVersions(datasetId, apiKey, workspaceName);
            var version1 = versions.content().getFirst();

            var changes = DatasetItemChanges.builder()
                    .baseVersion(version1.id())
                    .executionPolicy(new ExecutionPolicy(3, 2))
                    .build();
            datasetResourceClient.applyDatasetItemChanges(
                    datasetId, changes, false, apiKey, workspaceName);

            // Create experiment linked to same dataset (auto-resolves to latest version = version2 with pass_threshold=2)
            var experiment = experimentResourceClient.createPartialExperiment()
                    .evaluationMethod(EvaluationMethod.TEST_SUITE)
                    .datasetName(dataset.name())
                    .optimizationId(null)
                    .build();
            var experimentId = experimentResourceClient.create(experiment, apiKey, workspaceName);

            // Create 3 traces (3 runs for the same dataset item)
            var trace1 = podamFactory.manufacturePojo(Trace.class).toBuilder()
                    .projectName(project.name()).build();
            var trace2 = podamFactory.manufacturePojo(Trace.class).toBuilder()
                    .projectName(project.name()).build();
            var trace3 = podamFactory.manufacturePojo(Trace.class).toBuilder()
                    .projectName(project.name()).build();
            traceResourceClient.batchCreateTraces(List.of(trace1, trace2, trace3), apiKey, workspaceName);

            // Create 3 experiment items all pointing to the same dataset_item_id
            var item1 = ExperimentItem.builder()
                    .experimentId(experimentId)
                    .datasetItemId(datasetItemId)
                    .traceId(trace1.id())
                    .build();
            var item2 = ExperimentItem.builder()
                    .experimentId(experimentId)
                    .datasetItemId(datasetItemId)
                    .traceId(trace2.id())
                    .build();
            var item3 = ExperimentItem.builder()
                    .experimentId(experimentId)
                    .datasetItemId(datasetItemId)
                    .traceId(trace3.id())
                    .build();
            experimentResourceClient.createExperimentItem(Set.of(item1, item2, item3), apiKey, workspaceName);

            // Score: only 1 run passes, 2 fail → runs_passed=1 < pass_threshold=2 → item fails
            var scoreName = UUID.randomUUID().toString();
            var scores = List.of(
                    score(trace1, scoreName, BigDecimal.ONE),
                    score(trace2, scoreName, BigDecimal.ZERO),
                    score(trace3, scoreName, BigDecimal.ZERO));
            createScoreAndAssert(FeedbackScoreBatch.builder().scores(scores).build(), apiKey, workspaceName);

            var actual = experimentResourceClient.getExperiment(experimentId, apiKey, workspaceName);
            var expectedExperiment = experiment.toBuilder()
                    .duration(actual.duration())
                    .datasetVersionId(actual.datasetVersionId())
                    .datasetVersionSummary(actual.datasetVersionSummary())
                    .projectId(projectId)
                    .passedCount(0L)
                    .totalCount(1L)
                    .passRate(BigDecimal.ZERO)
                    .build();
            var asserted = getAndAssert(experimentId, expectedExperiment, workspaceName, apiKey);
            assertThat(asserted.assertionScores())
                    .usingRecursiveFieldByFieldElementComparator(RecursiveComparisonConfiguration.builder()
                            .withComparatorForType(StatsUtils::bigDecimalComparator, BigDecimal.class)
                            .build())
                    .containsExactly(AssertionScoreAverage.builder()
                            .name(scoreName)
                            .value(BigDecimal.ONE.divide(BigDecimal.valueOf(3), 9, RoundingMode.HALF_UP))
                            .build());
        }

        @Test
        @DisplayName("when item-level pass_threshold=3 overrides suite default, then only that item requires 3 passing runs")
        void findTestSuiteExperiment__itemThreshold__overridesSuiteDefault() {
            var workspaceName = UUID.randomUUID().toString();
            var workspaceId = UUID.randomUUID().toString();
            var apiKey = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            var project = podamFactory.manufacturePojo(Project.class);
            var projectId = projectResourceClient.createProject(project, apiKey, workspaceName);

            // Create dataset with two items
            var dataset = buildDataset().toBuilder()
                    .id(null)
                    .build();
            var datasetId = datasetResourceClient.createDataset(dataset, apiKey, workspaceName);

            // itemA has per-item pass_threshold=3, itemB keeps default (1)
            var datasetItemA = podamFactory.manufacturePojo(DatasetItem.class).toBuilder()
                    .datasetId(datasetId)
                    .executionPolicy(new ExecutionPolicy(3, 3))
                    .build();
            var datasetItemB = podamFactory.manufacturePojo(DatasetItem.class).toBuilder()
                    .datasetId(datasetId)
                    .executionPolicy(null)
                    .build();
            datasetResourceClient.createDatasetItems(
                    DatasetItemBatch.builder()
                            .datasetName(dataset.name())
                            .items(List.of(datasetItemA, datasetItemB))
                            .build(),
                    workspaceName, apiKey);

            // Create experiment linked to same dataset
            var experiment = experimentResourceClient.createPartialExperiment()
                    .evaluationMethod(EvaluationMethod.TEST_SUITE)
                    .datasetName(dataset.name())
                    .optimizationId(null)
                    .build();
            var experimentId = experimentResourceClient.create(experiment, apiKey, workspaceName);

            // 3 runs per item (6 traces total)
            var traceA1 = podamFactory.manufacturePojo(Trace.class).toBuilder()
                    .projectName(project.name()).build();
            var traceA2 = podamFactory.manufacturePojo(Trace.class).toBuilder()
                    .projectName(project.name()).build();
            var traceA3 = podamFactory.manufacturePojo(Trace.class).toBuilder()
                    .projectName(project.name()).build();
            var traceB1 = podamFactory.manufacturePojo(Trace.class).toBuilder()
                    .projectName(project.name()).build();
            var traceB2 = podamFactory.manufacturePojo(Trace.class).toBuilder()
                    .projectName(project.name()).build();
            var traceB3 = podamFactory.manufacturePojo(Trace.class).toBuilder()
                    .projectName(project.name()).build();
            traceResourceClient.batchCreateTraces(
                    List.of(traceA1, traceA2, traceA3, traceB1, traceB2, traceB3), apiKey, workspaceName);

            // Experiment items: 3 runs for itemA, 3 runs for itemB
            experimentResourceClient.createExperimentItem(Set.of(
                    ExperimentItem.builder().experimentId(experimentId)
                            .datasetItemId(datasetItemA.id()).traceId(traceA1.id()).build(),
                    ExperimentItem.builder().experimentId(experimentId)
                            .datasetItemId(datasetItemA.id()).traceId(traceA2.id()).build(),
                    ExperimentItem.builder().experimentId(experimentId)
                            .datasetItemId(datasetItemA.id()).traceId(traceA3.id()).build(),
                    ExperimentItem.builder().experimentId(experimentId)
                            .datasetItemId(datasetItemB.id()).traceId(traceB1.id()).build(),
                    ExperimentItem.builder().experimentId(experimentId)
                            .datasetItemId(datasetItemB.id()).traceId(traceB2.id()).build(),
                    ExperimentItem.builder().experimentId(experimentId)
                            .datasetItemId(datasetItemB.id()).traceId(traceB3.id()).build()),
                    apiKey, workspaceName);

            // Score: 2 of 3 runs pass for each item
            // ItemA: 2 pass < pass_threshold=3 → item FAILS
            // ItemB: 2 pass >= default threshold=1 → item PASSES
            var scoreName = UUID.randomUUID().toString();
            var scores = List.of(
                    score(traceA1, scoreName, BigDecimal.ONE),
                    score(traceA2, scoreName, BigDecimal.ONE),
                    score(traceA3, scoreName, BigDecimal.ZERO),
                    score(traceB1, scoreName, BigDecimal.ONE),
                    score(traceB2, scoreName, BigDecimal.ONE),
                    score(traceB3, scoreName, BigDecimal.ZERO));
            createScoreAndAssert(FeedbackScoreBatch.builder().scores(scores).build(), apiKey, workspaceName);

            // ItemA fails (2 < 3), ItemB passes (2 >= 1) → passedCount=1, totalCount=2, passRate=0.5
            var actual = experimentResourceClient.getExperiment(experimentId, apiKey, workspaceName);
            var expectedExperiment = experiment.toBuilder()
                    .projectId(projectId)
                    .duration(actual.duration())
                    .datasetVersionId(actual.datasetVersionId())
                    .datasetVersionSummary(actual.datasetVersionSummary())
                    .passedCount(1L)
                    .totalCount(2L)
                    .passRate(BigDecimal.valueOf(0.5))
                    .build();
            var asserted = getAndAssert(experimentId, expectedExperiment, workspaceName, apiKey);
            assertThat(asserted.assertionScores())
                    .usingRecursiveFieldByFieldElementComparator(RecursiveComparisonConfiguration.builder()
                            .withComparatorForType(StatsUtils::bigDecimalComparator, BigDecimal.class)
                            .build())
                    .containsExactly(AssertionScoreAverage.builder()
                            .name(scoreName)
                            .value(BigDecimal.valueOf(4).divide(BigDecimal.valueOf(6), 9, RoundingMode.HALF_UP))
                            .build());
        }
    }

    @Nested
    @DisplayName("Assertion Results in Stream Endpoint:")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class AssertionResults {

        @BeforeEach
        void setUp() {
            Mockito.reset(defaultEventBus);
        }

        private FeedbackScoreBatchItem score(Trace trace, String name, BigDecimal value) {
            return FeedbackScoreBatchItem.builder()
                    .id(trace.id())
                    .projectName(trace.projectName())
                    .name(name)
                    .value(value)
                    .source(ScoreSource.SDK)
                    .build();
        }

        private FeedbackScoreBatchItem assertionScore(Trace trace, String name, BigDecimal value, String reason) {
            return FeedbackScoreBatchItem.builder()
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
        @DisplayName("when stream has suite_assertion scores, then split into assertion_results and compute status=passed")
        void streamExperimentItems__suiteAssertionScores__thenReturnAssertionResultsAndStatusPassed() {
            var workspaceName = UUID.randomUUID().toString();
            var workspaceId = UUID.randomUUID().toString();
            var apiKey = UUID.randomUUID().toString();
            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            var experiment = experimentResourceClient.createPartialExperiment()
                    .evaluationMethod(EvaluationMethod.TEST_SUITE)
                    .optimizationId(null)
                    .build();
            experimentResourceClient.create(experiment, apiKey, workspaceName);

            var trace = podamFactory.manufacturePojo(Trace.class);
            traceResourceClient.batchCreateTraces(List.of(trace), apiKey, workspaceName);

            var item = podamFactory.manufacturePojo(ExperimentItem.class).toBuilder()
                    .experimentId(experiment.id())
                    .traceId(trace.id())
                    .build();
            experimentResourceClient.createExperimentItem(Set.of(item), apiKey, workspaceName);

            var scores = List.of(
                    score(trace, "accuracy", BigDecimal.valueOf(0.85)),
                    assertionScore(trace, "Should link to docs", BigDecimal.ONE, "Links found"),
                    assertionScore(trace, "Should be concise", BigDecimal.ONE, "Under 200 words"));
            createScoreAndAssert(FeedbackScoreBatch.builder().scores(scores).build(), apiKey, workspaceName);

            var streamedItems = getExperimentItems(experiment.name(), apiKey, workspaceName);
            assertThat(streamedItems).hasSize(1);

            var streamedItem = streamedItems.getFirst();
            assertThat(streamedItem.assertionResults()).hasSize(2);
            assertThat(streamedItem.assertionResults()).allMatch(AssertionResult::passed);
            assertThat(streamedItem.status()).isEqualTo(RunStatus.PASSED);
            assertThat(streamedItem.feedbackScores()).hasSize(1);
            assertThat(streamedItem.feedbackScores().getFirst().name()).isEqualTo("accuracy");
        }

        @Test
        @DisplayName("when stream has failing suite_assertion, then status=failed")
        void streamExperimentItems__failingAssertions__thenStatusFailed() {
            var workspaceName = UUID.randomUUID().toString();
            var workspaceId = UUID.randomUUID().toString();
            var apiKey = UUID.randomUUID().toString();
            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            var experiment = experimentResourceClient.createPartialExperiment()
                    .evaluationMethod(EvaluationMethod.TEST_SUITE)
                    .optimizationId(null)
                    .build();
            experimentResourceClient.create(experiment, apiKey, workspaceName);

            var trace = podamFactory.manufacturePojo(Trace.class);
            traceResourceClient.batchCreateTraces(List.of(trace), apiKey, workspaceName);

            var item = podamFactory.manufacturePojo(ExperimentItem.class).toBuilder()
                    .experimentId(experiment.id())
                    .traceId(trace.id())
                    .build();
            experimentResourceClient.createExperimentItem(Set.of(item), apiKey, workspaceName);

            var scores = List.of(
                    assertionScore(trace, "Should link to docs", BigDecimal.ONE, "Links found"),
                    assertionScore(trace, "Should be concise", BigDecimal.ZERO, "Too long"));
            createScoreAndAssert(FeedbackScoreBatch.builder().scores(scores).build(), apiKey, workspaceName);

            var streamedItems = getExperimentItems(experiment.name(), apiKey, workspaceName);
            assertThat(streamedItems).hasSize(1);

            var streamedItem = streamedItems.getFirst();
            assertThat(streamedItem.assertionResults()).hasSize(2);
            assertThat(streamedItem.status()).isEqualTo(RunStatus.FAILED);
            assertThat(streamedItem.assertionResults())
                    .anySatisfy(r -> {
                        assertThat(r.value()).isEqualTo("Should link to docs");
                        assertThat(r.passed()).isTrue();
                    })
                    .anySatisfy(r -> {
                        assertThat(r.value()).isEqualTo("Should be concise");
                        assertThat(r.passed()).isFalse();
                        assertThat(r.reason()).isEqualTo("Too long");
                    });
            assertThat(streamedItem.feedbackScores()).isNull();
        }

        @Test
        @DisplayName("when stream has only regular scores (no suite_assertion), then no assertion_results and no status")
        void streamExperimentItems__regularScoresOnly__thenNoAssertionResults() {
            var workspaceName = UUID.randomUUID().toString();
            var workspaceId = UUID.randomUUID().toString();
            var apiKey = UUID.randomUUID().toString();
            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            var experiment = experimentResourceClient.createPartialExperiment()
                    .optimizationId(null)
                    .build();
            experimentResourceClient.create(experiment, apiKey, workspaceName);

            var trace = podamFactory.manufacturePojo(Trace.class);
            traceResourceClient.batchCreateTraces(List.of(trace), apiKey, workspaceName);

            var item = podamFactory.manufacturePojo(ExperimentItem.class).toBuilder()
                    .experimentId(experiment.id())
                    .traceId(trace.id())
                    .build();
            experimentResourceClient.createExperimentItem(Set.of(item), apiKey, workspaceName);

            var scores = List.of(score(trace, "accuracy", BigDecimal.valueOf(0.85)));
            createScoreAndAssert(FeedbackScoreBatch.builder().scores(scores).build(), apiKey, workspaceName);

            var streamedItems = getExperimentItems(experiment.name(), apiKey, workspaceName);
            assertThat(streamedItems).hasSize(1);

            var streamedItem = streamedItems.getFirst();
            assertThat(streamedItem.assertionResults()).isNull();
            assertThat(streamedItem.status()).isNull();
            assertThat(streamedItem.feedbackScores()).hasSize(1);
        }
    }

    private Map<String, Double> getUsage(List<Span> spans) {
        return spans.stream()
                .map(Span::usage)
                .map(Map::entrySet)
                .flatMap(Collection::stream)
                .collect(groupingBy(Map.Entry::getKey, averagingLong(Map.Entry::getValue)));
    }

    private BigDecimal getTotalEstimatedCostAvg(List<Span> spans) {

        BigDecimal accumulated = spans.stream()
                .map(Span::totalEstimatedCost)
                .reduce(BigDecimal::add)
                .orElse(BigDecimal.ZERO);

        return accumulated.divide(BigDecimal.valueOf(spans.size()), SCALE, RoundingMode.HALF_UP);
    }

    private BigDecimal getTotalEstimatedCost(List<Span> spans) {
        return spans.stream()
                .map(Span::totalEstimatedCost)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private Experiment createExperimentWithFeedbackScores(String apiKey, String workspaceName,
            String datasetName) {
        return createExperimentWithFeedbackScores(apiKey, workspaceName, datasetName, null, null);
    }

    private Experiment createExperimentWithFeedbackScores(String apiKey, String workspaceName,
            String datasetName, String projectName, UUID projectId) {
        var experiment = experimentResourceClient.createPartialExperiment()
                .datasetName(datasetName)
                .build();

        experimentResourceClient.create(experiment, apiKey, workspaceName);

        var expectedExperiment = getExperiment(experiment.id(), workspaceName, apiKey).toBuilder()
                .datasetName(null)
                .build();

        var traceBuilder = podamFactory.manufacturePojo(Trace.class).toBuilder();
        if (projectName != null) {
            traceBuilder.projectName(projectName);
        }
        var trace = traceBuilder.build();

        var traces = List.of(trace);

        traceResourceClient.batchCreateTraces(traces, apiKey, workspaceName);

        var scoreForTrace1 = makeTraceScores(trace);

        var traceIdToScoresMap = Stream
                .of(scoreForTrace1.stream())
                .flatMap(Function.identity())
                .collect(groupingBy(FeedbackScoreItem::id));

        // When storing the scores in batch, adding some more unrelated random ones
        var feedbackScoreBatch = podamFactory.manufacturePojo(FeedbackScoreBatch.class);
        feedbackScoreBatch = feedbackScoreBatch.toBuilder()
                .scores(Stream.concat(
                        feedbackScoreBatch.scores().stream(),
                        traceIdToScoresMap.values().stream().flatMap(List::stream))
                        .toList())
                .build();

        createScoreAndAssert(feedbackScoreBatch, apiKey, workspaceName);

        int totalNumberOfScores = traceIdToScoresMap.size();

        var experimentItems = IntStream.range(0, totalNumberOfScores)
                .mapToObj(i -> podamFactory.manufacturePojo(ExperimentItem.class).toBuilder()
                        .experimentId(expectedExperiment.id())
                        .traceId(traces.getFirst().id())
                        .feedbackScores(
                                traceIdToScoresMap.get(traces.getFirst().id()).stream()
                                        .map(FeedbackScoreMapper.INSTANCE::toFeedbackScore)
                                        .toList())
                        .build())
                .toList();

        var experimentItemsBatch = addRandomExperiments(experimentItems);

        createAndAssert(experimentItemsBatch, apiKey, workspaceName);

        Map<UUID, Map<String, BigDecimal>> expectedScoresPerExperiment = getExpectedScoresPerExperiment(
                List.of(expectedExperiment), experimentItems);

        List<BigDecimal> quantiles = getQuantities(traces.stream());

        var resultBuilder = expectedExperiment.toBuilder()
                .duration(new PercentageValues(quantiles.get(0), quantiles.get(1), quantiles.get(2)))
                .feedbackScores(expectedScoresPerExperiment.get(expectedExperiment.id()).entrySet().stream()
                        .map(e -> FeedbackScoreAverage.builder()
                                .name(e.getKey())
                                .value(avgFromList(List.of(e.getValue())))
                                .build())
                        .toList());
        if (projectId != null) {
            resultBuilder.projectId(projectId);
        }
        return resultBuilder.build();
    }

}
