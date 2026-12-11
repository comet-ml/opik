package com.comet.opik.api.modelprice;

import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Builder;
import lombok.NonNull;

@Builder(toBuilder = true)
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
@Schema(description = "What one of the organization's custom rates added on top of the token cost")
public record CustomModelPriceUnitLine(
        @NonNull String fieldKey,
        @NonNull String label,
        @NonNull String unit,
        @Schema(description = "USD per rate_per units") @NonNull String rate,
        long ratePer,
        @Schema(description = "The amount the usage carries under the key") long amount,
        @Schema(description = "amount × rate ÷ rate_per, in USD") @NonNull String cost) {
}
