package com.comet.opik.domain.cost;

import com.comet.opik.infrastructure.db.HasValue;
import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

import java.util.Arrays;

/** What kind of usage a priced field counts, for grouping in the Cost center. */
@Getter
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
public enum PricedFieldCategory implements HasValue {
    AUDIO("audio"),
    VIDEO("video"),
    IMAGE("image"),
    REQUEST("request"),
    OTHER("other");

    @JsonValue
    private final String value;

    @JsonCreator
    public static PricedFieldCategory fromString(String value) {
        return Arrays.stream(values())
                .filter(category -> category.value.equals(value))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Unknown field category '%s'".formatted(value)));
    }
}
