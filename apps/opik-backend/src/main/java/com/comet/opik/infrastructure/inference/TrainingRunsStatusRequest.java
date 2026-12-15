package com.comet.opik.infrastructure.inference;

import lombok.Builder;
import lombok.NonNull;

import java.util.List;
import java.util.UUID;

/** Body of {@code POST /v1/training/runs/status}: the runs to read, 1 to {@code inference.limits.maxStatusRunIds}. */
@Builder(toBuilder = true)
public record TrainingRunsStatusRequest(@NonNull List<UUID> runIds) {
}
