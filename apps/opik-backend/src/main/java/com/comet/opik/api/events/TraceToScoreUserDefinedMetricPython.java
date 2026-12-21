package com.comet.opik.api.events;

import com.comet.opik.api.Trace;
import com.comet.opik.api.evaluators.AutomationRuleEvaluatorUserDefinedMetricPython;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import jakarta.annotation.Nullable;
import jakarta.validation.constraints.NotNull;
import lombok.Builder;

import java.util.UUID;

@Builder(toBuilder = true)
@JsonTypeInfo(use = JsonTypeInfo.Id.CLASS, include = JsonTypeInfo.As.PROPERTY, property = "@class")
public record TraceToScoreUserDefinedMetricPython(
        @NotNull Trace trace,
        @NotNull UUID ruleId,
        @NotNull String ruleName,
        @NotNull AutomationRuleEvaluatorUserDefinedMetricPython.UserDefinedMetricPythonCode code,
        @NotNull String workspaceId,
        @NotNull String userName,
        @Nullable String workspaceName,
        // The user who last edited the rule's code, checked before the code runs. Null in a message queued by an
        // earlier build.
        @Nullable String ruleLastUpdatedBy) implements RedisSubscriberMessage {

    @Override
    public RedisSubscriberMessage withWorkspaceName(String workspaceName) {
        return toBuilder().workspaceName(workspaceName).build();
    }
}
