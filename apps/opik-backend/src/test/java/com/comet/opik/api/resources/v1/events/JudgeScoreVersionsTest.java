package com.comet.opik.api.resources.v1.events;

import com.comet.opik.api.BatchDelete;
import com.comet.opik.api.DeleteFeedbackScore;
import com.comet.opik.api.FeedbackScoreItem.FeedbackScoreBatchItem;
import com.comet.opik.api.ManualEvaluationEntityType;
import com.comet.opik.api.ManualEvaluationRequest;
import com.comet.opik.api.PromptType;
import com.comet.opik.api.ScoreSource;
import com.comet.opik.api.Source;
import com.comet.opik.api.Trace;
import com.comet.opik.api.evaluators.AutomationRuleEvaluator;
import com.comet.opik.api.evaluators.AutomationRuleEvaluatorLlmAsJudge;
import com.comet.opik.api.evaluators.AutomationRuleEvaluatorLlmAsJudge.LlmAsJudgeCode;
import com.comet.opik.api.evaluators.AutomationRuleEvaluatorSpanLlmAsJudge;
import com.comet.opik.api.evaluators.AutomationRuleEvaluatorSpanLlmAsJudge.SpanLlmAsJudgeCode;
import com.comet.opik.api.evaluators.AutomationRuleEvaluatorTraceThreadLlmAsJudge;
import com.comet.opik.api.evaluators.AutomationRuleEvaluatorTraceThreadLlmAsJudge.TraceThreadLlmAsJudgeCode;
import com.comet.opik.api.evaluators.AutomationRuleEvaluatorType;
import com.comet.opik.api.evaluators.AutomationRuleEvaluatorUpdateLlmAsJudge;
import com.comet.opik.api.events.TraceToScoreLlmAsJudge;
import com.comet.opik.api.resources.utils.AuthTestUtils;
import com.comet.opik.api.resources.utils.ClickHouseContainerUtils;
import com.comet.opik.api.resources.utils.ClientSupportUtils;
import com.comet.opik.api.resources.utils.MigrationUtils;
import com.comet.opik.api.resources.utils.MySQLContainerUtils;
import com.comet.opik.api.resources.utils.RedisContainerUtils;
import com.comet.opik.api.resources.utils.TestDropwizardAppExtensionUtils.AppContextConfig;
import com.comet.opik.api.resources.utils.TestDropwizardAppExtensionUtils.CustomConfig;
import com.comet.opik.api.resources.utils.TestUtils;
import com.comet.opik.api.resources.utils.WireMockUtils;
import com.comet.opik.api.resources.utils.resources.AutomationRuleEvaluatorResourceClient;
import com.comet.opik.api.resources.utils.resources.ManualEvaluationResourceClient;
import com.comet.opik.api.resources.utils.resources.ProjectResourceClient;
import com.comet.opik.api.resources.utils.resources.TraceResourceClient;
import com.comet.opik.domain.IdGenerator;
import com.comet.opik.domain.TestIdGeneratorFactory;
import com.comet.opik.domain.evaluators.OnlineScorePublisher;
import com.comet.opik.domain.llm.ChatCompletionService;
import com.comet.opik.extensions.DropwizardAppExtensionProvider;
import com.comet.opik.extensions.RegisterApp;
import com.comet.opik.infrastructure.JudgeAlignmentConfig;
import com.comet.opik.infrastructure.OpikConfiguration;
import com.comet.opik.infrastructure.db.TransactionTemplateAsync;
import com.comet.opik.podam.PodamFactoryUtils;
import com.comet.opik.utils.JsonUtils;
import com.google.inject.AbstractModule;
import com.redis.testcontainers.RedisContainer;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.model.chat.response.ChatResponse;
import org.apache.commons.lang3.RandomStringUtils;
import org.apache.http.HttpStatus;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.Mockito;
import org.redisson.api.RedissonReactiveClient;
import org.redisson.client.codec.StringCodec;
import org.testcontainers.clickhouse.ClickHouseContainer;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.lifecycle.Startables;
import org.testcontainers.mysql.MySQLContainer;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import ru.vyarus.dropwizard.guice.test.ClientSupport;
import ru.vyarus.dropwizard.guice.test.jupiter.ext.TestDropwizardAppExtension;
import uk.co.jemos.podam.api.PodamFactory;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static com.comet.opik.api.resources.utils.TestDropwizardAppExtensionUtils.newTestDropwizardAppExtension;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Only the LLM is mocked. No endpoint returns the scores of each version yet, so they are read from ClickHouse. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(DropwizardAppExtensionProvider.class)
class JudgeScoreVersionsTest {

    private static final IdGenerator ID_GENERATOR = TestIdGeneratorFactory.create();
    private static final String JUDGE_STREAM = "stream_scoring_llm_as_judge";
    private static final String API_KEY = UUID.randomUUID().toString();
    private static final String WORKSPACE_NAME = "workspace-" + RandomStringUtils.secure().nextAlphanumeric(20);
    private static final String WORKSPACE_ID = UUID.randomUUID().toString();
    private static final String USER = "user-" + RandomStringUtils.secure().nextAlphanumeric(20);
    private static final String REVIEWER_API_KEY = UUID.randomUUID().toString();
    private static final String REVIEWER = "user-" + RandomStringUtils.secure().nextAlphanumeric(20);

    private static final String SCORE = "Relevance";
    private static final String CODE = """
            {
              "model": { "name": "gpt-4o", "temperature": 0.3 },
              "messages": [ { "role": "USER", "content": "%s" } ],
              %s
              "schema": [ { "name": "Relevance", "type": "DOUBLE", "description": "Relevance" } ]
            }
            """;
    private static final String VARIABLES = "\"variables\": { \"name\": \"input.name\" },";

    private final ChatCompletionService llm = Mockito.mock(ChatCompletionService.class);
    private final RedisContainer redis = RedisContainerUtils.newRedisContainer();
    private final MySQLContainer mysql = MySQLContainerUtils.newMySQLContainer();
    private final GenericContainer<?> zookeeper = ClickHouseContainerUtils.newZookeeperContainer();
    private final ClickHouseContainer clickHouse = ClickHouseContainerUtils.newClickHouseContainer(zookeeper);
    private final WireMockUtils.WireMockRuntime wireMock;

    @RegisterApp
    private final TestDropwizardAppExtension app;

    {
        Startables.deepStart(redis, mysql, clickHouse, zookeeper).join();
        wireMock = WireMockUtils.startWireMock();
        MigrationUtils.runMysqlDbMigration(mysql);
        MigrationUtils.runClickhouseDbMigration(clickHouse);

        app = newTestDropwizardAppExtension(AppContextConfig.builder()
                .jdbcUrl(mysql.getJdbcUrl())
                .databaseAnalyticsFactory(ClickHouseContainerUtils.newDatabaseAnalyticsFactory(clickHouse,
                        ClickHouseContainerUtils.DATABASE_NAME))
                .redisUrl(redis.getRedisURI())
                .runtimeInfo(wireMock.runtimeInfo())
                .modules(List.of(new AbstractModule() {
                    @Override
                    protected void configure() {
                        bind(ChatCompletionService.class).toInstance(llm);
                    }
                }))
                .customConfigs(List.of(
                        new CustomConfig("onlineScoring.poolingInterval", "100ms")))
                .build());
    }

    private final PodamFactory factory = PodamFactoryUtils.newPodamFactory();

    private AutomationRuleEvaluatorResourceClient evaluatorClient;
    private ManualEvaluationResourceClient evaluationClient;
    private ProjectResourceClient projectClient;
    private TraceResourceClient traceClient;
    private TransactionTemplateAsync clickHouseTemplate;
    private OnlineScorePublisher publisher;
    private RedissonReactiveClient redisClient;
    private JudgeAlignmentConfig judgeAlignment;

    private String projectName;
    private UUID projectId;

    @BeforeAll
    void setUpAll(ClientSupport client, TransactionTemplateAsync clickHouseTemplate, OnlineScorePublisher publisher,
            OpikConfiguration configuration, RedissonReactiveClient redisClient) {
        this.redisClient = redisClient;
        this.clickHouseTemplate = clickHouseTemplate;
        this.publisher = publisher;
        this.judgeAlignment = configuration.getJudgeAlignment();
        var baseUrl = TestUtils.getBaseUrl(client);
        ClientSupportUtils.config(client);
        AuthTestUtils.mockTargetWorkspace(wireMock.server(), API_KEY, WORKSPACE_NAME, WORKSPACE_ID, USER);
        AuthTestUtils.mockTargetWorkspace(wireMock.server(), REVIEWER_API_KEY, WORKSPACE_NAME, WORKSPACE_ID, REVIEWER);
        this.evaluatorClient = new AutomationRuleEvaluatorResourceClient(client, baseUrl);
        this.evaluationClient = new ManualEvaluationResourceClient(client, baseUrl);
        this.projectClient = new ProjectResourceClient(client, baseUrl, factory);
        this.traceClient = new TraceResourceClient(client, baseUrl);
    }

    @BeforeEach
    void setUp() {
        Mockito.reset(llm);
        judgeAlignment.setEnabledWorkspaces(Set.of(WORKSPACE_ID));
        projectName = "project-" + UUID.randomUUID();
        projectId = projectClient.createProject(projectName, API_KEY, WORKSPACE_NAME);
    }

    @AfterAll
    void tearDownAll() {
        wireMock.server().stop();
    }

    private record Row(UUID projectId, UUID ruleId, int version, UUID traceId,
            String name, BigDecimal value, String reason, String author) {
    }

    @Test
    void eachVersionKeepsItsScoreAndTheVisibleScoreIsTheLatest() {
        var trace = createTrace();
        var judge = createJudge();

        evaluate(trace, judge, "0.4");
        awaitRows(judge, row(trace, judge, 1, "0.4"));
        assertThat(visibleScore(trace)).isEqualByComparingTo("0.4");
        // The same version again replaces its own score.
        evaluate(trace, judge, "0.5");
        awaitRows(judge, row(trace, judge, 1, "0.5"));

        raiseVersion(judge);
        evaluate(trace, judge, "0.9");

        awaitRows(judge, row(trace, judge, 1, "0.5"), row(trace, judge, 2, "0.9"));
        assertThat(visibleScore(trace)).isEqualByComparingTo("0.9");
    }

    /** New traces go through the sampler, not through manual evaluation. */
    @Test
    void newTracesAreScoredWithTheCurrentVersion() {
        var judge = createJudge();
        raiseVersion(judge);
        answer("0.7");

        var trace = createTrace();

        awaitRows(judge, row(trace, judge, 2, "0.7"));
    }

    @Test
    void judgesWithTheSameScoreNameKeepTheirOwnScores() {
        var trace = createTrace();
        var judge = createJudge();
        var otherJudge = createJudge();

        evaluate(trace, judge, "0.2");
        awaitRows(judge, row(trace, judge, 1, "0.2"));
        evaluate(trace, otherJudge, "0.8");

        awaitRows(otherJudge, row(trace, otherJudge, 1, "0.8"));
        assertThat(rows(judge)).containsExactly(row(trace, judge, 1, "0.2"));
    }

    @Test
    void aJudgeEditedWhileItRunsRecordsTheVersionThatRan() {
        var trace = createTrace();
        var judge = createJudge();
        when(llm.scoreTrace(any(), any(), any())).thenAnswer(_ -> {
            editPrompt(judge, "Another prompt {{name}}");
            return response("0.3");
        });

        requestEvaluation(trace, judge);

        awaitRows(judge, row(trace, judge, 1, "0.3"));
        evaluate(trace, judge, "0.6");
        awaitRows(judge, row(trace, judge, 1, "0.3"), row(trace, judge, 2, "0.6"));
    }

    @Test
    void withoutJudgeAlignmentOnlyTheVisibleScoreIsStored() {
        judgeAlignment.setEnabledWorkspaces(Set.of(UUID.randomUUID().toString()));
        var trace = createTrace();
        var judge = createJudge();

        evaluate(trace, judge, "0.4");

        awaitVisibleScore(trace, "0.4");
        assertStaysWithoutRows(judge);
    }

    /** Messages queued before the deploy, and test suite assertions. */
    @Test
    void aMessageWithoutAVersionOnlyStoresTheVisibleScore() {
        var trace = createTrace();
        var ruleId = ID_GENERATOR.generateId();
        answer("0.4");

        publisher.enqueueMessage(List.of(TraceToScoreLlmAsJudge.builder()
                .trace(traceClient.getById(trace, WORKSPACE_NAME, API_KEY).toBuilder()
                        .projectId(projectId).projectName(projectName).build())
                .ruleId(ruleId)
                .ruleName("judge")
                .llmAsJudgeCode(JsonUtils.readValue(CODE.formatted("{{name}}", VARIABLES), LlmAsJudgeCode.class))
                .workspaceId(WORKSPACE_ID)
                .userName(USER)
                .scoreNameMapping(Map.of())
                .promptType(PromptType.MUSTACHE)
                .build()), AutomationRuleEvaluatorType.LLM_AS_JUDGE, null).block();

        awaitVisibleScore(trace, "0.4");
        assertStaysWithoutRows(ruleId);
    }

    @Test
    void aFailedVersionInsertKeepsTheVisibleScoreAndDoesNotRunTheJudgeAgain() {
        var trace = createTrace();
        var judge = createJudge();
        execute("RENAME TABLE judge_score_versions TO judge_score_versions_away");
        try {
            evaluate(trace, judge, "0.4");

            awaitVisibleScore(trace, "0.4");
            // A failed message would stay in the stream and be delivered again, too late for a test to see it.
            Awaitility.await().atMost(Duration.ofSeconds(10))
                    .untilAsserted(() -> assertThat(redisClient.getStream(JUDGE_STREAM, StringCodec.INSTANCE).size()
                            .block()).isZero());
            verify(llm, times(1)).scoreTrace(any(), any(), any());
        } finally {
            execute("RENAME TABLE judge_score_versions_away TO judge_score_versions");
        }

        // The message is done: the judge's next run is stored as usual.
        evaluate(trace, judge, "0.5");
        awaitRows(judge, row(trace, judge, 1, "0.5"));
    }

    @Test
    void deletingAScoreDeletesItsVersions() {
        var trace = createTrace();
        var keptTrace = createTrace();
        var judge = createJudge();
        evaluate(trace, judge, "0.4");
        awaitRows(judge, row(trace, judge, 1, "0.4"));
        raiseVersion(judge);
        evaluate(trace, judge, "0.5");
        awaitRows(judge, row(trace, judge, 1, "0.4"), row(trace, judge, 2, "0.5"));
        evaluate(keptTrace, judge, "0.6");
        awaitRows(judge, row(trace, judge, 1, "0.4"), row(trace, judge, 2, "0.5"), row(keptTrace, judge, 2, "0.6"));

        deleteScore(trace, null);

        assertThat(rows(judge)).containsExactly(row(keptTrace, judge, 2, "0.6"));
    }

    @Test
    void deletingAPersonsScoreKeepsTheJudges() {
        var trace = createTrace();
        var judge = createJudge();
        evaluate(trace, judge, "0.4");
        awaitRows(judge, row(trace, judge, 1, "0.4"));
        traceClient.feedbackScores(List.of(FeedbackScoreBatchItem.builder().id(trace)
                .projectName(projectName).name(SCORE).value(BigDecimal.ONE).source(ScoreSource.UI).build()),
                REVIEWER_API_KEY, WORKSPACE_NAME);

        deleteScore(trace, REVIEWER);

        assertThat(rows(judge)).containsExactly(row(trace, judge, 1, "0.4"));
        assertThat(visibleScore(trace)).isEqualByComparingTo("0.4");
    }

    /** The judge's scores are stored under whoever logged the trace, here the same person who scores it. */
    @Test
    void deletingTheTraceOwnersScoreKeepsTheJudges() {
        var trace = createTrace();
        var judge = createJudge();
        evaluate(trace, judge, "0.4");
        awaitRows(judge, row(trace, judge, 1, "0.4"));
        traceClient.feedbackScores(List.of(FeedbackScoreBatchItem.builder().id(trace)
                .projectName(projectName).name(SCORE).value(BigDecimal.ONE).source(ScoreSource.UI).build()),
                API_KEY, WORKSPACE_NAME);

        deleteScore(trace, USER);

        assertThat(rows(judge)).containsExactly(row(trace, judge, 1, "0.4"));
        assertThat(traceClient.getById(trace, WORKSPACE_NAME, API_KEY).feedbackScores()).isNullOrEmpty();
    }

    @Test
    void deletingAnAnnotationQueueScoreKeepsTheJudges() {
        var trace = createTrace();
        var judge = createJudge();
        evaluate(trace, judge, "0.4");
        awaitRows(judge, row(trace, judge, 1, "0.4"));

        traceClient.deleteTraceFeedbackScore(DeleteFeedbackScore.builder().name(SCORE).author(USER)
                .sourceQueueId(ID_GENERATOR.generateId()).build(), trace, API_KEY, WORKSPACE_NAME);

        assertThat(rows(judge)).containsExactly(row(trace, judge, 1, "0.4"));
        assertThat(visibleScore(trace)).isEqualByComparingTo("0.4");
    }

    /** Two people's runs of one version share a row, so deleting the last one's score must not bring the first back. */
    @Test
    void deletingTheLastRunOfAVersionDoesNotBringBackAnEarlierOne() {
        var trace = createTrace();
        var judge = createJudge();
        evaluate(trace, judge, "0.4");
        awaitRows(judge, row(trace, judge, 1, "0.4"));
        answer("0.6");
        requestEvaluation(trace, judge, REVIEWER_API_KEY);
        awaitRows(judge, row(trace, judge, 1, "0.6", REVIEWER));

        deleteScore(trace, REVIEWER);

        assertThat(rows(judge)).isEmpty();
        assertThat(visibleScore(trace)).isEqualByComparingTo("0.4");
    }

    @Test
    void aFailedVersionDeleteKeepsTheVisibleScore() {
        var trace = createTrace();
        var judge = createJudge();
        evaluate(trace, judge, "0.4");
        awaitRows(judge, row(trace, judge, 1, "0.4"));
        execute("RENAME TABLE judge_score_versions TO judge_score_versions_away");
        try {
            traceClient.deleteTraceFeedbackScore(DeleteFeedbackScore.builder().name(SCORE).author(USER).build(), trace,
                    API_KEY, WORKSPACE_NAME, HttpStatus.SC_INTERNAL_SERVER_ERROR);
            assertThat(visibleScore(trace)).isEqualByComparingTo("0.4");
        } finally {
            execute("RENAME TABLE judge_score_versions_away TO judge_score_versions");
        }

        deleteScore(trace, USER);

        assertThat(rows(judge)).isEmpty();
    }

    @Test
    void deletingATraceDeletesItsVersions() {
        var trace = createTrace();
        var keptTrace = createTrace();
        var judge = createJudge();
        evaluate(trace, judge, "0.4");
        awaitRows(judge, row(trace, judge, 1, "0.4"));
        evaluate(keptTrace, judge, "0.5");
        awaitRows(judge, row(trace, judge, 1, "0.4"), row(keptTrace, judge, 1, "0.5"));

        traceClient.deleteTrace(trace, WORKSPACE_NAME, API_KEY);

        awaitRows(judge, row(keptTrace, judge, 1, "0.5"));
    }

    @Test
    void deletingAJudgeDeletesItsVersionsAndKeepsTheVisibleScore() {
        var trace = createTrace();
        var judge = createJudge();
        var keptJudge = createJudge();
        evaluate(trace, keptJudge, "0.3");
        awaitRows(keptJudge, row(trace, keptJudge, 1, "0.3"));
        evaluate(trace, judge, "0.4");
        awaitRows(judge, row(trace, judge, 1, "0.4"));

        evaluatorClient.delete(null, WORKSPACE_NAME, API_KEY, BatchDelete.builder().ids(Set.of(judge)).build(),
                HttpStatus.SC_NO_CONTENT).close();

        awaitRows(judge);
        assertThat(rows(keptJudge)).containsExactly(row(trace, keptJudge, 1, "0.3"));
        assertThat(visibleScore(trace)).isEqualByComparingTo("0.4");
    }

    /** The scorers get the version from the cached judges. */
    @ParameterizedTest
    @EnumSource(ManualEvaluationEntityType.class)
    void theApiReturnsTheVersionAndTheCacheKeepsIt(ManualEvaluationEntityType type) {
        var judge = createJudge(type);

        try (var response = evaluatorClient.getEvaluator(judge, projectId, WORKSPACE_NAME, API_KEY,
                HttpStatus.SC_OK)) {
            var body = JsonUtils.getJsonNodeFromString(response.readEntity(String.class));
            assertThat(body.get("id").asText()).isEqualTo(judge.toString());
            assertThat(body.path("version").asInt()).isEqualTo(1);
        }
        var evaluator = switch (type) {
            case TRACE -> AutomationRuleEvaluatorLlmAsJudge.builder().version(7).build();
            case SPAN -> AutomationRuleEvaluatorSpanLlmAsJudge.builder().version(7).build();
            case THREAD -> AutomationRuleEvaluatorTraceThreadLlmAsJudge.builder().version(7).build();
        };
        assertThat(JsonUtils.readValue(JsonUtils.writeValueAsString(evaluator), AutomationRuleEvaluator.class))
                .hasFieldOrPropertyWithValue("version", 7);
    }

    private UUID createTrace() {
        var trace = factory.manufacturePojo(Trace.class).toBuilder()
                .projectName(projectName).projectId(null).source(Source.SDK)
                .input(JsonUtils.getJsonNodeFromString("{\"name\": \"question\"}"))
                .feedbackScores(null).comments(null).usage(null)
                .build();
        return traceClient.createTrace(trace, API_KEY, WORKSPACE_NAME);
    }

    private UUID createJudge() {
        return createJudge(ManualEvaluationEntityType.TRACE);
    }

    private UUID createJudge(ManualEvaluationEntityType type) {
        var name = "judge-" + UUID.randomUUID();
        var projects = Set.of(projectId);
        // The version is read-only, so the API must ignore the one sent here.
        AutomationRuleEvaluator<?, ?> judge = switch (type) {
            case TRACE -> AutomationRuleEvaluatorLlmAsJudge.builder().version(7).name(name).projectIds(projects)
                    .samplingRate(1f).enabled(true).filters(List.of())
                    .code(JsonUtils.readValue(CODE.formatted("{{name}}", VARIABLES), LlmAsJudgeCode.class)).build();
            case SPAN -> AutomationRuleEvaluatorSpanLlmAsJudge.builder().version(7).name(name).projectIds(projects)
                    .samplingRate(1f).enabled(true).filters(List.of())
                    .code(JsonUtils.readValue(CODE.formatted("{{name}}", VARIABLES), SpanLlmAsJudgeCode.class))
                    .build();
            case THREAD ->
                AutomationRuleEvaluatorTraceThreadLlmAsJudge.builder().version(7).name(name).projectIds(projects)
                        .samplingRate(1f).enabled(true).filters(List.of())
                        .code(JsonUtils.readValue(CODE.formatted("{{context}}", ""), TraceThreadLlmAsJudgeCode.class))
                        .build();
        };
        return evaluatorClient.createEvaluator(judge, WORKSPACE_NAME, API_KEY);
    }

    private void editPrompt(UUID judge, String prompt) {
        evaluatorClient.updateEvaluator(judge, WORKSPACE_NAME, AutomationRuleEvaluatorUpdateLlmAsJudge.builder()
                .name("judge").projectIds(Set.of(projectId)).samplingRate(1f).enabled(true).filters(List.of())
                .code(JsonUtils.readValue(CODE.formatted(prompt, VARIABLES), LlmAsJudgeCode.class))
                .build(), API_KEY, HttpStatus.SC_NO_CONTENT).close();
    }

    private void raiseVersion(UUID judge) {
        editPrompt(judge, "Prompt %s {{name}}".formatted(UUID.randomUUID()));
    }

    private void evaluate(UUID trace, UUID judge, String score) {
        answer(score);
        requestEvaluation(trace, judge);
    }

    private void requestEvaluation(UUID trace, UUID judge) {
        requestEvaluation(trace, judge, API_KEY);
    }

    private void requestEvaluation(UUID trace, UUID judge, String apiKey) {
        evaluationClient.evaluateTraces(projectId, ManualEvaluationRequest.builder().projectId(projectId)
                .entityIds(List.of(trace)).ruleIds(List.of(judge)).entityType(ManualEvaluationEntityType.TRACE).build(),
                apiKey, WORKSPACE_NAME);
    }

    private void answer(String score) {
        when(llm.scoreTrace(any(), any(), any())).thenReturn(response(score));
    }

    private static ChatResponse response(String score) {
        return ChatResponse.builder().aiMessage(AiMessage.aiMessage(
                "{\"%s\":{\"score\":%s,\"reason\":\"reason %s\"}}".formatted(SCORE, score, score))).build();
    }

    private void deleteScore(UUID trace, String author) {
        traceClient.deleteTraceFeedbackScore(DeleteFeedbackScore.builder().name(SCORE).author(author).build(), trace,
                API_KEY, WORKSPACE_NAME);
    }

    private BigDecimal visibleScore(UUID trace) {
        var scores = traceClient.getById(trace, WORKSPACE_NAME, API_KEY).feedbackScores();
        assertThat(scores).hasSize(1);
        return scores.getFirst().value();
    }

    private void awaitVisibleScore(UUID trace, String expected) {
        Awaitility.await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(visibleScore(trace)).isEqualByComparingTo(expected));
    }

    private Row row(UUID trace, UUID judge, int version, String score) {
        return row(trace, judge, version, score, USER);
    }

    private Row row(UUID trace, UUID judge, int version, String score, String author) {
        return new Row(projectId, judge, version, trace, SCORE,
                new BigDecimal(score).setScale(9), "reason " + score, author);
    }

    private void awaitRows(UUID judge, Row... expected) {
        Awaitility.await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(rows(judge)).containsExactlyInAnyOrder(expected));
    }

    private void assertStaysWithoutRows(UUID judge) {
        Awaitility.await().during(Duration.ofSeconds(1)).atMost(Duration.ofSeconds(3))
                .untilAsserted(() -> assertThat(rows(judge)).isEmpty());
    }

    private List<Row> rows(UUID judge) {
        return clickHouseTemplate.nonTransaction(connection -> Flux.from(connection.createStatement("""
                SELECT * FROM judge_score_versions FINAL
                WHERE workspace_id = :workspace_id AND rule_id = :rule_id
                """)
                .bind("workspace_id", WORKSPACE_ID)
                .bind("rule_id", judge.toString())
                .execute())
                .flatMap(result -> result.map((row, _) -> new Row(
                        UUID.fromString(row.get("project_id", String.class)),
                        UUID.fromString(row.get("rule_id", String.class)),
                        row.get("rule_version", Integer.class),
                        UUID.fromString(row.get("trace_id", String.class)),
                        row.get("name", String.class),
                        row.get("value", BigDecimal.class),
                        row.get("reason", String.class),
                        row.get("author", String.class))))
                .collectList()).block();
    }

    private void execute(String sql) {
        clickHouseTemplate.nonTransaction(connection -> Mono.from(connection.createStatement(sql).execute())
                .flatMap(result -> Mono.from(result.getRowsUpdated()))).block();
    }
}
