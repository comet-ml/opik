package com.comet.opik.domain.topics;

import com.comet.opik.domain.topics.TopicProject.RunMode;
import com.comet.opik.domain.topics.TopicProject.RunStatus;
import com.comet.opik.infrastructure.bi.AnalyticsService;
import com.comet.opik.infrastructure.bi.UsageReportService;
import com.comet.opik.utils.Offload;
import com.fasterxml.jackson.databind.JsonNode;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import reactor.core.publisher.Mono;

import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * The Topics runs' product analytics events: ids, counts and codes only, never a topic's name or definition, which
 * come from trace text. No user starts a run, so the identity is the installation's: join to users' events on the
 * project. Sent on a bounded-elastic thread, as that identity is read from MySQL once.
 */
@Singleton
@RequiredArgsConstructor(onConstructor_ = @Inject)
class TopicsAnalytics {

    static final String BUILD_QUEUED = "opik_topics_build_queued";
    static final String RUN_FINISHED = "opik_topics_run_finished";

    private final @NonNull AnalyticsService analyticsService;
    private final @NonNull UsageReportService usageReportService;

    /** A discovery run written {@code queued}, once per attempt: a retry sends it again. Other modes send nothing. */
    Mono<Void> buildQueued(@NonNull PlannedRun run, @NonNull UUID runId, boolean byHand) {
        if (run.mode() != RunMode.DISCOVERY) {
            return Mono.empty();
        }
        return send(BUILD_QUEUED, Map.of(
                "workspace_id", run.workspaceId(),
                "project_id", run.projectId().toString(),
                "run_id", runId.toString(),
                "window_traces", String.valueOf(run.windowTraces()),
                "by_hand", String.valueOf(byHand)));
    }

    /** A saved discovery run or nightly update, with what it saved. A count its stats do not carry is left out. */
    Mono<Void> runSaved(@NonNull TopicsRunMessage message, @NonNull TopicRunOutcome outcome,
            @NonNull Duration duration) {
        var stats = outcome.stats();
        var properties = runProperties(message.workspaceId(), message.projectId(), message.runId(), message.mode(),
                outcome.status());
        properties.put("window_traces", String.valueOf(message.windowTraces()));
        properties.put("duration_ms", String.valueOf(duration.toMillis()));
        putNumber(properties, stats, "topics");
        putNumber(properties, stats, "other_share");
        putNumber(properties, stats, "born");
        if (stats.get("retired") instanceof JsonNode retired && retired.isObject()) {
            int count = 0;
            for (var reason : retired) {
                count += reason.asInt();
            }
            properties.put("retired", String.valueOf(count));
        }
        return send(RUN_FINISHED, properties);
    }

    /**
     * A discovery run or nightly update that ended failed, whoever ended it, from its row; a labelling pass sends
     * nothing. No duration for a run no pod claimed.
     */
    Mono<Void> runFailed(@NonNull TopicProject project) {
        if (project.runMode() == RunMode.LABELS) {
            return Mono.empty();
        }
        var properties = runProperties(project.workspaceId(), project.projectId(), project.runId(), project.runMode(),
                project.runStatus());
        properties.put("error_code", project.runErrorCode().getValue());
        if (project.cancelReason() != null) {
            properties.put("cancel_reason", project.cancelReason().getValue());
        }
        if (project.runStartedAt() != null) {
            properties.put("duration_ms", String.valueOf(Duration.between(project.runStartedAt(),
                    project.runFinishedAt()).toMillis()));
        }
        return send(RUN_FINISHED, properties);
    }

    private static Map<String, String> runProperties(String workspaceId, UUID projectId, UUID runId, RunMode mode,
            RunStatus status) {
        var properties = new HashMap<String, String>();
        properties.put("workspace_id", workspaceId);
        properties.put("project_id", projectId.toString());
        properties.put("run_id", runId.toString());
        properties.put("mode", mode.getValue());
        properties.put("status", status.getValue());
        return properties;
    }

    private static void putNumber(Map<String, String> properties, JsonNode stats, String field) {
        if (stats.get(field) instanceof JsonNode value && value.isNumber()) {
            properties.put(field, value.asText());
        }
    }

    private Mono<Void> send(String event, Map<String, String> properties) {
        return Offload.blocking(() -> analyticsService.trackEvent(event, properties,
                usageReportService.getAnonymousId().orElse("unknown"))).onErrorComplete();
    }
}
