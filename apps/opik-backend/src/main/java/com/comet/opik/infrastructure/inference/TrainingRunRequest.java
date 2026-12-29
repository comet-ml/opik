package com.comet.opik.infrastructure.inference;

import com.fasterxml.jackson.databind.JsonNode;
import com.google.common.base.Preconditions;
import lombok.Builder;
import lombok.NonNull;

import java.util.List;
import java.util.UUID;

/**
 * Body of {@code POST /v1/training/runs}: train one adapter on a labelled dataset. The adapter the run trains is
 * opik-inference's: kept in the cell's own storage under this deployment and the run id, named to it by the run id
 * alone (a check's {@link Question.FineTunedModel}) and removed by {@code DELETE /v1/training/runs/{run_id}/adapter}.
 * The question is the model's prompt as the checks ask it, which the adapter learns to answer about each row's text.
 * Idempotent by run id: a repeat returns the same run whatever the body says, so a retry of the call never trains
 * twice.
 * <p>
 * Exactly one of {@code dataset} and {@code datasetUri} says where the rows are, which is
 * {@code guardrailsTraining.datasetTransport}'s choice.
 *
 * @param dataset the rows themselves, each a {@code {"text", "label"}} object as the member uploaded it, with
 *                whatever else that row carried. opik-inference stages them in its own storage for the run, so it
 *                reads nothing of this deployment's
 * @param datasetUri the rows where they already are instead: an {@code s3://} object in this deployment's storage,
 *                   under one of its training prefixes on opik-inference, which the cell must be allowed to read
 */
@Builder(toBuilder = true)
public record TrainingRunRequest(
        @NonNull String orgId,
        @NonNull UUID runId,
        List<JsonNode> dataset,
        String datasetUri,
        @NonNull Question question) {

    public TrainingRunRequest {
        Preconditions.checkArgument((dataset == null) != (datasetUri == null),
                "exactly one of dataset and datasetUri names a training run's rows");
    }
}
