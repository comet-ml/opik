package com.comet.opik.domain.cost;

import lombok.Builder;
import lombok.NonNull;

import java.math.BigDecimal;

/**
 * @param billed the part of the amount the calculator billed: less only when it clamps a reasoning count to the
 *               completion
 */
@Builder(toBuilder = true)
public record UnitCharge(@NonNull UnitRate rate, long amount, long billed, @NonNull BigDecimal cost) {
}
