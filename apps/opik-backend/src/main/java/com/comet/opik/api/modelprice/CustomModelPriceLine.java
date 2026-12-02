package com.comet.opik.api.modelprice;

import com.comet.opik.domain.cost.CostSource;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Builder;
import lombok.NonNull;

@Builder(toBuilder = true)
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record CustomModelPriceLine(
        @Schema(example = "input") @NonNull String name,
        @Schema(description = "USD per 1M tokens") @NonNull String ratePerMillion,
        @NonNull CostSource source) {
}
