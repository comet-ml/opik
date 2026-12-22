package com.comet.opik.domain.cost;

import lombok.Builder;
import lombok.NonNull;

import javax.annotation.Nullable;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * What replacing an organization's stored rows with a requested list changes. Rows are matched by the key spans look
 * them up by ({@link ModelPriceTable#rowModelName}) and the provider, so retyping a name updates its row.
 */
@Builder(toBuilder = true)
public record ModelPriceDiff(
        @NonNull List<ModelPriceDraft> created,
        @NonNull List<ModelPriceChange> updated,
        @NonNull List<ModelPriceRow> deleted,
        @NonNull List<ModelPriceRow> unchanged) {

    private record Key(String modelName, String provider) {
        static Key of(CustomModelPrice price) {
            // A row saved under a provider alias matches its draft, which the validator resolves to the provider it names
            return new Key(ModelPriceTable.rowModelName(price.modelName()),
                    ProviderRegistry.toLiteLlmName(price.provider()));
        }
    }

    static ModelPriceDiff of(@NonNull List<ModelPriceRow> stored, @NonNull List<ModelPriceDraft> requested) {
        Map<Key, List<ModelPriceRow>> storedByKey = byKey(stored);
        var created = new ArrayList<ModelPriceDraft>();
        var updated = new ArrayList<ModelPriceChange>();
        var unchanged = new ArrayList<ModelPriceRow>();
        for (ModelPriceDraft draft : requested) {
            ModelPriceRow existing = takeMatch(storedByKey, draft.price());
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
                .deleted(storedByKey.values().stream().flatMap(List::stream).toList())
                .unchanged(List.copyOf(unchanged))
                .build();
    }

    /**
     * The drafts with each omitted {@code custom_rates} filled from the stored row of the same model and provider: the
     * same match the diff makes, so a row saved under a new id or by an old client still keeps its rates. A rename is
     * a new key, so its rates must be sent again.
     */
    static List<ModelPriceDraft> keepOmittedRates(@NonNull List<ModelPriceRow> stored,
            @NonNull List<ModelPriceDraft> requested) {
        List<Optional<ModelPriceRow>> matches = matches(stored, requested);
        var complete = new ArrayList<ModelPriceDraft>();
        for (int index = 0; index < requested.size(); index++) {
            ModelPriceDraft draft = requested.get(index);
            if (!draft.customRatesOmitted()) {
                complete.add(draft);
                continue;
            }
            List<CustomRate> kept = draft.price().kind() != CustomModelPrice.Kind.FIXED
                    ? List.of()
                    : matches.get(index).map(existing -> existing.price().customRates()).orElse(List.of());
            complete.add(draft.toBuilder()
                    .price(draft.price().toBuilder().customRates(kept).build())
                    .customRatesOmitted(false)
                    .build());
        }
        return List.copyOf(complete);
    }

    /**
     * The stored row each requested draft will update, in request order, or empty for a draft that creates one. Every
     * draft takes its match as the diff does, so two drafts never claim the same stored row.
     */
    static List<Optional<ModelPriceRow>> matches(@NonNull List<ModelPriceRow> stored,
            @NonNull List<ModelPriceDraft> requested) {
        Map<Key, List<ModelPriceRow>> storedByKey = byKey(stored);
        var matches = new ArrayList<Optional<ModelPriceRow>>();
        for (ModelPriceDraft draft : requested) {
            matches.add(Optional.ofNullable(takeMatch(storedByKey, draft.price())));
        }
        return List.copyOf(matches);
    }

    // Rows saved before names were kept as typed hold a name already cut once, so two stored rows can share a key.
    private static Map<Key, List<ModelPriceRow>> byKey(List<ModelPriceRow> stored) {
        Map<Key, List<ModelPriceRow>> storedByKey = new LinkedHashMap<>();
        stored.forEach(row -> storedByKey.computeIfAbsent(Key.of(row.price()), unused -> new ArrayList<>()).add(row));
        return storedByKey;
    }

    // The row spelled exactly as requested wins, model then provider: renaming another row to that spelling would break
    // the unique key, and a row under a provider alias must not take the place of the row under the provider it names.
    private static @Nullable ModelPriceRow takeMatch(Map<Key, List<ModelPriceRow>> storedByKey,
            CustomModelPrice price) {
        List<ModelPriceRow> candidates = storedByKey.get(Key.of(price));
        if (candidates == null || candidates.isEmpty()) {
            return null;
        }
        ModelPriceRow match = candidates.stream()
                .min(Comparator.comparing((ModelPriceRow candidate) -> !candidate.price().modelName()
                        .equals(price.modelName()))
                        .thenComparing(candidate -> !candidate.price().provider().equalsIgnoreCase(price.provider())))
                .orElseThrow();
        candidates.remove(match);
        return match;
    }

    public boolean isEmpty() {
        return created.isEmpty() && updated.isEmpty() && deleted.isEmpty();
    }

    // Prices compare by value: MySQL hands back 1.0000000000 for a stored 1.00, which is no change.
    private static boolean sameContent(ModelPriceRow stored, ModelPriceDraft requested) {
        CustomModelPrice before = stored.price();
        CustomModelPrice after = requested.price();
        return before.modelName().equals(after.modelName())
                && before.kind() == after.kind()
                && samePrice(before.inputPerMillion(), after.inputPerMillion())
                && samePrice(before.outputPerMillion(), after.outputPerMillion())
                && samePrice(before.cacheReadPerMillion(), after.cacheReadPerMillion())
                && samePrice(before.cacheWritePerMillion(), after.cacheWritePerMillion())
                && Objects.equals(before.aliasModelName(), after.aliasModelName())
                && Objects.equals(before.aliasProvider(), after.aliasProvider())
                && Objects.equals(stored.note(), requested.note())
                && sameRates(before.customRates(), after.customRates());
    }

    // Both lists are sorted by key (CustomModelPrice sorts them).
    static boolean sameRates(@NonNull List<CustomRate> before, @NonNull List<CustomRate> after) {
        if (before.size() != after.size()) {
            return false;
        }
        for (int i = 0; i < before.size(); i++) {
            if (!before.get(i).fieldKey().equals(after.get(i).fieldKey())
                    || before.get(i).rate().compareTo(after.get(i).rate()) != 0) {
                return false;
            }
        }
        return true;
    }

    private static boolean samePrice(@Nullable BigDecimal left, @Nullable BigDecimal right) {
        return left == null ? right == null : right != null && left.compareTo(right) == 0;
    }
}
