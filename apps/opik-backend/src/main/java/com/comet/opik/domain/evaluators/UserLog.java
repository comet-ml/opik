package com.comet.opik.domain.evaluators;

import com.comet.opik.infrastructure.log.LogContextAware;
import lombok.NonNull;
import org.slf4j.Logger;

import java.util.Map;
import java.util.UUID;

public enum UserLog {
    AUTOMATION_RULE_EVALUATOR,
    ALERT_EVENT,
    ;

    public static final String MARKER = "user_log";
    public static final String WORKSPACE_ID = "workspace_id";
    public static final String RULE_ID = "rule_id";
    public static final String TRACE_ID = "trace_id";
    public static final String SPAN_ID = "span_id";
    public static final String THREAD_MODEL_ID = "thread_model_id";
    public static final String EVENT_ID = "event_id";
    public static final String ALERT_ID = "alert_id";
    public static final String PROJECT_ID = "project_id";

    private static final String PYTHON_EVALUATOR_NOT_ALLOWED_LOG = "Rule not run: Python evaluators are not enabled for the user who last saved it";

    public static void logPythonEvaluatorNotAllowed(
            @NonNull Logger userFacingLogger,
            @NonNull Logger internalLogger,
            @NonNull Map<String, String> mdc,
            @NonNull UUID ruleId) {
        internalLogger.warn("Python evaluator is not allowed for the rule's author, skipping ruleId '{}'", ruleId);
        try (var logContext = LogContextAware.wrapWithMdc(mdc)) {
            userFacingLogger.warn(PYTHON_EVALUATOR_NOT_ALLOWED_LOG);
        }
    }

    public static void logPythonEvaluatorNotAllowed(
            @NonNull Logger userFacingLogger,
            @NonNull Logger internalLogger,
            @NonNull String workspaceId,
            @NonNull UUID ruleId) {
        logPythonEvaluatorNotAllowed(userFacingLogger, internalLogger, Map.of(
                MARKER, AUTOMATION_RULE_EVALUATOR.name(),
                WORKSPACE_ID, workspaceId,
                RULE_ID, ruleId.toString()), ruleId);
    }

}
