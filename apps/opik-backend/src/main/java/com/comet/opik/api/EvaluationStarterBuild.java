package com.comet.opik.api;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Builder;

import java.time.Instant;
import java.util.UUID;

/** One use of an evaluation starter in a project: from a build being asked for to the set it became. */
@Builder(toBuilder = true)
@JsonIgnoreProperties(ignoreUnknown = true)
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record EvaluationStarterBuild(
        UUID id,
        @JsonIgnore String workspaceId,
        UUID projectId,
        EvaluationStarterFlow flow,
        @Schema(description = "Null while a goal has not been mapped to a starter yet") EvaluationStarter starterId,
        String harness,
        EvaluationStarterBuildStatus status,
        String goal,
        @Schema(description = "The proposed cases and checks, once the build is ready. Once accepted, also the name the set was created with") JsonNode proposal,
        String failureReason,
        @Schema(description = "The dataset or test suite created from the build; null until accepted") UUID datasetId,
        Instant createdAt,
        String createdBy,
        Instant lastUpdatedAt) {

    /** Tells the client whether its assertion checks were stored (test suite) or are its own to run (dataset). */
    @JsonProperty(access = JsonProperty.Access.READ_ONLY)
    public DatasetType datasetType() {
        return starterId == null ? null : starterId.getType();
    }
}
