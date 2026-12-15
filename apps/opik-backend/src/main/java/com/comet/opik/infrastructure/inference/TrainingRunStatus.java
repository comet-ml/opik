package com.comet.opik.infrastructure.inference;

import com.fasterxml.jackson.annotation.JsonEnumDefaultValue;
import com.fasterxml.jackson.annotation.JsonValue;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

/**
 * A training run's status on opik-inference: the values of the backend's own run statuses, fixed by the contract. A
 * value this side does not know reads as {@link #UNKNOWN}, so one such run cannot fail a whole status answer; the
 * callers leave that run as it is.
 */
@Getter
@RequiredArgsConstructor
public enum TrainingRunStatus {
    QUEUED("queued", false),
    RUNNING("running", false),
    COMPLETED("completed", true),
    FAILED("failed", true),
    CANCELLED("cancelled", true),
    /** A value this side does not know; never sent. */
    @JsonEnumDefaultValue
    UNKNOWN("unknown", false);

    @JsonValue
    private final String value;
    private final boolean terminal;
}
