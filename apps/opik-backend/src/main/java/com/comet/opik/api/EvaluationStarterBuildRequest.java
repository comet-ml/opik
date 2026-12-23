package com.comet.opik.api;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Builder;

import java.util.UUID;

@Builder(toBuilder = true)
@JsonIgnoreProperties(ignoreUnknown = true)
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record EvaluationStarterBuildRequest(
        @NotNull UUID projectId,
        @Schema(description = "The starter to build. Exactly one of starter_id and goal is set") EvaluationStarter starterId,
        @Schema(description = "A goal in the user's words, mapped to the closest starter. Exactly one of starter_id and goal is set") @Size(max = 1000) String goal,
        @Schema(description = "The client that ran the flow, e.g. claude_code") @NotBlank @Size(max = 50) String harness) {
}
