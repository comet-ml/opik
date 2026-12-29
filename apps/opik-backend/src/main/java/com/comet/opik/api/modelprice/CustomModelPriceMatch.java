package com.comet.opik.api.modelprice;

import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Builder;
import lombok.NonNull;

@Builder(toBuilder = true)
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record CustomModelPriceMatch(
        @NonNull String provider,
        @Schema(description = "Which spelling of the name matched, such as exact or date_stripped") @NonNull String nameForm,
        @Schema(description = "The organization's row the name matched; absent for a built-in price") CustomModelPriceRow row,
        @Schema(description = "For an alias row, the organization's row it led to; absent when it led to a built-in price") CustomModelPriceRow targetRow,
        @Schema(description = "How the Cost center lists the row the name matched: override, custom or alias; absent for a built-in price") CustomModelPriceCatalogType type) {
}
