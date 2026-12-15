package com.comet.opik.domain.cost;

import com.comet.opik.infrastructure.db.HasValue;
import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

import java.util.Arrays;

/** What one count of a priced field's usage key means. */
@Getter
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
public enum PricedFieldUnit implements HasValue {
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
    public static PricedFieldUnit fromString(String value) {
        return Arrays.stream(values())
                .filter(unit -> unit.value.equals(value))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Unknown field unit '%s'".formatted(value)));
    }
}
