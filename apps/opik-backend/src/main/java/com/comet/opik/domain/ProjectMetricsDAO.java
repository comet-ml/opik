package com.comet.opik.domain;

import com.comet.opik.api.InstantToUUIDMapper;
import com.comet.opik.api.TimeInterval;
import com.comet.opik.api.filter.Filter;
import com.comet.opik.api.metrics.BreakdownField;
import com.comet.opik.api.metrics.BreakdownQueryBuilder;
import com.comet.opik.api.metrics.MetricType;
import com.comet.opik.api.metrics.ProjectMetricRequest;
import com.comet.opik.domain.filter.FilterQueryBuilder;
import com.comet.opik.domain.filter.FilterStrategy;
import com.comet.opik.infrastructure.FilterUtils;
import com.comet.opik.infrastructure.OpikConfiguration;
import com.comet.opik.infrastructure.db.TransactionTemplateAsync;
import com.comet.opik.infrastructure.instrumentation.InstrumentAsyncUtils;
import com.comet.opik.utils.RowUtils;
import com.google.inject.ImplementedBy;
import io.r2dbc.spi.Connection;
import io.r2dbc.spi.Result;
import io.r2dbc.spi.Row;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import jakarta.ws.rs.BadRequestException;
import lombok.Builder;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.reactivestreams.Publisher;
import org.stringtemplate.v4.ST;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Stream;

import static com.comet.opik.api.metrics.BreakdownQueryBuilder.getBreakdownGroupExpression;
import static com.comet.opik.domain.SpanMetricsQueries.SPAN_FILTERED_PREFIX;
import static com.comet.opik.domain.SpanMetricsQueries.TOKEN_USAGE_NAMES;
import static com.comet.opik.infrastructure.FilterUtils.getSTWithLogComment;
import static com.comet.opik.infrastructure.instrumentation.InstrumentAsyncUtils.endSegment;
import static com.comet.opik.infrastructure.instrumentation.InstrumentAsyncUtils.startSegment;
import static com.comet.opik.utils.AsyncUtils.makeMonoContextAware;

@ImplementedBy(ProjectMetricsDAOImpl.class)
public interface ProjectMetricsDAO {
    String NAME_TRACES = "traces";
    String NAME_THREADS = "threads";
    String NAME_COST = "cost";
    String NAME_GUARDRAILS_FAILED_COUNT = "failed";
    String NAME_TRACE_AVERAGE_DURATION = "trace_average_duration";
    String NAME_TRACE_ERROR_RATE = "trace_error_rate";
    String NAME_SPAN_AVERAGE_DURATION = "span_average_duration";
    String NAME_SPAN_COST = "span_cost";
    String NAME_SPAN_ERROR_RATE = "span_error_rate";
    String NAME_THREAD_AVERAGE_DURATION = "thread_average_duration";
    String NAME_THREAD_COST = "thread_cost";

    String TRACE_DURATION_PREFIX = "duration";
    String THREAD_DURATION_PREFIX = "thread_duration";
    String SPAN_DURATION_PREFIX = "span_duration";
    String P50 = "p50";
    String P90 = "p90";
    String P99 = "p99";
    String NAME_TRACE_DURATION_P50 = String.join(".", TRACE_DURATION_PREFIX, P50);
    String NAME_TRACE_DURATION_P90 = String.join(".", TRACE_DURATION_PREFIX, P90);
    String NAME_TRACE_DURATION_P99 = String.join(".", TRACE_DURATION_PREFIX, P99);
    String NAME_THREAD_DURATION_P50 = String.join(".", THREAD_DURATION_PREFIX, P50);
    String NAME_THREAD_DURATION_P90 = String.join(".", THREAD_DURATION_PREFIX, P90);
    String NAME_THREAD_DURATION_P99 = String.join(".", THREAD_DURATION_PREFIX, P99);

    /**
     * Represents a single data point entry for metrics.
     *
     * @param name      The metric name (e.g., "cost", "duration.p50", feedback score name)
     * @param time      The time bucket for this data point
     * @param value     The metric value
     * @param groupName The breakdown group name (null if no breakdown is applied)
     */
    @Builder
    record Entry(String name, Instant time, Number value, String groupName) {

        /**
         * Constructor for backward compatibility when no breakdown is used.
         */
        public Entry(String name, Instant time, Number value) {
            this(name, time, value, null);
        }
    }

    Mono<List<Entry>> getDuration(UUID projectId, ProjectMetricRequest request);

    Mono<List<Entry>> getTraceCount(UUID projectId, ProjectMetricRequest request);

    Mono<List<Entry>> getThreadCount(UUID projectId, ProjectMetricRequest request);

    Mono<List<Entry>> getThreadDuration(UUID projectId, ProjectMetricRequest request);

    Mono<List<Entry>> getFeedbackScores(UUID projectId, ProjectMetricRequest request);

    Mono<List<Entry>> getThreadFeedbackScores(UUID projectId, ProjectMetricRequest request);

    Mono<List<Entry>> getTokenUsage(UUID projectId, ProjectMetricRequest request);

    Mono<List<Entry>> getCost(UUID projectId, ProjectMetricRequest request);

    Mono<List<Entry>> getGuardrailsFailedCount(UUID projectId, ProjectMetricRequest request);

    Mono<BigDecimal> getTotalCost(List<UUID> projectIds, Instant startTime, Instant endTime);

    Mono<BigDecimal> getAverageDuration(List<UUID> projectIds, Instant startTime, Instant endTime);

    Mono<BigDecimal> getTotalTraceErrors(List<UUID> projectIds, Instant startTime, Instant endTime);

    Mono<BigDecimal> getAverageFeedbackScore(List<UUID> projectIds, Instant startTime, Instant endTime,
            EntityType entityType, String feedbackScoreName);

    Mono<List<Entry>> getSpanDuration(UUID projectId, ProjectMetricRequest request);

    Mono<List<Entry>> getSpanCount(UUID projectId, ProjectMetricRequest request);

    Mono<List<Entry>> getSpanTokenUsage(UUID projectId, ProjectMetricRequest request);

    Mono<List<Entry>> getSpanFeedbackScores(UUID projectId, ProjectMetricRequest request);

    Mono<List<Entry>> getTraceAverageDuration(UUID projectId, ProjectMetricRequest request);

    Mono<List<Entry>> getTraceErrorRate(UUID projectId, ProjectMetricRequest request);

    Mono<List<Entry>> getSpanAverageDuration(UUID projectId, ProjectMetricRequest request);

    Mono<List<Entry>> getSpanCost(UUID projectId, ProjectMetricRequest request);

    Mono<List<Entry>> getSpanErrorRate(UUID projectId, ProjectMetricRequest request);

    Mono<List<Entry>> getThreadAverageDuration(UUID projectId, ProjectMetricRequest request);

    Mono<List<Entry>> getThreadCost(UUID projectId, ProjectMetricRequest request);

    Mono<List<String>> getProjectTokenUsageNames(String workspaceId, UUID projectId);

    /** Whether the metric reads {@code trace_filters}: thread and span metrics read only their own filters. */
    static boolean readsTraceFilters(@NonNull MetricType metricType) {
        return !ProjectMetricsDAOImpl.THREAD_METRICS.contains(metricType)
                && !ProjectMetricsDAOImpl.SPAN_TIME_METRICS.contains(metricType);
    }
}

@Slf4j
@Singleton
@RequiredArgsConstructor(onConstructor_ = @Inject)
class ProjectMetricsDAOImpl implements ProjectMetricsDAO {

    private final @NonNull TransactionTemplateAsync template;
    private final @NonNull FilterQueryBuilder filterQueryBuilder;
    private final @NonNull InstantToUUIDMapper instantToUUIDMapper;
    private final @NonNull OpikConfiguration configuration;

    private static final Map<TimeInterval, String> INTERVAL_TO_SQL = Map.of(
            TimeInterval.WEEKLY, "toIntervalWeek(1)",
            TimeInterval.DAILY, "toIntervalDay(1)",
            TimeInterval.HOURLY, "toIntervalHour(1)");

    private static final String PROJECT_METRIC_QUERY_NAME_PREFIX = "ProjectMetrics_";
    private static final String ALERT_METRIC_QUERY_NAME_PREFIX = "AlertMetrics_";

    private static final String TRACE_FILTERED_PREFIX = """
            WITH feedback_scores_deduped AS (
                SELECT workspace_id,
                       project_id,
                       entity_id,
                       name,
                       value,
                       last_updated_at,
                       author,
                       source_queue_id
                FROM (
                    SELECT workspace_id,
                           project_id,
                           entity_id,
                           name,
                           value,
                           last_updated_at,
                           last_updated_by AS author,
                           CAST('' AS FixedString(36)) AS source_queue_id
                    FROM feedback_scores
                    WHERE entity_type = 'trace'
                      AND workspace_id = :workspace_id
                      AND project_id = :project_id
                      <if(uuid_from_time)> AND entity_id >= :uuid_from_time<endif>
                      <if(uuid_to_time)> AND entity_id \\<= :uuid_to_time<endif>
                    UNION ALL
                    SELECT workspace_id,
                           project_id,
                           entity_id,
                           name,
                           value,
                           last_updated_at,
                           author,
                           source_queue_id
                    FROM authored_feedback_scores
                    WHERE entity_type = 'trace'
                      AND workspace_id = :workspace_id
                      AND project_id = :project_id
                      <if(uuid_from_time)> AND entity_id >= :uuid_from_time<endif>
                      <if(uuid_to_time)> AND entity_id \\<= :uuid_to_time<endif>
                )
                ORDER BY last_updated_at DESC
                LIMIT 1 BY workspace_id, project_id, entity_id, name, author, source_queue_id
             ), feedback_scores_final AS (
                SELECT
                    workspace_id,
                    project_id,
                    entity_id,
                    name,
                    if(count() = 1, any(value), toDecimal64(avg(value), 9)) AS value,
                    max(last_updated_at) AS last_updated_at
                FROM feedback_scores_deduped
                GROUP BY workspace_id, project_id, entity_id, name
            ), guardrails_agg AS (
                SELECT
                    entity_id,
                    if(sum(failed) > 0, 'failed', 'passed') AS guardrails_result
                FROM (
                      SELECT
                          workspace_id,
                          project_id,
                          entity_id,
                          id,
                          result = 'failed' AS failed
                      FROM guardrails
                      WHERE entity_type = 'trace'
                      AND workspace_id = :workspace_id
                      AND project_id = :project_id
                      ORDER BY (workspace_id, project_id, entity_type, entity_id, id) DESC, last_updated_at DESC
                      LIMIT 1 BY entity_id, id
                )
                GROUP BY workspace_id, project_id, entity_id
            ),
            <if(feedback_scores_empty_filters)>
             fsc AS (SELECT entity_id, COUNT(entity_id) AS feedback_scores_count
                 FROM (
                    SELECT *
                    FROM feedback_scores_final
                    ORDER BY (workspace_id, project_id, entity_id, name) DESC, last_updated_at DESC
                    LIMIT 1 BY entity_id, name
                 )
                 GROUP BY entity_id
                 HAVING <feedback_scores_empty_filters>
            ),
            <endif>
            traces_filtered AS (
                SELECT
                    id,
                    UUIDv7ToDateTime(toUUID(id)) as trace_time,
                    duration,
                    error_info
                    <if(group_expression)>,
                    project_id,
                    tags,
                    metadata,
                    name
                    <endif>
                FROM (
                    SELECT
                        id,
                        duration,
                        error_info
                        <if(group_expression)>,
                        project_id,
                        tags,
                        metadata,
                        name
                        <endif>
                    FROM traces FINAL
                    <if(guardrails_filters)>
                    LEFT JOIN guardrails_agg gagg ON gagg.entity_id = traces.id
                    <endif>
                    <if(feedback_scores_empty_filters)>
                    LEFT JOIN fsc ON fsc.entity_id = traces.id
                    <endif>
                    WHERE project_id = :project_id
                    AND workspace_id = :workspace_id
                    <if(uuid_from_time)> AND id >= :uuid_from_time
                    AND (toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1)))
                        >= (toDate32(UUIDv7ToDateTime(toUUID(:uuid_from_time), 'UTC')) - toIntervalDay(toDayOfWeek(UUIDv7ToDateTime(toUUID(:uuid_from_time), 'UTC'), 1)))<endif>
                    <if(uuid_to_time)> AND id \\<= :uuid_to_time
                    AND (toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1)))
                        \\<= (toDate32(UUIDv7ToDateTime(toUUID(:uuid_to_time), 'UTC')) - toIntervalDay(toDayOfWeek(UUIDv7ToDateTime(toUUID(:uuid_to_time), 'UTC'), 1)))<endif>
                    <if(trace_filters)> AND <trace_filters> <endif>
                    <if(topic_no_match)> AND 0 <endif>
                    <if(topic_filters)>
                    AND id IN (
                        SELECT trace_id
                        FROM (
                            SELECT trace_id, if(topic_id IN :topic_live_ids, topic_id, :topic_other_id) AS topic
                            FROM (
                                SELECT trace_id, topic_id, is_deleted
                                FROM trace_topics
                                WHERE workspace_id = :workspace_id
                                AND project_id = :topic_project_id
                                AND trace_id >= :uuid_from_time
                                AND (toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1)))
                                    >= (toDate32(UUIDv7ToDateTime(toUUID(:uuid_from_time), 'UTC')) - toIntervalDay(toDayOfWeek(UUIDv7ToDateTime(toUUID(:uuid_from_time), 'UTC'), 1)))
                                <if(uuid_to_time)> AND trace_id \\<= :uuid_to_time
                                    AND (toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1)))
                                        \\<= (toDate32(UUIDv7ToDateTime(toUUID(:uuid_to_time), 'UTC')) - toIntervalDay(toDayOfWeek(UUIDv7ToDateTime(toUUID(:uuid_to_time), 'UTC'), 1))) <endif>
                                ORDER BY workspace_id, project_id, trace_id, last_updated_at DESC, source = 'run' DESC
                                LIMIT 1 BY workspace_id, project_id, trace_id
                            )
                            WHERE is_deleted = 0
                        )
                        WHERE <topic_filters>
                    )
                    <endif>
                    <if(trace_feedback_scores_filters)>
                    AND id in (
                        SELECT
                            entity_id
                        FROM (
                            SELECT *
                            FROM feedback_scores_final
                            ORDER BY (workspace_id, project_id, entity_id, name) DESC, last_updated_at DESC
                            LIMIT 1 BY entity_id, name
                        )
                        GROUP BY entity_id
                        HAVING <trace_feedback_scores_filters>
                    )
                    <endif>
                    <if(feedback_scores_empty_filters)>
                    AND fsc.feedback_scores_count = 0
                    <endif>
                ) AS t
            )
            """;

    private static final String THREAD_FILTERED_PREFIX = """
            WITH traces_final AS (
                SELECT
                    *
                FROM traces FINAL
                WHERE workspace_id = :workspace_id
                AND project_id = :project_id
                AND thread_id \\<> ''
                -- Source/environment chips filter each trace, not the thread row, so a thread with mixed traces aggregates only its matching ones,
                -- as the thread list does (ThreadDAO traces_final_ids). A thread-row filter would count such threads whole and drift from the list.
                <if(trace_filters)> AND <trace_filters> <endif>
                <if(uuid_from_time)> AND id >= :uuid_from_time
                    AND (toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1)))
                        >= (toDate32(UUIDv7ToDateTime(toUUID(:uuid_from_time), 'UTC')) - toIntervalDay(toDayOfWeek(UUIDv7ToDateTime(toUUID(:uuid_from_time), 'UTC'), 1)))<endif>
                <if(uuid_to_time)> AND id \\<= :uuid_to_time
                    AND (toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1)))
                        \\<= (toDate32(UUIDv7ToDateTime(toUUID(:uuid_to_time), 'UTC')) - toIntervalDay(toDayOfWeek(UUIDv7ToDateTime(toUUID(:uuid_to_time), 'UTC'), 1)))<endif>
            ), trace_threads_final AS (
                SELECT
                    workspace_id,
                    project_id,
                    thread_id,
                    id as thread_model_id,
                    status,
                    tags,
                    created_by,
                    last_updated_by,
                    created_at,
                    last_updated_at
                FROM trace_threads FINAL
                WHERE workspace_id = :workspace_id
                AND project_id = :project_id
                -- Deliberately not narrowed by the window. Membership comes from the traces joined below, not from this row's id: the
                -- row id is when the row was written, which a backfill or the now() fallback in TraceThreadIdService puts outside the
                -- traces' window. The sort key starts with thread_id, so a row id range skips no granules, and a thread_id set built
                -- from the window's traces was measured as a net cost: an extra traces scan for no memory saved (OPIK-8335).
            ), feedback_scores_deduped AS (
                SELECT workspace_id,
                       project_id,
                       entity_id,
                       name,
                       value,
                       last_updated_at,
                       author,
                       source_queue_id
                FROM (
                    SELECT
                        workspace_id,
                        project_id,
                        entity_id,
                        name,
                        value,
                        last_updated_at,
                        last_updated_by AS author,
                        CAST('' AS FixedString(36)) AS source_queue_id
                    FROM feedback_scores
                    WHERE entity_type = 'thread'
                       AND workspace_id = :workspace_id
                       AND project_id = :project_id
                       AND entity_id IN (SELECT thread_model_id FROM trace_threads_final)
                    UNION ALL
                    SELECT workspace_id,
                           project_id,
                           entity_id,
                           name,
                           value,
                           last_updated_at,
                           author,
                           source_queue_id
                    FROM authored_feedback_scores
                    WHERE entity_type = 'thread'
                       AND workspace_id = :workspace_id
                       AND project_id = :project_id
                       AND entity_id IN (SELECT thread_model_id FROM trace_threads_final)
                )
                ORDER BY last_updated_at DESC
                LIMIT 1 BY workspace_id, project_id, entity_id, name, author, source_queue_id
            ), feedback_scores_final AS (
                SELECT
                    workspace_id,
                    project_id,
                    entity_id,
                    name,
                    if(count() = 1, any(value), toDecimal64(avg(value), 9)) AS value,
                    max(last_updated_at) AS last_updated_at
                FROM feedback_scores_deduped
                GROUP BY workspace_id, project_id, entity_id, name
            ),
            <if(annotation_queue_filters)>
            thread_annotation_queue_ids AS (
                 SELECT thread_id,
                        groupArray(id) AS annotation_queue_ids
                 FROM (
                    SELECT DISTINCT aq.id as id, aqi.item_id as thread_id
                    FROM annotation_queue_items aqi
                    JOIN annotation_queues aq ON aq.id = aqi.queue_id
                    WHERE aq.scope = 'thread'
                      AND workspace_id = :workspace_id
                      AND project_id = :project_id
                 ) AS annotation_queue_ids_with_thread_id
                 GROUP BY thread_id
            ),
            <endif>
            <if(thread_feedback_scores_empty_filters)>
               fsc AS (SELECT entity_id, COUNT(entity_id) AS feedback_scores_count
                 FROM (
                    SELECT *
                    FROM feedback_scores_final
                    ORDER BY (workspace_id, project_id, entity_id, name) DESC, last_updated_at DESC
                    LIMIT 1 BY entity_id, name
                 )
                 GROUP BY entity_id
                 HAVING <thread_feedback_scores_empty_filters>
            ),
            <endif>
            threads_filtered AS (
                SELECT
                    t.workspace_id as workspace_id,
                    t.project_id as project_id,
                    t.id as id,
                    -- Placed by its first in-window trace id, not start_time: membership is decided on trace ids, so a start_time
                    -- before the window (ids minted at ingest by a backfill) would drop a thread the thread list shows.
                    UUIDv7ToDateTime(toUUID(t.first_trace_id)) as thread_time,
                    t.end_time as end_time,
                    t.duration as duration,
                    t.first_message as first_message,
                    t.last_message as last_message,
                    t.number_of_messages as number_of_messages,
                    if(tt.created_by = '', t.created_by, tt.created_by) as created_by,
                    if(tt.last_updated_by = '', t.last_updated_by, tt.last_updated_by) as last_updated_by,
                    if(tt.last_updated_at == toDateTime64(0, 6, 'UTC'), t.last_updated_at, tt.last_updated_at) as last_updated_at,
                    if(tt.created_at = toDateTime64(0, 9, 'UTC'), t.created_at, tt.created_at) as created_at,
                    if(tt.status = 'unknown', 'active', tt.status) as status,
                    if(LENGTH(CAST(tt.thread_model_id AS Nullable(String))) > 0, tt.thread_model_id, NULL) as thread_model_id,
                    tt.tags as tags
                FROM (
                    SELECT
                        t.thread_id as id,
                        t.workspace_id as workspace_id,
                        t.project_id as project_id,
                        min(t.id) as first_trace_id,
                        minIf(t.start_time, notEquals(t.start_time, toDateTime64('1970-01-01 00:00:00.000', 9))) as start_time,
                        maxIf(t.end_time, notEquals(t.start_time, toDateTime64('1970-01-01 00:00:00.000', 9))) as end_time,
                        if(maxIf(t.end_time, notEquals(t.start_time, toDateTime64('1970-01-01 00:00:00.000', 9))) IS NOT NULL AND notEquals(maxIf(t.end_time, notEquals(t.start_time, toDateTime64('1970-01-01 00:00:00.000', 9))), toDateTime64('1970-01-01 00:00:00.000', 9)) AND minIf(t.start_time, notEquals(t.start_time, toDateTime64('1970-01-01 00:00:00.000', 9))) IS NOT NULL
                               AND notEquals(minIf(t.start_time, notEquals(t.start_time, toDateTime64('1970-01-01 00:00:00.000', 9))), toDateTime64('1970-01-01 00:00:00.000', 9)),
                           (dateDiff('microsecond', minIf(t.start_time, notEquals(t.start_time, toDateTime64('1970-01-01 00:00:00.000', 9))), maxIf(t.end_time, notEquals(t.start_time, toDateTime64('1970-01-01 00:00:00.000', 9)))) / 1000.0),
                           NULL) AS duration,
                        -- Update-before-create placeholders carry the sentinel start time, so they are skipped while the thread has a real trace.
                        -- A thread made only of placeholders falls back to them and still shows what the updates carried.
                        countIf(notEquals(t.start_time, toDateTime64('1970-01-01 00:00:00.000', 9))) > 0 as has_non_sentinel_trace,
                        <if(truncate)> replaceRegexpAll(if(has_non_sentinel_trace, argMinIf(t.input, t.start_time, notEquals(t.start_time, toDateTime64('1970-01-01 00:00:00.000', 9))), argMin(t.input, t.start_time)), '<truncate>', '"[image]"') as first_message <else> if(has_non_sentinel_trace, argMinIf(t.input, t.start_time, notEquals(t.start_time, toDateTime64('1970-01-01 00:00:00.000', 9))), argMin(t.input, t.start_time)) as first_message<endif>,
                        <if(truncate)> replaceRegexpAll(if(has_non_sentinel_trace, argMaxIf(t.output, nullIf(t.end_time, toDateTime64('1970-01-01 00:00:00.000', 9)), notEquals(t.start_time, toDateTime64('1970-01-01 00:00:00.000', 9))), argMax(t.output, nullIf(t.end_time, toDateTime64('1970-01-01 00:00:00.000', 9)))), '<truncate>', '"[image]"') as last_message <else> if(has_non_sentinel_trace, argMaxIf(t.output, nullIf(t.end_time, toDateTime64('1970-01-01 00:00:00.000', 9)), notEquals(t.start_time, toDateTime64('1970-01-01 00:00:00.000', 9))), argMax(t.output, nullIf(t.end_time, toDateTime64('1970-01-01 00:00:00.000', 9)))) as last_message<endif>,
                        count(DISTINCT t.id) * 2 as number_of_messages,
                        max(t.last_updated_at) as last_updated_at,
                        argMax(t.last_updated_by, t.last_updated_at) as last_updated_by,
                        argMin(t.created_by, t.created_at) as created_by,
                        min(t.created_at) as created_at
                    FROM traces_final AS t
                    GROUP BY
                        t.workspace_id, t.project_id, t.thread_id
                ) AS t
                JOIN trace_threads_final AS tt ON t.id = tt.thread_id
                <if(annotation_queue_filters)>
                LEFT JOIN thread_annotation_queue_ids as ttaqi ON ttaqi.thread_id = tt.thread_model_id
                <endif>
                WHERE workspace_id = :workspace_id
                <if(thread_feedback_scores_filters)>
                AND thread_model_id IN (
                    SELECT
                        entity_id
                    FROM (
                        SELECT *
                        FROM feedback_scores_final
                        ORDER BY (workspace_id, project_id, entity_id, name) DESC, last_updated_at DESC
                        LIMIT 1 BY entity_id, name
                    )
                    GROUP BY entity_id
                    HAVING <thread_feedback_scores_filters>
                )
                <endif>
                <if(thread_feedback_scores_empty_filters)>
                AND (
                    thread_model_id IN (SELECT entity_id FROM fsc WHERE fsc.feedback_scores_count = 0)
                        OR
                    thread_model_id NOT IN (SELECT entity_id FROM fsc)
                )
                <endif>
                <if(trace_thread_filters)>AND<trace_thread_filters><endif>
                <if(annotation_queue_filters)> AND <annotation_queue_filters> <endif>
            )
            """;

    private static final String GET_TRACE_DURATION = """
            %s
            SELECT <bucket> AS bucket,
                   arrayMap(
                     v -> toDecimal64(
                            greatest(
                              least(if(isFinite(v), v, 0),  999999999.999999999),
                              -999999999.999999999
                            ),
                            9
                          ),
                     quantiles(0.5, 0.9, 0.99)(duration)
                   ) AS duration
            FROM traces_filtered
            GROUP BY bucket
            ORDER BY bucket
            <if(with_fill)>WITH FILL
                FROM <fill_from>
                TO <fill_to>
                STEP <step><endif>
            SETTINGS log_comment = '<log_comment>'<if(topic_filters)>, max_execution_time = <topic_max_execution_time>, max_memory_usage = <topic_max_memory_usage><endif>;
            """
            .formatted(TRACE_FILTERED_PREFIX);

    private static final String GET_TRACE_DURATION_WITH_BREAKDOWN = """
            %s
            SELECT
              bucket,
              group_name,
              toDecimal64(
                greatest(
                  least(if(isFinite(v), v, 0), 999999999.999999999),
                  -999999999.999999999
                ),
                9
              ) AS duration
            FROM
            (
              SELECT
                <bucket> AS bucket,
                <group_expression> AS group_name,
                quantile(<sub_metric>)(duration) AS v
              FROM traces_filtered t
              GROUP BY bucket, group_name
            )
            ORDER BY bucket, group_name
            SETTINGS log_comment = '<log_comment>'<if(topic_filters)>, max_execution_time = <topic_max_execution_time>, max_memory_usage = <topic_max_memory_usage><endif>;
            """
            .formatted(TRACE_FILTERED_PREFIX);

    private static final String GET_TRACE_COUNT = """
            %s
            SELECT <bucket> AS bucket,
                   count(DISTINCT id) as count
            FROM traces_filtered
            GROUP BY bucket
            ORDER BY bucket
            <if(with_fill)>WITH FILL
                FROM <fill_from>
                TO <fill_to>
                STEP <step><endif>
            SETTINGS log_comment = '<log_comment>'<if(topic_filters)>, max_execution_time = <topic_max_execution_time>, max_memory_usage = <topic_max_memory_usage><endif>;
            """
            .formatted(TRACE_FILTERED_PREFIX);

    private static final String GET_TRACE_COUNT_WITH_BREAKDOWN = """
            %s
            SELECT <bucket> AS bucket,
                   <group_expression> AS group_name,
                   count(DISTINCT id) as count
            FROM traces_filtered t
            GROUP BY bucket, group_name
            ORDER BY bucket, group_name
            SETTINGS log_comment = '<log_comment>'<if(topic_filters)>, max_execution_time = <topic_max_execution_time>, max_memory_usage = <topic_max_memory_usage><endif>;
            """
            .formatted(TRACE_FILTERED_PREFIX);

    private static final String GET_COST = """
            %s, spans_dedup AS (
                SELECT t.trace_time AS trace_time,
                       s.total_estimated_cost AS value
                FROM traces_filtered t
                JOIN (
                    SELECT
                        trace_id,
                        total_estimated_cost
                    FROM spans final
                    WHERE project_id = :project_id
                    AND workspace_id = :workspace_id
                    AND trace_id IN (SELECT id FROM traces_filtered)
                    <if(uuid_from_time)> AND id >= :uuid_from_time
                    AND (toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1)))
                        >= (toDate32(UUIDv7ToDateTime(toUUID(:uuid_from_time), 'UTC')) - toIntervalDay(toDayOfWeek(UUIDv7ToDateTime(toUUID(:uuid_from_time), 'UTC'), 1)))<endif>
                    <if(uuid_to_time)> AND id \\<= :uuid_to_time
                    AND (toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1)))
                        \\<= (toDate32(UUIDv7ToDateTime(toUUID(:uuid_to_time), 'UTC')) - toIntervalDay(toDayOfWeek(UUIDv7ToDateTime(toUUID(:uuid_to_time), 'UTC'), 1)))<endif>
                    <if(spans_partitioned)>
                    AND toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1))) IN (
                        SELECT DISTINCT toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1))) FROM spans
                        WHERE workspace_id = :workspace_id AND project_id = :project_id AND trace_id IN (SELECT id FROM traces_filtered)
                        <if(uuid_from_time)> AND toYYYYMMDD((toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1)))) >= toYYYYMMDD((toDate32(UUIDv7ToDateTime(toUUID(:uuid_from_time), 'UTC')) - toIntervalDay(toDayOfWeek(UUIDv7ToDateTime(toUUID(:uuid_from_time), 'UTC'), 1))))<endif><if(uuid_to_time)> AND toYYYYMMDD((toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1)))) \\<= toYYYYMMDD((toDate32(UUIDv7ToDateTime(toUUID(:uuid_to_time), 'UTC')) - toIntervalDay(toDayOfWeek(UUIDv7ToDateTime(toUUID(:uuid_to_time), 'UTC'), 1))))<endif>)
                    <endif>
                ) s ON s.trace_id = t.id
            )
            SELECT <bucket> AS bucket,
                    sum(value) AS value
            FROM spans_dedup
            GROUP BY bucket
            ORDER BY bucket
            <if(with_fill)>WITH FILL
                FROM <fill_from>
                TO <fill_to>
                STEP <step><endif>
            SETTINGS log_comment = '<log_comment>'<if(topic_filters)>, max_execution_time = <topic_max_execution_time>, max_memory_usage = <topic_max_memory_usage><endif>;
            """
            .formatted(TRACE_FILTERED_PREFIX);

    private static final String GET_COST_WITH_BREAKDOWN = """
            %s, spans_dedup AS (
                SELECT t.trace_time AS trace_time,
                       <group_expression> AS group_name,
                       s.total_estimated_cost AS value
                FROM traces_filtered t
                JOIN (
                    SELECT
                        trace_id,
                        total_estimated_cost
                    FROM spans final
                    WHERE project_id = :project_id
                    AND workspace_id = :workspace_id
                    AND trace_id IN (SELECT id FROM traces_filtered)
                    <if(uuid_from_time)> AND id >= :uuid_from_time
                    AND (toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1)))
                        >= (toDate32(UUIDv7ToDateTime(toUUID(:uuid_from_time), 'UTC')) - toIntervalDay(toDayOfWeek(UUIDv7ToDateTime(toUUID(:uuid_from_time), 'UTC'), 1)))<endif>
                    <if(uuid_to_time)> AND id \\<= :uuid_to_time
                    AND (toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1)))
                        \\<= (toDate32(UUIDv7ToDateTime(toUUID(:uuid_to_time), 'UTC')) - toIntervalDay(toDayOfWeek(UUIDv7ToDateTime(toUUID(:uuid_to_time), 'UTC'), 1)))<endif>
                    <if(spans_partitioned)>
                    AND toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1))) IN (
                        SELECT DISTINCT toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1))) FROM spans
                        WHERE workspace_id = :workspace_id AND project_id = :project_id AND trace_id IN (SELECT id FROM traces_filtered)
                        <if(uuid_from_time)> AND toYYYYMMDD((toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1)))) >= toYYYYMMDD((toDate32(UUIDv7ToDateTime(toUUID(:uuid_from_time), 'UTC')) - toIntervalDay(toDayOfWeek(UUIDv7ToDateTime(toUUID(:uuid_from_time), 'UTC'), 1))))<endif><if(uuid_to_time)> AND toYYYYMMDD((toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1)))) \\<= toYYYYMMDD((toDate32(UUIDv7ToDateTime(toUUID(:uuid_to_time), 'UTC')) - toIntervalDay(toDayOfWeek(UUIDv7ToDateTime(toUUID(:uuid_to_time), 'UTC'), 1))))<endif>)
                    <endif>
                ) s ON s.trace_id = t.id
            )
            SELECT <bucket> AS bucket,
                   group_name,
                   sum(value) AS value
            FROM spans_dedup
            GROUP BY bucket, group_name
            ORDER BY bucket, group_name
            SETTINGS log_comment = '<log_comment>'<if(topic_filters)>, max_execution_time = <topic_max_execution_time>, max_memory_usage = <topic_max_memory_usage><endif>;
            """
            .formatted(TRACE_FILTERED_PREFIX);

    private static final String GET_TOKEN_USAGE = """
            %s, spans_dedup AS (
                SELECT t.trace_time as trace_time,
                       name,
                       value
                FROM traces_filtered t
                JOIN (
                    SELECT
                        trace_id,
                        usage
                    FROM spans final
                    WHERE project_id = :project_id
                    AND workspace_id = :workspace_id
                    AND trace_id IN (SELECT id FROM traces_filtered)
                    <if(uuid_from_time)> AND id >= :uuid_from_time
                    AND (toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1)))
                        >= (toDate32(UUIDv7ToDateTime(toUUID(:uuid_from_time), 'UTC')) - toIntervalDay(toDayOfWeek(UUIDv7ToDateTime(toUUID(:uuid_from_time), 'UTC'), 1)))<endif>
                    <if(uuid_to_time)> AND id \\<= :uuid_to_time
                    AND (toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1)))
                        \\<= (toDate32(UUIDv7ToDateTime(toUUID(:uuid_to_time), 'UTC')) - toIntervalDay(toDayOfWeek(UUIDv7ToDateTime(toUUID(:uuid_to_time), 'UTC'), 1)))<endif>
                    <if(spans_partitioned)>
                    AND toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1))) IN (
                        SELECT DISTINCT toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1))) FROM spans
                        WHERE workspace_id = :workspace_id AND project_id = :project_id AND trace_id IN (SELECT id FROM traces_filtered)
                        <if(uuid_from_time)> AND toYYYYMMDD((toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1)))) >= toYYYYMMDD((toDate32(UUIDv7ToDateTime(toUUID(:uuid_from_time), 'UTC')) - toIntervalDay(toDayOfWeek(UUIDv7ToDateTime(toUUID(:uuid_from_time), 'UTC'), 1))))<endif><if(uuid_to_time)> AND toYYYYMMDD((toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1)))) \\<= toYYYYMMDD((toDate32(UUIDv7ToDateTime(toUUID(:uuid_to_time), 'UTC')) - toIntervalDay(toDayOfWeek(UUIDv7ToDateTime(toUUID(:uuid_to_time), 'UTC'), 1))))<endif>)
                    <endif>
                ) s ON s.trace_id = t.id
                ARRAY JOIN mapKeys(usage) AS name, mapValues(usage) AS value
                WHERE value > 0
            )
            SELECT <bucket> AS bucket,
                    name,
                    sum(value) AS value
            FROM spans_dedup
            GROUP BY name, bucket
            ORDER BY name, bucket
            <if(with_fill)>WITH FILL
                FROM <fill_from>
                TO <fill_to>
                STEP <step><endif>
            SETTINGS log_comment = '<log_comment>'<if(topic_filters)>, max_execution_time = <topic_max_execution_time>, max_memory_usage = <topic_max_memory_usage><endif>;
            """
            .formatted(TRACE_FILTERED_PREFIX);

    private static final String GET_TOKEN_USAGE_WITH_BREAKDOWN = """
            %s, spans_dedup AS (
                SELECT t.trace_time as trace_time,
                       <group_expression> AS group_name,
                       name,
                       value
                FROM traces_filtered t
                JOIN (
                    SELECT
                        trace_id,
                        usage
                    FROM spans final
                    WHERE project_id = :project_id
                    AND workspace_id = :workspace_id
                    AND trace_id IN (SELECT id FROM traces_filtered)
                    <if(uuid_from_time)> AND id >= :uuid_from_time
                    AND (toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1)))
                        >= (toDate32(UUIDv7ToDateTime(toUUID(:uuid_from_time), 'UTC')) - toIntervalDay(toDayOfWeek(UUIDv7ToDateTime(toUUID(:uuid_from_time), 'UTC'), 1)))<endif>
                    <if(uuid_to_time)> AND id \\<= :uuid_to_time
                    AND (toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1)))
                        \\<= (toDate32(UUIDv7ToDateTime(toUUID(:uuid_to_time), 'UTC')) - toIntervalDay(toDayOfWeek(UUIDv7ToDateTime(toUUID(:uuid_to_time), 'UTC'), 1)))<endif>
                    <if(spans_partitioned)>
                    AND toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1))) IN (
                        SELECT DISTINCT toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1))) FROM spans
                        WHERE workspace_id = :workspace_id AND project_id = :project_id AND trace_id IN (SELECT id FROM traces_filtered)
                        <if(uuid_from_time)> AND toYYYYMMDD((toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1)))) >= toYYYYMMDD((toDate32(UUIDv7ToDateTime(toUUID(:uuid_from_time), 'UTC')) - toIntervalDay(toDayOfWeek(UUIDv7ToDateTime(toUUID(:uuid_from_time), 'UTC'), 1))))<endif><if(uuid_to_time)> AND toYYYYMMDD((toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1)))) \\<= toYYYYMMDD((toDate32(UUIDv7ToDateTime(toUUID(:uuid_to_time), 'UTC')) - toIntervalDay(toDayOfWeek(UUIDv7ToDateTime(toUUID(:uuid_to_time), 'UTC'), 1))))<endif>)
                    <endif>
                ) s ON s.trace_id = t.id
                ARRAY JOIN mapKeys(usage) AS name, mapValues(usage) AS value
                WHERE value > 0
                AND name = :sub_metric
            )
            SELECT <bucket> AS bucket,
                    group_name,
                    sum(value) AS value
            FROM spans_dedup
            GROUP BY group_name, bucket
            ORDER BY group_name, bucket
            SETTINGS log_comment = '<log_comment>'<if(topic_filters)>, max_execution_time = <topic_max_execution_time>, max_memory_usage = <topic_max_memory_usage><endif>;
            """
            .formatted(TRACE_FILTERED_PREFIX);

    private static final String GET_FEEDBACK_SCORES = """
            %s, feedback_scores_deduplication AS (
                SELECT t.trace_time,
                        fs.name,
                        fs.value
                FROM feedback_scores_final fs
                JOIN traces_filtered t ON t.id = fs.entity_id
            )
            SELECT <bucket> AS bucket,
                    name,
                    nullIf(avg(value), 0) AS value
            FROM feedback_scores_deduplication
            GROUP BY name, bucket
            ORDER BY name, bucket
            <if(with_fill)>WITH FILL
                FROM <fill_from>
                TO <fill_to>
                STEP <step><endif>
            SETTINGS log_comment = '<log_comment>'<if(topic_filters)>, max_execution_time = <topic_max_execution_time>, max_memory_usage = <topic_max_memory_usage><endif>;
            """
            .formatted(TRACE_FILTERED_PREFIX);

    private static final String GET_FEEDBACK_SCORES_WITH_BREAKDOWN = """
            %s, feedback_scores_deduplication AS (
                SELECT t.trace_time,
                        <group_expression> AS group_name,
                        fs.name,
                        fs.value
                FROM feedback_scores_final fs
                JOIN traces_filtered t ON t.id = fs.entity_id
                WHERE fs.name = :sub_metric
            )
            SELECT <bucket> AS bucket,
                    group_name,
                    nullIf(avg(value), 0) AS value
            FROM feedback_scores_deduplication
            GROUP BY group_name, bucket
            ORDER BY group_name, bucket
            SETTINGS log_comment = '<log_comment>'<if(topic_filters)>, max_execution_time = <topic_max_execution_time>, max_memory_usage = <topic_max_memory_usage><endif>;
            """
            .formatted(TRACE_FILTERED_PREFIX);

    private static final String GET_GUARDRAILS_FAILED_COUNT = """
            %s
            SELECT <bucket> AS bucket,
                   count(DISTINCT g.id) AS failed_cnt
            FROM traces_filtered AS t
                JOIN guardrails AS g ON g.entity_id = t.id
            WHERE g.result = 'failed'
            GROUP BY bucket
            ORDER BY bucket
            <if(with_fill)>WITH FILL
                FROM <fill_from>
                TO <fill_to>
                STEP <step><endif>
            SETTINGS log_comment = '<log_comment>'<if(topic_filters)>, max_execution_time = <topic_max_execution_time>, max_memory_usage = <topic_max_memory_usage><endif>;
            """
            .formatted(TRACE_FILTERED_PREFIX);

    private static final String GET_GUARDRAILS_FAILED_COUNT_WITH_BREAKDOWN = """
            %s
            SELECT <bucket> AS bucket,
                   <group_expression> AS group_name,
                   count(DISTINCT g.id) AS failed_cnt
            FROM traces_filtered AS t
                JOIN guardrails AS g ON g.entity_id = t.id
            WHERE g.result = 'failed'
            GROUP BY bucket, group_name
            ORDER BY bucket, group_name
            SETTINGS log_comment = '<log_comment>'<if(topic_filters)>, max_execution_time = <topic_max_execution_time>, max_memory_usage = <topic_max_memory_usage><endif>;
            """
            .formatted(TRACE_FILTERED_PREFIX);

    private static final String GET_SPAN_FEEDBACK_SCORES = """
            %s, span_feedback_scores AS (
                SELECT s.span_time,
                        fs.name,
                        fs.value
                FROM feedback_scores_final fs
                JOIN spans_filtered s ON s.id = fs.entity_id
            )
            SELECT <bucket> AS bucket,
                    name,
                    nullIf(avg(value), 0) AS value
            FROM span_feedback_scores
            GROUP BY name, bucket
            ORDER BY name, bucket
            <if(with_fill)>WITH FILL
                FROM <fill_from>
                TO <fill_to>
                STEP <step><endif>
            SETTINGS log_comment = '<log_comment>';
            """.formatted(SPAN_FILTERED_PREFIX);

    private static final String GET_SPAN_FEEDBACK_SCORES_WITH_BREAKDOWN = """
            %s, span_feedback_scores AS (
                SELECT s.span_time,
                        <group_expression> AS group_name,
                        fs.name,
                        fs.value
                FROM feedback_scores_final fs
                JOIN spans_filtered s ON s.id = fs.entity_id
                WHERE fs.name = :sub_metric
            )
            SELECT <bucket> AS bucket,
                    group_name,
                    nullIf(avg(value), 0) AS value
            FROM span_feedback_scores
            GROUP BY group_name, bucket
            ORDER BY group_name, bucket
            SETTINGS log_comment = '<log_comment>';
            """.formatted(SPAN_FILTERED_PREFIX);

    private static final String GET_SPAN_DURATION = """
            %s
            SELECT <bucket> AS bucket,
                   arrayMap(
                     v -> toDecimal64(
                            greatest(
                              least(if(isFinite(v), v, 0),  999999999.999999999),
                              -999999999.999999999
                            ),
                            9
                          ),
                     quantiles(0.5, 0.9, 0.99)(duration)
                   ) AS duration
            FROM spans_filtered
            GROUP BY bucket
            ORDER BY bucket
            <if(with_fill)>WITH FILL
                FROM <fill_from>
                TO <fill_to>
                STEP <step><endif>
            SETTINGS log_comment = '<log_comment>';
            """.formatted(SPAN_FILTERED_PREFIX);

    private static final String GET_SPAN_DURATION_WITH_BREAKDOWN = """
            %s
            SELECT
              bucket,
              group_name,
              toDecimal64(
                greatest(
                  least(if(isFinite(v), v, 0), 999999999.999999999),
                  -999999999.999999999
                ),
                9
              ) AS duration
            FROM
            (
              SELECT
                <bucket> AS bucket,
                <group_expression> AS group_name,
                quantile(<sub_metric>)(duration) AS v
              FROM spans_filtered s
              GROUP BY bucket, group_name
            )
            ORDER BY bucket, group_name
            SETTINGS log_comment = '<log_comment>';
            """.formatted(SPAN_FILTERED_PREFIX);

    private static final String GET_SPAN_COUNT = """
            %s
            SELECT <bucket> AS bucket,
                   count(DISTINCT id) as count
            FROM spans_filtered
            GROUP BY bucket
            ORDER BY bucket
            <if(with_fill)>WITH FILL
                FROM <fill_from>
                TO <fill_to>
                STEP <step><endif>
            SETTINGS log_comment = '<log_comment>';
            """.formatted(SPAN_FILTERED_PREFIX);

    private static final String GET_SPAN_COUNT_WITH_BREAKDOWN = """
            %s
            SELECT <bucket> AS bucket,
                   <group_expression> AS group_name,
                   count(DISTINCT id) as count
            FROM spans_filtered s
            GROUP BY bucket, group_name
            ORDER BY bucket, group_name
            SETTINGS log_comment = '<log_comment>';
            """.formatted(SPAN_FILTERED_PREFIX);

    private static final String GET_SPAN_TOKEN_USAGE = """
            %s, spans_usage AS (
                SELECT span_time,
                       name,
                       value
                FROM spans_filtered s
                ARRAY JOIN mapKeys(usage) AS name, mapValues(usage) AS value
                WHERE value > 0
            )
            SELECT <bucket> AS bucket,
                    name,
                    sum(value) AS value
            FROM spans_usage
            GROUP BY name, bucket
            ORDER BY name, bucket
            <if(with_fill)>WITH FILL
                FROM <fill_from>
                TO <fill_to>
                STEP <step><endif>
            SETTINGS log_comment = '<log_comment>';
            """.formatted(SPAN_FILTERED_PREFIX);

    private static final String GET_SPAN_TOKEN_USAGE_WITH_BREAKDOWN = """
            %s, spans_usage AS (
                SELECT span_time,
                       <group_expression> AS group_name,
                       name,
                       value
                FROM spans_filtered s
                ARRAY JOIN mapKeys(usage) AS name, mapValues(usage) AS value
                WHERE value > 0
                AND name = :sub_metric
            )
            SELECT <bucket> AS bucket,
                    group_name,
                    sum(value) AS value
            FROM spans_usage
            GROUP BY group_name, bucket
            ORDER BY group_name, bucket
            SETTINGS log_comment = '<log_comment>';
            """.formatted(SPAN_FILTERED_PREFIX);

    private static final String GET_THREAD_FEEDBACK_SCORES = """
            %s, thread_feedback_scores AS (
                SELECT t.thread_time,
                        fs.name,
                        fs.value
                FROM feedback_scores_final fs
                JOIN (
                    SELECT
                        thread_model_id,
                        thread_time
                    FROM threads_filtered
                ) t ON t.thread_model_id = fs.entity_id
            )
            SELECT <bucket> AS bucket,
                    name,
                    nullIf(avg(value), 0) AS value
            FROM thread_feedback_scores
            GROUP BY name, bucket
            ORDER BY name, bucket
            <if(with_fill)>WITH FILL
                FROM <fill_from>
                TO <fill_to>
                STEP <step><endif>
            SETTINGS log_comment = '<log_comment>';
            """.formatted(THREAD_FILTERED_PREFIX);

    private static final String GET_THREAD_FEEDBACK_SCORES_WITH_BREAKDOWN = """
            %s, thread_feedback_scores AS (
                SELECT t.thread_time,
                        <group_expression> AS group_name,
                        fs.name,
                        fs.value
                FROM feedback_scores_final fs
                JOIN (
                    SELECT
                        thread_model_id,
                        thread_time,
                        tags,
                        project_id
                    FROM threads_filtered
                ) t ON t.thread_model_id = fs.entity_id
                WHERE fs.name = :sub_metric
            )
            SELECT <bucket> AS bucket,
                    group_name,
                    nullIf(avg(value), 0) AS value
            FROM thread_feedback_scores
            GROUP BY bucket, group_name
            ORDER BY bucket, group_name
            SETTINGS log_comment = '<log_comment>';
            """.formatted(THREAD_FILTERED_PREFIX);

    /**
     * Latest-version dedup instead of FINAL: alert windows hold few spans, so FINAL's per-part overhead dominated.
     * <p>
     * The window bounds trace_id only, so the spans' weeks come from {@code span_weeks}, which indexes them by trace,
     * or else from a key-only pre-pass over {@code spans}, which itself opens every week.
     */
    private static final String GET_TOTAL_COST = """
            SELECT
                sum(total_estimated_cost) AS total_cost
            FROM (
                SELECT id, total_estimated_cost
                FROM spans
                WHERE workspace_id = :workspace_id
                    <if(project_ids)> AND project_id IN :project_ids <endif>
                    <if(uuid_from_time)>AND trace_id >= :uuid_from_time<endif>
                    <if(uuid_to_time)>AND trace_id \\<= :uuid_to_time<endif>
                    <if(span_weeks_bound)>
                    AND toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1))) IN (
                        SELECT DISTINCT id_week FROM span_weeks
                        WHERE workspace_id = :workspace_id
                        <if(project_ids)> AND project_id IN :project_ids <endif>
                        <if(uuid_from_time)>AND trace_id >= :uuid_from_time<endif>
                        <if(uuid_to_time)>AND trace_id \\<= :uuid_to_time<endif>)
                    <elseif(spans_partitioned)>
                    AND toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1))) IN (
                        SELECT DISTINCT toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1))) FROM spans
                        WHERE workspace_id = :workspace_id
                        <if(project_ids)> AND project_id IN :project_ids <endif>
                        <if(uuid_from_time)>AND trace_id >= :uuid_from_time<endif>
                        <if(uuid_to_time)>AND trace_id \\<= :uuid_to_time<endif>)
                    <endif>
                ORDER BY (workspace_id, project_id, trace_id, id) DESC, last_updated_at DESC
                LIMIT 1 BY id
            )
            SETTINGS log_comment = '<log_comment>';
            """;

    private static final String GET_AVERAGE_DURATION = """
            SELECT
                avg(if(isNaN(duration), NULL, duration)) AS avg_duration
            FROM traces final
            WHERE workspace_id = :workspace_id
                <if(project_ids)> AND project_id IN :project_ids <endif>
                <if(uuid_from_time)>AND id >= :uuid_from_time
                AND (toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1)))
                    >= (toDate32(UUIDv7ToDateTime(toUUID(:uuid_from_time), 'UTC')) - toIntervalDay(toDayOfWeek(UUIDv7ToDateTime(toUUID(:uuid_from_time), 'UTC'), 1)))<endif>
                <if(uuid_to_time)>AND id \\<= :uuid_to_time
                AND (toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1)))
                    \\<= (toDate32(UUIDv7ToDateTime(toUUID(:uuid_to_time), 'UTC')) - toIntervalDay(toDayOfWeek(UUIDv7ToDateTime(toUUID(:uuid_to_time), 'UTC'), 1)))<endif>
            SETTINGS log_comment = '<log_comment>';
            """;

    private static final String GET_TOTAL_TRACE_ERRORS = """
            SELECT
                COUNT(1) AS total_trace_errors
            FROM traces final
            WHERE workspace_id = :workspace_id
                AND length(error_info) > 0
                <if(project_ids)> AND project_id IN :project_ids <endif>
                <if(uuid_from_time)>AND id >= :uuid_from_time
                AND (toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1)))
                    >= (toDate32(UUIDv7ToDateTime(toUUID(:uuid_from_time), 'UTC')) - toIntervalDay(toDayOfWeek(UUIDv7ToDateTime(toUUID(:uuid_from_time), 'UTC'), 1)))<endif>
                <if(uuid_to_time)>AND id \\<= :uuid_to_time
                AND (toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1)))
                    \\<= (toDate32(UUIDv7ToDateTime(toUUID(:uuid_to_time), 'UTC')) - toIntervalDay(toDayOfWeek(UUIDv7ToDateTime(toUUID(:uuid_to_time), 'UTC'), 1)))<endif>
            SETTINGS log_comment = '<log_comment>';
            """;

    private static final String GET_AVERAGE_FEEDBACK_SCORE = """
            SELECT
                avg(value) AS avg_feedback_score
            FROM authored_feedback_scores final
            WHERE workspace_id = :workspace_id
                AND entity_type = :entity_type
                AND name = :feedback_score_name
                AND created_at >= parseDateTime64BestEffort(:start_time, 9)
                AND created_at \\<= parseDateTime64BestEffort(:end_time, 9)
                <if(project_ids)> AND project_id IN :project_ids <endif>
            SETTINGS log_comment = '<log_comment>';
            """;

    private static final String GET_THREAD_COUNT = """
            %s
            SELECT <bucket> AS bucket,
                   count(DISTINCT id) as count
            FROM threads_filtered
            GROUP BY bucket
            ORDER BY bucket
            <if(with_fill)>WITH FILL
                FROM <fill_from>
                TO <fill_to>
                STEP <step><endif>
            SETTINGS log_comment = '<log_comment>';
            """.formatted(THREAD_FILTERED_PREFIX);

    private static final String GET_THREAD_COUNT_WITH_BREAKDOWN = """
            %s
            SELECT <bucket> AS bucket,
                   <group_expression> AS group_name,
                   count(DISTINCT id) as count
            FROM threads_filtered t
            GROUP BY bucket, group_name
            ORDER BY bucket, group_name
            SETTINGS log_comment = '<log_comment>';
            """.formatted(THREAD_FILTERED_PREFIX);

    private static final String GET_THREAD_DURATION = """
            %s
            SELECT <bucket> AS bucket,
                   arrayMap(
                     v -> toDecimal64(
                            greatest(
                              least(if(isFinite(v), v, 0),  999999999.999999999),
                              -999999999.999999999
                            ),
                            9
                          ),
                     quantiles(0.5, 0.9, 0.99)(duration)
                   ) AS duration
            FROM threads_filtered
            GROUP BY bucket
            ORDER BY bucket
            <if(with_fill)>WITH FILL
                FROM <fill_from>
                TO <fill_to>
                STEP <step><endif>
            SETTINGS log_comment = '<log_comment>';
            """.formatted(THREAD_FILTERED_PREFIX);

    private static final String GET_THREAD_DURATION_WITH_BREAKDOWN = """
            %s
            SELECT
              bucket,
              group_name,
              toDecimal64(
                greatest(
                  least(if(isFinite(v), v, 0), 999999999.999999999),
                  -999999999.999999999
                ),
                9
              ) AS duration
            FROM
            (
              SELECT
                <bucket> AS bucket,
                <group_expression> AS group_name,
                quantile(<sub_metric>)(duration) AS v
              FROM threads_filtered t
              GROUP BY bucket, group_name
            )
            ORDER BY bucket, group_name
            SETTINGS log_comment = '<log_comment>';
            """.formatted(THREAD_FILTERED_PREFIX);

    private static final String GET_TRACE_AVERAGE_DURATION = """
            %s
            SELECT <bucket> AS bucket,
                   avg(if(isNaN(duration), NULL, duration)) AS avg_duration
            FROM traces_filtered
            GROUP BY bucket
            ORDER BY bucket
            <if(with_fill)>WITH FILL
                FROM <fill_from>
                TO <fill_to>
                STEP <step><endif>
            SETTINGS log_comment = '<log_comment>'<if(topic_filters)>, max_execution_time = <topic_max_execution_time>, max_memory_usage = <topic_max_memory_usage><endif>;
            """
            .formatted(TRACE_FILTERED_PREFIX);

    private static final String GET_TRACE_ERROR_RATE = """
            %s
            SELECT <bucket> AS bucket,
                   if(count() = 0, 0, countIf(length(error_info) > 0) * 100.0 / count()) AS error_rate
            FROM traces_filtered
            GROUP BY bucket
            ORDER BY bucket
            <if(with_fill)>WITH FILL
                FROM <fill_from>
                TO <fill_to>
                STEP <step><endif>
            SETTINGS log_comment = '<log_comment>'<if(topic_filters)>, max_execution_time = <topic_max_execution_time>, max_memory_usage = <topic_max_memory_usage><endif>;
            """
            .formatted(TRACE_FILTERED_PREFIX);

    private static final String GET_SPAN_AVERAGE_DURATION = """
            %s
            SELECT <bucket> AS bucket,
                   avgIf(duration, NOT isNaN(duration)) AS avg_duration
            FROM spans_filtered
            GROUP BY bucket
            ORDER BY bucket
            <if(with_fill)>WITH FILL
                FROM <fill_from>
                TO <fill_to>
                STEP <step><endif>
            SETTINGS log_comment = '<log_comment>';
            """.formatted(SPAN_FILTERED_PREFIX);

    private static final String GET_SPAN_COST = """
            %s
            SELECT <bucket> AS bucket,
                    sum(total_estimated_cost) AS value
            FROM spans_filtered
            GROUP BY bucket
            ORDER BY bucket
            <if(with_fill)>WITH FILL
                FROM <fill_from>
                TO <fill_to>
                STEP <step><endif>
            SETTINGS log_comment = '<log_comment>';
            """.formatted(SPAN_FILTERED_PREFIX);

    private static final String GET_SPAN_COST_WITH_BREAKDOWN = """
            %s
            SELECT <bucket> AS bucket,
                    <group_expression> AS group_name,
                    sum(total_estimated_cost) AS value
            FROM spans_filtered s
            GROUP BY bucket, group_name
            ORDER BY bucket, group_name
            SETTINGS log_comment = '<log_comment>';
            """.formatted(SPAN_FILTERED_PREFIX);

    private static final String GET_SPAN_ERROR_RATE = """
            %s
            SELECT <bucket> AS bucket,
                   if(count() = 0, 0, countIf(length(error_info) > 0) * 100.0 / count()) AS error_rate
            FROM spans_filtered
            GROUP BY bucket
            ORDER BY bucket
            <if(with_fill)>WITH FILL
                FROM <fill_from>
                TO <fill_to>
                STEP <step><endif>
            SETTINGS log_comment = '<log_comment>';
            """.formatted(SPAN_FILTERED_PREFIX);

    private static final String GET_THREAD_AVERAGE_DURATION = """
            %s
            SELECT <bucket> AS bucket,
                   avg(duration) AS avg_duration
            FROM threads_filtered
            GROUP BY bucket
            ORDER BY bucket
            <if(with_fill)>WITH FILL
                FROM <fill_from>
                TO <fill_to>
                STEP <step><endif>
            SETTINGS log_comment = '<log_comment>';
            """.formatted(THREAD_FILTERED_PREFIX);

    private static final String GET_THREAD_COST = """
            %s, thread_costs AS (
                SELECT tf.id AS thread_id,
                       tf.thread_time AS thread_time,
                       s.total_estimated_cost AS value
                FROM threads_filtered tf
                JOIN traces_final tr ON tr.thread_id = tf.id
                JOIN (
                    SELECT
                        trace_id,
                        total_estimated_cost
                    FROM spans final
                    WHERE project_id = :project_id
                    AND workspace_id = :workspace_id
                    <if(uuid_from_time)> AND id >= :uuid_from_time
                    AND (toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1)))
                        >= (toDate32(UUIDv7ToDateTime(toUUID(:uuid_from_time), 'UTC')) - toIntervalDay(toDayOfWeek(UUIDv7ToDateTime(toUUID(:uuid_from_time), 'UTC'), 1)))<endif>
                    <if(uuid_to_time)> AND id \\<= :uuid_to_time
                    AND (toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1)))
                        \\<= (toDate32(UUIDv7ToDateTime(toUUID(:uuid_to_time), 'UTC')) - toIntervalDay(toDayOfWeek(UUIDv7ToDateTime(toUUID(:uuid_to_time), 'UTC'), 1)))<endif>
                    <if(spans_partitioned)>
                    AND toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1))) IN (
                        SELECT DISTINCT toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1))) FROM spans
                        WHERE workspace_id = :workspace_id AND project_id = :project_id
                        <if(uuid_from_time)> AND toYYYYMMDD((toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1)))) >= toYYYYMMDD((toDate32(UUIDv7ToDateTime(toUUID(:uuid_from_time), 'UTC')) - toIntervalDay(toDayOfWeek(UUIDv7ToDateTime(toUUID(:uuid_from_time), 'UTC'), 1))))<endif><if(uuid_to_time)> AND toYYYYMMDD((toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1)))) \\<= toYYYYMMDD((toDate32(UUIDv7ToDateTime(toUUID(:uuid_to_time), 'UTC')) - toIntervalDay(toDayOfWeek(UUIDv7ToDateTime(toUUID(:uuid_to_time), 'UTC'), 1))))<endif>)
                    <endif>
                ) s ON s.trace_id = tr.id
            )
            SELECT <bucket> AS bucket,
                    sum(value) AS value
            FROM thread_costs
            GROUP BY bucket
            ORDER BY bucket
            <if(with_fill)>WITH FILL
                FROM <fill_from>
                TO <fill_to>
                STEP <step><endif>
            SETTINGS log_comment = '<log_comment>';
            """
            .formatted(THREAD_FILTERED_PREFIX);

    @Override
    public Mono<List<Entry>> getDuration(@NonNull UUID projectId, @NonNull ProjectMetricRequest request) {
        return template.nonTransaction(connection -> getMetric(projectId, request, connection,
                request.hasBreakdown() ? GET_TRACE_DURATION_WITH_BREAKDOWN : GET_TRACE_DURATION, "traceDuration")
                .flatMapMany(result -> request.hasBreakdown()
                        ? rowToDataPointWithBreakdown(result,
                                row -> String.join(".", TRACE_DURATION_PREFIX, request.breakdown().subMetric()),
                                row -> row.get("duration", BigDecimal.class))
                        : Flux.from(result.map((row, metadata) -> mapDuration(row, TRACE_DURATION_PREFIX)))
                                .flatMap(Flux::fromStream))
                .collectList());
    }

    private Stream<Entry> mapDuration(Row row, String prefix) {
        return Optional.ofNullable(row.get("duration", List.class))
                .map(durations -> Stream.of(
                        Entry.builder().name(String.join(".", prefix, P50))
                                .time(row.get("bucket", Instant.class))
                                .value(getP(durations, 0))
                                .build(),
                        Entry.builder().name(String.join(".", prefix, P90))
                                .time(row.get("bucket", Instant.class))
                                .value(getP(durations, 1))
                                .build(),
                        Entry.builder().name(String.join(".", prefix, P99))
                                .time(row.get("bucket", Instant.class))
                                .value(getP(durations, 2))
                                .build()))
                .orElse(Stream.empty());
    }

    private static BigDecimal getP(List durations, int index) {
        if (durations.size() <= index) {
            return null;
        }

        return (BigDecimal) durations.get(index);
    }

    @Override
    public Mono<List<Entry>> getTraceCount(@NonNull UUID projectId, @NonNull ProjectMetricRequest request) {
        return fetchSingleMetricSupportingBreakdown(projectId, request, GET_TRACE_COUNT, GET_TRACE_COUNT_WITH_BREAKDOWN,
                "traceCount", row -> NAME_TRACES, row -> row.get("count", Integer.class));
    }

    @Override
    public Mono<List<Entry>> getThreadCount(@NonNull UUID projectId, @NonNull ProjectMetricRequest request) {
        return fetchSingleMetricSupportingBreakdown(projectId, request, GET_THREAD_COUNT,
                GET_THREAD_COUNT_WITH_BREAKDOWN,
                "threadCount", row -> NAME_THREADS, row -> row.get("count", Integer.class));
    }

    @Override
    public Mono<List<Entry>> getThreadDuration(@NonNull UUID projectId, @NonNull ProjectMetricRequest request) {
        return template.nonTransaction(connection -> getMetric(projectId, request, connection,
                request.hasBreakdown() ? GET_THREAD_DURATION_WITH_BREAKDOWN : GET_THREAD_DURATION,
                "threadDuration")
                .flatMapMany(result -> request.hasBreakdown()
                        ? rowToDataPointWithBreakdown(result,
                                row -> String.join(".", THREAD_DURATION_PREFIX, request.breakdown().subMetric()),
                                row -> row.get("duration", BigDecimal.class))
                        : Flux.from(result.map((row, metadata) -> mapDuration(row, THREAD_DURATION_PREFIX)))
                                .flatMap(Flux::fromStream))
                .collectList());
    }

    @Override
    public Mono<List<Entry>> getFeedbackScores(@NonNull UUID projectId, @NonNull ProjectMetricRequest request) {
        return template.nonTransaction(connection -> getMetric(projectId, request, connection,
                request.hasBreakdown() ? GET_FEEDBACK_SCORES_WITH_BREAKDOWN : GET_FEEDBACK_SCORES,
                "feedbackScores")
                .flatMapMany(result -> request.hasBreakdown()
                        ? rowToDataPointWithBreakdown(result,
                                row -> "feedback_scores " + request.breakdown().subMetric(),
                                row -> row.get("value", BigDecimal.class))
                        : rowToDataPoint(result,
                                row -> row.get("name", String.class),
                                row -> row.get("value", BigDecimal.class)))
                .collectList());
    }

    @Override
    public Mono<List<Entry>> getThreadFeedbackScores(@NonNull UUID projectId, @NonNull ProjectMetricRequest request) {
        return template.nonTransaction(connection -> getMetric(projectId, request, connection,
                request.hasBreakdown() ? GET_THREAD_FEEDBACK_SCORES_WITH_BREAKDOWN : GET_THREAD_FEEDBACK_SCORES,
                "threadFeedbackScores")
                .flatMapMany(result -> request.hasBreakdown()
                        ? rowToDataPointWithBreakdown(result,
                                row -> "thread_feedback_scores " + request.breakdown().subMetric(),
                                row -> row.get("value", BigDecimal.class))
                        : rowToDataPoint(result,
                                row -> row.get("name", String.class),
                                row -> row.get("value", BigDecimal.class)))
                .collectList());
    }

    @Override
    public Mono<List<Entry>> getTokenUsage(@NonNull UUID projectId, @NonNull ProjectMetricRequest request) {
        return template.nonTransaction(connection -> getMetric(projectId, request, connection,
                request.hasBreakdown() ? GET_TOKEN_USAGE_WITH_BREAKDOWN : GET_TOKEN_USAGE, "token usage")
                .flatMapMany(result -> request.hasBreakdown()
                        ? rowToDataPointWithBreakdown(result,
                                row -> "token_usage " + request.breakdown().subMetric(),
                                row -> row.get("value", Long.class))
                        : rowToDataPoint(result,
                                row -> row.get("name", String.class),
                                row -> row.get("value", Long.class)))
                .collectList());
    }

    @Override
    public Mono<List<Entry>> getCost(@NonNull UUID projectId, @NonNull ProjectMetricRequest request) {
        return fetchSingleMetricSupportingBreakdown(projectId, request, GET_COST, GET_COST_WITH_BREAKDOWN,
                "cost", row -> NAME_COST, row -> row.get("value", BigDecimal.class));
    }

    @Override
    public Mono<List<Entry>> getGuardrailsFailedCount(@NonNull UUID projectId, @NonNull ProjectMetricRequest request) {
        return fetchSingleMetricSupportingBreakdown(projectId, request, GET_GUARDRAILS_FAILED_COUNT,
                GET_GUARDRAILS_FAILED_COUNT_WITH_BREAKDOWN,
                "guardrailsFailedCount", row -> NAME_GUARDRAILS_FAILED_COUNT,
                row -> row.get("failed_cnt", Integer.class));
    }

    @Override
    public Mono<BigDecimal> getTotalCost(List<UUID> projectIds, @NonNull Instant startTime, Instant endTime) {
        return getAlertMetric(
                GET_TOTAL_COST,
                projectIds,
                startTime,
                endTime,
                "getTotalCost",
                "total_cost");
    }

    @Override
    public Mono<BigDecimal> getAverageDuration(List<UUID> projectIds, @NonNull Instant startTime, Instant endTime) {
        return getAlertMetric(
                GET_AVERAGE_DURATION,
                projectIds,
                startTime,
                endTime,
                "getAverageDuration",
                "avg_duration");
    }

    @Override
    public Mono<BigDecimal> getTotalTraceErrors(List<UUID> projectIds, @NonNull Instant startTime, Instant endTime) {
        return getAlertMetric(
                GET_TOTAL_TRACE_ERRORS,
                projectIds,
                startTime,
                endTime,
                "getTotalTraceErrors",
                "total_trace_errors");
    }

    @Override
    public Mono<BigDecimal> getAverageFeedbackScore(List<UUID> projectIds, @NonNull Instant startTime, Instant endTime,
            EntityType entityType, String feedbackScoreName) {
        return template.nonTransaction(connection -> makeMonoContextAware((userName, workspaceId) -> {
            var stTemplate = getSTWithLogComment(GET_AVERAGE_FEEDBACK_SCORE, "get_average_feedback_score", workspaceId,
                    userName, feedbackScoreName);

            // Add project_ids flag to template if provided
            if (projectIds != null && !projectIds.isEmpty()) {
                stTemplate.add("project_ids", true);
            }

            // Create statement once with all flags set
            var statement = connection.createStatement(stTemplate.render())
                    .bind("start_time", startTime.toString())
                    .bind("end_time", endTime.toString())
                    .bind("entity_type", entityType.getType())
                    .bind("feedback_score_name", feedbackScoreName)
                    .bind("workspace_id", workspaceId);

            // Bind project IDs if provided
            if (projectIds != null && !projectIds.isEmpty()) {
                statement.bind("project_ids", projectIds.toArray(new UUID[0]));
            }

            InstrumentAsyncUtils.Segment segment = startSegment("getAverageFeedbackScore", "Clickhouse", "get");

            return Mono.from(statement.execute())
                    .flatMapMany(result -> result
                            .map((row, metadata) -> Optional
                                    .ofNullable(
                                            RowUtils.getOptionalValue(row, "avg_feedback_score", BigDecimal.class))))
                    .next()
                    .mapNotNull(opt -> opt.orElse(null))
                    .doFinally(signalType -> endSegment(segment));
        }));
    }

    @Override
    public Mono<List<Entry>> getSpanDuration(UUID projectId, ProjectMetricRequest request) {
        return template.nonTransaction(connection -> getMetric(projectId, request, connection,
                request.hasBreakdown() ? GET_SPAN_DURATION_WITH_BREAKDOWN : GET_SPAN_DURATION, "spanDuration")
                .flatMapMany(result -> request.hasBreakdown()
                        ? rowToDataPointWithBreakdown(result,
                                row -> String.join(".", SPAN_DURATION_PREFIX, request.breakdown().subMetric()),
                                row -> row.get("duration", BigDecimal.class))
                        : Flux.from(result.map((row, metadata) -> mapDuration(row, SPAN_DURATION_PREFIX)))
                                .flatMap(Flux::fromStream))
                .collectList());
    }

    @Override
    public Mono<List<Entry>> getSpanCount(@NonNull UUID projectId, @NonNull ProjectMetricRequest request) {
        return fetchSingleMetricSupportingBreakdown(projectId, request, GET_SPAN_COUNT, GET_SPAN_COUNT_WITH_BREAKDOWN,
                "spanCount", row -> "spans", row -> row.get("count", Integer.class));
    }

    @Override
    public Mono<List<Entry>> getSpanTokenUsage(@NonNull UUID projectId, @NonNull ProjectMetricRequest request) {
        return template.nonTransaction(connection -> getMetric(projectId, request, connection,
                request.hasBreakdown() ? GET_SPAN_TOKEN_USAGE_WITH_BREAKDOWN : GET_SPAN_TOKEN_USAGE, "spanTokenUsage")
                .flatMapMany(result -> request.hasBreakdown()
                        ? rowToDataPointWithBreakdown(result,
                                row -> "span_token_usage " + request.breakdown().subMetric(),
                                row -> row.get("value", Long.class))
                        : rowToDataPoint(result,
                                row -> row.get("name", String.class),
                                row -> row.get("value", Long.class)))
                .collectList());
    }

    @Override
    public Mono<List<Entry>> getSpanFeedbackScores(@NonNull UUID projectId, @NonNull ProjectMetricRequest request) {
        return template.nonTransaction(connection -> getMetric(projectId, request, connection,
                request.hasBreakdown() ? GET_SPAN_FEEDBACK_SCORES_WITH_BREAKDOWN : GET_SPAN_FEEDBACK_SCORES,
                "spanFeedbackScores")
                .flatMapMany(result -> request.hasBreakdown()
                        ? rowToDataPointWithBreakdown(result,
                                row -> "span_feedback_scores " + request.breakdown().subMetric(),
                                row -> row.get("value", BigDecimal.class))
                        : rowToDataPoint(result,
                                row -> row.get("name", String.class),
                                row -> row.get("value", BigDecimal.class)))
                .collectList());
    }

    private static BigDecimal toSafeBigDecimal(Double value) {
        if (value == null || value.isNaN() || value.isInfinite()) {
            return null;
        }
        return BigDecimal.valueOf(value).setScale(9, RoundingMode.HALF_UP);
    }

    private void rejectBreakdown(@NonNull ProjectMetricRequest request) {
        if (request.hasBreakdown()) {
            throw new BadRequestException("Breakdown is not supported for metric type '%s'"
                    .formatted(request.metricType()));
        }
    }

    private Mono<List<Entry>> fetchSingleMetric(@NonNull UUID projectId, @NonNull ProjectMetricRequest request,
            @NonNull String query, @NonNull String segmentName,
            @NonNull Function<Row, String> nameSupplier, @NonNull Function<Row, ? extends Number> valueExtractor) {
        rejectBreakdown(request);
        return template.nonTransaction(connection -> getMetric(projectId, request, connection, query, segmentName)
                .flatMapMany(result -> rowToDataPoint(result, nameSupplier, valueExtractor))
                .collectList());
    }

    private Mono<List<Entry>> fetchSingleMetricSupportingBreakdown(@NonNull UUID projectId,
            @NonNull ProjectMetricRequest request, @NonNull String query, @NonNull String breakdownQuery,
            @NonNull String segmentName, @NonNull Function<Row, String> nameSupplier,
            @NonNull Function<Row, ? extends Number> valueExtractor) {
        boolean hasBreakdown = request.hasBreakdown();
        return template.nonTransaction(connection -> getMetric(projectId, request, connection,
                hasBreakdown ? breakdownQuery : query, segmentName)
                .flatMapMany(result -> hasBreakdown
                        ? rowToDataPointWithBreakdown(result, nameSupplier, valueExtractor)
                        : rowToDataPoint(result, nameSupplier, valueExtractor))
                .collectList());
    }

    @Override
    public Mono<List<Entry>> getTraceAverageDuration(@NonNull UUID projectId, @NonNull ProjectMetricRequest request) {
        return fetchSingleMetric(projectId, request, GET_TRACE_AVERAGE_DURATION, "traceAverageDuration",
                row -> NAME_TRACE_AVERAGE_DURATION, row -> toSafeBigDecimal(row.get("avg_duration", Double.class)));
    }

    @Override
    public Mono<List<Entry>> getTraceErrorRate(@NonNull UUID projectId, @NonNull ProjectMetricRequest request) {
        return fetchSingleMetric(projectId, request, GET_TRACE_ERROR_RATE, "traceErrorRate",
                row -> NAME_TRACE_ERROR_RATE, row -> toSafeBigDecimal(row.get("error_rate", Double.class)));
    }

    @Override
    public Mono<List<Entry>> getSpanAverageDuration(@NonNull UUID projectId, @NonNull ProjectMetricRequest request) {
        return fetchSingleMetric(projectId, request, GET_SPAN_AVERAGE_DURATION, "spanAverageDuration",
                row -> NAME_SPAN_AVERAGE_DURATION, row -> toSafeBigDecimal(row.get("avg_duration", Double.class)));
    }

    @Override
    public Mono<List<Entry>> getSpanCost(@NonNull UUID projectId, @NonNull ProjectMetricRequest request) {
        return fetchSingleMetricSupportingBreakdown(projectId, request, GET_SPAN_COST, GET_SPAN_COST_WITH_BREAKDOWN,
                "spanCost", row -> NAME_SPAN_COST, row -> row.get("value", BigDecimal.class));
    }

    @Override
    public Mono<List<Entry>> getSpanErrorRate(@NonNull UUID projectId, @NonNull ProjectMetricRequest request) {
        return fetchSingleMetric(projectId, request, GET_SPAN_ERROR_RATE, "spanErrorRate",
                row -> NAME_SPAN_ERROR_RATE, row -> toSafeBigDecimal(row.get("error_rate", Double.class)));
    }

    @Override
    public Mono<List<Entry>> getThreadAverageDuration(@NonNull UUID projectId, @NonNull ProjectMetricRequest request) {
        return fetchSingleMetric(projectId, request, GET_THREAD_AVERAGE_DURATION, "threadAverageDuration",
                row -> NAME_THREAD_AVERAGE_DURATION, row -> toSafeBigDecimal(row.get("avg_duration", Double.class)));
    }

    @Override
    public Mono<List<Entry>> getThreadCost(@NonNull UUID projectId, @NonNull ProjectMetricRequest request) {
        return fetchSingleMetric(projectId, request, GET_THREAD_COST, "threadCost",
                row -> NAME_THREAD_COST, row -> row.get("value", BigDecimal.class));
    }

    private Mono<BigDecimal> getAlertMetric(@NonNull String query, List<UUID> projectIds, @NonNull Instant startTime,
            Instant endTime, @NonNull String segmentName, @NonNull String rowName) {
        return template.nonTransaction(connection -> makeMonoContextAware((userName, workspaceId) -> {
            var stTemplate = getSTWithLogComment(query, ALERT_METRIC_QUERY_NAME_PREFIX + segmentName, workspaceId,
                    userName, projectIds != null ? projectIds.size() : 0);

            // Add project_ids flag to template if provided
            if (projectIds != null && !projectIds.isEmpty()) {
                stTemplate.add("project_ids", true);
            }

            // Only GET_TOTAL_COST reads these: the key-only week pre-pass cut its CPU ~30% on partitioned spans.
            if (spanColumnsNonNullable()) {
                stTemplate.add("spans_partitioned", true);
            }
            if (spanWeeksReadBounded()) {
                stTemplate.add("span_weeks_bound", true);
            }

            // Add uuid_from_time flag
            stTemplate.add("uuid_from_time", true);
            var uuidFromTime = instantToUUIDMapper.toLowerBound(startTime).toString();

            // Add uuid_to_time flag if endTime is provided
            String uuidToTime = null;
            if (endTime != null) {
                stTemplate.add("uuid_to_time", true);
                uuidToTime = instantToUUIDMapper.toUpperBound(endTime).toString();
            }

            // Create statement once with all flags set
            var statement = connection.createStatement(stTemplate.render())
                    .bind("uuid_from_time", uuidFromTime)
                    .bind("workspace_id", workspaceId);

            // Bind uuid_to_time only if endTime is provided
            if (uuidToTime != null) {
                statement = statement.bind("uuid_to_time", uuidToTime);
            }

            // Bind project IDs if provided
            if (projectIds != null && !projectIds.isEmpty()) {
                statement.bind("project_ids", projectIds.toArray(new UUID[0]));
            }

            InstrumentAsyncUtils.Segment segment = startSegment(segmentName, "Clickhouse", "get");

            return Mono.from(statement.execute())
                    .flatMapMany(result -> result
                            .map((row, metadata) -> Optional
                                    .ofNullable(RowUtils.getOptionalValue(row, rowName, BigDecimal.class))))
                    .next()
                    .mapNotNull(opt -> opt.orElse(null))
                    .doFinally(signalType -> endSegment(segment));
        }));
    }

    private Mono<? extends Result> getMetric(
            UUID projectId, ProjectMetricRequest request, Connection connection, String query, String segmentName) {
        return makeMonoContextAware((userName, workspaceId) -> {
            var isTotal = request.interval() == TimeInterval.TOTAL;
            var template = getSTWithLogComment(query, PROJECT_METRIC_QUERY_NAME_PREFIX + segmentName, workspaceId,
                    userName, projectId.toString());

            if (isTotal) {
                template.add("bucket", "toDateTime64(UUIDv7ToDateTime(toUUID(:uuid_from_time)), 0, 'UTC')");
            } else {
                var fillTo = fillTo(request.uuidToTime() != null);
                template.add("step", intervalToSql(request.interval()))
                        .add("fill_to", fillFrameEnd(request.uuidToTime() != null))
                        .add("bucket", pinBucket(
                                "toStartOfInterval(least(%s, %s), %s)".formatted(getTimeField(request.metricType()),
                                        fillTo, intervalToSql(request.interval()))))
                        .add("fill_from", pinBucket(
                                "toStartOfInterval(UUIDv7ToDateTime(toUUID(:uuid_from_time)), %s)"
                                        .formatted(intervalToSql(request.interval()))));
            }

            // Add breakdown group expression if breakdown is enabled
            if (request.hasBreakdown()) {
                template.add("group_expression",
                        getBreakdownGroupExpression(request.metricType(), request.breakdown()));
                if (QUANTILE_BREAKDOWN_METRICS.contains(request.metricType())) {
                    Optional.ofNullable(request.breakdown().subMetric())
                            .map(BreakdownQueryBuilder::mapQuantile)
                            .ifPresent(subMetric -> template.add("sub_metric", subMetric));
                }
            }

            // Add uuid flags for conditional SQL generation
            template.add("uuid_from_time", true);
            // Span reads bound to their own matching span weeks once spans is weekly-partitioned; see KpiCardDAO.
            if (spanColumnsNonNullable()) {
                template.add("spans_partitioned", true);
            }
            if (request.uuidToTime() != null) {
                template.add("uuid_to_time", true);
            }
            if (!isTotal) {
                template.add("with_fill", true);
            }

            // OPIK-5678: each SQL prefix only has placeholders for its own entity type's filters;
            // binding mismatched filters causes NoSuchElementException from R2DBC
            var metricType = request.metricType();

            if (THREAD_METRICS.contains(metricType)) {
                Optional.ofNullable(request.threadFilters())
                        .ifPresent(filters -> {
                            addTraceFilters(template, filters);
                            FilterQueryBuilder.toAnalyticsDbFilters(
                                    filters, FilterStrategy.TRACE_THREAD, traceColumnsNonNullable())
                                    .ifPresent(threadFilters -> template.add("trace_thread_filters", threadFilters));
                            filterQueryBuilder.toAnalyticsDbFilters(filters, FilterStrategy.ANNOTATION_AGGREGATION)
                                    .ifPresent(annotationQueueFilters -> template.add("annotation_queue_filters",
                                            annotationQueueFilters));
                            filterQueryBuilder.toAnalyticsDbFilters(filters, FilterStrategy.FEEDBACK_SCORES)
                                    .ifPresent(
                                            scoresFilters -> template.add("thread_feedback_scores_filters",
                                                    scoresFilters));
                            filterQueryBuilder.toAnalyticsDbFilters(filters, FilterStrategy.FEEDBACK_SCORES_IS_EMPTY)
                                    .ifPresent(
                                            feedbackScoreIsEmptyFilters -> template.add(
                                                    "thread_feedback_scores_empty_filters",
                                                    feedbackScoreIsEmptyFilters));
                        });
            } else if (SPAN_TIME_METRICS.contains(metricType)) {
                Optional.ofNullable(request.spanFilters())
                        .ifPresent(filters -> {
                            filterQueryBuilder.toAnalyticsDbFilters(filters, FilterStrategy.SPAN,
                                    spanColumnsNonNullable())
                                    .ifPresent(spanFilters -> template.add("span_filters", spanFilters));
                            filterQueryBuilder.toAnalyticsDbFilters(filters, FilterStrategy.SPAN_FEEDBACK_SCORES)
                                    .ifPresent(
                                            scoresFilters -> template.add("span_feedback_scores_filters",
                                                    scoresFilters));
                            filterQueryBuilder
                                    .toAnalyticsDbFilters(filters, FilterStrategy.SPAN_FEEDBACK_SCORES_IS_EMPTY)
                                    .ifPresent(
                                            feedbackScoreIsEmptyFilters -> template
                                                    .add("feedback_scores_empty_filters",
                                                            feedbackScoreIsEmptyFilters));
                        });
            } else {
                Optional.ofNullable(request.traceFilters())
                        .ifPresent(filters -> {
                            addTraceFilters(template, filters);
                            FilterUtils.addTopicFilters(template, filters, request.topicScope());
                            filterQueryBuilder.toAnalyticsDbFilters(filters, FilterStrategy.FEEDBACK_SCORES)
                                    .ifPresent(
                                            scoresFilters -> template.add("trace_feedback_scores_filters",
                                                    scoresFilters));
                            filterQueryBuilder.toAnalyticsDbFilters(filters, FilterStrategy.FEEDBACK_SCORES_IS_EMPTY)
                                    .ifPresent(feedbackScoreIsEmptyFilters -> template
                                            .add("feedback_scores_empty_filters",
                                                    feedbackScoreIsEmptyFilters));
                            filterQueryBuilder.hasGuardrailsFilter(filters)
                                    .ifPresent(hasGuardrailsFilter -> template.add("guardrails_filters", true));
                        });
            }

            var statement = connection.createStatement(template.render())
                    .bind("uuid_from_time", request.uuidFromTime().toString())
                    .bind("workspace_id", workspaceId);

            // Same hazard as OPIK-5678 above, and it cuts both ways: R2DBC raises
            // NoSuchElementException for any bind whose parameter the rendered SQL does not declare.
            // The span-based queries embed SpanMetricsQueries' shared CTE, which binds the project as
            // a set (`IN :project_ids`, a set of one here); every other query in this class uses the
            // scalar `:project_id` from its trace/thread prefix. Neither placeholder appears in both,
            // so each bind has to be gated on the metric type rather than applied unconditionally.
            if (SPAN_TIME_METRICS.contains(request.metricType())) {
                statement.bind("project_ids", new UUID[]{projectId});
            } else {
                statement.bind("project_id", projectId);
            }

            // Bind uuid_to_time only if present
            if (request.uuidToTime() != null) {
                statement.bind("uuid_to_time", request.uuidToTime().toString());
            }

            // Bind metadata_key if breakdown by metadata is enabled
            if (request.hasBreakdown() && request.breakdown().field() == BreakdownField.METADATA) {
                statement.bind("metadata_key", request.breakdown().metadataKey());
            }

            // Bind sub_metric for name-based breakdowns (feedback scores, token usage). It is an
            // arbitrary user-defined name, so it must be bound rather than substituted into the SQL.
            if (request.hasBreakdown() && NAME_BREAKDOWN_METRICS.contains(metricType)) {
                statement.bind("sub_metric",
                        Optional.ofNullable(request.breakdown().subMetric()).orElse(""));
            }

            if (THREAD_METRICS.contains(metricType)) {
                Optional.ofNullable(request.threadFilters())
                        .ifPresent(filters -> {
                            filterQueryBuilder.bind(statement, filters, FilterStrategy.TRACE);
                            filterQueryBuilder.bind(statement, filters, FilterStrategy.TRACE_THREAD);
                            filterQueryBuilder.bind(statement, filters, FilterStrategy.ANNOTATION_AGGREGATION);
                            filterQueryBuilder.bind(statement, filters, FilterStrategy.FEEDBACK_SCORES);
                            filterQueryBuilder.bind(statement, filters, FilterStrategy.FEEDBACK_SCORES_IS_EMPTY);
                        });
            } else if (SPAN_TIME_METRICS.contains(metricType)) {
                Optional.ofNullable(request.spanFilters())
                        .ifPresent(filters -> {
                            filterQueryBuilder.bind(statement, filters, FilterStrategy.SPAN);
                            filterQueryBuilder.bind(statement, filters, FilterStrategy.SPAN_FEEDBACK_SCORES);
                            filterQueryBuilder.bind(statement, filters, FilterStrategy.SPAN_FEEDBACK_SCORES_IS_EMPTY);
                            FilterQueryBuilder.bindSpanTraceWindow(statement, filters, projectId,
                                    request.uuidFromTime(), request.uuidToTime());
                        });
            } else {
                Optional.ofNullable(request.traceFilters())
                        .ifPresent(filters -> {
                            filterQueryBuilder.bind(statement, filters, FilterStrategy.TRACE);
                            filterQueryBuilder.bind(statement, filters, FilterStrategy.FEEDBACK_SCORES);
                            filterQueryBuilder.bind(statement, filters, FilterStrategy.FEEDBACK_SCORES_IS_EMPTY);
                            FilterUtils.bindTopicFilters(statement, filters, projectId, request.topicScope());
                        });
            }

            InstrumentAsyncUtils.Segment segment = startSegment(segmentName, "Clickhouse", "get");

            return Mono.from(statement.execute())
                    .doFinally(signalType -> endSegment(segment));
        });
    }

    private void addTraceFilters(ST template, List<? extends Filter> filters) {
        FilterQueryBuilder.toAnalyticsDbFilters(filters, FilterStrategy.TRACE, traceColumnsNonNullable())
                .ifPresent(traceFilters -> template.add("trace_filters", traceFilters));
    }

    private boolean traceColumnsNonNullable() {
        return configuration.getDatabaseAnalyticsDataModel().traceColumnsNonNullable();
    }

    private boolean spanColumnsNonNullable() {
        return configuration.getDatabaseAnalyticsDataModel().spanColumnsNonNullable();
    }

    private boolean spanWeeksReadBounded() {
        return configuration.getDatabaseAnalyticsDataModel().spanWeeksReadBounded();
    }

    static final Set<MetricType> SPAN_TIME_METRICS = EnumSet.of(
            MetricType.SPAN_COUNT,
            MetricType.SPAN_DURATION,
            MetricType.SPAN_TOKEN_USAGE,
            MetricType.SPAN_FEEDBACK_SCORES,
            MetricType.SPAN_AVERAGE_DURATION,
            MetricType.SPAN_COST,
            MetricType.SPAN_ERROR_RATE);

    static final Set<MetricType> THREAD_METRICS = EnumSet.of(
            MetricType.THREAD_COUNT,
            MetricType.THREAD_DURATION,
            MetricType.THREAD_FEEDBACK_SCORES,
            MetricType.THREAD_AVERAGE_DURATION,
            MetricType.THREAD_COST);

    /**
     * Metric types whose {@code _WITH_BREAKDOWN} template uses {@code quantile(<sub_metric>)}, so sub_metric is a
     * percentile validated by {@link BreakdownQueryBuilder#mapQuantile} and substituted as a numeric literal.
     */
    private static final Set<MetricType> QUANTILE_BREAKDOWN_METRICS = EnumSet.of(
            MetricType.DURATION,
            MetricType.THREAD_DURATION,
            MetricType.SPAN_DURATION);

    /**
     * Metric types whose {@code _WITH_BREAKDOWN} template filters by {@code name = :sub_metric}, so sub_metric is an
     * arbitrary user-defined feedback-score or token-usage name and is bound as a parameter rather than substituted.
     */
    private static final Set<MetricType> NAME_BREAKDOWN_METRICS = EnumSet.of(
            MetricType.FEEDBACK_SCORES,
            MetricType.THREAD_FEEDBACK_SCORES,
            MetricType.TOKEN_USAGE,
            MetricType.SPAN_FEEDBACK_SCORES,
            MetricType.SPAN_TOKEN_USAGE);

    private String getTimeField(MetricType metricType) {
        if (THREAD_METRICS.contains(metricType)) {
            return "thread_time";
        }
        return SPAN_TIME_METRICS.contains(metricType) ? "span_time" : "trace_time";
    }

    private Publisher<Entry> rowToDataPoint(
            Result result, Function<Row, String> nameGetter, Function<Row, ? extends Number> valueGetter) {
        return result.map(((row, rowMetadata) -> Entry.builder()
                .name(nameGetter.apply(row))
                .value(valueGetter.apply(row))
                .time(row.get("bucket", Instant.class))
                .build()));
    }

    private Publisher<Entry> rowToDataPointWithBreakdown(
            Result result, Function<Row, String> nameGetter, Function<Row, ? extends Number> valueGetter) {
        return result.map(((row, rowMetadata) -> Entry.builder()
                .name(nameGetter.apply(row))
                .value(valueGetter.apply(row))
                .time(row.get("bucket", Instant.class))
                .groupName(RowUtils.getOptionalValue(row, "group_name", String.class))
                .build()));
    }

    /**
     * The clamp on each bucketed time: the requested end, else now, cut to the second. Without a requested end the
     * id-range has no upper bound, so far-future ids are read; clamping them to now counts them in the latest bucket,
     * and keeps {@code toStartOfInterval} inside the narrow types it would otherwise wrap (OPIK-7770).
     */
    private String fillTo(boolean hasEnd) {
        return hasEnd
                ? "toDateTime64(UUIDv7ToDateTime(toUUID(:uuid_to_time)), 0, 'UTC')"
                : "toDateTime64(now64(0, 'UTC'), 0, 'UTC')";
    }

    /**
     * The end of the fill frame: the requested end, else now, rounded up to the whole second from its millisecond.
     * {@code WITH FILL} leaves its {@code TO} bound out, so an end cut down to the second drops the bucket the window
     * ends in when the end is less than a second into it. An end exactly on a bucket start still leaves that bucket
     * out.
     */
    private String fillFrameEnd(boolean hasEnd) {
        return hasEnd
                ? "toDateTime64(UUIDv7ToDateTime(toUUID(:uuid_to_time)) + toIntervalMillisecond(999), 0, 'UTC')"
                : "toDateTime64(now64(3, 'UTC') + toIntervalMillisecond(999), 0, 'UTC')";
    }

    /**
     * Pins a {@code WITH FILL} time expression to {@code DateTime64(0, 'UTC')}, so {@code bucket},
     * {@code fill_from} and the {@code TO} clause share one width — ClickHouse rejects a {@code WITH FILL} whose
     * three disagree (code 475), so they are pinned together or not at all.
     * <p>
     * Every interval needs it, unlike the {@code wrapWeekly} this replaces: that cast only the weekly bucket,
     * because {@code toStartOfInterval} returns a {@code Date} for a week and a {@code DateTime} for a day or hour,
     * and {@code DateTime} was what the old {@code TO} produced. {@code TO} is now the
     * {@code DateTime64(0, 'UTC')} of {@code fillFrameEnd} so a far-future bound cannot wrap, and <b>both</b>
     * unpinned forms are rejected against it — a conditional pin fails every daily and hourly query.
     * <p>
     * This makes the fill frame width-consistent, not the bucket <em>value</em> honest: {@code toStartOfInterval}
     * narrows internally, so a far-future id still buckets into a wrapped week and no outer cast recovers it.
     * Closing that needs {@code enable_extended_results_for_datetime_functions} (OPIK-7770), which widens those
     * returns. It is unreachable while the window has an upper bound, since the id-range then excludes far-future
     * rows before bucketing — and {@code WITH FILL} is only emitted when it does.
     */
    private String pinBucket(String stmt) {
        return "toDateTime64(%s, 0, 'UTC')".formatted(stmt);
    }

    private String intervalToSql(TimeInterval interval) {
        return Optional.ofNullable(INTERVAL_TO_SQL.get(interval))
                .orElseThrow(() -> new IllegalArgumentException("Invalid interval: " + interval));
    }

    @Override
    public Mono<List<String>> getProjectTokenUsageNames(@NonNull String workspaceId, @NonNull UUID projectId) {
        return template.nonTransaction(connection -> {
            var stTemplate = getSTWithLogComment(TOKEN_USAGE_NAMES, "getProjectTokenUsageNames",
                    workspaceId, "", projectId.toString());

            var statement = connection.createStatement(stTemplate.render())
                    // Per-project aggregation binds a set of one; the shared query takes the IN form.
                    .bind("project_ids", new UUID[]{projectId})
                    .bind("workspace_id", workspaceId);

            InstrumentAsyncUtils.Segment segment = startSegment("getProjectTokenUsageNames", "Clickhouse", "get");

            return Mono.from(statement.execute())
                    .flatMapMany(result -> result.map((row, metadata) -> row.get("name", String.class)))
                    .collectList()
                    .doFinally(signalType -> endSegment(segment));
        });
    }
}
