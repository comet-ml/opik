package com.comet.opik.api;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Builder;

import java.util.List;

/** What a finished build reports back: its outcome and, when ready, the proposed cases and checks. */
@Builder(toBuilder = true)
@JsonIgnoreProperties(ignoreUnknown = true)
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record EvaluationStarterBuildReport(
        @Schema(description = "ready, too_few, too_broad or failed") @NotNull EvaluationStarterBuildStatus status,
        @Schema(description = "The starter the goal was mapped to. Required when the build was started with a goal and is ready") EvaluationStarter starterId,
        @Size(max = 100) @Valid List<@NotNull EvaluationStarterCase> cases,
        @Size(max = 20) @Valid List<@NotNull EvaluationStarterCheck> checks,
        @Schema(description = "Why the build did not produce a proposal") @Size(max = 50) String failureReason) {
}
