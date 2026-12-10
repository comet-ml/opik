package com.comet.opik.api.modelprice;

import com.comet.opik.domain.cost.ModelPriceHistoryAction;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Builder;
import lombok.NonNull;

import javax.annotation.Nullable;

import java.time.Instant;
import java.util.UUID;

@Builder(toBuilder = true)
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record CustomModelPriceHistoryEntry(
        @Schema(description = "The list version this change produced") long listVersion,
        @NonNull UUID rowId,
        @NonNull ModelPriceHistoryAction action,
        @Schema(description = "The row before the change, in the shape the list returns; absent for a created row") @Nullable CustomModelPriceRow before,
        @Schema(description = "The row after the change, in the shape the list returns; absent for a deleted row") @Nullable CustomModelPriceRow after,
        @NonNull Instant createdAt,
        @NonNull String createdBy) {
}
