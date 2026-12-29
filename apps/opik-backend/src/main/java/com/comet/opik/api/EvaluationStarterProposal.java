package com.comet.opik.api;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Builder;

import java.util.List;
import java.util.UUID;

@Builder(toBuilder = true)
@JsonIgnoreProperties(ignoreUnknown = true)
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record EvaluationStarterProposal(
        @NotNull UUID projectId,
        @Schema(description = "Name of the dataset or test suite to create") @NotBlank @Size(max = Project.NAME_MAX_LENGTH) String name,
        @Size(max = 255) String description,
        @Schema(description = "How the cases were made. May be left out: with a build it is the build's own; without one it is 'traces' when the cases name traces and 'code' otherwise") EvaluationStarterFlow flow,
        @Schema(description = "The build whose proposal this is. Required for flows starter and goal, and only for them") UUID buildId,
        @NotNull EvaluationStarter starterId,
        @Schema(description = "The client that ran the flow, e.g. claude_code") @NotBlank @Size(max = 50) String harness,
        @NotNull @Size(min = 1, max = 100) @Valid List<@NotNull EvaluationStarterCase> cases,
        @NotNull @Size(max = 20) @Valid List<@NotNull EvaluationStarterCheck> checks) {
}
