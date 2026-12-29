package com.comet.opik.api.resources.v1.priv;

import com.comet.opik.api.ManualEvaluationEntityType;
import com.comet.opik.api.ManualEvaluationRequest;
import com.comet.opik.api.Span;
import com.comet.opik.api.Trace;
import com.comet.opik.api.evaluators.AutomationRuleEvaluator;
import com.comet.opik.api.evaluators.AutomationRuleEvaluatorLlmAsJudge;
import com.comet.opik.api.evaluators.AutomationRuleEvaluatorSpanUserDefinedMetricPython;
import com.comet.opik.api.evaluators.AutomationRuleEvaluatorSpanUserDefinedMetricPython.SpanUserDefinedMetricPythonCode;
import com.comet.opik.api.evaluators.AutomationRuleEvaluatorTraceThreadUserDefinedMetricPython;
import com.comet.opik.api.evaluators.AutomationRuleEvaluatorUpdate;
import com.comet.opik.api.evaluators.AutomationRuleEvaluatorUpdateSpanUserDefinedMetricPython;
import com.comet.opik.api.evaluators.AutomationRuleEvaluatorUpdateTraceThreadUserDefinedMetricPython;
import com.comet.opik.api.evaluators.AutomationRuleEvaluatorUpdateUserDefinedMetricPython;
import com.comet.opik.api.evaluators.AutomationRuleEvaluatorUserDefinedMetricPython;
import com.comet.opik.api.evaluators.AutomationRuleEvaluatorUserDefinedMetricPython.UserDefinedMetricPythonCode;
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
import com.comet.opik.api.resources.utils.resources.AutomationRuleEvaluatorResourceClient;
import com.comet.opik.api.resources.utils.resources.ManualEvaluationResourceClient;
import com.comet.opik.api.resources.utils.resources.ProjectResourceClient;
import com.comet.opik.api.resources.utils.resources.SpanResourceClient;
import com.comet.opik.api.resources.utils.resources.TraceResourceClient;
import com.comet.opik.domain.evaluators.python.PythonEvaluatorResponse;
import com.comet.opik.domain.llm.LlmProviderFactory;
import com.comet.opik.extensions.DropwizardAppExtensionProvider;
import com.comet.opik.extensions.RegisterApp;
import com.comet.opik.infrastructure.llm.LlmModule;
import com.comet.opik.podam.PodamFactoryUtils;
import com.comet.opik.utils.JsonUtils;
import com.fasterxml.jackson.databind.JsonNode;
import com.google.inject.AbstractModule;
import com.redis.testcontainers.RedisContainer;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import org.apache.commons.lang3.RandomStringUtils;
import org.apache.http.HttpStatus;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.Mockito;
import org.testcontainers.clickhouse.ClickHouseContainer;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.lifecycle.Startables;
import org.testcontainers.mysql.MySQLContainer;
import ru.vyarus.dropwizard.guice.test.ClientSupport;
import ru.vyarus.dropwizard.guice.test.jupiter.ext.TestDropwizardAppExtension;
import uk.co.jemos.podam.api.PodamFactory;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;

import static com.comet.opik.api.resources.utils.ClickHouseContainerUtils.DATABASE_NAME;
import static com.comet.opik.infrastructure.auth.RequestContext.WORKSPACE_HEADER;
import static com.github.tomakehurst.wiremock.client.WireMock.containing;
import static com.github.tomakehurst.wiremock.client.WireMock.moreThanOrExactly;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

/**
 * Python evaluators limited to one user, with another user of the same workspace: only the allowed user may create
 * or edit a Python rule of any scope or sees the option, while LLM-as-judge rules stay open to both.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(DropwizardAppExtensionProvider.class)
@DisplayName("Automation Rule Evaluators: Python evaluator users")
class AutomationRuleEvaluatorsPythonUsersResourceTest {

    private static final String ALLOWED_USER = "user-" + RandomStringUtils.secure().nextAlphanumeric(20);
    private static final String ALLOWED_API_KEY = UUID.randomUUID().toString();
    private static final String OTHER_USER = "user-" + RandomStringUtils.secure().nextAlphanumeric(20);
    private static final String OTHER_API_KEY = UUID.randomUUID().toString();
    private static final String WORKSPACE_ID = UUID.randomUUID().toString();
    private static final String WORKSPACE_NAME = "workspace-" + RandomStringUtils.secure().nextAlphanumeric(20);
    private static final String PYTHON_BACKEND_PATH = "/pythonBackendMock/v1/private/evaluators/python";
    private static final String METRIC = "def score(input): return []";

    private final RedisContainer redis = RedisContainerUtils.newRedisContainer();
    private final MySQLContainer mysql = MySQLContainerUtils.newMySQLContainer();
    private final GenericContainer<?> zookeeper = ClickHouseContainerUtils.newZookeeperContainer();
    private final ClickHouseContainer clickhouse = ClickHouseContainerUtils.newClickHouseContainer(zookeeper);

    private final WireMockUtils.WireMockRuntime wireMock;

    @RegisterApp
    private final TestDropwizardAppExtension app;

    {
        Startables.deepStart(redis, mysql, clickhouse, zookeeper).join();
        wireMock = WireMockUtils.startWireMock();
        var databaseAnalyticsFactory = ClickHouseContainerUtils.newDatabaseAnalyticsFactory(clickhouse, DATABASE_NAME);

        MigrationUtils.runMysqlDbMigration(mysql);
        MigrationUtils.runClickhouseDbMigration(clickhouse);

        app = TestDropwizardAppExtensionUtils.newTestDropwizardAppExtension(
                TestDropwizardAppExtensionUtils.AppContextConfig.builder()
                        .jdbcUrl(mysql.getJdbcUrl())
                        .databaseAnalyticsFactory(databaseAnalyticsFactory)
                        .redisUrl(redis.getRedisURI())
                        .runtimeInfo(wireMock.runtimeInfo())
                        .disableModules(List.of(LlmModule.class))
                        .modules(List.of(new AbstractModule() {
                            @Override
                            public void configure() {
                                bind(LlmProviderFactory.class)
                                        .toInstance(Mockito.mock(LlmProviderFactory.class, Mockito.RETURNS_DEEP_STUBS));
                            }
                        }))
                        .customConfigs(List.of(
                                new CustomConfig("pythonEvaluator.url",
                                        wireMock.runtimeInfo().getHttpBaseUrl() + "/pythonBackendMock"),
                                new CustomConfig("serviceToggles.pythonEvaluatorEnabled", "true"),
                                new CustomConfig("serviceToggles.pythonEvaluatorUsers", ALLOWED_USER)))
                        .build());
    }

    private final PodamFactory factory = PodamFactoryUtils.newPodamFactory();

    private String baseURI;
    private ClientSupport client;
    private AutomationRuleEvaluatorResourceClient evaluatorsResourceClient;
    private ProjectResourceClient projectResourceClient;
    private TraceResourceClient traceResourceClient;
    private SpanResourceClient spanResourceClient;
    private ManualEvaluationResourceClient manualEvaluationResourceClient;

    @BeforeAll
    void setUpAll(ClientSupport client) {
        this.baseURI = TestUtils.getBaseUrl(client);
        this.client = client;
        ClientSupportUtils.config(client);
        AuthTestUtils.mockTargetWorkspace(wireMock.server(), ALLOWED_API_KEY, WORKSPACE_NAME, WORKSPACE_ID,
                ALLOWED_USER);
        AuthTestUtils.mockTargetWorkspace(wireMock.server(), OTHER_API_KEY, WORKSPACE_NAME, WORKSPACE_ID, OTHER_USER);
        this.evaluatorsResourceClient = new AutomationRuleEvaluatorResourceClient(client, baseURI);
        this.projectResourceClient = new ProjectResourceClient(client, baseURI, factory);
        this.traceResourceClient = new TraceResourceClient(client, baseURI);
        this.spanResourceClient = new SpanResourceClient(client, baseURI);
        this.manualEvaluationResourceClient = new ManualEvaluationResourceClient(client, baseURI);
    }

    Stream<AutomationRuleEvaluator<?, ?>> pythonEvaluators() {
        return Stream.of(
                factory.manufacturePojo(AutomationRuleEvaluatorUserDefinedMetricPython.class),
                factory.manufacturePojo(AutomationRuleEvaluatorTraceThreadUserDefinedMetricPython.class),
                factory.manufacturePojo(AutomationRuleEvaluatorSpanUserDefinedMetricPython.class));
    }

    @ParameterizedTest
    @MethodSource("pythonEvaluators")
    void createPythonEvaluatorWhenUserAllowedReturnsCreated(AutomationRuleEvaluator<?, ?> evaluator) {
        try (var response = evaluatorsResourceClient.callCreateEvaluator(evaluator, WORKSPACE_NAME,
                ALLOWED_API_KEY)) {
            assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_CREATED);
        }
    }

    @ParameterizedTest
    @MethodSource("pythonEvaluators")
    void createPythonEvaluatorWhenUserNotAllowedReturnsNotImplemented(AutomationRuleEvaluator<?, ?> evaluator) {
        try (var response = evaluatorsResourceClient.callCreateEvaluator(evaluator, WORKSPACE_NAME, OTHER_API_KEY)) {
            assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_NOT_IMPLEMENTED);
        }
    }

    @Test
    void createLlmAsJudgeEvaluatorWhenUserNotAllowedPythonReturnsCreated() {
        var evaluator = factory.manufacturePojo(AutomationRuleEvaluatorLlmAsJudge.class);

        try (var response = evaluatorsResourceClient.callCreateEvaluator(evaluator, WORKSPACE_NAME, OTHER_API_KEY)) {
            assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_CREATED);
        }
    }

    Stream<Arguments> pythonEvaluatorUpdates() {
        return Stream.of(
                arguments(factory.manufacturePojo(AutomationRuleEvaluatorUserDefinedMetricPython.class),
                        factory.manufacturePojo(AutomationRuleEvaluatorUpdateUserDefinedMetricPython.class)),
                arguments(factory.manufacturePojo(AutomationRuleEvaluatorTraceThreadUserDefinedMetricPython.class),
                        factory.manufacturePojo(AutomationRuleEvaluatorUpdateTraceThreadUserDefinedMetricPython.class)),
                arguments(factory.manufacturePojo(AutomationRuleEvaluatorSpanUserDefinedMetricPython.class),
                        factory.manufacturePojo(AutomationRuleEvaluatorUpdateSpanUserDefinedMetricPython.class)));
    }

    @ParameterizedTest
    @MethodSource("pythonEvaluatorUpdates")
    void updatePythonEvaluatorWhenUserNotAllowedReturnsNotImplementedAndKeepsTheRule(
            AutomationRuleEvaluator<?, ?> evaluator, AutomationRuleEvaluatorUpdate<?, ?> update) {
        var id = evaluatorsResourceClient.createEvaluator(evaluator, WORKSPACE_NAME, ALLOWED_API_KEY);
        var projectIds = evaluator.getProjectIds();
        var before = getEvaluatorJson(id);

        try (var response = evaluatorsResourceClient.callUpdateEvaluator(id, WORKSPACE_NAME,
                withProjectIds(update, projectIds), OTHER_API_KEY)) {
            assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_NOT_IMPLEMENTED);
        }
        assertThat(getEvaluatorJson(id)).isEqualTo(before);

        try (var response = evaluatorsResourceClient.callUpdateEvaluator(id, WORKSPACE_NAME,
                withProjectIds(update, projectIds), ALLOWED_API_KEY)) {
            assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_NO_CONTENT);
        }
    }

    private AutomationRuleEvaluatorUpdate<?, ?> withProjectIds(AutomationRuleEvaluatorUpdate<?, ?> update,
            Set<UUID> projectIds) {
        return switch (update) {
            case AutomationRuleEvaluatorUpdateUserDefinedMetricPython python ->
                python.toBuilder().projectIds(projectIds).build();
            case AutomationRuleEvaluatorUpdateTraceThreadUserDefinedMetricPython python ->
                python.toBuilder().projectIds(projectIds).build();
            case AutomationRuleEvaluatorUpdateSpanUserDefinedMetricPython python ->
                python.toBuilder().projectIds(projectIds).build();
            default -> throw new IllegalArgumentException("Not a Python evaluator update: " + update);
        };
    }

    private JsonNode getEvaluatorJson(UUID id) {
        try (var response = evaluatorsResourceClient.getEvaluator(id, null, WORKSPACE_NAME, ALLOWED_API_KEY,
                HttpStatus.SC_OK)) {
            return response.readEntity(JsonNode.class);
        }
    }

    @Test
    void manualTraceEvaluationRunsTheAllowedAuthorsRuleForAnotherUser() {
        var reference = RandomStringUtils.secure().nextAlphanumeric(36);
        stubPythonBackend(reference);
        var projectName = "project-" + RandomStringUtils.secure().nextAlphanumeric(20);
        var projectId = projectResourceClient.createProject(projectName, ALLOWED_API_KEY, WORKSPACE_NAME);
        var traceId = traceResourceClient.createTrace(factory.manufacturePojo(Trace.class).toBuilder()
                .projectName(projectName)
                .input(questionInput(reference))
                .feedbackScores(null)
                .usage(null)
                .build(), ALLOWED_API_KEY, WORKSPACE_NAME);
        var ruleId = evaluatorsResourceClient.createEvaluator(
                factory.manufacturePojo(AutomationRuleEvaluatorUserDefinedMetricPython.class).toBuilder()
                        .projectIds(Set.of(projectId))
                        .samplingRate(0f)
                        .enabled(true)
                        .filters(List.of())
                        .code(new UserDefinedMetricPythonCode(METRIC, Map.of("input", "input.question")))
                        .build(),
                WORKSPACE_NAME, ALLOWED_API_KEY);

        manualEvaluationResourceClient.evaluateTraces(projectId, ManualEvaluationRequest.builder()
                .projectId(projectId)
                .entityIds(List.of(traceId))
                .ruleIds(List.of(ruleId))
                .entityType(ManualEvaluationEntityType.TRACE)
                .build(), OTHER_API_KEY, WORKSPACE_NAME);

        awaitPythonBackendCall(reference);
    }

    @Test
    void manualSpanEvaluationRunsTheAllowedAuthorsRuleForAnotherUser() {
        var reference = RandomStringUtils.secure().nextAlphanumeric(36);
        stubPythonBackend(reference);
        var projectName = "project-" + RandomStringUtils.secure().nextAlphanumeric(20);
        var projectId = projectResourceClient.createProject(projectName, ALLOWED_API_KEY, WORKSPACE_NAME);
        var traceId = traceResourceClient.createTrace(factory.manufacturePojo(Trace.class).toBuilder()
                .projectName(projectName)
                .feedbackScores(null)
                .usage(null)
                .build(), ALLOWED_API_KEY, WORKSPACE_NAME);
        var spanId = spanResourceClient.createSpan(factory.manufacturePojo(Span.class).toBuilder()
                .projectName(projectName)
                .traceId(traceId)
                .input(questionInput(reference))
                .feedbackScores(null)
                .build(), ALLOWED_API_KEY, WORKSPACE_NAME);
        var ruleId = evaluatorsResourceClient.createEvaluator(
                factory.manufacturePojo(AutomationRuleEvaluatorSpanUserDefinedMetricPython.class).toBuilder()
                        .projectIds(Set.of(projectId))
                        .samplingRate(0f)
                        .enabled(true)
                        .filters(List.of())
                        .code(SpanUserDefinedMetricPythonCode.builder()
                                .metric(METRIC)
                                .arguments(Map.of("input", "input.question"))
                                .build())
                        .build(),
                WORKSPACE_NAME, ALLOWED_API_KEY);

        manualEvaluationResourceClient.evaluateSpans(projectId, ManualEvaluationRequest.builder()
                .projectId(projectId)
                .entityIds(List.of(spanId))
                .ruleIds(List.of(ruleId))
                .entityType(ManualEvaluationEntityType.SPAN)
                .build(), OTHER_API_KEY, WORKSPACE_NAME);

        awaitPythonBackendCall(reference);
    }

    private JsonNode questionInput(String reference) {
        return JsonUtils.getJsonNodeFromString("{\"question\":\"%s\"}".formatted(reference));
    }

    private void stubPythonBackend(String reference) {
        wireMock.server().stubFor(post(urlPathEqualTo(PYTHON_BACKEND_PATH))
                .withRequestBody(containing(reference))
                .willReturn(okJson(JsonUtils.writeValueAsString(
                        factory.manufacturePojo(PythonEvaluatorResponse.class)))));
    }

    // A queued message without the rule's last saver is dropped while users are listed, so the call never comes.
    private void awaitPythonBackendCall(String reference) {
        Awaitility.await().untilAsserted(() -> wireMock.server().verify(moreThanOrExactly(1),
                postRequestedFor(urlPathEqualTo(PYTHON_BACKEND_PATH)).withRequestBody(containing(reference))));
    }

    Stream<Map.Entry<String, Boolean>> togglesByApiKey() {
        return Stream.of(Map.entry(ALLOWED_API_KEY, true), Map.entry(OTHER_API_KEY, false));
    }

    @ParameterizedTest
    @MethodSource("togglesByApiKey")
    void getTogglesReportsPythonEvaluatorsForTheCaller(Map.Entry<String, Boolean> apiKeyAndExpected) {
        try (var response = client.target("%s/v1/private/toggles/".formatted(baseURI))
                .request(MediaType.APPLICATION_JSON_TYPE)
                .header(HttpHeaders.AUTHORIZATION, apiKeyAndExpected.getKey())
                .header(WORKSPACE_HEADER, WORKSPACE_NAME)
                .get()) {

            assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_OK);
            var toggles = response.readEntity(JsonNode.class);
            // The keys the frontend reads, and the user list it must never receive.
            var expected = apiKeyAndExpected.getValue();
            assertThat(Map.of(
                    "python_evaluator_enabled", toggles.get("python_evaluator_enabled").asBoolean(),
                    "trace_thread_python_evaluator_enabled",
                    toggles.get("trace_thread_python_evaluator_enabled").asBoolean(),
                    "span_user_defined_metric_python_enabled",
                    toggles.get("span_user_defined_metric_python_enabled").asBoolean()))
                    .isEqualTo(Map.of(
                            "python_evaluator_enabled", expected,
                            "trace_thread_python_evaluator_enabled", expected,
                            "span_user_defined_metric_python_enabled", expected));
            assertThat(toggles.has("python_evaluator_users")).isFalse();
        }
    }
}
