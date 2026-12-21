package com.comet.opik.api;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Builder;

import java.util.UUID;

@Builder(toBuilder = true)
@JsonIgnoreProperties(ignoreUnknown = true)
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record EvaluationStarterOption(
        EvaluationStarter id,
        String name,
        String group,
        DatasetType type,
        @Schema(description = "The dataset or test suite already created from this starter in the project; null when none") UUID datasetId,
        @Schema(description = "Whether the project's data puts this starter among the first to offer") boolean suggested,
        @Schema(description = "What in the project's data supports this starter; null when nothing does") String reason) {
}
