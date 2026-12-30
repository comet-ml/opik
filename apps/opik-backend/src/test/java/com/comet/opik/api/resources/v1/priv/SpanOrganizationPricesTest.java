package com.comet.opik.api.resources.v1.priv;

import com.comet.opik.api.LlmProvider;
import com.comet.opik.api.Source;
import com.comet.opik.api.Span;
import com.comet.opik.api.SpanBatchUpdate;
import com.comet.opik.api.SpanUpdate;
import com.comet.opik.api.Trace;
import com.comet.opik.api.evaluators.AutomationRuleEvaluatorLlmAsJudge;
import com.comet.opik.api.evaluators.AutomationRuleEvaluatorLlmAsJudge.LlmAsJudgeCode;
import com.comet.opik.api.evaluators.EvalTriggerScope;
import com.comet.opik.api.modelprice.CustomModelPriceList;
import com.comet.opik.api.resources.utils.ClickHouseContainerUtils;
import com.comet.opik.api.resources.utils.ClientSupportUtils;
import com.comet.opik.api.resources.utils.MigrationUtils;
import com.comet.opik.api.resources.utils.MySQLContainerUtils;
import com.comet.opik.api.resources.utils.RedisContainerUtils;
import com.comet.opik.api.resources.utils.SpanCostTestUtils;
import com.comet.opik.api.resources.utils.TestDropwizardAppExtensionUtils;
import com.comet.opik.api.resources.utils.TestUtils;
import com.comet.opik.api.resources.utils.resources.AutomationRuleEvaluatorResourceClient;
import com.comet.opik.api.resources.utils.resources.OpenTelemetryResourceClient;
import com.comet.opik.api.resources.utils.resources.ProjectResourceClient;
import com.comet.opik.api.resources.utils.resources.SpanResourceClient;
import com.comet.opik.api.resources.utils.resources.TraceResourceClient;
import com.comet.opik.api.resources.utils.spans.SpanAssertions;
import com.comet.opik.domain.OpenTelemetryMapper;
import com.comet.opik.domain.ProjectService;
import com.comet.opik.domain.SpanType;
import com.comet.opik.domain.cost.BuiltInPricedField;
import com.comet.opik.domain.llm.LlmProviderFactory;
import com.comet.opik.domain.llm.LlmProviderFactory.ResolvedModelInfo;
import com.comet.opik.domain.llm.structuredoutput.InstructionStrategy;
import com.comet.opik.extensions.DropwizardAppExtensionProvider;
import com.comet.opik.extensions.RegisterApp;
import com.comet.opik.infrastructure.llm.LlmModule;
import com.comet.opik.podam.PodamFactoryUtils;
import com.comet.opik.utils.JsonUtils;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.google.inject.AbstractModule;
import com.google.protobuf.ByteString;
import com.redis.testcontainers.RedisContainer;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.output.TokenUsage;
import io.opentelemetry.proto.collector.trace.v1.ExportTraceServiceRequest;
import io.opentelemetry.proto.common.v1.AnyValue;
import io.opentelemetry.proto.common.v1.KeyValue;
import io.opentelemetry.proto.trace.v1.ResourceSpans;
import io.opentelemetry.proto.trace.v1.ScopeSpans;
import jakarta.ws.rs.client.Entity;
import org.apache.commons.lang3.RandomStringUtils;
import org.apache.commons.lang3.RandomUtils;
import org.apache.http.HttpStatus;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mockito;
import org.testcontainers.clickhouse.ClickHouseContainer;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.lifecycle.Startables;
import org.testcontainers.mysql.MySQLContainer;
import ru.vyarus.dropwizard.guice.test.ClientSupport;
import ru.vyarus.dropwizard.guice.test.jupiter.ext.TestDropwizardAppExtension;
import uk.co.jemos.podam.api.PodamFactory;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static com.comet.opik.api.resources.utils.AutomationRuleEvaluatorTestUtils.answerEveryJudgeCall;
import static com.comet.opik.api.resources.utils.ClickHouseContainerUtils.DATABASE_NAME;
import static com.comet.opik.api.resources.utils.SpanCostTestUtils.ONE_MILLION_EACH;
import static com.comet.opik.api.resources.utils.SpanCostTestUtils.ONE_MILLION_IN_100K_OUT;
import static com.comet.opik.api.resources.utils.SpanCostTestUtils.fixedPrice;
import static com.comet.opik.api.resources.utils.SpanCostTestUtils.randomModelName;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.params.provider.Arguments.arguments;
import static org.mockito.Mockito.when;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(DropwizardAppExtensionProvider.class)
class SpanOrganizationPricesTest {

    private static final String PRICES_URL_TEMPLATE = "%s/v1/private/model-prices";
    private static final String API_KEY = UUID.randomUUID().toString();
    private static final String WORKSPACE_NAME = ProjectService.DEFAULT_WORKSPACE_NAME;
    private static final String CUSTOM_PROVIDER = "ollama:local";
    private static final String CUSTOM_LLM = "custom-llm";
    // A real model, so the built-in price has a cache read rate the free row has to override.
    private static final String FREE_BUILT_IN_MODEL = "gpt-4.1-nano";
    private static final String WEB_SEARCHES = "web_search_requests";
    private static final String JUDGE_CODE = """
            {
              "model": { "name": "%s", "temperature": 0.3 },
              "messages": [{ "role": "USER", "content": "Score the answer: {{answer}}" }],
              "variables": { "answer": "output.answer" },
              "schema": [{ "name": "Relevance", "type": "INTEGER", "description": "Relevance of the answer" }]
            }
            """;

    private final RedisContainer REDIS = RedisContainerUtils.newRedisContainer();
    private final MySQLContainer MYSQL = MySQLContainerUtils.newMySQLContainer();
    private final GenericContainer<?> ZOOKEEPER_CONTAINER = ClickHouseContainerUtils.newZookeeperContainer();
    private final ClickHouseContainer CLICKHOUSE = ClickHouseContainerUtils.newClickHouseContainer(ZOOKEEPER_CONTAINER);

    @RegisterApp
    private final TestDropwizardAppExtension APP;

    {
        Startables.deepStart(REDIS, MYSQL, CLICKHOUSE, ZOOKEEPER_CONTAINER).join();

        var databaseAnalyticsFactory = ClickHouseContainerUtils.newDatabaseAnalyticsFactory(CLICKHOUSE, DATABASE_NAME);

        MigrationUtils.runMysqlDbMigration(MYSQL);
        MigrationUtils.runClickhouseDbMigration(CLICKHOUSE);

        APP = TestDropwizardAppExtensionUtils.newTestDropwizardAppExtension(
                TestDropwizardAppExtensionUtils.AppContextConfig.builder()
                        .jdbcUrl(MYSQL.getJdbcUrl())
                        .databaseAnalyticsFactory(databaseAnalyticsFactory)
                        .redisUrl(REDIS.getRedisURI())
                        .disableModules(List.of(LlmModule.class))
                        .modules(List.of(new AbstractModule() {
                            @Override
                            public void configure() {
                                bind(LlmProviderFactory.class).toInstance(
                                        Mockito.mock(LlmProviderFactory.class, Mockito.RETURNS_DEEP_STUBS));
                            }
                        }))
                        .build());
    }

    private final PodamFactory podamFactory = PodamFactoryUtils.newPodamFactory();
    private final String pricedModel = randomModelName();
    private final String freeModel = randomModelName();
    private final String customProviderModel = "custom-llm/local/" + randomModelName();
    private final String selfHostedModel = "meta-llama/" + randomModelName();
    private final String cachedModel = randomModelName();
    private final String moonshotModel = randomModelName();
    private final String watsonxModel = randomModelName();
    private final String anyProviderAlias = randomModelName();
    private final String audioModel = randomModelName();

    private String pricesUrl;
    private ClientSupport client;
    private List<ObjectNode> savedRows;
    private SpanResourceClient spanResourceClient;
    private OpenTelemetryResourceClient otelResourceClient;
    private TraceResourceClient traceResourceClient;
    private ProjectResourceClient projectResourceClient;
    private AutomationRuleEvaluatorResourceClient evaluatorsResourceClient;

    @BeforeAll
    void beforeAll(ClientSupport client) {
        var baseURI = TestUtils.getBaseUrl(client);
        ClientSupportUtils.config(client);
        this.client = client;
        this.spanResourceClient = new SpanResourceClient(client, baseURI);
        this.otelResourceClient = new OpenTelemetryResourceClient(client, baseURI);
        this.traceResourceClient = new TraceResourceClient(client, baseURI);
        this.projectResourceClient = new ProjectResourceClient(client, baseURI, podamFactory);
        this.evaluatorsResourceClient = new AutomationRuleEvaluatorResourceClient(client, baseURI);

        this.pricesUrl = PRICES_URL_TEMPLATE.formatted(baseURI);
        long expectedVersion;
        try (var response = client.target(pricesUrl).request().get()) {
            expectedVersion = response.readEntity(CustomModelPriceList.class).version();
        }
        var audioRow = fixedPrice(audioModel, "openai", "2.50", "10.00");
        var audioRates = audioRow.putArray("custom_rates");
        audioRates.addObject().put("field_key", BuiltInPricedField.AUDIO_INPUT_TOKENS).put("rate", "40");
        audioRates.addObject().put("field_key", BuiltInPricedField.AUDIO_OUTPUT_TOKENS).put("rate", "80");
        audioRates.addObject().put("field_key", BuiltInPricedField.REASONING_TOKENS).put("rate", "30");
        savedRows = List.of(
                fixedPrice(pricedModel, "openai", "1.00", "10.00"),
                fixedPrice(customProviderModel, CUSTOM_PROVIDER, "0.50", "1.50"),
                fixedPrice(selfHostedModel, "openai", "0.10", "0.20"),
                fixedPrice(freeModel, "openai", "0", "0"),
                fixedPrice(FREE_BUILT_IN_MODEL, "openai", "0", "0"),
                fixedPrice("openrouter/openai/gpt-4o-mini", "openrouter", "0.50", "2.00"),
                // Saved under the semconv names OTel ingestion renames on spans
                fixedPrice(moonshotModel, "moonshot_ai", "1.00", "10.00"),
                fixedPrice(watsonxModel, "ibm.watsonx.ai", "1.00", "10.00"),
                fixedPrice(cachedModel, "", "10000", "20000")
                        .put("cache_read_price", "30000")
                        .put("cache_write_price", "40000"),
                JsonUtils.createObjectNode()
                        .put("model", anyProviderAlias)
                        .put("provider", "")
                        .put("kind", "alias")
                        .set("alias_of", JsonUtils.createObjectNode().put("model", "gpt-4o")),
                audioRow);
        savePrices(savedRows, expectedVersion);
    }

    private void savePrices(List<ObjectNode> rows, Long expectedVersion) {
        var body = new HashMap<String, Object>();
        body.put("rows", rows);
        body.put("fields", List.of(webSearchesField()));
        if (expectedVersion != null) {
            body.put("expected_version", expectedVersion);
        }
        try (var response = client.target(pricesUrl).request().put(Entity.json(body))) {
            assertThat(response.getStatus()).isEqualTo(200);
        }
    }

    private void savePricesWith(ObjectNode... rows) {
        savePrices(Stream.concat(savedRows.stream(), Stream.of(rows)).toList(), null);
    }

    private static ObjectNode webSearchesField() {
        return JsonUtils.createObjectNode()
                .put("field_key", WEB_SEARCHES)
                .put("label", "Web searches")
                .put("category", "request")
                .put("unit", "request")
                .put("rate_per", 1000);
    }

    private static ObjectNode withWebSearchRate(ObjectNode row, String rate) {
        row.putArray("custom_rates").addObject().put("field_key", WEB_SEARCHES).put("rate", rate);
        return row;
    }

    private Span span(String model, String provider, Map<String, Integer> usage) {
        return SpanCostTestUtils.spanToPrice(podamFactory, model, provider, usage);
    }

    private SpanUpdate freeUpdate(Span span) {
        return SpanUpdate.builder()
                .projectName(span.projectName())
                .traceId(span.traceId())
                .parentSpanId(span.parentSpanId())
                .model(freeModel)
                .provider("openai")
                .usage(ONE_MILLION_IN_100K_OUT)
                .build();
    }

    private SpanUpdate usageUpdate(Span span, Map<String, Integer> usage) {
        return SpanUpdate.builder()
                .projectName(span.projectName())
                .traceId(span.traceId())
                .parentSpanId(span.parentSpanId())
                .usage(usage)
                .build();
    }

    private Trace createTrace() {
        var trace = podamFactory.manufacturePojo(Trace.class).toBuilder()
                .projectName("project-" + RandomStringUtils.secure().nextAlphanumeric(16))
                .projectId(null)
                .feedbackScores(null)
                .build();
        var traceId = traceResourceClient.createTrace(trace, API_KEY, WORKSPACE_NAME);
        return trace.toBuilder().id(traceId).build();
    }

    private Span spanOn(Trace trace, String model, Map<String, Integer> usage) {
        return span(model, "openai", usage).toBuilder()
                .projectName(trace.projectName())
                .traceId(trace.id())
                .parentSpanId(null)
                .build();
    }

    private SpanUpdate.SpanUpdateBuilder updateOn(Trace trace) {
        return SpanUpdate.builder().projectName(trace.projectName()).traceId(trace.id());
    }

    private void batchUpdate(Set<UUID> ids, SpanUpdate update) {
        spanResourceClient.batchUpdateSpans(SpanBatchUpdate.builder().ids(ids).update(update).build(), API_KEY,
                WORKSPACE_NAME);
    }

    private BigDecimal costOf(UUID spanId) {
        return spanResourceClient.getById(spanId, WORKSPACE_NAME, API_KEY).totalEstimatedCost();
    }

    private void assertCost(UUID spanId, String expectedCost) {
        SpanCostTestUtils.assertCost(spanResourceClient, spanId, WORKSPACE_NAME, API_KEY, expectedCost);
    }

    @Test
    void batchSpanIsPricedWithTheOrganizationsRow() {
        var span = span(pricedModel, "openai", ONE_MILLION_IN_100K_OUT);

        spanResourceClient.batchCreateSpans(List.of(span), API_KEY, WORKSPACE_NAME);

        assertCost(span.id(), "2.00");
    }

    @Test
    void singleSpanIsPricedWithTheOrganizationsRow() {
        var span = span(pricedModel, "openai", ONE_MILLION_IN_100K_OUT);

        spanResourceClient.createSpan(span, API_KEY, WORKSPACE_NAME);

        assertCost(span.id(), "2.00");
    }

    @Test
    void usageUpdateRepricesACostTheOrganizationsRowSet() {
        var span = span(pricedModel, "openai", ONE_MILLION_IN_100K_OUT);
        spanResourceClient.batchCreateSpans(List.of(span), API_KEY, WORKSPACE_NAME);

        spanResourceClient.updateSpan(span.id(), usageUpdate(span, ONE_MILLION_EACH), API_KEY, WORKSPACE_NAME);

        assertCost(span.id(), "11.00");
    }

    @Test
    void costTheClientSentWinsOverTheOrganizationsRowAndAUsageUpdateKeepsIt() {
        var span = span(pricedModel, "openai", ONE_MILLION_IN_100K_OUT).toBuilder()
                .totalEstimatedCost(new BigDecimal("0.5"))
                .build();
        spanResourceClient.batchCreateSpans(List.of(span), API_KEY, WORKSPACE_NAME);
        assertCost(span.id(), "0.5");

        spanResourceClient.updateSpan(span.id(), usageUpdate(span, ONE_MILLION_EACH), API_KEY, WORKSPACE_NAME);

        assertCost(span.id(), "0.5");
    }

    @Test
    void modelWithoutARowIsPricedWithBuiltInPrices() {
        var span = span("gpt-4o", "openai", ONE_MILLION_IN_100K_OUT);

        spanResourceClient.batchCreateSpans(List.of(span), API_KEY, WORKSPACE_NAME);

        // 1M*2.5e-6 + 100k*1e-5
        assertCost(span.id(), "3.5");
    }

    @Test
    void createAfterAFreeUpdateStoresItsOwnCost() {
        var span = span("gpt-4o", "openai", ONE_MILLION_IN_100K_OUT);
        spanResourceClient.updateSpan(span.id(), freeUpdate(span), API_KEY, WORKSPACE_NAME);
        assertCost(span.id(), "0");

        spanResourceClient.createSpan(span, API_KEY, WORKSPACE_NAME);

        assertCost(span.id(), "3.5");
    }

    @Test
    void createWithoutUsageAfterAFreeUpdateKeepsTheFreeCost() {
        var span = span(freeModel, "openai", null);
        spanResourceClient.updateSpan(span.id(), freeUpdate(span), API_KEY, WORKSPACE_NAME);

        spanResourceClient.createSpan(span, API_KEY, WORKSPACE_NAME);

        assertCost(span.id(), "0");
    }

    @Test
    void createWithACostOfZeroAfterAFreeUpdateReadsLikeAnyCostOfZeroTheClientSent() {
        var span = span(freeModel, "openai", null);
        var sentAlone = span(freeModel, "openai", null).toBuilder().totalEstimatedCost(BigDecimal.ZERO).build();
        spanResourceClient.updateSpan(span.id(), freeUpdate(span), API_KEY, WORKSPACE_NAME);

        spanResourceClient.createSpan(span.toBuilder().totalEstimatedCost(BigDecimal.ZERO).build(), API_KEY,
                WORKSPACE_NAME);
        spanResourceClient.createSpan(sentAlone, API_KEY, WORKSPACE_NAME);

        assertThat(costOf(span.id())).isEqualTo(costOf(sentAlone.id()));
    }

    @Test
    void freeRowReadsBackAsAZeroCostAndAMissingPriceAsNone() {
        var free = span(freeModel, "openai", ONE_MILLION_IN_100K_OUT);
        var unpriced = span(randomModelName(), "openai", ONE_MILLION_IN_100K_OUT);

        spanResourceClient.batchCreateSpans(List.of(free, unpriced), API_KEY, WORKSPACE_NAME);

        assertThat(costOf(free.id())).isZero();
        assertThat(costOf(unpriced.id())).isNull();
    }

    @Test
    void freeRowAlsoMakesCachedTokensFree() {
        var span = span(FREE_BUILT_IN_MODEL, "openai", Map.of("prompt_tokens", 1_000_000,
                "prompt_tokens_details.cached_tokens", 500_000, "completion_tokens", 100_000));

        spanResourceClient.batchCreateSpans(List.of(span), API_KEY, WORKSPACE_NAME);

        assertCost(span.id(), "0");
    }

    @Test
    void updateThatAddsUsageIsPricedWithTheOrganizationsRow() {
        var span = span(pricedModel, "openai", null);
        spanResourceClient.createSpan(span, API_KEY, WORKSPACE_NAME);

        spanResourceClient.updateSpan(span.id(), usageUpdate(span, ONE_MILLION_IN_100K_OUT), API_KEY,
                WORKSPACE_NAME);

        assertCost(span.id(), "2.00");
    }

    @Test
    void updateOfASpanNotCreatedYetIsPricedWithTheOrganizationsRow() {
        var spanId = podamFactory.manufacturePojo(Span.class).id();

        spanResourceClient.updateSpan(spanId, SpanUpdate.builder()
                .projectName("project-" + RandomStringUtils.secure().nextAlphanumeric(16))
                .traceId(podamFactory.manufacturePojo(Span.class).traceId())
                .model(pricedModel)
                .provider("openai")
                .usage(ONE_MILLION_IN_100K_OUT)
                .build(), API_KEY, WORKSPACE_NAME);

        assertCost(spanId, "2.00");
    }

    @Test
    void playgroundSpanOfACustomProviderIsPricedByARowWithTheSpansNames() {
        var span = span(customProviderModel, CUSTOM_PROVIDER, ONE_MILLION_EACH);

        spanResourceClient.batchCreateSpans(List.of(span), API_KEY, WORKSPACE_NAME);

        assertCost(span.id(), "2.00");
    }

    @Test
    void sdkSpanOfASelfHostedModelIsPricedByARowWithTheSpansNames() {
        var span = span(selfHostedModel, "openai", ONE_MILLION_EACH);

        spanResourceClient.batchCreateSpans(List.of(span), API_KEY, WORKSPACE_NAME);

        assertCost(span.id(), "0.30");
    }

    // Opik's own features log a custom provider's model by the id Opik routes it with, an app calling the same server by
    // its plain name.
    @ParameterizedTest
    @ValueSource(strings = {"", CUSTOM_LLM})
    void customProvidersModelIsPricedByARowWithItsPlainNameWhicheverFeatureLoggedIt(String rowProvider) {
        var model = randomModelName();
        savePricesWith(fixedPrice(model, rowProvider, "1.00", "2.00"));
        var playground = span("custom-llm/local/" + model, CUSTOM_LLM, ONE_MILLION_EACH);
        var app = span(model, CUSTOM_LLM, ONE_MILLION_EACH);

        spanResourceClient.batchCreateSpans(List.of(playground, app), API_KEY, WORKSPACE_NAME);

        assertCost(playground.id(), "3.00");
        assertCost(app.id(), "3.00");
    }

    // A row named meta-llama/... with no provider is filed under meta-llama, so it names the custom provider instead.
    @ParameterizedTest
    @CsvSource({"false,''", "true,custom-llm"})
    void customProvidersModelWithASlashInItsNameIsPricedByARowWithItsPlainName(boolean rowKeepsVendor,
            String rowProvider) {
        var name = randomModelName();
        var model = "meta-llama/" + name;
        savePricesWith(fixedPrice(rowKeepsVendor ? model : name, rowProvider, "1.00", "2.00"));
        var named = span("custom-llm/vllm/" + model, CUSTOM_LLM, ONE_MILLION_EACH);
        var unnamed = span("custom-llm/" + model, CUSTOM_LLM, ONE_MILLION_EACH);
        var app = span(model, CUSTOM_LLM, ONE_MILLION_EACH);

        spanResourceClient.batchCreateSpans(List.of(named, unnamed, app), API_KEY, WORKSPACE_NAME);

        assertCost(named.id(), "3.00");
        assertCost(unnamed.id(), "3.00");
        assertCost(app.id(), "3.00");
    }

    @Test
    void judgeSpanIsPricedByTheRowOfTheRulesModelWhenTheProviderAnswersAsAnother(
            LlmProviderFactory llmProviderFactory) {
        var requestedModel = "gemini-3.5-flash";
        var reportedModel = "gemini-3.6-flash";
        savePricesWith(fixedPrice(requestedModel, "gemini", "2.22", "22.2"));
        when(llmProviderFactory.getResolvedModelInfo(requestedModel))
                .thenReturn(new ResolvedModelInfo(requestedModel, "gemini"));
        when(llmProviderFactory.getStructuredOutputStrategy(requestedModel))
                .thenReturn(InstructionStrategy.forProvider(LlmProvider.GEMINI));
        answerEveryJudgeCall(llmProviderFactory, invocation -> ChatResponse.builder()
                .aiMessage(AiMessage.from("{\"Relevance\": {\"score\": 4, \"reason\": \"on-topic\"}}"))
                .modelName(reportedModel)
                .tokenUsage(new TokenUsage(1_000_000, 100_000))
                .build());
        var projectName = "project-" + RandomStringUtils.secure().nextAlphanumeric(32);
        var projectId = projectResourceClient.createProject(projectName, API_KEY, WORKSPACE_NAME);
        evaluatorsResourceClient.createEvaluator(
                podamFactory.manufacturePojo(AutomationRuleEvaluatorLlmAsJudge.class).toBuilder()
                        .triggerScope(EvalTriggerScope.PRODUCTION)
                        .code(JsonUtils.readValue(JUDGE_CODE.formatted(requestedModel), LlmAsJudgeCode.class))
                        .samplingRate(1f)
                        .enabled(true)
                        .filters(List.of())
                        .projectIds(Set.of(projectId))
                        .build(),
                WORKSPACE_NAME, API_KEY);

        traceResourceClient.createTrace(podamFactory.manufacturePojo(Trace.class).toBuilder()
                .projectName(projectName)
                .source(null)
                .threadId(null)
                .feedbackScores(null)
                .usage(null)
                .build(), API_KEY, WORKSPACE_NAME);

        var judgeSpan = await().atMost(60, TimeUnit.SECONDS).pollInterval(500, TimeUnit.MILLISECONDS)
                .until(() -> spanResourceClient.findSpans(WORKSPACE_NAME, API_KEY, projectName, null, 1, 10, null,
                        SpanType.llm, null, null, null).content(), spans -> !spans.isEmpty())
                .getFirst();
        assertThat(judgeSpan.model()).isEqualTo(requestedModel);
        assertThat(judgeSpan.metadata()).isEqualTo(JsonUtils.valueToTree(
                Map.of("provider", "gemini", "reported_model", reportedModel)));
        // 1M*2.22e-6 + 100k*2.22e-5; the reported model's built-in price gives less
        assertThat(judgeSpan.totalEstimatedCost()).isEqualByComparingTo("4.44");
    }

    @Test
    void rowNamedAsTheCustomProvidersSpanWinsOverARowWithItsPlainName() {
        var model = randomModelName();
        savePricesWith(fixedPrice(model, "", "1.00", "2.00"),
                fixedPrice("custom-llm/local/" + model, "", "5.00", "6.00"));
        var playground = span("custom-llm/local/" + model, CUSTOM_LLM, ONE_MILLION_EACH);

        spanResourceClient.batchCreateSpans(List.of(playground), API_KEY, WORKSPACE_NAME);

        assertCost(playground.id(), "11.00");
    }

    @Test
    void gatewaySpanIsPricedByTheRowPickedFromTheBuiltInListUnderTheGatewaysName() {
        var span = span("openai/gpt-4o-mini", "openrouter.ai", ONE_MILLION_EACH);

        spanResourceClient.batchCreateSpans(List.of(span), API_KEY, WORKSPACE_NAME);

        assertCost(span.id(), "2.50");
    }

    @Test
    void spanWithoutAProviderBillsItsCacheAtTheRowsCacheRates() {
        var span = span(cachedModel, null, Map.of("prompt_tokens", 1000, "completion_tokens", 100,
                "cache_read_input_tokens", 200, "cache_creation_input_tokens", 300));

        spanResourceClient.batchCreateSpans(List.of(span), API_KEY, WORKSPACE_NAME);

        // 500 input at 10000, 200 cache reads at 30000, 300 cache writes at 40000 and 100 output at 20000, per 1M
        assertCost(span.id(), "25");
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {CUSTOM_PROVIDER, "openai"})
    void spanOfAnAnyProviderAliasIsPricedLikeItsTargetWhateverItsProvider(String provider) {
        var span = span(anyProviderAlias, provider, ONE_MILLION_EACH);

        spanResourceClient.batchCreateSpans(List.of(span), API_KEY, WORKSPACE_NAME);

        // gpt-4o's built-in 2.50 input and 10.00 output per 1M, under openai, the only provider filing that name
        assertCost(span.id(), "12.5");
    }

    Stream<Arguments> otelSpanOfARenamedProviderIsPricedByARowSavedUnderItsSemconvName() {
        return Stream.of(
                arguments("moonshot_ai", moonshotModel, "moonshot"),
                arguments("ibm.watsonx.ai", watsonxModel, "watsonx"));
    }

    @ParameterizedTest(name = "a row saved under {0} prices an OTel span stored as {2}")
    @MethodSource
    void otelSpanOfARenamedProviderIsPricedByARowSavedUnderItsSemconvName(String semconvProvider, String model,
            String storedProvider) {
        var projectName = "project-" + RandomStringUtils.secure().nextAlphanumeric(16);
        var inputTokens = RandomUtils.secure().randomInt(1_000, 5_000);
        var outputTokens = RandomUtils.secure().randomInt(100, 1_000);
        var startTimeMs = System.currentTimeMillis() - 1_000;
        var otelSpan = ScopeSpans.newBuilder().addSpansBuilder()
                .setName(RandomStringUtils.secure().nextAlphanumeric(10))
                .setTraceId(ByteString.copyFrom(UUID.randomUUID().toString().getBytes()))
                .setSpanId(ByteString.copyFrom(UUID.randomUUID().toString().getBytes()))
                .setStartTimeUnixNano(startTimeMs * 1_000_000L)
                .setEndTimeUnixNano((startTimeMs + 50) * 1_000_000L)
                .addAttributes(stringAttribute("gen_ai.provider.name", semconvProvider))
                .addAttributes(stringAttribute("gen_ai.request.model", model))
                .addAttributes(intAttribute("gen_ai.usage.input_tokens", inputTokens))
                .addAttributes(intAttribute("gen_ai.usage.output_tokens", outputTokens))
                .build();
        var request = ExportTraceServiceRequest.newBuilder()
                .addResourceSpans(ResourceSpans.newBuilder()
                        .addScopeSpans(ScopeSpans.newBuilder().addSpans(otelSpan)))
                .build();

        otelResourceClient.exportProtobufTraces(Entity.entity(request.toByteArray(), "application/x-protobuf"),
                projectName, WORKSPACE_NAME, API_KEY, HttpStatus.SC_OK, null);

        var opikTraceId = OpenTelemetryMapper.convertOtelIdToUUIDv7(otelSpan.getTraceId().toByteArray(),
                startTimeMs);
        var expectedSpan = Span.builder()
                .id(OpenTelemetryMapper.convertOtelIdToUUIDv7(otelSpan.getSpanId().toByteArray(), startTimeMs))
                .traceId(opikTraceId)
                .name(otelSpan.getName())
                .type(SpanType.llm)
                .source(Source.SDK)
                .startTime(Instant.ofEpochMilli(startTimeMs))
                .endTime(Instant.ofEpochMilli(Duration.ofNanos(otelSpan.getEndTimeUnixNano()).toMillis()))
                .environment("")
                .model(model)
                .provider(storedProvider)
                .usage(Map.of("prompt_tokens", inputTokens, "completion_tokens", outputTokens,
                        "total_tokens", inputTokens + outputTokens))
                .metadata(JsonUtils.valueToTree(Map.of(
                        "provider", storedProvider,
                        "otel.trace_id", HexFormat.of().formatHex(otelSpan.getTraceId().toByteArray()),
                        "otel.span_id", HexFormat.of().formatHex(otelSpan.getSpanId().toByteArray()))))
                .build();
        var actualSpans = spanResourceClient.getByTraceIdAndProject(opikTraceId, projectName, WORKSPACE_NAME,
                API_KEY).content();
        assertThat(actualSpans)
                .usingRecursiveFieldByFieldElementComparatorIgnoringFields(SpanAssertions.IGNORED_FIELDS)
                .containsExactly(expectedSpan);
        // input at 1.00 and output at 10.00 per 1M tokens
        assertThat(actualSpans.getFirst().totalEstimatedCost())
                .isEqualByComparingTo(BigDecimal.valueOf(inputTokens).add(BigDecimal.valueOf(outputTokens * 10L))
                        .movePointLeft(6));
    }

    private KeyValue stringAttribute(String key, String value) {
        return KeyValue.newBuilder().setKey(key).setValue(AnyValue.newBuilder().setStringValue(value)).build();
    }

    private KeyValue intAttribute(String key, long value) {
        return KeyValue.newBuilder().setKey(key).setValue(AnyValue.newBuilder().setIntValue(value)).build();
    }

    // 1,500 text input tokens at $2.50, 500 audio input at $40, 500 text output at $10, 200 audio output at $80 and 300
    // reasoning at $30, per 1M
    @ParameterizedTest(name = "{0}")
    @MethodSource
    void audioAndReasoningTokensBillAtTheRowsRatesWhicheverKeysCarryThem(String description,
            Map<String, Integer> usage) {
        var span = span(audioModel, "openai", usage);

        spanResourceClient.batchCreateSpans(List.of(span), API_KEY, WORKSPACE_NAME);

        assertCost(span.id(), "0.05375");
    }

    static Stream<Arguments> audioAndReasoningTokensBillAtTheRowsRatesWhicheverKeysCarryThem() {
        return Stream.of(
                Arguments.of("the provider's detail keys", Map.of("prompt_tokens", 2000, "completion_tokens", 1000,
                        "prompt_tokens_details.audio_tokens", 500, "completion_tokens_details.audio_tokens", 200,
                        "completion_tokens_details.reasoning_tokens", 300)),
                Arguments.of("the built-in rates' own keys", Map.of("prompt_tokens", 2000, "completion_tokens", 1000,
                        BuiltInPricedField.AUDIO_INPUT_TOKENS, 500, BuiltInPricedField.AUDIO_OUTPUT_TOKENS, 200,
                        BuiltInPricedField.REASONING_TOKENS, 300)));
    }

    @Test
    void batchUsageUpdatePricesEachSpanWithItsOwnModelAndTheTraceTotalFollows() {
        var trace = createTrace();
        var organizationPriced = spanOn(trace, pricedModel, ONE_MILLION_IN_100K_OUT);
        var builtInPriced = spanOn(trace, "gpt-4o", ONE_MILLION_IN_100K_OUT);
        spanResourceClient.batchCreateSpans(List.of(organizationPriced, builtInPriced), API_KEY, WORKSPACE_NAME);

        batchUpdate(Set.of(organizationPriced.id(), builtInPriced.id()),
                updateOn(trace).usage(ONE_MILLION_EACH).build());

        // 1M × $1 + 1M × $10 on the organization's row, 1M × $2.50 + 1M × $10 on gpt-4o's built-in price
        assertCost(organizationPriced.id(), "11");
        assertCost(builtInPriced.id(), "12.5");
        assertThat(traceResourceClient.getById(trace.id(), WORKSPACE_NAME, API_KEY).totalEstimatedCost())
                .isEqualByComparingTo("23.5");
    }

    @Test
    void batchUsageUpdateAddsTheChargeOfACustomRate() {
        var model = randomModelName();
        savePricesWith(withWebSearchRate(fixedPrice(model, "openai", "2.50", "10.00"), "10"));
        var trace = createTrace();
        var span = spanOn(trace, model, Map.of("prompt_tokens", 1000, "completion_tokens", 100, "total_tokens", 1100));
        spanResourceClient.batchCreateSpans(List.of(span), API_KEY, WORKSPACE_NAME);
        assertCost(span.id(), "0.0035");

        batchUpdate(Set.of(span.id()), updateOn(trace).usage(Map.of("prompt_tokens", 1000, "completion_tokens", 100,
                "total_tokens", 1100, WEB_SEARCHES, 5)).build());

        // 5 searches at $10 per 1,000 on top of the tokens
        assertCost(span.id(), "0.0535");
    }

    @Test
    void batchModelUpdatePricesTheStoredUsageWithTheNewModel() {
        var trace = createTrace();
        var span = spanOn(trace, "gpt-4o", ONE_MILLION_IN_100K_OUT);
        spanResourceClient.batchCreateSpans(List.of(span), API_KEY, WORKSPACE_NAME);
        assertCost(span.id(), "3.5");

        batchUpdate(Set.of(span.id()), updateOn(trace).model(pricedModel).build());

        assertCost(span.id(), "2.00");
    }

    @Test
    void batchUsageUpdateKeepsACostTheClientSent() {
        var trace = createTrace();
        var sentCost = spanOn(trace, pricedModel, ONE_MILLION_IN_100K_OUT).toBuilder()
                .totalEstimatedCost(new BigDecimal("0.5"))
                .build();
        var priced = spanOn(trace, pricedModel, ONE_MILLION_IN_100K_OUT);
        spanResourceClient.batchCreateSpans(List.of(sentCost, priced), API_KEY, WORKSPACE_NAME);

        batchUpdate(Set.of(sentCost.id(), priced.id()), updateOn(trace).usage(ONE_MILLION_EACH).build());

        assertCost(sentCost.id(), "0.5");
        assertCost(priced.id(), "11");
    }

    @Test
    void batchUpdateOfTagsOnlyLeavesTheStoredCosts() {
        var model = randomModelName();
        savePricesWith(fixedPrice(model, "openai", "1.00", "10.00"));
        var trace = createTrace();
        var tagged = spanOn(trace, model, ONE_MILLION_IN_100K_OUT);
        var repriced = spanOn(trace, model, ONE_MILLION_IN_100K_OUT);
        spanResourceClient.batchCreateSpans(List.of(tagged, repriced), API_KEY, WORKSPACE_NAME);
        savePricesWith(fixedPrice(model, "openai", "2.00", "20.00"));

        batchUpdate(Set.of(tagged.id()), updateOn(trace).tags(Set.of("reviewed")).build());
        batchUpdate(Set.of(repriced.id()), updateOn(trace).usage(ONE_MILLION_IN_100K_OUT).build());

        // Priced at the row's first rates when created; only a usage update reprices at the new ones.
        assertCost(tagged.id(), "2.00");
        assertCost(repriced.id(), "4.00");
    }

    @Test
    void batchUsageUpdateCreatesNoSpanThatDoesNotExist() {
        var trace = createTrace();
        var existing = spanOn(trace, pricedModel, ONE_MILLION_IN_100K_OUT);
        var missing = spanOn(trace, pricedModel, ONE_MILLION_IN_100K_OUT);
        spanResourceClient.batchCreateSpans(List.of(existing), API_KEY, WORKSPACE_NAME);

        batchUpdate(Set.of(existing.id(), missing.id()), updateOn(trace).usage(ONE_MILLION_EACH).build());

        assertCost(existing.id(), "11");
        try (var response = spanResourceClient.callGetSpanIdApi(missing.id(), WORKSPACE_NAME, API_KEY)) {
            assertThat(response.getStatus()).isEqualTo(404);
        }
    }

    @Test
    void usageUpdateWithABlankModelAndProviderPricesTheStoredOnes() {
        var trace = createTrace();
        var updatedAlone = spanOn(trace, pricedModel, ONE_MILLION_IN_100K_OUT);
        var updatedInABatch = spanOn(trace, pricedModel, ONE_MILLION_IN_100K_OUT);
        spanResourceClient.batchCreateSpans(List.of(updatedAlone, updatedInABatch), API_KEY, WORKSPACE_NAME);
        var update = updateOn(trace).model(" ").provider("").usage(ONE_MILLION_EACH).build();

        spanResourceClient.updateSpan(updatedAlone.id(), update, API_KEY, WORKSPACE_NAME);
        batchUpdate(Set.of(updatedInABatch.id()), update);

        // The blank model and provider aren't written, so both spans are still priced by the organization's row
        assertCost(updatedAlone.id(), "11");
        assertCost(updatedInABatch.id(), "11");
    }

    @Test
    void usageUpdatePricesASpanWhoseModelIsOnlyInItsMetadata() {
        var trace = createTrace();
        var metadata = JsonUtils.createObjectNode().put("model", pricedModel);
        var updatedAlone = spanOn(trace, null, ONE_MILLION_IN_100K_OUT).toBuilder().metadata(metadata).build();
        var updatedInABatch = spanOn(trace, null, ONE_MILLION_IN_100K_OUT).toBuilder().metadata(metadata).build();
        spanResourceClient.batchCreateSpans(List.of(updatedAlone, updatedInABatch), API_KEY, WORKSPACE_NAME);
        assertCost(updatedAlone.id(), "2.00");
        assertCost(updatedInABatch.id(), "2.00");
        var update = updateOn(trace).usage(ONE_MILLION_EACH).build();

        spanResourceClient.updateSpan(updatedAlone.id(), update, API_KEY, WORKSPACE_NAME);
        batchUpdate(Set.of(updatedInABatch.id()), update);

        assertCost(updatedAlone.id(), "11");
        assertCost(updatedInABatch.id(), "11");
    }

    @Test
    void modelUpdateToAnUnpricedModelFallsBackOnTheCostInTheSpansMetadata() {
        var trace = createTrace();
        var metadata = JsonUtils.createObjectNode();
        metadata.putObject("cost").put("currency", "USD").put("total_cost", 0.42);
        var updatedAlone = spanOn(trace, pricedModel, ONE_MILLION_IN_100K_OUT).toBuilder().metadata(metadata).build();
        var updatedInABatch = spanOn(trace, pricedModel, ONE_MILLION_IN_100K_OUT).toBuilder().metadata(metadata)
                .build();
        spanResourceClient.batchCreateSpans(List.of(updatedAlone, updatedInABatch), API_KEY, WORKSPACE_NAME);
        assertCost(updatedAlone.id(), "2.00");
        assertCost(updatedInABatch.id(), "2.00");
        var update = updateOn(trace).model(randomModelName()).build();

        spanResourceClient.updateSpan(updatedAlone.id(), update, API_KEY, WORKSPACE_NAME);
        batchUpdate(Set.of(updatedInABatch.id()), update);

        assertCost(updatedAlone.id(), "0.42");
        assertCost(updatedInABatch.id(), "0.42");
    }

    @Test
    void batchUsageUpdatePricesEverySpanWhenTheBatchIsPricedInChunks() {
        var trace = createTrace();
        // More spans than the update prices at a time
        var spans = IntStream.range(0, 150)
                .mapToObj(__ -> spanOn(trace, pricedModel, ONE_MILLION_IN_100K_OUT))
                .toList();
        spanResourceClient.batchCreateSpans(spans, API_KEY, WORKSPACE_NAME);

        batchUpdate(spans.stream().map(Span::id).collect(Collectors.toSet()),
                updateOn(trace).usage(ONE_MILLION_EACH).build());

        // 150 spans × $11
        assertThat(traceResourceClient.getById(trace.id(), WORKSPACE_NAME, API_KEY).totalEstimatedCost())
                .isEqualByComparingTo("1650");
    }
}
