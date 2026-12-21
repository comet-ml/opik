package com.comet.opik.domain.cost;

import com.comet.opik.infrastructure.db.HasValue;
import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

import java.util.Arrays;

/** What a history entry changed: a price row, or a priced field. Entries from before fields existed are prices. */
@Getter
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
public enum ModelPriceHistoryEntity implements HasValue {
    PRICE("price"),
    FIELD("field");

    @JsonValue
    private final String value;

    @JsonCreator
    public static ModelPriceHistoryEntity fromString(String value) {
        return Arrays.stream(values())
                .filter(entity -> entity.value.equals(value))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Unknown model price history entity '%s'"
                        .formatted(value)));
    }
}
