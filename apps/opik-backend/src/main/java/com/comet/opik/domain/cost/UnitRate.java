package com.comet.opik.domain.cost;

import lombok.Builder;
import lombok.NonNull;

import java.math.BigDecimal;

/**
 * A custom rate on a price: {@code rate} per {@code ratePer} units of the usage key {@code fieldKey}, such as $0.10
 * per 1 {@code video_duration_seconds} or $10 per 1,000 {@code web_search_requests}.
 * <p>
 * A rate {@link PartOf#INPUT counted inside input} or {@link PartOf#OUTPUT output} tokens is a carve-out: that many
 * tokens come out of the text charge and bill at this rate instead (see {@link SpanCostCalculator#unitCharges}).
 */
@Builder(toBuilder = true)
public record UnitRate(@NonNull String fieldKey, @NonNull BigDecimal rate, long ratePer, @NonNull PartOf partOf) {

    public enum PartOf {
        NONE,
        INPUT,
        OUTPUT
    }

    public UnitRate {
        if (fieldKey.isBlank()) {
            throw new IllegalArgumentException("A unit rate needs a usage key");
        }
        if (rate.signum() < 0) {
            throw new IllegalArgumentException("A unit rate can't be negative: " + fieldKey);
        }
        if (ratePer < 1) {
            throw new IllegalArgumentException("A unit rate is quoted per one or more units: " + fieldKey);
        }
    }
}
