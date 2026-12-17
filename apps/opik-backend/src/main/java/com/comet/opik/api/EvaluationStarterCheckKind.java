package com.comet.opik.api;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;
import jakarta.ws.rs.BadRequestException;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

import java.util.Arrays;

@Getter
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
public enum EvaluationStarterCheckKind {
    /** A sentence an LLM judge checks. Stored on a test suite. */
    ASSERTION("assertion"),
    /** A named built-in metric the client runs. Not stored. */
    METRIC("metric");

    @JsonValue
    private final String value;

    @JsonCreator
    public static EvaluationStarterCheckKind fromString(String value) {
        return Arrays.stream(values())
                .filter(kind -> kind.value.equals(value))
                .findFirst()
                .orElseThrow(() -> new BadRequestException("Unknown check kind: '%s'".formatted(value)));
    }
}
