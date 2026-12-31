package com.comet.opik.api.resources.v1.priv;

import com.comet.opik.api.AnnotationQueue;
import com.comet.opik.api.DataPoint;
import com.comet.opik.api.ErrorInfo;
import com.comet.opik.api.FeedbackScore;
import com.comet.opik.api.FeedbackScoreItem;
import com.comet.opik.api.Guardrail;
import com.comet.opik.api.Project;
import com.comet.opik.api.ReactServiceErrorResponse;
import com.comet.opik.api.Source;
import com.comet.opik.api.Span;
import com.comet.opik.api.TimeInterval;
import com.comet.opik.api.Trace;
import com.comet.opik.api.TraceThread;
import com.comet.opik.api.TraceThreadUpdate;
import com.comet.opik.api.Visibility;
import com.comet.opik.api.VisibilityMode;
import com.comet.opik.api.filter.Operator;
import com.comet.opik.api.filter.SpanField;
import com.comet.opik.api.filter.SpanFilter;
import com.comet.opik.api.filter.TraceField;
import com.comet.opik.api.filter.TraceFilter;
import com.comet.opik.api.filter.TraceThreadField;
import com.comet.opik.api.filter.TraceThreadFilter;
import com.comet.opik.api.metrics.MetricType;
import com.comet.opik.api.metrics.ProjectMetricRequest;
import com.comet.opik.api.metrics.ProjectMetricResponse;
import com.comet.opik.api.resources.utils.AuthTestUtils;
import com.comet.opik.api.resources.utils.ClickHouseContainerUtils;
import com.comet.opik.api.resources.utils.ClientSupportUtils;
import com.comet.opik.api.resources.utils.MigrationUtils;
import com.comet.opik.api.resources.utils.MySQLContainerUtils;
import com.comet.opik.api.resources.utils.RedisContainerUtils;
import com.comet.opik.api.resources.utils.StatsUtils;
import com.comet.opik.api.resources.utils.TestDropwizardAppExtensionUtils;
import com.comet.opik.api.resources.utils.TestDropwizardAppExtensionUtils.CustomConfig;
import com.comet.opik.api.resources.utils.TestUtils;
import com.comet.opik.api.resources.utils.WireMockUtils;
import com.comet.opik.api.resources.utils.resources.AnnotationQueuesResourceClient;
import com.comet.opik.api.resources.utils.resources.GuardrailsGenerator;
import com.comet.opik.api.resources.utils.resources.GuardrailsResourceClient;
import com.comet.opik.api.resources.utils.resources.ProjectMetricsResourceClient;
import com.comet.opik.api.resources.utils.resources.ProjectResourceClient;
import com.comet.opik.api.resources.utils.resources.SpanResourceClient;
import com.comet.opik.api.resources.utils.resources.TraceResourceClient;
import com.comet.opik.domain.GuardrailResult;
import com.comet.opik.domain.IdGenerator;
import com.comet.opik.domain.ProjectMetricsDAO;
import com.comet.opik.domain.ProjectMetricsService;
import com.comet.opik.domain.TestIdGeneratorFactory;
import com.comet.opik.domain.retention.RetentionUtils;
import com.comet.opik.extensions.DropwizardAppExtensionProvider;
import com.comet.opik.extensions.RegisterApp;
import com.comet.opik.infrastructure.DatabaseAnalyticsFactory;
import com.comet.opik.podam.PodamFactoryUtils;
import com.comet.opik.utils.JsonUtils;
import com.github.tomakehurst.wiremock.client.WireMock;
import com.redis.testcontainers.RedisContainer;
import jakarta.ws.rs.client.Entity;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.RandomStringUtils;
import org.apache.commons.lang3.tuple.Pair;
import org.apache.hc.core5.http.ContentType;
import org.apache.hc.core5.http.HttpStatus;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EmptySource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullSource;
import org.testcontainers.clickhouse.ClickHouseContainer;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.lifecycle.Startables;
import org.testcontainers.mysql.MySQLContainer;
import reactor.core.publisher.Mono;
import reactor.util.function.Tuple4;
import ru.vyarus.dropwizard.guice.test.ClientSupport;
import ru.vyarus.dropwizard.guice.test.jupiter.ext.TestDropwizardAppExtension;
import uk.co.jemos.podam.api.PodamFactory;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static com.comet.opik.api.FeedbackScoreItem.FeedbackScoreBatchItem;
import static com.comet.opik.api.FeedbackScoreItem.FeedbackScoreBatchItemThread;
import static com.comet.opik.api.TraceThreadStatus.ACTIVE;
import static com.comet.opik.api.Visibility.PRIVATE;
import static com.comet.opik.api.Visibility.PUBLIC;
import static com.comet.opik.api.filter.Operator.CONTAINS;
import static com.comet.opik.api.filter.Operator.EQUAL;
import static com.comet.opik.api.filter.Operator.GREATER_THAN;
import static com.comet.opik.api.filter.Operator.IS_EMPTY;
import static com.comet.opik.api.filter.Operator.IS_NOT_EMPTY;
import static com.comet.opik.api.filter.Operator.NOT_EQUAL;
import static com.comet.opik.api.resources.utils.ClickHouseContainerUtils.DATABASE_NAME;
import static com.comet.opik.api.resources.utils.TestHttpClientUtils.FAKE_API_KEY_MESSAGE;
import static com.comet.opik.api.resources.utils.TestHttpClientUtils.NO_API_KEY_RESPONSE;
import static com.comet.opik.api.resources.utils.TestHttpClientUtils.UNAUTHORIZED_RESPONSE;
import static com.comet.opik.infrastructure.auth.RequestContext.SESSION_COOKIE;
import static com.comet.opik.infrastructure.auth.RequestContext.WORKSPACE_HEADER;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.matching;
import static com.github.tomakehurst.wiremock.client.WireMock.matchingJsonPath;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static java.util.Collections.singletonMap;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

@Slf4j
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@DisplayName("Project Metrics Resource Test")
@ExtendWith(DropwizardAppExtensionProvider.class)
class ProjectMetricsResourceTest {
    public static final String URL_TEMPLATE = "%s/v1/private/projects/%s/metrics";

    private static final String API_KEY = UUID.randomUUID().toString();
    private static final String USER = UUID.randomUUID().toString();
    private static final String WORKSPACE_ID = UUID.randomUUID().toString();
    private static final String WORKSPACE_NAME = RandomStringUtils.secure().nextAlphabetic(10);
    private static final Random RANDOM = new Random();

    private static final int TIME_BUCKET_4 = 4;
    private static final int TIME_BUCKET_3 = 3;
    private static final int TIME_BUCKET_1 = 1;

    private final RedisContainer redisContainer = RedisContainerUtils.newRedisContainer();
    private final GenericContainer<?> zookeeperContainer = ClickHouseContainerUtils.newZookeeperContainer();
    private final ClickHouseContainer clickHouseContainer = ClickHouseContainerUtils
            .newClickHouseContainer(zookeeperContainer);
    private final MySQLContainer mysql = MySQLContainerUtils.newMySQLContainer();
    private final WireMockUtils.WireMockRuntime wireMock;

    @RegisterApp
    private final TestDropwizardAppExtension app;

    {
        Startables.deepStart(redisContainer, clickHouseContainer, mysql, zookeeperContainer).join();

        wireMock = WireMockUtils.startWireMock();

        DatabaseAnalyticsFactory databaseAnalyticsFactory = ClickHouseContainerUtils
                .newDatabaseAnalyticsFactory(clickHouseContainer, DATABASE_NAME);

        MigrationUtils.runMysqlDbMigration(mysql);
        MigrationUtils.runClickhouseDbMigration(clickHouseContainer);

        var contextConfig = TestDropwizardAppExtensionUtils.AppContextConfig.builder()
                .jdbcUrl(mysql.getJdbcUrl())
                .databaseAnalyticsFactory(databaseAnalyticsFactory)
                .runtimeInfo(wireMock.runtimeInfo())
                .redisUrl(redisContainer.getRedisURI())
                // Seeds traces/spans with backdated ids for time-bucketed metrics; disable ingestion-window
                // validation so the historical data can be created.
                .customConfigs(List.of(
                        new CustomConfig("uuidValidation.enabled", "false")))
                .build();
        app = TestDropwizardAppExtensionUtils.newTestDropwizardAppExtension(contextConfig);
    }

    private final PodamFactory factory = PodamFactoryUtils.newPodamFactory();
    private static final IdGenerator testIdGenerator = TestIdGeneratorFactory.create();
    private IdGenerator idGenerator;

    private String baseURI;
    private ClientSupport client;
    private ProjectMetricsResourceClient projectMetricsResourceClient;
    private ProjectResourceClient projectResourceClient;
    private TraceResourceClient traceResourceClient;
    private SpanResourceClient spanResourceClient;
    private GuardrailsResourceClient guardrailsResourceClient;
    private GuardrailsGenerator guardrailsGenerator;
    private AnnotationQueuesResourceClient annotationQueuesResourceClient;

    @BeforeAll
    void setUpAll(ClientSupport client, IdGenerator idGenerator) {
        this.baseURI = TestUtils.getBaseUrl(client);
        this.client = client;
        this.projectMetricsResourceClient = new ProjectMetricsResourceClient(client, baseURI);
        this.projectResourceClient = new ProjectResourceClient(client, baseURI, factory);
        this.traceResourceClient = new TraceResourceClient(client, baseURI);
        this.spanResourceClient = new SpanResourceClient(client, baseURI);
        this.guardrailsResourceClient = new GuardrailsResourceClient(client, baseURI);
        this.guardrailsGenerator = new GuardrailsGenerator();
        this.annotationQueuesResourceClient = new AnnotationQueuesResourceClient(client, baseURI);

        ClientSupportUtils.config(client);

        mockTargetWorkspace();
        this.idGenerator = idGenerator;
    }

    private void mockTargetWorkspace() {
        AuthTestUtils.mockTargetWorkspace(wireMock.server(), API_KEY, WORKSPACE_NAME, WORKSPACE_ID, USER);
    }

    private void mockTargetWorkspace(String apiKey, String workspaceName, String workspaceId) {
        AuthTestUtils.mockTargetWorkspace(wireMock.server(), apiKey, workspaceName, workspaceId, USER);
    }

    @AfterAll
    void tearDownAll() {
        wireMock.server().stop();
    }

    @Nested
    @DisplayName("Api Key Authentication:")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class ApiKey {

        private final String fakeApikey = UUID.randomUUID().toString();

        // A PUBLIC project must not make its metrics readable without valid credentials.
        Stream<Arguments> credentialsWithProjectVisibility() {
            return Stream.of(
                    arguments(API_KEY, PRIVATE, true, null),
                    arguments(API_KEY, PUBLIC, true, null),
                    arguments("", PRIVATE, false, NO_API_KEY_RESPONSE),
                    arguments("", PUBLIC, false, NO_API_KEY_RESPONSE),
                    arguments(fakeApikey, PRIVATE, false, UNAUTHORIZED_RESPONSE),
                    arguments(fakeApikey, PUBLIC, false, UNAUTHORIZED_RESPONSE));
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

        @ParameterizedTest
        @MethodSource("credentialsWithProjectVisibility")
        @DisplayName("get project metrics: when api key is present, then return proper response")
        void getProjectMetrics__whenApiKeyIsPresent__thenReturnProperResponse(String apiKey,
                Visibility visibility, boolean expected, io.dropwizard.jersey.errors.ErrorMessage errorMessage) {
            mockTargetWorkspace();

            var projectId = projectResourceClient.createProject(
                    factory.manufacturePojo(Project.class).toBuilder().visibility(visibility).build(), API_KEY,
                    WORKSPACE_NAME);

            try (var actualResponse = client.target(URL_TEMPLATE.formatted(baseURI, projectId))
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, apiKey)
                    .accept(MediaType.APPLICATION_JSON_TYPE)
                    .header(WORKSPACE_HEADER, WORKSPACE_NAME)
                    .post(Entity.json(ProjectMetricRequest.builder()
                            .intervalStart(Instant.now().minus(1, ChronoUnit.HOURS))
                            .intervalEnd(Instant.now())
                            .metricType(MetricType.TRACE_COUNT)
                            .interval(TimeInterval.HOURLY).build()))) {

                if (expected) {
                    assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_OK);
                    var actualEntity = actualResponse.readEntity(ProjectMetricResponse.class);
                    assertThat(actualEntity.projectId()).isEqualTo(projectId);
                } else {
                    assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_UNAUTHORIZED);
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

        // A PUBLIC project must not make its metrics readable without valid credentials.
        Stream<Arguments> credentialsWithProjectVisibility() {
            return Stream.of(
                    arguments(sessionToken, PRIVATE, "OK_" + UUID.randomUUID(), true),
                    arguments(sessionToken, PUBLIC, "OK_" + UUID.randomUUID(), true),
                    arguments(fakeSessionToken, PRIVATE, UUID.randomUUID().toString(), false),
                    arguments(fakeSessionToken, PUBLIC, UUID.randomUUID().toString(), false));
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
        @MethodSource("credentialsWithProjectVisibility")
        @DisplayName("get project metrics: when session token is present, then return proper response")
        void getProjectMetrics__whenSessionTokenIsPresent__thenReturnProperResponse(String sessionToken,
                Visibility visibility,
                String workspaceName, boolean expected) {
            mockTargetWorkspace(API_KEY, workspaceName, WORKSPACE_ID);

            var projectId = projectResourceClient.createProject(
                    factory.manufacturePojo(Project.class).toBuilder().visibility(visibility).build(), API_KEY,
                    workspaceName);

            try (var actualResponse = client.target(URL_TEMPLATE.formatted(baseURI, projectId))
                    .request()
                    .cookie(SESSION_COOKIE, sessionToken)
                    .accept(MediaType.APPLICATION_JSON_TYPE)
                    .header(WORKSPACE_HEADER, workspaceName)
                    .post(Entity.json(ProjectMetricRequest.builder()
                            .intervalStart(Instant.now().minus(1, ChronoUnit.HOURS))
                            .intervalEnd(Instant.now())
                            .metricType(MetricType.TRACE_COUNT)
                            .interval(TimeInterval.HOURLY).build()))) {

                if (expected) {
                    assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_OK);
                    var actualEntity = actualResponse.readEntity(ProjectMetricResponse.class);
                    assertThat(actualEntity.projectId()).isEqualTo(projectId);
                } else {
                    assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_UNAUTHORIZED);
                    assertThat(actualResponse.readEntity(io.dropwizard.jersey.errors.ErrorMessage.class))
                            .isEqualTo(UNAUTHORIZED_RESPONSE);
                }
            }
        }
    }

    @Nested
    @DisplayName("Number of traces")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class NumberOfTracesTest {

        @ParameterizedTest
        @EnumSource(value = TimeInterval.class, names = "TOTAL", mode = EnumSource.Mode.EXCLUDE)
        void happyPath(TimeInterval interval) {
            // setup
            mockTargetWorkspace();

            Instant marker = getIntervalStart(interval);
            String projectName = RandomStringUtils.secure().nextAlphabetic(10);
            var projectId = projectResourceClient.createProject(projectName, API_KEY, WORKSPACE_NAME);

            // create traces in several buckets
            var expected = List.of(3, 2, 1);
            createTraces(projectName, subtract(marker, TIME_BUCKET_3, interval), expected.getFirst());
            // allow one empty hour
            createTraces(projectName, subtract(marker, TIME_BUCKET_1, interval), expected.get(1));
            createTraces(projectName, marker, expected.getLast());

            getMetricsAndAssert(projectId, ProjectMetricRequest.builder()
                    .metricType(MetricType.TRACE_COUNT)
                    .interval(interval)
                    .intervalStart(subtract(marker, TIME_BUCKET_4, interval))
                    .intervalEnd(getIntervalEnd(marker, interval))
                    .build(), marker, List.of(ProjectMetricsDAO.NAME_TRACES), Integer.class,
                    Map.of(ProjectMetricsDAO.NAME_TRACES, expected.getFirst()),
                    Map.of(ProjectMetricsDAO.NAME_TRACES, expected.get(1)),
                    Map.of(ProjectMetricsDAO.NAME_TRACES, expected.getLast()));
        }

        @ParameterizedTest
        @MethodSource
        void happyPathWithFilter(Function<Trace, TraceFilter> getFilter, List<Integer> expectedIndexes) {
            // setup
            mockTargetWorkspace();
            TimeInterval interval = TimeInterval.HOURLY;

            Instant marker = getIntervalStart(interval);
            String projectName = RandomStringUtils.secure().nextAlphabetic(10);
            var projectId = projectResourceClient.createProject(projectName, API_KEY, WORKSPACE_NAME);

            // create traces in several buckets
            var expected = List.of(3, 2, 1);
            var traces = createTraces(projectName, subtract(marker, TIME_BUCKET_3, interval), expected.getFirst());
            // allow one empty hour
            createTraces(projectName, subtract(marker, TIME_BUCKET_1, interval), expected.get(1));
            createTraces(projectName, marker, expected.getLast());

            // create feedback scores for the first bucket traces
            List<FeedbackScoreBatchItem> scores = getScoreBatchItems(traces);

            traceResourceClient.feedbackScores(scores, API_KEY, WORKSPACE_NAME);

            // create guardrails for the first trace
            var guardrail = guardrailsGenerator.generateGuardrailsForTrace(
                    traces.getFirst().id(), testIdGenerator.generateId(), projectName).getFirst().toBuilder()
                    .result(GuardrailResult.PASSED)
                    .build();

            guardrailsResourceClient.addBatch(List.of(guardrail), API_KEY, WORKSPACE_NAME);
            var expectedValues = Arrays.asList(1, 2, 3, 2, 1, null);

            getMetricsAndAssert(projectId, ProjectMetricRequest.builder()
                    .metricType(MetricType.TRACE_COUNT)
                    .interval(interval)
                    .intervalStart(subtract(marker, TIME_BUCKET_4, interval))
                    .intervalEnd(getIntervalEnd(marker, interval))
                    .traceFilters(List.of(getFilter.apply(traces.getFirst())))
                    .build(), marker, List.of(ProjectMetricsDAO.NAME_TRACES), Integer.class,
                    singletonMap(ProjectMetricsDAO.NAME_TRACES, expectedValues.get(expectedIndexes.get(0))),
                    singletonMap(ProjectMetricsDAO.NAME_TRACES, expectedValues.get(expectedIndexes.get(1))),
                    singletonMap(ProjectMetricsDAO.NAME_TRACES, expectedValues.get(expectedIndexes.get(2))));
        }

        Stream<Arguments> happyPathWithFilter() {
            return ProjectMetricsResourceTest.happyPathWithFilterArguments();
        }

        @ParameterizedTest
        @MethodSource
        void filterOnMetadataKeyStartingWithDigits(String key, Function<String, Object> metadataWithValue) {
            mockTargetWorkspace();
            TimeInterval interval = TimeInterval.HOURLY;
            Instant marker = getIntervalStart(interval);
            String projectName = RandomStringUtils.secure().nextAlphabetic(10);
            var projectId = projectResourceClient.createProject(projectName, API_KEY, WORKSPACE_NAME);

            var value = RandomStringUtils.secure().nextAlphanumeric(10);
            var matchingTrace = factory.manufacturePojo(Trace.class).toBuilder()
                    .id(idGenerator.generateId(marker))
                    .projectName(projectName)
                    .startTime(marker)
                    .metadata(JsonUtils.valueToTree(metadataWithValue.apply(value)))
                    .build();
            var otherTrace = factory.manufacturePojo(Trace.class).toBuilder()
                    .id(idGenerator.generateId(marker.plusSeconds(1)))
                    .projectName(projectName)
                    .startTime(marker.plusSeconds(1))
                    .metadata(JsonUtils.valueToTree(metadataWithValue.apply("other-" + value)))
                    .build();
            traceResourceClient.batchCreateTraces(List.of(matchingTrace, otherTrace), API_KEY, WORKSPACE_NAME);

            getMetricsAndAssert(projectId, ProjectMetricRequest.builder()
                    .metricType(MetricType.TRACE_COUNT)
                    .interval(interval)
                    .intervalStart(subtract(marker, TIME_BUCKET_4, interval))
                    .intervalEnd(getIntervalEnd(marker, interval))
                    .traceFilters(List.of(TraceFilter.builder()
                            .field(TraceField.METADATA)
                            .operator(EQUAL)
                            .key(key)
                            .value(value)
                            .build()))
                    .build(), marker, List.of(ProjectMetricsDAO.NAME_TRACES), Integer.class,
                    null, null, Map.of(ProjectMetricsDAO.NAME_TRACES, 1));
        }

        Stream<Arguments> filterOnMetadataKeyStartingWithDigits() {
            return Stream.of(
                    Arguments.of("1e5", (Function<String, Object>) value -> Map.of("1e5", value)),
                    Arguments.of("0EGy", (Function<String, Object>) value -> Map.of("0EGy", value)),
                    Arguments.of("parent.1_000",
                            (Function<String, Object>) value -> Map.of("parent", Map.of("1_000", value))));
        }

        @ParameterizedTest
        @MethodSource
        void invalidParameters(Entity request, String expectedErr) {
            // setup
            mockTargetWorkspace();

            // SUT
            try (var response = client.target(URL_TEMPLATE.formatted(baseURI, UUID.randomUUID()))
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, API_KEY)
                    .header(WORKSPACE_HEADER, WORKSPACE_NAME)
                    .post(request)) {

                // assertions
                assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_BAD_REQUEST);
                assertThat(response.hasEntity()).isTrue();

                var actualError = response.readEntity(io.dropwizard.jersey.errors.ErrorMessage.class);

                assertThat(actualError.getMessage()).isEqualTo(expectedErr);
            }
        }

        public static Stream<Arguments> invalidParameters() {
            Instant now = Instant.now();
            var validReq = ProjectMetricRequest.builder()
                    .intervalStart(now.minus(1, ChronoUnit.HOURS))
                    .intervalEnd(now)
                    .metricType(MetricType.TRACE_COUNT)
                    .interval(TimeInterval.HOURLY).build();

            return Stream.of(
                    arguments(named("start later than end", Entity.json(validReq.toBuilder()
                            .intervalEnd(now.minus(2, ChronoUnit.HOURS))
                            .build())), ProjectMetricsService.ERR_START_BEFORE_END),
                    arguments(named("start equal to end", Entity.json(validReq.toBuilder()
                            .intervalStart(now)
                            .intervalEnd(now)
                            .build())), ProjectMetricsService.ERR_START_BEFORE_END));
        }

        @Test
        void invalidMetricType() {
            // setup
            mockTargetWorkspace();

            // SUT
            Instant now = Instant.now();
            var request = Entity.entity(JsonUtils.writeValueAsString(ProjectMetricRequest.builder()
                    .intervalStart(now.minus(1, ChronoUnit.HOURS))
                    .intervalEnd(now)
                    .metricType(MetricType.TRACE_COUNT)
                    .interval(TimeInterval.HOURLY).build().toBuilder()
                    .metricType(MetricType.DURATION)
                    .build())
                    .replace(MetricType.DURATION.toString(), "non-existing-metric"),
                    ContentType.APPLICATION_JSON.toString());
            try (var response = client.target(URL_TEMPLATE.formatted(baseURI, UUID.randomUUID()))
                    .request()
                    .header(HttpHeaders.AUTHORIZATION, API_KEY)
                    .header(WORKSPACE_HEADER, WORKSPACE_NAME)
                    .post(request)) {

                // assertions
                assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_BAD_REQUEST);
                assertThat(response.hasEntity()).isTrue();

                var actualError = response.readEntity(io.dropwizard.jersey.errors.ErrorMessage.class);

                assertThat(actualError.getMessage()).startsWith(
                        "Unable to process JSON. Cannot deserialize value of type `com.comet.opik.api.metrics.MetricType` from String \"non-existing-metric\"");
            }
        }

        @ParameterizedTest
        @EnumSource(value = TimeInterval.class, names = "TOTAL", mode = EnumSource.Mode.EXCLUDE)
        void emptyData(TimeInterval interval) {
            // setup
            mockTargetWorkspace();

            Instant marker = getIntervalStart(interval);
            String projectName = RandomStringUtils.secure().nextAlphabetic(10);
            var projectId = projectResourceClient.createProject(projectName, API_KEY, WORKSPACE_NAME);

            Map<String, Integer> emptyTraces = singletonMap(ProjectMetricsDAO.NAME_TRACES, null);

            getMetricsAndAssert(projectId, ProjectMetricRequest.builder()
                    .metricType(MetricType.TRACE_COUNT)
                    .interval(interval)
                    .intervalStart(subtract(marker, TIME_BUCKET_4, interval))
                    .intervalEnd(getIntervalEnd(marker, interval))
                    .build(), marker, List.of(ProjectMetricsDAO.NAME_TRACES), Integer.class, emptyTraces,
                    emptyTraces, emptyTraces);
        }

        private List<Trace> createTraces(String projectName, Instant marker, int count) {
            List<Trace> traces = IntStream.range(0, count)
                    .mapToObj(i -> {
                        Instant traceStartTime = marker.plus(i, ChronoUnit.SECONDS);
                        return factory.manufacturePojo(Trace.class).toBuilder()
                                .id(idGenerator.generateId(traceStartTime))
                                .projectName(projectName)
                                .startTime(traceStartTime)
                                .build();
                    })
                    .toList();
            traceResourceClient.batchCreateTraces(traces, API_KEY, WORKSPACE_NAME);

            return traces;
        }
    }

    private static List<FeedbackScoreBatchItem> getScoreBatchItems(List<Trace> traces) {
        return traces.stream()
                .flatMap(trace -> trace.feedbackScores()
                        .stream()
                        .map(score -> mapFeedbackScore(score, trace)))
                .toList();
    }

    @Nested
    @DisplayName("Feedback scores")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class FeedbackScoresTest {

        @ParameterizedTest
        @EnumSource(value = TimeInterval.class, names = "TOTAL", mode = EnumSource.Mode.EXCLUDE)
        void happyPath(TimeInterval interval) {
            // setup
            mockTargetWorkspace();

            Instant marker = getIntervalStart(interval);
            String projectName = RandomStringUtils.secure().nextAlphabetic(10);
            var projectId = projectResourceClient.createProject(projectName, API_KEY, WORKSPACE_NAME);
            List<String> names = PodamFactoryUtils.manufacturePojoList(factory, String.class);

            var scoresMinus3 = createFeedbackScores(projectName, subtract(marker, TIME_BUCKET_3, interval), names);
            var scoresMinus1 = createFeedbackScores(projectName, subtract(marker, TIME_BUCKET_1, interval), names);
            var scores = createFeedbackScores(projectName, marker, names);

            getMetricsAndAssert(projectId, ProjectMetricRequest.builder()
                    .metricType(MetricType.FEEDBACK_SCORES)
                    .interval(interval)
                    .intervalStart(subtract(marker, TIME_BUCKET_4, interval))
                    .intervalEnd(getIntervalEnd(marker, interval))
                    .build(), marker, names, BigDecimal.class, scoresMinus3, scoresMinus1, scores);
        }

        @ParameterizedTest
        @MethodSource
        void happyPathWithFilter(Function<Trace, TraceFilter> getFilter, List<Integer> expectedIndexes) {
            // setup
            mockTargetWorkspace();
            TimeInterval interval = TimeInterval.HOURLY;

            Instant marker = getIntervalStart(interval);
            String projectName = RandomStringUtils.secure().nextAlphabetic(10);
            var projectId = projectResourceClient.createProject(projectName, API_KEY, WORKSPACE_NAME);
            List<String> names = PodamFactoryUtils.manufacturePojoList(factory, String.class);
            Instant traceStartTime = subtract(marker, TIME_BUCKET_3, interval).plus(6, ChronoUnit.SECONDS);
            final Trace traceForFilterInit = factory.manufacturePojo(Trace.class).toBuilder()
                    .projectName(projectName)
                    .startTime(traceStartTime)
                    .id(idGenerator.generateId(traceStartTime))
                    .build();

            Tuple4<List<FeedbackScoreBatchItem>, List<FeedbackScoreBatchItem>, List<FeedbackScoreBatchItem>, List<FeedbackScoreBatchItem>> pair = Mono
                    .zip(
                            Mono.fromCallable(() -> createFeedbackScores(projectName,
                                    subtract(marker, TIME_BUCKET_3, interval), names, 1, traceForFilterInit)),
                            Mono.fromCallable(() -> createFeedbackScores(projectName,
                                    subtract(marker, TIME_BUCKET_3, interval), names, 5, null)),
                            Mono.fromCallable(() -> createFeedbackScores(projectName,
                                    subtract(marker, TIME_BUCKET_1, interval), names, 5, null)),
                            Mono.fromCallable(() -> createFeedbackScores(projectName, marker, names, 5, null)))
                    .block();

            var scoresMinus3ForFilter = pair.getT1();
            var scoresMinus3 = pair.getT2();
            var scoresMinus1 = pair.getT3();
            var scores = pair.getT4();

            final Trace traceForFilter = traceForFilterInit.toBuilder()
                    .feedbackScores(feedbackScoresMapper(scoresMinus3ForFilter))
                    .build();

            var filteredScoresMinus3Map = aggregateFeedbackScores(scoresMinus3ForFilter);
            var scoresExcludingFilteredMinus3Map = aggregateFeedbackScores(scoresMinus3);
            var totalScoresMinus3Map = aggregateFeedbackScores(
                    Stream.concat(scoresMinus3ForFilter.stream(), scoresMinus3.stream()).toList());
            var scoresMinus1Map = aggregateFeedbackScores(scoresMinus1);
            var scoresMap = aggregateFeedbackScores(scores);

            var expectedValues = Arrays.asList(filteredScoresMinus3Map, scoresExcludingFilteredMinus3Map,
                    totalScoresMinus3Map, scoresMinus1Map,
                    scoresMap, null);

            // create guardrails for the first trace
            var guardrail = guardrailsGenerator.generateGuardrailsForTrace(
                    traceForFilter.id(), testIdGenerator.generateId(), projectName).getFirst().toBuilder()
                    .result(GuardrailResult.PASSED)
                    .build();

            guardrailsResourceClient.addBatch(List.of(guardrail), API_KEY, WORKSPACE_NAME);

            var filter = getFilter.apply(traceForFilter);
            if (filter.field() == TraceField.FEEDBACK_SCORES && filter.operator() == IS_EMPTY) {

                filter = filter.toBuilder()
                        .key("NonExistingScore")
                        .build();

                expectedIndexes = List.of(2, 3, 4);
            }

            getMetricsAndAssert(projectId, ProjectMetricRequest.builder()
                    .metricType(MetricType.FEEDBACK_SCORES)
                    .interval(interval)
                    .intervalStart(subtract(marker, TIME_BUCKET_4, interval))
                    .intervalEnd(getIntervalEnd(marker, interval))
                    .traceFilters(List.of(filter))
                    .build(), marker, names, BigDecimal.class, expectedValues.get(expectedIndexes.get(0)),
                    expectedValues.get(expectedIndexes.get(1)), expectedValues.get(expectedIndexes.get(2)));
        }

        Stream<Arguments> happyPathWithFilter() {
            return ProjectMetricsResourceTest.happyPathWithFilterArguments();
        }

        @ParameterizedTest
        @EnumSource(value = TimeInterval.class, names = "TOTAL", mode = EnumSource.Mode.EXCLUDE)
        void emptyData(TimeInterval interval) {
            // setup
            mockTargetWorkspace();

            Instant marker = getIntervalStart(interval);
            String projectName = RandomStringUtils.secure().nextAlphabetic(10);
            var projectId = projectResourceClient.createProject(projectName, API_KEY, WORKSPACE_NAME);
            Map<String, BigDecimal> empty = singletonMap("", null);

            getMetricsAndAssert(projectId, ProjectMetricRequest.builder()
                    .metricType(MetricType.FEEDBACK_SCORES)
                    .interval(interval)
                    .intervalStart(subtract(marker, TIME_BUCKET_4, interval))
                    .intervalEnd(getIntervalEnd(marker, interval))
                    .build(), marker, List.of(""), BigDecimal.class, empty, empty, empty);
        }

        private Map<String, BigDecimal> createFeedbackScores(
                String projectName, Instant marker, List<String> scoreNames) {
            return aggregateFeedbackScores(createFeedbackScores(projectName, marker, scoreNames, 5, null));
        }

        private List<FeedbackScoreBatchItem> createFeedbackScores(
                String projectName, Instant marker, List<String> scoreNames, int tracesCount, Trace traceForFilter) {
            return IntStream.range(0, tracesCount)
                    .mapToObj(i -> {
                        // create a trace
                        Instant traceStartTime = marker.plus(i, ChronoUnit.SECONDS);
                        Trace trace = traceForFilter != null
                                ? traceForFilter
                                : factory.manufacturePojo(Trace.class).toBuilder()
                                        .projectName(projectName)
                                        .startTime(traceStartTime)
                                        .id(idGenerator.generateId(traceStartTime))
                                        .build();

                        traceResourceClient.createTrace(trace, API_KEY, WORKSPACE_NAME);

                        // create several feedback scores for that trace
                        List<FeedbackScoreBatchItem> scores = scoreNames.stream()
                                .map(name -> factory.manufacturePojo(FeedbackScoreBatchItem.class).toBuilder()
                                        .name(name)
                                        .projectName(projectName)
                                        .id(trace.id())
                                        .build())
                                .collect(Collectors.toList());

                        traceResourceClient.feedbackScores(scores, API_KEY, WORKSPACE_NAME);

                        return scores;
                    }).flatMap(List::stream)
                    .toList();
        }

        private Map<String, BigDecimal> aggregateFeedbackScores(List<FeedbackScoreBatchItem> scores) {
            return scores.stream()
                    .collect(Collectors.groupingBy(FeedbackScoreItem::name))
                    .entrySet().stream()
                    .collect(Collectors.toMap(
                            Map.Entry::getKey,
                            e -> calcAverage(e.getValue().stream().map(FeedbackScoreItem::value)
                                    .toList())));
        }
    }

    @Nested
    @DisplayName("Thread feedback scores")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class ThreadFeedbackScoresTest {

        @ParameterizedTest
        @EnumSource(value = TimeInterval.class, names = "TOTAL", mode = EnumSource.Mode.EXCLUDE)
        void happyPath(TimeInterval interval) {
            // setup
            mockTargetWorkspace();

            Instant marker = getIntervalStart(interval);
            String projectName = RandomStringUtils.secure().nextAlphabetic(10);
            var projectId = projectResourceClient.createProject(projectName, API_KEY, WORKSPACE_NAME);
            List<String> names = PodamFactoryUtils.manufacturePojoList(factory, String.class);

            var scoresMinus3 = createThreadFeedbackScores(projectName, subtract(marker, TIME_BUCKET_3, interval),
                    names);
            var scoresMinus1 = createThreadFeedbackScores(projectName, subtract(marker, TIME_BUCKET_1, interval),
                    names);
            var scores = createThreadFeedbackScores(projectName, marker, names);

            getMetricsAndAssert(projectId, ProjectMetricRequest.builder()
                    .metricType(MetricType.THREAD_FEEDBACK_SCORES)
                    .interval(interval)
                    .intervalStart(subtract(marker, TIME_BUCKET_4, interval))
                    .intervalEnd(getIntervalEnd(marker, interval))
                    .build(), marker, names, BigDecimal.class, scoresMinus3, scoresMinus1, scores);
        }

        @ParameterizedTest
        @MethodSource
        @Disabled
        void happyPathWithFilter(Function<TraceThread, TraceThreadFilter> getFilter, List<Integer> expectedIndexes) {
            // setup
            mockTargetWorkspace();
            TimeInterval interval = TimeInterval.HOURLY;

            Instant marker = getIntervalStart(interval);
            String projectName = RandomStringUtils.secure().nextAlphabetic(10);
            var projectId = projectResourceClient.createProject(projectName, API_KEY, WORKSPACE_NAME);

            List<String> names = PodamFactoryUtils.manufacturePojoList(factory, String.class);

            var threadsWithScoresMinus3 = createThreadWithFeedbackScores(projectName,
                    subtract(marker, TIME_BUCKET_3, interval),
                    names);
            var threadForFilterId = threadsWithScoresMinus3.getLeft().getFirst();

            var filteredScoresMinus3 = aggregateFeedbackScores(List.of(threadsWithScoresMinus3.getRight().getFirst()));
            var restScoresMinus3 = aggregateFeedbackScores(
                    threadsWithScoresMinus3.getRight().subList(1, threadsWithScoresMinus3.getRight().size()));

            var scoresMinus1 = createThreadFeedbackScores(projectName, subtract(marker, TIME_BUCKET_1, interval),
                    names);
            var scores = createThreadFeedbackScores(projectName, marker, names);

            Map<String, BigDecimal> empty = singletonMap("", null);

            var expectedValues = new ArrayList<>(
                    List.of(filteredScoresMinus3, restScoresMinus3, scoresMinus1, scores, empty));

            var createdThread = traceResourceClient.getTraceThread(threadForFilterId, projectId, API_KEY,
                    WORKSPACE_NAME);

            assertThat(createdThread.feedbackScores().size()).isEqualTo(5);

            Instant traceStartTime = subtract(marker, TIME_BUCKET_3, interval).plus(40, ChronoUnit.SECONDS);
            // create one more trace for a thread to have some data for filtering
            Trace trace = factory.manufacturePojo(Trace.class).toBuilder()
                    .projectName(projectName)
                    .threadId(threadForFilterId)
                    .startTime(traceStartTime)
                    .id(idGenerator.generateId(traceStartTime))
                    .build();

            traceResourceClient.createTrace(trace, API_KEY, WORKSPACE_NAME);

            // Add tags to the thread
            var update = factory.manufacturePojo(TraceThreadUpdate.class);
            traceResourceClient.updateThread(update, createdThread.threadModelId(), API_KEY, WORKSPACE_NAME, 204);

            // get one more time, to have actual data for lastUpdatedAt
            var updatedThread = traceResourceClient.getTraceThread(threadForFilterId, projectId, API_KEY,
                    WORKSPACE_NAME);

            boolean allEmpty = expectedIndexes.stream().allMatch(i -> i == expectedValues.size() - 1);

            var filter = getFilter.apply(updatedThread);
            if (filter.field() == TraceThreadField.FEEDBACK_SCORES && filter.operator() == IS_EMPTY) {

                filter = filter.toBuilder()
                        .key("NonExistingScore")
                        .build();

                expectedValues.add(1, aggregateFeedbackScores(threadsWithScoresMinus3.getRight()));

                return;
            }

            getMetricsAndAssert(projectId, ProjectMetricRequest.builder()
                    .metricType(MetricType.THREAD_FEEDBACK_SCORES)
                    .interval(interval)
                    .intervalStart(subtract(marker, TIME_BUCKET_4, interval))
                    .intervalEnd(getIntervalEnd(marker, interval))
                    .threadFilters(List.of(filter))
                    .build(), marker, allEmpty ? List.of("") : names, BigDecimal.class,
                    expectedValues.get(expectedIndexes.get(0)),
                    expectedValues.get(expectedIndexes.get(1)),
                    expectedValues.get(expectedIndexes.get(2)));
        }

        Stream<Arguments> happyPathWithFilter() {
            return ProjectMetricsResourceTest.threadHappyPathWithFilterArguments();
        }

        @ParameterizedTest
        @EnumSource(value = TimeInterval.class, names = "TOTAL", mode = EnumSource.Mode.EXCLUDE)
        void emptyData(TimeInterval interval) {
            // setup
            mockTargetWorkspace();

            Instant marker = getIntervalStart(interval);
            String projectName = RandomStringUtils.secure().nextAlphabetic(10);
            var projectId = projectResourceClient.createProject(projectName, API_KEY, WORKSPACE_NAME);
            Map<String, BigDecimal> empty = singletonMap("", null);

            getMetricsAndAssert(projectId, ProjectMetricRequest.builder()
                    .metricType(MetricType.THREAD_FEEDBACK_SCORES)
                    .interval(interval)
                    .intervalStart(subtract(marker, TIME_BUCKET_4, interval))
                    .intervalEnd(getIntervalEnd(marker, interval))
                    .build(), marker, List.of(""), BigDecimal.class, empty, empty, empty);
        }

        private Map<String, BigDecimal> createThreadFeedbackScores(
                String projectName, Instant marker, List<String> scoreNames) {
            var threadsWithScores = createThreadWithFeedbackScores(projectName, marker, scoreNames);

            return aggregateFeedbackScores(threadsWithScores.getRight());
        }

        private Map<String, BigDecimal> aggregateFeedbackScores(
                List<List<FeedbackScoreBatchItemThread>> scores) {
            return scores.stream()
                    .flatMap(List::stream)
                    .collect(Collectors.groupingBy(FeedbackScoreItem::name))
                    .entrySet().stream()
                    .collect(Collectors.toMap(
                            Map.Entry::getKey,
                            e -> calcAverage(e.getValue().stream().map(FeedbackScoreItem::value)
                                    .toList())));
        }

        private Pair<List<String>, List<List<FeedbackScoreBatchItemThread>>> createThreadWithFeedbackScores(
                String projectName, Instant marker, List<String> scoreNames) {

            List<String> threadIds = IntStream.range(0, 3).mapToObj(i -> UUID.randomUUID().toString()).toList();

            var score = IntStream.range(0, threadIds.size())
                    .mapToObj(i -> {
                        String threadId = threadIds.get(i);

                        // create a trace in the thread to ensure the thread exists
                        Instant traceStartTime = marker.plus(i, ChronoUnit.SECONDS);
                        Trace trace = factory.manufacturePojo(Trace.class).toBuilder()
                                .projectName(projectName)
                                .threadId(threadId)
                                .startTime(traceStartTime)
                                .id(idGenerator.generateId(traceStartTime))
                                .build();

                        traceResourceClient.createTrace(trace, API_KEY, WORKSPACE_NAME);

                        // close the thread
                        traceResourceClient.closeTraceThread(threadId, null, projectName, API_KEY,
                                WORKSPACE_NAME);

                        // create several feedback scores for that thread
                        List<FeedbackScoreBatchItemThread> scores = scoreNames.stream()
                                .map(name -> factory.manufacturePojo(FeedbackScoreBatchItemThread.class)
                                        .toBuilder()
                                        .name(name)
                                        .projectName(projectName)
                                        .threadId(threadId)
                                        .build())
                                .collect(Collectors.toList());

                        traceResourceClient.threadFeedbackScores(scores, API_KEY, WORKSPACE_NAME);

                        return scores;
                    }).toList();

            return Pair.of(threadIds, score);
        }
    }

    @Nested
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class ZeroFeedbackScoresTest {

        Stream<Arguments> whenAverageIsZero_thenOnlyBucketsWithoutScoresAreNull() {
            Map<MetricType, ScoreCreator> creators = Map.of(
                    MetricType.FEEDBACK_SCORES, this::createScoredTrace,
                    MetricType.SPAN_FEEDBACK_SCORES, this::createScoredSpan,
                    MetricType.THREAD_FEEDBACK_SCORES, this::createScoredThread);

            return creators.entrySet().stream()
                    .flatMap(entry -> Stream.of(TimeInterval.HOURLY, TimeInterval.DAILY, TimeInterval.WEEKLY)
                            .map(interval -> arguments(entry.getKey(), interval, entry.getValue())));
        }

        @ParameterizedTest(name = "{0} {1}")
        @MethodSource
        void whenAverageIsZero_thenOnlyBucketsWithoutScoresAreNull(MetricType metricType, TimeInterval interval,
                ScoreCreator scoreCreator) {
            mockTargetWorkspace();

            Instant marker = getIntervalStart(interval);
            String projectName = RandomStringUtils.secure().nextAlphabetic(10);
            var projectId = projectResourceClient.createProject(projectName, API_KEY, WORKSPACE_NAME);
            String name = RandomStringUtils.secure().nextAlphabetic(10);
            BigDecimal score = BigDecimal.valueOf(0.5);

            scoreCreator.create(projectName, subtract(marker, TIME_BUCKET_3, interval), name, BigDecimal.ZERO);
            scoreCreator.create(projectName, marker, name, score);

            getMetricsAndAssert(projectId, ProjectMetricRequest.builder()
                    .metricType(metricType)
                    .interval(interval)
                    .intervalStart(subtract(marker, TIME_BUCKET_4, interval))
                    .intervalEnd(Instant.now())
                    .build(), marker, List.of(name), BigDecimal.class, Map.of(name, BigDecimal.ZERO), null,
                    Map.of(name, score));
        }

        private void createScoredTrace(String projectName, Instant startTime, String name, BigDecimal value) {
            var trace = createTrace(projectName, startTime);

            var score = factory.manufacturePojo(FeedbackScoreBatchItem.class).toBuilder()
                    .id(trace.id())
                    .projectName(projectName)
                    .name(name)
                    .value(value)
                    .build();
            traceResourceClient.feedbackScores(List.of(score), API_KEY, WORKSPACE_NAME);
        }

        private void createScoredSpan(String projectName, Instant startTime, String name, BigDecimal value) {
            var span = factory.manufacturePojo(Span.class).toBuilder()
                    .id(idGenerator.generateId(startTime))
                    .projectName(projectName)
                    .startTime(startTime)
                    .build();
            spanResourceClient.createSpan(span, API_KEY, WORKSPACE_NAME);

            var score = factory.manufacturePojo(FeedbackScoreBatchItem.class).toBuilder()
                    .id(span.id())
                    .projectName(projectName)
                    .name(name)
                    .value(value)
                    .build();
            spanResourceClient.feedbackScores(List.of(score), API_KEY, WORKSPACE_NAME);
        }

        private void createScoredThread(String projectName, Instant startTime, String name, BigDecimal value) {
            var threadId = createTrace(projectName, startTime).threadId();
            traceResourceClient.closeTraceThread(threadId, null, projectName, API_KEY, WORKSPACE_NAME);

            var score = factory.manufacturePojo(FeedbackScoreBatchItemThread.class).toBuilder()
                    .threadId(threadId)
                    .projectName(projectName)
                    .name(name)
                    .value(value)
                    .build();
            traceResourceClient.threadFeedbackScores(List.of(score), API_KEY, WORKSPACE_NAME);
        }

        private Trace createTrace(String projectName, Instant startTime) {
            var trace = factory.manufacturePojo(Trace.class).toBuilder()
                    .id(idGenerator.generateId(startTime))
                    .projectName(projectName)
                    .threadId(UUID.randomUUID().toString())
                    .startTime(startTime)
                    .build();
            traceResourceClient.createTrace(trace, API_KEY, WORKSPACE_NAME);
            return trace;
        }

        @FunctionalInterface
        private interface ScoreCreator {
            void create(String projectName, Instant startTime, String name, BigDecimal value);
        }
    }

    @Nested
    @DisplayName("Token usage")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class TokenUsageTest {

        @ParameterizedTest
        @EnumSource(value = TimeInterval.class, names = "TOTAL", mode = EnumSource.Mode.EXCLUDE)
        void happyPath(TimeInterval interval) {
            // setup
            mockTargetWorkspace();

            Instant marker = getIntervalStart(interval);
            String projectName = RandomStringUtils.secure().nextAlphabetic(10);
            var projectId = projectResourceClient.createProject(projectName, API_KEY, WORKSPACE_NAME);
            List<String> names = PodamFactoryUtils.manufacturePojoList(factory, String.class);

            var usageMinus3 = createSpans(projectName, subtract(marker, TIME_BUCKET_3, interval), names);
            var usageMinus1 = createSpans(projectName, subtract(marker, TIME_BUCKET_1, interval), names);
            var usage = createSpans(projectName, marker, names);

            getMetricsAndAssert(projectId, ProjectMetricRequest.builder()
                    .metricType(MetricType.TOKEN_USAGE)
                    .interval(interval)
                    .intervalStart(subtract(marker, TIME_BUCKET_4, interval))
                    .intervalEnd(getIntervalEnd(marker, interval))
                    .build(), marker, names, Long.class, usageMinus3, usageMinus1, usage);
        }

        @ParameterizedTest
        @EnumSource(value = TimeInterval.class, names = "TOTAL", mode = EnumSource.Mode.EXCLUDE)
        @DisplayName("interval_end is optional - filters token usage from interval_start onwards")
        void whenIntervalEndOmitted_thenFilterTokenUsageFromIntervalStart(TimeInterval interval) {
            // setup
            mockTargetWorkspace();
            Instant marker = getIntervalStart(interval);
            String projectName = RandomStringUtils.secure().nextAlphabetic(10);
            var projectId = projectResourceClient.createProject(projectName, API_KEY, WORKSPACE_NAME);
            List<String> names = PodamFactoryUtils.manufacturePojoList(factory, String.class);

            var usageMinus3 = createSpans(projectName, subtract(marker, TIME_BUCKET_3, interval), names);
            var usageMinus1 = createSpans(projectName, subtract(marker, TIME_BUCKET_1, interval), names);
            var usage = createSpans(projectName, marker, names);

            // SUT - omit interval_end
            var request = ProjectMetricRequest.builder()
                    .metricType(MetricType.TOKEN_USAGE)
                    .interval(interval)
                    .intervalStart(subtract(marker, TIME_BUCKET_4, interval))
                    .build();

            var response = projectMetricsResourceClient.getProjectMetrics(projectId, request, Long.class, API_KEY,
                    WORKSPACE_NAME);

            // Verify response contains all metric names
            assertThat(response.results()).hasSizeGreaterThanOrEqualTo(names.size());
            // With interval_end defaulting to Instant.now(), WITH FILL is applied, so all time buckets are returned
            response.results().forEach(result -> {
                assertThat(result.data()).hasSizeGreaterThanOrEqualTo(3);
                // Verify that empty buckets have value=0 for count metrics
                result.data().forEach(dataPoint -> {
                    assertThat(dataPoint.value()).isNotNull();
                });
            });
        }

        @ParameterizedTest
        @MethodSource
        void happyPathWithFilter(Function<Trace, TraceFilter> getFilter, List<Integer> expectedIndexes) {
            // setup
            mockTargetWorkspace();
            TimeInterval interval = TimeInterval.HOURLY;

            Instant marker = getIntervalStart(interval);
            String projectName = RandomStringUtils.secure().nextAlphabetic(10);
            var projectId = projectResourceClient.createProject(projectName, API_KEY, WORKSPACE_NAME);
            List<String> names = PodamFactoryUtils.manufacturePojoList(factory, String.class);

            var tracesWithSpans = createTracesWithSpans(projectName, subtract(marker, TIME_BUCKET_3, interval), names,
                    6);
            var traceForFilter = tracesWithSpans.getLeft().getFirst();
            var filteredUsageMinus3 = aggregateSpansUsage(
                    tracesWithSpans.getRight().stream().filter(span -> span.traceId() == traceForFilter.id()).toList());
            var usageMinus3 = aggregateSpansUsage(
                    tracesWithSpans.getRight().stream().filter(span -> span.traceId() != traceForFilter.id()).toList());
            var usageMinus3Total = aggregateSpansUsage(tracesWithSpans.getRight());

            var usageMinus1 = createSpans(projectName, subtract(marker, TIME_BUCKET_1, interval), names);
            var usage = createSpans(projectName, marker, names);

            var expectedValues = Arrays.asList(filteredUsageMinus3, usageMinus3, usageMinus3Total, usageMinus1, usage,
                    null);

            // create feedback scores for the first trace
            List<FeedbackScoreBatchItem> scores = getScoreBatchItems(tracesWithSpans);

            traceResourceClient.feedbackScores(scores, API_KEY, WORKSPACE_NAME);

            // create guardrails for the first trace
            var guardrail = guardrailsGenerator.generateGuardrailsForTrace(
                    traceForFilter.id(), testIdGenerator.generateId(), projectName).getFirst().toBuilder()
                    .result(GuardrailResult.PASSED)
                    .build();

            guardrailsResourceClient.addBatch(List.of(guardrail), API_KEY, WORKSPACE_NAME);

            getMetricsAndAssert(projectId, ProjectMetricRequest.builder()
                    .metricType(MetricType.TOKEN_USAGE)
                    .interval(interval)
                    .intervalStart(subtract(marker, TIME_BUCKET_4, interval))
                    .intervalEnd(getIntervalEnd(marker, interval))
                    .traceFilters(List.of(getFilter.apply(traceForFilter)))
                    .build(), marker, names, Long.class, expectedValues.get(expectedIndexes.get(0)),
                    expectedValues.get(expectedIndexes.get(1)),
                    expectedValues.get(expectedIndexes.get(2)));
        }

        Stream<Arguments> happyPathWithFilter() {
            return ProjectMetricsResourceTest.happyPathWithFilterArguments();
        }

        @ParameterizedTest
        @EnumSource(value = TimeInterval.class, names = "TOTAL", mode = EnumSource.Mode.EXCLUDE)
        void emptyData(TimeInterval interval) {
            // setup
            mockTargetWorkspace();

            Instant marker = getIntervalStart(interval);
            String projectName = RandomStringUtils.secure().nextAlphabetic(10);
            var projectId = projectResourceClient.createProject(projectName, API_KEY, WORKSPACE_NAME);

            getAndAssertEmpty(projectId, interval, marker);
        }

        @ParameterizedTest
        @EmptySource
        @NullSource
        void emptyUsage(List<String> names) {
            TimeInterval interval = TimeInterval.HOURLY;
            // setup
            mockTargetWorkspace();

            Instant marker = getIntervalStart(interval);
            String projectName = RandomStringUtils.secure().nextAlphabetic(10);
            var projectId = projectResourceClient.createProject(projectName, API_KEY, WORKSPACE_NAME);

            createSpans(projectName, subtract(marker, TIME_BUCKET_3, interval), names);
            createSpans(projectName, subtract(marker, TIME_BUCKET_1, interval), names);
            createSpans(projectName, marker, names);

            getAndAssertEmpty(projectId, interval, marker);
        }

        private Map<String, Long> createSpans(
                String projectName, Instant marker, List<String> usageNames) {
            return aggregateSpansUsage(createTracesWithSpans(
                    projectName, marker, usageNames, 5).getRight());
        }

        private Pair<List<Trace>, List<Span>> createTracesWithSpans(
                String projectName, Instant marker, List<String> usageNames, int tracesCount) {
            List<Trace> traces = IntStream.range(0, tracesCount)
                    .mapToObj(i -> {
                        Instant traceStartTime = marker.plus(i, ChronoUnit.SECONDS);
                        return factory.manufacturePojo(Trace.class).toBuilder()
                                .id(idGenerator.generateId(traceStartTime))
                                .projectName(projectName)
                                .startTime(traceStartTime)
                                .build();
                    })
                    .toList();
            traceResourceClient.batchCreateTraces(traces, API_KEY, WORKSPACE_NAME);

            List<Span> spans = traces.stream()
                    .map(trace -> factory.manufacturePojo(Span.class).toBuilder()
                            .id(idGenerator.generateId(trace.startTime()))
                            .projectName(projectName)
                            .traceId(trace.id())
                            .usage(usageNames == null
                                    ? null
                                    : usageNames.stream().collect(
                                            Collectors.toMap(name -> name, n -> Math.abs(RANDOM.nextInt()))))
                            .build())
                    .toList();

            spanResourceClient.batchCreateSpans(spans, API_KEY, WORKSPACE_NAME);

            return Pair.of(traces, spans);
        }

        private Map<String, Long> aggregateSpansUsage(List<Span> spans) {
            return spans.stream().map(Span::usage)
                    .filter(Objects::nonNull)
                    .flatMap(i -> i.entrySet().stream())
                    .collect(Collectors.groupingBy(Map.Entry::getKey))
                    .entrySet().stream()
                    .collect(Collectors.toMap(
                            Map.Entry::getKey,
                            entry -> entry.getValue().stream()
                                    .filter(usage -> usage.getKey().equals(entry.getKey()))
                                    .mapToLong(Map.Entry::getValue).sum()));
        }

        private void getAndAssertEmpty(UUID projectId, TimeInterval interval, Instant marker) {
            Map<String, Long> empty = singletonMap("", null);

            getMetricsAndAssert(projectId, ProjectMetricRequest.builder()
                    .metricType(MetricType.TOKEN_USAGE)
                    .interval(interval)
                    .intervalStart(subtract(marker, TIME_BUCKET_4, interval))
                    .intervalEnd(getIntervalEnd(marker, interval))
                    .build(), marker, List.of(""), Long.class, empty, empty, empty);
        }
    }

    private static List<FeedbackScoreBatchItem> getScoreBatchItems(Pair<List<Trace>, List<Span>> tracesWithSpans) {
        return getScoreBatchItems(tracesWithSpans.getLeft());
    }

    @Nested
    @DisplayName("Cost")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class CostTest {

        @ParameterizedTest
        @EnumSource(value = TimeInterval.class, names = "TOTAL", mode = EnumSource.Mode.EXCLUDE)
        void happyPath(TimeInterval interval) {
            // setup
            mockTargetWorkspace();

            Instant marker = getIntervalStart(interval);
            String projectName = RandomStringUtils.secure().nextAlphabetic(10);
            var projectId = projectResourceClient.createProject(projectName, API_KEY, WORKSPACE_NAME);

            var costMinus3 = Map.of(ProjectMetricsDAO.NAME_COST,
                    createSpans(projectName, subtract(marker, TIME_BUCKET_3, interval)));
            var costMinus1 = Map.of(ProjectMetricsDAO.NAME_COST,
                    createSpans(projectName, subtract(marker, TIME_BUCKET_1, interval)));
            var costCurrent = Map.of(ProjectMetricsDAO.NAME_COST, createSpans(projectName, marker));

            getMetricsAndAssert(projectId, ProjectMetricRequest.builder()
                    .metricType(MetricType.COST)
                    .interval(interval)
                    .intervalStart(subtract(marker, TIME_BUCKET_4, interval))
                    .intervalEnd(getIntervalEnd(marker, interval))
                    .build(), marker, List.of(ProjectMetricsDAO.NAME_COST), BigDecimal.class, costMinus3, costMinus1,
                    costCurrent);
        }

        @ParameterizedTest
        @EnumSource(value = TimeInterval.class, names = "TOTAL", mode = EnumSource.Mode.EXCLUDE)
        @DisplayName("interval_end is optional - filters cost from interval_start onwards")
        void whenIntervalEndOmitted_thenFilterCostFromIntervalStart(TimeInterval interval) {
            // setup
            mockTargetWorkspace();
            Instant marker = getIntervalStart(interval);
            String projectName = RandomStringUtils.secure().nextAlphabetic(10);
            var projectId = projectResourceClient.createProject(projectName, API_KEY, WORKSPACE_NAME);

            createSpans(projectName, subtract(marker, TIME_BUCKET_3, interval));
            createSpans(projectName, subtract(marker, TIME_BUCKET_1, interval));
            createSpans(projectName, marker);

            // SUT - omit interval_end
            var request = ProjectMetricRequest.builder()
                    .metricType(MetricType.COST)
                    .interval(interval)
                    .intervalStart(subtract(marker, TIME_BUCKET_4, interval))
                    .build();

            var response = projectMetricsResourceClient.getProjectMetrics(projectId, request, BigDecimal.class, API_KEY,
                    WORKSPACE_NAME);

            // Verify response
            assertThat(response.results()).hasSize(1);
            assertThat(response.results().getFirst().name()).isEqualTo(ProjectMetricsDAO.NAME_COST);
            // With interval_end defaulting to Instant.now(), WITH FILL is applied, so all time buckets are returned
            assertThat(response.results().getFirst().data()).hasSizeGreaterThanOrEqualTo(3);
            // Verify that empty buckets have value=0 for cost metrics
            response.results().getFirst().data().forEach(dataPoint -> {
                assertThat(dataPoint.value()).isNotNull();
            });
        }

        @ParameterizedTest
        @MethodSource
        void happyPathWithFilter(Function<Trace, TraceFilter> getFilter, List<Integer> expectedIndexes) {
            // setup
            mockTargetWorkspace();
            TimeInterval interval = TimeInterval.HOURLY;

            Instant marker = getIntervalStart(interval);
            String projectName = RandomStringUtils.secure().nextAlphabetic(10);
            var projectId = projectResourceClient.createProject(projectName, API_KEY, WORKSPACE_NAME);

            var tracesWithSpans = createSpans(projectName, subtract(marker, TIME_BUCKET_3, interval), 6);
            var traceForFilter = tracesWithSpans.getLeft().getFirst();
            var filteredCostMinus3 = calculateCost(
                    tracesWithSpans.getRight().stream().filter(span -> span.traceId() == traceForFilter.id()).toList());
            var costMinus3Total = calculateCost(tracesWithSpans.getRight());

            var costMinus1 = Map.of(ProjectMetricsDAO.NAME_COST,
                    createSpans(projectName, subtract(marker, TIME_BUCKET_1, interval)));
            var costCurrent = Map.of(ProjectMetricsDAO.NAME_COST, createSpans(projectName, marker));

            var expectedValues = Arrays.asList(Map.of(ProjectMetricsDAO.NAME_COST, filteredCostMinus3),
                    Map.of(ProjectMetricsDAO.NAME_COST, costMinus3Total.subtract(filteredCostMinus3)),
                    Map.of(ProjectMetricsDAO.NAME_COST, costMinus3Total), costMinus1, costCurrent, null);

            List<FeedbackScoreBatchItem> scores = getScoreBatchItems(tracesWithSpans);

            // create feedback scores for the first trace
            traceResourceClient.feedbackScores(scores, API_KEY, WORKSPACE_NAME);

            // create guardrails for the first trace
            var guardrail = guardrailsGenerator.generateGuardrailsForTrace(
                    traceForFilter.id(), testIdGenerator.generateId(), projectName).getFirst().toBuilder()
                    .result(GuardrailResult.PASSED)
                    .build();

            guardrailsResourceClient.addBatch(List.of(guardrail), API_KEY, WORKSPACE_NAME);

            getMetricsAndAssert(projectId, ProjectMetricRequest.builder()
                    .metricType(MetricType.COST)
                    .interval(interval)
                    .intervalStart(subtract(marker, TIME_BUCKET_4, interval))
                    .intervalEnd(getIntervalEnd(marker, interval))
                    .traceFilters(List.of(getFilter.apply(traceForFilter)))
                    .build(), marker, List.of(ProjectMetricsDAO.NAME_COST), BigDecimal.class,
                    expectedValues.get(expectedIndexes.get(0)),
                    expectedValues.get(expectedIndexes.get(1)),
                    expectedValues.get(expectedIndexes.get(2)));
        }

        Stream<Arguments> happyPathWithFilter() {
            return ProjectMetricsResourceTest.happyPathWithFilterArguments();
        }

        @ParameterizedTest
        @EnumSource(value = TimeInterval.class, names = "TOTAL", mode = EnumSource.Mode.EXCLUDE)
        void emptyData(TimeInterval interval) {
            // setup
            mockTargetWorkspace();

            Instant marker = getIntervalStart(interval);
            String projectName = RandomStringUtils.secure().nextAlphabetic(10);
            var projectId = projectResourceClient.createProject(projectName, API_KEY, WORKSPACE_NAME);
            Map<String, BigDecimal> empty = singletonMap(ProjectMetricsDAO.NAME_COST, null);

            getMetricsAndAssert(projectId, ProjectMetricRequest.builder()
                    .metricType(MetricType.COST)
                    .interval(interval)
                    .intervalStart(subtract(marker, TIME_BUCKET_4, interval))
                    .intervalEnd(getIntervalEnd(marker, interval))
                    .build(), marker, List.of(ProjectMetricsDAO.NAME_COST), BigDecimal.class, empty, empty, empty);
        }

        private BigDecimal createSpans(
                String projectName, Instant marker) {
            return calculateCost(createSpans(projectName, marker, 5).getRight());
        }

        private Pair<List<Trace>, List<Span>> createSpans(
                String projectName, Instant marker, int traceCount) {

            List<Trace> traces = IntStream.range(0, traceCount)
                    .mapToObj(i -> {
                        Instant traceStartTime = marker.plusSeconds(i);
                        return factory.manufacturePojo(Trace.class).toBuilder()
                                .projectName(projectName)
                                .startTime(traceStartTime)
                                .id(idGenerator.generateId(traceStartTime))
                                .build();
                    })
                    .toList();
            traceResourceClient.batchCreateTraces(traces, API_KEY, WORKSPACE_NAME);

            List<Span> spans = traces.stream()
                    .map(trace -> factory.manufacturePojo(Span.class).toBuilder()
                            .id(idGenerator.generateId(trace.startTime()))
                            .projectName(projectName)
                            .traceId(trace.id())
                            .totalEstimatedCost(BigDecimal.valueOf(Math.abs(RANDOM.nextInt(10000))))
                            .build())
                    .toList();

            spanResourceClient.batchCreateSpans(spans, API_KEY, WORKSPACE_NAME);
            return Pair.of(traces, spans);
        }

        private BigDecimal calculateCost(List<Span> spans) {
            return spans.stream()
                    .map(Span::totalEstimatedCost)
                    .reduce(BigDecimal.ZERO, BigDecimal::add);
        }
    }

    @Nested
    @DisplayName("Duration")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class DurationTest {

        @ParameterizedTest
        @EnumSource(value = TimeInterval.class, names = "TOTAL", mode = EnumSource.Mode.EXCLUDE)
        void happyPath(TimeInterval interval) {
            // setup
            mockTargetWorkspace();

            Instant marker = getIntervalStart(interval);
            String projectName = RandomStringUtils.secure().nextAlphabetic(10);
            var projectId = projectResourceClient.createProject(projectName, API_KEY, WORKSPACE_NAME);

            List<BigDecimal> durationsMinus3 = createTraces(projectName, subtract(marker, TIME_BUCKET_3, interval));
            List<BigDecimal> durationsMinus1 = createTraces(projectName, subtract(marker, TIME_BUCKET_1, interval));
            List<BigDecimal> durationsCurrent = createTraces(projectName, marker);

            var durationMinus3 = Map.of(
                    ProjectMetricsDAO.NAME_TRACE_DURATION_P50, durationsMinus3.get(0),
                    ProjectMetricsDAO.NAME_TRACE_DURATION_P90, durationsMinus3.get(1),
                    ProjectMetricsDAO.NAME_TRACE_DURATION_P99, durationsMinus3.getLast());
            var durationMinus1 = Map.of(
                    ProjectMetricsDAO.NAME_TRACE_DURATION_P50, durationsMinus1.get(0),
                    ProjectMetricsDAO.NAME_TRACE_DURATION_P90, durationsMinus1.get(1),
                    ProjectMetricsDAO.NAME_TRACE_DURATION_P99, durationsMinus1.getLast());
            var durationCurrent = Map.of(
                    ProjectMetricsDAO.NAME_TRACE_DURATION_P50, durationsCurrent.get(0),
                    ProjectMetricsDAO.NAME_TRACE_DURATION_P90, durationsCurrent.get(1),
                    ProjectMetricsDAO.NAME_TRACE_DURATION_P99, durationsCurrent.getLast());

            getMetricsAndAssert(
                    projectId,
                    ProjectMetricRequest.builder()
                            .metricType(MetricType.DURATION)
                            .interval(interval)
                            .intervalStart(subtract(marker, TIME_BUCKET_4, interval))
                            .intervalEnd(getIntervalEnd(marker, interval))
                            .build(),
                    marker,
                    List.of(ProjectMetricsDAO.NAME_TRACE_DURATION_P50, ProjectMetricsDAO.NAME_TRACE_DURATION_P90,
                            ProjectMetricsDAO.NAME_TRACE_DURATION_P99),
                    BigDecimal.class,
                    durationMinus3,
                    durationMinus1,
                    durationCurrent);
        }

        @ParameterizedTest
        @MethodSource
        void happyPathWithFilter(Function<Trace, TraceFilter> getFilter, List<Integer> expectedIndexes) {
            // setup
            mockTargetWorkspace();
            TimeInterval interval = TimeInterval.HOURLY;

            Instant marker = getIntervalStart(interval);
            String projectName = RandomStringUtils.secure().nextAlphabetic(10);
            var projectId = projectResourceClient.createProject(projectName, API_KEY, WORKSPACE_NAME);

            var startTime = subtract(marker, TIME_BUCKET_3, interval).plusMillis(RANDOM.nextInt(50));
            var endTime = subtract(marker, TIME_BUCKET_3, interval).plus(4, ChronoUnit.HOURS);

            List<Trace> traceForFilter = createTraces(projectName, subtract(marker, TIME_BUCKET_3, interval), 1,
                    startTime, endTime);
            // At least 1 ms past the filter trace's end: with 0 the END_TIME EQUAL case would match these 5 too.
            List<Trace> tracesMinus3 = createTraces(projectName, subtract(marker, TIME_BUCKET_3, interval), 5, null,
                    endTime.plusMillis(RANDOM.nextInt(1, 50)));

            List<BigDecimal> durationsTraceForFilter = calculateQuantiles(traceForFilter);
            List<BigDecimal> durationsMinus3 = calculateQuantiles(tracesMinus3);
            List<BigDecimal> durationsTotalMinus3 = calculateQuantiles(
                    Stream.concat(traceForFilter.stream(), tracesMinus3.stream()).toList());

            List<BigDecimal> durationsMinus1 = createTraces(projectName, subtract(marker, TIME_BUCKET_1, interval));
            List<BigDecimal> durationsCurrent = createTraces(projectName, marker);

            var durationTraceForFilter = Map.of(
                    ProjectMetricsDAO.NAME_TRACE_DURATION_P50, durationsTraceForFilter.get(0),
                    ProjectMetricsDAO.NAME_TRACE_DURATION_P90, durationsTraceForFilter.get(1),
                    ProjectMetricsDAO.NAME_TRACE_DURATION_P99, durationsTraceForFilter.getLast());
            var durationMinus3 = Map.of(
                    ProjectMetricsDAO.NAME_TRACE_DURATION_P50, durationsMinus3.get(0),
                    ProjectMetricsDAO.NAME_TRACE_DURATION_P90, durationsMinus3.get(1),
                    ProjectMetricsDAO.NAME_TRACE_DURATION_P99, durationsMinus3.getLast());
            var durationTotalMinus3 = Map.of(
                    ProjectMetricsDAO.NAME_TRACE_DURATION_P50, durationsTotalMinus3.get(0),
                    ProjectMetricsDAO.NAME_TRACE_DURATION_P90, durationsTotalMinus3.get(1),
                    ProjectMetricsDAO.NAME_TRACE_DURATION_P99, durationsTotalMinus3.getLast());
            var durationMinus1 = Map.of(
                    ProjectMetricsDAO.NAME_TRACE_DURATION_P50, durationsMinus1.get(0),
                    ProjectMetricsDAO.NAME_TRACE_DURATION_P90, durationsMinus1.get(1),
                    ProjectMetricsDAO.NAME_TRACE_DURATION_P99, durationsMinus1.getLast());
            var durationCurrent = Map.of(
                    ProjectMetricsDAO.NAME_TRACE_DURATION_P50, durationsCurrent.get(0),
                    ProjectMetricsDAO.NAME_TRACE_DURATION_P90, durationsCurrent.get(1),
                    ProjectMetricsDAO.NAME_TRACE_DURATION_P99, durationsCurrent.getLast());

            var expectedValues = Arrays.asList(durationTraceForFilter, durationMinus3, durationTotalMinus3,
                    durationMinus1, durationCurrent, null);

            // create feedback scores for the first trace

            List<FeedbackScoreBatchItem> scores = getScoreBatchItems(traceForFilter);

            traceResourceClient.feedbackScores(scores, API_KEY, WORKSPACE_NAME);

            // create guardrails for the first trace
            var guardrail = guardrailsGenerator.generateGuardrailsForTrace(
                    traceForFilter.getFirst().id(), testIdGenerator.generateId(), projectName).getFirst().toBuilder()
                    .result(GuardrailResult.PASSED)
                    .build();

            guardrailsResourceClient.addBatch(List.of(guardrail), API_KEY, WORKSPACE_NAME);

            getMetricsAndAssert(
                    projectId,
                    ProjectMetricRequest.builder()
                            .metricType(MetricType.DURATION)
                            .interval(interval)
                            .intervalStart(subtract(marker, TIME_BUCKET_4, interval))
                            .intervalEnd(getIntervalEnd(marker, interval))
                            .traceFilters(List.of(getFilter.apply(traceForFilter.getFirst())))
                            .build(),
                    marker,
                    List.of(ProjectMetricsDAO.NAME_TRACE_DURATION_P50, ProjectMetricsDAO.NAME_TRACE_DURATION_P90,
                            ProjectMetricsDAO.NAME_TRACE_DURATION_P99),
                    BigDecimal.class,
                    expectedValues.get(expectedIndexes.get(0)),
                    expectedValues.get(expectedIndexes.get(1)),
                    expectedValues.get(expectedIndexes.get(2)));
        }

        Stream<Arguments> happyPathWithFilter() {
            return ProjectMetricsResourceTest.happyPathWithFilterArguments();
        }

        @ParameterizedTest
        @EnumSource(value = TimeInterval.class, names = "TOTAL", mode = EnumSource.Mode.EXCLUDE)
        void emptyData(TimeInterval interval) {
            // setup
            mockTargetWorkspace();

            Instant marker = getIntervalStart(interval);
            String projectName = RandomStringUtils.secure().nextAlphabetic(10);
            var projectId = projectResourceClient.createProject(projectName, API_KEY, WORKSPACE_NAME);

            Map<String, BigDecimal> empty = new HashMap<>();
            empty.put(ProjectMetricsDAO.NAME_TRACE_DURATION_P50, null);
            empty.put(ProjectMetricsDAO.NAME_TRACE_DURATION_P90, null);
            empty.put(ProjectMetricsDAO.NAME_TRACE_DURATION_P99, null);

            getMetricsAndAssert(
                    projectId,
                    ProjectMetricRequest.builder()
                            .metricType(MetricType.DURATION)
                            .interval(interval)
                            .intervalStart(subtract(marker, TIME_BUCKET_4, interval))
                            .intervalEnd(getIntervalEnd(marker, interval))
                            .build(),
                    marker,
                    List.of(ProjectMetricsDAO.NAME_TRACE_DURATION_P50, ProjectMetricsDAO.NAME_TRACE_DURATION_P90,
                            ProjectMetricsDAO.NAME_TRACE_DURATION_P99),
                    BigDecimal.class,
                    empty,
                    empty,
                    empty);
        }

        private List<BigDecimal> createTraces(String projectName, Instant marker) {
            List<Trace> traces = createTraces(projectName, marker, 5, null, null);

            return calculateQuantiles(traces);
        }

        private List<Trace> createTraces(String projectName, Instant marker, int tracesCount, Instant startTime,
                Instant endTime) {
            List<Trace> traces = IntStream.range(0, tracesCount)
                    .mapToObj(i -> {
                        Instant traceStartTime = startTime != null
                                ? startTime
                                : marker.plusMillis(RANDOM.nextInt(50, 100));
                        return factory.manufacturePojo(Trace.class).toBuilder()
                                .id(idGenerator.generateId(traceStartTime))
                                .projectName(projectName)
                                .startTime(traceStartTime)
                                .endTime(endTime != null ? endTime : marker.plusMillis(RANDOM.nextInt(100, 1000)))
                                .build();
                    })
                    .toList();

            traceResourceClient.batchCreateTraces(traces, API_KEY, WORKSPACE_NAME);

            return traces;
        }

        private List<BigDecimal> calculateQuantiles(List<Trace> traces) {
            return StatsUtils.calculateQuantiles(
                    traces.stream()
                            .filter(entity -> entity.endTime() != null)
                            .map(entity -> entity.startTime().until(entity.endTime(), ChronoUnit.MICROS))
                            .map(duration -> duration / 1_000.0)
                            .toList(),
                    List.of(0.50, 0.90, 0.99));
        }
    }

    @Nested
    @DisplayName("Guardrails failed count")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class GuardrailsFailedCountTest {

        @ParameterizedTest
        @EnumSource(value = TimeInterval.class, names = "TOTAL", mode = EnumSource.Mode.EXCLUDE)
        void happyPath(TimeInterval interval) {
            // setup
            mockTargetWorkspace();

            Instant marker = getIntervalStart(interval);
            String projectName = RandomStringUtils.secure().nextAlphabetic(10);
            var projectId = projectResourceClient.createProject(projectName, API_KEY, WORKSPACE_NAME);

            var guardrailsMinus3 = Map.of(ProjectMetricsDAO.NAME_GUARDRAILS_FAILED_COUNT,
                    createTracesWithGuardrails(projectName, subtract(marker, TIME_BUCKET_3, interval)));
            var guardrailsMinus1 = Map.of(ProjectMetricsDAO.NAME_GUARDRAILS_FAILED_COUNT,
                    createTracesWithGuardrails(projectName, subtract(marker, TIME_BUCKET_1, interval)));
            var guardrails = Map.of(ProjectMetricsDAO.NAME_GUARDRAILS_FAILED_COUNT,
                    createTracesWithGuardrails(projectName, marker));

            getMetricsAndAssert(projectId, ProjectMetricRequest.builder()
                    .metricType(MetricType.GUARDRAILS_FAILED_COUNT)
                    .interval(interval)
                    .intervalStart(subtract(marker, TIME_BUCKET_4, interval))
                    .intervalEnd(getIntervalEnd(marker, interval))
                    .build(), marker, List.of(ProjectMetricsDAO.NAME_GUARDRAILS_FAILED_COUNT), Long.class,
                    guardrailsMinus3, guardrailsMinus1, guardrails);
        }

        @ParameterizedTest
        @MethodSource
        void happyPathWithFilter(Function<Trace, TraceFilter> getFilter, List<Integer> expectedIndexes) {
            // setup
            mockTargetWorkspace();
            TimeInterval interval = TimeInterval.HOURLY;

            Instant marker = getIntervalStart(interval);
            String projectName = RandomStringUtils.secure().nextAlphabetic(10);
            var projectId = projectResourceClient.createProject(projectName, API_KEY, WORKSPACE_NAME);

            var tracesWithGuardrails = createTracesWithGuardrails(projectName,
                    subtract(marker, TIME_BUCKET_3, interval), 6);
            var traceForFilter = tracesWithGuardrails.getLeft().getFirst();
            var filteredGuardrailsMinus3 = tracesWithGuardrails.getRight().getFirst(); // guardrails count for first trace
            var guardrailsMinus3Total = tracesWithGuardrails.getRight().stream().mapToLong(Long::longValue).sum();

            var guardrailsMinus1 = Map.of(ProjectMetricsDAO.NAME_GUARDRAILS_FAILED_COUNT,
                    createTracesWithGuardrails(projectName, subtract(marker, TIME_BUCKET_1, interval)));
            var guardrails = Map.of(ProjectMetricsDAO.NAME_GUARDRAILS_FAILED_COUNT,
                    createTracesWithGuardrails(projectName, marker));

            var expectedValues = Arrays.asList(
                    Map.of(ProjectMetricsDAO.NAME_GUARDRAILS_FAILED_COUNT, filteredGuardrailsMinus3),
                    Map.of(ProjectMetricsDAO.NAME_GUARDRAILS_FAILED_COUNT,
                            guardrailsMinus3Total - filteredGuardrailsMinus3),
                    Map.of(ProjectMetricsDAO.NAME_GUARDRAILS_FAILED_COUNT, guardrailsMinus3Total),
                    guardrailsMinus1,
                    guardrails,
                    null);

            // create feedback scores for the first trace
            List<FeedbackScoreBatchItem> feedbackScores = getScoreBatchItems(List.of(traceForFilter));

            traceResourceClient.feedbackScores(feedbackScores, API_KEY, WORKSPACE_NAME);

            var filter = getFilter.apply(traceForFilter);

            if (filter.field() == TraceField.GUARDRAILS) {
                return;
            }

            getMetricsAndAssert(projectId, ProjectMetricRequest.builder()
                    .metricType(MetricType.GUARDRAILS_FAILED_COUNT)
                    .interval(interval)
                    .intervalStart(subtract(marker, TIME_BUCKET_4, interval))
                    .intervalEnd(getIntervalEnd(marker, interval))
                    .traceFilters(List.of(filter))
                    .build(), marker, List.of(ProjectMetricsDAO.NAME_GUARDRAILS_FAILED_COUNT), Long.class,
                    expectedValues.get(expectedIndexes.get(0)),
                    expectedValues.get(expectedIndexes.get(1)),
                    expectedValues.get(expectedIndexes.get(2)));
        }

        Stream<Arguments> happyPathWithFilter() {
            return ProjectMetricsResourceTest.happyPathWithFilterArguments();
        }

        @ParameterizedTest
        @EnumSource(value = TimeInterval.class, names = "TOTAL", mode = EnumSource.Mode.EXCLUDE)
        void emptyData(TimeInterval interval) {
            // setup
            mockTargetWorkspace();

            Instant marker = getIntervalStart(interval);
            String projectName = RandomStringUtils.secure().nextAlphabetic(10);
            var projectId = projectResourceClient.createProject(projectName, API_KEY, WORKSPACE_NAME);

            getAndAssertEmpty(projectId, interval, marker);
        }

        private Long createTracesWithGuardrails(String projectName, Instant marker) {
            List<Trace> traces = IntStream.range(0, 5)
                    .mapToObj(i -> {
                        Instant traceStartTime = marker.plus(i, ChronoUnit.SECONDS);
                        return factory.manufacturePojo(Trace.class).toBuilder()
                                .projectName(projectName)
                                .startTime(traceStartTime)
                                .id(idGenerator.generateId(traceStartTime))
                                .build();
                    })
                    .toList();
            traceResourceClient.batchCreateTraces(traces, API_KEY, WORKSPACE_NAME);

            return traces.stream()
                    .map(trace -> {
                        List<Guardrail> guardrails = guardrailsGenerator.generateGuardrailsForTrace(trace.id(),
                                testIdGenerator.generateId(),
                                trace.projectName());
                        guardrailsResourceClient.addBatch(guardrails, API_KEY, WORKSPACE_NAME);
                        return guardrails;
                    })
                    .flatMap(List::stream)
                    .filter(guardrail -> guardrail.result() == GuardrailResult.FAILED)
                    .count();
        }

        private Pair<List<Trace>, List<Long>> createTracesWithGuardrails(String projectName, Instant marker,
                int tracesCount) {
            List<Trace> traces = IntStream.range(0, tracesCount)
                    .mapToObj(i -> {
                        Instant traceStartTime = marker.plus(i, ChronoUnit.SECONDS);
                        return factory.manufacturePojo(Trace.class).toBuilder()
                                .projectName(projectName)
                                .startTime(traceStartTime)
                                .id(idGenerator.generateId(traceStartTime))
                                .build();
                    })
                    .toList();
            traceResourceClient.batchCreateTraces(traces, API_KEY, WORKSPACE_NAME);

            List<Long> guardrailCounts = traces.stream()
                    .map(trace -> {
                        var guardrails = guardrailsGenerator.generateGuardrailsForTrace(trace.id(),
                                testIdGenerator.generateId(),
                                trace.projectName());
                        var guardrailsWithAtLeastOneFailed = IntStream.range(0, guardrails.size())
                                .mapToObj(i -> i == 0
                                        ? guardrails.get(i).toBuilder().result(GuardrailResult.FAILED).build()
                                        : guardrails.get(i))
                                .toList();
                        guardrailsResourceClient.addBatch(guardrailsWithAtLeastOneFailed, API_KEY, WORKSPACE_NAME);
                        return guardrailsWithAtLeastOneFailed.stream()
                                .filter(guardrail -> guardrail.result() == GuardrailResult.FAILED)
                                .count();
                    })
                    .toList();

            return Pair.of(traces, guardrailCounts);
        }

        private void getAndAssertEmpty(UUID projectId, TimeInterval interval, Instant marker) {
            Map<String, Long> empty = singletonMap(ProjectMetricsDAO.NAME_GUARDRAILS_FAILED_COUNT, null);

            getMetricsAndAssert(projectId, ProjectMetricRequest.builder()
                    .metricType(MetricType.GUARDRAILS_FAILED_COUNT)
                    .interval(interval)
                    .intervalStart(subtract(marker, TIME_BUCKET_4, interval))
                    .intervalEnd(getIntervalEnd(marker, interval))
                    .build(), marker, List.of(ProjectMetricsDAO.NAME_GUARDRAILS_FAILED_COUNT), Long.class, empty, empty,
                    empty);
        }
    }

    private static FeedbackScoreBatchItem mapFeedbackScore(FeedbackScore score, Trace trace) {
        return FeedbackScoreBatchItem.builder()
                .reason(score.reason())
                .name(score.name())
                .value(score.value())
                .source(score.source())
                .projectName(trace.projectName())
                .id(trace.id())
                .build();
    }

    @Nested
    @DisplayName("Thread count")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class ThreadCountTest {

        @ParameterizedTest
        @EnumSource(value = TimeInterval.class, names = "TOTAL", mode = EnumSource.Mode.EXCLUDE)
        void happyPath(TimeInterval interval) {
            // setup
            mockTargetWorkspace();
            var projectName = RandomStringUtils.secure().nextAlphabetic(10);
            var projectId = projectResourceClient.createProject(
                    factory.manufacturePojo(Project.class).toBuilder().name(projectName).build(), API_KEY,
                    WORKSPACE_NAME);
            Instant marker = getIntervalStart(interval);

            // Create traces with different thread_ids at different times with different thread counts
            Long threadCountMinus3 = (long) createTracesWithThreads(projectName,
                    subtract(marker, TIME_BUCKET_3, interval), 2, null).size();
            Long threadCountMinus1 = (long) createTracesWithThreads(projectName,
                    subtract(marker, TIME_BUCKET_1, interval), 4, null).size();
            Long threadCountNow = (long) createTracesWithThreads(projectName, marker, 3, null).size();

            // SUT
            Map<String, Long> minus3 = Map.of(ProjectMetricsDAO.NAME_THREADS, threadCountMinus3);
            Map<String, Long> minus1 = Map.of(ProjectMetricsDAO.NAME_THREADS, threadCountMinus1);
            Map<String, Long> current = Map.of(ProjectMetricsDAO.NAME_THREADS, threadCountNow);

            getMetricsAndAssert(projectId, ProjectMetricRequest.builder()
                    .metricType(MetricType.THREAD_COUNT)
                    .interval(interval)
                    .intervalStart(subtract(marker, TIME_BUCKET_4, interval))
                    .intervalEnd(getIntervalEnd(marker, interval))
                    .build(), marker, List.of(ProjectMetricsDAO.NAME_THREADS), Long.class,
                    minus3, minus1, current);
        }

        @ParameterizedTest
        @EnumSource(value = TimeInterval.class, names = "TOTAL", mode = EnumSource.Mode.EXCLUDE)
        @DisplayName("interval_end is optional - filters threads from interval_start onwards without filling gaps")
        void whenIntervalEndOmitted_thenFilterThreadsFromIntervalStart(TimeInterval interval) {
            // setup
            mockTargetWorkspace();
            var projectName = RandomStringUtils.secure().nextAlphabetic(10);
            var projectId = projectResourceClient.createProject(
                    factory.manufacturePojo(Project.class).toBuilder().name(projectName).build(), API_KEY,
                    WORKSPACE_NAME);
            Instant marker = getIntervalStart(interval);

            // Create traces with different thread_ids at different times
            Long threadCountMinus3 = (long) createTracesWithThreads(projectName,
                    subtract(marker, TIME_BUCKET_3, interval), 2, null).size();
            Long threadCountMinus1 = (long) createTracesWithThreads(projectName,
                    subtract(marker, TIME_BUCKET_1, interval), 4, null).size();
            Long threadCountNow = (long) createTracesWithThreads(projectName, marker, 3, null).size();

            // SUT - omit interval_end
            var request = ProjectMetricRequest.builder()
                    .metricType(MetricType.THREAD_COUNT)
                    .interval(interval)
                    .intervalStart(subtract(marker, TIME_BUCKET_4, interval))
                    // interval_end intentionally omitted to test optional behavior
                    .build();

            var response = projectMetricsResourceClient.getProjectMetrics(projectId, request, Long.class, API_KEY,
                    WORKSPACE_NAME);

            // When interval_end is omitted, it defaults to Instant.now(), so WITH FILL is applied and all time buckets are returned
            assertThat(response.results()).hasSize(1);
            var result = response.results().getFirst();
            assertThat(result.name()).isEqualTo(ProjectMetricsDAO.NAME_THREADS);
            assertThat(result.data()).hasSizeGreaterThanOrEqualTo(5); // All time buckets filled, including empty ones with value=0

            // Verify the actual data points exist
            var dataPointTimes = result.data().stream().map(dp -> dp.time()).toList();
            assertThat(dataPointTimes).contains(
                    subtract(marker, TIME_BUCKET_3, interval),
                    subtract(marker, TIME_BUCKET_1, interval),
                    marker);

            var dataPointValues = result.data().stream().map(dp -> dp.value()).toList();
            assertThat(dataPointValues).contains(threadCountMinus3, threadCountMinus1, threadCountNow);
            // Empty buckets should have value=0
            assertThat(dataPointValues).allMatch(value -> value != null);
        }

        @ParameterizedTest
        @MethodSource
        void happyPathWithFilter(Function<TraceThread, TraceThreadFilter> getFilter, List<Integer> expectedIndexes) {
            // setup
            mockTargetWorkspace();
            TimeInterval interval = TimeInterval.HOURLY;

            Instant marker = getIntervalStart(interval);
            String projectName = RandomStringUtils.secure().nextAlphabetic(10);
            var projectId = projectResourceClient.createProject(projectName, API_KEY, WORKSPACE_NAME);

            // Create traces with different thread_ids at different times with different thread counts
            List<List<Trace>> tracesPerThreadMinus3 = createTracesWithThreads(projectName,
                    subtract(marker, TIME_BUCKET_3, interval), 5, 3);
            List<List<Trace>> tracesPerThreadMinus1 = createTracesWithThreads(projectName,
                    subtract(marker, TIME_BUCKET_1, interval), 4, null);
            List<List<Trace>> tracesPerThreadNow = createTracesWithThreads(projectName, marker, 3, null);

            var createdThread = traceResourceClient.getTraceThread(
                    tracesPerThreadMinus3.getFirst().getFirst().threadId(), projectId, API_KEY, WORKSPACE_NAME);

            // Add tags to the thread
            var update = factory.manufacturePojo(TraceThreadUpdate.class);
            traceResourceClient.updateThread(update, createdThread.threadModelId(), API_KEY, WORKSPACE_NAME, 204);

            // Add feedback scores to the thread
            var scores = PodamFactoryUtils.manufacturePojoList(factory, FeedbackScoreBatchItemThread.class)
                    .stream()
                    .map(score -> (FeedbackScoreBatchItemThread) score.toBuilder()
                            .threadId(createdThread.id())
                            .projectName(projectName)
                            .build())
                    .toList();
            traceResourceClient.threadFeedbackScores(scores, API_KEY, WORKSPACE_NAME);

            // get one more time, to have actual data for lastUpdatedAt
            var updatedThread = traceResourceClient.getTraceThread(
                    tracesPerThreadMinus3.getFirst().getFirst().threadId(), projectId, API_KEY, WORKSPACE_NAME);

            Map<String, Long> minus1 = Map.of(ProjectMetricsDAO.NAME_THREADS, (long) tracesPerThreadMinus1.size());
            Map<String, Long> current = Map.of(ProjectMetricsDAO.NAME_THREADS, (long) tracesPerThreadNow.size());

            var expectedValues = Arrays.asList(Map.of(ProjectMetricsDAO.NAME_THREADS, 1L),
                    Map.of(ProjectMetricsDAO.NAME_THREADS, (long) tracesPerThreadMinus3.size() - 1), minus1,
                    current, null);

            getMetricsAndAssert(projectId, ProjectMetricRequest.builder()
                    .metricType(MetricType.THREAD_COUNT)
                    .interval(interval)
                    .intervalStart(subtract(marker, TIME_BUCKET_4, interval))
                    .intervalEnd(getIntervalEnd(marker, interval))
                    .threadFilters(List.of(getFilter.apply(updatedThread)))
                    .build(), marker, List.of(ProjectMetricsDAO.NAME_THREADS), Long.class,
                    expectedValues.get(expectedIndexes.get(0)),
                    expectedValues.get(expectedIndexes.get(1)),
                    expectedValues.get(expectedIndexes.get(2)));
        }

        Stream<Arguments> happyPathWithFilter() {
            return ProjectMetricsResourceTest.threadHappyPathWithFilterArguments();
        }

        @ParameterizedTest
        @EnumSource(value = TimeInterval.class, names = "TOTAL", mode = EnumSource.Mode.EXCLUDE)
        void emptyData(TimeInterval interval) {
            // setup
            mockTargetWorkspace();
            var projectName = RandomStringUtils.secure().nextAlphabetic(10);
            var projectId = projectResourceClient.createProject(
                    factory.manufacturePojo(Project.class).toBuilder().name(projectName).build(), API_KEY,
                    WORKSPACE_NAME);

            Instant marker = getIntervalStart(interval);

            // SUT
            getAndAssertEmpty(projectId, interval, marker);
        }

        @ParameterizedTest
        @EnumSource(value = TimeInterval.class, names = "TOTAL", mode = EnumSource.Mode.EXCLUDE)
        @DisplayName("characterization of the trace-id window: a thread whose trace ids are minted after the window end is not counted, whatever its row id")
        void whenTraceIdsMintedAfterWindowEnd_thenThreadNotCounted(TimeInterval interval) {
            // setup
            mockTargetWorkspace();
            var projectName = RandomStringUtils.secure().nextAlphabetic(10);
            var projectId = projectResourceClient.createProject(
                    factory.manufacturePojo(Project.class).toBuilder().name(projectName).build(), API_KEY,
                    WORKSPACE_NAME);

            Instant marker = getIntervalStart(interval);

            createThreadsWithTraceIdsMintedAt(projectName, subtract(marker, TIME_BUCKET_3, interval), marker, 3);

            // SUT
            getAndAssertUntilMinus1(projectId, interval, marker, Map.of());
        }

        @ParameterizedTest
        @EnumSource(value = TimeInterval.class, names = "TOTAL", mode = EnumSource.Mode.EXCLUDE)
        @DisplayName("a thread whose row was written after the window end is still counted where its traces are, as the thread list lists it")
        void whenThreadRowMintedAfterWindowEnd_thenThreadCountedAtItsTraces(TimeInterval interval) {
            // setup
            mockTargetWorkspace();
            var projectName = RandomStringUtils.secure().nextAlphabetic(10);
            var projectId = projectResourceClient.createProject(
                    factory.manufacturePojo(Project.class).toBuilder().name(projectName).build(), API_KEY,
                    WORKSPACE_NAME);

            Instant marker = getIntervalStart(interval);
            Instant windowEnd = subtract(marker, TIME_BUCKET_1, interval);
            Instant ranAt = subtract(marker, TIME_BUCKET_3, interval);

            List<String> threadIds = mintThreadRowIdsNow(projectId, 3);
            createThreadsWithTraceIdsMintedAt(projectName, ranAt, ranAt, threadIds);

            assertThat(threadIds)
                    .extracting(threadId -> getThreadRowMintedAt(threadId, projectId))
                    .allSatisfy(rowMintedAt -> assertThat(rowMintedAt).isAfter(windowEnd));

            // SUT
            getAndAssertUntilMinus1(projectId, interval, marker, Map.of(TIME_BUCKET_3, 3L));
        }

        @ParameterizedTest
        @MethodSource
        void whenWindowEndsInsideABucket_thenBucketReturned(TimeInterval interval, long millisIntoBucket) {
            // setup
            mockTargetWorkspace();
            var projectId = projectResourceClient.createProject(RandomStringUtils.secure().nextAlphabetic(10),
                    API_KEY, WORKSPACE_NAME);

            Instant marker = getIntervalStart(interval);
            Instant windowEnd = subtract(marker, TIME_BUCKET_1, interval).plusMillis(millisIntoBucket);

            // SUT
            getAndAssertUntil(projectId, interval, marker, windowEnd, TIME_BUCKET_1, Map.of());
        }

        Stream<Arguments> whenWindowEndsInsideABucket_thenBucketReturned() {
            return Arrays.stream(TimeInterval.values())
                    .filter(interval -> interval != TimeInterval.TOTAL)
                    .flatMap(interval -> Stream.of(1L, 999L).map(millis -> Arguments.of(interval, millis)));
        }

        @ParameterizedTest
        @EnumSource(value = TimeInterval.class, names = "TOTAL", mode = EnumSource.Mode.EXCLUDE)
        @DisplayName("a thread whose traces all carry the epoch sentinel is counted where its trace ids were minted, not its row")
        void whenAllTracesCarryTheEpochSentinel_thenCountedWhereItsTraceIdsWereMinted(TimeInterval interval) {
            // setup
            mockTargetWorkspace();
            var projectName = RandomStringUtils.secure().nextAlphabetic(10);
            var projectId = projectResourceClient.createProject(
                    factory.manufacturePojo(Project.class).toBuilder().name(projectName).build(), API_KEY,
                    WORKSPACE_NAME);
            Instant marker = getIntervalStart(interval);

            String threadId = createThreadWhoseTracesAllCarryTheEpochSentinel(projectId, projectName,
                    subtract(marker, TIME_BUCKET_3, interval));

            assertThat(getThreadRowMintedAt(threadId, projectId)).isAfterOrEqualTo(marker);

            // SUT
            Map<String, Long> minus3 = Map.of(ProjectMetricsDAO.NAME_THREADS, 1L);

            getMetricsAndAssert(projectId, ProjectMetricRequest.builder()
                    .metricType(MetricType.THREAD_COUNT)
                    .interval(interval)
                    .intervalStart(subtract(marker, TIME_BUCKET_4, interval))
                    .intervalEnd(getIntervalEnd(marker, interval))
                    .build(), marker, List.of(ProjectMetricsDAO.NAME_THREADS), Long.class,
                    minus3, null, null);
        }

        @ParameterizedTest
        @EnumSource(value = Source.class, names = "SDK", mode = EnumSource.Mode.EXCLUDE)
        @DisplayName("the UI's source = sdk filter drops a thread whose only trace has another source, like the thread list")
        void whenSourceFilterIsSdk_thenThreadOfOtherSourceNotCounted(Source otherSource) {
            // setup
            mockTargetWorkspace();
            TimeInterval interval = TimeInterval.HOURLY;
            Instant marker = getIntervalStart(interval);
            String projectName = RandomStringUtils.secure().nextAlphabetic(10);
            var projectId = projectResourceClient.createProject(projectName, API_KEY, WORKSPACE_NAME);

            createSdkOtherSourceAndMixedThreads(projectName, subtract(marker, TIME_BUCKET_1, interval), otherSource);

            var request = ProjectMetricRequest.builder()
                    .metricType(MetricType.THREAD_COUNT)
                    .interval(interval)
                    .intervalStart(subtract(marker, TIME_BUCKET_4, interval))
                    .intervalEnd(getIntervalEnd(marker, interval))
                    .build();

            // SUT
            getMetricsAndAssert(projectId, request.toBuilder().threadFilters(List.of(sdkSourceThreadFilter())).build(),
                    marker, List.of(ProjectMetricsDAO.NAME_THREADS), Long.class,
                    null, Map.of(ProjectMetricsDAO.NAME_THREADS, 2L), null);
            getMetricsAndAssert(projectId, request, marker, List.of(ProjectMetricsDAO.NAME_THREADS), Long.class,
                    null, Map.of(ProjectMetricsDAO.NAME_THREADS, 3L), null);
        }

        @Test
        @DisplayName("an annotation_queue_ids filter counts only the threads in that queue, like the thread list")
        void whenAnnotationQueueFilter_thenOnlyThreadsInQueueCounted() {
            // setup
            mockTargetWorkspace();
            TimeInterval interval = TimeInterval.HOURLY;
            Instant marker = getIntervalStart(interval);
            String projectName = RandomStringUtils.secure().nextAlphabetic(10);
            var projectId = projectResourceClient.createProject(projectName, API_KEY, WORKSPACE_NAME);

            var tracesPerThreadMinus3 = createTracesWithThreads(projectName,
                    subtract(marker, TIME_BUCKET_3, interval), 2, null);
            var tracesPerThreadMinus1 = createTracesWithThreads(projectName,
                    subtract(marker, TIME_BUCKET_1, interval), 4, null);

            Set<UUID> queuedThreadModelIds = Stream.of(tracesPerThreadMinus3, tracesPerThreadMinus1)
                    .map(tracesPerThread -> traceResourceClient.getTraceThread(
                            tracesPerThread.getFirst().getFirst().threadId(), projectId, API_KEY, WORKSPACE_NAME)
                            .threadModelId())
                    .collect(Collectors.toSet());
            UUID queueId = createThreadAnnotationQueue(projectId, queuedThreadModelIds);

            var queueFilter = TraceThreadFilter.builder()
                    .field(TraceThreadField.ANNOTATION_QUEUE_IDS)
                    .operator(CONTAINS)
                    .value(queueId.toString())
                    .build();

            // SUT
            Map<String, Long> oneThread = Map.of(ProjectMetricsDAO.NAME_THREADS, 1L);

            getMetricsAndAssert(projectId, ProjectMetricRequest.builder()
                    .metricType(MetricType.THREAD_COUNT)
                    .interval(interval)
                    .intervalStart(subtract(marker, TIME_BUCKET_4, interval))
                    .intervalEnd(getIntervalEnd(marker, interval))
                    .threadFilters(List.of(queueFilter))
                    .build(), marker, List.of(ProjectMetricsDAO.NAME_THREADS), Long.class,
                    oneThread, oneThread, null);
        }

        private List<List<Trace>> createTracesWithThreads(String projectName, Instant marker, int threadCount,
                Integer tracesPerThread) {
            // Create traces with different thread_ids to simulate multiple threads
            List<String> threadIds = IntStream.range(0, threadCount)
                    .mapToObj(i -> RandomStringUtils.secure().nextAlphabetic(10))
                    .toList();

            List<Trace> allTraces = new ArrayList<>();

            // Create multiple traces per thread to test that threads are counted, not traces
            var tracesForThreads = IntStream.range(0, threadIds.size()).mapToObj(threadIdIdx -> {
                List<Trace> traces = IntStream
                        .range(0, tracesPerThread == null || threadIdIdx != 0 ? 2 : tracesPerThread) // 2 traces per thread except for the first thread, needed for number of messages filter
                        .mapToObj(i -> {
                            Instant traceStartTime = marker.plusSeconds((long) threadIdIdx * 10 + i + 1);
                            return factory.manufacturePojo(Trace.class).toBuilder()
                                    .id(idGenerator.generateId(traceStartTime))
                                    .projectName(projectName)
                                    .threadId(threadIds.get(threadIdIdx))
                                    .startTime(traceStartTime)
                                    .build();
                        })
                        .toList();

                allTraces.addAll(traces);
                return traces;
            }).toList();

            if (tracesPerThread != null) {
                batchCreateTracesStartingWithThread(projectName, allTraces, threadIds.getFirst());
            } else {
                traceResourceClient.batchCreateTraces(allTraces, API_KEY, WORKSPACE_NAME);
            }

            Mono.delay(Duration.ofMillis(100)).block();

            // Close threads to ensure they are written to the trace_threads table
            traceResourceClient.closeTraceThreads(Set.copyOf(threadIds), null, projectName, API_KEY, WORKSPACE_NAME);

            return tracesForThreads;
        }

        private void getAndAssertEmpty(UUID projectId, TimeInterval interval, Instant marker) {
            Map<String, Long> empty = singletonMap(ProjectMetricsDAO.NAME_THREADS, null);

            getMetricsAndAssert(projectId, ProjectMetricRequest.builder()
                    .metricType(MetricType.THREAD_COUNT)
                    .interval(interval)
                    .intervalStart(subtract(marker, TIME_BUCKET_4, interval))
                    .intervalEnd(getIntervalEnd(marker, interval))
                    .build(), marker, List.of(ProjectMetricsDAO.NAME_THREADS), Long.class, empty, empty, empty);
        }

        @ParameterizedTest
        @EnumSource(value = TimeInterval.class, names = "TOTAL", mode = EnumSource.Mode.EXCLUDE)
        @DisplayName("buckets by when the first trace id was minted, as trace metrics do, not by its start time")
        void whenTraceIdsMintedAfterTheirStartTime_thenBucketsByTraceIdTime(TimeInterval interval) {
            // setup
            mockTargetWorkspace();
            var projectName = RandomStringUtils.secure().nextAlphabetic(10);
            var projectId = projectResourceClient.createProject(
                    factory.manufacturePojo(Project.class).toBuilder().name(projectName).build(), API_KEY,
                    WORKSPACE_NAME);
            Instant marker = getIntervalStart(interval);

            int threadCount = 3;
            createThreadsWithTraceIdsMintedAt(projectName, subtract(marker, TIME_BUCKET_3, interval),
                    subtract(marker, TIME_BUCKET_1, interval), threadCount);

            // SUT
            Map<String, Long> minus1 = Map.of(ProjectMetricsDAO.NAME_THREADS, (long) threadCount);

            getMetricsAndAssert(projectId, ProjectMetricRequest.builder()
                    .metricType(MetricType.THREAD_COUNT)
                    .interval(interval)
                    .intervalStart(subtract(marker, TIME_BUCKET_4, interval))
                    .intervalEnd(getIntervalEnd(marker, interval))
                    .build(), marker, List.of(ProjectMetricsDAO.NAME_THREADS), Long.class,
                    null, minus1, null);
        }

        @ParameterizedTest
        @EnumSource(value = TimeInterval.class, names = "TOTAL", mode = EnumSource.Mode.EXCLUDE)
        @DisplayName("a thread whose traces started before the window but whose ids are inside it is counted, as the thread list lists it")
        void whenTraceStartTimesPredateWindow_thenThreadCountedAtItsTraceIds(TimeInterval interval) {
            // setup
            mockTargetWorkspace();
            var projectName = RandomStringUtils.secure().nextAlphabetic(10);
            var projectId = projectResourceClient.createProject(
                    factory.manufacturePojo(Project.class).toBuilder().name(projectName).build(), API_KEY,
                    WORKSPACE_NAME);

            Instant marker = getIntervalStart(interval);

            int bucketsBeforeWindow = TIME_BUCKET_4 + TIME_BUCKET_3;
            createThreadsWithTraceIdsMintedAt(projectName, subtract(marker, bucketsBeforeWindow, interval),
                    subtract(marker, TIME_BUCKET_1, interval), 3);

            // SUT
            getMetricsAndAssert(projectId, ProjectMetricRequest.builder()
                    .metricType(MetricType.THREAD_COUNT)
                    .interval(interval)
                    .intervalStart(subtract(marker, TIME_BUCKET_4, interval))
                    .intervalEnd(getIntervalEnd(marker, interval))
                    .build(), marker, List.of(ProjectMetricsDAO.NAME_THREADS), Long.class,
                    null, Map.of(ProjectMetricsDAO.NAME_THREADS, 3L), null);
        }

        private List<String> createThreadsWithTraceIdsMintedAt(String projectName, Instant startedAt,
                Instant traceIdsMintedAt, int threadCount) {
            List<String> threadIds = IntStream.range(0, threadCount)
                    .mapToObj(i -> RandomStringUtils.secure().nextAlphabetic(10))
                    .toList();

            createThreadsWithTraceIdsMintedAt(projectName, startedAt, traceIdsMintedAt, threadIds);

            return threadIds;
        }

        private void createThreadsWithTraceIdsMintedAt(String projectName, Instant startedAt,
                Instant traceIdsMintedAt, List<String> threadIds) {
            List<Trace> traces = IntStream.range(0, threadIds.size())
                    .mapToObj(threadIdx -> IntStream.range(0, 2)
                            .mapToObj(i -> {
                                long offsetMs = threadIdx * 10L + i + 1;
                                return factory.manufacturePojo(Trace.class).toBuilder()
                                        .id(idGenerator.generateId(traceIdsMintedAt.plusMillis(offsetMs)))
                                        .projectName(projectName)
                                        .threadId(threadIds.get(threadIdx))
                                        .startTime(startedAt.plusMillis(offsetMs))
                                        .build();
                            })
                            .toList())
                    .flatMap(List::stream)
                    .toList();

            traceResourceClient.batchCreateTraces(traces, API_KEY, WORKSPACE_NAME);

            Mono.delay(Duration.ofMillis(100)).block();

            traceResourceClient.closeTraceThreads(Set.copyOf(threadIds), null, projectName, API_KEY, WORKSPACE_NAME);
        }

        private void getAndAssertUntilMinus1(UUID projectId, TimeInterval interval, Instant marker,
                Map<Integer, Long> countsByBucketsBack) {
            getAndAssertUntil(projectId, interval, marker, subtract(marker, TIME_BUCKET_1, interval),
                    TIME_BUCKET_1, countsByBucketsBack);
        }

        private void getAndAssertUntil(UUID projectId, TimeInterval interval, Instant marker, Instant windowEnd,
                int lastBucketBack, Map<Integer, Long> countsByBucketsBack) {
            var request = ProjectMetricRequest.builder()
                    .metricType(MetricType.THREAD_COUNT)
                    .interval(interval)
                    .intervalStart(subtract(marker, TIME_BUCKET_4, interval))
                    .intervalEnd(windowEnd)
                    .build();

            List<DataPoint<Long>> zeroFilled = IntStream
                    .iterate(TIME_BUCKET_4, bucketsBack -> bucketsBack >= lastBucketBack,
                            bucketsBack -> bucketsBack - 1)
                    .mapToObj(bucketsBack -> DataPoint.<Long>builder()
                            .time(subtract(marker, bucketsBack, interval))
                            .value(countsByBucketsBack.getOrDefault(bucketsBack, 0L))
                            .build())
                    .toList();

            var expected = ProjectMetricResponse.<Long>builder()
                    .projectId(projectId)
                    .metricType(MetricType.THREAD_COUNT)
                    .interval(interval)
                    .results(List.of(ProjectMetricResponse.Results.<Long>builder()
                            .name(ProjectMetricsDAO.NAME_THREADS)
                            .data(zeroFilled)
                            .build()))
                    .build();

            var actual = projectMetricsResourceClient.getProjectMetrics(projectId, request, Long.class, API_KEY,
                    WORKSPACE_NAME);

            assertThat(actual).isEqualTo(expected);
        }
    }

    @Nested
    @DisplayName("Thread metric placement")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class ThreadMetricPlacementTest {

        Stream<Arguments> everyThreadMetricBucketsByTraceIdTime() {
            return Arrays.stream(TimeInterval.values())
                    .filter(interval -> interval != TimeInterval.TOTAL)
                    .flatMap(interval -> Stream.of(MetricType.THREAD_COUNT, MetricType.THREAD_DURATION,
                            MetricType.THREAD_AVERAGE_DURATION, MetricType.THREAD_COST,
                            MetricType.THREAD_FEEDBACK_SCORES)
                            .flatMap(metricType -> Stream.of(false, true)
                                    .map(openEnded -> Arguments.of(interval, metricType, openEnded))));
        }

        @ParameterizedTest(name = "{0}, {1}, open-ended: {2}")
        @MethodSource
        @DisplayName("every thread metric puts a thread in the bucket its trace id was minted in, not the one it started in, with or without an end")
        void everyThreadMetricBucketsByTraceIdTime(TimeInterval interval, MetricType metricType, boolean openEnded) {
            mockTargetWorkspace();

            Instant marker = getIntervalStart(interval);
            String projectName = RandomStringUtils.secure().nextAlphabetic(10);
            var projectId = projectResourceClient.createProject(projectName, API_KEY, WORKSPACE_NAME);

            Instant startedAt = subtract(marker, TIME_BUCKET_3, interval);
            Instant mintedAt = subtract(marker, TIME_BUCKET_1, interval);
            String threadId = RandomStringUtils.secure().nextAlphabetic(10);
            Trace trace = factory.manufacturePojo(Trace.class).toBuilder()
                    .id(idGenerator.generateId(mintedAt))
                    .projectName(projectName)
                    .threadId(threadId)
                    .startTime(startedAt)
                    .endTime(startedAt.plusMillis(500))
                    .build();
            traceResourceClient.batchCreateTraces(List.of(trace), API_KEY, WORKSPACE_NAME);
            spanResourceClient.batchCreateSpans(List.of(factory.manufacturePojo(Span.class).toBuilder()
                    .projectName(projectName)
                    .traceId(trace.id())
                    .startTime(startedAt)
                    .totalEstimatedCost(BigDecimal.ONE)
                    .build()), API_KEY, WORKSPACE_NAME);
            Mono.delay(Duration.ofMillis(100)).block();
            traceResourceClient.closeTraceThreads(Set.of(threadId), null, projectName, API_KEY, WORKSPACE_NAME);
            traceResourceClient.threadFeedbackScores(List.of(factory.manufacturePojo(FeedbackScoreBatchItemThread.class)
                    .toBuilder()
                    .projectName(projectName)
                    .threadId(threadId)
                    .value(BigDecimal.ONE)
                    .build()), API_KEY, WORKSPACE_NAME);

            var response = projectMetricsResourceClient.getProjectMetrics(projectId, ProjectMetricRequest.builder()
                    .metricType(metricType)
                    .interval(interval)
                    .intervalStart(subtract(marker, TIME_BUCKET_4, interval))
                    .intervalEnd(openEnded ? null : Instant.now())
                    .build(), BigDecimal.class, API_KEY, WORKSPACE_NAME);

            assertThat(response.results()).isNotEmpty().allSatisfy(series -> assertThat(series.data())
                    .filteredOn(point -> point.value() != null && point.value().signum() != 0)
                    .extracting(DataPoint::time)
                    .containsExactly(mintedAt));
        }

        Stream<Arguments> threadActiveInTwoBucketsIsPlacedOnceAtItsFirstTrace() {
            return Arrays.stream(TimeInterval.values())
                    .filter(interval -> interval != TimeInterval.TOTAL)
                    .flatMap(interval -> Stream.of(
                            Arguments.of(interval, MetricType.THREAD_COUNT, BigDecimal.ONE),
                            Arguments.of(interval, MetricType.THREAD_COST, BigDecimal.TWO)));
        }

        @ParameterizedTest(name = "{0}, {1}")
        @MethodSource
        @DisplayName("a thread with traces in two buckets is placed once, in the bucket of its first trace, with all its traces")
        void threadActiveInTwoBucketsIsPlacedOnceAtItsFirstTrace(TimeInterval interval, MetricType metricType,
                BigDecimal expected) {
            mockTargetWorkspace();

            Instant marker = getIntervalStart(interval);
            String projectName = RandomStringUtils.secure().nextAlphabetic(10);
            var projectId = projectResourceClient.createProject(projectName, API_KEY, WORKSPACE_NAME);

            Instant firstTraceAt = subtract(marker, TIME_BUCKET_3, interval);
            String threadId = RandomStringUtils.secure().nextAlphabetic(10);
            List<Trace> traces = Stream.of(firstTraceAt, subtract(marker, TIME_BUCKET_1, interval))
                    .map(at -> factory.manufacturePojo(Trace.class).toBuilder()
                            .id(idGenerator.generateId(at))
                            .projectName(projectName)
                            .threadId(threadId)
                            .startTime(at)
                            .endTime(at.plusMillis(500))
                            .build())
                    .toList();
            traceResourceClient.batchCreateTraces(traces, API_KEY, WORKSPACE_NAME);
            spanResourceClient.batchCreateSpans(traces.stream()
                    .map(trace -> factory.manufacturePojo(Span.class).toBuilder()
                            .projectName(projectName)
                            .traceId(trace.id())
                            .startTime(trace.startTime())
                            .totalEstimatedCost(BigDecimal.ONE)
                            .build())
                    .toList(), API_KEY, WORKSPACE_NAME);
            Mono.delay(Duration.ofMillis(100)).block();
            traceResourceClient.closeTraceThreads(Set.of(threadId), null, projectName, API_KEY, WORKSPACE_NAME);

            var response = projectMetricsResourceClient.getProjectMetrics(projectId, ProjectMetricRequest.builder()
                    .metricType(metricType)
                    .interval(interval)
                    .intervalStart(subtract(marker, TIME_BUCKET_4, interval))
                    .intervalEnd(Instant.now())
                    .build(), BigDecimal.class, API_KEY, WORKSPACE_NAME);

            assertThat(response.results()).isNotEmpty().allSatisfy(series -> {
                var placed = series.data().stream()
                        .filter(point -> point.value() != null && point.value().signum() != 0)
                        .toList();
                assertThat(placed).extracting(DataPoint::time).containsExactly(firstTraceAt);
                assertThat(placed.getFirst().value()).isEqualByComparingTo(expected);
            });
        }
    }

    @Nested
    @DisplayName("Thread duration")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class ThreadDurationTest {

        @ParameterizedTest
        @EnumSource(value = TimeInterval.class, names = "TOTAL", mode = EnumSource.Mode.EXCLUDE)
        void happyPath(TimeInterval interval) {
            // setup
            mockTargetWorkspace();
            var projectName = RandomStringUtils.secure().nextAlphabetic(10);
            var projectId = projectResourceClient.createProject(
                    factory.manufacturePojo(Project.class).toBuilder().name(projectName).build(), API_KEY,
                    WORKSPACE_NAME);
            Instant marker = getIntervalStart(interval);

            // Create thread durations at different times
            List<BigDecimal> durationsMinus3 = createTracesWithThreadDuration(projectName,
                    subtract(marker, TIME_BUCKET_3, interval));
            List<BigDecimal> durationsMinus1 = createTracesWithThreadDuration(projectName,
                    subtract(marker, TIME_BUCKET_1, interval));
            List<BigDecimal> durationsCurrent = createTracesWithThreadDuration(projectName, marker);

            // SUT
            var durationMinus3 = Map.of(
                    ProjectMetricsDAO.NAME_THREAD_DURATION_P50, durationsMinus3.getFirst(),
                    ProjectMetricsDAO.NAME_THREAD_DURATION_P90, durationsMinus3.get(1),
                    ProjectMetricsDAO.NAME_THREAD_DURATION_P99, durationsMinus3.getLast());
            var durationMinus1 = Map.of(
                    ProjectMetricsDAO.NAME_THREAD_DURATION_P50, durationsMinus1.getFirst(),
                    ProjectMetricsDAO.NAME_THREAD_DURATION_P90, durationsMinus1.get(1),
                    ProjectMetricsDAO.NAME_THREAD_DURATION_P99, durationsMinus1.getLast());
            var durationCurrent = Map.of(
                    ProjectMetricsDAO.NAME_THREAD_DURATION_P50, durationsCurrent.getFirst(),
                    ProjectMetricsDAO.NAME_THREAD_DURATION_P90, durationsCurrent.get(1),
                    ProjectMetricsDAO.NAME_THREAD_DURATION_P99, durationsCurrent.getLast());

            getMetricsAndAssert(projectId, ProjectMetricRequest.builder()
                    .metricType(MetricType.THREAD_DURATION)
                    .interval(interval)
                    .intervalStart(subtract(marker, TIME_BUCKET_4, interval))
                    .intervalEnd(getIntervalEnd(marker, interval))
                    .build(), marker,
                    List.of(ProjectMetricsDAO.NAME_THREAD_DURATION_P50, ProjectMetricsDAO.NAME_THREAD_DURATION_P90,
                            ProjectMetricsDAO.NAME_THREAD_DURATION_P99),
                    BigDecimal.class, durationMinus3, durationMinus1, durationCurrent);
        }

        @ParameterizedTest
        @MethodSource
        void happyPathWithFilter(Function<TraceThread, TraceThreadFilter> getFilter, List<Integer> expectedIndexes) {
            // setup
            mockTargetWorkspace();
            TimeInterval interval = TimeInterval.HOURLY;

            Instant marker = getIntervalStart(interval);
            String projectName = RandomStringUtils.secure().nextAlphabetic(10);
            var projectId = projectResourceClient.createProject(projectName, API_KEY, WORKSPACE_NAME);

            // Create thread durations with specific patterns for filtering
            var tracesWithThreadDurationsMinus3 = createTraceThreads(projectName,
                    subtract(marker, TIME_BUCKET_3, interval), 5);
            var threadForFilterId = tracesWithThreadDurationsMinus3.getLeft().getFirst();

            var filteredDurationsMinus3 = calculateQuantiles(tracesWithThreadDurationsMinus3.getRight().subList(0, 1));
            var durationsMinus3 = calculateQuantiles(tracesWithThreadDurationsMinus3.getRight().subList(1,
                    tracesWithThreadDurationsMinus3.getRight().size()));

            var durationsMinus1 = createTracesWithThreadDuration(projectName,
                    subtract(marker, TIME_BUCKET_1, interval));
            var durationsCurrent = createTracesWithThreadDuration(projectName, marker);

            var filteredDurationMinus3 = Map.of(
                    ProjectMetricsDAO.NAME_THREAD_DURATION_P50, filteredDurationsMinus3.getFirst(),
                    ProjectMetricsDAO.NAME_THREAD_DURATION_P90, filteredDurationsMinus3.get(1),
                    ProjectMetricsDAO.NAME_THREAD_DURATION_P99, filteredDurationsMinus3.getLast());
            var restDurationMinus3 = Map.of(
                    ProjectMetricsDAO.NAME_THREAD_DURATION_P50, durationsMinus3.getFirst(),
                    ProjectMetricsDAO.NAME_THREAD_DURATION_P90, durationsMinus3.get(1),
                    ProjectMetricsDAO.NAME_THREAD_DURATION_P99, durationsMinus3.getLast());
            var durationMinus1 = Map.of(
                    ProjectMetricsDAO.NAME_THREAD_DURATION_P50, durationsMinus1.getFirst(),
                    ProjectMetricsDAO.NAME_THREAD_DURATION_P90, durationsMinus1.get(1),
                    ProjectMetricsDAO.NAME_THREAD_DURATION_P99, durationsMinus1.getLast());
            var durationCurrent = Map.of(
                    ProjectMetricsDAO.NAME_THREAD_DURATION_P50, durationsCurrent.getFirst(),
                    ProjectMetricsDAO.NAME_THREAD_DURATION_P90, durationsCurrent.get(1),
                    ProjectMetricsDAO.NAME_THREAD_DURATION_P99, durationsCurrent.getLast());

            var expectedValues = Arrays.asList(filteredDurationMinus3, restDurationMinus3,
                    durationMinus1, durationCurrent, null);

            var createdThread = traceResourceClient.getTraceThread(threadForFilterId, projectId, API_KEY,
                    WORKSPACE_NAME);

            // Add tags to the thread
            var update = factory.manufacturePojo(TraceThreadUpdate.class);
            traceResourceClient.updateThread(update, createdThread.threadModelId(), API_KEY, WORKSPACE_NAME, 204);

            // Add feedback scores to the thread
            var scores = PodamFactoryUtils.manufacturePojoList(factory, FeedbackScoreBatchItemThread.class)
                    .stream()
                    .map(score -> (FeedbackScoreBatchItemThread) score.toBuilder()
                            .threadId(createdThread.id())
                            .projectName(projectName)
                            .build())
                    .toList();
            traceResourceClient.threadFeedbackScores(scores, API_KEY, WORKSPACE_NAME);

            // get one more time, to have actual data for lastUpdatedAt
            var updatedThread = traceResourceClient.getTraceThread(threadForFilterId, projectId, API_KEY,
                    WORKSPACE_NAME);

            getMetricsAndAssert(projectId, ProjectMetricRequest.builder()
                    .metricType(MetricType.THREAD_DURATION)
                    .interval(interval)
                    .intervalStart(subtract(marker, TIME_BUCKET_4, interval))
                    .intervalEnd(getIntervalEnd(marker, interval))
                    .threadFilters(List.of(getFilter.apply(updatedThread)))
                    .build(), marker,
                    List.of(ProjectMetricsDAO.NAME_THREAD_DURATION_P50, ProjectMetricsDAO.NAME_THREAD_DURATION_P90,
                            ProjectMetricsDAO.NAME_THREAD_DURATION_P99),
                    BigDecimal.class,
                    expectedValues.get(expectedIndexes.get(0)),
                    expectedValues.get(expectedIndexes.get(1)),
                    expectedValues.get(expectedIndexes.get(2)));
        }

        Stream<Arguments> happyPathWithFilter() {
            return ProjectMetricsResourceTest.threadHappyPathWithFilterArguments();
        }

        @ParameterizedTest
        @EnumSource(value = TimeInterval.class, names = "TOTAL", mode = EnumSource.Mode.EXCLUDE)
        void emptyData(TimeInterval interval) {
            // setup
            mockTargetWorkspace();
            var projectName = RandomStringUtils.secure().nextAlphabetic(10);
            var projectId = projectResourceClient.createProject(
                    factory.manufacturePojo(Project.class).toBuilder().name(projectName).build(), API_KEY,
                    WORKSPACE_NAME);

            Instant marker = getIntervalStart(interval);

            // SUT
            getAndAssertEmpty(projectId, interval, marker);
        }

        private List<BigDecimal> createTracesWithThreadDuration(String projectName, Instant marker) {
            var threadDurations = createTraceThreads(projectName, marker, null).getRight();

            return calculateQuantiles(threadDurations);
        }

        private List<BigDecimal> calculateQuantiles(List<Double> threadDurations) {
            return StatsUtils.calculateQuantiles(threadDurations,
                    List.of(0.50, 0.90, 0.99));
        }

        private Pair<List<String>, List<Double>> createTraceThreads(String projectName, Instant marker,
                Integer tracesCount) {
            // Create different threads with different durations
            List<String> threadIds = IntStream.range(0, 3)
                    .mapToObj(i -> RandomStringUtils.secure().nextAlphabetic(10))
                    .toList();

            List<Double> threadDurations = new ArrayList<>();
            List<Trace> allTraces = new ArrayList<>();

            // Create traces with specific durations for each thread
            for (int i = 0; i < threadIds.size(); i++) {
                String threadId = threadIds.get(i);

                // Different thread duration patterns: increasing durations
                int baseDurationMs = randomThreadDurationMs(i, tracesCount != null && i == 0);
                int numTraces = 2 + i; // Variable number of traces per thread

                Instant threadStartTime = marker.plusMillis(i * 100L); // Space threads apart
                Instant threadEndTime = threadStartTime.plusMillis(baseDurationMs);

                // Create multiple traces within the thread
                List<Trace> traces = IntStream.range(0, tracesCount != null && i == 0 ? tracesCount : numTraces) // needed for number of messages filter
                        .mapToObj(j -> {
                            // First trace starts at thread start time
                            Instant traceStart = j == 0 ? threadStartTime : threadStartTime.plusMillis(j * 50L);
                            // Last trace ends at thread end time, others have shorter durations
                            Instant traceEnd = j == (numTraces - 1) ? threadEndTime : traceStart.plusMillis(100);

                            return factory.manufacturePojo(Trace.class).toBuilder()
                                    .id(idGenerator.generateId(traceStart))
                                    .projectName(projectName)
                                    .threadId(threadId)
                                    .startTime(traceStart)
                                    .endTime(traceEnd)
                                    .build();
                        })
                        .toList();

                allTraces.addAll(traces);

                // Calculate actual thread duration: (last trace end time) - (first trace start time)
                threadDurations.add(threadStartTime.until(threadEndTime, ChronoUnit.MICROS) / 1000.0);
            }

            if (tracesCount != null) {
                batchCreateTracesStartingWithThread(projectName, allTraces, threadIds.getFirst());
            } else {
                traceResourceClient.batchCreateTraces(allTraces, API_KEY, WORKSPACE_NAME);
            }

            Mono.delay(Duration.ofMillis(100)).block(); // wait for threads to be indexed

            // Close threads to ensure they are written to the trace_threads table
            traceResourceClient.closeTraceThreads(Set.copyOf(threadIds), null, projectName, API_KEY, WORKSPACE_NAME);

            return Pair.of(threadIds, threadDurations);
        }

        private void getAndAssertEmpty(UUID projectId, TimeInterval interval, Instant marker) {
            Map<String, BigDecimal> empty = new HashMap<>();
            empty.put(ProjectMetricsDAO.NAME_THREAD_DURATION_P50, null);
            empty.put(ProjectMetricsDAO.NAME_THREAD_DURATION_P90, null);
            empty.put(ProjectMetricsDAO.NAME_THREAD_DURATION_P99, null);

            getMetricsAndAssert(projectId, ProjectMetricRequest.builder()
                    .metricType(MetricType.THREAD_DURATION)
                    .interval(interval)
                    .intervalStart(subtract(marker, TIME_BUCKET_4, interval))
                    .intervalEnd(getIntervalEnd(marker, interval))
                    .build(), marker,
                    List.of(ProjectMetricsDAO.NAME_THREAD_DURATION_P50, ProjectMetricsDAO.NAME_THREAD_DURATION_P90,
                            ProjectMetricsDAO.NAME_THREAD_DURATION_P99),
                    BigDecimal.class, empty, empty, empty);
        }
    }

    private List<String> mintThreadRowIdsNow(UUID projectId, int threadCount) {
        List<String> threadIds = IntStream.range(0, threadCount)
                .mapToObj(i -> RandomStringUtils.secure().nextAlphabetic(10))
                .toList();

        threadIds.forEach(threadId -> traceResourceClient.openTraceThread(threadId, projectId, null, API_KEY,
                WORKSPACE_NAME));

        return threadIds;
    }

    // Threads created by one batch can get the same created_at, so the thread a filter test looks for goes in alone,
    // and its row is awaited before any other thread is created.
    private void batchCreateTracesStartingWithThread(String projectName, List<Trace> traces, String threadId) {
        Map<Boolean, List<Trace>> tracesByIsTarget = traces.stream()
                .collect(Collectors.partitioningBy(trace -> trace.threadId().equals(threadId)));

        traceResourceClient.batchCreateTraces(tracesByIsTarget.get(true), API_KEY, WORKSPACE_NAME);

        UUID projectId = projectResourceClient.getByName(projectName, API_KEY, WORKSPACE_NAME).id();
        Awaitility.await()
                .atMost(Duration.ofSeconds(10))
                .pollInterval(Duration.ofMillis(100))
                .untilAsserted(() -> assertThat(traceResourceClient
                        .getTraceThread(threadId, projectId, API_KEY, WORKSPACE_NAME).threadModelId()).isNotNull());

        traceResourceClient.batchCreateTraces(tracesByIsTarget.get(false), API_KEY, WORKSPACE_NAME);
    }

    private Instant getThreadRowMintedAt(String threadId, UUID projectId) {
        return RetentionUtils.extractInstant(
                traceResourceClient.getTraceThread(threadId, projectId, API_KEY, WORKSPACE_NAME).threadModelId());
    }

    private String createThreadWhoseTracesAllCarryTheEpochSentinel(UUID projectId, String projectName,
            Instant traceIdsMintedAt) {
        String threadId = mintThreadRowIdsNow(projectId, 1).getFirst();

        List<Trace> traces = IntStream.range(0, 2)
                .mapToObj(i -> factory.manufacturePojo(Trace.class).toBuilder()
                        .id(idGenerator.generateId(traceIdsMintedAt.plusMillis(i)))
                        .projectName(projectName)
                        .threadId(threadId)
                        .startTime(Instant.EPOCH)
                        .endTime(traceIdsMintedAt.plusMillis(500L * (i + 1)))
                        .build())
                .toList();

        traceResourceClient.batchCreateTraces(traces, API_KEY, WORKSPACE_NAME);
        Mono.delay(Duration.ofMillis(100)).block();
        traceResourceClient.closeTraceThreads(Set.of(threadId), null, projectName, API_KEY, WORKSPACE_NAME);

        return threadId;
    }

    private <T extends Number> void getMetricsAndAssert(
            UUID projectId, ProjectMetricRequest request, Instant marker, List<String> names, Class<T> aClass,
            Map<String, T> minus3, Map<String, T> minus1, Map<String, T> current) {
        var response = projectMetricsResourceClient.getProjectMetrics(projectId, request, aClass, API_KEY,
                WORKSPACE_NAME);

        var expected = createExpected(marker, request.interval(), names, minus3, minus1, current, request.metricType(),
                aClass);

        // assertions
        assertThat(response.projectId()).isEqualTo(projectId);
        assertThat(response.metricType()).isEqualTo(request.metricType());
        assertThat(response.interval()).isEqualTo(request.interval());
        assertThat(response.results()).hasSize(names.size());

        assertThat(response.results()).hasSize(expected.size());
        assertThat(response.results())
                .usingRecursiveComparison()
                .withComparatorForType(StatsUtils::bigDecimalComparator, BigDecimal.class)
                .ignoringCollectionOrder()
                .isEqualTo(expected);
    }

    @SuppressWarnings("unchecked")
    private static <T extends Number> List<ProjectMetricResponse.Results<T>> createExpected(
            Instant marker, TimeInterval interval, List<String> names, Map<String, T> dataMinus3,
            Map<String, T> dataMinus1, Map<String, T> dataNow, MetricType metricType, Class<T> valueClass) {
        // Count/accumulation metrics should return 0 instead of null for empty buckets
        boolean shouldReturnZero = metricType == MetricType.TRACE_COUNT ||
                metricType == MetricType.THREAD_COUNT ||
                metricType == MetricType.SPAN_COUNT ||
                metricType == MetricType.GUARDRAILS_FAILED_COUNT ||
                metricType == MetricType.TOKEN_USAGE ||
                metricType == MetricType.COST ||
                metricType == MetricType.SPAN_TOKEN_USAGE ||
                metricType == MetricType.TRACE_ERROR_RATE ||
                metricType == MetricType.SPAN_COST ||
                metricType == MetricType.SPAN_ERROR_RATE ||
                metricType == MetricType.THREAD_COST;

        return names.stream()
                .map(name -> {
                    T valueMinus3 = dataMinus3 == null ? null : dataMinus3.get(name);
                    T valueMinus1 = dataMinus1 == null ? null : dataMinus1.get(name);
                    T valueNow = dataNow == null ? null : dataNow.get(name);

                    // Determine the zero value based on the expected class type
                    T zeroValue = null;
                    if (shouldReturnZero) {
                        if (valueClass == Long.class) {
                            zeroValue = (T) Long.valueOf(0L);
                        } else if (valueClass == Integer.class) {
                            zeroValue = (T) Integer.valueOf(0);
                        } else if (valueClass == BigDecimal.class) {
                            zeroValue = (T) BigDecimal.ZERO;
                        }
                    }

                    T zero = zeroValue;
                    var expectedUsage = Arrays.asList(
                            shouldReturnZero ? zero : null,
                            valueMinus3 == null && shouldReturnZero ? zero : valueMinus3,
                            shouldReturnZero ? zero : null,
                            valueMinus1 == null && shouldReturnZero ? zero : valueMinus1,
                            valueNow == null && shouldReturnZero ? zero : valueNow);

                    return ProjectMetricResponse.Results.<T>builder()
                            .name(name)
                            .data(IntStream.range(0, expectedUsage.size())
                                    .mapToObj(i -> DataPoint.<T>builder()
                                            .time(subtract(marker, expectedUsage.size() - i - 1, interval))
                                            .value(expectedUsage.get(i)).build())
                                    .toList())
                            .build();
                }).toList();
    }

    private static BigDecimal calcAverage(List<BigDecimal> scores) {
        BigDecimal sum = scores.stream()
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        return sum.divide(new BigDecimal(scores.size()), RoundingMode.UP);
    }

    private static Instant subtract(Instant instant, int count, TimeInterval interval) {
        if (interval == TimeInterval.WEEKLY) {
            count *= 7;
        }

        return instant.minus(count, interval == TimeInterval.HOURLY ? ChronoUnit.HOURS : ChronoUnit.DAYS);
    }

    private static Instant getIntervalStart(TimeInterval interval) {
        if (interval == TimeInterval.WEEKLY) {
            return findLastMonday(LocalDate.now(ZoneId.of("UTC"))).atStartOfDay(ZoneId.of("UTC")).toInstant();
        }

        return Instant.now().truncatedTo(interval == TimeInterval.HOURLY ? ChronoUnit.HOURS : ChronoUnit.DAYS);
    }

    /**
     * The request ends with the marker's bucket, not at the time of the call: a second reading of the clock can fall
     * in the next bucket, or so early in the marker's bucket that the data the test created there comes after the end.
     */
    private static Instant getIntervalEnd(Instant marker, TimeInterval interval) {
        return subtract(marker, -1, interval).minusMillis(1);
    }

    private static LocalDate findLastMonday(LocalDate today) {
        if (today.getDayOfWeek() == DayOfWeek.MONDAY) {
            return today;
        }

        return today.minusDays(today.getDayOfWeek().getValue() - DayOfWeek.MONDAY.getValue());
    }

    private List<FeedbackScore> feedbackScoresMapper(List<FeedbackScoreBatchItem> items) {
        return items.stream()
                .map(item -> factory.manufacturePojo(FeedbackScore.class).toBuilder()
                        .name(item.name())
                        .value(item.value())
                        .reason(item.reason())
                        .categoryName(item.categoryName())
                        .source(item.source())
                        .build())
                .toList();
    }

    static Stream<Arguments> happyPathWithFilterArguments() {
        return Stream.of(Arguments.of(
                (Function<Trace, TraceFilter>) trace -> TraceFilter.builder()
                        .field(TraceField.ID)
                        .operator(EQUAL)
                        .value(trace.id().toString())
                        .build(),
                Arrays.asList(0, 5, 5)),
                Arguments.of(
                        (Function<Trace, TraceFilter>) trace -> TraceFilter.builder()
                                .field(TraceField.NAME)
                                .operator(EQUAL)
                                .value(trace.name())
                                .build(),
                        Arrays.asList(0, 5, 5)),
                Arguments.of(
                        (Function<Trace, TraceFilter>) trace -> TraceFilter.builder()
                                .field(TraceField.NAME)
                                .operator(NOT_EQUAL)
                                .value(trace.name())
                                .build(),
                        Arrays.asList(1, 3, 4)),
                Arguments.of(
                        (Function<Trace, TraceFilter>) trace -> TraceFilter.builder()
                                .field(TraceField.START_TIME)
                                .operator(EQUAL)
                                .value(trace.startTime().toString())
                                .build(),
                        Arrays.asList(0, 5, 5)),
                Arguments.of(
                        (Function<Trace, TraceFilter>) trace -> TraceFilter.builder()
                                .field(TraceField.END_TIME)
                                .operator(EQUAL)
                                .value(trace.endTime().toString())
                                .build(),
                        Arrays.asList(0, 5, 5)),
                Arguments.of(
                        (Function<Trace, TraceFilter>) trace -> TraceFilter.builder()
                                .field(TraceField.INPUT)
                                .operator(EQUAL)
                                .value(trace.input().toString())
                                .build(),
                        Arrays.asList(0, 5, 5)),
                Arguments.of(
                        (Function<Trace, TraceFilter>) trace -> TraceFilter.builder()
                                .field(TraceField.OUTPUT)
                                .operator(EQUAL)
                                .value(trace.output().toString())
                                .build(),
                        Arrays.asList(0, 5, 5)),
                Arguments.of(
                        (Function<Trace, TraceFilter>) trace -> TraceFilter.builder()
                                .field(TraceField.CUSTOM)
                                .operator(EQUAL)
                                .value(trace.input().propertyStream().toList().getFirst().getValue().asText())
                                .key("input." + trace.input().propertyStream().toList().getFirst().getKey())
                                .build(),
                        Arrays.asList(0, 5, 5)),
                Arguments.of(
                        (Function<Trace, TraceFilter>) trace -> TraceFilter.builder()
                                .field(TraceField.CUSTOM)
                                .operator(EQUAL)
                                .value(trace.output().propertyStream().toList().getFirst().getValue().asText())
                                .key("output." + trace.output().propertyStream().toList().getFirst().getKey())
                                .build(),
                        Arrays.asList(0, 5, 5)),
                Arguments.of(
                        (Function<Trace, TraceFilter>) trace -> TraceFilter.builder()
                                .field(TraceField.METADATA)
                                .operator(EQUAL)
                                .value(trace.metadata().propertyStream().toList().getFirst().getValue().asText())
                                .key(trace.metadata().propertyStream().toList().getFirst().getKey())
                                .build(),
                        Arrays.asList(0, 5, 5)),
                Arguments.of(
                        (Function<Trace, TraceFilter>) trace -> TraceFilter.builder()
                                .field(TraceField.TAGS)
                                .operator(CONTAINS)
                                .value(trace.tags().stream().findFirst().orElse(""))
                                .build(),
                        Arrays.asList(0, 5, 5)),
                Arguments.of(
                        (Function<Trace, TraceFilter>) trace -> TraceFilter.builder()
                                .field(TraceField.DURATION)
                                .operator(GREATER_THAN)
                                .value(String.valueOf(Duration.of(3, ChronoUnit.HOURS).toMillis()))
                                .build(),
                        Arrays.asList(2, 5, 5)),
                Arguments.of(
                        (Function<Trace, TraceFilter>) trace -> TraceFilter.builder()
                                .field(TraceField.THREAD_ID)
                                .operator(EQUAL)
                                .value(trace.threadId())
                                .build(),
                        Arrays.asList(0, 5, 5)),
                Arguments.of(
                        (Function<Trace, TraceFilter>) trace -> TraceFilter.builder()
                                .field(TraceField.VISIBILITY_MODE)
                                .operator(EQUAL)
                                .value(VisibilityMode.DEFAULT.getValue())
                                .build(),
                        Arrays.asList(2, 3, 4)),
                Arguments.of(
                        (Function<Trace, TraceFilter>) trace -> TraceFilter.builder()
                                .field(TraceField.ERROR_INFO)
                                .operator(IS_NOT_EMPTY)
                                .value("")
                                .build(),
                        Arrays.asList(2, 3, 4)),
                Arguments.of(
                        (Function<Trace, TraceFilter>) trace -> TraceFilter.builder()
                                .field(TraceField.GUARDRAILS)
                                .operator(EQUAL)
                                .value(GuardrailResult.PASSED.getResult())
                                .build(),
                        Arrays.asList(0, 5, 5)),
                Arguments.of(
                        (Function<Trace, TraceFilter>) trace -> TraceFilter.builder()
                                .field(TraceField.FEEDBACK_SCORES)
                                .operator(EQUAL)
                                .key(trace.feedbackScores().getFirst().name())
                                .value(trace.feedbackScores().getFirst().value().toString())
                                .build(),
                        Arrays.asList(0, 5, 5)),
                Arguments.of(
                        (Function<Trace, TraceFilter>) trace -> TraceFilter.builder()
                                .field(TraceField.FEEDBACK_SCORES)
                                .operator(IS_EMPTY)
                                .key(trace.feedbackScores().getFirst().name())
                                .value("")
                                .build(),
                        Arrays.asList(1, 3, 4)));
    }

    static Stream<Arguments> threadHappyPathWithFilterArguments() {
        return Stream.of(Arguments.of(
                (Function<TraceThread, TraceThreadFilter>) thread -> TraceThreadFilter.builder()
                        .field(TraceThreadField.ID)
                        .operator(EQUAL)
                        .value(thread.id())
                        .build(),
                Arrays.asList(0, 4, 4)),
                Arguments.of(
                        (Function<TraceThread, TraceThreadFilter>) thread -> TraceThreadFilter.builder()
                                .field(TraceThreadField.ID)
                                .operator(NOT_EQUAL)
                                .value(thread.id())
                                .build(),
                        Arrays.asList(1, 2, 3)),
                Arguments.of(
                        (Function<TraceThread, TraceThreadFilter>) thread -> TraceThreadFilter.builder()
                                .field(TraceThreadField.FIRST_MESSAGE)
                                .operator(EQUAL)
                                .value(thread.firstMessage().toString())
                                .build(),
                        Arrays.asList(0, 4, 4)),
                Arguments.of(
                        (Function<TraceThread, TraceThreadFilter>) thread -> TraceThreadFilter.builder()
                                .field(TraceThreadField.LAST_MESSAGE)
                                .operator(EQUAL)
                                .value(thread.lastMessage().toString())
                                .build(),
                        Arrays.asList(0, 4, 4)),
                Arguments.of(
                        (Function<TraceThread, TraceThreadFilter>) thread -> TraceThreadFilter.builder()
                                .field(TraceThreadField.NUMBER_OF_MESSAGES)
                                .operator(EQUAL)
                                .value(String.valueOf(thread.numberOfMessages()))
                                .build(),
                        Arrays.asList(0, 4, 4)),
                Arguments.of(
                        (Function<TraceThread, TraceThreadFilter>) thread -> TraceThreadFilter.builder()
                                .field(TraceThreadField.DURATION)
                                .operator(EQUAL)
                                .value(BigDecimal.valueOf(thread.duration()).toPlainString())
                                .build(),
                        Arrays.asList(0, 4, 4)),
                Arguments.of(
                        (Function<TraceThread, TraceThreadFilter>) thread -> TraceThreadFilter.builder()
                                .field(TraceThreadField.CREATED_AT)
                                .operator(EQUAL)
                                .value(thread.createdAt().toString())
                                .build(),
                        Arrays.asList(0, 4, 4)),
                Arguments.of(
                        (Function<TraceThread, TraceThreadFilter>) thread -> TraceThreadFilter.builder()
                                .field(TraceThreadField.LAST_UPDATED_AT)
                                .operator(EQUAL)
                                .value(thread.lastUpdatedAt().toString())
                                .build(),
                        Arrays.asList(0, 4, 4)),
                Arguments.of(
                        (Function<TraceThread, TraceThreadFilter>) thread -> TraceThreadFilter.builder()
                                .field(TraceThreadField.START_TIME)
                                .operator(EQUAL)
                                .value(thread.startTime().toString())
                                .build(),
                        Arrays.asList(0, 4, 4)),
                Arguments.of(
                        (Function<TraceThread, TraceThreadFilter>) thread -> TraceThreadFilter.builder()
                                .field(TraceThreadField.END_TIME)
                                .operator(EQUAL)
                                .value(thread.endTime().toString())
                                .build(),
                        Arrays.asList(0, 4, 4)),
                Arguments.of(
                        (Function<TraceThread, TraceThreadFilter>) thread -> TraceThreadFilter.builder()
                                .field(TraceThreadField.STATUS)
                                .operator(EQUAL)
                                .value(ACTIVE.getValue())
                                .build(),
                        Arrays.asList(4, 4, 4)),
                Arguments.of(
                        (Function<TraceThread, TraceThreadFilter>) thread -> TraceThreadFilter.builder()
                                .field(TraceThreadField.TAGS)
                                .operator(CONTAINS)
                                .value(thread.tags().stream().findFirst().orElse(""))
                                .build(),
                        Arrays.asList(0, 4, 4)),
                Arguments.of(
                        (Function<TraceThread, TraceThreadFilter>) thread -> TraceThreadFilter.builder()
                                .field(TraceThreadField.FEEDBACK_SCORES)
                                .operator(EQUAL)
                                .key(thread.feedbackScores().getFirst().name())
                                .value(thread.feedbackScores().getFirst().value().toString())
                                .build(),
                        Arrays.asList(0, 4, 4)),
                Arguments.of(
                        (Function<TraceThread, TraceThreadFilter>) thread -> TraceThreadFilter.builder()
                                .field(TraceThreadField.FEEDBACK_SCORES)
                                .operator(IS_EMPTY)
                                .key(thread.feedbackScores().getFirst().name())
                                .value("")
                                .build(),
                        Arrays.asList(1, 2, 3)));
    }

    // Thread i of a bucket lasts (i + 1) * 300 ms plus up to 199 ms, so the first threads of two buckets can tie.
    // The thread a filter test looks for takes the gap above that band: a duration no other thread of the project has.
    private static int randomThreadDurationMs(int threadIndex, boolean filterTarget) {
        return (threadIndex + 1) * 300 + (filterTarget ? 200 + RANDOM.nextInt(100) : RANDOM.nextInt(200));
    }

    private static final BigDecimal SDK_THREAD_COST = BigDecimal.valueOf(1);
    private static final BigDecimal OTHER_SOURCE_THREAD_COST = BigDecimal.valueOf(3);
    private static final BigDecimal MIXED_THREAD_SDK_TRACE_COST = BigDecimal.valueOf(5);
    private static final BigDecimal MIXED_THREAD_OTHER_SOURCE_TRACE_COST = BigDecimal.valueOf(7);

    private static TraceThreadFilter sdkSourceThreadFilter() {
        return TraceThreadFilter.builder()
                .field(TraceThreadField.SOURCE)
                .operator(EQUAL)
                .value(Source.SDK.getValue())
                .build();
    }

    private void createSdkOtherSourceAndMixedThreads(String projectName, Instant ranAt, Source otherSource) {
        String sdkThreadId = RandomStringUtils.secure().nextAlphabetic(10);
        String otherSourceThreadId = RandomStringUtils.secure().nextAlphabetic(10);
        String mixedThreadId = RandomStringUtils.secure().nextAlphabetic(10);

        List<Pair<Trace, BigDecimal>> tracesWithCost = List.of(
                Pair.of(buildThreadTrace(projectName, sdkThreadId, Source.SDK, ranAt.plusMillis(1)),
                        SDK_THREAD_COST),
                Pair.of(buildThreadTrace(projectName, otherSourceThreadId, otherSource, ranAt.plusMillis(2)),
                        OTHER_SOURCE_THREAD_COST),
                Pair.of(buildThreadTrace(projectName, mixedThreadId, Source.SDK, ranAt.plusMillis(3)),
                        MIXED_THREAD_SDK_TRACE_COST),
                Pair.of(buildThreadTrace(projectName, mixedThreadId, otherSource, ranAt.plusMillis(4)),
                        MIXED_THREAD_OTHER_SOURCE_TRACE_COST));

        List<Span> spans = tracesWithCost.stream()
                .map(traceWithCost -> factory.manufacturePojo(Span.class).toBuilder()
                        .id(idGenerator.generateId(traceWithCost.getLeft().startTime()))
                        .projectName(projectName)
                        .traceId(traceWithCost.getLeft().id())
                        .startTime(traceWithCost.getLeft().startTime())
                        .totalEstimatedCost(traceWithCost.getRight())
                        .build())
                .toList();

        traceResourceClient.batchCreateTraces(tracesWithCost.stream().map(Pair::getLeft).toList(), API_KEY,
                WORKSPACE_NAME);
        spanResourceClient.batchCreateSpans(spans, API_KEY, WORKSPACE_NAME);

        // Closing a thread whose row is not written yet writes it with an id of about now, not of its first trace.
        UUID projectId = projectResourceClient.getByName(projectName, API_KEY, WORKSPACE_NAME).id();
        Awaitility.await()
                .atMost(Duration.ofSeconds(10))
                .pollInterval(Duration.ofMillis(100))
                .untilAsserted(() -> assertThat(List.of(sdkThreadId, otherSourceThreadId, mixedThreadId))
                        .allSatisfy(threadId -> assertThat(traceResourceClient
                                .getTraceThread(threadId, projectId, API_KEY, WORKSPACE_NAME).threadModelId())
                                .isNotNull()));

        traceResourceClient.closeTraceThreads(Set.of(sdkThreadId, otherSourceThreadId, mixedThreadId), null,
                projectName, API_KEY, WORKSPACE_NAME);
    }

    private Trace buildThreadTrace(String projectName, String threadId, Source source, Instant startTime) {
        return factory.manufacturePojo(Trace.class).toBuilder()
                .id(idGenerator.generateId(startTime))
                .projectName(projectName)
                .threadId(threadId)
                .source(source)
                .startTime(startTime)
                .build();
    }

    private UUID createThreadAnnotationQueue(UUID projectId, Set<UUID> threadModelIds) {
        var annotationQueue = factory.manufacturePojo(AnnotationQueue.class).toBuilder()
                .projectId(projectId)
                .scope(AnnotationQueue.AnnotationScope.THREAD)
                .build();

        annotationQueuesResourceClient.createAnnotationQueueBatch(new LinkedHashSet<>(List.of(annotationQueue)),
                API_KEY, WORKSPACE_NAME, HttpStatus.SC_NO_CONTENT);
        annotationQueuesResourceClient.addItemsToAnnotationQueue(annotationQueue.id(), threadModelIds, API_KEY,
                WORKSPACE_NAME, HttpStatus.SC_NO_CONTENT);

        return annotationQueue.id();
    }

    static Stream<Arguments> spanHappyPathWithFilterArguments() {
        return Stream.of(Arguments.of(
                (Function<Span, SpanFilter>) span -> SpanFilter.builder()
                        .field(SpanField.ID)
                        .operator(EQUAL)
                        .value(span.id().toString())
                        .build(),
                Arrays.asList(0, 5, 5)),
                Arguments.of(
                        (Function<Span, SpanFilter>) span -> SpanFilter.builder()
                                .field(SpanField.NAME)
                                .operator(EQUAL)
                                .value(span.name())
                                .build(),
                        Arrays.asList(0, 5, 5)),
                Arguments.of(
                        (Function<Span, SpanFilter>) span -> SpanFilter.builder()
                                .field(SpanField.NAME)
                                .operator(NOT_EQUAL)
                                .value(span.name())
                                .build(),
                        Arrays.asList(1, 3, 4)),
                Arguments.of(
                        (Function<Span, SpanFilter>) span -> SpanFilter.builder()
                                .field(SpanField.START_TIME)
                                .operator(EQUAL)
                                .value(span.startTime().toString())
                                .build(),
                        Arrays.asList(0, 5, 5)),
                Arguments.of(
                        (Function<Span, SpanFilter>) span -> SpanFilter.builder()
                                .field(SpanField.END_TIME)
                                .operator(EQUAL)
                                .value(span.endTime().toString())
                                .build(),
                        Arrays.asList(0, 5, 5)),
                Arguments.of(
                        (Function<Span, SpanFilter>) span -> SpanFilter.builder()
                                .field(SpanField.INPUT)
                                .operator(EQUAL)
                                .value(span.input().toString())
                                .build(),
                        Arrays.asList(0, 5, 5)),
                Arguments.of(
                        (Function<Span, SpanFilter>) span -> SpanFilter.builder()
                                .field(SpanField.OUTPUT)
                                .operator(EQUAL)
                                .value(span.output().toString())
                                .build(),
                        Arrays.asList(0, 5, 5)),
                Arguments.of(
                        (Function<Span, SpanFilter>) span -> SpanFilter.builder()
                                .field(SpanField.FEEDBACK_SCORES)
                                .operator(EQUAL)
                                .key("score1")
                                .value("1.0")
                                .build(),
                        Arrays.asList(0, 5, 5)),
                Arguments.of(
                        (Function<Span, SpanFilter>) span -> SpanFilter.builder()
                                .field(SpanField.FEEDBACK_SCORES)
                                .operator(IS_EMPTY)
                                .key("score2")
                                .value("")
                                .build(),
                        Arrays.asList(1, 3, 4)),
                // No trace is logged for these spans, so every span is an orphan
                Arguments.of(
                        (Function<Span, SpanFilter>) span -> SpanFilter.builder()
                                .field(SpanField.TRACE)
                                .operator(IS_EMPTY)
                                .value("")
                                .build(),
                        List.of(2, 3, 4)));
    }

    @Nested
    @DisplayName("Span count")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class SpanCountTest {

        @ParameterizedTest
        @EnumSource(value = TimeInterval.class, names = "TOTAL", mode = EnumSource.Mode.EXCLUDE)
        void happyPath(TimeInterval interval) {
            // setup
            mockTargetWorkspace();

            Instant marker = getIntervalStart(interval);
            String projectName = RandomStringUtils.secure().nextAlphabetic(10);
            var projectId = projectResourceClient.createProject(projectName, API_KEY, WORKSPACE_NAME);

            // create spans in several buckets
            var expected = List.of(3, 2, 1);
            createSpansForCount(projectName, subtract(marker, TIME_BUCKET_3, interval), expected.getFirst());
            createSpansForCount(projectName, subtract(marker, TIME_BUCKET_1, interval), expected.get(1));
            createSpansForCount(projectName, marker, expected.getLast());

            getMetricsAndAssert(projectId, ProjectMetricRequest.builder()
                    .metricType(MetricType.SPAN_COUNT)
                    .interval(interval)
                    .intervalStart(subtract(marker, TIME_BUCKET_4, interval))
                    .intervalEnd(getIntervalEnd(marker, interval))
                    .build(), marker, List.of("spans"), Integer.class,
                    Map.of("spans", expected.getFirst()),
                    Map.of("spans", expected.get(1)),
                    Map.of("spans", expected.getLast()));
        }

        @ParameterizedTest
        @MethodSource
        void happyPathWithFilter(Function<Span, SpanFilter> getFilter, List<Integer> expectedIndexes) {
            // setup
            mockTargetWorkspace();
            TimeInterval interval = TimeInterval.HOURLY;

            Instant marker = getIntervalStart(interval);
            String projectName = RandomStringUtils.secure().nextAlphabetic(10);
            var projectId = projectResourceClient.createProject(projectName, API_KEY, WORKSPACE_NAME);

            // create spans in several buckets
            var expected = List.of(3, 2, 1);
            var spans = createSpansForCount(projectName, subtract(marker, TIME_BUCKET_3, interval),
                    expected.getFirst());
            // allow one empty hour
            createSpansForCount(projectName, subtract(marker, TIME_BUCKET_1, interval), expected.get(1));
            createSpansForCount(projectName, marker, expected.getLast());

            // create feedback scores for the first bucket spans
            List<FeedbackScoreBatchItem> scores = List
                    .of(factory.manufacturePojo(FeedbackScoreBatchItem.class).toBuilder()
                            .id(spans.getFirst().id())
                            .name("score1")
                            .value(BigDecimal.ONE)
                            .projectName(projectName)
                            .build(),
                            factory.manufacturePojo(FeedbackScoreBatchItem.class).toBuilder()
                                    .id(spans.getFirst().id())
                                    .name("score2")
                                    .value(BigDecimal.ONE)
                                    .projectName(projectName)
                                    .build());

            spanResourceClient.feedbackScores(scores, API_KEY, WORKSPACE_NAME);

            var expectedValues = Arrays.asList(1, 2, 3, 2, 1, null);

            getMetricsAndAssert(projectId, ProjectMetricRequest.builder()
                    .metricType(MetricType.SPAN_COUNT)
                    .interval(interval)
                    .intervalStart(subtract(marker, TIME_BUCKET_4, interval))
                    .intervalEnd(getIntervalEnd(marker, interval))
                    .spanFilters(List.of(getFilter.apply(spans.getFirst())))
                    .build(), marker, List.of("spans"), Integer.class,
                    singletonMap("spans", expectedValues.get(expectedIndexes.get(0))),
                    singletonMap("spans", expectedValues.get(expectedIndexes.get(1))),
                    singletonMap("spans", expectedValues.get(expectedIndexes.get(2))));
        }

        Stream<Arguments> happyPathWithFilter() {
            return ProjectMetricsResourceTest.spanHappyPathWithFilterArguments();
        }

        Stream<Arguments> happyPathWithTraceFilter() {
            return Stream.of(TimeInterval.HOURLY, TimeInterval.DAILY, TimeInterval.WEEKLY)
                    .flatMap(interval -> Stream.of(
                            Arguments.of(interval, IS_EMPTY, List.of(2, 1, 1)),
                            Arguments.of(interval, IS_NOT_EMPTY, List.of(1, 1, 1))));
        }

        @ParameterizedTest
        @MethodSource
        void happyPathWithTraceFilter(TimeInterval interval, Operator operator, List<Integer> expected) {
            // setup
            mockTargetWorkspace();

            Instant marker = getIntervalStart(interval);
            String projectName = RandomStringUtils.secure().nextAlphabetic(10);
            var projectId = projectResourceClient.createProject(projectName, API_KEY, WORKSPACE_NAME);

            // In each bucket, the first span is logged with its trace and the others are orphans
            createSpansWithOneTrace(projectName, subtract(marker, TIME_BUCKET_3, interval), 3);
            createSpansWithOneTrace(projectName, subtract(marker, TIME_BUCKET_1, interval), 2);
            createSpansWithOneTrace(projectName, marker, 2);

            getMetricsAndAssert(projectId, ProjectMetricRequest.builder()
                    .metricType(MetricType.SPAN_COUNT)
                    .interval(interval)
                    .intervalStart(subtract(marker, TIME_BUCKET_4, interval))
                    .intervalEnd(getIntervalEnd(marker, interval))
                    .spanFilters(List.of(SpanFilter.builder()
                            .field(SpanField.TRACE)
                            .operator(operator)
                            .value("")
                            .build()))
                    .build(), marker, List.of("spans"), Integer.class,
                    Map.of("spans", expected.getFirst()),
                    Map.of("spans", expected.get(1)),
                    Map.of("spans", expected.getLast()));
        }

        private void createSpansWithOneTrace(String projectName, Instant marker, int count) {
            var trace = factory.manufacturePojo(Trace.class).toBuilder()
                    .id(idGenerator.generateId(marker))
                    .projectName(projectName)
                    .startTime(marker)
                    .build();
            traceResourceClient.batchCreateTraces(List.of(trace), API_KEY, WORKSPACE_NAME);

            var spans = IntStream.range(0, count)
                    .mapToObj(i -> {
                        Instant spanStartTime = marker.plus(i, ChronoUnit.SECONDS);
                        return factory.manufacturePojo(Span.class).toBuilder()
                                .id(idGenerator.generateId(spanStartTime))
                                .traceId(i == 0 ? trace.id() : idGenerator.generateId(spanStartTime))
                                .projectName(projectName)
                                .startTime(spanStartTime)
                                .build();
                    })
                    .toList();
            spanResourceClient.batchCreateSpans(spans, API_KEY, WORKSPACE_NAME);
        }

        @ParameterizedTest
        @EnumSource(value = TimeInterval.class, names = "TOTAL", mode = EnumSource.Mode.EXCLUDE)
        void emptyData(TimeInterval interval) {
            // setup
            mockTargetWorkspace();

            Instant marker = getIntervalStart(interval);
            String projectName = RandomStringUtils.secure().nextAlphabetic(10);
            var projectId = projectResourceClient.createProject(projectName, API_KEY, WORKSPACE_NAME);

            Map<String, Integer> emptySpans = singletonMap("spans", null);

            getMetricsAndAssert(projectId, ProjectMetricRequest.builder()
                    .metricType(MetricType.SPAN_COUNT)
                    .interval(interval)
                    .intervalStart(subtract(marker, TIME_BUCKET_4, interval))
                    .intervalEnd(getIntervalEnd(marker, interval))
                    .build(), marker, List.of("spans"), Integer.class, emptySpans, emptySpans, emptySpans);
        }

        /**
         * Guards the project predicate in {@link com.comet.opik.domain.SpanMetricsQueries}' shared span-filtering CTE,
         * which is selected by a StringTemplate {@code <if(project_id)>} flag rather than spliced into the query text.
         * An unset flag renders the conditional as empty and only logs a warning, so a render path that forgets to set
         * it would silently drop the predicate and aggregate every project in the workspace.
         * <p>
         * Seeding a second project in the SAME workspace with a different span count is what makes that visible: with
         * the predicate present the counts below are returned as-is, and without it every bucket would also include the
         * other project's spans.
         */
        @ParameterizedTest
        @EnumSource(value = TimeInterval.class, names = "TOTAL", mode = EnumSource.Mode.EXCLUDE)
        void spanCountExcludesOtherProjectsInTheSameWorkspace(TimeInterval interval) {
            // setup
            mockTargetWorkspace();

            Instant marker = getIntervalStart(interval);

            String projectName = RandomStringUtils.secure().nextAlphabetic(10);
            var projectId = projectResourceClient.createProject(projectName, API_KEY, WORKSPACE_NAME);

            String otherProjectName = RandomStringUtils.secure().nextAlphabetic(10);
            projectResourceClient.createProject(otherProjectName, API_KEY, WORKSPACE_NAME);

            var expected = List.of(3, 2, 1);
            createSpansForCount(projectName, subtract(marker, TIME_BUCKET_3, interval), expected.getFirst());
            createSpansForCount(projectName, subtract(marker, TIME_BUCKET_1, interval), expected.get(1));
            createSpansForCount(projectName, marker, expected.getLast());

            // Same buckets, different counts — so a dropped predicate changes every bucket, not just the total.
            createSpansForCount(otherProjectName, subtract(marker, TIME_BUCKET_3, interval), 7);
            createSpansForCount(otherProjectName, subtract(marker, TIME_BUCKET_1, interval), 5);
            createSpansForCount(otherProjectName, marker, 4);

            getMetricsAndAssert(projectId, ProjectMetricRequest.builder()
                    .metricType(MetricType.SPAN_COUNT)
                    .interval(interval)
                    .intervalStart(subtract(marker, TIME_BUCKET_4, interval))
                    .intervalEnd(getIntervalEnd(marker, interval))
                    .build(), marker, List.of("spans"), Integer.class,
                    Map.of("spans", expected.getFirst()),
                    Map.of("spans", expected.get(1)),
                    Map.of("spans", expected.getLast()));
        }

        private List<Span> createSpansForCount(String projectName, Instant marker, int count) {
            List<Span> spans = IntStream.range(0, count)
                    .mapToObj(i -> {
                        Instant spanStartTime = marker.plus(i, ChronoUnit.SECONDS);
                        return factory.manufacturePojo(Span.class).toBuilder()
                                .id(idGenerator.generateId(spanStartTime))
                                .projectName(projectName)
                                .startTime(spanStartTime)
                                .build();
                    })
                    .toList();

            spanResourceClient.batchCreateSpans(spans, API_KEY, WORKSPACE_NAME);

            return spans;
        }
    }

    @Nested
    @DisplayName("Span duration")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class SpanDurationTest {

        @ParameterizedTest
        @EnumSource(value = TimeInterval.class, names = "TOTAL", mode = EnumSource.Mode.EXCLUDE)
        void happyPath(TimeInterval interval) {
            // setup
            mockTargetWorkspace();

            Instant marker = getIntervalStart(interval);
            String projectName = RandomStringUtils.secure().nextAlphabetic(10);
            var projectId = projectResourceClient.createProject(projectName, API_KEY, WORKSPACE_NAME);

            List<BigDecimal> durationsMinus3 = createSpansWithDuration(projectName,
                    subtract(marker, TIME_BUCKET_3, interval));
            List<BigDecimal> durationsMinus1 = createSpansWithDuration(projectName,
                    subtract(marker, TIME_BUCKET_1, interval));
            List<BigDecimal> durationsCurrent = createSpansWithDuration(projectName, marker);

            var durationMinus3 = Map.of(
                    ProjectMetricsDAO.SPAN_DURATION_PREFIX + "." + ProjectMetricsDAO.P50, durationsMinus3.get(0),
                    ProjectMetricsDAO.SPAN_DURATION_PREFIX + "." + ProjectMetricsDAO.P90, durationsMinus3.get(1),
                    ProjectMetricsDAO.SPAN_DURATION_PREFIX + "." + ProjectMetricsDAO.P99, durationsMinus3.getLast());
            var durationMinus1 = Map.of(
                    ProjectMetricsDAO.SPAN_DURATION_PREFIX + "." + ProjectMetricsDAO.P50, durationsMinus1.get(0),
                    ProjectMetricsDAO.SPAN_DURATION_PREFIX + "." + ProjectMetricsDAO.P90, durationsMinus1.get(1),
                    ProjectMetricsDAO.SPAN_DURATION_PREFIX + "." + ProjectMetricsDAO.P99, durationsMinus1.getLast());
            var durationCurrent = Map.of(
                    ProjectMetricsDAO.SPAN_DURATION_PREFIX + "." + ProjectMetricsDAO.P50, durationsCurrent.get(0),
                    ProjectMetricsDAO.SPAN_DURATION_PREFIX + "." + ProjectMetricsDAO.P90, durationsCurrent.get(1),
                    ProjectMetricsDAO.SPAN_DURATION_PREFIX + "." + ProjectMetricsDAO.P99, durationsCurrent.getLast());

            getMetricsAndAssert(
                    projectId,
                    ProjectMetricRequest.builder()
                            .metricType(MetricType.SPAN_DURATION)
                            .interval(interval)
                            .intervalStart(subtract(marker, TIME_BUCKET_4, interval))
                            .intervalEnd(getIntervalEnd(marker, interval))
                            .build(),
                    marker,
                    List.of(ProjectMetricsDAO.SPAN_DURATION_PREFIX + "." + ProjectMetricsDAO.P50,
                            ProjectMetricsDAO.SPAN_DURATION_PREFIX + "." + ProjectMetricsDAO.P90,
                            ProjectMetricsDAO.SPAN_DURATION_PREFIX + "." + ProjectMetricsDAO.P99),
                    BigDecimal.class,
                    durationMinus3,
                    durationMinus1,
                    durationCurrent);
        }

        @ParameterizedTest
        @MethodSource
        void happyPathWithFilter(Function<Span, SpanFilter> getFilter, List<Integer> expectedIndexes) {
            // setup
            mockTargetWorkspace();
            TimeInterval interval = TimeInterval.HOURLY;

            Instant marker = getIntervalStart(interval);
            String projectName = RandomStringUtils.secure().nextAlphabetic(10);
            var projectId = projectResourceClient.createProject(projectName, API_KEY, WORKSPACE_NAME);

            var startTime = subtract(marker, TIME_BUCKET_3, interval).plusMillis(RANDOM.nextInt(50));
            var endTime = subtract(marker, TIME_BUCKET_3, interval).plus(4, ChronoUnit.HOURS);

            List<Span> spans = createSpansWithDurationInternal(projectName,
                    subtract(marker, TIME_BUCKET_3, interval), 5, startTime, endTime);

            List<BigDecimal> durationsMinus1 = createSpansWithDuration(projectName,
                    subtract(marker, TIME_BUCKET_1, interval));
            List<BigDecimal> durationsCurrent = createSpansWithDuration(projectName, marker);

            // create feedback scores for the first span
            List<FeedbackScoreBatchItem> scores = List.of(
                    factory.manufacturePojo(FeedbackScoreBatchItem.class).toBuilder()
                            .id(spans.getFirst().id())
                            .name("score1")
                            .value(BigDecimal.ONE)
                            .projectName(projectName)
                            .build(),
                    factory.manufacturePojo(FeedbackScoreBatchItem.class).toBuilder()
                            .id(spans.getFirst().id())
                            .name("score2")
                            .value(BigDecimal.ONE)
                            .projectName(projectName)
                            .build());

            spanResourceClient.feedbackScores(scores, API_KEY, WORKSPACE_NAME);

            List<BigDecimal> durationsFirstSpan = calculateQuantiles(List.of(spans.getFirst()));
            List<BigDecimal> durationsOtherSpans = calculateQuantiles(spans.subList(1, spans.size()));
            List<BigDecimal> durationsAllSpans = calculateQuantiles(spans);

            var durationFirstSpan = Map.of(
                    ProjectMetricsDAO.SPAN_DURATION_PREFIX + "." + ProjectMetricsDAO.P50, durationsFirstSpan.get(0),
                    ProjectMetricsDAO.SPAN_DURATION_PREFIX + "." + ProjectMetricsDAO.P90, durationsFirstSpan.get(1),
                    ProjectMetricsDAO.SPAN_DURATION_PREFIX + "." + ProjectMetricsDAO.P99, durationsFirstSpan.getLast());
            var durationOtherSpans = Map.of(
                    ProjectMetricsDAO.SPAN_DURATION_PREFIX + "." + ProjectMetricsDAO.P50, durationsOtherSpans.get(0),
                    ProjectMetricsDAO.SPAN_DURATION_PREFIX + "." + ProjectMetricsDAO.P90, durationsOtherSpans.get(1),
                    ProjectMetricsDAO.SPAN_DURATION_PREFIX + "." + ProjectMetricsDAO.P99,
                    durationsOtherSpans.getLast());
            var durationAllSpans = Map.of(
                    ProjectMetricsDAO.SPAN_DURATION_PREFIX + "." + ProjectMetricsDAO.P50, durationsAllSpans.get(0),
                    ProjectMetricsDAO.SPAN_DURATION_PREFIX + "." + ProjectMetricsDAO.P90, durationsAllSpans.get(1),
                    ProjectMetricsDAO.SPAN_DURATION_PREFIX + "." + ProjectMetricsDAO.P99, durationsAllSpans.getLast());
            var durationMinus1 = Map.of(
                    ProjectMetricsDAO.SPAN_DURATION_PREFIX + "." + ProjectMetricsDAO.P50, durationsMinus1.get(0),
                    ProjectMetricsDAO.SPAN_DURATION_PREFIX + "." + ProjectMetricsDAO.P90, durationsMinus1.get(1),
                    ProjectMetricsDAO.SPAN_DURATION_PREFIX + "." + ProjectMetricsDAO.P99, durationsMinus1.getLast());
            var durationCurrent = Map.of(
                    ProjectMetricsDAO.SPAN_DURATION_PREFIX + "." + ProjectMetricsDAO.P50, durationsCurrent.get(0),
                    ProjectMetricsDAO.SPAN_DURATION_PREFIX + "." + ProjectMetricsDAO.P90, durationsCurrent.get(1),
                    ProjectMetricsDAO.SPAN_DURATION_PREFIX + "." + ProjectMetricsDAO.P99, durationsCurrent.getLast());

            var expectedValues = Arrays.asList(
                    durationFirstSpan, // 0: first span only
                    durationOtherSpans, // 1: other spans (not first)
                    durationAllSpans, // 2: all spans in TIME_BUCKET_3
                    durationMinus1, // 3: TIME_BUCKET_1
                    durationCurrent, // 4: marker
                    null); // 5: empty/no match

            getMetricsAndAssert(
                    projectId,
                    ProjectMetricRequest.builder()
                            .metricType(MetricType.SPAN_DURATION)
                            .interval(interval)
                            .intervalStart(subtract(marker, TIME_BUCKET_4, interval))
                            .intervalEnd(getIntervalEnd(marker, interval))
                            .spanFilters(List.of(getFilter.apply(spans.getFirst())))
                            .build(),
                    marker,
                    List.of(ProjectMetricsDAO.SPAN_DURATION_PREFIX + "." + ProjectMetricsDAO.P50,
                            ProjectMetricsDAO.SPAN_DURATION_PREFIX + "." + ProjectMetricsDAO.P90,
                            ProjectMetricsDAO.SPAN_DURATION_PREFIX + "." + ProjectMetricsDAO.P99),
                    BigDecimal.class,
                    expectedValues.get(expectedIndexes.get(0)),
                    expectedValues.get(expectedIndexes.get(1)),
                    expectedValues.get(expectedIndexes.get(2)));
        }

        Stream<Arguments> happyPathWithFilter() {
            return ProjectMetricsResourceTest.spanHappyPathWithFilterArguments();
        }

        @ParameterizedTest
        @EnumSource(value = TimeInterval.class, names = "TOTAL", mode = EnumSource.Mode.EXCLUDE)
        void emptyData(TimeInterval interval) {
            // setup
            mockTargetWorkspace();

            Instant marker = getIntervalStart(interval);
            String projectName = RandomStringUtils.secure().nextAlphabetic(10);
            var projectId = projectResourceClient.createProject(projectName, API_KEY, WORKSPACE_NAME);

            Map<String, BigDecimal> empty = new HashMap<>();
            empty.put(ProjectMetricsDAO.SPAN_DURATION_PREFIX + "." + ProjectMetricsDAO.P50, null);
            empty.put(ProjectMetricsDAO.SPAN_DURATION_PREFIX + "." + ProjectMetricsDAO.P90, null);
            empty.put(ProjectMetricsDAO.SPAN_DURATION_PREFIX + "." + ProjectMetricsDAO.P99, null);

            getMetricsAndAssert(
                    projectId,
                    ProjectMetricRequest.builder()
                            .metricType(MetricType.SPAN_DURATION)
                            .interval(interval)
                            .intervalStart(subtract(marker, TIME_BUCKET_4, interval))
                            .intervalEnd(getIntervalEnd(marker, interval))
                            .build(),
                    marker,
                    List.of(ProjectMetricsDAO.SPAN_DURATION_PREFIX + "." + ProjectMetricsDAO.P50,
                            ProjectMetricsDAO.SPAN_DURATION_PREFIX + "." + ProjectMetricsDAO.P90,
                            ProjectMetricsDAO.SPAN_DURATION_PREFIX + "." + ProjectMetricsDAO.P99),
                    BigDecimal.class,
                    empty,
                    empty,
                    empty);
        }

        private List<BigDecimal> createSpansWithDuration(String projectName, Instant marker) {
            List<Span> spans = IntStream.range(0, 5)
                    .mapToObj(i -> {
                        Instant spanStartTime = marker.plusMillis(RANDOM.nextInt(50, 100));
                        Instant spanEndTime = marker.plusMillis(RANDOM.nextInt(100, 1000));

                        return factory.manufacturePojo(Span.class).toBuilder()
                                .id(idGenerator.generateId(spanStartTime))
                                .projectName(projectName)
                                .startTime(spanStartTime)
                                .endTime(spanEndTime)
                                .build();
                    })
                    .toList();

            spanResourceClient.batchCreateSpans(spans, API_KEY, WORKSPACE_NAME);

            return StatsUtils.calculateQuantiles(
                    spans.stream()
                            .filter(span -> span.endTime() != null)
                            .map(span -> span.startTime().until(span.endTime(), ChronoUnit.MICROS))
                            .map(duration -> duration / 1_000.0)
                            .toList(),
                    List.of(0.50, 0.90, 0.99));
        }

        private List<Span> createSpansWithDurationInternal(String projectName, Instant marker, int count,
                Instant startTime, Instant endTime) {
            List<Span> spans = IntStream.range(0, count)
                    .mapToObj(i -> {
                        Instant spanStartTime = startTime != null
                                ? startTime
                                : marker.plusMillis(RANDOM.nextInt(50, 100));
                        Instant spanEndTime = endTime != null ? endTime : marker.plusMillis(RANDOM.nextInt(100, 1000));

                        return factory.manufacturePojo(Span.class).toBuilder()
                                .id(idGenerator.generateId(spanStartTime))
                                .projectName(projectName)
                                .startTime(spanStartTime)
                                .endTime(spanEndTime)
                                .build();
                    })
                    .toList();

            spanResourceClient.batchCreateSpans(spans, API_KEY, WORKSPACE_NAME);
            return spans;
        }

        private List<BigDecimal> calculateQuantiles(List<Span> spans) {
            return StatsUtils.calculateQuantiles(
                    spans.stream()
                            .filter(entity -> entity.endTime() != null)
                            .map(entity -> entity.startTime().until(entity.endTime(), ChronoUnit.MICROS))
                            .map(duration -> duration / 1_000.0)
                            .toList(),
                    List.of(0.50, 0.90, 0.99));
        }
    }

    @Nested
    @DisplayName("Span token usage")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class SpanTokenUsageTest {

        @ParameterizedTest
        @EnumSource(value = TimeInterval.class, names = "TOTAL", mode = EnumSource.Mode.EXCLUDE)
        void happyPath(TimeInterval interval) {
            // setup
            mockTargetWorkspace();

            Instant marker = getIntervalStart(interval);
            String projectName = RandomStringUtils.secure().nextAlphabetic(10);
            var projectId = projectResourceClient.createProject(projectName, API_KEY, WORKSPACE_NAME);
            List<String> names = PodamFactoryUtils.manufacturePojoList(factory, String.class);

            var usageMinus3 = createSpansWithTokenUsage(projectName, subtract(marker, TIME_BUCKET_3, interval), names);
            var usageMinus1 = createSpansWithTokenUsage(projectName, subtract(marker, TIME_BUCKET_1, interval), names);
            var usage = createSpansWithTokenUsage(projectName, marker, names);

            getMetricsAndAssert(projectId, ProjectMetricRequest.builder()
                    .metricType(MetricType.SPAN_TOKEN_USAGE)
                    .interval(interval)
                    .intervalStart(subtract(marker, TIME_BUCKET_4, interval))
                    .intervalEnd(getIntervalEnd(marker, interval))
                    .build(), marker, names, Long.class, usageMinus3, usageMinus1, usage);
        }

        /**
         * Token-usage counterpart to
         * {@code SpanCountTest#spanCountExcludesOtherProjectsInTheSameWorkspace}, covering the second template whose
         * project predicate became a StringTemplate conditional. The other project uses DISTINCT usage key names, so a
         * dropped predicate would surface extra series rather than only inflating the existing ones — and
         * {@code getMetricsAndAssert} compares the full result set, so either failure mode trips it.
         */
        @ParameterizedTest
        @EnumSource(value = TimeInterval.class, names = "TOTAL", mode = EnumSource.Mode.EXCLUDE)
        void spanTokenUsageExcludesOtherProjectsInTheSameWorkspace(TimeInterval interval) {
            // setup
            mockTargetWorkspace();

            Instant marker = getIntervalStart(interval);

            String projectName = RandomStringUtils.secure().nextAlphabetic(10);
            var projectId = projectResourceClient.createProject(projectName, API_KEY, WORKSPACE_NAME);
            List<String> names = PodamFactoryUtils.manufacturePojoList(factory, String.class);

            String otherProjectName = RandomStringUtils.secure().nextAlphabetic(10);
            projectResourceClient.createProject(otherProjectName, API_KEY, WORKSPACE_NAME);
            List<String> otherNames = names.stream().map(name -> "other_" + name).toList();

            var usageMinus3 = createSpansWithTokenUsage(projectName, subtract(marker, TIME_BUCKET_3, interval), names);
            var usageMinus1 = createSpansWithTokenUsage(projectName, subtract(marker, TIME_BUCKET_1, interval), names);
            var usage = createSpansWithTokenUsage(projectName, marker, names);

            createSpansWithTokenUsage(otherProjectName, subtract(marker, TIME_BUCKET_3, interval), otherNames);
            createSpansWithTokenUsage(otherProjectName, subtract(marker, TIME_BUCKET_1, interval), otherNames);
            createSpansWithTokenUsage(otherProjectName, marker, otherNames);

            getMetricsAndAssert(projectId, ProjectMetricRequest.builder()
                    .metricType(MetricType.SPAN_TOKEN_USAGE)
                    .interval(interval)
                    .intervalStart(subtract(marker, TIME_BUCKET_4, interval))
                    .intervalEnd(getIntervalEnd(marker, interval))
                    .build(), marker, names, Long.class, usageMinus3, usageMinus1, usage);
        }

        @ParameterizedTest
        @MethodSource
        void happyPathWithFilter(Function<Span, SpanFilter> getFilter, List<Integer> expectedIndexes) {
            // setup
            mockTargetWorkspace();
            TimeInterval interval = TimeInterval.HOURLY;

            Instant marker = getIntervalStart(interval);
            String projectName = RandomStringUtils.secure().nextAlphabetic(10);
            var projectId = projectResourceClient.createProject(projectName, API_KEY, WORKSPACE_NAME);
            List<String> names = PodamFactoryUtils.manufacturePojoList(factory, String.class);

            var spans = createSpansWithTokenUsageInternal(projectName, subtract(marker, TIME_BUCKET_3, interval), 5,
                    names);
            var usageMinus1 = createSpansWithTokenUsage(projectName, subtract(marker, TIME_BUCKET_1, interval), names);
            var usage = createSpansWithTokenUsage(projectName, marker, names);

            // create feedback scores for the first span
            List<FeedbackScoreBatchItem> scores = List.of(
                    factory.manufacturePojo(FeedbackScoreBatchItem.class).toBuilder()
                            .id(spans.getFirst().id())
                            .name("score1")
                            .value(BigDecimal.ONE)
                            .projectName(projectName)
                            .build(),
                    factory.manufacturePojo(FeedbackScoreBatchItem.class).toBuilder()
                            .id(spans.getFirst().id())
                            .name("score2")
                            .value(BigDecimal.ONE)
                            .projectName(projectName)
                            .build());

            spanResourceClient.feedbackScores(scores, API_KEY, WORKSPACE_NAME);

            var usageTotalMinus3 = aggregateTokenUsage(spans, names);
            var usageFirstSpan = aggregateTokenUsage(List.of(spans.getFirst()), names);
            var usageOtherSpans = aggregateTokenUsage(spans.subList(1, spans.size()), names);

            var expectedValues = Arrays.asList(
                    usageFirstSpan, // 0: first span only
                    usageOtherSpans, // 1: other spans (not first)
                    usageTotalMinus3, // 2: all spans in TIME_BUCKET_3
                    usageMinus1, // 3: TIME_BUCKET_1
                    usage, // 4: marker
                    null); // 5: empty/no match

            getMetricsAndAssert(projectId, ProjectMetricRequest.builder()
                    .metricType(MetricType.SPAN_TOKEN_USAGE)
                    .interval(interval)
                    .intervalStart(subtract(marker, TIME_BUCKET_4, interval))
                    .intervalEnd(getIntervalEnd(marker, interval))
                    .spanFilters(List.of(getFilter.apply(spans.getFirst())))
                    .build(), marker, names, Long.class,
                    expectedValues.get(expectedIndexes.get(0)),
                    expectedValues.get(expectedIndexes.get(1)),
                    expectedValues.get(expectedIndexes.get(2)));
        }

        Stream<Arguments> happyPathWithFilter() {
            return ProjectMetricsResourceTest.spanHappyPathWithFilterArguments();
        }

        @ParameterizedTest
        @EnumSource(value = TimeInterval.class, names = "TOTAL", mode = EnumSource.Mode.EXCLUDE)
        void emptyData(TimeInterval interval) {
            // setup
            mockTargetWorkspace();

            Instant marker = getIntervalStart(interval);
            String projectName = RandomStringUtils.secure().nextAlphabetic(10);
            var projectId = projectResourceClient.createProject(projectName, API_KEY, WORKSPACE_NAME);

            getAndAssertEmpty(projectId, interval, marker);
        }

        @ParameterizedTest
        @EmptySource
        @NullSource
        void emptyUsage(List<String> names) {
            TimeInterval interval = TimeInterval.HOURLY;
            // setup
            mockTargetWorkspace();

            Instant marker = getIntervalStart(interval);
            String projectName = RandomStringUtils.secure().nextAlphabetic(10);
            var projectId = projectResourceClient.createProject(projectName, API_KEY, WORKSPACE_NAME);

            createSpansWithTokenUsage(projectName, subtract(marker, TIME_BUCKET_3, interval), names);
            createSpansWithTokenUsage(projectName, subtract(marker, TIME_BUCKET_1, interval), names);
            createSpansWithTokenUsage(projectName, marker, names);

            getAndAssertEmpty(projectId, interval, marker);
        }

        private Map<String, Long> createSpansWithTokenUsage(String projectName, Instant marker,
                List<String> usageNames) {
            List<Span> spans = IntStream.range(0, 5)
                    .mapToObj(i -> {
                        Instant spanStartTime = marker.plus(i, ChronoUnit.SECONDS);
                        return factory.manufacturePojo(Span.class).toBuilder()
                                .id(idGenerator.generateId(spanStartTime))
                                .projectName(projectName)
                                .startTime(spanStartTime)
                                .usage(usageNames == null
                                        ? null
                                        : usageNames.stream().collect(
                                                Collectors.toMap(name -> name, n -> Math.abs(RANDOM.nextInt()))))
                                .build();
                    })
                    .toList();

            spanResourceClient.batchCreateSpans(spans, API_KEY, WORKSPACE_NAME);

            return spans.stream().map(Span::usage)
                    .filter(Objects::nonNull)
                    .flatMap(i -> i.entrySet().stream())
                    .collect(Collectors.groupingBy(Map.Entry::getKey))
                    .entrySet().stream()
                    .collect(Collectors.toMap(
                            Map.Entry::getKey,
                            entry -> entry.getValue().stream()
                                    .filter(usage -> usage.getKey().equals(entry.getKey()))
                                    .mapToLong(Map.Entry::getValue).sum()));
        }

        private List<Span> createSpansWithTokenUsageInternal(String projectName, Instant marker, int count,
                List<String> usageNames) {
            List<Span> spans = IntStream.range(0, count)
                    .mapToObj(i -> {
                        Instant spanStartTime = marker.plus(i, ChronoUnit.SECONDS);
                        return factory.manufacturePojo(Span.class).toBuilder()
                                .id(idGenerator.generateId(spanStartTime))
                                .projectName(projectName)
                                .usage(usageNames == null
                                        ? null
                                        : usageNames.stream()
                                                .collect(Collectors.toMap(
                                                        name -> name,
                                                        name -> RANDOM.nextInt(10, 100))))
                                .startTime(spanStartTime)
                                .build();
                    })
                    .toList();

            spanResourceClient.batchCreateSpans(spans, API_KEY, WORKSPACE_NAME);
            return spans;
        }

        private Map<String, Long> aggregateTokenUsage(List<Span> spans, List<String> usageNames) {
            return spans.stream().map(Span::usage)
                    .filter(Objects::nonNull)
                    .flatMap(i -> i.entrySet().stream())
                    .collect(Collectors.groupingBy(Map.Entry::getKey))
                    .entrySet().stream()
                    .collect(Collectors.toMap(
                            Map.Entry::getKey,
                            entry -> entry.getValue().stream()
                                    .filter(usage -> usage.getKey().equals(entry.getKey()))
                                    .mapToLong(Map.Entry::getValue).sum()));
        }

        private void getAndAssertEmpty(UUID projectId, TimeInterval interval, Instant marker) {
            Map<String, Long> empty = singletonMap("", null);

            getMetricsAndAssert(projectId, ProjectMetricRequest.builder()
                    .metricType(MetricType.SPAN_TOKEN_USAGE)
                    .interval(interval)
                    .intervalStart(subtract(marker, TIME_BUCKET_4, interval))
                    .intervalEnd(getIntervalEnd(marker, interval))
                    .build(), marker, List.of(""), Long.class, empty, empty, empty);
        }
    }

    @Nested
    @DisplayName("Span feedback scores")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class SpanFeedbackScoresTest {

        @ParameterizedTest
        @EnumSource(value = TimeInterval.class, names = "TOTAL", mode = EnumSource.Mode.EXCLUDE)
        void happyPath(TimeInterval interval) {
            // setup
            mockTargetWorkspace();

            Instant marker = getIntervalStart(interval);
            String projectName = RandomStringUtils.secure().nextAlphabetic(10);
            var projectId = projectResourceClient.createProject(projectName, API_KEY, WORKSPACE_NAME);
            List<String> names = PodamFactoryUtils.manufacturePojoList(factory, String.class);

            var scoresMinus3 = createSpanFeedbackScores(projectName, subtract(marker, TIME_BUCKET_3, interval), names);
            var scoresMinus1 = createSpanFeedbackScores(projectName, subtract(marker, TIME_BUCKET_1, interval), names);
            var scores = createSpanFeedbackScores(projectName, marker, names);

            getMetricsAndAssert(projectId, ProjectMetricRequest.builder()
                    .metricType(MetricType.SPAN_FEEDBACK_SCORES)
                    .interval(interval)
                    .intervalStart(subtract(marker, TIME_BUCKET_4, interval))
                    .intervalEnd(getIntervalEnd(marker, interval))
                    .build(), marker, names, BigDecimal.class, scoresMinus3, scoresMinus1, scores);
        }

        @ParameterizedTest
        @MethodSource
        void happyPathWithFilter(Function<Span, SpanFilter> getFilter, List<Integer> expectedIndexes) {
            // setup
            mockTargetWorkspace();
            TimeInterval interval = TimeInterval.HOURLY;

            Instant marker = getIntervalStart(interval);
            String projectName = RandomStringUtils.secure().nextAlphabetic(10);
            var projectId = projectResourceClient.createProject(projectName, API_KEY, WORKSPACE_NAME);
            List<String> names = PodamFactoryUtils.manufacturePojoList(factory, String.class);

            var scoresForFilterSpan = createSpanFeedbackScoresInternalWithSpans(projectName,
                    subtract(marker, TIME_BUCKET_3, interval), names, 1);
            // Offset by 1 second to avoid overlapping start times with scoresForFilterSpan
            var scoresMinus3 = createSpanFeedbackScoresInternalWithSpans(projectName,
                    subtract(marker, TIME_BUCKET_3, interval).plusSeconds(1), names, 5);

            var scoresMinus1 = createSpanFeedbackScores(projectName, subtract(marker, TIME_BUCKET_1, interval), names);
            var scores = createSpanFeedbackScores(projectName, marker, names);

            // Add score1 and score2 for FEEDBACK_SCORES filter tests
            List<FeedbackScoreBatchItem> additionalScores = List.of(
                    factory.manufacturePojo(FeedbackScoreBatchItem.class).toBuilder()
                            .id(scoresForFilterSpan.getLeft().getFirst().id())
                            .name("score1")
                            .value(BigDecimal.ONE)
                            .projectName(projectName)
                            .build(),
                    factory.manufacturePojo(FeedbackScoreBatchItem.class).toBuilder()
                            .id(scoresForFilterSpan.getLeft().getFirst().id())
                            .name("score2")
                            .value(BigDecimal.ONE)
                            .projectName(projectName)
                            .build());

            spanResourceClient.feedbackScores(additionalScores, API_KEY, WORKSPACE_NAME);

            // Calculate aggregations - scoresForFilter includes the additional score1/score2
            var allScoresForFilterSpan = Stream.concat(scoresForFilterSpan.getRight().stream(),
                    additionalScores.stream()).toList();
            var scoresForFilter = aggregateSpanFeedbackScores(allScoresForFilterSpan);
            var scoresOnlyMinus3 = aggregateSpanFeedbackScores(scoresMinus3.getRight());
            var allScoresFilterMinus3 = aggregateSpanFeedbackScores(
                    Stream.concat(allScoresForFilterSpan.stream(), scoresMinus3.getRight().stream()).toList());

            boolean allEmpty = expectedIndexes.stream().allMatch(i -> i == 5);

            var filter = getFilter.apply(scoresForFilterSpan.getLeft().getFirst());
            // Extended names list for when filter matches filter span (includes score1, score2)
            List<String> extendedNames = Stream.concat(names.stream(), Stream.of("score1", "score2")).toList();

            // Determine which score names to expect based on filter result
            // Index 0 = filter span (has score1/score2), Index 1 = other spans (no score1/score2)
            List<String> expectedNames;
            if (allEmpty) {
                expectedNames = List.of("");
            } else if (expectedIndexes.get(0) == 0) {
                // Filter matches filter span which has additional scores
                expectedNames = extendedNames;
            } else if (expectedIndexes.get(0) == 1) {
                // Filter matches only other spans (not filter span) - e.g., IS_EMPTY score2
                expectedNames = names;
            } else {
                // Filter matches all spans - allScoresFilterMinus3 includes additional scores
                expectedNames = extendedNames;
            }

            getMetricsAndAssert(projectId, ProjectMetricRequest.builder()
                    .metricType(MetricType.SPAN_FEEDBACK_SCORES)
                    .interval(interval)
                    .intervalStart(subtract(marker, TIME_BUCKET_4, interval))
                    .intervalEnd(getIntervalEnd(marker, interval))
                    .spanFilters(List.of(filter))
                    .build(), marker, expectedNames, BigDecimal.class,
                    expectedIndexes.get(0) == 0
                            ? scoresForFilter
                            : expectedIndexes.get(0) == 1 ? scoresOnlyMinus3 : allScoresFilterMinus3,
                    expectedIndexes.get(1) == 3 ? scoresMinus1 : singletonMap("", null),
                    expectedIndexes.get(2) == 4 ? scores : singletonMap("", null));
        }

        Stream<Arguments> happyPathWithFilter() {
            return ProjectMetricsResourceTest.spanHappyPathWithFilterArguments();
        }

        @ParameterizedTest
        @EnumSource(value = TimeInterval.class, names = "TOTAL", mode = EnumSource.Mode.EXCLUDE)
        void emptyData(TimeInterval interval) {
            // setup
            mockTargetWorkspace();

            Instant marker = getIntervalStart(interval);
            String projectName = RandomStringUtils.secure().nextAlphabetic(10);
            var projectId = projectResourceClient.createProject(projectName, API_KEY, WORKSPACE_NAME);
            Map<String, BigDecimal> empty = singletonMap("", null);

            getMetricsAndAssert(projectId, ProjectMetricRequest.builder()
                    .metricType(MetricType.SPAN_FEEDBACK_SCORES)
                    .interval(interval)
                    .intervalStart(subtract(marker, TIME_BUCKET_4, interval))
                    .intervalEnd(getIntervalEnd(marker, interval))
                    .build(), marker, List.of(""), BigDecimal.class, empty, empty, empty);
        }

        private Map<String, BigDecimal> createSpanFeedbackScores(
                String projectName, Instant marker, List<String> scoreNames) {
            return aggregateSpanFeedbackScores(createSpanFeedbackScoresInternal(projectName, marker, scoreNames, 5));
        }

        private List<FeedbackScoreBatchItem> createSpanFeedbackScoresInternal(
                String projectName, Instant marker, List<String> scoreNames, int spansCount) {
            List<Span> spans = IntStream.range(0, spansCount)
                    .mapToObj(i -> {
                        Instant spanStartTime = marker.plus(i, ChronoUnit.SECONDS);
                        return factory.manufacturePojo(Span.class).toBuilder()
                                .id(idGenerator.generateId(spanStartTime))
                                .projectName(projectName)
                                .startTime(spanStartTime)
                                .build();
                    })
                    .toList();

            spanResourceClient.batchCreateSpans(spans, API_KEY, WORKSPACE_NAME);

            // create feedback scores for all spans
            List<FeedbackScoreBatchItem> allScores = spans.stream()
                    .flatMap(span -> scoreNames.stream()
                            .map(name -> factory.manufacturePojo(FeedbackScoreBatchItem.class).toBuilder()
                                    .name(name)
                                    .projectName(projectName)
                                    .id(span.id())
                                    .build()))
                    .collect(Collectors.toList());

            spanResourceClient.feedbackScores(allScores, API_KEY, WORKSPACE_NAME);

            return allScores;
        }

        private Pair<List<Span>, List<FeedbackScoreBatchItem>> createSpanFeedbackScoresInternalWithSpans(
                String projectName, Instant marker, List<String> scoreNames, int spansCount) {
            List<Span> spans = IntStream.range(0, spansCount)
                    .mapToObj(i -> {
                        Instant spanStartTime = marker.plus(i, ChronoUnit.SECONDS);
                        return factory.manufacturePojo(Span.class).toBuilder()
                                .projectName(projectName)
                                .startTime(spanStartTime)
                                .id(idGenerator.generateId(spanStartTime))
                                .build();
                    })
                    .toList();

            spanResourceClient.batchCreateSpans(spans, API_KEY, WORKSPACE_NAME);

            // create feedback scores for all spans
            List<FeedbackScoreBatchItem> allScores = spans.stream()
                    .flatMap(span -> scoreNames.stream()
                            .map(name -> factory.manufacturePojo(FeedbackScoreBatchItem.class).toBuilder()
                                    .name(name)
                                    .projectName(projectName)
                                    .id(span.id())
                                    .build()))
                    .collect(Collectors.toList());

            spanResourceClient.feedbackScores(allScores, API_KEY, WORKSPACE_NAME);

            return Pair.of(spans, allScores);
        }

        private Map<String, BigDecimal> aggregateSpanFeedbackScores(List<FeedbackScoreBatchItem> scores) {
            return scores.stream()
                    .collect(Collectors.groupingBy(FeedbackScoreItem::name))
                    .entrySet().stream()
                    .collect(Collectors.toMap(
                            Map.Entry::getKey,
                            e -> calcAverage(e.getValue().stream().map(FeedbackScoreItem::value)
                                    .toList())));
        }
    }

    @Nested
    @DisplayName("Trace average duration")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class TraceAverageDurationTest {

        @ParameterizedTest
        @EnumSource(value = TimeInterval.class, names = "TOTAL", mode = EnumSource.Mode.EXCLUDE)
        void happyPath(TimeInterval interval) {
            mockTargetWorkspace();

            Instant marker = getIntervalStart(interval);
            String projectName = RandomStringUtils.secure().nextAlphabetic(10);
            var projectId = projectResourceClient.createProject(projectName, API_KEY, WORKSPACE_NAME);

            var avgMinus3 = Map.of(ProjectMetricsDAO.NAME_TRACE_AVERAGE_DURATION,
                    createTracesAndGetAvgDuration(projectName, subtract(marker, TIME_BUCKET_3, interval)));
            var avgMinus1 = Map.of(ProjectMetricsDAO.NAME_TRACE_AVERAGE_DURATION,
                    createTracesAndGetAvgDuration(projectName, subtract(marker, TIME_BUCKET_1, interval)));
            var avgCurrent = Map.of(ProjectMetricsDAO.NAME_TRACE_AVERAGE_DURATION,
                    createTracesAndGetAvgDuration(projectName, marker));

            getMetricsAndAssert(projectId, ProjectMetricRequest.builder()
                    .metricType(MetricType.TRACE_AVERAGE_DURATION)
                    .interval(interval)
                    .intervalStart(subtract(marker, TIME_BUCKET_4, interval))
                    .intervalEnd(getIntervalEnd(marker, interval))
                    .build(), marker, List.of(ProjectMetricsDAO.NAME_TRACE_AVERAGE_DURATION), BigDecimal.class,
                    avgMinus3, avgMinus1, avgCurrent);
        }

        private BigDecimal createTracesAndGetAvgDuration(String projectName, Instant marker) {
            List<Trace> traces = IntStream.range(0, 5)
                    .mapToObj(i -> {
                        Instant traceStartTime = marker.plusMillis(RANDOM.nextInt(50, 100));
                        return factory.manufacturePojo(Trace.class).toBuilder()
                                .id(idGenerator.generateId(traceStartTime))
                                .projectName(projectName)
                                .startTime(traceStartTime)
                                .endTime(marker.plusMillis(RANDOM.nextInt(100, 1000)))
                                .build();
                    })
                    .toList();
            traceResourceClient.batchCreateTraces(traces, API_KEY, WORKSPACE_NAME);

            return calcAverageDuration(traces.stream()
                    .map(t -> t.startTime().until(t.endTime(), ChronoUnit.MICROS) / 1_000.0)
                    .toList());
        }

        @ParameterizedTest
        @MethodSource
        void happyPathWithFilter(Function<Trace, TraceFilter> getFilter, List<Integer> expectedIndexes) {
            mockTargetWorkspace();
            TimeInterval interval = TimeInterval.HOURLY;
            Instant marker = getIntervalStart(interval);
            String projectName = RandomStringUtils.secure().nextAlphabetic(10);
            var projectId = projectResourceClient.createProject(projectName, API_KEY, WORKSPACE_NAME);

            var startTime = subtract(marker, TIME_BUCKET_3, interval).plusMillis(RANDOM.nextInt(50));
            var endTime = subtract(marker, TIME_BUCKET_3, interval).plus(4, ChronoUnit.HOURS);

            List<Trace> traceForFilter = createTracesWithDuration(projectName,
                    subtract(marker, TIME_BUCKET_3, interval), 1, startTime, endTime);
            // At least 1 ms past the filter trace's end: with 0 the END_TIME EQUAL case would match these 5 too.
            List<Trace> tracesMinus3 = createTracesWithDuration(projectName,
                    subtract(marker, TIME_BUCKET_3, interval), 5, null, endTime.plusMillis(RANDOM.nextInt(1, 50)));

            BigDecimal avgFiltered = calcAvgDuration(traceForFilter);
            BigDecimal avgOthers = calcAvgDuration(tracesMinus3);
            BigDecimal avgAll = calcAvgDuration(
                    Stream.concat(traceForFilter.stream(), tracesMinus3.stream()).toList());

            BigDecimal avgMinus1 = createTracesAndGetAvgDuration(projectName,
                    subtract(marker, TIME_BUCKET_1, interval));
            BigDecimal avgCurrent = createTracesAndGetAvgDuration(projectName, marker);

            var expectedValues = Arrays.<Map<String, BigDecimal>>asList(
                    Map.of(ProjectMetricsDAO.NAME_TRACE_AVERAGE_DURATION, avgFiltered),
                    Map.of(ProjectMetricsDAO.NAME_TRACE_AVERAGE_DURATION, avgOthers),
                    Map.of(ProjectMetricsDAO.NAME_TRACE_AVERAGE_DURATION, avgAll),
                    Map.of(ProjectMetricsDAO.NAME_TRACE_AVERAGE_DURATION, avgMinus1),
                    Map.of(ProjectMetricsDAO.NAME_TRACE_AVERAGE_DURATION, avgCurrent),
                    null);

            List<FeedbackScoreBatchItem> scores = getScoreBatchItems(traceForFilter);
            traceResourceClient.feedbackScores(scores, API_KEY, WORKSPACE_NAME);

            var guardrail = guardrailsGenerator.generateGuardrailsForTrace(
                    traceForFilter.getFirst().id(), testIdGenerator.generateId(), projectName).getFirst().toBuilder()
                    .result(GuardrailResult.PASSED)
                    .build();
            guardrailsResourceClient.addBatch(List.of(guardrail), API_KEY, WORKSPACE_NAME);

            getMetricsAndAssert(projectId, ProjectMetricRequest.builder()
                    .metricType(MetricType.TRACE_AVERAGE_DURATION)
                    .interval(interval)
                    .intervalStart(subtract(marker, TIME_BUCKET_4, interval))
                    .intervalEnd(getIntervalEnd(marker, interval))
                    .traceFilters(List.of(getFilter.apply(traceForFilter.getFirst())))
                    .build(), marker, List.of(ProjectMetricsDAO.NAME_TRACE_AVERAGE_DURATION), BigDecimal.class,
                    expectedValues.get(expectedIndexes.get(0)),
                    expectedValues.get(expectedIndexes.get(1)),
                    expectedValues.get(expectedIndexes.get(2)));
        }

        Stream<Arguments> happyPathWithFilter() {
            return ProjectMetricsResourceTest.happyPathWithFilterArguments();
        }

        private List<Trace> createTracesWithDuration(String projectName, Instant marker, int count,
                Instant startTime, Instant endTime) {
            List<Trace> traces = IntStream.range(0, count)
                    .mapToObj(i -> {
                        Instant traceStartTime = startTime != null
                                ? startTime
                                : marker.plusMillis(RANDOM.nextInt(50, 100));
                        return factory.manufacturePojo(Trace.class).toBuilder()
                                .id(idGenerator.generateId(traceStartTime))
                                .projectName(projectName)
                                .startTime(traceStartTime)
                                .endTime(endTime != null ? endTime : marker.plusMillis(RANDOM.nextInt(100, 1000)))
                                .build();
                    })
                    .toList();
            traceResourceClient.batchCreateTraces(traces, API_KEY, WORKSPACE_NAME);
            return traces;
        }

        private BigDecimal calcAvgDuration(List<Trace> traces) {
            double avg = traces.stream()
                    .mapToDouble(t -> t.startTime().until(t.endTime(), ChronoUnit.MICROS) / 1_000.0)
                    .average().orElse(0);
            return BigDecimal.valueOf(avg).setScale(9, RoundingMode.HALF_UP);
        }

        private BigDecimal calcAverageDuration(List<Double> durations) {
            double avg = durations.stream().mapToDouble(Double::doubleValue).average().orElse(0);
            return BigDecimal.valueOf(avg).setScale(9, RoundingMode.HALF_UP);
        }
    }

    @Nested
    @DisplayName("Trace error rate")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class TraceErrorRateTest {

        @ParameterizedTest
        @EnumSource(value = TimeInterval.class, names = "TOTAL", mode = EnumSource.Mode.EXCLUDE)
        void happyPath(TimeInterval interval) {
            mockTargetWorkspace();

            Instant marker = getIntervalStart(interval);
            String projectName = RandomStringUtils.secure().nextAlphabetic(10);
            var projectId = projectResourceClient.createProject(projectName, API_KEY, WORKSPACE_NAME);

            var rateMinus3 = Map.of(ProjectMetricsDAO.NAME_TRACE_ERROR_RATE,
                    createTracesAndGetErrorRate(projectName, subtract(marker, TIME_BUCKET_3, interval), 5, 2));
            var rateMinus1 = Map.of(ProjectMetricsDAO.NAME_TRACE_ERROR_RATE,
                    createTracesAndGetErrorRate(projectName, subtract(marker, TIME_BUCKET_1, interval), 4, 0));
            var rateCurrent = Map.of(ProjectMetricsDAO.NAME_TRACE_ERROR_RATE,
                    createTracesAndGetErrorRate(projectName, marker, 3, 3));

            getMetricsAndAssert(projectId, ProjectMetricRequest.builder()
                    .metricType(MetricType.TRACE_ERROR_RATE)
                    .interval(interval)
                    .intervalStart(subtract(marker, TIME_BUCKET_4, interval))
                    .intervalEnd(getIntervalEnd(marker, interval))
                    .build(), marker, List.of(ProjectMetricsDAO.NAME_TRACE_ERROR_RATE), BigDecimal.class,
                    rateMinus3, rateMinus1, rateCurrent);
        }

        @ParameterizedTest
        @MethodSource
        void happyPathWithFilter(Function<Trace, TraceFilter> getFilter, List<Integer> expectedIndexes) {
            mockTargetWorkspace();
            TimeInterval interval = TimeInterval.HOURLY;
            Instant marker = getIntervalStart(interval);
            String projectName = RandomStringUtils.secure().nextAlphabetic(10);
            var projectId = projectResourceClient.createProject(projectName, API_KEY, WORKSPACE_NAME);

            List<Trace> traces = createTracesWithErrors(projectName, subtract(marker, TIME_BUCKET_3, interval), 6, 3);
            var traceForFilter = traces.getFirst();
            boolean firstHasError = traceForFilter.errorInfo() != null;

            BigDecimal rateFiltered = BigDecimal.valueOf(firstHasError ? 100.0 : 0.0);
            long othersWithErrors = traces.subList(1, traces.size()).stream()
                    .filter(t -> t.errorInfo() != null).count();
            BigDecimal rateOthers = BigDecimal.valueOf(othersWithErrors * 100.0 / 5);
            BigDecimal rateAll = BigDecimal.valueOf(3 * 100.0 / 6);

            BigDecimal rateMinus1 = createTracesAndGetErrorRate(projectName,
                    subtract(marker, TIME_BUCKET_1, interval), 4, 0);
            BigDecimal rateCurrent = createTracesAndGetErrorRate(projectName, marker, 3, 3);

            var expectedValues = Arrays.<Map<String, BigDecimal>>asList(
                    Map.of(ProjectMetricsDAO.NAME_TRACE_ERROR_RATE, rateFiltered),
                    Map.of(ProjectMetricsDAO.NAME_TRACE_ERROR_RATE, rateOthers),
                    Map.of(ProjectMetricsDAO.NAME_TRACE_ERROR_RATE, rateAll),
                    Map.of(ProjectMetricsDAO.NAME_TRACE_ERROR_RATE, rateMinus1),
                    Map.of(ProjectMetricsDAO.NAME_TRACE_ERROR_RATE, rateCurrent),
                    null);

            List<FeedbackScoreBatchItem> scores = getScoreBatchItems(List.of(traceForFilter));
            traceResourceClient.feedbackScores(scores, API_KEY, WORKSPACE_NAME);

            var guardrail = guardrailsGenerator.generateGuardrailsForTrace(
                    traceForFilter.id(), testIdGenerator.generateId(), projectName).getFirst().toBuilder()
                    .result(GuardrailResult.PASSED)
                    .build();
            guardrailsResourceClient.addBatch(List.of(guardrail), API_KEY, WORKSPACE_NAME);

            getMetricsAndAssert(projectId, ProjectMetricRequest.builder()
                    .metricType(MetricType.TRACE_ERROR_RATE)
                    .interval(interval)
                    .intervalStart(subtract(marker, TIME_BUCKET_4, interval))
                    .intervalEnd(getIntervalEnd(marker, interval))
                    .traceFilters(List.of(getFilter.apply(traceForFilter)))
                    .build(), marker, List.of(ProjectMetricsDAO.NAME_TRACE_ERROR_RATE), BigDecimal.class,
                    expectedValues.get(expectedIndexes.get(0)),
                    expectedValues.get(expectedIndexes.get(1)),
                    expectedValues.get(expectedIndexes.get(2)));
        }

        Stream<Arguments> happyPathWithFilter() {
            return ProjectMetricsResourceTest.happyPathWithFilterArguments()
                    .filter(arg -> {
                        @SuppressWarnings("unchecked")
                        var filterFn = (Function<Trace, TraceFilter>) arg.get()[0];
                        var dummyTrace = factory.manufacturePojo(Trace.class);
                        var filter = filterFn.apply(dummyTrace);
                        return filter.field() != TraceField.ERROR_INFO;
                    });
        }

        private List<Trace> createTracesWithErrors(String projectName, Instant marker, int total, int withErrors) {
            List<Trace> traces = IntStream.range(0, total)
                    .mapToObj(i -> {
                        Instant traceStartTime = marker.plusSeconds(i);
                        var builder = factory.manufacturePojo(Trace.class).toBuilder()
                                .id(idGenerator.generateId(traceStartTime))
                                .projectName(projectName)
                                .startTime(traceStartTime);
                        if (i < withErrors) {
                            builder.errorInfo(ErrorInfo.builder()
                                    .exceptionType("TestError")
                                    .message("test error")
                                    .traceback("traceback")
                                    .build());
                        } else {
                            builder.errorInfo(null);
                        }
                        return builder.build();
                    })
                    .toList();
            traceResourceClient.batchCreateTraces(traces, API_KEY, WORKSPACE_NAME);
            return traces;
        }

        private BigDecimal createTracesAndGetErrorRate(String projectName, Instant marker, int total,
                int withErrors) {
            createTracesWithErrors(projectName, marker, total, withErrors);
            return BigDecimal.valueOf(withErrors * 100.0 / total);
        }
    }

    @Nested
    @DisplayName("Span average duration")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class SpanAverageDurationTest {

        @ParameterizedTest
        @EnumSource(value = TimeInterval.class, names = "TOTAL", mode = EnumSource.Mode.EXCLUDE)
        void happyPath(TimeInterval interval) {
            mockTargetWorkspace();

            Instant marker = getIntervalStart(interval);
            String projectName = RandomStringUtils.secure().nextAlphabetic(10);
            var projectId = projectResourceClient.createProject(projectName, API_KEY, WORKSPACE_NAME);

            var avgMinus3 = Map.of(ProjectMetricsDAO.NAME_SPAN_AVERAGE_DURATION,
                    createSpansAndGetAvgDuration(projectName, subtract(marker, TIME_BUCKET_3, interval)));
            var avgMinus1 = Map.of(ProjectMetricsDAO.NAME_SPAN_AVERAGE_DURATION,
                    createSpansAndGetAvgDuration(projectName, subtract(marker, TIME_BUCKET_1, interval)));
            var avgCurrent = Map.of(ProjectMetricsDAO.NAME_SPAN_AVERAGE_DURATION,
                    createSpansAndGetAvgDuration(projectName, marker));

            getMetricsAndAssert(projectId, ProjectMetricRequest.builder()
                    .metricType(MetricType.SPAN_AVERAGE_DURATION)
                    .interval(interval)
                    .intervalStart(subtract(marker, TIME_BUCKET_4, interval))
                    .intervalEnd(getIntervalEnd(marker, interval))
                    .build(), marker, List.of(ProjectMetricsDAO.NAME_SPAN_AVERAGE_DURATION), BigDecimal.class,
                    avgMinus3, avgMinus1, avgCurrent);
        }

        @ParameterizedTest
        @MethodSource
        void happyPathWithFilter(Function<Span, SpanFilter> getFilter, List<Integer> expectedIndexes) {
            mockTargetWorkspace();
            TimeInterval interval = TimeInterval.HOURLY;
            Instant marker = getIntervalStart(interval);
            String projectName = RandomStringUtils.secure().nextAlphabetic(10);
            var projectId = projectResourceClient.createProject(projectName, API_KEY, WORKSPACE_NAME);

            var startTime = subtract(marker, TIME_BUCKET_3, interval).plusMillis(RANDOM.nextInt(50));
            var endTime = subtract(marker, TIME_BUCKET_3, interval).plus(4, ChronoUnit.HOURS);

            List<Span> spans = createSpansInternal(projectName,
                    subtract(marker, TIME_BUCKET_3, interval), 5, startTime, endTime);

            BigDecimal avgMinus1 = createSpansAndGetAvgDuration(projectName,
                    subtract(marker, TIME_BUCKET_1, interval));
            BigDecimal avgCurrent = createSpansAndGetAvgDuration(projectName, marker);

            List<FeedbackScoreBatchItem> scores = List.of(
                    factory.manufacturePojo(FeedbackScoreBatchItem.class).toBuilder()
                            .id(spans.getFirst().id())
                            .name("score1")
                            .value(BigDecimal.ONE)
                            .projectName(projectName)
                            .build(),
                    factory.manufacturePojo(FeedbackScoreBatchItem.class).toBuilder()
                            .id(spans.getFirst().id())
                            .name("score2")
                            .value(BigDecimal.ONE)
                            .projectName(projectName)
                            .build());
            spanResourceClient.feedbackScores(scores, API_KEY, WORKSPACE_NAME);

            BigDecimal avgFirst = calcAvgDuration(List.of(spans.getFirst()));
            BigDecimal avgOthers = calcAvgDuration(spans.subList(1, spans.size()));
            BigDecimal avgAll = calcAvgDuration(spans);

            var expectedValues = Arrays.<Map<String, BigDecimal>>asList(
                    Map.of(ProjectMetricsDAO.NAME_SPAN_AVERAGE_DURATION, avgFirst),
                    Map.of(ProjectMetricsDAO.NAME_SPAN_AVERAGE_DURATION, avgOthers),
                    Map.of(ProjectMetricsDAO.NAME_SPAN_AVERAGE_DURATION, avgAll),
                    Map.of(ProjectMetricsDAO.NAME_SPAN_AVERAGE_DURATION, avgMinus1),
                    Map.of(ProjectMetricsDAO.NAME_SPAN_AVERAGE_DURATION, avgCurrent),
                    null);

            getMetricsAndAssert(projectId, ProjectMetricRequest.builder()
                    .metricType(MetricType.SPAN_AVERAGE_DURATION)
                    .interval(interval)
                    .intervalStart(subtract(marker, TIME_BUCKET_4, interval))
                    .intervalEnd(getIntervalEnd(marker, interval))
                    .spanFilters(List.of(getFilter.apply(spans.getFirst())))
                    .build(), marker, List.of(ProjectMetricsDAO.NAME_SPAN_AVERAGE_DURATION), BigDecimal.class,
                    expectedValues.get(expectedIndexes.get(0)),
                    expectedValues.get(expectedIndexes.get(1)),
                    expectedValues.get(expectedIndexes.get(2)));
        }

        Stream<Arguments> happyPathWithFilter() {
            return ProjectMetricsResourceTest.spanHappyPathWithFilterArguments();
        }

        private List<Span> createSpansInternal(String projectName, Instant marker, int count,
                Instant startTime, Instant endTime) {
            List<Span> spans = IntStream.range(0, count)
                    .mapToObj(i -> {
                        Instant spanStartTime = startTime != null
                                ? startTime
                                : marker.plusMillis(RANDOM.nextInt(50, 100));
                        Instant spanEndTime = endTime != null ? endTime : marker.plusMillis(RANDOM.nextInt(100, 1000));
                        return factory.manufacturePojo(Span.class).toBuilder()
                                .id(idGenerator.generateId(spanStartTime))
                                .projectName(projectName)
                                .startTime(spanStartTime)
                                .endTime(spanEndTime)
                                .build();
                    })
                    .toList();
            spanResourceClient.batchCreateSpans(spans, API_KEY, WORKSPACE_NAME);
            return spans;
        }

        private BigDecimal calcAvgDuration(List<Span> spans) {
            double avg = spans.stream()
                    .mapToDouble(s -> s.startTime().until(s.endTime(), ChronoUnit.MICROS) / 1_000.0)
                    .average().orElse(0);
            return BigDecimal.valueOf(avg).setScale(9, RoundingMode.HALF_UP);
        }

        private BigDecimal createSpansAndGetAvgDuration(String projectName, Instant marker) {
            List<Span> spans = createSpansInternal(projectName, marker, 5, null, null);
            return calcAvgDuration(spans);
        }
    }

    @Nested
    @DisplayName("Span cost")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class SpanCostTest {

        @ParameterizedTest
        @EnumSource(value = TimeInterval.class, names = "TOTAL", mode = EnumSource.Mode.EXCLUDE)
        void happyPath(TimeInterval interval) {
            mockTargetWorkspace();

            Instant marker = getIntervalStart(interval);
            String projectName = RandomStringUtils.secure().nextAlphabetic(10);
            var projectId = projectResourceClient.createProject(projectName, API_KEY, WORKSPACE_NAME);

            var costMinus3 = Map.of(ProjectMetricsDAO.NAME_SPAN_COST,
                    createSpansAndGetTotalCost(projectName, subtract(marker, TIME_BUCKET_3, interval)));
            var costMinus1 = Map.of(ProjectMetricsDAO.NAME_SPAN_COST,
                    createSpansAndGetTotalCost(projectName, subtract(marker, TIME_BUCKET_1, interval)));
            var costCurrent = Map.of(ProjectMetricsDAO.NAME_SPAN_COST,
                    createSpansAndGetTotalCost(projectName, marker));

            getMetricsAndAssert(projectId, ProjectMetricRequest.builder()
                    .metricType(MetricType.SPAN_COST)
                    .interval(interval)
                    .intervalStart(subtract(marker, TIME_BUCKET_4, interval))
                    .intervalEnd(getIntervalEnd(marker, interval))
                    .build(), marker, List.of(ProjectMetricsDAO.NAME_SPAN_COST), BigDecimal.class,
                    costMinus3, costMinus1, costCurrent);
        }

        @ParameterizedTest
        @MethodSource
        void happyPathWithFilter(Function<Span, SpanFilter> getFilter, List<Integer> expectedIndexes) {
            mockTargetWorkspace();
            TimeInterval interval = TimeInterval.HOURLY;
            Instant marker = getIntervalStart(interval);
            String projectName = RandomStringUtils.secure().nextAlphabetic(10);
            var projectId = projectResourceClient.createProject(projectName, API_KEY, WORKSPACE_NAME);

            List<Span> spansMinus3 = createSpansWithCost(projectName,
                    subtract(marker, TIME_BUCKET_3, interval), 6);
            var spanForFilter = spansMinus3.getFirst();
            BigDecimal costFiltered = spanForFilter.totalEstimatedCost();
            BigDecimal costOthers = sumCost(spansMinus3.subList(1, spansMinus3.size()));
            BigDecimal costAll = sumCost(spansMinus3);

            BigDecimal costMinus1 = createSpansAndGetTotalCost(projectName,
                    subtract(marker, TIME_BUCKET_1, interval));
            BigDecimal costCurrent = createSpansAndGetTotalCost(projectName, marker);

            List<FeedbackScoreBatchItem> scores = List.of(
                    factory.manufacturePojo(FeedbackScoreBatchItem.class).toBuilder()
                            .id(spanForFilter.id())
                            .name("score1")
                            .value(BigDecimal.ONE)
                            .projectName(projectName)
                            .build(),
                    factory.manufacturePojo(FeedbackScoreBatchItem.class).toBuilder()
                            .id(spanForFilter.id())
                            .name("score2")
                            .value(BigDecimal.ONE)
                            .projectName(projectName)
                            .build());
            spanResourceClient.feedbackScores(scores, API_KEY, WORKSPACE_NAME);

            var expectedValues = Arrays.<Map<String, BigDecimal>>asList(
                    Map.of(ProjectMetricsDAO.NAME_SPAN_COST, costFiltered),
                    Map.of(ProjectMetricsDAO.NAME_SPAN_COST, costOthers),
                    Map.of(ProjectMetricsDAO.NAME_SPAN_COST, costAll),
                    Map.of(ProjectMetricsDAO.NAME_SPAN_COST, costMinus1),
                    Map.of(ProjectMetricsDAO.NAME_SPAN_COST, costCurrent),
                    null);

            getMetricsAndAssert(projectId, ProjectMetricRequest.builder()
                    .metricType(MetricType.SPAN_COST)
                    .interval(interval)
                    .intervalStart(subtract(marker, TIME_BUCKET_4, interval))
                    .intervalEnd(getIntervalEnd(marker, interval))
                    .spanFilters(List.of(getFilter.apply(spanForFilter)))
                    .build(), marker, List.of(ProjectMetricsDAO.NAME_SPAN_COST), BigDecimal.class,
                    expectedValues.get(expectedIndexes.get(0)),
                    expectedValues.get(expectedIndexes.get(1)),
                    expectedValues.get(expectedIndexes.get(2)));
        }

        Stream<Arguments> happyPathWithFilter() {
            return ProjectMetricsResourceTest.spanHappyPathWithFilterArguments();
        }

        private List<Span> createSpansWithCost(String projectName, Instant marker, int count) {
            List<Span> spans = IntStream.range(0, count)
                    .mapToObj(i -> {
                        Instant spanStartTime = marker.plusSeconds(i);
                        return factory.manufacturePojo(Span.class).toBuilder()
                                .id(idGenerator.generateId(spanStartTime))
                                .projectName(projectName)
                                .startTime(spanStartTime)
                                .totalEstimatedCost(BigDecimal.valueOf(Math.abs(RANDOM.nextInt(10000))))
                                .build();
                    })
                    .toList();
            spanResourceClient.batchCreateSpans(spans, API_KEY, WORKSPACE_NAME);
            return spans;
        }

        private BigDecimal sumCost(List<Span> spans) {
            return spans.stream()
                    .map(Span::totalEstimatedCost)
                    .reduce(BigDecimal.ZERO, BigDecimal::add);
        }

        private BigDecimal createSpansAndGetTotalCost(String projectName, Instant marker) {
            return sumCost(createSpansWithCost(projectName, marker, 5));
        }
    }

    @Nested
    @DisplayName("Span error rate")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class SpanErrorRateTest {

        @ParameterizedTest
        @EnumSource(value = TimeInterval.class, names = "TOTAL", mode = EnumSource.Mode.EXCLUDE)
        void happyPath(TimeInterval interval) {
            mockTargetWorkspace();

            Instant marker = getIntervalStart(interval);
            String projectName = RandomStringUtils.secure().nextAlphabetic(10);
            var projectId = projectResourceClient.createProject(projectName, API_KEY, WORKSPACE_NAME);

            var rateMinus3 = Map.of(ProjectMetricsDAO.NAME_SPAN_ERROR_RATE,
                    createSpansAndGetErrorRate(projectName, subtract(marker, TIME_BUCKET_3, interval), 5, 2));
            var rateMinus1 = Map.of(ProjectMetricsDAO.NAME_SPAN_ERROR_RATE,
                    createSpansAndGetErrorRate(projectName, subtract(marker, TIME_BUCKET_1, interval), 4, 0));
            var rateCurrent = Map.of(ProjectMetricsDAO.NAME_SPAN_ERROR_RATE,
                    createSpansAndGetErrorRate(projectName, marker, 3, 3));

            getMetricsAndAssert(projectId, ProjectMetricRequest.builder()
                    .metricType(MetricType.SPAN_ERROR_RATE)
                    .interval(interval)
                    .intervalStart(subtract(marker, TIME_BUCKET_4, interval))
                    .intervalEnd(getIntervalEnd(marker, interval))
                    .build(), marker, List.of(ProjectMetricsDAO.NAME_SPAN_ERROR_RATE), BigDecimal.class,
                    rateMinus3, rateMinus1, rateCurrent);
        }

        @ParameterizedTest
        @MethodSource
        void happyPathWithFilter(Function<Span, SpanFilter> getFilter, List<Integer> expectedIndexes) {
            mockTargetWorkspace();
            TimeInterval interval = TimeInterval.HOURLY;
            Instant marker = getIntervalStart(interval);
            String projectName = RandomStringUtils.secure().nextAlphabetic(10);
            var projectId = projectResourceClient.createProject(projectName, API_KEY, WORKSPACE_NAME);

            List<Span> spans = createSpansWithErrors(projectName,
                    subtract(marker, TIME_BUCKET_3, interval), 6, 3);
            var spanForFilter = spans.getFirst();
            boolean firstHasError = spanForFilter.errorInfo() != null;

            BigDecimal rateFiltered = BigDecimal.valueOf(firstHasError ? 100.0 : 0.0);
            long othersWithErrors = spans.subList(1, spans.size()).stream()
                    .filter(s -> s.errorInfo() != null).count();
            BigDecimal rateOthers = BigDecimal.valueOf(othersWithErrors * 100.0 / 5);
            BigDecimal rateAll = BigDecimal.valueOf(3 * 100.0 / 6);

            BigDecimal rateMinus1 = createSpansAndGetErrorRate(projectName,
                    subtract(marker, TIME_BUCKET_1, interval), 4, 0);
            BigDecimal rateCurrent = createSpansAndGetErrorRate(projectName, marker, 3, 3);

            List<FeedbackScoreBatchItem> scores = List.of(
                    factory.manufacturePojo(FeedbackScoreBatchItem.class).toBuilder()
                            .id(spanForFilter.id())
                            .name("score1")
                            .value(BigDecimal.ONE)
                            .projectName(projectName)
                            .build(),
                    factory.manufacturePojo(FeedbackScoreBatchItem.class).toBuilder()
                            .id(spanForFilter.id())
                            .name("score2")
                            .value(BigDecimal.ONE)
                            .projectName(projectName)
                            .build());
            spanResourceClient.feedbackScores(scores, API_KEY, WORKSPACE_NAME);

            var expectedValues = Arrays.<Map<String, BigDecimal>>asList(
                    Map.of(ProjectMetricsDAO.NAME_SPAN_ERROR_RATE, rateFiltered),
                    Map.of(ProjectMetricsDAO.NAME_SPAN_ERROR_RATE, rateOthers),
                    Map.of(ProjectMetricsDAO.NAME_SPAN_ERROR_RATE, rateAll),
                    Map.of(ProjectMetricsDAO.NAME_SPAN_ERROR_RATE, rateMinus1),
                    Map.of(ProjectMetricsDAO.NAME_SPAN_ERROR_RATE, rateCurrent),
                    null);

            getMetricsAndAssert(projectId, ProjectMetricRequest.builder()
                    .metricType(MetricType.SPAN_ERROR_RATE)
                    .interval(interval)
                    .intervalStart(subtract(marker, TIME_BUCKET_4, interval))
                    .intervalEnd(getIntervalEnd(marker, interval))
                    .spanFilters(List.of(getFilter.apply(spanForFilter)))
                    .build(), marker, List.of(ProjectMetricsDAO.NAME_SPAN_ERROR_RATE), BigDecimal.class,
                    expectedValues.get(expectedIndexes.get(0)),
                    expectedValues.get(expectedIndexes.get(1)),
                    expectedValues.get(expectedIndexes.get(2)));
        }

        Stream<Arguments> happyPathWithFilter() {
            return ProjectMetricsResourceTest.spanHappyPathWithFilterArguments();
        }

        private List<Span> createSpansWithErrors(String projectName, Instant marker, int total, int withErrors) {
            List<Span> spans = IntStream.range(0, total)
                    .mapToObj(i -> {
                        Instant spanStartTime = marker.plusSeconds(i);
                        var builder = factory.manufacturePojo(Span.class).toBuilder()
                                .id(idGenerator.generateId(spanStartTime))
                                .projectName(projectName)
                                .startTime(spanStartTime);
                        if (i < withErrors) {
                            builder.errorInfo(ErrorInfo.builder()
                                    .exceptionType("TestError")
                                    .message("test error")
                                    .traceback("traceback")
                                    .build());
                        } else {
                            builder.errorInfo(null);
                        }
                        return builder.build();
                    })
                    .toList();
            spanResourceClient.batchCreateSpans(spans, API_KEY, WORKSPACE_NAME);
            return spans;
        }

        private BigDecimal createSpansAndGetErrorRate(String projectName, Instant marker, int total, int withErrors) {
            createSpansWithErrors(projectName, marker, total, withErrors);
            return BigDecimal.valueOf(withErrors * 100.0 / total);
        }
    }

    @Nested
    @DisplayName("Thread average duration")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class ThreadAverageDurationTest {

        @ParameterizedTest
        @EnumSource(value = TimeInterval.class, names = "TOTAL", mode = EnumSource.Mode.EXCLUDE)
        void happyPath(TimeInterval interval) {
            mockTargetWorkspace();

            Instant marker = getIntervalStart(interval);
            String projectName = RandomStringUtils.secure().nextAlphabetic(10);
            var projectId = projectResourceClient.createProject(projectName, API_KEY, WORKSPACE_NAME);

            var avgMinus3 = Map.of(ProjectMetricsDAO.NAME_THREAD_AVERAGE_DURATION,
                    createThreadsAndGetAvgDuration(projectName, subtract(marker, TIME_BUCKET_3, interval)));
            var avgMinus1 = Map.of(ProjectMetricsDAO.NAME_THREAD_AVERAGE_DURATION,
                    createThreadsAndGetAvgDuration(projectName, subtract(marker, TIME_BUCKET_1, interval)));
            var avgCurrent = Map.of(ProjectMetricsDAO.NAME_THREAD_AVERAGE_DURATION,
                    createThreadsAndGetAvgDuration(projectName, marker));

            getMetricsAndAssert(projectId, ProjectMetricRequest.builder()
                    .metricType(MetricType.THREAD_AVERAGE_DURATION)
                    .interval(interval)
                    .intervalStart(subtract(marker, TIME_BUCKET_4, interval))
                    .intervalEnd(getIntervalEnd(marker, interval))
                    .build(), marker, List.of(ProjectMetricsDAO.NAME_THREAD_AVERAGE_DURATION), BigDecimal.class,
                    avgMinus3, avgMinus1, avgCurrent);
        }

        @ParameterizedTest
        @EnumSource(value = TimeInterval.class, names = "TOTAL", mode = EnumSource.Mode.EXCLUDE)
        @DisplayName("one epoch-sentinel trace does not null a thread's duration")
        void whenOneTraceCarriesTheEpochSentinel_thenDurationStillComputed(TimeInterval interval) {
            mockTargetWorkspace();

            Instant marker = getIntervalStart(interval);
            String projectName = RandomStringUtils.secure().nextAlphabetic(10);
            var projectId = projectResourceClient.createProject(projectName, API_KEY, WORKSPACE_NAME);

            Instant ranAt = subtract(marker, TIME_BUCKET_3, interval);
            long durationMs = 500;
            String threadId = RandomStringUtils.secure().nextAlphabetic(10);

            List<Trace> traces = List.of(
                    factory.manufacturePojo(Trace.class).toBuilder()
                            .id(idGenerator.generateId(ranAt))
                            .projectName(projectName)
                            .threadId(threadId)
                            .startTime(ranAt)
                            .endTime(ranAt.plusMillis(durationMs))
                            .build(),
                    factory.manufacturePojo(Trace.class).toBuilder()
                            .id(idGenerator.generateId(ranAt.plusMillis(1)))
                            .projectName(projectName)
                            .threadId(threadId)
                            .startTime(Instant.EPOCH)
                            // ends after the real trace: if max(end_time) ignored the sentinel guard the
                            // thread's duration would stretch to here
                            .endTime(ranAt.plusMillis(durationMs * 4))
                            .build());

            traceResourceClient.batchCreateTraces(traces, API_KEY, WORKSPACE_NAME);
            Mono.delay(Duration.ofMillis(100)).block();
            traceResourceClient.closeTraceThreads(Set.of(threadId), null, projectName, API_KEY, WORKSPACE_NAME);

            var expected = Map.of(ProjectMetricsDAO.NAME_THREAD_AVERAGE_DURATION,
                    BigDecimal.valueOf(durationMs).setScale(9));

            getMetricsAndAssert(projectId, ProjectMetricRequest.builder()
                    .metricType(MetricType.THREAD_AVERAGE_DURATION)
                    .interval(interval)
                    .intervalStart(subtract(marker, TIME_BUCKET_4, interval))
                    .intervalEnd(getIntervalEnd(marker, interval))
                    .build(), marker, List.of(ProjectMetricsDAO.NAME_THREAD_AVERAGE_DURATION), BigDecimal.class,
                    expected, null, null);
        }

        @ParameterizedTest
        @EnumSource(value = TimeInterval.class, names = "TOTAL", mode = EnumSource.Mode.EXCLUDE)
        @DisplayName("a thread whose traces all carry the epoch sentinel has no duration to average")
        void whenAllTracesCarryTheEpochSentinel_thenNoAverageDuration(TimeInterval interval) {
            mockTargetWorkspace();

            Instant marker = getIntervalStart(interval);
            String projectName = RandomStringUtils.secure().nextAlphabetic(10);
            var projectId = projectResourceClient.createProject(projectName, API_KEY, WORKSPACE_NAME);

            createThreadWhoseTracesAllCarryTheEpochSentinel(projectId, projectName,
                    subtract(marker, TIME_BUCKET_3, interval));

            Map<String, BigDecimal> empty = singletonMap(ProjectMetricsDAO.NAME_THREAD_AVERAGE_DURATION, null);

            getMetricsAndAssert(projectId, ProjectMetricRequest.builder()
                    .metricType(MetricType.THREAD_AVERAGE_DURATION)
                    .interval(interval)
                    .intervalStart(subtract(marker, TIME_BUCKET_4, interval))
                    .intervalEnd(getIntervalEnd(marker, interval))
                    .build(), marker, List.of(ProjectMetricsDAO.NAME_THREAD_AVERAGE_DURATION), BigDecimal.class,
                    empty, empty, empty);
        }

        Stream<Arguments> whenThreadStraddlesWindowStart_thenOnlyInWindowTracesPlaceAndMeasureIt() {
            return Arrays.stream(TimeInterval.values())
                    .filter(interval -> interval != TimeInterval.TOTAL)
                    .flatMap(interval -> Stream.of(Arguments.of(interval, true), Arguments.of(interval, false)));
        }

        @ParameterizedTest(name = "{0}, row opened before its traces: {1}")
        @MethodSource
        @DisplayName("a thread straddling the window start is placed at its first in-window trace and measured over in-window traces only, wherever its row was written, as in the thread list")
        void whenThreadStraddlesWindowStart_thenOnlyInWindowTracesPlaceAndMeasureIt(TimeInterval interval,
                boolean rowOpenedBeforeTraces) {
            mockTargetWorkspace();

            Instant marker = getIntervalStart(interval);
            String projectName = RandomStringUtils.secure().nextAlphabetic(10);
            var projectId = projectResourceClient.createProject(projectName, API_KEY, WORKSPACE_NAME);

            Instant windowStart = subtract(marker, TIME_BUCKET_4, interval);
            Instant ranBeforeWindow = subtract(marker, TIME_BUCKET_4 + TIME_BUCKET_3, interval);
            Instant ranInsideWindow = subtract(marker, TIME_BUCKET_3, interval);
            long durationMs = 500;
            String threadId = rowOpenedBeforeTraces
                    ? mintThreadRowIdsNow(projectId, 1).getFirst()
                    : RandomStringUtils.secure().nextAlphabetic(10);

            List<Trace> traces = List.of(
                    factory.manufacturePojo(Trace.class).toBuilder()
                            .id(idGenerator.generateId(ranBeforeWindow))
                            .projectName(projectName)
                            .threadId(threadId)
                            .startTime(ranBeforeWindow)
                            .endTime(ranBeforeWindow.plusMillis(durationMs))
                            .build(),
                    factory.manufacturePojo(Trace.class).toBuilder()
                            .id(idGenerator.generateId(ranInsideWindow))
                            .projectName(projectName)
                            .threadId(threadId)
                            .startTime(ranInsideWindow)
                            .endTime(ranInsideWindow.plusMillis(durationMs))
                            .build());

            traceResourceClient.batchCreateTraces(traces, API_KEY, WORKSPACE_NAME);
            // Closing a thread whose row is not written yet writes it with an id of about now, not of its first trace.
            Awaitility.await()
                    .atMost(Duration.ofSeconds(10))
                    .pollInterval(Duration.ofMillis(100))
                    .untilAsserted(() -> assertThat(traceResourceClient
                            .getTraceThread(threadId, projectId, API_KEY, WORKSPACE_NAME).threadModelId()).isNotNull());
            traceResourceClient.closeTraceThreads(Set.of(threadId), null, projectName, API_KEY, WORKSPACE_NAME);

            if (rowOpenedBeforeTraces) {
                assertThat(getThreadRowMintedAt(threadId, projectId)).isAfterOrEqualTo(windowStart);
            } else {
                assertThat(getThreadRowMintedAt(threadId, projectId)).isBefore(windowStart);
            }

            getMetricsAndAssert(projectId, ProjectMetricRequest.builder()
                    .metricType(MetricType.THREAD_COUNT)
                    .interval(interval)
                    .intervalStart(windowStart)
                    .intervalEnd(getIntervalEnd(marker, interval))
                    .build(), marker, List.of(ProjectMetricsDAO.NAME_THREADS), Long.class,
                    Map.of(ProjectMetricsDAO.NAME_THREADS, 1L), null, null);

            getMetricsAndAssert(projectId, ProjectMetricRequest.builder()
                    .metricType(MetricType.THREAD_AVERAGE_DURATION)
                    .interval(interval)
                    .intervalStart(windowStart)
                    .intervalEnd(getIntervalEnd(marker, interval))
                    .build(), marker, List.of(ProjectMetricsDAO.NAME_THREAD_AVERAGE_DURATION), BigDecimal.class,
                    Map.of(ProjectMetricsDAO.NAME_THREAD_AVERAGE_DURATION, BigDecimal.valueOf(durationMs).setScale(9)),
                    null, null);
        }

        @ParameterizedTest
        @MethodSource
        void happyPathWithFilter(Function<TraceThread, TraceThreadFilter> getFilter, List<Integer> expectedIndexes) {
            mockTargetWorkspace();
            TimeInterval interval = TimeInterval.HOURLY;
            Instant marker = getIntervalStart(interval);
            String projectName = RandomStringUtils.secure().nextAlphabetic(10);
            var projectId = projectResourceClient.createProject(projectName, API_KEY, WORKSPACE_NAME);

            var threadsMinus3 = createTraceThreadsWithDuration(projectName,
                    subtract(marker, TIME_BUCKET_3, interval), 5, 7);
            var threadForFilterId = threadsMinus3.getLeft().getFirst();

            BigDecimal avgFiltered = BigDecimal.valueOf(threadsMinus3.getRight().getFirst())
                    .setScale(9, RoundingMode.HALF_UP);
            BigDecimal avgOthers = BigDecimal.valueOf(threadsMinus3.getRight().subList(1,
                    threadsMinus3.getRight().size()).stream().mapToDouble(Double::doubleValue).average().orElse(0))
                    .setScale(9, RoundingMode.HALF_UP);

            BigDecimal avgMinus1 = createThreadsAndGetAvgDuration(projectName,
                    subtract(marker, TIME_BUCKET_1, interval));
            BigDecimal avgCurrent = createThreadsAndGetAvgDuration(projectName, marker);

            var createdThread = traceResourceClient.getTraceThread(threadForFilterId, projectId, API_KEY,
                    WORKSPACE_NAME);

            var update = factory.manufacturePojo(TraceThreadUpdate.class);
            traceResourceClient.updateThread(update, createdThread.threadModelId(), API_KEY, WORKSPACE_NAME, 204);

            var scores = PodamFactoryUtils.manufacturePojoList(factory, FeedbackScoreBatchItemThread.class)
                    .stream()
                    .map(score -> (FeedbackScoreBatchItemThread) score.toBuilder()
                            .threadId(createdThread.id())
                            .projectName(projectName)
                            .build())
                    .toList();
            traceResourceClient.threadFeedbackScores(scores, API_KEY, WORKSPACE_NAME);

            var updatedThread = traceResourceClient.getTraceThread(threadForFilterId, projectId, API_KEY,
                    WORKSPACE_NAME);

            var expectedValues = Arrays.<Map<String, BigDecimal>>asList(
                    Map.of(ProjectMetricsDAO.NAME_THREAD_AVERAGE_DURATION, avgFiltered),
                    Map.of(ProjectMetricsDAO.NAME_THREAD_AVERAGE_DURATION, avgOthers),
                    Map.of(ProjectMetricsDAO.NAME_THREAD_AVERAGE_DURATION, avgMinus1),
                    Map.of(ProjectMetricsDAO.NAME_THREAD_AVERAGE_DURATION, avgCurrent),
                    null);

            getMetricsAndAssert(projectId, ProjectMetricRequest.builder()
                    .metricType(MetricType.THREAD_AVERAGE_DURATION)
                    .interval(interval)
                    .intervalStart(subtract(marker, TIME_BUCKET_4, interval))
                    .intervalEnd(getIntervalEnd(marker, interval))
                    .threadFilters(List.of(getFilter.apply(updatedThread)))
                    .build(), marker, List.of(ProjectMetricsDAO.NAME_THREAD_AVERAGE_DURATION), BigDecimal.class,
                    expectedValues.get(expectedIndexes.get(0)),
                    expectedValues.get(expectedIndexes.get(1)),
                    expectedValues.get(expectedIndexes.get(2)));
        }

        Stream<Arguments> happyPathWithFilter() {
            return ProjectMetricsResourceTest.threadHappyPathWithFilterArguments();
        }

        private Pair<List<String>, List<Double>> createTraceThreadsWithDuration(String projectName, Instant marker,
                int count) {
            return createTraceThreadsWithDuration(projectName, marker, count, null);
        }

        private Pair<List<String>, List<Double>> createTraceThreadsWithDuration(String projectName, Instant marker,
                int count, Integer firstThreadTraceCount) {
            List<String> threadIds = new ArrayList<>();
            List<Double> threadDurations = new ArrayList<>();

            for (int i = 0; i < count; i++) {
                String threadId = RandomStringUtils.secure().nextAlphabetic(10);
                threadIds.add(threadId);
                int numTraces = firstThreadTraceCount != null && i == 0 ? firstThreadTraceCount : 2 + i;
                int durationMs = randomThreadDurationMs(i, firstThreadTraceCount != null && i == 0);
                Instant threadStartTime = marker.plusMillis(i * 100L);
                Instant threadEndTime = threadStartTime.plusMillis(durationMs);

                List<Trace> traces = IntStream.range(0, numTraces)
                        .mapToObj(j -> {
                            Instant traceStart = j == 0 ? threadStartTime : threadStartTime.plusMillis(j * 50L);
                            Instant traceEnd = j == (numTraces - 1) ? threadEndTime : traceStart.plusMillis(100);
                            return factory.manufacturePojo(Trace.class).toBuilder()
                                    .id(idGenerator.generateId(traceStart))
                                    .projectName(projectName)
                                    .startTime(traceStart)
                                    .endTime(traceEnd)
                                    .threadId(threadId)
                                    .build();
                        })
                        .toList();

                // A thread's created_at is min(trace.created_at), and trace.created_at defaults to
                // now64(9) evaluated once per insert block. Inserting all threads in one batch would
                // give them the same created_at, making CREATED_AT filters match multiple threads.
                // Insert each thread in its own batch so every thread gets a distinct created_at.
                traceResourceClient.batchCreateTraces(traces, API_KEY, WORKSPACE_NAME);

                // The backend computes thread duration as max(endTime) - min(startTime) across all
                // traces. With small random durations an intermediate trace can end after the last
                // one, so derive the expected duration from the actual trace bounds rather than
                // assuming threadEndTime is the maximum.
                Instant actualThreadEnd = traces.stream()
                        .map(Trace::endTime)
                        .max(Comparator.naturalOrder())
                        .orElse(threadEndTime);
                threadDurations.add(threadStartTime.until(actualThreadEnd, ChronoUnit.MICROS) / 1000.0);
            }

            Mono.delay(Duration.ofMillis(100)).block();
            traceResourceClient.closeTraceThreads(Set.copyOf(threadIds), null, projectName, API_KEY, WORKSPACE_NAME);

            return Pair.of(threadIds, threadDurations);
        }

        private BigDecimal createThreadsAndGetAvgDuration(String projectName, Instant marker) {
            var result = createTraceThreadsWithDuration(projectName, marker, 3);
            double avg = result.getRight().stream().mapToDouble(Double::doubleValue).average().orElse(0);
            return BigDecimal.valueOf(avg).setScale(9, RoundingMode.HALF_UP);
        }
    }

    @Nested
    @DisplayName("Thread cost")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class ThreadCostTest {

        @ParameterizedTest
        @EnumSource(value = TimeInterval.class, names = "TOTAL", mode = EnumSource.Mode.EXCLUDE)
        void happyPath(TimeInterval interval) {
            mockTargetWorkspace();

            Instant marker = getIntervalStart(interval);
            String projectName = RandomStringUtils.secure().nextAlphabetic(10);
            var projectId = projectResourceClient.createProject(projectName, API_KEY, WORKSPACE_NAME);

            var costMinus3 = Map.of(ProjectMetricsDAO.NAME_THREAD_COST,
                    createThreadsAndGetTotalCost(projectName, subtract(marker, TIME_BUCKET_3, interval)));
            var costMinus1 = Map.of(ProjectMetricsDAO.NAME_THREAD_COST,
                    createThreadsAndGetTotalCost(projectName, subtract(marker, TIME_BUCKET_1, interval)));
            var costCurrent = Map.of(ProjectMetricsDAO.NAME_THREAD_COST,
                    createThreadsAndGetTotalCost(projectName, marker));

            getMetricsAndAssert(projectId, ProjectMetricRequest.builder()
                    .metricType(MetricType.THREAD_COST)
                    .interval(interval)
                    .intervalStart(subtract(marker, TIME_BUCKET_4, interval))
                    .intervalEnd(getIntervalEnd(marker, interval))
                    .build(), marker, List.of(ProjectMetricsDAO.NAME_THREAD_COST), BigDecimal.class,
                    costMinus3, costMinus1, costCurrent);
        }

        @ParameterizedTest
        @MethodSource
        void happyPathWithFilter(Function<TraceThread, TraceThreadFilter> getFilter, List<Integer> expectedIndexes) {
            mockTargetWorkspace();
            TimeInterval interval = TimeInterval.HOURLY;
            Instant marker = getIntervalStart(interval);
            String projectName = RandomStringUtils.secure().nextAlphabetic(10);
            var projectId = projectResourceClient.createProject(projectName, API_KEY, WORKSPACE_NAME);

            var threadsMinus3 = createTraceThreadsWithCost(projectName,
                    subtract(marker, TIME_BUCKET_3, interval), 5, 7);
            var threadForFilterId = threadsMinus3.getLeft().getFirst();

            BigDecimal costFiltered = threadsMinus3.getRight().getFirst();
            BigDecimal costOthers = threadsMinus3.getRight().subList(1, threadsMinus3.getRight().size()).stream()
                    .reduce(BigDecimal.ZERO, BigDecimal::add);

            BigDecimal costMinus1 = createThreadsAndGetTotalCost(projectName,
                    subtract(marker, TIME_BUCKET_1, interval));
            BigDecimal costCurrent = createThreadsAndGetTotalCost(projectName, marker);

            var createdThread = traceResourceClient.getTraceThread(threadForFilterId, projectId, API_KEY,
                    WORKSPACE_NAME);

            var update = factory.manufacturePojo(TraceThreadUpdate.class);
            traceResourceClient.updateThread(update, createdThread.threadModelId(), API_KEY, WORKSPACE_NAME, 204);

            var scores = PodamFactoryUtils.manufacturePojoList(factory, FeedbackScoreBatchItemThread.class)
                    .stream()
                    .map(score -> (FeedbackScoreBatchItemThread) score.toBuilder()
                            .threadId(createdThread.id())
                            .projectName(projectName)
                            .build())
                    .toList();
            traceResourceClient.threadFeedbackScores(scores, API_KEY, WORKSPACE_NAME);

            var updatedThread = traceResourceClient.getTraceThread(threadForFilterId, projectId, API_KEY,
                    WORKSPACE_NAME);

            var expectedValues = Arrays.<Map<String, BigDecimal>>asList(
                    Map.of(ProjectMetricsDAO.NAME_THREAD_COST, costFiltered),
                    Map.of(ProjectMetricsDAO.NAME_THREAD_COST, costOthers),
                    Map.of(ProjectMetricsDAO.NAME_THREAD_COST, costMinus1),
                    Map.of(ProjectMetricsDAO.NAME_THREAD_COST, costCurrent),
                    null);

            getMetricsAndAssert(projectId, ProjectMetricRequest.builder()
                    .metricType(MetricType.THREAD_COST)
                    .interval(interval)
                    .intervalStart(subtract(marker, TIME_BUCKET_4, interval))
                    .intervalEnd(getIntervalEnd(marker, interval))
                    .threadFilters(List.of(getFilter.apply(updatedThread)))
                    .build(), marker, List.of(ProjectMetricsDAO.NAME_THREAD_COST), BigDecimal.class,
                    expectedValues.get(expectedIndexes.get(0)),
                    expectedValues.get(expectedIndexes.get(1)),
                    expectedValues.get(expectedIndexes.get(2)));
        }

        Stream<Arguments> happyPathWithFilter() {
            return ProjectMetricsResourceTest.threadHappyPathWithFilterArguments();
        }

        @ParameterizedTest
        @EnumSource(value = Source.class, names = "SDK", mode = EnumSource.Mode.EXCLUDE)
        @DisplayName("the UI's source = sdk filter sums only the cost of sdk traces, like the thread list")
        void whenSourceFilterIsSdk_thenOnlySdkTracesCostSummed(Source otherSource) {
            mockTargetWorkspace();
            TimeInterval interval = TimeInterval.HOURLY;
            Instant marker = getIntervalStart(interval);
            String projectName = RandomStringUtils.secure().nextAlphabetic(10);
            var projectId = projectResourceClient.createProject(projectName, API_KEY, WORKSPACE_NAME);

            createSdkOtherSourceAndMixedThreads(projectName, subtract(marker, TIME_BUCKET_1, interval), otherSource);

            var request = ProjectMetricRequest.builder()
                    .metricType(MetricType.THREAD_COST)
                    .interval(interval)
                    .intervalStart(subtract(marker, TIME_BUCKET_4, interval))
                    .intervalEnd(getIntervalEnd(marker, interval))
                    .build();

            var sdkTracesCost = Map.of(ProjectMetricsDAO.NAME_THREAD_COST,
                    SDK_THREAD_COST.add(MIXED_THREAD_SDK_TRACE_COST));
            var allTracesCost = Map.of(ProjectMetricsDAO.NAME_THREAD_COST,
                    SDK_THREAD_COST.add(OTHER_SOURCE_THREAD_COST)
                            .add(MIXED_THREAD_SDK_TRACE_COST)
                            .add(MIXED_THREAD_OTHER_SOURCE_TRACE_COST));

            getMetricsAndAssert(projectId, request.toBuilder().threadFilters(List.of(sdkSourceThreadFilter())).build(),
                    marker, List.of(ProjectMetricsDAO.NAME_THREAD_COST), BigDecimal.class,
                    null, sdkTracesCost, null);
            getMetricsAndAssert(projectId, request, marker, List.of(ProjectMetricsDAO.NAME_THREAD_COST),
                    BigDecimal.class, null, allTracesCost, null);
        }

        private Pair<List<String>, List<BigDecimal>> createTraceThreadsWithCost(String projectName, Instant marker,
                int count) {
            return createTraceThreadsWithCost(projectName, marker, count, null);
        }

        private Pair<List<String>, List<BigDecimal>> createTraceThreadsWithCost(String projectName, Instant marker,
                int count, Integer firstThreadTraceCount) {
            List<String> threadIds = new ArrayList<>();
            List<BigDecimal> threadCosts = new ArrayList<>();
            List<Trace> allTraces = new ArrayList<>();
            List<Span> allSpans = new ArrayList<>();

            for (int i = 0; i < count; i++) {
                String threadId = RandomStringUtils.secure().nextAlphabetic(10);
                threadIds.add(threadId);
                int numTraces = firstThreadTraceCount != null && i == 0 ? firstThreadTraceCount : 2 + i;
                BigDecimal threadCost = BigDecimal.ZERO;

                for (int j = 0; j < numTraces; j++) {
                    Instant traceStart = marker.plusMillis(i * 100L + j * 50L);

                    Trace trace = factory.manufacturePojo(Trace.class).toBuilder()
                            .id(idGenerator.generateId(traceStart))
                            .projectName(projectName)
                            .startTime(traceStart)
                            .threadId(threadId)
                            .build();
                    allTraces.add(trace);

                    BigDecimal spanCost = BigDecimal.valueOf(Math.abs(RANDOM.nextInt(10000)));
                    Span span = factory.manufacturePojo(Span.class).toBuilder()
                            .id(idGenerator.generateId(traceStart))
                            .projectName(projectName)
                            .traceId(trace.id())
                            .startTime(traceStart)
                            .totalEstimatedCost(spanCost)
                            .build();
                    allSpans.add(span);
                    threadCost = threadCost.add(spanCost);
                }
                threadCosts.add(threadCost);
            }

            if (firstThreadTraceCount != null) {
                batchCreateTracesStartingWithThread(projectName, allTraces, threadIds.getFirst());
            } else {
                traceResourceClient.batchCreateTraces(allTraces, API_KEY, WORKSPACE_NAME);
            }
            spanResourceClient.batchCreateSpans(allSpans, API_KEY, WORKSPACE_NAME);
            Mono.delay(Duration.ofMillis(100)).block();
            traceResourceClient.closeTraceThreads(Set.copyOf(threadIds), null, projectName, API_KEY, WORKSPACE_NAME);

            return Pair.of(threadIds, threadCosts);
        }

        @ParameterizedTest
        @EnumSource(value = TimeInterval.class, names = "TOTAL", mode = EnumSource.Mode.EXCLUDE)
        @DisplayName("cost lands in the bucket the trace ids were minted in, as the thread count does, not the one they ran in")
        void whenTraceIdsMintedAfterTheirStartTime_thenCostBucketsByTraceIdTime(TimeInterval interval) {
            mockTargetWorkspace();

            Instant marker = getIntervalStart(interval);
            String projectName = RandomStringUtils.secure().nextAlphabetic(10);
            var projectId = projectResourceClient.createProject(projectName, API_KEY, WORKSPACE_NAME);

            BigDecimal cost = createThreadsWithTraceIdsMintedAtAndGetTotalCost(projectName,
                    subtract(marker, TIME_BUCKET_3, interval), subtract(marker, TIME_BUCKET_1, interval));

            var costMinus1 = Map.of(ProjectMetricsDAO.NAME_THREAD_COST, cost);

            getMetricsAndAssert(projectId, ProjectMetricRequest.builder()
                    .metricType(MetricType.THREAD_COST)
                    .interval(interval)
                    .intervalStart(subtract(marker, TIME_BUCKET_4, interval))
                    .intervalEnd(getIntervalEnd(marker, interval))
                    .build(), marker, List.of(ProjectMetricsDAO.NAME_THREAD_COST), BigDecimal.class,
                    null, costMinus1, null);
        }

        private BigDecimal createThreadsWithTraceIdsMintedAtAndGetTotalCost(String projectName, Instant ranAt,
                Instant traceIdsMintedAt) {
            List<String> threadIds = new ArrayList<>();
            List<Trace> allTraces = new ArrayList<>();
            List<Span> allSpans = new ArrayList<>();
            BigDecimal total = BigDecimal.ZERO;

            for (int i = 0; i < 3; i++) {
                String threadId = RandomStringUtils.secure().nextAlphabetic(10);
                threadIds.add(threadId);

                for (int j = 0; j < 2; j++) {
                    long offset = i * 100L + j * 50L;
                    Trace trace = factory.manufacturePojo(Trace.class).toBuilder()
                            .id(idGenerator.generateId(traceIdsMintedAt.plusMillis(offset)))
                            .projectName(projectName)
                            .startTime(ranAt.plusMillis(offset))
                            .threadId(threadId)
                            .build();
                    allTraces.add(trace);

                    BigDecimal spanCost = BigDecimal.valueOf(Math.abs(RANDOM.nextInt(10000)));
                    allSpans.add(factory.manufacturePojo(Span.class).toBuilder()
                            .id(idGenerator.generateId(ranAt.plusMillis(offset)))
                            .projectName(projectName)
                            .traceId(trace.id())
                            .startTime(ranAt.plusMillis(offset))
                            .totalEstimatedCost(spanCost)
                            .build());
                    total = total.add(spanCost);
                }
            }

            traceResourceClient.batchCreateTraces(allTraces, API_KEY, WORKSPACE_NAME);
            spanResourceClient.batchCreateSpans(allSpans, API_KEY, WORKSPACE_NAME);
            Mono.delay(Duration.ofMillis(100)).block();
            traceResourceClient.closeTraceThreads(Set.copyOf(threadIds), null, projectName, API_KEY, WORKSPACE_NAME);

            return total;
        }

        private BigDecimal createThreadsAndGetTotalCost(String projectName, Instant marker) {
            var result = createTraceThreadsWithCost(projectName, marker, 3);
            return result.getRight().stream().reduce(BigDecimal.ZERO, BigDecimal::add);
        }
    }

    @Nested
    @DisplayName("Total interval aggregation")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class TotalIntervalTest {

        @Test
        void traceCount() {
            mockTargetWorkspace();

            Instant marker = Instant.now().truncatedTo(ChronoUnit.HOURS);
            String projectName = RandomStringUtils.secure().nextAlphabetic(10);
            var projectId = projectResourceClient.createProject(projectName, API_KEY, WORKSPACE_NAME);

            // create traces across different time buckets
            createTraces(projectName, marker.minus(3, ChronoUnit.HOURS), 3);
            createTraces(projectName, marker.minus(1, ChronoUnit.HOURS), 2);
            createTraces(projectName, marker, 1);

            Instant intervalStart = marker.minus(4, ChronoUnit.HOURS);
            var response = projectMetricsResourceClient.getProjectMetrics(projectId,
                    ProjectMetricRequest.builder()
                            .metricType(MetricType.TRACE_COUNT)
                            .interval(TimeInterval.TOTAL)
                            .intervalStart(intervalStart)
                            .intervalEnd(Instant.now())
                            .build(),
                    Integer.class, API_KEY, WORKSPACE_NAME);

            assertThat(response.projectId()).isEqualTo(projectId);
            assertThat(response.metricType()).isEqualTo(MetricType.TRACE_COUNT);
            assertThat(response.interval()).isEqualTo(TimeInterval.TOTAL);
            assertThat(response.results()).hasSize(1);

            var result = response.results().getFirst();
            assertThat(result.name()).isEqualTo(ProjectMetricsDAO.NAME_TRACES);
            assertThat(result.data()).hasSize(1);
            assertThat(result.data().getFirst().value()).isEqualTo(6);
            assertThat(result.data().getFirst().time()).isEqualTo(intervalStart);
        }

        private List<Trace> createTraces(String projectName, Instant marker, int count) {
            List<Trace> traces = IntStream.range(0, count)
                    .mapToObj(i -> {
                        Instant traceStartTime = marker.plus(i, ChronoUnit.SECONDS);
                        return factory.manufacturePojo(Trace.class).toBuilder()
                                .id(idGenerator.generateId(traceStartTime))
                                .projectName(projectName)
                                .startTime(traceStartTime)
                                .build();
                    })
                    .toList();
            traceResourceClient.batchCreateTraces(traces, API_KEY, WORKSPACE_NAME);
            return traces;
        }
    }

    @Nested
    @DisplayName("Cross-filter isolation: metrics must ignore filters from other entity types")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class CrossFilterIsolationTest {

        @ParameterizedTest
        @EnumSource(MetricType.class)
        void shouldNotFailWhenCrossEntityFiltersArePresent(MetricType metricType) {
            mockTargetWorkspace();
            TimeInterval interval = TimeInterval.HOURLY;
            Instant marker = Instant.now().truncatedTo(ChronoUnit.HOURS);

            String projectName = RandomStringUtils.secure().nextAlphabetic(10);
            var projectId = projectResourceClient.createProject(projectName, API_KEY, WORKSPACE_NAME);

            Instant traceStart = marker.minus(1, ChronoUnit.HOURS);
            var trace = factory.manufacturePojo(Trace.class).toBuilder()
                    .id(idGenerator.generateId(traceStart))
                    .projectName(projectName)
                    .startTime(traceStart)
                    .endTime(traceStart.plusMillis(500))
                    .build();
            traceResourceClient.batchCreateTraces(List.of(trace), API_KEY, WORKSPACE_NAME);

            var span = factory.manufacturePojo(Span.class).toBuilder()
                    .projectName(projectName)
                    .traceId(trace.id())
                    .startTime(traceStart)
                    .endTime(traceStart.plusMillis(200))
                    .build();
            spanResourceClient.createSpan(span, API_KEY, WORKSPACE_NAME);

            // OPIK-5678: frontend always sends all three filter arrays via logsSource
            var request = ProjectMetricRequest.builder()
                    .metricType(metricType)
                    .interval(interval)
                    .intervalStart(marker.minus(2, ChronoUnit.HOURS))
                    .intervalEnd(Instant.now())
                    .traceFilters(List.of(TraceFilter.builder()
                            .field(TraceField.NAME)
                            .operator(EQUAL)
                            .value(trace.name())
                            .build()))
                    .threadFilters(List.of(TraceThreadFilter.builder()
                            .field(TraceThreadField.STATUS)
                            .operator(EQUAL)
                            .value(ACTIVE.getValue())
                            .build()))
                    .spanFilters(List.of(SpanFilter.builder()
                            .field(SpanField.NAME)
                            .operator(EQUAL)
                            .value(span.name())
                            .build()))
                    .build();

            var response = projectMetricsResourceClient.getProjectMetrics(
                    projectId, request, Number.class, API_KEY, WORKSPACE_NAME);

            assertThat(response.projectId()).isEqualTo(projectId);
            assertThat(response.metricType()).isEqualTo(metricType);
            assertThat(response.interval()).isEqualTo(interval);
        }
    }
}
