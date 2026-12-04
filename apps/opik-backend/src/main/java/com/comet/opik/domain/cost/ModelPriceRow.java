package com.comet.opik.domain.cost;

import lombok.Builder;
import lombok.NonNull;

import javax.annotation.Nullable;

import java.time.Instant;
import java.util.UUID;

@Builder(toBuilder = true)
public record ModelPriceRow(
        @NonNull UUID id,
        @NonNull CustomModelPrice price,
        @Nullable String note,
        @NonNull Instant createdAt,
        @NonNull String createdBy,
        @NonNull Instant lastUpdatedAt,
        @NonNull String lastUpdatedBy) {
}
