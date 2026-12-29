package com.comet.opik.api.modelprice;

import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.PositiveOrZero;
import lombok.Builder;

import java.util.Map;

@Builder(toBuilder = true)
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record CustomModelPriceResolveRequest(
        @NotBlank String model,
        String provider,
        @Schema(description = "A span's usage, with the keys an SDK sends; empty prices nothing") Map<String, Integer> usage,
        @PositiveOrZero @Schema(description = "Prices with the organization's rows as they were at this list version, as a span stamped with it was; 0 for built-in prices only. Absent prices with the current list") Long listVersion) {
}
