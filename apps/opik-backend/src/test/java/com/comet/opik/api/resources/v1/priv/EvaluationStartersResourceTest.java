package com.comet.opik.api.resources.v1.priv;

import com.comet.opik.api.AgentInsightsIssueSeverity;
import com.comet.opik.api.AgentInsightsReport;
import com.comet.opik.api.Dataset;
import com.comet.opik.api.DatasetItem;
import com.comet.opik.api.DatasetItemSource;
import com.comet.opik.api.DatasetType;
import com.comet.opik.api.DatasetUpdate;
import com.comet.opik.api.DatasetVersion;
import com.comet.opik.api.ErrorInfo;
import com.comet.opik.api.EvaluationStarter;
import com.comet.opik.api.EvaluationStarterBuild;
import com.comet.opik.api.EvaluationStarterBuildReport;
import com.comet.opik.api.EvaluationStarterBuildRequest;
import com.comet.opik.api.EvaluationStarterBuildStatus;
import com.comet.opik.api.EvaluationStarterCase;
import com.comet.opik.api.EvaluationStarterCheck;
import com.comet.opik.api.EvaluationStarterCheckKind;
import com.comet.opik.api.EvaluationStarterFlow;
import com.comet.opik.api.EvaluationStarterGuide;
import com.comet.opik.api.EvaluationStarterGuide.Candidate;
import com.comet.opik.api.EvaluationStarterGuide.Signal;
import com.comet.opik.api.EvaluationStarterOffer;
import com.comet.opik.api.EvaluationStarterOption;
import com.comet.opik.api.EvaluationStarterProposal;
import com.comet.opik.api.EvaluatorItem;
import com.comet.opik.api.EvaluatorType;
import com.comet.opik.api.Source;
import com.comet.opik.api.Span;
import com.comet.opik.api.Trace;
import com.comet.opik.api.resources.utils.AuthTestUtils;
import com.comet.opik.api.resources.utils.ClickHouseContainerUtils;
import com.comet.opik.api.resources.utils.ClientSupportUtils;
import com.comet.opik.api.resources.utils.MigrationUtils;
import com.comet.opik.api.resources.utils.MySQLContainerUtils;
import com.comet.opik.api.resources.utils.ProtectedEndpoint;
import com.comet.opik.api.resources.utils.RedisContainerUtils;
import com.comet.opik.api.resources.utils.TestDropwizardAppExtensionUtils;
import com.comet.opik.api.resources.utils.TestDropwizardAppExtensionUtils.CustomConfig;
import com.comet.opik.api.resources.utils.TestUtils;
import com.comet.opik.api.resources.utils.WireMockUtils;
import com.comet.opik.api.resources.utils.resources.AgentInsightsResourceClient;
import com.comet.opik.api.resources.utils.resources.DatasetResourceClient;
import com.comet.opik.api.resources.utils.resources.EvaluationStartersResourceClient;
import com.comet.opik.api.resources.utils.resources.ProjectResourceClient;
import com.comet.opik.api.resources.utils.resources.SpanResourceClient;
import com.comet.opik.api.resources.utils.resources.TraceResourceClient;
import com.comet.opik.domain.IdGenerator;
import com.comet.opik.domain.SpanType;
import com.comet.opik.domain.TestIdGeneratorFactory;
import com.comet.opik.domain.topics.TopicsTestClock;
import com.comet.opik.extensions.DropwizardAppExtensionProvider;
import com.comet.opik.extensions.RegisterApp;
import com.comet.opik.infrastructure.DatabaseAnalyticsFactory;
import com.comet.opik.infrastructure.OpikConfiguration;
import com.comet.opik.infrastructure.ServiceTogglesConfig;
import com.comet.opik.infrastructure.auth.WorkspaceUserPermission;
import com.comet.opik.podam.PodamFactoryUtils;
import com.comet.opik.utils.JsonUtils;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.github.tomakehurst.wiremock.http.Fault;
import com.google.inject.AbstractModule;
import com.google.inject.Injector;
import com.redis.testcontainers.RedisContainer;
import io.dropwizard.jersey.errors.ErrorMessage;
import jakarta.ws.rs.core.HttpHeaders;
import org.apache.commons.lang3.RandomStringUtils;
import org.apache.commons.lang3.RandomUtils;
import org.apache.hc.core5.http.HttpStatus;
import org.awaitility.Awaitility;
import org.jdbi.v3.core.Jdbi;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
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
import ru.vyarus.dropwizard.guice.test.ClientSupport;
import ru.vyarus.dropwizard.guice.test.jupiter.ext.TestDropwizardAppExtension;
import uk.co.jemos.podam.api.PodamFactory;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static com.comet.opik.api.resources.utils.ClickHouseContainerUtils.DATABASE_NAME;
import static com.comet.opik.api.resources.utils.TestDropwizardAppExtensionUtils.newTestDropwizardAppExtension;
import static com.comet.opik.infrastructure.auth.WorkspaceUserPermission.DATASET_CREATE;
import static com.comet.opik.infrastructure.auth.WorkspaceUserPermission.PROJECT_DATA_VIEW;
import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.matching;
import static com.github.tomakehurst.wiremock.client.WireMock.matchingJsonPath;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@DisplayName("Evaluation Starters Resource Test")
@ExtendWith(DropwizardAppExtensionProvider.class)
class EvaluationStartersResourceTest {

    private static final String API_KEY = UUID.randomUUID().toString();
    private static final String USER = UUID.randomUUID().toString();
    private static final String WORKSPACE_ID = UUID.randomUUID().toString();
    private static final String TEST_WORKSPACE = UUID.randomUUID().toString();

    private static final String OTHER_API_KEY = UUID.randomUUID().toString();
    private static final String OTHER_WORKSPACE_ID = UUID.randomUUID().toString();
    private static final String OTHER_WORKSPACE = UUID.randomUUID().toString();

    private static final String TRIGGER_PATH = "/opik/ollie/generate-evaluation-starter";
    private static final int MIN_TRACES = 3;
    private static final int MAX_SUGGESTED = 2;
    private static final int MAX_CASES = 7;
    private static final Duration BUILD_TIMEOUT = Duration.ofMinutes(10);

    private static final String[] BUILD_IGNORED_FIELDS = {"id", "proposal", "createdAt", "lastUpdatedAt"};
    private static final TypeReference<List<EvaluationStarterCase>> CASES = new TypeReference<>() {
    };
    private static final TypeReference<List<EvaluationStarterCheck>> CHECKS = new TypeReference<>() {
    };

    private static final IdGenerator ID_GENERATOR = TestIdGeneratorFactory.create();

    private final RedisContainer REDIS = RedisContainerUtils.newRedisContainer();
    private final GenericContainer<?> ZOOKEEPER_CONTAINER = ClickHouseContainerUtils.newZookeeperContainer();
    private final ClickHouseContainer CLICKHOUSE_CONTAINER = ClickHouseContainerUtils
            .newClickHouseContainer(ZOOKEEPER_CONTAINER);
    private final MySQLContainer MYSQL = MySQLContainerUtils.newMySQLContainer();

    @RegisterApp
    private final TestDropwizardAppExtension APP;

    private final WireMockUtils.WireMockRuntime wireMock;

    // Stands still, so a build is overdue only when a test moves it.
    private final Instant start = Instant.now();
    private final TopicsTestClock clock = new TopicsTestClock(start);

    {
        Startables.deepStart(REDIS, CLICKHOUSE_CONTAINER, MYSQL, ZOOKEEPER_CONTAINER).join();

        wireMock = WireMockUtils.startWireMock();

        DatabaseAnalyticsFactory databaseAnalyticsFactory = ClickHouseContainerUtils
                .newDatabaseAnalyticsFactory(CLICKHOUSE_CONTAINER, DATABASE_NAME);

        MigrationUtils.runMysqlDbMigration(MYSQL);
        MigrationUtils.runClickhouseDbMigration(CLICKHOUSE_CONTAINER);

        APP = newTestDropwizardAppExtension(
                TestDropwizardAppExtensionUtils.AppContextConfig.builder()
                        .jdbcUrl(MYSQL.getJdbcUrl())
                        .databaseAnalyticsFactory(databaseAnalyticsFactory)
                        .redisUrl(REDIS.getRedisURI())
                        .runtimeInfo(wireMock.runtimeInfo())
                        .customConfigs(List.of(
                                new CustomConfig("serviceToggles.evaluationStartersEnabled", "true"),
                                new CustomConfig("serviceToggles.ollieEnabled", "true"),
                                // Lets a test log a trace whose id is dated far ahead, as older data can be.
                                new CustomConfig("uuidValidation.auditOnly", "true"),
                                // On so a caller who is shown masked data can be told apart; the test users hold
                                // original_data_view.
                                new CustomConfig("redaction.enabled", "true"),
                                new CustomConfig("redaction.rules", """
                                        [{"regex":"\\\\d{3}-\\\\d{3}-\\\\d{4}","replace":"[PHONE]"}]"""),
                                new CustomConfig("evaluationStarters.minTraces", String.valueOf(MIN_TRACES)),
                                new CustomConfig("evaluationStarters.maxSuggested", String.valueOf(MAX_SUGGESTED)),
                                new CustomConfig("evaluationStarters.maxCases", String.valueOf(MAX_CASES)),
                                new CustomConfig("evaluationStarters.buildTimeout",
                                        BUILD_TIMEOUT.toMinutes() + "m"),
                                new CustomConfig("evaluationStarters.triggerUrl",
                                        wireMock.runtimeInfo().getHttpBaseUrl() + TRIGGER_PATH)))
                        .modules(List.of(new AbstractModule() {
                            @Override
                            protected void configure() {
                                bind(Clock.class).toInstance(clock);
                            }
                        }))
                        .build());
    }

    private final PodamFactory factory = PodamFactoryUtils.newPodamFactory();

    private EvaluationStartersResourceClient startersClient;
    private ProjectResourceClient projectResourceClient;
    private TraceResourceClient traceResourceClient;
    private SpanResourceClient spanResourceClient;
    private DatasetResourceClient datasetResourceClient;
    private AgentInsightsResourceClient agentInsightsResourceClient;
    private ServiceTogglesConfig serviceToggles;
    private Jdbi jdbi;

    @BeforeAll
    void setUpAll(ClientSupport client, Injector injector) {
        this.serviceToggles = injector.getInstance(OpikConfiguration.class).getServiceToggles();
        this.jdbi = injector.getInstance(Jdbi.class);
        String baseUrl = TestUtils.getBaseUrl(client);
        this.startersClient = new EvaluationStartersResourceClient(client);
        this.projectResourceClient = new ProjectResourceClient(client, baseUrl, factory);
        this.traceResourceClient = new TraceResourceClient(client, baseUrl);
        this.spanResourceClient = new SpanResourceClient(client, baseUrl);
        this.datasetResourceClient = new DatasetResourceClient(client, baseUrl);
        this.agentInsightsResourceClient = new AgentInsightsResourceClient(client);

        ClientSupportUtils.config(client);

        var seesOriginalData = List.of(WorkspaceUserPermission.ORIGINAL_DATA_VIEW.getValue());
        AuthTestUtils.mockTargetWorkspaceWithPermissions(wireMock.server(), API_KEY, TEST_WORKSPACE, WORKSPACE_ID,
                USER, seesOriginalData);
        AuthTestUtils.mockTargetWorkspaceWithPermissions(wireMock.server(), OTHER_API_KEY, OTHER_WORKSPACE,
                OTHER_WORKSPACE_ID, USER, seesOriginalData);
        mockReportPath(API_KEY, TEST_WORKSPACE, WORKSPACE_ID);
        mockReportPath(OTHER_API_KEY, OTHER_WORKSPACE, OTHER_WORKSPACE_ID);

        wireMock.server().stubFor(post(urlPathEqualTo(TRIGGER_PATH)).willReturn(aResponse().withStatus(200)));
    }

    @AfterEach
    void resetClock() {
        clock.set(start);
    }

    @AfterEach
    void resetToggles() {
        serviceToggles.setEvaluationStartersEnabled(true);
        serviceToggles.setOllieEnabled(true);
    }

    @AfterAll
    void tearDownAll() {
        wireMock.server().stop();
    }

    // The default stub only matches /v1/private/*; a build reports under /v1/internal/*.
    private void mockReportPath(String apiKey, String workspaceName, String workspaceId) {
        wireMock.server().stubFor(post(urlPathEqualTo("/opik/auth"))
                .withHeader(HttpHeaders.AUTHORIZATION, equalTo(apiKey))
                .withRequestBody(matchingJsonPath("$.workspaceName", equalTo(workspaceName)))
                .withRequestBody(matchingJsonPath("$.path", matching("/v1/internal/evaluation-starters(/.*)?")))
                .willReturn(okJson(AuthTestUtils.newWorkspaceAuthResponse(USER, workspaceId, workspaceName, null))));
    }

    private record TestProject(UUID id, String name) {
    }

    private record Conversation(Trace first, Trace second, Trace third) {
    }

    private static String randomText() {
        return RandomStringUtils.secure().nextAlphanumeric(32);
    }

    private static JsonNode json(String field) {
        return JsonUtils.valueToTree(Map.of(field, randomText()));
    }

    private TestProject createProject() {
        return createProject(API_KEY, TEST_WORKSPACE);
    }

    private TestProject createProject(String apiKey, String workspaceName) {
        String name = randomText();
        return new TestProject(projectResourceClient.createProject(name, apiKey, workspaceName), name);
    }

    private Trace trace(TestProject project) {
        return factory.manufacturePojo(Trace.class).toBuilder()
                .projectName(project.name())
                .input(json("question"))
                .output(json("answer"))
                .source(Source.SDK)
                .errorInfo(null)
                .threadId(null)
                .build();
    }

    private Span span(TestProject project, Trace trace, SpanType type) {
        return factory.manufacturePojo(Span.class).toBuilder()
                .projectName(project.name())
                .traceId(trace.id())
                .parentSpanId(null)
                .type(type)
                .model(null)
                .source(Source.SDK)
                .errorInfo(null)
                .build();
    }

    private List<Trace> createTraces(TestProject project, int count) {
        List<Trace> traces = IntStream.range(0, count).mapToObj(index -> trace(project)).toList();
        traceResourceClient.batchCreateTraces(traces, API_KEY, TEST_WORKSPACE);
        return traces;
    }

    // Three turns of one thread, plus a trace of the same thread still running when the third turn started.
    private Conversation createConversation(TestProject project) {
        String threadId = randomText();
        Instant base = Instant.now().minus(1, ChronoUnit.HOURS).truncatedTo(ChronoUnit.MILLIS);
        List<Trace> turns = IntStream.range(0, 3)
                .mapToObj(turn -> trace(project).toBuilder()
                        .threadId(threadId)
                        .startTime(base.plusSeconds(turn * 10L))
                        .endTime(base.plusSeconds(turn * 10L + 5))
                        .build())
                .toList();
        Trace overlapping = trace(project).toBuilder()
                .threadId(threadId)
                .startTime(base.plusSeconds(15))
                .endTime(base.plusSeconds(25))
                .build();
        traceResourceClient.batchCreateTraces(Stream.concat(turns.stream(), Stream.of(overlapping)).toList(),
                API_KEY, TEST_WORKSPACE);
        return new Conversation(turns.get(0), turns.get(1), turns.get(2));
    }

    private static JsonNode turn(Trace trace) {
        return JsonUtils.valueToTree(Map.of("input", trace.input(), "output", trace.output()));
    }

    private static EvaluationStarterCheck assertion() {
        return EvaluationStarterCheck.builder().kind(EvaluationStarterCheckKind.ASSERTION).text(randomText()).build();
    }

    private static EvaluationStarterCheck metric() {
        return EvaluationStarterCheck.builder()
                .kind(EvaluationStarterCheckKind.METRIC)
                .name(randomText())
                .params(JsonUtils.valueToTree(Map.of("threshold", RandomUtils.secure().randomInt(1, 100))))
                .build();
    }

    private static EvaluationStarterCase codeCase() {
        return EvaluationStarterCase.builder().input(json("question")).expectedOutput(json("answer")).build();
    }

    /**
     * Rewrites a build's starter to an id this version does not have. The API cannot write one: it refuses an
     * unknown starter. A row like this is what a release that removes or renames a starter leaves behind.
     */
    private void storeAsAStarterNoLongerKnown(UUID buildId) {
        jdbi.useHandle(handle -> handle
                .createUpdate("UPDATE evaluation_starter_builds SET starter_id = :starter WHERE id = :id")
                .bind("starter", randomText())
                .bind("id", buildId.toString())
                .execute());
    }

    // A report is refused unless its traces are the project's, so a case that is reported needs a real one.
    private EvaluationStarterCase loggedTraceCase(TestProject project) {
        return traceCase(createTraces(project, 1).getFirst().id());
    }

    private static EvaluationStarterCase traceCase(UUID traceId) {
        return EvaluationStarterCase.builder().traceId(traceId).reason(randomText()).build();
    }

    private static EvaluationStarterProposal tracesProposal(UUID projectId, EvaluationStarter starter,
            List<EvaluationStarterCase> cases) {
        return codeProposal(projectId, starter).toBuilder().flow(null).cases(cases).build();
    }

    private static Candidate candidate(Trace trace, Signal signal) {
        return Candidate.builder().traceId(trace.id()).signal(signal).build();
    }

    private static Candidate conversation(Trace newestTurn) {
        return candidate(newestTurn, Signal.LATER_TURN).toBuilder().threadId(newestTurn.threadId()).build();
    }

    /** What a create left behind before the request's hash was kept. */
    private void storeWithoutARequestHash(UUID buildId) {
        jdbi.useHandle(handle -> handle
                .createUpdate("UPDATE evaluation_starter_builds SET request_hash = NULL WHERE id = :id")
                .bind("id", buildId.toString())
                .execute());
    }

    private static EvaluationStarterProposal codeProposal(UUID projectId, EvaluationStarter starter) {
        return EvaluationStarterProposal.builder()
                .projectId(projectId)
                .name(randomText())
                .description(randomText())
                .flow(EvaluationStarterFlow.CODE)
                .starterId(starter)
                .harness(randomText())
                .cases(List.of(codeCase(), codeCase()))
                .checks(List.of(assertion()))
                .build();
    }

    private static EvaluationStarterBuildRequest starterBuild(UUID projectId, EvaluationStarter starter) {
        return EvaluationStarterBuildRequest.builder()
                .projectId(projectId)
                .starterId(starter)
                .harness(randomText())
                .build();
    }

    private static EvaluationStarterBuildRequest goalBuild(UUID projectId) {
        return EvaluationStarterBuildRequest.builder()
                .projectId(projectId)
                .goal(randomText())
                .harness(randomText())
                .build();
    }

    private static EvaluationStarterBuildReport readyReport(List<EvaluationStarterCase> cases,
            List<EvaluationStarterCheck> checks) {
        return EvaluationStarterBuildReport.builder()
                .status(EvaluationStarterBuildStatus.READY)
                .cases(cases)
                .checks(checks)
                .build();
    }

    private static EvaluationStarterOption option(EvaluationStarter starter, boolean suggested, String reason,
            UUID datasetId) {
        return EvaluationStarterOption.builder()
                .id(starter)
                .name(starter.getTitle())
                .group(starter.getGroup())
                .type(starter.getType())
                .suggested(suggested)
                .reason(reason)
                .datasetId(datasetId)
                .build();
    }

    // The suggested starters first, then every other one in the order of the list, with the reasons given.
    private static EvaluationStarterOffer offer(UUID projectId, EvaluationStarterOffer.State state, long traceCount,
            List<EvaluationStarter> suggested, Map<EvaluationStarter, String> reasons,
            Map<EvaluationStarter, UUID> datasets) {
        List<EvaluationStarterOption> options = new ArrayList<>();
        suggested.forEach(starter -> options.add(option(starter, true, reasons.get(starter), null)));
        Arrays.stream(EvaluationStarter.values())
                .filter(starter -> !suggested.contains(starter))
                .forEach(starter -> options
                        .add(option(starter, false, reasons.get(starter), datasets.get(starter))));
        return EvaluationStarterOffer.builder()
                .projectId(projectId)
                .state(state)
                .traceCount(traceCount)
                .minTraces(MIN_TRACES)
                .starters(options)
                .build();
    }

    private static void assertBuild(EvaluationStarterBuild actualBuild, EvaluationStarterBuild expectedBuild) {
        assertThat(actualBuild)
                .usingRecursiveComparison()
                .ignoringFields(BUILD_IGNORED_FIELDS)
                .isEqualTo(expectedBuild);
        assertThat(actualBuild.id()).isNotNull();
        assertThat(actualBuild.createdAt()).isNotNull();
        assertThat(actualBuild.lastUpdatedAt()).isNotNull();
    }

    private static void assertProposal(EvaluationStarterBuild actualBuild, List<EvaluationStarterCase> expectedCases,
            List<EvaluationStarterCheck> expectedChecks) {
        var actualCases = JsonUtils.getMapper().convertValue(actualBuild.proposal().get("cases"), CASES);
        var actualChecks = JsonUtils.getMapper().convertValue(actualBuild.proposal().get("checks"), CHECKS);
        assertThat(actualCases).isEqualTo(expectedCases);
        assertThat(actualChecks).isEqualTo(expectedChecks);
    }

    // One LLM judge with a boolean schema entry per assertion: the shape the SDKs and the frontend read.
    private static void assertAssertionEvaluator(List<EvaluatorItem> actualEvaluators, List<String> assertions) {
        assertThat(actualEvaluators).hasSize(1);
        EvaluatorItem actualEvaluator = actualEvaluators.getFirst();
        ArrayNode expectedSchema = JsonUtils.createArrayNode();
        assertions.forEach(assertion -> expectedSchema.addObject()
                .put("name", assertion)
                .put("type", "BOOLEAN")
                .put("description", assertion));
        assertThat(actualEvaluator.name()).isEqualTo("llm_judge");
        assertThat(actualEvaluator.type()).isEqualTo(EvaluatorType.LLM_JUDGE);
        assertThat(actualEvaluator.config().get("schema")).isEqualTo(expectedSchema);
    }

    private DatasetVersion latestVersion(UUID datasetId) {
        return datasetResourceClient.listVersions(datasetId, API_KEY, TEST_WORKSPACE).content().stream()
                .filter(DatasetVersion::isLatest)
                .findFirst()
                .orElseThrow();
    }

    private List<DatasetItem> items(UUID datasetId) {
        return datasetResourceClient.getDatasetItems(datasetId, 1, 100, null, API_KEY, TEST_WORKSPACE).content();
    }

    private static DatasetItem itemOfTrace(List<DatasetItem> items, Trace trace) {
        return items.stream().filter(item -> trace.id().equals(item.traceId())).findFirst().orElseThrow();
    }

    private List<Dataset> datasetsOf(UUID projectId) {
        return datasetResourceClient.getDatasetsByProjectId(projectId, TEST_WORKSPACE, API_KEY).content();
    }

    private static void assertError(jakarta.ws.rs.core.Response actualResponse, int expectedStatus,
            String expectedMessage) {
        assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(expectedStatus);
        assertThat(actualResponse.readEntity(ErrorMessage.class).getMessage()).isEqualTo(expectedMessage);
    }

    private EvaluationStarterBuild readyBuild(EvaluationStarterBuildRequest request,
            EvaluationStarterBuildReport report) {
        var build = startersClient.startBuild(request, API_KEY, TEST_WORKSPACE);
        return startersClient.reportBuild(build.id(), report, API_KEY, TEST_WORKSPACE);
    }

    @Nested
    @DisplayName("Get evaluation starters")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class GetOffer {

        @Test
        void getOfferWhenFewTracesSuggestsNothing() {
            var project = createProject();
            // An error trace would lead the ranking of a project with enough traces.
            var traces = List.of(trace(project),
                    trace(project).toBuilder().errorInfo(factory.manufacturePojo(ErrorInfo.class)).build());
            traceResourceClient.batchCreateTraces(traces, API_KEY, TEST_WORKSPACE);

            var actualOffer = startersClient.getOffer(project.id(), API_KEY, TEST_WORKSPACE);

            assertThat(actualOffer).isEqualTo(offer(project.id(), EvaluationStarterOffer.State.FEW_TRACES,
                    traces.size(), List.of(), Map.of(), Map.of()));
        }

        @Test
        void getOfferRanksStartersBySignalsAndSkipsTheOnesCreated() {
            var project = createProject();
            int errorCount = RandomUtils.secure().randomInt(1, 4);
            int toolCount = RandomUtils.secure().randomInt(2, 5);
            int failedToolCount = RandomUtils.secure().randomInt(1, toolCount);

            var conversation = createConversation(project);
            var traces = IntStream.range(0, errorCount)
                    .mapToObj(index -> trace(project).toBuilder()
                            .errorInfo(factory.manufacturePojo(ErrorInfo.class))
                            .build())
                    .toList();
            // Not logged by the user's application, so it counts for nothing.
            var experimentTrace = trace(project).toBuilder()
                    .source(Source.EXPERIMENT)
                    .errorInfo(factory.manufacturePojo(ErrorInfo.class))
                    .build();
            traceResourceClient.batchCreateTraces(Stream.concat(traces.stream(), Stream.of(experimentTrace)).toList(),
                    API_KEY, TEST_WORKSPACE);
            // The thread of createConversation holds four traces.
            long expectedTraceCount = errorCount + 4;

            Trace parent = conversation.first();
            List<Span> spans = new ArrayList<>();
            IntStream.range(0, toolCount).forEach(index -> spans.add(span(project, parent, SpanType.tool).toBuilder()
                    .errorInfo(index < failedToolCount ? factory.manufacturePojo(ErrorInfo.class) : null)
                    .build()));
            spans.add(span(project, parent, SpanType.llm).toBuilder().model(randomText()).build());
            spans.add(span(project, parent, SpanType.llm).toBuilder().model(randomText()).build());
            spans.add(span(project, parent, SpanType.general));
            spans.add(span(project, experimentTrace, SpanType.tool).toBuilder().source(Source.EXPERIMENT).build());
            spanResourceClient.batchCreateSpans(spans, API_KEY, TEST_WORKSPACE);

            var reasons = Map.of(
                    EvaluationStarter.FIND_AND_FIX, "%d traces ended with an error".formatted(errorCount),
                    EvaluationStarter.RIGHT_TOOLS,
                    "%d tool calls, %d of them failed".formatted(toolCount, failedToolCount),
                    EvaluationStarter.REMEMBERS, "1 conversations with several turns",
                    EvaluationStarter.FOLLOWS_PROMPT, "Checks the rules in your system prompt",
                    EvaluationStarter.COMPARE_MODELS, "2 models in use");

            var actualOffer = startersClient.getOffer(project.id(), API_KEY, TEST_WORKSPACE);

            assertThat(actualOffer).isEqualTo(offer(project.id(), EvaluationStarterOffer.State.STARTERS,
                    expectedTraceCount, List.of(EvaluationStarter.FIND_AND_FIX, EvaluationStarter.RIGHT_TOOLS),
                    reasons, Map.of()));

            var build = startersClient.createFromProposal(codeProposal(project.id(), EvaluationStarter.FIND_AND_FIX),
                    API_KEY, TEST_WORKSPACE);

            var actualOfferAfterCreate = startersClient.getOffer(project.id(), API_KEY, TEST_WORKSPACE);

            // A starter the project has a set for is not suggested again and gives its place to the next.
            var reasonsAfterCreate = Map.of(
                    EvaluationStarter.RIGHT_TOOLS, reasons.get(EvaluationStarter.RIGHT_TOOLS),
                    EvaluationStarter.REMEMBERS, reasons.get(EvaluationStarter.REMEMBERS),
                    EvaluationStarter.FOLLOWS_PROMPT, reasons.get(EvaluationStarter.FOLLOWS_PROMPT),
                    EvaluationStarter.COMPARE_MODELS, reasons.get(EvaluationStarter.COMPARE_MODELS));
            assertThat(actualOfferAfterCreate).isEqualTo(offer(project.id(), EvaluationStarterOffer.State.STARTERS,
                    expectedTraceCount, List.of(EvaluationStarter.RIGHT_TOOLS, EvaluationStarter.REMEMBERS),
                    reasonsAfterCreate, Map.of(EvaluationStarter.FIND_AND_FIX, build.datasetId())));
        }

        @Test
        void getOfferWhenOpenIssuesSuggestsFindAndFix() {
            var project = createProject();
            createTraces(project, MIN_TRACES);
            var issue = AgentInsightsReport.ReportedIssue.builder()
                    .name(randomText())
                    .severity(AgentInsightsIssueSeverity.MEDIUM)
                    .count(1L)
                    .totalCount(1L)
                    .usersImpacted(1L)
                    .totalUsers(1L)
                    .build();
            agentInsightsResourceClient.reportIssues(AgentInsightsReport.builder()
                    .projectId(project.id())
                    .reportDay(LocalDate.now(ZoneOffset.UTC))
                    .issues(List.of(issue))
                    .build(), API_KEY, TEST_WORKSPACE, HttpStatus.SC_NO_CONTENT);

            var actualOffer = startersClient.getOffer(project.id(), API_KEY, TEST_WORKSPACE);

            assertThat(actualOffer).isEqualTo(offer(project.id(), EvaluationStarterOffer.State.STARTERS, MIN_TRACES,
                    List.of(EvaluationStarter.FIND_AND_FIX),
                    Map.of(EvaluationStarter.FIND_AND_FIX, "1 open Diagnostics issues"), Map.of()));
        }

        @Test
        void getOfferWhenTheSetWasDeletedOffersItsStarterAgain() {
            var project = createProject();
            var build = startersClient.createFromProposal(codeProposal(project.id(), EvaluationStarter.GROUNDED),
                    API_KEY, TEST_WORKSPACE);
            datasetResourceClient.deleteDataset(build.datasetId(), API_KEY, TEST_WORKSPACE);

            var actualOffer = startersClient.getOffer(project.id(), API_KEY, TEST_WORKSPACE);

            assertThat(actualOffer.starters())
                    .filteredOn(option -> option.id() == EvaluationStarter.GROUNDED)
                    .extracting(EvaluationStarterOption::datasetId)
                    .containsOnlyNulls();
        }

        @Test
        void getOfferDoesNotCountTracesWhoseIdIsDatedFarAhead() {
            var project = createProject();
            createTraces(project, MIN_TRACES);
            // The id carries the client's clock; one set a century ahead would otherwise sit in every window.
            long farAhead = Instant.now().plus(Duration.ofDays(36_500)).toEpochMilli();
            var datedAhead = IntStream.range(0, 3)
                    .mapToObj(index -> trace(project).toBuilder()
                            .id(new UUID((farAhead << 16) | 0x7000L | index, 0x8000000000000000L | index))
                            .build())
                    .toList();
            traceResourceClient.batchCreateTraces(datedAhead, API_KEY, TEST_WORKSPACE);

            var actualOffer = startersClient.getOffer(project.id(), API_KEY, TEST_WORKSPACE);

            assertThat(actualOffer.traceCount()).isEqualTo(MIN_TRACES);
        }

        @Test
        void getOfferSkipsABuildWhoseStarterIsNoLongerKnown() {
            var project = createProject();
            var build = startersClient.createFromProposal(codeProposal(project.id(), EvaluationStarter.GROUNDED),
                    API_KEY, TEST_WORKSPACE);
            storeAsAStarterNoLongerKnown(build.id());

            var actualOffer = startersClient.getOffer(project.id(), API_KEY, TEST_WORKSPACE);
            var actualBuild = startersClient.getBuild(build.id(), API_KEY, TEST_WORKSPACE);

            assertThat(actualOffer.starters()).extracting(EvaluationStarterOption::datasetId).containsOnlyNulls();
            assertThat(actualBuild.starterId()).isNull();
        }

        @Test
        void deletingTheProjectDeletesItsBuilds() {
            var project = createProject();
            var build = startersClient.startBuild(starterBuild(project.id(), EvaluationStarter.GROUNDED), API_KEY,
                    TEST_WORKSPACE);
            // Its dismissal goes in the same transaction; with the project gone the API cannot read it back.
            startersClient.dismiss(project.id(), API_KEY, TEST_WORKSPACE);

            projectResourceClient.deleteProject(project.id(), API_KEY, TEST_WORKSPACE);

            Awaitility.await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> {
                try (var actualResponse = startersClient.callGetBuild(build.id(), API_KEY, TEST_WORKSPACE)) {
                    assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_NOT_FOUND);
                }
            });
        }

        @Test
        void getOfferWhenDismissedSuggestsNothing() {
            var project = createProject();
            var traces = IntStream.range(0, MIN_TRACES)
                    .mapToObj(index -> trace(project).toBuilder()
                            .errorInfo(factory.manufacturePojo(ErrorInfo.class))
                            .build())
                    .toList();
            traceResourceClient.batchCreateTraces(traces, API_KEY, TEST_WORKSPACE);

            var actualOffer = startersClient.getOffer(project.id(), API_KEY, TEST_WORKSPACE);

            assertThat(actualOffer).isEqualTo(offer(project.id(), EvaluationStarterOffer.State.STARTERS, MIN_TRACES,
                    List.of(EvaluationStarter.FIND_AND_FIX),
                    Map.of(EvaluationStarter.FIND_AND_FIX, "%d traces ended with an error".formatted(MIN_TRACES)),
                    Map.of()));

            startersClient.dismiss(project.id(), API_KEY, TEST_WORKSPACE);
            // Dismissing twice is the same as once.
            startersClient.dismiss(project.id(), API_KEY, TEST_WORKSPACE);

            var actualOfferAfterDismissal = startersClient.getOffer(project.id(), API_KEY, TEST_WORKSPACE);

            assertThat(actualOfferAfterDismissal).isEqualTo(offer(project.id(),
                    EvaluationStarterOffer.State.DISMISSED, MIN_TRACES, List.of(), Map.of(), Map.of()));
        }

        @Test
        void getOfferWhenTheDismissalIsUndoneSuggestsAgain() {
            var project = createProject();
            createTraces(project, MIN_TRACES);
            var offerBefore = startersClient.getOffer(project.id(), API_KEY, TEST_WORKSPACE);
            startersClient.dismiss(project.id(), API_KEY, TEST_WORKSPACE);

            // Undoing twice is the same as once.
            for (int attempt = 0; attempt < 2; attempt++) {
                try (var actualResponse = startersClient.callUndoDismissal(project.id(), API_KEY, TEST_WORKSPACE)) {
                    assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_NO_CONTENT);
                }
            }

            assertThat(startersClient.getOffer(project.id(), API_KEY, TEST_WORKSPACE)).isEqualTo(offerBefore);
        }

        @Test
        void getOfferAndDismissWhenProjectOfAnotherWorkspaceReturnNotFound() {
            var project = createProject(OTHER_API_KEY, OTHER_WORKSPACE);

            try (var actualResponse = startersClient.callGetOffer(project.id(), API_KEY, TEST_WORKSPACE)) {
                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_NOT_FOUND);
            }
            try (var actualResponse = startersClient.callDismiss(project.id(), API_KEY, TEST_WORKSPACE)) {
                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_NOT_FOUND);
            }

            var actualOffer = startersClient.getOffer(project.id(), OTHER_API_KEY, OTHER_WORKSPACE);

            assertThat(actualOffer.state()).isEqualTo(EvaluationStarterOffer.State.FEW_TRACES);
        }
    }

    @Nested
    @DisplayName("Create from a proposal")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class CreateFromProposal {

        @Test
        void createFromProposalWhenRepeatedWithItsKeyReturnsWhatTheFirstCallMade() {
            var project = createProject();
            var proposal = codeProposal(project.id(), EvaluationStarter.GROUNDED);
            var key = UUID.randomUUID().toString();

            EvaluationStarterBuild firstBuild;
            try (var actualResponse = startersClient.callCreateFromProposal(proposal, key, API_KEY,
                    TEST_WORKSPACE)) {
                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_CREATED);
                firstBuild = actualResponse.readEntity(EvaluationStarterBuild.class);
            }
            try (var actualResponse = startersClient.callCreateFromProposal(proposal, key, API_KEY,
                    TEST_WORKSPACE)) {
                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_OK);
                assertThat(actualResponse.readEntity(EvaluationStarterBuild.class)).isEqualTo(firstBuild);
            }

            assertThat(datasetsOf(project.id())).extracting(Dataset::id).containsExactly(firstBuild.datasetId());
        }

        @Test
        void createFromProposalWhenTheBuildIsAcceptedAgainWithItsKeyReturnsTheSameSet() {
            var project = createProject();
            var trace = trace(project);
            traceResourceClient.batchCreateTraces(List.of(trace), API_KEY, TEST_WORKSPACE);
            var build = readyBuild(starterBuild(project.id(), EvaluationStarter.GROUNDED),
                    readyReport(List.of(traceCase(trace.id())), List.of(assertion())));
            var proposal = codeProposal(project.id(), EvaluationStarter.GROUNDED).toBuilder()
                    .flow(EvaluationStarterFlow.STARTER)
                    .buildId(build.id())
                    .cases(List.of(traceCase(trace.id())))
                    .build();
            var key = UUID.randomUUID().toString();

            EvaluationStarterBuild firstBuild;
            try (var actualResponse = startersClient.callCreateFromProposal(proposal, key, API_KEY,
                    TEST_WORKSPACE)) {
                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_CREATED);
                firstBuild = actualResponse.readEntity(EvaluationStarterBuild.class);
            }
            try (var actualResponse = startersClient.callCreateFromProposal(proposal, key, API_KEY,
                    TEST_WORKSPACE)) {
                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_OK);
                assertThat(actualResponse.readEntity(EvaluationStarterBuild.class)).isEqualTo(firstBuild);
            }

            assertThat(datasetsOf(project.id())).extracting(Dataset::id).containsExactly(firstBuild.datasetId());
        }

        @Test
        void createFromProposalWhenItsKeyWasUsedForAnotherStarterReturnsConflict() {
            var project = createProject();
            var key = UUID.randomUUID().toString();
            try (var actualResponse = startersClient.callCreateFromProposal(
                    codeProposal(project.id(), EvaluationStarter.GROUNDED), key, API_KEY, TEST_WORKSPACE)) {
                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_CREATED);
            }

            try (var actualResponse = startersClient.callCreateFromProposal(
                    codeProposal(project.id(), EvaluationStarter.FOLLOWS_PROMPT), key, API_KEY, TEST_WORKSPACE)) {
                assertError(actualResponse, HttpStatus.SC_CONFLICT,
                        "This idempotency key was used for another create");
            }
            assertThat(datasetsOf(project.id())).hasSize(1);
        }

        @Test
        void createFromProposalWhenItsKeyWasUsedForAnotherNameReturnsConflict() {
            var project = createProject();
            var proposal = codeProposal(project.id(), EvaluationStarter.GROUNDED);
            var key = UUID.randomUUID().toString();
            EvaluationStarterBuild firstBuild;
            try (var actualResponse = startersClient.callCreateFromProposal(proposal, key, API_KEY,
                    TEST_WORKSPACE)) {
                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_CREATED);
                firstBuild = actualResponse.readEntity(EvaluationStarterBuild.class);
            }

            try (var actualResponse = startersClient.callCreateFromProposal(
                    codeProposal(project.id(), EvaluationStarter.GROUNDED), key, API_KEY, TEST_WORKSPACE)) {
                assertError(actualResponse, HttpStatus.SC_CONFLICT,
                        "This idempotency key was used for another create");
            }
            assertThat(datasetsOf(project.id())).extracting(Dataset::id).containsExactly(firstBuild.datasetId());
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource
        void createFromProposalWhenItsKeyWasUsedForOtherContentReturnsConflict(String name,
                UnaryOperator<EvaluationStarterProposal> change) {
            var project = createProject();
            var proposal = codeProposal(project.id(), EvaluationStarter.GROUNDED);
            var key = UUID.randomUUID().toString();
            EvaluationStarterBuild firstBuild;
            try (var actualResponse = startersClient.callCreateFromProposal(proposal, key, API_KEY,
                    TEST_WORKSPACE)) {
                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_CREATED);
                firstBuild = actualResponse.readEntity(EvaluationStarterBuild.class);
            }

            try (var actualResponse = startersClient.callCreateFromProposal(change.apply(proposal), key, API_KEY,
                    TEST_WORKSPACE)) {
                assertError(actualResponse, HttpStatus.SC_CONFLICT,
                        "This idempotency key was used for another create");
            }
            assertThat(datasetsOf(project.id())).extracting(Dataset::id).containsExactly(firstBuild.datasetId());
        }

        static Stream<Arguments> createFromProposalWhenItsKeyWasUsedForOtherContentReturnsConflict() {
            UnaryOperator<EvaluationStarterProposal> otherCases = proposal -> proposal.toBuilder()
                    .cases(List.of(codeCase()))
                    .build();
            UnaryOperator<EvaluationStarterProposal> otherChecks = proposal -> proposal.toBuilder()
                    .checks(List.of(assertion()))
                    .build();
            return Stream.of(
                    Arguments.of("other cases", otherCases),
                    Arguments.of("other checks", otherChecks));
        }

        @Test
        void createFromProposalWhenRepeatedWithItsKeysInAnotherOrderReturnsTheSameSet() {
            var project = createProject();
            var first = randomText();
            var second = randomText();
            var input = JsonUtils.createObjectNode().put("first", first).put("second", second);
            var reordered = JsonUtils.createObjectNode().put("second", second).put("first", first);
            var proposal = codeProposal(project.id(), EvaluationStarter.GROUNDED).toBuilder()
                    .cases(List.of(codeCase().toBuilder().input(input).build()))
                    .build();
            var repeated = proposal.toBuilder()
                    .cases(List.of(proposal.cases().getFirst().toBuilder().input(reordered).build()))
                    .build();
            var key = UUID.randomUUID().toString();
            EvaluationStarterBuild firstBuild;
            try (var actualResponse = startersClient.callCreateFromProposal(proposal, key, API_KEY,
                    TEST_WORKSPACE)) {
                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_CREATED);
                firstBuild = actualResponse.readEntity(EvaluationStarterBuild.class);
            }

            try (var actualResponse = startersClient.callCreateFromProposal(repeated, key, API_KEY,
                    TEST_WORKSPACE)) {
                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_OK);
                assertThat(actualResponse.readEntity(EvaluationStarterBuild.class)).isEqualTo(firstBuild);
            }
        }

        @Test
        void createFromProposalWhenTheFirstCallKeptNoHashComparesTheName() {
            var project = createProject();
            var proposal = codeProposal(project.id(), EvaluationStarter.GROUNDED);
            var key = UUID.randomUUID().toString();
            UUID buildId;
            try (var actualResponse = startersClient.callCreateFromProposal(proposal, key, API_KEY,
                    TEST_WORKSPACE)) {
                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_CREATED);
                buildId = actualResponse.readEntity(EvaluationStarterBuild.class).id();
            }
            storeWithoutARequestHash(buildId);

            try (var actualResponse = startersClient.callCreateFromProposal(proposal, key, API_KEY,
                    TEST_WORKSPACE)) {
                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_OK);
                assertThat(actualResponse.readEntity(EvaluationStarterBuild.class).id()).isEqualTo(buildId);
            }
            try (var actualResponse = startersClient.callCreateFromProposal(
                    proposal.toBuilder().name(randomText()).build(), key, API_KEY, TEST_WORKSPACE)) {
                assertError(actualResponse, HttpStatus.SC_CONFLICT,
                        "This idempotency key was used for another create");
            }
        }

        @Test
        void createFromProposalWhenTheSetOfItsKeyWasRenamedReturnsTheSameSet() {
            var project = createProject();
            var proposal = codeProposal(project.id(), EvaluationStarter.GROUNDED);
            var key = UUID.randomUUID().toString();
            EvaluationStarterBuild firstBuild;
            try (var actualResponse = startersClient.callCreateFromProposal(proposal, key, API_KEY,
                    TEST_WORKSPACE)) {
                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_CREATED);
                firstBuild = actualResponse.readEntity(EvaluationStarterBuild.class);
            }
            var newName = randomText();
            try (var actualResponse = datasetResourceClient.callUpdateDataset(firstBuild.datasetId(),
                    DatasetUpdate.builder().name(newName).build(), API_KEY, TEST_WORKSPACE)) {
                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_NO_CONTENT);
            }

            try (var actualResponse = startersClient.callCreateFromProposal(proposal, key, API_KEY,
                    TEST_WORKSPACE)) {
                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_OK);
                assertThat(actualResponse.readEntity(EvaluationStarterBuild.class)).isEqualTo(firstBuild);
            }
            // The new name is another create, though the set carries it now.
            try (var actualResponse = startersClient.callCreateFromProposal(
                    proposal.toBuilder().name(newName).build(), key, API_KEY, TEST_WORKSPACE)) {
                assertError(actualResponse, HttpStatus.SC_CONFLICT,
                        "This idempotency key was used for another create");
            }
            assertThat(datasetsOf(project.id())).extracting(Dataset::id).containsExactly(firstBuild.datasetId());
        }

        @Test
        void createFromProposalWhenTheSetOfItsKeyWasDeletedCreatesItAgain() {
            var project = createProject();
            var proposal = codeProposal(project.id(), EvaluationStarter.GROUNDED);
            var key = UUID.randomUUID().toString();
            try (var actualResponse = startersClient.callCreateFromProposal(proposal, key, API_KEY,
                    TEST_WORKSPACE)) {
                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_CREATED);
                datasetResourceClient.deleteDataset(
                        actualResponse.readEntity(EvaluationStarterBuild.class).datasetId(), API_KEY, TEST_WORKSPACE);
            }

            EvaluationStarterBuild secondBuild;
            try (var actualResponse = startersClient.callCreateFromProposal(proposal, key, API_KEY,
                    TEST_WORKSPACE)) {
                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_CREATED);
                secondBuild = actualResponse.readEntity(EvaluationStarterBuild.class);
            }
            try (var actualResponse = startersClient.callCreateFromProposal(proposal, key, API_KEY,
                    TEST_WORKSPACE)) {
                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_OK);
                assertThat(actualResponse.readEntity(EvaluationStarterBuild.class)).isEqualTo(secondBuild);
            }

            assertThat(datasetsOf(project.id())).extracting(Dataset::id).containsExactly(secondBuild.datasetId());
        }

        @Test
        void createFromProposalWhenCodeFlowAndProtectStarterCreatesTestSuite() {
            var project = createProject();
            var caseWithAssertions = codeCase().toBuilder().assertions(List.of(randomText(), randomText())).build();
            var caseWithoutExpectedOutput = EvaluationStarterCase.builder().input(json("question")).build();
            var proposal = codeProposal(project.id(), EvaluationStarter.FOLLOWS_PROMPT).toBuilder()
                    .cases(List.of(caseWithAssertions, caseWithoutExpectedOutput))
                    .checks(List.of(assertion(), assertion()))
                    .build();

            var actualBuild = startersClient.createFromProposal(proposal, API_KEY, TEST_WORKSPACE);

            assertBuild(actualBuild, EvaluationStarterBuild.builder()
                    .projectId(project.id())
                    .flow(EvaluationStarterFlow.CODE)
                    .starterId(EvaluationStarter.FOLLOWS_PROMPT)
                    .harness(proposal.harness())
                    .status(EvaluationStarterBuildStatus.ACCEPTED)
                    .datasetId(actualBuild.datasetId())
                    .createdBy(USER)
                    .build());
            assertThat(actualBuild.datasetType()).isEqualTo(DatasetType.TEST_SUITE);
            // Cases written from the code live in the set alone.
            assertThat(actualBuild.proposal().properties()).extracting(Map.Entry::getKey).containsExactly("checks");
            assertThat(JsonUtils.getMapper().convertValue(actualBuild.proposal().get("checks"), CHECKS))
                    .isEqualTo(proposal.checks());
            assertThat(startersClient.getBuild(actualBuild.id(), API_KEY, TEST_WORKSPACE)).isEqualTo(actualBuild);

            var actualDataset = datasetResourceClient.getDatasetById(actualBuild.datasetId(), API_KEY,
                    TEST_WORKSPACE);
            assertThat(actualDataset)
                    .usingRecursiveComparison()
                    .comparingOnlyFields("name", "description", "projectId", "type")
                    .isEqualTo(Dataset.builder()
                            .name(proposal.name())
                            .description(proposal.description())
                            .projectId(project.id())
                            .type(DatasetType.TEST_SUITE)
                            .build());
            assertAssertionEvaluator(latestVersion(actualBuild.datasetId()).evaluators(),
                    proposal.checks().stream().map(EvaluationStarterCheck::text).toList());

            var actualItems = items(actualBuild.datasetId());
            assertThat(actualItems).extracting(DatasetItem::data).containsExactlyInAnyOrder(
                    Map.of("input", caseWithAssertions.input(), "expected_output",
                            caseWithAssertions.expectedOutput()),
                    Map.of("input", caseWithoutExpectedOutput.input()));
            assertThat(actualItems).extracting(DatasetItem::source).containsOnly(DatasetItemSource.SDK);
            var actualItemWithAssertions = actualItems.stream()
                    .filter(item -> item.data().containsKey("expected_output"))
                    .findFirst()
                    .orElseThrow();
            var actualItemWithoutAssertions = actualItems.stream()
                    .filter(item -> !item.data().containsKey("expected_output"))
                    .findFirst()
                    .orElseThrow();
            assertAssertionEvaluator(actualItemWithAssertions.evaluators(), caseWithAssertions.assertions());
            assertThat(actualItemWithoutAssertions.evaluators()).isNullOrEmpty();
        }

        @Test
        void createFromProposalWhenCodeFlowAndImproveStarterCreatesDatasetWithoutChecks() {
            var project = createProject();
            var proposal = codeProposal(project.id(), EvaluationStarter.CORRECT_ANSWER).toBuilder()
                    .checks(List.of(metric(), assertion()))
                    .build();

            var actualBuild = startersClient.createFromProposal(proposal, API_KEY, TEST_WORKSPACE);

            assertThat(actualBuild.status()).isEqualTo(EvaluationStarterBuildStatus.ACCEPTED);
            assertThat(actualBuild.datasetType()).isEqualTo(DatasetType.DATASET);
            // The checks are the client's to run: the build keeps them, the dataset stores none.
            assertThat(JsonUtils.getMapper().convertValue(actualBuild.proposal().get("checks"), CHECKS))
                    .isEqualTo(proposal.checks());

            var actualDataset = datasetResourceClient.getDatasetById(actualBuild.datasetId(), API_KEY,
                    TEST_WORKSPACE);
            assertThat(actualDataset.type()).isEqualTo(DatasetType.DATASET);
            assertThat(datasetResourceClient.listVersions(actualBuild.datasetId(), API_KEY, TEST_WORKSPACE).content())
                    .allSatisfy(version -> assertThat(version.evaluators()).isNullOrEmpty());

            var actualItems = items(actualBuild.datasetId());
            assertThat(actualItems).extracting(DatasetItem::data).containsExactlyInAnyOrderElementsOf(
                    proposal.cases().stream()
                            .map(starterCase -> Map.of("input", starterCase.input(), "expected_output",
                                    starterCase.expectedOutput()))
                            .toList());
            assertThat(actualItems).allSatisfy(item -> assertThat(item.evaluators()).isNullOrEmpty());
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource
        void createFromProposalWhenInvalidReturnsBadRequest(String name, EvaluationStarter starter,
                UnaryOperator<EvaluationStarterProposal> change, String expectedMessage) {
            var project = createProject();
            var proposal = change.apply(codeProposal(project.id(), starter));

            try (var actualResponse = startersClient.callCreateFromProposal(proposal, API_KEY, TEST_WORKSPACE)) {
                assertError(actualResponse, HttpStatus.SC_BAD_REQUEST, expectedMessage);
            }
            assertThat(datasetsOf(project.id())).isEmpty();
        }

        static Stream<Arguments> createFromProposalWhenInvalidReturnsBadRequest() {
            UnaryOperator<EvaluationStarterProposal> caseAssertions = proposal -> proposal.toBuilder()
                    .cases(List.of(codeCase().toBuilder().assertions(List.of(randomText())).build()))
                    .build();
            UnaryOperator<EvaluationStarterProposal> metricCheck = proposal -> proposal.toBuilder()
                    .checks(List.of(metric()))
                    .build();
            UnaryOperator<EvaluationStarterProposal> assertionWithoutText = proposal -> proposal.toBuilder()
                    .checks(List.of(assertion().toBuilder().text(" ").build()))
                    .build();
            UnaryOperator<EvaluationStarterProposal> metricWithoutName = proposal -> proposal.toBuilder()
                    .checks(List.of(metric().toBuilder().name(null).build()))
                    .build();
            UnaryOperator<EvaluationStarterProposal> codeWithBuild = proposal -> proposal.toBuilder()
                    .buildId(ID_GENERATOR.generateId())
                    .build();
            UnaryOperator<EvaluationStarterProposal> codeWithoutInput = proposal -> proposal.toBuilder()
                    .cases(List.of(codeCase(), codeCase().toBuilder().input(null).build()))
                    .build();
            UnaryOperator<EvaluationStarterProposal> starterWithoutBuild = proposal -> proposal.toBuilder()
                    .flow(EvaluationStarterFlow.STARTER)
                    .build();
            UnaryOperator<EvaluationStarterProposal> goalWithoutTrace = proposal -> proposal.toBuilder()
                    .flow(EvaluationStarterFlow.GOAL)
                    .buildId(ID_GENERATOR.generateId())
                    .build();
            return Stream.of(
                    Arguments.of("a dataset starter with assertions on a case", EvaluationStarter.CORRECT_ANSWER,
                            caseAssertions,
                            "The starter creates a dataset, which keeps no assertions on a case, starter 'correct_answer'"),
                    Arguments.of("a test suite starter with a metric check", EvaluationStarter.GROUNDED, metricCheck,
                            "The starter creates a test suite, which takes assertion checks only, starter 'grounded'"),
                    Arguments.of("an assertion check without text", EvaluationStarter.GROUNDED,
                            assertionWithoutText, "An assertion check needs 'text'"),
                    Arguments.of("a metric check without a name", EvaluationStarter.CORRECT_ANSWER,
                            metricWithoutName, "A metric check needs 'name'"),
                    Arguments.of("flow code with a build", EvaluationStarter.GROUNDED, codeWithBuild,
                            "Flow 'code' takes no 'build_id'"),
                    Arguments.of("flow code with a case without input", EvaluationStarter.GROUNDED,
                            codeWithoutInput, "Each case of flow 'code' needs 'input'"),
                    Arguments.of("flow starter without a build", EvaluationStarter.GROUNDED, starterWithoutBuild,
                            "This flow needs 'build_id', flow 'starter'"),
                    Arguments.of("flow goal with a case without a trace", EvaluationStarter.GROUNDED,
                            goalWithoutTrace, "Each case of this flow needs 'trace_id', flow 'goal'"));
        }

        @Test
        void createFromProposalWhenMoreAssertionsOnACaseThanAllowedReturnsUnprocessableEntity() {
            var project = createProject();
            var proposal = codeProposal(project.id(), EvaluationStarter.GROUNDED).toBuilder()
                    .cases(List.of(codeCase().toBuilder()
                            .assertions(IntStream.range(0, 6).mapToObj(index -> randomText()).toList())
                            .build()))
                    .build();

            try (var actualResponse = startersClient.callCreateFromProposal(proposal, API_KEY, TEST_WORKSPACE)) {
                assertThat(actualResponse.getStatusInfo().getStatusCode())
                        .isEqualTo(HttpStatus.SC_UNPROCESSABLE_ENTITY);
            }
            assertThat(datasetsOf(project.id())).isEmpty();
        }

        @Test
        void createFromProposalWhenProjectOfAnotherWorkspaceReturnsNotFound() {
            var project = createProject(OTHER_API_KEY, OTHER_WORKSPACE);
            var proposal = codeProposal(project.id(), EvaluationStarter.GROUNDED);

            try (var actualResponse = startersClient.callCreateFromProposal(proposal, API_KEY, TEST_WORKSPACE)) {
                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_NOT_FOUND);
            }
        }

        @Test
        void createFromProposalWhenNameTakenReturnsConflictAndKeepsTheFirstSet() {
            var project = createProject();
            var proposal = codeProposal(project.id(), EvaluationStarter.GROUNDED);
            var build = startersClient.createFromProposal(proposal, API_KEY, TEST_WORKSPACE);

            var repeated = codeProposal(project.id(), EvaluationStarter.NO_PERSONAL_DATA).toBuilder()
                    .name(proposal.name())
                    .build();
            try (var actualResponse = startersClient.callCreateFromProposal(repeated, API_KEY, TEST_WORKSPACE)) {
                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_CONFLICT);
            }

            assertThat(datasetsOf(project.id())).extracting(Dataset::id).containsExactly(build.datasetId());
            assertThat(items(build.datasetId())).hasSameSizeAs(proposal.cases());
        }

        @Test
        void createFromProposalWhenStarterFlowCreatesTestSuiteFromTraces() {
            var project = createProject();
            var conversation = createConversation(project);
            var laterTurn = traceCase(conversation.third().id()).toBuilder()
                    .assertions(List.of(randomText(), randomText()))
                    .build();
            var firstTurn = traceCase(conversation.first().id());
            var cases = List.of(laterTurn, firstTurn);
            var checks = List.of(assertion());
            var request = starterBuild(project.id(), EvaluationStarter.REMEMBERS);
            var readyBuild = readyBuild(request, readyReport(cases, checks));
            var proposal = EvaluationStarterProposal.builder()
                    .projectId(project.id())
                    .name(randomText())
                    .flow(EvaluationStarterFlow.STARTER)
                    .buildId(readyBuild.id())
                    .starterId(EvaluationStarter.REMEMBERS)
                    .harness(request.harness())
                    .cases(cases)
                    .checks(checks)
                    .build();

            var actualBuild = startersClient.createFromProposal(proposal, API_KEY, TEST_WORKSPACE);

            assertThat(actualBuild.id()).isEqualTo(readyBuild.id());
            assertBuild(actualBuild, EvaluationStarterBuild.builder()
                    .projectId(project.id())
                    .flow(EvaluationStarterFlow.STARTER)
                    .starterId(EvaluationStarter.REMEMBERS)
                    .harness(request.harness())
                    .status(EvaluationStarterBuildStatus.ACCEPTED)
                    .datasetId(actualBuild.datasetId())
                    .createdBy(USER)
                    .build());
            assertProposal(actualBuild, cases, checks);
            assertThat(datasetResourceClient.getDatasetById(actualBuild.datasetId(), API_KEY, TEST_WORKSPACE).type())
                    .isEqualTo(DatasetType.TEST_SUITE);
            assertAssertionEvaluator(latestVersion(actualBuild.datasetId()).evaluators(),
                    List.of(checks.getFirst().text()));

            var actualItems = items(actualBuild.datasetId());
            assertThat(actualItems).hasSameSizeAs(cases);
            assertThat(actualItems).extracting(DatasetItem::source).containsOnly(DatasetItemSource.TRACE);
            var actualLaterTurn = itemOfTrace(actualItems, conversation.third());
            var actualFirstTurn = itemOfTrace(actualItems, conversation.first());
            // A test suite item is the trace's input at top level; a later turn carries the turns before it,
            // oldest first, without the trace that was still running when it started.
            assertThat(actualLaterTurn.data()).isEqualTo(Map.of(
                    "question", conversation.third().input().get("question"),
                    "earlier_turns", JsonUtils.valueToTree(
                            List.of(turn(conversation.first()), turn(conversation.second())))));
            assertThat(actualFirstTurn.data())
                    .isEqualTo(Map.of("question", conversation.first().input().get("question")));
            assertAssertionEvaluator(actualLaterTurn.evaluators(), laterTurn.assertions());
            assertThat(actualFirstTurn.evaluators()).isNullOrEmpty();

            // A build becomes a set once.
            var repeated = proposal.toBuilder().name(randomText()).build();
            try (var actualResponse = startersClient.callCreateFromProposal(repeated, API_KEY, TEST_WORKSPACE)) {
                assertError(actualResponse, HttpStatus.SC_CONFLICT,
                        "The build is not a ready build of this starter in this project, build '%s', starter 'remembers'"
                                .formatted(readyBuild.id()));
            }
            assertThat(datasetsOf(project.id())).extracting(Dataset::id).containsExactly(actualBuild.datasetId());
        }

        @Test
        void createFromProposalWhenATraceHasNoInputCreatesTheDatasetItemWithoutOne() {
            var project = createProject();
            var trace = trace(project).toBuilder().input(null).build();
            traceResourceClient.batchCreateTraces(List.of(trace), API_KEY, TEST_WORKSPACE);
            var cases = List.of(traceCase(trace.id()));
            var readyBuild = readyBuild(starterBuild(project.id(), EvaluationStarter.FIND_AND_FIX),
                    readyReport(cases, List.of(metric())));
            var proposal = codeProposal(project.id(), EvaluationStarter.FIND_AND_FIX).toBuilder()
                    .flow(EvaluationStarterFlow.STARTER)
                    .buildId(readyBuild.id())
                    .cases(cases)
                    .checks(List.of(metric()))
                    .build();

            var actualBuild = startersClient.createFromProposal(proposal, API_KEY, TEST_WORKSPACE);

            assertThat(itemOfTrace(items(actualBuild.datasetId()), trace).data())
                    .isEqualTo(Map.of("recorded_output", trace.output()));
        }

        @Test
        void createFromProposalWhenGoalFlowCreatesDatasetFromTraces() {
            var project = createProject();
            var conversation = createConversation(project);
            var cases = List.of(traceCase(conversation.second().id()), traceCase(conversation.first().id()));
            var checks = List.of(metric());
            var request = goalBuild(project.id());
            var readyBuild = readyBuild(request, readyReport(cases, checks).toBuilder()
                    .starterId(EvaluationStarter.FIND_AND_FIX)
                    .build());
            var proposal = EvaluationStarterProposal.builder()
                    .projectId(project.id())
                    .name(randomText())
                    .flow(EvaluationStarterFlow.GOAL)
                    .buildId(readyBuild.id())
                    .starterId(EvaluationStarter.FIND_AND_FIX)
                    .harness(request.harness())
                    .cases(cases)
                    .checks(checks)
                    .build();

            var actualBuild = startersClient.createFromProposal(proposal, API_KEY, TEST_WORKSPACE);

            assertBuild(actualBuild, EvaluationStarterBuild.builder()
                    .projectId(project.id())
                    .flow(EvaluationStarterFlow.GOAL)
                    .starterId(EvaluationStarter.FIND_AND_FIX)
                    .harness(request.harness())
                    .status(EvaluationStarterBuildStatus.ACCEPTED)
                    .goal(request.goal())
                    .datasetId(actualBuild.datasetId())
                    .createdBy(USER)
                    .build());
            assertThat(actualBuild.datasetType()).isEqualTo(DatasetType.DATASET);
            assertThat(datasetResourceClient.getDatasetById(actualBuild.datasetId(), API_KEY, TEST_WORKSPACE).type())
                    .isEqualTo(DatasetType.DATASET);

            var actualItems = items(actualBuild.datasetId());
            assertThat(actualItems).hasSameSizeAs(cases);
            // A dataset item keeps the input whole and what the agent answered, as a record.
            assertThat(itemOfTrace(actualItems, conversation.second()).data()).isEqualTo(Map.of(
                    "input", conversation.second().input(),
                    "recorded_output", conversation.second().output(),
                    "earlier_turns", JsonUtils.valueToTree(List.of(turn(conversation.first())))));
            assertThat(itemOfTrace(actualItems, conversation.first()).data()).isEqualTo(Map.of(
                    "input", conversation.first().input(),
                    "recorded_output", conversation.first().output()));
            assertThat(actualItems).allSatisfy(item -> assertThat(item.evaluators()).isNullOrEmpty());
        }

        @Test
        void createFromProposalWithoutAFlowTakesTheBuildsFlow() {
            var project = createProject();
            var cases = List.of(loggedTraceCase(project));
            var request = goalBuild(project.id());
            var readyBuild = readyBuild(request, readyReport(cases, List.of()).toBuilder()
                    .starterId(EvaluationStarter.GROUNDED)
                    .build());
            var proposal = codeProposal(project.id(), EvaluationStarter.GROUNDED).toBuilder()
                    .flow(null)
                    .buildId(readyBuild.id())
                    .cases(cases)
                    .build();

            var actualBuild = startersClient.createFromProposal(proposal, API_KEY, TEST_WORKSPACE);

            assertThat(actualBuild.flow()).isEqualTo(EvaluationStarterFlow.GOAL);
            assertThat(actualBuild.status()).isEqualTo(EvaluationStarterBuildStatus.ACCEPTED);
        }

        @Test
        void createFromProposalWhenTheFlowIsNotTheBuildsReturnsBadRequest() {
            var project = createProject();
            var cases = List.of(loggedTraceCase(project));
            var readyBuild = readyBuild(starterBuild(project.id(), EvaluationStarter.GROUNDED),
                    readyReport(cases, List.of()));
            var proposal = codeProposal(project.id(), EvaluationStarter.GROUNDED).toBuilder()
                    .flow(EvaluationStarterFlow.GOAL)
                    .buildId(readyBuild.id())
                    .cases(cases)
                    .build();

            try (var actualResponse = startersClient.callCreateFromProposal(proposal, API_KEY, TEST_WORKSPACE)) {
                assertError(actualResponse, HttpStatus.SC_BAD_REQUEST,
                        "The flow is not the build's, flow 'goal', build flow 'starter'");
            }
            assertThat(datasetsOf(project.id())).isEmpty();
        }

        @Test
        void createFromProposalWhenAnAssertionRepeatsReturnsBadRequest() {
            var project = createProject();
            var check = assertion();
            var twiceOnTheSet = codeProposal(project.id(), EvaluationStarter.GROUNDED).toBuilder()
                    .checks(List.of(check, check))
                    .build();
            var onTheSetAndACase = codeProposal(project.id(), EvaluationStarter.GROUNDED).toBuilder()
                    .checks(List.of(check))
                    .cases(List.of(codeCase().toBuilder().assertions(List.of(check.text())).build()))
                    .build();

            try (var actualResponse = startersClient.callCreateFromProposal(twiceOnTheSet, API_KEY,
                    TEST_WORKSPACE)) {
                assertError(actualResponse, HttpStatus.SC_BAD_REQUEST,
                        "An assertion is on the set twice, assertion '%s'".formatted(check.text()));
            }
            try (var actualResponse = startersClient.callCreateFromProposal(onTheSetAndACase, API_KEY,
                    TEST_WORKSPACE)) {
                assertError(actualResponse, HttpStatus.SC_BAD_REQUEST,
                        "An assertion would be judged twice on one case, assertion '%s'".formatted(check.text()));
            }
            assertThat(datasetsOf(project.id())).isEmpty();
        }

        @Test
        void createFromProposalLeavesOutAnEarlierTurnAnExperimentLogged() {
            var project = createProject();
            String threadId = randomText();
            Instant base = Instant.now().minus(1, ChronoUnit.HOURS).truncatedTo(ChronoUnit.MILLIS);
            var first = trace(project).toBuilder()
                    .threadId(threadId)
                    .startTime(base)
                    .endTime(base.plusSeconds(5))
                    .build();
            var experimentRun = trace(project).toBuilder()
                    .threadId(threadId)
                    .source(Source.EXPERIMENT)
                    .startTime(base.plusSeconds(10))
                    .endTime(base.plusSeconds(15))
                    .build();
            var second = trace(project).toBuilder()
                    .threadId(threadId)
                    .startTime(base.plusSeconds(20))
                    .endTime(base.plusSeconds(25))
                    .build();
            traceResourceClient.batchCreateTraces(List.of(first, experimentRun, second), API_KEY, TEST_WORKSPACE);
            var cases = List.of(traceCase(second.id()));
            var readyBuild = readyBuild(starterBuild(project.id(), EvaluationStarter.GROUNDED),
                    readyReport(cases, List.of()));
            var proposal = codeProposal(project.id(), EvaluationStarter.GROUNDED).toBuilder()
                    .flow(EvaluationStarterFlow.STARTER)
                    .buildId(readyBuild.id())
                    .cases(cases)
                    .build();

            var actualBuild = startersClient.createFromProposal(proposal, API_KEY, TEST_WORKSPACE);

            assertThat(itemOfTrace(items(actualBuild.datasetId()), second).data().get("earlier_turns"))
                    .isEqualTo(JsonUtils.valueToTree(List.of(turn(first))));
        }

        @Test
        void createFromProposalKeepsTwentyRealTurnsWhenExperimentRunsAreNewer() {
            var project = createProject();
            String threadId = randomText();
            Instant base = Instant.now().minus(2, ChronoUnit.HOURS).truncatedTo(ChronoUnit.MILLIS);
            // More real turns than a case keeps, then experiment runs on the same thread, newer than all of them.
            var realTurns = IntStream.range(0, 22)
                    .mapToObj(turn -> trace(project).toBuilder()
                            .threadId(threadId)
                            .startTime(base.plusSeconds(turn * 10L))
                            .endTime(base.plusSeconds(turn * 10L + 5))
                            .build())
                    .toList();
            var experimentRuns = IntStream.range(22, 25)
                    .mapToObj(turn -> trace(project).toBuilder()
                            .threadId(threadId)
                            .source(Source.EXPERIMENT)
                            .startTime(base.plusSeconds(turn * 10L))
                            .endTime(base.plusSeconds(turn * 10L + 5))
                            .build())
                    .toList();
            var last = trace(project).toBuilder()
                    .threadId(threadId)
                    .startTime(base.plusSeconds(250))
                    .endTime(base.plusSeconds(255))
                    .build();
            traceResourceClient.batchCreateTraces(
                    Stream.of(realTurns, experimentRuns, List.of(last)).flatMap(List::stream).toList(), API_KEY,
                    TEST_WORKSPACE);
            var cases = List.of(traceCase(last.id()));
            var readyBuild = readyBuild(starterBuild(project.id(), EvaluationStarter.GROUNDED),
                    readyReport(cases, List.of()));
            var proposal = codeProposal(project.id(), EvaluationStarter.GROUNDED).toBuilder()
                    .flow(EvaluationStarterFlow.STARTER)
                    .buildId(readyBuild.id())
                    .cases(cases)
                    .build();

            var actualBuild = startersClient.createFromProposal(proposal, API_KEY, TEST_WORKSPACE);

            assertThat(itemOfTrace(items(actualBuild.datasetId()), last).data().get("earlier_turns"))
                    .isEqualTo(JsonUtils.valueToTree(realTurns.subList(2, 22).stream()
                            .map(EvaluationStartersResourceTest::turn)
                            .toList()));
        }

        @Test
        void createFromProposalKeepsATracesOwnEarlierTurnsField() {
            var project = createProject();
            String threadId = randomText();
            Instant base = Instant.now().minus(1, ChronoUnit.HOURS).truncatedTo(ChronoUnit.MILLIS);
            var first = trace(project).toBuilder()
                    .threadId(threadId)
                    .startTime(base)
                    .endTime(base.plusSeconds(5))
                    .build();
            var ownHistory = JsonUtils.getJsonNodeFromString("""
                    {"question": "and now?", "earlier_turns": ["as the agent logged them"]}""");
            var second = trace(project).toBuilder()
                    .threadId(threadId)
                    .input(ownHistory)
                    .startTime(base.plusSeconds(10))
                    .endTime(base.plusSeconds(15))
                    .build();
            traceResourceClient.batchCreateTraces(List.of(first, second), API_KEY, TEST_WORKSPACE);
            var cases = List.of(traceCase(second.id()));
            var readyBuild = readyBuild(starterBuild(project.id(), EvaluationStarter.GROUNDED),
                    readyReport(cases, List.of()));
            var proposal = codeProposal(project.id(), EvaluationStarter.GROUNDED).toBuilder()
                    .flow(EvaluationStarterFlow.STARTER)
                    .buildId(readyBuild.id())
                    .cases(cases)
                    .build();

            var actualBuild = startersClient.createFromProposal(proposal, API_KEY, TEST_WORKSPACE);

            assertThat(itemOfTrace(items(actualBuild.datasetId()), second).data().get("earlier_turns"))
                    .isEqualTo(ownHistory.get("earlier_turns"));
        }

        @Test
        void createFromProposalWhenTraceOfAnotherProjectReturnsBadRequestAndLeavesNoSet() {
            var project = createProject();
            var otherProject = createProject();
            var trace = createTraces(project, 1).getFirst();
            var otherTrace = createTraces(otherProject, 1).getFirst();
            var cases = List.of(traceCase(trace.id()), traceCase(otherTrace.id()));
            var request = starterBuild(project.id(), EvaluationStarter.GROUNDED);
            var build = startersClient.startBuild(request, API_KEY, TEST_WORKSPACE);
            // The build may not propose it, and a client may not add it to what the build proposed.
            try (var actualResponse = startersClient.callReportBuild(build.id(), readyReport(cases, List.of()),
                    API_KEY, TEST_WORKSPACE)) {
                assertError(actualResponse, HttpStatus.SC_BAD_REQUEST,
                        "Some proposed traces are not in this project, missing '1'");
            }
            var readyBuild = startersClient.reportBuild(build.id(),
                    readyReport(List.of(traceCase(trace.id())), List.of()), API_KEY, TEST_WORKSPACE);
            var proposal = EvaluationStarterProposal.builder()
                    .projectId(project.id())
                    .name(randomText())
                    .flow(EvaluationStarterFlow.STARTER)
                    .buildId(readyBuild.id())
                    .starterId(EvaluationStarter.GROUNDED)
                    .harness(request.harness())
                    .cases(cases)
                    .checks(List.of())
                    .build();

            try (var actualResponse = startersClient.callCreateFromProposal(proposal, API_KEY, TEST_WORKSPACE)) {
                assertError(actualResponse, HttpStatus.SC_BAD_REQUEST,
                        "Some proposed traces are not in this project, missing '1'");
            }

            assertThat(datasetsOf(project.id())).isEmpty();
            // The build is still ready, so the user can confirm a corrected proposal.
            var corrected = proposal.toBuilder().cases(List.of(traceCase(trace.id()))).build();
            var actualBuild = startersClient.createFromProposal(corrected, API_KEY, TEST_WORKSPACE);
            assertThat(actualBuild.status()).isEqualTo(EvaluationStarterBuildStatus.ACCEPTED);
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource
        void createFromProposalWhenBuildDoesNotMatchReturnsConflict(String name, boolean reported,
                EvaluationStarter proposedStarter) {
            var project = createProject();
            var cases = List.of(traceCase(createTraces(project, 1).getFirst().id()));
            var build = startersClient.startBuild(starterBuild(project.id(), EvaluationStarter.GROUNDED), API_KEY,
                    TEST_WORKSPACE);
            if (reported) {
                startersClient.reportBuild(build.id(), readyReport(cases, List.of()), API_KEY, TEST_WORKSPACE);
            }
            var proposal = EvaluationStarterProposal.builder()
                    .projectId(project.id())
                    .name(randomText())
                    .flow(EvaluationStarterFlow.STARTER)
                    .buildId(build.id())
                    .starterId(proposedStarter)
                    .harness(randomText())
                    .cases(cases)
                    .checks(List.of())
                    .build();

            try (var actualResponse = startersClient.callCreateFromProposal(proposal, API_KEY, TEST_WORKSPACE)) {
                assertError(actualResponse, HttpStatus.SC_CONFLICT,
                        "The build is not a ready build of this starter in this project, build '%s', starter '%s'"
                                .formatted(build.id(), proposedStarter.getId()));
            }
            assertThat(datasetsOf(project.id())).isEmpty();
        }

        static Stream<Arguments> createFromProposalWhenBuildDoesNotMatchReturnsConflict() {
            return Stream.of(
                    Arguments.of("a build still in progress", false, EvaluationStarter.GROUNDED),
                    Arguments.of("a ready build of another starter", true, EvaluationStarter.REMEMBERS));
        }
    }

    @Nested
    @DisplayName("Guide")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class GetGuide {

        private EvaluationStarterGuide guide(EvaluationStarter starter, List<Candidate> candidates) {
            return EvaluationStarterGuide.builder()
                    .id(starter)
                    .name(starter.getTitle())
                    .type(starter.getType())
                    .pick(starter.getPick())
                    .check(starter.getCheck())
                    .maxCases(MAX_CASES)
                    .candidates(candidates)
                    .build();
        }

        @Test
        void getGuideOfFindAndFixListsTracesWithAnErrorFirst() {
            var project = createProject();
            var older = trace(project).toBuilder().errorInfo(factory.manufacturePojo(ErrorInfo.class)).build();
            var newer = trace(project);
            var experiment = trace(project).toBuilder()
                    .source(Source.EXPERIMENT)
                    .errorInfo(factory.manufacturePojo(ErrorInfo.class))
                    .build();
            traceResourceClient.batchCreateTraces(List.of(older, newer, experiment), API_KEY, TEST_WORKSPACE);

            var actualGuide = startersClient.getGuide(project.id(), EvaluationStarter.FIND_AND_FIX, API_KEY,
                    TEST_WORKSPACE);

            assertThat(actualGuide).isEqualTo(guide(EvaluationStarter.FIND_AND_FIX,
                    List.of(candidate(older, Signal.ERROR), candidate(newer, Signal.RECENT))));
        }

        @Test
        void getGuideOfFindAndFixLeavesRoomForTracesWithoutAnError() {
            var project = createProject();
            var healthy = createTraces(project, 2);
            var failed = IntStream.range(0, 16)
                    .mapToObj(index -> trace(project).toBuilder()
                            .errorInfo(factory.manufacturePojo(ErrorInfo.class))
                            .build())
                    .toList();
            traceResourceClient.batchCreateTraces(failed, API_KEY, TEST_WORKSPACE);

            var actualGuide = startersClient.getGuide(project.id(), EvaluationStarter.FIND_AND_FIX, API_KEY,
                    TEST_WORKSPACE);

            var signals = actualGuide.candidates().stream().map(Candidate::signal).toList();
            assertThat(signals).filteredOn(Signal.ERROR::equals).hasSize(15);
            assertThat(actualGuide.candidates()).filteredOn(entry -> entry.signal() == Signal.RECENT)
                    .extracting(Candidate::traceId)
                    .containsExactlyInAnyOrderElementsOf(healthy.stream().map(Trace::id).toList());
        }

        @Test
        void getGuideOfFindAndFixWithFewErrorsFillsUpWithRecentTraces() {
            var project = createProject();
            var healthy = createTraces(project, 30);
            var failed = trace(project).toBuilder().errorInfo(factory.manufacturePojo(ErrorInfo.class)).build();
            traceResourceClient.batchCreateTraces(List.of(failed), API_KEY, TEST_WORKSPACE);

            var actualGuide = startersClient.getGuide(project.id(), EvaluationStarter.FIND_AND_FIX, API_KEY,
                    TEST_WORKSPACE);

            var expectedCandidates = Stream.concat(
                    Stream.of(candidate(failed, Signal.ERROR)),
                    newest(healthy, 29)
                            .map(trace -> candidate(trace, Signal.RECENT)))
                    .toList();
            assertThat(actualGuide).isEqualTo(guide(EvaluationStarter.FIND_AND_FIX, expectedCandidates));
        }

        @ParameterizedTest
        @EnumSource(value = Source.class, names = {"PLAYGROUND", "EXPERIMENT"})
        void getGuideOfRightToolsLeavesOutToolCallsTheApplicationDidNotLog(Source source) {
            var project = createProject();
            var trace = createTraces(project, 1).getFirst();
            var failed = span(project, trace, SpanType.tool).toBuilder()
                    .source(source)
                    .errorInfo(factory.manufacturePojo(ErrorInfo.class))
                    .build();
            spanResourceClient.batchCreateSpans(List.of(failed), API_KEY, TEST_WORKSPACE);

            var actualGuide = startersClient.getGuide(project.id(), EvaluationStarter.RIGHT_TOOLS, API_KEY,
                    TEST_WORKSPACE);

            assertThat(actualGuide).isEqualTo(guide(EvaluationStarter.RIGHT_TOOLS,
                    List.of(candidate(trace, Signal.RECENT))));
        }

        @ParameterizedTest
        @EnumSource(value = EvaluationStarter.class, names = {"RIGHT_TOOLS", "GROUNDED"})
        void getGuideOfAStarterJudgedOnToolResultsListsFailedToolCallsFirst(EvaluationStarter starter) {
            var project = createProject();
            var traces = createTraces(project, 3);
            var failed = span(project, traces.get(0), SpanType.tool).toBuilder()
                    .errorInfo(factory.manufacturePojo(ErrorInfo.class))
                    .build();
            var called = span(project, traces.get(1), SpanType.tool);
            // An error of another span type is no failed tool call.
            var llm = span(project, traces.get(2), SpanType.llm).toBuilder()
                    .errorInfo(factory.manufacturePojo(ErrorInfo.class))
                    .build();
            spanResourceClient.batchCreateSpans(List.of(failed, called, llm), API_KEY, TEST_WORKSPACE);

            var actualGuide = startersClient.getGuide(project.id(), starter, API_KEY,
                    TEST_WORKSPACE);

            assertThat(actualGuide).isEqualTo(guide(starter, List.of(
                    candidate(traces.get(0), Signal.FAILED_TOOL_CALL),
                    candidate(traces.get(1), Signal.TOOL_CALL),
                    candidate(traces.get(2), Signal.RECENT))));
        }

        @ParameterizedTest
        @EnumSource(value = EvaluationStarter.class, names = {"RIGHT_TOOLS", "GROUNDED"})
        void getGuideOfAStarterJudgedOnToolResultsLeavesRoomForTracesWithoutAToolCall(EvaluationStarter starter) {
            var project = createProject();
            var failing = createTraces(project, 11);
            var calling = createTraces(project, 11);
            var withoutCall = createTraces(project, 11);
            var spans = Stream.concat(
                    failing.stream().map(trace -> span(project, trace, SpanType.tool).toBuilder()
                            .errorInfo(factory.manufacturePojo(ErrorInfo.class))
                            .build()),
                    calling.stream().map(trace -> span(project, trace, SpanType.tool)))
                    .toList();
            spanResourceClient.batchCreateSpans(spans, API_KEY, TEST_WORKSPACE);

            var actualGuide = startersClient.getGuide(project.id(), starter, API_KEY,
                    TEST_WORKSPACE);

            var expectedCandidates = Stream.of(
                    newest(failing, 10).map(trace -> candidate(trace, Signal.FAILED_TOOL_CALL)),
                    newest(calling, 10).map(trace -> candidate(trace, Signal.TOOL_CALL)),
                    newest(withoutCall, 10).map(trace -> candidate(trace, Signal.RECENT)))
                    .flatMap(candidates -> candidates)
                    .toList();
            assertThat(actualGuide).isEqualTo(guide(starter, expectedCandidates));
        }

        private Stream<Trace> newest(List<Trace> traces, int limit) {
            return traces.stream()
                    .sorted(Comparator.comparing((Trace trace) -> trace.id().toString()).reversed())
                    .limit(limit);
        }

        @Test
        void getGuideOfRemembersListsEachConversationOnceWithItsThread() {
            var project = createProject();
            createTraces(project, 1);
            Instant base = Instant.now().minus(1, ChronoUnit.HOURS).truncatedTo(ChronoUnit.MILLIS);
            var threads = Stream.of(1, 2, 4)
                    .map(turns -> {
                        String threadId = randomText();
                        return IntStream.range(0, turns)
                                .mapToObj(turn -> trace(project).toBuilder()
                                        .threadId(threadId)
                                        .startTime(base.plusSeconds(turn * 10L))
                                        .endTime(base.plusSeconds(turn * 10L + 5))
                                        .build())
                                .toList();
                    })
                    .toList();
            traceResourceClient.batchCreateTraces(threads.stream().flatMap(List::stream).toList(), API_KEY,
                    TEST_WORKSPACE);

            var actualGuide = startersClient.getGuide(project.id(), EvaluationStarter.REMEMBERS, API_KEY,
                    TEST_WORKSPACE);

            assertThat(actualGuide.candidates()).containsExactlyInAnyOrder(
                    conversation(threads.get(1).getLast()),
                    conversation(threads.get(2).getLast()));
        }

        @ParameterizedTest
        @EnumSource(value = EvaluationStarter.class, mode = EnumSource.Mode.EXCLUDE, names = {"FIND_AND_FIX",
                "RIGHT_TOOLS", "REMEMBERS"})
        void getGuideOfAStarterWithoutASignalListsRecentTraces(EvaluationStarter starter) {
            var project = createProject();
            var trace = createTraces(project, 1).getFirst();

            var actualGuide = startersClient.getGuide(project.id(), starter, API_KEY, TEST_WORKSPACE);

            assertThat(actualGuide).isEqualTo(guide(starter, List.of(candidate(trace, Signal.RECENT))));
        }

        @Test
        void getGuideWithAnUnknownStarterReturnsBadRequest() {
            var project = createProject();
            String unknown = randomText();

            try (var actualResponse = startersClient.callGetGuide(project.id(), unknown, API_KEY, TEST_WORKSPACE)) {
                assertError(actualResponse, HttpStatus.SC_BAD_REQUEST,
                        "Unknown evaluation starter: '%s'".formatted(unknown));
            }
        }

        @Test
        void getGuideWhenProjectOfAnotherWorkspaceReturnsNotFound() {
            var project = createProject(OTHER_API_KEY, OTHER_WORKSPACE);

            try (var actualResponse = startersClient.callGetGuide(project.id(),
                    EvaluationStarter.GROUNDED.getId(), API_KEY, TEST_WORKSPACE)) {
                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_NOT_FOUND);
            }
        }
    }

    @Nested
    @DisplayName("Create from traces the client picked")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class CreateFromPickedTraces {

        @Test
        void createWithoutABuildMakesATestSuiteFromTheTraces() {
            var project = createProject();
            var conversation = createConversation(project);
            var picked = traceCase(conversation.third().id()).toBuilder().assertions(List.of(randomText())).build();
            var proposal = tracesProposal(project.id(), EvaluationStarter.REMEMBERS, List.of(picked));

            var actualBuild = startersClient.createFromProposal(proposal, API_KEY, TEST_WORKSPACE);

            assertThat(actualBuild.flow()).isEqualTo(EvaluationStarterFlow.TRACES);
            assertThat(actualBuild.status()).isEqualTo(EvaluationStarterBuildStatus.ACCEPTED);
            assertThat(actualBuild.harness()).isEqualTo(proposal.harness());
            assertProposal(actualBuild, proposal.cases(), proposal.checks());
            var item = itemOfTrace(items(actualBuild.datasetId()), conversation.third());
            assertThat(item.data().get("question")).isEqualTo(conversation.third().input().get("question"));
            assertThat(item.data().get("earlier_turns")).isEqualTo(JsonUtils.valueToTree(
                    List.of(turn(conversation.first()), turn(conversation.second()))));
            assertAssertionEvaluator(item.evaluators(), picked.assertions());
        }

        @Test
        void createWithoutABuildMakesADatasetFromTheTraces() {
            var project = createProject();
            var trace = createTraces(project, 1).getFirst();
            var proposal = tracesProposal(project.id(), EvaluationStarter.FIND_AND_FIX,
                    List.of(traceCase(trace.id())));

            var actualBuild = startersClient.createFromProposal(proposal, API_KEY, TEST_WORKSPACE);

            assertThat(itemOfTrace(items(actualBuild.datasetId()), trace).data())
                    .isEqualTo(Map.of("input", trace.input(), "recorded_output", trace.output()));
        }

        @Test
        void createWithoutABuildWhenOllieIsOffStillWorks() {
            var project = createProject();
            serviceToggles.setOllieEnabled(false);

            var actualBuild = startersClient.createFromProposal(tracesProposal(project.id(),
                    EvaluationStarter.GROUNDED, List.of(loggedTraceCase(project))), API_KEY, TEST_WORKSPACE);

            assertThat(datasetsOf(project.id())).extracting(Dataset::id).containsExactly(actualBuild.datasetId());
        }

        @Test
        void createWhenATraceIsNotTheProjectsReturnsBadRequestAndLeavesNoSet() {
            var project = createProject();
            var cases = List.of(loggedTraceCase(project), loggedTraceCase(createProject()));

            try (var actualResponse = startersClient.callCreateFromProposal(
                    tracesProposal(project.id(), EvaluationStarter.GROUNDED, cases), API_KEY, TEST_WORKSPACE)) {
                assertError(actualResponse, HttpStatus.SC_BAD_REQUEST,
                        "Some proposed traces are not in this project, missing '1'");
            }
            assertThat(datasetsOf(project.id())).isEmpty();
        }

        @Test
        void createWhenATraceIsNotTheApplicationsReturnsBadRequestAndLeavesNoSet() {
            var project = createProject();
            var trace = trace(project).toBuilder().source(Source.PLAYGROUND).build();
            traceResourceClient.batchCreateTraces(List.of(trace), API_KEY, TEST_WORKSPACE);

            try (var actualResponse = startersClient.callCreateFromProposal(tracesProposal(project.id(),
                    EvaluationStarter.GROUNDED, List.of(traceCase(trace.id()))), API_KEY, TEST_WORKSPACE)) {
                assertError(actualResponse, HttpStatus.SC_BAD_REQUEST,
                        "Some proposed traces were not logged by the application, count '1'");
            }
            assertThat(datasetsOf(project.id())).isEmpty();
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource
        void createWhenInvalidReturnsBadRequest(String name, UnaryOperator<EvaluationStarterProposal> change,
                String expectedMessage) {
            var project = createProject();
            var proposal = change.apply(tracesProposal(project.id(), EvaluationStarter.GROUNDED,
                    List.of(traceCase(ID_GENERATOR.generateId()))));

            try (var actualResponse = startersClient.callCreateFromProposal(proposal, API_KEY, TEST_WORKSPACE)) {
                assertError(actualResponse, HttpStatus.SC_BAD_REQUEST, expectedMessage);
            }
            assertThat(datasetsOf(project.id())).isEmpty();
        }

        static Stream<Arguments> createWhenInvalidReturnsBadRequest() {
            UnaryOperator<EvaluationStarterProposal> withABuild = proposal -> proposal.toBuilder()
                    .flow(EvaluationStarterFlow.TRACES)
                    .buildId(ID_GENERATOR.generateId())
                    .build();
            UnaryOperator<EvaluationStarterProposal> mixed = proposal -> proposal.toBuilder()
                    .cases(List.of(proposal.cases().getFirst(), codeCase()))
                    .build();
            UnaryOperator<EvaluationStarterProposal> repeated = proposal -> proposal.toBuilder()
                    .cases(List.of(proposal.cases().getFirst(), proposal.cases().getFirst()))
                    .build();
            UnaryOperator<EvaluationStarterProposal> tooMany = proposal -> proposal.toBuilder()
                    .cases(IntStream.rangeClosed(0, MAX_CASES)
                            .mapToObj(index -> traceCase(ID_GENERATOR.generateId()))
                            .toList())
                    .build();
            UnaryOperator<EvaluationStarterProposal> withInput = proposal -> proposal.toBuilder()
                    .cases(List.of(proposal.cases().getFirst().toBuilder().input(json("question")).build()))
                    .build();
            UnaryOperator<EvaluationStarterProposal> withExpectedOutput = proposal -> proposal.toBuilder()
                    .cases(List.of(proposal.cases().getFirst().toBuilder().expectedOutput(json("answer")).build()))
                    .build();
            UnaryOperator<EvaluationStarterProposal> correctAnswer = proposal -> proposal.toBuilder()
                    .starterId(EvaluationStarter.CORRECT_ANSWER)
                    .checks(List.of())
                    .build();
            return Stream.of(
                    Arguments.of("for a starter that compares with an expected output", correctAnswer,
                            "A case from a trace has no expected output to compare with, use flow 'code', "
                                    + "starter 'correct_answer'"),
                    Arguments.of("with too many cases", tooMany,
                            "More cases than a proposal from traces may have, limit '%d'".formatted(MAX_CASES)),
                    Arguments.of("with a trace and an input", withInput,
                            "A case with 'trace_id' takes no 'input' or 'expected_output'"),
                    Arguments.of("with a trace and an expected output", withExpectedOutput,
                            "A case with 'trace_id' takes no 'input' or 'expected_output'"),
                    Arguments.of("with a build", withABuild, "Flow 'traces' takes no 'build_id'"),
                    Arguments.of("with a case written out", mixed,
                            "Each case of this flow needs 'trace_id', flow 'traces'"),
                    Arguments.of("with a trace twice", repeated, "A trace can be a case only once, repeated '1'"));
        }
    }

    @Nested
    @DisplayName("Builds")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class Builds {

        @Test
        void startBuildWhenStarterTriggersTheBuild() {
            var project = createProject();
            var request = starterBuild(project.id(), EvaluationStarter.RIGHT_TOOLS);

            var actualBuild = startersClient.startBuild(request, API_KEY, TEST_WORKSPACE);

            assertBuild(actualBuild, EvaluationStarterBuild.builder()
                    .projectId(project.id())
                    .flow(EvaluationStarterFlow.STARTER)
                    .starterId(EvaluationStarter.RIGHT_TOOLS)
                    .harness(request.harness())
                    .status(EvaluationStarterBuildStatus.BUILDING)
                    .createdBy(USER)
                    .build());
            assertThat(actualBuild.proposal()).isNull();
            assertThat(actualBuild.datasetType()).isEqualTo(DatasetType.DATASET);
            wireMock.server().verify(postRequestedFor(urlPathEqualTo(TRIGGER_PATH))
                    .withRequestBody(equalToJson(JsonUtils.writeValueAsString(Map.of(
                            "build_id", actualBuild.id(),
                            "project_id", project.id(),
                            "workspace_id", WORKSPACE_ID,
                            "starter_id", "right_tools",
                            "max_cases", MAX_CASES)))));
            assertThat(startersClient.getBuild(actualBuild.id(), API_KEY, TEST_WORKSPACE)).isEqualTo(actualBuild);
        }

        @Test
        void startBuildWhenGoalTriggersTheBuildWithoutAStarter() {
            var project = createProject();
            String goal = randomText();
            var request = goalBuild(project.id()).toBuilder().goal("  %s ".formatted(goal)).build();

            var actualBuild = startersClient.startBuild(request, API_KEY, TEST_WORKSPACE);

            assertBuild(actualBuild, EvaluationStarterBuild.builder()
                    .projectId(project.id())
                    .flow(EvaluationStarterFlow.GOAL)
                    .harness(request.harness())
                    .status(EvaluationStarterBuildStatus.BUILDING)
                    .goal(goal)
                    .createdBy(USER)
                    .build());
            assertThat(actualBuild.datasetType()).isNull();
            wireMock.server().verify(postRequestedFor(urlPathEqualTo(TRIGGER_PATH))
                    .withRequestBody(equalToJson(JsonUtils.writeValueAsString(Map.of(
                            "build_id", actualBuild.id(),
                            "project_id", project.id(),
                            "workspace_id", WORKSPACE_ID,
                            "goal", goal,
                            "max_cases", MAX_CASES)))));
        }

        @ParameterizedTest(name = "trigger answers {0}: {1}")
        @MethodSource
        void startBuildWhenTriggerRefusesReturnsFailedBuild(int triggerStatus, String expectedReason) {
            var project = createProject();
            wireMock.server().stubFor(post(urlPathEqualTo(TRIGGER_PATH))
                    .withRequestBody(matchingJsonPath("$.project_id", equalTo(project.id().toString())))
                    .willReturn(aResponse().withStatus(triggerStatus)));
            var request = starterBuild(project.id(), EvaluationStarter.GROUNDED);

            var actualBuild = startersClient.startBuild(request, API_KEY, TEST_WORKSPACE);

            assertBuild(actualBuild, EvaluationStarterBuild.builder()
                    .projectId(project.id())
                    .flow(EvaluationStarterFlow.STARTER)
                    .starterId(EvaluationStarter.GROUNDED)
                    .harness(request.harness())
                    .status(EvaluationStarterBuildStatus.FAILED)
                    .failureReason(expectedReason)
                    .createdBy(USER)
                    .build());
            // A build that did not start takes no report.
            try (var actualResponse = startersClient.callReportBuild(actualBuild.id(),
                    readyReport(List.of(traceCase(ID_GENERATOR.generateId())), List.of()), API_KEY,
                    TEST_WORKSPACE)) {
                assertError(actualResponse, HttpStatus.SC_CONFLICT,
                        "The build already has a result, build '%s'".formatted(actualBuild.id()));
            }
        }

        @Test
        void startBuildWithAnUnknownStarterReturnsBadRequest() {
            var project = createProject();
            var unknownStarter = randomText();
            var body = Map.of("project_id", project.id().toString(), "starter_id", unknownStarter, "harness",
                    randomText());

            try (var actualResponse = startersClient.callStartBuild(body, API_KEY, TEST_WORKSPACE)) {
                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_BAD_REQUEST);
                assertThat(actualResponse.readEntity(String.class))
                        .contains("Unknown evaluation starter: '%s'".formatted(unknownStarter));
            }
        }

        @Test
        void startBuildWhenTheTriggerCallBreaksLeavesTheBuildInProgressForItsReport() {
            var project = createProject();
            wireMock.server().stubFor(post(urlPathEqualTo(TRIGGER_PATH))
                    .withRequestBody(matchingJsonPath("$.project_id", equalTo(project.id().toString())))
                    .willReturn(aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER)));

            var actualBuild = startersClient.startBuild(starterBuild(project.id(), EvaluationStarter.GROUNDED),
                    API_KEY, TEST_WORKSPACE);

            assertThat(actualBuild.status()).isEqualTo(EvaluationStarterBuildStatus.BUILDING);
            // The Platform may have started it all the same, so the report is still taken.
            var reportedBuild = startersClient.reportBuild(actualBuild.id(),
                    EvaluationStarterBuildReport.builder().status(EvaluationStarterBuildStatus.TOO_FEW).build(),
                    API_KEY, TEST_WORKSPACE);
            assertThat(reportedBuild.status()).isEqualTo(EvaluationStarterBuildStatus.TOO_FEW);
        }

        static Stream<Arguments> startBuildWhenTriggerRefusesReturnsFailedBuild() {
            return Stream.of(
                    Arguments.of(HttpStatus.SC_PAYMENT_REQUIRED, "out_of_credits"),
                    Arguments.of(HttpStatus.SC_INTERNAL_SERVER_ERROR, "did_not_start"));
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource
        void startBuildWhenNotExactlyOneOfStarterAndGoalReturnsBadRequest(String name, EvaluationStarter starter,
                String goal) {
            var project = createProject();
            var request = EvaluationStarterBuildRequest.builder()
                    .projectId(project.id())
                    .starterId(starter)
                    .goal(goal)
                    .harness(randomText())
                    .build();

            try (var actualResponse = startersClient.callStartBuild(request, API_KEY, TEST_WORKSPACE)) {
                assertError(actualResponse, HttpStatus.SC_BAD_REQUEST,
                        "Pass exactly one of 'starter_id' and 'goal'");
            }
        }

        static Stream<Arguments> startBuildWhenNotExactlyOneOfStarterAndGoalReturnsBadRequest() {
            return Stream.of(
                    Arguments.of("both", EvaluationStarter.GROUNDED, randomText()),
                    Arguments.of("neither", null, null),
                    Arguments.of("a blank goal", null, " "));
        }

        @Test
        void buildsOfAnotherWorkspaceReturnNotFound() {
            var otherProject = createProject(OTHER_API_KEY, OTHER_WORKSPACE);
            var otherBuild = startersClient.startBuild(starterBuild(otherProject.id(), EvaluationStarter.GROUNDED),
                    OTHER_API_KEY, OTHER_WORKSPACE);

            try (var actualResponse = startersClient.callStartBuild(
                    starterBuild(otherProject.id(), EvaluationStarter.GROUNDED), API_KEY, TEST_WORKSPACE)) {
                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_NOT_FOUND);
            }
            try (var actualResponse = startersClient.callGetBuild(otherBuild.id(), API_KEY, TEST_WORKSPACE)) {
                assertError(actualResponse, HttpStatus.SC_NOT_FOUND,
                        "Evaluation starter build not found: '%s'".formatted(otherBuild.id()));
            }
            try (var actualResponse = startersClient.callReportBuild(otherBuild.id(),
                    EvaluationStarterBuildReport.builder().status(EvaluationStarterBuildStatus.FAILED).build(),
                    API_KEY, TEST_WORKSPACE)) {
                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_NOT_FOUND);
            }

            assertThat(startersClient.getBuild(otherBuild.id(), OTHER_API_KEY, OTHER_WORKSPACE).status())
                    .isEqualTo(EvaluationStarterBuildStatus.BUILDING);
        }

        @Test
        void reportBuildWhenReadyStoresTheProposalOnce() {
            var project = createProject();
            var request = starterBuild(project.id(), EvaluationStarter.NO_PERSONAL_DATA);
            var build = startersClient.startBuild(request, API_KEY, TEST_WORKSPACE);
            var cases = List.of(
                    loggedTraceCase(project).toBuilder().assertions(List.of(randomText())).build(),
                    loggedTraceCase(project));
            var checks = List.of(assertion(), assertion());

            var actualBuild = startersClient.reportBuild(build.id(), readyReport(cases, checks), API_KEY,
                    TEST_WORKSPACE);

            var expectedBuild = build.toBuilder().status(EvaluationStarterBuildStatus.READY).build();
            assertBuild(actualBuild, expectedBuild);
            assertProposal(actualBuild, cases, checks);

            // A repeated report changes nothing.
            try (var actualResponse = startersClient.callReportBuild(build.id(),
                    EvaluationStarterBuildReport.builder().status(EvaluationStarterBuildStatus.FAILED).build(),
                    API_KEY, TEST_WORKSPACE)) {
                assertError(actualResponse, HttpStatus.SC_CONFLICT,
                        "The build already has a result, build '%s'".formatted(build.id()));
            }
            assertThat(startersClient.getBuild(build.id(), API_KEY, TEST_WORKSPACE)).isEqualTo(actualBuild);
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource
        void reportBuildWhenNoProposalStoresTheOutcome(EvaluationStarterBuildStatus status) {
            var project = createProject();
            var build = startersClient.startBuild(goalBuild(project.id()), API_KEY, TEST_WORKSPACE);
            var report = EvaluationStarterBuildReport.builder().status(status).failureReason(randomText()).build();

            var actualBuild = startersClient.reportBuild(build.id(), report, API_KEY, TEST_WORKSPACE);

            assertBuild(actualBuild,
                    build.toBuilder().status(status).failureReason(report.failureReason()).build());
            assertThat(actualBuild.proposal()).isNull();
        }

        static Stream<EvaluationStarterBuildStatus> reportBuildWhenNoProposalStoresTheOutcome() {
            return Stream.of(EvaluationStarterBuildStatus.TOO_FEW, EvaluationStarterBuildStatus.TOO_BROAD,
                    EvaluationStarterBuildStatus.FAILED);
        }

        @Test
        void reportBuildWhenGoalMapsTheBuildToTheReportedStarter() {
            var project = createProject();
            var build = startersClient.startBuild(goalBuild(project.id()), API_KEY, TEST_WORKSPACE);
            var cases = List.of(loggedTraceCase(project));
            var report = readyReport(cases, List.of()).toBuilder().starterId(EvaluationStarter.GROUNDED).build();

            var actualBuild = startersClient.reportBuild(build.id(), report, API_KEY, TEST_WORKSPACE);

            assertBuild(actualBuild, build.toBuilder()
                    .status(EvaluationStarterBuildStatus.READY)
                    .starterId(EvaluationStarter.GROUNDED)
                    .build());
            assertThat(actualBuild.datasetType()).isEqualTo(DatasetType.TEST_SUITE);
        }

        @Test
        void reportBuildWithMoreCasesThanABuildMayProposeReturnsBadRequest() {
            var project = createProject();
            var build = startersClient.startBuild(starterBuild(project.id(), EvaluationStarter.GROUNDED), API_KEY,
                    TEST_WORKSPACE);
            var cases = IntStream.rangeClosed(0, MAX_CASES)
                    .mapToObj(index -> traceCase(ID_GENERATOR.generateId()))
                    .toList();

            try (var actualResponse = startersClient.callReportBuild(build.id(),
                    readyReport(cases, List.of(assertion())), API_KEY, TEST_WORKSPACE)) {
                assertError(actualResponse, HttpStatus.SC_BAD_REQUEST,
                        "A ready build has more cases than a build may propose, limit '%d'".formatted(MAX_CASES));
            }
            assertThat(startersClient.getBuild(build.id(), API_KEY, TEST_WORKSPACE)).isEqualTo(build);
        }

        @Test
        void reportBuildWithATraceRepeatedReturnsBadRequest() {
            var project = createProject();
            var build = startersClient.startBuild(starterBuild(project.id(), EvaluationStarter.GROUNDED), API_KEY,
                    TEST_WORKSPACE);
            var traceId = ID_GENERATOR.generateId();

            try (var actualResponse = startersClient.callReportBuild(build.id(),
                    readyReport(List.of(traceCase(traceId), traceCase(traceId)), List.of(assertion())), API_KEY,
                    TEST_WORKSPACE)) {
                assertError(actualResponse, HttpStatus.SC_BAD_REQUEST,
                        "A trace can be a case only once, repeated '1'");
            }
            assertThat(startersClient.getBuild(build.id(), API_KEY, TEST_WORKSPACE)).isEqualTo(build);
        }

        @Test
        void reportBuildWithATraceAnExperimentLoggedReturnsBadRequest() {
            var project = createProject();
            var build = startersClient.startBuild(starterBuild(project.id(), EvaluationStarter.GROUNDED), API_KEY,
                    TEST_WORKSPACE);
            var experimentTrace = trace(project).toBuilder().source(Source.EXPERIMENT).build();
            traceResourceClient.batchCreateTraces(List.of(experimentTrace), API_KEY, TEST_WORKSPACE);

            try (var actualResponse = startersClient.callReportBuild(build.id(),
                    readyReport(List.of(loggedTraceCase(project), traceCase(experimentTrace.id())),
                            List.of(assertion())),
                    API_KEY, TEST_WORKSPACE)) {
                assertError(actualResponse, HttpStatus.SC_BAD_REQUEST,
                        "Some proposed traces were not logged by the application, count '1'");
            }
            assertThat(startersClient.getBuild(build.id(), API_KEY, TEST_WORKSPACE)).isEqualTo(build);
        }

        @Test
        void reportBuildIsNotServedOnThePrivatePath() {
            var project = createProject();
            var build = startersClient.startBuild(starterBuild(project.id(), EvaluationStarter.GROUNDED), API_KEY,
                    TEST_WORKSPACE);
            var report = EvaluationStarterBuildReport.builder().status(EvaluationStarterBuildStatus.TOO_FEW).build();

            try (var actualResponse = startersClient.callReportBuildOnPrivatePath(build.id(), report, API_KEY,
                    TEST_WORKSPACE)) {
                assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_NOT_FOUND);
            }
            assertThat(startersClient.getBuild(build.id(), API_KEY, TEST_WORKSPACE)).isEqualTo(build);
        }

        @Test
        void reportBuildWhenItNamesAnotherStarterReturnsBadRequestAndKeepsTheBuildInProgress() {
            var project = createProject();
            var build = startersClient.startBuild(starterBuild(project.id(), EvaluationStarter.CORRECT_ANSWER),
                    API_KEY, TEST_WORKSPACE);
            var report = readyReport(List.of(traceCase(ID_GENERATOR.generateId())), List.of(metric())).toBuilder()
                    .starterId(EvaluationStarter.GROUNDED)
                    .build();

            try (var actualResponse = startersClient.callReportBuild(build.id(), report, API_KEY, TEST_WORKSPACE)) {
                assertError(actualResponse, HttpStatus.SC_BAD_REQUEST,
                        "The report names another starter than its build, build starter 'correct_answer', reported starter 'grounded'");
            }
            assertThat(startersClient.getBuild(build.id(), API_KEY, TEST_WORKSPACE)).isEqualTo(build);
        }

        @Test
        void reportBuildWhenItNamesTheBuildsOwnStarterIsAccepted() {
            var project = createProject();
            var build = startersClient.startBuild(starterBuild(project.id(), EvaluationStarter.CORRECT_ANSWER),
                    API_KEY, TEST_WORKSPACE);
            var report = readyReport(List.of(loggedTraceCase(project)), List.of(metric())).toBuilder()
                    .starterId(EvaluationStarter.CORRECT_ANSWER)
                    .build();

            var actualBuild = startersClient.reportBuild(build.id(), report, API_KEY, TEST_WORKSPACE);

            assertBuild(actualBuild, build.toBuilder().status(EvaluationStarterBuildStatus.READY).build());
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource
        void reportBuildWhenInvalidReturnsBadRequestAndKeepsTheBuildInProgress(String name,
                EvaluationStarter starter, EvaluationStarterBuildReport report, String expectedMessage) {
            var project = createProject();
            var request = starter == null ? goalBuild(project.id()) : starterBuild(project.id(), starter);
            var build = startersClient.startBuild(request, API_KEY, TEST_WORKSPACE);

            try (var actualResponse = startersClient.callReportBuild(build.id(), report, API_KEY, TEST_WORKSPACE)) {
                assertError(actualResponse, HttpStatus.SC_BAD_REQUEST, expectedMessage);
            }
            assertThat(startersClient.getBuild(build.id(), API_KEY, TEST_WORKSPACE)).isEqualTo(build);
        }

        static Stream<Arguments> reportBuildWhenInvalidReturnsBadRequestAndKeepsTheBuildInProgress() {
            var traceCases = List.of(traceCase(ID_GENERATOR.generateId()));
            String notAnOutcome = "A build reports 'ready', 'too_few', 'too_broad' or 'failed'";
            String needsTraces = "A ready build needs cases, each with a 'trace_id'";
            return Stream.of(
                    Arguments.of("status building", EvaluationStarter.GROUNDED,
                            EvaluationStarterBuildReport.builder().status(EvaluationStarterBuildStatus.BUILDING)
                                    .build(),
                            notAnOutcome),
                    Arguments.of("status accepted", EvaluationStarter.GROUNDED,
                            EvaluationStarterBuildReport.builder().status(EvaluationStarterBuildStatus.ACCEPTED)
                                    .build(),
                            notAnOutcome),
                    Arguments.of("ready without cases", EvaluationStarter.GROUNDED, readyReport(null, List.of()),
                            needsTraces),
                    Arguments.of("ready with a case without a trace", EvaluationStarter.GROUNDED,
                            readyReport(List.of(traceCase(ID_GENERATOR.generateId()), codeCase()), List.of()),
                            needsTraces),
                    Arguments.of("ready from a goal without a starter", null, readyReport(traceCases, List.of()),
                            "A ready build started from a goal needs 'starter_id'"),
                    Arguments.of("ready for a dataset starter with assertions on a case",
                            EvaluationStarter.FIND_AND_FIX,
                            readyReport(List.of(traceCase(ID_GENERATOR.generateId()).toBuilder()
                                    .assertions(List.of(randomText()))
                                    .build()), List.of()),
                            "The starter creates a dataset, which keeps no assertions on a case, starter 'find_and_fix'"),
                    Arguments.of("ready for a test suite starter with a metric check", EvaluationStarter.REMEMBERS,
                            readyReport(traceCases, List.of(metric())),
                            "The starter creates a test suite, which takes assertion checks only, starter 'remembers'"));
        }

        @Test
        void getBuildWhenOverdueReadsAsTimedOutAndStillTakesALateReport() {
            var project = createProject();
            var build = startersClient.startBuild(starterBuild(project.id(), EvaluationStarter.GROUNDED), API_KEY,
                    TEST_WORKSPACE);
            Instant deadline = build.createdAt().plus(BUILD_TIMEOUT);

            clock.set(deadline.minusSeconds(1));
            assertThat(startersClient.getBuild(build.id(), API_KEY, TEST_WORKSPACE)).isEqualTo(build);

            clock.set(deadline.plusSeconds(1));
            var actualOverdueBuild = startersClient.getBuild(build.id(), API_KEY, TEST_WORKSPACE);

            assertThat(actualOverdueBuild).isEqualTo(build.toBuilder()
                    .status(EvaluationStarterBuildStatus.FAILED)
                    .failureReason("timed_out")
                    .build());

            var cases = List.of(loggedTraceCase(project));
            var actualReportedBuild = startersClient.reportBuild(build.id(), readyReport(cases, List.of()), API_KEY,
                    TEST_WORKSPACE);

            assertBuild(actualReportedBuild, build.toBuilder().status(EvaluationStarterBuildStatus.READY).build());
            assertProposal(actualReportedBuild, cases, List.of());
            assertThat(startersClient.getBuild(build.id(), API_KEY, TEST_WORKSPACE)).isEqualTo(actualReportedBuild);
        }
    }

    @Test
    void unknownIdsReturnNotFound() {
        UUID unknownId = ID_GENERATOR.generateId();

        try (var actualResponse = startersClient.callGetOffer(unknownId, API_KEY, TEST_WORKSPACE)) {
            assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_NOT_FOUND);
        }
        try (var actualResponse = startersClient.callDismiss(unknownId, API_KEY, TEST_WORKSPACE)) {
            assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_NOT_FOUND);
        }
        try (var actualResponse = startersClient.callStartBuild(
                starterBuild(unknownId, EvaluationStarter.GROUNDED), API_KEY, TEST_WORKSPACE)) {
            assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_NOT_FOUND);
        }
        try (var actualResponse = startersClient.callGetBuild(unknownId, API_KEY, TEST_WORKSPACE)) {
            assertError(actualResponse, HttpStatus.SC_NOT_FOUND,
                    "Evaluation starter build not found: '%s'".formatted(unknownId));
        }
        try (var actualResponse = startersClient.callCreateFromProposal(
                codeProposal(unknownId, EvaluationStarter.GROUNDED), API_KEY, TEST_WORKSPACE)) {
            assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_NOT_FOUND);
        }
    }

    @Nested
    @DisplayName("Toggles")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class Toggles {

        @Test
        void everyEndpointWhenStartersAreOffReturnsNotFound() {
            var project = createProject();
            var build = startersClient.startBuild(starterBuild(project.id(), EvaluationStarter.GROUNDED), API_KEY,
                    TEST_WORKSPACE);
            var report = EvaluationStarterBuildReport.builder().status(EvaluationStarterBuildStatus.TOO_FEW).build();

            serviceToggles.setEvaluationStartersEnabled(false);

            List<Supplier<jakarta.ws.rs.core.Response>> calls = List.of(
                    () -> startersClient.callGetOffer(project.id(), API_KEY, TEST_WORKSPACE),
                    () -> startersClient.callGetGuide(project.id(), EvaluationStarter.GROUNDED.getId(), API_KEY,
                            TEST_WORKSPACE),
                    () -> startersClient.callDismiss(project.id(), API_KEY, TEST_WORKSPACE),
                    () -> startersClient.callUndoDismissal(project.id(), API_KEY, TEST_WORKSPACE),
                    () -> startersClient.callCreateFromProposal(
                            codeProposal(project.id(), EvaluationStarter.GROUNDED), API_KEY, TEST_WORKSPACE),
                    () -> startersClient.callStartBuild(starterBuild(project.id(), EvaluationStarter.GROUNDED),
                            API_KEY, TEST_WORKSPACE),
                    () -> startersClient.callGetBuild(build.id(), API_KEY, TEST_WORKSPACE),
                    () -> startersClient.callReportBuild(build.id(), report, API_KEY, TEST_WORKSPACE));
            for (var call : calls) {
                try (var actualResponse = call.get()) {
                    assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_NOT_FOUND);
                }
            }
            assertThat(datasetsOf(project.id())).isEmpty();
        }

        @Test
        void getOfferWhenOllieIsOffStillOffersStarters() {
            var project = createProject();
            createTraces(project, MIN_TRACES);
            serviceToggles.setOllieEnabled(false);

            var actualOffer = startersClient.getOffer(project.id(), API_KEY, TEST_WORKSPACE);

            assertThat(actualOffer.state()).isEqualTo(EvaluationStarterOffer.State.STARTERS);
        }

        @Test
        void startBuildWhenOllieIsOffReturnsConflict() {
            var project = createProject();
            serviceToggles.setOllieEnabled(false);

            try (var actualResponse = startersClient.callStartBuild(
                    starterBuild(project.id(), EvaluationStarter.GROUNDED), API_KEY, TEST_WORKSPACE)) {
                assertError(actualResponse, HttpStatus.SC_CONFLICT,
                        "Builds are off on this deployment: pick the traces with the starter's guide, or write the cases from the code");
            }
        }

        @Test
        void createFromProposalWhenOllieIsOffStillCreatesFromCode() {
            var project = createProject();
            serviceToggles.setOllieEnabled(false);

            var actualBuild = startersClient.createFromProposal(
                    codeProposal(project.id(), EvaluationStarter.GROUNDED), API_KEY, TEST_WORKSPACE);

            assertThat(datasetsOf(project.id())).extracting(Dataset::id).containsExactly(actualBuild.datasetId());
        }
    }

    @Nested
    @DisplayName("Permissions")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class Permissions {

        @ParameterizedTest
        @EnumSource(value = WorkspaceUserPermission.class, names = {"PROJECT_DATA_VIEW", "DATASET_CREATE"})
        void everyClientEndpointWithoutEitherPermissionReturnsForbidden(WorkspaceUserPermission missing) {
            var apiKey = UUID.randomUUID().toString();
            var workspaceName = UUID.randomUUID().toString();
            AuthTestUtils.mockTargetWorkspaceDenyPermission(wireMock.server(), apiKey, workspaceName,
                    missing.getValue());
            var projectId = UUID.randomUUID();
            var buildId = UUID.randomUUID();

            List<Supplier<jakarta.ws.rs.core.Response>> calls = List.of(
                    () -> startersClient.callGetOffer(projectId, apiKey, workspaceName),
                    () -> startersClient.callGetGuide(projectId, EvaluationStarter.GROUNDED.getId(), apiKey,
                            workspaceName),
                    () -> startersClient.callDismiss(projectId, apiKey, workspaceName),
                    () -> startersClient.callUndoDismissal(projectId, apiKey, workspaceName),
                    () -> startersClient.callCreateFromProposal(
                            codeProposal(projectId, EvaluationStarter.GROUNDED), apiKey, workspaceName),
                    () -> startersClient.callStartBuild(starterBuild(projectId, EvaluationStarter.GROUNDED), apiKey,
                            workspaceName),
                    () -> startersClient.callGetBuild(buildId, apiKey, workspaceName));
            for (var call : calls) {
                try (var actualResponse = call.get()) {
                    assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_FORBIDDEN);
                }
            }
        }

        @Test
        void startingAndReadingABuildWhenTheCallerIsShownMaskedDataReturnsForbidden() {
            var project = createProject();
            var build = startersClient.startBuild(starterBuild(project.id(), EvaluationStarter.GROUNDED), API_KEY,
                    TEST_WORKSPACE);
            // A member of the same workspace who holds no original_data_view.
            var apiKey = UUID.randomUUID().toString();
            AuthTestUtils.mockTargetWorkspaceWithPermissions(wireMock.server(), apiKey, TEST_WORKSPACE, WORKSPACE_ID,
                    USER, List.of());

            List<Supplier<jakarta.ws.rs.core.Response>> calls = List.of(
                    () -> startersClient.callStartBuild(starterBuild(project.id(), EvaluationStarter.GROUNDED),
                            apiKey, TEST_WORKSPACE),
                    () -> startersClient.callGetBuild(build.id(), apiKey, TEST_WORKSPACE));
            for (var call : calls) {
                try (var actualResponse = call.get()) {
                    assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_FORBIDDEN);
                    assertThat(actualResponse.readEntity(String.class))
                            .contains(WorkspaceUserPermission.ORIGINAL_DATA_VIEW.getValue());
                }
            }
            // The offer holds counts only, so it is still theirs to read.
            assertThat(startersClient.getOffer(project.id(), apiKey, TEST_WORKSPACE).projectId())
                    .isEqualTo(project.id());
        }
    }

    @Nested
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    @DisplayName("Required permissions")
    class RequiredPermissionsTest {

        private String baseURI;
        private ClientSupport client;

        @BeforeAll
        void setUpAll(ClientSupport client) {
            this.baseURI = TestUtils.getBaseUrl(client);
            this.client = client;
        }

        static Stream<ProtectedEndpoint> protectedEndpoints() {
            var id = UUID.randomUUID();
            return Stream.of(
                    ProtectedEndpoint.post("/v1/internal/evaluation-starters/builds/" + id + "/report", DATASET_CREATE,
                            PROJECT_DATA_VIEW));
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
    }
}
