package com.comet.opik.infrastructure.llm.decisions;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import lombok.Builder;
import lombok.NonNull;

import java.util.Map;
import java.util.SequencedMap;

/**
 * One typed question: {@code noul} (yes/no), answered with the probability of yes, or {@code choice}, answered with
 * the picked key of {@code criteria}, a map of each option to what it means, in the order the options were given.
 */
@Builder(toBuilder = true)
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record DecisionsQuestion(@NonNull String type, @NonNull String instructions,
        @JsonInclude(JsonInclude.Include.NON_NULL) Map<String, String> criteria) {

    public static final String NOUL_TYPE = "noul";
    public static final String CHOICE_TYPE = "choice";

    public static DecisionsQuestion noul(@NonNull String instructions) {
        return DecisionsQuestion.builder()
                .type(NOUL_TYPE)
                .instructions(instructions)
                .build();
    }

    public static DecisionsQuestion choice(@NonNull String instructions,
            @NonNull SequencedMap<String, String> criteria) {
        return DecisionsQuestion.builder()
                .type(CHOICE_TYPE)
                .instructions(instructions)
                .criteria(criteria)
                .build();
    }
}
