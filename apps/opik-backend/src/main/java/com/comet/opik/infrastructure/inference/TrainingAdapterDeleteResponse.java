package com.comet.opik.infrastructure.inference;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.Builder;
import lombok.NonNull;

import java.util.UUID;

/**
 * Answer of {@code DELETE /v1/training/runs/{run_id}/adapter}: the run's adapter is gone from opik-inference's storage,
 * whether or not there was one; {@code files} is how many objects were removed. A field the service adds later is
 * ignored.
 */
@Builder(toBuilder = true)
@JsonIgnoreProperties(ignoreUnknown = true)
public record TrainingAdapterDeleteResponse(@NonNull UUID runId, int files) {
}
