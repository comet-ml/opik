package com.comet.opik.infrastructure.inference;

import lombok.Builder;
import lombok.NonNull;

import java.util.UUID;

/**
 * Body of {@code POST /v1/training/runs}: train one adapter on a labelled dataset. The dataset is in this deployment's
 * storage, under one of its training prefixes on opik-inference, an {@code s3://} object. The adapter the run trains
 * is opik-inference's: kept in the cell's own storage under this deployment and the run id, named to it by the run id
 * alone (a check's {@link Question.FineTunedModel}) and removed by {@code DELETE /v1/training/runs/{run_id}/adapter}.
 * The question is the model's prompt as the checks ask it, which the adapter learns to answer about each row's text.
 * Idempotent by run id: a repeat returns the same run whatever the body says, so a retry of the call never trains
 * twice.
 */
@Builder(toBuilder = true)
public record TrainingRunRequest(
        @NonNull String orgId,
        @NonNull UUID runId,
        @NonNull String datasetUri,
        @NonNull Question question) {
}
