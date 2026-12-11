package com.comet.opik.domain.cost;

import lombok.Builder;
import lombok.NonNull;

import java.math.BigDecimal;

@Builder(toBuilder = true)
public record UnitRate(@NonNull String fieldKey, @NonNull BigDecimal rate, long ratePer) {

    public UnitRate {
        if (fieldKey.isBlank()) {
            throw new IllegalArgumentException("A unit rate needs a usage key");
        }
        if (rate.signum() < 0) {
            throw new IllegalArgumentException("A unit rate can't be negative: '%s'".formatted(fieldKey));
        }
        if (ratePer < 1) {
            throw new IllegalArgumentException("A unit rate is quoted per one or more units: '%s'".formatted(fieldKey));
        }
    }
}
