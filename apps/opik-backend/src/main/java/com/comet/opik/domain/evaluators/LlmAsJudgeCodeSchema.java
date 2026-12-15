package com.comet.opik.domain.evaluators;

import com.comet.opik.api.evaluators.LlmAsJudgeOutputSchema;
import com.comet.opik.api.evaluators.LlmAsJudgeOutputSchemaType;
import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.List;

record LlmAsJudgeCodeSchema(String name, LlmAsJudgeOutputSchemaType type, String description,
        @JsonInclude(JsonInclude.Include.NON_NULL) List<LlmAsJudgeOutputSchema.Category> categories) {
}
