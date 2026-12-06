package com.comet.opik.domain.cost;

import lombok.Builder;
import lombok.NonNull;

import java.math.BigDecimal;

/**
 * What one {@link UnitRate} added to a span's cost.
 *
 * @param rate       the rate that applied
 * @param amount     the amount the span's usage carries under the rate's key
 * @param billed     the amount billed at the rate: the whole amount, or for a carve-out at most what was left of the
 *                   side it is counted inside
 * @param carved     the tokens taken out of the text charge, 0 unless the rate is a carve-out
 * @param capped     true when a carve-out asked for more tokens than were left on its side
 * @param cost       {@code billed × rate ÷ ratePer}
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

    /** The net change to the span's cost: the charge, less what its carved tokens had cost as text. */
    public BigDecimal netCost() {
        return cost.subtract(textCredit);
    }
}
