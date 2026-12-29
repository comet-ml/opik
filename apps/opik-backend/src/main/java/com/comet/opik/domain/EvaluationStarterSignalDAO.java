package com.comet.opik.domain;

import com.comet.opik.infrastructure.db.TransactionTemplateAsync;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import reactor.core.publisher.Mono;

import java.util.UUID;

import static com.comet.opik.infrastructure.FilterUtils.getSTWithLogComment;
import static com.comet.opik.infrastructure.instrumentation.InstrumentAsyncUtils.Segment;
import static com.comet.opik.infrastructure.instrumentation.InstrumentAsyncUtils.endSegment;
import static com.comet.opik.infrastructure.instrumentation.InstrumentAsyncUtils.startSegment;
import static com.comet.opik.utils.AsyncUtils.makeMonoContextAware;

/**
 * Counts over one project's recent traces and spans. Both reads are bounded below by a UUID v7 id, so they stay on
 * the tables' key and read only the window. Only what the user's own application logged counts: traces and spans
 * written by experiments, the playground or optimization runs say nothing about the agent in use.
 */
@Singleton
@RequiredArgsConstructor(onConstructor_ = @Inject)
class EvaluationStarterSignalDAO {

    // The empty thread id groups every trace outside a thread, so it is left out of the thread count.
    private static final String TRACE_SIGNALS = """
            SELECT
                sum(thread_traces) AS traces,
                sum(thread_errors) AS error_traces,
                countIf(thread_id != '' AND thread_traces >= 2) AS multi_turn_threads
            FROM (
                SELECT
                    thread_id,
                    count() AS thread_traces,
                    countIf(error_info != '') AS thread_errors
                FROM (
                    SELECT id, thread_id, error_info, source
                    FROM traces
                    WHERE workspace_id = :workspace_id
                    AND project_id = :project_id
                    AND id >= :id_from
                    AND id \\<= :id_to
                    ORDER BY (workspace_id, project_id, id) DESC, last_updated_at DESC
                    LIMIT 1 BY id
                )
                WHERE source IN ('sdk', 'unknown')
                GROUP BY thread_id
            )
            SETTINGS log_comment = '<log_comment>'
            """;

    private static final String SPAN_SIGNALS = """
            SELECT
                countIf(type = 'tool') AS tool_spans,
                countIf(type = 'tool' AND error_info != '') AS failed_tool_spans,
                countIf(type = 'llm') AS llm_spans,
                uniqExactIf(model, type = 'llm' AND model != '') AS models
            FROM (
                SELECT id, type, model, error_info, source
                FROM spans
                WHERE workspace_id = :workspace_id
                AND project_id = :project_id
                AND id >= :id_from
                    AND id \\<= :id_to
                ORDER BY (workspace_id, project_id, trace_id, parent_span_id, id) DESC, last_updated_at DESC
                LIMIT 1 BY id
            )
            WHERE source IN ('sdk', 'unknown')
            SETTINGS log_comment = '<log_comment>'
            """;

    private final @NonNull TransactionTemplateAsync asyncTemplate;

    Mono<EvaluationStarterSignals> getSignals(@NonNull UUID projectId, @NonNull UUID idFrom, @NonNull UUID idTo) {
        return Mono.zip(traceSignals(projectId, idFrom, idTo), spanSignals(projectId, idFrom, idTo))
                .map(tuple -> tuple.getT2().toBuilder()
                        .traces(tuple.getT1().traces())
                        .errorTraces(tuple.getT1().errorTraces())
                        .multiTurnThreads(tuple.getT1().multiTurnThreads())
                        .build());
    }

    private Mono<EvaluationStarterSignals> traceSignals(UUID projectId, UUID idFrom, UUID idTo) {
        return asyncTemplate.nonTransaction(connection -> makeMonoContextAware((userName, workspaceId) -> {
            var template = getSTWithLogComment(TRACE_SIGNALS, "evaluation_starter_trace_signals", workspaceId,
                    userName, projectId);
            var statement = connection.createStatement(template.render())
                    .bind("workspace_id", workspaceId)
                    .bind("project_id", projectId.toString())
                    .bind("id_from", idFrom.toString())
                    .bind("id_to", idTo.toString());
            Segment segment = startSegment("traces", "Clickhouse", "evaluationStarterTraceSignals");
            return Mono.from(statement.execute())
                    .doFinally(signalType -> endSegment(segment))
                    .flatMapMany(result -> result.map((row, metadata) -> EvaluationStarterSignals.builder()
                            .traces(row.get("traces", Long.class))
                            .errorTraces(row.get("error_traces", Long.class))
                            .multiTurnThreads(row.get("multi_turn_threads", Long.class))
                            .build()))
                    .singleOrEmpty()
                    .defaultIfEmpty(EvaluationStarterSignals.builder().build());
        }));
    }

    private Mono<EvaluationStarterSignals> spanSignals(UUID projectId, UUID idFrom, UUID idTo) {
        return asyncTemplate.nonTransaction(connection -> makeMonoContextAware((userName, workspaceId) -> {
            var template = getSTWithLogComment(SPAN_SIGNALS, "evaluation_starter_span_signals", workspaceId,
                    userName, projectId);
            var statement = connection.createStatement(template.render())
                    .bind("workspace_id", workspaceId)
                    .bind("project_id", projectId.toString())
                    .bind("id_from", idFrom.toString())
                    .bind("id_to", idTo.toString());
            Segment segment = startSegment("spans", "Clickhouse", "evaluationStarterSpanSignals");
            return Mono.from(statement.execute())
                    .doFinally(signalType -> endSegment(segment))
                    .flatMapMany(result -> result.map((row, metadata) -> EvaluationStarterSignals.builder()
                            .toolSpans(row.get("tool_spans", Long.class))
                            .failedToolSpans(row.get("failed_tool_spans", Long.class))
                            .llmSpans(row.get("llm_spans", Long.class))
                            .models(row.get("models", Long.class))
                            .build()))
                    .singleOrEmpty()
                    .defaultIfEmpty(EvaluationStarterSignals.builder().build());
        }));
    }
}
