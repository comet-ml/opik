package com.comet.opik.domain.cost;

import lombok.Builder;
import lombok.NonNull;

import javax.annotation.Nullable;

// When several names share a price key, this is the one whose price the key settled on.
@Builder(toBuilder = true)
record BuiltInModelPrice(
        @NonNull String modelName,
        @NonNull String provider,
        @Nullable String mode,
        @NonNull ModelPrice price) {
}
