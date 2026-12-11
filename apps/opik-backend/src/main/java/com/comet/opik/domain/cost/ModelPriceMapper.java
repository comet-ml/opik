package com.comet.opik.domain.cost;

import com.comet.opik.api.modelprice.CustomModelPriceAliasOf;
import com.comet.opik.api.modelprice.CustomModelPriceChange;
import com.comet.opik.api.modelprice.CustomModelPriceField;
import com.comet.opik.api.modelprice.CustomModelPriceFieldChange;
import com.comet.opik.api.modelprice.CustomModelPriceHistoryEntry;
import com.comet.opik.api.modelprice.CustomModelPriceHistoryPage;
import com.comet.opik.api.modelprice.CustomModelPriceList;
import com.comet.opik.api.modelprice.CustomModelPriceRate;
import com.comet.opik.api.modelprice.CustomModelPriceReplaceResult;
import com.comet.opik.api.modelprice.CustomModelPriceRow;
import lombok.NonNull;
import org.mapstruct.Mapper;
import org.mapstruct.factory.Mappers;

import javax.annotation.Nullable;

import java.math.BigDecimal;
import java.util.List;
import java.util.function.UnaryOperator;

@Mapper
public interface ModelPriceMapper {

    ModelPriceMapper INSTANCE = Mappers.getMapper(ModelPriceMapper.class);

    /** Custom rates off, the list leaves out fields and every row's rates: they stay stored but price nothing. */
    default CustomModelPriceList toList(@NonNull ModelPriceRows rows, boolean customRatesEnabled) {
        if (!customRatesEnabled) {
            return CustomModelPriceList.builder()
                    .version(rows.version())
                    .rows(rows.rows().stream().map(row -> toRow(row).toBuilder().customRates(null).build()).toList())
                    .build();
        }
        return CustomModelPriceList.builder()
                .version(rows.version())
                .rows(rows.rows().stream().map(this::toRow).toList())
                .fields(rows.fields().stream().map(this::toField).toList())
                .builtInFields(builtInFields())
                .customRatesEnabled(true)
                .build();
    }

    default List<CustomModelPriceField> builtInFields() {
        return ModelPriceField.BUILT_INS.stream()
                .map(builtIn -> CustomModelPriceField.builder()
                        .fieldKey(builtIn.fieldKey())
                        .label(builtIn.label())
                        .category(builtIn.category())
                        .unit(builtIn.unit())
                        .ratePer(builtIn.ratePer())
                        .partOf(partOf(UnitRatePartOf.NONE))
                        .builtIn(true)
                        .build())
                .toList();
    }

    default CustomModelPriceField toField(@NonNull ModelPriceFieldRow row) {
        return toField(row.field()).toBuilder()
                .id(row.id())
                .createdAt(row.createdAt())
                .createdBy(row.createdBy())
                .lastUpdatedAt(row.lastUpdatedAt())
                .lastUpdatedBy(row.lastUpdatedBy())
                .build();
    }

    default CustomModelPriceField toField(@NonNull ModelPriceField field) {
        return CustomModelPriceField.builder()
                .fieldKey(field.fieldKey())
                .label(field.label())
                .category(field.category())
                .unit(field.unit())
                .ratePer(field.ratePer())
                .partOf(partOf(field.partOf()))
                .note(field.note())
                .build();
    }

    default CustomModelPriceHistoryPage toHistoryPage(@NonNull ModelPriceHistoryPage page,
            boolean customRatesEnabled) {
        return CustomModelPriceHistoryPage.builder()
                .page(page.page())
                .size(page.rows().size())
                .total(page.total())
                .content(page.rows().stream().map(row -> toHistoryEntry(row, customRatesEnabled)).toList())
                .build();
    }

    /**
     * Custom rates off, an entry leaves out rates and fields, as {@link #toList} does. A field entry keeps its entity,
     * so it still reads as a change to a field.
     */
    default CustomModelPriceHistoryEntry toHistoryEntry(@NonNull ModelPriceHistoryRow row,
            boolean customRatesEnabled) {
        UnaryOperator<CustomModelPriceRow> shown = shownRow(customRatesEnabled);
        return CustomModelPriceHistoryEntry.builder()
                .listVersion(row.listVersion())
                .rowId(row.rowId())
                .action(row.action())
                .entity(row.entity())
                .before(row.before() == null ? null : shown.apply(toRow(row.before())))
                .after(row.after() == null ? null : shown.apply(toRow(row.after())))
                .beforeField(customRatesEnabled && row.beforeField() != null ? toField(row.beforeField()) : null)
                .afterField(customRatesEnabled && row.afterField() != null ? toField(row.afterField()) : null)
                .createdAt(row.createdAt())
                .createdBy(row.createdBy())
                .build();
    }

    /** Custom rates off, the rows leave out their rates, as {@link #toList} does. */
    default CustomModelPriceReplaceResult toReplaceResult(@NonNull ModelPriceReplaceResult result,
            boolean customRatesEnabled) {
        var diff = result.diff();
        var fieldDiff = result.fieldDiff();
        boolean fieldsChanged = !fieldDiff.isEmpty();
        UnaryOperator<CustomModelPriceRow> shown = shownRow(customRatesEnabled);
        return CustomModelPriceReplaceResult.builder()
                .version(result.version())
                .saved(result.saved())
                .created(diff.created().stream().map(this::toRow).map(shown).toList())
                .updated(diff.updated().stream()
                        .map(change -> CustomModelPriceChange.builder()
                                .before(shown.apply(toRow(change.before())))
                                .after(shown.apply(toRow(change.after())))
                                .build())
                        .toList())
                .deleted(diff.deleted().stream().map(this::toRow).map(shown).toList())
                .unchanged(diff.unchanged().size())
                .fieldsCreated(fieldsChanged ? fieldDiff.created().stream().map(this::toField).toList() : null)
                .fieldsUpdated(fieldsChanged
                        ? fieldDiff.updated().stream()
                                .map(change -> CustomModelPriceFieldChange.builder()
                                        .before(toField(change.before()))
                                        .after(toField(change.after()))
                                        .build())
                                .toList()
                        : null)
                .fieldsDeleted(fieldsChanged ? fieldDiff.deleted().stream().map(this::toField).toList() : null)
                .warnings(result.warnings())
                .build();
    }

    default CustomModelPriceRow toRow(@NonNull ModelPriceRow row) {
        return toRow(row.price()).toBuilder()
                .id(row.id())
                .note(row.note())
                .createdAt(row.createdAt())
                .createdBy(row.createdBy())
                .lastUpdatedAt(row.lastUpdatedAt())
                .lastUpdatedBy(row.lastUpdatedBy())
                .build();
    }

    default CustomModelPriceRow toRow(@NonNull ModelPriceDraft draft) {
        return toRow(draft.price()).toBuilder().note(draft.note()).build();
    }

    default CustomModelPriceRow toRow(@NonNull CustomModelPrice price) {
        return CustomModelPriceRow.builder()
                .model(price.modelName())
                .provider(price.provider())
                .kind(price.kind())
                .inputPrice(plain(price.inputPerMillion()))
                .outputPrice(plain(price.outputPerMillion()))
                .cacheReadPrice(plain(price.cacheReadPerMillion()))
                .cacheWritePrice(plain(price.cacheWritePerMillion()))
                .aliasOf(price.kind() == CustomModelPrice.Kind.ALIAS
                        ? CustomModelPriceAliasOf.builder()
                                .model(price.aliasModelName())
                                .provider(price.aliasProvider())
                                .build()
                        : null)
                // Absent rather than empty for a row without rates, so the rows of an organization that never used
                // custom rates read as they did before them. Either way, sending the row back keeps its rates.
                .customRates(price.hasCustomRates()
                        ? price.customRates().stream()
                                .map(rate -> CustomModelPriceRate.builder()
                                        .fieldKey(rate.fieldKey())
                                        .rate(plain(rate.rate()))
                                        .build())
                                .toList()
                        : null)
                .build();
    }

    private static UnaryOperator<CustomModelPriceRow> shownRow(boolean customRatesEnabled) {
        return customRatesEnabled ? UnaryOperator.identity() : row -> row.toBuilder().customRates(null).build();
    }

    private static String partOf(UnitRatePartOf partOf) {
        return partOf.getValue();
    }

    // Strings, not JSON numbers: a DECIMAL(20,10) price can carry more digits than a JavaScript number keeps.
    private static @Nullable String plain(@Nullable BigDecimal value) {
        return value == null ? null : value.stripTrailingZeros().toPlainString();
    }
}
