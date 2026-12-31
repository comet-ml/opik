package com.comet.opik.api.evaluators;

import com.comet.opik.api.filter.TraceThreadFilter;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonView;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import lombok.Builder;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.experimental.SuperBuilder;

import java.beans.ConstructorProperties;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.SortedSet;
import java.util.UUID;

import static com.comet.opik.api.evaluators.AutomationRuleEvaluatorTraceThreadLlmAsJudge.TraceThreadLlmAsJudgeCode;

@SuperBuilder(toBuilder = true)
@Data
@EqualsAndHashCode(callSuper = true)
@JsonIgnoreProperties(ignoreUnknown = true)
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public final class AutomationRuleEvaluatorTraceThreadLlmAsJudge
        extends
            AutomationRuleEvaluator<TraceThreadLlmAsJudgeCode, TraceThreadFilter> {

    @Builder(toBuilder = true)
    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record TraceThreadLlmAsJudgeCode(
            @JsonView({
                    View.Public.class, View.Write.class}) @NotNull LlmAsJudgeModelParameters model,
            @JsonView({View.Public.class, View.Write.class}) @NotNull List<LlmAsJudgeMessage> messages,
            @JsonView({View.Public.class, View.Write.class}) @NotNull List<LlmAsJudgeOutputSchema> schema,
            @JsonView({View.Public.class, View.Write.class}) @Positive BigDecimal maxCostUsd) {

        public static final String CONTEXT_VARIABLE_NAME = "context";

        // Optional per-evaluation spend limit; overload preserves the prior positional shape
        // (maxCostUsd = null = no limit).
        public TraceThreadLlmAsJudgeCode(LlmAsJudgeModelParameters model, List<LlmAsJudgeMessage> messages,
                List<LlmAsJudgeOutputSchema> schema) {
            this(model, messages, schema, null);
        }

    }

    @JsonView({View.Public.class})
    @Schema(accessMode = Schema.AccessMode.READ_ONLY, description = "Version of the judge's config. It only increases in workspaces with judge alignment")
    private final Integer version;

    @ConstructorProperties({"id", "projectId", "projectName", "projects", "projectIds", "name", "samplingRate",
            "enabled", "triggerScope", "filters", "code",
            "createdAt",
            "createdBy",
            "lastUpdatedAt", "lastUpdatedBy", "version"})
    public AutomationRuleEvaluatorTraceThreadLlmAsJudge(UUID id, UUID projectId, String projectName,
            SortedSet<ProjectReference> projects,
            Set<UUID> projectIds,
            @NotBlank String name,
            float samplingRate, boolean enabled, EvalTriggerScope triggerScope,
            List<TraceThreadFilter> filters,
            @NotNull TraceThreadLlmAsJudgeCode code,
            Instant createdAt,
            String createdBy,
            Instant lastUpdatedAt, String lastUpdatedBy, Integer version) {
        super(id, projectId, projectName, projects, projectIds, name, samplingRate, enabled, triggerScope, filters,
                code,
                createdAt, createdBy,
                lastUpdatedAt,
                lastUpdatedBy);
        this.version = version;
    }

    @JsonView({View.Public.class, View.Write.class})
    @Override
    public List<TraceThreadFilter> getFilters() {
        return super.getFilters();
    }

    @JsonView({View.Public.class, View.Write.class})
    @Override
    public TraceThreadLlmAsJudgeCode getCode() {
        return super.getCode();
    }

    @Override
    public AutomationRuleEvaluatorType getType() {
        return AutomationRuleEvaluatorType.TRACE_THREAD_LLM_AS_JUDGE;
    }
}
