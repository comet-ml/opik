package com.comet.opik.api.modelprice;

import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Builder;
import lombok.NonNull;

@Builder(toBuilder = true)
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
@Schema(description = "A custom rate on a price row: rate per the field's rate_per units of its usage key")
public record CustomModelPriceRate(
        @Schema(description = "A priced field's usage key, or a built-in field's", example = "video_duration_seconds") @NonNull String fieldKey,
        @Schema(description = "USD per the field's rate_per units", example = "0.1") @NonNull String rate) {
}
