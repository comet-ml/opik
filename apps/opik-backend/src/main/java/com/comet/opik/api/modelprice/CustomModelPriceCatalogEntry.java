package com.comet.opik.api.modelprice;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Builder;
import lombok.NonNull;

@Builder(toBuilder = true)
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
@JsonInclude(JsonInclude.Include.ALWAYS)
@Schema(description = "A model the organization can price with: one of its rows, or a built-in price no row of the same model and provider replaces")
public record CustomModelPriceCatalogEntry(
        @Schema(description = "The row's model as saved, or the built-in price's model as its price file spells it") @NonNull String model,
        @Schema(description = "Empty means any provider") @NonNull String provider,
        @NonNull CustomModelPriceCatalogType type,
        @Schema(description = "The built-in price's mode, such as chat or embedding; null without a built-in price") String mode,
        @Schema(description = "The built-in rates the entry falls back to; null for custom and alias entries") CustomModelPriceRates builtIn,
        @Schema(description = "The rates a new span of this model and provider pays; all null for an alias") @NonNull CustomModelPriceRates prices,
        @Schema(description = "For an alias, the target's rates a new span of this model and provider pays, a span with no provider for an any-provider alias; null when it pays none") CustomModelPriceRates aliasPrices,
        @Schema(description = "The organization's row, as the list returns it; null for a default, except a fixed row with only custom rates while custom rates are off, which prices nothing and stands in for its default") CustomModelPriceRow row,
        @Schema(description = "For a default, the organization's row under another name or provider that prices its spans now; null otherwise") CustomModelPriceRowRef pricedBy) {
}
