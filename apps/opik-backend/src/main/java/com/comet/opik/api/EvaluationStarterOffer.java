package com.comet.opik.api;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonValue;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import lombok.AccessLevel;
import lombok.Builder;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

import java.util.List;
import java.util.UUID;

/** What a project can be offered: the starter list and whether it has enough traces to build from. */
@Builder(toBuilder = true)
@JsonIgnoreProperties(ignoreUnknown = true)
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record EvaluationStarterOffer(
        UUID projectId,
        State state,
        long traceCount,
        int minTraces,
        List<EvaluationStarterOption> starters) {

    @Getter
    @RequiredArgsConstructor(access = AccessLevel.PRIVATE)
    public enum State {
        /** Too few traces to build from: cases come from the code. */
        FEW_TRACES("few_traces"),
        STARTERS("starters"),
        /** Enough traces, but builds from traces are off on this deployment: cases come from the code. */
        UNAVAILABLE("unavailable"),
        /** The user asked not to be offered starters for this project; they are built only on request. */
        DISMISSED("dismissed");

        @JsonValue
        private final String value;
    }
}
