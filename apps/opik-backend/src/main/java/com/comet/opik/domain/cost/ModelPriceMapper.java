package com.comet.opik.domain.cost;

import com.comet.opik.api.modelprice.CustomModelPriceAliasOf;
import com.comet.opik.api.modelprice.CustomModelPriceChange;
import com.comet.opik.api.modelprice.CustomModelPriceHistoryEntry;
import com.comet.opik.api.modelprice.CustomModelPriceHistoryPage;
import com.comet.opik.api.modelprice.CustomModelPriceList;
import com.comet.opik.api.modelprice.CustomModelPriceReplaceResult;
import com.comet.opik.api.modelprice.CustomModelPriceRow;
import lombok.NonNull;
import org.mapstruct.Mapper;
import org.mapstruct.factory.Mappers;

import javax.annotation.Nullable;

import java.math.BigDecimal;

@Mapper
public interface ModelPriceMapper {

    ModelPriceMapper INSTANCE = Mappers.getMapper(ModelPriceMapper.class);

    default CustomModelPriceList toList(@NonNull ModelPriceRows rows) {
        return CustomModelPriceList.builder()
                .version(rows.version())
                .rows(rows.rows().stream().map(this::toRow).toList())
                .build();
    }

    default CustomModelPriceHistoryPage toHistoryPage(@NonNull ModelPriceHistoryPage page) {
        return CustomModelPriceHistoryPage.builder()
                .page(page.page())
                .size(page.rows().size())
                .total(page.total())
                .content(page.rows().stream().map(this::toHistoryEntry).toList())
                .build();
    }

    default CustomModelPriceHistoryEntry toHistoryEntry(@NonNull ModelPriceHistoryRow row) {
        return CustomModelPriceHistoryEntry.builder()
                .listVersion(row.listVersion())
                .rowId(row.rowId())
                .action(row.action())
                .before(row.before() == null ? null : toRow(row.before()))
                .after(row.after() == null ? null : toRow(row.after()))
                .createdAt(row.createdAt())
                .createdBy(row.createdBy())
                .build();
    }

    default CustomModelPriceReplaceResult toReplaceResult(@NonNull ModelPriceReplaceResult result) {
        var diff = result.diff();
        return CustomModelPriceReplaceResult.builder()
                .version(result.version())
                .saved(result.saved())
                .created(diff.created().stream().map(this::toRow).toList())
                .updated(diff.updated().stream()
                        .map(change -> CustomModelPriceChange.builder()
                                .before(toRow(change.before()))
                                .after(toRow(change.after()))
                                .build())
                        .toList())
                .deleted(diff.deleted().stream().map(this::toRow).toList())
                .unchanged(diff.unchanged().size())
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
                .build();
    }

    // Strings, not JSON numbers: a DECIMAL(20,10) price can carry more digits than a JavaScript number keeps.
    private static @Nullable String plain(@Nullable BigDecimal value) {
        return value == null ? null : value.stripTrailingZeros().toPlainString();
    }
}
