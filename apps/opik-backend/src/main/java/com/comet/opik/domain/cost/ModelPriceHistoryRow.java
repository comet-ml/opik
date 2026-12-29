package com.comet.opik.domain.cost;

import lombok.Builder;
import lombok.NonNull;

import javax.annotation.Nullable;

import java.time.Instant;
import java.util.UUID;

/** A price entry carries {@code before} and {@code after}; a field entry {@code beforeField} and {@code afterField}. */
@Builder(toBuilder = true)
public record ModelPriceHistoryRow(long listVersion, @NonNull UUID rowId, @NonNull ModelPriceHistoryAction action,
        @NonNull ModelPriceHistoryEntity entity, @Nullable ModelPriceDraft before, @Nullable ModelPriceDraft after,
        @Nullable ModelPriceField beforeField, @Nullable ModelPriceField afterField, @NonNull Instant createdAt,
        @NonNull String createdBy) {
}
