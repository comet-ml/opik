package com.comet.opik.infrastructure.inference;

import com.fasterxml.jackson.annotation.JsonValue;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

/** A training run's status on opik-inference: the values of the backend's own run statuses, fixed by the contract. */
@Getter
@RequiredArgsConstructor
public enum TrainingRunStatus {
    QUEUED("queued", false),
    RUNNING("running", false),
    COMPLETED("completed", true),
    FAILED("failed", true),
    CANCELLED("cancelled", true);

    @JsonValue
    private final String value;
    private final boolean terminal;
}
