package com.comet.opik.api.resources.v1.priv;

import com.comet.opik.api.Source;
import com.comet.opik.api.Span;
import com.comet.opik.api.SpanUpdate;
import com.comet.opik.api.modelprice.CustomModelPriceList;
import com.comet.opik.api.resources.utils.ClickHouseContainerUtils;
import com.comet.opik.api.resources.utils.ClientSupportUtils;
import com.comet.opik.api.resources.utils.MigrationUtils;
import com.comet.opik.api.resources.utils.MySQLContainerUtils;
import com.comet.opik.api.resources.utils.RedisContainerUtils;
import com.comet.opik.api.resources.utils.SpanCostTestUtils;
import com.comet.opik.api.resources.utils.TestDropwizardAppExtensionUtils;
import com.comet.opik.api.resources.utils.TestDropwizardAppExtensionUtils.CustomConfig;
import com.comet.opik.api.resources.utils.TestUtils;
import com.comet.opik.api.resources.utils.resources.OpenTelemetryResourceClient;
import com.comet.opik.api.resources.utils.resources.SpanResourceClient;
import com.comet.opik.api.resources.utils.spans.SpanAssertions;
import com.comet.opik.domain.OpenTelemetryMapper;
import com.comet.opik.domain.ProjectService;
import com.comet.opik.domain.SpanType;
import com.comet.opik.extensions.DropwizardAppExtensionProvider;
import com.comet.opik.extensions.RegisterApp;
import com.comet.opik.podam.PodamFactoryUtils;
import com.comet.opik.utils.JsonUtils;
import com.google.protobuf.ByteString;
import com.redis.testcontainers.RedisContainer;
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
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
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
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;

import static com.comet.opik.api.resources.utils.ClickHouseContainerUtils.DATABASE_NAME;
import static com.comet.opik.api.resources.utils.SpanCostTestUtils.ONE_MILLION_EACH;
import static com.comet.opik.api.resources.utils.SpanCostTestUtils.ONE_MILLION_IN_100K_OUT;
import static com.comet.opik.api.resources.utils.SpanCostTestUtils.fixedPrice;
import static com.comet.opik.api.resources.utils.SpanCostTestUtils.randomModelName;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(DropwizardAppExtensionProvider.class)
class SpanOrganizationPricesTest {

    private static final String PRICES_URL_TEMPLATE = "%s/v1/private/model-prices";
    private static final String API_KEY = UUID.randomUUID().toString();
    private static final String WORKSPACE_NAME = ProjectService.DEFAULT_WORKSPACE_NAME;
    private static final String CUSTOM_PROVIDER = "ollama:local";
    // A real model, so the built-in price has a cache read rate the free row has to override.
    private static final String FREE_BUILT_IN_MODEL = "gpt-4.1-nano";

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
                        .customConfigs(List.of(new CustomConfig("serviceToggles.modelPricesEnabled", "true")))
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

    private SpanResourceClient spanResourceClient;
    private OpenTelemetryResourceClient otelResourceClient;

    @BeforeAll
    void beforeAll(ClientSupport client) {
        var baseURI = TestUtils.getBaseUrl(client);
        ClientSupportUtils.config(client);
        this.spanResourceClient = new SpanResourceClient(client, baseURI);
        this.otelResourceClient = new OpenTelemetryResourceClient(client, baseURI);

        var pricesUrl = PRICES_URL_TEMPLATE.formatted(baseURI);
        long expectedVersion;
        try (var response = client.target(pricesUrl).request().get()) {
            expectedVersion = response.readEntity(CustomModelPriceList.class).version();
        }
        var rows = List.of(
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
                        .set("alias_of", JsonUtils.createObjectNode().put("model", "gpt-4o")));
        try (var response = client.target(pricesUrl).request()
                .put(Entity.json(Map.of("rows", rows, "expected_version", expectedVersion)))) {
            assertThat(response.getStatus()).isEqualTo(200);
        }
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
                .metadata(JsonUtils.getMapper().valueToTree(Map.of("provider", storedProvider)))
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
}
