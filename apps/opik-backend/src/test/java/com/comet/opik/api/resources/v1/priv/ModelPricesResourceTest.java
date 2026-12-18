package com.comet.opik.api.resources.v1.priv;

import com.comet.opik.api.modelprice.CustomModelPriceAliasOf;
import com.comet.opik.api.modelprice.CustomModelPriceCatalogType;
import com.comet.opik.api.modelprice.CustomModelPriceChange;
import com.comet.opik.api.modelprice.CustomModelPriceHistoryEntry;
import com.comet.opik.api.modelprice.CustomModelPriceHistoryPage;
import com.comet.opik.api.modelprice.CustomModelPriceLine;
import com.comet.opik.api.modelprice.CustomModelPriceList;
import com.comet.opik.api.modelprice.CustomModelPriceMatch;
import com.comet.opik.api.modelprice.CustomModelPriceProblems;
import com.comet.opik.api.modelprice.CustomModelPriceReplaceResult;
import com.comet.opik.api.modelprice.CustomModelPriceResolution;
import com.comet.opik.api.modelprice.CustomModelPriceResolutions;
import com.comet.opik.api.modelprice.CustomModelPriceRow;
import com.comet.opik.api.resources.utils.ClickHouseContainerUtils;
import com.comet.opik.api.resources.utils.ClientSupportUtils;
import com.comet.opik.api.resources.utils.MigrationUtils;
import com.comet.opik.api.resources.utils.MySQLContainerUtils;
import com.comet.opik.api.resources.utils.RedisContainerUtils;
import com.comet.opik.api.resources.utils.TestDropwizardAppExtensionUtils;
import com.comet.opik.api.resources.utils.TestDropwizardAppExtensionUtils.CustomConfig;
import com.comet.opik.api.resources.utils.TestUtils;
import com.comet.opik.domain.ProjectService;
import com.comet.opik.domain.cost.BuiltInPricesVersion;
import com.comet.opik.domain.cost.CostSource;
import com.comet.opik.domain.cost.CostVersion;
import com.comet.opik.domain.cost.CustomModelPrice;
import com.comet.opik.domain.cost.CustomModelPriceValidator;
import com.comet.opik.domain.cost.ModelPriceHistoryAction;
import com.comet.opik.domain.cost.ModelPriceHistoryEntity;
import com.comet.opik.extensions.DropwizardAppExtensionProvider;
import com.comet.opik.extensions.RegisterApp;
import com.comet.opik.utils.JsonUtils;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.redis.testcontainers.RedisContainer;
import io.dropwizard.jersey.errors.ErrorMessage;
import jakarta.ws.rs.client.Entity;
import jakarta.ws.rs.core.Response;
import org.apache.commons.lang3.RandomStringUtils;
import org.assertj.core.api.recursive.comparison.RecursiveComparisonConfiguration;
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

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;

import static com.comet.opik.api.resources.utils.ClickHouseContainerUtils.DATABASE_NAME;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(DropwizardAppExtensionProvider.class)
class ModelPricesResourceTest {

    private static final String URL_TEMPLATE = "%s/v1/private/model-prices";
    private static final Map<String, Integer> USAGE = Map.of("prompt_tokens", 1_000_000, "completion_tokens",
            1_000_000);
    // The server sets these on a saved row, so a test can't know them.
    private static final RecursiveComparisonConfiguration IGNORING_SERVER_SET_FIELDS = RecursiveComparisonConfiguration
            .builder()
            .withIgnoredFieldsMatchingRegexes("(.*\\.)?(id|createdAt|createdBy|lastUpdatedAt|lastUpdatedBy)")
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

    private static List<CustomModelPriceRow> sorted(CustomModelPriceRow... rows) {
        return List.of(rows).stream()
                .sorted(Comparator.comparing(CustomModelPriceRow::model).thenComparing(CustomModelPriceRow::provider))
                .toList();
    }

    private static List<CustomModelPriceValidator.Problem> warningsOf(List<? extends JsonNode> rows) {
        return CustomModelPriceValidator.validate(new ArrayList<>(rows), null, true).warnings();
    }

    private static CustomModelPriceValidator.Problem problem(int row, String field,
            CustomModelPriceValidator.Code code, String message) {
        return CustomModelPriceValidator.Problem.builder().row(row).field(field).code(code).message(message).build();
    }

    private static CustomModelPriceValidator.Problem providerUnpriced(int row, String provider) {
        return problem(row, "provider", CustomModelPriceValidator.Code.PROVIDER_UNPRICED,
                "No built-in price is filed under '%s', so only these rows price its spans".formatted(provider));
    }

    private static CustomModelPriceValidator.Problem noBase(int row, String model, String provider) {
        return problem(row, "model", CustomModelPriceValidator.Code.NO_BASE, """
                No built-in price for '%s' on '%s': rates left unset bill nothing, and cached tokens bill at the \
                input price""".formatted(model, provider));
    }

    private static CustomModelPriceRow listedFixed(String model, String provider, String inputPrice,
            String outputPrice) {
        return CustomModelPriceRow.builder()
                .model(model)
                .provider(provider)
                .kind(CustomModelPrice.Kind.FIXED)
                .inputPrice(inputPrice)
                .outputPrice(outputPrice)
                .build();
    }

    private static CustomModelPriceRow listedAlias(String model, String provider, String targetModel,
            String targetProvider) {
        return CustomModelPriceRow.builder()
                .model(model)
                .provider(provider)
                .kind(CustomModelPrice.Kind.ALIAS)
                .aliasOf(CustomModelPriceAliasOf.builder().model(targetModel).provider(targetProvider).build())
                .build();
    }

    private static CustomModelPriceHistoryEntry.CustomModelPriceHistoryEntryBuilder historyEntry(long listVersion,
            UUID rowId, ModelPriceHistoryAction action) {
        return CustomModelPriceHistoryEntry.builder()
                .listVersion(listVersion)
                .rowId(rowId)
                .action(action)
                .entity(ModelPriceHistoryEntity.PRICE)
                .createdAt(Instant.EPOCH)
                .createdBy(ProjectService.DEFAULT_USER);
    }

    private static ObjectNode fixed(String model, String provider, String inputPrice, String outputPrice) {
        return JsonUtils.createObjectNode()
                .put("model", model)
                .put("provider", provider)
                .put("kind", "fixed")
                .put("input_price", inputPrice)
                .put("output_price", outputPrice);
    }

    private static ObjectNode alias(String model, String provider, String targetModel, String targetProvider) {
        var node = JsonUtils.createObjectNode()
                .put("model", model)
                .put("provider", provider)
                .put("kind", "alias");
        node.putObject("alias_of").put("model", targetModel).put("provider", targetProvider);
        return node;
    }

    private static Map<String, Object> body(List<? extends JsonNode> rows, long expectedVersion) {
        return Map.of("rows", rows, "expected_version", expectedVersion);
    }

    private CustomModelPriceList find() {
        try (var response = client.target(URL_TEMPLATE.formatted(baseURI)).request().get()) {
            assertThat(response.getStatus()).isEqualTo(200);
            return response.readEntity(CustomModelPriceList.class);
        }
    }

    private Response put(Map<String, Object> body, boolean dryRun) {
        return client.target(URL_TEMPLATE.formatted(baseURI))
                .queryParam("dry_run", dryRun)
                .request()
                .put(Entity.json(body));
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

    private CustomModelPriceReplaceResult replace(List<? extends JsonNode> rows) {
        try (var response = put(body(rows, find().version()), false)) {
            assertThat(response.getStatus()).isEqualTo(200);
            return response.readEntity(CustomModelPriceReplaceResult.class);
        }
    }

    private static CustomModelPriceLine line(String name, String ratePerMillion, CostSource source) {
        return CustomModelPriceLine.builder().name(name).ratePerMillion(ratePerMillion).source(source).build();
    }

    private CustomModelPriceResolution resolve(String model, String provider, Map<String, Integer> usage) {
        try (var response = client.target(URL_TEMPLATE.formatted(baseURI) + "/resolve")
                .request()
                .post(Entity.json(Map.of("model", model, "provider", provider, "usage", usage)))) {
            assertThat(response.getStatus()).isEqualTo(200);
            return response.readEntity(CustomModelPriceResolution.class);
        }
    }

    private Response postResolve(String path, Object body) {
        return client.target(URL_TEMPLATE.formatted(baseURI) + path).request().post(Entity.json(body));
    }

    private static Map<String, Object> resolveRequest(String model, String provider, Map<String, Integer> usage,
            Long listVersion) {
        var request = new HashMap<String, Object>();
        request.put("model", model);
        request.put("provider", provider);
        request.put("usage", usage);
        request.put("list_version", listVersion);
        return request;
    }

    private CustomModelPriceResolution resolveAt(String model, Long listVersion) {
        try (var response = postResolve("/resolve", resolveRequest(model, "openai", USAGE, listVersion))) {
            assertThat(response.getStatus()).isEqualTo(200);
            return response.readEntity(CustomModelPriceResolution.class);
        }
    }

    @Test
    void replaceSavesTheRowsUnderTheDefaultOrganizationAndRaisesTheVersion() {
        replace(List.of());
        long before = find().version();
        String alias = randomModel();
        String model = randomModel();
        var rows = List.of(alias(alias, "azure", model, "azure"), fixed(model, "azure", "1.00", "10.00"));

        var result = replace(rows);

        var expectedRows = sorted(listedAlias(alias, "azure", model, "azure"), listedFixed(model, "azure", "1", "10"));
        assertThat(result).usingRecursiveComparison(IGNORING_SERVER_SET_FIELDS)
                .ignoringCollectionOrder()
                .isEqualTo(CustomModelPriceReplaceResult.builder()
                        .version(before + 1)
                        .saved(true)
                        .created(expectedRows)
                        .updated(List.of())
                        .deleted(List.of())
                        .unchanged(0)
                        .warnings(warningsOf(rows))
                        .build());
        var list = find();
        assertThat(list).usingRecursiveComparison(IGNORING_SERVER_SET_FIELDS)
                .isEqualTo(CustomModelPriceList.builder().version(before + 1).rows(expectedRows).build());
        assertThat(list.rows()).allSatisfy(row -> {
            assertThat(row.id()).isNotNull();
            assertThat(row.createdAt()).isNotNull();
        });
    }

    @Test
    void rowsReadBackCanBeSentBackUnchanged() {
        String model = randomModel();
        replace(List.of(fixed(model, "openai", "2.00", "8.00"), alias(randomModel(), "", model, "openai")));
        var list = find();

        List<JsonNode> readBack = new ArrayList<>(list.rows().stream().map(JsonUtils::valueToTree).toList());
        try (var response = put(body(readBack, list.version()), false)) {
            assertThat(response.getStatus()).isEqualTo(200);
            assertThat(response.readEntity(CustomModelPriceReplaceResult.class))
                    .isEqualTo(CustomModelPriceReplaceResult.builder()
                            .version(list.version())
                            .saved(false)
                            .created(List.of())
                            .updated(List.of())
                            .deleted(List.of())
                            .unchanged(2)
                            .warnings(warningsOf(readBack))
                            .build());
        }
    }

    @Test
    void rowsWithASlashInTheirNameCanBeSentBackUnchanged() {
        String model = "custom-llm/local/%s".formatted(randomModel());
        replace(List.of(fixed(model, "ollama:local", "2.00", "8.00")));
        var list = find();
        assertThat(list).usingRecursiveComparison(IGNORING_SERVER_SET_FIELDS)
                .isEqualTo(CustomModelPriceList.builder()
                        .version(list.version())
                        .rows(List.of(listedFixed(model, "ollama:local", "2", "8")))
                        .build());

        var warnings = List.of(providerUnpriced(0, "ollama:local"), noBase(0, model, "ollama:local"));
        List<JsonNode> readBack = new ArrayList<>(list.rows().stream().map(JsonUtils::valueToTree).toList());
        for (boolean dryRun : List.of(true, false)) {
            try (var response = put(body(readBack, list.version()), dryRun)) {
                assertThat(response.getStatus()).isEqualTo(200);
                assertThat(response.readEntity(CustomModelPriceReplaceResult.class))
                        .isEqualTo(CustomModelPriceReplaceResult.builder()
                                .version(list.version())
                                .saved(false)
                                .created(List.of())
                                .updated(List.of())
                                .deleted(List.of())
                                .unchanged(1)
                                .warnings(warnings)
                                .build());
            }
        }
        assertThat(find()).isEqualTo(list);
    }

    @Test
    void dryRunReturnsTheDiffAndSavesNothing() {
        String model = randomModel();
        String added = randomModel();
        replace(List.of(fixed(model, "openai", "2.00", "8.00")));
        var before = find();
        var rows = List.of(fixed(model, "openai", "3.00", "8.00"), fixed(added, "openai", "1.00", "4.00"));

        try (var response = put(body(rows, before.version()), true)) {
            assertThat(response.getStatus()).isEqualTo(200);
            assertThat(response.readEntity(CustomModelPriceReplaceResult.class))
                    .usingRecursiveComparison(IGNORING_SERVER_SET_FIELDS)
                    .isEqualTo(CustomModelPriceReplaceResult.builder()
                            .version(before.version())
                            .saved(false)
                            .created(List.of(listedFixed(added, "openai", "1", "4")))
                            .updated(List.of(CustomModelPriceChange.builder()
                                    .before(listedFixed(model, "openai", "2", "8"))
                                    .after(listedFixed(model, "openai", "3", "8"))
                                    .build()))
                            .deleted(List.of())
                            .unchanged(0)
                            .warnings(warningsOf(rows))
                            .build());
        }
        assertThat(find()).isEqualTo(before);
    }

    @Test
    void dryRunWarnsThatAnAnyProviderAliasToATargetSeveralProvidersPricePricesNoSpanWithoutAProvider() {
        replace(List.of());
        var before = find();
        String alias = randomModel();
        String target = randomModel();
        var rows = List.of(alias(alias, "", target, ""), fixed(target, "vllm", "1.00", "4.00"),
                fixed(target, "ollama:local", "3.00", "4.00"));

        try (var response = put(body(rows, before.version()), true)) {
            assertThat(response.getStatus()).isEqualTo(200);
            assertThat(response.readEntity(CustomModelPriceReplaceResult.class))
                    .usingRecursiveComparison(IGNORING_SERVER_SET_FIELDS)
                    .ignoringCollectionOrder()
                    .isEqualTo(CustomModelPriceReplaceResult.builder()
                            .version(before.version())
                            .saved(false)
                            .created(sorted(listedAlias(alias, "", target, ""),
                                    listedFixed(target, "vllm", "1", "4"),
                                    listedFixed(target, "ollama:local", "3", "4")))
                            .updated(List.of())
                            .deleted(List.of())
                            .unchanged(0)
                            .warnings(List.of(
                                    problem(0, "alias_of.provider",
                                            CustomModelPriceValidator.Code.ALIAS_TARGET_NEEDS_PROVIDER, """
                                                    Spans with no provider, or on one that doesn't price '%s', get \
                                                    no price from this alias, as no single provider prices it under \
                                                    that name. Pick the provider to price it like\
                                                    """.formatted(target)),
                                    providerUnpriced(1, "vllm"),
                                    noBase(1, target, "vllm"),
                                    providerUnpriced(2, "ollama:local"),
                                    noBase(2, target, "ollama:local")))
                            .build());
        }
        assertThat(find()).isEqualTo(before);
    }

    @Test
    void replaceWithARowRetypedWithItsProviderPrefixUpdatesTheRowInPlace() {
        String model = randomModel();
        replace(List.of(fixed(model, "openai", "2.00", "8.00")));
        var before = find();
        var stored = before.rows().getFirst();
        var rows = List.of(fixed("openai/" + model, "openai", "2.00", "8.00"));

        var result = replace(rows);

        var retyped = stored.toBuilder().model("openai/" + model).build();
        assertThat(result).usingRecursiveComparison(IGNORING_SERVER_SET_FIELDS)
                .isEqualTo(CustomModelPriceReplaceResult.builder()
                        .version(before.version() + 1)
                        .saved(true)
                        .created(List.of())
                        .updated(List.of(CustomModelPriceChange.builder().before(stored).after(retyped).build()))
                        .deleted(List.of())
                        .unchanged(0)
                        .warnings(warningsOf(rows))
                        .build());
        assertThat(find().rows())
                .usingRecursiveFieldByFieldElementComparatorIgnoringFields("lastUpdatedAt", "lastUpdatedBy")
                .containsExactly(retyped);
    }

    @Test
    void staleExpectedVersionIsAConflictAndSavesNothing() {
        String model = randomModel();
        replace(List.of(fixed(model, "openai", "2.00", "8.00")));
        var before = find();

        try (var response = put(body(List.of(fixed(model, "openai", "5.00", "8.00")), before.version() - 1),
                false)) {
            assertThat(response.getStatus()).isEqualTo(409);
            assertThat(response.readEntity(ErrorMessage.class)).isEqualTo(new ErrorMessage(409, """
                    The price list changed since version %d; it is now at version %d. Export it again and retry\
                    """.formatted(before.version() - 1, before.version())));
        }
        assertThat(find()).isEqualTo(before);
    }

    @Test
    void invalidRowsListEveryProblemAndSaveNothing() {
        replace(List.of());
        var before = find();
        var misspelled = JsonUtils.createObjectNode().put("model", randomModel()).put("provider", "openai")
                .put("kind", "fixed").put("input_prise", "1.00");
        var freeCacheRead = fixed(randomModel(), "openai", "1.00", "4.00").put("cache_read_price", "0");
        var otherOrganization = fixed(randomModel(), "openai", "1.00", "4.00").put("organization_id", "another");

        try (var response = put(body(List.of(misspelled, freeCacheRead, otherOrganization), before.version()),
                false)) {
            assertThat(response.getStatus()).isEqualTo(422);
            assertThat(response.readEntity(CustomModelPriceProblems.class).errors())
                    .extracting(CustomModelPriceValidator.Problem::row, CustomModelPriceValidator.Problem::field,
                            CustomModelPriceValidator.Problem::code)
                    .contains(
                            tuple(0, "input_prise", CustomModelPriceValidator.Code.UNKNOWN_FIELD),
                            tuple(1, "cache_read_price", CustomModelPriceValidator.Code.CACHE_PRICE_NOT_POSITIVE),
                            tuple(2, "organization_id", CustomModelPriceValidator.Code.UNKNOWN_FIELD));
        }
        assertThat(find()).isEqualTo(before);
    }

    @Test
    void customRatesAreRefusedWhileTheirToggleIsOff() {
        replace(List.of());
        var before = find();
        var row = fixed(randomModel(), "openai", "1.00", "4.00");
        row.putArray("custom_rates").addObject().put("field_key", "audio_input_tokens").put("rate", "40");
        var field = JsonUtils.createObjectNode().put("field_key", "web_search_requests").put("label", "Web searches")
                .put("unit", "request");

        try (var response = put(Map.of("rows", List.of(row), "fields", List.of(field), "expected_version",
                before.version()), false)) {
            assertThat(response.getStatus()).isEqualTo(422);
            assertThat(response.readEntity(CustomModelPriceProblems.class).errors())
                    .extracting(CustomModelPriceValidator.Problem::field, CustomModelPriceValidator.Problem::code)
                    .containsExactlyInAnyOrder(
                            tuple("fields", CustomModelPriceValidator.Code.CUSTOM_RATES_DISABLED),
                            tuple("custom_rates", CustomModelPriceValidator.Code.CUSTOM_RATES_DISABLED));
        }
        assertThat(find()).isEqualTo(before);
        assertThat(before.customRatesEnabled()).isFalse();
        assertThat(before.fields()).isNull();
    }

    @Test
    void namesThatDifferOnlyByAnAccentSaveAsTwoRows() {
        replace(List.of());
        String suffix = randomModel();

        replace(List.of(fixed("modèle-" + suffix, "openai", "1.00", "4.00"),
                fixed("modele-" + suffix, "openai", "2.00", "4.00")));

        assertThat(find().rows())
                .usingRecursiveFieldByFieldElementComparator(IGNORING_SERVER_SET_FIELDS)
                .containsExactlyInAnyOrder(
                        listedFixed("modèle-" + suffix, "openai", "1", "4"),
                        listedFixed("modele-" + suffix, "openai", "2", "4"));
    }

    @Test
    void perTokenSizedPriceIsKeptExactly() {
        String model = randomModel();

        replace(List.of(fixed(model, "openai", "0.00000025", "8.00")));

        assertThat(find().rows())
                .usingRecursiveFieldByFieldElementComparator(IGNORING_SERVER_SET_FIELDS)
                .containsExactly(listedFixed(model, "openai", "0.00000025", "8"));
    }

    @Test
    void concurrentSavesOfOneVersionSaveOnce() throws Exception {
        long version = replace(List.of()).version();
        int saves = 2;
        var start = new CyclicBarrier(saves);

        List<Integer> statuses = new ArrayList<>();
        try (var executor = Executors.newFixedThreadPool(saves)) {
            var results = IntStream.range(0, saves)
                    .mapToObj(index -> executor.submit(() -> {
                        start.await();
                        try (var response = put(body(List.of(fixed(randomModel(), "openai", "1.00", "4.00")),
                                version), false)) {
                            return response.getStatus();
                        }
                    }))
                    .toList();
            for (var result : results) {
                statuses.add(result.get(60, TimeUnit.SECONDS));
            }
        }

        assertThat(statuses).containsExactlyInAnyOrder(200, 409);
        assertThat(find().version()).isEqualTo(version + 1);
    }

    @Test
    void historyListsEachChangeNewestFirst() {
        String model = randomModel();
        replace(List.of());
        replace(List.of(fixed(model, "openai", "2.00", "8.00")));
        long version = replace(List.of(fixed(model, "openai", "3.00", "8.00"))).version();
        var rowId = find().rows().getFirst().id();

        var history = history(1, 2);

        assertThat(history.total()).isGreaterThanOrEqualTo(2);
        assertThat(history.content())
                .usingRecursiveFieldByFieldElementComparatorIgnoringFields("createdAt")
                .containsExactly(
                        historyEntry(version, rowId, ModelPriceHistoryAction.UPDATED)
                                .before(listedFixed(model, "openai", "2", "8"))
                                .after(listedFixed(model, "openai", "3", "8"))
                                .build(),
                        historyEntry(version - 1, rowId, ModelPriceHistoryAction.CREATED)
                                .after(listedFixed(model, "openai", "2", "8"))
                                .build());
    }

    @Test
    void historyRowsHaveTheShapeTheListReturns() {
        String model = randomModel();
        replace(List.of());
        long version = replace(List.of(
                fixed(model, "openai", "0.0000000001", "8.00"),
                alias("bifrost/" + model, "", model, "openai"))).version();
        var listed = find().rows();

        try (var response = client.target(URL_TEMPLATE.formatted(baseURI) + "/history")
                .queryParam("size", 1000)
                .request()
                .get()) {
            assertThat(response.getStatus()).isEqualTo(200);
            var afterByRowId = new HashMap<String, JsonNode>();
            for (JsonNode entry : response.readEntity(JsonNode.class).get("content")) {
                if (entry.get("list_version").asLong() == version && entry.hasNonNull("after")) {
                    afterByRowId.put(entry.get("row_id").asText(), entry.get("after"));
                }
            }

            assertThat(listed).hasSize(2).allSatisfy(row -> {
                var expected = (ObjectNode) JsonUtils.valueToTree(row);
                expected.remove(List.of("id", "created_at", "created_by", "last_updated_at", "last_updated_by"));
                assertThat(afterByRowId.get(row.id().toString())).isEqualTo(expected);
            });
            // The alias was sent with a bifrost/ prefix under no provider: the name is kept as typed, and its prefix
            // becomes the provider, the way a span with that name is looked up.
            assertThat(afterByRowId.values()).containsExactlyInAnyOrder(
                    JsonUtils.getJsonNodeFromString("""
                            {"model": "%s", "provider": "openai", "kind": "fixed",
                             "input_price": "0.0000000001", "output_price": "8"}""".formatted(model)),
                    JsonUtils.getJsonNodeFromString("""
                            {"model": "bifrost/%s", "provider": "bifrost", "kind": "alias",
                             "alias_of": {"model": "%s", "provider": "openai"}}""".formatted(model, model)));
        }
    }

    @Test
    void historyPageFarPastTheEndIsEmpty() {
        replace(List.of(fixed(randomModel(), "openai", "2.00", "8.00")));
        long total = history(1, 1).total();

        assertThat(history(Integer.MAX_VALUE, 1000)).isEqualTo(CustomModelPriceHistoryPage.builder()
                .page(Integer.MAX_VALUE)
                .size(0)
                .total(total)
                .content(List.of())
                .build());
    }

    // gpt-5-mini on azure is a real model, so the built-in cache read price fills the rate its row leaves out.
    @Test
    void resolveExplainsTheOrganizationsPrice() {
        String alias = randomModel();
        long version = replace(List.of(alias(alias, "azure", "gpt-5-mini", "azure"),
                fixed("gpt-5-mini", "azure", "1.00", "10.00"))).version();

        // 500k*1e-6 + 500k*2.5e-8 (built-in cache read) + 100k*1e-5
        var resolution = resolve(alias, "azure", Map.of("prompt_tokens", 1_000_000,
                "prompt_tokens_details.cached_tokens", 500_000, "completion_tokens", 100_000));

        assertThat(resolution).isEqualTo(CustomModelPriceResolution.builder()
                .model(alias)
                .provider("azure")
                .cost("1.5125")
                .costSource(CostSource.ORGANIZATION)
                .listVersion(version)
                .costVersion(CostVersion.ESTIMATED + ";o" + version)
                .match(CustomModelPriceMatch.builder()
                        .provider("azure")
                        .nameForm("exact")
                        .row(listedAlias(alias, "azure", "gpt-5-mini", "azure"))
                        .targetRow(listedFixed("gpt-5-mini", "azure", "1", "10"))
                        .type(CustomModelPriceCatalogType.ALIAS)
                        .build())
                .lines(List.of(
                        line("input", "1", CostSource.ORGANIZATION),
                        line("output", "10", CostSource.ORGANIZATION),
                        line("cache_read", "0.025", CostSource.BUILT_IN),
                        line("cache_write", "0", CostSource.NONE)))
                .build());
    }

    @Test
    void resolveWithoutAMatchingRowUsesTheBuiltInPrice() {
        long version = replace(List.of()).version();

        // 1000*2.5e-7 + 500*2e-6
        var resolution = resolve("gpt-5-mini", "openai", Map.of("prompt_tokens", 1000, "completion_tokens", 500));

        assertThat(resolution).isEqualTo(CustomModelPriceResolution.builder()
                .model("gpt-5-mini")
                .provider("openai")
                .cost("0.00125")
                .costSource(CostSource.BUILT_IN)
                .listVersion(version)
                .costVersion(BuiltInPricesVersion.VERSION)
                .match(CustomModelPriceMatch.builder().provider("openai").nameForm("exact").build())
                .lines(List.of(
                        line("input", "0.25", CostSource.BUILT_IN),
                        line("output", "2", CostSource.BUILT_IN),
                        line("cache_read", "0.025", CostSource.BUILT_IN),
                        line("cache_write", "0", CostSource.NONE)))
                .build());
    }

    // A row for another model makes the resolver take the path with the organization's layers. OpenRouter's own
    // deepseek/deepseek-chat: 1000*2.574e-7 + 1000*1.0287e-6, not DeepSeek's row of the same name.
    @Test
    void resolveOfAGatewayModelUsesTheGatewaysOwnBuiltInPrice() {
        replace(List.of(fixed(randomModel(), "openai", "1.00", "2.00")));

        var resolution = resolve("deepseek/deepseek-chat", "openrouter",
                Map.of("prompt_tokens", 1000, "completion_tokens", 1000));

        assertThat(new BigDecimal(resolution.cost())).isEqualByComparingTo("0.0012861");
        assertThat(resolution.costSource()).isEqualTo(CostSource.BUILT_IN);
        assertThat(resolution.match())
                .isEqualTo(CustomModelPriceMatch.builder().provider("openrouter").nameForm("exact").build());
        assertThat(resolution.lines()).contains(line("input", "0.2574", CostSource.BUILT_IN),
                line("output", "1.0287", CostSource.BUILT_IN));
    }

    @Test
    void replaceWarnsOnAPriceFarFromTheSavedOneOnDryRunAndSave() {
        String model = randomModel();
        replace(List.of(fixed(model, "openai", "0.12", "0.48")));
        var rows = List.of(fixed(model, "openai", "1.2", "0.48"));
        var farFromSaved = problem(0, "input_price", CustomModelPriceValidator.Code.FAR_FROM_SAVED,
                "Input price changed from 0.12 to 1.2 per 1M tokens, over 3 times the saved price");
        var expected = new ArrayList<>(warningsOf(rows));
        expected.add(farFromSaved);

        for (boolean dryRun : List.of(true, false)) {
            try (var response = put(body(rows, find().version()), dryRun)) {
                assertThat(response.getStatus()).isEqualTo(200);
                var result = response.readEntity(CustomModelPriceReplaceResult.class);
                assertThat(result.saved()).isEqualTo(!dryRun);
                assertThat(result.warnings()).isEqualTo(expected);
            }
        }

        assertThat(replace(rows).warnings()).isEqualTo(warningsOf(rows));
    }

    @Test
    void resolveAtAListVersionPricesWithTheRowsAsTheyWereThen() {
        String first = randomModel();
        String second = randomModel();
        long created = replace(List.of(fixed(first, "openai", "1", "2"))).version();
        long updated = replace(List.of(fixed(first, "openai", "3", "4"), fixed(second, "openai", "5", "6")))
                .version();
        long deleted = replace(List.of(fixed(second, "openai", "7", "8"))).version();

        assertThat(resolveAt(first, created - 1).costSource()).isEqualTo(CostSource.NONE);
        assertThat(resolveAt(first, created)).satisfies(resolution -> {
            assertThat(resolution.cost()).isEqualTo("3");
            assertThat(resolution.costSource()).isEqualTo(CostSource.ORGANIZATION);
            assertThat(resolution.listVersion()).isEqualTo(created);
            assertThat(resolution.costVersion()).isEqualTo(CostVersion.ESTIMATED + ";o" + created);
            assertThat(resolution.match().row()).usingRecursiveComparison(IGNORING_SERVER_SET_FIELDS)
                    .isEqualTo(listedFixed(first, "openai", "1", "2"));
        });
        assertThat(resolveAt(first, updated).cost()).isEqualTo("7");
        assertThat(resolveAt(first, deleted).costSource()).isEqualTo(CostSource.NONE);
        assertThat(resolveAt(first, null).costSource()).isEqualTo(CostSource.NONE);
        assertThat(resolveAt(second, created).costSource()).isEqualTo(CostSource.NONE);
        assertThat(resolveAt(second, updated).cost()).isEqualTo("11");
        assertThat(resolveAt(second, deleted).cost()).isEqualTo("15");
        assertThat(resolveAt(second, deleted + 1_000).listVersion()).isEqualTo(deleted);
    }

    @Test
    void resolveAtListVersionZeroUsesOnlyTheBuiltInPrices() {
        long version = replace(List.of(fixed("gpt-5-mini", "openai", "1", "2"))).version();

        var resolution = resolveAt("gpt-5-mini", 0L);

        // 1M*2.5e-7 + 1M*2e-6
        assertThat(resolution.cost()).isEqualTo("2.25");
        assertThat(resolution.costSource()).isEqualTo(CostSource.BUILT_IN);
        assertThat(resolution.listVersion()).isZero();
        assertThat(resolution.costVersion()).isEqualTo(BuiltInPricesVersion.VERSION);
        assertThat(resolveAt("gpt-5-mini", version).costSource()).isEqualTo(CostSource.ORGANIZATION);
    }

    @Test
    void resolveBatchPricesEachItemAtItsOwnListVersion() {
        String model = randomModel();
        long before = replace(List.of(fixed(model, "openai", "1", "2"))).version();
        long after = replace(List.of(fixed(model, "openai", "3", "4"))).version();
        var items = List.of(resolveRequest(model, "openai", USAGE, before),
                resolveRequest(model, "openai", USAGE, null),
                resolveRequest(model, "openai", USAGE, before),
                resolveRequest(model, "openai", USAGE, after));

        try (var response = postResolve("/resolve/batch", Map.of("items", items))) {
            assertThat(response.getStatus()).isEqualTo(200);
            assertThat(response.readEntity(CustomModelPriceResolutions.class).items())
                    .extracting(CustomModelPriceResolution::cost, CustomModelPriceResolution::listVersion)
                    .containsExactly(tuple("3", before), tuple("7", after), tuple("3", before), tuple("7", after));
        }
    }

    @Test
    void resolveRefusesANegativeListVersion() {
        try (var response = postResolve("/resolve", resolveRequest("gpt-5-mini", "openai", USAGE, -1L))) {
            assertThat(response.getStatus()).isEqualTo(422);
        }
    }

    @Test
    void resolveOfAModelWithNoProviderNamesTheProvidersOfItsRows() {
        String model = randomModel();
        replace(List.of(fixed(model, "openai", "1", "2"), fixed(model, "azure", "1", "2")));

        try (var response = postResolve("/resolve", resolveRequest(model, null, USAGE, null))) {
            assertThat(response.getStatus()).isEqualTo(200);
            var resolution = response.readEntity(CustomModelPriceResolution.class);
            assertThat(resolution.costSource()).isEqualTo(CostSource.NONE);
            assertThat(resolution.rowProviders()).containsExactly("azure", "openai");
        }
    }
}
