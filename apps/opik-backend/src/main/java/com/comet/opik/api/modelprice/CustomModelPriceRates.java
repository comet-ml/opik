package com.comet.opik.api.modelprice;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Builder;

@Builder(toBuilder = true)
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
@JsonInclude(JsonInclude.Include.ALWAYS)
@Schema(description = "Rates in USD per 1M tokens, in the format price rows use; null when not set")
public record CustomModelPriceRates(
        @Schema(example = "2.5") String inputPrice,
        @Schema(example = "10") String outputPrice,
        @Schema(description = "Cached input tokens read") String cacheReadPrice,
        @Schema(description = "Input tokens written to the cache") String cacheWritePrice) {

    public static final CustomModelPriceRates NONE = CustomModelPriceRates.builder().build();
}
