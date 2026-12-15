package com.comet.opik.api.modelprice;

import lombok.Builder;
import lombok.NonNull;

@Builder(toBuilder = true)
public record CustomModelPriceChange(@NonNull CustomModelPriceRow before, @NonNull CustomModelPriceRow after) {
}
