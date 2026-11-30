package com.comet.opik.api.modelprice;

import com.comet.opik.domain.cost.CustomModelPriceValidator;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Builder;
import lombok.NonNull;

import java.util.List;

@Builder(toBuilder = true)
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record CustomModelPriceReplaceResult(
        long version,
        @Schema(description = "False for a dry run, and when the rows sent match the stored list") boolean saved,
        @NonNull List<CustomModelPriceRow> created,
        @NonNull List<CustomModelPriceChange> updated,
        @NonNull List<CustomModelPriceRow> deleted,
        int unchanged,
        @NonNull List<CustomModelPriceValidator.Problem> warnings) {
}
