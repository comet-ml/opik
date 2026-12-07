package com.comet.opik.domain.cost;

import lombok.Builder;
import lombok.NonNull;

import java.math.BigDecimal;

/**
 * @param billed     for a carve-out, at most what was left of the side it is counted inside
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
