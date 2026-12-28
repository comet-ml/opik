package com.comet.opik.domain;

import com.comet.opik.api.EvaluationStarter;
import com.comet.opik.api.EvaluationStarterGuide.Candidate;
import com.comet.opik.api.EvaluationStarterGuide.Signal;
import com.comet.opik.infrastructure.db.TransactionTemplateAsync;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import reactor.core.publisher.Mono;

import java.util.List;
import java.util.UUID;

import static com.comet.opik.infrastructure.FilterUtils.getSTWithLogComment;
import static com.comet.opik.infrastructure.instrumentation.InstrumentAsyncUtils.Segment;
import static com.comet.opik.infrastructure.instrumentation.InstrumentAsyncUtils.endSegment;
import static com.comet.opik.infrastructure.instrumentation.InstrumentAsyncUtils.startSegment;
import static com.comet.opik.utils.AsyncUtils.makeMonoContextAware;

/**
 * Recent traces worth reading first for a starter. Bounded and filtered as {@link EvaluationStarterSignalDAO}, so what
 * is listed is what the offer counted there. The open Diagnostics issues the offer also counts are not listed; the
 * guide's text points to them. Ids only: a trace's content is read through the trace API, which masks it.
 */
@Singleton
@RequiredArgsConstructor(onConstructor_ = @Inject)
class EvaluationStarterCandidateDAO {

    private static final int MAX_CANDIDATES = 30;
    // Leaves room for 'recent' traces, to compare with. Those are not capped: each is its own group in the LIMIT BY.
    private static final int MAX_PER_SIGNAL = 15;
    // Lower where two signals come before 'recent', or they would fill the list between them.
    private static final int MAX_PER_TOOL_SIGNAL = 10;

    private static final String CANDIDATES = """
            SELECT id, signal<if(turns)>, thread_id<endif>
            FROM (
                SELECT
                    id,
                    <if(errors)>
                    if(error_info != '', 'error', 'recent') AS signal
                    <elseif(tools)>
                    multiIf(failed_calls > 0, 'failed_tool_call', calls > 0, 'tool_call', 'recent') AS signal
                    <elseif(turns)>
                    'later_turn' AS signal,
                    thread_id,
                    row_number() OVER (PARTITION BY thread_id ORDER BY start_time ASC, id ASC) AS turn,
                    row_number() OVER (PARTITION BY thread_id ORDER BY start_time DESC, id DESC) AS turn_from_end
                    <else>
                    'recent' AS signal
                    <endif>
                FROM (
                    SELECT id, thread_id, start_time, error_info, source
                    FROM traces
                    WHERE workspace_id = :workspace_id
                    AND project_id = :project_id
                    AND id >= :id_from
                    AND id \\<= :id_to
                    ORDER BY (workspace_id, project_id, id) DESC, last_updated_at DESC
                    LIMIT 1 BY id
                ) AS recent_traces
                <if(tools)>
                LEFT JOIN (
                    SELECT trace_id, count() AS calls, countIf(error_info != '') AS failed_calls
                    FROM (
                        SELECT id, trace_id, type, error_info, source
                        FROM spans
                        WHERE workspace_id = :workspace_id
                        AND project_id = :project_id
                        AND id >= :id_from
                        AND id \\<= :id_to
                        ORDER BY (workspace_id, project_id, trace_id, parent_span_id, id) DESC, last_updated_at DESC
                        LIMIT 1 BY id
                    )
                    WHERE type = 'tool'
                    AND source IN ('sdk', 'unknown')
                    GROUP BY trace_id
                ) AS tool_calls ON tool_calls.trace_id = recent_traces.id
                <endif>
                WHERE source IN ('sdk', 'unknown')
                <if(turns)>AND thread_id != ''<endif>
            )
            <if(turns)>WHERE turn > 1 AND turn_from_end = 1<endif>
            ORDER BY indexOf(['error', 'failed_tool_call', 'tool_call', 'later_turn', 'recent'], signal) ASC, id DESC
            <if(mixed)>LIMIT :max_per_signal BY signal, if(signal = 'recent', toString(id), '')<endif>
            LIMIT :max_candidates
            SETTINGS log_comment = '<log_comment>'
            """;

    private final @NonNull TransactionTemplateAsync asyncTemplate;

    Mono<List<Candidate>> find(@NonNull EvaluationStarter starter, @NonNull UUID projectId, @NonNull UUID idFrom,
            @NonNull UUID idTo) {
        boolean errors = starter == EvaluationStarter.FIND_AND_FIX;
        // For grounded: what a tool returned is what an answer is checked against.
        boolean tools = starter == EvaluationStarter.RIGHT_TOOLS || starter == EvaluationStarter.GROUNDED;
        boolean turns = starter == EvaluationStarter.REMEMBERS;
        boolean mixed = errors || tools;
        return asyncTemplate.nonTransaction(connection -> makeMonoContextAware((userName, workspaceId) -> {
            var template = getSTWithLogComment(CANDIDATES, "evaluation_starter_candidates", workspaceId, userName,
                    projectId);
            template.add("errors", errors);
            template.add("tools", tools);
            template.add("turns", turns);
            template.add("mixed", mixed);
            var statement = connection.createStatement(template.render())
                    .bind("workspace_id", workspaceId)
                    .bind("project_id", projectId.toString())
                    .bind("id_from", idFrom.toString())
                    .bind("id_to", idTo.toString())
                    .bind("max_candidates", MAX_CANDIDATES);
            if (mixed) {
                statement.bind("max_per_signal", tools ? MAX_PER_TOOL_SIGNAL : MAX_PER_SIGNAL);
            }
            Segment segment = startSegment("traces", "Clickhouse", "evaluationStarterCandidates");
            return Mono.from(statement.execute())
                    .doFinally(signalType -> endSegment(segment))
                    .flatMapMany(result -> result.map((row, metadata) -> Candidate.builder()
                            .traceId(row.get("id", UUID.class))
                            .signal(Signal.fromString(row.get("signal", String.class)))
                            .threadId(turns ? row.get("thread_id", String.class) : null)
                            .build()))
                    .collectList();
        }));
    }
}
