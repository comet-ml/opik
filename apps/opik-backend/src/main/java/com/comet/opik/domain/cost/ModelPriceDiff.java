package com.comet.opik.domain.cost;

import lombok.Builder;
import lombok.NonNull;

import javax.annotation.Nullable;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/** What replacing an organization's stored rows with a requested list changes, matched by model and provider. */
@Builder(toBuilder = true)
public record ModelPriceDiff(
        @NonNull List<ModelPriceDraft> created,
        @NonNull List<ModelPriceChange> updated,
        @NonNull List<ModelPriceRow> deleted,
        @NonNull List<ModelPriceRow> unchanged) {

    private record Key(String modelName, String provider) {
        static Key of(CustomModelPrice price) {
            return new Key(price.modelName().toLowerCase(Locale.ROOT), price.provider().toLowerCase(Locale.ROOT));
        }
    }

    static ModelPriceDiff of(@NonNull List<ModelPriceRow> stored, @NonNull List<ModelPriceDraft> requested) {
        Map<Key, ModelPriceRow> storedByKey = new LinkedHashMap<>();
        stored.forEach(row -> storedByKey.put(Key.of(row.price()), row));
        var created = new ArrayList<ModelPriceDraft>();
        var updated = new ArrayList<ModelPriceChange>();
        var unchanged = new ArrayList<ModelPriceRow>();
        for (ModelPriceDraft draft : requested) {
            ModelPriceRow existing = storedByKey.remove(Key.of(draft.price()));
            if (existing == null) {
                created.add(draft);
            } else if (sameContent(existing, draft)) {
                unchanged.add(existing);
            } else {
                updated.add(ModelPriceChange.builder().before(existing).after(draft).build());
            }
        }
        return ModelPriceDiff.builder()
                .created(List.copyOf(created))
                .updated(List.copyOf(updated))
                .deleted(List.copyOf(storedByKey.values()))
                .unchanged(List.copyOf(unchanged))
                .build();
    }

    public boolean isEmpty() {
        return created.isEmpty() && updated.isEmpty() && deleted.isEmpty();
    }

    // Prices compare by value: MySQL hands back 1.0000000000 for a stored 1.00, which is no change.
    private static boolean sameContent(ModelPriceRow stored, ModelPriceDraft requested) {
        CustomModelPrice before = stored.price();
        CustomModelPrice after = requested.price();
        return before.kind() == after.kind()
                && samePrice(before.inputPerMillion(), after.inputPerMillion())
                && samePrice(before.outputPerMillion(), after.outputPerMillion())
                && samePrice(before.cacheReadPerMillion(), after.cacheReadPerMillion())
                && samePrice(before.cacheWritePerMillion(), after.cacheWritePerMillion())
                && Objects.equals(before.aliasModelName(), after.aliasModelName())
                && Objects.equals(before.aliasProvider(), after.aliasProvider())
                && Objects.equals(stored.note(), requested.note());
    }

    private static boolean samePrice(@Nullable BigDecimal left, @Nullable BigDecimal right) {
        return left == null ? right == null : right != null && left.compareTo(right) == 0;
    }
}
