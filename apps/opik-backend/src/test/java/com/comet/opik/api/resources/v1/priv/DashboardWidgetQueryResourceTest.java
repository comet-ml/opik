package com.comet.opik.api.resources.v1.priv;

import com.comet.opik.api.AnalyticsQueryResponse;
import com.comet.opik.api.Dashboard;
import com.comet.opik.api.DashboardSavedQuery;
import com.comet.opik.api.DashboardScope;
import com.comet.opik.api.DashboardUpdate;
import com.comet.opik.api.DashboardWidgetQueryRequest;
import com.comet.opik.api.Trace;
import com.comet.opik.api.error.ErrorMessage;
import com.comet.opik.api.resources.utils.AuthTestUtils;
import com.comet.opik.api.resources.utils.ClickHouseContainerUtils;
import com.comet.opik.api.resources.utils.ClientSupportUtils;
import com.comet.opik.api.resources.utils.MigrationUtils;
import com.comet.opik.api.resources.utils.MySQLContainerUtils;
import com.comet.opik.api.resources.utils.RedisContainerUtils;
import com.comet.opik.api.resources.utils.TestDropwizardAppExtensionUtils;
import com.comet.opik.api.resources.utils.TestDropwizardAppExtensionUtils.CustomConfig;
import com.comet.opik.api.resources.utils.TestUtils;
import com.comet.opik.api.resources.utils.WireMockUtils;
import com.comet.opik.api.resources.utils.resources.DashboardResourceClient;
import com.comet.opik.api.resources.utils.resources.InsightsViewResourceClient;
import com.comet.opik.api.resources.utils.resources.ProjectResourceClient;
import com.comet.opik.api.resources.utils.resources.TraceResourceClient;
import com.comet.opik.api.resources.utils.resources.ViewsResourceClient;
import com.comet.opik.api.validation.InRangeValidator;
import com.comet.opik.api.view.View;
import com.comet.opik.api.view.ViewArea;
import com.comet.opik.api.view.ViewCreate;
import com.comet.opik.api.view.ViewInput;
import com.comet.opik.api.view.ViewInputKind;
import com.comet.opik.api.view.ViewType;
import com.comet.opik.api.view.ViewVersionCreate;
import com.comet.opik.domain.FreeFormSqlConcurrencyLimiter;
import com.comet.opik.domain.FreeFormSqlQueryService;
import com.comet.opik.extensions.DropwizardAppExtensionProvider;
import com.comet.opik.extensions.RegisterApp;
import com.comet.opik.infrastructure.RateLimitConfig.LimitConfig;
import com.comet.opik.infrastructure.auth.WorkspaceUserPermission;
import com.comet.opik.infrastructure.lock.LockService;
import com.comet.opik.podam.PodamFactoryUtils;
import com.comet.opik.utils.JsonUtils;
import com.fasterxml.jackson.databind.JsonNode;
import com.redis.testcontainers.RedisContainer;
import jakarta.annotation.Nullable;
import jakarta.ws.rs.client.Entity;
import jakarta.ws.rs.client.WebTarget;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.Response;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.testcontainers.clickhouse.ClickHouseContainer;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.lifecycle.Startables;
import org.testcontainers.mysql.MySQLContainer;
import reactor.core.publisher.Mono;
import ru.vyarus.dropwizard.guice.test.ClientSupport;
import ru.vyarus.dropwizard.guice.test.jupiter.ext.TestDropwizardAppExtension;
import uk.co.jemos.podam.api.PodamFactory;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static com.comet.opik.api.resources.utils.ClickHouseContainerUtils.DATABASE_NAME;
import static com.comet.opik.api.resources.utils.WireMockUtils.WireMockRuntime;
import static com.comet.opik.api.resources.utils.resources.DashboardTestDataFactory.createPartialDashboard;
import static com.comet.opik.infrastructure.auth.RequestContext.WORKSPACE_HEADER;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.matching;
import static com.github.tomakehurst.wiremock.client.WireMock.matchingJsonPath;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@DisplayName("Dashboard Widget Query Resource Test")
@ExtendWith(DropwizardAppExtensionProvider.class)
class DashboardWidgetQueryResourceTest {

    private static final String USER = UUID.randomUUID().toString();

    private static final String API_KEY_A = UUID.randomUUID().toString();
    private static final String WORKSPACE_NAME_A = UUID.randomUUID().toString();
    private static final String WORKSPACE_ID_A = UUID.randomUUID().toString();

    private static final String API_KEY_B = UUID.randomUUID().toString();
    private static final String WORKSPACE_NAME_B = UUID.randomUUID().toString();
    private static final String WORKSPACE_ID_B = UUID.randomUUID().toString();

    // Its own workspace, so holding its slots does not affect the other tests.
    private static final String API_KEY_C = UUID.randomUUID().toString();
    private static final String WORKSPACE_NAME_C = UUID.randomUUID().toString();
    private static final String WORKSPACE_ID_C = UUID.randomUUID().toString();

    private static final String WINDOWED_QUERY = "SELECT toJSONString(map('id', toString(id))) AS result FROM traces"
            + " WHERE start_time >= {{window_start}} AND start_time <= {{window_end}}";

    private static final int MAX_CONCURRENT_QUERIES = 2;
    private static final Duration SLOT_WAIT = Duration.ofSeconds(2);

    // Per workspace. Above what any workspace spends across this class, so only the slot test's burst could reach it.
    private static final int RATE_LIMIT = 50;
    private static final String RATE_LIMIT_BUCKET = "dashboardWidgetQueries";
    private static final String RATE_LIMIT_MESSAGE = "You have exceeded the rate limit for dashboard widget queries in this workspace. Please try again later.";

    private static final String INPUT = "rows";
    private static final String VIEW_HTML = "<div id=\"root\"></div><script>onViewData(function (data) {});</script>";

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

        var databaseAnalyticsFactory = ClickHouseContainerUtils.newDatabaseAnalyticsFactory(CLICKHOUSE, DATABASE_NAME);

        MigrationUtils.runMysqlDbMigration(MYSQL);
        MigrationUtils.runClickhouseDbMigration(CLICKHOUSE);

        APP = TestDropwizardAppExtensionUtils.newTestDropwizardAppExtension(
                TestDropwizardAppExtensionUtils.AppContextConfig.builder()
                        .jdbcUrl(MYSQL.getJdbcUrl())
                        .databaseAnalyticsFactory(databaseAnalyticsFactory)
                        .runtimeInfo(wireMock.runtimeInfo())
                        .redisUrl(REDIS.getRedisURI())
                        .rateLimitEnabled(true)
                        .limit(10_000L)
                        .workspaceLimit(10_000L)
                        .limitDurationInSeconds(60L)
                        .customLimits(Map.of(RATE_LIMIT_BUCKET, new LimitConfig("Dashboard-Widget-Queries",
                                "dashboard_widget_queries", RATE_LIMIT, 60, RATE_LIMIT_MESSAGE)))
                        // The read-only ClickHouse users come from users.xml on the container and config-test.yml.
                        .customConfigs(List.of(
                                new CustomConfig("serviceToggles.ollieEnabled", "true"),
                                new CustomConfig("customCharts.enabled", "true"),
                                new CustomConfig("customCharts.maxConcurrentWidgetQueriesPerWorkspace",
                                        String.valueOf(MAX_CONCURRENT_QUERIES)),
                                new CustomConfig("customCharts.maxConcurrentPublicQueriesPerWorkspace",
                                        String.valueOf(MAX_CONCURRENT_QUERIES)),
                                new CustomConfig("customCharts.widgetSlotWait", SLOT_WAIT.toSeconds() + "s")))
                        .build());
    }

    private final PodamFactory factory = PodamFactoryUtils.newPodamFactory();

    private ClientSupport client;
    private String baseURI;
    private DashboardResourceClient dashboardClient;
    private InsightsViewResourceClient insightsViewClient;
    private TraceResourceClient traceResourceClient;
    private LockService lockService;
    private ViewsResourceClient viewsClient;

    private UUID projectIdA;
    private UUID projectIdB;
    private UUID traceIdA;
    private Instant traceStartA;

    @BeforeAll
    void setUpAll(ClientSupport client, LockService lockService) {
        this.client = client;
        this.lockService = lockService;
        baseURI = TestUtils.getBaseUrl(client);

        ClientSupportUtils.config(client);

        AuthTestUtils.mockTargetWorkspace(wireMock.server(), API_KEY_A, WORKSPACE_NAME_A, WORKSPACE_ID_A, USER);
        AuthTestUtils.mockTargetWorkspace(wireMock.server(), API_KEY_B, WORKSPACE_NAME_B, WORKSPACE_ID_B, USER);
        mockDashboardSavedQueriesAuth(API_KEY_A, WORKSPACE_NAME_A, WORKSPACE_ID_A);
        mockDashboardSavedQueriesAuth(API_KEY_B, WORKSPACE_NAME_B, WORKSPACE_ID_B);
        AuthTestUtils.mockTargetWorkspace(wireMock.server(), API_KEY_C, WORKSPACE_NAME_C, WORKSPACE_ID_C, USER);
        mockDashboardSavedQueriesAuth(API_KEY_C, WORKSPACE_NAME_C, WORKSPACE_ID_C);

        var projectResourceClient = new ProjectResourceClient(client, baseURI, factory);
        dashboardClient = new DashboardResourceClient(client, baseURI);
        insightsViewClient = new InsightsViewResourceClient(client, baseURI);
        traceResourceClient = new TraceResourceClient(client, baseURI);
        viewsClient = new ViewsResourceClient(client, baseURI);

        String projectNameA = UUID.randomUUID().toString();
        projectIdA = projectResourceClient.createProject(projectNameA, API_KEY_A, WORKSPACE_NAME_A);
        traceStartA = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        traceIdA = createTrace(projectNameA, traceStartA, API_KEY_A, WORKSPACE_NAME_A);

        String projectNameB = UUID.randomUUID().toString();
        projectIdB = projectResourceClient.createProject(projectNameB, API_KEY_B, WORKSPACE_NAME_B);
        createTrace(projectNameB, traceStartA, API_KEY_B, WORKSPACE_NAME_B);
    }

    @Test
    @DisplayName("runs the dashboard saved query over the requested date range")
    void runWidgetQuery__whenRangeCoversTrace__thenReturnsIt() {
        String widgetId = UUID.randomUUID().toString();
        UUID dashboardId = dashboardClient.create(
                dashboard(widgetId, "ollie_chart", saveDashboardQuery(WINDOWED_QUERY, projectIdA)),
                API_KEY_A, WORKSPACE_NAME_A);

        var response = run(dashboardClient.callRunWidgetQuery(dashboardId, widgetId,
                window(traceStartA.minus(Duration.ofHours(1)), traceStartA.plus(Duration.ofHours(1))),
                API_KEY_A, WORKSPACE_NAME_A));

        assertThat(response.results()).extracting(node -> node.get("id").asText())
                .containsExactly(traceIdA.toString());
    }

    @Test
    @DisplayName("a date range that excludes the trace returns no rows")
    void runWidgetQuery__whenRangeExcludesTrace__thenNoRows() {
        String widgetId = UUID.randomUUID().toString();
        UUID dashboardId = dashboardClient.create(
                dashboard(widgetId, "ollie_chart", saveDashboardQuery(WINDOWED_QUERY, projectIdA)),
                API_KEY_A, WORKSPACE_NAME_A);

        var response = run(dashboardClient.callRunWidgetQuery(dashboardId, widgetId,
                window(traceStartA.plus(Duration.ofDays(1)), traceStartA.plus(Duration.ofDays(2))),
                API_KEY_A, WORKSPACE_NAME_A));

        assertThat(response.results()).isEmpty();
    }

    @Test
    @DisplayName("a saved project from another workspace returns no rows")
    void runWidgetQuery__whenProjectFromAnotherWorkspace__thenNoRows() {
        String widgetId = UUID.randomUUID().toString();
        UUID dashboardId = dashboardClient.create(
                dashboard(widgetId, "ollie_chart", saveDashboardQuery(WINDOWED_QUERY, projectIdB)),
                API_KEY_A, WORKSPACE_NAME_A);

        var response = run(dashboardClient.callRunWidgetQuery(dashboardId, widgetId, window(null, null),
                API_KEY_A, WORKSPACE_NAME_A));

        assertThat(response.results()).isEmpty();
    }

    @Test
    @DisplayName("runs a dashboard saved query on an insights view")
    void runWidgetQuery__whenInsightsView__thenReturnsRows() {
        String widgetId = UUID.randomUUID().toString();
        UUID viewId = insightsViewClient.create(
                dashboard(widgetId, "ollie_chart", saveDashboardQuery(WINDOWED_QUERY, projectIdA)).toBuilder()
                        .scope(DashboardScope.INSIGHTS).build(),
                API_KEY_A, WORKSPACE_NAME_A);

        var response = run(insightsViewClient.callRunWidgetQuery(viewId, widgetId, window(null, null),
                API_KEY_A, WORKSPACE_NAME_A));

        assertThat(response.results()).extracting(node -> node.get("id").asText())
                .containsExactly(traceIdA.toString());
    }

    @Test
    @DisplayName("an unknown widget, or one that is not an Ollie chart, is not found")
    void runWidgetQuery__whenNoSavedQuery__thenNotFound() {
        String widgetId = UUID.randomUUID().toString();
        UUID dashboardId = dashboardClient.create(
                dashboard(widgetId, "text_markdown", saveDashboardQuery(WINDOWED_QUERY, projectIdA)),
                API_KEY_A, WORKSPACE_NAME_A);

        assertStatus(dashboardClient.callRunWidgetQuery(dashboardId, widgetId, window(null, null), API_KEY_A,
                WORKSPACE_NAME_A), Response.Status.NOT_FOUND);
        assertStatus(dashboardClient.callRunWidgetQuery(dashboardId, UUID.randomUUID().toString(), window(null, null),
                API_KEY_A, WORKSPACE_NAME_A), Response.Status.NOT_FOUND);
        assertStatus(dashboardClient.callRunWidgetQuery(UUID.randomUUID(), widgetId, window(null, null), API_KEY_A,
                WORKSPACE_NAME_A), Response.Status.NOT_FOUND);
    }

    @Test
    @DisplayName("with every workspace widget slot taken waits for one, then returns 429 with Retry-After")
    void runWidgetQuery__whenWorkspaceSlotsTaken__thenTooManyRequestsAfterWait() {
        var widget = createWidget(API_KEY_C, WORKSPACE_NAME_C);
        var lock = widgetSlotLock(WORKSPACE_ID_C);
        var permits = takeAllSlots(lock);

        long start = System.nanoTime();
        try (Response response = dashboardClient.callRunWidgetQuery(widget.dashboardId(), widget.widgetId(),
                window(null, null), API_KEY_C, WORKSPACE_NAME_C)) {
            assertThat(response.getStatus()).isEqualTo(Response.Status.TOO_MANY_REQUESTS.getStatusCode());
            assertThat(response.getHeaderString(HttpHeaders.RETRY_AFTER)).isEqualTo("1");
            assertThat(response.readEntity(ErrorMessage.class)).isEqualTo(
                    new ErrorMessage(List.of(FreeFormSqlConcurrencyLimiter.TOO_MANY_QUERIES_MESSAGE)));
        }
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isGreaterThanOrEqualTo(SLOT_WAIT);

        permits.forEach(permit -> lockService.releaseSlot(lock, permit).block());
    }

    @Test
    @DisplayName("widget queries rejected for want of a slot do not spend the widget rate budget")
    void runWidgetQuery__whenRejectedForSlots__thenRateBudgetNotSpent() {
        String workspaceName = UUID.randomUUID().toString();
        String workspaceId = UUID.randomUUID().toString();
        String apiKey = UUID.randomUUID().toString();
        mockTargetWorkspace(apiKey, workspaceName, workspaceId);
        var widget = createWidget(apiKey, workspaceName);
        var lock = widgetSlotLock(workspaceId);
        var permits = takeAllSlots(lock);

        // More rejections than the rate budget, in parallel so their slot waits overlap. Had they been charged to
        // the budget, the call after the release would be rate limited.
        var statuses = IntStream.rangeClosed(0, RATE_LIMIT).parallel()
                .mapToObj(i -> {
                    try (Response response = dashboardClient.callRunWidgetQuery(widget.dashboardId(),
                            widget.widgetId(), window(null, null), apiKey, workspaceName)) {
                        return response.getStatus() + " " + response.readEntity(String.class);
                    }
                })
                .toList();
        assertThat(statuses).hasSize(RATE_LIMIT + 1).allSatisfy(status -> assertThat(status)
                .startsWith(String.valueOf(Response.Status.TOO_MANY_REQUESTS.getStatusCode()))
                .contains(FreeFormSqlConcurrencyLimiter.TOO_MANY_QUERIES_MESSAGE));

        lockService.releaseSlot(lock, permits.getFirst()).block();

        run(dashboardClient.callRunWidgetQuery(widget.dashboardId(), widget.widgetId(), window(null, null), apiKey,
                workspaceName));
    }

    @Test
    @DisplayName("a widget query waiting for a slot runs once one frees up within the wait")
    void runWidgetQuery__whenSlotFreesDuringWait__thenRuns() {
        String workspaceName = UUID.randomUUID().toString();
        String workspaceId = UUID.randomUUID().toString();
        String apiKey = UUID.randomUUID().toString();
        mockTargetWorkspace(apiKey, workspaceName, workspaceId);
        var widget = createWidget(apiKey, workspaceName);
        var lock = widgetSlotLock(workspaceId);
        var permits = takeAllSlots(lock);

        Mono.delay(SLOT_WAIT.dividedBy(4))
                .then(lockService.releaseSlot(lock, permits.getFirst()))
                .subscribe();

        run(dashboardClient.callRunWidgetQuery(widget.dashboardId(), widget.widgetId(), window(null, null), apiKey,
                workspaceName));
    }

    @Test
    @DisplayName("public analytics-queries callers holding every public slot do not block widget queries")
    void runWidgetQuery__whenPublicSlotsTaken__thenRuns() {
        String workspaceName = UUID.randomUUID().toString();
        String workspaceId = UUID.randomUUID().toString();
        String apiKey = UUID.randomUUID().toString();
        mockTargetWorkspace(apiKey, workspaceName, workspaceId);
        var widget = createWidget(apiKey, workspaceName);
        takeAllSlots(FreeFormSqlConcurrencyLimiter.slotLock(workspaceId, FreeFormSqlConcurrencyLimiter.Pool.PUBLIC,
                MAX_CONCURRENT_QUERIES));

        run(dashboardClient.callRunWidgetQuery(widget.dashboardId(), widget.widgetId(), window(null, null), apiKey,
                workspaceName));
    }

    private record Widget(UUID dashboardId, String widgetId) {
    }

    private Widget createWidget(String apiKey, String workspaceName) {
        String widgetId = UUID.randomUUID().toString();
        UUID queryId;
        try (var response = callSaveDashboardQuery(WINDOWED_QUERY, null, apiKey, workspaceName)) {
            assertThat(response.getStatus()).isEqualTo(Response.Status.CREATED.getStatusCode());
            queryId = response.readEntity(DashboardSavedQuery.class).id();
        }
        return new Widget(dashboardClient.create(dashboard(widgetId, "ollie_chart", queryId), apiKey, workspaceName),
                widgetId);
    }

    private static LockService.Lock widgetSlotLock(String workspaceId) {
        return FreeFormSqlConcurrencyLimiter.slotLock(workspaceId, FreeFormSqlConcurrencyLimiter.Pool.WIDGETS,
                MAX_CONCURRENT_QUERIES);
    }

    /** Leased longer than the test can run, so only an explicit release frees a slot. */
    private List<String> takeAllSlots(LockService.Lock lock) {
        var permits = IntStream.range(0, MAX_CONCURRENT_QUERIES)
                .mapToObj(i -> lockService.tryAcquireSlot(lock, MAX_CONCURRENT_QUERIES, Duration.ofMinutes(10)).block())
                .toList();
        assertThat(permits).doesNotContainNull();
        return permits;
    }

    @Test
    @DisplayName("a dashboard of another workspace is not found")
    void runWidgetQuery__whenDashboardOfAnotherWorkspace__thenNotFound() {
        String widgetId = UUID.randomUUID().toString();
        UUID dashboardIdB = dashboardClient.create(dashboard(widgetId, "ollie_chart", null),
                API_KEY_B, WORKSPACE_NAME_B);

        assertStatus(dashboardClient.callRunWidgetQuery(dashboardIdB, widgetId, window(null, null), API_KEY_A,
                WORKSPACE_NAME_A), Response.Status.NOT_FOUND);
    }

    @Test
    @DisplayName("a date range that ends before it starts is rejected")
    void runWidgetQuery__whenRangeReversed__thenBadRequest() {
        String widgetId = UUID.randomUUID().toString();
        UUID dashboardId = dashboardClient.create(
                dashboard(widgetId, "ollie_chart", saveDashboardQuery(WINDOWED_QUERY, projectIdA)),
                API_KEY_A, WORKSPACE_NAME_A);

        assertStatus(dashboardClient.callRunWidgetQuery(dashboardId, widgetId,
                window(traceStartA, traceStartA.minus(Duration.ofHours(1))), API_KEY_A, WORKSPACE_NAME_A),
                Response.Status.BAD_REQUEST);
    }

    static Stream<Arguments> dateRangeBounds() {
        var min = Instant.parse(InRangeValidator.MIN_ANALYTICS_DB);
        var maxExclusive = Instant.parse(InRangeValidator.MAX_ANALYTICS_DB_PRECISION_9);
        return Stream.of(
                arguments("start before the minimum", min.minusNanos(1), null, Response.Status.BAD_REQUEST),
                arguments("end at the exclusive maximum", null, maxExclusive, Response.Status.BAD_REQUEST),
                arguments("end after the maximum", null, maxExclusive.plus(Duration.ofDays(1)),
                        Response.Status.BAD_REQUEST),
                arguments("start at the minimum, end just below the maximum", min, maxExclusive.minusNanos(1),
                        Response.Status.OK));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("dateRangeBounds")
    @DisplayName("a date range outside DateTime64(9) is rejected, and its edges are accepted")
    void runWidgetQuery__whenRangeAtBounds__thenStatus(String description, @Nullable Instant start,
            @Nullable Instant end, Response.Status expected) {
        String widgetId = UUID.randomUUID().toString();
        UUID dashboardId = dashboardClient.create(
                dashboard(widgetId, "ollie_chart", saveDashboardQuery(WINDOWED_QUERY, projectIdA)),
                API_KEY_A, WORKSPACE_NAME_A);

        assertStatus(dashboardClient.callRunWidgetQuery(dashboardId, widgetId, window(start, end), API_KEY_A,
                WORKSPACE_NAME_A), expected);
    }

    @ParameterizedTest
    @EnumSource(value = WorkspaceUserPermission.class, names = {"DASHBOARD_VIEW", "PROJECT_DATA_VIEW"})
    @DisplayName("a member without a required permission is refused")
    void runWidgetQuery__whenPermissionDenied__thenForbidden(WorkspaceUserPermission denied) {
        String apiKey = UUID.randomUUID().toString();
        String workspaceName = UUID.randomUUID().toString();
        AuthTestUtils.mockTargetWorkspaceDenyPermission(wireMock.server(), apiKey, workspaceName, denied.getValue());
        String widgetId = UUID.randomUUID().toString();

        assertStatus(dashboardClient.callRunWidgetQuery(UUID.randomUUID(), widgetId, window(null, null), apiKey,
                workspaceName), Response.Status.FORBIDDEN);
        assertStatus(insightsViewClient.callRunWidgetQuery(UUID.randomUUID(), widgetId, window(null, null), apiKey,
                workspaceName), Response.Status.FORBIDDEN);
    }

    @Test
    @DisplayName("a dashboard saved query reads back as it was saved")
    void getDashboardSavedQuery__thenReturnsIt() {
        Instant before = Instant.now();
        UUID queryId = saveDashboardQuery(WINDOWED_QUERY, projectIdA);

        try (var response = dashboardSavedQueries().path(queryId.toString()).request()
                .header(HttpHeaders.AUTHORIZATION, API_KEY_A).header(WORKSPACE_HEADER, WORKSPACE_NAME_A).get()) {
            assertThat(response.getStatus()).isEqualTo(Response.Status.OK.getStatusCode());
            var saved = response.readEntity(DashboardSavedQuery.class);
            assertThat(saved).usingRecursiveComparison().ignoringFields("createdAt")
                    .isEqualTo(DashboardSavedQuery.builder().id(queryId).projectId(projectIdA).sql(WINDOWED_QUERY)
                            .createdBy(USER).build());
            // MySQL stamps created_at by its own clock; a second either side absorbs drift from the test's.
            assertThat(saved.createdAt()).isBetween(before.minus(1, ChronoUnit.SECONDS),
                    Instant.now().plus(1, ChronoUnit.SECONDS));
        }
    }

    @Test
    @DisplayName("a query that is too long is refused")
    void saveDashboardQuery__whenTooLong__thenRefused() {
        assertStatus(
                callSaveDashboardQuery("SELECT 1 -- " + "x".repeat(70_000), null, API_KEY_A, WORKSPACE_NAME_A),
                422);
    }

    @Test
    @DisplayName("SQL a widget run would reject is refused on save, with the run's message")
    void saveDashboardQuery__whenRunWouldReject__thenBadRequest() {
        try (var response = callSaveDashboardQuery(
                "SELECT toJSONString(map('q', query)) AS result FROM system.query_log", projectIdA, API_KEY_A,
                WORKSPACE_NAME_A)) {
            assertThat(response.getStatus()).isEqualTo(Response.Status.BAD_REQUEST.getStatusCode());
            assertThat(response.readEntity(ErrorMessage.class).errors())
                    .containsExactly(FreeFormSqlQueryService.ACCESS_DENIED_MESSAGE);
        }
    }

    @Test
    @DisplayName("a query dividing by the date range's width is accepted on save, as every run has a non-empty range")
    void saveDashboardQuery__whenDividingByWindowWidth__thenCreated() {
        var sql = "SELECT toJSONString(map('bucket_seconds', toString(intDiv(604800,"
                + " dateDiff('second', {{window_start}}, {{window_end}}))))) AS result FROM traces"
                + " WHERE start_time >= {{window_start}} AND start_time <= {{window_end}} LIMIT 1";

        try (var response = callSaveDashboardQuery(sql, projectIdA, API_KEY_A, WORKSPACE_NAME_A)) {
            assertThat(response.getStatus()).isEqualTo(Response.Status.CREATED.getStatusCode());
        }
    }

    @Test
    @DisplayName("a dashboard cannot carry SQL in an Ollie chart, or reference a query that was not saved")
    void createDashboard__whenChartCarriesSqlOrUnknownQuery__thenUnprocessable() {
        String widgetId = UUID.randomUUID().toString();
        JsonNode inlineSql = JsonUtils.valueToTree(Map.of("sections", List.of(Map.of(
                "id", UUID.randomUUID().toString(),
                "widgets", List.of(Map.of("id", widgetId, "type", "ollie_chart",
                        "config", Map.of("query", Map.of("sql", WINDOWED_QUERY))))))));

        assertStatus(dashboardClient.callCreate(createPartialDashboard(DashboardScope.WORKSPACE).config(inlineSql)
                .build(), API_KEY_A, WORKSPACE_NAME_A), 422);
        assertStatus(dashboardClient.callCreate(dashboard(widgetId, "ollie_chart", UUID.randomUUID()), API_KEY_A,
                WORKSPACE_NAME_A), 422);
    }

    @Test
    @DisplayName("a view widget runs the input query of its pinned version, not of the current one, over the date range")
    void runWidgetQuery__whenViewWidget__thenRunsPinnedVersionInputQuery() {
        String widgetId = UUID.randomUUID().toString();
        View view = createView(saveDashboardQuery(WINDOWED_QUERY, projectIdA));
        viewsClient.createVersion(view.id(), viewVersion(
                saveDashboardQuery("SELECT toJSONString(map('id', 'current')) AS result FROM traces", projectIdA)),
                API_KEY_A, WORKSPACE_NAME_A);
        UUID dashboardId = dashboardClient.create(viewDashboard(widgetId, view.id().toString(), 1), API_KEY_A,
                WORKSPACE_NAME_A);

        var covering = run(dashboardClient.callRunWidgetQuery(dashboardId, widgetId,
                withInput(window(traceStartA.minus(Duration.ofHours(1)), traceStartA.plus(Duration.ofHours(1))),
                        INPUT),
                API_KEY_A, WORKSPACE_NAME_A));
        var excluding = run(dashboardClient.callRunWidgetQuery(dashboardId, widgetId,
                withInput(window(traceStartA.plus(Duration.ofDays(1)), traceStartA.plus(Duration.ofDays(2))), INPUT),
                API_KEY_A, WORKSPACE_NAME_A));

        assertThat(covering.results()).extracting(node -> node.get("id").asText())
                .containsExactly(traceIdA.toString());
        assertThat(excluding.results()).isEmpty();
    }

    @Test
    @DisplayName("a view widget runs the input query of the version the request names, which must be a version of its view")
    void runWidgetQuery__whenVersionRequested__thenRunsThatVersionInputQuery() {
        String widgetId = UUID.randomUUID().toString();
        View view = createView(saveDashboardQuery(WINDOWED_QUERY, projectIdA));
        viewsClient.createVersion(view.id(), viewVersion(
                saveDashboardQuery("SELECT toJSONString(map('id', 'version 2')) AS result FROM traces LIMIT 1",
                        projectIdA)),
                API_KEY_A, WORKSPACE_NAME_A);
        UUID dashboardId = dashboardClient.create(viewDashboard(widgetId, view.id().toString(), 1), API_KEY_A,
                WORKSPACE_NAME_A);
        DashboardWidgetQueryRequest request = withInput(window(null, null), INPUT);

        var requested = run(dashboardClient.callRunWidgetQuery(dashboardId, widgetId,
                request.toBuilder().version(2).build(), API_KEY_A, WORKSPACE_NAME_A));

        assertThat(requested.results()).extracting(node -> node.get("id").asText()).containsExactly("version 2");
        assertNotFound(dashboardClient.callRunWidgetQuery(dashboardId, widgetId,
                request.toBuilder().version(3).build(), API_KEY_A, WORKSPACE_NAME_A), "View version not found");
        assertStatus(dashboardClient.callRunWidgetQuery(dashboardId, widgetId,
                request.toBuilder().version(0).build(), API_KEY_A, WORKSPACE_NAME_A), 422);
    }

    @Test
    @DisplayName("a view widget needs a valid input name, and is not found for an unknown input or an input that is not a saved query")
    void runWidgetQuery__whenViewInputMissingOrUnknown__thenRefused() {
        String widgetId = UUID.randomUUID().toString();
        View view = viewsClient.create(viewCreate(Map.of(
                INPUT, queryInput(saveDashboardQuery(WINDOWED_QUERY, projectIdA).toString()),
                "other", queryInput("not-a-uuid"))), API_KEY_A, WORKSPACE_NAME_A);
        UUID dashboardId = dashboardClient.create(viewDashboard(widgetId, view.id().toString(), 1), API_KEY_A,
                WORKSPACE_NAME_A);

        assertStatus(dashboardClient.callRunWidgetQuery(dashboardId, widgetId, window(null, null), API_KEY_A,
                WORKSPACE_NAME_A), Response.Status.BAD_REQUEST);
        assertNotFound(dashboardClient.callRunWidgetQuery(dashboardId, widgetId,
                withInput(window(null, null), "unknown"), API_KEY_A, WORKSPACE_NAME_A),
                "Input 'unknown' not found in view '%s' version '1'".formatted(view.id()));
        assertNotFound(dashboardClient.callRunWidgetQuery(dashboardId, widgetId,
                withInput(window(null, null), "other"), API_KEY_A, WORKSPACE_NAME_A),
                "Input 'other' of view '%s' version '1' has no dashboard saved query".formatted(view.id()));
        assertStatus(dashboardClient.callRunWidgetQuery(dashboardId, widgetId,
                withInput(window(null, null), "x".repeat(101)), API_KEY_A, WORKSPACE_NAME_A), 422);
        assertStatus(dashboardClient.callRunWidgetQuery(dashboardId, widgetId,
                withInput(window(null, null), "not a name"), API_KEY_A, WORKSPACE_NAME_A), 422);
    }

    @Test
    @DisplayName("a view input that names a saved query of another workspace, or an unknown one, is not found")
    void runWidgetQuery__whenViewInputQueryOfAnotherWorkspaceOrUnknown__thenNotFound() {
        UUID foreignQueryId;
        try (var response = callSaveDashboardQuery(WINDOWED_QUERY, projectIdB, API_KEY_B, WORKSPACE_NAME_B)) {
            assertThat(response.getStatus()).isEqualTo(Response.Status.CREATED.getStatusCode());
            foreignQueryId = response.readEntity(DashboardSavedQuery.class).id();
        }
        String widgetId = UUID.randomUUID().toString();
        View view = viewsClient.create(viewCreate(Map.of(
                "foreign", queryInput(foreignQueryId.toString()),
                "unknown", queryInput(UUID.randomUUID().toString()))), API_KEY_A, WORKSPACE_NAME_A);
        UUID dashboardId = dashboardClient.create(viewDashboard(widgetId, view.id().toString(), 1), API_KEY_A,
                WORKSPACE_NAME_A);
        String expected = "No dashboard saved query for widget '%s'".formatted(widgetId);

        assertNotFound(dashboardClient.callRunWidgetQuery(dashboardId, widgetId,
                withInput(window(null, null), "foreign"), API_KEY_A, WORKSPACE_NAME_A), expected);
        assertNotFound(dashboardClient.callRunWidgetQuery(dashboardId, widgetId,
                withInput(window(null, null), "unknown"), API_KEY_A, WORKSPACE_NAME_A), expected);
    }

    @Test
    @DisplayName("a view widget whose pinned version or view was deleted after the save is not found")
    void runWidgetQuery__whenPinnedVersionOrViewDeleted__thenNotFound() {
        String versionWidgetId = UUID.randomUUID().toString();
        View versionDeleted = createView(saveDashboardQuery(WINDOWED_QUERY, projectIdA));
        viewsClient.createVersion(versionDeleted.id(), viewVersion(saveDashboardQuery(WINDOWED_QUERY, projectIdA)),
                API_KEY_A, WORKSPACE_NAME_A);
        UUID versionDashboardId = dashboardClient.create(
                viewDashboard(versionWidgetId, versionDeleted.id().toString(), 1), API_KEY_A, WORKSPACE_NAME_A);
        viewsClient.deleteVersion(versionDeleted.id(), 1, API_KEY_A, WORKSPACE_NAME_A);

        String viewWidgetId = UUID.randomUUID().toString();
        View viewDeleted = createView(saveDashboardQuery(WINDOWED_QUERY, projectIdA));
        UUID viewDashboardId = dashboardClient.create(viewDashboard(viewWidgetId, viewDeleted.id().toString(), 1),
                API_KEY_A, WORKSPACE_NAME_A);
        viewsClient.delete(viewDeleted.id(), API_KEY_A, WORKSPACE_NAME_A);

        assertNotFound(dashboardClient.callRunWidgetQuery(versionDashboardId, versionWidgetId,
                withInput(window(null, null), INPUT), API_KEY_A, WORKSPACE_NAME_A), "View version not found");
        assertNotFound(dashboardClient.callRunWidgetQuery(viewDashboardId, viewWidgetId,
                withInput(window(null, null), INPUT), API_KEY_A, WORKSPACE_NAME_A), "View not found");
    }

    static Stream<Arguments> invalidViewWidgets() {
        return Stream.of(
                arguments("view id that is not a UUID", "not-a-uuid", 1, "config.view_id"),
                arguments("version below 1", null, 0, "config.version"),
                arguments("missing version", null, null, "config.version"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("invalidViewWidgets")
    @DisplayName("a dashboard cannot save a view widget without a view id and a positive version")
    void saveDashboard__whenViewWidgetInvalid__thenUnprocessable(String description, @Nullable String viewId,
            @Nullable Integer version, String expectedError) {
        View view = createView(saveDashboardQuery(WINDOWED_QUERY, projectIdA));
        Dashboard invalid = viewDashboard(UUID.randomUUID().toString(),
                viewId == null ? view.id().toString() : viewId, version);
        UUID existingId = dashboardClient.create(viewDashboard(UUID.randomUUID().toString(), view.id().toString(), 1),
                API_KEY_A, WORKSPACE_NAME_A);

        assertUnprocessable(dashboardClient.callCreate(invalid, API_KEY_A, WORKSPACE_NAME_A), expectedError);
        assertUnprocessable(dashboardClient.callUpdate(existingId,
                DashboardUpdate.builder().config(invalid.config()).build(), API_KEY_A, WORKSPACE_NAME_A),
                expectedError);
    }

    @Test
    @DisplayName("a dashboard with an invalid Ollie chart and an invalid view widget reports both in one response")
    void saveDashboard__whenOllieChartAndViewWidgetInvalid__thenReportsBoth() {
        String chartId = UUID.randomUUID().toString();
        String viewWidgetId = UUID.randomUUID().toString();
        UUID unknownQueryId = UUID.randomUUID();
        JsonNode sections = JsonUtils.valueToTree(Map.of("sections", List.of(Map.of(
                "id", UUID.randomUUID().toString(),
                "widgets", List.of(
                        Map.of("id", chartId, "type", "ollie_chart",
                                "config", Map.of("query", Map.of("id", unknownQueryId.toString()))),
                        Map.of("id", viewWidgetId, "type", "view",
                                "config", Map.of("view_id", "not-a-uuid", "version", 0)))))));

        try (var response = dashboardClient.callCreate(
                createPartialDashboard(DashboardScope.WORKSPACE).config(sections).build(), API_KEY_A,
                WORKSPACE_NAME_A)) {
            assertThat(response.getStatus()).isEqualTo(422);
            assertThat(response.readEntity(ErrorMessage.class).errors()).containsExactlyInAnyOrder(
                    "View widget '%s': config.view_id must be a view id".formatted(viewWidgetId),
                    "View widget '%s': config.version must be a positive integer".formatted(viewWidgetId),
                    "Dashboard saved query '%s' not found".formatted(unknownQueryId));
        }
    }

    @Test
    @DisplayName("a view widget that pins a view of another workspace, or one that does not exist, saves and is not found when run")
    void runWidgetQuery__whenViewOfAnotherWorkspaceOrUnknown__thenNotFound() {
        View viewA = createView(saveDashboardQuery(WINDOWED_QUERY, projectIdA));
        String foreignWidgetId = UUID.randomUUID().toString();
        UUID foreignDashboardId = dashboardClient.create(viewDashboard(foreignWidgetId, viewA.id().toString(), 1),
                API_KEY_B, WORKSPACE_NAME_B);
        String unknownWidgetId = UUID.randomUUID().toString();
        UUID unknownDashboardId = dashboardClient.create(
                viewDashboard(unknownWidgetId, UUID.randomUUID().toString(), 1), API_KEY_A, WORKSPACE_NAME_A);

        assertNotFound(dashboardClient.callRunWidgetQuery(foreignDashboardId, foreignWidgetId,
                withInput(window(null, null), INPUT), API_KEY_B, WORKSPACE_NAME_B), "View not found");
        assertNotFound(dashboardClient.callRunWidgetQuery(unknownDashboardId, unknownWidgetId,
                withInput(window(null, null), INPUT), API_KEY_A, WORKSPACE_NAME_A), "View not found");
    }

    private static Dashboard viewDashboard(String widgetId, String viewId, @Nullable Integer version) {
        Map<String, Object> config = version == null
                ? Map.of("view_id", viewId)
                : Map.of("view_id", viewId, "version", version);
        JsonNode sections = JsonUtils.valueToTree(Map.of("sections", List.of(Map.of(
                "id", UUID.randomUUID().toString(),
                "widgets", List.of(Map.of("id", widgetId, "type", "view", "config", config))))));
        return createPartialDashboard(DashboardScope.WORKSPACE).config(sections).build();
    }

    private View createView(UUID queryId) {
        return viewsClient.create(viewCreate(Map.of(INPUT, queryInput(queryId.toString()))), API_KEY_A,
                WORKSPACE_NAME_A);
    }

    private static ViewCreate viewCreate(Map<String, ViewInput> inputs) {
        return ViewCreate.builder()
                .area(ViewArea.WIDGET)
                .name("view-" + UUID.randomUUID())
                .type(ViewType.HTML)
                .engineVersion(1)
                .inputs(inputs)
                .html(VIEW_HTML)
                .build();
    }

    private static ViewVersionCreate viewVersion(UUID queryId) {
        return ViewVersionCreate.builder()
                .type(ViewType.HTML)
                .engineVersion(1)
                .inputs(Map.of(INPUT, queryInput(queryId.toString())))
                .html(VIEW_HTML)
                .build();
    }

    private static ViewInput queryInput(String queryId) {
        return ViewInput.builder().kind(ViewInputKind.QUERY).queryId(queryId).build();
    }

    private static DashboardWidgetQueryRequest withInput(DashboardWidgetQueryRequest request, String input) {
        return request.toBuilder().input(input).build();
    }

    private static void assertUnprocessable(Response response, String expectedError) {
        try (response) {
            assertThat(response.getStatus()).isEqualTo(422);
            assertThat(response.readEntity(ErrorMessage.class).errors())
                    .anySatisfy(error -> assertThat(error).contains(expectedError));
        }
    }

    private static void assertNotFound(Response response, String expectedMessage) {
        try (response) {
            assertThat(response.getStatus()).isEqualTo(Response.Status.NOT_FOUND.getStatusCode());
            assertThat(response.readEntity(io.dropwizard.jersey.errors.ErrorMessage.class).getMessage())
                    .isEqualTo(expectedMessage);
        }
    }

    private static Dashboard dashboard(String widgetId, String type, @Nullable UUID queryId) {
        Map<String, Object> config = queryId == null ? Map.of() : Map.of("query", Map.of("id", queryId.toString()));
        JsonNode sections = JsonUtils.valueToTree(Map.of("sections", List.of(Map.of(
                "id", UUID.randomUUID().toString(),
                "widgets", List.of(Map.of("id", widgetId, "type", type, "config", config))))));
        return createPartialDashboard(DashboardScope.WORKSPACE).config(sections).build();
    }

    private UUID saveDashboardQuery(String sql, @Nullable UUID projectId) {
        try (var response = callSaveDashboardQuery(sql, projectId, API_KEY_A, WORKSPACE_NAME_A)) {
            assertThat(response.getStatus()).isEqualTo(Response.Status.CREATED.getStatusCode());
            return response.readEntity(DashboardSavedQuery.class).id();
        }
    }

    private Response callSaveDashboardQuery(String sql, @Nullable UUID projectId, String apiKey,
            String workspaceName) {
        return dashboardSavedQueries().request()
                .header(HttpHeaders.AUTHORIZATION, apiKey)
                .header(WORKSPACE_HEADER, workspaceName)
                .post(Entity.json(DashboardSavedQuery.builder().sql(sql).projectId(projectId).build()));
    }

    private void mockTargetWorkspace(String apiKey, String workspaceName, String workspaceId) {
        AuthTestUtils.mockTargetWorkspace(wireMock.server(), apiKey, workspaceName, workspaceId, USER);
        mockDashboardSavedQueriesAuth(apiKey, workspaceName, workspaceId);
    }

    private void mockDashboardSavedQueriesAuth(String apiKey, String workspaceName, String workspaceId) {
        // The default AuthTestUtils stub only matches /v1/private/*; dashboard saved queries authenticate
        // under /v1/internal/*.
        wireMock.server().stubFor(post(urlPathEqualTo("/opik/auth"))
                .withHeader(HttpHeaders.AUTHORIZATION, equalTo(apiKey))
                .withRequestBody(matchingJsonPath("$.workspaceName", equalTo(workspaceName)))
                .withRequestBody(
                        matchingJsonPath("$.path", matching("/v1/internal/dashboard-saved-queries(/.*)?")))
                .willReturn(okJson(AuthTestUtils.newWorkspaceAuthResponse(USER, workspaceId, workspaceName, null))));
    }

    private WebTarget dashboardSavedQueries() {
        return client.target("%s/v1/internal/dashboard-saved-queries".formatted(baseURI));
    }

    private static DashboardWidgetQueryRequest window(@Nullable Instant start, @Nullable Instant end) {
        return DashboardWidgetQueryRequest.builder().intervalStart(start).intervalEnd(end).build();
    }

    private static AnalyticsQueryResponse run(Response response) {
        try (response) {
            assertThat(response.getStatus()).isEqualTo(Response.Status.OK.getStatusCode());
            return response.readEntity(AnalyticsQueryResponse.class);
        }
    }

    private static void assertStatus(Response response, Response.Status expected) {
        assertStatus(response, expected.getStatusCode());
    }

    private static void assertStatus(Response response, int expected) {
        try (response) {
            assertThat(response.getStatus()).isEqualTo(expected);
        }
    }

    private UUID createTrace(String projectName, Instant startTime, String apiKey, String workspaceName) {
        var trace = factory.manufacturePojo(Trace.class).toBuilder()
                .projectName(projectName)
                .startTime(startTime)
                .endTime(startTime.plusMillis(100))
                .build();
        return traceResourceClient.createTrace(trace, apiKey, workspaceName);
    }
}
