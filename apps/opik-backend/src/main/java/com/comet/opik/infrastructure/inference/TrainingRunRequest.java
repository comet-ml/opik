package com.comet.opik.infrastructure.inference;

import lombok.Builder;
import lombok.NonNull;

import java.util.UUID;

/**
 * Body of {@code POST /v1/training/runs}: train one adapter on a labelled dataset. It carries only what the backend
 * holds: its workspace as the tenant, its run id, the dataset it stored and the folder the adapter goes to, both in its
 * own storage, and the model's prompt as the {@code noul} question the adapter learns to answer. Idempotent by run id: a
 * repeat returns the same run whatever the body says, so a retry of the call never trains twice.
 */
@Builder(toBuilder = true)
public record TrainingRunRequest(
        @NonNull String orgId,
        @NonNull UUID runId,
        @NonNull String datasetUri,
        @NonNull String outputUri,
        @NonNull Question question) {
}
