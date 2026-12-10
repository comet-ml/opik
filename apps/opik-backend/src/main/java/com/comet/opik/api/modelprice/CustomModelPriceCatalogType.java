package com.comet.opik.api.modelprice;

import com.comet.opik.infrastructure.db.HasValue;
import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

import java.util.Arrays;

@Getter
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
public enum CustomModelPriceCatalogType implements HasValue {
    DEFAULT("default"),
    OVERRIDE("override"),
    CUSTOM("custom"),
    ALIAS("alias");

    @JsonValue
    private final String value;

    @JsonCreator
    public static CustomModelPriceCatalogType fromString(String value) {
        return Arrays.stream(values())
                .filter(type -> type.value.equals(value))
                .findFirst()
                .orElseThrow(
                        () -> new IllegalArgumentException("Unknown model price catalog type '%s'".formatted(value)));
    }
}
