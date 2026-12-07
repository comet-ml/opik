package com.comet.opik.domain.cost;

import lombok.Builder;
import lombok.NonNull;

/** A saved field whose definition a replace changes: what was stored and what replaces it. */
@Builder(toBuilder = true)
public record PricedFieldChange(@NonNull ModelPriceFieldRow before, @NonNull ModelPriceField after) {
}
