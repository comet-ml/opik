package com.comet.opik.domain;

import jakarta.ws.rs.BadRequestException;
import lombok.NonNull;
import lombok.experimental.UtilityClass;

import java.util.UUID;

/**
 * What a custom classifier rule that names a model is held to, by the policies API when the rule is saved and by the
 * checks when it runs: the model is the workspace's, and it has a serving run, a completed training run, to answer
 * with. One place for both, so a rule that can be saved is one the checks accept, with the same words.
 */
@UtilityClass
class GuardrailModelRules {

    static final String MODEL_NOT_FOUND = "Guardrail model not found in the workspace";
    static final String MODEL_NOT_TRAINED = "Guardrail model has no completed training run yet";

    /** @param path names the model id in the request, such as {@code rules[0].config.model_id} */
    static BadRequestException notFound(@NonNull String path) {
        return new BadRequestException("%s, field '%s'".formatted(MODEL_NOT_FOUND, path));
    }

    /**
     * The model's serving run, the one a check answers with.
     *
     * @param path names the model id in the request, such as {@code rules[0].config.model_id}
     * @throws BadRequestException when the model has none
     */
    static UUID requireServingRun(UUID servingRunId, @NonNull String path) {
        if (servingRunId == null) {
            throw new BadRequestException("%s, field '%s'".formatted(MODEL_NOT_TRAINED, path));
        }
        return servingRunId;
    }
}
