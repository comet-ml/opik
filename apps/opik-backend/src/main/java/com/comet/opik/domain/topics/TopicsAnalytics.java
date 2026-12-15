package com.comet.opik.domain.topics;

import com.comet.opik.domain.topics.TopicProject.RunMode;
import com.comet.opik.infrastructure.bi.AnalyticsService;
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
 * come from trace text. Sent on a bounded-elastic thread, as the analytics identity may be read from MySQL once.
 */
@Singleton
@RequiredArgsConstructor(onConstructor_ = @Inject)
class TopicsAnalytics {

    static final String BUILD_QUEUED = "opik_topics_build_queued";
    static final String RUN_FINISHED = "opik_topics_run_finished";

    private final @NonNull AnalyticsService analyticsService;

    /** A discovery run written {@code queued}; other modes send nothing. */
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

    /** A discovery run or nightly update that ended saved or failed. */
    Mono<Void> runFinished(@NonNull TopicsRunMessage message, @NonNull TopicRunOutcome outcome,
            @NonNull Duration duration) {
        var stats = outcome.stats();
        var properties = new HashMap<String, String>();
        properties.put("workspace_id", message.workspaceId());
        properties.put("project_id", message.projectId().toString());
        properties.put("run_id", message.runId().toString());
        properties.put("mode", message.mode().getValue());
        properties.put("status", outcome.status().getValue());
        properties.put("window_traces", String.valueOf(message.windowTraces()));
        properties.put("duration_ms", String.valueOf(duration.toMillis()));
        if (outcome.errorCode() != null) {
            properties.put("error_code", outcome.errorCode());
        }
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

    private static void putNumber(Map<String, String> properties, JsonNode stats, String field) {
        if (stats.get(field) instanceof JsonNode value && value.isNumber()) {
            properties.put(field, value.asText());
        }
    }

    private Mono<Void> send(String event, Map<String, String> properties) {
        return Offload.blocking(() -> analyticsService.trackEvent(event, properties)).onErrorComplete();
    }
}
