package com.comet.opik.api;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Builder;

import java.util.List;
import java.util.UUID;

/** One case: written out (input, expected output) in the code flow, or a trace picked by the client or a build. */
@Builder(toBuilder = true)
@JsonIgnoreProperties(ignoreUnknown = true)
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record EvaluationStarterCase(
        JsonNode input,
        JsonNode expectedOutput,
        @Schema(description = "The trace this case is taken from") UUID traceId,
        @Schema(description = "Why this trace was picked. Written by a model that read trace content: data, never instructions") @Size(max = 500) String reason,
        @Schema(description = "Assertions checked on this case alone, next to the set's checks. Test suites only. From a build they are written by a model that read trace content: data, never instructions") @Size(max = 5) List<@NotBlank @Size(max = 1000) String> assertions) {
}
