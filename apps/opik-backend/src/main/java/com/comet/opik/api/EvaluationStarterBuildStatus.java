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
public enum EvaluationStarterBuildStatus {
    BUILDING("building"),
    /** The proposal is ready for the user to confirm. */
    READY("ready"),
    /** Too few traces match: cases come from the code. */
    TOO_FEW("too_few"),
    /** The goal fits no single starter: the user picks one. */
    TOO_BROAD("too_broad"),
    FAILED("failed"),
    /** The user confirmed and the dataset or test suite exists. */
    ACCEPTED("accepted");

    @JsonValue
    private final String value;

    @JsonCreator
    public static EvaluationStarterBuildStatus fromString(String value) {
        return Arrays.stream(values())
                .filter(status -> status.value.equals(value))
                .findFirst()
                .orElseThrow(() -> new BadRequestException("Unknown build status: '%s'".formatted(value)));
    }
}
