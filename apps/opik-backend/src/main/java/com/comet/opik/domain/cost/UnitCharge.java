package com.comet.opik.domain.cost;

import lombok.Builder;
import lombok.NonNull;

import java.math.BigDecimal;

/**
 * @param billed     the amount, less the part of a carve-out its side's cache, audio or reasoning buckets already bill
 * @param textCredit what the carved tokens had cost at the text rate, taken off the span's token cost
 */
@Builder(toBuilder = true)
public record UnitCharge(
        @NonNull UnitRate rate,
        long amount,
        long billed,
        long carved,
        boolean capped,
        @NonNull BigDecimal cost,
        @NonNull BigDecimal textCredit) {

    public BigDecimal netCost() {
        return cost.subtract(textCredit);
    }
}
