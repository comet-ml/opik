package com.comet.opik.domain.cost;

import lombok.Builder;
import lombok.NonNull;

import javax.annotation.Nullable;

/**
 * The built-in price filed under one key of {@link ModelPriceTable}, with the model name its price file spells it with
 * and the mode it lists. When several names share the key, it's the one whose price the key settled on.
 */
@Builder(toBuilder = true)
record BuiltInModelPrice(
        @NonNull String modelName,
        @NonNull String provider,
        @Nullable String mode,
        @NonNull ModelPrice price) {
}
