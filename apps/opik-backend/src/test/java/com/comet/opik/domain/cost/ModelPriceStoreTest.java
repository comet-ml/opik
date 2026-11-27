package com.comet.opik.domain.cost;

import com.comet.opik.api.resources.utils.MigrationUtils;
import com.comet.opik.api.resources.utils.MySQLContainerUtils;
import com.comet.opik.domain.TestIdGeneratorFactory;
import com.comet.opik.utils.JsonUtils;
import com.fasterxml.jackson.databind.JsonNode;
import jakarta.ws.rs.ClientErrorException;
import lombok.Builder;
import org.apache.commons.lang3.RandomStringUtils;
import org.assertj.core.api.recursive.comparison.RecursiveComparisonConfiguration;
import org.jdbi.v3.core.Jdbi;
import org.jdbi.v3.sqlobject.SqlObjectPlugin;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.testcontainers.mysql.MySQLContainer;

import javax.annotation.Nullable;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ModelPriceStoreTest {

    private static final String USER_NAME = RandomStringUtils.secure().nextAlphanumeric(10);
    private static final String OTHER_USER_NAME = RandomStringUtils.secure().nextAlphanumeric(10);
    // Null-safe: comparing a list in any order pairs an alias row, which has no prices, with a fixed one.
    private static final Comparator<BigDecimal> BY_VALUE = Comparator.nullsFirst(BigDecimal::compareTo);
    private static final RecursiveComparisonConfiguration PRICES_BY_VALUE = RecursiveComparisonConfiguration.builder()
            .withComparatorForType(BY_VALUE, BigDecimal.class)
            .build();
    // The database sets both timestamps, so a test can't know them.
    private static final RecursiveComparisonConfiguration STORED_ROWS = RecursiveComparisonConfiguration.builder()
            .withComparatorForType(BY_VALUE, BigDecimal.class)
            .withIgnoredFields("createdAt", "lastUpdatedAt")
            .build();

    private final MySQLContainer mysql = MySQLContainerUtils.newMySQLContainer();
    private final ModelPriceStore store = new ModelPriceStore(TestIdGeneratorFactory.create()::generateId);
    private Jdbi jdbi;

    @Builder(toBuilder = true)
    private record HistoryRow(UUID rowId, ModelPriceHistoryAction action,
            @Nullable ModelPriceStore.HistorySnapshot beforeRow, @Nullable ModelPriceStore.HistorySnapshot afterRow,
            String createdBy) {
    }

    @BeforeAll
    void setUp() {
        mysql.start();
        MigrationUtils.runMysqlDbMigration(mysql);
        jdbi = Jdbi.create(mysql.getJdbcUrl(), mysql.getUsername(), mysql.getPassword())
                .installPlugin(new SqlObjectPlugin());
    }

    private static List<ModelPriceDraft> drafts(String json) {
        var nodes = new ArrayList<JsonNode>();
        JsonUtils.getJsonNodeFromString(json).forEach(nodes::add);
        var result = CustomModelPriceValidator.validate(nodes);
        assertThat(result.errors()).isEmpty();
        return result.rows();
    }

    private static List<CustomModelPrice> prices(String json) {
        return drafts(json).stream()
                .map(ModelPriceDraft::price)
                .sorted(Comparator.comparing(CustomModelPrice::modelName).thenComparing(CustomModelPrice::provider))
                .toList();
    }

    private static ModelPriceDraft draft(List<ModelPriceDraft> drafts, String modelName) {
        return drafts.stream().filter(draft -> draft.price().modelName().equals(modelName)).findFirst().orElseThrow();
    }

    private static ModelPriceRow row(List<ModelPriceRow> rows, String modelName) {
        return rows.stream().filter(row -> row.price().modelName().equals(modelName)).findFirst().orElseThrow();
    }

    private static ModelPriceStore.HistorySnapshot snapshot(CustomModelPrice price, @Nullable String note) {
        return ModelPriceStore.HistorySnapshot.builder()
                .model(price.modelName())
                .provider(price.provider())
                .kind(price.kind())
                .inputPrice(price.inputPerMillion())
                .outputPrice(price.outputPerMillion())
                .cacheReadPrice(price.cacheReadPerMillion())
                .cacheWritePrice(price.cacheWritePerMillion())
                .aliasModel(price.aliasModelName())
                .aliasProvider(price.aliasProvider())
                .note(note)
                .build();
    }

    private static ModelPriceDiff.ModelPriceDiffBuilder emptyDiff() {
        return ModelPriceDiff.builder().created(List.of()).updated(List.of()).deleted(List.of()).unchanged(List.of());
    }

    private static ModelPriceReplaceResult result(long version, boolean saved, ModelPriceDiff diff) {
        return ModelPriceReplaceResult.builder().version(version).saved(saved).diff(diff).warnings(List.of()).build();
    }

    private static String newOrganizationId() {
        return UUID.randomUUID().toString();
    }

    private ModelPriceReplaceResult replace(String organizationId, String json, Long expectedVersion) {
        return replace(organizationId, json, expectedVersion, USER_NAME);
    }

    private ModelPriceReplaceResult replace(String organizationId, String json, Long expectedVersion,
            String userName) {
        return jdbi.inTransaction(handle -> store.replaceAll(handle, organizationId, drafts(json), expectedVersion,
                userName));
    }

    private ModelPriceList load(String organizationId) {
        return jdbi.inTransaction(handle -> store.load(handle, organizationId));
    }

    private List<ModelPriceRow> storedRows(String organizationId) {
        return jdbi.withHandle(handle -> handle.attach(ModelPriceDAO.class).findRows(organizationId));
    }

    private void assertLoaded(String organizationId, long version, String json) {
        assertThat(load(organizationId))
                .usingRecursiveComparison(PRICES_BY_VALUE)
                .isEqualTo(ModelPriceList.builder()
                        .organizationId(organizationId)
                        .version(version)
                        .rows(prices(json))
                        .build());
    }

    private List<HistoryRow> history(String organizationId, long listVersion) {
        return jdbi.withHandle(handle -> handle.createQuery("""
                SELECT row_id, action, before_row, after_row, created_by FROM model_prices_history
                WHERE organization_id = :organizationId AND list_version = :listVersion
                """)
                .bind("organizationId", organizationId)
                .bind("listVersion", listVersion)
                .map((rs, ctx) -> HistoryRow.builder()
                        .rowId(UUID.fromString(rs.getString("row_id")))
                        .action(ModelPriceHistoryAction.fromString(rs.getString("action")))
                        .beforeRow(snapshotOf(rs.getString("before_row")))
                        .afterRow(snapshotOf(rs.getString("after_row")))
                        .createdBy(rs.getString("created_by"))
                        .build())
                .list());
    }

    private static ModelPriceStore.HistorySnapshot snapshotOf(@Nullable String json) {
        return json == null ? null : JsonUtils.readValue(json, ModelPriceStore.HistorySnapshot.class);
    }

    private static final String TWO_ROWS = """
            [{"model": "team-mini", "provider": "azure", "kind": "alias",
              "alias_of": {"model": "gpt-5-mini", "provider": "azure"}, "note": "Team name for mini"},
             {"model": "gpt-5-mini", "provider": "azure", "kind": "fixed",
              "input_price": "1.00", "output_price": "10.00"}]
            """;

    @Test
    void loadOfAnOrganizationWithNoRowsIsAnEmptyListAtVersionZero() {
        var organizationId = newOrganizationId();

        assertThat(load(organizationId)).isEqualTo(ModelPriceList.builder()
                .organizationId(organizationId)
                .version(0)
                .rows(List.of())
                .build());
    }

    @Test
    void replaceAllOnAnEmptyListSavesTheRowsAsVersionOne() {
        var organizationId = newOrganizationId();

        var result = replace(organizationId, TWO_ROWS, 0L);

        assertThat(result).usingRecursiveComparison(PRICES_BY_VALUE)
                .isEqualTo(result(1, true, emptyDiff().created(drafts(TWO_ROWS)).build()));
        assertLoaded(organizationId, 1, TWO_ROWS);
        var stored = storedRows(organizationId);
        assertThat(history(organizationId, 1))
                .usingRecursiveFieldByFieldElementComparator(PRICES_BY_VALUE)
                .containsExactlyInAnyOrderElementsOf(stored.stream()
                        .map(row -> HistoryRow.builder()
                                .rowId(row.id())
                                .action(ModelPriceHistoryAction.CREATED)
                                .afterRow(snapshot(row.price(), row.note()))
                                .createdBy(USER_NAME)
                                .build())
                        .toList());
    }

    @Test
    void replaceAllSavesNamesThatDifferOnlyByAnAccentAsTwoRows() {
        var organizationId = newOrganizationId();
        var rows = """
                [{"model": "modèle", "provider": "openai", "kind": "fixed", "input_price": "1.00"},
                 {"model": "modele", "provider": "openai", "kind": "fixed", "input_price": "2.00"}]
                """;

        var result = replace(organizationId, rows, null);

        assertThat(result).usingRecursiveComparison(PRICES_BY_VALUE)
                .isEqualTo(result(1, true, emptyDiff().created(drafts(rows)).build()));
        assertLoaded(organizationId, 1, rows);
    }

    @Test
    void replaceAllWithTheSameRowsKeepsTheVersion() {
        var organizationId = newOrganizationId();
        replace(organizationId, TWO_ROWS, null);
        var stored = storedRows(organizationId);

        var result = replace(organizationId, TWO_ROWS, null);

        assertThat(result).usingRecursiveComparison(PRICES_BY_VALUE)
                .ignoringCollectionOrder()
                .isEqualTo(result(1, false, emptyDiff().unchanged(stored).build()));
        assertThat(storedRows(organizationId)).isEqualTo(stored);
        assertThat(history(organizationId, 2)).isEmpty();
    }

    @Test
    void replaceAllWritesOneHistoryRowPerChangeUnderOneNewVersion() {
        var organizationId = newOrganizationId();
        replace(organizationId, """
                [{"model": "gpt-5-mini", "provider": "openai", "kind": "fixed", "input_price": "1.00"},
                 {"model": "gpt-4o", "provider": "openai", "kind": "fixed", "input_price": "2.00"},
                 {"model": "gpt-4.1", "provider": "openai", "kind": "fixed", "input_price": "3.00"}]
                """, null);
        var before = storedRows(organizationId);
        var after = """
                [{"model": "gpt-5-mini", "provider": "openai", "kind": "fixed", "input_price": "1.00"},
                 {"model": "gpt-4o", "provider": "openai", "kind": "fixed", "input_price": "2.50", "note": "Q4 rate"},
                 {"model": "o3", "provider": "openai", "kind": "fixed", "input_price": "4.00"}]
                """;
        var requested = drafts(after);

        var result = replace(organizationId, after, 1L, OTHER_USER_NAME);

        assertThat(result).usingRecursiveComparison(PRICES_BY_VALUE)
                .isEqualTo(result(2, true, ModelPriceDiff.builder()
                        .created(List.of(draft(requested, "o3")))
                        .updated(List.of(ModelPriceChange.builder()
                                .before(row(before, "gpt-4o"))
                                .after(draft(requested, "gpt-4o"))
                                .build()))
                        .deleted(List.of(row(before, "gpt-4.1")))
                        .unchanged(List.of(row(before, "gpt-5-mini")))
                        .build()));
        assertLoaded(organizationId, 2, after);
        var stored = storedRows(organizationId);
        var o3 = row(stored, "o3");
        assertThat(stored).usingRecursiveFieldByFieldElementComparator(STORED_ROWS)
                .containsExactlyInAnyOrder(
                        row(before, "gpt-5-mini"),
                        row(before, "gpt-4o").toBuilder()
                                .price(draft(requested, "gpt-4o").price())
                                .note("Q4 rate")
                                .lastUpdatedBy(OTHER_USER_NAME)
                                .build(),
                        o3.toBuilder()
                                .price(draft(requested, "o3").price())
                                .createdBy(OTHER_USER_NAME)
                                .lastUpdatedBy(OTHER_USER_NAME)
                                .build());
        assertThat(history(organizationId, 2))
                .usingRecursiveFieldByFieldElementComparator(PRICES_BY_VALUE)
                .containsExactlyInAnyOrder(
                        HistoryRow.builder()
                                .rowId(o3.id())
                                .action(ModelPriceHistoryAction.CREATED)
                                .afterRow(snapshot(draft(requested, "o3").price(), null))
                                .createdBy(OTHER_USER_NAME)
                                .build(),
                        HistoryRow.builder()
                                .rowId(row(before, "gpt-4o").id())
                                .action(ModelPriceHistoryAction.UPDATED)
                                .beforeRow(snapshot(row(before, "gpt-4o").price(), null))
                                .afterRow(snapshot(draft(requested, "gpt-4o").price(), "Q4 rate"))
                                .createdBy(OTHER_USER_NAME)
                                .build(),
                        HistoryRow.builder()
                                .rowId(row(before, "gpt-4.1").id())
                                .action(ModelPriceHistoryAction.DELETED)
                                .beforeRow(snapshot(row(before, "gpt-4.1").price(), null))
                                .createdBy(OTHER_USER_NAME)
                                .build());
    }

    @Test
    void concurrentReplaceAllsOfOneListRunOneAfterTheOther() throws Exception {
        var organizationId = newOrganizationId();
        replace(organizationId, TWO_ROWS, null);
        int saves = 4;
        var start = new CyclicBarrier(saves);

        try (var executor = Executors.newFixedThreadPool(saves)) {
            var results = IntStream.range(0, saves)
                    .mapToObj(index -> executor.submit(() -> {
                        start.await();
                        return replace(organizationId, """
                                [{"model": "o%d", "provider": "openai", "kind": "fixed", "input_price": "1.00"}]
                                """.formatted(index), null);
                    }))
                    .toList();
            for (var result : results) {
                assertThat(result.get(60, TimeUnit.SECONDS).saved()).isTrue();
            }
        }

        assertThat(load(organizationId).version()).isEqualTo(1 + saves);
    }

    @Test
    void replaceAllWithAStaleExpectedVersionIsAConflictAndSavesNothing() {
        var organizationId = newOrganizationId();
        replace(organizationId, TWO_ROWS, null);

        assertThatThrownBy(() -> replace(organizationId, """
                [{"model": "o3", "provider": "openai", "kind": "fixed", "input_price": "4.00"}]
                """, 0L))
                .isInstanceOfSatisfying(ClientErrorException.class,
                        conflict -> assertThat(conflict.getResponse().getStatus()).isEqualTo(409));
        assertLoaded(organizationId, 1, TWO_ROWS);
    }

    @Test
    void previewReplaceAllReturnsTheChangesWithoutWritingThem() {
        var organizationId = newOrganizationId();
        replace(organizationId, TWO_ROWS, null);
        var stored = storedRows(organizationId);
        var replacement = """
                [{"model": "o3", "provider": "openai", "kind": "fixed", "input_price": "4.00"}]
                """;

        var preview = jdbi.inTransaction(
                handle -> store.previewReplaceAll(handle, organizationId, drafts(replacement), 1L));

        assertThat(preview).usingRecursiveComparison(PRICES_BY_VALUE)
                .ignoringCollectionOrder()
                .isEqualTo(result(1, false, emptyDiff().created(drafts(replacement)).deleted(stored).build()));
        assertThat(storedRows(organizationId)).isEqualTo(stored);
        assertThat(history(organizationId, 2)).isEmpty();
    }

    @Test
    void replaceAllKeepsAPerTokenSizedPriceExactly() {
        var organizationId = newOrganizationId();
        var rows = """
                [{"model": "gpt-5-mini", "provider": "openai", "kind": "fixed", "input_price": "0.00000025"}]
                """;

        replace(organizationId, rows, null);

        assertLoaded(organizationId, 1, rows);
    }

    @Test
    void replaceAllOfOneOrganizationLeavesAnotherUntouched() {
        var first = newOrganizationId();
        var second = newOrganizationId();
        replace(second, TWO_ROWS, null);

        replace(first, "[]", null);
        replace(first, """
                [{"model": "o3", "provider": "openai", "kind": "fixed", "input_price": "4.00"}]
                """, null);

        assertLoaded(second, 1, TWO_ROWS);
    }
}
