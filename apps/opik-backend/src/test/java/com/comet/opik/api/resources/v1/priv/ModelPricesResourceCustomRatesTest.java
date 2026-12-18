package com.comet.opik.api.resources.v1.priv;

import com.comet.opik.api.modelprice.CustomModelPriceCatalog;
import com.comet.opik.api.modelprice.CustomModelPriceCatalogEntry;
import com.comet.opik.api.modelprice.CustomModelPriceCatalogType;
import com.comet.opik.api.modelprice.CustomModelPriceField;
import com.comet.opik.api.modelprice.CustomModelPriceHistoryPage;
import com.comet.opik.api.modelprice.CustomModelPriceLine;
import com.comet.opik.api.modelprice.CustomModelPriceList;
import com.comet.opik.api.modelprice.CustomModelPriceProblems;
import com.comet.opik.api.modelprice.CustomModelPriceRate;
import com.comet.opik.api.modelprice.CustomModelPriceRates;
import com.comet.opik.api.modelprice.CustomModelPriceReplaceResult;
import com.comet.opik.api.modelprice.CustomModelPriceResolution;
import com.comet.opik.api.modelprice.CustomModelPriceResolutions;
import com.comet.opik.api.modelprice.CustomModelPriceRow;
import com.comet.opik.api.modelprice.CustomModelPriceUnitLine;
import com.comet.opik.api.resources.utils.ClickHouseContainerUtils;
import com.comet.opik.api.resources.utils.ClientSupportUtils;
import com.comet.opik.api.resources.utils.MigrationUtils;
import com.comet.opik.api.resources.utils.MySQLContainerUtils;
import com.comet.opik.api.resources.utils.RedisContainerUtils;
import com.comet.opik.api.resources.utils.TestDropwizardAppExtensionUtils;
import com.comet.opik.api.resources.utils.TestDropwizardAppExtensionUtils.CustomConfig;
import com.comet.opik.api.resources.utils.TestUtils;
import com.comet.opik.domain.cost.BuiltInPricedField;
import com.comet.opik.domain.cost.CostSource;
import com.comet.opik.domain.cost.CustomModelPriceValidator;
import com.comet.opik.domain.cost.ModelPriceField;
import com.comet.opik.domain.cost.ModelPriceHistoryEntity;
import com.comet.opik.domain.cost.PricedFieldUnit;
import com.comet.opik.extensions.DropwizardAppExtensionProvider;
import com.comet.opik.extensions.RegisterApp;
import com.comet.opik.infrastructure.OpikConfiguration;
import com.comet.opik.utils.JsonUtils;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.redis.testcontainers.RedisContainer;
import jakarta.ws.rs.client.Entity;
import jakarta.ws.rs.core.Response;
import org.apache.commons.lang3.RandomStringUtils;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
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

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

import static com.comet.opik.api.resources.utils.ClickHouseContainerUtils.DATABASE_NAME;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(DropwizardAppExtensionProvider.class)
class ModelPricesResourceCustomRatesTest {

    private static final String URL_TEMPLATE = "%s/v1/private/model-prices";
    private static final String WEB_SEARCHES = "web_search_requests";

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
                        .customConfigs(List.of(
                                new CustomConfig("serviceToggles.modelPricesEnabled", "true"),
                                new CustomConfig("serviceToggles.customRatesEnabled", "true")))
                        .build());
    }

    private String baseURI;
    private ClientSupport client;
    private OpikConfiguration config;

    @BeforeAll
    void beforeAll(ClientSupport client, OpikConfiguration config) {
        this.baseURI = TestUtils.getBaseUrl(client);
        this.client = client;
        this.config = config;

        ClientSupportUtils.config(client);
    }

    // Every test starts from an empty list: rows first, so no rate is left on a field being removed.
    @BeforeEach
    void clear() {
        try (var response = put(body(List.of(), List.of()), false)) {
            assertThat(response.getStatus()).isEqualTo(200);
        }
    }

    private static String randomModel() {
        return RandomStringUtils.secure().nextAlphanumeric(10).toLowerCase(Locale.ROOT);
    }

    private static ObjectNode webSearchesField() {
        return JsonUtils.createObjectNode()
                .put("field_key", WEB_SEARCHES)
                .put("label", "Web searches")
                .put("category", "request")
                .put("unit", "request")
                .put("rate_per", 1000);
    }

    private static CustomModelPriceUnitLine webSearchesLine(long amount, String cost) {
        return CustomModelPriceUnitLine.builder()
                .fieldKey(WEB_SEARCHES)
                .label("Web searches")
                .unit("request")
                .rate("10")
                .ratePer(1000)
                .amount(amount)
                .cost(cost)
                .build();
    }

    private static ObjectNode fixedWithRate(String model, String inputPrice, String fieldKey, String rate) {
        var row = JsonUtils.createObjectNode()
                .put("model", model)
                .put("provider", "openai")
                .put("kind", "fixed")
                .put("input_price", inputPrice);
        row.putArray("custom_rates").addObject().put("field_key", fieldKey).put("rate", rate);
        return row;
    }

    private Map<String, Object> body(List<? extends JsonNode> rows, List<? extends JsonNode> fields) {
        var body = new HashMap<String, Object>();
        body.put("rows", rows);
        if (fields != null) {
            body.put("fields", fields);
        }
        return body;
    }

    private CustomModelPriceList find() {
        try (var response = client.target(URL_TEMPLATE.formatted(baseURI)).request().get()) {
            assertThat(response.getStatus()).isEqualTo(200);
            return response.readEntity(CustomModelPriceList.class);
        }
    }

    private Response getCatalog() {
        return client.target(URL_TEMPLATE.formatted(baseURI) + "/catalog").request().get();
    }

    private CustomModelPriceCatalog catalog() {
        try (var response = getCatalog()) {
            assertThat(response.getStatus()).isEqualTo(200);
            return response.readEntity(CustomModelPriceCatalog.class);
        }
    }

    private static List<CustomModelPriceRow> catalogRows(CustomModelPriceCatalog catalog) {
        return catalog.entries().stream()
                .map(CustomModelPriceCatalogEntry::row)
                .filter(Objects::nonNull)
                .toList();
    }

    private CustomModelPriceHistoryPage history(int page, int size) {
        try (var response = client.target(URL_TEMPLATE.formatted(baseURI) + "/history")
                .queryParam("page", page)
                .queryParam("size", size)
                .request()
                .get()) {
            assertThat(response.getStatus()).isEqualTo(200);
            return response.readEntity(CustomModelPriceHistoryPage.class);
        }
    }

    private Response put(Map<String, Object> body, boolean dryRun) {
        return client.target(URL_TEMPLATE.formatted(baseURI))
                .queryParam("dry_run", dryRun)
                .request()
                .put(Entity.json(body));
    }

    private CustomModelPriceReplaceResult replace(List<? extends JsonNode> rows, List<? extends JsonNode> fields) {
        try (var response = put(body(rows, fields), false)) {
            assertThat(response.getStatus()).isEqualTo(200);
            return response.readEntity(CustomModelPriceReplaceResult.class);
        }
    }

    private CustomModelPriceProblems refused(List<? extends JsonNode> rows, List<? extends JsonNode> fields) {
        try (var response = put(body(rows, fields), false)) {
            assertThat(response.getStatus()).isEqualTo(422);
            return response.readEntity(CustomModelPriceProblems.class);
        }
    }

    private CustomModelPriceResolution resolve(String model, Map<String, Integer> usage) {
        return resolve(model, "openai", usage);
    }

    private CustomModelPriceResolution resolve(String model, String provider, Map<String, Integer> usage) {
        try (var response = client.target(URL_TEMPLATE.formatted(baseURI) + "/resolve")
                .request()
                .post(Entity.json(Map.of("model", model, "provider", provider, "usage", usage)))) {
            assertThat(response.getStatus()).isEqualTo(200);
            return response.readEntity(CustomModelPriceResolution.class);
        }
    }

    // The toggle is read on every request, so flipping it affects the next ones.
    private void withCustomRatesOff(Runnable test) {
        config.getServiceToggles().setCustomRatesEnabled(false);
        try {
            test.run();
        } finally {
            config.getServiceToggles().setCustomRatesEnabled(true);
        }
    }

    private static ObjectNode rateOnly(String model, String provider, String fieldKey, String rate) {
        var row = JsonUtils.createObjectNode().put("model", model).put("provider", provider).put("kind", "fixed");
        row.putArray("custom_rates").addObject().put("field_key", fieldKey).put("rate", rate);
        return row;
    }

    private static List<JsonNode> asSent(List<?> rows) {
        return rows.stream().map(JsonUtils::valueToTree).toList();
    }

    @Test
    void savedFieldAndRateAreListedAndPriceASpan() {
        String model = randomModel();

        var result = replace(List.of(fixedWithRate(model, "1", WEB_SEARCHES, "10")), List.of(webSearchesField()));

        assertThat(result.saved()).isTrue();
        assertThat(result.fieldsCreated()).extracting(CustomModelPriceField::fieldKey).containsExactly(WEB_SEARCHES);
        var list = find();
        assertThat(list.customRatesEnabled()).isTrue();
        assertThat(list.fields()).singleElement().satisfies(field -> {
            assertThat(field.id()).isNotNull();
            assertThat(field.fieldKey()).isEqualTo(WEB_SEARCHES);
            assertThat(field.unit()).isEqualTo(PricedFieldUnit.REQUEST);
            assertThat(field.ratePer()).isEqualTo(1000);
            assertThat(field.builtIn()).isFalse();
        });
        assertThat(list.builtInFields()).extracting(CustomModelPriceField::fieldKey)
                .containsExactlyElementsOf(ModelPriceField.BUILT_INS.stream()
                        .map(BuiltInPricedField::fieldKey)
                        .toList());
        assertThat(list.rows()).singleElement().extracting(row -> row.customRates())
                .isEqualTo(List.of(CustomModelPriceRate.builder().fieldKey(WEB_SEARCHES).rate("10").build()));

        var resolution = resolve(model, Map.of("prompt_tokens", 1_000_000, WEB_SEARCHES, 2_500));

        // 1M input tokens at $1 per 1M, plus 2,500 searches at $10 per 1,000
        assertThat(resolution.cost()).isEqualTo("26");
        assertThat(resolution.unitLines()).containsExactly(webSearchesLine(2_500, "25"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"Web_Search_Requests", "webSearchRequests", "web-search-requests"})
    void usageKeyInAnotherSpellingIsBilledAndExplained(String usageKey) {
        String model = randomModel();
        replace(List.of(fixedWithRate(model, "1", WEB_SEARCHES, "10")), List.of(webSearchesField()));

        var resolution = resolve(model, Map.of("prompt_tokens", 1_000_000, usageKey, 2_500));

        assertThat(resolution.cost()).isEqualTo("26");
        assertThat(resolution.unitLines()).containsExactly(webSearchesLine(2_500, "25"));
    }

    @Test
    void listReadBackAndSentUnchangedSavesNothing() {
        String model = randomModel();
        replace(List.of(fixedWithRate(model, "1", WEB_SEARCHES, "10")), List.of(webSearchesField()));
        var before = find();

        var result = replace(asSent(before.rows()), asSent(before.fields()));

        assertThat(result).isEqualTo(CustomModelPriceReplaceResult.builder()
                .version(before.version())
                .saved(false)
                .created(List.of())
                .updated(List.of())
                .deleted(List.of())
                .unchanged(1)
                .warnings(List.of(CustomModelPriceValidator.Problem.builder()
                        .row(0)
                        .field("model")
                        .code(CustomModelPriceValidator.Code.NO_BASE)
                        .message(
                                "No built-in price for '%s' on 'openai': rates left unset bill nothing, and cached tokens bill at the input price"
                                        .formatted(model))
                        .build()))
                .build());
        assertThat(find()).isEqualTo(before);
    }

    @Test
    void rowSentWithoutRatesAndNoFieldsKeepsBoth() {
        String model = randomModel();
        replace(List.of(fixedWithRate(model, "1", WEB_SEARCHES, "10")), List.of(webSearchesField()));
        var unaware = JsonUtils.createObjectNode().put("model", model).put("provider", "openai")
                .put("kind", "fixed").put("input_price", "2");

        replace(List.of(unaware), null);

        var list = find();
        assertThat(list.fields()).extracting(CustomModelPriceField::fieldKey).containsExactly(WEB_SEARCHES);
        assertThat(list.rows()).singleElement().satisfies(row -> {
            assertThat(row.inputPrice()).isEqualTo("2");
            assertThat(row.customRates()).extracting(CustomModelPriceRate::rate).containsExactly("10");
        });
    }

    @Test
    void removingAFieldStillRatedIsRefused() {
        String model = randomModel();
        replace(List.of(fixedWithRate(model, "1", WEB_SEARCHES, "10")), List.of(webSearchesField()));
        var before = find();

        var problems = refused(List.of(fixedWithRate(model, "1", WEB_SEARCHES, "10")), List.of());

        assertThat(problems.errors()).extracting(CustomModelPriceValidator.Problem::field,
                CustomModelPriceValidator.Problem::code)
                .containsExactly(tuple("fields", CustomModelPriceValidator.Code.RATE_FIELD_IN_USE));
        assertThat(find()).isEqualTo(before);
    }

    @Test
    void rateOnAnUnknownFieldIsRefused() {
        var problems = refused(List.of(fixedWithRate(randomModel(), "1", "frames", "1")), null);

        assertThat(problems.errors()).extracting(CustomModelPriceValidator.Problem::row,
                CustomModelPriceValidator.Problem::code)
                .containsExactly(tuple(0, CustomModelPriceValidator.Code.UNKNOWN_RATE_FIELD));
    }

    @Test
    void builtInFieldIsRatedWithoutDefiningIt() {
        String model = randomModel();

        replace(List.of(fixedWithRate(model, "1", "audio_input_tokens", "40")), null);

        assertThat(find().rows()).singleElement().extracting(row -> row.customRates())
                .isEqualTo(List.of(CustomModelPriceRate.builder().fieldKey("audio_input_tokens").rate("40").build()));
    }

    @Test
    void batchResolvePricesEachItemInOrder() {
        String model = randomModel();
        replace(List.of(fixedWithRate(model, "1", WEB_SEARCHES, "10")), List.of(webSearchesField()));
        var items = List.of(
                Map.of("model", model, "provider", "openai", "usage", Map.of(WEB_SEARCHES, 1_000)),
                Map.of("model", model, "provider", "openai", "usage", Map.of("prompt_tokens", 1_000_000)));

        try (var response = client.target(URL_TEMPLATE.formatted(baseURI) + "/resolve/batch")
                .request()
                .post(Entity.json(Map.of("items", items)))) {
            assertThat(response.getStatus()).isEqualTo(200);
            assertThat(response.readEntity(CustomModelPriceResolutions.class).items())
                    .extracting(CustomModelPriceResolution::cost)
                    .containsExactly("10", "1");
        }
    }

    @Test
    void rateFarFromTheSavedOneWarnsOnDryRunAndSave() {
        String model = randomModel();
        replace(List.of(fixedWithRate(model, "1", WEB_SEARCHES, "10")), List.of(webSearchesField()));
        var rows = List.of(fixedWithRate(model, "1", WEB_SEARCHES, "100"));

        for (boolean dryRun : List.of(true, false)) {
            try (var response = put(body(rows, null), dryRun)) {
                assertThat(response.getStatus()).isEqualTo(200);
                assertThat(response.readEntity(CustomModelPriceReplaceResult.class).warnings())
                        .filteredOn(warning -> warning.code() == CustomModelPriceValidator.Code.FAR_FROM_SAVED)
                        .containsExactly(CustomModelPriceValidator.Problem.builder()
                                .row(0)
                                .field("custom_rates[0].rate")
                                .code(CustomModelPriceValidator.Code.FAR_FROM_SAVED)
                                .message("The %s rate changed from 10 to 100, over 3 times the saved rate"
                                        .formatted(WEB_SEARCHES))
                                .build());
            }
        }
    }

    @Test
    void resolveAtAnEarlierListVersionUsesItsRatesAndFields() {
        String model = randomModel();
        long first = replace(List.of(fixedWithRate(model, "1", WEB_SEARCHES, "10")), List.of(webSearchesField()))
                .version();
        long second = replace(List.of(fixedWithRate(model, "1", WEB_SEARCHES, "20")), null).version();
        replace(List.of(), List.of());

        try (var response = client.target(URL_TEMPLATE.formatted(baseURI) + "/resolve/batch")
                .request()
                .post(Entity.json(Map.of("items", List.of(
                        Map.of("model", model, "provider", "openai", "usage", Map.of(WEB_SEARCHES, 1_000),
                                "list_version", first),
                        Map.of("model", model, "provider", "openai", "usage", Map.of(WEB_SEARCHES, 1_000),
                                "list_version", second)))))) {
            assertThat(response.getStatus()).isEqualTo(200);
            assertThat(response.readEntity(CustomModelPriceResolutions.class).items())
                    .extracting(item -> item.unitLines().getFirst().rate(), CustomModelPriceResolution::cost)
                    .containsExactly(tuple("10", "10"), tuple("20", "20"));
        }
    }

    @Test
    void batchResolveRefusesANullItem() {
        var items = new ArrayList<Object>();
        items.add(null);

        try (var response = client.target(URL_TEMPLATE.formatted(baseURI) + "/resolve/batch")
                .request()
                .post(Entity.json(Map.of("items", items)))) {
            assertThat(response.getStatus()).isEqualTo(422);
        }
    }

    @Test
    void rateOnlyRowSentBackWhileCustomRatesAreOffKeepsItsRates() {
        String model = randomModel();
        replace(List.of(rateOnly(model, "openai", WEB_SEARCHES, "10")), List.of(webSearchesField()));

        withCustomRatesOff(() -> {
            var listed = new ArrayList<JsonNode>(asSent(find().rows()));
            assertThat(listed).singleElement().satisfies(row -> assertThat(row.has("custom_rates")).isFalse());
            listed.add(fixedWithRate(randomModel(), "1", WEB_SEARCHES, "1").without("custom_rates"));

            assertThat(replace(listed, null).saved()).isTrue();
        });

        assertThat(find().rows()).filteredOn(row -> row.model().equals(model)).singleElement()
                .extracting(row -> row.customRates())
                .isEqualTo(List.of(CustomModelPriceRate.builder().fieldKey(WEB_SEARCHES).rate("10").build()));
    }

    @Test
    void rateOnlyRowSentWithoutCustomRatesKeepsThem() {
        String model = randomModel();
        replace(List.of(rateOnly(model, "openai", WEB_SEARCHES, "10")), List.of(webSearchesField()));
        var unaware = JsonUtils.createObjectNode().put("model", model).put("provider", "openai").put("kind", "fixed");

        replace(List.of(unaware), null);

        assertThat(find().rows()).singleElement().extracting(row -> row.customRates())
                .isEqualTo(List.of(CustomModelPriceRate.builder().fieldKey(WEB_SEARCHES).rate("10").build()));
    }

    @Test
    void newZeroRateIsRefusedOnDryRunAndSave() {
        String model = randomModel();
        replace(List.of(fixedWithRate(model, "1", WEB_SEARCHES, "10")), List.of(webSearchesField()));
        var before = find();
        var rows = List.of(fixedWithRate(model, "1", WEB_SEARCHES, "0"),
                rateOnly("sora-2", "openai", BuiltInPricedField.VIDEO_DURATION_SECONDS, "0"));

        for (boolean dryRun : List.of(true, false)) {
            try (var response = put(body(rows, null), dryRun)) {
                assertThat(response.getStatus()).isEqualTo(422);
                assertThat(response.readEntity(CustomModelPriceProblems.class).errors()).containsExactly(
                        CustomModelPriceValidator.Problem.builder()
                                .row(0)
                                .field("custom_rates[0].rate")
                                .code(CustomModelPriceValidator.Code.RATE_NOT_POSITIVE)
                                .message(
                                        "custom_rates[0].rate must be above 0 for '%s'. Leave the rate out if this model doesn't charge for it"
                                                .formatted(WEB_SEARCHES))
                                .build(),
                        CustomModelPriceValidator.Problem.builder()
                                .row(1)
                                .field("custom_rates[0].rate")
                                .code(CustomModelPriceValidator.Code.RATE_NOT_POSITIVE)
                                .message(
                                        "custom_rates[0].rate must be above 0 for '%s'. Leave the rate out if this model doesn't charge for it"
                                                .formatted(BuiltInPricedField.VIDEO_DURATION_SECONDS))
                                .build());
            }
        }
        assertThat(find()).isEqualTo(before);
    }

    @Test
    void newRowWithNeitherPriceNorRateIsRefused() {
        var row = JsonUtils.createObjectNode().put("model", randomModel()).put("provider", "openai")
                .put("kind", "fixed");

        var problems = refused(List.of(row), null);

        assertThat(problems.errors()).extracting(CustomModelPriceValidator.Problem::row,
                CustomModelPriceValidator.Problem::code)
                .containsExactly(tuple(0, CustomModelPriceValidator.Code.NO_PRICE));
    }

    @Test
    void audioRateLineCountsTokensOfTheTokenCostAndTheRateOnTopAddsToIt() {
        String model = randomModel();
        var row = JsonUtils.createObjectNode()
                .put("model", model)
                .put("provider", "openai")
                .put("kind", "fixed")
                .put("input_price", "1");
        var rates = row.putArray("custom_rates");
        rates.addObject().put("field_key", BuiltInPricedField.AUDIO_INPUT_TOKENS).put("rate", "40");
        rates.addObject().put("field_key", WEB_SEARCHES).put("rate", "10");
        replace(List.of(row), List.of(webSearchesField()));
        var usage = Map.of("prompt_tokens", 10_000, "completion_tokens", 0, "prompt_tokens_details.audio_tokens",
                3_000, WEB_SEARCHES, 3);

        var resolution = resolve(model, usage);

        // The token cost is 7,000 text tokens at $1 per 1M plus 3,000 audio tokens at $40 per 1M: $0.127. The 3
        // searches at $10 per 1,000 bill on top of it.
        var audioLine = CustomModelPriceUnitLine.builder()
                .fieldKey(BuiltInPricedField.AUDIO_INPUT_TOKENS)
                .label("Audio input tokens")
                .unit("token")
                .rate("40")
                .ratePer(1_000_000)
                .amount(3_000)
                .cost("0.12")
                .build();
        var searchesLine = webSearchesLine(3, "0.03");
        assertThat(resolution.unitLines()).containsExactly(audioLine, searchesLine);
        assertThat(new BigDecimal(resolution.cost()))
                .isEqualByComparingTo(new BigDecimal("0.127").add(new BigDecimal(searchesLine.cost())));

        try (var response = client.target(URL_TEMPLATE.formatted(baseURI) + "/resolve/batch")
                .request()
                .post(Entity.json(Map.of("items",
                        List.of(Map.of("model", model, "provider", "openai", "usage", usage)))))) {
            assertThat(response.getStatus()).isEqualTo(200);
            assertThat(response.readEntity(CustomModelPriceResolutions.class).items()).singleElement()
                    .satisfies(item -> assertThat(item.unitLines()).containsExactly(audioLine, searchesLine));
        }
    }

    @Test
    void audioAndReasoningRatesAreExplainedWhicheverKeysCarryTheTokens() {
        String model = randomModel();
        var row = JsonUtils.createObjectNode()
                .put("model", model)
                .put("provider", "openai")
                .put("kind", "fixed")
                .put("input_price", "2.50")
                .put("output_price", "10");
        var rates = row.putArray("custom_rates");
        rates.addObject().put("field_key", BuiltInPricedField.AUDIO_INPUT_TOKENS).put("rate", "40");
        rates.addObject().put("field_key", BuiltInPricedField.AUDIO_OUTPUT_TOKENS).put("rate", "80");
        rates.addObject().put("field_key", BuiltInPricedField.REASONING_TOKENS).put("rate", "30");
        replace(List.of(row), null);
        var flatKeys = Map.of("prompt_tokens", 2000, "completion_tokens", 1000,
                BuiltInPricedField.AUDIO_INPUT_TOKENS, 500, BuiltInPricedField.AUDIO_OUTPUT_TOKENS, 200,
                BuiltInPricedField.REASONING_TOKENS, 300);
        var detailKeys = Map.of("prompt_tokens", 2000, "completion_tokens", 1000,
                "prompt_tokens_details.audio_tokens", 500, "completion_tokens_details.audio_tokens", 200,
                "completion_tokens_details.reasoning_tokens", 300);
        var expectedUnitLines = List.of(
                sliceLine(BuiltInPricedField.AUDIO_INPUT_TOKENS, "Audio input tokens", "40", 500, "0.02"),
                sliceLine(BuiltInPricedField.AUDIO_OUTPUT_TOKENS, "Audio output tokens", "80", 200, "0.016"),
                sliceLine(BuiltInPricedField.REASONING_TOKENS, "Reasoning tokens", "30", 300, "0.009"));

        for (var usage : List.of(flatKeys, detailKeys)) {
            var resolution = resolve(model, usage);

            // 1,500 text input at $2.50 and 500 text output at $10, per 1M, are left for the input and output lines
            assertThat(resolution.cost()).isEqualTo("0.05375");
            assertThat(resolution.lines()).extracting(CustomModelPriceLine::name, CustomModelPriceLine::ratePerMillion)
                    .startsWith(tuple("input", "2.5"), tuple("output", "10"));
            assertThat(resolution.unitLines()).isEqualTo(expectedUnitLines);
        }
    }

    private static CustomModelPriceUnitLine sliceLine(String fieldKey, String label, String rate, long amount,
            String cost) {
        return CustomModelPriceUnitLine.builder()
                .fieldKey(fieldKey)
                .label(label)
                .unit("token")
                .rate(rate)
                .ratePer(1_000_000)
                .amount(amount)
                .cost(cost)
                .build();
    }

    @Test
    void customReasoningRateIsFlatAboveAPromptTier() {
        replace(List.of(rateOnly("gemini-2.5-pro", "gemini", BuiltInPricedField.REASONING_TOKENS, "10")), null);

        var resolution = resolve("gemini-2.5-pro", "gemini", Map.of("prompt_token_count", 300_000,
                "candidates_token_count", 0, "thoughts_token_count", 1_000));

        // Above 200K the prompt bills at $2.50 per 1M, and output at $15 per 1M, but the custom $10 per 1M stays flat
        assertThat(resolution.cost()).isEqualTo("0.76");
        assertThat(resolution.unitLines()).containsExactly(CustomModelPriceUnitLine.builder()
                .fieldKey(BuiltInPricedField.REASONING_TOKENS)
                .label("Reasoning tokens")
                .unit("token")
                .rate("10")
                .ratePer(1_000_000)
                .amount(1_000)
                .cost("0.01")
                .build());
    }

    @Test
    void videoSecondsRateOnAVideoModelReplacesTheBuiltInRateAndGetsALine() {
        replace(List.of(rateOnly("sora-2", "openai", BuiltInPricedField.VIDEO_DURATION_SECONDS, "0.05")), null);

        var resolution = resolve("sora-2", Map.of(BuiltInPricedField.VIDEO_DURATION_SECONDS, 8));

        assertThat(resolution.cost()).isEqualTo("0.4");
        assertThat(resolution.unitLines()).containsExactly(CustomModelPriceUnitLine.builder()
                .fieldKey(BuiltInPricedField.VIDEO_DURATION_SECONDS)
                .label("Video seconds")
                .unit("second")
                .rate("0.05")
                .ratePer(1)
                .amount(8)
                .cost("0.4")
                .build());
        assertThat(resolution.match().type()).isEqualTo(CustomModelPriceCatalogType.OVERRIDE);
        var noTokenRates = CustomModelPriceRates.builder().inputPrice("0").outputPrice("0").build();
        assertThat(catalog().entries()).filteredOn(entry -> entry.row() != null)
                .containsExactly(CustomModelPriceCatalogEntry.builder()
                        .model("sora-2")
                        .provider("openai")
                        .type(CustomModelPriceCatalogType.OVERRIDE)
                        .mode("video_generation")
                        .builtIn(noTokenRates)
                        .prices(noTokenRates)
                        .row(find().rows().getFirst())
                        .build());
    }

    @Test
    void changingHowARatedFieldIsQuotedIsRefused() {
        String model = randomModel();
        var row = fixedWithRate(model, "1", WEB_SEARCHES, "10");
        replace(List.of(row), List.of(webSearchesField()));
        var before = find();

        var problems = refused(List.of(row), List.of(webSearchesField().put("rate_per", 1)));

        assertThat(problems.errors()).singleElement().satisfies(problem -> {
            assertThat(problem.field()).isEqualTo("fields[0]");
            assertThat(problem.code()).isEqualTo(CustomModelPriceValidator.Code.RATED_FIELD_CHANGED);
            assertThat(problem.message()).isEqualTo(
                    "'%s' is rated on rows 1 (%s), so changing its rate_per would reprice them: remove those rates in the same save, or add a new field"
                            .formatted(WEB_SEARCHES, model));
        });
        assertThat(find()).isEqualTo(before);
    }

    @Test
    void relabellingARatedFieldIsAllowed() {
        var row = fixedWithRate(randomModel(), "1", WEB_SEARCHES, "10");
        replace(List.of(row), List.of(webSearchesField()));

        var result = replace(List.of(row), List.of(webSearchesField().put("label", "Searches")
                .put("category", "other").put("note", "Billed by the search API")));

        assertThat(result.fieldsUpdated()).singleElement()
                .satisfies(change -> assertThat(change.after().label()).isEqualTo("Searches"));
    }

    @Test
    void fieldIsRequotedInTheSaveThatRemovesItsRates() {
        String model = randomModel();
        replace(List.of(fixedWithRate(model, "1", WEB_SEARCHES, "10")), List.of(webSearchesField()));
        var unrated = fixedWithRate(model, "1", WEB_SEARCHES, "10");
        unrated.putArray("custom_rates");

        var result = replace(List.of(unrated), List.of(webSearchesField().put("rate_per", 1)));

        assertThat(result.fieldsUpdated()).singleElement()
                .satisfies(change -> assertThat(change.after().ratePer()).isEqualTo(1));
    }

    @Test
    void rateOnlyRowPricesNothingWhileCustomRatesAreOff() {
        replace(List.of(rateOnly("gpt-4o", "openai", WEB_SEARCHES, "10")), List.of(webSearchesField()));

        withCustomRatesOff(() -> {
            var resolution = resolve("gpt-4o", Map.of("prompt_tokens", 1_000, WEB_SEARCHES, 3));

            assertThat(resolution.costSource()).isEqualTo(CostSource.BUILT_IN);
            assertThat(resolution.match().row()).isNull();
            assertThat(resolution.unitLines()).isNull();
        });
    }

    @Test
    void rateOnlyRowStandsInForItsDefaultAndPricesNoOtherWhileCustomRatesAreOff() {
        replace(List.of(rateOnly("gpt-4o", "openai", WEB_SEARCHES, "10")), List.of(webSearchesField()));
        assertThat(catalog().entries()).filteredOn(entry -> entry.pricedBy() != null).isNotEmpty();

        withCustomRatesOff(() -> {
            var entries = catalog().entries();

            assertThat(entries)
                    .filteredOn(entry -> entry.model().equals("gpt-4o") && entry.provider().equals("openai"))
                    .containsExactly(ModelPricesResourceCatalogTest.GPT_4O_DEFAULT.toBuilder()
                            .row(find().rows().getFirst())
                            .build());
            assertThat(entries).filteredOn(entry -> entry.pricedBy() != null).isEmpty();
        });
    }

    @Test
    void replaceResultLeavesOutRatesWhileCustomRatesAreOff() {
        String model = randomModel();
        replace(List.of(fixedWithRate(model, "1", WEB_SEARCHES, "10")), List.of(webSearchesField()));

        withCustomRatesOff(() -> {
            var result = replace(List.of(fixedWithRate(model, "2", WEB_SEARCHES, "10").without("custom_rates")),
                    null);

            assertThat(result.updated()).singleElement().satisfies(change -> {
                assertThat(change.before().customRates()).isNull();
                assertThat(change.after().customRates()).isNull();
            });
        });
    }

    @Test
    void historyRecordsFieldChanges() {
        replace(List.of(), List.of(webSearchesField()));

        assertThat(history(1, 1).content()).singleElement()
                .satisfies(entry -> {
                    assertThat(entry.entity()).isEqualTo(ModelPriceHistoryEntity.FIELD);
                    assertThat(entry.before()).isNull();
                    assertThat(entry.afterField().fieldKey()).isEqualTo(WEB_SEARCHES);
                });
    }

    @Test
    void historyLeavesOutRatesAndFieldsWhileCustomRatesAreOff() {
        String model = randomModel();
        long version = replace(List.of(fixedWithRate(model, "1", WEB_SEARCHES, "10")), List.of(webSearchesField()))
                .version();

        assertThat(history(1, 2).content()).satisfiesExactlyInAnyOrder(
                entry -> {
                    assertThat(entry.listVersion()).isEqualTo(version);
                    assertThat(entry.entity()).isEqualTo(ModelPriceHistoryEntity.PRICE);
                    assertThat(entry.after().customRates()).isNotEmpty();
                },
                entry -> {
                    assertThat(entry.listVersion()).isEqualTo(version);
                    assertThat(entry.entity()).isEqualTo(ModelPriceHistoryEntity.FIELD);
                    assertThat(entry.afterField().fieldKey()).isEqualTo(WEB_SEARCHES);
                });

        withCustomRatesOff(() -> assertThat(history(1, 2).content()).satisfiesExactlyInAnyOrder(
                entry -> {
                    assertThat(entry.entity()).isEqualTo(ModelPriceHistoryEntity.PRICE);
                    assertThat(entry.after().model()).isEqualTo(model);
                    assertThat(entry.after().customRates()).isNull();
                },
                entry -> {
                    assertThat(entry.entity()).isEqualTo(ModelPriceHistoryEntity.FIELD);
                    assertThat(entry.beforeField()).isNull();
                    assertThat(entry.afterField()).isNull();
                }));
    }

    @Test
    void catalogCarriesTheFieldsAndRowRatesTheListDoes() {
        String model = randomModel();
        replace(List.of(fixedWithRate(model, "1", WEB_SEARCHES, "10")), List.of(webSearchesField()));
        var list = find();

        var catalog = catalog();

        assertThat(catalog.version()).isEqualTo(list.version());
        assertThat(catalog.customRatesEnabled()).isTrue();
        assertThat(catalog.fields()).isEqualTo(list.fields());
        assertThat(catalog.builtInFields()).isEqualTo(list.builtInFields());
        assertThat(catalogRows(catalog)).isEqualTo(list.rows());
        assertThat(catalogRows(catalog)).singleElement().extracting(CustomModelPriceRow::customRates)
                .isEqualTo(List.of(CustomModelPriceRate.builder().fieldKey(WEB_SEARCHES).rate("10").build()));
    }

    @Test
    void catalogReadBackAndSentUnchangedAtItsVersionSavesNothing() {
        replace(List.of(fixedWithRate(randomModel(), "1", WEB_SEARCHES, "10")), List.of(webSearchesField()));
        var catalog = catalog();
        var body = body(asSent(catalogRows(catalog)), asSent(catalog.fields()));
        body.put("expected_version", catalog.version());

        try (var response = put(body, false)) {
            assertThat(response.getStatus()).isEqualTo(200);
            assertThat(response.readEntity(CustomModelPriceReplaceResult.class).saved()).isFalse();
        }
    }

    @Test
    void catalogLeavesOutFieldsAndRatesWhileCustomRatesAreOff() {
        String model = randomModel();
        replace(List.of(fixedWithRate(model, "1", WEB_SEARCHES, "10")), List.of(webSearchesField()));

        withCustomRatesOff(() -> {
            JsonNode json;
            try (var response = getCatalog()) {
                assertThat(response.getStatus()).isEqualTo(200);
                json = response.readEntity(JsonNode.class);
            }
            var catalog = JsonUtils.treeToValue(json, CustomModelPriceCatalog.class);

            assertThat(json.has("fields")).isFalse();
            assertThat(json.has("built_in_fields")).isFalse();
            assertThat(json.get("custom_rates_enabled").asBoolean()).isFalse();
            assertThat(catalogRows(catalog)).isEqualTo(find().rows());
            assertThat(catalogRows(catalog)).singleElement()
                    .satisfies(row -> assertThat(row.customRates()).isNull());
            assertThat(replace(asSent(catalogRows(catalog)), null).saved()).isFalse();
        });

        assertThat(find().rows()).singleElement().extracting(CustomModelPriceRow::customRates)
                .isEqualTo(List.of(CustomModelPriceRate.builder().fieldKey(WEB_SEARCHES).rate("10").build()));
    }
}
