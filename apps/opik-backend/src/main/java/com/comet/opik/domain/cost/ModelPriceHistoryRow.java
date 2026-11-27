package com.comet.opik.domain.cost;

import lombok.NonNull;

import javax.annotation.Nullable;

import java.time.Instant;

// Public only because JDBI's constructor mapper can't call the constructor of a class that isn't.
public record ModelPriceHistoryRow(long listVersion, @NonNull String rowId, @NonNull ModelPriceHistoryAction action,
        @Nullable String beforeRow, @Nullable String afterRow, @NonNull Instant createdAt, @NonNull String createdBy) {
}
