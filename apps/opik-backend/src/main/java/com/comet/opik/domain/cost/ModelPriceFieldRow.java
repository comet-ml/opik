package com.comet.opik.domain.cost;

import lombok.Builder;
import lombok.NonNull;

import java.time.Instant;
import java.util.UUID;

@Builder(toBuilder = true)
public record ModelPriceFieldRow(
        @NonNull UUID id,
        @NonNull ModelPriceField field,
        @NonNull Instant createdAt,
        @NonNull String createdBy,
        @NonNull Instant lastUpdatedAt,
        @NonNull String lastUpdatedBy) {
}
