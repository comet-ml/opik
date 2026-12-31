package com.comet.opik.domain;

import com.comet.opik.api.ExperimentItemReference;
import com.comet.opik.api.Guardrail;
import com.comet.opik.api.GuardrailType;
import com.comet.opik.api.GuardrailsValidation;
import com.comet.opik.api.InstantToUUIDMapper;
import com.comet.opik.api.ProjectStats;
import com.comet.opik.api.Source;
import com.comet.opik.api.Trace;
import com.comet.opik.api.TraceDetails;
import com.comet.opik.api.TraceThread;
import com.comet.opik.api.TraceThreadStatus;
import com.comet.opik.api.TraceUpdate;
import com.comet.opik.api.UsageByWorkspaceProjectUserResponse.WorkspaceProjectUserCount;
import com.comet.opik.api.VisibilityMode;
import com.comet.opik.api.filter.Filter;
import com.comet.opik.api.sorting.SortableFields;
import com.comet.opik.api.sorting.SortingField;
import com.comet.opik.api.sorting.TraceSortingFactory;
import com.comet.opik.domain.filter.FilterQueryBuilder;
import com.comet.opik.domain.filter.FilterStrategy;
import com.comet.opik.domain.sorting.SortingQueryBuilder;
import com.comet.opik.domain.stats.StatsMapper;
import com.comet.opik.domain.stats.StatsMerger;
import com.comet.opik.domain.utils.DemoDataExclusionUtils;
import com.comet.opik.domain.utils.DemoDataExclusionUtils.WorkspaceProjectCount;
import com.comet.opik.domain.workspaces.WorkspacesService;
import com.comet.opik.infrastructure.OpikConfiguration;
import com.comet.opik.infrastructure.auth.RequestContext;
import com.comet.opik.infrastructure.db.JsonEachRowBulkInsert;
import com.comet.opik.infrastructure.db.TransactionTemplateAsync;
import com.comet.opik.utils.ClickHouseDateTimeFormat;
import com.comet.opik.utils.ErrorUtils;
import com.comet.opik.utils.JsonUtils;
import com.comet.opik.utils.TruncationUtils;
import com.comet.opik.utils.WeeklyPartitions;
import com.comet.opik.utils.template.TemplateUtils;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.google.common.annotations.VisibleForTesting;
import com.google.common.base.Preconditions;
import com.google.common.collect.Lists;
import com.google.inject.ImplementedBy;
import io.opentelemetry.instrumentation.annotations.WithSpan;
import io.r2dbc.spi.Connection;
import io.r2dbc.spi.ConnectionFactory;
import io.r2dbc.spi.Result;
import io.r2dbc.spi.Row;
import io.r2dbc.spi.RowMetadata;
import io.r2dbc.spi.Statement;
import jakarta.annotation.Nullable;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.collections4.CollectionUtils;
import org.apache.commons.collections4.ListUtils;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.tuple.Pair;
import org.reactivestreams.Publisher;
import org.stringtemplate.v4.ST;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static com.comet.opik.api.ErrorInfo.ERROR_INFO_TYPE;
import static com.comet.opik.api.Trace.TracePage;
import static com.comet.opik.domain.AsyncContextUtils.bindUserNameAndWorkspace;
import static com.comet.opik.domain.AsyncContextUtils.bindWorkspaceIdToMono;
import static com.comet.opik.domain.stats.StatsMapper.mapProjectScoresStats;
import static com.comet.opik.infrastructure.FilterUtils.ANALYTICS_DELETE_BATCH_SIZE;
import static com.comet.opik.infrastructure.FilterUtils.addSortNeedsWideFlag;
import static com.comet.opik.infrastructure.FilterUtils.bindTraceThreadSearchCriteria;
import static com.comet.opik.infrastructure.FilterUtils.getLogComment;
import static com.comet.opik.infrastructure.FilterUtils.getSTWithLogComment;
import static com.comet.opik.infrastructure.FilterUtils.newTraceThreadFindTemplate;
import static com.comet.opik.infrastructure.instrumentation.InstrumentAsyncUtils.Segment;
import static com.comet.opik.infrastructure.instrumentation.InstrumentAsyncUtils.endSegment;
import static com.comet.opik.infrastructure.instrumentation.InstrumentAsyncUtils.startSegment;
import static com.comet.opik.utils.AsyncUtils.makeFluxContextAware;
import static com.comet.opik.utils.AsyncUtils.makeMonoContextAware;
import static com.comet.opik.utils.SentinelTranslation.epochToNull;
import static com.comet.opik.utils.SentinelTranslation.nanToNull;
import static com.comet.opik.utils.SentinelTranslation.nullToEpoch;
import static com.comet.opik.utils.SentinelTranslation.nullToNaN;
import static com.comet.opik.utils.ValidationUtils.CLICKHOUSE_FIXED_STRING_UUID_FIELD_NULL_VALUE;
import static com.comet.opik.utils.template.TemplateUtils.getQueryItemPlaceHolder;
import static java.util.function.Predicate.not;
import static java.util.stream.Collectors.toMap;
import static java.util.stream.Collectors.toSet;

@ImplementedBy(TraceDAOImpl.class)
public interface TraceDAO {

    Mono<UUID> insert(Trace trace, Connection connection);

    Mono<Void> update(TraceUpdate traceUpdate, UUID id, Connection connection);

    Mono<Void> delete(Set<Pair<UUID, UUID>> projectIdTraceIdPairs, Connection connection);

    Mono<Trace> findById(UUID id, Connection connection);

    Flux<Trace> findByIds(List<UUID> ids, Connection connection);

    Mono<TraceDetails> getTraceDetailsById(UUID id, Set<String> workspaceIds, Connection connection);

    Mono<TracePage> find(int size, int page, TraceSearchCriteria traceSearchCriteria, Connection connection);

    Mono<Boolean> existsByProjectId(TraceSearchCriteria traceSearchCriteria, boolean threadScoped,
            Connection connection);

    Mono<Void> partialInsert(UUID projectId, TraceUpdate traceUpdate, UUID traceId, Connection connection);

    Mono<List<WorkspaceAndResourceId>> getTraceWorkspace(Set<UUID> traceIds, Connection connection);

    /**
     * Batch insert without a caller-supplied connection.
     *
     * <p>Exists so the write-path choice happens BEFORE a connection is allocated: the JSONEachRow path
     * uses the v2 client's own HTTP pool and needs no R2DBC connection at all, and
     * {@code TransactionTemplateAsync#nonTransaction} does not close what it hands out. Allocating one
     * per batch and never using it is pure waste on a path whose point is removing per-batch overhead.
     */
    Mono<Long> batchInsert(List<Trace> traces);

    /**
     * Previous-day trace counts per workspace and project. Callers drop demo projects and re-aggregate via
     * {@link DemoDataExclusionUtils}, so the exclusion never reaches the query text.
     */
    Flux<WorkspaceProjectCount> countTracesPerWorkspaceProject();

    Mono<Set<UUID>> getProjectsWithTracesInRange(Collection<Pair<String, UUID>> workspaceProjectPairs, Instant from,
            Instant to, Connection connection);

    Mono<Set<UUID>> getProjectsWithMinTracesInRange(Collection<Pair<String, UUID>> workspaceProjectPairs,
            Instant from, Instant to, int minTraces, Connection connection);

    Mono<UUID> getProjectIdFromTrace(UUID traceId);

    Mono<Map<UUID, UUID>> getProjectIdsByTraceIds(List<UUID> traceIds);

    Mono<Map<UUID, Set<String>>> getThreadIdsByTraceIds(Set<UUID> traceIds);

    Mono<Map<UUID, Set<UUID>>> getAllProjectIdsByTraceIds(Set<UUID> traceIds);

    Mono<Map<UUID, Set<UUID>>> getAllProjectIdsByTraceIdsBounded(Set<UUID> traceIds);

    Mono<Set<UUID>> getTraceIdsInProject(Set<UUID> traceIds, UUID projectId);

    Mono<Map<UUID, Instant>> getStartTimesByTraceIds(Set<UUID> traceIds, String workspaceId);

    /**
     * Of the given ids, the {@code (project id, trace id)} pairs an SDK logged — {@link Source#isLoggingSource}
     * expressed as a query, so legacy {@code unknown} rows count as SDK the same way it treats {@code null}. A trace
     * id reused across projects is judged in each project on its own.
     */
    Mono<Set<Pair<UUID, UUID>>> getLoggingSourceIds(Set<UUID> projectIds, Set<UUID> traceIds);

    /** Same as {@link #countTracesPerWorkspaceProject()}, broken down by user for the BI events. */
    Flux<WorkspaceProjectUserCount> getTraceBIInformationPerProject();

    Mono<ProjectStats> getStats(TraceSearchCriteria criteria);

    Mono<Map<UUID, ProjectStats>> getStatsByProjectIds(List<UUID> projectIds, String workspaceId,
            List<? extends Filter> filters, Instant fromTime, Instant toTime);

    Mono<Set<UUID>> getTraceIdsByThreadIds(UUID projectId, List<String> threadIds, Connection connection);

    Flux<UUID> getTraceIdsByProjectId(UUID projectId, UUID lastId, int limit, Connection connection);

    Mono<Trace> getPartialById(UUID id);

    Flux<Trace> search(int limit, TraceSearchCriteria criteria);

    /** As {@link #search}, but emits each trace as it is mapped, so a cancel stops the read at the next row. */
    Flux<Trace> searchUnbuffered(int limit, TraceSearchCriteria criteria);

    Mono<Long> countTraces(Set<UUID> projectIds);

    Mono<List<TraceThread>> getMinimalThreadInfoByIds(UUID projectId, Set<String> threadId);

    Mono<Void> bulkUpdate(@NonNull Set<UUID> ids, @NonNull TraceUpdate update, boolean mergeTags);

    /**
     * Bulk delete traces for data retention enforcement (applyToPast=true).
     * Deletes traces in [lowerBound, cutoffId) that are not linked to experiments.
     *
     * @param workspaceIds workspaces whose traces should be purged
     * @param cutoffId     UUID v7 upper bound (exclusive)
     * @param lowerBound   UUID v7 lower bound (inclusive) — typically cutoff minus buffer days
     */
    Mono<Long> deleteForRetention(List<String> workspaceIds, UUID cutoffId, UUID lowerBound);

    /**
     * Bulk delete traces for data retention enforcement (applyToPast=false).
     * Each workspace has its own lower bound (max of rule minId and cutoff-buffer).
     *
     * @param workspaceMinIds map of workspace_id to its effective lower bound
     * @param cutoffId        UUID v7 upper bound (exclusive)
     * @param lowerBound      global lower bound for experiment_items subquery
     */
    Mono<Long> deleteForRetentionBounded(Map<String, UUID> workspaceMinIds, UUID cutoffId, UUID lowerBound);

    /**
     * Lightweight pre-delete count for observability.
     * Counts traces in [lowerBound, cutoffId) without the experiment_items exclusion subquery
     * to avoid join cost. This is an upper-bound ceiling with >99% precision (very few traces
     * are linked to experiments in practice).
     */
    Mono<Long> countForRetention(List<String> workspaceIds, UUID cutoffId, UUID lowerBound);

    /**
     * Scout for the first day with trace data in a month-sized range.
     * Used to find the actual start of data for huge workspaces where the full estimation query fails.
     *
     * @return the first date with data as an Instant (start of day UTC), or empty if no data in range.
     *         Throws with code 158 if even the month range exceeds row limits.
     */
    Mono<Instant> scoutFirstDayWithData(String workspaceId, UUID rangeStart, UUID rangeEnd);
}

@Slf4j
@Singleton
@RequiredArgsConstructor(onConstructor_ = @Inject)
class TraceDAOImpl implements TraceDAO {

    /**
     * The read/insert-facing trace table, and the mutation target while the sharding-readiness wrap is off. Only
     * {@link #tracesMutationTable()} may use these two constants to name a mutation's table — see its Javadoc and
     * {@code TraceMutationRoutingArchTest}.
     */
    private static final String TRACES_TABLE = "traces";

    /** The {@code MergeTree} shard beneath the {@code Distributed} wrapper, and the mutation target once it is live. */
    private static final String TRACES_LOCAL_TABLE = "traces_local";

    private static final String TRACE_SEARCH_CLAUSE = """
            (ilike(id, :search_text)
            OR ilike(name, :search_text)
            OR ilike(input, :search_text)
            OR ilike(output, :search_text)
            OR ilike(metadata, :search_text)
            OR ilike(error_info, :search_text)
            OR arrayExists(element -> ilike(element, :search_text), tags)
            OR ilike(thread_id, :search_text))""";

    /**
     * This query handles the insertion of a new trace into the database in two cases:
     * 1. When the trace does not exist in the database.
     * 2. When the trace exists in the database but the provided trace has different values for the fields such as end_time, input, output, metadata and tags.
     * <p>
     * The {@code old_trace} read carries the {@code <id_weeks>} bound, see {@link #SELECT_TARGET_PROJECTS_FOR_TRACES}.
     **/
    //TODO: refactor to implement proper conflict resolution
    private static final String INSERT = """
            INSERT INTO traces (
                id,
                project_id,
                workspace_id,
                name,
                start_time,
                end_time,
                input,
                output,
                metadata,
                tags,
                error_info,
                created_at,
                created_by,
                last_updated_by,
                thread_id,
                visibility_mode,
                truncation_threshold,
                input_slim,
                output_slim,
                ttft,
                source,
                environment
            )
            SELECT
                new_trace.id as id,
                multiIf(
                    LENGTH(CAST(old_trace.project_id AS Nullable(String))) > 0 AND notEquals(old_trace.project_id, new_trace.project_id), leftPad('', 40, '*'),
                    LENGTH(CAST(old_trace.project_id AS Nullable(String))) > 0, old_trace.project_id,
                    new_trace.project_id
                ) as project_id,
                new_trace.workspace_id as workspace_id,
                multiIf(
                    LENGTH(old_trace.name) > 0, old_trace.name,
                    new_trace.name
                ) as name,
                multiIf(
                    notEquals(old_trace.start_time, toDateTime64('1970-01-01 00:00:00.000', 9)) AND old_trace.start_time >= toDateTime64('1970-01-01 00:00:00.000', 9), old_trace.start_time,
                    new_trace.start_time
                ) as start_time,
                multiIf(
                    notEquals(old_trace.end_time, toDateTime64('1970-01-01 00:00:00.000', 9)) AND old_trace.end_time >= toDateTime64('1970-01-01 00:00:00.000', 9), old_trace.end_time,
                    new_trace.end_time
                ) as end_time,
                multiIf(
                    LENGTH(old_trace.input) > 0, old_trace.input,
                    new_trace.input
                ) as input,
                multiIf(
                    LENGTH(old_trace.output) > 0, old_trace.output,
                    new_trace.output
                ) as output,
                multiIf(
                    LENGTH(old_trace.metadata) > 0, old_trace.metadata,
                    new_trace.metadata
                ) as metadata,
                multiIf(
                    notEmpty(old_trace.tags), old_trace.tags,
                    new_trace.tags
                ) as tags,
                multiIf(
                    LENGTH(old_trace.error_info) > 0, old_trace.error_info,
                    new_trace.error_info
                ) as error_info,
                multiIf(
                    notEquals(old_trace.created_at, toDateTime64('1970-01-01 00:00:00.000', 9)) AND old_trace.created_at >= toDateTime64('1970-01-01 00:00:00.000', 9), old_trace.created_at,
                    new_trace.created_at
                ) as created_at,
                multiIf(
                    LENGTH(old_trace.created_by) > 0, old_trace.created_by,
                    new_trace.created_by
                ) as created_by,
                new_trace.last_updated_by as last_updated_by,
                multiIf(
                    LENGTH(old_trace.thread_id) > 0, old_trace.thread_id,
                    new_trace.thread_id
                ) as thread_id,
                multiIf(
                    notEquals(old_trace.visibility_mode, 'unknown'), old_trace.visibility_mode,
                    new_trace.visibility_mode
                ) as visibility_mode,
                new_trace.truncation_threshold as truncation_threshold,
                multiIf(
                    notEmpty(old_trace.input) AND notEmpty(old_trace.input_slim), old_trace.input_slim,
                    new_trace.input_slim
                ) as input_slim,
                multiIf(
                    notEmpty(old_trace.output) AND notEmpty(old_trace.output_slim), old_trace.output_slim,
                    new_trace.output_slim
                ) as output_slim,
                multiIf(
                    old_trace.id != '' AND NOT isNaN(old_trace.ttft), old_trace.ttft,
                    new_trace.ttft
                ) as ttft,
                multiIf(
                    notEquals(old_trace.source, 'unknown'), old_trace.source,
                    new_trace.source
                ) as source,
                multiIf(
                    notEmpty(old_trace.environment), old_trace.environment,
                    new_trace.environment
                ) as environment
            FROM (
                SELECT
                    :id as id,
                    :project_id as project_id,
                    :workspace_id as workspace_id,
                    :name as name,
                    parseDateTime64BestEffort(:start_time, 9) as start_time,
                    parseDateTime64BestEffort(:end_time, 9) as end_time,
                    payload.input as input,
                    payload.output as output,
                    payload.metadata as metadata,
                    :tags as tags,
                    :error_info as error_info,
                    now64(9) as created_at,
                    :user_name as created_by,
                    :user_name as last_updated_by,
                    :thread_id as thread_id,
                    if(:visibility_mode IS NULL, 'default', :visibility_mode) as visibility_mode,
                    :truncation_threshold as truncation_threshold,
                    payload.input_slim as input_slim,
                    payload.output_slim as output_slim,
                    :ttft as ttft,
                    :source as source,
                    :environment as environment
                FROM input('input String, output String, metadata String, input_slim String, output_slim String') AS payload
            ) as new_trace
            LEFT JOIN (
                SELECT
                    *, truncated_input, truncated_output
                FROM traces
                WHERE id = :id
                AND workspace_id = :workspace_id
                <if(id_weeks)>AND toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1))) IN :id_weeks<endif>
                ORDER BY (workspace_id, project_id, id) DESC, last_updated_at DESC
                LIMIT 1
            ) as old_trace
            ON new_trace.id = old_trace.id
            SETTINGS log_comment = '<log_comment>'
            FORMAT Values (:input, :output, :metadata, :input_slim, :output_slim)
            """;

    /***
     * Handles the update of a trace when the trace already exists in the database.
     * <p>
     * The {@code stored_trace} read carries the {@code <id_weeks>} bound, see
     * {@link #SELECT_TARGET_PROJECTS_FOR_TRACES}.
     ***/
    private static final String UPDATE = """
            INSERT INTO traces (
            	id, project_id, workspace_id, name, start_time, end_time, input, output, metadata, tags, error_info, created_at, created_by, last_updated_by, thread_id, visibility_mode, truncation_threshold, input_slim, output_slim, ttft, source, environment
            )
            SELECT
            	stored_trace.id,
            	stored_trace.project_id,
            	stored_trace.workspace_id,
            	<if(name)> :name <else> stored_trace.name <endif> as name,
            	stored_trace.start_time,
            	<if(end_time)> parseDateTime64BestEffort(:end_time, 9) <else> stored_trace.end_time <endif> as end_time,
            	<if(input)> payload.input <else> stored_trace.input <endif> as input,
            	<if(output)> payload.output <else> stored_trace.output <endif> as output,
            	<if(metadata)> payload.metadata <else> stored_trace.metadata <endif> as metadata,
            	<if(tags)> :tags <else> stored_trace.tags <endif> as tags,
            	<if(error_info)> :error_info <else> stored_trace.error_info <endif> as error_info,
            	stored_trace.created_at,
            	stored_trace.created_by,
                :user_name as last_updated_by,
                <if(thread_id)> :thread_id <else> stored_trace.thread_id <endif> as thread_id,
                stored_trace.visibility_mode,
                :truncation_threshold as truncation_threshold,
                <if(input)> payload.input_slim <else> stored_trace.input_slim <endif> as input_slim,
                <if(output)> payload.output_slim <else> stored_trace.output_slim <endif> as output_slim,
                <if(ttft)> :ttft <else> stored_trace.ttft <endif> as ttft,
                <if(source)> :source <else> stored_trace.source <endif> as source,
                <if(environment)> :environment <else> stored_trace.environment <endif> as environment
            FROM input('input String, output String, metadata String, input_slim String, output_slim String') AS payload
            CROSS JOIN (
                SELECT *
                FROM traces
                WHERE id = :id
                AND workspace_id = :workspace_id
                <if(id_weeks)>AND toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1))) IN :id_weeks<endif>
                ORDER BY (workspace_id, project_id, id) DESC, last_updated_at DESC
                LIMIT 1
            ) AS stored_trace
            SETTINGS log_comment = '<log_comment>'
            FORMAT Values (:input, :output, :metadata, :input_slim, :output_slim)
            """;

    /**
     * Reads the latest row per id rather than matching on any row. An out-of-order create leaves an earlier row
     * holding 'unknown' until the real source arrives (see the merge in the batch insert), and matching on any
     * row would read that 'unknown' as SDK and route a playground trace.
     * <p>
     * Takes the latest source with {@code argMax} rather than deduplicating whole rows: one column is all this
     * reads, so a hash aggregate over the few rows the id list admits costs about what the sort it replaces did.
     * <p>
     * Carries the {@code <id_weeks>} week bound — see {@link #SELECT_TARGET_PROJECTS_FOR_TRACES} (OPIK-8332).
     */
    private static final String SELECT_LOGGING_SOURCE_IDS = """
            SELECT project_id, id
            FROM (
                SELECT project_id, id, argMax(source, last_updated_at) AS source
                FROM traces
                WHERE workspace_id = :workspace_id
                AND project_id IN :project_ids
                AND id IN :ids
                <if(id_weeks)>AND toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1))) IN :id_weeks<endif>
                GROUP BY workspace_id, project_id, id
            )
            WHERE source IN :sources
            SETTINGS log_comment = '<log_comment>'
            ;
            """;

    /**
     * Query to get target project_ids from traces (executed separately to reduce table scans).
     * <p>
     * <b>The {@code <id_weeks>} slot is the week bound the trace-id-list reads carry (OPIK-8332); the others point
     * here.</b> It is the partition key of 000114 verbatim, so ClickHouse matches it as the key's own expression. An
     * {@code id IN} list prunes nothing by itself — {@code id_at} is derived from {@code id} through
     * {@code UUIDv7ToDateTime}, which the planner cannot see through — so without the bound the read opens parts in
     * every weekly partition.
     * <p>
     * A discrete set, not the min/max range {@link #SELECT_ALL_PROJECT_IDS_BY_TRACE_IDS_BOUNDED} uses: a range
     * brackets the id set's extremes, so one far-future id (a UUIDv7 minted with a bad clock) widens it across
     * centuries and re-admits every partition in between.
     * <p>
     * It is a strict consequence of {@code id IN :ids} and never a filter, which is what lets it be emitted with no
     * flag for which side of the cutover is live: {@link WeeklyPartitions#weeksOf} names the week under each
     * {@code id_at} type, so one rendered statement is correct against the legacy column and the successor alike. A
     * week derived in SQL from {@code :id} could not be: {@code UUIDv7ToDateTime} gives the honest instant, which the
     * legacy 32-bit {@code id_at} wraps for a far-future id, so that row would be missed. {@code weeksOf} returns
     * empty for an id set it cannot derive exactly, leaving the slot absent and the query unbounded — always correct
     * and merely slower, which is the only direction this can fail in.
     */
    private static final String SELECT_TARGET_PROJECTS_FOR_TRACES = """
            SELECT DISTINCT project_id
            FROM traces
            WHERE workspace_id = :workspace_id
            AND id IN :ids
            <if(id_weeks)>AND toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1))) IN :id_weeks<endif>
            SETTINGS log_comment = '<log_comment>'
            ;
            """;

    /**
     * Builds the {@code value_by_author} map with composite keys for feedback scores.
     * Key format: {@code author} + optional {@code _queueId} + optional {@code _spanId} (ensures uniqueness across
     * queues/spans). Value tuple: (value, reason, category_name, source, last_updated_at, span_type, span_id,
     * source_queue_id, author).
     *
     * <p>experiments_agg collapses to a single canonical row per trace_id (the most recent experiment,
     * by UUIDv7-ordered id) so the trace-by-id LEFT JOIN cannot fan a trace that belongs to multiple
     * experiments into multiple rows — which surfaced as an IndexOutOfBoundsException 500 on GET by id
     * and non-deterministic experiment metadata (OPIK-7396).
     *
     * <p>The {@code traces} access carries the {@code <id_weeks>} week bound — see
     * {@link #SELECT_TARGET_PROJECTS_FOR_TRACES} (OPIK-8332). Only that access: the other arms read other tables,
     * whose partitioning is a separate slice.
     *
     * <p>Both {@code spans} accesses are bounded to {@code trace_span_weeks}, sourced as described in
     * {@link #SELECT_TRACES_SPANS_STATS}.
     *
     * <p>A trace id can exist in more than one project. The trace row returned is the one with the highest
     * {@code project_id}, and every joined subquery (spans, comments, feedback scores, span feedback scores,
     * guardrails and annotation queues) is keyed on {@code (id, project_id)}, so the aggregates come from that same
     * project. The project lookups by trace id ({@link #SELECT_PROJECT_ID_FROM_TRACE} and
     * {@link #SELECT_DETAILS_BY_ID}) resolve the highest {@code project_id} in the same way.
     * {@code experiments_agg} is keyed on {@code trace_id} only, because {@code experiment_items.project_id} holds
     * the project the item named, which can differ from the trace's project.
     */
    // join_algorithm='hash': the default parallel_hash preallocates a hash table per thread; on these joins a single hash
    // table uses a fraction of the memory and less CPU (OPIK-9795). Trade-off: the planner no longer moves the filtered
    // span-level authored scores to the build side, so batches and very large traces read and build all target_spans.
    private static final String SELECT_BY_IDS = """
            WITH <if(spans_partitioned)>trace_span_weeks AS (
                <if(span_weeks_bound)>
                SELECT DISTINCT id_week AS week
                FROM span_weeks
                <else>
                SELECT DISTINCT toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1))) AS week
                FROM spans
                <endif>
                WHERE workspace_id = :workspace_id
                <if(has_target_projects)>AND project_id IN :target_project_ids<endif>
                AND trace_id IN :ids
            ), <endif>target_spans AS (
                SELECT project_id, id, trace_id, type
                FROM spans
                WHERE workspace_id = :workspace_id
                <if(has_target_projects)>AND project_id IN :target_project_ids<endif>
                AND trace_id IN :ids
                <if(spans_partitioned)>AND toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1))) IN (SELECT arrayJoin((SELECT groupArray(week) FROM trace_span_weeks)))<endif>
                ORDER BY (workspace_id, project_id, trace_id, id) DESC, last_updated_at DESC
                LIMIT 1 BY workspace_id, project_id, id
            ),
            feedback_scores_deduped AS (
                SELECT workspace_id,
                       project_id,
                       entity_id,
                       name,
                       category_name,
                       value,
                       reason,
                       source,
                       created_by,
                       last_updated_by,
                       created_at,
                       last_updated_at,
                       author,
                       source_queue_id,
                       evaluator_revision
                FROM (
                    SELECT workspace_id,
                           project_id,
                           entity_id,
                           name,
                           category_name,
                           value,
                           reason,
                           source,
                           created_by,
                           last_updated_by,
                           created_at,
                           last_updated_at,
                       feedback_scores.last_updated_by AS author,
                       CAST('' AS FixedString(36)) AS source_queue_id,
                       evaluator_revision
                    FROM feedback_scores
                    WHERE entity_type = 'trace'
                    AND workspace_id = :workspace_id
                    <if(has_target_projects)>AND project_id IN :target_project_ids<endif>
                    AND entity_id IN :ids
                    UNION ALL
                    SELECT
                        workspace_id,
                        project_id,
                        entity_id,
                        name,
                        category_name,
                        value,
                        reason,
                        source,
                        created_by,
                        last_updated_by,
                        created_at,
                        last_updated_at,
                        author,
                        source_queue_id,
                        evaluator_revision
                   FROM authored_feedback_scores
                   WHERE entity_type = 'trace'
                     AND workspace_id = :workspace_id
                     <if(has_target_projects)>AND project_id IN :target_project_ids<endif>
                     AND entity_id IN :ids
                )
                ORDER BY last_updated_at DESC
                LIMIT 1 BY workspace_id, project_id, entity_id, name, author, source_queue_id
             ),
             feedback_scores_grouped AS (
                 SELECT
                     workspace_id,
                     project_id,
                     entity_id,
                     name,
                     groupArray(tuple(value, reason, category_name, source, author, created_by, last_updated_by, created_at, last_updated_at, source_queue_id, evaluator_revision)) AS entries
                 FROM feedback_scores_deduped
                 GROUP BY workspace_id, project_id, entity_id, name
             ), feedback_scores_final AS (
                 SELECT
                     workspace_id,
                     project_id,
                     entity_id,
                     name,
                     arrayStringConcat(arrayMap(e -> e.3, entries), ', ') AS category_name,
                     IF(length(entries) = 1, entries[1].1, toDecimal64(arrayAvg(arrayMap(e -> e.1, entries)), 9)) AS value,
                     IF(length(entries) = 1, entries[1].2, arrayStringConcat(arrayMap(e -> if(e.2 = '', '\\<no reason>', e.2), entries), ', ')) AS reason,
                     entries[1].4 AS source,
                     mapFromArrays(
                             arrayMap(e -> if(e.10 = '', e.5, concat(e.5, '_', toString(e.10))), entries),
                             arrayMap(e -> tuple(e.1, e.2, e.3, e.4, e.9, '', '', e.10, e.5, e.11), entries)
                     ) AS value_by_author,
                     arrayStringConcat(arrayMap(e -> e.6, entries), ', ') AS created_by,
                     arrayStringConcat(arrayMap(e -> e.7, entries), ', ') AS last_updated_by,
                     arrayMin(arrayMap(e -> e.8, entries)) AS created_at,
                     arrayMax(arrayMap(e -> e.9, entries)) AS last_updated_at
                 FROM feedback_scores_grouped
            ), span_feedback_scores_deduped AS (
                SELECT workspace_id,
                       project_id,
                       trace_id,
                       span_id,
                       span_type,
                       name,
                       category_name,
                       value,
                       reason,
                       source,
                       created_by,
                       last_updated_by,
                       created_at,
                       last_updated_at,
                       author,
                       source_queue_id,
                       evaluator_revision
                FROM (
                    SELECT fs.workspace_id,
                           fs.project_id,
                           s.trace_id,
                           s.id AS span_id,
                           s.type AS span_type,
                           fs.name,
                           fs.category_name,
                           fs.value,
                           fs.reason,
                           fs.source,
                           fs.created_by,
                           fs.last_updated_by,
                           fs.created_at,
                           fs.last_updated_at,
                           fs.last_updated_by AS author,
                           CAST('' AS FixedString(36)) AS source_queue_id,
                           fs.evaluator_revision
                    FROM feedback_scores AS fs
                    INNER JOIN target_spans s ON fs.entity_id = s.id AND fs.project_id = s.project_id
                    WHERE fs.entity_type = 'span'
                    AND fs.workspace_id = :workspace_id
                    <if(has_target_projects)>AND fs.project_id IN :target_project_ids<endif>
                    UNION ALL
                    SELECT afs.workspace_id,
                           afs.project_id,
                           s.trace_id,
                           s.id AS span_id,
                           s.type AS span_type,
                           afs.name,
                           afs.category_name,
                           afs.value,
                           afs.reason,
                           afs.source,
                           afs.created_by,
                           afs.last_updated_by,
                           afs.created_at,
                           afs.last_updated_at,
                           afs.author,
                           afs.source_queue_id,
                           afs.evaluator_revision
                    FROM authored_feedback_scores AS afs
                    INNER JOIN target_spans s ON afs.entity_id = s.id AND afs.project_id = s.project_id
                    WHERE afs.entity_type = 'span'
                    AND afs.workspace_id = :workspace_id
                    <if(has_target_projects)>AND afs.project_id IN :target_project_ids<endif>
                )
                ORDER BY last_updated_at DESC
                LIMIT 1 BY workspace_id, project_id, span_id, name, author, source_queue_id
            ), span_feedback_scores_grouped AS (
                SELECT
                    workspace_id,
                    project_id,
                    trace_id,
                    name,
                    groupArray(tuple(value, reason, category_name, source, author, created_by, last_updated_by, created_at, last_updated_at, span_type, span_id, source_queue_id, evaluator_revision)) AS entries
                FROM span_feedback_scores_deduped
                GROUP BY workspace_id, project_id, trace_id, name
            ), span_feedback_scores_final AS (
                SELECT
                    workspace_id,
                    project_id,
                    trace_id,
                    name,
                    arrayStringConcat(arrayMap(e -> e.3, entries), ', ') AS category_name,
                    IF(length(entries) = 1, entries[1].1, toDecimal64(arrayAvg(arrayMap(e -> e.1, entries)), 9)) AS value,
                    IF(length(entries) = 1,
                        entries[1].2,
                        arrayStringConcat(
                            arrayFilter(x -> x != '' AND x != '\\<no reason>', arrayMap(e -> e.2, entries)),
                            ', '
                        )
                    ) AS reason,
                    entries[1].4 AS source,
                    mapFromArrays(
                            arrayMap(e -> concat(e.5, if(e.12 = '', '', concat('_', toString(e.12))), if(e.11 IS NULL OR e.11 = '', '', concat('_', toString(e.11)))), entries),
                            arrayMap(e -> tuple(e.1, e.2, e.3, e.4, e.9, e.10, e.11, e.12, e.5, e.13), entries)
                    ) AS value_by_author,
                    arrayStringConcat(arrayMap(e -> e.6, entries), ', ') AS created_by,
                    arrayStringConcat(arrayMap(e -> e.7, entries), ', ') AS last_updated_by,
                    arrayMin(arrayMap(e -> e.8, entries)) AS created_at,
                    arrayMax(arrayMap(e -> e.9, entries)) AS last_updated_at
                FROM span_feedback_scores_grouped
            ), spans_deduped AS (
                SELECT
                    project_id,
                    trace_id,
                    id,
                    type,
                    usage,
                    total_estimated_cost,
                    provider
                FROM spans
                WHERE workspace_id = :workspace_id
                <if(has_target_projects)>AND project_id IN :target_project_ids<endif>
                AND trace_id IN :ids
                <if(spans_partitioned)>AND toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1))) IN (SELECT arrayJoin((SELECT groupArray(week) FROM trace_span_weeks)))<endif>
                ORDER BY (workspace_id, project_id, trace_id, id) DESC, last_updated_at DESC
                LIMIT 1 BY workspace_id, project_id, id
            ), spans_agg AS (
                SELECT
                    project_id,
                    trace_id,
                    sumMap(usage) as usage,
                    sum(total_estimated_cost) as total_estimated_cost,
                    count(id) AS span_count,
                    toInt64(countIf(type = 'llm')) AS llm_span_count,
                    countIf(type = 'tool') > 0 AS has_tool_spans,
                    arraySort(groupUniqArrayIf(provider, provider != '')) as providers
                FROM spans_deduped
                GROUP BY project_id, trace_id
            ), experiments_agg AS (
                SELECT
                    ei.trace_id,
                    if(div.id != '', div.dataset_item_id, ei.dataset_item_id) AS experiment_dataset_item_id,
                    e.id AS experiment_id,
                    e.name AS experiment_name,
                    e.dataset_id AS experiment_dataset_id
                FROM (
                    SELECT DISTINCT experiment_id, trace_id, dataset_item_id
                    FROM experiment_items
                    WHERE workspace_id = :workspace_id
                    AND trace_id IN :ids
                ) ei
                LEFT JOIN (
                    SELECT id, dataset_item_id
                    FROM dataset_item_versions
                    WHERE workspace_id = :workspace_id
                    AND id IN (
                        SELECT dataset_item_id FROM experiment_items
                        WHERE workspace_id = :workspace_id AND trace_id IN :ids
                    )
                ) div ON div.id = ei.dataset_item_id
                INNER JOIN (
                    SELECT id, name, dataset_id
                    FROM experiments
                    WHERE workspace_id = :workspace_id
                    ORDER BY (workspace_id, dataset_id, id) DESC, last_updated_at DESC
                    LIMIT 1 BY id
                ) e ON ei.experiment_id = e.id
                ORDER BY trace_id, experiment_id DESC
                LIMIT 1 BY trace_id
            )
            <if(include_annotation_queues)>
            , trace_scope_queues AS (
                SELECT id, name
                FROM annotation_queues
                WHERE workspace_id = :workspace_id
                <if(has_target_projects)>AND project_id IN :target_project_ids<endif>
                AND scope = 'trace'
                ORDER BY id DESC, last_updated_at DESC
                LIMIT 1 BY id
            ), trace_annotation_queues AS (
                SELECT project_id,
                       trace_id,
                       groupArray(tuple(id, name)) AS annotation_queues
                FROM (
                    SELECT DISTINCT aqi.queue_id as id, aq.name as name, aqi.project_id as project_id, aqi.item_id as trace_id
                    FROM (
                        SELECT queue_id, project_id, item_id
                        FROM annotation_queue_items
                        WHERE workspace_id = :workspace_id
                        <if(has_target_projects)>AND project_id IN :target_project_ids<endif>
                        AND queue_id IN (SELECT id FROM trace_scope_queues)
                        AND item_id IN :ids
                    ) AS aqi
                    JOIN trace_scope_queues AS aq ON aq.id = aqi.queue_id
                ) AS queues_with_trace_id
                GROUP BY project_id, trace_id
            )
            <endif>
            SELECT
                t.*,
                t.id as id,
                t.project_id as project_id,
                s.usage as usage,
                s.total_estimated_cost as total_estimated_cost,
                s.span_count AS span_count,
                s.llm_span_count AS llm_span_count,
                s.has_tool_spans AS has_tool_spans,
                s.providers as providers,
                c.comments as comments,
                fs.feedback_scores_list as feedback_scores_list,
                sfs.span_feedback_scores_list as span_feedback_scores_list,
                gr.guardrails as guardrails_validations,
                eaag.experiment_id as experiment_id,
                eaag.experiment_name as experiment_name,
                eaag.experiment_dataset_id as experiment_dataset_id,
                eaag.experiment_dataset_item_id as experiment_dataset_item_id
                <if(include_annotation_queues)>, taq.annotation_queues as annotation_queues<endif>
            FROM (
                SELECT
                    *,
                    duration
                FROM traces
                WHERE workspace_id = :workspace_id
                <if(has_target_projects)>AND project_id IN :target_project_ids<endif>
                AND id IN :ids
                <if(id_weeks)>AND toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1))) IN :id_weeks<endif>
                ORDER BY (workspace_id, project_id, id) DESC, last_updated_at DESC
                LIMIT 1 BY id
            ) AS t
            LEFT JOIN spans_agg s ON t.id = s.trace_id AND t.project_id = s.project_id
            LEFT JOIN experiments_agg eaag ON eaag.trace_id = t.id
            <if(include_annotation_queues)>LEFT JOIN trace_annotation_queues taq ON taq.trace_id = t.id AND taq.project_id = t.project_id<endif>
            LEFT JOIN (
                SELECT
                    project_id,
                    entity_id,
                    groupUniqArrayArray(comments_array) as comments
                FROM (
                    SELECT
                        project_id,
                        entity_id,
                        groupArray(tuple(id, text, created_at, last_updated_at, created_by, last_updated_by, source_queue_id, entity_id)) AS comments_array
                    FROM (
                        SELECT
                            id,
                            text,
                            created_at,
                            last_updated_at,
                            created_by,
                            last_updated_by,
                            source_queue_id,
                            entity_id,
                            project_id
                        FROM comments
                        WHERE workspace_id = :workspace_id
                        <if(has_target_projects)>AND project_id IN :target_project_ids<endif>
                        AND entity_id IN :ids
                        ORDER BY (workspace_id, project_id, entity_id, id) DESC, last_updated_at DESC
                        LIMIT 1 BY project_id, id
                    )
                    GROUP BY project_id, entity_id
                )
                GROUP BY project_id, entity_id
            ) AS c ON t.id = c.entity_id AND t.project_id = c.project_id
            LEFT JOIN (
                SELECT
                    project_id,
                    entity_id,
                    mapFromArrays(
                            groupArray(name),
                            groupArray(value)
                    ) AS feedback_scores,
                    groupArray(tuple(
                        name,
                        category_name,
                        value,
                        reason,
                        source,
                        value_by_author,
                        created_at,
                        last_updated_at,
                        created_by,
                        last_updated_by
                    )) AS feedback_scores_list
                FROM feedback_scores_final
                GROUP BY workspace_id, project_id, entity_id
            ) AS fs ON t.id = fs.entity_id AND t.project_id = fs.project_id
            LEFT JOIN (
                SELECT
                    project_id,
                    trace_id,
                    groupArray(tuple(
                        name,
                        category_name,
                        value,
                        reason,
                        source,
                        value_by_author,
                        created_at,
                        last_updated_at,
                        created_by,
                        last_updated_by
                    )) AS span_feedback_scores_list
                FROM span_feedback_scores_final
                GROUP BY workspace_id, project_id, trace_id
            ) AS sfs ON t.id = sfs.trace_id AND t.project_id = sfs.project_id
            LEFT JOIN (
                SELECT
                    project_id,
                    entity_id,
                    groupArray(tuple(
                         entity_id,
                         secondary_entity_id,
                         project_id,
                         name,
                         result
                    )) as guardrails
                FROM (
                    SELECT
                        *
                    FROM guardrails
                    WHERE entity_type = 'trace'
                    AND workspace_id = :workspace_id
                    <if(has_target_projects)>AND project_id IN :target_project_ids<endif>
                    AND entity_id IN :ids
                    ORDER BY (workspace_id, project_id, entity_type, entity_id, id) DESC, last_updated_at DESC
                    LIMIT 1 BY project_id, entity_id, id
                )
                GROUP BY workspace_id, project_id, entity_type, entity_id
            ) AS gr ON t.id = gr.entity_id AND t.project_id = gr.project_id
            SETTINGS log_comment = '<log_comment>', join_algorithm = 'hash'
            ;
            """;

    /** Carries the {@code <id_weeks>} bound, see {@link #SELECT_TARGET_PROJECTS_FOR_TRACES}. */
    private static final String SELECT_DETAILS_BY_ID = """
            SELECT
                workspace_id,
                project_id
            FROM traces
            WHERE workspace_id IN :workspace_ids
            AND id = :id
            <if(id_weeks)>AND toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1))) IN :id_weeks<endif>
            ORDER BY workspace_id DESC, project_id DESC
            LIMIT 1
            SETTINGS log_comment = '<log_comment>'
            ;
            """;

    /**
     * Two-phase, wide-column-deferred trace page query.
     * <p>
     * Phase 1 ({@code page_ids}) paginates on the light, deduped id + sort-key set only — wide text columns
     * (input/output/metadata) are dropped from the scanned {@code traces_deduped} CTE unless the sort targets them
     * ({@code sort_needs_wide}). Phase 2 ({@code page_wide}) re-reads the full rows, including wide columns, for just
     * the page ids. The custom {@code sort_fields} are rendered into both the {@code page_ids} ORDER BY (so pagination
     * picks the right page) and the final ORDER BY (so the page is returned in order); {@code page_wide}'s own order is
     * immaterial since it is id-bounded and {@code LIMIT 1 BY id}. Field exclusion ({@code exclude_fields}) and
     * truncation are layered on top without dropping the sort key.
     * <p>
     * Each {@code traces} id-range bound carries a parallel week-start bound: a strict consequence of
     * the id-range — and, unlike a {@code created_at} predicate, safe against late-arriving rows since it derives
     * from {@code id} — that lets the planner prune partitions once {@code traces} is partitioned.
     * <p>
     * <b>Both</b> operands are Date32 arithmetic — {@code toDate32(E) - toIntervalDay(toDayOfWeek(E, 1))}, the
     * partition expression from 000114 — and never {@code toMonday(E)} (OPIK-7456). {@code toMonday} returns a 16-bit
     * Date (1970..2149) and wraps at both ends, which breaks the invariant above: a far-future week folds into a past
     * one, so the bound becomes a filter rather than a pruning hint. Date32 saturates instead, so the expression is
     * honest for every id, and it still prunes, being the partition key's own.
     * <p>
     * <b>That is a property of the expression, not of the stored value, so the invariant is only complete on the
     * partitioned successor</b>, whose {@code id_at} is a {@code DateTime64}. Before 000114 — still the live schema
     * anywhere the cutover has not run — {@code id_at} is a 32-bit {@code DateTime} that has already truncated a
     * far-future timestamp into a plausible year, and no read predicate can recover the honest week from it. There the
     * wrap is latent rather than fixed: it resolves when the table is migrated, not here. What this does fix on both
     * schemas is the bound side, which reads the id directly and so is honest either way.
     * <p>
     * The bound side matters as much as the column: {@code :last_received_id} is a cursor lifted from a row this query
     * returned, so it is a real id and can itself be far-future, and the time bounds come from a caller-supplied
     * {@code Instant}. A wrapped <em>lower</em> bound only widens the window, but a wrapped <em>upper</em> bound
     * collapses it — every ordinary row has a later week, fails {@code <=}, and the page comes back empty. Deriving
     * both sides identically is what makes that checkable by reading one line instead of re-deriving the wrap
     * arithmetic per direction.
     * <p>
     * When aggregates are enrichment-only ({@code page_keyed_aggregates}, see
     * {@code shouldPageKeyAggregates}), the aggregate CTEs are keyed on
     * {@code IN (SELECT arrayJoin((SELECT groupArray(id) FROM page_ids)))} instead of
     * {@code trace_id_prefilter}: the inner scalar subquery is evaluated once and cached for the whole query,
     * so every aggregate scans only the page's traces instead of the full filtered project. The aggregate CTEs
     * referencing {@code page_ids} before its definition is fine — CTE names resolve independently of
     * declaration order.
     * <p>
     * A ClickHouse upgrade must re-verify the three behaviors this mode relies on (validated on 25.3 and 25.8):
     * forward CTE resolution, scalar-subquery caching (one evaluation reused across all reference sites — if the
     * cache stops applying, results stay correct but every aggregate silently regresses to a whole-project scan),
     * and primary-key pruning of the materialized IN-set.
     * <p>
     * {@code annotation_queue_items} is keyed {@code (workspace_id, project_id, queue_id, item_id)}, so the
     * annotation-queue CTE binds {@code queue_id} to the project's trace-scope queues before looking up
     * {@code item_id}. That is what lets the lookup use the full primary key instead of a generic scan of the
     * project's items (OPIK-5592).
     * <p>
     * Queue filtering goes through {@code annotation_queue_memberships} (trace id to its live trace-queue ids)
     * as an id set, never a join on every trace, so it narrows the traces scan and leaves the aggregates free
     * to be page-keyed. {@code annotation_queue_filters} can test any queue, so with them it holds every queue of
     * the project; with only {@code annotation_queue_id} it is narrowed to that queue, a primary-key lookup.
     * {@code annotation_queue_trace_ids} holds the traces passing the queue id and the filters that only keep
     * queued traces ({@code annotation_queue_narrows}); the stats templates also key their whole-project scans
     * (spans, scores, guardrails) on it. A trace in no queue is absent from the memberships, which is why filters
     * whose operators all accept an empty queue list ({@code annotation_queue_filters_match_unqueued}) exclude
     * the failing traces instead of selecting the passing ones. The same applies to the count and stats
     * templates.
     * <p>
     * On partitioned spans, with a page, a prefilter or a time window, {@code target_spans} and {@code spans_deduped}
     * are bounded to {@code trace_span_weeks}, sourced as described in {@link #SELECT_TRACES_SPANS_STATS}.
     */
    // join_algorithm='hash': the default parallel_hash preallocates a hash table per thread; on these joins a single hash
    // table uses a fraction of the memory and less CPU, at the same or lower latency (OPIK-9795).
    private static final String SELECT_BY_PROJECT_ID = """
            WITH <if(annotation_queue_filters || annotation_queue_id)>annotation_queue_memberships AS (
                SELECT item_id AS trace_id, groupUniqArray(queue_id) AS annotation_queue_ids
                FROM annotation_queue_items
                WHERE workspace_id = :workspace_id
                AND project_id = :project_id
                <if(!annotation_queue_filters)>AND queue_id = :annotation_queue_id<endif>
                AND queue_id IN (
                    SELECT id FROM annotation_queues
                    WHERE workspace_id = :workspace_id AND project_id = :project_id AND scope = 'trace'
                )
                GROUP BY item_id
            ), <endif><if(annotation_queue_narrows)>annotation_queue_trace_ids AS (
                SELECT trace_id
                FROM annotation_queue_memberships AS taqi
                WHERE 1 = 1
                <if(!annotation_queue_filters_match_unqueued)><if(annotation_queue_filters)> AND <annotation_queue_filters><endif><endif>
                <if(annotation_queue_id)> AND has(taqi.annotation_queue_ids, :annotation_queue_id)<endif>
            ), <endif><if(topic_filters)>topic_trace_ids AS (
                SELECT trace_id
                FROM (
                    SELECT trace_id, if(topic_id IN :topic_live_ids, topic_id, :topic_other_id) AS topic
                    FROM (
                        SELECT trace_id, topic_id, is_deleted
                        FROM trace_topics
                        WHERE workspace_id = :workspace_id
                        AND project_id = :topic_project_id
                        <if(uuid_from_time)> AND trace_id >= :uuid_from_time
                            AND (toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1)))
                                >= (toDate32(UUIDv7ToDateTime(toUUID(:uuid_from_time), 'UTC')) - toIntervalDay(toDayOfWeek(UUIDv7ToDateTime(toUUID(:uuid_from_time), 'UTC'), 1))) <endif>
                        <if(uuid_to_time)> AND trace_id \\<= :uuid_to_time
                            AND (toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1)))
                                \\<= (toDate32(UUIDv7ToDateTime(toUUID(:uuid_to_time), 'UTC')) - toIntervalDay(toDayOfWeek(UUIDv7ToDateTime(toUUID(:uuid_to_time), 'UTC'), 1))) <endif>
                        <if(last_received_id)> AND trace_id \\< :last_received_id
                            AND (toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1)))
                                \\<= (toDate32(UUIDv7ToDateTime(toUUID(:last_received_id), 'UTC')) - toIntervalDay(toDayOfWeek(UUIDv7ToDateTime(toUUID(:last_received_id), 'UTC'), 1))) <endif>
                        ORDER BY workspace_id, project_id, trace_id, last_updated_at DESC, source = 'run' DESC
                        LIMIT 1 BY workspace_id, project_id, trace_id
                    )
                    WHERE is_deleted = 0
                )
                WHERE <topic_filters>
            ), <endif><if(trace_span_weeks)>trace_span_weeks AS (
                <if(span_weeks_bound)>
                SELECT DISTINCT id_week AS week
                FROM span_weeks
                <else>
                SELECT DISTINCT toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1))) AS week
                FROM spans
                <endif>
                WHERE workspace_id = :workspace_id
                AND project_id = :project_id
                <if(page_keyed_aggregates)>AND trace_id IN (SELECT arrayJoin((SELECT groupArray(id) FROM page_ids)))
                <elseif(trace_id_prefilter)>AND trace_id IN (SELECT id FROM trace_id_prefilter)
                <else>
                <if(uuid_from_time)>AND trace_id >= :uuid_from_time<endif>
                <if(uuid_to_time)>AND trace_id \\<= :uuid_to_time<endif>
                <endif>
            ), <endif><if(trace_id_prefilter)>trace_id_prefilter AS (
                SELECT DISTINCT id
                FROM traces
                WHERE workspace_id = :workspace_id
                AND project_id = :project_id
                <if(trace_ids)> AND id IN :trace_ids <endif>
                <if(id_weeks)>AND toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1))) IN :id_weeks<endif>
                <if(last_received_id)> AND id \\< :last_received_id
                    AND (toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1)))
                        \\<= (toDate32(UUIDv7ToDateTime(toUUID(:last_received_id), 'UTC')) - toIntervalDay(toDayOfWeek(UUIDv7ToDateTime(toUUID(:last_received_id), 'UTC'), 1))) <endif>
                <if(uuid_from_time)> AND id >= :uuid_from_time
                    AND (toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1)))
                        >= (toDate32(UUIDv7ToDateTime(toUUID(:uuid_from_time), 'UTC')) - toIntervalDay(toDayOfWeek(UUIDv7ToDateTime(toUUID(:uuid_from_time), 'UTC'), 1))) <endif>
                <if(uuid_to_time)> AND id \\<= :uuid_to_time
                    AND (toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1)))
                        \\<= (toDate32(UUIDv7ToDateTime(toUUID(:uuid_to_time), 'UTC')) - toIntervalDay(toDayOfWeek(UUIDv7ToDateTime(toUUID(:uuid_to_time), 'UTC'), 1))) <endif>
                <if(filters)><if(!guardrails_filters)> AND <filters> <endif><endif>
                <if(annotation_queue_narrows)> AND id IN (SELECT trace_id FROM annotation_queue_trace_ids) <endif>
                <if(annotation_queue_filters_match_unqueued)> AND id NOT IN (SELECT trace_id FROM annotation_queue_memberships AS taqi WHERE NOT (<annotation_queue_filters>)) <endif>
                <if(search_text)> AND <search_text> <endif>
                <if(traces_partitioned && search_text)>
                AND toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1))) IN (
                    SELECT DISTINCT toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1)))
                    FROM traces
                    WHERE workspace_id = :workspace_id AND project_id = :project_id
                    <if(uuid_from_time)> AND id >= :uuid_from_time<endif>
                    <if(uuid_to_time)> AND id \\<= :uuid_to_time<endif>
                    <if(last_received_id)> AND id \\< :last_received_id<endif>)
                <endif>
            ), <endif><if(!exclude_feedback_scores)>feedback_scores_deduped AS (
                SELECT workspace_id,
                       project_id,
                       entity_id,
                       name,
                       category_name,
                       value,
                       reason,
                       source,
                       created_by,
                       last_updated_by,
                       created_at,
                       last_updated_at,
                       author,
                       source_queue_id,
                       evaluator_revision
                FROM (
                    SELECT workspace_id,
                           project_id,
                           entity_id,
                           name,
                           category_name,
                           value,
                           reason,
                           source,
                           created_by,
                           last_updated_by,
                           created_at,
                           last_updated_at,
                           feedback_scores.last_updated_by AS author,
                           CAST('' AS FixedString(36)) AS source_queue_id,
                           evaluator_revision
                    FROM feedback_scores
                    WHERE entity_type = 'trace'
                      AND workspace_id = :workspace_id
                      AND project_id = :project_id
                      <if(page_keyed_aggregates)> AND entity_id IN (SELECT arrayJoin((SELECT groupArray(id) FROM page_ids)))
                      <elseif(trace_id_prefilter)> AND entity_id IN (SELECT id FROM trace_id_prefilter)
                      <else>
                      <if(uuid_from_time)> AND entity_id >= :uuid_from_time <endif>
                      <if(uuid_to_time)> AND entity_id \\<= :uuid_to_time <endif>
                      <endif>
                    UNION ALL
                    SELECT workspace_id,
                           project_id,
                           entity_id,
                           name,
                           category_name,
                           value,
                           reason,
                           source,
                           created_by,
                           last_updated_by,
                           created_at,
                           last_updated_at,
                           author,
                           source_queue_id,
                           evaluator_revision
                    FROM authored_feedback_scores
                    WHERE entity_type = 'trace'
                      AND workspace_id = :workspace_id
                      AND project_id = :project_id
                      <if(annotation_queue_id)>AND source_queue_id = :annotation_queue_id<endif>
                      <if(page_keyed_aggregates)> AND entity_id IN (SELECT arrayJoin((SELECT groupArray(id) FROM page_ids)))
                      <elseif(trace_id_prefilter)> AND entity_id IN (SELECT id FROM trace_id_prefilter)
                      <else>
                      <if(uuid_from_time)> AND entity_id >= :uuid_from_time <endif>
                      <if(uuid_to_time)> AND entity_id \\<= :uuid_to_time <endif>
                      <endif>
                )
                ORDER BY last_updated_at DESC
                LIMIT 1 BY workspace_id, project_id, entity_id, name, author, source_queue_id
             ),
             feedback_scores_grouped AS (
                 SELECT
                     workspace_id,
                     project_id,
                     entity_id,
                     name,
                     groupArray(tuple(value, reason, category_name, source, author, created_by, last_updated_by, created_at, last_updated_at, source_queue_id, evaluator_revision)) AS entries
                 FROM feedback_scores_deduped
                 GROUP BY workspace_id, project_id, entity_id, name
             ), feedback_scores_final AS (
                SELECT
                    workspace_id,
                    project_id,
                    entity_id,
                    name,
                    arrayStringConcat(arrayMap(e -> e.3, entries), ', ') AS category_name,
                    IF(length(entries) = 1, entries[1].1, toDecimal64(arrayAvg(arrayMap(e -> e.1, entries)), 9)) AS value,
                    IF(length(entries) = 1, entries[1].2, arrayStringConcat(arrayMap(e -> if(e.2 = '', '\\<no reason>', e.2), entries), ', ')) AS reason,
                    entries[1].4 AS source,
                    mapFromArrays(
                            arrayMap(e -> if(e.10 = '', e.5, concat(e.5, '_', toString(e.10))), entries),
                            arrayMap(e -> tuple(e.1, e.2, e.3, e.4, e.9, '', '', e.10, e.5, e.11), entries)
                    ) AS value_by_author,
                    arrayStringConcat(arrayMap(e -> e.6, entries), ', ') AS created_by,
                    arrayStringConcat(arrayMap(e -> e.7, entries), ', ') AS last_updated_by,
                    arrayMin(arrayMap(e -> e.8, entries)) AS created_at,
                    arrayMax(arrayMap(e -> e.9, entries)) AS last_updated_at
                FROM feedback_scores_grouped
            )
            , feedback_scores_agg AS (
                SELECT
                    entity_id,
                    mapFromArrays(
                        groupArray(name),
                        groupArray(value)
                ) AS feedback_scores,
                groupArray(tuple(
                        name,
                        category_name,
                        value,
                        reason,
                        source,
                        value_by_author,
                        created_at,
                        last_updated_at,
                        created_by,
                        last_updated_by
                    )) AS feedback_scores_list
                FROM feedback_scores_final
                GROUP BY workspace_id, project_id, entity_id
            ),<endif> guardrails_agg AS (
                SELECT
                    entity_id,
                    groupArray(tuple(
                         entity_id,
                         secondary_entity_id,
                         project_id,
                         name,
                         result
                    )) as guardrails_list,
                    if(has(groupArray(result), 'failed'), 'failed', 'passed') as guardrails_result
                FROM (
                    SELECT
                        *
                    FROM guardrails
                    WHERE entity_type = 'trace'
                    AND workspace_id = :workspace_id
                    AND project_id = :project_id
                    <if(page_keyed_aggregates)> AND entity_id IN (SELECT arrayJoin((SELECT groupArray(id) FROM page_ids)))
                    <elseif(trace_id_prefilter)> AND entity_id IN (SELECT id FROM trace_id_prefilter)
                    <else>
                    <if(uuid_from_time)> AND entity_id >= :uuid_from_time <endif>
                    <if(uuid_to_time)> AND entity_id \\<= :uuid_to_time <endif>
                    <endif>
                    ORDER BY (workspace_id, project_id, entity_type, entity_id, id) DESC, last_updated_at DESC
                    LIMIT 1 BY entity_id, id
                )
                GROUP BY workspace_id, project_id, entity_type, entity_id
            ), <if(!exclude_feedback_scores)>target_spans AS (
                SELECT DISTINCT id, trace_id
                FROM spans
                WHERE workspace_id = :workspace_id
                AND project_id = :project_id
                <if(page_keyed_aggregates)>AND trace_id IN (SELECT arrayJoin((SELECT groupArray(id) FROM page_ids)))
                <elseif(trace_id_prefilter)>AND trace_id IN (SELECT id FROM trace_id_prefilter)
                <else>
                <if(uuid_from_time)>AND trace_id >= :uuid_from_time<endif>
                <if(uuid_to_time)>AND trace_id \\<= :uuid_to_time<endif>
                <endif>
                <if(trace_span_weeks)>AND toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1))) IN (SELECT arrayJoin((SELECT groupArray(week) FROM trace_span_weeks)))<endif>
            ),
            span_feedback_scores_deduped AS (
                SELECT workspace_id,
                       project_id,
                       entity_id,
                       name,
                       category_name,
                       value,
                       reason,
                       source,
                       created_by,
                       last_updated_by,
                       created_at,
                       last_updated_at,
                       author,
                       source_queue_id,
                       evaluator_revision
                FROM (
                    SELECT workspace_id,
                           project_id,
                           entity_id,
                           name,
                           category_name,
                           value,
                           reason,
                           source,
                           created_by,
                           last_updated_by,
                           created_at,
                           last_updated_at,
                           feedback_scores.last_updated_by AS author,
                           CAST('' AS FixedString(36)) AS source_queue_id,
                           evaluator_revision
                    FROM feedback_scores
                    WHERE entity_type = 'span'
                      AND workspace_id = :workspace_id
                      AND project_id = :project_id
                      <if(uuid_from_time || uuid_to_time)>
                      <if(uuid_from_time)> AND entity_id >= :uuid_from_time <endif>
                      <if(uuid_to_time)> AND entity_id \\<= :uuid_to_time <endif>
                      <else>
                      AND entity_id IN (SELECT id FROM target_spans)
                      <endif>
                    UNION ALL
                    SELECT workspace_id,
                           project_id,
                           entity_id,
                           name,
                           category_name,
                           value,
                           reason,
                           source,
                           created_by,
                           last_updated_by,
                           created_at,
                           last_updated_at,
                           author,
                           source_queue_id,
                           evaluator_revision
                    FROM authored_feedback_scores
                    WHERE entity_type = 'span'
                      AND workspace_id = :workspace_id
                      AND project_id = :project_id
                      <if(uuid_from_time || uuid_to_time)>
                      <if(uuid_from_time)> AND entity_id >= :uuid_from_time <endif>
                      <if(uuid_to_time)> AND entity_id \\<= :uuid_to_time <endif>
                      <else>
                      AND entity_id IN (SELECT id FROM target_spans)
                      <endif>
                )
                ORDER BY last_updated_at DESC
                LIMIT 1 BY workspace_id, project_id, entity_id, name, author, source_queue_id
            ), span_feedback_scores_with_trace_id AS (
                SELECT workspace_id,
                       project_id,
                       s.trace_id,
                       name,
                       category_name,
                       value,
                       reason,
                       source,
                       created_by,
                       last_updated_by,
                       created_at,
                       last_updated_at,
                       author,
                       source_queue_id,
                       evaluator_revision
                FROM span_feedback_scores_deduped sfs
                INNER JOIN target_spans s ON sfs.entity_id = s.id
            ), span_feedback_scores_grouped AS (
                SELECT
                    workspace_id,
                    project_id,
                    trace_id,
                    name,
                    groupArray(tuple(value, reason, category_name, source, author, created_by, last_updated_by, created_at, last_updated_at, source_queue_id, evaluator_revision)) AS entries
                FROM span_feedback_scores_with_trace_id
                GROUP BY workspace_id, project_id, trace_id, name
            ), span_feedback_scores_final AS (
                SELECT
                    workspace_id,
                    project_id,
                    trace_id,
                    name,
                    arrayStringConcat(arrayMap(e -> e.3, entries), ', ') AS category_name,
                    IF(length(entries) = 1, entries[1].1, toDecimal64(arrayAvg(arrayMap(e -> e.1, entries)), 9)) AS value,
                    IF(length(entries) = 1, entries[1].2, arrayStringConcat(arrayMap(e -> if(e.2 = '', '\\<no reason>', e.2), entries), ', ')) AS reason,
                    entries[1].4 AS source,
                    mapFromArrays(
                            arrayMap(e -> if(e.10 = '', e.5, concat(e.5, '_', toString(e.10))), entries),
                            arrayMap(e -> tuple(e.1, e.2, e.3, e.4, e.9, '', '', e.10, e.5, e.11), entries)
                    ) AS value_by_author,
                    arrayStringConcat(arrayMap(e -> e.6, entries), ', ') AS created_by,
                    arrayStringConcat(arrayMap(e -> e.7, entries), ', ') AS last_updated_by,
                    arrayMin(arrayMap(e -> e.8, entries)) AS created_at,
                    arrayMax(arrayMap(e -> e.9, entries)) AS last_updated_at
                FROM span_feedback_scores_grouped
            ), span_feedback_scores_agg AS (
                SELECT
                    trace_id,
                    groupArray(tuple(
                        name,
                        category_name,
                        value,
                        reason,
                        source,
                        value_by_author,
                        created_at,
                        last_updated_at,
                        created_by,
                        last_updated_by
                    )) AS span_feedback_scores_list
                FROM span_feedback_scores_final
                GROUP BY workspace_id, project_id, trace_id
            ),<endif> spans_deduped AS (
                SELECT
                    trace_id,
                    id,
                    type,
                    usage,
                    total_estimated_cost,
                    provider
                FROM spans
                WHERE workspace_id = :workspace_id
                AND project_id = :project_id
                <if(page_keyed_aggregates)>AND trace_id IN (SELECT arrayJoin((SELECT groupArray(id) FROM page_ids)))
                <elseif(trace_id_prefilter)>AND trace_id IN (SELECT id FROM trace_id_prefilter)
                <else>
                <if(uuid_from_time)>AND trace_id >= :uuid_from_time<endif>
                <if(uuid_to_time)>AND trace_id \\<= :uuid_to_time<endif>
                <endif>
                <if(trace_span_weeks)>AND toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1))) IN (SELECT arrayJoin((SELECT groupArray(week) FROM trace_span_weeks)))<endif>
                ORDER BY (workspace_id, project_id, trace_id, id) DESC, last_updated_at DESC
                LIMIT 1 BY id
            ), spans_agg AS (
                SELECT
                    trace_id,
                    sumMap(usage) as usage,
                    sum(total_estimated_cost) as total_estimated_cost,
                    COUNT(DISTINCT id) as span_count,
                    toInt64(countIf(type = 'llm')) as llm_span_count,
                    countIf(type = 'tool') > 0 as has_tool_spans,
                    arraySort(groupUniqArrayIf(provider, provider != '')) as providers
                FROM spans_deduped
                GROUP BY trace_id
            ), comments_agg AS (
                SELECT
                    entity_id,
                    groupArray(tuple(id, text, created_at, last_updated_at, created_by, last_updated_by, source_queue_id)) AS comments_array
                FROM (
                    SELECT
                        id,
                        text,
                        created_at,
                        last_updated_at,
                        created_by,
                        last_updated_by,
                        source_queue_id,
                        entity_id,
                        workspace_id,
                        project_id
                    FROM comments
                    WHERE workspace_id = :workspace_id
                    AND project_id = :project_id
                    <if(annotation_queue_id)>AND source_queue_id = :annotation_queue_id<endif>
                    <if(page_keyed_aggregates)> AND entity_id IN (SELECT arrayJoin((SELECT groupArray(id) FROM page_ids)))
                    <elseif(trace_id_prefilter)> AND entity_id IN (SELECT id FROM trace_id_prefilter)
                    <else>
                    <if(uuid_from_time)> AND entity_id >= :uuid_from_time <endif>
                    <if(uuid_to_time)> AND entity_id \\<= :uuid_to_time <endif>
                    <endif>
                    ORDER BY (workspace_id, project_id, entity_id, id) DESC, last_updated_at DESC
                    LIMIT 1 BY id
                )
                GROUP BY workspace_id, project_id, entity_id
            ), trace_scope_queues AS (
                SELECT id, name
                FROM annotation_queues
                WHERE workspace_id = :workspace_id
                  AND project_id = :project_id
                  AND scope = 'trace'
                ORDER BY id DESC, last_updated_at DESC
                LIMIT 1 BY id
            ), trace_annotation_queue_ids AS (
                 SELECT trace_id,
                        groupArray(tuple(id, name)) AS annotation_queues
                 FROM (
                    SELECT DISTINCT aqi.queue_id as id, aq.name as name, aqi.item_id as trace_id
                    FROM (
                        SELECT queue_id, item_id
                        FROM annotation_queue_items
                        WHERE workspace_id = :workspace_id
                          AND project_id = :project_id
                          AND queue_id IN (SELECT id FROM trace_scope_queues)
                          AND item_id IN (SELECT arrayJoin((SELECT groupArray(id) FROM page_ids)))
                    ) AS aqi
                    JOIN trace_scope_queues AS aq ON aq.id = aqi.queue_id
                 ) AS annotation_queue_ids_with_trace_id
                 GROUP BY trace_id
            )
            <if(sort_has_experiment || !exclude_experiment)>
            , experiments_agg AS (
                SELECT DISTINCT
                    ei.trace_id,
                    if(div.id != '', div.dataset_item_id, ei.dataset_item_id) AS experiment_dataset_item_id,
                    e.id AS experiment_id,
                    e.name AS experiment_name,
                    e.dataset_id AS experiment_dataset_id
                FROM (
                    SELECT DISTINCT experiment_id, trace_id, dataset_item_id
                    FROM experiment_items
                    WHERE workspace_id = :workspace_id
                    <if(page_keyed_aggregates)> AND trace_id IN (SELECT arrayJoin((SELECT groupArray(id) FROM page_ids)))
                    <elseif(trace_id_prefilter)> AND trace_id IN (SELECT id FROM trace_id_prefilter)
                    <else>
                    <if(uuid_from_time)> AND trace_id >= :uuid_from_time <endif>
                    <if(uuid_to_time)> AND trace_id \\<= :uuid_to_time <endif>
                    <endif>
                ) ei
                LEFT JOIN (
                    SELECT id, dataset_item_id
                    FROM dataset_item_versions
                    WHERE workspace_id = :workspace_id
                    AND id IN (
                        SELECT dataset_item_id FROM experiment_items
                        WHERE workspace_id = :workspace_id
                        <if(page_keyed_aggregates)> AND trace_id IN (SELECT arrayJoin((SELECT groupArray(id) FROM page_ids)))
                        <elseif(trace_id_prefilter)> AND trace_id IN (SELECT id FROM trace_id_prefilter)
                        <else>
                        <if(uuid_from_time)> AND trace_id >= :uuid_from_time <endif>
                        <if(uuid_to_time)> AND trace_id \\<= :uuid_to_time <endif>
                        <endif>
                    )
                ) div ON div.id = ei.dataset_item_id
                INNER JOIN (
                    SELECT id, name, dataset_id
                    FROM experiments
                    WHERE workspace_id = :workspace_id
                    ORDER BY (workspace_id, dataset_id, id) DESC, last_updated_at DESC
                    LIMIT 1 BY id
                ) e ON ei.experiment_id = e.id
            )
            <endif>
            <if(feedback_scores_empty_filters)>
             , fsc AS (SELECT entity_id, COUNT(entity_id) AS feedback_scores_count
                 FROM feedback_scores_final
                 GROUP BY entity_id
                 HAVING <feedback_scores_empty_filters>
             )
            <endif>
            <if(span_feedback_scores_empty_filters)>
             , sfsc AS (SELECT trace_id, COUNT(trace_id) AS span_feedback_scores_count
                 FROM span_feedback_scores_final
                 GROUP BY trace_id
                 HAVING <span_feedback_scores_empty_filters>
             )
            <endif>
            , traces_deduped AS (
                SELECT
                    t.* EXCEPT (input_slim, output_slim<if(!sort_needs_wide)><if(!exclude_input)>, input<endif><if(!exclude_output)>, output<endif><if(!exclude_metadata)>, metadata<endif><endif>) <if(exclude_fields)>EXCEPT (<exclude_fields>) <endif>,
                    input_length,
                    output_length,
                    duration
                FROM traces t
                <if(guardrails_filters)>
                    LEFT JOIN guardrails_agg gagg ON gagg.entity_id = t.id
                <endif>
                <if(feedback_scores_empty_filters)>
                LEFT JOIN fsc ON fsc.entity_id = t.id
                <endif>
                <if(span_feedback_scores_empty_filters)>
                LEFT JOIN sfsc ON sfsc.trace_id = t.id
                <endif>
                WHERE workspace_id = :workspace_id
                AND project_id = :project_id
                <if(trace_ids)> AND id IN :trace_ids <endif>
                <if(id_weeks)>AND toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1))) IN :id_weeks<endif>
                <if(uuid_from_time)> AND id >= :uuid_from_time
                    AND (toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1)))
                        >= (toDate32(UUIDv7ToDateTime(toUUID(:uuid_from_time), 'UTC')) - toIntervalDay(toDayOfWeek(UUIDv7ToDateTime(toUUID(:uuid_from_time), 'UTC'), 1))) <endif>
                <if(uuid_to_time)> AND id \\<= :uuid_to_time
                    AND (toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1)))
                        \\<= (toDate32(UUIDv7ToDateTime(toUUID(:uuid_to_time), 'UTC')) - toIntervalDay(toDayOfWeek(UUIDv7ToDateTime(toUUID(:uuid_to_time), 'UTC'), 1))) <endif>
                <if(last_received_id)> AND id \\< :last_received_id
                    AND (toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1)))
                        \\<= (toDate32(UUIDv7ToDateTime(toUUID(:last_received_id), 'UTC')) - toIntervalDay(toDayOfWeek(UUIDv7ToDateTime(toUUID(:last_received_id), 'UTC'), 1))) <endif>
                <if(filters)> AND <filters> <endif>
                <if(search_text)> AND <search_text> <endif>
                <if(traces_partitioned && search_text)>
                AND toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1))) IN (
                    SELECT DISTINCT toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1)))
                    FROM traces
                    WHERE workspace_id = :workspace_id AND project_id = :project_id
                    <if(uuid_from_time)> AND id >= :uuid_from_time<endif>
                    <if(uuid_to_time)> AND id \\<= :uuid_to_time<endif>
                    <if(last_received_id)> AND id \\< :last_received_id<endif>)
                <endif>
                <if(annotation_queue_narrows)> AND id IN (SELECT trace_id FROM annotation_queue_trace_ids) <endif>
                <if(annotation_queue_filters_match_unqueued)> AND id NOT IN (SELECT trace_id FROM annotation_queue_memberships AS taqi WHERE NOT (<annotation_queue_filters>)) <endif>
                <if(topic_filters)> AND id IN (SELECT trace_id FROM topic_trace_ids) <endif>
                <if(topic_no_match)> AND 0 <endif>
                <if(feedback_scores_filters)>
                 AND id IN (
                    SELECT entity_id
                    FROM feedback_scores_final
                    GROUP BY entity_id
                    HAVING <feedback_scores_filters>
                 )
                 <endif>
                 <if(span_feedback_scores_filters)>
                 AND id IN (
                    SELECT
                        trace_id
                    FROM span_feedback_scores_final
                    GROUP BY trace_id
                    HAVING <span_feedback_scores_filters>
                 )
                 <endif>
                 <if(trace_aggregation_filters)>
                 AND id IN (
                    SELECT
                        trace_id
                    FROM spans_agg
                    WHERE <trace_aggregation_filters>
                 )
                 <endif>
                 <if(experiment_filters)>
                 AND id IN (
                    SELECT
                        trace_id
                    FROM experiment_items
                    WHERE workspace_id = :workspace_id
                    AND <experiment_filters>
                    ORDER BY (workspace_id, experiment_id, dataset_item_id, trace_id, id) DESC, last_updated_at DESC
                    LIMIT 1 BY id
                 )
                 <endif>
                 <if(feedback_scores_empty_filters)>
                 AND (
                    id IN (SELECT entity_id FROM fsc WHERE fsc.feedback_scores_count = 0)
                        OR
                    id NOT IN (SELECT entity_id FROM fsc)
                 )
                 <endif>
                 <if(span_feedback_scores_empty_filters)>
                 AND (
                    id IN (SELECT trace_id FROM sfsc WHERE sfsc.span_feedback_scores_count = 0)
                        OR
                    id NOT IN (SELECT trace_id FROM sfsc)
                 )
                 <endif>
                 ORDER BY (workspace_id, project_id, id) DESC, last_updated_at DESC
                 LIMIT 1 BY id
            ), page_ids AS (
                SELECT td.id
                FROM traces_deduped td
                <if(sort_has_feedback_scores)>
                LEFT JOIN feedback_scores_agg fsagg ON fsagg.entity_id = td.id
                <endif>
                <if(sort_has_span_statistics)>
                LEFT JOIN spans_agg s ON td.id = s.trace_id
                <endif>
                <if(sort_has_experiment)>
                LEFT JOIN experiments_agg eaag ON eaag.trace_id = td.id
                <endif>
                ORDER BY <if(sort_fields)> <sort_fields>, <endif>(workspace_id, project_id, id) DESC, last_updated_at DESC
                LIMIT :limit <if(offset)>OFFSET :offset <endif>
            ), page_wide AS (
                SELECT
                    t.* EXCEPT (input_slim, output_slim)<if(exclude_fields)> EXCEPT (<exclude_fields>)<endif>,
                    <if(truncate)><if(!exclude_input)>truncated_input,<endif><if(!exclude_output)>truncated_output,<endif><endif>
                    input_length,
                    output_length,
                    duration
                FROM traces t
                WHERE workspace_id = :workspace_id
                AND project_id = :project_id
                AND id IN (SELECT arrayJoin((SELECT groupArray(id) FROM page_ids)))
                <if(uuid_from_time)> AND (toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1)))
                    >= (toDate32(UUIDv7ToDateTime(toUUID(:uuid_from_time), 'UTC')) - toIntervalDay(toDayOfWeek(UUIDv7ToDateTime(toUUID(:uuid_from_time), 'UTC'), 1))) <endif>
                <if(uuid_to_time)> AND (toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1)))
                    \\<= (toDate32(UUIDv7ToDateTime(toUUID(:uuid_to_time), 'UTC')) - toIntervalDay(toDayOfWeek(UUIDv7ToDateTime(toUUID(:uuid_to_time), 'UTC'), 1))) <endif>
                <if(last_received_id)> AND (toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1)))
                    \\<= (toDate32(UUIDv7ToDateTime(toUUID(:last_received_id), 'UTC')) - toIntervalDay(toDayOfWeek(UUIDv7ToDateTime(toUUID(:last_received_id), 'UTC'), 1))) <endif>
                ORDER BY (workspace_id, project_id, id) DESC, last_updated_at DESC
                LIMIT 1 BY id
            )
            SELECT
                  t.* <if(exclude_fields)>EXCEPT (<exclude_fields><if(!exclude_input)>, input<endif><if(!exclude_output)>, output<endif><if(!exclude_metadata)>, metadata<endif><if(truncate)><if(!exclude_input)>, truncated_input<endif><if(!exclude_output)>, truncated_output<endif><endif>) <else> EXCEPT (input, output, metadata<if(truncate)>, truncated_input, truncated_output<endif>)<endif>
                  <if(!exclude_input)>, <if(truncate)> replaceRegexpAll(t.truncated_input, '<truncate>', '"[image]"') as input <else> t.input as input <endif><endif>
                  <if(!exclude_output)>, <if(truncate)> replaceRegexpAll(t.truncated_output, '<truncate>', '"[image]"') as output <else> t.output as output <endif><endif>
                  <if(!exclude_metadata)>, <if(truncate)> replaceRegexpAll(t.metadata, '<truncate>', '"[image]"') as metadata <else> t.metadata as metadata <endif><endif>
                  <if(truncate)>, input_length >= truncation_threshold as input_truncated<endif>
                  <if(truncate)>, output_length >= truncation_threshold as output_truncated<endif>
                  <if(!exclude_feedback_scores)>
                  , fsagg.feedback_scores_list as feedback_scores_list
                  , fsagg.feedback_scores as feedback_scores
                  , sfsagg.span_feedback_scores_list as span_feedback_scores_list
                  <endif>
                  <if(!exclude_usage)>, s.usage as usage<endif>
                  <if(!exclude_total_estimated_cost)>, s.total_estimated_cost as total_estimated_cost<endif>
                  <if(!exclude_comments)>, c.comments_array as comments <endif>
                  <if(!exclude_guardrails_validations)>, gagg.guardrails_list as guardrails_validations<endif>
                  <if(!exclude_span_count)>, s.span_count AS span_count<endif>
                  <if(!exclude_llm_span_count)>, s.llm_span_count AS llm_span_count<endif>
                  <if(!exclude_has_tool_spans)>, s.has_tool_spans AS has_tool_spans<endif>
                  <if(!exclude_providers)>, s.providers AS providers<endif>
                  <if(!exclude_experiment)>, eaag.experiment_id, eaag.experiment_name, eaag.experiment_dataset_id, eaag.experiment_dataset_item_id<endif>
                  <if(!exclude_annotation_queues)>, taqi.annotation_queues AS annotation_queues<endif>
             FROM page_wide t
             <if(!exclude_feedback_scores)>
             LEFT JOIN feedback_scores_agg fsagg ON fsagg.entity_id = t.id
             LEFT JOIN span_feedback_scores_agg sfsagg ON sfsagg.trace_id = t.id
             <endif>
             <if(sort_has_span_statistics || !exclude_usage || !exclude_total_estimated_cost || !exclude_span_count || !exclude_llm_span_count || !exclude_has_tool_spans || !exclude_providers)>LEFT JOIN spans_agg s ON t.id = s.trace_id<endif>
             LEFT JOIN comments_agg c ON t.id = c.entity_id
             LEFT JOIN guardrails_agg gagg ON gagg.entity_id = t.id
             <if(sort_has_experiment || !exclude_experiment)>LEFT JOIN experiments_agg eaag ON eaag.trace_id = t.id<endif>
             <if(!exclude_annotation_queues)>LEFT JOIN trace_annotation_queue_ids taqi ON taqi.trace_id = t.id<endif>
             ORDER BY <if(sort_fields)> <sort_fields>, <endif>(workspace_id, project_id, id) DESC, last_updated_at DESC
            SETTINGS join_algorithm = 'hash', log_comment = '<log_comment>'<if(topic_filters)>, max_execution_time = <topic_max_execution_time>, max_memory_usage = <topic_max_memory_usage><endif>
            ;
            """;

    /**
     * Previous-day trace counts per workspace, at project granularity so that
     * {@link DemoDataExclusionUtils#foldByWorkspace} can drop demo projects and re-aggregate in Java.
     *
     * <p><b>The demo-project exclusion must not render into this query text.</b> It used to, as an inline
     * {@code project_id NOT IN [...]} literal holding one UUID per demo project across all workspaces. Once
     * {@code traces} is wrapped in a {@code Distributed} table the query text is re-parsed per shard, so that
     * literal — unbounded, one demo project per signup — grew until the query exceeded
     * {@code max_execution_time} and the daily usage counts silently stopped being produced. Keeping the text
     * constant is what makes growth in the demo set unable to reintroduce that; see {@link DemoDataExclusionUtils}.
     */
    private static final String TRACE_DAILY_COUNT_BY_WORKSPACE_PROJECT = """
            SELECT
                 workspace_id,
                 project_id,
                 COUNT(DISTINCT id) as trace_count
             FROM traces
             WHERE created_at BETWEEN toStartOfDay(yesterday()) AND toStartOfDay(today())
             GROUP BY workspace_id, project_id
            SETTINGS log_comment = '<log_comment>'
            ;
            """;

    /**
     * Previous-day trace counts per workspace and user for the BI events, at project granularity so that
     * {@link DemoDataExclusionUtils#foldByWorkspaceAndUser} can drop demo projects and re-aggregate in Java. Same
     * constraint on the query text as {@link #TRACE_DAILY_COUNT_BY_WORKSPACE_PROJECT}.
     */
    private static final String TRACE_DAILY_BI_INFORMATION_BY_PROJECT = """
            SELECT
                 workspace_id,
                 created_by AS user,
                 project_id,
                 COUNT(DISTINCT id) AS trace_count
            FROM traces
            WHERE created_at BETWEEN toStartOfDay(yesterday()) AND toStartOfDay(today())
            GROUP BY workspace_id, created_by, project_id
            SETTINGS log_comment = '<log_comment>'
            ;
            """;

    /**
     * Cheap "does the project have any trace?" probe for the Logs empty state. Deliberately minimal —
     * project scope only — so it is always a primary-key-prunable {@code LIMIT 1} (traces sort key is
     * {@code (workspace_id, project_id, id)}). It intentionally does not support arbitrary filters, search, or
     * time ranges: no consumer needs them, and adding them back would reintroduce a full-project COUNT fallback.
     * <p>
     * With {@code <recent_weeks>}, only the previous, current and next week; {@link #existsByProjectId} runs the
     * unbounded form only when that finds nothing, so the answer is the same. Each half of the bound serves one table
     * shape: the week set is the partition key of migration 000114, so the partitioned table opens no other week, and
     * the id lower bound is on the sort key, so the unpartitioned table, which cannot prune by week, reads only the
     * project's recent rows. Under any cold-tier TTL of two weeks or more, these weeks are on the hot disk; at one
     * week, older parts of the previous week may already be cold.
     */
    private static final String EXISTS_BY_PROJECT_ID = """
            SELECT 1 AS exist
            FROM traces
            WHERE workspace_id = :workspace_id
            AND project_id = :project_id
            <if(recent_weeks)>AND id >= :recent_from_id
            AND toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1))) IN :recent_weeks<endif>
            <if(source)> AND source IN (:source<if(source_legacy)>, :source_legacy<endif>) <endif>
            LIMIT 1
            SETTINGS log_comment = '<log_comment>'
            """;

    /**
     * Thread-scoped variant backing the Threads tab empty state. Probes {@code trace_threads}, not
     * {@code traces WHERE thread_id != ''}: {@code thread_id} is not in the {@code traces} sort key, and its
     * only index there is a bloom filter that serves equality, not the {@code != ''} inequality — so that
     * predicate could not prune and would scan the whole project on exactly the no-threads empty state it
     * targets. {@code trace_threads} is ordered by {@code (workspace_id, project_id, thread_id, id)}, so project
     * scope is primary-key-prunable, and it is the same table the Threads list reads (consistent empty state).
     */
    private static final String THREADS_EXISTS_BY_PROJECT_ID = """
            SELECT 1 AS exist
            FROM trace_threads
            WHERE workspace_id = :workspace_id
            AND project_id = :project_id
            <if(source)> AND source IN (:source<if(source_legacy)>, :source_legacy<endif>) <endif>
            LIMIT 1
            SETTINGS log_comment = '<log_comment>'
            """;

    /**
     * Total-row count behind the traces list page. Numbers in OPIK-7836; re-measure before changing either gate.
     *
     * <p>Two things this template must NOT do when nothing consumes them:
     *
     * <ul>
     * <li>{@code guardrails_agg} is joined only under {@code guardrails_filters}, matching the other filter-side
     * joins in this class. Nothing else in the count reads {@code gagg.guardrails_result}, and the join is also what
     * makes {@code trace_id_prefilter} referenced - so leaving it in costs a second full scan of the project on
     * every count (measured 15.9M read rows on a 7.9M-row project). The gate cannot silently return a wrong
     * count: {@code FilterUtils} sets {@code guardrails_filters} in exactly the cases that render the {@code gagg}
     * alias into {@code filters}, so a mismatch fails to parse (see {@link #canDedupByArgMax}).</li>
     * <li>The {@code ORDER BY} + {@code LIMIT 1 BY id} dedup of {@code ReplacingMergeTree} versions is kept only
     * under {@code trace_aggregation_filters}, whose branch groups by {@code t.id} and so needs one row per version.
     * Otherwise the count is {@code count(DISTINCT id)}: the {@code WHERE} is applied before dedup either way, so
     * both forms count the ids where any version matched, but only one of them sorts every matching row.</li>
     * </ul>
     */
    private static final String COUNT_BY_PROJECT_ID = """
            WITH <if(annotation_queue_filters || annotation_queue_id)>annotation_queue_memberships AS (
                SELECT item_id AS trace_id, groupUniqArray(queue_id) AS annotation_queue_ids
                FROM annotation_queue_items
                WHERE workspace_id = :workspace_id
                AND project_id = :project_id
                <if(!annotation_queue_filters)>AND queue_id = :annotation_queue_id<endif>
                AND queue_id IN (
                    SELECT id FROM annotation_queues
                    WHERE workspace_id = :workspace_id AND project_id = :project_id AND scope = 'trace'
                )
                GROUP BY item_id
            ), <endif><if(annotation_queue_narrows)>annotation_queue_trace_ids AS (
                SELECT trace_id
                FROM annotation_queue_memberships AS taqi
                WHERE 1 = 1
                <if(!annotation_queue_filters_match_unqueued)><if(annotation_queue_filters)> AND <annotation_queue_filters><endif><endif>
                <if(annotation_queue_id)> AND has(taqi.annotation_queue_ids, :annotation_queue_id)<endif>
            ), <endif><if(topic_filters)>topic_trace_ids AS (
                SELECT trace_id
                FROM (
                    SELECT trace_id, if(topic_id IN :topic_live_ids, topic_id, :topic_other_id) AS topic
                    FROM (
                        SELECT trace_id, topic_id, is_deleted
                        FROM trace_topics
                        WHERE workspace_id = :workspace_id
                        AND project_id = :topic_project_id
                        <if(uuid_from_time)> AND trace_id >= :uuid_from_time
                            AND (toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1)))
                                >= (toDate32(UUIDv7ToDateTime(toUUID(:uuid_from_time), 'UTC')) - toIntervalDay(toDayOfWeek(UUIDv7ToDateTime(toUUID(:uuid_from_time), 'UTC'), 1))) <endif>
                        <if(uuid_to_time)> AND trace_id \\<= :uuid_to_time
                            AND (toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1)))
                                \\<= (toDate32(UUIDv7ToDateTime(toUUID(:uuid_to_time), 'UTC')) - toIntervalDay(toDayOfWeek(UUIDv7ToDateTime(toUUID(:uuid_to_time), 'UTC'), 1))) <endif>
                        <if(last_received_id)> AND trace_id \\< :last_received_id
                            AND (toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1)))
                                \\<= (toDate32(UUIDv7ToDateTime(toUUID(:last_received_id), 'UTC')) - toIntervalDay(toDayOfWeek(UUIDv7ToDateTime(toUUID(:last_received_id), 'UTC'), 1))) <endif>
                        ORDER BY workspace_id, project_id, trace_id, last_updated_at DESC, source = 'run' DESC
                        LIMIT 1 BY workspace_id, project_id, trace_id
                    )
                    WHERE is_deleted = 0
                )
                WHERE <topic_filters>
            ), <endif><if(trace_id_prefilter)>trace_id_prefilter AS (
                SELECT DISTINCT id
                FROM traces
                WHERE workspace_id = :workspace_id
                AND project_id = :project_id
                <if(uuid_from_time)> AND id >= :uuid_from_time
                    AND (toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1)))
                        >= (toDate32(UUIDv7ToDateTime(toUUID(:uuid_from_time), 'UTC')) - toIntervalDay(toDayOfWeek(UUIDv7ToDateTime(toUUID(:uuid_from_time), 'UTC'), 1))) <endif>
                <if(uuid_to_time)> AND id \\<= :uuid_to_time
                    AND (toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1)))
                        \\<= (toDate32(UUIDv7ToDateTime(toUUID(:uuid_to_time), 'UTC')) - toIntervalDay(toDayOfWeek(UUIDv7ToDateTime(toUUID(:uuid_to_time), 'UTC'), 1))) <endif>
                <if(filters)> AND <filters> <endif>
                <if(annotation_queue_narrows)> AND id IN (SELECT trace_id FROM annotation_queue_trace_ids) <endif>
                <if(annotation_queue_filters_match_unqueued)> AND id NOT IN (SELECT trace_id FROM annotation_queue_memberships AS taqi WHERE NOT (<annotation_queue_filters>)) <endif>
                <if(search_text)> AND <search_text> <endif>
                <if(traces_partitioned && search_text)>
                AND toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1))) IN (
                    SELECT DISTINCT toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1)))
                    FROM traces
                    WHERE workspace_id = :workspace_id AND project_id = :project_id
                    <if(uuid_from_time)> AND id >= :uuid_from_time<endif>
                    <if(uuid_to_time)> AND id \\<= :uuid_to_time<endif>)
                <endif>
            ), <endif>feedback_scores_deduped AS (
                SELECT workspace_id,
                       project_id,
                       entity_id,
                       name,
                       value,
                       last_updated_at
                FROM (
                    SELECT workspace_id,
                           project_id,
                           entity_id,
                           name,
                           value,
                           last_updated_at,
                       feedback_scores.last_updated_by AS author,
                       CAST('' AS FixedString(36)) AS source_queue_id
                    FROM feedback_scores
                    WHERE entity_type = 'trace'
                      AND workspace_id = :workspace_id
                      AND project_id = :project_id
                      <if(trace_id_prefilter)> AND entity_id IN (SELECT id FROM trace_id_prefilter)
                      <else>
                      <if(uuid_from_time)> AND entity_id >= :uuid_from_time <endif>
                      <if(uuid_to_time)> AND entity_id \\<= :uuid_to_time <endif>
                      <endif>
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
                       <if(annotation_queue_id)>AND source_queue_id = :annotation_queue_id<endif>
                       <if(trace_id_prefilter)> AND entity_id IN (SELECT id FROM trace_id_prefilter)
                       <else>
                       <if(uuid_from_time)> AND entity_id >= :uuid_from_time <endif>
                       <if(uuid_to_time)> AND entity_id \\<= :uuid_to_time <endif>
                       <endif>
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
                    if(has(groupArray(result), 'failed'), 'failed', 'passed') as guardrails_result
                FROM (
                    SELECT
                        *
                    FROM guardrails
                    WHERE entity_type = 'trace'
                    AND workspace_id = :workspace_id
                    AND project_id = :project_id
                    <if(trace_id_prefilter)> AND entity_id IN (SELECT id FROM trace_id_prefilter)
                    <else>
                    <if(uuid_from_time)> AND entity_id >= :uuid_from_time <endif>
                    <if(uuid_to_time)> AND entity_id \\<= :uuid_to_time <endif>
                    <endif>
                    ORDER BY (workspace_id, project_id, entity_type, entity_id, id) DESC, last_updated_at DESC
                    LIMIT 1 BY entity_id, id
                )
                GROUP BY workspace_id, project_id, entity_type, entity_id
            ), target_spans AS (
                SELECT DISTINCT id, trace_id
                FROM spans
                WHERE workspace_id = :workspace_id
                AND project_id = :project_id
                <if(trace_id_prefilter)>AND trace_id IN (SELECT id FROM trace_id_prefilter)
                <else>
                <if(uuid_from_time)>AND trace_id >= :uuid_from_time<endif>
                <if(uuid_to_time)>AND trace_id \\<= :uuid_to_time<endif>
                <endif>
                <if(span_weeks_bound)>AND toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1))) IN (
                    SELECT id_week FROM span_weeks
                    WHERE workspace_id = :workspace_id
                    AND project_id = :project_id
                    <if(trace_id_prefilter)>AND trace_id IN (SELECT id FROM trace_id_prefilter)
                    <else>
                    <if(uuid_from_time)>AND trace_id >= :uuid_from_time<endif>
                    <if(uuid_to_time)>AND trace_id \\<= :uuid_to_time<endif>
                    <endif>
                )<endif>
            ),
            span_feedback_scores_deduped AS (
                SELECT workspace_id,
                       project_id,
                       entity_id,
                       name,
                       category_name,
                       value,
                       reason,
                       source,
                       created_by,
                       last_updated_by,
                       created_at,
                       last_updated_at,
                       author,
                       source_queue_id,
                       evaluator_revision
                FROM (
                    SELECT workspace_id,
                           project_id,
                           entity_id,
                           name,
                           category_name,
                           value,
                           reason,
                           source,
                           created_by,
                           last_updated_by,
                           created_at,
                           last_updated_at,
                           feedback_scores.last_updated_by AS author,
                           CAST('' AS FixedString(36)) AS source_queue_id,
                           evaluator_revision
                    FROM feedback_scores
                    WHERE entity_type = 'span'
                      AND workspace_id = :workspace_id
                      AND project_id = :project_id
                      AND entity_id IN (SELECT id FROM target_spans)
                    UNION ALL
                    SELECT workspace_id,
                           project_id,
                           entity_id,
                           name,
                           category_name,
                           value,
                           reason,
                           source,
                           created_by,
                           last_updated_by,
                           created_at,
                           last_updated_at,
                           author,
                           source_queue_id,
                           evaluator_revision
                    FROM authored_feedback_scores
                    WHERE entity_type = 'span'
                      AND workspace_id = :workspace_id
                      AND project_id = :project_id
                      AND entity_id IN (SELECT id FROM target_spans)
                )
                ORDER BY last_updated_at DESC
                LIMIT 1 BY workspace_id, project_id, entity_id, name, author, source_queue_id
            ), span_feedback_scores_with_trace_id AS (
                SELECT workspace_id,
                       project_id,
                       s.trace_id,
                       name,
                       category_name,
                       value,
                       reason,
                       source,
                       created_by,
                       last_updated_by,
                       created_at,
                       last_updated_at,
                       author,
                       source_queue_id,
                       evaluator_revision
                FROM span_feedback_scores_deduped sfs
                INNER JOIN target_spans s ON sfs.entity_id = s.id
            ), span_feedback_scores_grouped AS (
                SELECT
                    workspace_id,
                    project_id,
                    trace_id,
                    name,
                    groupArray(tuple(value, reason, category_name, source, author, created_by, last_updated_by, created_at, last_updated_at, source_queue_id, evaluator_revision)) AS entries
                FROM span_feedback_scores_with_trace_id
                GROUP BY workspace_id, project_id, trace_id, name
            ), span_feedback_scores_final AS (
                SELECT
                    workspace_id,
                    project_id,
                    trace_id,
                    name,
                    arrayStringConcat(arrayMap(e -> e.3, entries), ', ') AS category_name,
                    IF(length(entries) = 1, entries[1].1, toDecimal64(arrayAvg(arrayMap(e -> e.1, entries)), 9)) AS value,
                    IF(length(entries) = 1, entries[1].2, arrayStringConcat(arrayMap(e -> if(e.2 = '', '\\<no reason>', e.2), entries), ', ')) AS reason,
                    entries[1].4 AS source,
                    mapFromArrays(
                            arrayMap(e -> if(e.10 = '', e.5, concat(e.5, '_', toString(e.10))), entries),
                            arrayMap(e -> tuple(e.1, e.2, e.3, e.4, e.9, '', '', e.10, e.5, e.11), entries)
                    ) AS value_by_author,
                    arrayStringConcat(arrayMap(e -> e.6, entries), ', ') AS created_by,
                    arrayStringConcat(arrayMap(e -> e.7, entries), ', ') AS last_updated_by,
                    arrayMin(arrayMap(e -> e.8, entries)) AS created_at,
                    arrayMax(arrayMap(e -> e.9, entries)) AS last_updated_at
                FROM span_feedback_scores_grouped
            ), span_feedback_scores_agg AS (
                SELECT
                    trace_id,
                    groupArray(tuple(
                        name,
                        category_name,
                        value,
                        reason,
                        source,
                        value_by_author,
                        created_at,
                        last_updated_at,
                        created_by,
                        last_updated_by
                    )) AS span_feedback_scores_list
                FROM span_feedback_scores_final
                GROUP BY workspace_id, project_id, trace_id
            )
            <if(feedback_scores_empty_filters)>
             , fsc AS (SELECT entity_id, COUNT(entity_id) AS feedback_scores_count
                 FROM feedback_scores_final
                 GROUP BY entity_id
                 HAVING <feedback_scores_empty_filters>
            )
            <endif>
            <if(span_feedback_scores_empty_filters)>
             , sfsc AS (SELECT trace_id, COUNT(trace_id) AS span_feedback_scores_count
                 FROM span_feedback_scores_final
                 GROUP BY trace_id
                 HAVING <span_feedback_scores_empty_filters>
            )
            <endif>
            SELECT
                <if(trace_aggregation_filters)>count(id)<else>count(DISTINCT id)<endif> as count
            FROM (
                SELECT
                    t.id
                    <if(trace_aggregation_filters)>
                    ,sumMap(s.usage) as usage
                    ,sum(s.total_estimated_cost) as total_estimated_cost
                    ,toInt64(countIf(s.type = 'llm')) as llm_span_count
                    <endif>
                FROM (
                    SELECT
                        id
                    FROM traces
                        <if(guardrails_filters)>LEFT JOIN guardrails_agg gagg ON gagg.entity_id = traces.id<endif>
                    <if(feedback_scores_empty_filters)>
                    LEFT JOIN fsc ON fsc.entity_id = traces.id
                    <endif>
                    <if(span_feedback_scores_empty_filters)>
                    LEFT JOIN sfsc ON sfsc.trace_id = traces.id
                    <endif>
                    WHERE project_id = :project_id
                    AND workspace_id = :workspace_id
                    <if(uuid_from_time)> AND id >= :uuid_from_time
                        AND (toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1)))
                            >= (toDate32(UUIDv7ToDateTime(toUUID(:uuid_from_time), 'UTC')) - toIntervalDay(toDayOfWeek(UUIDv7ToDateTime(toUUID(:uuid_from_time), 'UTC'), 1))) <endif>
                    <if(uuid_to_time)> AND id \\<= :uuid_to_time
                        AND (toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1)))
                            \\<= (toDate32(UUIDv7ToDateTime(toUUID(:uuid_to_time), 'UTC')) - toIntervalDay(toDayOfWeek(UUIDv7ToDateTime(toUUID(:uuid_to_time), 'UTC'), 1))) <endif>
                    <if(filters)> AND <filters> <endif>
                    <if(search_text)> AND <search_text> <endif>
                    <if(traces_partitioned && search_text)>
                    AND toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1))) IN (
                        SELECT DISTINCT toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1)))
                        FROM traces
                        WHERE workspace_id = :workspace_id AND project_id = :project_id
                        <if(uuid_from_time)> AND id >= :uuid_from_time<endif>
                        <if(uuid_to_time)> AND id \\<= :uuid_to_time<endif>)
                    <endif>
                    <if(annotation_queue_narrows)> AND id IN (SELECT trace_id FROM annotation_queue_trace_ids) <endif>
                    <if(annotation_queue_filters_match_unqueued)> AND id NOT IN (SELECT trace_id FROM annotation_queue_memberships AS taqi WHERE NOT (<annotation_queue_filters>)) <endif>
                    <if(topic_filters)> AND id IN (SELECT trace_id FROM topic_trace_ids) <endif>
                    <if(topic_no_match)> AND 0 <endif>
                    <if(feedback_scores_filters)>
                    AND id IN (
                        SELECT entity_id
                        FROM feedback_scores_final
                        GROUP BY entity_id
                        HAVING <feedback_scores_filters>
                    )
                    <endif>
                    <if(span_feedback_scores_filters)>
                    AND id IN (
                        SELECT
                            trace_id
                        FROM span_feedback_scores_final
                        GROUP BY trace_id
                        HAVING <span_feedback_scores_filters>
                    )
                    <endif>
                    <if(feedback_scores_empty_filters)>
                    AND fsc.feedback_scores_count = 0
                    <endif>
                    <if(span_feedback_scores_empty_filters)>
                    AND (
                        id IN (SELECT trace_id FROM sfsc WHERE sfsc.span_feedback_scores_count = 0)
                            OR
                        id NOT IN (SELECT trace_id FROM sfsc)
                    )
                    <endif>
                    <if(experiment_filters)>
                    AND id IN (
                        SELECT
                            trace_id
                        FROM experiment_items
                        WHERE workspace_id = :workspace_id
                        AND <experiment_filters>
                        ORDER BY (workspace_id, experiment_id, dataset_item_id, trace_id, id) DESC, last_updated_at DESC
                        LIMIT 1 BY id
                    )
                    <endif>
                    <if(trace_aggregation_filters)>
                    ORDER BY (workspace_id, project_id, id) DESC, last_updated_at DESC
                    LIMIT 1 BY id
                    <endif>
                ) AS t
                <if(trace_aggregation_filters)>
                LEFT JOIN (
                    SELECT
                        trace_id,
                        usage,
                        total_estimated_cost,
                        type
                    FROM spans
                    WHERE workspace_id = :workspace_id
                    AND project_id = :project_id
                    AND trace_id IN (SELECT trace_id FROM target_spans)
                    <if(span_weeks_bound)>AND toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1))) IN (
                        SELECT id_week FROM span_weeks
                        WHERE workspace_id = :workspace_id
                        AND project_id = :project_id
                        AND trace_id IN (SELECT trace_id FROM target_spans)
                    )<endif>
                    ORDER BY (workspace_id, project_id, trace_id, id) DESC, last_updated_at DESC
                    LIMIT 1 BY id
                ) AS s ON t.id = s.trace_id
                GROUP BY
                    t.id
                HAVING <trace_aggregation_filters>
                <endif>
            ) AS latest_rows
            SETTINGS log_comment = '<log_comment>'<if(topic_filters)>, max_execution_time = <topic_max_execution_time>, max_memory_usage = <topic_max_memory_usage><endif>
            ;
            """;

    /**
     * Deletes by the full {@code (workspace_id, project_id, id)} sort key, matching {@code (project_id, id)} tuples so
     * one statement can span several projects (OPIK-7483). Pairs are bound as two arrays and zipped, so the query text
     * is constant regardless of batch size.
     * <p>
     * {@code <if(partition)>} adds {@code IN PARTITION}, which scopes which <b>parts</b> the mutation is registered
     * against — a {@code WHERE} clause cannot, since parts are selected before it is considered, which is why a delete
     * of a few rows rewrote all ~3,650 parts and timed out. Omitted for the unbounded fallback.
     * <p>
     * {@code <partition>} is interpolated, not bound: {@code IN PARTITION {p:UInt32}} is a ClickHouse syntax error. Safe
     * because the value is always a {@code long} from {@link WeeklyPartitions}.
     * <p>
     * {@code lightweight_deletes_sync = 2} is the server default, set here so the delete returns only once every
     * replica applied it whatever the profile says. The ai-labels check for deleted traces
     * ({@code AiLabelsDAO#findLiveTraceIds}) relies on it: with a lower value it can read the trace as live on a
     * replica that has not applied the delete, and keep rows the cascade no longer finds.
     */
    private static final String DELETE_BY_PROJECT_ID_TRACE_ID_PAIRS = """
            DELETE FROM <traces_mutation_table>
            <if(partition)>IN PARTITION <partition><endif>
            WHERE workspace_id = :workspace_id
            AND (project_id, id) IN arrayZip(:project_ids, :trace_ids)
            SETTINGS log_comment = '<log_comment>', lightweight_deletes_sync = 2
            ;
            """;

    /**
     * Retention sweep for the applyToPast=true window {@code [lower_bound, cutoff_id)}.
     * <p>
     * {@code toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1))} is the weekly partition expression of 000114
     * ({@code id_at} is MATERIALIZED from the UUIDv7 id as UTC). Bounding it to the cutoff's week range never
     * excludes a row the id-range would delete, so it does not change which rows are deleted; once {@code traces} is
     * partitioned (OPIK-6900) it lets the sweep prune to the partitions in range. The bounds use UTC to match
     * {@code id_at}, and the upper bound advances one week so rows sharing the cutoff's week stay in scope.
     * <p>
     * Both operands use that expression rather than {@code toMonday}, which wraps past 2149 (OPIK-8241). The two
     * agree here — the sweep is ANDed with {@code id \\< :cutoff_id}, whose cutoff comes from retention config, so
     * every admitted row is well inside {@code toMonday}'s range — and it is converted so the wrapping form is left
     * nowhere in this DAO to be copied from.
     * <p>
     * A consequence of keying retention on the id range, unchanged either way: a far-future row is never inside a
     * retention window, so retention does not reclaim those rows.
     */
    private static final String DELETE_FOR_RETENTION = """
            DELETE FROM <traces_mutation_table>
            WHERE workspace_id IN :workspace_ids
            AND id >= :lower_bound
            AND id \\< :cutoff_id
            AND (toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1)))
                >= (toDate32(UUIDv7ToDateTime(toUUID(:lower_bound), 'UTC')) - toIntervalDay(toDayOfWeek(UUIDv7ToDateTime(toUUID(:lower_bound), 'UTC'), 1)))
            AND (toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1)))
                \\< addWeeks(toDate32(UUIDv7ToDateTime(toUUID(:cutoff_id), 'UTC')) - toIntervalDay(toDayOfWeek(UUIDv7ToDateTime(toUUID(:cutoff_id), 'UTC'), 1)), 1)
            AND id NOT IN (
                SELECT trace_id FROM experiment_items
                WHERE workspace_id IN :workspace_ids
                AND trace_id >= :lower_bound
                AND trace_id \\< :cutoff_id
            )
            SETTINGS log_comment = '<log_comment>', lightweight_deletes_sync = 1, allow_nondeterministic_mutations = 1
            ;
            """;

    /**
     * The per-workspace bounded counterpart of {@link #DELETE_FOR_RETENTION}: each workspace carries its own
     * {@code id} floor, so the windows are OR-ed rather than sharing one {@code :lower_bound}.
     * <p>
     * The week bounds use the global {@code :min_lower_bound}, which is {@code <=} every per-workspace
     * {@code :lb_i}, so the single floor never excludes a row that any per-workspace id-range would delete. UTC
     * matches {@code id_at}, and both operands are the Date32 week expression as in {@link #DELETE_FOR_RETENTION}.
     * <p>
     * The OR-ed predicates are a template loop over {@code getQueryItemPlaceHolder}, matching the other
     * variable-arity queries in this DAO, so the query text is declared once and every value is bound. It was
     * previously assembled with a {@code StringBuilder}, which hid the statement from the declaration site and from the
     * routing guard that reads these constants.
     */
    private static final String DELETE_FOR_RETENTION_BOUNDED = """
            DELETE FROM <traces_mutation_table>
            WHERE (
                <items:{item |
                    (workspace_id = :ws_<item.index> AND id >= :lb_<item.index> AND id \\< :cutoff_id)
                    <if(item.hasNext)>OR<endif>
                }>
            )
            AND (toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1)))
                >= (toDate32(UUIDv7ToDateTime(toUUID(:min_lower_bound), 'UTC')) - toIntervalDay(toDayOfWeek(UUIDv7ToDateTime(toUUID(:min_lower_bound), 'UTC'), 1)))
            AND (toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1)))
                \\< addWeeks(toDate32(UUIDv7ToDateTime(toUUID(:cutoff_id), 'UTC')) - toIntervalDay(toDayOfWeek(UUIDv7ToDateTime(toUUID(:cutoff_id), 'UTC'), 1)), 1)
            AND id NOT IN (
                SELECT trace_id FROM experiment_items
                WHERE workspace_id IN :workspace_ids_flat
                AND trace_id >= :min_lower_bound
                AND trace_id \\< :cutoff_id
            )
            SETTINGS log_comment = '<log_comment>', lightweight_deletes_sync = 1, allow_nondeterministic_mutations = 1
            ;
            """;

    /**
     * Lightweight pre-delete count for observability. Omits the {@code experiment_items} exclusion subquery
     * to avoid the join cost, making it an upper-bound ceiling with &gt;99% precision in practice (very few
     * traces are linked to experiments). Carries the same Date32 week bounds as {@code DELETE_FOR_RETENTION} so the
     * count prunes to the same partitions post-cutover rather than scanning (and loading cold-tier marks for) every
     * partition each cycle.
     */
    private static final String COUNT_FOR_RETENTION = """
            SELECT count() FROM traces
            WHERE workspace_id IN :workspace_ids
            AND id >= :lower_bound
            AND id \\< :cutoff_id
            AND (toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1)))
                >= (toDate32(UUIDv7ToDateTime(toUUID(:lower_bound), 'UTC')) - toIntervalDay(toDayOfWeek(UUIDv7ToDateTime(toUUID(:lower_bound), 'UTC'), 1)))
            AND (toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1)))
                \\< addWeeks(toDate32(UUIDv7ToDateTime(toUUID(:cutoff_id), 'UTC')) - toIntervalDay(toDayOfWeek(UUIDv7ToDateTime(toUUID(:cutoff_id), 'UTC'), 1)), 1)
            SETTINGS log_comment = '<log_comment>'
            ;
            """;

    /**
     * The week bounds mirror the {@code [range_start, range_end)} id-range: a strict consequence that doesn't change
     * which rows are scanned but engages partition pruning once {@code traces} is partitioned. Both operands are the
     * Date32 week expression, as in {@link #DELETE_FOR_RETENTION}.
     * <p>
     * The projected {@code day} is {@code toDate32}, not {@code toDate}: a 16-bit {@code Date} wraps past 2149, so a
     * far-future id would report an ordinary-looking day and, being the {@code ORDER BY day LIMIT 1} winner, could
     * name a first-day-with-data that no row is actually in. Latent today rather than reachable — the id-range above
     * derives from retention config and so admits nothing far-future before the projection sees it — and converted
     * because {@code toDate} is not among the functions OPIK-7770's global setting widens, so this site would
     * otherwise survive that change too.
     */
    private static final String SCOUT_FIRST_DAY_WITH_DATA = """
            SELECT toDate32(UUIDv7ToDateTime(toUUID(id))) AS day
            FROM traces
            WHERE workspace_id = :workspace_id
            AND id >= :range_start AND id \\< :range_end
            AND (toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1)))
                >= (toDate32(UUIDv7ToDateTime(toUUID(:range_start), 'UTC')) - toIntervalDay(toDayOfWeek(UUIDv7ToDateTime(toUUID(:range_start), 'UTC'), 1)))
            AND (toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1)))
                \\<= (toDate32(UUIDv7ToDateTime(toUUID(:range_end), 'UTC')) - toIntervalDay(toDayOfWeek(UUIDv7ToDateTime(toUUID(:range_end), 'UTC'), 1)))
            GROUP BY day
            ORDER BY day
            LIMIT 1
            SETTINGS log_comment = '<log_comment>'
            ;
            """;

    /**
     * Resolves the owning workspace of each id, for the check that referenced traces belong to the caller's
     * workspace. Carries the {@code <id_weeks>} week bound — see {@link #SELECT_TARGET_PROJECTS_FOR_TRACES}
     * (OPIK-8332). The one read of the family with no {@code workspace_id} predicate, since it exists to derive that
     * value, so the id list and its weeks are all that can bound it. That the bound is a strict consequence of the
     * id list matters more here than elsewhere: the caller reduces with {@code allMatch}, so a row this failed to
     * return would read as "no mismatch" and pass the check rather than fail it.
     */
    private static final String SELECT_TRACE_ID_AND_WORKSPACE = """
            SELECT
                DISTINCT id, workspace_id
            FROM traces
            WHERE id IN :traceIds
            <if(id_weeks)>AND toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1))) IN :id_weeks<endif>
            SETTINGS log_comment = '<log_comment>'
            ;
            """;

    /**
     * This query is used when updates are processed before inserts, and the trace does not exist in the database.
     * <p>
     * The query will insert/update a new trace with the provided values such as end_time, input, output, metadata and tags.
     * In case the values are not provided, the query will use the default values such value are interpreted in other queries as null.
     * <p>
     * This happens because the query is used in a patch endpoint which allows partial updates, so the query will update only the provided fields.
     * The remaining fields will be updated/inserted once the POST arrives with the all mandatory fields to create the trace.
     * <p>
     * The {@code old_trace} read carries the {@code <id_weeks>} bound, see {@link #SELECT_TARGET_PROJECTS_FOR_TRACES}.
     */
    //TODO: refactor to implement proper conflict resolution
    private static final String INSERT_UPDATE = """
            INSERT INTO traces (
                id, project_id, workspace_id, name, start_time, end_time, input, output, metadata, tags, error_info, created_at, created_by, last_updated_by, thread_id, visibility_mode, truncation_threshold, input_slim, output_slim, ttft, source, environment
            )
            SELECT
                new_trace.id as id,
                multiIf(
                    LENGTH(CAST(old_trace.project_id AS Nullable(String))) > 0 AND notEquals(old_trace.project_id, new_trace.project_id), leftPad('', 40, '*'),
                    LENGTH(CAST(old_trace.project_id AS Nullable(String))) > 0, old_trace.project_id,
                    new_trace.project_id
                ) as project_id,
                new_trace.workspace_id as workspace_id,
                multiIf(
                    LENGTH(new_trace.name) > 0, new_trace.name,
                    LENGTH(old_trace.name) > 0, old_trace.name,
                    new_trace.name
                ) as name,
                multiIf(
                    notEquals(old_trace.start_time, toDateTime64('1970-01-01 00:00:00.000', 9)) AND old_trace.start_time >= toDateTime64('1970-01-01 00:00:00.000', 9), old_trace.start_time,
                    new_trace.start_time
                ) as start_time,
                multiIf(
                    notEquals(new_trace.end_time, toDateTime64('1970-01-01 00:00:00.000', 9)) AND new_trace.end_time >= toDateTime64('1970-01-01 00:00:00.000', 9), new_trace.end_time,
                    notEquals(old_trace.end_time, toDateTime64('1970-01-01 00:00:00.000', 9)) AND old_trace.end_time >= toDateTime64('1970-01-01 00:00:00.000', 9), old_trace.end_time,
                    new_trace.end_time
                ) as end_time,
                multiIf(
                    LENGTH(new_trace.input) > 0, new_trace.input,
                    LENGTH(old_trace.input) > 0, old_trace.input,
                    new_trace.input
                ) as input,
                multiIf(
                    LENGTH(new_trace.output) > 0, new_trace.output,
                    LENGTH(old_trace.output) > 0, old_trace.output,
                    new_trace.output
                ) as output,
                multiIf(
                    LENGTH(new_trace.metadata) > 0, new_trace.metadata,
                    LENGTH(old_trace.metadata) > 0, old_trace.metadata,
                    new_trace.metadata
                ) as metadata,
                multiIf(
                    notEmpty(new_trace.tags), new_trace.tags,
                    notEmpty(old_trace.tags), old_trace.tags,
                    new_trace.tags
                ) as tags,
                multiIf(
                    LENGTH(new_trace.error_info) > 0, new_trace.error_info,
                    LENGTH(old_trace.error_info) > 0, old_trace.error_info,
                    new_trace.error_info
                ) as error_info,
                multiIf(
                    notEquals(old_trace.created_at, toDateTime64('1970-01-01 00:00:00.000', 9)) AND old_trace.created_at >= toDateTime64('1970-01-01 00:00:00.000', 9), old_trace.created_at,
                    new_trace.created_at
                ) as created_at,
                multiIf(
                    LENGTH(old_trace.created_by) > 0, old_trace.created_by,
                    new_trace.created_by
                ) as created_by,
                new_trace.last_updated_by as last_updated_by,
                multiIf(
                    LENGTH(old_trace.thread_id) > 0, old_trace.thread_id,
                    new_trace.thread_id
                ) as thread_id,
                multiIf(
                    notEquals(old_trace.visibility_mode, 'unknown'), old_trace.visibility_mode,
                    new_trace.visibility_mode
                ) as visibility_mode,
                new_trace.truncation_threshold as truncation_threshold,
                multiIf(
                    notEmpty(new_trace.input_slim), new_trace.input_slim,
                    notEmpty(old_trace.input) AND notEmpty(old_trace.input_slim), old_trace.input_slim,
                    new_trace.input_slim
                ) as input_slim,
                multiIf(
                    notEmpty(new_trace.output_slim), new_trace.output_slim,
                    notEmpty(old_trace.output) AND notEmpty(old_trace.output_slim), old_trace.output_slim,
                    new_trace.output_slim
                ) as output_slim,
                multiIf(
                    NOT isNaN(new_trace.ttft), new_trace.ttft,
                    old_trace.id != '' AND NOT isNaN(old_trace.ttft), old_trace.ttft,
                    new_trace.ttft
                ) as ttft,
                multiIf(
                    notEquals(old_trace.source, 'unknown'), old_trace.source,
                    new_trace.source
                ) as source,
                multiIf(
                    notEmpty(new_trace.environment), new_trace.environment,
                    old_trace.environment
                ) as environment
            FROM (
                SELECT
                    :id as id,
                    :project_id as project_id,
                    :workspace_id as workspace_id,
                    <if(name)> :name <else> '' <endif> as name,
                    toDateTime64('1970-01-01 00:00:00.000', 9) as start_time,
                    parseDateTime64BestEffort(:end_time, 9) as end_time,
                    <if(input)> payload.input <else> '' <endif> as input,
                    <if(output)> payload.output <else> '' <endif> as output,
                    <if(metadata)> payload.metadata <else> '' <endif> as metadata,
                    <if(tags)> :tags <else> [] <endif> as tags,
                    <if(error_info)> :error_info <else> '' <endif> as error_info,
                    now64(9) as created_at,
                    :user_name as created_by,
                    :user_name as last_updated_by,
                    <if(thread_id)> :thread_id <else> '' <endif> as thread_id,
                    <if(visibility_mode)> :visibility_mode <else> 'unknown' <endif> as visibility_mode,
                    :truncation_threshold as truncation_threshold,
                    <if(input)> payload.input_slim <else> '' <endif> as input_slim,
                    <if(output)> payload.output_slim <else> '' <endif> as output_slim,
                    :ttft as ttft,
                    :source as source,
                    <if(environment)> :environment <else> '' <endif> as environment
                FROM input('input String, output String, metadata String, input_slim String, output_slim String') AS payload
            ) as new_trace
            LEFT JOIN (
                SELECT
                    *, truncated_input, truncated_output
                FROM traces
                WHERE id = :id
                AND workspace_id = :workspace_id
                <if(id_weeks)>AND toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1))) IN :id_weeks<endif>
                ORDER BY (workspace_id, project_id, id) DESC, last_updated_at DESC
                LIMIT 1
            ) as old_trace
            ON new_trace.id = old_trace.id
            SETTINGS log_comment = '<log_comment>'
            FORMAT Values (:input, :output, :metadata, :input_slim, :output_slim)
            """;

    /**
     * The existence probe that routes a PATCH to {@link #UPDATE} or {@link #INSERT_UPDATE}. Carries the
     * {@code <id_weeks>} bound, see {@link #SELECT_TARGET_PROJECTS_FOR_TRACES}.
     */
    private static final String SELECT_PARTIAL_BY_ID = """
            SELECT
                project_id,
                start_time
            FROM traces
            WHERE id = :id
            <if(id_weeks)>AND toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1))) IN :id_weeks<endif>
            AND workspace_id = :workspace_id
            ORDER BY (workspace_id, project_id, id) DESC, last_updated_at DESC
            LIMIT 1
            SETTINGS log_comment = '<log_comment>'
            ;
            """;

    private static final String SELECT_PROJECTS_WITH_TRACES_IN_RANGE = """
            SELECT DISTINCT project_id
            FROM traces
            WHERE (workspace_id, project_id) IN arrayZip(:workspace_ids, :project_ids)
            AND created_at >= parseDateTime64BestEffort(:from_time, 9)
            AND created_at \\< parseDateTime64BestEffort(:to_time, 9)
            SETTINGS log_comment = '<log_comment>'
            ;
            """;

    private static final String SELECT_PROJECTS_WITH_MIN_TRACES_IN_RANGE = """
            SELECT project_id
            FROM traces
            WHERE (workspace_id, project_id) IN arrayZip(:workspace_ids, :project_ids)
            AND created_at >= parseDateTime64BestEffort(:from_time, 9)
            AND created_at \\< parseDateTime64BestEffort(:to_time, 9)
            GROUP BY project_id
            HAVING uniq(id) >= :min_traces
            SETTINGS log_comment = '<log_comment>'
            ;
            """;

    /** Carries the {@code <id_weeks>} bound, see {@link #SELECT_TARGET_PROJECTS_FOR_TRACES}. */
    private static final String SELECT_PROJECT_ID_FROM_TRACE = """
            SELECT
                project_id
            FROM traces
            WHERE id = :id
            <if(id_weeks)>AND toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1))) IN :id_weeks<endif>
            AND workspace_id = :workspace_id
            ORDER BY project_id DESC
            LIMIT 1
            SETTINGS log_comment = '<log_comment>'
            ;
            """;

    private static final String SELECT_THREAD_IDS_BY_TRACE_IDS = """
            SELECT DISTINCT
                project_id,
                thread_id
            FROM traces
            WHERE workspace_id = :workspace_id
            AND id IN :trace_ids
            AND thread_id != ''
            <if(id_weeks)>AND toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1))) IN :id_weeks<endif>
            SETTINGS log_comment = '<log_comment>'
            ;
            """;

    /** Carries the {@code <id_weeks>} week bound — see {@link #SELECT_TARGET_PROJECTS_FOR_TRACES} (OPIK-8332). */
    private static final String SELECT_PROJECT_IDS_BY_TRACE_IDS = """
            SELECT
                id,
                any(project_id) AS project_id
            FROM traces
            WHERE id IN :trace_ids
            AND workspace_id = :workspace_id
            <if(id_weeks)>AND toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1))) IN :id_weeks<endif>
            GROUP BY id
            SETTINGS log_comment = '<log_comment>'
            ;
            """;

    /**
     * Resolves every distinct {@code (id, project_id)} pair for a set of trace ids. A reused id maps to <b>all</b> its
     * owning projects - unlike {@code SELECT_PROJECT_IDS_BY_TRACE_IDS}'s {@code any(project_id)} - so the delete path
     * removes it from each under the full sort key (OPIK-7483). {@code DISTINCT} (not FINAL) suffices: lightweight-delete
     * masks are honored at read time, so a deleted pair never surfaces and a live pair always does, regardless of
     * version. Has no time predicate, so it resolves rows regardless of {@code id_at}; the delete path uses it only as
     * the fallback for the ids the bounded pass could not resolve (malformed wrapped-{@code id_at} rows). Prunes
     * granules on the {@code idx_traces_id_bf} bloom-filter index (migration 000113): the {@code id IN} lookup skips
     * granules holding none of the ids instead of scanning the whole workspace, keeping the fallback cheap.
     */
    private static final String SELECT_ALL_PROJECT_IDS_BY_TRACE_IDS = """
            SELECT DISTINCT id, project_id
            FROM traces
            WHERE id IN :trace_ids
            AND workspace_id = :workspace_id
            SETTINGS log_comment = '<log_comment>'
            ;
            """;

    /**
     * Partition-pruning fast pass of {@code SELECT_ALL_PROJECT_IDS_BY_TRACE_IDS}. Constrains the {@code Date32} week
     * expression (see {@link #SELECT_BY_PROJECT_ID}; {@code id_at} is MATERIALIZED from the UUIDv7 id, migration
     * 000091) to the id set's own min/max week and, like the unbounded query, prunes granules on the
     * {@code idx_traces_id_bf} bloom index.
     * <p>
     * {@code :min_id} / {@code :max_id} are drawn from the batch, so either can be far-future — which is exactly why
     * both sides use the Date32 form. Under {@code toMonday} a far-future {@code :max_id} wrapped below
     * {@code :min_id}'s week and inverted the window, so the fast pass matched nothing and every id fell through to
     * the unbounded pass. It now resolves them.
     * <p>
     * The fallback remains load-bearing for what {@link com.comet.opik.utils.WeeklyPartitions#groupByPartition} still cannot derive
     * exactly: an id at or past the end of {@code DateTime64}'s range, where {@code id_at} saturates to
     * {@code 2299-12-31} whatever the real week, so every such id collapses into one partition. Real data contains
     * them, so the bounded query is never a delete's sole resolver.
     */
    private static final String SELECT_ALL_PROJECT_IDS_BY_TRACE_IDS_BOUNDED = """
            SELECT DISTINCT id, project_id
            FROM traces
            WHERE id IN :trace_ids
            AND (toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1)))
                >= (toDate32(UUIDv7ToDateTime(toUUID(:min_id), 'UTC')) - toIntervalDay(toDayOfWeek(UUIDv7ToDateTime(toUUID(:min_id), 'UTC'), 1)))
            AND (toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1)))
                \\<= (toDate32(UUIDv7ToDateTime(toUUID(:max_id), 'UTC')) - toIntervalDay(toDayOfWeek(UUIDv7ToDateTime(toUUID(:max_id), 'UTC'), 1)))
            AND workspace_id = :workspace_id
            SETTINGS log_comment = '<log_comment>'
            ;
            """;

    /**
     * The given trace ids that the given project holds. OTel ingestion reads it to tell whether the trace a span names
     * with {@code opik.trace_id} already lives in the request's header project.
     * <p>
     * Carries the {@code <id_weeks>} week bound — see {@link #SELECT_TARGET_PROJECTS_FOR_TRACES} (OPIK-8332).
     */
    private static final String SELECT_TRACE_IDS_IN_PROJECT = """
            SELECT DISTINCT id
            FROM traces
            WHERE workspace_id = :workspace_id
            AND project_id = :project_id
            AND id IN :trace_ids
            <if(id_weeks)>AND toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1))) IN :id_weeks<endif>
            SETTINGS log_comment = '<log_comment>'
            ;
            """;

    /** Carries the {@code <id_weeks>} week bound — see {@link #SELECT_TARGET_PROJECTS_FOR_TRACES} (OPIK-8332). */
    private static final String SELECT_START_TIMES_BY_TRACE_IDS = """
            SELECT
                id,
                start_time
            FROM traces
            WHERE id IN :ids
            AND workspace_id = :workspace_id
            <if(id_weeks)>AND toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1))) IN :id_weeks<endif>
            ORDER BY id, last_updated_at DESC
            LIMIT 1 BY id
            SETTINGS log_comment = '<log_comment>'
            ;
            """;

    /**
     * Split-A: traces + spans aggregation. All feedback-score CTEs stay so the existing
     * {@code feedback_scores_filters} / {@code span_feedback_scores_filters} / {@code *_empty_filters} slots inside
     * {@code trace_final} still resolve. The {@code feedback_scores_agg} and {@code span_feedback_scores_agg} CTEs
     * are no longer referenced by the final SELECT and CH prunes them; the per-trace feedback aggregates are produced
     * in parallel by {@code SELECT_FEEDBACK_SCORES_STATS} and merged by {@code StatsMerger}.
     * <p>
     * The {@code project_stats} arm derives each trace's event time as
     * {@code toDateTime64(UUIDv7ToDateTime(toUUID(t.id)), 0, 'UTC')} and never {@code toDateTime(...)} (OPIK-8241),
     * which narrows to a 32-bit {@code DateTime} and wraps modulo 2<sup>32</sup> seconds: a trace dated circa 2162
     * folded into the current week and counted as a recent error. Unlike the week bounds elsewhere in this DAO this
     * is not a pruning hint a wider id-range could recover — the expression <em>is</em> the bucketing decision, and
     * it reads {@code t.id} directly, so it was wrong on both schemas.
     * <p>
     * {@code spans_data} (here and in {@code SELECT_FEEDBACK_SCORES_STATS}) is keyed by a trace id-range, but spans
     * partition on their own id, so under {@code spans_partitioned} it is bounded to {@code trace_span_weeks}: the weeks the
     * matching spans' own ids resolve to, read off the key and {@code id_at} without {@code FINAL}. Every row the read
     * can return is in one of those weeks, so the bound prunes without assuming where a span sits relative to its
     * trace, and a set rather than a min/max range so one far-future id cannot widen it across every week between.
     * <p>
     * Under {@code <span_weeks_bound>} the set is read from the {@code span_weeks} index instead, with the same
     * predicate (OPIK-8893): read from {@code spans} it has no week bound of its own, so it reads a boundary granule of
     * the key range in nearly every weekly partition. The index holds a row per (trace, week) of every span and is read
     * by its sort key, by its {@code trace_id} skip indexes when there is no project, or through
     * {@code prj_project_weeks} when only the projects bound the read. A row left by a deleted span only widens the
     * set. The {@code trace_span_weeks} of {@link #SELECT_BY_IDS} and {@link #SELECT_BY_PROJECT_ID} is sourced the same
     * way.
     */
    @VisibleForTesting
    static final String SELECT_TRACES_SPANS_STATS = """
             WITH <if(annotation_queue_filters || annotation_queue_id)>annotation_queue_memberships AS (
                SELECT item_id AS trace_id, groupUniqArray(queue_id) AS annotation_queue_ids
                FROM annotation_queue_items
                WHERE workspace_id = :workspace_id
                AND project_id IN :project_ids
                <if(!annotation_queue_filters)>AND queue_id = :annotation_queue_id<endif>
                AND queue_id IN (
                    SELECT id FROM annotation_queues
                    WHERE workspace_id = :workspace_id AND project_id IN :project_ids AND scope = 'trace'
                )
                GROUP BY item_id
            ), <endif><if(annotation_queue_narrows)>annotation_queue_trace_ids AS (
                SELECT trace_id
                FROM annotation_queue_memberships AS taqi
                WHERE 1 = 1
                <if(!annotation_queue_filters_match_unqueued)><if(annotation_queue_filters)> AND <annotation_queue_filters><endif><endif>
                <if(annotation_queue_id)> AND has(taqi.annotation_queue_ids, :annotation_queue_id)<endif>
            ), <endif><if(topic_filters)>topic_trace_ids AS (
                SELECT trace_id
                FROM (
                    SELECT trace_id, if(topic_id IN :topic_live_ids, topic_id, :topic_other_id) AS topic
                    FROM (
                        SELECT trace_id, topic_id, is_deleted
                        FROM trace_topics
                        WHERE workspace_id = :workspace_id
                        AND project_id = :topic_project_id
                        <if(uuid_from_time)> AND trace_id >= :uuid_from_time
                            AND (toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1)))
                                >= (toDate32(UUIDv7ToDateTime(toUUID(:uuid_from_time), 'UTC')) - toIntervalDay(toDayOfWeek(UUIDv7ToDateTime(toUUID(:uuid_from_time), 'UTC'), 1))) <endif>
                        <if(uuid_to_time)> AND trace_id \\<= :uuid_to_time
                            AND (toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1)))
                                \\<= (toDate32(UUIDv7ToDateTime(toUUID(:uuid_to_time), 'UTC')) - toIntervalDay(toDayOfWeek(UUIDv7ToDateTime(toUUID(:uuid_to_time), 'UTC'), 1))) <endif>
                        <if(last_received_id)> AND trace_id \\< :last_received_id
                            AND (toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1)))
                                \\<= (toDate32(UUIDv7ToDateTime(toUUID(:last_received_id), 'UTC')) - toIntervalDay(toDayOfWeek(UUIDv7ToDateTime(toUUID(:last_received_id), 'UTC'), 1))) <endif>
                        ORDER BY workspace_id, project_id, trace_id, last_updated_at DESC, source = 'run' DESC
                        LIMIT 1 BY workspace_id, project_id, trace_id
                    )
                    WHERE is_deleted = 0
                )
                WHERE <topic_filters>
            ), <endif><if(spans_partitioned)>
            trace_span_weeks AS (
                <if(span_weeks_bound)>
                SELECT DISTINCT id_week AS week
                FROM span_weeks
                <else>
                SELECT DISTINCT toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1))) AS week
                FROM spans
                <endif>
                WHERE workspace_id = :workspace_id
                AND project_id IN :project_ids
                <if(uuid_from_time)> AND trace_id >= :uuid_from_time <endif>
                <if(uuid_to_time)> AND trace_id \\<= :uuid_to_time <endif>
                <if(annotation_queue_narrows)> AND trace_id IN (SELECT trace_id FROM annotation_queue_trace_ids) <endif>
            ),
            <endif>
             spans_data AS (
                SELECT
                    id,
                    trace_id,
                    usage,
                    total_estimated_cost,
                    type,
                    workspace_id,
                    project_id
                FROM spans FINAL
                WHERE workspace_id = :workspace_id
                AND project_id IN :project_ids
                <if(uuid_from_time)> AND trace_id >= :uuid_from_time <endif>
                <if(uuid_to_time)> AND trace_id \\<= :uuid_to_time <endif>
                <if(annotation_queue_narrows)> AND trace_id IN (SELECT trace_id FROM annotation_queue_trace_ids) <endif>
                <if(spans_partitioned)>
                AND toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1))) IN (SELECT week FROM trace_span_weeks)
                <endif>
             ), spans_agg AS (
                SELECT
                    trace_id,
                    sumMap(usage) as usage,
                    sum(total_estimated_cost) as total_estimated_cost,
                    COUNT(id) as span_count,
                    toInt64(countIf(type = 'llm')) as llm_span_count
                FROM spans_data
                GROUP BY workspace_id, project_id, trace_id
            ), feedback_scores_deduped AS (
                SELECT workspace_id,
                       project_id,
                       entity_id,
                       name,
                       category_name,
                       value,
                       reason,
                       source,
                       created_by,
                       last_updated_by,
                       created_at,
                       last_updated_at,
                       author,
                       source_queue_id,
                       evaluator_revision
                FROM (
                    <if(has_legacy_scores)>
                    SELECT
                        workspace_id,
                        project_id,
                        entity_id,
                        name,
                        category_name,
                        value,
                        reason,
                        source,
                        created_by,
                        last_updated_by,
                        created_at,
                        last_updated_at,
                        feedback_scores.last_updated_by AS author,
                        CAST('' AS FixedString(36)) AS source_queue_id,
                        evaluator_revision
                    FROM feedback_scores
                    WHERE entity_type = 'trace'
                      AND workspace_id = :workspace_id
                      AND project_id IN :project_ids
                      <if(uuid_from_time)> AND entity_id >= :uuid_from_time <endif>
                      <if(uuid_to_time)> AND entity_id \\<= :uuid_to_time <endif>
                      <if(annotation_queue_narrows)> AND entity_id IN (SELECT trace_id FROM annotation_queue_trace_ids) <endif>
                    UNION ALL
                    <endif>
                    SELECT
                        workspace_id,
                        project_id,
                        entity_id,
                        name,
                        category_name,
                        value,
                        reason,
                        source,
                        created_by,
                        last_updated_by,
                        created_at,
                        last_updated_at,
                        author,
                        source_queue_id,
                        evaluator_revision
                    FROM authored_feedback_scores
                    WHERE entity_type = 'trace'
                       AND workspace_id = :workspace_id
                       AND project_id IN :project_ids
                       <if(annotation_queue_id)>AND source_queue_id = :annotation_queue_id<endif>
                       <if(uuid_from_time)> AND entity_id >= :uuid_from_time <endif>
                       <if(uuid_to_time)> AND entity_id \\<= :uuid_to_time <endif>
                       <if(annotation_queue_narrows)> AND entity_id IN (SELECT trace_id FROM annotation_queue_trace_ids) <endif>
                )
                ORDER BY last_updated_at DESC
                LIMIT 1 BY workspace_id, project_id, entity_id, name, author, source_queue_id
             ),
             feedback_scores_grouped AS (
                 SELECT
                     workspace_id,
                     project_id,
                     entity_id,
                     name,
                     groupArray(tuple(value, reason, category_name, source, author, created_by, last_updated_by, created_at, last_updated_at, source_queue_id, evaluator_revision)) AS entries
                 FROM feedback_scores_deduped
                 GROUP BY workspace_id, project_id, entity_id, name
            ), feedback_scores_final AS (
               SELECT
                   workspace_id,
                   project_id,
                   entity_id,
                   name,
                   arrayStringConcat(arrayMap(e -> e.3, entries), ', ') AS category_name,
                   IF(length(entries) = 1, entries[1].1, toDecimal64(arrayAvg(arrayMap(e -> e.1, entries)), 9)) AS value,
                   IF(length(entries) = 1, entries[1].2, arrayStringConcat(arrayMap(e -> if(e.2 = '', '\\<no reason>', e.2), entries), ', ')) AS reason,
                   entries[1].4 AS source,
                   mapFromArrays(
                       arrayMap(e -> if(e.10 = '', e.5, concat(e.5, '_', toString(e.10))), entries),
                       arrayMap(e -> tuple(e.1, e.2, e.3, e.4, e.9, '', '', e.10, e.5, e.11), entries)
                   ) AS value_by_author,
                   arrayStringConcat(arrayMap(e -> e.6, entries), ', ') AS created_by,
                   arrayStringConcat(arrayMap(e -> e.7, entries), ', ') AS last_updated_by,
                   arrayMin(arrayMap(e -> e.8, entries)) AS created_at,
                   arrayMax(arrayMap(e -> e.9, entries)) AS last_updated_at
               FROM feedback_scores_grouped
            ), feedback_scores_agg AS (
                SELECT
                    entity_id,
                    mapFromArrays(
                            groupArray(name),
                            groupArray(value)
                    ) AS feedback_scores
                FROM feedback_scores_final
                GROUP BY workspace_id, project_id, entity_id
            ),
            guardrails_agg AS (
                SELECT
                    entity_id,
                    countIf(DISTINCT id, result = 'failed') AS failed_count,
                    if(has(groupArray(result), 'failed'), 'failed', 'passed') as guardrails_result
                FROM (
                    SELECT
                        *
                    FROM guardrails
                    WHERE entity_type = 'trace'
                    AND workspace_id = :workspace_id
                    AND project_id IN :project_ids
                    <if(uuid_from_time)> AND entity_id >= :uuid_from_time <endif>
                    <if(uuid_to_time)> AND entity_id \\<= :uuid_to_time <endif>
                    <if(annotation_queue_narrows)> AND entity_id IN (SELECT trace_id FROM annotation_queue_trace_ids) <endif>
                    ORDER BY (workspace_id, project_id, entity_type, entity_id, id) DESC, last_updated_at DESC
                    LIMIT 1 BY entity_id, id
                )
                GROUP BY workspace_id, project_id, entity_type, entity_id
            ),
            span_feedback_scores_deduped AS (
                SELECT workspace_id,
                       project_id,
                       entity_id,
                       name,
                       category_name,
                       value,
                       reason,
                       source,
                       created_by,
                       last_updated_by,
                       created_at,
                       last_updated_at,
                       author,
                       source_queue_id,
                       evaluator_revision
                FROM (
                    <if(has_legacy_scores)>
                    SELECT workspace_id,
                           project_id,
                           entity_id,
                           name,
                           category_name,
                           value,
                           reason,
                           source,
                           created_by,
                           last_updated_by,
                           created_at,
                           last_updated_at,
                           feedback_scores.last_updated_by AS author,
                           CAST('' AS FixedString(36)) AS source_queue_id,
                           evaluator_revision
                    FROM feedback_scores
                    WHERE entity_type = 'span'
                      AND workspace_id = :workspace_id
                      AND project_id IN :project_ids
                      AND entity_id IN (SELECT id FROM spans_data)
                    UNION ALL
                    <endif>
                    SELECT workspace_id,
                           project_id,
                           entity_id,
                           name,
                           category_name,
                           value,
                           reason,
                           source,
                           created_by,
                           last_updated_by,
                           created_at,
                           last_updated_at,
                           author,
                           source_queue_id,
                           evaluator_revision
                    FROM authored_feedback_scores
                    WHERE entity_type = 'span'
                      AND workspace_id = :workspace_id
                      AND project_id IN :project_ids
                      AND entity_id IN (SELECT id FROM spans_data)
                )
                ORDER BY last_updated_at DESC
                LIMIT 1 BY workspace_id, project_id, entity_id, name, author, source_queue_id
            ), span_feedback_scores_with_trace_id AS (
                SELECT workspace_id,
                       project_id,
                       s.trace_id,
                       name,
                       category_name,
                       value,
                       reason,
                       source,
                       created_by,
                       last_updated_by,
                       created_at,
                       last_updated_at,
                       author,
                       source_queue_id,
                       evaluator_revision
                FROM span_feedback_scores_deduped sfs
                INNER JOIN spans_data s ON sfs.entity_id = s.id
            ), span_feedback_scores_grouped AS (
                SELECT
                    workspace_id,
                    project_id,
                    trace_id,
                    name,
                    groupArray(tuple(value, reason, category_name, source, author, created_by, last_updated_by, created_at, last_updated_at, source_queue_id, evaluator_revision)) AS entries
                FROM span_feedback_scores_with_trace_id
                GROUP BY workspace_id, project_id, trace_id, name
            ), span_feedback_scores_final AS (
                SELECT
                    workspace_id,
                    project_id,
                    trace_id,
                    name,
                    arrayStringConcat(arrayMap(e -> e.3, entries), ', ') AS category_name,
                    IF(length(entries) = 1, entries[1].1, toDecimal64(arrayAvg(arrayMap(e -> e.1, entries)), 9)) AS value,
                    IF(length(entries) = 1, entries[1].2, arrayStringConcat(arrayMap(e -> if(e.2 = '', '\\<no reason>', e.2), entries), ', ')) AS reason,
                    entries[1].4 AS source,
                    mapFromArrays(
                            arrayMap(e -> if(e.10 = '', e.5, concat(e.5, '_', toString(e.10))), entries),
                            arrayMap(e -> tuple(e.1, e.2, e.3, e.4, e.9, '', '', e.10, e.5, e.11), entries)
                    ) AS value_by_author,
                    arrayStringConcat(arrayMap(e -> e.6, entries), ', ') AS created_by,
                    arrayStringConcat(arrayMap(e -> e.7, entries), ', ') AS last_updated_by,
                    arrayMin(arrayMap(e -> e.8, entries)) AS created_at,
                    arrayMax(arrayMap(e -> e.9, entries)) AS last_updated_at
                FROM span_feedback_scores_grouped
            ), span_feedback_scores_agg AS (
                SELECT
                    trace_id,
                    mapFromArrays(
                            groupArray(name),
                            groupArray(value)
                    ) AS span_feedback_scores,
                    groupArray(tuple(
                        name,
                        category_name,
                        value,
                        reason,
                        source,
                        value_by_author,
                        created_at,
                        last_updated_at,
                        created_by,
                        last_updated_by
                    )) AS span_feedback_scores_list
                FROM span_feedback_scores_final
                GROUP BY workspace_id, project_id, trace_id
            )
            <if(span_feedback_scores_empty_filters)>
             , sfsc AS (SELECT trace_id, COUNT(trace_id) AS span_feedback_scores_count
                 FROM span_feedback_scores_final
                 GROUP BY trace_id
                 HAVING <span_feedback_scores_empty_filters>
            )
            <endif>
            <if(feedback_scores_empty_filters)>
             , fsc AS (SELECT entity_id, COUNT(entity_id) AS feedback_scores_count
                 FROM feedback_scores_final
                 GROUP BY entity_id
                 HAVING <feedback_scores_empty_filters>
            )
            <endif>
            , trace_final AS (
                SELECT
                    workspace_id,
                    project_id,
                    id,
                    thread_id,
                    if(input_length > 0, 1, 0) as input_count,
                    if(output_length > 0, 1, 0) as output_count,
                    if(metadata_length > 0, 1, 0) as metadata_count,
                    length(tags) as tags_length,
                    duration,
                    error_info
                FROM traces final
                <if(guardrails_filters)>
                LEFT JOIN guardrails_agg gagg ON gagg.entity_id = traces.id
                <endif>
                <if(feedback_scores_empty_filters)>
                LEFT JOIN fsc ON fsc.entity_id = traces.id
                <endif>
                <if(span_feedback_scores_empty_filters)>
                LEFT JOIN sfsc ON sfsc.trace_id = traces.id
                <endif>
                WHERE workspace_id = :workspace_id
                AND project_id IN :project_ids
                <if(uuid_from_time)>AND id >= :uuid_from_time
                AND (toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1)))
                    >= (toDate32(UUIDv7ToDateTime(toUUID(:uuid_from_time), 'UTC')) - toIntervalDay(toDayOfWeek(UUIDv7ToDateTime(toUUID(:uuid_from_time), 'UTC'), 1)))<endif>
                <if(uuid_to_time)>AND id \\<= :uuid_to_time
                AND (toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1)))
                    \\<= (toDate32(UUIDv7ToDateTime(toUUID(:uuid_to_time), 'UTC')) - toIntervalDay(toDayOfWeek(UUIDv7ToDateTime(toUUID(:uuid_to_time), 'UTC'), 1)))<endif>
                <if(filters)> AND <filters> <endif>
                <if(search_text)> AND <search_text> <endif>
                <if(traces_partitioned && search_text)>
                AND toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1))) IN (
                    SELECT DISTINCT toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1)))
                    FROM traces
                    WHERE workspace_id = :workspace_id AND project_id IN :project_ids
                    <if(uuid_from_time)> AND id >= :uuid_from_time<endif>
                    <if(uuid_to_time)> AND id \\<= :uuid_to_time<endif>)
                <endif>
                <if(annotation_queue_narrows)> AND id IN (SELECT trace_id FROM annotation_queue_trace_ids) <endif>
                <if(annotation_queue_filters_match_unqueued)> AND id NOT IN (SELECT trace_id FROM annotation_queue_memberships AS taqi WHERE NOT (<annotation_queue_filters>)) <endif>
                <if(topic_filters)> AND id IN (SELECT trace_id FROM topic_trace_ids) <endif>
                <if(topic_no_match)> AND 0 <endif>
                <if(feedback_scores_filters)>
                AND id IN (
                    SELECT entity_id
                    FROM feedback_scores_final
                    GROUP BY entity_id
                    HAVING <feedback_scores_filters>
                )
                <endif>
                <if(span_feedback_scores_filters)>
                AND id IN (
                    SELECT
                        trace_id
                    FROM span_feedback_scores_final
                    GROUP BY trace_id
                    HAVING <span_feedback_scores_filters>
                )
                <endif>
                <if(trace_aggregation_filters)>
                AND id IN (
                    SELECT
                        trace_id
                    FROM spans_agg
                    WHERE <trace_aggregation_filters>
                )
                <endif>
                <if(experiment_filters)>
                AND id IN (
                    SELECT
                        trace_id
                    FROM experiment_items
                    WHERE workspace_id = :workspace_id
                    AND <experiment_filters>
                    ORDER BY (workspace_id, experiment_id, dataset_item_id, trace_id, id) DESC, last_updated_at DESC
                    LIMIT 1 BY id
                )
                <endif>
                <if(feedback_scores_empty_filters)>
                AND fsc.feedback_scores_count = 0
                <endif>
                <if(span_feedback_scores_empty_filters)>
                AND (
                    id IN (SELECT trace_id FROM sfsc WHERE sfsc.span_feedback_scores_count = 0)
                        OR
                    id NOT IN (SELECT trace_id FROM sfsc)
                )
                <endif>
            )
            SELECT
                t.workspace_id as workspace_id,
                t.project_id as project_id,
                countDistinct(t.id) AS trace_count,
                countDistinctIf(t.thread_id, t.thread_id != '') AS thread_count,
                arrayMap(
                  v -> toDecimal64(
                         greatest(
                           least(if(isFinite(v), v, 0),  999999999.999999999),
                           -999999999.999999999
                         ),
                         9
                       ),
                  quantiles(0.5, 0.9, 0.99)(t.duration)
                ) AS duration,
                sum(input_count) AS input,
                sum(output_count) AS output,
                sum(metadata_count) AS metadata,
                avg(tags_length) AS tags,
                avgMap(s.usage) as usage,
                sumMap(s.usage) as usage_sum,
                avg(s.llm_span_count) AS llm_span_count_avg,
                avg(s.span_count) AS span_count_avg,
                avgIf(s.total_estimated_cost, s.total_estimated_cost > 0) AS total_estimated_cost_,
                toDecimal128(if(isNaN(total_estimated_cost_), 0, total_estimated_cost_), 12) AS total_estimated_cost_avg,
                sumIf(s.total_estimated_cost, s.total_estimated_cost > 0) AS total_estimated_cost_sum_,
                toDecimal128(total_estimated_cost_sum_, 12) AS total_estimated_cost_sum,
                sum(g.failed_count) AS guardrails_failed_count,
                <if(project_stats)>
                countIf(t.error_info != '' AND toDateTime64(UUIDv7ToDateTime(toUUID(t.id)), 0, 'UTC') BETWEEN toStartOfDay(subtractDays(now(), 7)) AND now64(9)) AS recent_error_count,
                countIf(t.error_info != '' AND toDateTime64(UUIDv7ToDateTime(toUUID(t.id)), 0, 'UTC') \\< toStartOfDay(subtractDays(now(), 7))) AS past_period_error_count,
                countIf(t.error_info != '' AND toDateTime64(UUIDv7ToDateTime(toUUID(t.id)), 0, 'UTC') >= toStartOfDay(subtractDays(now(), 14)) AND toDateTime64(UUIDv7ToDateTime(toUUID(t.id)), 0, 'UTC') \\< toStartOfDay(subtractDays(now(), 7))) AS previous_week_error_count
                <else>
                countIf(t.error_info, t.error_info != '') AS error_count
                <endif>
            FROM trace_final t
            LEFT JOIN spans_agg AS s ON t.id = s.trace_id
            LEFT JOIN guardrails_agg as g ON t.id = g.entity_id
            GROUP BY t.workspace_id, t.project_id
            SETTINGS log_comment = '<log_comment>'<if(topic_filters)>, max_execution_time = <topic_max_execution_time>, max_memory_usage = <topic_max_memory_usage><endif>
            ;
            """;

    /**
     * Split-B: per-project feedback-score and span-feedback-score aggregates.
     *
     * <p>{@code trace_final} is read once: {@code score_rows} (trace scores, plus span scores keyed by their span's
     * trace) is joined to it, so the hash side is the scores and no id set of {@code trace_final} is built.
     * {@code scored_trace_ids} narrows {@code trace_final} to scored traces first, which is what keeps a search from
     * scanning every trace in range.
     *
     * <p>{@code scored_spans} carries the spans partition key as an IN over the weeks of the scored span ids
     * themselves, so it prunes without assuming anything about where a span sits relative to its trace. The ids exist
     * only inside ClickHouse here, so the set is a subquery rather than {@code WeeklyPartitions.weeksOf}. Each scored id
     * is cast exactly as {@code spans_local_v2} materialises {@code id_at} ({@code DateTime64(0)}, saturating past
     * 2300), so the set holds the row's own partition value. Emitted only once spans is that partitioned successor
     * ({@code spans_partitioned}): the legacy table has no partitions to prune, so there the subquery would be pure
     * cost. Non-v7 ids never reach spans (ingestion rejects them).
     *
     * <p>{@code join_algorithm = 'hash'}: the default lets ClickHouse pick {@code parallel_hash}, whose memory grows
     * with {@code max_threads} rather than with the score rows, so every call peaked near 400 MiB at server-default
     * threads. A single hash table keeps the peak proportional to the scores with the same latency.
     */
    @VisibleForTesting
    static final String SELECT_FEEDBACK_SCORES_STATS = """
            WITH span_scores AS (
                <if(has_legacy_scores)>
                SELECT project_id, entity_id, name, value
                FROM feedback_scores FINAL
                WHERE entity_type = 'span'
                  AND workspace_id = :workspace_id
                  AND project_id IN :project_ids
                UNION ALL
                <endif>
                SELECT project_id, entity_id, name, value
                FROM authored_feedback_scores FINAL
                WHERE entity_type = 'span'
                  AND workspace_id = :workspace_id
                  AND project_id IN :project_ids
            ), scored_spans AS (
                SELECT DISTINCT id, trace_id
                FROM spans
                WHERE workspace_id = :workspace_id
                AND project_id IN :project_ids
                AND id IN (SELECT entity_id FROM span_scores)
                <if(spans_partitioned)>
                AND toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1))) IN (
                    SELECT toYYYYMMDD(toDate32(scored_id_at) - toIntervalDay(toDayOfWeek(scored_id_at, 1)))
                    FROM (
                        SELECT CAST(UUIDv7ToDateTime(toUUID(entity_id)) AS DateTime64(0, 'UTC')) AS scored_id_at
                        FROM span_scores
                    )
                )
                <endif>
                <if(uuid_from_time)> AND trace_id >= :uuid_from_time <endif>
                <if(uuid_to_time)> AND trace_id \\<= :uuid_to_time <endif>
            ), score_rows AS (
                <if(has_legacy_scores && !annotation_queue_id)>
                SELECT 'trace' AS kind, entity_id AS trace_id, project_id, entity_id, name, value
                FROM feedback_scores FINAL
                WHERE entity_type = 'trace'
                  AND workspace_id = :workspace_id
                  AND project_id IN :project_ids
                  <if(uuid_from_time)> AND entity_id >= :uuid_from_time <endif>
                  <if(uuid_to_time)> AND entity_id \\<= :uuid_to_time <endif>
                UNION ALL
                <endif>
                SELECT 'trace' AS kind, entity_id AS trace_id, project_id, entity_id, name, value
                FROM authored_feedback_scores FINAL
                WHERE entity_type = 'trace'
                  AND workspace_id = :workspace_id
                  AND project_id IN :project_ids
                  <if(annotation_queue_id)> AND source_queue_id = :annotation_queue_id <endif>
                  <if(uuid_from_time)> AND entity_id >= :uuid_from_time <endif>
                  <if(uuid_to_time)> AND entity_id \\<= :uuid_to_time <endif>
                UNION ALL
                SELECT 'span' AS kind, ss.trace_id AS trace_id, sc.project_id AS project_id, sc.entity_id AS entity_id,
                       sc.name AS name, sc.value AS value
                FROM span_scores sc
                INNER JOIN scored_spans ss ON sc.entity_id = ss.id
            ),
            <if(filters_present)>
            <if(annotation_queue_filters || annotation_queue_id)>annotation_queue_memberships AS (
                SELECT item_id AS trace_id, groupUniqArray(queue_id) AS annotation_queue_ids
                FROM annotation_queue_items
                WHERE workspace_id = :workspace_id
                AND project_id IN :project_ids
                <if(!annotation_queue_filters)>AND queue_id = :annotation_queue_id<endif>
                AND queue_id IN (
                    SELECT id FROM annotation_queues
                    WHERE workspace_id = :workspace_id AND project_id IN :project_ids AND scope = 'trace'
                )
                GROUP BY item_id
            ), <endif><if(annotation_queue_narrows)>annotation_queue_trace_ids AS (
                SELECT trace_id
                FROM annotation_queue_memberships AS taqi
                WHERE 1 = 1
                <if(!annotation_queue_filters_match_unqueued)><if(annotation_queue_filters)> AND <annotation_queue_filters><endif><endif>
                <if(annotation_queue_id)> AND has(taqi.annotation_queue_ids, :annotation_queue_id)<endif>
            ), <endif><if(topic_filters)>topic_trace_ids AS (
                SELECT trace_id
                FROM (
                    SELECT trace_id, if(topic_id IN :topic_live_ids, topic_id, :topic_other_id) AS topic
                    FROM (
                        SELECT trace_id, topic_id, is_deleted
                        FROM trace_topics
                        WHERE workspace_id = :workspace_id
                        AND project_id = :topic_project_id
                        <if(uuid_from_time)> AND trace_id >= :uuid_from_time
                            AND (toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1)))
                                >= (toDate32(UUIDv7ToDateTime(toUUID(:uuid_from_time), 'UTC')) - toIntervalDay(toDayOfWeek(UUIDv7ToDateTime(toUUID(:uuid_from_time), 'UTC'), 1))) <endif>
                        <if(uuid_to_time)> AND trace_id \\<= :uuid_to_time
                            AND (toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1)))
                                \\<= (toDate32(UUIDv7ToDateTime(toUUID(:uuid_to_time), 'UTC')) - toIntervalDay(toDayOfWeek(UUIDv7ToDateTime(toUUID(:uuid_to_time), 'UTC'), 1))) <endif>
                        <if(last_received_id)> AND trace_id \\< :last_received_id
                            AND (toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1)))
                                \\<= (toDate32(UUIDv7ToDateTime(toUUID(:last_received_id), 'UTC')) - toIntervalDay(toDayOfWeek(UUIDv7ToDateTime(toUUID(:last_received_id), 'UTC'), 1))) <endif>
                        ORDER BY workspace_id, project_id, trace_id, last_updated_at DESC, source = 'run' DESC
                        LIMIT 1 BY workspace_id, project_id, trace_id
                    )
                    WHERE is_deleted = 0
                )
                WHERE <topic_filters>
            ), <endif><if(spans_partitioned)>
            trace_span_weeks AS (
                <if(span_weeks_bound)>
                SELECT DISTINCT id_week AS week
                FROM span_weeks
                <else>
                SELECT DISTINCT toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1))) AS week
                FROM spans
                <endif>
                WHERE workspace_id = :workspace_id
                AND project_id IN :project_ids
                <if(uuid_from_time)> AND trace_id >= :uuid_from_time <endif>
                <if(uuid_to_time)> AND trace_id \\<= :uuid_to_time <endif>
                <if(annotation_queue_narrows)> AND trace_id IN (SELECT trace_id FROM annotation_queue_trace_ids) <endif>
            ),
            <endif>
            spans_data AS (
                SELECT
                    id,
                    trace_id,
                    usage,
                    total_estimated_cost,
                    type,
                    workspace_id,
                    project_id
                FROM spans FINAL
                WHERE workspace_id = :workspace_id
                AND project_id IN :project_ids
                <if(uuid_from_time)> AND trace_id >= :uuid_from_time <endif>
                <if(uuid_to_time)> AND trace_id \\<= :uuid_to_time <endif>
                <if(annotation_queue_narrows)> AND trace_id IN (SELECT trace_id FROM annotation_queue_trace_ids) <endif>
                <if(spans_partitioned)>
                AND toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1))) IN (SELECT week FROM trace_span_weeks)
                <endif>
            ), spans_agg AS (
                SELECT
                    trace_id,
                    sumMap(usage) as usage,
                    sum(total_estimated_cost) as total_estimated_cost,
                    COUNT(id) as span_count,
                    toInt64(countIf(type = 'llm')) as llm_span_count
                FROM spans_data
                GROUP BY workspace_id, project_id, trace_id
            ), feedback_scores_deduped AS (
                SELECT workspace_id,
                       project_id,
                       entity_id,
                       name,
                       category_name,
                       value,
                       reason,
                       source,
                       created_by,
                       last_updated_by,
                       created_at,
                       last_updated_at,
                       author,
                       source_queue_id
                FROM (
                    <if(has_legacy_scores)>
                    SELECT
                        workspace_id,
                        project_id,
                        entity_id,
                        name,
                        category_name,
                        value,
                        reason,
                        source,
                        created_by,
                        last_updated_by,
                        created_at,
                        last_updated_at,
                        feedback_scores.last_updated_by AS author,
                        CAST('' AS FixedString(36)) AS source_queue_id
                    FROM feedback_scores
                    WHERE entity_type = 'trace'
                      AND workspace_id = :workspace_id
                      AND project_id IN :project_ids
                      <if(uuid_from_time)> AND entity_id >= :uuid_from_time <endif>
                      <if(uuid_to_time)> AND entity_id \\<= :uuid_to_time <endif>
                      <if(annotation_queue_narrows)> AND entity_id IN (SELECT trace_id FROM annotation_queue_trace_ids) <endif>
                    UNION ALL
                    <endif>
                    SELECT
                        workspace_id,
                        project_id,
                        entity_id,
                        name,
                        category_name,
                        value,
                        reason,
                        source,
                        created_by,
                        last_updated_by,
                        created_at,
                        last_updated_at,
                        author,
                        source_queue_id
                    FROM authored_feedback_scores
                    WHERE entity_type = 'trace'
                       AND workspace_id = :workspace_id
                       AND project_id IN :project_ids
                       <if(annotation_queue_id)>AND source_queue_id = :annotation_queue_id<endif>
                       <if(uuid_from_time)> AND entity_id >= :uuid_from_time <endif>
                       <if(uuid_to_time)> AND entity_id \\<= :uuid_to_time <endif>
                       <if(annotation_queue_narrows)> AND entity_id IN (SELECT trace_id FROM annotation_queue_trace_ids) <endif>
                )
                ORDER BY last_updated_at DESC
                LIMIT 1 BY workspace_id, project_id, entity_id, name, author, source_queue_id
            ),
            feedback_scores_grouped AS (
                SELECT
                    workspace_id,
                    project_id,
                    entity_id,
                    name,
                    groupArray(tuple(value, reason, category_name, source, author, created_by, last_updated_by, created_at, last_updated_at, source_queue_id)) AS entries
                FROM feedback_scores_deduped
                GROUP BY workspace_id, project_id, entity_id, name
            ), feedback_scores_final AS (
                SELECT
                    workspace_id,
                    project_id,
                    entity_id,
                    name,
                    IF(length(entries) = 1, entries[1].1, toDecimal64(arrayAvg(arrayMap(e -> e.1, entries)), 9)) AS value
                FROM feedback_scores_grouped
            ),
            guardrails_agg AS (
                SELECT
                    entity_id,
                    countIf(DISTINCT id, result = 'failed') AS failed_count,
                    if(has(groupArray(result), 'failed'), 'failed', 'passed') as guardrails_result
                FROM (
                    SELECT
                        *
                    FROM guardrails
                    WHERE entity_type = 'trace'
                    AND workspace_id = :workspace_id
                    AND project_id IN :project_ids
                    <if(uuid_from_time)> AND entity_id >= :uuid_from_time <endif>
                    <if(uuid_to_time)> AND entity_id \\<= :uuid_to_time <endif>
                    <if(annotation_queue_narrows)> AND entity_id IN (SELECT trace_id FROM annotation_queue_trace_ids) <endif>
                    ORDER BY (workspace_id, project_id, entity_type, entity_id, id) DESC, last_updated_at DESC
                    LIMIT 1 BY entity_id, id
                )
                GROUP BY workspace_id, project_id, entity_type, entity_id
            ),
            span_feedback_scores_deduped AS (
                SELECT workspace_id,
                       project_id,
                       entity_id,
                       name,
                       value,
                       last_updated_at,
                       author,
                       source_queue_id
                FROM (
                    <if(has_legacy_scores)>
                    SELECT workspace_id,
                           project_id,
                           entity_id,
                           name,
                           value,
                           last_updated_at,
                           feedback_scores.last_updated_by AS author,
                           CAST('' AS FixedString(36)) AS source_queue_id
                    FROM feedback_scores
                    WHERE entity_type = 'span'
                      AND workspace_id = :workspace_id
                      AND project_id IN :project_ids
                      AND entity_id IN (SELECT id FROM spans_data)
                    UNION ALL
                    <endif>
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
                      AND entity_id IN (SELECT id FROM spans_data)
                )
                ORDER BY last_updated_at DESC
                LIMIT 1 BY workspace_id, project_id, entity_id, name, author, source_queue_id
            ), span_feedback_scores_with_trace_id AS (
                SELECT workspace_id,
                       project_id,
                       s.trace_id AS trace_id,
                       name,
                       value,
                       last_updated_at,
                       author,
                       source_queue_id
                FROM span_feedback_scores_deduped sfs
                INNER JOIN spans_data s ON sfs.entity_id = s.id
            ), span_feedback_scores_grouped AS (
                SELECT
                    workspace_id,
                    project_id,
                    trace_id,
                    name,
                    groupArray(tuple(value, author, last_updated_at)) AS entries
                FROM span_feedback_scores_with_trace_id
                GROUP BY workspace_id, project_id, trace_id, name
            ), span_feedback_scores_final AS (
                SELECT
                    workspace_id,
                    project_id,
                    trace_id,
                    name,
                    IF(length(entries) = 1, entries[1].1, toDecimal64(arrayAvg(arrayMap(e -> e.1, entries)), 9)) AS value
                FROM span_feedback_scores_grouped
            )
            <if(span_feedback_scores_empty_filters)>
            , sfsc AS (SELECT trace_id, COUNT(trace_id) AS span_feedback_scores_count
                 FROM span_feedback_scores_final
                 GROUP BY trace_id
                 HAVING <span_feedback_scores_empty_filters>
            )
            <endif>
            <if(feedback_scores_empty_filters)>
             , fsc AS (SELECT entity_id, COUNT(entity_id) AS feedback_scores_count
                 FROM feedback_scores_final
                 GROUP BY entity_id
                 HAVING <feedback_scores_empty_filters>
            )
            <endif>
            , scored_trace_ids AS (
                <if(has_legacy_scores && !annotation_queue_id)>
                SELECT entity_id AS id
                FROM feedback_scores
                WHERE entity_type = 'trace'
                  AND workspace_id = :workspace_id
                  AND project_id IN :project_ids
                  <if(uuid_from_time)> AND entity_id >= :uuid_from_time <endif>
                  <if(uuid_to_time)> AND entity_id \\<= :uuid_to_time <endif>
                UNION ALL
                <endif>
                SELECT entity_id AS id
                FROM authored_feedback_scores
                WHERE entity_type = 'trace'
                  AND workspace_id = :workspace_id
                  AND project_id IN :project_ids
                  <if(annotation_queue_id)> AND source_queue_id = :annotation_queue_id <endif>
                  <if(uuid_from_time)> AND entity_id >= :uuid_from_time <endif>
                  <if(uuid_to_time)> AND entity_id \\<= :uuid_to_time <endif>
                UNION ALL
                SELECT trace_id AS id
                FROM scored_spans
            )
            , trace_final AS (
                SELECT id, project_id
                FROM traces <if(!dedup_by_argmax)>final<endif>
                <if(guardrails_filters)>
                LEFT JOIN guardrails_agg gagg ON gagg.entity_id = traces.id
                <endif>
                <if(feedback_scores_empty_filters)>
                LEFT JOIN fsc ON fsc.entity_id = traces.id
                <endif>
                <if(span_feedback_scores_empty_filters)>
                LEFT JOIN sfsc ON sfsc.trace_id = traces.id
                <endif>
                WHERE workspace_id = :workspace_id
                AND project_id IN :project_ids
                AND id IN (SELECT id FROM scored_trace_ids)
                <if(uuid_from_time)>AND id >= :uuid_from_time
                AND (toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1)))
                    >= (toDate32(UUIDv7ToDateTime(toUUID(:uuid_from_time), 'UTC')) - toIntervalDay(toDayOfWeek(UUIDv7ToDateTime(toUUID(:uuid_from_time), 'UTC'), 1)))<endif>
                <if(uuid_to_time)>AND id \\<= :uuid_to_time
                AND (toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1)))
                    \\<= (toDate32(UUIDv7ToDateTime(toUUID(:uuid_to_time), 'UTC')) - toIntervalDay(toDayOfWeek(UUIDv7ToDateTime(toUUID(:uuid_to_time), 'UTC'), 1)))<endif>
                <if(!dedup_by_argmax)>
                <if(filters)> AND <filters> <endif>
                <if(search_text)> AND <search_text> <endif>
                <endif>
                <if(dedup_by_argmax && filters)>
                AND id IN (
                    SELECT id
                    FROM traces
                    WHERE workspace_id = :workspace_id
                    AND project_id IN :project_ids
                    <if(uuid_from_time)>AND id >= :uuid_from_time
                    AND (toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1)))
                        >= (toDate32(UUIDv7ToDateTime(toUUID(:uuid_from_time), 'UTC')) - toIntervalDay(toDayOfWeek(UUIDv7ToDateTime(toUUID(:uuid_from_time), 'UTC'), 1)))<endif>
                    <if(uuid_to_time)>AND id \\<= :uuid_to_time
                    AND (toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1)))
                        \\<= (toDate32(UUIDv7ToDateTime(toUUID(:uuid_to_time), 'UTC')) - toIntervalDay(toDayOfWeek(UUIDv7ToDateTime(toUUID(:uuid_to_time), 'UTC'), 1)))<endif>
                    AND <filters>
                )
                <endif>
                <if(annotation_queue_narrows)> AND id IN (SELECT trace_id FROM annotation_queue_trace_ids) <endif>
                <if(annotation_queue_filters_match_unqueued)> AND id NOT IN (SELECT trace_id FROM annotation_queue_memberships AS taqi WHERE NOT (<annotation_queue_filters>)) <endif>
                <if(topic_filters)> AND id IN (SELECT trace_id FROM topic_trace_ids) <endif>
                <if(topic_no_match)> AND 0 <endif>
                <if(feedback_scores_filters)>
                AND id IN (
                    SELECT entity_id
                    FROM feedback_scores_final
                    GROUP BY entity_id
                    HAVING <feedback_scores_filters>
                )
                <endif>
                <if(span_feedback_scores_filters)>
                AND id IN (
                    SELECT
                        trace_id
                    FROM span_feedback_scores_final
                    GROUP BY trace_id
                    HAVING <span_feedback_scores_filters>
                )
                <endif>
                <if(trace_aggregation_filters)>
                AND id IN (
                    SELECT
                        trace_id
                    FROM spans_agg
                    WHERE <trace_aggregation_filters>
                )
                <endif>
                <if(experiment_filters)>
                AND id IN (
                    SELECT
                        trace_id
                    FROM experiment_items
                    WHERE workspace_id = :workspace_id
                    AND <experiment_filters>
                    ORDER BY (workspace_id, experiment_id, dataset_item_id, trace_id, id) DESC, last_updated_at DESC
                    LIMIT 1 BY id
                )
                <endif>
                <if(feedback_scores_empty_filters)>
                AND fsc.feedback_scores_count = 0
                <endif>
                <if(span_feedback_scores_empty_filters)>
                AND (
                    id IN (SELECT trace_id FROM sfsc WHERE sfsc.span_feedback_scores_count = 0)
                        OR
                    id NOT IN (SELECT trace_id FROM sfsc)
                )
                <endif>
                <if(dedup_by_argmax)>
                GROUP BY workspace_id, project_id, id
                <if(filters || search_text)>
                HAVING argMax(<if(filters)>(<filters>)<endif><if(filters && search_text)> AND <endif><if(search_text)>(<search_text>)<endif>, last_updated_at)
                <endif>
                <endif>
            ),
            <endif>
            scores AS (
                SELECT r.kind AS kind, r.project_id AS project_id, r.entity_id AS entity_id, r.name AS name,
                       r.value AS value
                <if(filters_present)>
                FROM trace_final t
                INNER JOIN score_rows r ON t.id = r.trace_id
                <else>
                FROM score_rows r
                <endif>
            ), scores_per_name AS (
                SELECT kind, project_id, entity_id, name, avg(value) AS value
                FROM scores
                GROUP BY kind, project_id, entity_id, name
            ), scores_per_project AS (
                SELECT kind, project_id, name, avg(value) AS value
                FROM scores_per_name
                GROUP BY kind, project_id, name
            )
            SELECT
                project_id,
                mapFromArrays(groupArrayIf(name, kind = 'trace'), groupArrayIf(value, kind = 'trace')) AS feedback_scores,
                mapFromArrays(groupArrayIf(name, kind = 'span'), groupArrayIf(value, kind = 'span')) AS span_feedback_scores
            FROM scores_per_project
            GROUP BY project_id
            SETTINGS log_comment = '<log_comment>', join_algorithm = 'hash'<if(topic_filters)>, max_execution_time = <topic_max_execution_time>, max_memory_usage = <topic_max_memory_usage><endif>
            ;
            """;

    private static final String SELECT_TRACE_IDS_BY_THREAD_IDS = """
            SELECT DISTINCT id
            FROM traces
            WHERE workspace_id = :workspace_id
            AND project_id = :project_id
            AND thread_id IN :thread_ids
            SETTINGS log_comment = '<log_comment>'
            """;

    /**
     * Also reads the trace ids of the project's spans, so spans whose trace was never stored are found too. Each side
     * is limited before the union, since the first {@code limit} ids of the union are within the first {@code limit}
     * of each side.
     * <p>
     * The traces cursor carries a parallel week-start bound, as in {@link #SELECT_BY_PROJECT_ID}, so a page skips the
     * partitions before the cursor's week. Only under {@code traces_partitioned}: the legacy table has no partitions to
     * prune and keeps a 32-bit {@code id_at} that wraps far-future ids, so the bound there could only drop rows. The
     * spans side pages by {@code trace_id} while spans partition on their own id, so the cursor implies nothing about
     * their weeks; under {@code span_weeks_bound} it reads only the weeks the {@code span_weeks} index holds for the
     * project's traces past the cursor.
     */
    private static final String SELECT_TRACE_IDS_BY_PROJECT_ID = """
            SELECT id
            FROM (
                SELECT id FROM (
                    SELECT DISTINCT id
                    FROM traces
                    WHERE workspace_id = :workspace_id
                    AND project_id = :project_id
                    <if(last_id)>AND id > :last_id
                    <if(traces_partitioned)>AND (toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1)))
                        >= (toDate32(UUIDv7ToDateTime(toUUID(:last_id), 'UTC')) - toIntervalDay(toDayOfWeek(UUIDv7ToDateTime(toUUID(:last_id), 'UTC'), 1)))<endif><endif>
                    ORDER BY id
                    LIMIT :limit
                )
                UNION DISTINCT
                SELECT id FROM (
                    SELECT DISTINCT trace_id AS id
                    FROM spans
                    WHERE workspace_id = :workspace_id
                    AND project_id = :project_id
                    <if(last_id)>AND trace_id > :last_id<endif>
                    <if(span_weeks_bound)>AND toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1))) IN (
                        SELECT id_week FROM span_weeks
                        WHERE workspace_id = :workspace_id
                        AND project_id = :project_id
                        <if(last_id)>AND trace_id > :last_id<endif>
                    )<endif>
                    ORDER BY trace_id
                    LIMIT :limit
                )
            )
            ORDER BY id
            LIMIT :limit
            SETTINGS log_comment = '<log_comment>'
            """;

    public static final String SELECT_COUNT_TRACES_BY_PROJECT_IDS = """
            SELECT
                count(distinct id) as count
            FROM traces
            WHERE workspace_id = :workspace_id
            AND project_id IN :project_ids
            SETTINGS log_comment = '<log_comment>'
            """;

    private static final String SELECT_MINIMAL_THREAD_INFO_BY_IDS = """
            SELECT
                t.id as id,
                if(LENGTH(CAST(tt.id AS Nullable(String))) > 0, tt.id, '') as thread_model_id,
                t.workspace_id as workspace_id,
                t.project_id as project_id,
                t.created_by as created_by,
                t.created_at as created_at,
                tt.status as status
            FROM (
                SELECT
                    inner_t.thread_id as id,
                    inner_t.project_id as project_id,
                    inner_t.workspace_id as workspace_id,
                    argMin(inner_t.created_by, inner_t.created_at)  as created_by,
                    min(inner_t.created_at) as created_at
                FROM (
                    SELECT
                        thread_id,
                        workspace_id,
                        project_id,
                        created_by,
                        created_at
                    FROM traces
                    WHERE workspace_id = :workspace_id
                      AND project_id = :project_id
                      AND thread_id IN :thread_ids
                    ORDER BY (workspace_id, project_id, id) DESC, last_updated_at DESC
                    LIMIT 1 BY id
                ) inner_t
                GROUP BY inner_t.workspace_id, inner_t.project_id, inner_t.thread_id
            ) t
            LEFT JOIN (
                SELECT workspace_id, project_id, thread_id, id, status
                FROM trace_threads
                WHERE workspace_id = :workspace_id
                  AND project_id = :project_id
                  AND thread_id IN :thread_ids
            ) tt ON t.workspace_id = tt.workspace_id
              AND t.project_id = tt.project_id
              AND t.id = tt.thread_id
            SETTINGS log_comment = '<log_comment>'
            """;

    /**
     * The {@code stored_trace} read carries the {@code <id_weeks>} bound, see
     * {@link #SELECT_TARGET_PROJECTS_FOR_TRACES}.
     */
    private static final String BULK_UPDATE = """
            INSERT INTO traces (
                id,
                project_id,
                workspace_id,
                name,
                start_time,
                end_time,
                input,
                output,
                metadata,
                tags,
                error_info,
                created_at,
                created_by,
                last_updated_by,
                thread_id,
                visibility_mode,
                truncation_threshold,
                input_slim,
                output_slim,
                ttft,
                source,
                environment
            )
            SELECT
                stored_trace.id,
                stored_trace.project_id,
                stored_trace.workspace_id,
                <if(name)> :name <else> stored_trace.name <endif> as name,
                stored_trace.start_time,
                <if(end_time)> parseDateTime64BestEffort(:end_time, 9) <else> stored_trace.end_time <endif> as end_time,
                <if(input)> payload.input <else> stored_trace.input <endif> as input,
                <if(output)> payload.output <else> stored_trace.output <endif> as output,
                <if(metadata)> payload.metadata <else> stored_trace.metadata <endif> as metadata,
                """ + TagOperations.tagUpdateFragment("stored_trace.tags") + """
                as tags,
                <if(error_info)> :error_info <else> stored_trace.error_info <endif> as error_info,
                stored_trace.created_at,
                stored_trace.created_by,
                :user_name as last_updated_by,
                <if(thread_id)> :thread_id <else> stored_trace.thread_id <endif> as thread_id,
                stored_trace.visibility_mode,
                :truncation_threshold as truncation_threshold,
                <if(input)> payload.input_slim <else> stored_trace.input_slim <endif> as input_slim,
                <if(output)> payload.output_slim <else> stored_trace.output_slim <endif> as output_slim,
                <if(ttft)> :ttft <else> stored_trace.ttft <endif> as ttft,
                stored_trace.source,
                <if(environment)> :environment <else> stored_trace.environment <endif> as environment
            FROM input('input String, output String, metadata String, input_slim String, output_slim String') AS payload
            CROSS JOIN (
                SELECT *
                FROM traces
                WHERE id IN :ids AND workspace_id = :workspace_id
                <if(id_weeks)>AND toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1))) IN :id_weeks<endif>
                ORDER BY (workspace_id, project_id, id) DESC, last_updated_at DESC
                LIMIT 1 BY id
            ) AS stored_trace
            SETTINGS log_comment = '<log_comment>', short_circuit_function_evaluation = 'force_enable'
            FORMAT Values (:input, :output, :metadata, :input_slim, :output_slim)
            """;

    private final @NonNull TransactionTemplateAsync asyncTemplate;
    private final @NonNull SortingQueryBuilder sortingQueryBuilder;
    private final @NonNull TraceSortingFactory sortingFactory;
    private final @NonNull OpikConfiguration configuration;
    private final @NonNull ConnectionFactory connectionFactory;
    private final @NonNull WorkspacesService workspacesService;
    private final @NonNull InstantToUUIDMapper instantToUUIDMapper;
    private final @NonNull JsonEachRowBulkInsert jsonBulkInsert;

    /**
     * Sort mapping applied under {@code traceColumnsNonNullable}: {@code nullIf} restores an absent (epoch)
     * {@code end_time} to {@code NULL} so it sorts last in ASC like a Nullable column did. {@code duration} needs no
     * entry — ClickHouse sorts {@code NaN} like {@code NULL}. Merged with the experiment-id mapping the listing passes.
     */
    private static final Map<String, String> SORT_FIELD_MAPPING_END_TIME_SENTINEL = Stream
            .concat(TraceSortingFactory.EXPERIMENT_FIELD_MAPPING.entrySet().stream(),
                    Stream.of(Map.entry(SortableFields.END_TIME,
                            "nullIf(end_time, toDateTime64('1970-01-01 00:00:00.000', 9))")))
            .collect(Collectors.toUnmodifiableMap(Map.Entry::getKey, Map.Entry::getValue));

    @Override
    @WithSpan
    public Mono<UUID> insert(@NonNull Trace trace, @NonNull Connection connection) {

        return makeMonoContextAware((userName, workspaceId) -> {
            var template = getSTWithLogComment(INSERT, "insert_trace", workspaceId, userName, "");

            var idWeeks = idWeeks(List.of(trace.id()));
            idWeeks.ifPresent(_ -> template.add("id_weeks", true));

            Statement statement = buildInsertStatement(trace, connection, template);
            bindUserNameAndWorkspace(statement, userName, workspaceId);
            idWeeks.ifPresent(weeks -> statement.bind("id_weeks", weeks));

            Segment segment = startSegment("traces", "Clickhouse", "insert");

            return Mono.from(statement.execute())
                    .doFinally(signalType -> endSegment(segment))
                    .thenReturn(trace.id());
        });

    }

    private Statement buildInsertStatement(Trace trace, Connection connection, ST template) {
        Statement statement = connection.createStatement(template.render())
                .bind("id", trace.id())
                .bind("project_id", trace.projectId())
                .bind("name", StringUtils.defaultIfBlank(trace.name(), ""))
                .bind("start_time", trace.startTime().toString())
                .bind("thread_id", StringUtils.defaultIfBlank(trace.threadId(), ""));

        StreamedPayload.bind(statement, trace.input(), trace.output(),
                TruncationUtils.toJsonString(trace.metadata()));

        bindEpochSentinel(statement, "end_time", trace.endTime());

        if (trace.tags() != null) {
            statement.bind("tags", trace.tags().toArray(String[]::new));
        } else {
            statement.bind("tags", new String[]{});
        }

        if (trace.errorInfo() != null) {
            statement.bind("error_info", JsonUtils.readTree(trace.errorInfo()).toString());
        } else {
            statement.bind("error_info", "");
        }

        if (trace.visibilityMode() != null) {
            statement.bind("visibility_mode", trace.visibilityMode().getValue());
        } else {
            statement.bindNull("visibility_mode", String.class);
        }

        // The column is non-nullable with DEFAULT 'unknown'; binding NULL makes the driver
        // wrap it in a nullable guard, costing two swallowed exceptions per row.
        statement.bind("source", trace.source() == null
                ? Source.UNKNOWN_VALUE
                : trace.source().getValue());

        statement.bind("environment", StringUtils.defaultString(trace.environment()));

        TruncationUtils.bindTruncationThreshold(statement, "truncation_threshold", configuration);

        bindNanSentinel(statement, "ttft", trace.ttft());

        return statement;
    }

    /**
     * Binds a {@code DateTime64} write parameter, applying the epoch sentinel for an absent value once the column is
     * non-nullable (a {@code null} bind would be rejected); while still Nullable an absent value binds {@code null}.
     */
    private void bindEpochSentinel(Statement statement, String parameter, Instant value) {
        if (traceColumnsNonNullable()) {
            statement.bind(parameter, ClickHouseDateTimeFormat.formatNanos(nullToEpoch(value)));
        } else if (value != null) {
            statement.bind(parameter, ClickHouseDateTimeFormat.formatNanos(value));
        } else {
            statement.bindNull(parameter, String.class);
        }
    }

    /**
     * Binds a {@code Float64} write parameter, applying the {@code NaN} sentinel for an absent value once the column is
     * non-nullable; while still Nullable an absent value binds {@code null}.
     */
    private void bindNanSentinel(Statement statement, String parameter, Double value) {
        if (traceColumnsNonNullable()) {
            statement.bind(parameter, nullToNaN(value));
        } else if (value != null) {
            statement.bind(parameter, value);
        } else {
            statement.bindNull(parameter, Double.class);
        }
    }

    private boolean traceColumnsNonNullable() {
        return configuration.getDatabaseAnalyticsDataModel().traceColumnsNonNullable();
    }

    /**
     * Enables the spans week bounds, a pruning hint on the weekly-partitioned {@code spans} and pure cost on the
     * unpartitioned legacy one. {@code spanColumnsNonNullable} flips with the EXCHANGE that puts the partitioned
     * successor behind the name, which is how {@code SpanDAO#deleteBatch} already reads it.
     */
    /**
     * Enables the traces week hint on the search scans: a key-only pre-pass collects the weeks the project's traces
     * fall in within the scan's own id bounds, so the read of the large text columns opens only those partitions.
     * Pure cost on the unpartitioned legacy table, so gated like the spans hint.
     */
    private void addTracesPartitionedFlag(ST template) {
        if (traceColumnsNonNullable()) {
            template.add("traces_partitioned", true);
        }
    }

    private void addSpansPartitionedFlag(ST template) {
        if (configuration.getDatabaseAnalyticsDataModel().spanColumnsNonNullable()) {
            template.add("spans_partitioned", true);
        }
    }

    private void addSpanWeeksBound(ST template) {
        if (configuration.getDatabaseAnalyticsDataModel().spanWeeksReadBounded()) {
            template.add("span_weeks_bound", true);
        }
    }

    /**
     * Whether the sharding-readiness wrap is live. When it is, {@code traces} is a {@code Distributed} table that
     * rejects mutations (code 36 / 48), so every trace <b>mutation</b> ({@code DELETE} / {@code ALTER} /
     * {@code OPTIMIZE}) must target the {@code traces_local} shard instead; while it is off {@code traces} is still a
     * {@code MergeTree} where deletes work directly. Reads and inserts always route through {@code traces}. No mutation
     * query names either table itself: {@link #tracesMutationTable()} is the only place the name is decided, and
     * {@code TraceMutationRoutingArchTest} fails the build if a new mutation path spells one out instead. Liquibase
     * migrations split by kind:
     * {@code DELETE} / {@code MATERIALIZE COLUMN} / {@code ADD INDEX} / {@code MODIFY TTL} target {@code traces_local}
     * only (the Distributed {@code traces} rejects them), but {@code ADD}/{@code DROP}/{@code MODIFY COLUMN} must target
     * <b>both</b> {@code traces_local} and {@code traces} — the wrapper takes them as metadata-only, and skipping it
     * leaves reads unable to see the column (code 47).
     * <p>
     * The cluster is single-shard today and {@code traces_local} is a {@code ReplicatedMergeTree}, so a lightweight
     * delete fans out to every replica via the replication log and reaches every matching row — no {@code ON CLUSTER}
     * needed (no DAO uses it). Activating sharding is a separate, deferred effort with its own rebalance cutover; only
     * then does a delete issued on one shard miss rows on the others and trace mutations need fanning across shards.
     * That belongs to the activation work: adding {@code ON CLUSTER} now would not be a no-op (it would run the
     * mutation on every replica node and stall on a down one), for no single-shard benefit.
     */
    private boolean tracesDistributedWrapEnabled() {
        return configuration.getDatabaseAnalyticsDataModel().tracesDistributedWrapEnabled();
    }

    /**
     * The physical table a trace <b>mutation</b> must target, and the <b>only</b> place that name is decided.
     * <p>
     * Routing used to be a two-branch {@code <if(distributed_wrap)>traces_local<else>traces<endif>} conditional repeated
     * in every mutation template, which made a correct new mutation a matter of remembering to copy the branch — and an
     * incorrect one indistinguishable from a correct one at a glance. Resolving to a single name here makes the
     * mutation templates topology-agnostic ({@code DELETE FROM <traces_mutation_table>}) and leaves exactly one line to
     * audit. {@code TraceMutationRoutingArchTest} enforces both halves: no other code unit may read the wrap flag, and
     * no mutation SQL may spell either table name out.
     * <p>
     * Reads and inserts are deliberately not routed through this: they always go to {@code traces}, which is the
     * {@code Distributed} wrapper post-cutover and the {@code MergeTree} before it, and is correct either way.
     */
    private String tracesMutationTable() {
        return tracesDistributedWrapEnabled() ? TRACES_LOCAL_TABLE : TRACES_TABLE;
    }

    /**
     * Binds the resolved mutation table onto an ST mutation template. Every ST-based trace mutation routes its table
     * through this method, so a template can only ever name the table the flag selects.
     */
    private void selectTracesMutationTable(ST template) {
        template.add("traces_mutation_table", tracesMutationTable());
    }

    @Override
    @WithSpan
    public Mono<Void> update(@NonNull TraceUpdate traceUpdate, @NonNull UUID id, @NonNull Connection connection) {
        return update(id, traceUpdate, connection).then();
    }

    private Mono<? extends Result> update(UUID id, TraceUpdate traceUpdate, Connection connection) {

        return makeMonoContextAware((userName, workspaceId) -> {
            var template = buildUpdateTemplate(traceUpdate, UPDATE, "update_trace", workspaceId, userName);

            var idWeeks = idWeeks(List.of(id));
            idWeeks.ifPresent(_ -> template.add("id_weeks", true));

            String sql = template.render();

            Statement statement = createUpdateStatement(id, traceUpdate, connection, sql);
            bindUserNameAndWorkspace(statement, userName, workspaceId);
            idWeeks.ifPresent(weeks -> statement.bind("id_weeks", weeks));

            Segment segment = startSegment("traces", "Clickhouse", "update");

            return Mono.from(statement.execute())
                    .doFinally(signalType -> endSegment(segment));
        });
    }

    private Statement createUpdateStatement(UUID id, TraceUpdate traceUpdate, Connection connection, String sql) {
        Statement statement = connection.createStatement(sql);

        bindUpdateParams(traceUpdate, statement);

        statement.bind("id", id);
        return statement;
    }

    private void bindUpdateParams(TraceUpdate traceUpdate, Statement statement) {
        if (StringUtils.isNotBlank(traceUpdate.name())) {
            statement.bind("name", traceUpdate.name());
        }

        bindStreamedPayload(traceUpdate, statement);

        Optional.ofNullable(traceUpdate.tags())
                .ifPresent(tags -> statement.bind("tags", tags.toArray(String[]::new)));

        Optional.ofNullable(traceUpdate.errorInfo())
                .ifPresent(errorInfo -> statement.bind("error_info", JsonUtils.readTree(errorInfo).toString()));

        Optional.ofNullable(traceUpdate.endTime())
                .ifPresent(endTime -> statement.bind("end_time", endTime.toString()));

        if (StringUtils.isNotBlank(traceUpdate.threadId())) {
            statement.bind("thread_id", traceUpdate.threadId());
        }

        Optional.ofNullable(traceUpdate.ttft())
                .ifPresent(ttft -> statement.bind("ttft", ttft));

        Optional.ofNullable(traceUpdate.source())
                .ifPresent(source -> statement.bind("source", source.getValue()));

        Optional.ofNullable(traceUpdate.environment())
                .ifPresent(environment -> statement.bind("environment", environment));

        TruncationUtils.bindTruncationThreshold(statement, "truncation_threshold", configuration);
    }

    private ST buildUpdateTemplate(TraceUpdate traceUpdate, String update, String queryName, String workspaceId,
            String userName) {
        var template = getSTWithLogComment(update, queryName, workspaceId, userName, "");

        if (StringUtils.isNotBlank(traceUpdate.name())) {
            template.add("name", traceUpdate.name());
        }

        Optional.ofNullable(traceUpdate.input())
                .ifPresent(input -> template.add("input", input.toString()));

        Optional.ofNullable(traceUpdate.output())
                .ifPresent(output -> template.add("output", output.toString()));

        Optional.ofNullable(traceUpdate.tags())
                .ifPresent(tags -> template.add("tags", tags.toString()));

        Optional.ofNullable(traceUpdate.metadata())
                .ifPresent(metadata -> template.add("metadata", metadata.toString()));

        Optional.ofNullable(traceUpdate.endTime())
                .ifPresent(endTime -> template.add("end_time", endTime.toString()));

        Optional.ofNullable(traceUpdate.errorInfo())
                .ifPresent(errorInfo -> template.add("error_info", JsonUtils.readTree(errorInfo).toString()));

        if (StringUtils.isNotBlank(traceUpdate.threadId())) {
            template.add("thread_id", traceUpdate.threadId());
        }

        Optional.ofNullable(traceUpdate.ttft())
                .ifPresent(ttft -> template.add("ttft", ttft));

        Optional.ofNullable(traceUpdate.source())
                .ifPresent(source -> template.add("source", source.getValue()));

        Optional.ofNullable(traceUpdate.environment())
                .ifPresent(environment -> template.add("environment", environment));

        return template;
    }

    private Flux<? extends Result> getDetailsById(UUID id, Set<String> workspaceIds, Connection connection) {
        var template = getSTWithLogComment(SELECT_DETAILS_BY_ID, "get_trace_details_by_id", "", "", "");

        var idWeeks = idWeeks(List.of(id));
        idWeeks.ifPresent(_ -> template.add("id_weeks", true));

        var statement = connection.createStatement(template.render())
                .bind("workspace_ids", workspaceIds.toArray(String[]::new))
                .bind("id", id);
        idWeeks.ifPresent(weeks -> statement.bind("id_weeks", weeks));

        Segment segment = startSegment("traces", "Clickhouse", "getDetailsById");

        return Flux.from(statement.execute())
                .doFinally(signalType -> endSegment(segment));
    }

    @Override
    @WithSpan
    public Mono<Void> delete(Set<Pair<UUID, UUID>> projectIdTraceIdPairs, @NonNull Connection connection) {
        Preconditions.checkArgument(CollectionUtils.isNotEmpty(projectIdTraceIdPairs),
                "Argument 'projectIdTraceIdPairs' must not be empty");
        // Checked here rather than where the ids are stringified, so it holds whichever branch deleteBatch takes: the
        // partitioned path would otherwise read a null as "underivable", silently take the unbounded fallback, and
        // only then NPE - reporting a caller's bug as the slow delete this class exists to avoid.
        Preconditions.checkArgument(
                projectIdTraceIdPairs.stream().noneMatch(pair -> pair.getLeft() == null || pair.getRight() == null),
                "Argument 'projectIdTraceIdPairs' must not contain null ids");
        log.info("Deleting traces by (project_id, id) pairs, count '{}'", projectIdTraceIdPairs.size());

        return makeMonoContextAware((userName, workspaceId) -> Flux
                .fromIterable(Lists.partition(List.copyOf(projectIdTraceIdPairs), ANALYTICS_DELETE_BATCH_SIZE))
                .concatMap(batch -> deleteBatch(batch, workspaceId, userName, connection))
                .then());
    }

    /**
     * Deletes one batch: one {@code IN PARTITION} statement per partition its ids resolve to, or a single unbounded
     * statement when they cannot all be derived, or when the target is not partitioned.
     * <p>
     * Sequential on purpose: bounded concurrency was measured and deferred (OPIK-8230).
     */
    private Mono<Void> deleteBatch(List<Pair<UUID, UUID>> batch, String workspaceId, String userName,
            Connection connection) {
        // traceColumnsNonNullable doubles as "the mutation target is weekly-partitioned": the same cutover EXCHANGE
        // drops the Nullable(...) columns and puts the partitioned successor behind the name mutations target, so one
        // flag carries both facts. Deliberately not the wrap flag, which governs routing and is still false in the
        // window between the EXCHANGE and the wrap - reading that one leaves production's deletes unpruned.
        var grouped = traceColumnsNonNullable()
                ? WeeklyPartitions.groupByPartition(batch.stream().map(Pair::getRight).toList())
                : Optional.<Map<Long, Set<UUID>>>empty();

        if (grouped.isEmpty()) {
            return executeDelete(batch, null, workspaceId, userName, connection);
        }

        // id -> its pairs, built once per batch rather than rescanning the whole batch once per partition: an id can
        // map to more than one pair (the same trace id reused across projects, OPIK-7483), so this is a
        // Collectors.groupingBy, not a plain lookup map.
        var pairsById = batch.stream().collect(Collectors.groupingBy(Pair::getRight));

        return Flux.fromIterable(grouped.get().entrySet())
                .concatMap(entry -> {
                    var partitionPairs = entry.getValue().stream()
                            .flatMap(id -> pairsById.get(id).stream())
                            .toList();
                    return executeDelete(partitionPairs, entry.getKey(), workspaceId, userName, connection);
                })
                .then();
    }

    /**
     * Renders and executes one delete statement — unbounded when {@code partition} is null, scoped to it otherwise.
     */
    private Mono<Void> executeDelete(List<Pair<UUID, UUID>> pairs, Long partition,
            String workspaceId, String userName, Connection connection) {
        var template = getSTWithLogComment(DELETE_BY_PROJECT_ID_TRACE_ID_PAIRS, "delete_traces", workspaceId,
                userName, "pairs_size=%s".formatted(pairs.size()));
        selectTracesMutationTable(template);
        if (partition != null) {
            template.add("partition", partition);
        }

        var projectIds = pairs.stream().map(pair -> pair.getLeft().toString()).toArray(String[]::new);
        var traceIds = pairs.stream().map(pair -> pair.getRight().toString()).toArray(String[]::new);

        var statement = connection.createStatement(template.render())
                .bind("workspace_id", workspaceId)
                .bind("project_ids", projectIds)
                .bind("trace_ids", traceIds);

        var segment = startSegment("traces", "Clickhouse", "delete");
        return Mono.from(statement.execute())
                .doFinally(_ -> endSegment(segment))
                .then();
    }

    /**
     * The values for the {@code <id_weeks>} bound, or empty when the ids resolve to no exact set of weeks and the
     * query must run unbounded. See {@link #SELECT_TARGET_PROJECTS_FOR_TRACES} for what the bound is and why.
     * <p>
     * An array, not the {@code List} {@link WeeklyPartitions#weeksOf} returns: the driver renders an array as a
     * ClickHouse array and a {@code Collection} as a tuple, and the bound is an {@code IN} over a set.
     */
    private Optional<Long[]> idWeeks(Collection<UUID> ids) {
        return WeeklyPartitions.weeksOf(ids).map(weeks -> weeks.toArray(Long[]::new));
    }

    /**
     * Get target project IDs from traces for the given trace IDs.
     * This is executed as a separate query to reduce traces table scans in the main query.
     */
    private Mono<List<UUID>> getTargetProjectIdsForTraces(List<UUID> ids) {
        return Mono.deferContextual(ctx -> {
            String workspaceId = ctx.get(RequestContext.WORKSPACE_ID);

            return Mono.from(connectionFactory.create())
                    .flatMap(connection -> {
                        var template = getSTWithLogComment(SELECT_TARGET_PROJECTS_FOR_TRACES,
                                "get_target_project_ids_for_traces", workspaceId, "", ids.size());

                        var idWeeks = idWeeks(ids);
                        idWeeks.ifPresent(_ -> template.add("id_weeks", true));

                        var statement = connection.createStatement(template.render())
                                .bind("ids", ids.toArray(UUID[]::new));

                        idWeeks.ifPresent(weeks -> statement.bind("id_weeks", weeks));

                        return makeMonoContextAware(bindWorkspaceIdToMono(statement));
                    })
                    .flatMapMany(result -> result.map((row, metadata) -> row.get("project_id", UUID.class)))
                    .collectList();
        });
    }

    @Override
    @WithSpan
    public Mono<Trace> findById(@NonNull UUID id, @NonNull Connection connection) {
        return findByIds(List.of(id), connection, true)
                .collectList()
                .flatMap(traces -> Mono.deferContextual(ctx -> Mono.justOrEmpty(
                        firstOrLogFanOut(traces, id, ctx.getOrDefault(RequestContext.WORKSPACE_ID, "unknown")))));
    }

    /**
     * Reduce the rows returned for a single trace id to at most one {@link Trace}. A get-by-id
     * query can fan out to more than one row over its join CTEs (e.g. un-merged/duplicated rows);
     * returning the first row avoids the {@code IndexOutOfBoundsException} ("Source emitted more
     * than one item") that a strict single-item reducer throws, which surfaces as a 500. The empty
     * case is preserved (-> 404). A fan-out is logged so the underlying duplication stays visible.
     */
    @VisibleForTesting
    static Optional<Trace> firstOrLogFanOut(@NonNull List<Trace> traces, UUID id, String workspaceId) {
        if (traces.size() > 1) {
            log.warn("Trace get-by-id resolved to multiple rows; returning the first. workspaceId '{}', traceId '{}'",
                    workspaceId, id);
        }
        return traces.stream().findFirst();
    }

    @Override
    @WithSpan
    public Flux<Trace> findByIds(@NonNull List<UUID> ids, @NonNull Connection connection) {
        return findByIds(ids, connection, false);
    }

    /**
     * Annotation-queue membership is read only by the single-trace lookup behind the details panel.
     * The batch callers of {@link #findByIds(List, Connection)} never read it, and one of them
     * ({@code OnlineScoringSampler.onTracesUpdated}) runs on every trace update that sets an end
     * time, so the two extra subqueries stay off that path (OPIK-5592 review).
     */
    private Flux<Trace> findByIds(List<UUID> ids, Connection connection, boolean includeAnnotationQueues) {
        Preconditions.checkArgument(!ids.isEmpty(), "ids must not be empty");
        log.info("Finding traces by IDs in batch, count '{}'", ids.size());

        return getTargetProjectIdsForTraces(ids)
                .flatMapMany(targetProjectIds -> Mono.deferContextual(ctx -> {
                    String workspaceId = ctx.get(RequestContext.WORKSPACE_ID);

                    var template = getSTWithLogComment(SELECT_BY_IDS, "find_traces_by_ids", workspaceId, "",
                            ids.size());

                    if (CollectionUtils.isNotEmpty(targetProjectIds)) {
                        template.add("has_target_projects", true);
                    }

                    if (includeAnnotationQueues) {
                        template.add("include_annotation_queues", true);
                    }

                    addSpansPartitionedFlag(template);
                    addSpanWeeksBound(template);

                    var idWeeks = idWeeks(ids);
                    idWeeks.ifPresent(_ -> template.add("id_weeks", true));

                    var statement = connection.createStatement(template.render())
                            .bind("ids", ids.toArray(UUID[]::new));

                    if (CollectionUtils.isNotEmpty(targetProjectIds)) {
                        statement.bind("target_project_ids", targetProjectIds.toArray(UUID[]::new));
                    }

                    idWeeks.ifPresent(weeks -> statement.bind("id_weeks", weeks));

                    Segment segment = startSegment("traces", "Clickhouse", "findByIds");

                    return makeMonoContextAware(bindWorkspaceIdToMono(statement))
                            .doFinally(signalType -> endSegment(segment));
                }))
                .flatMap(result -> mapToDto(result, Set.of()));
    }

    @Override
    public Mono<TraceDetails> getTraceDetailsById(@NonNull UUID id, @NonNull Set<String> workspaceIds,
            @NonNull Connection connection) {
        Preconditions.checkArgument(!workspaceIds.isEmpty(), "Argument 'workspaceIds' must not be empty");
        return getDetailsById(id, workspaceIds, connection)
                .flatMap(this::mapToTraceDetails)
                .singleOrEmpty();
    }

    /**
     * Retrieves a value from a database row for a given field.
     * <p>
     * This method handles cases where columns may not exist in the result set.
     * Some queries (e.g., trace list queries with field exclusions) may not
     * include all possible columns to optimize performance. When a column is
     * absent, this method returns null instead of throwing an exception.
     * </p>
     *
     * @param exclude Set of fields to exclude from retrieval (returns null if field is in this set)
     * @param field The trace field to retrieve
     * @param row The database row to read from
     * @param fieldName The database column name
     * @param clazz The expected class type of the value
     * @param <T> The type of the value to retrieve
     * @return The field value, or null if the field is excluded, the column doesn't exist,
     *         or the column value is null
     */
    private <T> T getValue(Set<Trace.TraceField> exclude, Trace.TraceField field, Row row, String fieldName,
            Class<T> clazz) {
        if (exclude.contains(field)) {
            return null;
        }
        // Check if column exists in result set (some queries don't include all columns)
        if (!row.getMetadata().contains(fieldName)) {
            return null;
        }
        return row.get(fieldName, clazz);
    }

    private Publisher<Trace> mapToDto(Result result, Set<Trace.TraceField> exclude) {

        return result.map((row, rowMetadata) -> mapRowToTrace(row, rowMetadata, exclude));
    }

    private Trace mapRowToTrace(Row row, RowMetadata rowMetadata, Set<Trace.TraceField> exclude) {
        @SuppressWarnings("unchecked")
        List<String> providers = (List<String>) getValue(exclude, Trace.TraceField.PROVIDERS, row,
                Trace.TraceField.PROVIDERS.getValue(), List.class);

        JsonNode metadata = getMetadataWithProviders(row, exclude, providers);

        return Trace.builder()
                .id(row.get("id", UUID.class))
                .projectId(row.get("project_id", UUID.class))
                .name(StringUtils.defaultIfBlank(
                        getValue(exclude, Trace.TraceField.NAME, row, "name", String.class), null))
                .startTime(getValue(exclude, Trace.TraceField.START_TIME, row, "start_time", Instant.class))
                .endTime(readEpochSentinel(exclude, Trace.TraceField.END_TIME, row, "end_time"))
                .input(Optional.ofNullable(getValue(exclude, Trace.TraceField.INPUT, row, "input", String.class))
                        .filter(str -> !str.isBlank())
                        .map(value -> TruncationUtils.getJsonNodeOrTruncatedString(rowMetadata, "input_truncated",
                                row,
                                value))
                        .orElse(null))
                .output(Optional.ofNullable(getValue(exclude, Trace.TraceField.OUTPUT, row, "output", String.class))
                        .filter(str -> !str.isBlank())
                        .map(value -> TruncationUtils.getJsonNodeOrTruncatedString(rowMetadata, "output_truncated",
                                row,
                                value))
                        .orElse(null))
                .metadata(metadata)
                .tags(Optional.ofNullable(getValue(exclude, Trace.TraceField.TAGS, row, "tags", String[].class))
                        .map(tags -> Arrays.stream(tags).collect(toSet()))
                        .filter(set -> !set.isEmpty())
                        .orElse(null))
                .comments(Optional
                        .ofNullable(getValue(exclude, Trace.TraceField.COMMENTS, row, "comments", List[].class))
                        .map(CommentResultMapper::getComments)
                        .filter(not(List::isEmpty))
                        .orElse(null))
                .feedbackScores(Optional
                        .ofNullable(getValue(exclude, Trace.TraceField.FEEDBACK_SCORES, row, "feedback_scores_list",
                                List.class))
                        .filter(not(List::isEmpty))
                        .map(FeedbackScoreMapper::mapFeedbackScores)
                        .filter(not(List::isEmpty))
                        .orElse(null))
                .spanFeedbackScores(Optional
                        .ofNullable(getValue(exclude, Trace.TraceField.SPAN_FEEDBACK_SCORES, row,
                                "span_feedback_scores_list",
                                List.class))
                        .filter(not(List::isEmpty))
                        .map(FeedbackScoreMapper::mapFeedbackScores)
                        .filter(not(List::isEmpty))
                        .orElse(null))
                .guardrailsValidations(Optional
                        .ofNullable(getValue(exclude, Trace.TraceField.GUARDRAILS_VALIDATIONS, row,
                                "guardrails_validations", List.class))
                        .map(this::mapGuardrails)
                        .filter(not(List::isEmpty))
                        .orElse(null))
                .spanCount(Optional
                        .ofNullable(
                                getValue(exclude, Trace.TraceField.SPAN_COUNT, row, "span_count", Integer.class))
                        .orElse(0))
                .llmSpanCount(Optional
                        .ofNullable(getValue(exclude, Trace.TraceField.LLM_SPAN_COUNT, row, "llm_span_count",
                                Integer.class))
                        .orElse(0))
                .hasToolSpans(Optional
                        .ofNullable(getValue(exclude, Trace.TraceField.HAS_TOOL_SPANS, row, "has_tool_spans",
                                Boolean.class))
                        .orElse(false))
                .providers(providers)
                .usage(getValue(exclude, Trace.TraceField.USAGE, row, "usage", Map.class))
                .totalEstimatedCost(Optional
                        .ofNullable(getValue(exclude, Trace.TraceField.TOTAL_ESTIMATED_COST, row,
                                "total_estimated_cost", BigDecimal.class))
                        .filter(value -> value.compareTo(BigDecimal.ZERO) > 0)
                        .orElse(null))
                .errorInfo(Optional
                        .ofNullable(getValue(exclude, Trace.TraceField.ERROR_INFO, row, "error_info", String.class))
                        .filter(str -> !str.isBlank())
                        .map(errorInfo -> JsonUtils.readValue(errorInfo, ERROR_INFO_TYPE))
                        .orElse(null))
                .createdAt(getValue(exclude, Trace.TraceField.CREATED_AT, row, "created_at", Instant.class))
                .lastUpdatedAt(row.get("last_updated_at", Instant.class))
                .createdBy(getValue(exclude, Trace.TraceField.CREATED_BY, row, "created_by", String.class))
                .lastUpdatedBy(
                        getValue(exclude, Trace.TraceField.LAST_UPDATED_BY, row, "last_updated_by", String.class))
                .duration(readNanSentinel(exclude, Trace.TraceField.DURATION, row, "duration"))
                .ttft(readNanSentinel(exclude, Trace.TraceField.TTFT, row, "ttft"))
                .threadId(StringUtils.defaultIfBlank(
                        getValue(exclude, Trace.TraceField.THREAD_ID, row, "thread_id", String.class), null))
                .visibilityMode(Optional.ofNullable(
                        getValue(exclude, Trace.TraceField.VISIBILITY_MODE, row, "visibility_mode", String.class))
                        .flatMap(VisibilityMode::fromString)
                        .orElse(null))
                .source(Optional.ofNullable(
                        getValue(exclude, Trace.TraceField.SOURCE, row, "source", String.class))
                        .flatMap(Source::fromString)
                        .orElse(null))
                .environment(getValue(exclude, Trace.TraceField.ENVIRONMENT, row, "environment", String.class))
                .experiment(mapExperiment(exclude, row))
                .annotationQueues(Optional
                        .ofNullable(getValue(exclude, Trace.TraceField.ANNOTATION_QUEUES, row, "annotation_queues",
                                List[].class))
                        .map(AnnotationQueueReferenceMapper::map)
                        .filter(not(List::isEmpty))
                        .orElse(null))
                .build();
    }

    /**
     * Reads a {@code DateTime64} column, translating the epoch sentinel to {@code null} only once the columns are
     * non-nullable. While still {@code Nullable}, the value is returned as-is: {@code null} stays {@code null} and a
     * (legitimate) epoch timestamp is preserved — the column distinguishes the two, so translating unconditionally
     * would corrupt a client-supplied {@code 1970-01-01} value. Symmetric with the flag-gated write binding.
     */
    private Instant readEpochSentinel(Set<Trace.TraceField> exclude, Trace.TraceField field, Row row,
            String fieldName) {
        var value = getValue(exclude, field, row, fieldName, Instant.class);
        return traceColumnsNonNullable() ? epochToNull(value) : value;
    }

    /**
     * Reads a {@code Float64} column and maps the {@code NaN} sentinel to {@code null}. No flag is needed (unlike
     * {@code end_time}): neither {@code duration} (materialized, never {@code NaN} today) nor {@code ttft} (cannot
     * arrive as {@code NaN} via JSON) is ever {@code NaN} while the column is still {@code Nullable}, so the
     * translation is always a no-op today and correct once the column is non-nullable.
     */
    private Double readNanSentinel(Set<Trace.TraceField> exclude, Trace.TraceField field, Row row, String fieldName) {
        return nanToNull(getValue(exclude, field, row, fieldName, Double.class));
    }

    private List<GuardrailsValidation> mapGuardrails(List<List<Object>> guardrails) {
        return GuardrailsMapper.INSTANCE.mapToValidations(Optional.ofNullable(guardrails)
                .orElse(List.of())
                .stream()
                .map(guardrail -> Guardrail.builder()
                        .entityId(UUID.fromString((String) guardrail.get(0)))
                        .secondaryId(UUID.fromString((String) guardrail.get(1)))
                        .projectId(UUID.fromString((String) guardrail.get(2)))
                        .name(GuardrailType.fromString((String) guardrail.get(3)))
                        .result(GuardrailResult.fromString((String) guardrail.get(4)))
                        .config(JsonNodeFactory.instance.objectNode())
                        .details(JsonNodeFactory.instance.objectNode())
                        .build())
                .toList());
    }

    private ExperimentItemReference mapExperiment(Set<Trace.TraceField> exclude, Row row) {
        String experimentIdStr = getValue(exclude, Trace.TraceField.EXPERIMENT, row, "experiment_id", String.class);
        String experimentDatasetIdStr = getValue(exclude, Trace.TraceField.EXPERIMENT, row, "experiment_dataset_id",
                String.class);
        String experimentDatasetItemIdStr = getValue(exclude, Trace.TraceField.EXPERIMENT, row,
                "experiment_dataset_item_id", String.class);

        // Only check key fields - experimentName is editable and its absence doesn't indicate missing data
        if (StringUtils.isBlank(experimentIdStr) || StringUtils.isBlank(experimentDatasetIdStr)
                || StringUtils.isBlank(experimentDatasetItemIdStr)
                || CLICKHOUSE_FIXED_STRING_UUID_FIELD_NULL_VALUE.equals(experimentIdStr)
                || CLICKHOUSE_FIXED_STRING_UUID_FIELD_NULL_VALUE.equals(experimentDatasetIdStr)
                || CLICKHOUSE_FIXED_STRING_UUID_FIELD_NULL_VALUE.equals(experimentDatasetItemIdStr)) {
            return null;
        }

        UUID experimentId = UUID.fromString(experimentIdStr);
        UUID experimentDatasetId = UUID.fromString(experimentDatasetIdStr);
        UUID experimentDatasetItemId = UUID.fromString(experimentDatasetItemIdStr);
        String experimentName = getValue(exclude, Trace.TraceField.EXPERIMENT, row, "experiment_name", String.class);

        return ExperimentItemReference.builder()
                .id(experimentId)
                .name(experimentName)
                .datasetId(experimentDatasetId)
                .datasetItemId(experimentDatasetItemId)
                .build();
    }

    private Publisher<TraceDetails> mapToTraceDetails(Result result) {
        return result.map((row, rowMetadata) -> TraceDetails.builder()
                .projectId(row.get("project_id", String.class))
                .workspaceId(row.get("workspace_id", String.class))
                .build());
    }

    @Override
    @WithSpan
    public Mono<TracePage> find(
            int size, int page, @NonNull TraceSearchCriteria traceSearchCriteria, @NonNull Connection connection) {
        var count = countTotal(traceSearchCriteria, connection)
                .flatMap(result -> Mono.from(result.map((row, rowMetadata) -> row.get("count", Long.class))));
        // With only filters that both queries apply alike, a first page that isn't full holds every trace, so its ids
        // give the total, once each: a trace in several experiments has several rows. The page picks its ids before it
        // reads their rows: a trace deleted in between, or not yet on the replica that serves them, shortens it.
        var pageFirst = page == 1 && traceSearchCriteria.topicScope() == null
                && traceSearchCriteria.annotationQueueId() == null
                && ListUtils.emptyIfNull(traceSearchCriteria.filters()).stream().allMatch(filter -> FilterQueryBuilder
                        .toAnalyticsDbFilters(List.of(filter), FilterStrategy.TRACE).isPresent());
        var pageAndTotal = pageFirst
                ? findPage(size, page, traceSearchCriteria, List.of(), connection)
                        .zipWhen(traces -> traces.size() < size
                                ? Mono.just(traces.stream().map(Trace::id).distinct().count())
                                : count)
                : count.flatMap(total -> findPage(size, page, traceSearchCriteria,
                        TopicPageWindows.lowerBounds(traceSearchCriteria, size, page, total, Instant.now()), connection)
                        .zipWith(Mono.just(total)));
        return pageAndTotal
                .map(result -> new TracePage(page, result.getT1().size(), result.getT2(), result.getT1(),
                        sortingFactory.getSortableFields()))
                .onErrorResume(e -> ErrorUtils.handleMalformedJsonPath(e,
                        TracePage.empty(page, sortingFactory.getSortableFields())));
    }

    /**
     * The page, read in the spans of {@link TopicPageWindows} newest first: the first span read that fills the page is
     * the page, else the whole range is read. The reads run one after another on the connection.
     */
    private Mono<List<Trace>> findPage(int size, int page, TraceSearchCriteria criteria, List<Instant> lowerBounds,
            Connection connection) {
        var whole = getTracesByProjectId(size, page, criteria, connection)
                .flatMapMany(result -> mapToDto(result, criteria.exclude()))
                .collectList();
        return Flux.fromIterable(lowerBounds)
                .concatMap(lower -> getTracesByProjectId(size, page,
                        criteria.toBuilder().uuidFromTime(instantToUUIDMapper.toLowerBound(lower)).build(), connection)
                        .flatMapMany(result -> mapToDto(result, criteria.exclude()))
                        .collectList())
                .filter(traces -> traces.size() == size)
                .next()
                .switchIfEmpty(Mono.defer(() -> whole));
    }

    @Override
    @WithSpan
    public Mono<Boolean> existsByProjectId(@NonNull TraceSearchCriteria traceSearchCriteria, boolean threadScoped,
            @NonNull Connection connection) {
        if (threadScoped) {
            return existsByProjectId(traceSearchCriteria, true, false, connection);
        }
        // Recent weeks first; the unbounded probe only for a project with no trace in them.
        return existsByProjectId(traceSearchCriteria, false, true, connection)
                .filter(Boolean::booleanValue)
                .switchIfEmpty(Mono.defer(() -> existsByProjectId(traceSearchCriteria, false, false, connection)));
    }

    private Mono<Boolean> existsByProjectId(TraceSearchCriteria traceSearchCriteria, boolean threadScoped,
            boolean recentWeeksOnly, Connection connection) {
        return makeMonoContextAware((userName, workspaceId) -> {
            var source = traceSearchCriteria.source();
            var queryName = threadScoped
                    ? "exists_threads_by_project_id"
                    : recentWeeksOnly ? "exists_traces_by_project_id" : "exists_traces_by_project_id_all_weeks";
            var details = source == null
                    ? "project_id=%s".formatted(traceSearchCriteria.projectId())
                    : "project_id=%s, source=%s".formatted(traceSearchCriteria.projectId(), source);
            var template = getSTWithLogComment(threadScoped ? THREADS_EXISTS_BY_PROJECT_ID : EXISTS_BY_PROJECT_ID,
                    queryName, workspaceId, userName, details);
            if (recentWeeksOnly) {
                template.add("recent_weeks", true);
            }

            var sourceLegacy = source == null
                    ? Optional.<String>empty()
                    : Source.legacyFallbackDbValue(source.getValue());
            if (source != null) {
                template.add("source", true);
                if (sourceLegacy.isPresent()) {
                    template.add("source_legacy", true);
                }
            }

            var statement = connection.createStatement(template.render())
                    .bind("project_id", traceSearchCriteria.projectId())
                    .bind("workspace_id", workspaceId);

            if (source != null) {
                statement.bind("source", source.getValue());
                sourceLegacy.ifPresent(legacy -> statement.bind("source_legacy", legacy));
            }
            if (recentWeeksOnly) {
                var previousMonday = WeeklyPartitions.previousMonday();
                statement.bind("recent_from_id", instantToUUIDMapper.toLowerBound(previousMonday).toString());
                statement.bind("recent_weeks", WeeklyPartitions.recentWeeks(previousMonday).toArray(Long[]::new));
            }

            Segment segment = startSegment("traces", "Clickhouse", threadScoped
                    ? "existsThreadsByProjectId"
                    : recentWeeksOnly ? "existsByProjectId" : "existsByProjectIdAllWeeks");

            return Mono.from(statement.execute())
                    .doFinally(signalType -> endSegment(segment));
        })
                .flatMap(result -> Mono.from(result.map((row, metadata) -> true)))
                .defaultIfEmpty(false);
    }

    @Override
    @WithSpan
    public Mono<Void> partialInsert(
            @NonNull UUID projectId,
            @NonNull TraceUpdate traceUpdate,
            @NonNull UUID traceId,
            @NonNull Connection connection) {

        return makeMonoContextAware((userName, workspaceId) -> {
            var template = buildUpdateTemplate(traceUpdate, INSERT_UPDATE, "partial_insert_trace", workspaceId,
                    userName);

            var idWeeks = idWeeks(List.of(traceId));
            idWeeks.ifPresent(_ -> template.add("id_weeks", true));

            var statement = connection.createStatement(template.render());

            statement.bind("id", traceId);
            statement.bind("project_id", projectId);
            idWeeks.ifPresent(weeks -> statement.bind("id_weeks", weeks));

            bindUserNameAndWorkspace(statement, userName, workspaceId);
            bindUpdateParams(traceUpdate, statement);

            // INSERT_UPDATE builds the full new_trace row, so end_time/ttft are referenced unconditionally and must
            // always be bound (sentinel or null for an absent value) — unlike the conditional UPDATE keep-column path.
            bindEpochSentinel(statement, "end_time", traceUpdate.endTime());
            bindNanSentinel(statement, "ttft", traceUpdate.ttft());

            // 'unknown' is also what the merge treats as "no source supplied".
            statement.bind("source", traceUpdate.source() == null
                    ? Source.UNKNOWN_VALUE
                    : traceUpdate.source().getValue());

            Segment segment = startSegment("traces", "Clickhouse", "insert_partial");

            return Mono.from(statement.execute())
                    .doFinally(signalType -> endSegment(segment))
                    .then();
        });
    }

    private boolean hasSpanStatistics(String sortFields) {
        if (sortFields == null) {
            return false;
        }
        return sortFields.contains("usage")
                || sortFields.contains("span_count")
                || sortFields.contains("llm_span_count")
                || sortFields.contains("total_estimated_cost");
    }

    /**
     * Determines whether to activate the trace_id_prefilter CTE for narrowing feedback_scores,
     * comments, spans, guardrails, annotations, and experiments scans. Uses template attributes
     * already computed by newTraceThreadFindTemplate to avoid redundant toAnalyticsDbFilters calls.
     *
     * <p>Only activates for filters that narrow beyond what time-range alone provides:
     * uuidFromTime/uuidToTime are excluded because the if/else fallback applies them directly
     * to each CTE; lastReceivedId is excluded because it's a pagination cursor, not a
     * semantic filter.
     *
     * <p>Guardrails filters inject {@code gagg.guardrails_result} into the {@code <filters>}
     * template variable, which references the guardrails_agg CTE alias. Since the prefilter
     * CTE only queries the traces table, these references would fail. Guard against them.
     *
     * <p>Feedback score filters use separate template variables ({@code feedback_scores_filters},
     * {@code span_feedback_scores_filters}) and are NOT injected into {@code <filters>}, so
     * the prefilter CTE is safe to use alongside them. Enabling it dramatically reduces
     * feedback score scan volume when trace-column filters are also present (OPIK-7076).
     */
    private boolean shouldUseTraceIdPrefilter(TraceSearchCriteria criteria, ST template) {
        boolean hasGuardrailsInFilters = template.getAttribute("guardrails_filters") != null;

        boolean hasNarrowingFilters = criteria.searchText() != null
                || template.getAttribute("filters") != null;

        return !hasGuardrailsInFilters && hasNarrowingFilters;
    }

    /**
     * Determines whether the aggregate CTEs (feedback scores, spans, comments, guardrails, experiments) can be
     * keyed on the page ids instead of the full filtered trace id set.
     *
     * <p>Those CTEs are joined to {@code page_wide} only to enrich the returned rows, so whenever neither
     * filtering nor sorting reads them, computing them for every candidate trace is wasted work that grows with
     * project size: the final LEFT JOINs discard everything outside the page. Keying them on the page ids turns
     * whole-project scans (spans, feedback_scores, ...) into page-sized, primary-key-prunable lookups.
     *
     * <p>The page ids are consumed via {@code IN (SELECT arrayJoin((SELECT groupArray(id) FROM page_ids)))}:
     * the inner scalar subquery is evaluated once and cached for the whole query, so the {@code page_ids} CTE is
     * not re-executed at every reference (ClickHouse inlines plain CTE references), and the materialized constant
     * array is usable for primary-key index analysis.
     *
     * <p>Must stay disabled whenever page selection depends on an aggregate: feedback-score filters
     * ({@code traces_deduped} filters on feedback_scores_final/fsc/sfsc), guardrails filters (join on
     * guardrails_agg), trace aggregation filters (spans_agg), or sorting by feedback scores, span statistics, or
     * experiments ({@code page_ids} joins those aggregates). Annotation queue filters and the queue id do not
     * count: they select trace ids straight from annotation_queue_items, independently of any aggregate.
     */
    /**
     * Applies the aggregate-keying decision shared by {@code getTracesByProjectId} and
     * {@code findTraceStream}: page-keyed aggregates when they are enrichment-only, otherwise the narrowing
     * trace id prefilter when filters allow it.
     */
    private void addAggregateKeyingFlags(ST template, TraceSearchCriteria criteria, boolean sortHasFeedbackScores,
            boolean sortHasSpanStatistics, boolean sortHasExperiment) {
        // When the request only keeps the traces of an annotation queue, the prefilter holds just those traces,
        // so keying the aggregates on it is cheap and complete for any sort. That covers sorting by a feedback
        // score, which otherwise skips the prefilter and computes scores for the whole project. Guardrails
        // filters are excluded for the same reason as in shouldUseTraceIdPrefilter: they cannot be evaluated
        // inside the prefilter.
        boolean annotationQueuePrefilter = template.getAttribute("annotation_queue_narrows") != null
                && template.getAttribute("guardrails_filters") == null;
        // Given trace ids key the aggregates on them even with guardrails filters: the prefilter then holds the
        // given traces and leaves the filters, which a guardrails filter makes unusable there, to traces_deduped.
        boolean traceIdsPrefilter = template.getAttribute("trace_ids") != null;
        boolean usePrefilter = traceIdsPrefilter
                || annotationQueuePrefilter
                || (shouldUseTraceIdPrefilter(criteria, template) && !sortHasFeedbackScores);

        if (shouldPageKeyAggregates(template, sortHasFeedbackScores, sortHasSpanStatistics, sortHasExperiment)) {
            template.add("page_keyed_aggregates", true);
        } else if (usePrefilter) {
            template.add("trace_id_prefilter", true);
        }

        addSpanWeeksFlag(template);
    }

    private void addSpanWeeksFlag(ST template) {
        // Unbounded, trace_span_weeks is every week the project has spans in, so the pre-pass costs more than it prunes.
        if (configuration.getDatabaseAnalyticsDataModel().spanColumnsNonNullable()
                && Stream.of("page_keyed_aggregates", "trace_id_prefilter", "uuid_from_time", "uuid_to_time")
                        .anyMatch(name -> template.getAttribute(name) != null)) {
            template.add("trace_span_weeks", true);
            addSpanWeeksBound(template);
        }
    }

    private boolean shouldPageKeyAggregates(ST template, boolean sortHasFeedbackScores,
            boolean sortHasSpanStatistics, boolean sortHasExperiment) {
        boolean aggregatesDrivePageSelection = hasFeedbackScoreFilters(template)
                || template.getAttribute("guardrails_filters") != null
                || template.getAttribute("trace_aggregation_filters") != null
                || sortHasFeedbackScores
                || sortHasSpanStatistics
                || sortHasExperiment;
        return !aggregatesDrivePageSelection;
    }

    private Mono<? extends Result> getTracesByProjectId(
            int size, int page, TraceSearchCriteria traceSearchCriteria, Connection connection) {

        int offset = (page - 1) * size;

        return makeMonoContextAware((userName, workspaceId) -> {
            var logComment = getLogComment("find_traces_by_project_id", workspaceId, userName,
                    "page:" + page + ":size:" + size + ":" + traceSearchCriteria.toString());
            var template = newTraceThreadFindTemplate(
                    SELECT_BY_PROJECT_ID, traceSearchCriteria, TRACE_SEARCH_CLAUSE, traceColumnsNonNullable());
            addTracesPartitionedFlag(template);

            bindTemplateExcludeFieldVariables(traceSearchCriteria, template);

            template.add("offset", offset);
            template.add("log_comment", logComment);

            addSortNeedsWideFlag(template, traceSearchCriteria.sortingFields());

            var orderBySql = sortingQueryBuilder.toOrderBySql(traceSearchCriteria.sortingFields(),
                    traceColumnsNonNullable()
                            ? SORT_FIELD_MAPPING_END_TIME_SENTINEL
                            : TraceSortingFactory.EXPERIMENT_FIELD_MAPPING);
            boolean sortHasFeedbackScores = Optional.ofNullable(orderBySql)
                    .map(sortFields -> sortFields.contains("feedback_scores"))
                    .orElse(false);
            boolean sortHasSpanStatistics = hasSpanStatistics(orderBySql);
            // Structured check on the requested sort fields rather than a substring match on the rendered
            // ORDER BY SQL: this now gates page-keyed aggregates, so it must track the experiment sort exactly
            // even if EXPERIMENT_FIELD_MAPPING changes what SQL the field renders to.
            boolean sortHasExperiment = Optional.ofNullable(traceSearchCriteria.sortingFields())
                    .map(sortingFields -> sortingFields.stream()
                            .anyMatch(sortingField -> SortableFields.EXPERIMENT_ID.equals(sortingField.field())))
                    .orElse(false);

            addAggregateKeyingFlags(template, traceSearchCriteria, sortHasFeedbackScores, sortHasSpanStatistics,
                    sortHasExperiment);

            var finalTemplate = template;
            Optional.ofNullable(orderBySql)
                    .ifPresent(sortFields -> {
                        if (sortHasFeedbackScores) {
                            finalTemplate.add("sort_has_feedback_scores", true);
                        }

                        if (sortHasSpanStatistics) {
                            finalTemplate.add("sort_has_span_statistics", true);
                        }

                        if (sortHasExperiment) {
                            finalTemplate.add("sort_has_experiment", true);
                        }

                        finalTemplate.add("sort_fields", sortFields);
                    });

            var hasDynamicKeys = sortingQueryBuilder.hasDynamicKeys(traceSearchCriteria.sortingFields());

            template = ImageUtils.addTruncateToTemplate(template, traceSearchCriteria.truncate());

            var statement = connection.createStatement(template.render())
                    .bind("project_id", traceSearchCriteria.projectId())
                    .bind("workspace_id", workspaceId)
                    .bind("limit", size)
                    .bind("offset", offset);

            if (hasDynamicKeys) {
                statement = sortingQueryBuilder.bindDynamicKeys(statement, traceSearchCriteria.sortingFields());
            }

            bindTraceThreadSearchCriteria(traceSearchCriteria, statement);

            Segment segment = startSegment("traces", "Clickhouse", "find");

            return Mono.from(statement.execute())
                    .doFinally(signalType -> endSegment(segment));
        });
    }

    private void bindTemplateExcludeFieldVariables(TraceSearchCriteria traceSearchCriteria, ST template) {
        Optional.ofNullable(traceSearchCriteria.exclude())
                .filter(Predicate.not(Set::isEmpty))
                .ifPresent(exclude -> {

                    // We need to keep the columns used for sorting in the select clause so that they are available when applying sorting.
                    Set<String> sortingFields = Optional.ofNullable(traceSearchCriteria.sortingFields())
                            .stream()
                            .flatMap(List::stream)
                            .map(SortingField::field)
                            .collect(toSet());

                    Set<String> fields = exclude.stream()
                            .map(Trace.TraceField::getValue)
                            .filter(field -> !sortingFields.contains(field))
                            .collect(toSet());

                    // check feedback_scores as well because it's a special case:
                    // skip exclusion when sorting or filtering by feedback scores,
                    // since the feedback score CTEs are needed for those operations
                    if (fields.contains(Trace.TraceField.FEEDBACK_SCORES.getValue())
                            && sortingFields.stream().noneMatch(this::isFeedBackScoresField)
                            && !hasFeedbackScoreFilters(template)) {

                        template.add("exclude_feedback_scores", true);
                    }

                    if (!fields.isEmpty()) {
                        template.add("exclude_fields", String.join(", ", fields));
                        template.add("exclude_input", fields.contains(Trace.TraceField.INPUT.getValue()));
                        template.add("exclude_output", fields.contains(Trace.TraceField.OUTPUT.getValue()));
                        template.add("exclude_metadata", fields.contains(Trace.TraceField.METADATA.getValue()));
                        template.add("exclude_comments", fields.contains(Trace.TraceField.COMMENTS.getValue()));

                        template.add("exclude_usage", fields.contains(Trace.TraceField.USAGE.getValue()));
                        template.add("exclude_total_estimated_cost",
                                fields.contains(Trace.TraceField.TOTAL_ESTIMATED_COST.getValue()));
                        template.add("exclude_guardrails_validations",
                                fields.contains(Trace.TraceField.GUARDRAILS_VALIDATIONS.getValue()));
                        template.add("exclude_span_count", fields.contains(Trace.TraceField.SPAN_COUNT.getValue()));
                        template.add("exclude_llm_span_count",
                                fields.contains(Trace.TraceField.LLM_SPAN_COUNT.getValue()));
                        template.add("exclude_has_tool_spans",
                                fields.contains(Trace.TraceField.HAS_TOOL_SPANS.getValue()));
                        template.add("exclude_providers", fields.contains(Trace.TraceField.PROVIDERS.getValue()));
                        template.add("exclude_experiment",
                                fields.contains(Trace.TraceField.EXPERIMENT.getValue()));
                        template.add("exclude_annotation_queues",
                                fields.contains(Trace.TraceField.ANNOTATION_QUEUES.getValue()));
                    }
                });
    }

    private boolean isFeedBackScoresField(String field) {
        return field
                .startsWith(SortableFields.FEEDBACK_SCORES.substring(0, SortableFields.FEEDBACK_SCORES.length() - 1));
    }

    private boolean hasFeedbackScoreFilters(ST template) {
        return template.getAttribute("feedback_scores_filters") != null
                || template.getAttribute("feedback_scores_empty_filters") != null
                || template.getAttribute("span_feedback_scores_filters") != null
                || template.getAttribute("span_feedback_scores_empty_filters") != null;
    }

    private Mono<? extends Result> countTotal(TraceSearchCriteria traceSearchCriteria, Connection connection) {
        return makeMonoContextAware((userName, workspaceId) -> {
            var logComment = getLogComment("count_traces_by_project", workspaceId, userName,
                    traceSearchCriteria.toString());
            var template = newTraceThreadFindTemplate(
                    COUNT_BY_PROJECT_ID, traceSearchCriteria, TRACE_SEARCH_CLAUSE, traceColumnsNonNullable());
            addTracesPartitionedFlag(template);
            addSpanWeeksBound(template);
            template.add("log_comment", logComment);

            // As in addAggregateKeyingFlags: with a queue that only keeps queued traces, the prefilter is the
            // queue's traces, so score and span-score filters read the queue's scores instead of the project's.
            boolean annotationQueuePrefilter = template.getAttribute("annotation_queue_narrows") != null
                    && template.getAttribute("guardrails_filters") == null;
            if (shouldUseTraceIdPrefilter(traceSearchCriteria, template) || annotationQueuePrefilter) {
                template.add("trace_id_prefilter", true);
            }

            var statement = connection.createStatement(template.render())
                    .bind("project_id", traceSearchCriteria.projectId())
                    .bind("workspace_id", workspaceId);

            bindTraceThreadSearchCriteria(traceSearchCriteria, statement);

            Segment segment = startSegment("traces", "Clickhouse", "findCount");

            return Mono.from(statement.execute())
                    .doFinally(signalType -> endSegment(segment));
        });
    }

    @Override
    @WithSpan
    public Mono<List<WorkspaceAndResourceId>> getTraceWorkspace(
            @NonNull Set<UUID> traceIds, @NonNull Connection connection) {

        if (traceIds.isEmpty()) {
            return Mono.just(List.of());
        }

        var template = getSTWithLogComment(SELECT_TRACE_ID_AND_WORKSPACE, "get_trace_workspace", "", "",
                traceIds.size());

        var idWeeks = idWeeks(traceIds);
        idWeeks.ifPresent(_ -> template.add("id_weeks", true));

        var statement = connection.createStatement(template.render())
                .bind("traceIds", traceIds.toArray(UUID[]::new));

        idWeeks.ifPresent(weeks -> statement.bind("id_weeks", weeks));

        return Mono.from(statement.execute())
                .flatMapMany(result -> result.map((row, rowMetadata) -> new WorkspaceAndResourceId(
                        row.get("workspace_id", String.class),
                        row.get("id", UUID.class))))
                .collectList();
    }

    @Override
    @WithSpan
    public Mono<Long> batchInsert(List<Trace> traces) {

        Preconditions.checkArgument(CollectionUtils.isNotEmpty(traces), "traces must not be empty");

        return insertJsonEachRow(traces);
    }

    /**
     * Trace rows streamed as JSONEachRow through the v2 client. Replaced an R2DBC insert that bound 20
     * named parameters per row. See {@link TraceJsonRowMapper} for the per-column notes.
     */
    private Mono<Long> insertJsonEachRow(List<Trace> traces) {
        return makeMonoContextAware((userName, workspaceId) -> {
            // One value for the whole batch, rendered once rather than per row. makeMonoContextAware is
            // deferContextual, so this already runs on subscription and again on a resubscription.
            String nowForBatch = Instant.now().toString();

            return jsonBulkInsert.insert(
                    TRACES_TABLE,
                    getLogComment("batch_insert_traces", workspaceId, userName, traces.size()),
                    traces,
                    trace -> TraceJsonRowMapper.toJsonRow(trace, userName, workspaceId, nowForBatch,
                            traceColumnsNonNullable(),
                            configuration.getResponseFormatting().getTruncationSize()));
        });
    }

    @Override
    @WithSpan
    public Flux<WorkspaceProjectCount> countTracesPerWorkspaceProject() {
        var template = getSTWithLogComment(TRACE_DAILY_COUNT_BY_WORKSPACE_PROJECT, "count_traces_per_workspace", "",
                "", "");

        return asyncTemplate
                .nonTransaction(connection -> Mono.from(connection.createStatement(template.render()).execute()))
                .flatMapMany(result -> result.map((row, _) -> WorkspaceProjectCount.builder()
                        .workspaceId(row.get("workspace_id", String.class))
                        .projectId(row.get("project_id", UUID.class))
                        .count(row.get("trace_count", Long.class))
                        .build()));
    }

    @Override
    @WithSpan
    public Flux<WorkspaceProjectUserCount> getTraceBIInformationPerProject() {
        var template = getSTWithLogComment(TRACE_DAILY_BI_INFORMATION_BY_PROJECT, "get_trace_bi_information", "", "",
                "");

        return asyncTemplate
                .nonTransaction(connection -> Mono.from(connection.createStatement(template.render()).execute()))
                .flatMapMany(result -> result.map((row, _) -> WorkspaceProjectUserCount.builder()
                        .workspaceId(row.get("workspace_id", String.class))
                        .projectId(row.get("project_id", UUID.class))
                        .user(row.get("user", String.class))
                        .count(row.get("trace_count", Long.class))
                        .build()));
    }

    @Override
    public Mono<ProjectStats> getStats(@NonNull TraceSearchCriteria criteria) {
        // Each branch runs on its own connection from the pool — R2DBC connections do not
        // tolerate two concurrent statements on the same connection. The legacy-scores flag is
        // looked up once (sync JDBI) and threaded through both branches so they can skip the
        // legacy feedback_scores table UNION when no data exists there.
        return makeMonoContextAware((userName, workspaceId) -> workspacesService.hasLegacyScores(workspaceId)
                .flatMap(hasLegacyScores -> {

                    Mono<ProjectStats> tracesSpansMono = asyncTemplate.nonTransaction(connection -> {
                        var logComment = getLogComment("get_trace_stats_traces_spans", workspaceId, userName, "");
                        var template = newTraceThreadFindTemplate(
                                SELECT_TRACES_SPANS_STATS, criteria, TRACE_SEARCH_CLAUSE, traceColumnsNonNullable());
                        addTracesPartitionedFlag(template);
                        template.add("log_comment", logComment);
                        template.add("has_legacy_scores", hasLegacyScores);
                        addSpansPartitionedFlag(template);
                        addSpanWeeksBound(template);

                        var statement = connection.createStatement(template.render())
                                .bind("project_ids", List.of(criteria.projectId()))
                                .bind("workspace_id", workspaceId);
                        bindTraceThreadSearchCriteria(criteria, statement);

                        Segment segment = startSegment("traces", "Clickhouse", "stats_traces_spans");
                        return Flux.from(statement.execute())
                                .doFinally(signalType -> endSegment(segment))
                                .flatMap(result -> result.map(
                                        (row, rowMetadata) -> StatsMapper.mapProjectStats(row, "trace_count")))
                                .singleOrEmpty();
                    });

                    Mono<ProjectStats> feedbackMono = asyncTemplate.nonTransaction(connection -> {
                        var statement = buildFeedbackStatementForCriteria(connection, criteria, workspaceId,
                                userName, hasLegacyScores);

                        Segment segment = startSegment("traces", "Clickhouse", "stats_feedback");
                        return Flux.from(statement.execute())
                                .doFinally(signalType -> endSegment(segment))
                                .flatMap(result -> result.map((row, rowMetadata) -> mapProjectScoresStats(row)))
                                .singleOrEmpty();
                    });

                    return StatsMerger.zipAndMerge(tracesSpansMono, feedbackMono);
                }))
                .onErrorResume(e -> ErrorUtils.handleMalformedJsonPath(e, ProjectStats.empty()));
    }

    /**
     * Builds SELECT_FEEDBACK_SCORES_STATS for the single-project (criteria-driven) entrypoint.
     * Routes through {@link com.comet.opik.infrastructure.FilterUtils#newTraceThreadFindTemplate}
     * so every filter slot (trace, aggregation, feedback-score, experiment, annotation-queue,
     * guardrails, search) reaches the embedded trace_final CTE. When any filter is populated,
     * sets {@code filters_present} so the template scopes feedback aggregates to filtered traces.
     */
    private Statement buildFeedbackStatementForCriteria(Connection connection, TraceSearchCriteria criteria,
            String workspaceId, String userName, boolean hasLegacyScores) {
        var logComment = getLogComment("get_trace_stats_feedback_scores", workspaceId, userName, "");
        var template = newTraceThreadFindTemplate(
                SELECT_FEEDBACK_SCORES_STATS, criteria, TRACE_SEARCH_CLAUSE, traceColumnsNonNullable());
        template.add("log_comment", logComment);
        if (hasAnyTraceFilter(template)) {
            template.add("filters_present", true);
        }
        template.add("has_legacy_scores", hasLegacyScores);
        addSpansPartitionedFlag(template);
        addSpanWeeksBound(template);
        if (canDedupByArgMax(template)) {
            template.add("dedup_by_argmax", true);
        }

        var statement = connection.createStatement(template.render())
                .bind("project_ids", List.of(criteria.projectId()))
                .bind("workspace_id", workspaceId);
        bindTraceThreadSearchCriteria(criteria, statement);
        return statement;
    }

    /**
     * Builds SELECT_FEEDBACK_SCORES_STATS for the multi-project (projects-list) entrypoint.
     * The projects-list path only carries plain trace filters, so only the {@code filters}
     * slot (FilterStrategy.TRACE) is populated. When that slot is set, marks
     * {@code filters_present} so the template scopes feedback aggregates to filtered traces.
     */
    private Statement buildFeedbackStatementForProjects(Connection connection, List<UUID> projectIds,
            String workspaceId, List<? extends Filter> filters, boolean hasLegacyScores, String uuidFromTime,
            String uuidToTime) {
        var logComment = getLogComment("get_trace_stats_feedback_scores", workspaceId, "", projectIds.size());
        var template = TemplateUtils.newST(SELECT_FEEDBACK_SCORES_STATS).add("log_comment", logComment);
        template.add("has_legacy_scores", hasLegacyScores);
        addSpansPartitionedFlag(template);
        addSpanWeeksBound(template);
        if (uuidFromTime != null) {
            template.add("uuid_from_time", true);
        }
        if (uuidToTime != null) {
            template.add("uuid_to_time", true);
        }
        if (!CollectionUtils.isEmpty(filters)) {
            FilterQueryBuilder.toAnalyticsDbFilters(filters, FilterStrategy.TRACE, traceColumnsNonNullable())
                    .ifPresent(traceFilters -> {
                        template.add("filters", traceFilters);
                        template.add("filters_present", true);
                    });
        }
        if (canDedupByArgMax(template)) {
            template.add("dedup_by_argmax", true);
        }

        var statement = connection.createStatement(template.render())
                .bind("project_ids", projectIds)
                .bind("workspace_id", workspaceId);
        if (uuidFromTime != null) {
            statement.bind("uuid_from_time", uuidFromTime);
        }
        if (uuidToTime != null) {
            statement.bind("uuid_to_time", uuidToTime);
        }
        if (!CollectionUtils.isEmpty(filters)) {
            FilterQueryBuilder.bind(statement, filters, FilterStrategy.TRACE);
        }
        return statement;
    }

    /**
     * Whether {@code SELECT_FEEDBACK_SCORES_STATS}'s {@code trace_final} CTE can dedup with {@code GROUP BY} +
     * {@code argMax} instead of {@code FINAL}. {@code traces} is a {@code ReplacingMergeTree(last_updated_at)}
     * ordered by {@code (workspace_id, project_id, id)}, so grouping on that key and taking a predicate's verdict
     * from the greatest {@code last_updated_at} is what {@code FINAL} + predicate computes.
     *
     * <p>Scoped to this template on purpose. It projects only group keys, so its aggregate state is small and peak
     * memory improves.
     * {@code SELECT_TRACES_SPANS_STATS} projects seven per-version columns and regresses on memory, so it keeps
     * {@code FINAL}. Numbers in OPIK-7636; re-measure before extending this to a wider projection.
     *
     * <p>Two gates:
     *
     * <ul>
     * <li>No filter slot may pull in a {@code LEFT JOIN} — a join multiplies row versions inside a group, and a
     * predicate on a joined alias cannot be evaluated by {@code argMax} over {@code traces} versions.</li>
     * <li>{@code search_text} must be present — without a heavy per-row scan to amortise it, the aggregation state
     * is pure overhead in CPU and memory.</li>
     * </ul>
     *
     * <p>{@code filters} is <em>not</em> vetoed even though {@code TraceField.GUARDRAILS} renders the joined
     * {@code gagg} alias into it: {@code FilterUtils} always sets {@code guardrails_filters} alongside, and that is
     * what vetoes. Keep those two in sync — {@code GUARDRAILS} is the only {@code FilterStrategy.TRACE} field
     * mapping to a joined alias.
     *
     * <p>Dedup-key predicates and the {@code id IN (...)} slots stay in {@code WHERE}; they are the key, or they
     * select whole ids. Value-based predicates ({@code filters}, {@code search_text}) must move into
     * {@code HAVING argMax(...)} — evaluated row-level in {@code WHERE} they drop older versions from the group,
     * making {@code argMax} report the latest <em>surviving</em> version and resurfacing content the current version
     * no longer matches.
     *
     * <p>{@code filters} is <em>also</em> injected as {@code id IN (SELECT id FROM traces WHERE <filters>)}, because
     * a predicate inside {@code HAVING} is invisible to the table's skip indexes and losing that pruning costs far
     * more than this rewrite saves. The subquery needs no dedup: it selects ids where <em>any</em> version matches,
     * a superset of the answer, which the {@code HAVING} then narrows to the latest version. Keep the two in step.
     * Do not swap it for a list of "prunable" columns — selectivity depends on the filter's value, not its column.
     *
     * <p>Equivalence is scoped, not exact: for a unique latest {@code last_updated_at} this returns exactly
     * {@code FINAL}'s row, but for tied versions it returns one of them and not contractually the one {@code FINAL}
     * picks, since {@code argMax}'s tie behaviour is unspecified. Both always return a really-stored row, so it can
     * only shift which version is reported. No tie-breaker helps — {@code ReplacingMergeTree} breaks ties by
     * insertion order, which is not a column.
     *
     * <p>On a future cutover to {@code traces_local_v2}, that table is
     * {@code ReplacingMergeTree(last_updated_at, is_deleted)} and {@code FINAL} also drops soft-deleted rows, so the
     * {@code HAVING} must then require {@code argMax(is_deleted, last_updated_at) = 0} or soft-deleted traces
     * reappear. Not emitted today because the column does not exist on {@code traces}.
     */
    @VisibleForTesting
    static boolean canDedupByArgMax(ST template) {
        return template.getAttribute("search_text") != null
                && template.getAttribute("guardrails_filters") == null
                && template.getAttribute("feedback_scores_empty_filters") == null
                && template.getAttribute("span_feedback_scores_empty_filters") == null
                && template.getAttribute("annotation_queue_filters") == null
                && template.getAttribute("annotation_queue_id") == null;
    }

    private static boolean hasAnyTraceFilter(ST template) {
        return template.getAttribute("filters") != null
                || template.getAttribute("search_text") != null
                || template.getAttribute("annotation_queue_filters") != null
                || template.getAttribute("annotation_queue_id") != null
                || template.getAttribute("feedback_scores_filters") != null
                || template.getAttribute("span_feedback_scores_filters") != null
                || template.getAttribute("trace_aggregation_filters") != null
                || template.getAttribute("experiment_filters") != null
                || template.getAttribute("topic_filters") != null
                || template.getAttribute("topic_no_match") != null
                || template.getAttribute("feedback_scores_empty_filters") != null
                || template.getAttribute("span_feedback_scores_empty_filters") != null
                || template.getAttribute("guardrails_filters") != null;
    }

    @Override
    public Mono<Map<UUID, ProjectStats>> getStatsByProjectIds(@NonNull List<UUID> projectIds,
            @NonNull String workspaceId, List<? extends Filter> filters, Instant fromTime, Instant toTime) {

        if (projectIds.isEmpty()) {
            return Mono.just(Map.of());
        }

        // Each branch runs on its own pooled connection — R2DBC forbids concurrent statements on one
        // connection. The legacy-scores flag is resolved once (sync JDBI) so both branches can skip the
        // legacy feedback_scores UNION when it's empty.
        // Optional window: when the caller opts in (fromTime/toTime, e.g. the Projects table), every metric
        // is scoped to [fromTime, toTime] via uuid_from_time/uuid_to_time on the UUIDv7 id, the upper bound
        // excluding (ingestion-tolerated) future-dated ids. Bounds are independent; omitting both keeps the
        // all-time semantics of the public getProjectStats API. The window is on TRACE time: only the traces
        // scan carries the parallel Date32 week-start predicate, so only it prunes by partition once traces is
        // partitioned; the spans scan is bounded by trace_id (correct — a span id may predate its trace) and
        // will still read all partitions. Span feedback scores follow the trace window via scored_spans.
        String uuidFromTime = Objects.toString(instantToUUIDMapper.toLowerBound(fromTime), null);
        String uuidToTime = Objects.toString(instantToUUIDMapper.toUpperBound(toTime), null);

        return workspacesService.hasLegacyScores(workspaceId)
                .flatMap(hasLegacyScores -> {

                    Mono<Map<UUID, ProjectStats>> tracesSpansMono = asyncTemplate.nonTransaction(connection -> {
                        // Split-A: traces + spans aggregation per project. project_stats=true enables the
                        // recent / past_period error count split for the projects listing.
                        var template = getSTWithLogComment(SELECT_TRACES_SPANS_STATS,
                                "get_trace_stats_traces_spans_by_project_ids", workspaceId, "", projectIds.size());
                        template.add("project_stats", true);
                        template.add("has_legacy_scores", hasLegacyScores);
                        addSpansPartitionedFlag(template);
                        addSpanWeeksBound(template);
                        if (uuidFromTime != null) {
                            template.add("uuid_from_time", true);
                        }
                        if (uuidToTime != null) {
                            template.add("uuid_to_time", true);
                        }
                        if (!CollectionUtils.isEmpty(filters)) {
                            FilterQueryBuilder
                                    .toAnalyticsDbFilters(filters, FilterStrategy.TRACE, traceColumnsNonNullable())
                                    .ifPresent(traceFilters -> template.add("filters", traceFilters));
                        }
                        var statement = connection.createStatement(template.render())
                                .bind("project_ids", projectIds)
                                .bind("workspace_id", workspaceId);
                        if (uuidFromTime != null) {
                            statement.bind("uuid_from_time", uuidFromTime);
                        }
                        if (uuidToTime != null) {
                            statement.bind("uuid_to_time", uuidToTime);
                        }
                        if (!CollectionUtils.isEmpty(filters)) {
                            FilterQueryBuilder.bind(statement, filters, FilterStrategy.TRACE);
                        }

                        return Mono.from(statement.execute())
                                .flatMapMany(result -> result.map((row, rowMetadata) -> Map.entry(
                                        row.get("project_id", UUID.class),
                                        StatsMapper.mapProjectStats(row, "trace_count"))))
                                .collect(toMap(Map.Entry::getKey, Map.Entry::getValue));
                    });

                    Mono<Map<UUID, ProjectStats>> feedbackMono = asyncTemplate.nonTransaction(connection -> {
                        // Split-B: per-project feedback-score aggregates. When the projects-list passes
                        // trace filters we propagate them so the feedback aggregates are scoped to the
                        // same filtered trace set (filters_present path inside the template).
                        var statement = buildFeedbackStatementForProjects(connection, projectIds, workspaceId,
                                filters, hasLegacyScores, uuidFromTime, uuidToTime);

                        return Mono.from(statement.execute())
                                .flatMapMany(result -> result.map(
                                        (row, rowMetadata) -> Map.entry(row.get("project_id", UUID.class),
                                                mapProjectScoresStats(row))))
                                .collect(toMap(Map.Entry::getKey, Map.Entry::getValue));
                    });

                    return Mono.zip(tracesSpansMono, feedbackMono)
                            .map(tuple -> StatsMerger.merge(tuple.getT1(), tuple.getT2()));
                });
    }

    @Override
    public Mono<List<TraceThread>> getMinimalThreadInfoByIds(@NonNull UUID projectId, @NonNull Set<String> threadId) {
        if (threadId.isEmpty()) {
            return Mono.just(List.of());
        }

        return asyncTemplate.nonTransaction(connection -> makeMonoContextAware((userName, workspaceId) -> {
            var template = getSTWithLogComment(SELECT_MINIMAL_THREAD_INFO_BY_IDS, "get_minimal_thread_info_by_ids",
                    workspaceId, userName, threadId.size());

            var statement = connection.createStatement(template.render())
                    .bind("project_id", projectId)
                    .bind("workspace_id", workspaceId)
                    .bind("thread_ids", threadId.toArray(String[]::new));

            return Mono.from(statement.execute())
                    .flatMapMany(this::mapMinimalThreadToDto)
                    .collectList();
        }));

    }

    private Publisher<TraceThread> mapMinimalThreadToDto(Result result) {
        return result.map((row, rowMetadata) -> TraceThread.builder()
                .id(row.get("id", String.class))
                .projectId(row.get("project_id", UUID.class))
                .threadModelId(Optional.ofNullable(row.get("thread_model_id", String.class))
                        .filter(StringUtils::isNotBlank)
                        .map(UUID::fromString)
                        .orElse(null))
                .workspaceId(row.get("workspace_id", String.class))
                .status(TraceThreadStatus.fromValue(row.get("status", String.class)).orElse(TraceThreadStatus.ACTIVE))
                .createdBy(row.get("created_by", String.class))
                .createdAt(row.get("created_at", Instant.class))
                .build());
    }

    @Override
    @WithSpan
    public Mono<Set<UUID>> getProjectsWithTracesInRange(@NonNull Collection<Pair<String, UUID>> workspaceProjectPairs,
            @NonNull Instant from, @NonNull Instant to, @NonNull Connection connection) {

        var template = getSTWithLogComment(SELECT_PROJECTS_WITH_TRACES_IN_RANGE, "projects_with_traces_in_range",
                "", "", workspaceProjectPairs.size());
        // Exact (workspace_id, project_id) tuple match in one query for the whole sweep.
        var workspaceIds = workspaceProjectPairs.stream().map(Pair::getLeft).toArray(String[]::new);
        var projectIds = workspaceProjectPairs.stream().map(pair -> pair.getRight().toString())
                .toArray(String[]::new);

        var statement = connection.createStatement(template.render())
                .bind("workspace_ids", workspaceIds)
                .bind("project_ids", projectIds)
                .bind("from_time", from.toString())
                .bind("to_time", to.toString());

        return Mono.from(statement.execute())
                .flatMapMany(result -> result.map((row, rowMetadata) -> row.get("project_id", UUID.class)))
                .collect(Collectors.toSet());
    }

    @Override
    @WithSpan
    public Mono<Set<UUID>> getProjectsWithMinTracesInRange(
            @NonNull Collection<Pair<String, UUID>> workspaceProjectPairs, @NonNull Instant from, @NonNull Instant to,
            int minTraces, @NonNull Connection connection) {

        var template = getSTWithLogComment(SELECT_PROJECTS_WITH_MIN_TRACES_IN_RANGE,
                "projects_with_min_traces_in_range", "", "", workspaceProjectPairs.size());
        var workspaceIds = workspaceProjectPairs.stream().map(Pair::getLeft).toArray(String[]::new);
        var projectIds = workspaceProjectPairs.stream().map(pair -> pair.getRight().toString())
                .toArray(String[]::new);

        var statement = connection.createStatement(template.render())
                .bind("workspace_ids", workspaceIds)
                .bind("project_ids", projectIds)
                .bind("from_time", from.toString())
                .bind("to_time", to.toString())
                .bind("min_traces", minTraces);

        return Mono.from(statement.execute())
                .flatMapMany(result -> result.map((row, rowMetadata) -> row.get("project_id", UUID.class)))
                .collect(Collectors.toSet());
    }

    @Override
    public Mono<UUID> getProjectIdFromTrace(@NonNull UUID traceId) {

        return asyncTemplate.nonTransaction(connection -> makeMonoContextAware((userName, workspaceId) -> {
            var template = getSTWithLogComment(SELECT_PROJECT_ID_FROM_TRACE, "get_project_id_from_trace", workspaceId,
                    userName, "");

            var idWeeks = idWeeks(List.of(traceId));
            idWeeks.ifPresent(_ -> template.add("id_weeks", true));

            var statement = connection.createStatement(template.render())
                    .bind("id", traceId)
                    .bind("workspace_id", workspaceId);
            idWeeks.ifPresent(weeks -> statement.bind("id_weeks", weeks));

            return Mono.from(statement.execute())
                    .flatMapMany(result -> result.map((row, rowMetadata) -> row.get("project_id", UUID.class)))
                    .singleOrEmpty();
        }));
    }

    @Override
    @WithSpan
    public Mono<Map<UUID, UUID>> getProjectIdsByTraceIds(@NonNull List<UUID> traceIds) {
        Preconditions.checkArgument(CollectionUtils.isNotEmpty(traceIds), "Argument 'traceIds' must not be empty");

        return asyncTemplate.nonTransaction(connection -> makeMonoContextAware((userName, workspaceId) -> {
            var template = getSTWithLogComment(SELECT_PROJECT_IDS_BY_TRACE_IDS, "get_project_ids_by_trace_ids",
                    workspaceId, userName, traceIds.size());

            var idWeeks = idWeeks(traceIds);
            idWeeks.ifPresent(_ -> template.add("id_weeks", true));

            var statement = connection.createStatement(template.render())
                    .bind("trace_ids", traceIds.toArray(UUID[]::new));

            idWeeks.ifPresent(weeks -> statement.bind("id_weeks", weeks));

            return collectTraceIdToProjectId(statement);
        }));
    }

    @Override
    public Mono<Map<UUID, Set<String>>> getThreadIdsByTraceIds(@NonNull Set<UUID> traceIds) {
        if (traceIds.isEmpty()) {
            return Mono.just(Map.of());
        }

        return asyncTemplate.nonTransaction(connection -> makeMonoContextAware((userName, workspaceId) -> {
            var template = getSTWithLogComment(SELECT_THREAD_IDS_BY_TRACE_IDS, "get_thread_ids_by_trace_ids",
                    workspaceId, userName, traceIds.size());

            var idWeeks = idWeeks(traceIds);
            idWeeks.ifPresent(_ -> template.add("id_weeks", true));

            var statement = connection.createStatement(template.render())
                    .bind("trace_ids", traceIds.toArray(UUID[]::new))
                    .bind("workspace_id", workspaceId);

            idWeeks.ifPresent(weeks -> statement.bind("id_weeks", weeks));

            return Flux.from(statement.execute())
                    .flatMap(result -> result.map((row, rowMetadata) -> Map.entry(
                            row.get("project_id", UUID.class), row.get("thread_id", String.class))))
                    .collect(Collectors.groupingBy(Map.Entry::getKey,
                            Collectors.mapping(Map.Entry::getValue, toSet())));
        }));
    }

    private Mono<Map<UUID, UUID>> collectTraceIdToProjectId(Statement statement) {
        return traceIdProjectIdPairs(statement)
                .collect(toMap(Map.Entry::getKey, Map.Entry::getValue));
    }

    private Mono<Map<UUID, Set<UUID>>> collectTraceIdToProjectIds(Statement statement) {
        return traceIdProjectIdPairs(statement)
                .collect(Collectors.groupingBy(Map.Entry::getKey,
                        Collectors.mapping(Map.Entry::getValue, toSet())));
    }

    private Flux<Map.Entry<UUID, UUID>> traceIdProjectIdPairs(Statement statement) {
        return makeMonoContextAware(bindWorkspaceIdToMono(statement))
                .flatMapMany(result -> result.map((row, _) -> Map.entry(row.get("id", UUID.class),
                        row.get("project_id", UUID.class))));
    }

    @Override
    @WithSpan
    public Mono<Map<UUID, Set<UUID>>> getAllProjectIdsByTraceIds(Set<UUID> traceIds) {
        Preconditions.checkArgument(CollectionUtils.isNotEmpty(traceIds), "Argument 'traceIds' must not be empty");
        return asyncTemplate.nonTransaction(connection -> makeMonoContextAware((userName, workspaceId) -> {
            var template = getSTWithLogComment(SELECT_ALL_PROJECT_IDS_BY_TRACE_IDS, "get_all_project_ids_by_trace_ids",
                    workspaceId, userName, "trace_ids_size=%s".formatted(traceIds.size()));
            var statement = connection.createStatement(template.render())
                    .bind("trace_ids", traceIds.toArray(UUID[]::new));
            return collectTraceIdToProjectIds(statement);
        }));
    }

    @Override
    @WithSpan
    public Mono<Set<UUID>> getTraceIdsInProject(@NonNull Set<UUID> traceIds, @NonNull UUID projectId) {
        Preconditions.checkArgument(CollectionUtils.isNotEmpty(traceIds), "Argument 'traceIds' must not be empty");

        return asyncTemplate.nonTransaction(connection -> makeMonoContextAware((userName, workspaceId) -> {
            var template = getSTWithLogComment(SELECT_TRACE_IDS_IN_PROJECT, "get_trace_ids_in_project", workspaceId,
                    userName, "trace_ids_size=%s".formatted(traceIds.size()));

            var idWeeks = idWeeks(traceIds);
            idWeeks.ifPresent(_ -> template.add("id_weeks", true));

            var statement = connection.createStatement(template.render())
                    .bind("trace_ids", traceIds.toArray(UUID[]::new))
                    .bind("project_id", projectId);

            idWeeks.ifPresent(weeks -> statement.bind("id_weeks", weeks));

            return makeMonoContextAware(bindWorkspaceIdToMono(statement))
                    .flatMapMany(result -> result.map((row, _) -> row.get("id", UUID.class)))
                    .collect(Collectors.toSet());
        }));
    }

    @Override
    @WithSpan
    public Mono<Map<UUID, Set<UUID>>> getAllProjectIdsByTraceIdsBounded(Set<UUID> traceIds) {
        Preconditions.checkArgument(CollectionUtils.isNotEmpty(traceIds), "Argument 'traceIds' must not be empty");

        var minId = Collections.min(traceIds);
        var maxId = Collections.max(traceIds);

        return asyncTemplate.nonTransaction(connection -> makeMonoContextAware((userName, workspaceId) -> {
            var template = getSTWithLogComment(SELECT_ALL_PROJECT_IDS_BY_TRACE_IDS_BOUNDED,
                    "get_all_project_ids_by_trace_ids_bounded", workspaceId, userName,
                    "trace_ids_size=%s".formatted(traceIds.size()));

            var statement = connection.createStatement(template.render())
                    .bind("trace_ids", traceIds.toArray(UUID[]::new))
                    .bind("min_id", minId)
                    .bind("max_id", maxId);

            return collectTraceIdToProjectIds(statement);
        }));
    }

    // Resolves trace -> stored start_time, keyed off workspaceId explicitly so it can run from the Cost
    // Intelligence subscriber (no request scope). start_time must come from the trace (not the UUIDv7 timestamp)
    // so a cipx identity update doesn't rewrite it for backfilled/imported traces. Deduped with LIMIT 1 BY id
    // (latest last_updated_at wins) rather than FINAL, so it stays cheap on the ingestion path.
    @Override
    @WithSpan
    public Mono<Map<UUID, Instant>> getStartTimesByTraceIds(@NonNull Set<UUID> traceIds, @NonNull String workspaceId) {
        if (traceIds.isEmpty()) {
            return Mono.just(Map.of());
        }
        log.info("Getting start_times for '{}' trace_ids", traceIds.size());
        return Mono.from(connectionFactory.create())
                .flatMap(connection -> {
                    var template = getSTWithLogComment(SELECT_START_TIMES_BY_TRACE_IDS, "get_start_times_by_trace_ids",
                            workspaceId, "", traceIds.size());

                    var idWeeks = idWeeks(traceIds);
                    idWeeks.ifPresent(_ -> template.add("id_weeks", true));

                    var statement = connection.createStatement(template.render())
                            .bind("ids", traceIds.toArray(UUID[]::new))
                            .bind("workspace_id", workspaceId);

                    idWeeks.ifPresent(weeks -> statement.bind("id_weeks", weeks));

                    return Flux.from(statement.execute())
                            .flatMap(result -> result.map((row, metadata) -> Map.entry(
                                    row.get("id", UUID.class), row.get("start_time", Instant.class))))
                            .collect(toMap(Map.Entry::getKey, Map.Entry::getValue));
                });
    }

    @Override
    @WithSpan
    public Mono<Set<Pair<UUID, UUID>>> getLoggingSourceIds(Set<UUID> projectIds, Set<UUID> traceIds) {
        if (CollectionUtils.isEmpty(projectIds) || CollectionUtils.isEmpty(traceIds)) {
            return Mono.just(Set.of());
        }

        return asyncTemplate.nonTransaction(connection -> makeMonoContextAware((userName, workspaceId) -> {
            var template = getSTWithLogComment(SELECT_LOGGING_SOURCE_IDS, "get_logging_source_ids",
                    workspaceId, userName, "trace_ids_size=%s".formatted(traceIds.size()));

            var idWeeks = idWeeks(traceIds);
            idWeeks.ifPresent(_ -> template.add("id_weeks", true));

            var statement = connection.createStatement(template.render())
                    .bind("workspace_id", workspaceId)
                    .bind("project_ids", projectIds.toArray(UUID[]::new))
                    .bind("ids", traceIds.toArray(UUID[]::new))
                    .bind("sources", Source.loggingSourceDbValues());

            idWeeks.ifPresent(weeks -> statement.bind("id_weeks", weeks));

            return Flux.from(statement.execute())
                    .flatMap(result -> result.map((row, metadata) -> Pair.of(row.get("project_id", UUID.class),
                            row.get("id", UUID.class))))
                    .collect(toSet());
        }));
    }

    @Override
    @WithSpan
    public Mono<Set<UUID>> getTraceIdsByThreadIds(@NonNull UUID projectId, @NonNull List<String> threadIds,
            @NonNull Connection connection) {
        Preconditions.checkArgument(!threadIds.isEmpty(), "threadIds must not be empty");
        log.info("Getting trace IDs by thread IDs, count '{}'", threadIds.size());

        return makeMonoContextAware((userName, workspaceId) -> {
            var template = getSTWithLogComment(SELECT_TRACE_IDS_BY_THREAD_IDS, "get_trace_ids_by_thread_ids",
                    workspaceId, userName, threadIds.size());

            var statement = connection.createStatement(template.render())
                    .bind("project_id", projectId)
                    .bind("workspace_id", workspaceId)
                    .bind("thread_ids", threadIds.toArray(String[]::new));

            Segment segment = startSegment("traces", "Clickhouse", "getTraceIdsByThreadIds");

            return Mono.from(statement.execute())
                    .doFinally(signalType -> endSegment(segment))
                    .flatMapMany(result -> result.map((row, rowMetadata) -> row.get("id", UUID.class)))
                    .collect(toSet());
        });
    }

    @Override
    @WithSpan
    public Flux<UUID> getTraceIdsByProjectId(@NonNull UUID projectId, @Nullable UUID lastId, int limit,
            @NonNull Connection connection) {
        log.debug("Getting trace IDs by project id '{}', after id '{}', limit '{}'", projectId, lastId, limit);

        return makeFluxContextAware((userName, workspaceId) -> {
            var template = getSTWithLogComment(SELECT_TRACE_IDS_BY_PROJECT_ID, "get_trace_ids_by_project_id",
                    workspaceId, userName, "project_id=%s, last_id=%s, limit=%s".formatted(projectId, lastId, limit));
            Optional.ofNullable(lastId).ifPresent(id -> template.add("last_id", id));
            addTracesPartitionedFlag(template);
            addSpanWeeksBound(template);

            var statement = connection.createStatement(template.render())
                    .bind("workspace_id", workspaceId)
                    .bind("project_id", projectId)
                    .bind("limit", limit);
            Optional.ofNullable(lastId).ifPresent(id -> statement.bind("last_id", id));

            Segment segment = startSegment("traces", "Clickhouse", "getTraceIdsByProjectId");

            return Mono.from(statement.execute())
                    .doFinally(signalType -> endSegment(segment))
                    .flatMapMany(result -> result.map((row, rowMetadata) -> row.get("id", UUID.class)));
        });
    }

    @WithSpan
    public Mono<Trace> getPartialById(@NonNull UUID id) {
        log.info("Getting partial trace by id '{}'", id);
        return asyncTemplate.nonTransaction(connection -> makeMonoContextAware((userName, workspaceId) -> {
            var template = getSTWithLogComment(SELECT_PARTIAL_BY_ID, "get_partial_trace_by_id", workspaceId, userName,
                    "");

            var idWeeks = idWeeks(List.of(id));
            idWeeks.ifPresent(_ -> template.add("id_weeks", true));

            var statement = connection.createStatement(template.render())
                    .bind("id", id)
                    .bind("workspace_id", workspaceId);
            idWeeks.ifPresent(weeks -> statement.bind("id_weeks", weeks));
            var segment = startSegment("traces", "Clickhouse", "get_partial_by_id");
            return Mono.from(statement.execute())
                    .doFinally(signalType -> endSegment(segment));
        }))
                .flatMapMany(this::mapToPartialDto)
                .singleOrEmpty();
    }

    private Publisher<Trace> mapToPartialDto(Result result) {
        return result.map((row, rowMetadata) -> Trace.builder()
                .startTime(row.get("start_time", Instant.class))
                .projectId(row.get("project_id", UUID.class))
                .build());
    }

    @Override
    public Flux<Trace> search(int limit, @NonNull TraceSearchCriteria criteria) {
        return streamTraces(limit, criteria)
                .buffer(limit > 100 ? limit / 2 : limit)
                .concatWith(Mono.just(List.of()))
                .flatMap(Flux::fromIterable)
                .onErrorResume(ErrorUtils::isMalformedJsonPath, e -> Flux.empty());
    }

    @Override
    public Flux<Trace> searchUnbuffered(int limit, @NonNull TraceSearchCriteria criteria) {
        return streamTraces(limit, criteria)
                .onErrorResume(ErrorUtils::isMalformedJsonPath, e -> Flux.empty());
    }

    private Flux<Trace> streamTraces(int limit, TraceSearchCriteria criteria) {
        return asyncTemplate.stream(connection -> findTraceStream(limit, criteria, connection))
                .flatMap(result -> mapToDto(result, Set.of()));
    }

    @Override
    public Mono<Long> countTraces(Set<UUID> projectIds) {

        if (CollectionUtils.isEmpty(projectIds)) {
            return Mono.just(0L);
        }

        return asyncTemplate.nonTransaction(connection -> makeMonoContextAware((userName, workspaceId) -> {
            var template = getSTWithLogComment(SELECT_COUNT_TRACES_BY_PROJECT_IDS, "count_traces_by_project_ids",
                    workspaceId, userName, projectIds.size());

            var statement = connection.createStatement(template.render())
                    .bind("project_ids", projectIds)
                    .bind("workspace_id", workspaceId);

            Segment segment = startSegment("traces", "Clickhouse", "countTraces");

            return Mono.from(statement.execute())
                    .doFinally(signalType -> endSegment(segment))
                    .flatMapMany(result -> result.map((row, rowMetadata) -> row.get("count", Long.class)))
                    .reduce(0L, Long::sum);
        }));
    }

    private Flux<? extends Result> findTraceStream(int limit, @NonNull TraceSearchCriteria criteria,
            Connection connection) {
        // A search narrowed to given traces is automation routing, with up to a whole batch of ids: describe it by
        // the parts routing sets and count the ids rather than listing them. Routing searches on every batch, so it
        // logs at debug.
        boolean routing = CollectionUtils.isNotEmpty(criteria.traceIds());
        var loggedCriteria = routing
                ? "projectId=%s, filters=%s, traceIds=[%d ids]".formatted(
                        criteria.projectId(), criteria.filters(), criteria.traceIds().size())
                : criteria.toString();
        if (routing) {
            log.debug("Searching traces by '{}'", loggedCriteria);
        } else {
            log.info("Searching traces by '{}'", loggedCriteria);
        }

        return makeFluxContextAware((userName, workspaceId) -> {
            var logComment = getLogComment("find_trace_stream", workspaceId, userName,
                    "limit:" + limit + ":" + loggedCriteria);
            var template = newTraceThreadFindTemplate(
                    SELECT_BY_PROJECT_ID, criteria, TRACE_SEARCH_CLAUSE, traceColumnsNonNullable());
            addTracesPartitionedFlag(template);
            template.add("log_comment", logComment);

            bindTemplateExcludeFieldVariables(criteria, template);

            // The given ids' weeks bound the reads keyed on them, see SELECT_TARGET_PROJECTS_FOR_TRACES.
            var idWeeks = CollectionUtils.isEmpty(criteria.traceIds())
                    ? Optional.<Long[]>empty()
                    : idWeeks(criteria.traceIds());
            if (CollectionUtils.isNotEmpty(criteria.traceIds())) {
                template.add("trace_ids", true);
            }
            if (idWeeks.isPresent()) {
                template.add("id_weeks", true);
            }

            // The stream has no custom sorting, so only filters can make aggregates drive page selection.
            addAggregateKeyingFlags(template, criteria, false, false, false);

            addSortNeedsWideFlag(template, criteria.sortingFields());

            template = ImageUtils.addTruncateToTemplate(template, criteria.truncate());

            var statement = connection.createStatement(template.render())
                    .bind("project_id", criteria.projectId())
                    .bind("workspace_id", workspaceId)
                    .bind("limit", limit);

            bindTraceThreadSearchCriteria(criteria, statement);
            if (CollectionUtils.isNotEmpty(criteria.traceIds())) {
                statement.bind("trace_ids", criteria.traceIds().toArray(UUID[]::new));
            }
            idWeeks.ifPresent(weeks -> statement.bind("id_weeks", weeks));

            Segment segment = startSegment("traces", "Clickhouse", "findTraceStream");

            return Flux.from(statement.execute())
                    .doFinally(signalType -> {
                        if (routing) {
                            log.debug("Closing trace search stream");
                        } else {
                            log.info("Closing trace search stream");
                        }
                        endSegment(segment);
                    });
        });
    }

    @Override
    @WithSpan
    public Mono<Void> bulkUpdate(@NonNull Set<UUID> ids, @NonNull TraceUpdate update, boolean mergeTags) {
        Preconditions.checkArgument(!ids.isEmpty(), "ids must not be empty");
        log.info("Bulk updating '{}' traces", ids.size());

        return Mono.from(connectionFactory.create())
                .flatMapMany(connection -> makeFluxContextAware((userName, workspaceId) -> {
                    var template = newBulkUpdateTemplate(update, BULK_UPDATE, mergeTags, workspaceId, userName);

                    var idWeeks = idWeeks(ids);
                    idWeeks.ifPresent(_ -> template.add("id_weeks", true));

                    var query = template.render();

                    var statement = connection.createStatement(query)
                            .bind("ids", ids)
                            .bind("workspace_id", workspaceId)
                            .bind("user_name", userName);

                    idWeeks.ifPresent(weeks -> statement.bind("id_weeks", weeks));

                    bindBulkUpdateParams(update, statement);
                    TruncationUtils.bindTruncationThreshold(statement, "truncation_threshold", configuration);

                    Segment segment = startSegment("traces", "Clickhouse", "bulk_update");

                    return Flux.from(statement.execute())
                            .doFinally(signalType -> endSegment(segment));
                }))
                .then()
                .doOnSuccess(__ -> log.info("Completed bulk update for '{}' traces", ids.size()));
    }

    private ST newBulkUpdateTemplate(TraceUpdate traceUpdate, String sql, boolean mergeTags, String workspaceId,
            String userName) {
        var template = getSTWithLogComment(sql, "bulk_update_traces", workspaceId, userName, "");

        if (StringUtils.isNotBlank(traceUpdate.name())) {
            template.add("name", traceUpdate.name());
        }
        Optional.ofNullable(traceUpdate.input())
                .ifPresent(input -> template.add("input", input.toString()));
        Optional.ofNullable(traceUpdate.output())
                .ifPresent(output -> template.add("output", output.toString()));

        TagOperations.configureTagTemplate(template, traceUpdate, mergeTags);
        Optional.ofNullable(traceUpdate.metadata())
                .ifPresent(metadata -> template.add("metadata", metadata.toString()));
        Optional.ofNullable(traceUpdate.endTime())
                .ifPresent(endTime -> template.add("end_time", endTime.toString()));
        Optional.ofNullable(traceUpdate.errorInfo())
                .ifPresent(errorInfo -> template.add("error_info", JsonUtils.readTree(errorInfo).toString()));
        if (StringUtils.isNotBlank(traceUpdate.threadId())) {
            template.add("thread_id", traceUpdate.threadId());
        }
        Optional.ofNullable(traceUpdate.ttft())
                .ifPresent(ttft -> template.add("ttft", ttft));

        Optional.ofNullable(traceUpdate.environment())
                .ifPresent(environment -> template.add("environment", environment));

        return template;
    }

    private void bindStreamedPayload(TraceUpdate traceUpdate, Statement statement) {
        StreamedPayload.bind(statement, traceUpdate.input(), traceUpdate.output(),
                Objects.toString(traceUpdate.metadata(), null));
    }

    private void bindBulkUpdateParams(TraceUpdate traceUpdate, Statement statement) {
        if (StringUtils.isNotBlank(traceUpdate.name())) {
            statement.bind("name", traceUpdate.name());
        }
        bindStreamedPayload(traceUpdate, statement);

        TagOperations.bindTagParams(statement, traceUpdate);

        Optional.ofNullable(traceUpdate.endTime())
                .ifPresent(endTime -> statement.bind("end_time", endTime.toString()));
        Optional.ofNullable(traceUpdate.errorInfo())
                .ifPresent(errorInfo -> statement.bind("error_info", JsonUtils.readTree(errorInfo).toString()));
        if (StringUtils.isNotBlank(traceUpdate.threadId())) {
            statement.bind("thread_id", traceUpdate.threadId());
        }
        Optional.ofNullable(traceUpdate.ttft())
                .ifPresent(ttft -> statement.bind("ttft", ttft));

        Optional.ofNullable(traceUpdate.environment())
                .ifPresent(environment -> statement.bind("environment", environment));
    }

    private JsonNode getMetadataWithProviders(Row row, Set<Trace.TraceField> exclude, List<String> providers) {
        // Parse base metadata from database
        JsonNode baseMetadata = Optional
                .ofNullable(getValue(exclude, Trace.TraceField.METADATA, row, "metadata", String.class))
                .filter(str -> !str.isBlank())
                .map(JsonUtils::getJsonNodeFromStringWithFallback)
                .orElse(null);

        // Inject providers as first field in metadata
        return JsonUtils.prependField(
                baseMetadata, Trace.TraceField.PROVIDERS.getValue(), providers);
    }

    @Override
    public Mono<Long> deleteForRetention(@NonNull List<String> workspaceIds, @NonNull UUID cutoffId,
            @NonNull UUID lowerBound) {
        Preconditions.checkArgument(
                CollectionUtils.isNotEmpty(workspaceIds), "Argument 'workspaceIds' must not be empty");

        log.info("Retention delete traces: workspaces='{}', cutoffId='{}', lowerBound='{}'",
                workspaceIds.size(), cutoffId, lowerBound);

        var template = getSTWithLogComment(DELETE_FOR_RETENTION, "retention_delete_traces", null, "",
                "workspaces_size=%s, cutoff_id=%s, lower_bound=%s".formatted(workspaceIds.size(), cutoffId,
                        lowerBound));
        selectTracesMutationTable(template);

        return Mono.from(connectionFactory.create())
                .flatMap(connection -> {
                    var statement = connection.createStatement(template.render())
                            .bind("workspace_ids", workspaceIds.toArray(String[]::new))
                            .bind("cutoff_id", cutoffId)
                            .bind("lower_bound", lowerBound);

                    return Mono.from(statement.execute())
                            .flatMap(result -> Mono.from(result.getRowsUpdated()));
                });
    }

    @Override
    public Mono<Long> countForRetention(@NonNull List<String> workspaceIds, @NonNull UUID cutoffId,
            @NonNull UUID lowerBound) {
        if (workspaceIds.isEmpty()) {
            return Mono.just(0L);
        }

        var template = getSTWithLogComment(COUNT_FOR_RETENTION, "retention_count_traces", null, "",
                workspaceIds.size());

        return Mono.from(connectionFactory.create())
                .flatMap(connection -> {
                    var statement = connection.createStatement(template.render())
                            .bind("workspace_ids", workspaceIds.toArray(String[]::new))
                            .bind("cutoff_id", cutoffId)
                            .bind("lower_bound", lowerBound);

                    return Mono.from(statement.execute())
                            .flatMap(result -> Mono.from(result.map((row, meta) -> row.get(0, Long.class))));
                });
    }

    @Override
    public Mono<Long> deleteForRetentionBounded(@NonNull Map<String, UUID> workspaceMinIds,
            @NonNull UUID cutoffId, @NonNull UUID lowerBound) {
        Preconditions.checkArgument(!workspaceMinIds.isEmpty(), "Argument 'workspaceMinIds' must not be empty");

        log.info("Retention delete traces (bounded): workspaces='{}', cutoffId='{}'", workspaceMinIds.size(), cutoffId);

        var entries = List.copyOf(workspaceMinIds.entrySet());

        var template = getSTWithLogComment(DELETE_FOR_RETENTION_BOUNDED, "retention_delete_traces_bounded", null, "",
                "workspaces_size=%s, cutoff_id=%s, min_lower_bound=%s".formatted(workspaceMinIds.size(), cutoffId,
                        lowerBound));
        selectTracesMutationTable(template);
        template.add("items", getQueryItemPlaceHolder(entries.size()));

        return Mono.from(connectionFactory.create())
                .flatMap(connection -> {
                    var statement = connection.createStatement(template.render())
                            .bind("cutoff_id", cutoffId)
                            .bind("workspace_ids_flat", workspaceMinIds.keySet().toArray(String[]::new))
                            .bind("min_lower_bound", lowerBound);

                    for (int i = 0; i < entries.size(); i++) {
                        statement.bind("ws_" + i, entries.get(i).getKey());
                        statement.bind("lb_" + i, entries.get(i).getValue());
                    }

                    return Mono.from(statement.execute())
                            .flatMap(result -> Mono.from(result.getRowsUpdated()));
                });
    }

    @Override
    public Mono<Instant> scoutFirstDayWithData(@NonNull String workspaceId,
            @NonNull UUID rangeStart, @NonNull UUID rangeEnd) {
        log.debug("Scouting first day with data for workspace '{}', range=['{}', '{}')",
                workspaceId, rangeStart, rangeEnd);

        var template = getSTWithLogComment(SCOUT_FIRST_DAY_WITH_DATA,
                "retention_scout_first_day", workspaceId, "", "");

        return Mono.from(connectionFactory.create())
                .flatMap(connection -> {
                    var statement = connection.createStatement(template.render())
                            .bind("workspace_id", workspaceId)
                            .bind("range_start", rangeStart)
                            .bind("range_end", rangeEnd);

                    return Mono.from(statement.execute())
                            .flatMap(result -> Mono.from(result.map((row, metadata) -> {
                                var day = row.get("day", java.time.LocalDate.class);
                                return day.atStartOfDay(java.time.ZoneOffset.UTC).toInstant();
                            })))
                            .defaultIfEmpty(Instant.MAX); // sentinel: no data in range
                });
    }
}
