package com.comet.opik.domain.cost;

import lombok.Builder;
import lombok.NonNull;

import java.math.BigDecimal;

@Builder(toBuilder = true)
public record UnitCharge(@NonNull UnitRate rate, long amount, @NonNull BigDecimal cost) {
}
