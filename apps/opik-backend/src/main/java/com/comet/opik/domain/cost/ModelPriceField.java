package com.comet.opik.domain.cost;

import com.comet.opik.infrastructure.db.HasValue;
import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;
import lombok.AccessLevel;
import lombok.Builder;
import lombok.Getter;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;

import javax.annotation.Nullable;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;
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
        @NonNull Category category,
        @NonNull Unit unit,
        long ratePer,
        @NonNull UnitRate.PartOf partOf,
        @Nullable String note) {

    /**
     * Keys the engine already prices for built-in models. A row can rate them without defining a field, and that rate
     * replaces the built-in one; a field can't use them, or their amounts would bill twice.
     */
    public static final List<BuiltIn> BUILT_INS = List.of(
            new BuiltIn("audio_input_tokens", "Audio input tokens", Category.AUDIO, Unit.TOKEN, 1_000_000L),
            new BuiltIn("audio_output_tokens", "Audio output tokens", Category.AUDIO, Unit.TOKEN, 1_000_000L),
            new BuiltIn("reasoning_tokens", "Reasoning tokens", Category.OTHER, Unit.TOKEN, 1_000_000L),
            new BuiltIn("video_duration_seconds", "Video seconds", Category.VIDEO, Unit.SECOND, 1L),
            new BuiltIn("input_characters", "Input characters", Category.AUDIO, Unit.CHARACTER, 1_000_000L));

    public static final Map<String, BuiltIn> BUILT_IN_KEYS = BUILT_INS.stream()
            .collect(Collectors.toUnmodifiableMap(BuiltIn::fieldKey, builtIn -> builtIn));

    public ModelPriceField {
        if (ratePer < 1) {
            throw new IllegalArgumentException("A field's rates are quoted per one or more units: " + fieldKey);
        }
    }

    public static Optional<BuiltIn> builtIn(@NonNull String fieldKey) {
        return Optional.ofNullable(BUILT_IN_KEYS.get(fieldKey));
    }

    /** The unit rate this field gives a row's {@code rate}. */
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
        return partOf.name().toLowerCase(Locale.ROOT);
    }

    public static UnitRate.PartOf partOfFromString(@NonNull String value) {
        return Arrays.stream(UnitRate.PartOf.values())
                .filter(partOf -> partOf.name().toLowerCase(Locale.ROOT).equals(value))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Unknown part_of '%s'".formatted(value)));
    }

    public record BuiltIn(@NonNull String fieldKey, @NonNull String label, @NonNull Category category,
            @NonNull Unit unit, long ratePer) {
    }

    @Getter
    @RequiredArgsConstructor(access = AccessLevel.PRIVATE)
    public enum Category implements HasValue {
        AUDIO("audio"),
        VIDEO("video"),
        IMAGE("image"),
        REQUEST("request"),
        OTHER("other");

        @JsonValue
        private final String value;

        @JsonCreator
        public static Category fromString(String value) {
            return Arrays.stream(values())
                    .filter(category -> category.value.equals(value))
                    .findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("Unknown field category '%s'".formatted(value)));
        }
    }

    @Getter
    @RequiredArgsConstructor(access = AccessLevel.PRIVATE)
    public enum Unit implements HasValue {
        SECOND("second"),
        MILLISECOND("millisecond"),
        MINUTE("minute"),
        CHARACTER("character"),
        IMAGE("image"),
        FRAME("frame"),
        REQUEST("request"),
        TOKEN("token"),
        UNIT("unit");

        @JsonValue
        private final String value;

        @JsonCreator
        public static Unit fromString(String value) {
            return Arrays.stream(values())
                    .filter(unit -> unit.value.equals(value))
                    .findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("Unknown field unit '%s'".formatted(value)));
        }
    }
}
