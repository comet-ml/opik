package com.comet.opik.infrastructure;

import com.comet.opik.utils.CommaSeparatedSetDeserializer;
import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.With;

import java.util.Set;

@Data
@NoArgsConstructor
// Only for @With; kept from Jackson so config.yml keeps binding through the no-args constructor and its defaults.
@AllArgsConstructor(access = AccessLevel.PRIVATE, onConstructor_ = @JsonCreator(mode = JsonCreator.Mode.DISABLED))
public class ServiceTogglesConfig {

    public static final String ALL_USERS = "*";

    // The toggles endpoint returns isPythonEvaluatorAllowed for the caller here, so check that method, not this field.
    @Valid @JsonProperty
    @With
    @NotNull boolean pythonEvaluatorEnabled;
    // Comet user names allowed Python evaluators, or * for every user. Not sent to the frontend, which reads
    // pythonEvaluatorEnabled for its own user. Check isPythonEvaluatorAllowed instead.
    @JsonProperty(access = JsonProperty.Access.WRITE_ONLY)
    @JsonDeserialize(using = CommaSeparatedSetDeserializer.class)
    @Schema(hidden = true)
    @NotNull Set<String> pythonEvaluatorUsers;
    // Set per request by the toggles endpoint, never from config: the caller's isPythonEvaluatorAllowed, since one check
    // covers trace, thread and span Python evaluators. Kept as fields because the frontend reads them.
    @JsonProperty(access = JsonProperty.Access.READ_ONLY)
    @With
    @Getter(AccessLevel.NONE)
    @NotNull boolean traceThreadPythonEvaluatorEnabled;
    @JsonProperty
    @NotNull boolean spanLlmAsJudgeEnabled;
    @JsonProperty(access = JsonProperty.Access.READ_ONLY)
    @With
    @Getter(AccessLevel.NONE)
    @NotNull boolean spanUserDefinedMetricPythonEnabled;
    @JsonProperty
    @NotNull boolean guardrailsEnabled;
    @JsonProperty
    @NotNull boolean guardrailsValidationsEnabled;
    @JsonProperty
    @NotNull boolean guardrailsFineTuningEnabled;
    @JsonProperty
    @NotNull boolean opikAIEnabled;
    @JsonProperty
    @NotNull boolean alertsEnabled;
    @JsonProperty
    @NotNull boolean welcomeWizardEnabled;
    @JsonProperty
    @NotNull boolean exportEnabled;
    @JsonProperty
    @NotNull boolean costIntelligenceEnabled;
    @JsonProperty
    @NotNull boolean modelPricesEnabled;
    // Needs modelPricesEnabled.
    @JsonProperty
    @NotNull boolean customRatesEnabled;
    // Comma-separated organization ids custom rates are limited to; blank means every organization. Not sent to the
    // frontend, which reads whether its own organization has custom rates from the model prices list.
    @JsonProperty(access = JsonProperty.Access.WRITE_ONLY)
    String customRatesOrganizations;
    @JsonProperty
    @NotNull boolean datasetVersioningEnabled;
    @JsonProperty
    @NotNull boolean datasetExportEnabled;
    @JsonProperty
    @NotNull boolean demoDataEnabled;
    // LLM Provider feature flags
    @JsonProperty
    @NotNull boolean openaiProviderEnabled;
    @JsonProperty
    @NotNull boolean anthropicProviderEnabled;
    @JsonProperty
    @NotNull boolean geminiProviderEnabled;
    @JsonProperty
    @NotNull boolean openrouterProviderEnabled;
    @JsonProperty
    @NotNull boolean vertexaiProviderEnabled;
    @JsonProperty
    @NotNull boolean bedrockProviderEnabled;
    @JsonProperty
    @NotNull boolean customllmProviderEnabled;
    @JsonProperty
    @NotNull boolean ollamaProviderEnabled;
    @JsonProperty
    @NotNull boolean ollieEnabled;
    // Defaults on so a config that omits the key keeps Agent Insights as it was before this toggle existed.
    @JsonProperty
    @NotNull boolean agentInsightsEnabled = true;
    @JsonProperty
    @NotNull boolean agentInsightsGuidanceEnabled;
    @JsonProperty
    @NotNull boolean evaluationStartersEnabled;
    @JsonProperty
    @NotNull boolean opikConnectEnabled;
    @JsonProperty
    @NotNull boolean projectHomepageEnabled;
    @JsonProperty
    @NotNull boolean annotationQueueAutomationEnabled;
    // Defaults on so a config that omits the key keeps Studio runs as they were before this toggle existed.
    @JsonProperty
    @NotNull boolean optimizationStudioRunsEnabled = true;
    @JsonProperty
    @NotNull boolean eventBridgeAlertsEnabled;

    @JsonProperty
    @Min(5) @Max(100) int defaultPageSize;

    // Set per request by the toggles endpoint, never from config. No getter: the shared instance always holds false,
    // so the code checks CustomChartsConfig.isEnabled instead.
    @JsonProperty(access = JsonProperty.Access.READ_ONLY)
    @With
    @Getter(AccessLevel.NONE)
    boolean customChartsEnabledForWorkspace;

    // Set per request by the toggles endpoint, never from config, like customChartsEnabledForWorkspace: topics.enabled
    // and the caller's workspace eligible for topics. False means the topics read API answers 501 or status disabled.
    @JsonProperty(access = JsonProperty.Access.READ_ONLY)
    @With
    @Getter(AccessLevel.NONE)
    boolean topicsEnabled;

    /**
     * The one check for every Python evaluator, trace, thread and span alike: they are on, and the user is in
     * {@link #pythonEvaluatorUsers} or it holds {@value #ALL_USERS}. Creating or editing a rule checks the caller; running
     * one checks the user who last saved it. A null user, such as a message queued before the author was
     * recorded, is allowed only when every user is.
     */
    @JsonIgnore
    public boolean isPythonEvaluatorAllowed(String userName) {
        return pythonEvaluatorEnabled
                && (pythonEvaluatorUsers.contains(ALL_USERS)
                        || (userName != null && pythonEvaluatorUsers.contains(userName)));
    }

    @JsonIgnore
    public boolean isAgentInsightsActive() {
        return ollieEnabled && agentInsightsEnabled;
    }

    /** Builds run on Ollie; without it starters still work from the code. */
    @JsonIgnore
    public boolean isEvaluationStarterBuildsActive() {
        return evaluationStartersEnabled && ollieEnabled;
    }

    @JsonIgnore
    public boolean isAgentInsightsGuidanceActive() {
        return isAgentInsightsActive() && agentInsightsGuidanceEnabled;
    }
}
