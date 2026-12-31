package com.comet.opik.api;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonValue;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.AccessLevel;
import lombok.Builder;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

import java.util.Arrays;
import java.util.List;
import java.util.UUID;

/** What a client needs to pick the traces of a starter itself: what to look for, and where to look first. */
@Builder(toBuilder = true)
@JsonIgnoreProperties(ignoreUnknown = true)
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record EvaluationStarterGuide(
        EvaluationStarter id,
        String name,
        DatasetType type,
        @Schema(description = "Which traces make good cases") String pick,
        @Schema(description = "What the checks look for") String check,
        @Schema(description = "How many cases to propose at most") int maxCases,
        @Schema(description = "Recent traces to read first. A signal is a hint and not a verdict: read a trace before picking it") List<Candidate> candidates) {

    @Builder(toBuilder = true)
    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Candidate(
            UUID traceId,
            Signal signal,
            @Schema(description = "The conversation to read, only with signal later_turn. Each conversation is listed once, by its newest trace") String threadId) {
    }

    /** Why a trace is on the list. */
    @Getter
    @RequiredArgsConstructor(access = AccessLevel.PRIVATE)
    public enum Signal {
        /** The trace ended with an error. */
        ERROR("error"),
        /** A tool call in the trace failed. */
        FAILED_TOOL_CALL("failed_tool_call"),
        TOOL_CALL("tool_call"),
        /** The trace follows an earlier one of the same thread. */
        LATER_TURN("later_turn"),
        /** Nothing but its date: a trace to compare with, or one of a starter no count can point at. */
        RECENT("recent");

        @JsonValue
        private final String value;

        @JsonCreator
        public static Signal fromString(String value) {
            return Arrays.stream(values())
                    .filter(signal -> signal.value.equals(value))
                    .findFirst()
                    .orElseThrow(() -> new IllegalArgumentException(
                            "Unknown evaluation starter signal: '%s'".formatted(value)));
        }
    }
}
