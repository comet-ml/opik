package com.comet.opik.domain.cost;

import lombok.Builder;
import lombok.NonNull;

@Builder(toBuilder = true)
public record ModelPriceChange(@NonNull ModelPriceRow before, @NonNull ModelPriceDraft after) {
}
