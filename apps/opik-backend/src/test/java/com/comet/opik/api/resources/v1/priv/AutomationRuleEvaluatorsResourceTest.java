package com.comet.opik.api.resources.v1.priv;

import com.comet.opik.TestConfigUtils;
import com.comet.opik.api.BatchDelete;
import com.comet.opik.api.DatasetItem;
import com.comet.opik.api.DatasetItemBatch;
import com.comet.opik.api.DatasetItemSource;
import com.comet.opik.api.EvaluatorItem;
import com.comet.opik.api.EvaluatorType;
import com.comet.opik.api.LlmProvider;
import com.comet.opik.api.ManualEvaluationEntityType;
import com.comet.opik.api.ManualEvaluationRequest;
import com.comet.opik.api.ProviderApiKey;
import com.comet.opik.api.ReactServiceErrorResponse;
import com.comet.opik.api.Source;
import com.comet.opik.api.Span;
import com.comet.opik.api.SpanBatchUpdate;
import com.comet.opik.api.SpanUpdate;
import com.comet.opik.api.TestSuiteMetadataKeys;
import com.comet.opik.api.Trace;
import com.comet.opik.api.TraceThread;
import com.comet.opik.api.evaluators.AutomationRuleEvaluator;
import com.comet.opik.api.evaluators.AutomationRuleEvaluatorLlmAsJudge;
import com.comet.opik.api.evaluators.AutomationRuleEvaluatorSpanLlmAsJudge;
import com.comet.opik.api.evaluators.AutomationRuleEvaluatorSpanUserDefinedMetricPython;
import com.comet.opik.api.evaluators.AutomationRuleEvaluatorTraceThreadLlmAsJudge;
import com.comet.opik.api.evaluators.AutomationRuleEvaluatorTraceThreadUserDefinedMetricPython;
import com.comet.opik.api.evaluators.AutomationRuleEvaluatorTraceThreadUserDefinedMetricPython.TraceThreadUserDefinedMetricPythonCode;
import com.comet.opik.api.evaluators.AutomationRuleEvaluatorType;
import com.comet.opik.api.evaluators.AutomationRuleEvaluatorUpdate;
import com.comet.opik.api.evaluators.AutomationRuleEvaluatorUpdateLlmAsJudge;
import com.comet.opik.api.evaluators.AutomationRuleEvaluatorUpdateSpanLlmAsJudge;
import com.comet.opik.api.evaluators.AutomationRuleEvaluatorUpdateSpanUserDefinedMetricPython;
import com.comet.opik.api.evaluators.AutomationRuleEvaluatorUpdateTraceThreadLlmAsJudge;
import com.comet.opik.api.evaluators.AutomationRuleEvaluatorUpdateTraceThreadUserDefinedMetricPython;
import com.comet.opik.api.evaluators.AutomationRuleEvaluatorUpdateUserDefinedMetricPython;
import com.comet.opik.api.evaluators.AutomationRuleEvaluatorUserDefinedMetricPython;
import com.comet.opik.api.evaluators.EvalTriggerScope;
import com.comet.opik.api.evaluators.LlmAsJudgeMessage;
import com.comet.opik.api.evaluators.LlmAsJudgeMessageContent;
import com.comet.opik.api.evaluators.LlmAsJudgeModelApi;
import com.comet.opik.api.evaluators.LlmAsJudgeModelParameters;
import com.comet.opik.api.evaluators.LlmAsJudgeOutputSchema;
import com.comet.opik.api.evaluators.LlmAsJudgeOutputSchemaType;
import com.comet.opik.api.evaluators.OnlineScoringStatus;
import com.comet.opik.api.evaluators.ProjectReference;
import com.comet.opik.api.filter.Operator;
import com.comet.opik.api.filter.SpanField;
import com.comet.opik.api.filter.SpanFilter;
import com.comet.opik.api.filter.TraceField;
import com.comet.opik.api.filter.TraceFilter;
import com.comet.opik.api.filter.TraceThreadField;
import com.comet.opik.api.filter.TraceThreadFilter;
import com.comet.opik.api.resources.utils.AuthTestUtils;
import com.comet.opik.api.resources.utils.ClickHouseContainerUtils;
import com.comet.opik.api.resources.utils.ClientSupportUtils;
import com.comet.opik.api.resources.utils.MigrationUtils;
import com.comet.opik.api.resources.utils.MySQLContainerUtils;
import com.comet.opik.api.resources.utils.RedisContainerUtils;
import com.comet.opik.api.resources.utils.TestDropwizardAppExtensionUtils;
import com.comet.opik.api.resources.utils.TestDropwizardAppExtensionUtils.AppContextConfig;
import com.comet.opik.api.resources.utils.TestUtils;
import com.comet.opik.api.resources.utils.WireMockUtils;
import com.comet.opik.api.resources.utils.resources.AutomationRuleEvaluatorResourceClient;
import com.comet.opik.api.resources.utils.resources.DatasetResourceClient;
import com.comet.opik.api.resources.utils.resources.LlmProviderApiKeyResourceClient;
import com.comet.opik.api.resources.utils.resources.ManualEvaluationResourceClient;
import com.comet.opik.api.resources.utils.resources.ProjectResourceClient;
import com.comet.opik.api.resources.utils.resources.SpanResourceClient;
import com.comet.opik.api.resources.utils.resources.TraceResourceClient;
import com.comet.opik.domain.SpanType;
import com.comet.opik.domain.evaluators.python.PythonEvaluatorRequest;
import com.comet.opik.domain.evaluators.python.PythonEvaluatorResponse;
import com.comet.opik.domain.evaluators.python.TraceThreadPythonEvaluatorRequest;
import com.comet.opik.domain.llm.LlmProviderFactory;
import com.comet.opik.domain.llm.structuredoutput.ToolCallingStrategy;
import com.comet.opik.extensions.DropwizardAppExtensionProvider;
import com.comet.opik.extensions.RegisterApp;
import com.comet.opik.infrastructure.auth.WorkspaceUserPermission;
import com.comet.opik.infrastructure.llm.LlmModule;
import com.comet.opik.podam.PodamFactoryUtils;
import com.comet.opik.utils.JsonUtils;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.NullNode;
import com.fasterxml.jackson.databind.node.TextNode;
import com.fasterxml.uuid.Generators;
import com.fasterxml.uuid.impl.TimeBasedEpochGenerator;
import com.github.tomakehurst.wiremock.client.WireMock;
import com.google.inject.AbstractModule;
import com.google.inject.Injector;
import com.redis.testcontainers.RedisContainer;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessageType;
import dev.langchain4j.exception.HttpException;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import io.dropwizard.jersey.errors.ErrorMessage;
import jakarta.ws.rs.core.MediaType;
import org.apache.commons.collections4.ListUtils;
import org.apache.commons.lang3.RandomStringUtils;
import org.apache.http.HttpHeaders;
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
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mockito;
import org.mockito.stubbing.Answer;
import org.testcontainers.clickhouse.ClickHouseContainer;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.lifecycle.Startables;
import org.testcontainers.mysql.MySQLContainer;
import ru.vyarus.dropwizard.guice.test.ClientSupport;
import ru.vyarus.dropwizard.guice.test.jupiter.ext.TestDropwizardAppExtension;
import ru.vyarus.guicey.jdbi3.tx.TransactionTemplate;
import uk.co.jemos.podam.api.PodamFactory;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static com.comet.opik.api.LogItem.LogLevel;
import static com.comet.opik.api.LogItem.LogPage;
import static com.comet.opik.api.evaluators.AutomationRuleEvaluatorSpanLlmAsJudge.SpanLlmAsJudgeCode;
import static com.comet.opik.api.resources.utils.AutomationRuleEvaluatorTestUtils.answerEveryJudgeCall;
import static com.comet.opik.api.resources.utils.AutomationRuleEvaluatorTestUtils.getPrimaryProjectId;
import static com.comet.opik.api.resources.utils.ClickHouseContainerUtils.DATABASE_NAME;
import static com.comet.opik.api.resources.utils.TestDropwizardAppExtensionUtils.CustomConfig;
import static com.comet.opik.api.resources.utils.TestHttpClientUtils.FAKE_API_KEY_MESSAGE;
import static com.comet.opik.api.resources.utils.TestHttpClientUtils.NO_API_KEY_RESPONSE;
import static com.comet.opik.api.resources.utils.TestHttpClientUtils.UNAUTHORIZED_RESPONSE;
import static com.comet.opik.infrastructure.auth.RequestContext.SESSION_COOKIE;
import static com.comet.opik.infrastructure.db.TransactionTemplateAsync.WRITE;
import static com.github.tomakehurst.wiremock.client.WireMock.containing;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.matching;
import static com.github.tomakehurst.wiremock.client.WireMock.matchingJsonPath;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;
import static org.junit.jupiter.params.provider.Arguments.arguments;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@DisplayName("Automation Rule Evaluators Resource Test")
@ExtendWith(DropwizardAppExtensionProvider.class)
class AutomationRuleEvaluatorsResourceTest {

    private static final String[] AUTOMATION_RULE_EVALUATOR_IGNORED_FIELDS = {
            "createdAt", "lastUpdatedAt", "projectId", "projectName", "projects", "projectIds"};

    private static final String MESSAGE_TO_TEST = "Summary: {{summary}}\\nInstruction: {{instruction}}\\n\\n";
    private static final String LLM_AS_A_JUDGE_EVALUATOR = """
            {
              "model": { "name": "gpt-4o", "temperature": 0.3 },
              "messages": [
                { "role": "USER", "content": "%s" },
                { "role": "SYSTEM", "content": "You're a helpful AI, be cordial." }
              ],
              "variables": {
                  "summary": "input.questions.question1",
                  "instruction": "output.output",
                  "nonUsed": "input.questions.question2",
                  "toFail1": "metadata.nonexistent.path"
              },
              "schema": [
                { "name": "Relevance",           "type": "INTEGER",   "description": "Relevance of the summary" },
                { "name": "Conciseness",         "type": "DOUBLE",    "description": "Conciseness of the summary" },
                { "name": "Technical Accuracy",  "type": "BOOLEAN",   "description": "Technical accuracy of the summary" }
              ]
            }
            """
            .formatted(MESSAGE_TO_TEST)
            .trim();

    private static final String USER_DEFINED_METRIC = """
            from typing import Any

            from opik.evaluation.metrics import base_metric, score_result


            class UserDefinedEquals(base_metric.BaseMetric):
                def __init__(
                    self,
                    name: str = "user_defined_equals_metric",
                ):
                    super().__init__(
                        name=name,
                        track=False,
                    )

                def score(
                    self, output: str, reference: str, **ignored_kwargs: Any
                ) -> score_result.ScoreResult:
                    value = 1.0 if output == reference else 0.0
                    return score_result.ScoreResult(value=value, name=self.name)
            """;

    private static final String TRACE_THREAD_USER_DEFINED_METRIC = """
            from typing import Union, List, Any

            from opik.evaluation.metrics import base_metric, score_result
            from opik.evaluation.metrics.types import Conversation

            class CustomConversationThreadMetric(base_metric.BaseMetric):
                ""Abstract base class for all conversation thread metrics.""

                def __init__(
                    self,
                    name: str = "custom_conversation_thread_metric",
                ):
                    super().__init__(
                        name=name,
                        track=False,
                    )

                # user -> input
                # assistant -> output
                def score(
                    self, conversation: Conversation, **ignored_kwargs: Any
                ) -> score_result.ScoreResult:
                    has_assistant = any(m["role"] == "assistant" for m in conversation)
                    value = 1.0 if has_assistant else 0.0
                    return score_result.ScoreResult(value=value, name=self.name)
            """;

    private static final String SUMMARY_STR = "What was the approach to experimenting with different data mixtures?";
    private static final String OUTPUT_STR = "The study employed a systematic approach to experiment with varying data mixtures by manipulating the proportions and sources of datasets used for model training.";
    private static final String INPUT = """
            {
                "questions": {
                    "question1": "%s",
                    "question2": "Whatever, we wont use it anyway"
                 },
                "pdf_url": "https://arxiv.org/pdf/2406.04744",
                "title": "CRAG -- Comprehensive RAG Benchmark"
            }
            """.formatted(SUMMARY_STR)
            .trim();

    private static final String OUTPUT = """
            {
                "output": "%s"
            }
            """.formatted(OUTPUT_STR)
            .trim();

    private static final String VALID_AI_MSG_TXT = "{\"Relevance\":{\"score\":5,\"reason\":\"The summary directly addresses the approach taken in the study by mentioning the systematic experimentation with varying data mixtures and the manipulation of proportions and sources.\"},"
            +
            "\"Conciseness\":{\"score\":4,\"reason\":\"The summary is mostly concise but could be slightly more streamlined by removing redundant phrases.\"},"
            +
            "\"Technical Accuracy\":{\"score\":0,\"reason\":\"The summary accurately describes the experimental approach involving data mixtures, proportions, and sources, reflecting the technical details of the study.\"}}";

    private static final String USER = "user-" + RandomStringUtils.secure().nextAlphanumeric(20);
    private static final String API_KEY = UUID.randomUUID().toString();
    private static final String WORKSPACE_ID = UUID.randomUUID().toString();
    private static final String WORKSPACE_NAME = "workspace-" + RandomStringUtils.secure().nextAlphanumeric(20);

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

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
                AppContextConfig.builder()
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
                                // On by default in config.yml
                                new CustomConfig("serviceToggles.spanLlmAsJudgeEnabled", "true")))
                        .build());
    }

    private final PodamFactory factory = PodamFactoryUtils.newPodamFactory();
    private final TimeBasedEpochGenerator generator = Generators.timeBasedEpochGenerator();

    private String baseURI;
    private ClientSupport client;
    private AutomationRuleEvaluatorResourceClient evaluatorsResourceClient;
    private TraceResourceClient traceResourceClient;
    private ProjectResourceClient projectResourceClient;
    private TransactionTemplate mySqlTemplate;

    @BeforeAll
    void setUpAll(ClientSupport client, Injector injector) {
        this.mySqlTemplate = injector.getInstance(TransactionTemplate.class);
        this.baseURI = TestUtils.getBaseUrl(client);
        this.client = client;
        ClientSupportUtils.config(client);
        AuthTestUtils.mockTargetWorkspace(wireMock.server(), API_KEY, WORKSPACE_NAME, WORKSPACE_ID, USER);
        this.evaluatorsResourceClient = new AutomationRuleEvaluatorResourceClient(this.client, baseURI);
        this.traceResourceClient = new TraceResourceClient(this.client, baseURI);
        this.projectResourceClient = new ProjectResourceClient(this.client, baseURI, factory);
    }

    @AfterAll
    void tearDownAll() {
        wireMock.server().stop();
    }

    @Nested
    @DisplayName("Api Key Authentication:")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class ApiKey {

        private static final String FAKE_API_KEY = "apiKey-" + UUID.randomUUID();

        Stream<Arguments> credentials() {
            return Stream.of(
                    arguments(FAKE_API_KEY, UNAUTHORIZED_RESPONSE),
                    arguments("", NO_API_KEY_RESPONSE));
        }

        @BeforeEach
        void setUp() {
            wireMock.server().stubFor(
                    post(urlPathEqualTo("/opik/auth"))
                            .withHeader(HttpHeaders.AUTHORIZATION, equalTo(FAKE_API_KEY))
                            .withRequestBody(matchingJsonPath("$.workspaceName", matching(".+")))
                            .willReturn(WireMock.unauthorized()
                                    .withHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON)
                                    .withJsonBody(JsonUtils.readTree(
                                            new ReactServiceErrorResponse(FAKE_API_KEY_MESSAGE,
                                                    HttpStatus.SC_UNAUTHORIZED)))));
        }

        @ParameterizedTest
        @MethodSource("credentials")
        void createWhenNotValidApiKey(String apiKey, ErrorMessage errorMessage) {
            var ruleEvaluator = factory.manufacturePojo(AutomationRuleEvaluatorLlmAsJudge.class);
            try (var actualResponse = evaluatorsResourceClient.createEvaluator(
                    ruleEvaluator, WORKSPACE_NAME, apiKey, HttpStatus.SC_UNAUTHORIZED)) {
                assertThat(actualResponse.readEntity(ErrorMessage.class)).isEqualTo(errorMessage);
            }
        }

        @ParameterizedTest
        @MethodSource("credentials")
        void getWhenNotValidApiKey(String apiKey, ErrorMessage errorMessage) {
            var projectId = generator.generate();
            try (var actualResponse = evaluatorsResourceClient.findEvaluator(
                    projectId, null, null, null, WORKSPACE_NAME, apiKey, HttpStatus.SC_UNAUTHORIZED)) {
                assertThat(actualResponse.readEntity(ErrorMessage.class)).isEqualTo(errorMessage);
            }
        }

        @ParameterizedTest
        @MethodSource("credentials")
        void updateWhenNotValidApiKey(String apiKey, ErrorMessage errorMessage) {
            var id = generator.generate();
            var updatedEvaluator = factory.manufacturePojo(AutomationRuleEvaluatorUpdateLlmAsJudge.class);
            try (var actualResponse = evaluatorsResourceClient.updateEvaluator(
                    id, WORKSPACE_NAME, updatedEvaluator, apiKey, HttpStatus.SC_UNAUTHORIZED)) {
                assertThat(actualResponse.readEntity(ErrorMessage.class)).isEqualTo(errorMessage);
            }
        }

        @ParameterizedTest
        @MethodSource("credentials")
        void deleteWhenNotValidApiKey(String apiKey, ErrorMessage errorMessage) {
            var projectId = generator.generate();
            var batchDelete = factory.manufacturePojo(BatchDelete.class);
            try (var actualResponse = evaluatorsResourceClient.delete(
                    projectId, WORKSPACE_NAME, apiKey, batchDelete, HttpStatus.SC_UNAUTHORIZED)) {
                assertThat(actualResponse.readEntity(ErrorMessage.class)).isEqualTo(errorMessage);
            }
        }

        @ParameterizedTest
        @MethodSource("credentials")
        void getLogsWhenNotValidApiKey(String apikey, ErrorMessage errorMessage) {
            var id = generator.generate();
            try (var actualResponse = evaluatorsResourceClient.getLogs(
                    id, WORKSPACE_NAME, apikey, HttpStatus.SC_UNAUTHORIZED)) {
                assertThat(actualResponse.readEntity(ErrorMessage.class)).isEqualTo(errorMessage);
            }
        }
    }

    @Nested
    @DisplayName("Session Token Authentication:")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class SessionTokenCookie {

        private static final String SESSION_TOKEN = "sessionToken-" + UUID.randomUUID();
        private static final String FAKE_SESSION_TOKEN = "sessionToken-" + UUID.randomUUID();

        Stream<Arguments> credentials() {
            return Stream.of(
                    arguments(SESSION_TOKEN, true, "OK_" + UUID.randomUUID()),
                    arguments(FAKE_SESSION_TOKEN, false, UUID.randomUUID().toString()));
        }

        @BeforeEach
        void setUp() {
            wireMock.server().stubFor(
                    post(urlPathEqualTo("/opik/auth-session"))
                            .withCookie(SESSION_COOKIE, equalTo(SESSION_TOKEN))
                            .withRequestBody(matchingJsonPath("$.workspaceName", matching("OK_.+")))
                            .willReturn(okJson(AuthTestUtils.newWorkspaceAuthResponse(USER, WORKSPACE_ID))));

            wireMock.server().stubFor(
                    post(urlPathEqualTo("/opik/auth-session"))
                            .withCookie(SESSION_COOKIE, equalTo(FAKE_SESSION_TOKEN))
                            .withRequestBody(matchingJsonPath("$.workspaceName", matching(".+")))
                            .willReturn(WireMock.unauthorized()
                                    .withHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON)
                                    .withJsonBody(JsonUtils.readTree(
                                            new ReactServiceErrorResponse(FAKE_API_KEY_MESSAGE,
                                                    HttpStatus.SC_UNAUTHORIZED)))));
        }

        @ParameterizedTest
        @MethodSource("credentials")
        @DisplayName("create evaluator definition: when api key is present, then return proper response")
        void createAutomationRuleEvaluator__whenSessionTokenIsPresent__thenReturnProperResponse(
                String sessionToken, boolean isAuthorized, String workspaceName) {
            var projectId = generator.generate();
            var ruleEvaluator = factory.manufacturePojo(AutomationRuleEvaluatorLlmAsJudge.class).toBuilder()
                    .triggerScope(EvalTriggerScope.PRODUCTION)
                    .projectIds(Set.of(projectId))
                    .build();
            try (var actualResponse = evaluatorsResourceClient.createEvaluatorWithSessionToken(
                    ruleEvaluator, sessionToken, workspaceName)) {

                if (isAuthorized) {
                    assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(201);
                    assertThat(actualResponse.hasEntity()).isFalse();
                } else {
                    assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_UNAUTHORIZED);
                    assertThat(actualResponse.readEntity(ErrorMessage.class)).isEqualTo(UNAUTHORIZED_RESPONSE);
                }
            }
        }

        @ParameterizedTest
        @MethodSource("credentials")
        @DisplayName("get evaluators by project id: when api key is present, then return proper response")
        void getProjectAutomationRuleEvaluators__whenSessionTokenIsPresent__thenReturnProperResponse(
                String sessionToken, boolean isAuthorized, String workspaceName) {
            var projectId = projectResourceClient.createProject(UUID.randomUUID().toString(), API_KEY,
                    WORKSPACE_NAME);
            int samplesToCreate = 15;
            var newWorkspaceName = "workspace-" + UUID.randomUUID();
            var newWorkspaceId = UUID.randomUUID().toString();
            wireMock.server().stubFor(
                    post(urlPathEqualTo("/opik/auth-session"))
                            .withCookie(SESSION_COOKIE, equalTo(sessionToken))
                            .withRequestBody(matchingJsonPath("$.workspaceName", equalTo(newWorkspaceName)))
                            .willReturn(okJson(AuthTestUtils.newWorkspaceAuthResponse(USER, newWorkspaceId))));

            IntStream.range(0, samplesToCreate).forEach(i -> {
                var evaluator = factory.manufacturePojo(AutomationRuleEvaluatorLlmAsJudge.class).toBuilder()
                        .triggerScope(EvalTriggerScope.PRODUCTION)
                        .projectIds(Set.of(projectId))
                        .build();
                evaluatorsResourceClient.createEvaluator(evaluator, WORKSPACE_NAME, API_KEY);
            });

            try (var actualResponse = evaluatorsResourceClient.findEvaluatorWithSessionToken(
                    projectId, samplesToCreate, sessionToken, workspaceName)) {
                if (isAuthorized) {
                    assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_OK);
                    assertThat(actualResponse.hasEntity()).isTrue();
                    var actualEntity = actualResponse
                            .readEntity(AutomationRuleEvaluator.AutomationRuleEvaluatorPage.class);
                    assertThat(actualEntity.content()).hasSize(samplesToCreate);
                    assertThat(actualEntity.total()).isEqualTo(samplesToCreate);
                } else {
                    assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_UNAUTHORIZED);
                    assertThat(actualResponse.readEntity(ErrorMessage.class)).isEqualTo(UNAUTHORIZED_RESPONSE);
                }
            }
        }

        @ParameterizedTest
        @MethodSource("credentials")
        @DisplayName("get evaluator by id: when api key is present, then return proper response")
        void getAutomationRuleEvaluatorById__whenSessionTokenIsPresent__thenReturnProperResponse(
                String sessionToken, boolean isAuthorized, String workspaceName) {
            var evaluator = factory.manufacturePojo(AutomationRuleEvaluatorLlmAsJudge.class);
            var id = evaluatorsResourceClient.createEvaluator(evaluator, WORKSPACE_NAME, API_KEY);

            try (var actualResponse = evaluatorsResourceClient.getEvaluatorWithSessionToken(id, null, sessionToken,
                    workspaceName)) {
                if (isAuthorized) {
                    assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_OK);
                    assertThat(actualResponse.hasEntity()).isTrue();
                    var ruleEvaluator = actualResponse.readEntity(AutomationRuleEvaluator.class);
                    assertThat(ruleEvaluator.getId()).isEqualTo(id);
                } else {
                    assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_UNAUTHORIZED);
                    assertThat(actualResponse.readEntity(ErrorMessage.class)).isEqualTo(UNAUTHORIZED_RESPONSE);
                }
            }
        }

        @ParameterizedTest
        @MethodSource("credentials")
        @DisplayName("update evaluator: when api key is present, then return proper response")
        void updateAutomationRuleEvaluator__whenSessionTokenIsPresent__thenReturnProperResponse(
                String sessionToken, boolean isAuthorized, String workspaceName) {
            var evaluator = factory.manufacturePojo(AutomationRuleEvaluatorLlmAsJudge.class);
            var id = evaluatorsResourceClient.createEvaluator(evaluator, WORKSPACE_NAME, API_KEY);

            // Extract project IDs with null-safe handling (support backward compatibility)
            Set<UUID> projectIds = Optional.ofNullable(evaluator.getProjects())
                    .map(projects -> projects.stream()
                            .map(ProjectReference::projectId)
                            .collect(Collectors.toSet()))
                    .orElseGet(() -> Optional.ofNullable(evaluator.getProjectId())
                            .map(Set::of)
                            .orElse(Set.of()));

            var updatedEvaluator = factory.manufacturePojo(AutomationRuleEvaluatorUpdateLlmAsJudge.class).toBuilder()
                    .triggerScope(EvalTriggerScope.PRODUCTION)
                    .projectIds(projectIds)
                    .build();
            try (var actualResponse = evaluatorsResourceClient.updateEvaluatorWithSessionToken(
                    id, updatedEvaluator, sessionToken, workspaceName)) {

                if (isAuthorized) {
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
        @DisplayName("delete evaluator by id: when api key is present, then return proper response")
        void deleteAutomationRuleEvaluator__whenSessionTokenIsPresent__thenReturnProperResponse(
                String sessionToken, boolean isAuthorized, String workspaceName) {
            var evaluator = factory.manufacturePojo(AutomationRuleEvaluatorLlmAsJudge.class);
            var id = evaluatorsResourceClient.createEvaluator(evaluator, WORKSPACE_NAME, API_KEY);

            var deleteMethod = BatchDelete.builder().ids(Collections.singleton(id)).build();
            try (var actualResponse = evaluatorsResourceClient.deleteWithSessionToken(null, deleteMethod, sessionToken,
                    workspaceName)) {

                if (isAuthorized) {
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
        @DisplayName("batch delete evaluators by id: when api key is present, then return proper response")
        void deleteProjectAutomationRuleEvaluators__whenSessionTokenIsPresent__thenReturnProperResponse(
                String sessionToken, boolean isAuthorized, String workspaceName) {
            var projectId = projectResourceClient.createProject(UUID.randomUUID().toString(), API_KEY,
                    WORKSPACE_NAME);
            var evaluator1 = factory.manufacturePojo(AutomationRuleEvaluatorLlmAsJudge.class).toBuilder()
                    .triggerScope(EvalTriggerScope.PRODUCTION)
                    .projectIds(Set.of(projectId))
                    .build();
            var evalId1 = evaluatorsResourceClient.createEvaluator(evaluator1, WORKSPACE_NAME, API_KEY);
            var evaluator2 = factory.manufacturePojo(AutomationRuleEvaluatorLlmAsJudge.class).toBuilder()
                    .triggerScope(EvalTriggerScope.PRODUCTION)
                    .projectIds(Set.of(projectId))
                    .build();
            var evalId2 = evaluatorsResourceClient.createEvaluator(evaluator2, WORKSPACE_NAME, API_KEY);
            var evaluator3 = factory.manufacturePojo(AutomationRuleEvaluatorLlmAsJudge.class).toBuilder()
                    .triggerScope(EvalTriggerScope.PRODUCTION)
                    .projectIds(Set.of(projectId))
                    .build();
            evaluatorsResourceClient.createEvaluator(evaluator3, WORKSPACE_NAME, API_KEY);

            var evalIds1and2 = Set.of(evalId1, evalId2);
            var deleteMethod = BatchDelete.builder().ids(evalIds1and2).build();
            try (var actualResponse = evaluatorsResourceClient.deleteWithSessionToken(
                    projectId, deleteMethod, sessionToken, workspaceName)) {

                if (isAuthorized) {
                    assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_NO_CONTENT);
                    assertThat(actualResponse.hasEntity()).isFalse();
                } else {
                    assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_UNAUTHORIZED);
                    assertThat(actualResponse.readEntity(ErrorMessage.class)).isEqualTo(UNAUTHORIZED_RESPONSE);
                }
            }
            // we shall see a single evaluators for the project now
            try (var actualResponse = evaluatorsResourceClient.findEvaluatorWithSessionToken(
                    projectId, null, sessionToken, workspaceName)) {
                if (isAuthorized) {
                    assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_OK);
                    assertThat(actualResponse.hasEntity()).isTrue();
                    var actualEntity = actualResponse
                            .readEntity(AutomationRuleEvaluator.AutomationRuleEvaluatorPage.class);
                    assertThat(actualEntity.content()).hasSize(1);
                    assertThat(actualEntity.total()).isEqualTo(1);

                } else {
                    assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_UNAUTHORIZED);
                    assertThat(actualResponse.readEntity(ErrorMessage.class)).isEqualTo(UNAUTHORIZED_RESPONSE);
                }
            }
        }

        @ParameterizedTest
        @MethodSource("credentials")
        @DisplayName("get logs per rule evaluators: when api key is present, then return proper response")
        void getLogsPerRuleEvaluators__whenSessionTokenIsPresent__thenReturnProperResponse(
                String sessionToken, boolean isAuthorized, String workspaceName, LlmProviderFactory llmProviderFactory)
                throws JsonProcessingException {
            var chatResponse = ChatResponse.builder().aiMessage(AiMessage.from(VALID_AI_MSG_TXT)).build();
            answerEveryJudgeCall(llmProviderFactory, invocationOnMock -> chatResponse);
            var projectName = "project-" + RandomStringUtils.secure().nextAlphanumeric(36);
            var projectId = projectResourceClient.createProject(projectName, API_KEY, WORKSPACE_NAME);
            var evaluator = factory.manufacturePojo(AutomationRuleEvaluatorLlmAsJudge.class).toBuilder()
                    .triggerScope(EvalTriggerScope.PRODUCTION)
                    .code(OBJECT_MAPPER.readValue(LLM_AS_A_JUDGE_EVALUATOR,
                            AutomationRuleEvaluatorLlmAsJudge.LlmAsJudgeCode.class))
                    .samplingRate(1f)
                    .filters(List.of())
                    .projectIds(Set.of(projectId))
                    .build();
            var id = evaluatorsResourceClient.createEvaluator(evaluator, WORKSPACE_NAME, API_KEY);

            var trace = factory.manufacturePojo(Trace.class).toBuilder()
                    .projectId(projectId)
                    .projectName(projectName) // Backend uses projectName, not projectId!
                    .source(null)
                    .threadId(null) // Must be null for trace-level evaluation
                    .input(OBJECT_MAPPER.readTree(INPUT))
                    .output(OBJECT_MAPPER.readTree(OUTPUT))
                    .build();
            traceResourceClient.createTrace(trace, API_KEY, WORKSPACE_NAME);

            Awaitility.await().untilAsserted(() -> {
                try (var actualResponse = evaluatorsResourceClient.getLogsWithSessionToken(
                        id, sessionToken, workspaceName)) {
                    if (isAuthorized) {
                        assertThat(actualResponse.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_OK);
                        assertThat(actualResponse.hasEntity()).isTrue();
                        var actualEntity = actualResponse.readEntity(LogPage.class);
                        assertTraceLogResponse(actualEntity, id, trace);
                    } else {
                        assertThat(actualResponse.getStatusInfo().getStatusCode())
                                .isEqualTo(HttpStatus.SC_UNAUTHORIZED);
                        assertThat(actualResponse.readEntity(ErrorMessage.class)).isEqualTo(UNAUTHORIZED_RESPONSE);
                    }
                }
            });
        }
    }

    @Nested
    @DisplayName("Required permissions")
    class RequiredPermissionsTest {

        @Test
        @DisplayName("Create evaluator returns 403 when permission is denied")
        void createEvaluatorReturnsForbiddenWhenPermissionDenied() {
            String apiKey = UUID.randomUUID().toString();
            String workspaceName = "test-workspace-" + UUID.randomUUID();

            AuthTestUtils.mockTargetWorkspaceDenyPermission(wireMock.server(), apiKey, workspaceName,
                    WorkspaceUserPermission.ONLINE_EVALUATION_RULE_UPDATE.getValue());

            try (var response = evaluatorsResourceClient.callCreateEvaluator(
                    factory.manufacturePojo(AutomationRuleEvaluatorLlmAsJudge.class), workspaceName, apiKey)) {
                assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_FORBIDDEN);
            }
        }

        @Test
        @DisplayName("Update evaluator returns 403 when permission is denied")
        void updateEvaluatorReturnsForbiddenWhenPermissionDenied() {
            String apiKey = UUID.randomUUID().toString();
            String workspaceName = "test-workspace-" + UUID.randomUUID();

            AuthTestUtils.mockTargetWorkspaceDenyPermission(wireMock.server(), apiKey, workspaceName,
                    WorkspaceUserPermission.ONLINE_EVALUATION_RULE_UPDATE.getValue());

            try (var response = evaluatorsResourceClient.callUpdateEvaluator(
                    UUID.randomUUID(), workspaceName,
                    factory.manufacturePojo(AutomationRuleEvaluatorUpdateLlmAsJudge.class), apiKey)) {
                assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_FORBIDDEN);
            }
        }

        @Test
        @DisplayName("Batch delete evaluators returns 403 when permission is denied")
        void deleteEvaluatorsReturnsForbiddenWhenPermissionDenied() {
            String apiKey = UUID.randomUUID().toString();
            String workspaceName = "test-workspace-" + UUID.randomUUID();

            AuthTestUtils.mockTargetWorkspaceDenyPermission(wireMock.server(), apiKey, workspaceName,
                    WorkspaceUserPermission.ONLINE_EVALUATION_RULE_UPDATE.getValue());

            var batchDelete = BatchDelete.builder().ids(Set.of(UUID.randomUUID())).build();

            try (var response = evaluatorsResourceClient.delete(
                    UUID.randomUUID(), workspaceName, apiKey, batchDelete, HttpStatus.SC_FORBIDDEN)) {
                assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_FORBIDDEN);
            }
        }
    }

    @Nested
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class CreateAndGetEvaluator {

        Stream<Arguments> createAndGet() {
            return Stream.of(
                    arguments(factory.manufacturePojo(AutomationRuleEvaluatorLlmAsJudge.class), true),
                    arguments(factory.manufacturePojo(AutomationRuleEvaluatorUserDefinedMetricPython.class), false),
                    arguments(factory.manufacturePojo(AutomationRuleEvaluatorTraceThreadLlmAsJudge.class), true),
                    arguments(factory.manufacturePojo(AutomationRuleEvaluatorTraceThreadUserDefinedMetricPython.class),
                            false),
                    arguments(factory.manufacturePojo(AutomationRuleEvaluatorSpanLlmAsJudge.class), true),
                    arguments(factory.manufacturePojo(AutomationRuleEvaluatorSpanUserDefinedMetricPython.class),
                            false));
        }

        @ParameterizedTest
        @MethodSource
        void createAndGet(AutomationRuleEvaluator<?, ?> automationRuleEvaluator, boolean withProjectId) {
            var id = evaluatorsResourceClient.createEvaluator(automationRuleEvaluator, WORKSPACE_NAME, API_KEY);
            // Set projectId (singular, legacy field) to alphabetically-first project for backward compatibility
            var primaryProjectId = getPrimaryProjectId(automationRuleEvaluator.getProjects());
            var expectedAutomationRuleEvaluator = automationRuleEvaluator.toBuilder()
                    .id(id)
                    .projectId(primaryProjectId)
                    .createdBy(USER)
                    .lastUpdatedBy(USER)
                    .build();

            try (var actualResponse = evaluatorsResourceClient.getEvaluator(
                    id,
                    withProjectId
                            ? getPrimaryProjectId(expectedAutomationRuleEvaluator.getProjects())
                            : null,
                    WORKSPACE_NAME,
                    API_KEY,
                    HttpStatus.SC_OK)) {

                var actualAutomationRuleEvaluator = actualResponse.readEntity(AutomationRuleEvaluator.class);
                assertThat(actualAutomationRuleEvaluator)
                        .usingRecursiveComparison()
                        .ignoringFields(AUTOMATION_RULE_EVALUATOR_IGNORED_FIELDS)
                        .isEqualTo(expectedAutomationRuleEvaluator);
                assertIgnoredFields(actualAutomationRuleEvaluator, expectedAutomationRuleEvaluator);
            }
        }

        /**
         * The 500 this guards against was a read-path defect, so it only shows at the boundary: the row
         * commits, then create's own read-back and every later list of the project fail together. A
         * mapper test cannot see that. The control rule is the point — one bad row used to take the
         * whole page down with it.
         */
        @ParameterizedTest
        @ValueSource(strings = {
                "[Source Text]\n<<<<< SOURCE_TEXT START >>>>>\n{{input}}",
                "[test]",
                "[]",
                "[null]",
                "[{}]",
                "[{\"foo\": \"bar\"}]",
                "[{\"type\": 42}]",
                "[{\"type\": \"text\", \"text\": \"Example\"}]\n\nNow evaluate {{input}}"})
        @DisplayName("create evaluator: a prompt that opens with '[' round-trips and does not break the project's list")
        void createEvaluator__whenPromptOpensWithABracket__thenRoundTripsAndListingStillWorks(String prompt) {
            var projectId = projectResourceClient.createProject(
                    "project-" + RandomStringUtils.secure().nextAlphanumeric(36), API_KEY, WORKSPACE_NAME);

            var control = factory.manufacturePojo(AutomationRuleEvaluatorLlmAsJudge.class).toBuilder()
                    .projectIds(Set.of(projectId))
                    .build();
            var controlId = evaluatorsResourceClient.createEvaluator(control, WORKSPACE_NAME, API_KEY);

            var evaluator = factory.manufacturePojo(AutomationRuleEvaluatorLlmAsJudge.class).toBuilder()
                    .projectIds(Set.of(projectId))
                    .code(bracketPromptCode(prompt))
                    .build();
            var id = evaluatorsResourceClient.createEvaluator(evaluator, WORKSPACE_NAME, API_KEY);

            try (var response = evaluatorsResourceClient.getEvaluator(
                    id, projectId, WORKSPACE_NAME, API_KEY, HttpStatus.SC_OK)) {
                var actual = (AutomationRuleEvaluatorLlmAsJudge) response.readEntity(AutomationRuleEvaluator.class);
                var message = actual.getCode().messages().getFirst();
                assertThat(message.content()).isEqualTo(prompt);
                assertThat(message.contentArray()).isNull();
            }

            // Both rows by id, and the prompt read back through the listing itself: the regression was the
            // listing mapping every row, so a size check alone would pass on two of anything.
            var page = evaluatorsResourceClient.findEvaluatorPage(
                    projectId, null, null, null, 1, 10, WORKSPACE_NAME, API_KEY);
            assertThat(page.content()).extracting(AutomationRuleEvaluator::getId)
                    .containsExactlyInAnyOrder(id, controlId);
            var listed = (AutomationRuleEvaluatorLlmAsJudge) page.content().stream()
                    .filter(rule -> id.equals(rule.getId()))
                    .findFirst()
                    .orElseThrow();
            assertThat(listed.getCode().messages().getFirst().content()).isEqualTo(prompt);
        }

        @Test
        @DisplayName("create evaluator: an empty content array reads back as text, since a message with no parts cannot render")
        void createEvaluator__whenContentArrayIsEmpty__thenItReadsBackAsText() {
            var projectId = projectResourceClient.createProject(
                    "project-" + RandomStringUtils.secure().nextAlphanumeric(36), API_KEY, WORKSPACE_NAME);

            var evaluator = factory.manufacturePojo(AutomationRuleEvaluatorLlmAsJudge.class).toBuilder()
                    .projectIds(Set.of(projectId))
                    .code(structuredCode(List.of()))
                    .build();
            var id = evaluatorsResourceClient.createEvaluator(evaluator, WORKSPACE_NAME, API_KEY);

            try (var response = evaluatorsResourceClient.getEvaluator(
                    id, projectId, WORKSPACE_NAME, API_KEY, HttpStatus.SC_OK)) {
                var actual = (AutomationRuleEvaluatorLlmAsJudge) response.readEntity(AutomationRuleEvaluator.class);
                var message = actual.getCode().messages().getFirst();
                // Sent as an array and returned as text. Pinned deliberately: preserving the empty array
                // would hand the renderer a message with no parts, which langchain4j rejects outright.
                assertThat(message.content()).isEqualTo("[]");
                assertThat(message.contentArray()).isNull();
            }
        }

        @Test
        @DisplayName("create evaluator: genuine content parts survive the round trip")
        void createEvaluator__whenContentIsStructured__thenItStaysStructured() {
            var projectId = projectResourceClient.createProject(
                    "project-" + RandomStringUtils.secure().nextAlphanumeric(36), API_KEY, WORKSPACE_NAME);

            var parts = List.of(
                    LlmAsJudgeMessageContent.builder().type("text").text("describe this").build(),
                    LlmAsJudgeMessageContent.builder().type("image_url")
                            .imageUrl(LlmAsJudgeMessageContent.ImageUrl.builder()
                                    .url("https://example.com/a.png").detail("high").build())
                            .build());
            var evaluator = factory.manufacturePojo(AutomationRuleEvaluatorLlmAsJudge.class).toBuilder()
                    .projectIds(Set.of(projectId))
                    .code(structuredCode(parts))
                    .build();
            var id = evaluatorsResourceClient.createEvaluator(evaluator, WORKSPACE_NAME, API_KEY);

            try (var response = evaluatorsResourceClient.getEvaluator(
                    id, projectId, WORKSPACE_NAME, API_KEY, HttpStatus.SC_OK)) {
                var actual = (AutomationRuleEvaluatorLlmAsJudge) response.readEntity(AutomationRuleEvaluator.class);
                var message = actual.getCode().messages().getFirst();
                assertThat(message.content()).isNull();
                assertThat(message.contentArray()).isEqualTo(parts);
            }
        }

        private AutomationRuleEvaluatorLlmAsJudge.LlmAsJudgeCode bracketPromptCode(String prompt) {
            return codeWithMessage(LlmAsJudgeMessage.builder()
                    .role(ChatMessageType.USER)
                    .content(prompt)
                    .build());
        }

        private AutomationRuleEvaluatorLlmAsJudge.LlmAsJudgeCode structuredCode(List<LlmAsJudgeMessageContent> parts) {
            return codeWithMessage(LlmAsJudgeMessage.builder()
                    .role(ChatMessageType.USER)
                    .contentArray(parts)
                    .build());
        }

        private AutomationRuleEvaluatorLlmAsJudge.LlmAsJudgeCode codeWithMessage(LlmAsJudgeMessage message) {
            return factory.manufacturePojo(AutomationRuleEvaluatorLlmAsJudge.class).getCode().toBuilder()
                    .messages(List.of(message))
                    .variables(Map.of())
                    .build();
        }

        @Test
        @DisplayName("create evaluator: when the model is a decisions model and the rule fits it, then create it")
        void createEvaluator__whenDecisionModelRuleIsValid__thenCreated() {
            var evaluator = factory.manufacturePojo(AutomationRuleEvaluatorLlmAsJudge.class);
            var jevEvaluator = evaluator.toBuilder().code(jevCode(LlmAsJudgeOutputSchemaType.BOOLEAN)).build();

            var id = evaluatorsResourceClient.createEvaluator(jevEvaluator, WORKSPACE_NAME, API_KEY);

            assertThat(id).isNotNull();
        }

        @Test
        @DisplayName("create and update evaluator: when a decisions model rule has a numeric score, then reject it")
        void createAndUpdateEvaluator__whenDecisionModelRuleHasNumericScore__thenBadRequest() {
            var evaluator = factory.manufacturePojo(AutomationRuleEvaluatorLlmAsJudge.class);
            var invalidEvaluator = evaluator.toBuilder()
                    .code(jevCode(LlmAsJudgeOutputSchemaType.INTEGER))
                    .build();

            try (var actualResponse = evaluatorsResourceClient.createEvaluator(
                    invalidEvaluator, WORKSPACE_NAME, API_KEY, HttpStatus.SC_BAD_REQUEST)) {
                assertThat(actualResponse.readEntity(ErrorMessage.class).getMessage())
                        .contains("Decisions models only support Boolean scores");
            }

            var id = evaluatorsResourceClient.createEvaluator(evaluator, WORKSPACE_NAME, API_KEY);
            var invalidUpdate = factory.manufacturePojo(AutomationRuleEvaluatorUpdateLlmAsJudge.class).toBuilder()
                    .code(jevCode(LlmAsJudgeOutputSchemaType.INTEGER))
                    .build();
            try (var actualResponse = evaluatorsResourceClient.updateEvaluator(
                    id, WORKSPACE_NAME, invalidUpdate, API_KEY, HttpStatus.SC_BAD_REQUEST)) {
                assertThat(actualResponse.readEntity(ErrorMessage.class).getMessage())
                        .contains("Decisions models only support Boolean scores");
            }
        }

        @Test
        @DisplayName("create evaluator: when a gpt-6-luna rule asks for the Decisions API, then the api round-trips")
        void createEvaluator__whenGpt6LunaRuleAsksForTheDecisionsApi__thenApiRoundTrips() {
            var projectId = projectResourceClient.createProject(
                    "project-" + RandomStringUtils.secure().nextAlphanumeric(36), API_KEY, WORKSPACE_NAME);
            var lunaModel = LlmAsJudgeModelParameters.builder()
                    .name("gpt-6-luna")
                    .api(LlmAsJudgeModelApi.DECISIONS)
                    .build();
            var evaluator = factory.manufacturePojo(AutomationRuleEvaluatorLlmAsJudge.class).toBuilder()
                    .projectIds(Set.of(projectId))
                    .code(jevCode(LlmAsJudgeOutputSchemaType.BOOLEAN).toBuilder().model(lunaModel).build())
                    .build();

            var id = evaluatorsResourceClient.createEvaluator(evaluator, WORKSPACE_NAME, API_KEY);

            try (var response = evaluatorsResourceClient.getEvaluator(
                    id, projectId, WORKSPACE_NAME, API_KEY, HttpStatus.SC_OK)) {
                var actual = (AutomationRuleEvaluatorLlmAsJudge) response.readEntity(AutomationRuleEvaluator.class);
                assertThat(actual.getCode().model().name()).isEqualTo(lunaModel.name());
                assertThat(actual.getCode().model().api()).isEqualTo(LlmAsJudgeModelApi.DECISIONS);
            }
        }

        @Test
        @DisplayName("create evaluator: when a rule asks for the Decisions API on a model without one, then reject it")
        void createEvaluator__whenDecisionsApiOnAModelWithoutOne__thenBadRequest() {
            var evaluator = factory.manufacturePojo(AutomationRuleEvaluatorLlmAsJudge.class);
            var invalidEvaluator = evaluator.toBuilder()
                    .code(evaluator.getCode().toBuilder()
                            .model(evaluator.getCode().model().toBuilder()
                                    .name("gpt-4o")
                                    .api(LlmAsJudgeModelApi.DECISIONS)
                                    .build())
                            .build())
                    .build();

            try (var actualResponse = evaluatorsResourceClient.createEvaluator(
                    invalidEvaluator, WORKSPACE_NAME, API_KEY, HttpStatus.SC_BAD_REQUEST)) {
                assertThat(actualResponse.readEntity(ErrorMessage.class).getMessage())
                        .contains("Model 'gpt-4o' has no Decisions API");
            }
        }

        @ParameterizedTest
        @EnumSource(value = Operator.class, names = {"IS_EMPTY", "IS_NOT_EMPTY"})
        @DisplayName("create and update evaluator: when a span rule filters on trace existence, then reject it")
        void createAndUpdateEvaluator__whenSpanRuleFiltersOnTrace__thenBadRequest(Operator operator) {
            var projectId = projectResourceClient.createProject(
                    "project-" + RandomStringUtils.secure().nextAlphanumeric(36), API_KEY, WORKSPACE_NAME);
            var traceFilters = List.of(SpanFilter.builder()
                    .field(SpanField.TRACE)
                    .operator(operator)
                    .value("")
                    .build());
            var expectedError = new ErrorMessage(HttpStatus.SC_BAD_REQUEST,
                    "Filter is not supported on automation rules, field 'trace'");

            var invalidEvaluator = factory.manufacturePojo(AutomationRuleEvaluatorSpanLlmAsJudge.class).toBuilder()
                    .projectIds(Set.of(projectId))
                    .filters(traceFilters)
                    .build();
            try (var actualResponse = evaluatorsResourceClient.createEvaluator(
                    invalidEvaluator, WORKSPACE_NAME, API_KEY, HttpStatus.SC_BAD_REQUEST)) {
                assertThat(actualResponse.readEntity(ErrorMessage.class)).isEqualTo(expectedError);
            }

            var evaluator = factory.manufacturePojo(AutomationRuleEvaluatorSpanLlmAsJudge.class).toBuilder()
                    .projectIds(Set.of(projectId))
                    .build();
            var id = evaluatorsResourceClient.createEvaluator(evaluator, WORKSPACE_NAME, API_KEY);
            var invalidUpdate = factory.manufacturePojo(AutomationRuleEvaluatorUpdateSpanLlmAsJudge.class).toBuilder()
                    .projectIds(Set.of(projectId))
                    .filters(traceFilters)
                    .build();
            try (var actualResponse = evaluatorsResourceClient.updateEvaluator(
                    id, WORKSPACE_NAME, invalidUpdate, API_KEY, HttpStatus.SC_BAD_REQUEST)) {
                assertThat(actualResponse.readEntity(ErrorMessage.class)).isEqualTo(expectedError);
            }
        }

        @Test
        @DisplayName("create and update evaluator: when the workspace's OpenRouter region doesn't serve Jev, then reject an enabled Jev rule")
        void createAndUpdateEvaluator__whenOpenRouterRegionDoesNotServeJev__thenBadRequestUnlessDisabled() {
            var apiKey = UUID.randomUUID().toString();
            var workspaceName = "workspace-" + RandomStringUtils.secure().nextAlphanumeric(20);
            AuthTestUtils.mockTargetWorkspace(wireMock.server(), apiKey, workspaceName, UUID.randomUUID().toString(),
                    USER);
            new LlmProviderApiKeyResourceClient(client).createProviderApiKey(ProviderApiKey.builder()
                    .provider(LlmProvider.OPEN_ROUTER)
                    .apiKey(UUID.randomUUID().toString())
                    .baseUrl("https://eu.openrouter.ai/api/v1")
                    .build(), apiKey, workspaceName, HttpStatus.SC_CREATED);
            var jevEvaluator = factory.manufacturePojo(AutomationRuleEvaluatorLlmAsJudge.class).toBuilder()
                    .code(jevCode(LlmAsJudgeOutputSchemaType.BOOLEAN))
                    .enabled(true)
                    .build();

            try (var actualResponse = evaluatorsResourceClient.createEvaluator(
                    jevEvaluator, workspaceName, apiKey, HttpStatus.SC_BAD_REQUEST)) {
                assertThat(actualResponse.readEntity(ErrorMessage.class).getMessage())
                        .isEqualTo("TypeSafe Jev is not available in OpenRouter's EU region (OpenRouter serves it"
                                + " only on openrouter.ai), so this rule needs another model");
            }

            var id = evaluatorsResourceClient.createEvaluator(
                    jevEvaluator.toBuilder().enabled(false).build(), workspaceName, apiKey);
            var enablingUpdate = factory.manufacturePojo(AutomationRuleEvaluatorUpdateLlmAsJudge.class).toBuilder()
                    .code(jevCode(LlmAsJudgeOutputSchemaType.BOOLEAN))
                    .enabled(true)
                    .build();
            try (var actualResponse = evaluatorsResourceClient.updateEvaluator(
                    id, workspaceName, enablingUpdate, apiKey, HttpStatus.SC_BAD_REQUEST)) {
                assertThat(actualResponse.readEntity(ErrorMessage.class).getMessage())
                        .contains("OpenRouter's EU region");
            }
        }

        private AutomationRuleEvaluatorLlmAsJudge.LlmAsJudgeCode jevCode(LlmAsJudgeOutputSchemaType scoreType) {
            return AutomationRuleEvaluatorLlmAsJudge.LlmAsJudgeCode.builder()
                    .model(LlmAsJudgeModelParameters.builder().name("~typesafe/jev-latest").build())
                    .messages(List.of(LlmAsJudgeMessage.builder()
                            .role(ChatMessageType.USER)
                            .content("Question: {{question}}\nAnswer: {{answer}}")
                            .build()))
                    .variables(Map.of("question", "input.question", "answer", "output.answer"))
                    .schema(List.of(LlmAsJudgeOutputSchema.builder()
                            .name("answer_relevant")
                            .type(scoreType)
                            .description("Does the answer respond to the question?")
                            .build()))
                    .build();
        }

        @ParameterizedTest
        @ValueSource(strings = {"0", "-0.5"})
        @DisplayName("create evaluator: when max_cost_usd is not positive, then reject at the API boundary")
        void createEvaluator__whenMaxCostUsdIsNotPositive__thenReturnUnprocessableEntity(String maxCostUsd) {
            var evaluator = factory.manufacturePojo(AutomationRuleEvaluatorLlmAsJudge.class);
            var invalidCode = evaluator.getCode().toBuilder()
                    .maxCostUsd(new BigDecimal(maxCostUsd))
                    .build();
            var invalidEvaluator = evaluator.toBuilder().code(invalidCode).build();

            try (var actualResponse = evaluatorsResourceClient.createEvaluator(
                    invalidEvaluator, WORKSPACE_NAME, API_KEY, HttpStatus.SC_UNPROCESSABLE_ENTITY)) {
                var errorMessage = actualResponse.readEntity(com.comet.opik.api.error.ErrorMessage.class);
                assertThat(errorMessage.errors())
                        .anyMatch(error -> error.toLowerCase().contains("cost")
                                && error.contains("must be greater than 0"));
            }
        }
    }

    @Nested
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    @DisplayName("Duplicate name handling")
    class DuplicateNameHandling {

        // ---------------------------------------------------------------------------------------------
        // Primitives. Every helper below delegates to these two, so there is a single place that creates a
        // rule and a single place that reads one back.
        // ---------------------------------------------------------------------------------------------

        private UUID createRule(AutomationRuleEvaluator<?, ?> evaluator) {
            return evaluatorsResourceClient.createEvaluator(evaluator, WORKSPACE_NAME, API_KEY);
        }

        private String getName(UUID id, UUID projectId) {
            try (var response = evaluatorsResourceClient.getEvaluator(id, projectId, WORKSPACE_NAME, API_KEY,
                    HttpStatus.SC_OK)) {
                return response.readEntity(AutomationRuleEvaluator.class).getName();
            }
        }

        /** An LLM-as-judge rule with the given name and project scope, otherwise randomly populated. */
        private AutomationRuleEvaluatorLlmAsJudge llmRule(String name, Set<UUID> projectIds) {
            return factory.manufacturePojo(AutomationRuleEvaluatorLlmAsJudge.class).toBuilder()
                    .name(name)
                    .projectIds(projectIds)
                    .build();
        }

        private UUID createLlmRule(String name, Set<UUID> projectIds) {
            return createRule(llmRule(name, projectIds));
        }

        private UUID createLlmRule(String name, UUID projectId) {
            return createLlmRule(name, Set.of(projectId));
        }

        /** Creates an LLM-as-judge rule and returns the name it was actually stored under. */
        private String createRuleAndGetName(String name, Set<UUID> projectIds, UUID readProjectId) {
            return getName(createLlmRule(name, projectIds), readProjectId);
        }

        private String createRuleAndGetName(String name, UUID projectId) {
            return createRuleAndGetName(name, Set.of(projectId), projectId);
        }

        private AutomationRuleEvaluatorUpdateLlmAsJudge llmRuleUpdate(String name, Set<UUID> projectIds) {
            return factory.manufacturePojo(AutomationRuleEvaluatorUpdateLlmAsJudge.class).toBuilder()
                    .name(name)
                    .projectIds(projectIds)
                    .build();
        }

        private void updateRule(UUID id, String newName, Set<UUID> projectIds) {
            try (var response = evaluatorsResourceClient.callUpdateEvaluator(id, WORKSPACE_NAME,
                    llmRuleUpdate(newName, projectIds), API_KEY)) {
                assertThat(response.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_NO_CONTENT);
            }
        }

        private void renameRule(UUID id, String newName, UUID projectId) {
            updateRule(id, newName, Set.of(projectId));
        }

        private UUID createProject() {
            return projectResourceClient.createProject(UUID.randomUUID().toString(), API_KEY, WORKSPACE_NAME);
        }

        @Test
        @DisplayName("when a rule name already exists in the same project, then auto-append a numeric suffix")
        void whenNameCollidesInSameProject__thenSuffixIsAppended() {
            var projectId = createProject();
            var name = "Hallucination " + UUID.randomUUID();

            assertThat(createRuleAndGetName(name, projectId)).isEqualTo(name);
            assertThat(createRuleAndGetName(name, projectId)).isEqualTo(name + "-1");
            assertThat(createRuleAndGetName(name, projectId)).isEqualTo(name + "-2");
        }

        @Test
        @DisplayName("when the same rule name is used in different projects, then no suffix is appended")
        void whenNameCollidesInDifferentProject__thenNoSuffix() {
            var projectId1 = createProject();
            var projectId2 = createProject();
            var name = "Relevance " + UUID.randomUUID();

            assertThat(createRuleAndGetName(name, projectId1)).isEqualTo(name);
            assertThat(createRuleAndGetName(name, projectId2)).isEqualTo(name);
        }

        @Test
        @DisplayName("when a multi-project rule shares a project with an existing same-named rule, then suffix")
        void whenNameCollidesViaSharedProject__thenSuffixIsAppended() {
            var p1 = createProject();
            var p2 = createProject();
            var p3 = createProject();
            var name = "Coherence " + UUID.randomUUID();

            // Rule on {p1, p2}
            assertThat(createRuleAndGetName(name, Set.of(p1, p2), p1)).isEqualTo(name);
            // Rule on {p2, p3} collides through the shared project p2
            assertThat(createRuleAndGetName(name, Set.of(p2, p3), p3)).isEqualTo(name + "-1");
            // Rule on {p3} only: the base name is still free on p3 (only "name-1" lives there), so no suffix
            assertThat(createRuleAndGetName(name, Set.of(p3), p3)).isEqualTo(name);
        }

        @Test
        @DisplayName("collision is detected across different evaluator types in the same project")
        void whenNameCollidesAcrossTypes__thenSuffixIsAppended() {
            var projectId = createProject();
            var name = "Toxicity " + UUID.randomUUID();

            createLlmRule(name, projectId);

            // A different evaluator type with the same name still collides: the scope is the project, not
            // the type, so this one goes through createRule directly rather than the LLM-judge helper.
            var spanJudge = factory.manufacturePojo(AutomationRuleEvaluatorSpanLlmAsJudge.class).toBuilder()
                    .name(name)
                    .projectIds(Set.of(projectId))
                    .build();
            assertThat(getName(createRule(spanJudge), projectId)).isEqualTo(name + "-1");
        }

        @Test
        @DisplayName("when a rule is renamed to a name that already exists in the project, then suffix (self excluded)")
        void whenRenamedToExistingName__thenSuffixIsAppended() {
            var projectId = createProject();
            var nameA = "Bias " + UUID.randomUUID();
            var nameB = "Drift " + UUID.randomUUID();

            createLlmRule(nameA, projectId);
            var idB = createLlmRule(nameB, projectId);

            // Rename B to A's name: collides with A -> suffixed
            renameRule(idB, nameA, projectId);
            assertThat(getName(idB, projectId)).isEqualTo(nameA + "-1");

            // Rename B to its own current name: self is excluded, so no spurious suffix
            renameRule(idB, nameA + "-1", projectId);
            assertThat(getName(idB, projectId)).isEqualTo(nameA + "-1");
        }

        @Test
        @DisplayName("a non-name edit does not rename the rule even if the name now collides in the scope")
        void whenNonNameEditIntroducesCollision__thenNameIsUnchanged() {
            var p1 = createProject();
            var p2 = createProject();
            var name = "Grounding " + UUID.randomUUID();

            createLlmRule(name, p1); // rule A: name in p1
            var idB = createLlmRule(name, p2); // rule B: same name but in p2 -> stays un-suffixed
            assertThat(getName(idB, p2)).isEqualTo(name);

            // Non-name edit: attach B to p1 as well (name unchanged). B now shares p1 with A, but because the
            // name did not change it must NOT be renamed to name-1.
            updateRule(idB, name, Set.of(p1, p2));
            assertThat(getName(idB, p1)).isEqualTo(name);
        }

        @ParameterizedTest
        @ValueSource(strings = {"metric_score", "cost 50%", "path\\to\\rule", "urgent!", "100!%_real"})
        @DisplayName("collision is detected for names containing LIKE metacharacters (prefix is escaped)")
        void whenNameHasLikeMetacharacters__thenSuffixIsAppended(String name) {
            var projectId = createProject();
            var uniqueName = name + " " + UUID.randomUUID();

            assertThat(createRuleAndGetName(uniqueName, projectId)).isEqualTo(uniqueName);
            assertThat(createRuleAndGetName(uniqueName, projectId)).isEqualTo(uniqueName + "-1");
        }

        @Test
        @DisplayName("updating a non-existent rule returns 404 (name lookup tolerates the missing row)")
        void whenUpdatingNonExistentRule__thenNotFound() {
            var projectId = createProject();
            var update = factory.manufacturePojo(AutomationRuleEvaluatorUpdateLlmAsJudge.class).toBuilder()
                    .name("Ghost " + UUID.randomUUID())
                    .projectIds(Set.of(projectId))
                    .build();
            try (var response = evaluatorsResourceClient.callUpdateEvaluator(UUID.randomUUID(), WORKSPACE_NAME, update,
                    API_KEY)) {
                assertThat(response.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_NOT_FOUND);
            }
        }

        @Test
        @DisplayName("create evaluator: when the name exceeds the column length, then reject at the API boundary")
        void createEvaluator__whenNameExceedsColumnLength__thenReturnUnprocessableEntity() {
            var projectId = createProject();
            var evaluator = factory.manufacturePojo(AutomationRuleEvaluatorLlmAsJudge.class).toBuilder()
                    .name("a".repeat(151))
                    .projectIds(Set.of(projectId))
                    .build();

            try (var response = evaluatorsResourceClient.createEvaluator(
                    evaluator, WORKSPACE_NAME, API_KEY, HttpStatus.SC_UNPROCESSABLE_ENTITY)) {
                var errorMessage = response.readEntity(com.comet.opik.api.error.ErrorMessage.class);
                assertThat(errorMessage.errors())
                        .anyMatch(error -> error.contains("cannot exceed 150 characters"));
            }
        }

        @Test
        @DisplayName("update evaluator: when the name exceeds the column length, then reject at the API boundary")
        void updateEvaluator__whenNameExceedsColumnLength__thenReturnUnprocessableEntity() {
            var projectId = createProject();
            var id = createLlmRule("Rename me " + UUID.randomUUID(), projectId);

            var update = factory.manufacturePojo(AutomationRuleEvaluatorUpdateLlmAsJudge.class).toBuilder()
                    .name("a".repeat(151))
                    .projectIds(Set.of(projectId))
                    .build();

            try (var response = evaluatorsResourceClient.callUpdateEvaluator(id, WORKSPACE_NAME, update, API_KEY)) {
                assertThat(response.getStatusInfo().getStatusCode())
                        .isEqualTo(HttpStatus.SC_UNPROCESSABLE_ENTITY);
                assertThat(response.readEntity(com.comet.opik.api.error.ErrorMessage.class).errors())
                        .anyMatch(error -> error.contains("cannot exceed 150 characters"));
            }
        }

        @ParameterizedTest
        @ValueSource(floats = {-0.1f, 1.1f})
        @DisplayName("create evaluator: when the sampling rate is outside [0,1], then reject at the API boundary")
        void createEvaluator__whenSamplingRateOutOfRange__thenReturnUnprocessableEntity(float samplingRate) {
            var projectId = createProject();
            var evaluator = factory.manufacturePojo(AutomationRuleEvaluatorLlmAsJudge.class).toBuilder()
                    .samplingRate(samplingRate)
                    .projectIds(Set.of(projectId))
                    .build();

            try (var response = evaluatorsResourceClient.createEvaluator(
                    evaluator, WORKSPACE_NAME, API_KEY, HttpStatus.SC_UNPROCESSABLE_ENTITY)) {
                assertThat(response.readEntity(com.comet.opik.api.error.ErrorMessage.class).errors())
                        .anyMatch(error -> error.contains("samplingRate"));
            }
        }

        @ParameterizedTest
        @ValueSource(floats = {0f, 1f})
        @DisplayName("create evaluator: the inclusive sampling rate bounds are accepted")
        void createEvaluator__whenSamplingRateOnBounds__thenSucceed(float samplingRate) {
            var projectId = createProject();
            var evaluator = factory.manufacturePojo(AutomationRuleEvaluatorLlmAsJudge.class).toBuilder()
                    .samplingRate(samplingRate)
                    .projectIds(Set.of(projectId))
                    .build();

            assertThat(evaluatorsResourceClient.createEvaluator(evaluator, WORKSPACE_NAME, API_KEY)).isNotNull();
        }

        @ParameterizedTest
        @ValueSource(floats = {-0.1f, 1.1f})
        @DisplayName("update evaluator: when the sampling rate is outside [0,1], then reject at the API boundary")
        void updateEvaluator__whenSamplingRateOutOfRange__thenReturnUnprocessableEntity(float samplingRate) {
            var projectId = createProject();
            var id = createLlmRule("Resample me " + UUID.randomUUID(), projectId);

            var update = factory.manufacturePojo(AutomationRuleEvaluatorUpdateLlmAsJudge.class).toBuilder()
                    .samplingRate(samplingRate)
                    .projectIds(Set.of(projectId))
                    .build();

            try (var response = evaluatorsResourceClient.callUpdateEvaluator(id, WORKSPACE_NAME, update, API_KEY)) {
                assertThat(response.getStatusInfo().getStatusCode())
                        .isEqualTo(HttpStatus.SC_UNPROCESSABLE_ENTITY);
                assertThat(response.readEntity(com.comet.opik.api.error.ErrorMessage.class).errors())
                        .anyMatch(error -> error.contains("samplingRate"));
            }
        }

        @ParameterizedTest
        @ValueSource(floats = {0f, 1f})
        @DisplayName("update evaluator: the inclusive sampling rate bounds are accepted")
        void updateEvaluator__whenSamplingRateOnBounds__thenSucceed(float samplingRate) {
            var projectId = createProject();
            var id = createLlmRule("Resample me " + UUID.randomUUID(), projectId);

            var update = factory.manufacturePojo(AutomationRuleEvaluatorUpdateLlmAsJudge.class).toBuilder()
                    .samplingRate(samplingRate)
                    .projectIds(Set.of(projectId))
                    .build();

            try (var response = evaluatorsResourceClient.callUpdateEvaluator(id, WORKSPACE_NAME, update, API_KEY)) {
                assertThat(response.getStatusInfo().getStatusCode()).isEqualTo(HttpStatus.SC_NO_CONTENT);
            }
        }

        @Test
        @DisplayName("a rule literally named '%' does not swallow unrelated names in the same project")
        void whenAWildcardNamedRuleExists__thenUnrelatedNamesAreNotSuffixed() {
            var projectId = createProject();

            // An unescaped LIKE prefix would make this name match every other name in the project.
            assertThat(createRuleAndGetName("%", projectId)).isEqualTo("%");

            // So an unrelated name must still be free: it only collides if '%' was treated as a wildcard.
            var unrelated = "Groundedness " + UUID.randomUUID();
            assertThat(createRuleAndGetName(unrelated, projectId)).isEqualTo(unrelated);
        }

        @Test
        @DisplayName("re-running a create with a max-length name keeps producing distinct suffixed names")
        void whenMaxLengthNameIsCreatedRepeatedly__thenSuffixesStayUnique() {
            var projectId = createProject();
            var name = "a".repeat(150);

            assertThat(createRuleAndGetName(name, projectId)).isEqualTo(name);
            // Suffixing a max-length name truncates the base to fit the 150-char column.
            assertThat(createRuleAndGetName(name, projectId)).isEqualTo("a".repeat(148) + "-1");
            // The stored "-1" no longer shares the full 150-char prefix with the requested name, so the
            // collision lookup must search on a shortened prefix or it regenerates the same "-1" name.
            assertThat(createRuleAndGetName(name, projectId)).isEqualTo("a".repeat(148) + "-2");
        }

        @ParameterizedTest
        @ValueSource(strings = {"' OR 1=1 --", "\"; DROP TABLE automation_rules; --", "100%_off\\x"})
        @DisplayName("names that look like SQL payloads are stored and matched literally")
        void whenNameLooksLikeSqlPayload__thenTreatedAsLiteralText(String payload) {
            var projectId = createProject();
            var name = payload + " " + UUID.randomUUID();

            assertThat(createRuleAndGetName(name, projectId)).isEqualTo(name);
            assertThat(createRuleAndGetName(name, projectId)).isEqualTo(name + "-1");
        }

        @Test
        @DisplayName("renaming to a name containing LIKE metacharacters still detects the collision")
        void whenRenamedToMetacharacterName__thenSuffixIsAppended() {
            var projectId = createProject();
            var takenName = "cost 50% " + UUID.randomUUID();

            createLlmRule(takenName, projectId);
            var idB = createLlmRule("Other " + UUID.randomUUID(), projectId);

            // The rename path shares resolveUniqueName with create, but this locks the escaping end-to-end
            // for update too: an unescaped '%' would either over-match or miss the collision entirely.
            renameRule(idB, takenName, projectId);
            assertThat(getName(idB, projectId)).isEqualTo(takenName + "-1");
        }

        @Test
        @DisplayName("accented and unaccented variants collide end-to-end (column collation drives the fetch)")
        void whenNameCollidesAccentInsensitively__thenSuffixIsAppended() {
            var projectId = createProject();
            var marker = UUID.randomUUID();

            // The unit test covers the in-Java canonical-key fold; this locks the other half of the claim:
            // the LIKE prefix fetch runs under the column's utf8mb4_unicode_ci collation, so the unaccented
            // request must find the accented stored name as a candidate in the first place.
            assertThat(createRuleAndGetName("Café " + marker, projectId)).isEqualTo("Café " + marker);
            assertThat(createRuleAndGetName("Cafe " + marker, projectId)).isEqualTo("Cafe " + marker + "-1");
        }
    }

    @Nested
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class FindEvaluator {

        Stream<Class<? extends AutomationRuleEvaluator<?, ?>>> find() {
            return Stream.of(
                    AutomationRuleEvaluatorLlmAsJudge.class,
                    AutomationRuleEvaluatorUserDefinedMetricPython.class,
                    AutomationRuleEvaluatorTraceThreadLlmAsJudge.class,
                    AutomationRuleEvaluatorTraceThreadUserDefinedMetricPython.class,
                    AutomationRuleEvaluatorSpanLlmAsJudge.class,
                    AutomationRuleEvaluatorSpanUserDefinedMetricPython.class);
        }

        @ParameterizedTest
        @MethodSource
        void find(Class<? extends AutomationRuleEvaluator<?, ?>> evaluatorClass) {
            String projectName = factory.manufacturePojo(String.class);
            var projectId = projectResourceClient.createProject(projectName, API_KEY, WORKSPACE_NAME);
            var unexpectedProjectId = generator.generate();

            var evaluators = PodamFactoryUtils.manufacturePojoList(factory, evaluatorClass)
                    .stream()
                    .map(evaluator -> evaluator.toBuilder()
                            .projectIds(Set.of(projectId))
                            .build())
                    .map(evaluator -> {
                        var id = evaluatorsResourceClient.createEvaluator(evaluator, WORKSPACE_NAME, API_KEY);
                        var primaryProjectId = getPrimaryProjectId(evaluator.getProjects());
                        return (AutomationRuleEvaluator<?, ?>) evaluator.toBuilder()
                                .id(id)
                                .projectId(primaryProjectId) // Set legacy projectId to alphabetically-first project
                                .createdBy(USER)
                                .lastUpdatedBy(USER)
                                .build();
                    }).toList();

            var unexpectedEvaluators = PodamFactoryUtils.manufacturePojoList(factory, evaluatorClass)
                    .stream()
                    .map(evaluator -> evaluator.toBuilder()
                            .projectIds(Set.of(unexpectedProjectId))
                            .build())
                    .map(evaluator -> {
                        var id = evaluatorsResourceClient.createEvaluator(evaluator, WORKSPACE_NAME, API_KEY);
                        var primaryProjectId = getPrimaryProjectId(evaluator.getProjects());
                        return (AutomationRuleEvaluator<?, ?>) evaluator.toBuilder()
                                .id(id)
                                .projectId(primaryProjectId) // Set legacy projectId to alphabetically-first project
                                .createdBy(USER)
                                .lastUpdatedBy(USER)
                                .build();
                    }).toList();

            var pageSize = evaluators.size() / 2 + 1;
            var expectedEvaluators1 = evaluators.reversed().subList(0, pageSize);
            var expectedEvaluators2 = evaluators.reversed().subList(pageSize, evaluators.size());

            findAndAssertPage(
                    projectId,
                    null,
                    1,
                    pageSize,
                    evaluators.size(),
                    expectedEvaluators1,
                    unexpectedEvaluators);
            findAndAssertPage(
                    projectId,
                    null,
                    2,
                    pageSize,
                    evaluators.size(),
                    expectedEvaluators2,
                    unexpectedEvaluators);
        }

        Stream<Arguments> findByName() {
            return Stream.of(
                    arguments(AutomationRuleEvaluatorLlmAsJudge.class, true),
                    arguments(AutomationRuleEvaluatorUserDefinedMetricPython.class, false),
                    arguments(AutomationRuleEvaluatorTraceThreadLlmAsJudge.class, true),
                    arguments(AutomationRuleEvaluatorTraceThreadUserDefinedMetricPython.class, false),
                    arguments(AutomationRuleEvaluatorSpanLlmAsJudge.class, true),
                    arguments(AutomationRuleEvaluatorSpanUserDefinedMetricPython.class, false));
        }

        @ParameterizedTest
        @MethodSource
        void findByName(Class<? extends AutomationRuleEvaluator<?, ?>> evaluatorClass, boolean withProjectId) {
            String projectName = factory.manufacturePojo(String.class);
            var projectId = projectResourceClient.createProject(projectName, API_KEY, WORKSPACE_NAME);

            var evaluators = PodamFactoryUtils.manufacturePojoList(factory, evaluatorClass)
                    .stream()
                    .map(evaluator -> evaluator.toBuilder()
                            .projectIds(Set.of(projectId))
                            .build())
                    .map(evaluator -> {
                        var id = evaluatorsResourceClient.createEvaluator(evaluator, WORKSPACE_NAME, API_KEY);
                        var primaryProjectId = getPrimaryProjectId(evaluator.getProjects());
                        return (AutomationRuleEvaluator<?, ?>) evaluator.toBuilder()
                                .id(id)
                                .projectId(primaryProjectId) // Set legacy projectId to alphabetically-first project
                                .createdBy(USER)
                                .lastUpdatedBy(USER)
                                .build();
                    }).toList();

            var expectedEvaluators = List.of(evaluators.getFirst());
            var unexpectedEvaluators = evaluators.subList(1, evaluators.size());

            findAndAssertPage(
                    withProjectId ? projectId : null,
                    evaluators.getFirst().getName().substring(2, evaluators.getFirst().getName().length() - 3)
                            .toUpperCase(),
                    1,
                    evaluators.size(),
                    1,
                    expectedEvaluators,
                    unexpectedEvaluators);
        }
    }

    @Nested
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class UpdateEvaluator {

        Stream<Arguments> update() {
            return Stream.of(
                    arguments(
                            factory.manufacturePojo(AutomationRuleEvaluatorLlmAsJudge.class),
                            factory.manufacturePojo(AutomationRuleEvaluatorUpdateLlmAsJudge.class)),
                    arguments(
                            factory.manufacturePojo(AutomationRuleEvaluatorUserDefinedMetricPython.class),
                            factory.manufacturePojo(
                                    AutomationRuleEvaluatorUpdateUserDefinedMetricPython.class)),
                    arguments(
                            factory.manufacturePojo(AutomationRuleEvaluatorTraceThreadLlmAsJudge.class),
                            factory.manufacturePojo(AutomationRuleEvaluatorUpdateTraceThreadLlmAsJudge.class)),
                    arguments(
                            factory.manufacturePojo(AutomationRuleEvaluatorTraceThreadUserDefinedMetricPython.class),
                            factory.manufacturePojo(
                                    AutomationRuleEvaluatorUpdateTraceThreadUserDefinedMetricPython.class)),
                    arguments(
                            factory.manufacturePojo(AutomationRuleEvaluatorSpanLlmAsJudge.class),
                            factory.manufacturePojo(AutomationRuleEvaluatorUpdateSpanLlmAsJudge.class)),
                    arguments(
                            factory.manufacturePojo(AutomationRuleEvaluatorSpanUserDefinedMetricPython.class),
                            factory.manufacturePojo(AutomationRuleEvaluatorUpdateSpanUserDefinedMetricPython.class)));
        }

        @ParameterizedTest
        @MethodSource
        void update(AutomationRuleEvaluator<Object, ?> automationRuleEvaluator,
                AutomationRuleEvaluatorUpdate<?, ?> automationRuleEvaluatorUpdate) {
            // Create project and set it on the evaluator
            var projectId = projectResourceClient.createProject(UUID.randomUUID().toString(), API_KEY, WORKSPACE_NAME);
            var evaluatorWithProject = automationRuleEvaluator.toBuilder()
                    .projectIds(Set.of(projectId))
                    .build();
            var id = evaluatorsResourceClient.createEvaluator(evaluatorWithProject, WORKSPACE_NAME, API_KEY);

            // Prepare update with same projectIds
            var updatedEvaluator = automationRuleEvaluatorUpdate.toBuilder()
                    .projectIds(Set.of(projectId))
                    .build();
            try (var actualResponse = evaluatorsResourceClient.updateEvaluator(
                    id, WORKSPACE_NAME, updatedEvaluator, API_KEY, HttpStatus.SC_NO_CONTENT)) {
                assertThat(actualResponse.hasEntity()).isFalse();
            }

            // Build expected result from the evaluator with correct projectIds and projectId
            var primaryProjectId = getPrimaryProjectId(evaluatorWithProject.getProjects());
            var expectedAutomationRuleEvaluator = evaluatorWithProject.toBuilder()
                    .id(id)
                    .projectId(primaryProjectId) // Set legacy projectId to alphabetically-first project
                    .createdBy(USER)
                    .lastUpdatedBy(USER)
                    .name(updatedEvaluator.getName())
                    .samplingRate(updatedEvaluator.getSamplingRate())
                    .enabled(updatedEvaluator.isEnabled())
                    .triggerScope(updatedEvaluator.getTriggerScope())
                    .filters((List) updatedEvaluator.getFilters())
                    .code(updatedEvaluator.getCode())
                    .build();
            try (var actualResponse = evaluatorsResourceClient.getEvaluator(
                    id, null, WORKSPACE_NAME, API_KEY, HttpStatus.SC_OK)) {
                var actualAutomationRuleEvaluator = actualResponse.readEntity(AutomationRuleEvaluator.class);
                assertThat(actualAutomationRuleEvaluator)
                        .usingRecursiveComparison()
                        .ignoringFields(AUTOMATION_RULE_EVALUATOR_IGNORED_FIELDS)
                        .isEqualTo(expectedAutomationRuleEvaluator);
                assertIgnoredFields(actualAutomationRuleEvaluator, expectedAutomationRuleEvaluator);
            }
        }

        @ParameterizedTest
        @MethodSource
        @DisplayName("Should update enabled status correctly")
        void updateEnabledStatus(boolean initialEnabled, boolean targetEnabled, String scenarioDescription) {
            // Create a rule with initial enabled state
            var projectId = projectResourceClient.createProject(UUID.randomUUID().toString(), API_KEY, WORKSPACE_NAME);
            var automationRuleEvaluator = factory.manufacturePojo(AutomationRuleEvaluatorLlmAsJudge.class)
                    .toBuilder()
                    .projectIds(Set.of(projectId))
                    .enabled(initialEnabled)
                    .build();
            var id = evaluatorsResourceClient.createEvaluator(automationRuleEvaluator, WORKSPACE_NAME, API_KEY);

            // Update to target enabled state
            var updatedEvaluator = factory.manufacturePojo(AutomationRuleEvaluatorUpdateLlmAsJudge.class)
                    .toBuilder()
                    .projectIds(Set.of(projectId))
                    .enabled(targetEnabled)
                    .build();

            try (var actualResponse = evaluatorsResourceClient.updateEvaluator(
                    id, WORKSPACE_NAME, updatedEvaluator, API_KEY, HttpStatus.SC_NO_CONTENT)) {
                assertThat(actualResponse.hasEntity()).isFalse();
            }

            // Verify the rule has the expected enabled state
            try (var actualResponse = evaluatorsResourceClient.getEvaluator(
                    id, null, WORKSPACE_NAME, API_KEY, HttpStatus.SC_OK)) {
                var actualAutomationRuleEvaluator = actualResponse.readEntity(AutomationRuleEvaluator.class);
                assertThat(actualAutomationRuleEvaluator.isEnabled()).isEqualTo(targetEnabled);
                assertThat(actualAutomationRuleEvaluator.getName()).isEqualTo(updatedEvaluator.getName());
            }
        }

        static Stream<Arguments> updateEnabledStatus() {
            return Stream.of(
                    Arguments.of(true, false, "enabled to disabled"),
                    Arguments.of(false, true, "disabled to enabled"));
        }

        private static final Map<AutomationRuleEvaluatorType, Class<? extends AutomationRuleEvaluator<?, ?>>> CREATE_CLASSES = Map
                .of(
                        AutomationRuleEvaluatorType.LLM_AS_JUDGE, AutomationRuleEvaluatorLlmAsJudge.class,
                        AutomationRuleEvaluatorType.USER_DEFINED_METRIC_PYTHON,
                        AutomationRuleEvaluatorUserDefinedMetricPython.class,
                        AutomationRuleEvaluatorType.TRACE_THREAD_LLM_AS_JUDGE,
                        AutomationRuleEvaluatorTraceThreadLlmAsJudge.class,
                        AutomationRuleEvaluatorType.TRACE_THREAD_USER_DEFINED_METRIC_PYTHON,
                        AutomationRuleEvaluatorTraceThreadUserDefinedMetricPython.class,
                        AutomationRuleEvaluatorType.SPAN_LLM_AS_JUDGE, AutomationRuleEvaluatorSpanLlmAsJudge.class,
                        AutomationRuleEvaluatorType.SPAN_USER_DEFINED_METRIC_PYTHON,
                        AutomationRuleEvaluatorSpanUserDefinedMetricPython.class);

        private static final Map<AutomationRuleEvaluatorType, Class<? extends AutomationRuleEvaluatorUpdate<?, ?>>> UPDATE_CLASSES = Map
                .of(
                        AutomationRuleEvaluatorType.LLM_AS_JUDGE, AutomationRuleEvaluatorUpdateLlmAsJudge.class,
                        AutomationRuleEvaluatorType.USER_DEFINED_METRIC_PYTHON,
                        AutomationRuleEvaluatorUpdateUserDefinedMetricPython.class,
                        AutomationRuleEvaluatorType.TRACE_THREAD_LLM_AS_JUDGE,
                        AutomationRuleEvaluatorUpdateTraceThreadLlmAsJudge.class,
                        AutomationRuleEvaluatorType.TRACE_THREAD_USER_DEFINED_METRIC_PYTHON,
                        AutomationRuleEvaluatorUpdateTraceThreadUserDefinedMetricPython.class,
                        AutomationRuleEvaluatorType.SPAN_LLM_AS_JUDGE,
                        AutomationRuleEvaluatorUpdateSpanLlmAsJudge.class,
                        AutomationRuleEvaluatorType.SPAN_USER_DEFINED_METRIC_PYTHON,
                        AutomationRuleEvaluatorUpdateSpanUserDefinedMetricPython.class);

        Stream<Arguments> updateEvaluator__whenTypeChanges__thenConflictAndRuleUnchanged() {
            return Arrays.stream(AutomationRuleEvaluatorType.values())
                    .flatMap(storedType -> Arrays.stream(AutomationRuleEvaluatorType.values())
                            .filter(requestedType -> requestedType != storedType)
                            .map(requestedType -> arguments(
                                    factory.manufacturePojo(CREATE_CLASSES.get(storedType)),
                                    factory.manufacturePojo(UPDATE_CLASSES.get(requestedType)))));
        }

        @ParameterizedTest
        @MethodSource
        void updateEvaluator__whenTypeChanges__thenConflictAndRuleUnchanged(
                AutomationRuleEvaluator<Object, ?> automationRuleEvaluator,
                AutomationRuleEvaluatorUpdate<?, ?> automationRuleEvaluatorUpdate) {
            var projectId = projectResourceClient.createProject(UUID.randomUUID().toString(), API_KEY, WORKSPACE_NAME);
            var evaluatorWithProject = automationRuleEvaluator.toBuilder()
                    .projectIds(Set.of(projectId))
                    .build();
            var id = evaluatorsResourceClient.createEvaluator(evaluatorWithProject, WORKSPACE_NAME, API_KEY);
            var update = automationRuleEvaluatorUpdate.toBuilder()
                    .projectIds(Set.of(projectId))
                    .build();

            var expectedError = new ErrorMessage(HttpStatus.SC_CONFLICT,
                    "Evaluator type can't be changed, delete the rule and create a new one with the new type, current type '%s', requested type '%s'"
                            .formatted(evaluatorWithProject.getType().getType(), update.getType().getType()));
            try (var actualResponse = evaluatorsResourceClient.updateEvaluator(
                    id, WORKSPACE_NAME, update, API_KEY, HttpStatus.SC_CONFLICT)) {
                assertThat(actualResponse.readEntity(ErrorMessage.class)).isEqualTo(expectedError);
            }

            var expectedAutomationRuleEvaluator = evaluatorWithProject.toBuilder()
                    .id(id)
                    .projectId(getPrimaryProjectId(evaluatorWithProject.getProjects()))
                    .createdBy(USER)
                    .lastUpdatedBy(USER)
                    .build();
            try (var actualResponse = evaluatorsResourceClient.getEvaluator(
                    id, null, WORKSPACE_NAME, API_KEY, HttpStatus.SC_OK)) {
                var actualAutomationRuleEvaluator = actualResponse.readEntity(AutomationRuleEvaluator.class);
                assertThat(actualAutomationRuleEvaluator)
                        .usingRecursiveComparison()
                        .ignoringFields(AUTOMATION_RULE_EVALUATOR_IGNORED_FIELDS)
                        .isEqualTo(expectedAutomationRuleEvaluator);
                assertIgnoredFields(actualAutomationRuleEvaluator, expectedAutomationRuleEvaluator);
            }
        }

        Stream<Arguments> updateEvaluator__whenStoredCodeBelongsToAnotherType__thenReadAsStoredTypeAndFixable() {
            return Arrays.stream(AutomationRuleEvaluatorType.values())
                    .flatMap(storedType -> Arrays.stream(AutomationRuleEvaluatorType.values())
                            .filter(codeType -> codeType != storedType)
                            .map(codeType -> arguments(
                                    factory.manufacturePojo(CREATE_CLASSES.get(storedType)),
                                    factory.manufacturePojo(CREATE_CLASSES.get(codeType)),
                                    factory.manufacturePojo(UPDATE_CLASSES.get(storedType)))));
        }

        /**
         * Updates used to accept a type change while writing only the code, leaving rules whose code belongs to
         * another type. The API can't produce them anymore, so the code is copied between rows directly.
         */
        @ParameterizedTest
        @MethodSource
        void updateEvaluator__whenStoredCodeBelongsToAnotherType__thenReadAsStoredTypeAndFixable(
                AutomationRuleEvaluator<Object, ?> automationRuleEvaluator,
                AutomationRuleEvaluator<Object, ?> codeSourceEvaluator,
                AutomationRuleEvaluatorUpdate<?, ?> automationRuleEvaluatorUpdate) {
            var projectId = projectResourceClient.createProject(UUID.randomUUID().toString(), API_KEY, WORKSPACE_NAME);
            var evaluatorWithProject = automationRuleEvaluator.toBuilder()
                    .projectIds(Set.of(projectId))
                    .build();
            var id = evaluatorsResourceClient.createEvaluator(evaluatorWithProject, WORKSPACE_NAME, API_KEY);
            var codeSourceId = evaluatorsResourceClient.createEvaluator(
                    codeSourceEvaluator.toBuilder().projectIds(Set.of(projectId)).build(), WORKSPACE_NAME, API_KEY);
            mySqlTemplate.inTransaction(WRITE, handle -> handle
                    .createUpdate("""
                            UPDATE automation_rule_evaluators evaluator
                            JOIN automation_rule_evaluators code_source ON code_source.id = :codeSourceId
                            SET evaluator.code = code_source.code
                            WHERE evaluator.id = :id
                            """)
                    .bind("codeSourceId", codeSourceId.toString())
                    .bind("id", id.toString())
                    .execute());

            AutomationRuleEvaluator<?, ?> actualMismatchedRule;
            try (var actualResponse = evaluatorsResourceClient.getEvaluator(
                    id, null, WORKSPACE_NAME, API_KEY, HttpStatus.SC_OK)) {
                actualMismatchedRule = actualResponse.readEntity(AutomationRuleEvaluator.class);
                assertThat(actualMismatchedRule.getType()).isEqualTo(evaluatorWithProject.getType());
            }
            try (var actualResponse = evaluatorsResourceClient.findEvaluator(
                    projectId, null, 1, 10, WORKSPACE_NAME, API_KEY, HttpStatus.SC_OK)) {
                var actualPage = actualResponse.readEntity(AutomationRuleEvaluator.AutomationRuleEvaluatorPage.class);
                assertThat(actualPage.content())
                        .usingRecursiveFieldByFieldElementComparatorIgnoringFields(
                                AUTOMATION_RULE_EVALUATOR_IGNORED_FIELDS)
                        .contains(actualMismatchedRule);
            }

            var update = automationRuleEvaluatorUpdate.toBuilder()
                    .projectIds(Set.of(projectId))
                    .build();
            try (var actualResponse = evaluatorsResourceClient.updateEvaluator(
                    id, WORKSPACE_NAME, update, API_KEY, HttpStatus.SC_NO_CONTENT)) {
                assertThat(actualResponse.hasEntity()).isFalse();
            }

            var expectedAutomationRuleEvaluator = evaluatorWithProject.toBuilder()
                    .id(id)
                    .projectId(getPrimaryProjectId(evaluatorWithProject.getProjects()))
                    .createdBy(USER)
                    .lastUpdatedBy(USER)
                    .name(update.getName())
                    .samplingRate(update.getSamplingRate())
                    .enabled(update.isEnabled())
                    .triggerScope(update.getTriggerScope())
                    .filters((List) update.getFilters())
                    .code(update.getCode())
                    .build();
            try (var actualResponse = evaluatorsResourceClient.getEvaluator(
                    id, null, WORKSPACE_NAME, API_KEY, HttpStatus.SC_OK)) {
                var actualAutomationRuleEvaluator = actualResponse.readEntity(AutomationRuleEvaluator.class);
                assertThat(actualAutomationRuleEvaluator)
                        .usingRecursiveComparison()
                        .ignoringFields(AUTOMATION_RULE_EVALUATOR_IGNORED_FIELDS)
                        .isEqualTo(expectedAutomationRuleEvaluator);
                assertIgnoredFields(actualAutomationRuleEvaluator, expectedAutomationRuleEvaluator);
            }
        }

        @Test
        void updateEvaluator__whenRuleInOtherWorkspaceAndTypeChanges__thenNotFound() {
            var projectId = projectResourceClient.createProject(UUID.randomUUID().toString(), API_KEY, WORKSPACE_NAME);
            var evaluator = factory.manufacturePojo(AutomationRuleEvaluatorUserDefinedMetricPython.class).toBuilder()
                    .projectIds(Set.of(projectId))
                    .build();
            var id = evaluatorsResourceClient.createEvaluator(evaluator, WORKSPACE_NAME, API_KEY);

            var otherApiKey = UUID.randomUUID().toString();
            var otherWorkspaceName = "workspace-" + UUID.randomUUID();
            var otherWorkspaceId = UUID.randomUUID().toString();
            AuthTestUtils.mockTargetWorkspace(wireMock.server(), otherApiKey, otherWorkspaceName, otherWorkspaceId,
                    USER);
            var otherProjectId = projectResourceClient.createProject(UUID.randomUUID().toString(), otherApiKey,
                    otherWorkspaceName);
            var update = factory.manufacturePojo(AutomationRuleEvaluatorUpdateLlmAsJudge.class).toBuilder()
                    .projectIds(Set.of(otherProjectId))
                    .build();

            var expectedError = new com.comet.opik.api.error.ErrorMessage(
                    List.of("AutomationRuleEvaluator not found"));
            try (var actualResponse = evaluatorsResourceClient.updateEvaluator(
                    id, otherWorkspaceName, update, otherApiKey, HttpStatus.SC_NOT_FOUND)) {
                assertThat(actualResponse.readEntity(com.comet.opik.api.error.ErrorMessage.class))
                        .isEqualTo(expectedError);
            }
        }
    }

    @Nested
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class DeleteEvaluator {

        @ParameterizedTest
        @ValueSource(booleans = {true, false})
        void delete(boolean includeProjectId) {
            var projectId = projectResourceClient.createProject(UUID.randomUUID().toString(), API_KEY,
                    WORKSPACE_NAME);
            var id1 = createGetAndAssertId(AutomationRuleEvaluatorLlmAsJudge.class, projectId);
            var id2 = createGetAndAssertId(AutomationRuleEvaluatorUserDefinedMetricPython.class, projectId);
            var id3 = createGetAndAssertId(AutomationRuleEvaluatorTraceThreadLlmAsJudge.class, projectId);
            var id4 = createGetAndAssertId(AutomationRuleEvaluatorTraceThreadUserDefinedMetricPython.class, projectId);
            var id5 = createGetAndAssertId(AutomationRuleEvaluatorSpanLlmAsJudge.class, projectId);
            var id6 = createGetAndAssertId(AutomationRuleEvaluatorSpanUserDefinedMetricPython.class, projectId);
            var id7 = createGetAndAssertId(AutomationRuleEvaluatorLlmAsJudge.class, projectId);
            var id8 = createGetAndAssertId(AutomationRuleEvaluatorUserDefinedMetricPython.class, projectId);

            var batchDelete = BatchDelete.builder().ids(Set.of(id1, id2)).build();
            try (var actualResponse = evaluatorsResourceClient.delete(
                    includeProjectId ? projectId : null, WORKSPACE_NAME, API_KEY, batchDelete,
                    HttpStatus.SC_NO_CONTENT)) {
                assertThat(actualResponse.hasEntity()).isFalse();
            }

            try (var actualResponse = evaluatorsResourceClient.getEvaluator(
                    id1, null, WORKSPACE_NAME, API_KEY, HttpStatus.SC_NOT_FOUND)) {
                var errorMessage = actualResponse.readEntity(com.comet.opik.api.error.ErrorMessage.class);
                assertThat(errorMessage)
                        .isEqualTo((new com.comet.opik.api.error.ErrorMessage(
                                List.of("AutomationRuleEvaluator not found"))));
            }

            try (var actualResponse = evaluatorsResourceClient.findEvaluator(
                    projectId, null, 1, 10, WORKSPACE_NAME, API_KEY, HttpStatus.SC_OK)) {
                assertThat(actualResponse.hasEntity()).isTrue();

                var actualEntity = actualResponse.readEntity(AutomationRuleEvaluator.AutomationRuleEvaluatorPage.class);
                assertThat(actualEntity.page()).isEqualTo(1);
                assertThat(actualEntity.size()).isEqualTo(6);
                assertThat(actualEntity.total()).isEqualTo(6);

                var actualAutomationRuleEvaluators = actualEntity.content();
                assertThat(actualAutomationRuleEvaluators).hasSize(6);
                var actualIds = actualAutomationRuleEvaluators.stream()
                        .map(AutomationRuleEvaluator::getId)
                        .collect(Collectors.toSet());
                assertThat(actualIds).containsExactlyInAnyOrder(id3, id4, id5, id6, id7, id8);
            }
        }
    }

    @Nested
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class GetScoringStatuses {

        private DatasetResourceClient datasetResourceClient;
        private ManualEvaluationResourceClient manualEvaluationResourceClient;

        @BeforeAll
        void setUpAll() {
            datasetResourceClient = new DatasetResourceClient(client, baseURI);
            manualEvaluationResourceClient = new ManualEvaluationResourceClient(client, baseURI);
        }

        Stream<Arguments> judgeOutcomes() {
            return Stream.of(
                    Arguments.of(Named.of("a rejected key fails at once", failingWith(401)),
                            OnlineScoringStatus.builder()
                                    .state(OnlineScoringStatus.State.FAILED)
                                    .reason(OnlineScoringStatus.Reason.AUTHENTICATION)
                                    .build()),
                    Arguments.of(Named.of("a provider error the stream will retry", failingWith(503)),
                            OnlineScoringStatus.builder()
                                    .state(OnlineScoringStatus.State.RETRYING)
                                    .reason(OnlineScoringStatus.Reason.SERVER_ERROR)
                                    .attempt(1)
                                    .maxAttempts(3)
                                    .build()),
                    Arguments.of(Named.of("an answer without a readable score", answering("{}")),
                            OnlineScoringStatus.builder()
                                    .state(OnlineScoringStatus.State.SKIPPED)
                                    .reason(OnlineScoringStatus.Reason.NO_SCORE)
                                    .build()));
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("judgeOutcomes")
        void anExperimentTraceShowsWhyItsJudgeHasNotScored(Answer<ChatResponse> judge, OnlineScoringStatus expected,
                LlmProviderFactory llmProviderFactory) throws JsonProcessingException {
            answerEveryJudgeCall(llmProviderFactory, judge);
            var projectName = randomProjectName();
            var projectId = projectResourceClient.createProject(projectName, API_KEY, WORKSPACE_NAME);
            var ruleId = createJudge(projectId);

            var trace = createTrace(projectId, projectName, Source.EXPERIMENT);

            awaitStatuses(trace.id(), expected.toBuilder().ruleId(ruleId).build());
        }

        @Test
        void aProductionTraceGetsNoStatus(LlmProviderFactory llmProviderFactory) throws JsonProcessingException {
            answerEveryJudgeCall(llmProviderFactory, failingWith(401));
            var projectName = randomProjectName();
            var projectId = projectResourceClient.createProject(projectName, API_KEY, WORKSPACE_NAME);
            var ruleId = createJudge(projectId);

            var trace = createTrace(projectId, projectName, Source.SDK);

            // By the time the rule logs the trace's failure, an experiment trace would have its status.
            Awaitility.await().untilAsserted(() -> assertThat(
                    evaluatorsResourceClient.getLogs(ruleId, WORKSPACE_NAME, API_KEY).content())
                    .anySatisfy(log -> assertThat(log.markers()).containsEntry("trace_id", trace.id().toString())));
            assertThat(evaluatorsResourceClient.getScoringStatuses(trace.id(), WORKSPACE_NAME, API_KEY)).isEmpty();
        }

        @Test
        void aJudgeThatScoresLeavesNoStatus(LlmProviderFactory llmProviderFactory) throws JsonProcessingException {
            answerEveryJudgeCall(llmProviderFactory, answering(VALID_AI_MSG_TXT));
            var projectName = randomProjectName();
            var projectId = projectResourceClient.createProject(projectName, API_KEY, WORKSPACE_NAME);
            var ruleId = createJudge(projectId);

            var trace = createTrace(projectId, projectName, Source.EXPERIMENT);

            Awaitility.await().untilAsserted(() -> assertThat(
                    evaluatorsResourceClient.getLogs(ruleId, WORKSPACE_NAME, API_KEY).content())
                    .anySatisfy(log -> assertThat(log.message()).contains("stored successfully")));
            assertThat(evaluatorsResourceClient.getScoringStatuses(trace.id(), WORKSPACE_NAME, API_KEY)).isEmpty();
        }

        // The stream redelivers a failed message only after pendingMessageDuration (10 minutes here), so the trace
        // is scored again through manual evaluation, which goes through the same scorer.
        @Test
        void aRetryingJudgeThatThenScoresClearsItsStatus(LlmProviderFactory llmProviderFactory)
                throws JsonProcessingException {
            answerEveryJudgeCall(llmProviderFactory, failingWith(503));
            var projectName = randomProjectName();
            var projectId = projectResourceClient.createProject(projectName, API_KEY, WORKSPACE_NAME);
            var ruleId = createJudge(projectId);
            var trace = createTrace(projectId, projectName, Source.EXPERIMENT);
            awaitStatuses(trace.id(), retrying(ruleId));

            answerEveryJudgeCall(llmProviderFactory, answering(VALID_AI_MSG_TXT));
            scoreAgain(projectId, trace.id(), ruleId);

            Awaitility.await().untilAsserted(() -> assertThat(
                    evaluatorsResourceClient.getScoringStatuses(trace.id(), WORKSPACE_NAME, API_KEY)).isEmpty());
        }

        @Test
        void aRetryingJudgeThatThenFailsShowsAsFailed(LlmProviderFactory llmProviderFactory)
                throws JsonProcessingException {
            answerEveryJudgeCall(llmProviderFactory, failingWith(503));
            var projectName = randomProjectName();
            var projectId = projectResourceClient.createProject(projectName, API_KEY, WORKSPACE_NAME);
            var ruleId = createJudge(projectId);
            var trace = createTrace(projectId, projectName, Source.EXPERIMENT);
            awaitStatuses(trace.id(), retrying(ruleId));

            answerEveryJudgeCall(llmProviderFactory, failingWith(401));
            scoreAgain(projectId, trace.id(), ruleId);

            awaitStatuses(trace.id(), failed(ruleId));
        }

        @Test
        void everyRuleThatHasNotScoredHasItsOwnStatus(LlmProviderFactory llmProviderFactory)
                throws JsonProcessingException {
            answerEveryJudgeCall(llmProviderFactory, failingWith(401));
            var projectName = randomProjectName();
            var projectId = projectResourceClient.createProject(projectName, API_KEY, WORKSPACE_NAME);
            var firstRuleId = createJudge(projectId);
            var secondRuleId = createJudge(projectId);

            var trace = createTrace(projectId, projectName, Source.EXPERIMENT);

            awaitStatuses(trace.id(), failed(firstRuleId), failed(secondRuleId));
        }

        @Test
        void aStatusIsOnlyVisibleInItsWorkspace(LlmProviderFactory llmProviderFactory)
                throws JsonProcessingException {
            answerEveryJudgeCall(llmProviderFactory, failingWith(401));
            var projectName = randomProjectName();
            var projectId = projectResourceClient.createProject(projectName, API_KEY, WORKSPACE_NAME);
            var ruleId = createJudge(projectId);
            var trace = createTrace(projectId, projectName, Source.EXPERIMENT);
            awaitStatuses(trace.id(), failed(ruleId));
            var otherApiKey = UUID.randomUUID().toString();
            var otherWorkspaceName = "workspace-" + RandomStringUtils.secure().nextAlphanumeric(20);
            AuthTestUtils.mockTargetWorkspace(wireMock.server(), otherApiKey, otherWorkspaceName,
                    UUID.randomUUID().toString(), USER);

            assertThat(evaluatorsResourceClient.getScoringStatuses(trace.id(), otherWorkspaceName, otherApiKey))
                    .isEmpty();
        }

        @Test
        void aTestSuiteJudgeIsMarkedAsASuiteAssertion(LlmProviderFactory llmProviderFactory)
                throws JsonProcessingException {
            answerEveryJudgeCall(llmProviderFactory, failingWith(401));
            var datasetId = datasetResourceClient.createDataset(
                    DatasetResourceClient.buildDataset(factory).toBuilder().id(null).build(), API_KEY, WORKSPACE_NAME);
            datasetResourceClient.createDatasetItems(DatasetItemBatch.builder()
                    .datasetId(datasetId)
                    .items(List.of(DatasetItem.builder()
                            .source(DatasetItemSource.SDK)
                            .data(Map.of("input", OBJECT_MAPPER.readTree(INPUT)))
                            .evaluators(List.of(EvaluatorItem.builder()
                                    .name(RandomStringUtils.secure().nextAlphanumeric(20))
                                    .type(EvaluatorType.LLM_JUDGE)
                                    .config(OBJECT_MAPPER.readTree(LLM_AS_A_JUDGE_EVALUATOR))
                                    .build()))
                            .build()))
                    .build(), WORKSPACE_NAME, API_KEY);
            var itemId = datasetResourceClient.getDatasetItems(datasetId, 1, 10, "latest", API_KEY, WORKSPACE_NAME)
                    .content().getFirst().id();
            var projectName = randomProjectName();
            var projectId = projectResourceClient.createProject(projectName, API_KEY, WORKSPACE_NAME);
            var trace = factory.manufacturePojo(Trace.class).toBuilder()
                    .projectId(projectId)
                    .projectName(projectName)
                    .source(Source.EXPERIMENT)
                    .threadId(null)
                    .input(OBJECT_MAPPER.readTree(INPUT))
                    .output(OBJECT_MAPPER.readTree(OUTPUT))
                    .metadata(OBJECT_MAPPER.valueToTree(Map.of(
                            TestSuiteMetadataKeys.DATASET_ID, datasetId.toString(),
                            TestSuiteMetadataKeys.DATASET_ITEM_ID, itemId.toString(),
                            TestSuiteMetadataKeys.MODEL, "gpt-4o-mini")))
                    .build();

            traceResourceClient.createTrace(trace, API_KEY, WORKSPACE_NAME);

            // A suite assertion's rule id is generated for each run, so only its presence is checked.
            Awaitility.await().untilAsserted(() -> assertThat(
                    evaluatorsResourceClient.getScoringStatuses(trace.id(), WORKSPACE_NAME, API_KEY))
                    .singleElement()
                    .satisfies(status -> {
                        assertThat(status.ruleId()).isNotNull();
                        assertThat(status).usingRecursiveComparison()
                                .ignoringFields("ruleId", "updatedAt")
                                .isEqualTo(OnlineScoringStatus.builder()
                                        .suiteAssertion(true)
                                        .state(OnlineScoringStatus.State.FAILED)
                                        .reason(OnlineScoringStatus.Reason.AUTHENTICATION)
                                        .build());
                    }));
        }

        @Test
        void aPythonMetricWhoseArgumentsDoNotResolveIsSkipped() throws JsonProcessingException {
            var projectName = randomProjectName();
            var projectId = projectResourceClient.createProject(projectName, API_KEY, WORKSPACE_NAME);
            var ruleId = createPythonMetric(projectId,
                    Map.of("output", "output." + RandomStringUtils.secure().nextAlphabetic(20)));

            var trace = createTrace(projectId, projectName, Source.EXPERIMENT);

            awaitStatuses(trace.id(), skipped(ruleId, OnlineScoringStatus.Reason.UNRESOLVED_ARGUMENTS));
        }

        @Test
        void aPythonMetricThatReturnsNoUsableScoreIsSkipped() throws JsonProcessingException {
            var reference = RandomStringUtils.secure().nextAlphanumeric(36);
            var response = factory.manufacturePojo(PythonEvaluatorResponse.class);
            wireMock.server().stubFor(post(urlPathEqualTo("/pythonBackendMock/v1/private/evaluators/python"))
                    .withRequestBody(containing(reference))
                    .willReturn(okJson(OBJECT_MAPPER.writeValueAsString(response.toBuilder()
                            .scores(response.scores().stream()
                                    .map(score -> score.toBuilder().scoringFailed(true).build())
                                    .toList())
                            .build()))));
            var projectName = randomProjectName();
            var projectId = projectResourceClient.createProject(projectName, API_KEY, WORKSPACE_NAME);
            var ruleId = createPythonMetric(projectId, Map.of("reference", reference));

            var trace = createTrace(projectId, projectName, Source.EXPERIMENT);

            awaitStatuses(trace.id(), skipped(ruleId, OnlineScoringStatus.Reason.NO_SCORE));
        }

        @ParameterizedTest
        @ValueSource(strings = {"not-a-uuid", "0"})
        void aTraceIdThatIsNotAUuidIsNotFound(String traceId) {
            try (var response = evaluatorsResourceClient.callGetScoringStatuses(traceId, WORKSPACE_NAME, API_KEY)) {
                assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_NOT_FOUND);
            }
        }

        private Answer<ChatResponse> failingWith(int status) {
            var message = RandomStringUtils.secure().nextAlphanumeric(20);
            return invocation -> {
                throw new HttpException(status, message);
            };
        }

        private Answer<ChatResponse> answering(String text) {
            var response = ChatResponse.builder().aiMessage(AiMessage.from(text)).build();
            return invocation -> response;
        }

        private String randomProjectName() {
            return "project-" + RandomStringUtils.secure().nextAlphanumeric(36);
        }

        private UUID createJudge(UUID projectId) throws JsonProcessingException {
            var evaluator = factory.manufacturePojo(AutomationRuleEvaluatorLlmAsJudge.class).toBuilder()
                    .triggerScope(EvalTriggerScope.BOTH)
                    .code(OBJECT_MAPPER.readValue(LLM_AS_A_JUDGE_EVALUATOR,
                            AutomationRuleEvaluatorLlmAsJudge.LlmAsJudgeCode.class))
                    .samplingRate(1f)
                    .filters(List.of())
                    .projectIds(Set.of(projectId))
                    .build();
            return evaluatorsResourceClient.createEvaluator(evaluator, WORKSPACE_NAME, API_KEY);
        }

        private UUID createPythonMetric(UUID projectId, Map<String, String> arguments) {
            var evaluator = factory.manufacturePojo(AutomationRuleEvaluatorUserDefinedMetricPython.class).toBuilder()
                    .triggerScope(EvalTriggerScope.BOTH)
                    .code(AutomationRuleEvaluatorUserDefinedMetricPython.UserDefinedMetricPythonCode.builder()
                            .metric(USER_DEFINED_METRIC)
                            .arguments(arguments)
                            .build())
                    .samplingRate(1f)
                    .filters(List.of())
                    .projectIds(Set.of(projectId))
                    .build();
            return evaluatorsResourceClient.createEvaluator(evaluator, WORKSPACE_NAME, API_KEY);
        }

        private Trace createTrace(UUID projectId, String projectName, Source source) throws JsonProcessingException {
            var trace = factory.manufacturePojo(Trace.class).toBuilder()
                    .projectId(projectId)
                    .projectName(projectName)
                    .source(source)
                    .threadId(null)
                    .input(OBJECT_MAPPER.readTree(INPUT))
                    .output(OBJECT_MAPPER.readTree(OUTPUT))
                    .build();
            traceResourceClient.createTrace(trace, API_KEY, WORKSPACE_NAME);
            return trace;
        }

        private void scoreAgain(UUID projectId, UUID traceId, UUID ruleId) {
            manualEvaluationResourceClient.evaluateTraces(projectId, ManualEvaluationRequest.builder()
                    .projectId(projectId)
                    .entityIds(List.of(traceId))
                    .ruleIds(List.of(ruleId))
                    .entityType(ManualEvaluationEntityType.TRACE)
                    .build(), API_KEY, WORKSPACE_NAME);
        }

        private OnlineScoringStatus retrying(UUID ruleId) {
            return OnlineScoringStatus.builder()
                    .ruleId(ruleId)
                    .state(OnlineScoringStatus.State.RETRYING)
                    .reason(OnlineScoringStatus.Reason.SERVER_ERROR)
                    .attempt(1)
                    .maxAttempts(3)
                    .build();
        }

        private OnlineScoringStatus failed(UUID ruleId) {
            return OnlineScoringStatus.builder()
                    .ruleId(ruleId)
                    .state(OnlineScoringStatus.State.FAILED)
                    .reason(OnlineScoringStatus.Reason.AUTHENTICATION)
                    .build();
        }

        private OnlineScoringStatus skipped(UUID ruleId, OnlineScoringStatus.Reason reason) {
            return OnlineScoringStatus.builder()
                    .ruleId(ruleId)
                    .state(OnlineScoringStatus.State.SKIPPED)
                    .reason(reason)
                    .build();
        }

        /** Waits for exactly these statuses, oldest first, each written within the last minute. */
        private void awaitStatuses(UUID traceId, OnlineScoringStatus... expected) {
            Awaitility.await().untilAsserted(() -> {
                var statuses = evaluatorsResourceClient.getScoringStatuses(traceId, WORKSPACE_NAME, API_KEY);
                assertThat(statuses)
                        .usingRecursiveFieldByFieldElementComparatorIgnoringFields("updatedAt")
                        .containsExactlyInAnyOrder(expected);
                assertThat(statuses)
                        .isSortedAccordingTo(Comparator.comparing(OnlineScoringStatus::updatedAt))
                        .allSatisfy(status -> assertThat(status.updatedAt())
                                .isCloseTo(Instant.now(), within(1, ChronoUnit.MINUTES)));
            });
        }
    }

    @Nested
    @DisplayName("Span rules score a span once it has ended:")
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class ScoreEndedSpans {

        private static final String SPAN_JUDGE = """
                {
                  "model": { "name": "gpt-4o", "temperature": 0.3 },
                  "messages": [ { "role": "USER", "content": "Answer: [{{answer}}]" } ],
                  "variables": { "answer": "output.answer" },
                  "schema": [ { "name": "Relevance", "type": "INTEGER", "description": "Relevance" } ]
                }
                """;
        private static final int SCORE_WITH_ANSWER = 5;
        private static final int SCORE_WITHOUT_ANSWER = 0;

        private final List<String> prompts = new CopyOnWriteArrayList<>();
        private SpanResourceClient spanResourceClient;
        private String projectName;
        private String answer;

        @BeforeEach
        void setUp(LlmProviderFactory llmProviderFactory) throws JsonProcessingException {
            spanResourceClient = new SpanResourceClient(client, baseURI);
            answer = RandomStringUtils.secure().nextAlphabetic(20);
            prompts.clear();
            Mockito.when(llmProviderFactory.getStructuredOutputStrategy(Mockito.anyString()))
                    .thenReturn(new ToolCallingStrategy());
            answerEveryJudgeCall(llmProviderFactory, invocation -> {
                var prompt = invocation.getArgument(0, ChatRequest.class).messages().toString();
                prompts.add(prompt);
                return ChatResponse.builder()
                        .aiMessage(AiMessage.from("{\"Relevance\":{\"score\":%d,\"reason\":\"r\"}}".formatted(
                                prompt.contains(answer) ? SCORE_WITH_ANSWER : SCORE_WITHOUT_ANSWER)))
                        .build();
            });
            projectName = "project-%s".formatted(RandomStringUtils.secure().nextAlphanumeric(36));
            var projectId = projectResourceClient.createProject(projectName, API_KEY, WORKSPACE_NAME);
            evaluatorsResourceClient.createEvaluator(
                    factory.manufacturePojo(AutomationRuleEvaluatorSpanLlmAsJudge.class).toBuilder()
                            .code(OBJECT_MAPPER.readValue(SPAN_JUDGE, SpanLlmAsJudgeCode.class))
                            .samplingRate(1f)
                            .enabled(true)
                            .filters(List.of())
                            .projectIds(Set.of(projectId))
                            .build(),
                    WORKSPACE_NAME, API_KEY);
        }

        @Test
        @DisplayName("created when it starts, then updated when it ends")
        void spanEndedByAnUpdate__isScoredOnceOnItsOutput() {
            var span = startedSpan();
            var endedSpan = endedSpan(span);
            spanResourceClient.createSpan(span, API_KEY, WORKSPACE_NAME);

            spanResourceClient.updateSpan(span.id(), SpanUpdate.builder()
                    .traceId(span.traceId())
                    .projectName(projectName)
                    .endTime(endedSpan.endTime())
                    .output(endedSpan.output())
                    .build(), API_KEY, WORKSPACE_NAME);

            assertJudgedOnceOnTheAnswer(span.id());
        }

        @Test
        @DisplayName("created when it starts, then sent again when it ends")
        void spanSentAgainWhenItEnds__isScoredOnceOnItsOutput() {
            var span = startedSpan();

            spanResourceClient.batchCreateSpans(List.of(span), API_KEY, WORKSPACE_NAME);
            spanResourceClient.batchCreateSpans(List.of(endedSpan(span)), API_KEY, WORKSPACE_NAME);

            assertJudgedOnceOnTheAnswer(span.id());
        }

        @Test
        @DisplayName("created when it starts, then ended by a batch update")
        void spanEndedByABatchUpdate__isScoredOnceOnItsOutput() {
            var span = startedSpan();
            var endedSpan = endedSpan(span);
            spanResourceClient.createSpan(span, API_KEY, WORKSPACE_NAME);

            spanResourceClient.batchUpdateSpans(SpanBatchUpdate.builder()
                    .ids(Set.of(span.id()))
                    .update(SpanUpdate.builder()
                            .traceId(span.traceId())
                            .endTime(endedSpan.endTime())
                            .output(endedSpan.output())
                            .build())
                    .build(), API_KEY, WORKSPACE_NAME);

            assertJudgedOnceOnTheAnswer(span.id());
        }

        @Test
        @DisplayName("sent once with its output and without end_time, as in the documentation")
        void spanSentWithItsOutputAndNoEndTime__isScoredOnceOnItsOutput() {
            var span = endedSpan(startedSpan()).toBuilder().endTime(null).build();

            spanResourceClient.createSpan(span, API_KEY, WORKSPACE_NAME);

            assertJudgedOnceOnTheAnswer(span.id());
        }

        @Test
        @DisplayName("ended by an update that arrives before its creation, as the Python SDK batches the creations")
        void spanEndedBeforeItsCreation__isScoredOnceOnItsOutput() {
            var span = endedSpan(startedSpan()).toBuilder().endTime(null).lastUpdatedAt(Instant.now()).build();
            spanResourceClient.updateSpan(span.id(), SpanUpdate.builder()
                    .traceId(span.traceId())
                    .projectName(projectName)
                    .endTime(Instant.now())
                    .build(), API_KEY, WORKSPACE_NAME);

            spanResourceClient.batchCreateSpans(List.of(span), API_KEY, WORKSPACE_NAME);

            assertJudgedOnceOnTheAnswer(span.id());
        }

        Stream<JsonNode> spanNotEnded__isNotScored() {
            return Stream.of(null, NullNode.getInstance());
        }

        @ParameterizedTest
        @MethodSource
        @DisplayName("a span that has not ended is not scored, even when it's updated")
        void spanNotEnded__isNotScored(JsonNode output) {
            var span = startedSpan().toBuilder().output(output).build();
            spanResourceClient.createSpan(span, API_KEY, WORKSPACE_NAME);
            spanResourceClient.updateSpan(span.id(), SpanUpdate.builder()
                    .traceId(span.traceId())
                    .projectName(projectName)
                    .tags(Set.of(RandomStringUtils.secure().nextAlphanumeric(10)))
                    .build(), API_KEY, WORKSPACE_NAME);

            var laterSpan = endedSpan(startedSpan());
            spanResourceClient.batchCreateSpans(List.of(laterSpan), API_KEY, WORKSPACE_NAME);

            Awaitility.await().untilAsserted(
                    () -> assertThat(scoresOf(laterSpan.id())).containsExactly(SCORE_WITH_ANSWER));
            assertThat(scoresOf(span.id())).isEmpty();
            assertThat(prompts).hasSize(1).allMatch(prompt -> prompt.contains(answer));
        }

        private Span startedSpan() {
            return Span.builder()
                    .id(generator.generate())
                    .traceId(generator.generate())
                    .projectName(projectName)
                    .name("llm call")
                    .type(SpanType.llm)
                    .source(Source.SDK)
                    .startTime(Instant.now())
                    .build();
        }

        private Span endedSpan(Span span) {
            return span.toBuilder()
                    .endTime(Instant.now())
                    .output(JsonUtils.valueToTree(Map.of("answer", answer)))
                    .build();
        }

        private void assertJudgedOnceOnTheAnswer(UUID spanId) {
            // A span sent after it, in one request: once it's scored, the judge had time for the first one too
            var laterSpan = endedSpan(startedSpan());
            spanResourceClient.batchCreateSpans(List.of(laterSpan), API_KEY, WORKSPACE_NAME);

            Awaitility.await().untilAsserted(() -> {
                assertThat(scoresOf(laterSpan.id())).containsExactly(SCORE_WITH_ANSWER);
                assertThat(scoresOf(spanId)).containsExactly(SCORE_WITH_ANSWER);
            });
            assertThat(prompts).hasSize(2).allMatch(prompt -> prompt.contains(answer));
        }

        private List<Integer> scoresOf(UUID spanId) {
            return ListUtils.emptyIfNull(spanResourceClient.getById(spanId, WORKSPACE_NAME, API_KEY).feedbackScores())
                    .stream()
                    .map(score -> score.value().intValue())
                    .toList();
        }
    }

    @Nested
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class GetLogs {

        @Test
        void getLogsLlmAsJudgeScorer(LlmProviderFactory llmProviderFactory) throws JsonProcessingException {
            var chatResponse = ChatResponse.builder().aiMessage(AiMessage.from(VALID_AI_MSG_TXT)).build();
            answerEveryJudgeCall(llmProviderFactory, invocationOnMock -> chatResponse);
            var projectName = "project-" + RandomStringUtils.secure().nextAlphanumeric(36);
            var projectId = projectResourceClient.createProject(projectName, API_KEY, WORKSPACE_NAME);
            var evaluator = factory.manufacturePojo(AutomationRuleEvaluatorLlmAsJudge.class).toBuilder()
                    .triggerScope(EvalTriggerScope.PRODUCTION)
                    .code(OBJECT_MAPPER.readValue(LLM_AS_A_JUDGE_EVALUATOR,
                            AutomationRuleEvaluatorLlmAsJudge.LlmAsJudgeCode.class))
                    .samplingRate(1f)
                    .filters(List.of())
                    .projectIds(Set.of(projectId))
                    .build();
            var id = evaluatorsResourceClient.createEvaluator(evaluator, WORKSPACE_NAME, API_KEY);

            var trace = factory.manufacturePojo(Trace.class).toBuilder()
                    .projectId(projectId)
                    .projectName(projectName) // Backend uses projectName, not projectId!
                    .source(null)
                    .threadId(null) // Must be null for trace-level evaluation
                    .input(OBJECT_MAPPER.readTree(INPUT))
                    .output(OBJECT_MAPPER.readTree(OUTPUT))
                    .build();
            traceResourceClient.createTrace(trace, API_KEY, WORKSPACE_NAME);

            Awaitility.await().untilAsserted(() -> {
                var logPage = evaluatorsResourceClient.getLogs(id, WORKSPACE_NAME, API_KEY);
                assertTraceLogResponse(logPage, id, trace);
            });
        }

        @Test
        void getLogsLlmAsJudgeScorerNamesTheReasonWhenTheTraceIsOverTheRenderBudget()
                throws JsonProcessingException {
            var projectName = "project-" + RandomStringUtils.secure().nextAlphanumeric(36);
            var projectId = projectResourceClient.createProject(projectName, API_KEY, WORKSPACE_NAME);
            var evaluator = factory.manufacturePojo(AutomationRuleEvaluatorLlmAsJudge.class).toBuilder()
                    .triggerScope(EvalTriggerScope.PRODUCTION)
                    .code(OBJECT_MAPPER.readValue(LLM_AS_A_JUDGE_EVALUATOR,
                            AutomationRuleEvaluatorLlmAsJudge.LlmAsJudgeCode.class))
                    .samplingRate(1f)
                    .filters(List.of())
                    .projectIds(Set.of(projectId))
                    .build();
            var id = evaluatorsResourceClient.createEvaluator(evaluator, WORKSPACE_NAME, API_KEY);
            var maxRenderedChars = TestConfigUtils.loadConfigTest().getTemplates().maxRenderedChars();
            var trace = factory.manufacturePojo(Trace.class).toBuilder()
                    .projectId(projectId)
                    .projectName(projectName)
                    .source(null)
                    .threadId(null)
                    .input(OBJECT_MAPPER.readTree(INPUT))
                    .output(OBJECT_MAPPER.createObjectNode()
                            .put("output", RandomStringUtils.secure().nextAlphanumeric(maxRenderedChars + 1)))
                    .build();
            traceResourceClient.createTrace(trace, API_KEY, WORKSPACE_NAME);

            var expectedMessage = "Error preparing LLM request for traceId '%s', reason '%s'".formatted(trace.id(),
                    "Rendered template exceeds max characters '%d'".formatted(maxRenderedChars));
            Awaitility.await().untilAsserted(() -> {
                var logPage = evaluatorsResourceClient.getLogs(id, WORKSPACE_NAME, API_KEY);
                assertThat(logPage.content())
                        .anyMatch(log -> log.level() == LogLevel.ERROR && log.message().equals(expectedMessage));
            });
        }

        @Test
        void getLogsTraceThreadLlmAsJudgeScorer(LlmProviderFactory llmProviderFactory) throws JsonProcessingException {
            var chatResponse = ChatResponse.builder().aiMessage(AiMessage.from(VALID_AI_MSG_TXT)).build();
            answerEveryJudgeCall(llmProviderFactory, invocationOnMock -> chatResponse);

            var projectName = "project-" + RandomStringUtils.secure().nextAlphanumeric(36);
            var projectId = projectResourceClient.createProject(projectName, API_KEY, WORKSPACE_NAME);
            var evaluator = factory.manufacturePojo(AutomationRuleEvaluatorTraceThreadLlmAsJudge.class).toBuilder()
                    .triggerScope(EvalTriggerScope.PRODUCTION)
                    .code(OBJECT_MAPPER.readValue(LLM_AS_A_JUDGE_EVALUATOR,
                            AutomationRuleEvaluatorTraceThreadLlmAsJudge.TraceThreadLlmAsJudgeCode.class))
                    .samplingRate(1f)
                    .filters(List.of())
                    .projectIds(Set.of(projectId))
                    .build();

            var id = evaluatorsResourceClient.createEvaluator(evaluator, WORKSPACE_NAME, API_KEY);

            var trace = factory.manufacturePojo(Trace.class).toBuilder()
                    .projectId(projectId)
                    .projectName(projectName) // Backend uses projectName, not projectId!
                    .source(null)
                    .threadId("thread-" + RandomStringUtils.secure().nextAlphanumeric(36))
                    .input(OBJECT_MAPPER.readTree(INPUT))
                    .output(OBJECT_MAPPER.readTree(OUTPUT))
                    .build();

            Instant createdAt = trace.createdAt();
            traceResourceClient.createTrace(trace, API_KEY, WORKSPACE_NAME);

            Awaitility.await().untilAsserted(() -> {

                TraceThread traceThread = traceResourceClient.getTraceThread(trace.threadId(), projectId, API_KEY,
                        WORKSPACE_NAME);

                // Wait for threadModelId to be populated by async thread processing
                assertThat(traceThread.threadModelId()).isNotNull();

                String threadModelId = traceThread.threadModelId().toString();

                Map<String, String> markers = Map.of("thread_model_id", threadModelId);
                String message = "The threadModelId '.*' will be sampled for rule: '.*' with sampling rate '.*'";

                var logPage = evaluatorsResourceClient.getLogs(id, WORKSPACE_NAME, API_KEY);
                assertTraceThreadLogResponse(logPage, id, markers, createdAt, message);
            });
        }

        @Test
        void getLogsUserDefinedMetricPythonScorer() throws JsonProcessingException {
            var pythonEvaluatorRequest = PythonEvaluatorRequest.builder()
                    .code(USER_DEFINED_METRIC)
                    .data(Map.of(
                            "output", "abc",
                            "reference", "abc"))
                    .build();
            var pythonEvaluatorResponse = withUsableScores(factory.manufacturePojo(PythonEvaluatorResponse.class));
            wireMock.server().stubFor(
                    post(urlPathEqualTo("/pythonBackendMock/v1/private/evaluators/python"))
                            .withRequestBody(equalToJson(OBJECT_MAPPER.writeValueAsString(pythonEvaluatorRequest)))
                            .willReturn(okJson(OBJECT_MAPPER.writeValueAsString(pythonEvaluatorResponse))));
            var projectName = "project-" + RandomStringUtils.secure().nextAlphanumeric(36);
            var projectId = projectResourceClient.createProject(projectName, API_KEY, WORKSPACE_NAME);
            var evaluator = factory.manufacturePojo(AutomationRuleEvaluatorUserDefinedMetricPython.class).toBuilder()
                    .triggerScope(EvalTriggerScope.PRODUCTION)
                    .code(AutomationRuleEvaluatorUserDefinedMetricPython.UserDefinedMetricPythonCode.builder()
                            .metric(USER_DEFINED_METRIC)
                            .arguments(Map.of(
                                    "output", "output.response",
                                    "reference", "abc"))
                            .build())
                    .samplingRate(1f)
                    .filters(List.of())
                    .projectIds(Set.of(projectId))
                    .build();
            var id = evaluatorsResourceClient.createEvaluator(evaluator, WORKSPACE_NAME, API_KEY);

            var trace = factory.manufacturePojo(Trace.class).toBuilder()
                    .projectId(projectId)
                    .projectName(projectName) // Backend uses projectName, not projectId!
                    .source(null)
                    .threadId(null) // Must be null for trace-level evaluation
                    .output(OBJECT_MAPPER.readTree("""
                            {
                                "response": "abc"
                            }
                            """))
                    .build();
            traceResourceClient.createTrace(trace, API_KEY, WORKSPACE_NAME);

            Awaitility.await().untilAsserted(() -> {
                var logPage = evaluatorsResourceClient.getLogs(id, WORKSPACE_NAME, API_KEY);
                assertTraceLogResponse(logPage, id, trace);
            });
        }

        @Test
        void getLogsUserDefinedMetricPythonScorerWhenNoDeclaredArgumentResolves() throws JsonProcessingException {
            // Deliberately no WireMock stub: the scorer must not call the evaluator at all, and if it did
            // the unstubbed endpoint would 404 into the ERROR log the assertions below reject.
            var ruleName = "rule-" + RandomStringUtils.secure().nextAlphanumeric(36);
            var projectName = "project-" + RandomStringUtils.secure().nextAlphanumeric(36);
            var projectId = projectResourceClient.createProject(projectName, API_KEY, WORKSPACE_NAME);
            var evaluator = factory.manufacturePojo(AutomationRuleEvaluatorUserDefinedMetricPython.class).toBuilder()
                    .triggerScope(EvalTriggerScope.PRODUCTION)
                    .name(ruleName)
                    .code(AutomationRuleEvaluatorUserDefinedMetricPython.UserDefinedMetricPythonCode.builder()
                            .metric(USER_DEFINED_METRIC)
                            .arguments(Map.of(
                                    "expects_sql", "input.expects_sql",
                                    "plan", "output.execution_plan"))
                            .build())
                    .samplingRate(1f)
                    .filters(List.of())
                    .projectIds(Set.of(projectId))
                    .build();
            var id = evaluatorsResourceClient.createEvaluator(evaluator, WORKSPACE_NAME, API_KEY);

            // Carries neither declared path, so every argument resolves to null and the map comes back empty.
            var trace = factory.manufacturePojo(Trace.class).toBuilder()
                    .projectId(projectId)
                    .projectName(projectName) // Backend uses projectName, not projectId!
                    .source(null)
                    .threadId(null) // Must be null for trace-level evaluation
                    .input(OBJECT_MAPPER.readTree("""
                            {
                                "question": "how many rows?"
                            }
                            """))
                    .output(OBJECT_MAPPER.readTree("""
                            {
                                "response": "abc"
                            }
                            """))
                    .build();
            traceResourceClient.createTrace(trace, API_KEY, WORKSPACE_NAME);

            // Asserted as the fully rendered line, which is what actually lands in the table.
            var expectedMessage = ("None of the metric's declared arguments resolved, so there is no data to"
                    + " evaluate. Check the declared paths against the input, output and metadata present on the"
                    + " entity. traceId '%s', rule '%s', unresolved arguments: 'expects_sql' ->"
                    + " 'input.expects_sql', 'plan' -> 'output.execution_plan'").formatted(trace.id(), ruleName);

            // Explicit window: these logs reach ClickHouse through an async batching appender, so under load
            // the write outruns Awaitility's 10s default and times out on a correct result.
            Awaitility.await().atMost(60, TimeUnit.SECONDS).pollInterval(500, TimeUnit.MILLISECONDS)
                    .untilAsserted(() -> {
                        var logPage = evaluatorsResourceClient.getLogs(id, WORKSPACE_NAME, API_KEY);

                        // The line has to survive the round-trip into the log table and come back off the API.
                        assertThat(logPage.content()).anySatisfy(log -> {
                            assertThat(log.level()).isEqualTo(LogLevel.WARN);
                            assertThat(log.ruleId()).isEqualTo(id);
                            assertThat(log.markers()).isEqualTo(Map.of("trace_id", trace.id().toString()));
                            assertThat(log.message()).isEqualTo(expectedMessage);
                        });

                        // A user-configuration mismatch is not a backend fault, so nothing on this rule may be ERROR.
                        assertThat(logPage.content()).noneMatch(log -> log.level() == LogLevel.ERROR);

                        // Nothing was sent on this run, so the "Sending" line must be absent from what is read.
                        assertThat(logPage.content()).noneMatch(log -> log.message().contains("to Python evaluator"));
                    });
        }

        @Test
        void getLogsTraceThreadUserDefinedMetricPythonScorer() throws JsonProcessingException {
            //Given
            var pythonEvaluatorRequest = TraceThreadPythonEvaluatorRequest.builder()
                    .code(TRACE_THREAD_USER_DEFINED_METRIC)
                    .data(List.of(
                            TraceThreadPythonEvaluatorRequest.ChatMessage.builder()
                                    .role("user")
                                    .content(TextNode.valueOf("abc"))
                                    .build(),
                            TraceThreadPythonEvaluatorRequest.ChatMessage.builder()
                                    .role("assistant")
                                    .content(TextNode.valueOf("abc"))
                                    .build()))
                    .build();

            var pythonEvaluatorResponse = withUsableScores(factory.manufacturePojo(PythonEvaluatorResponse.class));

            // When
            wireMock.server().stubFor(
                    post(urlPathEqualTo("/pythonBackendMock/v1/private/evaluators/python"))
                            .withRequestBody(equalToJson(OBJECT_MAPPER.writeValueAsString(pythonEvaluatorRequest)))
                            .willReturn(okJson(OBJECT_MAPPER.writeValueAsString(pythonEvaluatorResponse))));

            var projectName = "project-" + RandomStringUtils.secure().nextAlphanumeric(36);
            var projectId = projectResourceClient.createProject(projectName, API_KEY, WORKSPACE_NAME);
            var evaluator = factory.manufacturePojo(AutomationRuleEvaluatorTraceThreadUserDefinedMetricPython.class)
                    .toBuilder()
                    .triggerScope(EvalTriggerScope.PRODUCTION)
                    .code(TraceThreadUserDefinedMetricPythonCode.builder()
                            .metric(TRACE_THREAD_USER_DEFINED_METRIC)
                            .build())
                    .samplingRate(1f)
                    .filters(List.of())
                    .projectIds(Set.of(projectId))
                    .build();
            var id = evaluatorsResourceClient.createEvaluator(evaluator, WORKSPACE_NAME, API_KEY);

            var trace = factory.manufacturePojo(Trace.class).toBuilder()
                    .projectId(projectId)
                    .projectName(projectName) // Backend uses projectName, not projectId!
                    .source(null)
                    .threadId("thread-" + RandomStringUtils.secure().nextAlphanumeric(36)) // Must have threadId for thread-level evaluation
                    .output(OBJECT_MAPPER.readTree("""
                            {
                                "response": "abc"
                            }
                            """))
                    .build();

            Instant createdAt = trace.createdAt();
            traceResourceClient.createTrace(trace, API_KEY, WORKSPACE_NAME);

            // Then
            Awaitility.await().untilAsserted(() -> {
                TraceThread traceThread = traceResourceClient.getTraceThread(trace.threadId(), projectId, API_KEY,
                        WORKSPACE_NAME);

                // Wait for threadModelId to be populated by async thread processing
                assertThat(traceThread.threadModelId()).isNotNull();

                String threadModelId = traceThread.threadModelId().toString();

                Map<String, String> markers = Map.of("thread_model_id", threadModelId);
                String message = "The threadModelId '.*' will be sampled for rule: '.*' with sampling rate '.*'";

                var logPage = evaluatorsResourceClient.getLogs(id, WORKSPACE_NAME, API_KEY);
                assertTraceThreadLogResponse(logPage, id, markers, createdAt, message);
            });
        }

        @Test
        void getLogsTraceSkipped() {
            // Adding 2 rules to a project, as there was a bug in the sampler causing the logs to fail when having
            // multiple rules. This test should have at least 2 rules to ensure that the bug is fixed.
            var projectName = "project-" + RandomStringUtils.secure().nextAlphanumeric(36);
            var projectId = projectResourceClient.createProject(projectName, API_KEY, WORKSPACE_NAME);

            // Added a Python rule with sampling rate 0
            var evaluatorPython = factory.manufacturePojo(AutomationRuleEvaluatorUserDefinedMetricPython.class)
                    .toBuilder()
                    .triggerScope(EvalTriggerScope.PRODUCTION)
                    .samplingRate(0f)
                    .filters(List.of())
                    .projectIds(Set.of(projectId))
                    .build();
            var idPython = evaluatorsResourceClient.createEvaluator(evaluatorPython, WORKSPACE_NAME, API_KEY);

            // Added a LLM rule with sampling rate 0
            var evaluatorLlm = factory.manufacturePojo(AutomationRuleEvaluatorLlmAsJudge.class)
                    .toBuilder()
                    .triggerScope(EvalTriggerScope.PRODUCTION)
                    .samplingRate(0f)
                    .filters(List.of())
                    .projectIds(Set.of(projectId))
                    .build();
            var idLlm = evaluatorsResourceClient.createEvaluator(evaluatorLlm, WORKSPACE_NAME, API_KEY);

            // Sending a trace, that shouldn't be sampled as the rate is 0 for both rules
            var trace = factory.manufacturePojo(Trace.class).toBuilder()
                    .projectId(projectId)
                    .projectName(projectName) // Backend uses projectName, not projectId!
                    .source(null)
                    .threadId(null)
                    .build();
            traceResourceClient.createTrace(trace, API_KEY, WORKSPACE_NAME);

            Awaitility.await().untilAsserted(() -> {
                var logPagePython = evaluatorsResourceClient.getLogs(idPython, WORKSPACE_NAME, API_KEY);
                assertLogResponse(logPagePython, idPython, evaluatorPython, trace);
                var logPageLlm = evaluatorsResourceClient.getLogs(idLlm, WORKSPACE_NAME, API_KEY);
                assertLogResponse(logPageLlm, idLlm, evaluatorLlm, trace);
            });
        }

        @Test
        void getLogsOfOneTrace() {
            var projectName = "project-" + RandomStringUtils.secure().nextAlphanumeric(36);
            var projectId = projectResourceClient.createProject(projectName, API_KEY, WORKSPACE_NAME);
            var evaluator = factory.manufacturePojo(AutomationRuleEvaluatorLlmAsJudge.class)
                    .toBuilder()
                    .triggerScope(EvalTriggerScope.PRODUCTION)
                    .samplingRate(0f)
                    .filters(List.of())
                    .projectIds(Set.of(projectId))
                    .build();
            var id = evaluatorsResourceClient.createEvaluator(evaluator, WORKSPACE_NAME, API_KEY);
            var traces = Stream.generate(() -> factory.manufacturePojo(Trace.class).toBuilder()
                    .projectId(projectId)
                    .projectName(projectName)
                    .source(null)
                    .threadId(null)
                    .build())
                    .limit(2)
                    .toList();
            traces.forEach(trace -> traceResourceClient.createTrace(trace, API_KEY, WORKSPACE_NAME));

            Awaitility.await().untilAsserted(() -> assertThat(
                    evaluatorsResourceClient.getLogs(id, WORKSPACE_NAME, API_KEY).content()).hasSize(2));

            var logPage = evaluatorsResourceClient.getLogs(id, traces.getFirst().id(), WORKSPACE_NAME, API_KEY);
            assertLogResponse(logPage, id, evaluator, traces.getFirst());
        }

        @Test
        void getLogsTraceThreadSkipped() {
            // Adding 2 rules to a project, as there was a bug in the sampler causing the logs to fail when having
            // multiple rules. This test should have at least 2 rules to ensure that the bug is fixed.
            var projectName = "project-" + RandomStringUtils.secure().nextAlphanumeric(36);
            var projectId = projectResourceClient.createProject(projectName, API_KEY, WORKSPACE_NAME);

            // Added a Python rule with sampling rate 0
            var evaluatorPython = Optional.ofNullable(factory
                    .manufacturePojo(AutomationRuleEvaluatorTraceThreadUserDefinedMetricPython.class)
                    .toBuilder()
                    .triggerScope(EvalTriggerScope.PRODUCTION)
                    .samplingRate(0f)
                    .filters(List.of())
                    .projectIds(Set.of(projectId))
                    .build())
                    .map(evaluator -> evaluator.toBuilder()
                            .id(evaluatorsResourceClient.createEvaluator(evaluator, WORKSPACE_NAME, API_KEY))
                            .build())
                    .get();

            // Added a LLM rule with sampling rate 0
            var evaluatorLlm = Optional.ofNullable(
                    factory.manufacturePojo(AutomationRuleEvaluatorTraceThreadLlmAsJudge.class)
                            .toBuilder()
                            .triggerScope(EvalTriggerScope.PRODUCTION)
                            .samplingRate(0f)
                            .filters(List.of())
                            .projectIds(Set.of(projectId))
                            .build())
                    .map(evaluator -> evaluator.toBuilder()
                            .id(evaluatorsResourceClient.createEvaluator(evaluator, WORKSPACE_NAME, API_KEY))
                            .build())
                    .get();

            // Sending a trace, that shouldn't be sampled as the rate is 0 for both rules
            var trace = factory.manufacturePojo(Trace.class).toBuilder()
                    .projectId(projectId)
                    .projectName(projectName) // Backend uses projectName, not projectId!
                    .source(null)
                    .threadId("thread-" + RandomStringUtils.secure().nextAlphanumeric(36)) // Must have threadId for thread-level evaluation
                    .build();

            Instant createdAt = trace.createdAt();
            traceResourceClient.createTrace(trace, API_KEY, WORKSPACE_NAME);

            Awaitility.await().untilAsserted(() -> {
                TraceThread traceThread = traceResourceClient.getTraceThread(trace.threadId(), projectId, API_KEY,
                        WORKSPACE_NAME);

                // Wait for threadModelId to be populated
                assertThat(traceThread.threadModelId()).isNotNull();

                var logPagePython = evaluatorsResourceClient.getLogs(evaluatorPython.getId(), WORKSPACE_NAME, API_KEY);
                var logPageLlm = evaluatorsResourceClient.getLogs(evaluatorLlm.getId(), WORKSPACE_NAME, API_KEY);

                String threadModelId = traceThread.threadModelId().toString();

                Map<String, String> markers = Map.of("thread_model_id", threadModelId);
                String message = "The threadModelId '%s' was skipped for rule: '%s' and per the sampling rate '%s'";

                assertTraceThreadLogResponse(logPagePython, threadModelId, evaluatorPython, markers, createdAt,
                        message);
                assertTraceThreadLogResponse(logPageLlm, threadModelId, evaluatorLlm, markers, createdAt, message);
            });
        }

    }

    @Nested
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class DisabledRulesTest {

        @Test
        void createEvaluatorWithDefaultEnabledTrue() {
            // Create a rule without explicitly setting enabled - should default to true
            var automationRuleEvaluator = factory.manufacturePojo(AutomationRuleEvaluatorLlmAsJudge.class);
            var id = evaluatorsResourceClient.createEvaluator(automationRuleEvaluator, WORKSPACE_NAME, API_KEY);

            try (var actualResponse = evaluatorsResourceClient.getEvaluator(
                    id, null, WORKSPACE_NAME, API_KEY, HttpStatus.SC_OK)) {
                var actualAutomationRuleEvaluator = actualResponse.readEntity(AutomationRuleEvaluator.class);
                // Should default to enabled if not explicitly set
                assertThat(actualAutomationRuleEvaluator.isEnabled()).isTrue();
            }
        }

        @Test
        void createDisabledEvaluator() {
            // Create a disabled rule explicitly
            var automationRuleEvaluator = factory.manufacturePojo(AutomationRuleEvaluatorLlmAsJudge.class)
                    .toBuilder()
                    .triggerScope(EvalTriggerScope.PRODUCTION)
                    .enabled(false)
                    .build();
            var id = evaluatorsResourceClient.createEvaluator(automationRuleEvaluator, WORKSPACE_NAME, API_KEY);

            try (var actualResponse = evaluatorsResourceClient.getEvaluator(
                    id, null, WORKSPACE_NAME, API_KEY, HttpStatus.SC_OK)) {
                var actualAutomationRuleEvaluator = actualResponse.readEntity(AutomationRuleEvaluator.class);
                assertThat(actualAutomationRuleEvaluator.isEnabled()).isFalse();
            }
        }

        @Test
        void getLogsTraceSkippedDueToDisabledRule() {
            // Test that disabled rules generate appropriate log messages (different from sampling rate messages)
            var projectName = "project-" + RandomStringUtils.secure().nextAlphanumeric(36);
            var projectId = projectResourceClient.createProject(projectName, API_KEY, WORKSPACE_NAME);

            // Create a disabled Python rule with high sampling rate (to distinguish from sampling rate issues)
            var evaluatorPython = factory.manufacturePojo(AutomationRuleEvaluatorUserDefinedMetricPython.class)
                    .toBuilder()
                    .samplingRate(1.0f) // High sampling rate, but rule is disabled
                    .enabled(false)
                    .triggerScope(EvalTriggerScope.PRODUCTION)
                    .projectIds(Set.of(projectId))
                    .build();
            var idPython = evaluatorsResourceClient.createEvaluator(evaluatorPython, WORKSPACE_NAME, API_KEY);

            // Create a disabled LLM rule with high sampling rate
            var evaluatorLlm = factory.manufacturePojo(AutomationRuleEvaluatorLlmAsJudge.class)
                    .toBuilder()
                    .samplingRate(1.0f) // High sampling rate, but rule is disabled
                    .enabled(false)
                    .triggerScope(EvalTriggerScope.PRODUCTION)
                    .projectIds(Set.of(projectId))
                    .build();
            var idLlm = evaluatorsResourceClient.createEvaluator(evaluatorLlm, WORKSPACE_NAME, API_KEY);

            // Send a trace that should be skipped due to disabled rules (not sampling rate)
            var trace = factory.manufacturePojo(Trace.class).toBuilder()
                    .projectId(projectId)
                    .projectName(projectName) // Backend uses projectName, not projectId!
                    .source(null)
                    .threadId(null)
                    .build();
            traceResourceClient.createTrace(trace, API_KEY, WORKSPACE_NAME);

            Awaitility.await().untilAsserted(() -> {
                var logPagePython = evaluatorsResourceClient.getLogs(idPython, WORKSPACE_NAME, API_KEY);
                assertDisabledRuleLogResponse(logPagePython, idPython, evaluatorPython, trace);
                var logPageLlm = evaluatorsResourceClient.getLogs(idLlm, WORKSPACE_NAME, API_KEY);
                assertDisabledRuleLogResponse(logPageLlm, idLlm, evaluatorLlm, trace);
            });
        }

        @Test
        void getLogsTraceThreadSkippedDueToDisabledRule() {
            // Test trace thread handling for disabled rules
            var projectName = "project-" + RandomStringUtils.secure().nextAlphanumeric(36);
            var projectId = projectResourceClient.createProject(projectName, API_KEY, WORKSPACE_NAME);

            // Create disabled trace thread rules with high sampling rates
            var evaluatorPython = Optional.ofNullable(factory
                    .manufacturePojo(AutomationRuleEvaluatorTraceThreadUserDefinedMetricPython.class)
                    .toBuilder()
                    .triggerScope(EvalTriggerScope.PRODUCTION)
                    .samplingRate(1.0f) // High sampling rate, but rule is disabled
                    .enabled(false)
                    .filters(List.of())
                    .projectIds(Set.of(projectId))
                    .build())
                    .map(evaluator -> evaluator.toBuilder()
                            .id(evaluatorsResourceClient.createEvaluator(evaluator, WORKSPACE_NAME, API_KEY))
                            .build())
                    .get();

            var evaluatorLlm = Optional.ofNullable(
                    factory.manufacturePojo(AutomationRuleEvaluatorTraceThreadLlmAsJudge.class)
                            .toBuilder()
                            .triggerScope(EvalTriggerScope.PRODUCTION)
                            .samplingRate(1.0f) // High sampling rate, but rule is disabled
                            .enabled(false)
                            .filters(List.of())
                            .projectIds(Set.of(projectId))
                            .build())
                    .map(evaluator -> evaluator.toBuilder()
                            .id(evaluatorsResourceClient.createEvaluator(evaluator, WORKSPACE_NAME, API_KEY))
                            .build())
                    .get();

            // Send a trace that should create a thread but be skipped due to disabled rules
            var trace = factory.manufacturePojo(Trace.class).toBuilder()
                    .projectId(projectId)
                    .projectName(projectName) // Backend uses projectName, not projectId!
                    .source(null)
                    .threadId("thread-" + RandomStringUtils.secure().nextAlphanumeric(36)) // Must have threadId for thread-level evaluation
                    .build();

            Instant createdAt = trace.createdAt();
            traceResourceClient.createTrace(trace, API_KEY, WORKSPACE_NAME);

            Awaitility.await().untilAsserted(() -> {
                TraceThread traceThread = traceResourceClient.getTraceThread(trace.threadId(), projectId, API_KEY,
                        WORKSPACE_NAME);

                // Wait for threadModelId to be populated
                assertThat(traceThread.threadModelId()).isNotNull();

                var logPagePython = evaluatorsResourceClient.getLogs(evaluatorPython.getId(), WORKSPACE_NAME, API_KEY);
                var logPageLlm = evaluatorsResourceClient.getLogs(evaluatorLlm.getId(), WORKSPACE_NAME, API_KEY);

                String threadModelId = traceThread.threadModelId().toString();

                Map<String, String> markers = Map.of("thread_model_id", threadModelId);
                String disabledMessage = "The threadModelId '%s' was skipped for rule: '%s' as the rule is disabled";

                assertTraceThreadDisabledLogResponse(logPagePython, threadModelId, evaluatorPython, markers, createdAt,
                        disabledMessage);
                assertTraceThreadDisabledLogResponse(logPageLlm, threadModelId, evaluatorLlm, markers, createdAt,
                        disabledMessage);
            });
        }

        @Test
        void mixedEnabledAndDisabledRules() {
            // Test scenario with both enabled and disabled rules in same project
            var projectName = "project-" + RandomStringUtils.secure().nextAlphanumeric(36);
            var projectId = projectResourceClient.createProject(projectName, API_KEY, WORKSPACE_NAME);

            // Create one enabled rule
            var enabledRule = factory.manufacturePojo(AutomationRuleEvaluatorLlmAsJudge.class)
                    .toBuilder()
                    .samplingRate(0f) // Low sampling rate to avoid actual processing
                    .enabled(true)
                    .triggerScope(EvalTriggerScope.PRODUCTION)
                    .filters(List.of())
                    .projectIds(Set.of(projectId))
                    .build();
            var enabledId = evaluatorsResourceClient.createEvaluator(enabledRule, WORKSPACE_NAME, API_KEY);

            // Create one disabled rule
            var disabledRule = factory.manufacturePojo(AutomationRuleEvaluatorUserDefinedMetricPython.class)
                    .toBuilder()
                    .samplingRate(1.0f) // High sampling rate, but rule is disabled
                    .enabled(false)
                    .triggerScope(EvalTriggerScope.PRODUCTION)
                    .filters(List.of())
                    .projectIds(Set.of(projectId))
                    .build();
            var disabledId = evaluatorsResourceClient.createEvaluator(disabledRule, WORKSPACE_NAME, API_KEY);

            // Send a trace
            var trace = factory.manufacturePojo(Trace.class).toBuilder()
                    .projectId(projectId)
                    .projectName(projectName) // Backend uses projectName, not projectId!
                    .source(null)
                    .threadId(null)
                    .build();
            traceResourceClient.createTrace(trace, API_KEY, WORKSPACE_NAME);

            Awaitility.await().untilAsserted(() -> {
                // Enabled rule should generate sampling rate message (skipped due to 0% rate)
                var enabledLogPage = evaluatorsResourceClient.getLogs(enabledId, WORKSPACE_NAME, API_KEY);
                assertLogResponse(enabledLogPage, enabledId, enabledRule, trace);

                // Disabled rule should generate disabled message
                var disabledLogPage = evaluatorsResourceClient.getLogs(disabledId, WORKSPACE_NAME, API_KEY);
                assertDisabledRuleLogResponse(disabledLogPage, disabledId, disabledRule, trace);
            });
        }

        @Test
        void disabledRuleDoesNotConsumeResources() {
            // Verify that disabled rules are skipped early and don't go through sampling logic
            var projectName = "project-" + RandomStringUtils.secure().nextAlphanumeric(36);
            var projectId = projectResourceClient.createProject(projectName, API_KEY, WORKSPACE_NAME);

            // Create disabled rule with 100% sampling rate
            var disabledRule = factory.manufacturePojo(AutomationRuleEvaluatorLlmAsJudge.class)
                    .toBuilder()
                    .samplingRate(1.0f) // 100% sampling rate
                    .enabled(false) // But disabled
                    .triggerScope(EvalTriggerScope.PRODUCTION)
                    .projectIds(Set.of(projectId))
                    .build();
            var disabledId = evaluatorsResourceClient.createEvaluator(disabledRule, WORKSPACE_NAME, API_KEY);

            // Send multiple traces
            for (int i = 0; i < 5; i++) {
                var trace = factory.manufacturePojo(Trace.class).toBuilder()
                        .projectId(projectId)
                        .projectName(projectName) // Backend uses projectName, not projectId!
                        .source(null)
                        .threadId(null)
                        .build();
                traceResourceClient.createTrace(trace, API_KEY, WORKSPACE_NAME);
            }

            // All traces should be skipped with "disabled" message, none with sampling rate message
            Awaitility.await().untilAsserted(() -> {
                var logPage = evaluatorsResourceClient.getLogs(disabledId, WORKSPACE_NAME, API_KEY);
                assertLogPage(logPage, 5); // Should have 5 log entries

                // All log messages should be about rule being disabled, not sampling rate
                assertThat(logPage.content())
                        .allSatisfy(log -> {
                            assertThat(log.level()).isEqualTo(LogLevel.INFO);
                            assertThat(log.message()).contains("as the rule is disabled");
                            assertThat(log.message()).doesNotContain("per the sampling rate");
                        });
            });
        }
    }

    private void assertTraceThreadLogResponse(LogPage logPage, String threadModelId, AutomationRuleEvaluator<?, ?> rule,
            Map<String, String> markers,
            Instant createdAt, String message) {
        assertLogPage(logPage, 1);

        assertThat(logPage.content())
                .allSatisfy(log -> {
                    assertThat(log.timestamp()).isBetween(createdAt, Instant.now());
                    assertThat(log.ruleId()).isEqualTo(rule.getId());
                    assertThat(log.level()).isEqualTo(LogLevel.INFO);
                    assertThat(log.markers()).isEqualTo(markers);
                });

        assertThat(logPage.content().getFirst().message())
                .isEqualTo(message.formatted(threadModelId, rule.getName(), rule.getSamplingRate()));
    }

    private void assertTraceThreadLogResponse(LogPage logPage, UUID id, Map<String, String> markers,
            Instant createdAt, String message) {
        assertLogPage(logPage, 1);

        assertThat(logPage.content())
                .allSatisfy(log -> {
                    assertThat(log.timestamp()).isBetween(createdAt, Instant.now());
                    assertThat(log.ruleId()).isEqualTo(id);
                    assertThat(log.level()).isEqualTo(LogLevel.INFO);
                    assertThat(log.markers()).isEqualTo(markers);
                });

        assertThat(logPage.content())
                .anyMatch(log -> log.message().matches(message));
    }

    private UUID createGetAndAssertId(Class<? extends AutomationRuleEvaluator<?, ?>> evaluatorClass, UUID projectId) {
        var automationRuleEvaluator = factory.manufacturePojo(evaluatorClass).toBuilder()
                .projectIds(Set.of(projectId))
                .build();
        var id = evaluatorsResourceClient.createEvaluator(automationRuleEvaluator, WORKSPACE_NAME, API_KEY);
        try (var actualResponse = evaluatorsResourceClient.getEvaluator(
                id, null, WORKSPACE_NAME, API_KEY, HttpStatus.SC_OK)) {
            var actualAutomationRuleEvaluator = actualResponse.readEntity(AutomationRuleEvaluator.class);
            assertThat(actualAutomationRuleEvaluator.getId()).isEqualTo(id);
            return id;
        }
    }

    private void findAndAssertPage(
            UUID projectId,
            String evaluatorName,
            int page,
            int size,
            int expectedTotal,
            List<? extends AutomationRuleEvaluator<?, ?>> expectedAutomationRuleEvaluators,
            List<? extends AutomationRuleEvaluator<?, ?>> unexpectedAutomationRuleEvaluators) {

        try (var actualResponse = evaluatorsResourceClient.findEvaluator(
                projectId, evaluatorName, page, size, WORKSPACE_NAME, API_KEY, HttpStatus.SC_OK)) {
            assertThat(actualResponse.hasEntity()).isTrue();

            var actualEntity = actualResponse.readEntity(AutomationRuleEvaluator.AutomationRuleEvaluatorPage.class);
            assertThat(actualEntity.page()).isEqualTo(page);
            assertThat(actualEntity.size()).isEqualTo(expectedAutomationRuleEvaluators.size());
            assertThat(actualEntity.total()).isEqualTo(expectedTotal);

            var actualAutomationRuleEvaluators = actualEntity.content();
            assertThat(actualAutomationRuleEvaluators).hasSize(expectedAutomationRuleEvaluators.size());
            assertThat(actualAutomationRuleEvaluators)
                    .usingRecursiveFieldByFieldElementComparatorIgnoringFields(AUTOMATION_RULE_EVALUATOR_IGNORED_FIELDS)
                    .containsExactlyElementsOf(expectedAutomationRuleEvaluators);

            for (int i = 0; i < actualAutomationRuleEvaluators.size(); i++) {
                var actualAutomationRuleEvaluator = actualAutomationRuleEvaluators.get(i);
                var expectedAutomationRuleEvaluator = expectedAutomationRuleEvaluators.get(i);
                assertIgnoredFields(actualAutomationRuleEvaluator, expectedAutomationRuleEvaluator);
            }

            assertThat(actualAutomationRuleEvaluators)
                    .usingRecursiveFieldByFieldElementComparatorIgnoringFields(AUTOMATION_RULE_EVALUATOR_IGNORED_FIELDS)
                    .doesNotContainAnyElementsOf(unexpectedAutomationRuleEvaluators);
        }
    }

    private void assertIgnoredFields(AutomationRuleEvaluator<?, ?> actualRuleEvaluator,
            AutomationRuleEvaluator<?, ?> expectedRuleEvaluator) {
        assertThat(actualRuleEvaluator.getCreatedAt()).isAfter(expectedRuleEvaluator.getCreatedAt());
        assertThat(actualRuleEvaluator.getLastUpdatedAt()).isAfter(expectedRuleEvaluator.getLastUpdatedAt());
    }

    /**
     * Podam randomizes {@code scoring_failed}, and a score carrying that flag is dropped with a warning on
     * the rule's log rather than stored — the SDK pairs the flag with a placeholder zero, which would
     * otherwise be recorded as a genuine score. These log assertions are about a normal scoring run
     * (four INFO entries, one of them "stored successfully"), so the flag is pinned off here; leaving it
     * random would make them pass or fail on the roll.
     */
    private PythonEvaluatorResponse withUsableScores(PythonEvaluatorResponse response) {
        return response.toBuilder()
                .scores(response.scores().stream()
                        .map(score -> score.toBuilder().scoringFailed(false).build())
                        .toList())
                .build();
    }

    private void assertTraceLogResponse(LogPage logPage, UUID id, Trace trace) {
        assertLogPage(logPage, 4);

        assertThat(logPage.content())
                .allSatisfy(log -> {
                    assertThat(log.timestamp()).isBetween(trace.createdAt(), Instant.now());
                    assertThat(log.ruleId()).isEqualTo(id);
                    assertThat(log.level()).isEqualTo(LogLevel.INFO);
                    assertThat(log.markers()).isEqualTo(Map.of("trace_id", trace.id().toString()));
                });

        assertThat(logPage.content())
                .anyMatch(log -> log.message().matches(
                        "(?s)Scores for traceId '.*' stored successfully:\\n\\n.*"));
        // Both scorer families now emit sanitized one-line summaries for user-facing logs:
        // - LLM-as-Judge: summarizeRequest / summarizeResponse on OnlineScoringLlmAsJudgeScorer
        // - Python user-defined-metric: summarizeEvaluatorInput on OnlineScoringEngine
        // The "Received response" path on the Python side still emits the legacy multiline
        // format, so both are accepted here.
        assertThat(logPage.content())
                .anyMatch(log -> log.message().matches(
                        "Received response for traceId '.*': 'textChars=\\d+, toolCalls=\\d+, finishReason=.*'")
                        || log.message().matches("(?s)Received response for traceId '.*':\\n\\n.*"));
        assertThat(logPage.content())
                .anyMatch(log -> log.message().matches(
                        "Sending traceId '.*' to LLM: model='.*', messages=\\d+, tools=\\d+, toolsEnabled=.*")
                        || log.message().matches(
                                "Sending traceId '.*' to Python evaluator: 'arguments=\\[.*\\]'"));
        assertThat(logPage.content())
                .anyMatch(log -> log.message().matches(
                        "Evaluating traceId '.*' sampled by rule '.*'"));
    }

    private static void assertLogPage(LogPage logPage, int expectedSize) {
        assertThat(logPage.content()).hasSize(expectedSize);
        assertThat(logPage.total()).isEqualTo(expectedSize);
        assertThat(logPage.size()).isEqualTo(expectedSize);
        assertThat(logPage.page()).isEqualTo(1);
    }

    private void assertLogResponse(LogPage logPage, UUID ruleId, AutomationRuleEvaluator<?, ?> rule, Trace trace) {
        assertLogPage(logPage, 1);

        assertThat(logPage.content())
                .allSatisfy(log -> {
                    assertThat(log.timestamp()).isBetween(trace.createdAt(), Instant.now());
                    assertThat(log.ruleId()).isEqualTo(ruleId);
                    assertThat(log.level()).isEqualTo(LogLevel.INFO);
                    assertThat(log.markers()).isEqualTo(Map.of("trace_id", trace.id().toString()));
                });

        assertThat(logPage.content().getFirst().message())
                .isEqualTo("The traceId '%s' was skipped for rule: '%s' and per the sampling rate '0.0'".formatted(
                        trace.id(), rule.getName()));
    }

    private void assertDisabledRuleLogResponse(LogPage logPage, UUID ruleId, AutomationRuleEvaluator<?, ?> rule,
            Trace trace) {
        assertLogPage(logPage, 1);

        assertThat(logPage.content())
                .allSatisfy(log -> {
                    assertThat(log.timestamp()).isBetween(trace.createdAt(), Instant.now());
                    assertThat(log.ruleId()).isEqualTo(ruleId);
                    assertThat(log.level()).isEqualTo(LogLevel.INFO);
                    assertThat(log.markers()).isEqualTo(Map.of("trace_id", trace.id().toString()));
                });

        // Verify the message specifically mentions rule being disabled
        assertThat(logPage.content().getFirst().message())
                .isEqualTo("The traceId '%s' was skipped for rule: '%s' as the rule is disabled".formatted(
                        trace.id(), rule.getName()));
    }

    private void assertTraceThreadDisabledLogResponse(LogPage logPage, String threadModelId,
            AutomationRuleEvaluator<?, ?> rule,
            Map<String, String> markers, Instant createdAt, String messageTemplate) {
        assertLogPage(logPage, 1);

        assertThat(logPage.content())
                .allSatisfy(log -> {
                    assertThat(log.timestamp()).isBetween(createdAt, Instant.now());
                    assertThat(log.ruleId()).isEqualTo(rule.getId());
                    assertThat(log.level()).isEqualTo(LogLevel.INFO);
                    assertThat(log.markers()).isEqualTo(markers);
                });

        assertThat(logPage.content().getFirst().message())
                .isEqualTo(messageTemplate.formatted(threadModelId, rule.getName()));
    }

    @Nested
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    @DisplayName("Sorting Functionality")
    class SortingFunctionality {

        @ParameterizedTest(name = "Sort by {0} {1}")
        @MethodSource("sortingTestCases")
        @DisplayName("Sort evaluators by various fields with ASC/DESC")
        void sortEvaluators(String field, String direction,
                Function<AutomationRuleEvaluator<?, ?>, Comparable> extractor)
                throws JsonProcessingException {
            // Given
            var projectId = projectResourceClient.createProject(UUID.randomUUID().toString(), API_KEY, WORKSPACE_NAME);

            // Create 5 evaluators with different values
            var evaluators = IntStream.range(0, 5)
                    .mapToObj(i -> {
                        var builder = factory.manufacturePojo(AutomationRuleEvaluatorLlmAsJudge.class).toBuilder()
                                .projectIds(Set.of(projectId));

                        // Set specific values based on field being tested
                        if (field.equals("name")) {
                            builder.name(
                                    "name-" + (char) ('a' + i) + "-" + RandomStringUtils.secure().nextAlphanumeric(5));
                        } else if (field.equals("sampling_rate")) {
                            builder.samplingRate((float) (i + 1) / 10); // 0.1, 0.2, 0.3, 0.4, 0.5
                        } else if (field.equals("enabled")) {
                            builder.enabled(i % 2 == 0); // alternating true/false
                        }

                        return builder.build();
                    })
                    .toList();

            // Create all evaluators
            evaluators.forEach(ev -> evaluatorsResourceClient.createEvaluator(ev, WORKSPACE_NAME, API_KEY));

            // When
            var sortingFields = List.of(Map.of("field", field, "direction", direction));
            String sorting = OBJECT_MAPPER.writeValueAsString(sortingFields);

            // Then - Wait for ClickHouse and verify sorting
            //Awaitility.await().pollInterval(500, TimeUnit.MILLISECONDS).untilAsserted(() -> {
            var page = evaluatorsResourceClient.findEvaluatorPage(
                    projectId, null, null, sorting, 1, 10, WORKSPACE_NAME, API_KEY);

            assertThat(page.content()).hasSizeGreaterThanOrEqualTo(5);

            // Extract the values and verify they're sorted correctly
            var actualValues = page.content().stream()
                    .filter(e -> evaluators.stream().anyMatch(ev -> ev.getName().equals(e.getName())))
                    .limit(5)
                    .map(extractor)
                    .toList();

            var expectedValues = new ArrayList<>(actualValues);
            if (direction.equals("ASC")) {
                expectedValues.sort(Comparator.naturalOrder());
            } else {
                expectedValues.sort(Comparator.reverseOrder());
            }

            assertThat(actualValues).isEqualTo(expectedValues);
            //});
        }

        static Stream<Arguments> sortingTestCases() {
            return Stream.of(
                    // Name sorting
                    Arguments.of(
                            "name", "ASC",
                            (Function<AutomationRuleEvaluator<?, ?>, Comparable>) e -> e.getName()),
                    Arguments.of(
                            "name", "DESC",
                            (Function<AutomationRuleEvaluator<?, ?>, Comparable>) e -> e.getName()),

                    // Type sorting
                    Arguments.of(
                            "type", "ASC",
                            (Function<AutomationRuleEvaluator<?, ?>, Comparable>) e -> e.getType()
                                    .name()),
                    Arguments.of(
                            "type", "DESC",
                            (Function<AutomationRuleEvaluator<?, ?>, Comparable>) e -> e.getType()
                                    .name()),

                    // Sampling rate sorting
                    Arguments.of(
                            "sampling_rate", "ASC",
                            (Function<AutomationRuleEvaluator<?, ?>, Comparable>) e -> e
                                    .getSamplingRate()),
                    Arguments.of(
                            "sampling_rate", "DESC",
                            (Function<AutomationRuleEvaluator<?, ?>, Comparable>) e -> e
                                    .getSamplingRate()),

                    // Enabled sorting
                    Arguments.of(
                            "enabled", "ASC",
                            (Function<AutomationRuleEvaluator<?, ?>, Comparable>) e -> e.isEnabled()
                                    ? 1
                                    : 0),
                    Arguments.of(
                            "enabled", "DESC",
                            (Function<AutomationRuleEvaluator<?, ?>, Comparable>) e -> e.isEnabled()
                                    ? 1
                                    : 0),

                    // Created at sorting
                    Arguments.of(
                            "created_at", "ASC",
                            (Function<AutomationRuleEvaluator<?, ?>, Comparable>) e -> e.getCreatedAt()
                                    .toEpochMilli()),
                    Arguments.of(
                            "created_at", "DESC",
                            (Function<AutomationRuleEvaluator<?, ?>, Comparable>) e -> e.getCreatedAt()
                                    .toEpochMilli()),

                    // Last updated at sorting
                    Arguments.of(
                            "last_updated_at", "ASC",
                            (Function<AutomationRuleEvaluator<?, ?>, Comparable>) e -> e
                                    .getLastUpdatedAt().toEpochMilli()),
                    Arguments.of(
                            "last_updated_at", "DESC",
                            (Function<AutomationRuleEvaluator<?, ?>, Comparable>) e -> e
                                    .getLastUpdatedAt().toEpochMilli()),

                    // ID sorting
                    Arguments.of(
                            "id", "ASC",
                            (Function<AutomationRuleEvaluator<?, ?>, Comparable>) e -> e.getId()
                                    .toString()),
                    Arguments.of(
                            "id", "DESC",
                            (Function<AutomationRuleEvaluator<?, ?>, Comparable>) e -> e.getId()
                                    .toString()),

                    // Project ID sorting
                    Arguments.of(
                            "project_id", "ASC",
                            (Function<AutomationRuleEvaluator<?, ?>, Comparable>) e -> e.getProjects().stream()
                                    .map(ProjectReference::projectId).collect(Collectors.toSet())
                                    .toString()),
                    Arguments.of(
                            "project_id", "DESC",
                            (Function<AutomationRuleEvaluator<?, ?>, Comparable>) e -> e.getProjects().stream()
                                    .map(ProjectReference::projectId).collect(Collectors.toSet())
                                    .toString()),

                    // Created by sorting
                    Arguments.of(
                            "created_by", "ASC",
                            (Function<AutomationRuleEvaluator<?, ?>, Comparable>) e -> e
                                    .getCreatedBy()),
                    Arguments.of(
                            "created_by", "DESC",
                            (Function<AutomationRuleEvaluator<?, ?>, Comparable>) e -> e
                                    .getCreatedBy()),

                    // Last updated by sorting
                    Arguments.of(
                            "last_updated_by", "ASC",
                            (Function<AutomationRuleEvaluator<?, ?>, Comparable>) e -> e
                                    .getLastUpdatedBy()),
                    Arguments.of(
                            "last_updated_by", "DESC",
                            (Function<AutomationRuleEvaluator<?, ?>, Comparable>) e -> e
                                    .getLastUpdatedBy()));
        }

        @Test
        @DisplayName("Verify sortable_by field is returned")
        void verifySortableByField() {
            // Given
            var projectId = projectResourceClient.createProject(UUID.randomUUID().toString(), API_KEY, WORKSPACE_NAME);

            var evaluator = factory.manufacturePojo(AutomationRuleEvaluatorLlmAsJudge.class).toBuilder()
                    .projectIds(Set.of(projectId))
                    .build();
            evaluatorsResourceClient.createEvaluator(evaluator, WORKSPACE_NAME, API_KEY);

            // When
            var page = evaluatorsResourceClient.findEvaluatorPage(
                    projectId, null, null, null, 1, 10, WORKSPACE_NAME, API_KEY);

            // Then
            assertThat(page.sortableBy()).isNotNull();
            assertThat(page.sortableBy()).contains(
                    "id", "name", "type", "enabled", "sampling_rate",
                    // Note: project_id and project_name removed - rules can have multiple projects now
                    "created_at", "last_updated_at", "created_by", "last_updated_by");
        }
    }

    @Nested
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    @DisplayName("List Filtering Functionality")
    class ListFilteringFunctionality {

        @ParameterizedTest(name = "Filter by {0} with operator {1}")
        @MethodSource("filteringTestCases")
        @DisplayName("Filter automation rules by various fields")
        void filterByField(String fieldName, String operator, String description)
                throws JsonProcessingException, InterruptedException {
            // Given
            var projectId = projectResourceClient.createProject(UUID.randomUUID().toString(), API_KEY, WORKSPACE_NAME);

            final String filterValue;
            final UUID expectedId;

            if (fieldName.equals("id")) {
                // Test ID filtering
                var evaluator = factory.manufacturePojo(AutomationRuleEvaluatorLlmAsJudge.class).toBuilder()
                        .projectIds(Set.of(projectId))
                        .build();
                var id = evaluatorsResourceClient.createEvaluator(evaluator, WORKSPACE_NAME, API_KEY);
                filterValue = id.toString();
                expectedId = id;

            } else if (fieldName.equals("name")) {
                // Test Name filtering
                var uniqueName = "unique-name-" + RandomStringUtils.secure().nextAlphanumeric(10);
                var evaluator = factory.manufacturePojo(AutomationRuleEvaluatorLlmAsJudge.class).toBuilder()
                        .name(uniqueName)
                        .projectIds(Set.of(projectId))
                        .build();
                expectedId = evaluatorsResourceClient.createEvaluator(evaluator, WORKSPACE_NAME, API_KEY);
                filterValue = "unique-name-";

            } else if (fieldName.equals("created_by")) {
                // Test Created By filtering
                var evaluator = factory.manufacturePojo(AutomationRuleEvaluatorLlmAsJudge.class).toBuilder()
                        .projectIds(Set.of(projectId))
                        .build();
                evaluatorsResourceClient.createEvaluator(evaluator, WORKSPACE_NAME, API_KEY);
                filterValue = "test";
                expectedId = null;

            } else if (fieldName.equals("created_at")) {
                // Test Created At filtering
                var evaluator1 = factory.manufacturePojo(AutomationRuleEvaluatorLlmAsJudge.class).toBuilder()
                        .projectIds(Set.of(projectId))
                        .build();
                evaluatorsResourceClient.createEvaluator(evaluator1, WORKSPACE_NAME, API_KEY);

                var timestamp = Instant.now();
                Thread.sleep(1000);

                var evaluator2 = factory.manufacturePojo(AutomationRuleEvaluatorLlmAsJudge.class).toBuilder()
                        .projectIds(Set.of(projectId))
                        .build();
                expectedId = evaluatorsResourceClient.createEvaluator(evaluator2, WORKSPACE_NAME, API_KEY);
                filterValue = timestamp.toString();

            } else { // last_updated_at
                // Test Last Updated At filtering
                var timestamp = Instant.now().minusSeconds(10);
                var evaluator = factory.manufacturePojo(AutomationRuleEvaluatorLlmAsJudge.class).toBuilder()
                        .projectIds(Set.of(projectId))
                        .build();
                expectedId = evaluatorsResourceClient.createEvaluator(evaluator, WORKSPACE_NAME, API_KEY);
                filterValue = timestamp.toString();
            }

            // When
            var filterFields = List.of(Map.of("field", fieldName, "operator", operator, "value", filterValue));
            String filters = OBJECT_MAPPER.writeValueAsString(filterFields);
            var page = evaluatorsResourceClient.findEvaluatorPage(
                    projectId, null, filters, null, 1, 10, WORKSPACE_NAME, API_KEY);

            // Then
            assertThat(page).isNotNull();
            assertThat(page.content()).isNotNull();

            if (fieldName.equals("id") && operator.equals("=")) {
                assertThat(page.content()).hasSize(1);
                assertThat(page.content().get(0).getId()).isEqualTo(expectedId);
            } else if (expectedId != null && !fieldName.equals("created_by")) {
                assertThat(page.content()).hasSizeGreaterThanOrEqualTo(1);
                assertThat(page.content()).anyMatch(e -> e.getId().equals(expectedId));
            } else {
                // For created_by, just verify API accepts the filter
                assertThat(page.sortableBy()).isNotNull();
            }
        }

        static Stream<Arguments> filteringTestCases() {
            return Stream.of(
                    // ID filtering
                    Arguments.of("id", "=", "Filter by exact ID"),

                    // Name filtering
                    Arguments.of("name", "contains", "Filter by name contains"),

                    // Created by filtering
                    Arguments.of("created_by", "contains",
                            "Filter by created_by contains"),

                    // Created at filtering
                    Arguments.of("created_at", ">",
                            "Filter by created_at greater than"),

                    // Last updated at filtering
                    Arguments.of("last_updated_at", ">=",
                            "Filter by last_updated_at greater than or equal"));
        }

        @org.junit.jupiter.api.Disabled("Project name filtering no longer supported - rules can have multiple projects")
        @ParameterizedTest(name = "Filter by project name with operator: {0}")
        @MethodSource("projectNameFilteringTestCases")
        @DisplayName("Filter automation rules by project name with various operators")
        void filterByProjectName(String operator, String matchingPrefix, String nonMatchingPrefix,
                Predicate<String> matchPredicate) throws JsonProcessingException {
            // Given
            var projectName1 = matchingPrefix + RandomStringUtils.secure().nextAlphanumeric(10);
            var projectName2 = nonMatchingPrefix + RandomStringUtils.secure().nextAlphanumeric(10);

            var projectId1 = projectResourceClient.createProject(projectName1, API_KEY, WORKSPACE_NAME);
            var projectId2 = projectResourceClient.createProject(projectName2, API_KEY, WORKSPACE_NAME);

            var evaluator1 = factory.manufacturePojo(AutomationRuleEvaluatorLlmAsJudge.class).toBuilder()
                    .projectIds(Set.of(projectId1))
                    .build();
            var evaluator2 = factory.manufacturePojo(AutomationRuleEvaluatorLlmAsJudge.class).toBuilder()
                    .projectIds(Set.of(projectId2))
                    .build();

            var id1 = evaluatorsResourceClient.createEvaluator(evaluator1, WORKSPACE_NAME, API_KEY);
            evaluatorsResourceClient.createEvaluator(evaluator2, WORKSPACE_NAME, API_KEY);

            // When - Filter by project name with given operator
            var filterValue = operator.equals("=") ? projectName1 : matchingPrefix;
            var filterFields = List.of(Map.of(
                    "field", "project_name",
                    "operator", operator,
                    "value", filterValue));
            String filters = OBJECT_MAPPER.writeValueAsString(filterFields);
            var page = evaluatorsResourceClient.findEvaluatorPage(
                    (UUID) null, null, filters, null, 1, 10, WORKSPACE_NAME, API_KEY);

            // Then - Find the matching evaluator
            assertThat(page.content()).hasSizeGreaterThanOrEqualTo(1);
            var matchingEvaluators = page.content().stream()
                    .filter(e -> e.getId().equals(id1))
                    .toList();
            assertThat(matchingEvaluators).hasSize(1);
            assertThat(matchingEvaluators.get(0).getProjects().stream().map(ProjectReference::projectId)
                    .collect(Collectors.toSet())).containsExactly(projectId1);
        }

        static Stream<Arguments> projectNameFilteringTestCases() {
            return Stream.of(
                    Arguments.of(
                            "contains",
                            "test-project-",
                            "other-project-",
                            (Predicate<String>) name -> name.contains("test-project-")),
                    Arguments.of(
                            "=",
                            "exact-match-",
                            "different-name-",
                            (Predicate<String>) name -> name.startsWith("exact-match-")),
                    Arguments.of(
                            "starts_with",
                            "prefix-",
                            "other-",
                            (Predicate<String>) name -> name.startsWith("prefix-")));
        }
    }

    @Nested
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    @DisplayName("Pagination Functionality")
    class PaginationFunctionality {

        @ParameterizedTest(name = "Fetch page {0} with page size {1}, expecting {2} items")
        @MethodSource("paginationTestCases")
        @DisplayName("Fetch evaluators using pagination")
        void paginationTest(int pageNumber, int pageSize, int expectedItemsOnPage, String description) {
            // Given
            var projectId = projectResourceClient.createProject(UUID.randomUUID().toString(), API_KEY, WORKSPACE_NAME);

            var totalItems = 25;
            var evaluators = IntStream.range(0, totalItems)
                    .mapToObj(i -> factory.manufacturePojo(AutomationRuleEvaluatorLlmAsJudge.class).toBuilder()
                            .name("evaluator-" + i)
                            .projectIds(Set.of(projectId))
                            .build())
                    .toList();

            evaluators.forEach(ev -> evaluatorsResourceClient.createEvaluator(ev, WORKSPACE_NAME, API_KEY));

            // When - Fetch the specified page
            var page = evaluatorsResourceClient.findEvaluatorPage(
                    projectId, null, null, null, pageNumber, pageSize, WORKSPACE_NAME, API_KEY);

            // Then
            assertThat(page.page()).isEqualTo(pageNumber);
            assertThat(page.size()).isEqualTo(expectedItemsOnPage);
            assertThat(page.total()).isEqualTo(totalItems);
            assertThat(page.content()).hasSize(expectedItemsOnPage);
        }

        static Stream<Arguments> paginationTestCases() {
            return Stream.of(
                    // pageNumber, pageSize, expectedItemsOnPage, description
                    Arguments.of(1, 10, 10, "First page with 10 items"),
                    Arguments.of(2, 10, 10, "Second page with 10 items"),
                    Arguments.of(3, 10, 5, "Last page with 5 items"));
        }
    }

    @Nested
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    @DisplayName("ProjectId Filtering Functionality")
    class ProjectIdFilteringFunctionality {

        @Test
        @DisplayName("Filter evaluators by single projectId")
        void filterBySingleProjectId() {
            // Given
            var projectId1 = projectResourceClient.createProject(UUID.randomUUID().toString(), API_KEY, WORKSPACE_NAME);
            var projectId2 = projectResourceClient.createProject(UUID.randomUUID().toString(), API_KEY, WORKSPACE_NAME);

            var evaluator1 = factory.manufacturePojo(AutomationRuleEvaluatorLlmAsJudge.class).toBuilder()
                    .projectIds(Set.of(projectId1))
                    .build();
            var evaluator2 = factory.manufacturePojo(AutomationRuleEvaluatorLlmAsJudge.class).toBuilder()
                    .projectIds(Set.of(projectId2))
                    .build();

            var id1 = evaluatorsResourceClient.createEvaluator(evaluator1, WORKSPACE_NAME, API_KEY);
            evaluatorsResourceClient.createEvaluator(evaluator2, WORKSPACE_NAME, API_KEY);

            // When - Filter by projectId1
            var page = evaluatorsResourceClient.findEvaluatorPage(
                    projectId1, null, null, null, 1, 10, WORKSPACE_NAME, API_KEY);

            // Then - Only evaluator1 should be returned
            assertThat(page.content()).hasSizeGreaterThanOrEqualTo(1);
            var matchingEvaluators = page.content().stream()
                    .filter(e -> e.getId().equals(id1))
                    .toList();
            assertThat(matchingEvaluators).hasSize(1);
            assertThat(matchingEvaluators.get(0).getProjects().stream().map(ProjectReference::projectId)
                    .collect(Collectors.toSet())).contains(projectId1); // projectIds is a Set, not a single value
        }

        @Test
        @DisplayName("Filter evaluators across all projects when projectId is null")
        void filterAcrossAllProjects() {
            // Given
            var projectId1 = projectResourceClient.createProject(UUID.randomUUID().toString(), API_KEY, WORKSPACE_NAME);
            var projectId2 = projectResourceClient.createProject(UUID.randomUUID().toString(), API_KEY, WORKSPACE_NAME);

            var evaluator1 = factory.manufacturePojo(AutomationRuleEvaluatorLlmAsJudge.class).toBuilder()
                    .name("unique-eval-1-" + RandomStringUtils.secure().nextAlphanumeric(10))
                    .projectIds(Set.of(projectId1))
                    .build();
            var evaluator2 = factory.manufacturePojo(AutomationRuleEvaluatorLlmAsJudge.class).toBuilder()
                    .name("unique-eval-2-" + RandomStringUtils.secure().nextAlphanumeric(10))
                    .projectIds(Set.of(projectId2))
                    .build();

            var id1 = evaluatorsResourceClient.createEvaluator(evaluator1, WORKSPACE_NAME, API_KEY);
            var id2 = evaluatorsResourceClient.createEvaluator(evaluator2, WORKSPACE_NAME, API_KEY);

            // When - Query all projects (null projectId)
            var page = evaluatorsResourceClient.findEvaluatorPage(
                    (UUID) null, null, null, null, 1, 100, WORKSPACE_NAME, API_KEY);

            // Then - Both evaluators should be returned
            var evaluatorIds = page.content().stream().map(AutomationRuleEvaluator::getId).toList();
            assertThat(evaluatorIds).contains(id1, id2);
        }
    }

    @Nested
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    @DisplayName("Combined Sorting and Filtering Functionality")
    class CombinedSortingAndFilteringFunctionality {

        @org.junit.jupiter.api.Disabled("Project name filtering no longer supported - rules can have multiple projects")
        @Test
        @DisplayName("Filter by project name and sort by name ascending")
        void filterAndSort() throws JsonProcessingException {
            // Given
            var projectName = "test-project-" + RandomStringUtils.secure().nextAlphanumeric(10);
            var projectId = projectResourceClient.createProject(projectName, API_KEY, WORKSPACE_NAME);

            var evaluators = IntStream.range(0, 5)
                    .mapToObj(i -> factory.manufacturePojo(AutomationRuleEvaluatorLlmAsJudge.class).toBuilder()
                            .name("eval-" + (char) ('e' - i) + "-" + RandomStringUtils.secure().nextAlphanumeric(5)) // e, d, c, b, a
                            .projectIds(Set.of(projectId))
                            .build())
                    .toList();

            evaluators.forEach(ev -> evaluatorsResourceClient.createEvaluator(ev, WORKSPACE_NAME, API_KEY));

            // When - Filter by project name and sort by name ASC
            var filterFields = List.of(Map.of(
                    "field", "project_name",
                    "operator", "contains",
                    "value", "test-project"));
            String filters = OBJECT_MAPPER.writeValueAsString(filterFields);

            var sortingFields = List.of(Map.of("field", "name", "direction", "ASC"));
            String sorting = OBJECT_MAPPER.writeValueAsString(sortingFields);

            var page = evaluatorsResourceClient.findEvaluatorPage(
                    (UUID) null, null, filters, sorting, 1, 10, WORKSPACE_NAME, API_KEY);

            // Then - Results should be filtered and sorted
            assertThat(page.content()).hasSizeGreaterThanOrEqualTo(5);
            var matchingEvaluators = page.content().stream()
                    .filter(e -> evaluators.stream().anyMatch(ev -> ev.getName().equals(e.getName())))
                    .limit(5)
                    .toList();

            assertThat(matchingEvaluators).hasSize(5);
            // Verify they're sorted by name (should be alphabetically: eval-a, eval-b, eval-c, eval-d, eval-e)
            for (int i = 0; i < matchingEvaluators.size() - 1; i++) {
                assertThat(matchingEvaluators.get(i).getName())
                        .isLessThan(matchingEvaluators.get(i + 1).getName());
            }
        }
    }

    @Nested
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    @DisplayName("Filter Functionality")
    class FilterFunctionality {

        @Test
        void createAndGetEvaluatorWithFilters() {
            // Given
            var projectId = projectResourceClient.createProject(UUID.randomUUID().toString(), API_KEY, WORKSPACE_NAME);
            List<TraceFilter> filters = List.of(
                    TraceFilter.builder()
                            .field(TraceField.NAME)
                            .operator(Operator.CONTAINS)
                            .value("test")
                            .build(),
                    TraceFilter.builder()
                            .field(TraceField.TOTAL_ESTIMATED_COST)
                            .operator(Operator.GREATER_THAN)
                            .value("0.01")
                            .build());

            var automationRuleEvaluator = factory.manufacturePojo(AutomationRuleEvaluatorLlmAsJudge.class)
                    .toBuilder()
                    .filters(filters)
                    .projectIds(Set.of(projectId))
                    .build();

            // When
            var id = evaluatorsResourceClient.createEvaluator(automationRuleEvaluator, WORKSPACE_NAME, API_KEY);

            // Then
            try (var actualResponse = evaluatorsResourceClient.getEvaluator(
                    id, null, WORKSPACE_NAME, API_KEY, HttpStatus.SC_OK)) {

                AutomationRuleEvaluator<AutomationRuleEvaluatorLlmAsJudge, TraceFilter> actualAutomationRuleEvaluator = actualResponse
                        .readEntity(AutomationRuleEvaluator.class);
                assertThat(actualAutomationRuleEvaluator.getFilters()).hasSize(2);
                assertThat(actualAutomationRuleEvaluator.getFilters())
                        .usingRecursiveFieldByFieldElementComparator()
                        .containsExactlyElementsOf(filters);
            }
        }

        @Test
        void createEvaluatorWithEmptyFilters() {
            // Given
            var projectId = projectResourceClient.createProject(UUID.randomUUID().toString(), API_KEY, WORKSPACE_NAME);
            List<TraceFilter> emptyFilters = List.of();
            @SuppressWarnings("unchecked")
            var automationRuleEvaluator = factory.manufacturePojo(AutomationRuleEvaluatorLlmAsJudge.class)
                    .toBuilder()
                    .filters(emptyFilters)
                    .projectIds(Set.of(projectId))
                    .build();

            // When
            var id = evaluatorsResourceClient.createEvaluator(automationRuleEvaluator, WORKSPACE_NAME, API_KEY);

            // Then
            try (var actualResponse = evaluatorsResourceClient.getEvaluator(
                    id, null, WORKSPACE_NAME, API_KEY, HttpStatus.SC_OK)) {

                var actualAutomationRuleEvaluator = actualResponse.readEntity(AutomationRuleEvaluator.class);
                assertThat(actualAutomationRuleEvaluator.getFilters()).isEmpty();
            }
        }

        @Test
        void updateEvaluatorWithFilters() {
            // Given
            var projectId = projectResourceClient.createProject(UUID.randomUUID().toString(), API_KEY, WORKSPACE_NAME);
            List<TraceFilter> initialFilters = List.of(
                    TraceFilter.builder()
                            .field(TraceField.NAME)
                            .operator(Operator.EQUAL)
                            .value("old_name")
                            .build());

            @SuppressWarnings("unchecked")
            AutomationRuleEvaluatorLlmAsJudge automationRuleEvaluator = factory
                    .manufacturePojo(AutomationRuleEvaluatorLlmAsJudge.class)
                    .toBuilder()
                    .filters(initialFilters)
                    .projectIds(Set.of(projectId))
                    .build();
            UUID id = evaluatorsResourceClient.createEvaluator(automationRuleEvaluator, WORKSPACE_NAME, API_KEY);

            List<TraceFilter> updatedFilters = List.of(
                    TraceFilter.builder()
                            .field(TraceField.NAME)
                            .operator(Operator.CONTAINS)
                            .value("new_name")
                            .build(),
                    TraceFilter.builder()
                            .field(TraceField.TAGS)
                            .operator(Operator.CONTAINS)
                            .value("production")
                            .build());

            @SuppressWarnings("unchecked")
            AutomationRuleEvaluatorUpdateLlmAsJudge updateRequest = factory
                    .manufacturePojo(AutomationRuleEvaluatorUpdateLlmAsJudge.class)
                    .toBuilder()
                    .projectIds(Set.of(projectId))
                    .filters(updatedFilters)
                    .build();

            // When
            try (var actualResponse = evaluatorsResourceClient.updateEvaluator(
                    id, WORKSPACE_NAME, updateRequest, API_KEY, HttpStatus.SC_NO_CONTENT)) {
                assertThat(actualResponse.hasEntity()).isFalse();
            }

            // Then
            try (var actualResponse = evaluatorsResourceClient.getEvaluator(
                    id, null, WORKSPACE_NAME, API_KEY, HttpStatus.SC_OK)) {

                var actualAutomationRuleEvaluator = actualResponse.readEntity(AutomationRuleEvaluator.class);
                assertThat(actualAutomationRuleEvaluator.getFilters()).hasSize(2);
                assertThat(actualAutomationRuleEvaluator.getFilters())
                        .usingRecursiveFieldByFieldElementComparator()
                        .containsExactlyElementsOf(updatedFilters);
            }
        }

        Stream<Arguments> evaluatorTypesWithFilters() {
            return Stream.of(
                    Arguments.of(
                            AutomationRuleEvaluatorLlmAsJudge.class,
                            List.of(
                                    TraceFilter.builder()
                                            .field(TraceField.NAME)
                                            .operator(Operator.CONTAINS)
                                            .value("test")
                                            .build(),
                                    TraceFilter.builder()
                                            .field(TraceField.FEEDBACK_SCORES)
                                            .key("relevance")
                                            .operator(Operator.GREATER_THAN)
                                            .value("0.8")
                                            .build())),
                    Arguments.of(
                            AutomationRuleEvaluatorUserDefinedMetricPython.class,
                            List.of(
                                    TraceFilter.builder()
                                            .field(TraceField.NAME)
                                            .operator(Operator.CONTAINS)
                                            .value("test")
                                            .build(),
                                    TraceFilter.builder()
                                            .field(TraceField.FEEDBACK_SCORES)
                                            .key("relevance")
                                            .operator(Operator.GREATER_THAN)
                                            .value("0.8")
                                            .build())),
                    Arguments.of(
                            AutomationRuleEvaluatorTraceThreadLlmAsJudge.class,
                            List.of(
                                    TraceThreadFilter.builder()
                                            .field(TraceThreadField.FIRST_MESSAGE)
                                            .operator(Operator.CONTAINS)
                                            .value("test")
                                            .build(),
                                    TraceThreadFilter.builder()
                                            .field(TraceThreadField.FEEDBACK_SCORES)
                                            .key("relevance")
                                            .operator(Operator.GREATER_THAN)
                                            .value("0.8")
                                            .build())),
                    Arguments.of(
                            AutomationRuleEvaluatorTraceThreadUserDefinedMetricPython.class,
                            List.of(
                                    TraceThreadFilter.builder()
                                            .field(TraceThreadField.FIRST_MESSAGE)
                                            .operator(Operator.CONTAINS)
                                            .value("test")
                                            .build(),
                                    TraceThreadFilter.builder()
                                            .field(TraceThreadField.FEEDBACK_SCORES)
                                            .key("relevance")
                                            .operator(Operator.GREATER_THAN)
                                            .value("0.8")
                                            .build())),
                    Arguments.of(
                            AutomationRuleEvaluatorSpanLlmAsJudge.class,
                            List.of(
                                    SpanFilter.builder()
                                            .field(SpanField.NAME)
                                            .operator(Operator.CONTAINS)
                                            .value("test")
                                            .build(),
                                    SpanFilter.builder()
                                            .field(SpanField.FEEDBACK_SCORES)
                                            .key("relevance")
                                            .operator(Operator.GREATER_THAN)
                                            .value("0.8")
                                            .build())));
        }

        @ParameterizedTest
        @MethodSource("evaluatorTypesWithFilters")
        void createEvaluatorWithFiltersForAllTypes(Class<? extends AutomationRuleEvaluator<?, ?>> evaluatorClass,
                List<?> filters) {
            // Given
            var projectId = projectResourceClient.createProject(UUID.randomUUID().toString(), API_KEY, WORKSPACE_NAME);
            AutomationRuleEvaluator<?, ?> automationRuleEvaluator = factory
                    .manufacturePojo(evaluatorClass)
                    .toBuilder()
                    .filters((List) filters)
                    .projectIds(Set.of(projectId))
                    .build();

            // When
            UUID id = evaluatorsResourceClient.createEvaluator(automationRuleEvaluator, WORKSPACE_NAME, API_KEY);

            // Then
            try (var actualResponse = evaluatorsResourceClient.getEvaluator(
                    id, null, WORKSPACE_NAME, API_KEY, HttpStatus.SC_OK)) {

                var actualAutomationRuleEvaluator = actualResponse.readEntity(AutomationRuleEvaluator.class);
                assertThat(actualAutomationRuleEvaluator.getFilters()).hasSize(2);
                assertThat(actualAutomationRuleEvaluator.getFilters())
                        .usingRecursiveFieldByFieldElementComparator()
                        .containsExactlyElementsOf(filters);
            }
        }

        @Test
        void createEvaluatorWithComplexFilters() {
            // Given
            var projectId = projectResourceClient.createProject(UUID.randomUUID().toString(), API_KEY, WORKSPACE_NAME);
            List<TraceFilter> complexFilters = List.of(
                    TraceFilter.builder()
                            .field(TraceField.INPUT)
                            .key("nested.query")
                            .operator(Operator.CONTAINS)
                            .value("machine learning")
                            .build(),
                    TraceFilter.builder()
                            .field(TraceField.METADATA)
                            .key("llm_config.model")
                            .operator(Operator.EQUAL)
                            .value("gpt-4")
                            .build(),
                    TraceFilter.builder()
                            .field(TraceField.USAGE_TOTAL_TOKENS)
                            .operator(Operator.LESS_THAN)
                            .value("1000")
                            .build());

            @SuppressWarnings("unchecked")
            AutomationRuleEvaluatorLlmAsJudge automationRuleEvaluator = factory
                    .manufacturePojo(AutomationRuleEvaluatorLlmAsJudge.class)
                    .toBuilder()
                    .filters(complexFilters)
                    .projectIds(Set.of(projectId))
                    .build();

            // When
            UUID id = evaluatorsResourceClient.createEvaluator(automationRuleEvaluator, WORKSPACE_NAME, API_KEY);

            // Then
            try (var actualResponse = evaluatorsResourceClient.getEvaluator(
                    id, null, WORKSPACE_NAME, API_KEY, HttpStatus.SC_OK)) {

                var actualAutomationRuleEvaluator = actualResponse.readEntity(AutomationRuleEvaluator.class);
                assertThat(actualAutomationRuleEvaluator.getFilters()).hasSize(3);
                assertThat(actualAutomationRuleEvaluator.getFilters())
                        .usingRecursiveFieldByFieldElementComparator()
                        .containsExactlyElementsOf(complexFilters);
            }
        }
    }

    @Nested
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    @DisplayName("Multi-Project Automation Rules:")
    class MultiProjectAutomationRules {

        private UUID projectId1;
        private UUID projectId2;
        private UUID projectId3;

        @BeforeAll
        void setUp() {
            // Create test projects and capture their IDs
            projectId1 = projectResourceClient.createProject(UUID.randomUUID().toString(), API_KEY, WORKSPACE_NAME);
            projectId2 = projectResourceClient.createProject(UUID.randomUUID().toString(), API_KEY, WORKSPACE_NAME);
            projectId3 = projectResourceClient.createProject(UUID.randomUUID().toString(), API_KEY, WORKSPACE_NAME);
        }

        @Test
        @DisplayName("should create automation rule with multiple projects")
        void shouldCreateAutomationRuleWithMultipleProjects(LlmProviderFactory llmProviderFactory) {
            // Given
            var chatResponse = ChatResponse.builder().aiMessage(AiMessage.from(VALID_AI_MSG_TXT)).build();
            answerEveryJudgeCall(llmProviderFactory, invocationOnMock -> chatResponse);

            AutomationRuleEvaluatorLlmAsJudge evaluator = factory
                    .manufacturePojo(AutomationRuleEvaluatorLlmAsJudge.class)
                    .toBuilder()
                    .projectIds(Set.of(projectId1, projectId2)) // Already UUIDs, no conversion needed
                    .build();

            // When
            UUID ruleId = evaluatorsResourceClient.createEvaluator(evaluator, WORKSPACE_NAME, API_KEY);

            // Then
            try (var actualResponse = evaluatorsResourceClient.getEvaluator(
                    ruleId, null, WORKSPACE_NAME, API_KEY, HttpStatus.SC_OK)) {

                AutomationRuleEvaluator<?, ?> actualEvaluator = actualResponse
                        .readEntity(AutomationRuleEvaluator.class);
                assertThat(actualEvaluator.getProjects().stream().map(ProjectReference::projectId)
                        .collect(Collectors.toSet())).hasSize(2);
                assertThat(actualEvaluator.getProjects().stream().map(ProjectReference::projectId)
                        .collect(Collectors.toSet()))
                        .containsExactlyInAnyOrder(projectId1, projectId2); // Already UUIDs
            }
        }

        @Test
        @DisplayName("should update automation rule to different set of projects")
        void shouldUpdateAutomationRuleToDifferentSetOfProjects(LlmProviderFactory llmProviderFactory) {
            // Given - Create rule with 2 projects
            var chatResponse = ChatResponse.builder().aiMessage(AiMessage.from(VALID_AI_MSG_TXT)).build();
            answerEveryJudgeCall(llmProviderFactory, invocationOnMock -> chatResponse);

            AutomationRuleEvaluatorLlmAsJudge evaluator = factory
                    .manufacturePojo(AutomationRuleEvaluatorLlmAsJudge.class)
                    .toBuilder()
                    .projectIds(Set.of(projectId1, projectId2))
                    .build();

            UUID ruleId = evaluatorsResourceClient.createEvaluator(evaluator, WORKSPACE_NAME, API_KEY);

            // When - Update to 3 different projects
            AutomationRuleEvaluatorUpdateLlmAsJudge update = AutomationRuleEvaluatorUpdateLlmAsJudge.builder()
                    .name("Updated Rule")
                    .samplingRate(0.5f)
                    .enabled(true)
                    .filters(List.of())
                    .projectIds(Set.of(projectId2, projectId3))
                    .code(evaluator.getCode())
                    .build();

            evaluatorsResourceClient.updateEvaluator(ruleId, WORKSPACE_NAME, update, API_KEY, HttpStatus.SC_NO_CONTENT);

            // Then
            try (var actualResponse = evaluatorsResourceClient.getEvaluator(
                    ruleId, null, WORKSPACE_NAME, API_KEY, HttpStatus.SC_OK)) {

                AutomationRuleEvaluator<?, ?> actualEvaluator = actualResponse
                        .readEntity(AutomationRuleEvaluator.class);
                assertThat(actualEvaluator.getProjects().stream().map(ProjectReference::projectId)
                        .collect(Collectors.toSet())).hasSize(2);
                assertThat(actualEvaluator.getProjects().stream().map(ProjectReference::projectId)
                        .collect(Collectors.toSet()))
                        .containsExactlyInAnyOrder(projectId2, projectId3);
                assertThat(actualEvaluator.getName()).isEqualTo("Updated Rule");
            }
        }

        @Test
        @DisplayName("should allow same projects for different rules")
        void shouldAllowSameProjectsForDifferentRules(LlmProviderFactory llmProviderFactory) {
            // Given - Same project set for both rules
            var chatResponse = ChatResponse.builder().aiMessage(AiMessage.from(VALID_AI_MSG_TXT)).build();
            answerEveryJudgeCall(llmProviderFactory, invocationOnMock -> chatResponse);

            Set<UUID> sharedProjects = Set.of(projectId1, projectId2);

            AutomationRuleEvaluatorLlmAsJudge evaluator1 = factory
                    .manufacturePojo(AutomationRuleEvaluatorLlmAsJudge.class)
                    .toBuilder()
                    .name("Rule 1")
                    .projectIds(sharedProjects)
                    .build();

            AutomationRuleEvaluatorLlmAsJudge evaluator2 = factory
                    .manufacturePojo(AutomationRuleEvaluatorLlmAsJudge.class)
                    .toBuilder()
                    .name("Rule 2")
                    .projectIds(sharedProjects)
                    .build();

            // When - Create both rules
            UUID ruleId1 = evaluatorsResourceClient.createEvaluator(evaluator1, WORKSPACE_NAME, API_KEY);
            UUID ruleId2 = evaluatorsResourceClient.createEvaluator(evaluator2, WORKSPACE_NAME, API_KEY);

            // Then - Both rules should be created successfully
            try (var response1 = evaluatorsResourceClient.getEvaluator(
                    ruleId1, null, WORKSPACE_NAME, API_KEY, HttpStatus.SC_OK)) {

                AutomationRuleEvaluator<?, ?> rule1 = response1.readEntity(AutomationRuleEvaluator.class);
                assertThat(rule1.getProjects().stream()
                        .map(ProjectReference::projectId)
                        .collect(Collectors.toSet()))
                        .containsExactlyInAnyOrderElementsOf(sharedProjects);
            }

            try (var response2 = evaluatorsResourceClient.getEvaluator(
                    ruleId2, null, WORKSPACE_NAME, API_KEY, HttpStatus.SC_OK)) {

                AutomationRuleEvaluator<?, ?> rule2 = response2.readEntity(AutomationRuleEvaluator.class);
                assertThat(rule2.getProjects().stream()
                        .map(ProjectReference::projectId)
                        .collect(Collectors.toSet()))
                        .containsExactlyInAnyOrderElementsOf(sharedProjects);
            }
        }

        @Test
        @DisplayName("should delete rule and remove all project associations")
        void shouldDeleteRuleAndRemoveAllProjectAssociations(LlmProviderFactory llmProviderFactory) {
            // Given - Create rule with multiple projects
            var chatResponse = ChatResponse.builder().aiMessage(AiMessage.from(VALID_AI_MSG_TXT)).build();
            answerEveryJudgeCall(llmProviderFactory, invocationOnMock -> chatResponse);

            AutomationRuleEvaluatorLlmAsJudge evaluator = factory
                    .manufacturePojo(AutomationRuleEvaluatorLlmAsJudge.class)
                    .toBuilder()
                    .projectIds(Set.of(
                            projectId1,
                            projectId2,
                            projectId3))
                    .build();

            UUID ruleId = evaluatorsResourceClient.createEvaluator(evaluator, WORKSPACE_NAME, API_KEY);

            // When - Delete the rule
            evaluatorsResourceClient.delete(null, WORKSPACE_NAME, API_KEY,
                    BatchDelete.builder().ids(Set.of(ruleId)).build(), HttpStatus.SC_NO_CONTENT);

            // Then - Rule should be deleted
            evaluatorsResourceClient.getEvaluator(ruleId, null, WORKSPACE_NAME, API_KEY, HttpStatus.SC_NOT_FOUND);
        }

        @Test
        @DisplayName("should handle single project case")
        void shouldHandleSingleProjectCase(LlmProviderFactory llmProviderFactory) {
            // Given
            var chatResponse = ChatResponse.builder().aiMessage(AiMessage.from(VALID_AI_MSG_TXT)).build();
            answerEveryJudgeCall(llmProviderFactory, invocationOnMock -> chatResponse);

            AutomationRuleEvaluatorLlmAsJudge evaluator = factory
                    .manufacturePojo(AutomationRuleEvaluatorLlmAsJudge.class)
                    .toBuilder()
                    .projectIds(Set.of(projectId1))
                    .build();

            // When
            UUID ruleId = evaluatorsResourceClient.createEvaluator(evaluator, WORKSPACE_NAME, API_KEY);

            // Then
            try (var actualResponse = evaluatorsResourceClient.getEvaluator(
                    ruleId, null, WORKSPACE_NAME, API_KEY, HttpStatus.SC_OK)) {

                AutomationRuleEvaluator<?, ?> actualEvaluator = actualResponse
                        .readEntity(AutomationRuleEvaluator.class);
                assertThat(actualEvaluator.getProjects().stream()
                        .map(ProjectReference::projectId)
                        .collect(Collectors.toSet())).hasSize(1);
                assertThat(actualEvaluator.getProjects().stream()
                        .map(ProjectReference::projectId)
                        .collect(Collectors.toSet())).containsExactly(projectId1);
            }
        }
    }
}
