package com.comet.opik.domain;

import org.stringtemplate.v4.ST;

/**
 * Shared ClickHouse query fragments for span-based metrics. The span-filtering CTE (feedback-score dedup + span
 * filters) is identical for per-project ({@link ProjectMetricsDAO}) and workspace-level ({@link WorkspaceMetricsDAO})
 * aggregation; the only difference is the project predicate, which each DAO selects by setting the matching
 * StringTemplate flag, so both DAOs stay in sync when the CTE changes.
 * <p>
 * Each {@code id}-range bound on the {@code spans} scan carries a parallel week-start bound on {@code id_at}: a strict
 * consequence of the id-range that scans the same rows but engages weekly-partition pruning once {@code spans} is
 * partitioned, which the planner can't infer through {@code UUIDv7ToDateTime}. Both operands are the partition key's
 * own {@code toDate32(E) - toIntervalDay(toDayOfWeek(E, 1))} and never {@code toMonday(E)}, which wraps past 2149 and
 * would turn the hint into a filter — see {@code SpanDAO.SELECT_BY_PROJECT_ID} (OPIK-8241).
 */
final class SpanMetricsQueries {

    private SpanMetricsQueries() {
    }

    // The project predicate is bound, not spliced: both callers bind `project_ids`, a per-project set of one
    // ({@link ProjectMetricsDAO}) or a resolved set of many ({@link WorkspaceMetricsDAO}). The `IN` form covers
    // both, so the query text stays a constant with no conditional. workspace_id is always bound separately.
    static final String SPAN_FILTERED_PREFIX = """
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
                    WHERE entity_type = 'span'
                      AND workspace_id = :workspace_id
                      AND project_id IN :project_ids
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
                    WHERE entity_type = 'span'
                      AND workspace_id = :workspace_id
                      AND project_id IN :project_ids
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
            spans_filtered AS (
                SELECT
                    id,
                    UUIDv7ToDateTime(toUUID(id)) as span_time,
                    duration,
                    usage,
                    error_info,
                    total_estimated_cost
                    <if(group_expression)>,
                    project_id,
                    name,
                    tags,
                    metadata,
                    model,
                    provider,
                    type
                    <endif>
                FROM (
                    SELECT
                        id,
                        duration,
                        usage,
                        error_info,
                        total_estimated_cost
                        <if(group_expression)>,
                        project_id,
                        name,
                        tags,
                        metadata,
                        model,
                        provider,
                        type
                        <endif>
                    FROM spans FINAL
                    <if(feedback_scores_empty_filters)>
                    LEFT JOIN fsc ON fsc.entity_id = spans.id
                    <endif>
                    WHERE workspace_id = :workspace_id
                    AND project_id IN :project_ids
                    <if(uuid_from_time)> AND id >= :uuid_from_time
                    AND (toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1)))
                        >= (toDate32(UUIDv7ToDateTime(toUUID(:uuid_from_time), 'UTC')) - toIntervalDay(toDayOfWeek(UUIDv7ToDateTime(toUUID(:uuid_from_time), 'UTC'), 1)))<endif>
                    <if(uuid_to_time)> AND id \\<= :uuid_to_time
                    AND (toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1)))
                        \\<= (toDate32(UUIDv7ToDateTime(toUUID(:uuid_to_time), 'UTC')) - toIntervalDay(toDayOfWeek(UUIDv7ToDateTime(toUUID(:uuid_to_time), 'UTC'), 1)))<endif>
                    <if(spans_partitioned)>
                    AND toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1))) IN (
                        SELECT DISTINCT toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1))) FROM spans
                        WHERE workspace_id = :workspace_id AND project_id IN :project_ids
                        <if(uuid_from_time)> AND toYYYYMMDD((toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1)))) >= toYYYYMMDD((toDate32(UUIDv7ToDateTime(toUUID(:uuid_from_time), 'UTC')) - toIntervalDay(toDayOfWeek(UUIDv7ToDateTime(toUUID(:uuid_from_time), 'UTC'), 1))))<endif><if(uuid_to_time)> AND toYYYYMMDD((toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1)))) \\<= toYYYYMMDD((toDate32(UUIDv7ToDateTime(toUUID(:uuid_to_time), 'UTC')) - toIntervalDay(toDayOfWeek(UUIDv7ToDateTime(toUUID(:uuid_to_time), 'UTC'), 1))))<endif>)
                    <endif>
                    <if(span_filters)> AND <span_filters> <endif>
                    <if(span_feedback_scores_filters)>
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
                        HAVING <span_feedback_scores_filters>
                    )
                    <endif>
                    <if(feedback_scores_empty_filters)>
                    AND fsc.feedback_scores_count = 0
                    <endif>
                ) AS t
            )
            """;

    // Distinct span token-usage key names. The project predicate is bound as in SPAN_FILTERED_PREFIX above: both
    // callers bind `project_ids`, a set of one ({@link ProjectMetricsDAO}) or many ({@link WorkspaceMetricsDAO});
    // workspace_id is always bound separately. Shared so the two callers can't drift.
    static final String TOKEN_USAGE_NAMES = """
            SELECT DISTINCT name
            FROM (
                SELECT usage
                FROM spans final
                WHERE workspace_id = :workspace_id
                AND project_id IN :project_ids
            )
            ARRAY JOIN
                mapKeys(usage) AS name,
                mapValues(usage) AS value
            WHERE value > 0
            SETTINGS log_comment = '<log_comment>';
            """;

    /**
     * Each time is clamped to the requested end, else now, cut to the second. Without a requested end the id-range has
     * no upper bound, so far-future ids are read; clamping them to now counts them in the latest bucket, and keeps
     * {@code toStartOfInterval} inside the narrow types it would otherwise wrap.
     * <p>
     * {@code bucket} and {@code fill_from} are pinned to {@code DateTime64(0, 'UTC')}, the width of
     * {@link #FILL_FRAME_END}: ClickHouse rejects a {@code WITH FILL} whose three disagree (code 475), and
     * {@code toStartOfInterval} returns a {@code Date} for a week and a {@code DateTime} for a day or hour. That makes
     * the fill frame width-consistent, not the bucket value honest: {@code toStartOfInterval} narrows internally, so a
     * far-future id still buckets into a wrapped week. With a requested end it cannot happen, since the id-range then
     * excludes far-future rows before bucketing.
     */
    private static final String BUCKET = """
            toDateTime64(toStartOfInterval(least(<time>,
                <if(has_end)>toDateTime64(UUIDv7ToDateTime(toUUID(:uuid_to_time)), 0, 'UTC')
                <else>toDateTime64(now64(0, 'UTC'), 0, 'UTC')<endif>), <step>), 0, 'UTC')""";

    private static final String FILL_FROM = """
            toDateTime64(toStartOfInterval(UUIDv7ToDateTime(toUUID(:uuid_from_time)), <step>), 0, 'UTC')""";

    /**
     * The {@code WITH FILL} {@code TO} bound, which ClickHouse leaves out: the millisecond of the requested end, else
     * now, plus one second, cut to the second. The id-range keeps every id in the end's millisecond, so the bucket
     * that millisecond falls in is always returned, empty or not, and the next bucket never is.
     */
    private static final String FILL_FRAME_END = """
            toDateTime64(<if(has_end)>UUIDv7ToDateTime(toUUID(:uuid_to_time))<else>now64(3, 'UTC')<endif>
                + toIntervalSecond(1), 0, 'UTC')""";

    static String bucket(String timeField, boolean hasEnd, String step) {
        return new ST(BUCKET).add("time", timeField).add("has_end", hasEnd).add("step", step).render();
    }

    static String fillFrom(String step) {
        return new ST(FILL_FROM).add("step", step).render();
    }

    static String fillFrameEnd(boolean hasEnd) {
        return new ST(FILL_FRAME_END).add("has_end", hasEnd).render();
    }
}
