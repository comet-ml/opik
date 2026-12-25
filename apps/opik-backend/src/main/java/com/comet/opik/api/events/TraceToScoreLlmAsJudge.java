package com.comet.opik.api.events;

import com.comet.opik.api.PromptType;
import com.comet.opik.api.Trace;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import jakarta.annotation.Nullable;
import jakarta.validation.constraints.NotNull;
import lombok.Builder;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static com.comet.opik.api.evaluators.AutomationRuleEvaluatorLlmAsJudge.LlmAsJudgeCode;

@Builder(toBuilder = true)
@JsonTypeInfo(use = JsonTypeInfo.Id.CLASS, include = JsonTypeInfo.As.PROPERTY, property = "@class")
public record TraceToScoreLlmAsJudge(
        @NotNull Trace trace,
        @NotNull UUID ruleId,
        @NotNull String ruleName,
        @NotNull LlmAsJudgeCode llmAsJudgeCode,
        @NotNull String workspaceId,
        @NotNull String userName,
        String categoryName,
        @NotNull Map<String, String> scoreNameMapping,
        @NotNull PromptType promptType,
        @Nullable UUID experimentId,
        @Nullable String workspaceName,
        @Nullable List<String> judgeFallbackModels,
        @Nullable String organizationId,
        @Nullable TestSuiteEvaluation evaluation) implements OrganizationScopedMessage {

    public TraceToScoreLlmAsJudge(@NotNull Trace trace, @NotNull UUID ruleId, @NotNull String ruleName,
            @NotNull LlmAsJudgeCode llmAsJudgeCode, @NotNull String workspaceId, @NotNull String userName,
            String categoryName, @NotNull Map<String, String> scoreNameMapping, @NotNull PromptType promptType,
            @Nullable UUID experimentId, @Nullable String workspaceName, @Nullable List<String> judgeFallbackModels,
            @Nullable String organizationId) {
        this(trace, ruleId, ruleName, llmAsJudgeCode, workspaceId, userName, categoryName, scoreNameMapping,
                promptType, experimentId, workspaceName, judgeFallbackModels, organizationId, null);
    }

    public TraceToScoreLlmAsJudge {
        judgeFallbackModels = judgeFallbackModels == null ? null : List.copyOf(judgeFallbackModels);
    }

    @Override
    public RedisSubscriberMessage withWorkspaceName(String workspaceName) {
        return toBuilder().workspaceName(workspaceName).build();
    }

    @Override
    public OrganizationScopedMessage withOrganizationId(String organizationId) {
        return toBuilder().organizationId(organizationId).build();
    }
}
