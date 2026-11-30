package com.comet.opik.domain.cost;

import lombok.Builder;
import lombok.NonNull;

import javax.annotation.Nullable;

import java.time.Instant;
import java.util.UUID;

@Builder(toBuilder = true)
public record ModelPriceHistoryRow(long listVersion, @NonNull UUID rowId, @NonNull ModelPriceHistoryAction action,
        @Nullable ModelPriceDraft before, @Nullable ModelPriceDraft after, @NonNull Instant createdAt,
        @NonNull String createdBy) {
}
