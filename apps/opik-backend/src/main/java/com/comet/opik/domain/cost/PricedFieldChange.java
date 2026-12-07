package com.comet.opik.domain.cost;

import lombok.Builder;
import lombok.NonNull;

@Builder(toBuilder = true)
public record PricedFieldChange(@NonNull ModelPriceFieldRow before, @NonNull ModelPriceField after) {
}
