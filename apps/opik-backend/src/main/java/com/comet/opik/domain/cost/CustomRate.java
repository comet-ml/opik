package com.comet.opik.domain.cost;

import lombok.Builder;
import lombok.NonNull;

import java.math.BigDecimal;

/**
 * A rate a price row sets for one priced field: {@code rate} USD per the field's {@code rate_per} units of its usage
 * key. On a built-in key ({@link ModelPriceField#BUILT_IN_KEYS}) it replaces the built-in rate for that slice instead.
 */
@Builder(toBuilder = true)
public record CustomRate(@NonNull String fieldKey, @NonNull BigDecimal rate) {
}
