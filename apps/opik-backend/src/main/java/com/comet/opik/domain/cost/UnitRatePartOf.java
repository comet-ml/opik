package com.comet.opik.domain.cost;

import com.comet.opik.infrastructure.db.HasValue;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;

import java.util.Arrays;
import java.util.Optional;

/** Which token count a {@link UnitRate}'s amount is already inside, if any. */
@Getter
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
public enum UnitRatePartOf implements HasValue {
    /** Billed on top of the tokens. */
    NONE("none"),
    /** Counted inside the input tokens: a carve-out from the input charge. */
    INPUT("input"),
    /** Counted inside the output tokens: a carve-out from the output charge. */
    OUTPUT("output");

    private final String value;

    public static Optional<UnitRatePartOf> fromValue(@NonNull String value) {
        return Arrays.stream(values()).filter(partOf -> partOf.value.equals(value)).findFirst();
    }
}
