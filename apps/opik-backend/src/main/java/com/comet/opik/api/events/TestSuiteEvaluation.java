package com.comet.opik.api.events;

import lombok.Builder;
import lombok.NonNull;

import java.util.List;
import java.util.UUID;

@Builder(toBuilder = true)
public record TestSuiteEvaluation(
        @NonNull TestSuiteTrial trial,
        @NonNull UUID versionId,
        @NonNull List<String> expectedAssertions) {
}
