package com.comet.opik.api.resources.v1.priv;

import com.comet.opik.api.Span;
import com.comet.opik.api.SpanUpdate;
import com.comet.opik.api.modelprice.CustomModelPriceList;
import com.comet.opik.api.modelprice.CustomModelPriceReplaceResult;
import com.comet.opik.api.resources.utils.ClickHouseContainerUtils;
import com.comet.opik.api.resources.utils.ClientSupportUtils;
import com.comet.opik.api.resources.utils.MigrationUtils;
import com.comet.opik.api.resources.utils.MySQLContainerUtils;
import com.comet.opik.api.resources.utils.RedisContainerUtils;
import com.comet.opik.api.resources.utils.SpanCostTestUtils;
import com.comet.opik.api.resources.utils.TestDropwizardAppExtensionUtils;
import com.comet.opik.api.resources.utils.TestDropwizardAppExtensionUtils.CustomConfig;
import com.comet.opik.api.resources.utils.TestUtils;
import com.comet.opik.api.resources.utils.resources.SpanResourceClient;
import com.comet.opik.domain.ProjectService;
import com.comet.opik.domain.SpanDAO;
import com.comet.opik.domain.cost.BuiltInPricesVersion;
import com.comet.opik.domain.cost.ModelPriceService;
import com.comet.opik.extensions.DropwizardAppExtensionProvider;
import com.comet.opik.extensions.RegisterApp;
import com.comet.opik.infrastructure.auth.RequestContext;
import com.comet.opik.infrastructure.db.TransactionTemplateAsync;
import com.comet.opik.podam.PodamFactoryUtils;
import com.redis.testcontainers.RedisContainer;
import jakarta.ws.rs.client.Entity;
import org.apache.commons.lang3.RandomStringUtils;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.extension.ExtendWith;
import org.testcontainers.clickhouse.ClickHouseContainer;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.lifecycle.Startables;
import org.testcontainers.mysql.MySQLContainer;
import ru.vyarus.dropwizard.guice.test.ClientSupport;
import ru.vyarus.dropwizard.guice.test.jupiter.ext.TestDropwizardAppExtension;
import ru.vyarus.dropwizard.guice.test.jupiter.param.Jit;
import uk.co.jemos.podam.api.PodamFactory;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static com.comet.opik.api.resources.utils.ClickHouseContainerUtils.DATABASE_NAME;
import static com.comet.opik.api.resources.utils.SpanCostTestUtils.ONE_MILLION_EACH;
import static com.comet.opik.api.resources.utils.SpanCostTestUtils.ONE_MILLION_IN_100K_OUT;
import static com.comet.opik.api.resources.utils.SpanCostTestUtils.assertStoredCost;
import static com.comet.opik.api.resources.utils.SpanCostTestUtils.fixedPrice;
import static com.comet.opik.api.resources.utils.SpanCostTestUtils.randomModelName;
import static org.assertj.core.api.Assertions.assertThat;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(DropwizardAppExtensionProvider.class)
class SpanOrganizationPricesTest {

    private static final String PRICES_URL_TEMPLATE = "%s/v1/private/model-prices";
    private static final String API_KEY = UUID.randomUUID().toString();
    private static final String WORKSPACE_NAME = ProjectService.DEFAULT_WORKSPACE_NAME;
    private static final String CUSTOM_PROVIDER = "ollama:local";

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

    private SpanResourceClient spanResourceClient;
    private TransactionTemplateAsync templateAsync;
    private SpanDAO spanDAO;
    private ModelPriceService modelPriceService;
    private String organizationVersion;

    @BeforeAll
    void beforeAll(ClientSupport client, TransactionTemplateAsync templateAsync, @Jit SpanDAO spanDAO,
            @Jit ModelPriceService modelPriceService) {
        var baseURI = TestUtils.getBaseUrl(client);
        ClientSupportUtils.config(client);
        this.spanResourceClient = new SpanResourceClient(client, baseURI);
        this.templateAsync = templateAsync;
        this.spanDAO = spanDAO;
        this.modelPriceService = modelPriceService;

        var pricesUrl = PRICES_URL_TEMPLATE.formatted(baseURI);
        long expectedVersion;
        try (var response = client.target(pricesUrl).request().get()) {
            expectedVersion = response.readEntity(CustomModelPriceList.class).version();
        }
        var rows = List.of(
                fixedPrice(pricedModel, "openai", "1.00", "10.00"),
                fixedPrice(customProviderModel, CUSTOM_PROVIDER, "0.50", "1.50"),
                fixedPrice(selfHostedModel, "openai", "0.10", "0.20"),
                fixedPrice(freeModel, "openai", "0", "0"));
        try (var response = client.target(pricesUrl).request()
                .put(Entity.json(Map.of("rows", rows, "expected_version", expectedVersion)))) {
            assertThat(response.getStatus()).isEqualTo(200);
            var result = response.readEntity(CustomModelPriceReplaceResult.class);
            this.organizationVersion = "1.1;o" + result.version();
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

    @Test
    void batchSpanIsPricedWithTheOrganizationsRow() {
        var span = span(pricedModel, "openai", ONE_MILLION_IN_100K_OUT);

        spanResourceClient.batchCreateSpans(List.of(span), API_KEY, WORKSPACE_NAME);

        assertStoredCost(templateAsync, span.id(), "2.00", organizationVersion);
    }

    @Test
    void singleSpanIsPricedWithTheOrganizationsRow() {
        var span = span(pricedModel, "openai", ONE_MILLION_IN_100K_OUT);

        spanResourceClient.createSpan(span, API_KEY, WORKSPACE_NAME);

        assertStoredCost(templateAsync, span.id(), "2.00", organizationVersion);
    }

    @Test
    void costTheClientSentWinsOverTheOrganizationsRow() {
        var span = span(pricedModel, "openai", ONE_MILLION_IN_100K_OUT).toBuilder()
                .totalEstimatedCost(new BigDecimal("0.5"))
                .build();

        spanResourceClient.batchCreateSpans(List.of(span), API_KEY, WORKSPACE_NAME);

        assertStoredCost(templateAsync, span.id(), "0.5", "");
    }

    @Test
    void modelWithoutARowIsPricedWithBuiltInPricesAndStampedWithThePriceFiles() {
        var span = span("gpt-4o", "openai", ONE_MILLION_IN_100K_OUT);

        spanResourceClient.batchCreateSpans(List.of(span), API_KEY, WORKSPACE_NAME);

        // 1M*2.5e-6 + 100k*1e-5
        assertStoredCost(templateAsync, span.id(), "3.5", BuiltInPricesVersion.VERSION);
    }

    @Test
    void createAfterAFreeUpdateStampsTheCostItStores() {
        var span = span("gpt-4o", "openai", ONE_MILLION_IN_100K_OUT);
        spanResourceClient.updateSpan(span.id(), freeUpdate(span), API_KEY, WORKSPACE_NAME);
        assertStoredCost(templateAsync, span.id(), "0", organizationVersion);

        spanResourceClient.createSpan(span, API_KEY, WORKSPACE_NAME);

        assertStoredCost(templateAsync, span.id(), "3.5", BuiltInPricesVersion.VERSION);
    }

    @Test
    void createWithoutUsageAfterAFreeUpdateKeepsTheOrganizationsVersion() {
        var span = span(freeModel, "openai", null);
        spanResourceClient.updateSpan(span.id(), freeUpdate(span), API_KEY, WORKSPACE_NAME);

        spanResourceClient.createSpan(span, API_KEY, WORKSPACE_NAME);

        assertStoredCost(templateAsync, span.id(), "0", organizationVersion);
    }

    @Test
    void createWithACostOfZeroAfterAFreeUpdateKeepsTheClientsCost() {
        var span = span(freeModel, "openai", null);
        spanResourceClient.updateSpan(span.id(), freeUpdate(span), API_KEY, WORKSPACE_NAME);

        spanResourceClient.createSpan(span.toBuilder().totalEstimatedCost(BigDecimal.ZERO).build(), API_KEY,
                WORKSPACE_NAME);

        assertStoredCost(templateAsync, span.id(), "0", "");
    }

    @Test
    void freeRowOfAnUpdateThatMissedTheStoredSpanReplacesItsBuiltInCost() {
        var span = span("gpt-4o", "openai", ONE_MILLION_IN_100K_OUT);
        spanResourceClient.createSpan(span, API_KEY, WORKSPACE_NAME);
        var projectId = spanResourceClient.getById(span.id(), WORKSPACE_NAME, API_KEY).projectId();

        // What a lost race looks like: the update didn't find the span, so it partially inserts over it.
        modelPriceService.layersFor()
                .flatMap(layers -> spanDAO.partialInsert(span.id(), projectId, freeUpdate(span), layers))
                .contextWrite(ctx -> ctx.put(RequestContext.USER_NAME, ProjectService.DEFAULT_USER)
                        .put(RequestContext.WORKSPACE_ID, ProjectService.DEFAULT_WORKSPACE_ID))
                .block();

        assertStoredCost(templateAsync, span.id(), "0", organizationVersion);
    }

    @Test
    void freeRowReadsBackAsAZeroCostAndAMissingPriceAsNone() {
        var free = span(freeModel, "openai", ONE_MILLION_IN_100K_OUT);
        var unpriced = span(randomModelName(), "openai", ONE_MILLION_IN_100K_OUT);

        spanResourceClient.batchCreateSpans(List.of(free, unpriced), API_KEY, WORKSPACE_NAME);

        assertThat(spanResourceClient.getById(free.id(), WORKSPACE_NAME, API_KEY).totalEstimatedCost()).isZero();
        assertThat(spanResourceClient.getById(unpriced.id(), WORKSPACE_NAME, API_KEY).totalEstimatedCost()).isNull();
    }

    @Test
    void updateThatAddsUsageIsPricedOnceWithTheOrganizationsRow() {
        var span = span(pricedModel, "openai", null);
        spanResourceClient.createSpan(span, API_KEY, WORKSPACE_NAME);

        spanResourceClient.updateSpan(span.id(), SpanUpdate.builder()
                .projectName(span.projectName())
                .traceId(span.traceId())
                .parentSpanId(span.parentSpanId())
                .usage(ONE_MILLION_IN_100K_OUT)
                .build(), API_KEY, WORKSPACE_NAME);

        assertStoredCost(templateAsync, span.id(), "2.00", organizationVersion);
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

        assertStoredCost(templateAsync, spanId, "2.00", organizationVersion);
    }

    @Test
    void playgroundSpanOfACustomProviderIsPricedByARowWithTheSpansNames() {
        var span = span(customProviderModel, CUSTOM_PROVIDER, ONE_MILLION_EACH);

        spanResourceClient.batchCreateSpans(List.of(span), API_KEY, WORKSPACE_NAME);

        assertStoredCost(templateAsync, span.id(), "2.00", organizationVersion);
    }

    @Test
    void sdkSpanOfASelfHostedModelIsPricedByARowWithTheSpansNames() {
        var span = span(selfHostedModel, "openai", ONE_MILLION_EACH);

        spanResourceClient.batchCreateSpans(List.of(span), API_KEY, WORKSPACE_NAME);

        assertStoredCost(templateAsync, span.id(), "0.30", organizationVersion);
    }
}
