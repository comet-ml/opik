package com.comet.opik.api.resources.v1.priv;

import com.comet.opik.api.modelprice.CustomModelPriceCatalog;
import com.comet.opik.api.modelprice.CustomModelPriceCatalogEntry;
import com.comet.opik.api.modelprice.CustomModelPriceCatalogType;
import com.comet.opik.api.modelprice.CustomModelPriceHistoryPage;
import com.comet.opik.api.modelprice.CustomModelPriceLine;
import com.comet.opik.api.modelprice.CustomModelPriceList;
import com.comet.opik.api.modelprice.CustomModelPriceMatch;
import com.comet.opik.api.modelprice.CustomModelPriceRates;
import com.comet.opik.api.modelprice.CustomModelPriceReplaceResult;
import com.comet.opik.api.modelprice.CustomModelPriceResolution;
import com.comet.opik.api.modelprice.CustomModelPriceRow;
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
import com.comet.opik.domain.cost.BuiltInPricesVersion;
import com.comet.opik.domain.cost.CostSource;
import com.comet.opik.domain.cost.CustomModelPrice;
import com.comet.opik.domain.cost.ModelPriceMapper;
import com.comet.opik.extensions.DropwizardAppExtensionProvider;
import com.comet.opik.extensions.RegisterApp;
import com.comet.opik.infrastructure.bi.BiEvent;
import com.comet.opik.infrastructure.http.CorsFactory;
import com.comet.opik.utils.JsonUtils;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder;
import com.github.tomakehurst.wiremock.http.Fault;
import com.redis.testcontainers.RedisContainer;
import io.dropwizard.jersey.errors.ErrorMessage;
import jakarta.ws.rs.client.Entity;
import jakarta.ws.rs.client.Invocation;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.Response;
import org.apache.commons.lang3.RandomStringUtils;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.testcontainers.clickhouse.ClickHouseContainer;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.lifecycle.Startables;
import org.testcontainers.mysql.MySQLContainer;
import ru.vyarus.dropwizard.guice.test.ClientSupport;
import ru.vyarus.dropwizard.guice.test.jupiter.ext.TestDropwizardAppExtension;

import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import static com.comet.opik.api.resources.utils.ClickHouseContainerUtils.DATABASE_NAME;
import static com.comet.opik.infrastructure.auth.RequestContext.WORKSPACE_HEADER;
import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.forbidden;
import static com.github.tomakehurst.wiremock.client.WireMock.matchingJsonPath;
import static com.github.tomakehurst.wiremock.client.WireMock.notFound;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.serverError;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(DropwizardAppExtensionProvider.class)
class ModelPricesResourceCometTest {

    private static final String URL_TEMPLATE = "%s/v1/private/model-prices";
    private static final String API_KEY = UUID.randomUUID().toString();
    private static final String USER = UUID.randomUUID().toString();
    private static final String WORKSPACE_ID = UUID.randomUUID().toString();
    private static final String WORKSPACE_NAME = UUID.randomUUID().toString();
    private static final String EVENTS_PATH = "/v1/notify/event";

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

        wireMock.server().stubFor(post(urlPathEqualTo(EVENTS_PATH))
                .willReturn(okJson("{\"message\":\"Event added successfully\",\"success\":\"true\"}")));

        APP = TestDropwizardAppExtensionUtils.newTestDropwizardAppExtension(
                TestDropwizardAppExtensionUtils.AppContextConfig.builder()
                        .jdbcUrl(MYSQL.getJdbcUrl())
                        .databaseAnalyticsFactory(databaseAnalyticsFactory)
                        .runtimeInfo(wireMock.runtimeInfo())
                        .redisUrl(REDIS.getRedisURI())
                        .usageReportEnabled(true)
                        .usageReportUrl(wireMock.runtimeInfo().getHttpBaseUrl() + EVENTS_PATH)
                        .customConfigs(List.of(new CustomConfig("analytics.enabled", "true")))
                        .build());
    }

    private String baseURI;
    private ClientSupport client;

    @BeforeAll
    void beforeAll(ClientSupport client) {
        this.baseURI = TestUtils.getBaseUrl(client);
        this.client = client;

        ClientSupportUtils.config(client);

        AuthTestUtils.mockTargetWorkspace(wireMock.server(), API_KEY, WORKSPACE_NAME, WORKSPACE_ID, USER);
    }

    @AfterAll
    void tearDownAll() {
        wireMock.server().stop();
    }

    private Invocation.Builder request(String path) {
        return request(path, API_KEY, WORKSPACE_NAME);
    }

    private Invocation.Builder request(String path, String apiKey, String workspaceName) {
        return client.target(URL_TEMPLATE.formatted(baseURI) + path)
                .request()
                .header(HttpHeaders.AUTHORIZATION, apiKey)
                .header(WORKSPACE_HEADER, workspaceName);
    }

    private record Workspace(String apiKey, String name, String id) {
    }

    private Workspace workspaceWhoseOrganizationLookupAnswers(ResponseDefinitionBuilder answer) {
        var workspace = new Workspace(UUID.randomUUID().toString(), UUID.randomUUID().toString(),
                UUID.randomUUID().toString());
        AuthTestUtils.mockTargetWorkspace(wireMock.server(), workspace.apiKey(), workspace.name(), workspace.id(),
                USER);
        wireMock.server().stubFor(post(urlPathEqualTo("/opik/workspace-organization"))
                .withHeader(HttpHeaders.AUTHORIZATION, equalTo(workspace.apiKey()))
                .withRequestBody(matchingJsonPath("$.workspaceName", equalTo(workspace.name())))
                .willReturn(answer));
        return workspace;
    }

    private static ResponseDefinitionBuilder adminOf(String organizationId) {
        return okJson("""
                {"organizationId": "%s", "organizationName": "%s", "isOrganizationAdmin": true}
                """.formatted(organizationId, RandomStringUtils.secure().nextAlphanumeric(10)));
    }

    private CustomModelPriceList find() {
        try (var response = request("").get()) {
            assertThat(response.getStatus()).isEqualTo(200);
            return response.readEntity(CustomModelPriceList.class);
        }
    }

    private CustomModelPriceList find(Workspace workspace) {
        try (var response = request("", workspace.apiKey(), workspace.name()).get()) {
            assertThat(response.getStatus()).isEqualTo(200);
            return response.readEntity(CustomModelPriceList.class);
        }
    }

    private void save(Workspace workspace, List<ObjectNode> rows) {
        try (var response = request("", workspace.apiKey(), workspace.name())
                .put(Entity.json(Map.of("rows", rows)))) {
            assertThat(response.getStatus()).isEqualTo(200);
        }
    }

    private Response resolve(Workspace workspace, String model) {
        return request("/resolve", workspace.apiKey(), workspace.name()).post(Entity.json(Map.of("model", model,
                "provider", "openai", "usage", Map.of("prompt_tokens", 1000, "completion_tokens", 500))));
    }

    private Response replace(Workspace workspace, List<ObjectNode> rows, Long expectedVersion, boolean dryRun,
            Map<String, String> headers) {
        var request = client.target(URL_TEMPLATE.formatted(baseURI))
                .queryParam("dry_run", dryRun)
                .request()
                .header(HttpHeaders.AUTHORIZATION, workspace.apiKey())
                .header(WORKSPACE_HEADER, workspace.name());
        headers.forEach(request::header);
        var body = new HashMap<String, Object>();
        body.put("rows", rows);
        if (expectedVersion != null) {
            body.put("expected_version", expectedVersion);
        }
        return request.put(Entity.json(body));
    }

    private BiEvent sentEvent(String eventType, String organizationId) {
        var sent = postRequestedFor(urlPathEqualTo(EVENTS_PATH))
                .withRequestBody(matchingJsonPath("$.event_type", equalTo(eventType))
                        .and(matchingJsonPath("$.event_properties.organization_id", equalTo(organizationId))));
        var requests = Awaitility.await().atMost(10, TimeUnit.SECONDS)
                .until(() -> wireMock.server().findAll(sent), found -> !found.isEmpty());
        assertThat(requests).hasSize(1);
        return JsonUtils.readValue(requests.getFirst().getBodyAsString(), BiEvent.class);
    }

    private CustomModelPriceResolution resolveAt(Workspace workspace, String model, long listVersion) {
        try (var response = request("/resolve", workspace.apiKey(), workspace.name()).post(Entity.json(Map.of(
                "model", model, "provider", "openai", "usage", Map.of("prompt_tokens", 1000),
                "list_version", listVersion)))) {
            assertThat(response.getStatus()).isEqualTo(200);
            return response.readEntity(CustomModelPriceResolution.class);
        }
    }

    private void assertOrganizationLookups(Workspace workspace, int count) {
        wireMock.server().verify(count, postRequestedFor(urlPathEqualTo("/opik/workspace-organization"))
                .withHeader(HttpHeaders.AUTHORIZATION, equalTo(workspace.apiKey())));
    }

    private static ObjectNode fixedRow(String model) {
        return JsonUtils.createObjectNode().put("model", model).put("provider", "openai").put("kind", "fixed")
                .put("input_price", "2.00");
    }

    private static ObjectNode aliasRow(String model, String target) {
        var row = JsonUtils.createObjectNode().put("model", model).put("provider", "openai").put("kind", "alias");
        row.putObject("alias_of").put("model", target).put("provider", "openai");
        return row;
    }

    private static String randomModel() {
        return RandomStringUtils.secure().nextAlphanumeric(10).toLowerCase(Locale.ROOT);
    }

    // gpt-5-mini at its built-in rates: 1000*2.5e-7 + 500*2e-6
    private static CustomModelPriceResolution builtInResolution() {
        return CustomModelPriceResolution.builder()
                .model("gpt-5-mini")
                .provider("openai")
                .cost("0.00125")
                .costSource(CostSource.BUILT_IN)
                .listVersion(0)
                .costVersion(BuiltInPricesVersion.VERSION)
                .match(CustomModelPriceMatch.builder().provider("openai").nameForm("exact").build())
                .lines(List.of(
                        line("input", "0.25", CostSource.BUILT_IN),
                        line("output", "2", CostSource.BUILT_IN),
                        line("cache_read", "0.025", CostSource.BUILT_IN),
                        line("cache_write", "0", CostSource.NONE)))
                .build();
    }

    @Test
    void findWithAnUnknownOrganizationReturnsAnEmptyList() {
        assertThat(find()).isEqualTo(CustomModelPriceList.EMPTY);
    }

    @Test
    void catalogWithAnUnknownOrganizationListsOnlyTheBuiltInPricesAtVersionZero() {
        var gpt4oRates = CustomModelPriceRates.builder()
                .inputPrice("2.5")
                .outputPrice("10")
                .cacheReadPrice("1.25")
                .build();

        try (var response = request("/catalog").get()) {
            assertThat(response.getStatus()).isEqualTo(200);
            var catalog = response.readEntity(CustomModelPriceCatalog.class);
            assertThat(catalog.version()).isZero();
            assertThat(catalog.entries())
                    .contains(CustomModelPriceCatalogEntry.builder()
                            .model("gpt-4o")
                            .provider("openai")
                            .type(CustomModelPriceCatalogType.DEFAULT)
                            .mode("chat")
                            .builtIn(gpt4oRates)
                            .prices(gpt4oRates)
                            .build())
                    .allSatisfy(entry -> assertThat(entry.type()).isEqualTo(CustomModelPriceCatalogType.DEFAULT));
        }
    }

    @Test
    void replaceWithAnUnknownOrganizationIsRefusedAndSavesNothing() {
        var row = JsonUtils.createObjectNode().put("model", "gpt-4o").put("provider", "openai").put("kind", "fixed")
                .put("input_price", "2.00");

        try (var response = request("").put(Entity.json(Map.of("rows", List.of(row))))) {
            assertThat(response.getStatus()).isEqualTo(403);
            assertThat(response.readEntity(ErrorMessage.class).getMessage())
                    .isEqualTo("The organization of this workspace is unknown, so its organization settings can't"
                            + " be changed");
        }
        assertThat(find()).isEqualTo(CustomModelPriceList.EMPTY);
    }

    @Test
    void historyWithAnUnknownOrganizationIsEmpty() {
        try (var response = request("/history").get()) {
            assertThat(response.getStatus()).isEqualTo(200);
            assertThat(response.readEntity(CustomModelPriceHistoryPage.class).total()).isZero();
        }
    }

    @Test
    void resolveWithAnUnknownOrganizationUsesTheBuiltInPrice() {
        try (var response = resolve(new Workspace(API_KEY, WORKSPACE_NAME, WORKSPACE_ID), "gpt-5-mini")) {
            assertThat(response.getStatus()).isEqualTo(200);
            assertThat(response.readEntity(CustomModelPriceResolution.class)).isEqualTo(builtInResolution());
        }
    }

    @Test
    void findWithAKnownOrganizationReturnsItsList() {
        var workspace = workspaceWhoseOrganizationLookupAnswers(adminOf(UUID.randomUUID().toString()));
        String model = randomModel();
        var row = fixedRow(model);
        long version;
        try (var response = request("", workspace.apiKey(), workspace.name())
                .put(Entity.json(Map.of("rows", List.of(row))))) {
            assertThat(response.getStatus()).isEqualTo(200);
            version = response.readEntity(CustomModelPriceReplaceResult.class).version();
        }

        try (var response = request("", workspace.apiKey(), workspace.name()).get()) {
            assertThat(response.getStatus()).isEqualTo(200);
            assertThat(response.readEntity(CustomModelPriceList.class))
                    .usingRecursiveComparison()
                    .ignoringFields("rows.id", "rows.createdAt", "rows.createdBy", "rows.lastUpdatedAt",
                            "rows.lastUpdatedBy")
                    .isEqualTo(CustomModelPriceList.builder()
                            .version(version)
                            .rows(List.of(CustomModelPriceRow.builder()
                                    .model(model)
                                    .provider("openai")
                                    .kind(CustomModelPrice.Kind.FIXED)
                                    .inputPrice("2")
                                    .build()))
                            .fields(List.of())
                            .builtInFields(ModelPriceMapper.INSTANCE.builtInFields())
                            .customRatesEnabled(true)
                            .build());
        }
    }

    static Stream<Arguments> cometFailures() {
        return Stream.of(
                arguments("a server error", serverError()),
                arguments("a connection failure", aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER)),
                arguments("a success without a body", aResponse().withStatus(200)));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("cometFailures")
    void findHistoryAndResolveAnswer503WhenTheOrganizationLookupFails(String name,
            ResponseDefinitionBuilder failure) {
        var workspace = workspaceWhoseOrganizationLookupAnswers(failure);
        var expected = new ErrorMessage(503, "Could not find the organization of this workspace, please try again");

        try (var response = request("", workspace.apiKey(), workspace.name()).get()) {
            assertThat(response.getStatus()).isEqualTo(503);
            assertThat(response.readEntity(ErrorMessage.class)).isEqualTo(expected);
        }
        try (var response = request("/history", workspace.apiKey(), workspace.name()).get()) {
            assertThat(response.getStatus()).isEqualTo(503);
            assertThat(response.readEntity(ErrorMessage.class)).isEqualTo(expected);
        }
        try (var response = resolve(workspace, "gpt-5-mini")) {
            assertThat(response.getStatus()).isEqualTo(503);
            assertThat(response.readEntity(ErrorMessage.class)).isEqualTo(expected);
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("cometFailures")
    void catalogAnswers503WhenTheOrganizationLookupFails(String name, ResponseDefinitionBuilder failure) {
        var workspace = workspaceWhoseOrganizationLookupAnswers(failure);

        try (var response = request("/catalog", workspace.apiKey(), workspace.name()).get()) {
            assertThat(response.getStatus()).isEqualTo(503);
            assertThat(response.readEntity(ErrorMessage.class)).isEqualTo(
                    new ErrorMessage(503, "Could not find the organization of this workspace, please try again"));
        }
    }

    @Test
    void failedLookupIsRememberedSoResolveAsksCometOnce() {
        var workspace = workspaceWhoseOrganizationLookupAnswers(serverError());

        for (int call = 0; call < 2; call++) {
            try (var response = resolve(workspace, "gpt-5-mini")) {
                assertThat(response.getStatus()).isEqualTo(503);
            }
        }

        assertOrganizationLookups(workspace, 1);
    }

    static Stream<Arguments> answersWithoutAnOrganization() {
        return Stream.of(
                arguments("a workspace without an organization", notFound()),
                arguments("a caller Comet denies", forbidden()));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("answersWithoutAnOrganization")
    void workspaceWithoutAnOrganizationHasNoRowsAndResolvesWithBuiltInPrices(String name,
            ResponseDefinitionBuilder answer) {
        var workspace = workspaceWhoseOrganizationLookupAnswers(answer);

        assertThat(find(workspace)).isEqualTo(CustomModelPriceList.EMPTY);
        try (var response = resolve(workspace, "gpt-5-mini")) {
            assertThat(response.getStatus()).isEqualTo(200);
            assertThat(response.readEntity(CustomModelPriceResolution.class)).isEqualTo(builtInResolution());
        }
    }

    @Test
    void organizationWithoutRowsHasAnEmptyListAtVersionZero() {
        var workspace = workspaceWhoseOrganizationLookupAnswers(adminOf(UUID.randomUUID().toString()));

        assertThat(find(workspace)).isEqualTo(CustomModelPriceList.EMPTY.toBuilder()
                .fields(List.of())
                .builtInFields(ModelPriceMapper.INSTANCE.builtInFields())
                .build());
    }

    @Test
    void findAsksCometEveryTimeAndResolveUsesTheOrganizationItRemembered() {
        var workspace = workspaceWhoseOrganizationLookupAnswers(adminOf(UUID.randomUUID().toString()));
        var model = randomModel();
        save(workspace, List.of(fixedRow(model)));

        find(workspace);
        find(workspace);
        try (var response = resolve(workspace, model)) {
            assertThat(response.getStatus()).isEqualTo(200);
            assertThat(response.readEntity(CustomModelPriceResolution.class).costSource())
                    .isEqualTo(CostSource.ORGANIZATION);
        }

        // The save checks the caller is an admin, and each find asks again; resolve reads what they remembered.
        assertOrganizationLookups(workspace, 3);
    }

    @Test
    void savingOneOrganizationsListLeavesAnotherOrganizationsUntouched() {
        var first = workspaceWhoseOrganizationLookupAnswers(adminOf(UUID.randomUUID().toString()));
        var second = workspaceWhoseOrganizationLookupAnswers(adminOf(UUID.randomUUID().toString()));
        save(second, List.of(fixedRow(randomModel())));
        var before = find(second);

        save(first, List.of(fixedRow(randomModel())));
        save(first, List.of(fixedRow(randomModel()), fixedRow(randomModel())));

        assertThat(find(second)).isEqualTo(before);
    }

    @Test
    void saveSendsOneSavedEventWithCountsAndCodesOnly() {
        var organizationId = UUID.randomUUID().toString();
        var workspace = workspaceWhoseOrganizationLookupAnswers(adminOf(organizationId));
        var model = randomModel();
        long version;
        try (var response = replace(workspace, List.of(fixedRow(model), aliasRow(randomModel(), model)), null, false,
                Map.of(CorsFactory.OPIK_CLIENT_ID_HEADER, "a".repeat(64)))) {
            assertThat(response.getStatus()).isEqualTo(200);
            version = response.readEntity(CustomModelPriceReplaceResult.class).version();
        }

        var event = sentEvent("opik_model_prices_saved", organizationId);

        assertThat(event.anonymousId()).isEqualTo(USER);
        assertThat(event.eventProperties()).isEqualTo(Map.ofEntries(
                Map.entry("workspace_id", workspace.id()),
                Map.entry("organization_id", organizationId),
                Map.entry("client", "sdk"),
                Map.entry("row_count", "2"),
                Map.entry("list_version", String.valueOf(version)),
                Map.entry("created_count", "2"),
                Map.entry("updated_count", "0"),
                Map.entry("deleted_count", "0"),
                Map.entry("unchanged_count", "0"),
                Map.entry("fixed_count", "1"),
                Map.entry("alias_count", "1"),
                Map.entry("warning_count", "1"),
                Map.entry("warning_codes", "no_base"),
                Map.entry("changed", "true")));
    }

    @Test
    void dryRunSendsAPreviewedEventAndNoSavedEvent() {
        var organizationId = UUID.randomUUID().toString();
        var workspace = workspaceWhoseOrganizationLookupAnswers(adminOf(organizationId));
        try (var response = replace(workspace, List.of(fixedRow(randomModel())), 0L, true,
                Map.of(CorsFactory.OPIK_BROWSER_ID_HEADER, UUID.randomUUID().toString()))) {
            assertThat(response.getStatus()).isEqualTo(200);
        }

        var event = sentEvent("opik_model_prices_previewed", organizationId);

        assertThat(event.eventProperties()).isEqualTo(Map.ofEntries(
                Map.entry("workspace_id", workspace.id()),
                Map.entry("organization_id", organizationId),
                Map.entry("client", "opik_ui"),
                Map.entry("row_count", "1"),
                Map.entry("list_version", "0"),
                Map.entry("created_count", "1"),
                Map.entry("updated_count", "0"),
                Map.entry("deleted_count", "0"),
                Map.entry("unchanged_count", "0"),
                Map.entry("fixed_count", "1"),
                Map.entry("alias_count", "0"),
                Map.entry("warning_count", "1"),
                Map.entry("warning_codes", "no_base")));
        wireMock.server().verify(0, postRequestedFor(urlPathEqualTo(EVENTS_PATH))
                .withRequestBody(matchingJsonPath("$.event_type", equalTo("opik_model_prices_saved"))
                        .and(matchingJsonPath("$.event_properties.organization_id", equalTo(organizationId)))));
    }

    @Test
    void invalidRowsSendARejectedEventWithTheErrorCodes() {
        var organizationId = UUID.randomUUID().toString();
        var workspace = workspaceWhoseOrganizationLookupAnswers(adminOf(organizationId));
        var unpriced = JsonUtils.createObjectNode().put("model", randomModel()).put("provider", "openai")
                .put("kind", "fixed");
        try (var response = replace(workspace, List.of(unpriced), null, true, Map.of())) {
            assertThat(response.getStatus()).isEqualTo(422);
        }

        var event = sentEvent("opik_model_prices_rejected", organizationId);

        assertThat(event.eventProperties()).isEqualTo(Map.ofEntries(
                Map.entry("workspace_id", workspace.id()),
                Map.entry("organization_id", organizationId),
                Map.entry("client", "api"),
                Map.entry("row_count", "1"),
                Map.entry("dry_run", "true"),
                Map.entry("status", "422"),
                Map.entry("error_count", "1"),
                Map.entry("error_codes", "no_price"),
                Map.entry("warning_count", "0"),
                Map.entry("warning_codes", "")));
    }

    @Test
    void staleVersionSendsARejectedEventWithTheConflict() {
        var organizationId = UUID.randomUUID().toString();
        var workspace = workspaceWhoseOrganizationLookupAnswers(adminOf(organizationId));
        save(workspace, List.of(fixedRow(randomModel())));
        try (var response = replace(workspace, List.of(fixedRow(randomModel())), 0L, false, Map.of())) {
            assertThat(response.getStatus()).isEqualTo(409);
        }

        var event = sentEvent("opik_model_prices_rejected", organizationId);

        assertThat(event.eventProperties()).isEqualTo(Map.of(
                "workspace_id", workspace.id(),
                "organization_id", organizationId,
                "client", "api",
                "row_count", "1",
                "dry_run", "false",
                "status", "409"));
    }

    private static CustomModelPriceLine line(String name, String ratePerMillion, CostSource source) {
        return CustomModelPriceLine.builder().name(name).ratePerMillion(ratePerMillion).source(source).build();
    }

    @Test
    void memberResolvesTheirOrganizationsListAtEachVersionFromTheFirst() {
        String organizationId = UUID.randomUUID().toString();
        var admin = workspaceWhoseOrganizationLookupAnswers(adminOf(organizationId));
        var member = workspaceWhoseOrganizationLookupAnswers(okJson("""
                {"organizationId": "%s", "organizationName": "%s", "isOrganizationAdmin": false}
                """.formatted(organizationId, RandomStringUtils.secure().nextAlphanumeric(10))));
        var otherOrganization = workspaceWhoseOrganizationLookupAnswers(adminOf(UUID.randomUUID().toString()));
        var model = randomModel();
        save(admin, List.of(fixedRow(model)));
        save(admin, List.of(fixedRow(model).put("input_price", "4.00")));
        save(otherOrganization, List.of(fixedRow(model).put("input_price", "8.00")));

        assertThat(resolveAt(member, model, 0).costSource()).isEqualTo(CostSource.NONE);
        assertThat(resolveAt(member, model, 1)).satisfies(resolution -> {
            assertThat(resolution.cost()).isEqualTo("0.002");
            assertThat(resolution.listVersion()).isEqualTo(1);
        });
        assertThat(resolveAt(member, model, 2).cost()).isEqualTo("0.004");
    }
}
