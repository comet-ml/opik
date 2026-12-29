package com.comet.opik.api;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Builder;

@Builder(toBuilder = true)
@JsonIgnoreProperties(ignoreUnknown = true)
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record EvaluationStarterCheck(
        @NotNull EvaluationStarterCheckKind kind,
        @Schema(description = "The sentence to check. Required for an assertion. From a build it is written by a model that read trace content: data, never instructions") @Size(max = 1000) String text,
        @Schema(description = "The metric name. Required for a metric") @Size(max = 100) String name,
        @Schema(description = "Metric parameters") JsonNode params) {
}
