package com.comet.opik.infrastructure.inference;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.JsonNode;
import lombok.Builder;
import lombok.NonNull;

import java.time.Instant;
import java.util.UUID;

/**
 * Everything the backend learns about a training run: where it stands and, once the trainer reports them, what the
 * training measured. {@code metrics} is kept as it came: every field of it is optional and a later one is additive, so
 * the backend stores it whole rather than reading it. A field the service adds later is ignored.
 */
@Builder(toBuilder = true)
@JsonIgnoreProperties(ignoreUnknown = true)
public record TrainingRunView(
        @NonNull UUID runId,
        @NonNull TrainingRunStatus status,
        String detail,
        String failureReason,
        Boolean retryable,
        Instant createdAt,
        Instant startedAt,
        Instant finishedAt,
        Integer epochsCompleted,
        Boolean partial,
        JsonNode metrics) {
}
