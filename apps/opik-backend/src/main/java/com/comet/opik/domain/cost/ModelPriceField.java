package com.comet.opik.domain.cost;

import lombok.Builder;
import lombok.NonNull;

import javax.annotation.Nullable;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * An organization's priced field: which usage key a span's amount is read from, what one count of it means, and how
 * its rates are quoted. A price row then sets a {@link CustomRate} for it. Plain data, as it's cached with the list.
 */
@Builder(toBuilder = true)
public record ModelPriceField(
        @NonNull String fieldKey,
        @NonNull String label,
        @NonNull PricedFieldCategory category,
        @NonNull PricedFieldUnit unit,
        long ratePer,
        @NonNull UnitRatePartOf partOf,
        @Nullable String note) {

    /**
     * Keys the engine already prices for built-in models. A row can rate them without defining a field, and that rate
     * replaces the built-in one; a field can't use them, or their amounts would bill twice.
     */
    public static final List<BuiltInPricedField> BUILT_INS = List.of(
            new BuiltInPricedField(BuiltInPricedField.AUDIO_INPUT_TOKENS, "Audio input tokens",
                    PricedFieldCategory.AUDIO,
                    PricedFieldUnit.TOKEN, 1_000_000L),
            new BuiltInPricedField(BuiltInPricedField.AUDIO_OUTPUT_TOKENS, "Audio output tokens",
                    PricedFieldCategory.AUDIO,
                    PricedFieldUnit.TOKEN, 1_000_000L),
            new BuiltInPricedField(BuiltInPricedField.REASONING_TOKENS, "Reasoning tokens", PricedFieldCategory.OTHER,
                    PricedFieldUnit.TOKEN, 1_000_000L),
            new BuiltInPricedField(BuiltInPricedField.VIDEO_DURATION_SECONDS, "Video seconds",
                    PricedFieldCategory.VIDEO,
                    PricedFieldUnit.SECOND, 1L),
            new BuiltInPricedField(BuiltInPricedField.INPUT_CHARACTERS, "Input characters", PricedFieldCategory.AUDIO,
                    PricedFieldUnit.CHARACTER, 1_000_000L));

    public static final Map<String, BuiltInPricedField> BUILT_IN_KEYS = BUILT_INS.stream()
            .collect(Collectors.toUnmodifiableMap(BuiltInPricedField::fieldKey, builtIn -> builtIn));

    public ModelPriceField {
        if (ratePer < 1) {
            throw new IllegalArgumentException(
                    "A field's rates are quoted per one or more units: '%s'".formatted(fieldKey));
        }
    }

    public static Optional<BuiltInPricedField> builtIn(@NonNull String fieldKey) {
        return Optional.ofNullable(BUILT_IN_KEYS.get(fieldKey));
    }

    /** True for a built-in key whose rate splits its tokens out of the input or output, like audio or reasoning. */
    public static boolean splitsTokens(@NonNull String fieldKey) {
        return builtIn(fieldKey).filter(BuiltInPricedField::splitsTokens).isPresent();
    }

    UnitRate unitRate(@NonNull CustomRate rate) {
        return UnitRate.builder().fieldKey(fieldKey).rate(rate.rate()).ratePer(ratePer).partOf(partOf).build();
    }

    // For JDBI's @BindMethods, which binds by method name.
    public String categoryValue() {
        return category.getValue();
    }

    public String unitValue() {
        return unit.getValue();
    }

    public String partOfValue() {
        return partOf.getValue();
    }

    public static UnitRatePartOf partOfFromString(@NonNull String value) {
        return UnitRatePartOf.fromValue(value)
                .orElseThrow(() -> new IllegalArgumentException("Unknown part_of '%s'".formatted(value)));
    }
}
