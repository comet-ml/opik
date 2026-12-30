package com.comet.opik.api.resources.v1.priv;

import com.comet.opik.api.BatchDelete;
import com.comet.opik.api.ErrorCountWithDeviation;
import com.comet.opik.api.ErrorInfo;
import com.comet.opik.api.FeedbackScore;
import com.comet.opik.api.FeedbackScoreAverage;
import com.comet.opik.api.GuardrailsValidation;
import com.comet.opik.api.PercentageValues;
import com.comet.opik.api.Project;
import com.comet.opik.api.ProjectIdLastUpdated;
import com.comet.opik.api.ProjectRetrieve;
import com.comet.opik.api.ProjectStatsSummary;
import com.comet.opik.api.ProjectUpdate;
import com.comet.opik.api.ReactServiceErrorResponse;
import com.comet.opik.api.Source;
import com.comet.opik.api.Span;
import com.comet.opik.api.Trace;
import com.comet.opik.api.TraceUpdate;
import com.comet.opik.api.Visibility;
import com.comet.opik.api.error.ErrorMessage;
import com.comet.opik.api.filter.Operator;
import com.comet.opik.api.filter.TraceField;
import com.comet.opik.api.filter.TraceFilter;
import com.comet.opik.api.metrics.KpiCardRequest;
import com.comet.opik.api.metrics.WorkspaceMetricsSummaryRequest;
import com.comet.opik.api.resources.utils.AuthTestUtils;
import com.comet.opik.api.resources.utils.BigDecimalCollectors;
import com.comet.opik.api.resources.utils.ClickHouseContainerUtils;
import com.comet.opik.api.resources.utils.ClientSupportUtils;
import com.comet.opik.api.resources.utils.DurationUtils;
import com.comet.opik.api.resources.utils.MigrationUtils;
import com.comet.opik.api.resources.utils.MySQLContainerUtils;
import com.comet.opik.api.resources.utils.ProjectStatsSummaryItemMapper;
import com.comet.opik.api.resources.utils.ProtectedEndpoint;
import com.comet.opik.api.resources.utils.RedisContainerUtils;
import com.comet.opik.api.resources.utils.StatsUtils;
import com.comet.opik.api.resources.utils.TestDropwizardAppExtensionUtils;
import com.comet.opik.api.resources.utils.TestUtils;
import com.comet.opik.api.resources.utils.WireMockUtils;
import com.comet.opik.api.resources.utils.resources.GuardrailsGenerator;
import com.comet.opik.api.resources.utils.resources.GuardrailsResourceClient;
import com.comet.opik.api.resources.utils.resources.ProjectResourceClient;
import com.comet.opik.api.resources.utils.resources.SpanResourceClient;
import com.comet.opik.api.resources.utils.resources.TraceResourceClient;
import com.comet.opik.api.resources.utils.resources.WorkspaceResourceClient;
import com.comet.opik.api.resources.utils.traces.TraceDBUtils;
import com.comet.opik.api.sorting.Direction;
import com.comet.opik.api.sorting.SortableFields;
import com.comet.opik.api.sorting.SortingField;
import com.comet.opik.domain.DemoData;
import com.comet.opik.domain.EntityType;
import com.comet.opik.domain.FeedbackScoreDAO;
import com.comet.opik.domain.GuardrailResult;
import com.comet.opik.domain.GuardrailsMapper;
import com.comet.opik.domain.IdGenerator;
import com.comet.opik.domain.ProjectService;
import com.comet.opik.domain.TestIdGeneratorFactory;
import com.comet.opik.domain.retention.RetentionUtils;
import com.comet.opik.extensions.DropwizardAppExtensionProvider;
import com.comet.opik.extensions.RegisterApp;
import com.comet.opik.infrastructure.DatabaseAnalyticsFactory;
import com.comet.opik.infrastructure.auth.RequestContext;
import com.comet.opik.infrastructure.auth.WorkspaceUserPermission;
import com.comet.opik.infrastructure.db.TransactionTemplateAsync;
import com.comet.opik.podam.PodamFactoryUtils;
import com.comet.opik.utils.JsonUtils;
import com.comet.opik.utils.ValidationUtils;
import com.github.tomakehurst.wiremock.client.WireMock;
import com.redis.testcontainers.RedisContainer;
import jakarta.ws.rs.HttpMethod;
import jakarta.ws.rs.client.Entity;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import org.apache.commons.lang3.RandomStringUtils;
import org.apache.http.HttpStatus;
import org.awaitility.Awaitility;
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
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.testcontainers.clickhouse.ClickHouseContainer;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.lifecycle.Startables;
import org.testcontainers.mysql.MySQLContainer;
import ru.vyarus.dropwizard.guice.test.ClientSupport;
import ru.vyarus.dropwizard.guice.test.jupiter.ext.TestDropwizardAppExtension;
import uk.co.jemos.podam.api.PodamFactory;
import uk.co.jemos.podam.api.PodamUtils;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static com.comet.opik.api.FeedbackScoreItem.FeedbackScoreBatchItem;
import static com.comet.opik.api.ProjectStatsSummary.ProjectStatsSummaryItem;
import static com.comet.opik.api.Visibility.PRIVATE;
import static com.comet.opik.api.Visibility.PUBLIC;
import static com.comet.opik.api.resources.utils.ClickHouseContainerUtils.DATABASE_NAME;
import static com.comet.opik.api.resources.utils.FeedbackScoreAssertionUtils.assertFeedbackScoreNames;
import static com.comet.opik.api.resources.utils.TestHttpClientUtils.FAKE_API_KEY_MESSAGE;
import static com.comet.opik.api.resources.utils.TestHttpClientUtils.MATRIX_PARAMETERS_RESPONSE;
import static com.comet.opik.api.resources.utils.TestHttpClientUtils.NOT_FOUND_RESPONSE;
import static com.comet.opik.api.resources.utils.TestHttpClientUtils.NO_API_KEY_RESPONSE;
import static com.comet.opik.api.resources.utils.TestHttpClientUtils.UNAUTHORIZED_RESPONSE;
import static com.comet.opik.domain.ProjectService.DEFAULT_PROJECT;
import static com.comet.opik.infrastructure.auth.RequestContext.SESSION_COOKIE;
import static com.comet.opik.infrastructure.auth.RequestContext.WORKSPACE_HEADER;
import static com.comet.opik.infrastructure.auth.WorkspaceUserPermission.PROJECT_EDIT;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.matching;
import static com.github.tomakehurst.wiremock.client.WireMock.matchingJsonPath;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static java.util.stream.Collectors.averagingDouble;
import static java.util.stream.Collectors.groupingBy;
import static java.util.stream.Collectors.toMap;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;
import static org.junit.jupiter.params.provider.Arguments.arguments;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@DisplayName("Project Resource Test")
@ExtendWith(DropwizardAppExtensionProvider.class)
class ProjectsResourceTest {

    public static final String URL_PATTERN = "http://.*/v1/private/projects/.{8}-.{4}-.{4}-.{4}-.{12}";
    public static final String URL_TEMPLATE = "%s/v1/private/projects";
    public static final String URL_TEMPLATE_TRACE = "%s/v1/private/traces";
    public static final String[] IGNORED_FIELDS = {"createdBy", "lastUpdatedBy", "createdAt", "lastUpdatedAt",
            "lastUpdatedTraceAt", "feedbackScores", "duration", "totalEstimatedCost", "totalEstimatedCostSum", "usage",
            "traceCount", "threadCount", "guardrailsFailedCount", "errorCount"};
    public static final String[] IGNORED_FIELD_MIN = {"createdBy", "lastUpdatedBy", "createdAt", "lastUpdatedAt",
            "lastUpdatedTraceAt", "threadCount"};

    private static final String API_KEY = UUID.randomUUID().toString();
    private static final String USER = UUID.randomUUID().toString();
    private static final String WORKSPACE_ID = UUID.randomUUID().toString();
    private static final String TEST_WORKSPACE = UUID.randomUUID().toString();

    private final RedisContainer REDIS = RedisContainerUtils.newRedisContainer();
    private final GenericContainer<?> ZOOKEEPER_CONTAINER = ClickHouseContainerUtils.newZookeeperContainer();
    private final ClickHouseContainer CLICKHOUSE_CONTAINER = ClickHouseContainerUtils
            .newClickHouseContainer(ZOOKEEPER_CONTAINER);
    private final MySQLContainer MYSQL = MySQLContainerUtils.newMySQLContainer();
    private final WireMockUtils.WireMockRuntime wireMock;

    @RegisterApp
    private final TestDropwizardAppExtension app;

    {
        Startables.deepStart(REDIS, CLICKHOUSE_CONTAINER, MYSQL, ZOOKEEPER_CONTAINER).join();

        wireMock = WireMockUtils.startWireMock();

        DatabaseAnalyticsFactory databaseAnalyticsFactory = ClickHouseContainerUtils
                .newDatabaseAnalyticsFactory(CLICKHOUSE_CONTAINER, DATABASE_NAME);

        MigrationUtils.runMysqlDbMigration(MYSQL);
        MigrationUtils.runClickhouseDbMigration(CLICKHOUSE_CONTAINER);

        app = TestDropwizardAppExtensionUtils.newTestDropwizardAppExtension(
                MYSQL.getJdbcUrl(), databaseAnalyticsFactory, wireMock.runtimeInfo(), REDIS.getRedisURI());
    }

    private final PodamFactory factory = PodamFactoryUtils.newPodamFactory();
    private static final IdGenerator idGenerator = TestIdGeneratorFactory.create();

    private String baseURI;
    private ClientSupport client;
    private ProjectService projectService;
    private TraceResourceClient traceResourceClient;
    private SpanResourceClient spanResourceClient;
    private ProjectResourceClient projectResourceClient;
    private GuardrailsResourceClient guardrailsResourceClient;
    private WorkspaceResourceClient workspaceResourceClient;
    private GuardrailsGenerator guardrailsGenerator;

    @BeforeAll
    void setUpAll(ClientSupport client, ProjectService projectService) {

        this.baseURI = TestUtils.getBaseUrl(client);
        this.client = client;
        this.projectService = projectService;

        ClientSupportUtils.config(client);

        mockTargetWorkspace(API_KEY, TEST_WORKSPACE, WORKSPACE_ID);

        this.traceResourceClient = new TraceResourceClient(this.client, baseURI);
        this.spanResourceClient = new SpanResourceClient(this.client, baseURI);
        this.projectResourceClient = new ProjectResourceClient(this.client, baseURI, factory);
        this.guardrailsResourceClient = new GuardrailsResourceClient(this.client, baseURI);
        this.workspaceResourceClient = new WorkspaceResourceClient(this.client, baseURI, factory);
        this.guardrailsGenerator = new GuardrailsGenerator();
    }

    private void mockTargetWorkspace(String apiKey, String workspaceName, String workspaceId) {
        AuthTestUtils.mockTargetWorkspace(wireMock.server(), apiKey, workspaceName, workspaceId, USER);
    }

    private void mockSessionCookieTargetWorkspace(String sessionToken, String workspaceName,
            String workspaceId) {
        AuthTestUtils.mockSessionCookieTargetWorkspace(wireMock.server(), sessionToken, workspaceName, workspaceId,
                USER);
    }

    @AfterAll
    void tearDownAll() {
        wireMock.server().stop();
    }

    private UUID createProject(Project project) {
        return createProject(project, API_KEY, TEST_WORKSPACE);
    }

    private UUID createProject(Project project, String apiKey, String workspaceName) {
        try (var actualResponse = client.target(URL_TEMPLATE.formatted(baseURI))
                .request()
                .accept(MediaType.APPLICATION_JSON_TYPE)
                .header(HttpHeaders.AUTHORIZATION, apiKey)
                .header(WORKSPACE_HEADER, workspaceName)
                .post(Entity.json(project))) {

            assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(201);

            return TestUtils.getIdFromLocation(actualResponse.getLocation());
        }
    }

    @Nested
    @DisplayName("Required permissions")
    class RequiredPermissionsTest {

        static Stream<ProtectedEndpoint> protectedEndpoints() {
            var id = UUID.randomUUID();
            return Stream.of(
                    ProtectedEndpoint.patch("/v1/private/projects/" + id, PROJECT_EDIT));
        }

        static Stream<Arguments> permissionDenials() {
            return ProtectedEndpoint.permissionDenials(protectedEndpoints());
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("protectedEndpoints")
        @DisplayName("Endpoint passes exactly its required permissions to the auth endpoint")
        void endpointPassesExactlyItsRequiredPermissions(ProtectedEndpoint endpoint) {
            endpoint.assertSendsRequiredPermissions(wireMock.server(), client, baseURI);
        }

        @ParameterizedTest(name = "{0} without {1}")
        @MethodSource("permissionDenials")
        @DisplayName("Endpoint returns 403 when a required permission is denied")
        void endpointReturnsForbiddenWhenRequiredPermissionDenied(ProtectedEndpoint endpoint,
                WorkspaceUserPermission deniedPermission) {
            endpoint.assertForbiddenWhenDenied(wireMock.server(), client, baseURI, deniedPermission);
        }

        @Test
        @DisplayName("Delete project by id passes required permissions to auth endpoint")
        void deleteProjectByIdPassesRequiredPermissionsToAuthEndpoint() {
            String apiKey = UUID.randomUUID().toString();
            String workspaceName = "test-workspace-" + UUID.randomUUID();
            String workspaceId = UUID.randomUUID().toString();
            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            var project = Project.builder().name(factory.manufacturePojo(String.class)).build();
            var id = createProject(project, apiKey, workspaceName);

            wireMock.server().resetRequests();
            client.target(URL_TEMPLATE.formatted(baseURI))
                    .path(id.toString())
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, apiKey)
                    .header(WORKSPACE_HEADER, workspaceName)
                    .delete()
                    .close();

            wireMock.server().verify(
                    postRequestedFor(urlPathEqualTo("/opik/auth"))
                            .withRequestBody(matchingJsonPath("$.requiredPermissions[0]",
                                    equalTo(WorkspaceUserPermission.PROJECT_DELETE.getValue()))));
        }

        @Test
        @DisplayName("Delete projects batch passes required permissions to auth endpoint")
        void deleteProjectsBatchPassesRequiredPermissionsToAuthEndpoint() {
            String apiKey = UUID.randomUUID().toString();
            String workspaceName = "test-workspace-" + UUID.randomUUID();
            String workspaceId = UUID.randomUUID().toString();
            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            var project = Project.builder().name(factory.manufacturePojo(String.class)).build();
            var id = createProject(project, apiKey, workspaceName);

            wireMock.server().resetRequests();
            client.target(URL_TEMPLATE.formatted(baseURI))
                    .path("delete")
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, apiKey)
                    .header(WORKSPACE_HEADER, workspaceName)
                    .post(Entity.json(new BatchDelete(Set.of(id))))
                    .close();

            wireMock.server().verify(
                    postRequestedFor(urlPathEqualTo("/opik/auth"))
                            .withRequestBody(matchingJsonPath("$.requiredPermissions[0]",
                                    equalTo(WorkspaceUserPermission.PROJECT_DELETE.getValue()))));
        }

        @Test
        @DisplayName("Create project returns 403 when permission is denied")
        void createProjectReturnsForbiddenWhenPermissionDenied() {
            String apiKey = UUID.randomUUID().toString();
            String workspaceName = "test-workspace-" + UUID.randomUUID();

            AuthTestUtils.mockTargetWorkspaceDenyPermission(wireMock.server(), apiKey, workspaceName,
                    WorkspaceUserPermission.PROJECT_CREATE.getValue());

            try (var response = projectResourceClient.callCreateProject(
                    factory.manufacturePojo(Project.class), apiKey, workspaceName)) {
                assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_FORBIDDEN);
            }
        }

        @Test
        @DisplayName("Find projects returns 403 when PROJECT_DATA_VIEW permission is denied")
        void findProjectsReturnsForbiddenWhenPermissionDenied() {
            String apiKey = UUID.randomUUID().toString();
            String workspaceName = "test-workspace-" + UUID.randomUUID();

            AuthTestUtils.mockTargetWorkspaceDenyPermission(wireMock.server(), apiKey, workspaceName,
                    WorkspaceUserPermission.PROJECT_DATA_VIEW.getValue());

            wireMock.server().resetRequests();
            try (var response = projectResourceClient.callFindProjects(apiKey, workspaceName)) {
                assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_FORBIDDEN);
            }

            wireMock.server().verify(
                    postRequestedFor(urlPathEqualTo("/opik/auth"))
                            .withRequestBody(matchingJsonPath("$.requiredPermissions[0]",
                                    equalTo(WorkspaceUserPermission.PROJECT_DATA_VIEW.getValue()))));
        }

        @Test
        @DisplayName("Get project KPI cards returns 403 when permission is denied")
        void getProjectKpiCardsReturnsForbiddenWhenPermissionDenied() {
            String apiKey = UUID.randomUUID().toString();
            String workspaceName = "test-workspace-" + UUID.randomUUID();

            AuthTestUtils.mockTargetWorkspaceDenyPermission(wireMock.server(), apiKey, workspaceName,
                    WorkspaceUserPermission.PROJECT_DATA_VIEW.getValue());

            var request = KpiCardRequest.builder()
                    .entityType(KpiCardRequest.EntityType.TRACES)
                    .intervalStart(Instant.now().minus(Duration.ofDays(1)))
                    .intervalEnd(Instant.now())
                    .build();

            try (var response = projectResourceClient.getKpiCardsRaw(UUID.randomUUID(), request, apiKey,
                    workspaceName)) {
                assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_FORBIDDEN);
            }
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

        Stream<Arguments> credentialsByVisibility() {
            return credentials().flatMap(credential -> Stream.of(PRIVATE, PUBLIC)
                    .map(visibility -> arguments(credential.get()[0], visibility, credential.get()[1],
                            credential.get()[2])));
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
        }

        Stream<Arguments> matrixParameterRequests() {
            var paths = List.of(
                    "/v1;version=1/private/projects",
                    "/v1/private;scope=all/projects",
                    "/v1/private/projects;page=2",
                    "/v1/private/projects/;page=2");
            var methods = List.of("GET", "POST", "OPTIONS");
            return credentials().flatMap(credential -> paths.stream()
                    .flatMap(path -> methods.stream().map(method -> arguments(credential.get()[0], method, path))));
        }

        @ParameterizedTest
        @MethodSource("matrixParameterRequests")
        @DisplayName("any request: when the path carries matrix parameters, then not found regardless of credentials")
        void anyRequest__whenPathCarriesMatrixParameters__thenNotFound(String apiKey, String method, String path) {
            wireMock.server().resetRequests();

            try (var actualResponse = client.target(baseURI + path)
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, apiKey)
                    .header(WORKSPACE_HEADER, UUID.randomUUID().toString())
                    .method(method)) {

                assertThat(actualResponse.getStatus()).isEqualTo(404);
                assertThat(actualResponse.readEntity(io.dropwizard.jersey.errors.ErrorMessage.class))
                        .isEqualTo(MATRIX_PARAMETERS_RESPONSE);
            }
            wireMock.server().verify(0, postRequestedFor(urlPathEqualTo("/opik/auth")));
        }

        Stream<Arguments> failingCredentials() {
            return Stream.of(
                    arguments(fakeApikey, UNAUTHORIZED_RESPONSE),
                    arguments("", NO_API_KEY_RESPONSE));
        }

        @Test
        @DisplayName("create project: when the query string carries a semicolon, then created")
        void createProject__whenQueryStringCarriesSemicolon__thenCreated() {
            var project = factory.manufacturePojo(Project.class);
            String workspaceName = UUID.randomUUID().toString();
            mockTargetWorkspace(okApikey, workspaceName, WORKSPACE_ID);

            try (var actualResponse = client.target(URL_TEMPLATE.formatted(baseURI) + "?source=a;b")
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, okApikey)
                    .header(WORKSPACE_HEADER, workspaceName)
                    .post(Entity.entity(project, MediaType.APPLICATION_JSON_TYPE))) {

                assertThat(actualResponse.getStatus()).isEqualTo(201);
                assertThat(actualResponse.hasEntity()).isFalse();
            }
        }

        @ParameterizedTest
        @MethodSource("failingCredentials")
        @DisplayName("create project: when the query string carries a semicolon and the credentials fail, then unauthorized")
        void createProject__whenQueryStringCarriesSemicolonAndCredentialsFail__thenUnauthorized(String apiKey,
                io.dropwizard.jersey.errors.ErrorMessage errorMessage) {
            var project = factory.manufacturePojo(Project.class);
            String workspaceName = UUID.randomUUID().toString();
            mockTargetWorkspace(okApikey, workspaceName, WORKSPACE_ID);

            try (var actualResponse = client.target(URL_TEMPLATE.formatted(baseURI) + "?source=a;b")
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, apiKey)
                    .header(WORKSPACE_HEADER, workspaceName)
                    .post(Entity.entity(project, MediaType.APPLICATION_JSON_TYPE))) {

                assertThat(actualResponse.getStatus()).isEqualTo(401);
                assertThat(actualResponse.readEntity(io.dropwizard.jersey.errors.ErrorMessage.class))
                        .isEqualTo(errorMessage);
            }
        }

        @Test
        @DisplayName("get project by id: when the path parameter carries an encoded semicolon, then not found")
        void getProjectById__whenPathParameterCarriesEncodedSemicolon__thenNotFound() {
            String workspaceName = UUID.randomUUID().toString();
            mockTargetWorkspace(okApikey, workspaceName, WORKSPACE_ID);

            try (var actualResponse = client.getClient().target(URL_TEMPLATE.formatted(baseURI) + "/%3B")
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, okApikey)
                    .header(WORKSPACE_HEADER, workspaceName)
                    .get()) {

                assertThat(actualResponse.getStatus()).isEqualTo(404);
                assertThat(actualResponse.readEntity(io.dropwizard.jersey.errors.ErrorMessage.class))
                        .isEqualTo(NOT_FOUND_RESPONSE);
            }
        }

        @ParameterizedTest
        @MethodSource("failingCredentials")
        @DisplayName("get project by id: when the path parameter carries an encoded semicolon and the credentials fail, then unauthorized")
        void getProjectById__whenPathParameterCarriesEncodedSemicolonAndCredentialsFail__thenUnauthorized(
                String apiKey, io.dropwizard.jersey.errors.ErrorMessage errorMessage) {
            String workspaceName = UUID.randomUUID().toString();
            mockTargetWorkspace(okApikey, workspaceName, WORKSPACE_ID);

            try (var actualResponse = client.getClient().target(URL_TEMPLATE.formatted(baseURI) + "/%3B")
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, apiKey)
                    .header(WORKSPACE_HEADER, workspaceName)
                    .get()) {

                assertThat(actualResponse.getStatus()).isEqualTo(401);
                assertThat(actualResponse.readEntity(io.dropwizard.jersey.errors.ErrorMessage.class))
                        .isEqualTo(errorMessage);
            }
        }

        @ParameterizedTest
        @ValueSource(strings = {"/v1//private/projects", "/v1%2Fprivate/projects"})
        @DisplayName("find projects: when the path carries an empty or encoded segment separator, then bad request")
        void findProjects__whenPathCarriesEmptyOrEncodedSeparator__thenBadRequest(String path) {
            String workspaceName = UUID.randomUUID().toString();
            mockTargetWorkspace(okApikey, workspaceName, WORKSPACE_ID);

            try (var actualResponse = client.getClient().target(baseURI + path)
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, okApikey)
                    .header(WORKSPACE_HEADER, workspaceName)
                    .get()) {

                assertThat(actualResponse.getStatus()).isEqualTo(400);
            }
        }

        @ParameterizedTest
        @ValueSource(strings = {
                "/v1/./private/projects",
                "/v1/private/../private/projects",
                "/v1/%70rivate/projects"})
        @DisplayName("find projects: when the path carries a dot segment or an encoded letter, then not found")
        void findProjects__whenPathCarriesDotSegmentOrEncodedLetter__thenNotFound(String path) {
            String workspaceName = UUID.randomUUID().toString();
            mockTargetWorkspace(okApikey, workspaceName, WORKSPACE_ID);

            try (var actualResponse = client.getClient().target(baseURI + path)
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, okApikey)
                    .header(WORKSPACE_HEADER, workspaceName)
                    .get()) {

                assertThat(actualResponse.getStatus()).isEqualTo(404);
                assertThat(actualResponse.readEntity(io.dropwizard.jersey.errors.ErrorMessage.class))
                        .isEqualTo(NOT_FOUND_RESPONSE);
            }
        }

        @ParameterizedTest
        @MethodSource("credentials")
        @DisplayName("create project: when api key is present, then return proper response")
        void createProject__whenApiKeyIsPresent__thenReturnProperResponse(String apiKey, boolean success,
                io.dropwizard.jersey.errors.ErrorMessage errorMessage) {

            var project = factory.manufacturePojo(Project.class);
            String workspaceName = UUID.randomUUID().toString();

            mockTargetWorkspace(okApikey, workspaceName, WORKSPACE_ID);

            try (var actualResponse = client.target(URL_TEMPLATE.formatted(baseURI))
                    .request()
                    .accept(MediaType.APPLICATION_JSON_TYPE)
                    .header(HttpHeaders.AUTHORIZATION, apiKey)
                    .header(WORKSPACE_HEADER, workspaceName)
                    .post(Entity.entity(project, MediaType.APPLICATION_JSON_TYPE))) {

                if (success) {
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
        @MethodSource("credentialsByVisibility")
        @DisplayName("get project by id: when api key is present, then return proper response for any visibility")
        void getProjectById__whenApiKeyIsPresent__thenReturnProperResponse(String apiKey, Visibility visibility,
                boolean success, io.dropwizard.jersey.errors.ErrorMessage errorMessage) {

            String workspaceName = UUID.randomUUID().toString();

            mockTargetWorkspace(okApikey, workspaceName, WORKSPACE_ID);

            var id = createProject(factory.manufacturePojo(Project.class).toBuilder().visibility(visibility).build());

            try (var actualResponse = client.target(URL_TEMPLATE.formatted(baseURI))
                    .path(id.toString())
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, apiKey)
                    .header(WORKSPACE_HEADER, workspaceName)
                    .get()) {

                if (success) {
                    assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(200);
                    assertThat(actualResponse.readEntity(Project.class).id()).isEqualTo(id);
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
        @DisplayName("update project: when api key is present, then return proper response")
        void updateProject__whenApiKeyIsPresent__thenReturnProperResponse(String apiKey, boolean success,
                io.dropwizard.jersey.errors.ErrorMessage errorMessage) {

            String workspaceName = UUID.randomUUID().toString();

            mockTargetWorkspace(okApikey, workspaceName, WORKSPACE_ID);

            var id = createProject(factory.manufacturePojo(Project.class), okApikey, workspaceName);

            try (var actualResponse = client.target(URL_TEMPLATE.formatted(baseURI))
                    .path(id.toString())
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, apiKey)
                    .header(WORKSPACE_HEADER, workspaceName)
                    .method(HttpMethod.PATCH, Entity.json(factory.manufacturePojo(ProjectUpdate.class)))) {

                if (success) {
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
        @DisplayName("delete project: when api key is present, then return proper response")
        void deleteProject__whenApiKeyIsPresent__thenReturnProperResponse(String apiKey, boolean success,
                io.dropwizard.jersey.errors.ErrorMessage errorMessage) {

            String workspaceName = UUID.randomUUID().toString();

            mockTargetWorkspace(okApikey, workspaceName, WORKSPACE_ID);

            var id = createProject(factory.manufacturePojo(Project.class), okApikey, workspaceName);

            try (var actualResponse = client.target(URL_TEMPLATE.formatted(baseURI))
                    .path(id.toString())
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, apiKey)
                    .header(WORKSPACE_HEADER, workspaceName)
                    .delete()) {

                if (success) {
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
        @DisplayName("get projects: when api key is present, then return proper response for any visibility")
        void getProjects__whenApiKeyIsPresent__thenReturnProperResponse(String apiKey, boolean success,
                io.dropwizard.jersey.errors.ErrorMessage errorMessage) {

            var workspaceName = UUID.randomUUID().toString();
            String workspaceId = UUID.randomUUID().toString();

            mockTargetWorkspace(okApikey, workspaceName, workspaceId);

            var projects = prepareProjectsListWithOnePublic();
            projects.forEach(project -> createProject(project, okApikey, workspaceName));

            try (var actualResponse = client.target(URL_TEMPLATE.formatted(baseURI))
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, apiKey)
                    .header(WORKSPACE_HEADER, workspaceName)
                    .get()) {

                if (success) {
                    assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(200);
                    assertThat(actualResponse.readEntity(Project.ProjectPage.class).content())
                            .hasSize(projects.size());
                } else {
                    assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(401);
                    assertThat(actualResponse.hasEntity()).isTrue();
                    assertThat(actualResponse.readEntity(io.dropwizard.jersey.errors.ErrorMessage.class))
                            .isEqualTo(errorMessage);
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

        Stream<Arguments> credentialsByVisibility() {
            return credentials().flatMap(credential -> Stream.of(PRIVATE, PUBLIC)
                    .map(visibility -> arguments(credential.get()[0], visibility, credential.get()[1],
                            credential.get()[2])));
        }

        @BeforeAll
        void setUp() {
            wireMock.server().stubFor(
                    post(urlPathEqualTo("/opik/auth-session"))
                            .withCookie(SESSION_COOKIE, equalTo(sessionToken))
                            .withRequestBody(matchingJsonPath("$.workspaceName", matching("OK_.+")))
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

        @ParameterizedTest
        @MethodSource("credentials")
        @DisplayName("create project: when session token is present, then return proper response")
        void createProject__whenSessionTokenIsPresent__thenReturnProperResponse(String sessionToken, boolean success,
                String workspaceName) {
            var project = factory.manufacturePojo(Project.class);

            try (var actualResponse = client.target(URL_TEMPLATE.formatted(baseURI)).request()
                    .accept(MediaType.APPLICATION_JSON_TYPE)
                    .cookie(SESSION_COOKIE, sessionToken)
                    .header(WORKSPACE_HEADER, workspaceName)
                    .post(Entity.entity(project, MediaType.APPLICATION_JSON_TYPE))) {

                if (success) {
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
        @MethodSource("credentialsByVisibility")
        @DisplayName("get project by id: when session token is present, then return proper response for any visibility")
        void getProjectById__whenSessionTokenIsPresent__thenReturnProperResponse(String sessionToken,
                Visibility visibility,
                boolean success, String workspaceName) {
            var id = createProject(factory.manufacturePojo(Project.class).toBuilder().visibility(visibility).build());

            try (var actualResponse = client.target(URL_TEMPLATE.formatted(baseURI))
                    .path(id.toString())
                    .request()
                    .cookie(SESSION_COOKIE, sessionToken)
                    .header(WORKSPACE_HEADER, workspaceName)
                    .get()) {

                if (success) {
                    assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(200);
                    assertThat(actualResponse.readEntity(Project.class).id()).isEqualTo(id);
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
        @DisplayName("update project: when session token is present, then return proper response")
        void updateProject__whenSessionTokenIsPresent__thenReturnProperResponse(String sessionToken, boolean success,
                String workspaceName) {
            var id = createProject(factory.manufacturePojo(Project.class));

            try (var actualResponse = client.target(URL_TEMPLATE.formatted(baseURI))
                    .path(id.toString())
                    .request()
                    .cookie(SESSION_COOKIE, sessionToken)
                    .header(WORKSPACE_HEADER, workspaceName)
                    .method(HttpMethod.PATCH, Entity.json(factory.manufacturePojo(ProjectUpdate.class)))) {

                if (success) {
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
        @DisplayName("delete project: when session token is present, then return proper response")
        void deleteProject__whenSessionTokenIsPresent__thenReturnProperResponse(String sessionToken, boolean success,
                String workspaceName) {
            var id = createProject(factory.manufacturePojo(Project.class));

            try (var actualResponse = client.target(URL_TEMPLATE.formatted(baseURI))
                    .path(id.toString())
                    .request()
                    .cookie(SESSION_COOKIE, sessionToken)
                    .header(WORKSPACE_HEADER, workspaceName)
                    .delete()) {

                if (success) {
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
        @DisplayName("get projects: when session token is present, then return proper response for any visibility")
        void getProjects__whenSessionTokenIsPresent__thenReturnProperResponse(String sessionToken, boolean success,
                String workspaceName) {

            String workspaceId = UUID.randomUUID().toString();
            String apiKey = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);
            mockSessionCookieTargetWorkspace(this.sessionToken, workspaceName, workspaceId);

            var projects = prepareProjectsListWithOnePublic();
            projects.forEach(project -> createProject(project, apiKey, workspaceName));

            try (var actualResponse = client.target(URL_TEMPLATE.formatted(baseURI))
                    .request()
                    .cookie(SESSION_COOKIE, sessionToken)
                    .header(WORKSPACE_HEADER, workspaceName)
                    .get()) {

                if (success) {
                    assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(200);
                    assertThat(actualResponse.readEntity(Project.ProjectPage.class).content())
                            .hasSize(projects.size());
                } else {
                    assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(401);
                    assertThat(actualResponse.hasEntity()).isTrue();
                    assertThat(actualResponse.readEntity(io.dropwizard.jersey.errors.ErrorMessage.class))
                            .isEqualTo(UNAUTHORIZED_RESPONSE);
                }
            }
        }

    }

    @Nested
    @DisplayName("Retrieve Project:")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class RetrieveProjectTest {

        @Test
        @DisplayName("when project exists, then return project")
        void getProjectById__whenProjectExists__thenReturnProject() {
            String workspaceName = UUID.randomUUID().toString();
            String apiKey = UUID.randomUUID().toString();
            String workspaceId = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            var project = factory.manufacturePojo(Project.class);

            var id = createProject(project, apiKey, workspaceName);

            project = buildProjectStats(project.toBuilder().id(id).build(), apiKey, workspaceName);

            try (var actualResponse = client.target(URL_TEMPLATE.formatted(baseURI))
                    .path("retrieve")
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, apiKey)
                    .header(WORKSPACE_HEADER, workspaceName)
                    .post(Entity.json(ProjectRetrieve.builder().name(project.name()).includeStats(true).build()))) {

                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_OK);
                assertThat(actualResponse.hasEntity()).isTrue();

                var actualEntity = actualResponse.readEntity(Project.class);
                assertThat(actualEntity)
                        .usingRecursiveComparison()
                        .ignoringFields(IGNORED_FIELD_MIN)
                        .ignoringCollectionOrder()
                        .withComparatorForType(StatsUtils::bigDecimalComparator, BigDecimal.class)
                        .withComparatorForFields(StatsUtils::closeToEpsilonComparator, "totalEstimatedCost")
                        .isEqualTo(project);
            }
        }

        @Test
        @DisplayName("when project exists and stats are not requested, then return project without stats")
        void getProjectByName__whenStatsNotRequested__thenReturnProjectWithoutStats() {
            String workspaceName = UUID.randomUUID().toString();
            String apiKey = UUID.randomUUID().toString();
            String workspaceId = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            var project = factory.manufacturePojo(Project.class);

            var id = createProject(project, apiKey, workspaceName);

            // Seed traces/spans so stats would be non-null if they were computed.
            buildProjectStats(project.toBuilder().id(id).build(), apiKey, workspaceName);

            // Without stats requested (OPIK-7101), no ClickHouse aggregation runs on the hot name-resolution path:
            // identity/core fields are resolved while every stats field stays null. lastUpdatedTraceAt is a `projects`
            // table column (set on ingestion), not part of the stats aggregation, so it is ignored via IGNORED_FIELD_MIN.
            var expectedProject = project.toBuilder()
                    .id(id)
                    .feedbackScores(null)
                    .duration(null)
                    .totalEstimatedCost(null)
                    .totalEstimatedCostSum(null)
                    .usage(null)
                    .traceCount(null)
                    .guardrailsFailedCount(null)
                    .errorCount(null)
                    .build();

            try (var actualResponse = client.target(URL_TEMPLATE.formatted(baseURI))
                    .path("retrieve")
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, apiKey)
                    .header(WORKSPACE_HEADER, workspaceName)
                    .post(Entity.json(ProjectRetrieve.builder().name(project.name()).build()))) {

                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_OK);
                assertThat(actualResponse.hasEntity()).isTrue();

                var actualEntity = actualResponse.readEntity(Project.class);
                assertThat(actualEntity)
                        .usingRecursiveComparison()
                        .ignoringFields(IGNORED_FIELD_MIN)
                        .ignoringCollectionOrder()
                        .isEqualTo(expectedProject);
            }
        }

        @ParameterizedTest
        @DisplayName("when retrieve request is invalid, then return error")
        @MethodSource
        void getProjectById__whenRetrieveRequestIsInvalid__thenReturnError(ProjectRetrieve retrieve, String error,
                int expectedStatus) {
            String workspaceName = UUID.randomUUID().toString();
            String apiKey = UUID.randomUUID().toString();
            String workspaceId = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            try (var actualResponse = client.target(URL_TEMPLATE.formatted(baseURI))
                    .path("retrieve")
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, apiKey)
                    .header(WORKSPACE_HEADER, workspaceName)
                    .post(Entity.json(retrieve))) {

                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(expectedStatus);
                assertThat(actualResponse.hasEntity()).isTrue();
                assertThat(actualResponse.readEntity(ErrorMessage.class).errors())
                        .contains(error);
            }
        }

        Stream<Arguments> getProjectById__whenRetrieveRequestIsInvalid__thenReturnError() {
            return Stream.of(
                    arguments(ProjectRetrieve.builder().name("").build(), "name must not be blank", 422),
                    arguments(ProjectRetrieve.builder().name(null).build(), "name must not be blank", 422),
                    arguments(ProjectRetrieve.builder().name(UUID.randomUUID().toString()).build(), "Project not found",
                            404));
        }

        @Test
        @DisplayName("when retrieving project from another workspace, then return 404")
        void retrieveProject__whenProjectBelongsToAnotherWorkspace__thenReturn404() {
            // Set up workspace A with a project
            String workspaceNameA = UUID.randomUUID().toString();
            String apiKeyA = UUID.randomUUID().toString();
            String workspaceIdA = UUID.randomUUID().toString();
            mockTargetWorkspace(apiKeyA, workspaceNameA, workspaceIdA);

            var project = factory.manufacturePojo(Project.class);
            createProject(project, apiKeyA, workspaceNameA);

            // Set up workspace B with a different API key
            String workspaceNameB = UUID.randomUUID().toString();
            String apiKeyB = UUID.randomUUID().toString();
            String workspaceIdB = UUID.randomUUID().toString();
            mockTargetWorkspace(apiKeyB, workspaceNameB, workspaceIdB);

            // Try to retrieve workspace A's project using workspace B's credentials
            try (var actualResponse = client.target(URL_TEMPLATE.formatted(baseURI))
                    .path("retrieve")
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, apiKeyB)
                    .header(WORKSPACE_HEADER, workspaceNameB)
                    .post(Entity.json(ProjectRetrieve.builder().name(project.name()).build()))) {

                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(404);
                assertThat(actualResponse.hasEntity()).isTrue();
                assertThat(actualResponse.readEntity(ErrorMessage.class).errors())
                        .contains("Project not found");
            }
        }

    }

    @Nested
    @DisplayName("Get:")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class FindProject {

        @Test
        @DisplayName("Success")
        void getProjects() {
            String workspaceName = UUID.randomUUID().toString();
            String apiKey = UUID.randomUUID().toString();
            String workspaceId = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            List.of(
                    factory.manufacturePojo(Project.class),
                    factory.manufacturePojo(Project.class),
                    Project.builder()
                            .name("The most expressive LLM: " + UUID.randomUUID()
                                    + " \uD83D\uDE05\uD83E\uDD23\uD83D\uDE02\uD83D\uDE42\uD83D\uDE43\uD83E\uDEE0")
                            .description("Emoji Test \uD83E\uDD13\uD83E\uDDD0")
                            .build(),
                    factory.manufacturePojo(Project.class),
                    factory.manufacturePojo(Project.class),
                    factory.manufacturePojo(Project.class),
                    factory.manufacturePojo(Project.class),
                    factory.manufacturePojo(Project.class),
                    factory.manufacturePojo(Project.class),
                    factory.manufacturePojo(Project.class))
                    .forEach(project -> ProjectsResourceTest.this.createProject(project, apiKey, workspaceName));

            var actualResponse = client.target(URL_TEMPLATE.formatted(baseURI))
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, apiKey)
                    .header(WORKSPACE_HEADER, workspaceName)
                    .get();

            var actualEntity = actualResponse.readEntity(Project.ProjectPage.class);

            assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(200);
            assertThat(actualEntity.size()).isEqualTo(10);
            assertThat(actualEntity.content()).hasSize(10);
            assertThat(actualEntity.page()).isEqualTo(1);
        }

        @Test
        @DisplayName("when limit is 5 but there are 10 projects, then return 5 projects and total 10")
        void getProjects__whenLimitIs5ButThereAre10Projects__thenReturn5ProjectsAndTotal10() {
            String workspaceName = UUID.randomUUID().toString();
            String apiKey = UUID.randomUUID().toString();
            String workspaceId = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);
            List.of(
                    factory.manufacturePojo(Project.class),
                    factory.manufacturePojo(Project.class),
                    factory.manufacturePojo(Project.class),
                    factory.manufacturePojo(Project.class),
                    factory.manufacturePojo(Project.class),
                    factory.manufacturePojo(Project.class),
                    factory.manufacturePojo(Project.class),
                    factory.manufacturePojo(Project.class),
                    factory.manufacturePojo(Project.class),
                    factory.manufacturePojo(Project.class))
                    .forEach(project -> ProjectsResourceTest.this.createProject(project, apiKey, workspaceName));

            var actualResponse = client.target(URL_TEMPLATE.formatted(baseURI))
                    .queryParam("size", 5)
                    .queryParam("page", 1)
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, apiKey)
                    .header(WORKSPACE_HEADER, workspaceName)
                    .get();

            var actualEntity = actualResponse.readEntity(Project.ProjectPage.class);

            assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(200);
            assertThat(actualEntity.size()).isEqualTo(5);
            assertThat(actualEntity.content()).hasSize(5);
            assertThat(actualEntity.page()).isEqualTo(1);
            assertThat(actualEntity.total()).isEqualTo(10);
        }

        @Test
        @DisplayName("when fetching all project without specifying sorting, then return project sorted by created date")
        void getProjects__whenFetchingAllProject__thenReturnProjectSortedByCreatedDate() {
            String workspaceName = UUID.randomUUID().toString();
            String apiKey = UUID.randomUUID().toString();
            String workspaceId = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            List<Project> projects = List.of(
                    factory.manufacturePojo(Project.class).toBuilder()
                            .build(),
                    factory.manufacturePojo(Project.class).toBuilder()
                            .build(),
                    factory.manufacturePojo(Project.class).toBuilder()
                            .build(),
                    factory.manufacturePojo(Project.class).toBuilder()
                            .build(),
                    factory.manufacturePojo(Project.class).toBuilder()
                            .build());

            projects.forEach(project -> createProject(project, apiKey, workspaceName));

            var actualResponse = client.target(URL_TEMPLATE.formatted(baseURI))
                    .queryParam("size", 5)
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, apiKey)
                    .header(WORKSPACE_HEADER, workspaceName)
                    .get();

            var actualEntity = actualResponse.readEntity(Project.ProjectPage.class);

            assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(200);
            assertThat(actualEntity.size()).isEqualTo(5);

            var actualProjects = actualEntity.content();
            assertThat(projects.get(4).name()).isEqualTo(actualProjects.get(0).name());
            assertThat(projects.get(3).name()).isEqualTo(actualProjects.get(1).name());
            assertThat(projects.get(2).name()).isEqualTo(actualProjects.get(2).name());
            assertThat(projects.get(1).name()).isEqualTo(actualProjects.get(3).name());
            assertThat(projects.get(0).name()).isEqualTo(actualProjects.get(4).name());
        }

        @ParameterizedTest
        @MethodSource("sortDirectionProvider")
        @DisplayName("when fetching all projects with name sorting, then return projects sorted by name")
        void getProjects__whenSortingProjectsByName__thenReturnProjectSortedByName(Direction expected,
                Direction request) {
            final int NUM_OF_PROJECTS = 5;
            String workspaceName = UUID.randomUUID().toString();
            String apiKey = UUID.randomUUID().toString();
            String workspaceId = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            List<Project> projects = IntStream.range(0, NUM_OF_PROJECTS)
                    .mapToObj(i -> factory.manufacturePojo(Project.class).toBuilder()
                            .name("TestName%03d".formatted(i))
                            .build())
                    .toList();

            projects.forEach(project -> createProject(project, apiKey, workspaceName));

            var sorting = List.of(SortingField.builder()
                    .field(SortableFields.NAME)
                    .direction(request)
                    .build());

            var actualResponse = client.target(URL_TEMPLATE.formatted(baseURI))
                    .queryParam("size", NUM_OF_PROJECTS)
                    .queryParam("sorting", URLEncoder.encode(JsonUtils.writeValueAsString(sorting),
                            StandardCharsets.UTF_8))
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, apiKey)
                    .header(WORKSPACE_HEADER, workspaceName)
                    .get();

            var actualEntity = actualResponse.readEntity(Project.ProjectPage.class);

            assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(200);
            assertThat(actualEntity.size()).isEqualTo(5);

            var actualProjects = actualEntity.content();
            if (expected == Direction.DESC) {
                for (int i = 0; i < NUM_OF_PROJECTS; i++) {
                    assertThat(projects.get(NUM_OF_PROJECTS - i - 1).name()).isEqualTo(actualProjects.get(i).name());
                }
            } else {
                for (int i = 0; i < NUM_OF_PROJECTS; i++) {
                    assertThat(projects.get(i).name()).isEqualTo(actualProjects.get(i).name());
                }
            }
        }

        @Test
        @DisplayName("when fetching projects with multiple sorting, then use first field only")
        void getProjects__whenMultipleSorting__thenUseFirstFieldOnly() {
            String workspaceName = UUID.randomUUID().toString();
            String apiKey = UUID.randomUUID().toString();
            String workspaceId = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            var sorting = List.of(
                    SortingField.builder()
                            .field(SortableFields.NAME)
                            .build(),
                    SortingField.builder()
                            .field(SortableFields.LAST_UPDATED_AT)
                            .build());

            var actualResponse = client.target(URL_TEMPLATE.formatted(baseURI))
                    .queryParam("size", 10)
                    .queryParam("sorting", URLEncoder.encode(JsonUtils.writeValueAsString(sorting),
                            StandardCharsets.UTF_8))
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, apiKey)
                    .header(WORKSPACE_HEADER, workspaceName)
                    .get();

            assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_OK);
            assertThat(actualResponse.hasEntity()).isTrue();

            var actualEntity = actualResponse.readEntity(Project.ProjectPage.class);
            assertThat(actualEntity).isNotNull();

        }

        @ParameterizedTest
        @MethodSource("sortDirectionProvider")
        @DisplayName("when fetching all project with last trace sorting, then return projects sorted by last trace")
        void getProjects__whenSortingProjectsByLastTrace__thenReturnProjectSorted(Direction expected,
                Direction request) {
            String workspaceName = UUID.randomUUID().toString();
            String apiKey = UUID.randomUUID().toString();
            String workspaceId = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            List<Project> projects = createProjectsWithLastTrace(apiKey, workspaceName);

            requestAndAssertLastTraceSorting(workspaceName, apiKey, projects, request, expected, 1, projects.size());
        }

        @Test
        @DisplayName("when fetching all project with last trace sorting and out of range pagination, then return empty list")
        void getProjects__whenSortingProjectsByLastTraceWithPagination__thenReturnEmptyList() {
            final int OUT_OF_RANGE_PAGE = 3;
            String workspaceName = UUID.randomUUID().toString();
            String apiKey = UUID.randomUUID().toString();
            String workspaceId = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            List<Project> projects = createProjectsWithLastTrace(apiKey, workspaceName);

            requestAndAssertLastTraceSorting(workspaceName, apiKey, List.of(), Direction.DESC, Direction.DESC,
                    OUT_OF_RANGE_PAGE, projects.size());
        }

        @ParameterizedTest
        @MethodSource("sortDirectionProvider")
        @DisplayName("when sorting by last trace sorting projects with no traces, then return projects sorted by last trace or last updated")
        void getProjects__whenSortingProjectsByLastTraceAndNoTraceExists__thenReturnProjectSorted(Direction expected,
                Direction request) {
            String workspaceName = UUID.randomUUID().toString();
            String apiKey = UUID.randomUUID().toString();
            String workspaceId = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            List<Project> withTraceProjects = PodamFactoryUtils.manufacturePojoList(factory, Project.class);

            withTraceProjects = withTraceProjects.stream().map(project -> {
                UUID projectId = createProject(project, apiKey, workspaceName);
                List<UUID> traceIds = IntStream.range(0, 5)
                        .mapToObj(i -> createCreateTrace(project.name(), apiKey, workspaceName))
                        .toList();

                Trace trace = getTrace(traceIds.getLast(), apiKey, workspaceName);
                return project.toBuilder()
                        .id(projectId)
                        .lastUpdatedTraceAt(trace.lastUpdatedAt()).build();
            }).toList();

            // add a project with no traces
            List<Project> noTraceProjects = PodamFactoryUtils.manufacturePojoList(factory, Project.class)
                    .stream().map(project -> {
                        UUID projectId = createProject(project, apiKey, workspaceName);
                        return project.toBuilder().id(projectId).build();
                    }).toList();

            List<Project> allProjects = Stream.concat(withTraceProjects.stream(), noTraceProjects.stream()).toList();

            requestAndAssertLastTraceSorting(
                    workspaceName, apiKey, allProjects, request, expected, 1, allProjects.size());
        }

        public static Stream<Arguments> sortDirectionProvider() {
            return Stream.of(
                    Arguments.of(Named.of("non specified", null), Direction.ASC),
                    Arguments.of(Named.of("ascending", Direction.ASC), Direction.ASC),
                    Arguments.of(Named.of("descending", Direction.DESC), Direction.DESC));
        }

        private List<Project> createProjectsWithLastTrace(String apiKey, String workspaceName) {
            List<Project> projects = PodamFactoryUtils.manufacturePojoList(factory, Project.class);

            return projects.stream().map(project -> {
                UUID projectId = createProject(project, apiKey, workspaceName);
                List<UUID> traceIds = IntStream.range(0, 5)
                        .mapToObj(i -> createCreateTrace(project.name(), apiKey, workspaceName))
                        .toList();

                Trace trace = getTrace(traceIds.getLast(), apiKey, workspaceName);
                return project.toBuilder()
                        .id(projectId)
                        .lastUpdatedTraceAt(trace.lastUpdatedAt()).build();
            }).toList();
        }

        @ParameterizedTest
        @MethodSource
        @DisplayName("sort by non-sortable field should ignore and return success")
        void getProjects__whenSortingProjectsByNonSortableField__thenIgnoreAndReturnSuccess(String sortField) {
            final int NUM_OF_PROJECTS = 5;
            String workspaceName = UUID.randomUUID().toString();
            String apiKey = UUID.randomUUID().toString();
            String workspaceId = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            var sorting = List.of(SortingField.builder()
                    .field(sortField)
                    .build());

            var actualResponse = client.target(URL_TEMPLATE.formatted(baseURI))
                    .queryParam("size", NUM_OF_PROJECTS)
                    .queryParam("sorting", URLEncoder.encode(JsonUtils.writeValueAsString(sorting),
                            StandardCharsets.UTF_8))
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, apiKey)
                    .header(WORKSPACE_HEADER, workspaceName)
                    .get();

            assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(200);
            assertThat(actualResponse.hasEntity()).isTrue();

            var actualEntity = actualResponse.readEntity(Project.ProjectPage.class);
            assertThat(actualEntity).isNotNull();
        }

        Stream<Arguments> getProjects__whenSortingProjectsByNonSortableField__thenIgnoreAndReturnSuccess() {
            return Stream.of(
                    Arguments.of(Named.of("non-sortable field", "created_by")),
                    Arguments.of(Named.of("non-sortable field", "last_updated_by")),
                    Arguments.of(Named.of("non-existing field", "imaginary")));
        }

        @Test
        @DisplayName("when searching by project name, then return full text search result")
        void getProjects__whenSearchingByProjectName__thenReturnFullTextSearchResult() {
            UUID projectSuffix = UUID.randomUUID();
            String workspaceName = UUID.randomUUID().toString();
            String apiKey = UUID.randomUUID().toString();
            String workspaceId = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            List<Project> projects = List.of(
                    factory.manufacturePojo(Project.class).toBuilder()
                            .name("MySQL, realtime chatboot: " + projectSuffix).build(),
                    factory.manufacturePojo(Project.class).toBuilder()
                            .name("Chatboot using mysql: " + projectSuffix)
                            .build(),
                    factory.manufacturePojo(Project.class).toBuilder()
                            .name("Chatboot MYSQL expert: " + projectSuffix)
                            .build(),
                    factory.manufacturePojo(Project.class).toBuilder()
                            .name("Chatboot expert (my SQL): " + projectSuffix).build(),
                    factory.manufacturePojo(Project.class).toBuilder()
                            .name("Chatboot expert: " + projectSuffix)
                            .build());

            projects.forEach(project -> createProject(project, apiKey, workspaceName));

            var actualResponse = client.target(URL_TEMPLATE.formatted(baseURI))
                    .queryParam("size", 100)
                    .queryParam("name", "MySql")
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, apiKey)
                    .header(WORKSPACE_HEADER, workspaceName)
                    .get();

            var actualEntity = actualResponse.readEntity(Project.ProjectPage.class);

            assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(200);
            assertThat(actualEntity.total()).isEqualTo(3);
            assertThat(actualEntity.size()).isEqualTo(3);

            var actualProjects = actualEntity.content();
            assertThat(actualProjects.stream().map(Project::name).toList()).contains(
                    "MySQL, realtime chatboot: " + projectSuffix,
                    "Chatboot using mysql: " + projectSuffix,
                    "Chatboot MYSQL expert: " + projectSuffix);
        }

        @Test
        @DisplayName("when searching by project name fragments, then return full text search result")
        void getProjects__whenSearchingByProjectNameFragments__thenReturnFullTextSearchResult() {
            UUID projectSuffix = UUID.randomUUID();

            String workspaceName = UUID.randomUUID().toString();
            String apiKey = UUID.randomUUID().toString();
            String workspaceId = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            List<Project> projects = List.of(
                    factory.manufacturePojo(Project.class).toBuilder()
                            .name("MySQL: " + projectSuffix).build(),
                    factory.manufacturePojo(Project.class).toBuilder()
                            .name("Chat-boot using mysql: " + projectSuffix)
                            .build(),
                    factory.manufacturePojo(Project.class).toBuilder()
                            .name("MYSQL CHATBOOT expert: " + projectSuffix)
                            .build(),
                    factory.manufacturePojo(Project.class).toBuilder()
                            .name("Expert Chatboot: " + projectSuffix)
                            .build(),
                    factory.manufacturePojo(Project.class).toBuilder()
                            .name("My chat expert: " + projectSuffix)
                            .build());

            projects
                    .forEach(project -> ProjectsResourceTest.this.createProject(project, apiKey, workspaceName));

            var actualResponse = client.target(URL_TEMPLATE.formatted(baseURI))
                    .queryParam("size", 100)
                    .queryParam("name", "cha")
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, apiKey)
                    .header(WORKSPACE_HEADER, workspaceName)
                    .get();

            var actualEntity = actualResponse.readEntity(Project.ProjectPage.class);

            assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(200);
            assertThat(actualEntity.total()).isEqualTo(4);
            assertThat(actualEntity.size()).isEqualTo(4);

            var actualProjects = actualEntity.content();

            assertThat(actualProjects.stream().map(Project::name).toList()).contains(
                    "Chat-boot using mysql: " + projectSuffix,
                    "MYSQL CHATBOOT expert: " + projectSuffix,
                    "Expert Chatboot: " + projectSuffix,
                    "My chat expert: " + projectSuffix);
        }

        @Test
        @DisplayName("when projects with traces, then return project with last updated trace at")
        void getProjects__whenProjectsHasTraces__thenReturnProjectWithLastUpdatedTraceAt() {

            String workspaceName = UUID.randomUUID().toString();
            String apiKey = UUID.randomUUID().toString();
            String workspaceId = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            var project = factory.manufacturePojo(Project.class);
            var project2 = factory.manufacturePojo(Project.class);
            var project3 = factory.manufacturePojo(Project.class);

            var id = createProject(project, apiKey, workspaceName);
            var id2 = createProject(project2, apiKey, workspaceName);
            var id3 = createProject(project3, apiKey, workspaceName);

            List<UUID> traceIds = IntStream.range(0, 5)
                    .mapToObj(i -> createCreateTrace(project.name(), apiKey, workspaceName))
                    .toList();

            List<UUID> traceIds2 = IntStream.range(0, 5)
                    .mapToObj(i -> createCreateTrace(project2.name(), apiKey, workspaceName))
                    .toList();

            List<UUID> traceIds3 = IntStream.range(0, 5)
                    .mapToObj(i -> createCreateTrace(project3.name(), apiKey, workspaceName))
                    .toList();

            Trace trace = getTrace(traceIds.getLast(), apiKey, workspaceName);
            Trace trace2 = getTrace(traceIds2.getLast(), apiKey, workspaceName);
            Trace trace3 = getTrace(traceIds3.getLast(), apiKey, workspaceName);

            Project expectedProject = project.toBuilder().id(id).lastUpdatedTraceAt(trace.lastUpdatedAt()).build();
            Project expectedProject2 = project2.toBuilder().id(id2).lastUpdatedTraceAt(trace2.lastUpdatedAt()).build();
            Project expectedProject3 = project3.toBuilder().id(id3).lastUpdatedTraceAt(trace3.lastUpdatedAt()).build();

            var actualResponse = client.target(URL_TEMPLATE.formatted(baseURI))
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, apiKey)
                    .header(WORKSPACE_HEADER, workspaceName)
                    .get();

            var actualEntity = actualResponse.readEntity(Project.ProjectPage.class);
            assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(200);

            assertThat(actualEntity.content().stream().map(Project::id).toList())
                    .isEqualTo(List.of(id3, id2, id));

            assertLastUpdatedTraceAtEquals(actualEntity.content().get(0).lastUpdatedTraceAt(),
                    expectedProject3.lastUpdatedTraceAt());
            assertLastUpdatedTraceAtEquals(actualEntity.content().get(1).lastUpdatedTraceAt(),
                    expectedProject2.lastUpdatedTraceAt());
            assertLastUpdatedTraceAtEquals(actualEntity.content().get(2).lastUpdatedTraceAt(),
                    expectedProject.lastUpdatedTraceAt());

            assertAllProjectsHavePersistedLastTraceAt(workspaceId, List.of(expectedProject, expectedProject2,
                    expectedProject3));
        }

        @Test
        @DisplayName("when projects with traces, spans, feedback scores, and usage, then return project aggregations")
        void getProjects__whenProjectsHasTracesSpansFeedbackScoresAndUsage__thenReturnProjectAggregations() {
            String workspaceName = UUID.randomUUID().toString();
            String apiKey = UUID.randomUUID().toString();
            String workspaceId = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            Comparator<Project> comparator = Comparator.comparing(Project::id).reversed();

            List<ProjectStatsSummaryItem> expectedProjectStats = getProjectStatsSummaryItems(apiKey, workspaceName,
                    comparator);

            var actualResponse = client.target(URL_TEMPLATE.formatted(baseURI))
                    .path("/stats")
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, apiKey)
                    .header(WORKSPACE_HEADER, workspaceName)
                    .get();

            var actualEntity = actualResponse.readEntity(ProjectStatsSummary.class);
            assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(org.apache.http.HttpStatus.SC_OK);

            assertThat(expectedProjectStats).hasSameSizeAs(actualEntity.content());

            assertThat(actualEntity.content())
                    .usingRecursiveComparison()
                    .ignoringCollectionOrder()
                    .withComparatorForType(StatsUtils::bigDecimalComparator, BigDecimal.class)
                    .withComparatorForFields(StatsUtils::closeToEpsilonComparator, "totalEstimatedCost")
                    .isEqualTo(expectedProjectStats);
        }

        @Test
        @DisplayName("when the legacy feedback_scores table has rows for the workspace, the project stats UNION surfaces them")
        void getProjects__whenLegacyScoresHasData__thenStatsIncludeThem(FeedbackScoreDAO feedbackScoreDAO) {
            String workspaceName = UUID.randomUUID().toString();
            String apiKey = UUID.randomUUID().toString();
            String workspaceId = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            var project = factory.manufacturePojo(Project.class);
            UUID projectId = createProject(project, apiKey, workspaceName);
            var seeded = buildProjectStats(project.toBuilder().id(projectId).build(), apiKey, workspaceName);

            // Write directly into the legacy `feedback_scores` table via the author=null DAO
            // path — the public API always routes to authored_feedback_scores, so this is the
            // only way to exercise the legacy-UNION branch from a backend test.
            var traces = traceResourceClient.getTraces(project.name(), null, apiKey, workspaceName, null, null, 1,
                    Map.of());
            UUID traceId = traces.content().getFirst().id();
            var legacyScore = factory.manufacturePojo(FeedbackScore.class).toBuilder()
                    .name("legacy-" + UUID.randomUUID())
                    .build();
            feedbackScoreDAO.scoreEntity(EntityType.TRACE, traceId, legacyScore, projectId, null)
                    .contextWrite(ctx -> ctx
                            .put(RequestContext.USER_NAME, USER)
                            .put(RequestContext.WORKSPACE_ID, workspaceId))
                    .block();

            var expectedFeedback = new ArrayList<>(seeded.feedbackScores());
            expectedFeedback.add(FeedbackScoreAverage.builder()
                    .name(legacyScore.name())
                    .value(legacyScore.value())
                    .build());
            var expected = mapFromProjectToSummary(
                    seeded.toBuilder().feedbackScores(expectedFeedback).build());

            var actual = client.target(URL_TEMPLATE.formatted(baseURI))
                    .path("/stats")
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, apiKey)
                    .header(WORKSPACE_HEADER, workspaceName)
                    .get(ProjectStatsSummary.class)
                    .content().stream()
                    .filter(item -> projectId.equals(item.projectId()))
                    .findFirst()
                    .orElseThrow();

            assertThat(actual)
                    .usingRecursiveComparison()
                    .ignoringCollectionOrder()
                    .withComparatorForType(StatsUtils::bigDecimalComparator, BigDecimal.class)
                    .withComparatorForFields(StatsUtils::closeToEpsilonComparator, "totalEstimatedCost")
                    .isEqualTo(expected);
        }

        @Test
        @DisplayName("when projects with traces, spans, feedback scores, and usage and sorted by last updated trace at, then return project aggregations")
        void getProjects__whenProjectsHasTracesSpansFeedbackScoresAndUsageSortedLastTrace__thenReturnProjectAggregations() {
            String workspaceName = UUID.randomUUID().toString();
            String apiKey = UUID.randomUUID().toString();
            String workspaceId = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            Comparator<Project> comparator = Comparator.comparing(Project::lastUpdatedTraceAt).reversed();

            List<ProjectStatsSummaryItem> expectedProjectStats = getProjectStatsSummaryItems(apiKey, workspaceName,
                    comparator);

            var sorting = List.of(SortingField.builder()
                    .field(SortableFields.LAST_UPDATED_TRACE_AT)
                    .direction(Direction.DESC)
                    .build());

            var actualResponse = client.target(URL_TEMPLATE.formatted(baseURI))
                    .queryParam("sorting", URLEncoder.encode(JsonUtils.writeValueAsString(sorting),
                            StandardCharsets.UTF_8))
                    .path("/stats")
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, apiKey)
                    .header(WORKSPACE_HEADER, workspaceName)
                    .get();

            var actualEntity = actualResponse.readEntity(ProjectStatsSummary.class);

            assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_OK);

            assertThat(expectedProjectStats).hasSameSizeAs(actualEntity.content());

            assertThat(actualEntity.content())
                    .usingRecursiveComparison()
                    .ignoringCollectionOrder()
                    .withComparatorForType(StatsUtils::bigDecimalComparator, BigDecimal.class)
                    .withComparatorForFields(StatsUtils::closeToEpsilonComparator, "totalEstimatedCost")
                    .isEqualTo(expectedProjectStats);
        }

        private List<ProjectStatsSummaryItem> getProjectStatsSummaryItems(String apiKey, String workspaceName,
                Comparator<Project> comparing) {
            var projects = PodamFactoryUtils.manufacturePojoList(factory, Project.class)
                    .parallelStream()
                    .map(project -> project.toBuilder()
                            .id(createProject(project, apiKey, workspaceName))
                            .totalEstimatedCost(null)
                            .usage(null)
                            .feedbackScores(null)
                            .duration(null)
                            .build())
                    .toList();

            return projects
                    .parallelStream()
                    .map(project -> buildProjectStats(project, apiKey, workspaceName))
                    .sorted(comparing)
                    .map(ProjectsResourceTest.this::mapFromProjectToSummary)
                    .toList();
        }

        @Test
        @DisplayName("when projects without traces, spans, feedback scores, and usage, then return project aggregations")
        void getProjects__whenProjectsHasNoTracesSpansFeedbackScoresAndUsage__thenReturnProjectAggregations() {
            String workspaceName = UUID.randomUUID().toString();
            String apiKey = UUID.randomUUID().toString();
            String workspaceId = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            var projects = PodamFactoryUtils.manufacturePojoList(factory, Project.class)
                    .parallelStream()
                    .map(project -> project.toBuilder()
                            .id(createProject(project, apiKey, workspaceName))
                            .totalEstimatedCost(null)
                            .usage(null)
                            .feedbackScores(null)
                            .duration(null)
                            .build())
                    .toList();

            List<ProjectStatsSummaryItem> expectedProjectStats = projects.parallelStream()
                    .map(project -> ProjectStatsSummaryItem.builder()
                            .duration(null)
                            .totalEstimatedCost(null)
                            .totalEstimatedCostSum(null)
                            .usage(null)
                            .feedbackScores(null)
                            .projectId(project.id())
                            .build())
                    .sorted(Comparator.comparing(ProjectStatsSummaryItem::projectId).reversed())
                    .toList();

            var actualResponse = client.target(URL_TEMPLATE.formatted(baseURI))
                    .path("/stats")
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, apiKey)
                    .header(WORKSPACE_HEADER, workspaceName)
                    .get();

            var actualEntity = actualResponse.readEntity(ProjectStatsSummary.class);

            assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_OK);

            assertThat(expectedProjectStats).hasSameSizeAs(actualEntity.content());

            assertThat(actualEntity.content())
                    .usingRecursiveComparison()
                    .withComparatorForType(StatsUtils::bigDecimalComparator, BigDecimal.class)
                    .withComparatorForFields(StatsUtils::closeToEpsilonComparator, "totalEstimatedCost")
                    .isEqualTo(expectedProjectStats);
        }

        @Test
        @DisplayName("when projects is with traces created in batch, then return project with last updated trace at")
        void getProjects__whenProjectsHasTracesBatch__thenReturnProjectWithLastUpdatedTraceAt() {
            // Use dedicated workspace to avoid collisions with other tests when finding all projects
            var workspaceName = "workspace-" + RandomStringUtils.secure().nextAlphanumeric(32);
            var workspaceId = UUID.randomUUID().toString();
            mockTargetWorkspace(API_KEY, workspaceName, workspaceId);

            var project1 = factory.manufacturePojo(Project.class);
            var project2 = factory.manufacturePojo(Project.class);
            var project3 = factory.manufacturePojo(Project.class);

            var id1 = createProject(project1, API_KEY, workspaceName);
            var id2 = createProject(project2, API_KEY, workspaceName);
            var id3 = createProject(project3, API_KEY, workspaceName);

            var traces1 = IntStream.range(0, 5)
                    .mapToObj(i -> factory.manufacturePojo(Trace.class).toBuilder()
                            .projectName(project1.name())
                            .lastUpdatedAt(null) // Server side
                            .build())
                    .toList();
            var traces2 = IntStream.range(0, 5)
                    .mapToObj(i -> factory.manufacturePojo(Trace.class).toBuilder()
                            .projectName(project2.name())
                            .build())
                    .toList();
            var traces3 = IntStream.range(0, 5)
                    .mapToObj(i -> factory.manufacturePojo(Trace.class).toBuilder()
                            .projectName(project3.name())
                            .lastUpdatedAt(Instant.now().plus(1, ChronoUnit.HOURS))
                            .build())
                    .toList();

            traceResourceClient.batchCreateTraces(
                    Stream.of(traces1, traces2, traces3).flatMap(List::stream).toList(),
                    API_KEY,
                    workspaceName);

            var latestActualTrace1 = traceResourceClient.getById(traces1.getLast().id(), workspaceName, API_KEY);
            var latestActualTrace2 = traceResourceClient.getById(traces2.getLast().id(), workspaceName, API_KEY);
            var latestActualTrace3 = traceResourceClient.getById(traces3.getLast().id(), workspaceName, API_KEY);

            var expectedProject2 = project2.toBuilder().id(id2)
                    .lastUpdatedTraceAt(latestActualTrace2.lastUpdatedAt()).build();
            var expectedProject3 = project3.toBuilder().id(id3)
                    .lastUpdatedTraceAt(latestActualTrace3.lastUpdatedAt()).build();

            var actualResponse = client.target(URL_TEMPLATE.formatted(baseURI))
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, API_KEY)
                    .header(WORKSPACE_HEADER, workspaceName)
                    .get();

            assertThat(actualResponse.hasEntity()).isTrue();
            var actualEntity = actualResponse.readEntity(Project.ProjectPage.class);
            assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_OK);

            assertThat(actualEntity.content().stream().map(Project::id).toList())
                    .isEqualTo(List.of(id3, id2, id1));

            // project3 and project2 carry explicit client timestamps, so the recorded marker matches the stored value
            // (within the micro-level rounding difference between MySQL and ClickHouse storage).
            assertLastUpdatedTraceAtEquals(actualEntity.content().get(0).lastUpdatedTraceAt(),
                    expectedProject3.lastUpdatedTraceAt());
            assertLastUpdatedTraceAtEquals(actualEntity.content().get(1).lastUpdatedTraceAt(),
                    expectedProject2.lastUpdatedTraceAt());
            // project1 left lastUpdatedAt null, so its marker is the event publish time: at or after the stored
            // value and not in the future.
            assertThat(actualEntity.content().get(2).lastUpdatedTraceAt())
                    .isBetween(latestActualTrace1.lastUpdatedAt(), Instant.now());

            assertAllProjectsHavePersistedLastTraceAt(workspaceId, List.of(expectedProject2, expectedProject3));
            assertProjectHasLastTraceAtAtLeast(workspaceId, id1, latestActualTrace1.lastUpdatedAt());
        }

        @Test
        @DisplayName("when updating a trace, then return project with last updated trace at")
        void getProjects__whenTraceIsUpdated__thenUpdateProjectsLastUpdatedTraceAt() {
            String workspaceName = UUID.randomUUID().toString();
            String apiKey = UUID.randomUUID().toString();
            String workspaceId = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            var project = factory.manufacturePojo(Project.class);

            var projectId = createProject(project, apiKey, workspaceName);

            UUID traceId = traceResourceClient.createTrace(factory.manufacturePojo(Trace.class).toBuilder()
                    .projectName(project.name()).build(), apiKey, workspaceName);

            traceResourceClient.updateTrace(traceId, TraceUpdate.builder()
                    .tags(Set.of("tag1", "tag2"))
                    .projectName(project.name())
                    .build(), apiKey, workspaceName);

            Trace trace = getTrace(traceId, apiKey, workspaceName);

            // The update stores a server-generated last_updated_at; the marker is the event time, not the stored value.
            assertProjectHasLastTraceAtAtLeast(workspaceId, projectId, trace.lastUpdatedAt());
        }

        @Test
        void recordLastUpdatedTrace__thenOnlyMovesForward() {
            var projectId = createProject(factory.manufacturePojo(Project.class), API_KEY, TEST_WORKSPACE);

            var base = Instant.now().truncatedTo(ChronoUnit.MICROS);
            var higher = base.plus(1, ChronoUnit.HOURS);
            var highest = base.plus(2, ChronoUnit.HOURS);

            recordLastTrace(WORKSPACE_ID, projectId, higher); // null -> set
            assertThat(findLastTraceAt(WORKSPACE_ID, projectId)).isEqualTo(higher);

            recordLastTrace(WORKSPACE_ID, projectId, base); // older -> not moved backward
            assertThat(findLastTraceAt(WORKSPACE_ID, projectId)).isEqualTo(higher);

            recordLastTrace(WORKSPACE_ID, projectId, higher); // equal -> held, guard is strict '<'
            assertThat(findLastTraceAt(WORKSPACE_ID, projectId)).isEqualTo(higher);

            recordLastTrace(WORKSPACE_ID, projectId, highest); // newer -> advances
            assertThat(findLastTraceAt(WORKSPACE_ID, projectId)).isEqualTo(highest);
        }

        private void recordLastTrace(String workspaceId, UUID projectId, Instant lastUpdatedAt) {
            projectService.recordLastUpdatedTrace(workspaceId,
                    Set.of(ProjectIdLastUpdated.builder().id(projectId).lastUpdatedAt(lastUpdatedAt).build()));
        }

        private Instant findLastTraceAt(String workspaceId, UUID projectId) {
            return projectService.findByIds(workspaceId, Set.of(projectId)).stream()
                    .findFirst().orElseThrow().lastUpdatedTraceAt();
        }

        private void assertAllProjectsHavePersistedLastTraceAt(String workspaceId, List<Project> expectedProjects) {
            Awaitility.await().untilAsserted(() -> {
                var expectedLastTraceByProjectId = expectedProjects.stream()
                        .collect(toMap(Project::id, Project::lastUpdatedTraceAt));
                var expectedProjectIds = expectedLastTraceByProjectId.keySet();
                var actualLastTraceByProjectId = projectService.findByIds(
                        workspaceId, expectedProjectIds).stream()
                        .collect(toMap(Project::id, Project::lastUpdatedTraceAt));
                assertThat(actualLastTraceByProjectId)
                        .containsOnlyKeys(expectedProjectIds)
                        .allSatisfy((projectId, actualLastUpdatedTraceAt) -> assertLastUpdatedTraceAtEquals(
                                actualLastUpdatedTraceAt, expectedLastTraceByProjectId.get(projectId)));
            });
        }

        /**
         * Asserts the persisted marker for the server-generated case (trace created with a null timestamp, or
         * updated), where the marker is the ingestion event time: at or after the stored value and not in the future.
         */
        private void assertProjectHasLastTraceAtAtLeast(String workspaceId, UUID projectId, Instant lowerInclusive) {
            Awaitility.await().untilAsserted(() -> {
                var actual = projectService.findByIds(workspaceId, Set.of(projectId)).stream()
                        .findFirst().orElseThrow().lastUpdatedTraceAt();
                assertThat(actual).isNotNull().isBetween(lowerInclusive, Instant.now());
            });
        }

    }

    private ProjectStatsSummaryItem mapFromProjectToSummary(Project project) {
        return ProjectStatsSummaryItemMapper.INSTANCE.mapFromProject(project);
    }

    private ProjectStatsSummaryItem mapFromProjectToSummary(Project project, List<Trace> traces) {
        return ProjectStatsSummaryItemMapper.INSTANCE.mapFromProject(project)
                .toBuilder()
                .threadCount(calculateExpectedThreadCount(traces))
                .build();
    }

    private long calculateExpectedThreadCount(List<Trace> traces) {
        return traces.stream()
                .map(Trace::threadId)
                .filter(Objects::nonNull)
                .filter(threadId -> !threadId.isEmpty())
                .distinct()
                .count();
    }

    private Project buildProjectStats(Project project, String apiKey, String workspaceName) {
        var traces = PodamFactoryUtils.manufacturePojoList(factory, Trace.class).stream()
                .map(trace -> {
                    Instant startTime = Instant.now();
                    Instant endTime = startTime.plusMillis(PodamUtils.getIntegerInRange(1, 1000));
                    return trace.toBuilder()
                            .projectName(project.name())
                            .startTime(startTime)
                            .endTime(endTime)
                            .duration(DurationUtils.getDurationInMillisWithSubMilliPrecision(startTime, endTime))
                            .build();
                })
                .toList();

        traceResourceClient.batchCreateTraces(traces, apiKey, workspaceName);

        List<FeedbackScoreBatchItem> scores = PodamFactoryUtils.manufacturePojoList(factory,
                FeedbackScoreBatchItem.class);

        var guardrailsByTraceId = traces.stream()
                .collect(Collectors.toMap(Trace::id, trace -> guardrailsGenerator.generateGuardrailsForTrace(
                        trace.id(), idGenerator.generateId(), trace.projectName())));
        guardrailsByTraceId.values().forEach(guardrail -> guardrailsResourceClient.addBatch(
                guardrail, apiKey, workspaceName));

        traces = traces.stream().map(trace -> {
            List<Span> spans = PodamFactoryUtils.manufacturePojoList(factory, Span.class).stream()
                    .map(span -> span.toBuilder()
                            .usage(spanResourceClient.getTokenUsage())
                            .model(spanResourceClient.randomModel().toString())
                            .provider(spanResourceClient.provider())
                            .traceId(trace.id())
                            .projectName(trace.projectName())
                            .totalEstimatedCost(null)
                            .build())
                    .toList();

            spanResourceClient.batchCreateSpans(spans, apiKey, workspaceName);

            List<FeedbackScoreBatchItem> feedbackScores = scores.stream()
                    .map(feedbackScore -> feedbackScore.toBuilder()
                            .projectId(project.id())
                            .projectName(project.name())
                            .id(trace.id())
                            .build())
                    .collect(Collectors.toList());

            traceResourceClient.feedbackScores(feedbackScores, apiKey, workspaceName);

            return trace.toBuilder()
                    .feedbackScores(
                            feedbackScores.stream()
                                    .map(score -> FeedbackScore.builder()
                                            .value(score.value())
                                            .name(score.name())
                                            .build())
                                    .toList())
                    .usage(StatsUtils.aggregateSpansUsage(spans))
                    .totalEstimatedCost(StatsUtils.aggregateSpansCost(spans))
                    .guardrailsValidations(GuardrailsMapper.INSTANCE.mapToValidations(
                            guardrailsByTraceId.get(trace.id())))
                    .build();
        }).toList();

        return createProjectSummary(project, traces);
    }

    private Project createProjectSummary(Project project, List<Trace> traces) {
        List<BigDecimal> durations = StatsUtils.calculateQuantiles(
                traces.stream()
                        .map(t -> t.toBuilder()
                                .duration(DurationUtils.getDurationInMillisWithSubMilliPrecision(t.startTime(),
                                        t.endTime()))
                                .build())
                        .map(Trace::duration)
                        .toList(),
                List.of(0.5, 0.90, 0.99));

        double costSum = getTotalEstimatedCostSum(traces);

        return project.toBuilder()
                .duration(new PercentageValues(durations.get(0), durations.get(1), durations.get(2)))
                .totalEstimatedCost(getTotalEstimatedCost(traces))
                .totalEstimatedCostSum(costSum)
                .usage(traces.stream()
                        .map(Trace::usage)
                        .filter(Objects::nonNull)
                        .flatMap(usage -> usage.entrySet().stream())
                        .collect(groupingBy(Map.Entry::getKey, averagingDouble(Map.Entry::getValue))))
                .feedbackScores(getScoreAverages(traces))
                .lastUpdatedTraceAt(traces.stream().map(Trace::lastUpdatedAt).max(Instant::compareTo).orElse(null))
                .traceCount((long) traces.size())
                .threadCount(calculateExpectedThreadCount(traces))
                .guardrailsFailedCount(traces.stream()
                        .map(Trace::guardrailsValidations)
                        .filter(Objects::nonNull)
                        .flatMap(List::stream)
                        .map(GuardrailsValidation::checks)
                        .flatMap(List::stream)
                        .filter(guardrail -> guardrail.result() == GuardrailResult.FAILED)
                        .count())
                .errorCount(getErrorCountWithDeviation(traces, project.createdAt()))
                .build();
    }

    private ErrorCountWithDeviation getErrorCountWithDeviation(List<Trace> traces, Instant projectCreatedAt) {
        // Use Instant.now() to match production query behavior which uses now() in ClickHouse
        // The test determinism comes from the trace UUID timestamps, not from the boundary calculation
        Instant now = Instant.now();
        Instant lastWeekStart = now.minus(7, ChronoUnit.DAYS).truncatedTo(ChronoUnit.DAYS);
        long recentErrorCount = traces.stream()
                .filter(trace -> trace.errorInfo() != null)
                .filter(trace -> {
                    Instant traceTime = RetentionUtils.extractInstant(trace.id());
                    return !traceTime.isBefore(lastWeekStart) && !traceTime.isAfter(now);
                })
                .count();

        long pastPeriodErrorCount = traces.stream()
                .filter(trace -> trace.errorInfo() != null)
                .filter(trace -> {
                    Instant traceTime = RetentionUtils.extractInstant(trace.id());
                    return traceTime.isBefore(lastWeekStart);
                })
                .count();

        Instant previousWeekStart = lastWeekStart.minus(7, ChronoUnit.DAYS);
        long previousWeekErrorCount = traces.stream()
                .filter(trace -> trace.errorInfo() != null)
                .filter(trace -> {
                    Instant traceTime = RetentionUtils.extractInstant(trace.id());
                    return !traceTime.isBefore(previousWeekStart) && traceTime.isBefore(lastWeekStart);
                })
                .count();

        long errorCount = recentErrorCount + pastPeriodErrorCount;
        Long deviationPercentage = previousWeekErrorCount > 0
                ? Long.valueOf(Math.round(
                        ((recentErrorCount - previousWeekErrorCount) / (double) previousWeekErrorCount) * 100))
                : null;

        return ErrorCountWithDeviation.builder()
                .count(errorCount)
                .deviation(recentErrorCount)
                .deviationPercentage(deviationPercentage)
                .build();
    }

    private List<FeedbackScoreAverage> getScoreAverages(List<Trace> traces) {
        return traces.stream()
                .map(Trace::feedbackScores)
                .filter(Objects::nonNull)
                .flatMap(List::stream)
                .collect(groupingBy(FeedbackScore::name,
                        BigDecimalCollectors.averagingBigDecimal(FeedbackScore::value)))
                .entrySet()
                .stream()
                .map(entry -> FeedbackScoreAverage.builder()
                        .name(entry.getKey())
                        .value(entry.getValue())
                        .build())
                .toList();
    }

    private double getTotalEstimatedCost(List<Trace> traces) {
        long count = traces.stream()
                .map(Trace::totalEstimatedCost)
                .filter(Objects::nonNull)
                .filter(cost -> cost.compareTo(BigDecimal.ZERO) > 0)
                .count();

        if (count == 0) {
            return 0.0;
        }

        return traces.stream()
                .map(Trace::totalEstimatedCost)
                .reduce(BigDecimal.ZERO, BigDecimal::add)
                .divide(BigDecimal.valueOf(count), ValidationUtils.SCALE, RoundingMode.HALF_UP).doubleValue();
    }

    private double getTotalEstimatedCostSum(List<Trace> traces) {
        return traces.stream()
                .map(Trace::totalEstimatedCost)
                .filter(Objects::nonNull)
                .filter(cost -> cost.compareTo(BigDecimal.ZERO) > 0)
                .reduce(BigDecimal.ZERO, BigDecimal::add)
                .doubleValue();
    }

    private List<Trace> createTracesWithSpecificErrors(String projectName, String workspaceName, String apiKey,
            int recentErrorCount, int pastPeriodErrorCount) {

        List<Trace> traces = new ArrayList<>(pastPeriodErrorCount + recentErrorCount);

        // Create traces with errors before the last 7 days (past period errors)
        if (pastPeriodErrorCount > 0) {
            for (int i = 0; i < pastPeriodErrorCount; i++) {
                Trace trace = createTraceWithError(projectName, Instant.now().minus(7 + i, ChronoUnit.DAYS));
                traces.add(trace);
            }
        }

        // Create traces with errors in the last 7 days (recent errors)
        if (recentErrorCount > 0) {
            for (int i = 0; i < recentErrorCount; i++) {
                Trace trace = createTraceWithError(projectName, Instant.now().minus(7 + i, ChronoUnit.HOURS));
                traces.add(trace);
            }
        }

        traceResourceClient.batchCreateTraces(traces, apiKey, workspaceName);

        return traces;
    }

    /**
     * Creates a trace with an error for testing.
     */
    private Trace createTraceWithError(String projectName, Instant startTime) {

        List<String> exception = List.of("RuntimeException", "ValidationException", "GuardrailException",
                "TimeoutException");

        ErrorInfo errorInfo = ErrorInfo.builder()
                .exceptionType(exception.get(PodamUtils.getIntegerInRange(0, exception.size() - 1)))
                .message("Test error message: " + UUID.randomUUID())
                .build();

        return factory.manufacturePojo(Trace.class).toBuilder()
                .projectName(projectName)
                .startTime(startTime)
                .endTime(startTime.plusSeconds(1))
                .errorInfo(errorInfo)
                .usage(null)
                .guardrailsValidations(null)
                .feedbackScores(null)
                .totalEstimatedCost(null)
                .build();
    }

    private List<Trace> createTracesWithoutErrors(String projectName, String workspaceName, String apiKey) {
        // Create traces without errors
        int traceCount = 5;
        List<Trace> traces = new ArrayList<>(traceCount);
        for (int i = 0; i < traceCount; i++) {
            Instant now = Instant.now();
            Trace trace = factory.manufacturePojo(Trace.class).toBuilder()
                    .projectName(projectName)
                    .startTime(now.minus(i, ChronoUnit.DAYS))
                    .endTime(now.minus(i, ChronoUnit.DAYS).plusSeconds(1))
                    .errorInfo(null)
                    .totalEstimatedCost(null)
                    .usage(null)
                    .guardrailsValidations(null)
                    .feedbackScores(null)
                    .build();

            traces.add(trace);
        }

        traceResourceClient.batchCreateTraces(traces, apiKey, workspaceName);

        return traces;
    }

    @Nested
    @DisplayName("Project Error Count Tests")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class ProjectErrorCountTests {

        @Test
        @DisplayName("when project has errors in both periods, then return project stats with error count, deviation and percentage")
        void getProjectStats__whenProjectHasErrorsInBothPeriods__thenReturnProjectStatsWithErrorCountDeviationAndPercentage() {
            String workspaceName = UUID.randomUUID().toString();
            String apiKey = UUID.randomUUID().toString();
            String workspaceId = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            // Create a project
            Project project = factory.manufacturePojo(Project.class);
            UUID projectId = createProject(project, apiKey, workspaceName);

            // Create traces with errors
            int recentErrorCount = PodamUtils.getIntegerInRange(1, 5);
            int pastPeriodErrorCount = PodamUtils.getIntegerInRange(1, 5);
            List<Trace> tracesWithSpecificErrors = createTracesWithSpecificErrors(project.name(), workspaceName, apiKey,
                    recentErrorCount,
                    pastPeriodErrorCount);

            // Create expected project with error count and thread count
            List<ProjectStatsSummaryItem> expectedProjectsSummary = List.of(
                    mapFromProjectToSummary(
                            createProjectSummary(project.toBuilder().id(projectId).build(), tracesWithSpecificErrors),
                            tracesWithSpecificErrors));

            var actualProjectsSummary = projectResourceClient.getProjectStatsSummary(project.name(), apiKey,
                    workspaceName);

            // Verify error count and thread count using recursive comparison
            assertSummaryResponse(actualProjectsSummary, expectedProjectsSummary);
        }

        @Test
        @DisplayName("when project has errors only in recent period, then return project stats with error count and deviation but no percentage")
        void getProjectStats__whenProjectHasErrorsOnlyInRecentPeriod__thenReturnProjectStatsWithErrorCountAndDeviationButNoPercentage() {
            String workspaceName = UUID.randomUUID().toString();
            String apiKey = UUID.randomUUID().toString();
            String workspaceId = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            // Create a project
            Project project = factory.manufacturePojo(Project.class);
            UUID projectId = createProject(project, apiKey, workspaceName);

            // Create traces with errors
            int recentErrorCount = PodamUtils.getIntegerInRange(1, 5);
            int pastPeriodErrorCount = 0;
            List<Trace> tracesWithSpecificErrors = createTracesWithSpecificErrors(project.name(), workspaceName, apiKey,
                    recentErrorCount,
                    pastPeriodErrorCount);

            // Create expected project with error count and thread count
            List<ProjectStatsSummaryItem> expectedProjectsSummary = List.of(
                    mapFromProjectToSummary(
                            createProjectSummary(project.toBuilder().id(projectId).build(), tracesWithSpecificErrors),
                            tracesWithSpecificErrors));

            var actualProjectsSummary = projectResourceClient.getProjectStatsSummary(project.name(), apiKey,
                    workspaceName);

            // Verify error count and thread count using recursive comparison
            assertSummaryResponse(actualProjectsSummary, expectedProjectsSummary);
        }

        @Test
        @DisplayName("when project has no errors, then return project stats with zero error count")
        void getProjectStats__whenProjectHasNoErrors__thenReturnProjectStatsWithZeroErrorCount() {
            String workspaceName = UUID.randomUUID().toString();
            String apiKey = UUID.randomUUID().toString();
            String workspaceId = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            // Create a project
            Project project = factory.manufacturePojo(Project.class);
            UUID projectId = createProject(project, apiKey, workspaceName);

            // Create traces without errors
            List<Trace> tracesWithNoErrors = createTracesWithoutErrors(project.name(), workspaceName, apiKey);

            // Create expected project with error count of zero and thread count
            List<ProjectStatsSummaryItem> expectedProjectsSummary = List.of(
                    mapFromProjectToSummary(
                            createProjectSummary(project.toBuilder().id(projectId).build(), tracesWithNoErrors),
                            tracesWithNoErrors));

            var actualProjectsSummary = projectResourceClient.getProjectStatsSummary(project.name(), apiKey,
                    workspaceName);

            // Error count might be null or have count = 0, also verify thread count
            assertSummaryResponse(actualProjectsSummary, expectedProjectsSummary);
        }

        @Test
        @DisplayName("when projects have errors, then return project stats summary with error counts")
        void getProjectsStats__whenProjectsHaveErrors__thenReturnProjectStatsSummaryWithErrorCounts() {
            String workspaceName = UUID.randomUUID().toString();
            String apiKey = UUID.randomUUID().toString();
            String workspaceId = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            // Create projects with different error patterns
            Project project1 = factory.manufacturePojo(Project.class);
            UUID projectId1 = createProject(project1, apiKey, workspaceName);

            Project project2 = factory.manufacturePojo(Project.class);
            UUID projectId2 = createProject(project2, apiKey, workspaceName);

            Project project3 = factory.manufacturePojo(Project.class);
            UUID projectId3 = createProject(project3, apiKey, workspaceName);

            // Create expected project stats summary items
            int recentErrorCount1 = PodamUtils.getIntegerInRange(1, 5);
            int pastPeriodErrorCount1 = PodamUtils.getIntegerInRange(1, 5);

            int recentErrorCount2 = PodamUtils.getIntegerInRange(1, 5);
            int pastPeriodErrorCount = 0;

            // Create traces for each project
            List<Trace> traces1 = createTracesWithSpecificErrors(project1.name(), workspaceName, apiKey,
                    recentErrorCount1, pastPeriodErrorCount1);
            List<Trace> traces2 = createTracesWithSpecificErrors(project2.name(), workspaceName, apiKey,
                    recentErrorCount2, pastPeriodErrorCount);
            List<Trace> traces3 = createTracesWithoutErrors(project3.name(), workspaceName, apiKey);

            List<ProjectStatsSummaryItem> expectedProjectsSummary = List.of(
                    mapFromProjectToSummary(
                            createProjectSummary(project1.toBuilder().id(projectId1).build(), traces1), traces1),
                    mapFromProjectToSummary(
                            createProjectSummary(project2.toBuilder().id(projectId2).build(), traces2), traces2),
                    mapFromProjectToSummary(
                            createProjectSummary(project3.toBuilder().id(projectId3).build(), traces3), traces3));

            var actualProjectsSummary = projectResourceClient.getProjectStatsSummary(null, apiKey, workspaceName);

            // Error count might be null or have count = 0, also verify thread count
            assertSummaryResponse(actualProjectsSummary, expectedProjectsSummary.reversed());
        }

        @Test
        @DisplayName("when source filter is applied, then exclude non-SDK traces from stats")
        void getProjectStats__whenSourceFilterApplied__thenExcludeNonSdkTraces() {
            String workspaceName = UUID.randomUUID().toString();
            String apiKey = UUID.randomUUID().toString();
            String workspaceId = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            Project project = factory.manufacturePojo(Project.class);
            UUID projectId = createProject(project, apiKey, workspaceName);

            Instant startTime = Instant.now();
            Trace sdkTrace = factory.manufacturePojo(Trace.class).toBuilder()
                    .projectName(project.name())
                    .source(Source.SDK)
                    .startTime(startTime)
                    .endTime(startTime.plusSeconds(1))
                    .errorInfo(null)
                    .usage(null)
                    .guardrailsValidations(null)
                    .feedbackScores(null)
                    .totalEstimatedCost(null)
                    .build();

            Trace experimentTrace = factory.manufacturePojo(Trace.class).toBuilder()
                    .projectName(project.name())
                    .source(Source.EXPERIMENT)
                    .startTime(startTime)
                    .endTime(startTime.plusSeconds(1))
                    .errorInfo(null)
                    .usage(null)
                    .guardrailsValidations(null)
                    .feedbackScores(null)
                    .totalEstimatedCost(null)
                    .build();

            Trace playgroundTrace = factory.manufacturePojo(Trace.class).toBuilder()
                    .projectName(project.name())
                    .source(Source.PLAYGROUND)
                    .startTime(startTime)
                    .endTime(startTime.plusSeconds(1))
                    .errorInfo(null)
                    .usage(null)
                    .guardrailsValidations(null)
                    .feedbackScores(null)
                    .totalEstimatedCost(null)
                    .build();

            traceResourceClient.batchCreateTraces(List.of(sdkTrace, experimentTrace, playgroundTrace), apiKey,
                    workspaceName);

            var sourceFilter = new TraceFilter(TraceField.SOURCE, Operator.EQUAL, null, Source.SDK.getValue());

            List<ProjectStatsSummaryItem> expectedProjectsSummary = List.of(
                    mapFromProjectToSummary(
                            createProjectSummary(project.toBuilder().id(projectId).build(), List.of(sdkTrace)),
                            List.of(sdkTrace)));

            var actualProjectsSummary = projectResourceClient.getProjectStatsSummary(project.name(), apiKey,
                    workspaceName, List.of(sourceFilter));

            assertSummaryResponse(actualProjectsSummary, expectedProjectsSummary);
        }

        @Test
        @DisplayName("when a time window is requested, then traces outside either bound are excluded")
        void getProjectStats__whenWindowRequested__thenExcludesOutOfWindowTraces() {
            String workspaceName = UUID.randomUUID().toString();
            String apiKey = UUID.randomUUID().toString();
            String workspaceId = UUID.randomUUID().toString();
            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            Project project = factory.manufacturePojo(Project.class);
            UUID projectId = createProject(project, apiKey, workspaceName);

            Instant now = Instant.now();
            Instant fromTime = now.minus(2, ChronoUnit.HOURS);
            Instant toTime = now;
            List<Trace> traces = List.of(
                    traceWithId(project.name(), now.minus(3, ChronoUnit.HOURS)),
                    traceWithId(project.name(), now.minus(1, ChronoUnit.HOURS)),
                    traceWithId(project.name(), now.plus(3, ChronoUnit.HOURS)));
            traceResourceClient.batchCreateTraces(traces, apiKey, workspaceName);

            ProjectStatsSummaryItem item = projectResourceClient
                    .getProjectStatsSummary(project.name(), apiKey, workspaceName, null, fromTime, toTime)
                    .content().stream()
                    .filter(i -> projectId.equals(i.projectId()))
                    .findFirst()
                    .orElseThrow();

            assertThat(item.traceCount()).isEqualTo(1L);
        }

        @Test
        @DisplayName("when a window covers the data, then every metric column matches the all-time result")
        void getProjectStats__whenWindowCoversData__thenAllColumnsMatchAllTime() {
            String workspaceName = UUID.randomUUID().toString();
            String apiKey = UUID.randomUUID().toString();
            String workspaceId = UUID.randomUUID().toString();
            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            Project project = factory.manufacturePojo(Project.class);
            UUID projectId = createProject(project, apiKey, workspaceName);

            Instant now = Instant.now();
            Instant traceInstant = now.minus(60, ChronoUnit.MINUTES);

            // Traces get controlled in-window ids. Spans deliberately get near-now ids that fall OUTSIDE the
            // window below — so if span feedback scores were scoped by the span's own id instead of its
            // trace's time, they would drop out and this comparison would fail.
            List<Trace> traces = PodamFactoryUtils.manufacturePojoList(factory, Trace.class).stream()
                    .map(trace -> {
                        Instant start = now.minus(30, ChronoUnit.MINUTES);
                        Instant end = start.plusMillis(PodamUtils.getIntegerInRange(1, 1000));
                        return trace.toBuilder()
                                .projectName(project.name())
                                .id(idGenerator.generateId(traceInstant))
                                .startTime(start)
                                .endTime(end)
                                .duration(DurationUtils.getDurationInMillisWithSubMilliPrecision(start, end))
                                .build();
                    })
                    .toList();
            traceResourceClient.batchCreateTraces(traces, apiKey, workspaceName);

            traces.forEach(trace -> guardrailsResourceClient.addBatch(
                    guardrailsGenerator.generateGuardrailsForTrace(trace.id(), idGenerator.generateId(),
                            trace.projectName()),
                    apiKey, workspaceName));

            traces.forEach(trace -> {
                List<Span> spans = PodamFactoryUtils.manufacturePojoList(factory, Span.class).stream()
                        .map(span -> span.toBuilder()
                                .id(idGenerator.generateId(now))
                                .usage(spanResourceClient.getTokenUsage())
                                .model(spanResourceClient.randomModel().toString())
                                .provider(spanResourceClient.provider())
                                .traceId(trace.id())
                                .projectName(trace.projectName())
                                .totalEstimatedCost(null)
                                .build())
                        .toList();
                spanResourceClient.batchCreateSpans(spans, apiKey, workspaceName);

                List<FeedbackScoreBatchItem> manufactured = PodamFactoryUtils.manufacturePojoList(factory,
                        FeedbackScoreBatchItem.class);
                List<FeedbackScoreBatchItem> traceScores = manufactured.stream()
                        .map(score -> score.toBuilder()
                                .projectId(projectId).projectName(project.name()).id(trace.id()).build())
                        .collect(Collectors.toList());
                traceResourceClient.feedbackScores(traceScores, apiKey, workspaceName);

                List<FeedbackScoreBatchItem> spanScores = spans.stream()
                        .map(span -> {
                            FeedbackScoreBatchItem item = factory.manufacturePojo(FeedbackScoreBatchItem.class);
                            return item.toBuilder()
                                    .projectId(projectId).projectName(project.name()).id(span.id()).build();
                        })
                        .collect(Collectors.toList());
                spanResourceClient.feedbackScores(spanScores, apiKey, workspaceName);
            });

            var allTime = projectResourceClient.getProjectStatsSummary(project.name(), apiKey, workspaceName);
            var windowed = projectResourceClient.getProjectStatsSummary(project.name(), apiKey, workspaceName, null,
                    now.minus(90, ChronoUnit.MINUTES), now.minus(20, ChronoUnit.MINUTES));

            // The all-time path is the trusted one (asserted against exact expected values elsewhere); a window
            // that contains all the data must reproduce it column-for-column — counts, duration, tokens, cost,
            // errors, guardrails, and trace+span feedback scores.
            assertThat(windowed.content())
                    .usingRecursiveComparison()
                    .ignoringCollectionOrder()
                    .withComparatorForType(StatsUtils::bigDecimalComparator, BigDecimal.class)
                    .withComparatorForFields(StatsUtils::closeToEpsilonComparator, "totalEstimatedCost")
                    .isEqualTo(allTime.content());
        }

        private Trace traceWithId(String projectName, Instant idInstant) {
            return factory.manufacturePojo(Trace.class).toBuilder()
                    .projectName(projectName)
                    .id(idGenerator.generateId(idInstant))
                    .build();
        }

        /**
         * The project-stats arm buckets errors by each trace's own event time, derived from its UUIDv7 id. That
         * derivation was {@code toDateTime(UUIDv7ToDateTime(toUUID(t.id)))}, which narrows to a 32-bit
         * {@code DateTime} and wraps modulo 2<sup>32</sup> seconds, so a trace dated circa 2162 read as circa 2026 and
         * was counted in {@code recent_error_count} — inflating a project's recent-error stat, and its deviation, with
         * an error that has not happened.
         * <p>
         * Pinned through the stats API rather than at the DAO, since {@code recent_error_count} is folded into
         * {@link ErrorCountWithDeviation} by {@code StatsMapper} before anything else can observe it. The far-future
         * trace is inserted straight into ClickHouse because ingestion validates a UUIDv7's embedded timestamp against
         * a 24h window (OPIK-6888) and would reject it.
         * <p>
         * The expectation covers the whole summary, over every seeded trace: a far-future trace is still a trace, so
         * it belongs in {@code traceCount} and in the duration quantiles, and only its error bucketing is special. The
         * shared oracle already derives that correctly — it classifies by the id's own instant, which falls in neither
         * window — so passing it the full list states the property rather than restating the arithmetic. The two
         * follow-up assertions name it independently of the oracle, so the two cannot drift into agreement.
         */
        @Test
        @DisplayName("when a trace's id carries a far-future timestamp, then it is counted in neither error period")
        void getProjectStats__whenTraceIdIsFarFuture__thenItCountsAsNeitherRecentNorPastError(
                TransactionTemplateAsync templateAsync) {
            var workspaceName = UUID.randomUUID().toString();
            var apiKey = UUID.randomUUID().toString();
            var workspaceId = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            var project = factory.manufacturePojo(Project.class);
            var projectId = createProject(project, apiKey, workspaceName);

            var ordinaryTraces = createTracesWithSpecificErrors(project.name(), workspaceName, apiKey,
                    PodamUtils.getIntegerInRange(1, 5), PodamUtils.getIntegerInRange(1, 5));

            // 2162-10-08 sits in the band toDateTime folds into the current week — the whole point of the case.
            var farFutureTrace = createTraceWithError(project.name(), Instant.now())
                    .toBuilder()
                    .id(idGenerator.generateId(Instant.parse("2162-10-08T23:40:56Z")))
                    .projectId(projectId)
                    .createdBy(USER)
                    .lastUpdatedBy(USER)
                    .build();
            TraceDBUtils.createTraceViaDB(farFutureTrace, workspaceId, templateAsync);

            var allTraces = Stream.concat(ordinaryTraces.stream(), Stream.of(farFutureTrace)).toList();
            var expectedProjectsSummary = List.of(
                    mapFromProjectToSummary(
                            createProjectSummary(project.toBuilder().id(projectId).build(), allTraces), allTraces));

            var actualProjectsSummary = projectResourceClient.getProjectStatsSummary(project.name(), apiKey,
                    workspaceName);

            assertSummaryResponse(actualProjectsSummary, expectedProjectsSummary);

            var actualItem = actualProjectsSummary.content().getFirst();
            assertThat(actualItem.traceCount()).isEqualTo(allTraces.size());
            assertThat(actualItem.errorCount().count()).isEqualTo(ordinaryTraces.size());
        }

        /**
         * Errors are bucketed by the instant in each trace's UUIDv7 id, not by its start time, so a past-period error
         * needs a backdated id. Ingestion rejects ids outside a 24h window (OPIK-6888), hence the direct insert.
         * <p>
         * The 20-day-old error belongs to the past period, so it counts in the total, but it is older than the
         * previous week, so it must not change the percentage.
         */
        @Test
        @DisplayName("when project has errors in both periods, then the deviation percentage is the week-over-week change")
        void getProjectStats__whenErrorsInBothPeriods__thenDeviationPercentageIsWeekOverWeekChange(
                TransactionTemplateAsync templateAsync) {
            var workspaceName = UUID.randomUUID().toString();
            var apiKey = UUID.randomUUID().toString();
            var workspaceId = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            var project = factory.manufacturePojo(Project.class);
            var projectId = createProject(project, apiKey, workspaceName);

            createTracesWithSpecificErrors(project.name(), workspaceName, apiKey, 3, 0);
            Stream.of(8, 9, 10, 11, 20).forEach(daysAgo -> {
                var eventTime = Instant.now().minus(daysAgo, ChronoUnit.DAYS);
                var pastTrace = createTraceWithError(project.name(), eventTime).toBuilder()
                        .id(idGenerator.generateId(eventTime))
                        .projectId(projectId)
                        .createdBy(USER)
                        .lastUpdatedBy(USER)
                        .build();
                TraceDBUtils.createTraceViaDB(pastTrace, workspaceId, templateAsync);
            });

            var actualProjectsSummary = projectResourceClient.getProjectStatsSummary(project.name(), apiKey,
                    workspaceName);

            assertThat(actualProjectsSummary.content().getFirst().errorCount())
                    .isEqualTo(ErrorCountWithDeviation.builder()
                            .count(8)
                            .deviation(3)
                            .deviationPercentage(-25L)
                            .build());
        }

        private void assertSummaryResponse(ProjectStatsSummary actualProjectsSummary,
                List<ProjectStatsSummaryItem> expectedProjectsSummary) {
            assertThat(actualProjectsSummary.content()).hasSize(expectedProjectsSummary.size());

            assertThat(actualProjectsSummary.content())
                    .usingRecursiveComparison()
                    .withComparatorForType(StatsUtils::closeToEpsilonComparator, BigDecimal.class)
                    .isEqualTo(expectedProjectsSummary);
        }
    }

    @Nested
    @DisplayName("Get: {id}")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class GetProject {

        @Test
        @DisplayName("Success")
        void getProjectById() {

            var now = Instant.now();

            var project = Project.builder().name("Test Project: " + UUID.randomUUID())
                    .description("Simple Test")
                    .lastUpdatedAt(now)
                    .createdAt(now)
                    .build();

            var id = createProject(project);

            assertProject(project.toBuilder().id(id)
                    .visibility(PRIVATE)
                    .lastUpdatedTraceAt(null)
                    .build());
        }

        @Test
        @DisplayName("when project not found, then return 404")
        void getProjectById__whenProjectNotFound__whenReturn404() {

            var id = UUID.randomUUID().toString();

            var actualResponse = client.target(URL_TEMPLATE.formatted(baseURI)).path(id).request()
                    .header(HttpHeaders.AUTHORIZATION, API_KEY)
                    .header(WORKSPACE_HEADER, TEST_WORKSPACE)
                    .get();

            assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(404);
            assertThat(actualResponse.hasEntity()).isTrue();
            assertThat(actualResponse.readEntity(ErrorMessage.class).errors()).contains("Project not found");
        }

        @Test
        @DisplayName("when project has traces, then return project with last updated trace at")
        void getProjectById__whenProjectHasTraces__thenReturnProjectWithLastUpdatedTraceAt() {

            var project = factory.manufacturePojo(Project.class);

            var id = createProject(project);

            List<UUID> traceIds = IntStream.range(0, 5)
                    .mapToObj(i -> createCreateTrace(project.name(), API_KEY, TEST_WORKSPACE))
                    .toList();

            Trace trace = getTrace(traceIds.getLast(), API_KEY, TEST_WORKSPACE);

            Project expectedProject = project.toBuilder().id(id).lastUpdatedTraceAt(trace.lastUpdatedAt()).build();

            assertProject(expectedProject);
        }

    }

    private UUID createCreateTrace(String projectName, String apiKey, String workspaceName) {
        var trace = factory.manufacturePojo(Trace.class).toBuilder()
                .projectName(projectName)
                .build();

        traceResourceClient.batchCreateTraces(List.of(trace), apiKey, workspaceName);
        return trace.id();
    }

    private Trace getTrace(UUID id, String apiKey, String workspaceName) {
        try (var actualResponse = client.target(URL_TEMPLATE_TRACE.formatted(baseURI))
                .path(id.toString())
                .request()
                .header(HttpHeaders.AUTHORIZATION, apiKey)
                .header(WORKSPACE_HEADER, workspaceName)
                .get()) {

            assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(200);
            return actualResponse.readEntity(Trace.class);
        }
    }

    private void assertProject(Project project) {
        assertProject(project, API_KEY, TEST_WORKSPACE);
    }

    private void assertProject(Project project, String apiKey, String workspaceName) {
        var actualResponse = client.target(URL_TEMPLATE.formatted(baseURI))
                .path(project.id().toString())
                .request()
                .header(HttpHeaders.AUTHORIZATION, apiKey)
                .header(WORKSPACE_HEADER, workspaceName)
                .get();

        var actualEntity = actualResponse.readEntity(Project.class);

        assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(200);

        assertThat(actualEntity)
                .usingRecursiveComparison()
                .ignoringFields(IGNORED_FIELDS)
                .isEqualTo(project);

        assertThat(actualEntity.lastUpdatedBy()).isEqualTo(USER);
        assertThat(actualEntity.createdBy()).isEqualTo(USER);

        assertLastUpdatedTraceAtEquals(actualEntity.lastUpdatedTraceAt(), project.lastUpdatedTraceAt());
        assertThat(actualEntity.createdAt()).isAfter(project.createdAt());
        assertThat(actualEntity.lastUpdatedAt()).isAfter(project.createdAt());
    }

    /**
     * Compares a project's last_updated_trace_at marker with a one-microsecond tolerance: MySQL rounds it to micros
     * while the source ClickHouse trace timestamp is truncated, so the same instant can differ by up to a microsecond.
     * Null (projects without traces) is handled separately.
     */
    private void assertLastUpdatedTraceAtEquals(Instant actual, Instant expected) {
        if (expected == null) {
            assertThat(actual).isNull();
        } else {
            assertThat(actual).isCloseTo(expected, within(1, ChronoUnit.MICROS));
        }
    }

    private void requestAndAssertLastTraceSorting(String workspaceName, String apiKey, List<Project> allProjects,
            Direction request, Direction expected, int page, int size) {

        var sorting = List.of(SortingField.builder()
                .field(SortableFields.LAST_UPDATED_TRACE_AT)
                .direction(request)
                .build());

        var actualResponse = client.target(URL_TEMPLATE.formatted(baseURI))
                .queryParam("size", size)
                .queryParam("page", page)
                .queryParam("sorting", URLEncoder.encode(JsonUtils.writeValueAsString(sorting),
                        StandardCharsets.UTF_8))
                .request()
                .header(HttpHeaders.AUTHORIZATION, apiKey)
                .header(WORKSPACE_HEADER, workspaceName)
                .get();

        var actualEntity = actualResponse.readEntity(Project.ProjectPage.class);

        assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(200);
        assertThat(actualEntity.size()).isEqualTo(allProjects.size());
        assertThat(actualEntity.total()).isEqualTo(allProjects.size());
        assertThat(actualEntity.page()).isEqualTo(page);

        if (expected == Direction.DESC) {
            allProjects = allProjects.reversed();
        }

        assertThat(actualEntity.content())
                .usingRecursiveFieldByFieldElementComparatorIgnoringFields(IGNORED_FIELDS)
                .containsExactlyElementsOf(allProjects);
    }

    @Nested
    @DisplayName("Create:")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class CreateProject {

        private String name;

        @BeforeEach
        void setUp() {
            this.name = "Test Project: " + UUID.randomUUID();
        }

        @Test
        @DisplayName("Success")
        void create() {

            var project = factory.manufacturePojo(Project.class);

            UUID id;
            try (var actualResponse = client.target(URL_TEMPLATE.formatted(baseURI)).request()
                    .accept(MediaType.APPLICATION_JSON_TYPE)
                    .header(HttpHeaders.AUTHORIZATION, API_KEY)
                    .header(WORKSPACE_HEADER, TEST_WORKSPACE)
                    .post(Entity.entity(project, MediaType.APPLICATION_JSON_TYPE))) {

                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(201);
                assertThat(actualResponse.hasEntity()).isFalse();
                id = TestUtils.getIdFromLocation(actualResponse.getLocation());
            }

            assertProject(project.toBuilder()
                    .id(id)
                    .lastUpdatedTraceAt(null)
                    .build());
        }

        @Test
        @DisplayName("when workspace name is specified, then accept the request")
        void create__whenWorkspaceNameIsSpecified__thenAcceptTheRequest() {
            var project = factory.manufacturePojo(Project.class);

            String workspaceName = UUID.randomUUID().toString();
            String apiKey = UUID.randomUUID().toString();
            String workspaceId = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            UUID id;
            try (var actualResponse = client.target(URL_TEMPLATE.formatted(baseURI)).request()
                    .accept(MediaType.APPLICATION_JSON_TYPE)
                    .header(HttpHeaders.AUTHORIZATION, apiKey)
                    .header(WORKSPACE_HEADER, workspaceName)
                    .post(Entity.json(project))) {

                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(201);
                assertThat(actualResponse.hasEntity()).isFalse();
                id = TestUtils.getIdFromLocation(actualResponse.getLocation());

            }

            assertProject(project.toBuilder()
                    .id(id)
                    .lastUpdatedTraceAt(null)
                    .build(), apiKey, workspaceName);
        }

        @Test
        @DisplayName("when workspace description is multiline, then accept the request")
        void create__whenDescriptionIsMultiline__thenAcceptTheRequest() {
            var project = factory.manufacturePojo(Project.class);

            project = project.toBuilder().description("Test Project\n\nMultiline Description").build();

            UUID id;
            try (var actualResponse = client.target(URL_TEMPLATE.formatted(baseURI)).request()
                    .accept(MediaType.APPLICATION_JSON_TYPE)
                    .header(HttpHeaders.AUTHORIZATION, API_KEY)
                    .header(WORKSPACE_HEADER, TEST_WORKSPACE)
                    .post(Entity.json(project))) {

                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(201);
                assertThat(actualResponse.hasEntity()).isFalse();
                assertThat(actualResponse.getHeaderString("Location")).matches(Pattern.compile(URL_PATTERN));

                id = TestUtils.getIdFromLocation(actualResponse.getLocation());
            }

            assertProject(project.toBuilder().lastUpdatedTraceAt(null).id(id).build());
        }

        @Test
        @DisplayName("when description is null, then accept the request")
        void create__whenDescriptionIsNull__thenAcceptNameCreate() {

            try (var actualResponse = client.target(URL_TEMPLATE.formatted(baseURI)).request()
                    .accept(MediaType.APPLICATION_JSON_TYPE)
                    .header(HttpHeaders.AUTHORIZATION, API_KEY)
                    .header(WORKSPACE_HEADER, TEST_WORKSPACE)
                    .post(Entity.json(Project.builder().name(name).build()))) {

                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(201);
                assertThat(actualResponse.hasEntity()).isFalse();
                assertThat(actualResponse.getHeaderString("Location")).matches(Pattern.compile(URL_PATTERN));
            }
        }

        @Test
        @DisplayName("when name is null, then reject the request")
        void create__whenNameIsNull__thenRejectNameCreate() {

            try (var actualResponse = client.target(URL_TEMPLATE.formatted(baseURI)).request()
                    .accept(MediaType.APPLICATION_JSON_TYPE)
                    .header(HttpHeaders.AUTHORIZATION, API_KEY)
                    .header(WORKSPACE_HEADER, TEST_WORKSPACE)
                    .post(Entity.json(Project.builder().description("Test Project").build()))) {

                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(422);
                assertThat(actualResponse.hasEntity()).isTrue();
                assertThat(actualResponse.readEntity(ErrorMessage.class).errors()).contains("name must not be blank");
            }
        }

        @Test
        @DisplayName("when description exceeds 255 characters, then reject the request")
        void create__whenDescriptionTooLong__thenRejectCreate() {

            String longDescription = "a".repeat(256);

            try (var actualResponse = client.target(URL_TEMPLATE.formatted(baseURI)).request()
                    .accept(MediaType.APPLICATION_JSON_TYPE)
                    .header(HttpHeaders.AUTHORIZATION, API_KEY)
                    .header(WORKSPACE_HEADER, TEST_WORKSPACE)
                    .post(Entity.json(Project.builder().name("test-project").description(longDescription).build()))) {

                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(422);
                assertThat(actualResponse.hasEntity()).isTrue();
                assertThat(actualResponse.readEntity(ErrorMessage.class).errors())
                        .contains("description cannot exceed 255 characters");
            }
        }

        @Test
        void create__whenNameAtMaxLength__thenAcceptCreate() {
            var project = factory.manufacturePojo(Project.class).toBuilder()
                    .name(RandomStringUtils.secure().nextAlphanumeric(Project.NAME_MAX_LENGTH))
                    .build();

            var id = createProject(project);

            assertProject(project.toBuilder().lastUpdatedTraceAt(null).id(id).build());
        }

        @Test
        void create__whenNameHasSurroundingWhitespace__thenStoreStrippedName() {
            var name = RandomStringUtils.secure().nextAlphanumeric(32);
            var project = factory.manufacturePojo(Project.class).toBuilder()
                    .name("  " + name + " ")
                    .build();

            var id = createProject(project);

            assertProject(project.toBuilder().name(name).lastUpdatedTraceAt(null).id(id).build());
        }

        @Test
        void create__whenNameHasLeadingWhitespace__thenTracesWithSameNameUseTheProject() {
            var project = factory.manufacturePojo(Project.class).toBuilder()
                    .name("  " + RandomStringUtils.secure().nextAlphanumeric(32))
                    .build();
            var expectedProjectId = createProject(project);

            var traceId = traceResourceClient.createTrace(factory.manufacturePojo(Trace.class).toBuilder()
                    .projectName(project.name())
                    .build(), API_KEY, TEST_WORKSPACE);

            var actualTrace = traceResourceClient.getById(traceId, TEST_WORKSPACE, API_KEY);
            assertThat(actualTrace.projectId()).isEqualTo(expectedProjectId);
        }

        @Test
        void create__whenNameTooLong__thenRejectCreate() {
            var project = Project.builder().name(RandomStringUtils.secure().nextAlphanumeric(151)).build();

            try (var actualResponse = client.target(URL_TEMPLATE.formatted(baseURI)).request()
                    .accept(MediaType.APPLICATION_JSON_TYPE)
                    .header(HttpHeaders.AUTHORIZATION, API_KEY)
                    .header(WORKSPACE_HEADER, TEST_WORKSPACE)
                    .post(Entity.json(project))) {

                assertThat(actualResponse.getStatus()).isEqualTo(HttpStatus.SC_UNPROCESSABLE_ENTITY);
                var expectedError = new ErrorMessage(List.of("name cannot exceed 150 characters"));
                assertThat(actualResponse.readEntity(ErrorMessage.class)).isEqualTo(expectedError);
            }
        }

        @Test
        @DisplayName("when project name already exists, then reject the request")
        void create__whenProjectNameAlreadyExists__thenRejectNameCreate() {

            String projectName = UUID.randomUUID().toString();

            Project project = Project.builder().name(projectName).build();

            createProject(project);

            try (var actualResponse = client.target(URL_TEMPLATE.formatted(baseURI))
                    .request()
                    .accept(MediaType.APPLICATION_JSON_TYPE)
                    .header(HttpHeaders.AUTHORIZATION, API_KEY)
                    .header(WORKSPACE_HEADER, TEST_WORKSPACE)
                    .post(Entity.json(project))) {

                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(409);
                assertThat(actualResponse.hasEntity()).isTrue();
                assertThat(actualResponse.readEntity(ErrorMessage.class).errors()).contains("Project already exists");
            }
        }

        @Test
        @DisplayName("when projects with same name but different workspace, then accept the request")
        void create__whenProjectsHaveSameNameButDifferentWorkspace__thenAcceptTheRequest() {

            var project1 = factory.manufacturePojo(Project.class);

            String workspaceId = UUID.randomUUID().toString();
            String workspaceName = UUID.randomUUID().toString();
            String apiKey2 = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey2, workspaceName, workspaceId);

            UUID id;
            try (var actualResponse = client.target(URL_TEMPLATE.formatted(baseURI)).request()
                    .accept(MediaType.APPLICATION_JSON_TYPE)
                    .header(HttpHeaders.AUTHORIZATION, API_KEY)
                    .header(WORKSPACE_HEADER, TEST_WORKSPACE)
                    .post(Entity.json(project1))) {

                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(201);
                assertThat(actualResponse.hasEntity()).isFalse();
                id = TestUtils.getIdFromLocation(actualResponse.getLocation());
            }

            var project2 = project1.toBuilder()
                    .id(factory.manufacturePojo(UUID.class))
                    .lastUpdatedTraceAt(null)
                    .build();

            UUID id2;
            try (var actualResponse = client.target(URL_TEMPLATE.formatted(baseURI)).request()
                    .accept(MediaType.APPLICATION_JSON_TYPE)
                    .header(HttpHeaders.AUTHORIZATION, apiKey2)
                    .header(WORKSPACE_HEADER, workspaceName)
                    .post(Entity.json(project2))) {

                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(201);
                assertThat(actualResponse.hasEntity()).isFalse();

                id2 = TestUtils.getIdFromLocation(actualResponse.getLocation());
            }

            assertProject(project1.toBuilder().id(id).lastUpdatedTraceAt(null).build());
            assertProject(project2.toBuilder().id(id2).lastUpdatedTraceAt(null).build(), apiKey2, workspaceName);
        }
    }

    @Nested
    @DisplayName("Update:")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class UpdateProject {

        private UUID projectId;
        private String name;

        @BeforeEach
        void setUp() {
            this.name = "Test Project: " + UUID.randomUUID();
            this.projectId = createProject(Project.builder()
                    .name(name)
                    .description("Simple Test")
                    .build());
        }

        @ParameterizedTest
        @ValueSource(strings = {"Simple Test 2", ""})
        @DisplayName("Success")
        void update(String descriptionUpdate) {
            String name = "Test Project: " + UUID.randomUUID();

            try (var actualResponse = client.target(URL_TEMPLATE.formatted(baseURI))
                    .path(projectId.toString())
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, API_KEY)
                    .header(WORKSPACE_HEADER, TEST_WORKSPACE)
                    .method(HttpMethod.PATCH,
                            Entity.json(ProjectUpdate.builder().name(name).description(descriptionUpdate)
                                    .visibility(Visibility.PUBLIC)
                                    .build()))) {

                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(204);
                assertThat(actualResponse.hasEntity()).isFalse();
            }

            try (var actualResponse = client.target(URL_TEMPLATE.formatted(baseURI))
                    .path(projectId.toString())
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, API_KEY)
                    .header(WORKSPACE_HEADER, TEST_WORKSPACE)
                    .get()) {

                var actualEntity = actualResponse.readEntity(Project.class);

                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(200);
                assertThat(actualEntity.description()).isEqualTo(descriptionUpdate);
                assertThat(actualEntity.visibility()).isEqualTo(Visibility.PUBLIC);
                assertThat(actualEntity.name()).isEqualTo(name);
            }
        }

        @Test
        @DisplayName("Not Found")
        void update__whenProjectNotFound__thenReturn404() {
            var id = UUID.randomUUID().toString();

            try (var actualResponse = client.target(URL_TEMPLATE.formatted(baseURI)).path(id)
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, API_KEY)
                    .header(WORKSPACE_HEADER, TEST_WORKSPACE)
                    .method(HttpMethod.PATCH, Entity.json(ProjectUpdate.builder()
                            .name("Test Project 2")
                            .description("Simple Test 2")
                            .build()))) {

                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(404);
                assertThat(actualResponse.hasEntity()).isTrue();
                assertThat(actualResponse.readEntity(ErrorMessage.class).errors()).contains("Project not found");
            }
        }

        @Test
        @DisplayName("when description is null, then accept name update")
        void update__whenDescriptionIsNull__thenAcceptNameUpdate() {

            try (var actualResponse = client.target(URL_TEMPLATE.formatted(baseURI))
                    .path(projectId.toString())
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, API_KEY)
                    .header(WORKSPACE_HEADER, TEST_WORKSPACE)
                    .method(HttpMethod.PATCH, Entity.json(ProjectUpdate.builder().name("Test Project xxx").build()))) {

                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(204);
                assertThat(actualResponse.hasEntity()).isFalse();
            }

            try (var actualResponse = client.target(URL_TEMPLATE.formatted(baseURI))
                    .path(projectId.toString())
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, API_KEY)
                    .header(WORKSPACE_HEADER, TEST_WORKSPACE)
                    .get()) {

                var actualEntity = actualResponse.readEntity(Project.class);

                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(200);
                assertThat(actualEntity.description()).isEqualTo("Simple Test");
                assertThat(actualEntity.name()).isEqualTo("Test Project xxx");
            }
        }

        @Test
        @DisplayName("when name is null, then accept description update")
        void update__whenNameIsNull__thenAcceptDescriptionUpdate() {

            try (var actualResponse = client.target(URL_TEMPLATE.formatted(baseURI))
                    .path(projectId.toString())
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, API_KEY)
                    .header(WORKSPACE_HEADER, TEST_WORKSPACE)
                    .method(HttpMethod.PATCH,
                            Entity.json(ProjectUpdate.builder().description("Simple Test xxx").build()))) {

                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(204);
                assertThat(actualResponse.hasEntity()).isFalse();
            }

            try (var actualResponse = client.target(URL_TEMPLATE.formatted(baseURI))
                    .path(projectId.toString())
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, API_KEY)
                    .header(WORKSPACE_HEADER, TEST_WORKSPACE)
                    .get()) {

                var actualEntity = actualResponse.readEntity(Project.class);

                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(200);
                assertThat(actualEntity.description()).isEqualTo("Simple Test xxx");
                assertThat(actualEntity.name()).isEqualTo(name);
            }
        }

        @Test
        @DisplayName("when name is blank, then reject the update")
        void update__whenNameIsBlank__thenRejectTheUpdate() {
            try (var actualResponse = client.target(URL_TEMPLATE.formatted(baseURI))
                    .path(projectId.toString())
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, API_KEY)
                    .header(WORKSPACE_HEADER, TEST_WORKSPACE)
                    .method(HttpMethod.PATCH,
                            Entity.json(ProjectUpdate.builder().description("Simple Test: ").name("").build()))) {

                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(422);
                assertThat(actualResponse.readEntity(ErrorMessage.class).errors()).contains("name must not be blank");
            }
        }

        @Test
        void update__whenNameTooLong__thenRejectTheUpdate() {
            var expectedProject = getProject(projectId);
            var projectUpdate = ProjectUpdate.builder().name(RandomStringUtils.secure().nextAlphanumeric(151)).build();

            try (var actualResponse = client.target(URL_TEMPLATE.formatted(baseURI))
                    .path(projectId.toString())
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, API_KEY)
                    .header(WORKSPACE_HEADER, TEST_WORKSPACE)
                    .method(HttpMethod.PATCH, Entity.json(projectUpdate))) {

                assertThat(actualResponse.getStatus()).isEqualTo(HttpStatus.SC_UNPROCESSABLE_ENTITY);
                var expectedError = new ErrorMessage(List.of("name cannot exceed 150 characters"));
                assertThat(actualResponse.readEntity(ErrorMessage.class)).isEqualTo(expectedError);
            }

            var actualProject = getProject(projectId);
            assertThat(actualProject).isEqualTo(expectedProject);
        }

        @Test
        void update__whenNameAtMaxLength__thenAcceptTheUpdate() {
            var newName = RandomStringUtils.secure().nextAlphanumeric(Project.NAME_MAX_LENGTH);
            var expectedProject = getProject(projectId).toBuilder().name(newName).build();

            try (var actualResponse = client.target(URL_TEMPLATE.formatted(baseURI))
                    .path(projectId.toString())
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, API_KEY)
                    .header(WORKSPACE_HEADER, TEST_WORKSPACE)
                    .method(HttpMethod.PATCH, Entity.json(ProjectUpdate.builder().name(newName).build()))) {

                assertThat(actualResponse.getStatus()).isEqualTo(HttpStatus.SC_NO_CONTENT);
            }

            var actualProject = getProject(projectId);
            assertThat(actualProject)
                    .usingRecursiveComparison()
                    .ignoringFields("lastUpdatedAt")
                    .isEqualTo(expectedProject);
        }

        @Test
        void update__whenNameHasSurroundingWhitespace__thenStoreStrippedName() {
            var newName = "Test Project: " + UUID.randomUUID();
            var expectedProject = getProject(projectId).toBuilder().name(newName).build();

            try (var actualResponse = client.target(URL_TEMPLATE.formatted(baseURI))
                    .path(projectId.toString())
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, API_KEY)
                    .header(WORKSPACE_HEADER, TEST_WORKSPACE)
                    .method(HttpMethod.PATCH,
                            Entity.json(ProjectUpdate.builder().name(" " + newName + "  ").build()))) {

                assertThat(actualResponse.getStatus()).isEqualTo(HttpStatus.SC_NO_CONTENT);
            }

            var actualProject = getProject(projectId);
            assertThat(actualProject)
                    .usingRecursiveComparison()
                    .ignoringFields("lastUpdatedAt")
                    .isEqualTo(expectedProject);
        }

        private Project getProject(UUID id) {
            try (var actualResponse = client.target(URL_TEMPLATE.formatted(baseURI))
                    .path(id.toString())
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, API_KEY)
                    .header(WORKSPACE_HEADER, TEST_WORKSPACE)
                    .get()) {

                assertThat(actualResponse.getStatus()).isEqualTo(HttpStatus.SC_OK);
                return actualResponse.readEntity(Project.class);
            }
        }
    }

    @Nested
    @DisplayName("Delete:")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class DeleteProject {

        @ParameterizedTest
        @MethodSource
        @DisplayName("Success")
        void delete(String projectName) {
            Project project = Project.builder()
                    .name(projectName)
                    .build();
            var id = createProject(project);

            try (var actualResponse = client.target(URL_TEMPLATE.formatted(baseURI))
                    .path(id.toString())
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, API_KEY)
                    .header(WORKSPACE_HEADER, TEST_WORKSPACE)
                    .delete()) {

                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(204);
                assertThat(actualResponse.hasEntity()).isFalse();
            }

            try (var actualResponse = client.target(URL_TEMPLATE.formatted(baseURI))
                    .path(id.toString())
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, API_KEY)
                    .header(WORKSPACE_HEADER, TEST_WORKSPACE)
                    .get()) {

                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(404);
            }
        }

        private Stream<Arguments> delete() {
            return Stream.of(
                    Arguments.of(Named.of("Generic project", factory.manufacturePojo(String.class))),
                    Arguments.of(Named.of("Default project", DEFAULT_PROJECT)));
        }

        @Test
        @DisplayName("delete batch projects")
        void deleteBatch() {
            var apiKey = UUID.randomUUID().toString();
            var workspaceName = UUID.randomUUID().toString();
            var workspaceId = UUID.randomUUID().toString();
            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            var ids = PodamFactoryUtils.manufacturePojoList(factory, Project.class).stream()
                    .map(project -> createProject(project, apiKey, workspaceName)).toList();
            var idsToDelete = ids.subList(0, 3);
            var notDeletedIds = ids.subList(3, ids.size());

            try (var actualResponse = client.target(URL_TEMPLATE.formatted(baseURI))
                    .path("delete")
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, apiKey)
                    .header(WORKSPACE_HEADER, workspaceName)
                    .post(Entity.json(new BatchDelete(new HashSet<>(idsToDelete))))) {

                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_NO_CONTENT);
                assertThat(actualResponse.hasEntity()).isFalse();
            }

            var actualResponse = client.target(URL_TEMPLATE.formatted(baseURI))
                    .queryParam("size", ids.size())
                    .queryParam("page", 1)
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, apiKey)
                    .header(WORKSPACE_HEADER, workspaceName)
                    .get();

            var actualEntity = actualResponse.readEntity(Project.ProjectPage.class);

            assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_OK);
            assertThat(actualEntity.size()).isEqualTo(notDeletedIds.size());
            assertThat(actualEntity.content().stream().map(Project::id).toList())
                    .usingRecursiveComparison()
                    .ignoringCollectionOrder()
                    .isEqualTo(notDeletedIds);
        }

        @Test
        void deleteProject__whenProjectHasTraces__thenDeletesItsTracesAndSpans() {
            var apiKey = UUID.randomUUID().toString();
            var workspaceName = UUID.randomUUID().toString();
            var workspaceId = UUID.randomUUID().toString();
            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            var deletedProjectId = createProjectWithTracedSpans(apiKey, workspaceName);
            var keptProjectId = createProjectWithTracedSpans(apiKey, workspaceName);
            var keptProjectCost = getProjectCost(keptProjectId, apiKey, workspaceName);
            assertThat(getProjectCost(deletedProjectId, apiKey, workspaceName)).isPositive();

            projectResourceClient.deleteProject(deletedProjectId, apiKey, workspaceName);

            Awaitility.await().untilAsserted(
                    () -> assertThat(getProjectCost(deletedProjectId, apiKey, workspaceName)).isZero());
            assertThat(getProjectCost(keptProjectId, apiKey, workspaceName)).isEqualTo(keptProjectCost);
        }

        @Test
        void deleteProjectsBatch__whenProjectsHaveTraces__thenDeletesTheirTracesAndSpans() {
            var apiKey = UUID.randomUUID().toString();
            var workspaceName = UUID.randomUUID().toString();
            var workspaceId = UUID.randomUUID().toString();
            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            // Two deleted projects, so their traces are deleted in one batch spanning both.
            var deletedProjectIds = Set.of(createProjectWithTracedSpans(apiKey, workspaceName),
                    createProjectWithTracedSpans(apiKey, workspaceName));
            var keptProjectId = createProjectWithTracedSpans(apiKey, workspaceName);
            var keptProjectCost = getProjectCost(keptProjectId, apiKey, workspaceName);
            deletedProjectIds.forEach(projectId -> assertThat(getProjectCost(projectId, apiKey, workspaceName))
                    .isPositive());

            projectResourceClient.deleteProjectsBatch(deletedProjectIds, apiKey, workspaceName);

            Awaitility.await().untilAsserted(() -> deletedProjectIds.forEach(
                    projectId -> assertThat(getProjectCost(projectId, apiKey, workspaceName)).isZero()));
            assertThat(getProjectCost(keptProjectId, apiKey, workspaceName)).isEqualTo(keptProjectCost);
        }

        @Test
        void deleteProject__whenProjectHasSpansWithoutTraces__thenDeletesTheSpans() {
            var apiKey = UUID.randomUUID().toString();
            var workspaceName = UUID.randomUUID().toString();
            var workspaceId = UUID.randomUUID().toString();
            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            var project = factory.manufacturePojo(Project.class);
            var projectId = createProject(project, apiKey, workspaceName);
            // Spans whose trace was never logged, so no traces row leads to them.
            var spans = PodamFactoryUtils.manufacturePojoList(factory, Span.class).stream()
                    .map(span -> span.toBuilder()
                            .projectName(project.name())
                            .traceId(idGenerator.generateId())
                            .build())
                    .toList();
            spanResourceClient.batchCreateSpans(spans, apiKey, workspaceName);
            assertThat(getProjectCost(projectId, apiKey, workspaceName)).isPositive();

            projectResourceClient.deleteProject(projectId, apiKey, workspaceName);

            Awaitility.await().untilAsserted(
                    () -> assertThat(getProjectCost(projectId, apiKey, workspaceName)).isZero());
        }

        private UUID createProjectWithTracedSpans(String apiKey, String workspaceName) {
            var project = factory.manufacturePojo(Project.class);
            var projectId = createProject(project, apiKey, workspaceName);
            var traces = PodamFactoryUtils.manufacturePojoList(factory, Trace.class).stream()
                    .map(trace -> trace.toBuilder().projectName(project.name()).build())
                    .toList();
            traceResourceClient.batchCreateTraces(traces, apiKey, workspaceName);
            var spans = traces.stream()
                    .flatMap(trace -> PodamFactoryUtils.manufacturePojoList(factory, Span.class).stream()
                            .map(span -> span.toBuilder()
                                    .projectName(project.name())
                                    .traceId(trace.id())
                                    .build()))
                    .toList();
            spanResourceClient.batchCreateSpans(spans, apiKey, workspaceName);
            return projectId;
        }

        /**
         * The project's span cost, read by project id. The trace and span endpoints 404 once the project is gone,
         * whatever is left of its data, so they can't show it was deleted. Spans are deleted in the cascade of their
         * traces' delete, so the cost reaching zero also shows the traces' delete ran.
         */
        private double getProjectCost(UUID projectId, String apiKey, String workspaceName) {
            var now = Instant.now();
            return workspaceResourceClient.getCostsSummary(WorkspaceMetricsSummaryRequest.builder()
                    .projectIds(Set.of(projectId))
                    .intervalStart(now.minus(1, ChronoUnit.DAYS))
                    .intervalEnd(now.plus(1, ChronoUnit.DAYS))
                    .build(), apiKey, workspaceName).current();
        }
    }

    @Nested
    @DisplayName("Get Feedback Score names")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class GetFeedbackScoreNames {

        @ParameterizedTest
        @ValueSource(booleans = {true, false})
        @DisplayName("when get feedback score names, then return feedback score names")
        void findFeedbackScoreNames(boolean userProjectId) {

            // given
            var apiKey = UUID.randomUUID().toString();
            var workspaceId = UUID.randomUUID().toString();
            var workspaceName = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            // when
            String projectName = UUID.randomUUID().toString();

            UUID projectId = projectResourceClient.createProject(projectName, apiKey, workspaceName);
            Project project = projectResourceClient.getProject(projectId, apiKey, workspaceName);

            List<String> names = PodamFactoryUtils.manufacturePojoList(factory, String.class);
            List<String> otherNames = PodamFactoryUtils.manufacturePojoList(factory, String.class);

            // Create multiple values feedback scores
            List<String> multipleValuesFeedbackScores = names.subList(0, names.size() - 1);

            traceResourceClient.createMultiValueScores(
                    multipleValuesFeedbackScores, project, apiKey, workspaceName);

            traceResourceClient.createMultiValueScores(List.of(names.getLast()),
                    project, apiKey, workspaceName);

            // Create unexpected feedback scores
            String unexpectedProjectName = UUID.randomUUID().toString();

            UUID unexpectedProjectId = projectResourceClient.createProject(unexpectedProjectName, apiKey,
                    workspaceName);
            Project unexpectedProject = projectResourceClient.getProject(unexpectedProjectId, apiKey, workspaceName);

            traceResourceClient.createMultiValueScores(otherNames, unexpectedProject,
                    apiKey, workspaceName);

            String projectIdsQueryParam = userProjectId ? JsonUtils.writeValueAsString(List.of(projectId)) : null;
            List<String> expectedNames = userProjectId
                    ? names
                    : Stream.of(names, otherNames).flatMap(List::stream).toList();

            var feedbackScoreNamesByProjectId = projectResourceClient.findFeedbackScoreNames(projectIdsQueryParam,
                    apiKey, workspaceName);
            assertFeedbackScoreNames(feedbackScoreNamesByProjectId, expectedNames);
        }
    }

    @Nested
    @DisplayName("Get Token Usage names")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class GetTokenUsageNames {

        @Test
        @DisplayName("when get token usage names, then return token usage names")
        void findTokenUsageNames() {
            // given
            var apiKey = UUID.randomUUID().toString();
            var workspaceId = UUID.randomUUID().toString();
            var workspaceName = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            // when
            String projectName = UUID.randomUUID().toString();

            UUID projectId = projectResourceClient.createProject(projectName, apiKey, workspaceName);

            // Create traces with spans that have token usage
            List<Trace> traces = PodamFactoryUtils.manufacturePojoList(factory, Trace.class).stream()
                    .map(trace -> trace.toBuilder()
                            .projectName(projectName)
                            .build())
                    .toList();

            traceResourceClient.batchCreateTraces(traces, apiKey, workspaceName);

            // Create spans with token usage
            traces.forEach(trace -> {
                List<Span> spans = PodamFactoryUtils.manufacturePojoList(factory, Span.class).stream()
                        .map(span -> span.toBuilder()
                                .usage(spanResourceClient.getTokenUsage())
                                .model(spanResourceClient.randomModel().toString())
                                .provider(spanResourceClient.provider())
                                .traceId(trace.id())
                                .projectName(projectName)
                                .totalEstimatedCost(null)
                                .build())
                        .toList();

                spanResourceClient.batchCreateSpans(spans, apiKey, workspaceName);
            });

            // then
            var actualEntity = projectResourceClient.findTokenUsageNames(projectId, apiKey, workspaceName);
            assertThat(actualEntity.names()).isNotEmpty();
            assertThat(actualEntity.names()).contains("completion_tokens", "prompt_tokens", "total_tokens");
        }

        @Test
        @DisplayName("when project has no spans with token usage, then return empty list")
        void findTokenUsageNames__whenNoTokenUsage__thenReturnEmptyList() {
            // given
            var apiKey = UUID.randomUUID().toString();
            var workspaceId = UUID.randomUUID().toString();
            var workspaceName = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            // when
            String projectName = UUID.randomUUID().toString();
            UUID projectId = projectResourceClient.createProject(projectName, apiKey, workspaceName);

            // then
            var actualEntity = projectResourceClient.findTokenUsageNames(projectId, apiKey, workspaceName);
            assertThat(actualEntity.names()).isEmpty();
        }

        @Test
        @DisplayName("when project not found, then return 404")
        void findTokenUsageNames__whenProjectNotFound__thenReturn404() {
            // given
            var apiKey = UUID.randomUUID().toString();
            var workspaceId = UUID.randomUUID().toString();
            var workspaceName = UUID.randomUUID().toString();

            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            UUID nonExistentProjectId = UUID.randomUUID();

            // then
            var actualEntity = projectResourceClient.findTokenUsageNames(
                    nonExistentProjectId, apiKey, workspaceName, HttpStatus.SC_NOT_FOUND);
            assertThat(actualEntity).isNull();
        }
    }

    /**
     * The bounded demo-project lookup behind the daily usage counts. The scope is the point of it: without one the
     * caller loads every demo project in the installation, which is what put a query literal large enough to time
     * the usage queries out into the ClickHouse query text. Asserted here rather than against a mocked DAO because
     * only the real query can show that the scope filters — a lookup that ignored it would return a superset, and
     * the folds that consume it would still produce the right counts.
     */
    @Nested
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class GetDemoProjectIdsInWorkspaces {

        @Test
        void getDemoProjectIdsInWorkspaces__whenWorkspacesAreGiven__thenReturnsOnlyTheirDemoProjects() {
            var apiKey = UUID.randomUUID().toString();
            var workspaceId = UUID.randomUUID().toString();
            var workspaceName = UUID.randomUUID().toString();
            mockTargetWorkspace(apiKey, workspaceName, workspaceId);

            var demoProjectId = projectResourceClient.createProject(DemoData.PROJECTS.getFirst(), apiKey,
                    workspaceName);
            var regularProjectId = projectResourceClient.createProject("project-" + UUID.randomUUID(), apiKey,
                    workspaceName);

            var otherApiKey = UUID.randomUUID().toString();
            var otherWorkspaceId = UUID.randomUUID().toString();
            var otherWorkspaceName = UUID.randomUUID().toString();
            mockTargetWorkspace(otherApiKey, otherWorkspaceName, otherWorkspaceId);
            var demoProjectOutOfScopeId = projectResourceClient.createProject(DemoData.PROJECTS.getFirst(),
                    otherApiKey, otherWorkspaceName);

            var actualIds = projectService.getDemoProjectIdsInWorkspaces(Set.of(workspaceId)).block();

            assertThat(actualIds)
                    .as("only the demo projects of the given workspaces: '%s' is not a demo project, and demo "
                            + "project '%s' belongs to a workspace that was not asked for", regularProjectId,
                            demoProjectOutOfScopeId)
                    .containsExactly(demoProjectId);
        }
    }

    private List<Project> prepareProjectsListWithOnePublic() {
        var projects = PodamFactoryUtils.manufacturePojoList(factory, Project.class).stream()
                .map(project -> project.toBuilder()
                        .visibility(PRIVATE)
                        .build())
                .collect(Collectors.toCollection(ArrayList::new));
        projects.set(0, projects.getFirst().toBuilder().visibility(PUBLIC).build());

        return projects;
    }
}
