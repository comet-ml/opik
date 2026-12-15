package com.comet.opik.api.evaluators;

public enum LlmAsJudgeOutputSchemaType {
    BOOLEAN,
    INTEGER,
    DOUBLE,
    /** One of the score's {@link LlmAsJudgeOutputSchema#categories() categories}. Decisions models only. */
    CATEGORICAL
}
