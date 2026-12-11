package com.comet.opik.api.resources.v1.priv;

import com.comet.opik.api.modelprice.CustomModelPriceCatalog;
import com.comet.opik.api.modelprice.CustomModelPriceCatalogEntry;
import com.comet.opik.api.modelprice.CustomModelPriceCatalogType;
import com.comet.opik.api.modelprice.CustomModelPriceList;
import com.comet.opik.api.modelprice.CustomModelPriceRates;
import com.comet.opik.api.modelprice.CustomModelPriceRowRef;
import com.comet.opik.api.resources.utils.ClickHouseContainerUtils;
import com.comet.opik.api.resources.utils.ClientSupportUtils;
import com.comet.opik.api.resources.utils.MigrationUtils;
import com.comet.opik.api.resources.utils.MySQLContainerUtils;
import com.comet.opik.api.resources.utils.RedisContainerUtils;
import com.comet.opik.api.resources.utils.TestDropwizardAppExtensionUtils;
import com.comet.opik.api.resources.utils.TestDropwizardAppExtensionUtils.CustomConfig;
import com.comet.opik.api.resources.utils.TestUtils;
import com.comet.opik.extensions.DropwizardAppExtensionProvider;
import com.comet.opik.extensions.RegisterApp;
import com.comet.opik.utils.JsonUtils;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.redis.testcontainers.RedisContainer;
import jakarta.ws.rs.client.Entity;
import org.apache.commons.lang3.RandomStringUtils;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.testcontainers.clickhouse.ClickHouseContainer;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.lifecycle.Startables;
import org.testcontainers.mysql.MySQLContainer;
import ru.vyarus.dropwizard.guice.test.ClientSupport;
import ru.vyarus.dropwizard.guice.test.jupiter.ext.TestDropwizardAppExtension;

import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static com.comet.opik.api.resources.utils.ClickHouseContainerUtils.DATABASE_NAME;
import static org.assertj.core.api.Assertions.assertThat;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(DropwizardAppExtensionProvider.class)
class ModelPricesResourceCatalogTest {

    private static final String URL_TEMPLATE = "%s/v1/private/model-prices";
    private static final Comparator<CustomModelPriceCatalogEntry> BY_PROVIDER_THEN_MODEL = Comparator
            .comparing(CustomModelPriceCatalogEntry::provider, String.CASE_INSENSITIVE_ORDER)
            .thenComparing(CustomModelPriceCatalogEntry::model, String.CASE_INSENSITIVE_ORDER);

    // LiteLLM's gpt-4o on openai, which has no cache write rate.
    private static final CustomModelPriceRates GPT_4O_RATES = rates("2.5", "10", "1.25", null);
    private static final CustomModelPriceCatalogEntry GPT_4O_DEFAULT = CustomModelPriceCatalogEntry.builder()
            .model("gpt-4o")
            .provider("openai")
            .type(CustomModelPriceCatalogType.DEFAULT)
            .mode("chat")
            .builtIn(GPT_4O_RATES)
            .prices(GPT_4O_RATES)
            .build();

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

    private String baseURI;
    private ClientSupport client;

    @BeforeAll
    void beforeAll(ClientSupport client) {
        this.baseURI = TestUtils.getBaseUrl(client);
        this.client = client;

        ClientSupportUtils.config(client);
    }

    private static String randomModel() {
        return RandomStringUtils.secure().nextAlphanumeric(10).toLowerCase(Locale.ROOT);
    }

    private static CustomModelPriceRates rates(String input, String output, String cacheRead, String cacheWrite) {
        return CustomModelPriceRates.builder()
                .inputPrice(input)
                .outputPrice(output)
                .cacheReadPrice(cacheRead)
                .cacheWritePrice(cacheWrite)
                .build();
    }

    private static CustomModelPriceRowRef rowRef(String model, String provider) {
        return CustomModelPriceRowRef.builder().model(model).provider(provider).build();
    }

    private static ObjectNode fixed(String model, String provider, Map<String, String> prices) {
        var node = JsonUtils.createObjectNode().put("model", model).put("provider", provider).put("kind", "fixed");
        prices.forEach(node::put);
        return node;
    }

    private static ObjectNode alias(String model, String provider, String targetModel, String targetProvider) {
        var node = JsonUtils.createObjectNode().put("model", model).put("provider", provider).put("kind", "alias");
        node.putObject("alias_of").put("model", targetModel).put("provider", targetProvider);
        return node;
    }

    private CustomModelPriceList find() {
        try (var response = client.target(URL_TEMPLATE.formatted(baseURI)).request().get()) {
            assertThat(response.getStatus()).isEqualTo(200);
            return response.readEntity(CustomModelPriceList.class);
        }
    }

    private CustomModelPriceList replace(List<ObjectNode> rows) {
        try (var response = client.target(URL_TEMPLATE.formatted(baseURI))
                .request()
                .put(Entity.json(Map.of("rows", rows, "expected_version", find().version())))) {
            assertThat(response.getStatus()).isEqualTo(200);
        }
        return find();
    }

    private JsonNode getJson(String path) {
        try (var response = client.target(URL_TEMPLATE.formatted(baseURI) + path).request().get()) {
            assertThat(response.getStatus()).isEqualTo(200);
            return response.readEntity(JsonNode.class);
        }
    }

    private CustomModelPriceCatalog catalog() {
        try (var response = client.target(URL_TEMPLATE.formatted(baseURI) + "/catalog").request().get()) {
            assertThat(response.getStatus()).isEqualTo(200);
            return response.readEntity(CustomModelPriceCatalog.class);
        }
    }

    private static CustomModelPriceCatalogEntry[] inListOrder(CustomModelPriceList list,
            Map<String, CustomModelPriceCatalogEntry.CustomModelPriceCatalogEntryBuilder> byModel) {
        return list.rows().stream()
                .map(row -> byModel.get(row.model()).model(row.model()).provider(row.provider()).row(row).build())
                .toArray(CustomModelPriceCatalogEntry[]::new);
    }

    @Test
    void catalogWithoutRowsListsTheBuiltInPricesByProviderAndModelAtTheListVersion() {
        var list = replace(List.of());

        var catalog = catalog();

        assertThat(catalog.version()).isEqualTo(list.version());
        assertThat(catalog.entries())
                .contains(GPT_4O_DEFAULT)
                .allSatisfy(entry -> assertThat(entry.type()).isEqualTo(CustomModelPriceCatalogType.DEFAULT))
                .isSortedAccordingTo(BY_PROVIDER_THEN_MODEL);
    }

    @Test
    void catalogListsAModelFromTheOverridesFileAsADefault() {
        replace(List.of());

        assertThat(catalog().entries()).contains(CustomModelPriceCatalogEntry.builder()
                .model("gpt-oss-120b")
                .provider("openai")
                .type(CustomModelPriceCatalogType.DEFAULT)
                .mode("chat")
                .builtIn(rates("0.039", "0.19", null, null))
                .prices(rates("0.039", "0.19", null, null))
                .build());
    }

    @Test
    void catalogListsAModelFiledUnderNamesThatDifferOnlyInCaseOnce() {
        replace(List.of());

        assertThat(catalog().entries())
                .filteredOn(entry -> entry.provider().equals("together_ai")
                        && entry.model().equalsIgnoreCase("together_ai/thinkingmachines/inkling"))
                .hasSize(1);
    }

    @Test
    void catalogLeavesOutABuiltInPricedZeroForInputAndOutput() {
        replace(List.of());

        assertThat(catalog().entries()).noneMatch(entry -> entry.model().equals("command-a-reasoning-08-2025")
                && entry.provider().equals("cohere_chat"));
    }

    @Test
    void overrideSettingOnlyTheInputPriceFallsBackToTheBuiltInRatesAndReplacesTheDefault() {
        var list = replace(List.of(fixed("gpt-4o", "openai", Map.of("input_price", "2.00"))));

        var catalog = catalog();

        assertThat(catalog.version()).isEqualTo(list.version());
        assertThat(catalog.entries())
                .startsWith(inListOrder(list, Map.of("gpt-4o", CustomModelPriceCatalogEntry.builder()
                        .type(CustomModelPriceCatalogType.OVERRIDE)
                        .mode("chat")
                        .builtIn(GPT_4O_RATES)
                        .prices(rates("2", "10", "1.25", null)))))
                .noneMatch(ModelPricesResourceCatalogTest::isGpt4oOnOpenaiDefault);
    }

    @Test
    void overrideFoundThroughADateStrippedNameKeepsTheDefaultItsSpansStillPay() {
        String dated = "gpt-4o-2099-12-31";
        var list = replace(List.of(fixed(dated, "openai", Map.of("input_price", "3"))));

        assertThat(catalog().entries())
                .startsWith(inListOrder(list, Map.of(dated, CustomModelPriceCatalogEntry.builder()
                        .type(CustomModelPriceCatalogType.OVERRIDE)
                        .mode("chat")
                        .builtIn(GPT_4O_RATES)
                        .prices(rates("3", "10", "1.25", null)))))
                .contains(GPT_4O_DEFAULT);
    }

    @Test
    void customRowHasNoBuiltInBaseAndOnlyItsOwnRates() {
        String model = randomModel();
        var list = replace(List.of(fixed(model, "openai",
                Map.of("input_price", "1.50", "output_price", "4.00", "cache_read_price", "0.50"))));

        var catalog = catalog();

        assertThat(catalog.version()).isEqualTo(list.version());
        assertThat(catalog.entries())
                .startsWith(inListOrder(list, Map.of(model, CustomModelPriceCatalogEntry.builder()
                        .type(CustomModelPriceCatalogType.CUSTOM)
                        .prices(rates("1.5", "4", "0.5", null)))))
                .contains(GPT_4O_DEFAULT);
    }

    @Test
    void aliasShowsTheTargetsPricesWithOrWithoutATargetProvider() {
        String withProvider = randomModel();
        String withoutProvider = randomModel();
        String anyProvider = randomModel();
        var list = replace(List.of(
                fixed("gpt-4o", "openai", Map.of("input_price", "2.00")),
                alias(withProvider, "openai", "gpt-4o", "openai"),
                alias(withoutProvider, "openai", "gpt-4o", ""),
                alias(anyProvider, "", "gpt-4o", "")));
        var overridePrices = rates("2", "10", "1.25", null);
        var noRates = rates(null, null, null, null);

        var catalog = catalog();

        assertThat(catalog.version()).isEqualTo(list.version());
        assertThat(catalog.entries()).startsWith(inListOrder(list, Map.of(
                "gpt-4o", CustomModelPriceCatalogEntry.builder()
                        .type(CustomModelPriceCatalogType.OVERRIDE)
                        .mode("chat")
                        .builtIn(GPT_4O_RATES)
                        .prices(overridePrices),
                withProvider, CustomModelPriceCatalogEntry.builder()
                        .type(CustomModelPriceCatalogType.ALIAS)
                        .prices(noRates)
                        .aliasPrices(overridePrices),
                withoutProvider, CustomModelPriceCatalogEntry.builder()
                        .type(CustomModelPriceCatalogType.ALIAS)
                        .prices(noRates)
                        .aliasPrices(overridePrices),
                anyProvider, CustomModelPriceCatalogEntry.builder()
                        .type(CustomModelPriceCatalogType.ALIAS)
                        .prices(noRates)
                        .aliasPrices(overridePrices))));
    }

    @Test
    void aliasWithoutAProviderToATargetSeveralProvidersPriceShowsNoPrices() {
        String aliasName = randomModel();
        String target = randomModel();
        var list = replace(List.of(
                fixed(target, "vllm", Map.of("input_price", "1.00")),
                fixed(target, "ollama:local", Map.of("input_price", "3.00")),
                alias(aliasName, "", target, "")));
        var aliasRow = list.rows().stream().filter(row -> row.model().equals(aliasName)).findFirst().orElseThrow();

        assertThat(catalog().entries()).contains(CustomModelPriceCatalogEntry.builder()
                .model(aliasName)
                .provider("")
                .type(CustomModelPriceCatalogType.ALIAS)
                .prices(rates(null, null, null, null))
                .row(aliasRow)
                .build());
    }

    @ParameterizedTest
    @ValueSource(strings = {"openai", ""})
    void aliasNamedLikeABuiltInModelCarriesItsBuiltInPrice(String provider) {
        replace(List.of(alias("gpt-4o", provider, "gpt-4o-mini", "openai")));

        var aliasEntry = catalog().entries().getFirst();

        assertThat(aliasEntry.type()).isEqualTo(CustomModelPriceCatalogType.ALIAS);
        assertThat(aliasEntry.builtIn()).isEqualTo(GPT_4O_RATES);
        assertThat(aliasEntry.mode()).isEqualTo("chat");
    }

    @Test
    void aliasNamedLikeABuiltInModelUnderItsProviderReplacesItsDefault() {
        replace(List.of(alias("gpt-4o", "openai", "gpt-4o-mini", "openai")));

        assertThat(catalog().entries()).noneMatch(ModelPricesResourceCatalogTest::isGpt4oOnOpenaiDefault);
    }

    @Test
    void aliasNamedLikeABuiltInModelWithoutAProviderKeepsItsDefaultPricedByTheAlias() {
        replace(List.of(alias("gpt-4o", "", "gpt-4o-mini", "openai")));

        assertThat(catalog().entries()).contains(GPT_4O_DEFAULT.toBuilder()
                .prices(rates("0.15", "0.6", "0.075", null))
                .pricedBy(rowRef("gpt-4o", ""))
                .build());
    }

    @Test
    void rowWithoutAProviderKeepsTheDefaultItTakesPricedAsItsSpansNowAre() {
        replace(List.of(fixed("gpt-4o", "", Map.of("input_price", "2.00"))));

        assertThat(catalog().entries()).contains(GPT_4O_DEFAULT.toBuilder()
                .prices(rates("2", "10", "1.25", null))
                .pricedBy(rowRef("gpt-4o", ""))
                .build());
    }

    @Test
    void rowWithoutAProviderSettingEveryRateKeepsTheDefaultsItTakesAndTheirBuiltInPrices() {
        var everyRate = Map.of("input_price", "1", "output_price", "4", "cache_read_price", "0.5",
                "cache_write_price", "2");
        replace(List.of(fixed("gpt-4o", "", everyRate)));

        assertThat(catalog().entries())
                .contains(GPT_4O_DEFAULT.toBuilder()
                        .prices(rates("1", "4", "0.5", "2"))
                        .pricedBy(rowRef("gpt-4o", ""))
                        .build())
                .anySatisfy(entry -> {
                    assertThat(entry.model()).isEqualTo("azure/gpt-4o");
                    assertThat(entry.provider()).isEqualTo("azure");
                    assertThat(entry.type()).isEqualTo(CustomModelPriceCatalogType.DEFAULT);
                    assertThat(entry.builtIn()).isNotNull();
                    assertThat(entry.pricedBy()).isEqualTo(rowRef("gpt-4o", ""));
                });
    }

    @Test
    void overrideKeepsADatedModelWhoseOtherRatesDifferPricedAsItsSpansNowAre() {
        replace(List.of(fixed("gpt-4o", "openai", Map.of("input_price", "2.00"))));

        assertThat(catalog().entries())
                .anySatisfy(entry -> {
                    assertThat(entry.model()).isEqualTo("gpt-4o-2024-05-13");
                    assertThat(entry.type()).isEqualTo(CustomModelPriceCatalogType.DEFAULT);
                    assertThat(entry.builtIn()).isEqualTo(rates("5", "15", null, null));
                    assertThat(entry.prices()).isEqualTo(rates("2", "15", null, null));
                    assertThat(entry.pricedBy()).isEqualTo(rowRef("gpt-4o", "openai"));
                });
    }

    @ParameterizedTest
    @ValueSource(strings = {"fixed", "alias"})
    void rowNamedLikeABuiltInModelKeepsTheDatedModelsWhoseSpansItTakesPricedByIt(String kind) {
        replace(List.of());
        assertThat(datedGpt4oDefault().pricedBy()).isNull();

        replace(List.of("fixed".equals(kind)
                ? fixed("gpt-4o", "openai", Map.of("input_price", "2.00"))
                : alias("gpt-4o", "openai", "gpt-4o-mini", "openai")));

        var dated = datedGpt4oDefault();
        assertThat(dated.builtIn()).isEqualTo(GPT_4O_RATES);
        assertThat(dated.prices()).isEqualTo("fixed".equals(kind)
                ? rates("2", "10", "1.25", null)
                : rates("0.15", "0.6", "0.075", null));
        assertThat(dated.pricedBy()).isEqualTo(rowRef("gpt-4o", "openai"));
    }

    @Test
    void rowNamedUnderARegionKeepsTheDatedModelsWhoseSpansItTakesPricedByIt() {
        replace(List.of(fixed("azure/eu/gpt-4o-mini", "azure", Map.of("input_price", "0.20"))));

        assertThat(catalog().entries())
                .anySatisfy(entry -> {
                    assertThat(entry.model()).isEqualTo("azure/eu/gpt-4o-mini-2024-07-18");
                    assertThat(entry.type()).isEqualTo(CustomModelPriceCatalogType.DEFAULT);
                    assertThat(entry.pricedBy()).isEqualTo(rowRef("azure/eu/gpt-4o-mini", "azure"));
                });
    }

    private CustomModelPriceCatalogEntry datedGpt4oDefault() {
        return catalog().entries().stream()
                .filter(entry -> entry.type() == CustomModelPriceCatalogType.DEFAULT
                        && "gpt-4o-2024-08-06".equals(entry.model()))
                .findFirst()
                .orElseThrow();
    }

    private static boolean isGpt4oOnOpenaiDefault(CustomModelPriceCatalogEntry entry) {
        return entry.type() == CustomModelPriceCatalogType.DEFAULT && "gpt-4o".equals(entry.model())
                && "openai".equals(entry.provider());
    }

    @Test
    void catalogEntrySendsUnsetFieldsAsNullAndTheRowAsTheListReturnsIt() {
        String model = randomModel();
        replace(List.of(fixed(model, "openai", Map.of("input_price", "1.00"))));
        var expected = (ObjectNode) JsonUtils.getJsonNodeFromString(
                """
                        {"model": "%s", "provider": "openai", "type": "custom", "mode": null, "built_in": null,
                         "prices": {"input_price": "1", "output_price": null, "cache_read_price": null, "cache_write_price": null},
                         "alias_prices": null, "priced_by": null}
                        """
                        .formatted(model));
        expected.set("row", getJson("").get("rows").get(0));

        assertThat(getJson("/catalog").get("entries").get(0)).isEqualTo(expected);
    }
}
