package com.comet.opik.api;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;
import jakarta.ws.rs.BadRequestException;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

import java.util.Arrays;

/** How the cases of a build were produced. */
@Getter
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
public enum EvaluationStarterFlow {
    /** Cases written from the user's code; no build. */
    CODE("code"),
    /** Traces the client picked itself, e.g. a coding agent reading the project; no build. */
    TRACES("traces"),
    /** Cases built from traces for a starter the user picked. */
    STARTER("starter"),
    /** Cases built from traces for a goal the user described. */
    GOAL("goal");

    @JsonValue
    private final String value;

    @JsonCreator
    public static EvaluationStarterFlow fromString(String value) {
        return Arrays.stream(values())
                .filter(flow -> flow.value.equals(value))
                .findFirst()
                .orElseThrow(() -> new BadRequestException("Unknown evaluation starter flow: '%s'".formatted(value)));
    }
}
