package com.comet.opik.api.modelprice;

import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Builder;

import java.util.List;

@Builder(toBuilder = true)
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record CustomModelPriceResolveBatch(
        @NotNull @Size(min = 1, max = 100) @Valid @Schema(description = "Up to 100 spans, priced with one load of the prices") List<@NotNull @Valid CustomModelPriceResolveRequest> items) {
}
