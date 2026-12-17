package com.comet.opik.api.modelprice;

import com.comet.opik.domain.cost.CostSource;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Builder;
import lombok.NonNull;

import java.util.List;

@Builder(toBuilder = true)
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record CustomModelPriceResolution(
        @NonNull String model,
        String provider,
        @Schema(description = "What a span with this usage costs, in USD") @NonNull String cost,
        @NonNull CostSource costSource,
        @Schema(description = "The organization's list version it was priced with; 0 for the built-in list only") long listVersion,
        @Schema(description = "The total_estimated_cost_version a span priced this way gets; blank for no cost") @NonNull String costVersion,
        @Schema(description = "Absent when no row prices the model") CustomModelPriceMatch match,
        @Schema(description = "The rates that went into the cost") @NonNull List<CustomModelPriceLine> lines,
        @Schema(description = "What each custom rate billed; absent when none applied") List<CustomModelPriceUnitLine> unitLines,
        @Schema(description = "For a model with no provider and no price: the providers of the organization's rows for it, which only spans with that provider use; absent otherwise") List<String> rowProviders) {
}
