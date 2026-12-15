package com.comet.opik.api.evaluators;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonView;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.Builder;

import java.util.List;

@Builder(toBuilder = true)
@JsonIgnoreProperties(ignoreUnknown = true)
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record LlmAsJudgeOutputSchema(
        @JsonView({
                AutomationRuleEvaluator.View.Public.class,
                AutomationRuleEvaluator.View.Write.class}) @NotNull String name,
        @JsonView({AutomationRuleEvaluator.View.Public.class,
                AutomationRuleEvaluator.View.Write.class}) @NotNull LlmAsJudgeOutputSchemaType type,
        @JsonView({AutomationRuleEvaluator.View.Public.class,
                AutomationRuleEvaluator.View.Write.class}) @NotNull String description,
        @JsonView({AutomationRuleEvaluator.View.Public.class,
                AutomationRuleEvaluator.View.Write.class}) @JsonInclude(JsonInclude.Include.NON_NULL) @Schema(description = "The answers a CATEGORICAL score picks from, in order. The score's value is the position"
                        + " of the picked category, starting at 0, and its category name is the category's name.") @Valid List<Category> categories) {

    /** A score without categories: every type but {@link LlmAsJudgeOutputSchemaType#CATEGORICAL}. */
    public LlmAsJudgeOutputSchema(String name, LlmAsJudgeOutputSchemaType type, String description) {
        this(name, type, description, null);
    }

    @Builder(toBuilder = true)
    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record Category(
            @JsonView({
                    AutomationRuleEvaluator.View.Public.class,
                    AutomationRuleEvaluator.View.Write.class}) @NotBlank String name,
            @JsonView({AutomationRuleEvaluator.View.Public.class,
                    AutomationRuleEvaluator.View.Write.class}) @JsonInclude(JsonInclude.Include.NON_NULL) @Schema(description = "What the category means, to guide the model. Optional.") String description) {
    }
}
