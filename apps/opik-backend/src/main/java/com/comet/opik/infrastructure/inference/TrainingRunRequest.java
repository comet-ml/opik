package com.comet.opik.infrastructure.inference;

import lombok.Builder;
import lombok.NonNull;

import java.util.UUID;

/**
 * Body of {@code POST /v1/training/runs}: train one adapter on a labelled dataset. The dataset and the folder the
 * adapter's files go to are both in this deployment's storage, under its training prefixes on opik-inference: the
 * dataset an {@code s3://} object, the output an {@code s3://} prefix ending in {@code /}, whose files are
 * opik-inference's to choose. The question is the model's prompt as the checks ask it, which the adapter learns to
 * answer about each row's text. Idempotent by run id: a repeat returns the same run whatever the body says, so a retry
 * of the call never trains twice.
 */
@Builder(toBuilder = true)
public record TrainingRunRequest(
        @NonNull String orgId,
        @NonNull UUID runId,
        @NonNull String datasetUri,
        @NonNull String outputUri,
        @NonNull Question question) {
}
