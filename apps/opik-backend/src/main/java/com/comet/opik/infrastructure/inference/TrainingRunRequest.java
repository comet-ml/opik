package com.comet.opik.infrastructure.inference;

import com.fasterxml.jackson.databind.JsonNode;
import lombok.Builder;
import lombok.NonNull;

import java.util.UUID;

/**
 * Body of {@code POST /v1/training/runs}: train one adapter on a labelled dataset. It carries only what the backend
 * holds: its workspace as the tenant, its run id, the dataset it stored in its own storage, and the model's config as
 * it stores it ({@code version}, {@code prompt}), which the trainer renders the question from. Where the adapter is
 * written is opik-inference's own, never named here. Idempotent by run id: a repeat returns the same run whatever the
 * body says, so a retry of the call never trains twice.
 */
@Builder(toBuilder = true)
public record TrainingRunRequest(
        @NonNull String orgId,
        @NonNull UUID runId,
        @NonNull String datasetUri,
        @NonNull JsonNode modelConfig) {
}
