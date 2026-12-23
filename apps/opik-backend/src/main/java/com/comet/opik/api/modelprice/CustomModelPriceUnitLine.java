package com.comet.opik.api.modelprice;

import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Builder;
import lombok.NonNull;

@Builder(toBuilder = true)
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
@Schema(description = """
        What one of the organization's custom rates billed. A rate on a built-in token slice (audio_input_tokens, \
        audio_output_tokens, reasoning_tokens) bills tokens the input or output already count, so its cost is part of \
        the token cost; every other rate bills on top of it""")
public record CustomModelPriceUnitLine(
        @NonNull String fieldKey,
        @NonNull String label,
        @NonNull String unit,
        @Schema(description = "USD per rate_per units") @NonNull String rate,
        long ratePer,
        @Schema(description = """
                The amount billed at the rate: the usage's count under the key, or for a built-in token slice the \
                tokens split out of the input or output""") long amount,
        @Schema(description = "amount × rate ÷ rate_per, in USD") @NonNull String cost) {
}
