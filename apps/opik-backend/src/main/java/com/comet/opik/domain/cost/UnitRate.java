package com.comet.opik.domain.cost;

import lombok.Builder;
import lombok.NonNull;

import java.math.BigDecimal;

/**
 * A rate counted inside input or output tokens is a carve-out: that many tokens come out of the text charge and bill at
 * this rate instead (see {@link SpanCostCalculator#unitCharges}).
 */
@Builder(toBuilder = true)
public record UnitRate(@NonNull String fieldKey, @NonNull BigDecimal rate, long ratePer,
        @NonNull UnitRatePartOf partOf) {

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
