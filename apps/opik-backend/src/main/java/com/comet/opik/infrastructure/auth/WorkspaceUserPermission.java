package com.comet.opik.infrastructure.auth;

import com.fasterxml.jackson.annotation.JsonValue;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

@Getter
@RequiredArgsConstructor
public enum WorkspaceUserPermission {

    WORKSPACE_SETTINGS_CONFIGURE("workspace_settings_configure"),
    AI_PROVIDER_UPDATE("ai_provider_update"),

    PROJECT_CREATE("project_create"),
    PROJECT_EDIT("project_edit"),
    PROJECT_DATA_VIEW("project_data_view"),
    PROJECT_DELETE("project_delete"),

    TRACE_SPAN_THREAD_LOG("trace_span_thread_log"),
    TRACE_SPAN_THREAD_ANNOTATE("trace_span_thread_annotate"),
    TRACE_DELETE("trace_delete"),
    FEEDBACK_DEFINITION_UPDATE("feedback_definition_update"),
    ENVIRONMENT_UPDATE("environment_update"),

    ONLINE_EVALUATION_RULE_UPDATE("online_evaluation_rule_update"),
    ALERT_UPDATE("alert_update"),
    GUARDRAIL_POLICY_VIEW("guardrail_policy_view"),
    GUARDRAIL_POLICY_UPDATE("guardrail_policy_update"),
    DIAGNOSTICS_USE("diagnostics_use"),
    DIAGNOSTICS_CONFIGURE("diagnostics_configure"),
    DAILY_BRIEFING_USE("daily_briefing_use"),
    DAILY_BRIEFING_CONFIGURE("daily_briefing_configure"),

    /**
     * Reading stored content rather than a redacted view of it. Not named for traces: it gates every stored
     * value read-time redaction can reach - traces, spans, threads, experiments, datasets, runner jobs and
     * analytics results - so a trace-shaped name would understate it.
     */
    ORIGINAL_DATA_VIEW("original_data_view"),

    DASHBOARD_VIEW("dashboard_view"),
    DASHBOARD_CREATE("dashboard_create"),
    DASHBOARD_EDIT("dashboard_edit"),
    DASHBOARD_DELETE("dashboard_delete"),

    EXPERIMENT_VIEW("experiment_view"),
    EXPERIMENT_CREATE("experiment_create"),

    DATASET_VIEW("dataset_view"),
    DATASET_CREATE("dataset_create"),
    DATASET_EDIT("dataset_edit"),
    DATASET_DELETE("dataset_delete"),

    ANNOTATION_QUEUE_VIEW("annotation_queue_view"),
    ANNOTATION_QUEUE_CREATE("annotation_queue_create"),
    ANNOTATION_QUEUE_ANNOTATE("annotation_queue_annotate"),
    ANNOTATION_QUEUE_EDIT("annotation_queue_edit"),
    ANNOTATION_QUEUE_DELETE("annotation_queue_delete"),
    ANNOTATION_QUEUE_RESULTS_EXPORT("annotation_queue_results_export"),

    PROMPT_VIEW("prompt_view"),
    PROMPT_CREATE("prompt_create"),
    PROMPT_EDIT("prompt_edit"),
    PROMPT_DELETE("prompt_delete"),

    AGENT_CONFIG_UPDATE("agent_config_update"),

    OPTIMIZATION_RUN_VIEW("optimization_run_view"),
    OPTIMIZATION_RUN_DELETE("optimization_run_delete"),
    OPTIMIZATION_STUDIO_USE("optimization_studio_use"),

    PLAYGROUND_USE("playground_use"),
    AGENT_PLAYGROUND_USE("agent_playground_use"),

    GENERATIVE_UI_VIEW("generative_ui_view"),
    GENERATIVE_UI_CREATE("generative_ui_create"),
    GENERATIVE_UI_EDIT("generative_ui_edit"),
    GENERATIVE_UI_DELETE("generative_ui_delete");

    @JsonValue
    private final String value;

}
