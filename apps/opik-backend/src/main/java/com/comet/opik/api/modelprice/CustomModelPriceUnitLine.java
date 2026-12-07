package com.comet.opik.api.modelprice;

import com.comet.opik.domain.cost.CostSource;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Builder;
import lombok.NonNull;

@Builder(toBuilder = true)
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
@Schema(description = "What one rate on its own added to the cost: a custom rate, or a built-in audio or reasoning slice")
public record CustomModelPriceUnitLine(
        @NonNull String fieldKey,
        @NonNull String label,
        @NonNull String unit,
        @Schema(description = "USD per rate_per units") @NonNull String rate,
        long ratePer,
        @NonNull String partOf,
        @Schema(description = "The amount the usage carries under the key") long amount,
        @Schema(description = "The amount billed at the rate; less than amount when a carve-out is capped") long billed,
        @Schema(description = "billed × rate ÷ rate_per, in USD") @NonNull String cost,
        @Schema(description = "What the carved tokens had cost as text, taken off the token cost, in USD") @NonNull String textCredit,
        @Schema(description = "True when a carve-out asked for more tokens than its side had") boolean capped,
        @Schema(description = "organization for a custom rate, built_in for a slice still at Opik's rate") @NonNull CostSource source) {
}
