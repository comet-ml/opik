package com.comet.opik.domain.cost;

import com.comet.opik.infrastructure.db.HasValue;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;

import java.util.Arrays;
import java.util.Optional;

@Getter
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
public enum UnitRatePartOf implements HasValue {
    NONE("none"),
    INPUT("input"),
    OUTPUT("output");

    private final String value;

    public static Optional<UnitRatePartOf> fromValue(@NonNull String value) {
        return Arrays.stream(values()).filter(partOf -> partOf.value.equals(value)).findFirst();
    }
}
