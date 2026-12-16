package com.comet.opik.api.events;

import com.comet.opik.api.ExecutionPolicy;
import lombok.Builder;
import lombok.NonNull;

import java.util.UUID;

@Builder(toBuilder = true)
public record TestSuiteTrial(
        @NonNull UUID experimentId,
        @NonNull UUID datasetItemId,
        @NonNull UUID versionId,
        int ordinal,
        @NonNull ExecutionPolicy policy) {
}
