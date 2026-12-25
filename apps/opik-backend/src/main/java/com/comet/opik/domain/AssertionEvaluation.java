package com.comet.opik.domain;

import com.comet.opik.api.events.TestSuiteEvaluation;
import lombok.Builder;
import lombok.NonNull;

@Builder(toBuilder = true)
public record AssertionEvaluation(
        @NonNull AssertionVerdictOrigin origin,
        TestSuiteEvaluation context,
        String fingerprint) {
}
