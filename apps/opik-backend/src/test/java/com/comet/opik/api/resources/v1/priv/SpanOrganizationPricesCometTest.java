package com.comet.opik.api.resources.v1.priv;

import com.comet.opik.api.Span;
import com.comet.opik.api.SpanUpdate;
import com.comet.opik.api.modelprice.CustomModelPriceReplaceResult;
import com.comet.opik.api.resources.utils.AuthTestUtils;
import com.comet.opik.api.resources.utils.ClickHouseContainerUtils;
import com.comet.opik.api.resources.utils.ClientSupportUtils;
import com.comet.opik.api.resources.utils.MigrationUtils;
import com.comet.opik.api.resources.utils.MySQLContainerUtils;
import com.comet.opik.api.resources.utils.RedisContainerUtils;
import com.comet.opik.api.resources.utils.SpanCostTestUtils;
import com.comet.opik.api.resources.utils.TestDropwizardAppExtensionUtils;
import com.comet.opik.api.resources.utils.TestDropwizardAppExtensionUtils.CustomConfig;
import com.comet.opik.api.resources.utils.TestUtils;
import com.comet.opik.api.resources.utils.WireMockUtils;
import com.comet.opik.api.resources.utils.resources.SpanResourceClient;
import com.comet.opik.domain.cost.BuiltInPricesVersion;
import com.comet.opik.extensions.DropwizardAppExtensionProvider;
import com.comet.opik.extensions.RegisterApp;
import com.comet.opik.infrastructure.db.TransactionTemplateAsync;
import com.comet.opik.podam.PodamFactoryUtils;
import com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder;
import com.redis.testcontainers.RedisContainer;
import jakarta.ws.rs.client.Entity;
import jakarta.ws.rs.core.HttpHeaders;
import org.apache.commons.lang3.RandomStringUtils;
import org.jdbi.v3.core.Jdbi;
import org.junit.jupiter.api.AfterAll;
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
import uk.co.jemos.podam.api.PodamFactory;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static com.comet.opik.api.resources.utils.ClickHouseContainerUtils.DATABASE_NAME;
import static com.comet.opik.api.resources.utils.SpanCostTestUtils.ONE_MILLION_EACH;
import static com.comet.opik.api.resources.utils.SpanCostTestUtils.ONE_MILLION_IN_100K_OUT;
import static com.comet.opik.api.resources.utils.SpanCostTestUtils.assertStoredCost;
import static com.comet.opik.api.resources.utils.SpanCostTestUtils.fixedPrice;
import static com.comet.opik.api.resources.utils.SpanCostTestUtils.randomModelName;
import static com.comet.opik.infrastructure.auth.RequestContext.WORKSPACE_HEADER;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.matchingJsonPath;
import static com.github.tomakehurst.wiremock.client.WireMock.notFound;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.serverError;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(DropwizardAppExtensionProvider.class)
class SpanOrganizationPricesCometTest {

    private static final String PRICES_URL_TEMPLATE = "%s/v1/private/model-prices";
    private static final String USER = UUID.randomUUID().toString();
    // gpt-5-mini at its built-in rates: 1M*2.5e-7 + 100k*2e-6
    private static final String BUILT_IN_MODEL = "gpt-5-mini";
    private static final String BUILT_IN_COST = "0.45";

    private final RedisContainer REDIS = RedisContainerUtils.newRedisContainer();
    private final MySQLContainer MYSQL = MySQLContainerUtils.newMySQLContainer();
    private final GenericContainer<?> ZOOKEEPER_CONTAINER = ClickHouseContainerUtils.newZookeeperContainer();
    private final ClickHouseContainer CLICKHOUSE = ClickHouseContainerUtils.newClickHouseContainer(ZOOKEEPER_CONTAINER);
    private final WireMockUtils.WireMockRuntime wireMock;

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
                        .customConfigs(List.of(new CustomConfig("serviceToggles.modelPricesEnabled", "true")))
                        .build());
    }

    private final PodamFactory podamFactory = PodamFactoryUtils.newPodamFactory();

    private String baseURI;
    private ClientSupport client;
    private SpanResourceClient spanResourceClient;
    private TransactionTemplateAsync templateAsync;

    @BeforeAll
    void beforeAll(ClientSupport client, TransactionTemplateAsync templateAsync) {
        this.baseURI = TestUtils.getBaseUrl(client);
        this.client = client;
        ClientSupportUtils.config(client);
        this.spanResourceClient = new SpanResourceClient(client, baseURI);
        this.templateAsync = templateAsync;
    }

    @AfterAll
    void tearDownAll() {
        wireMock.server().stop();
    }

    private record Workspace(String apiKey, String name) {
    }

    private Workspace workspaceWhoseOrganizationLookupAnswers(ResponseDefinitionBuilder answer) {
        var workspace = new Workspace(UUID.randomUUID().toString(), UUID.randomUUID().toString());
        AuthTestUtils.mockTargetWorkspace(wireMock.server(), workspace.apiKey(), workspace.name(),
                UUID.randomUUID().toString(), USER);
        wireMock.server().stubFor(post(urlPathEqualTo("/opik/workspace-organization"))
                .withHeader(HttpHeaders.AUTHORIZATION, equalTo(workspace.apiKey()))
                .withRequestBody(matchingJsonPath("$.workspaceName", equalTo(workspace.name())))
                .willReturn(answer));
        return workspace;
    }

    private static ResponseDefinitionBuilder adminOfANewOrganization() {
        return okJson("""
                {"organizationId": "%s", "organizationName": "%s", "isOrganizationAdmin": true}
                """.formatted(UUID.randomUUID(), RandomStringUtils.secure().nextAlphanumeric(10)));
    }

    private long savePrices(Workspace workspace, List<?> rows) {
        try (var response = client.target(PRICES_URL_TEMPLATE.formatted(baseURI)).request()
                .header(HttpHeaders.AUTHORIZATION, workspace.apiKey())
                .header(WORKSPACE_HEADER, workspace.name())
                .put(Entity.json(Map.of("rows", rows)))) {
            assertThat(response.getStatus()).isEqualTo(200);
            return response.readEntity(CustomModelPriceReplaceResult.class).version();
        }
    }

    private UUID createSpan(Workspace workspace, String model) {
        return createSpan(workspace, model, ONE_MILLION_IN_100K_OUT).id();
    }

    private Span createSpan(Workspace workspace, String model, Map<String, Integer> usage) {
        var span = SpanCostTestUtils.spanToPrice(podamFactory, model, "openai", usage);
        spanResourceClient.batchCreateSpans(List.of(span), workspace.apiKey(), workspace.name());
        return span;
    }

    private void updateUsage(Workspace workspace, Span span, Map<String, Integer> usage) {
        spanResourceClient.updateSpan(span.id(), SpanUpdate.builder()
                .projectName(span.projectName())
                .traceId(span.traceId())
                .parentSpanId(span.parentSpanId())
                .usage(usage)
                .build(), workspace.apiKey(), workspace.name());
    }

    private void renameTable(String from, String to) {
        Jdbi.create(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword())
                .useHandle(handle -> handle.execute("RENAME TABLE %s TO %s".formatted(from, to)));
    }

    @Test
    void spanOfAWorkspaceInAnOrganizationIsPricedWithItsRow() {
        var workspace = workspaceWhoseOrganizationLookupAnswers(adminOfANewOrganization());
        var model = randomModelName();
        long version = savePrices(workspace, List.of(fixedPrice(model, "openai", "1.00", "10.00")));

        var spanId = createSpan(workspace, model);

        assertStoredCost(templateAsync, spanId, "2.00", "1.1;o" + version);
    }

    @Test
    void spanOfAWorkspaceWithNoOrganizationIsPricedWithBuiltInPrices() {
        var workspace = workspaceWhoseOrganizationLookupAnswers(notFound());

        var spanId = createSpan(workspace, BUILT_IN_MODEL);

        assertStoredCost(templateAsync, spanId, BUILT_IN_COST, BuiltInPricesVersion.VERSION);
    }

    @Test
    void failedOrganizationLookupPricesWithBuiltInPricesAndMarksTheSpan() {
        var workspace = workspaceWhoseOrganizationLookupAnswers(serverError());

        var spanId = createSpan(workspace, BUILT_IN_MODEL);

        assertStoredCost(templateAsync, spanId, BUILT_IN_COST, "1.1;fb");
    }

    @Test
    void pricesThatFailToLoadPriceWithBuiltInPricesAndMarkTheSpan() {
        // A new organization has nothing cached, so pricing reads MySQL, where the table is gone.
        var workspace = workspaceWhoseOrganizationLookupAnswers(adminOfANewOrganization());

        renameTable("model_prices", "model_prices_unavailable");
        UUID spanId;
        try {
            spanId = createSpan(workspace, BUILT_IN_MODEL);
        } finally {
            renameTable("model_prices_unavailable", "model_prices");
        }

        assertStoredCost(templateAsync, spanId, BUILT_IN_COST, "1.1;fb");
    }

    @Test
    void updateThatAddsUsageWhenTheLookupFailsMarksASpanItCannotPrice() {
        var workspace = workspaceWhoseOrganizationLookupAnswers(serverError());
        var span = createSpan(workspace, randomModelName(), null);

        updateUsage(workspace, span, ONE_MILLION_IN_100K_OUT);

        assertStoredCost(templateAsync, span.id(), "0", "1.1;fb");
    }

    @Test
    void updateOfASpanNotCreatedYetWhenTheLookupFailsMarksIt() {
        var workspace = workspaceWhoseOrganizationLookupAnswers(serverError());
        var span = SpanCostTestUtils.spanToPrice(podamFactory, randomModelName(), "openai", null);

        updateUsage(workspace, span, ONE_MILLION_IN_100K_OUT);

        assertStoredCost(templateAsync, span.id(), "0", "1.1;fb");
    }

    @Test
    void updateWhenPricesFailToLoadKeepsTheStoredCostAndMarksIt() {
        var workspace = workspaceWhoseOrganizationLookupAnswers(adminOfANewOrganization());
        var model = randomModelName();
        long version = savePrices(workspace, List.of(fixedPrice(model, "openai", "1.00", "10.00")));
        var span = createSpan(workspace, model, ONE_MILLION_IN_100K_OUT);
        assertStoredCost(templateAsync, span.id(), "2.00", "1.1;o" + version);
        // The save evicts the cached list, so the update reads MySQL, where the table is gone.
        savePrices(workspace, List.of(fixedPrice(model, "openai", "2.00", "20.00")));

        renameTable("model_prices", "model_prices_unavailable");
        try {
            updateUsage(workspace, span, ONE_MILLION_EACH);
        } finally {
            renameTable("model_prices_unavailable", "model_prices");
        }

        assertStoredCost(templateAsync, span.id(), "2.00", "1.1;fb");
    }
}
