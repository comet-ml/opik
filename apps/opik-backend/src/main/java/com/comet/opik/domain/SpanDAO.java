package com.comet.opik.domain;

import com.comet.opik.api.InstantToUUIDMapper;
import com.comet.opik.api.ProjectStats;
import com.comet.opik.api.Source;
import com.comet.opik.api.Span;
import com.comet.opik.api.SpanUpdate;
import com.comet.opik.api.UsageByWorkspaceProjectUserResponse.WorkspaceProjectUserCount;
import com.comet.opik.api.sorting.SortableFields;
import com.comet.opik.api.sorting.SortingField;
import com.comet.opik.api.sorting.SpanSortingFactory;
import com.comet.opik.domain.cost.BatchPricer;
import com.comet.opik.domain.cost.CostService;
import com.comet.opik.domain.cost.CostSource;
import com.comet.opik.domain.cost.CostVersion;
import com.comet.opik.domain.cost.PriceLayers;
import com.comet.opik.domain.cost.PriceLookupCaller;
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
import com.comet.opik.utils.ClickHouseDateTimeFormat;
import com.comet.opik.utils.ErrorUtils;
import com.comet.opik.utils.JsonUtils;
import com.comet.opik.utils.Offload;
import com.comet.opik.utils.TruncationUtils;
import com.comet.opik.utils.UsageUtils;
import com.comet.opik.utils.WeeklyPartitions;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.google.common.base.Preconditions;
import com.google.common.collect.Lists;
import io.opentelemetry.instrumentation.annotations.WithSpan;
import io.r2dbc.spi.Connection;
import io.r2dbc.spi.ConnectionFactory;
import io.r2dbc.spi.Result;
import io.r2dbc.spi.Row;
import io.r2dbc.spi.RowMetadata;
import io.r2dbc.spi.Statement;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.collections4.CollectionUtils;
import org.apache.commons.lang3.StringUtils;
import org.reactivestreams.Publisher;
import org.stringtemplate.v4.ST;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.util.function.Tuple2;
import reactor.util.function.Tuples;

import javax.annotation.Nullable;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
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
import static com.comet.opik.api.Span.SpanField;
import static com.comet.opik.api.Span.SpanPage;
import static com.comet.opik.domain.AsyncContextUtils.bindUserNameAndWorkspace;
import static com.comet.opik.domain.AsyncContextUtils.bindWorkspaceIdToMono;
import static com.comet.opik.infrastructure.FilterUtils.ANALYTICS_DELETE_BATCH_SIZE;
import static com.comet.opik.infrastructure.FilterUtils.addSortNeedsWideFlag;
import static com.comet.opik.infrastructure.FilterUtils.getLogComment;
import static com.comet.opik.infrastructure.FilterUtils.getSTWithLogComment;
import static com.comet.opik.infrastructure.instrumentation.InstrumentAsyncUtils.Segment;
import static com.comet.opik.infrastructure.instrumentation.InstrumentAsyncUtils.endSegment;
import static com.comet.opik.infrastructure.instrumentation.InstrumentAsyncUtils.startSegment;
import static com.comet.opik.utils.AsyncUtils.makeFluxContextAware;
import static com.comet.opik.utils.AsyncUtils.makeMonoContextAware;
import static com.comet.opik.utils.SentinelTranslation.emptyUuidToNullableUuid;
import static com.comet.opik.utils.SentinelTranslation.epochToNull;
import static com.comet.opik.utils.SentinelTranslation.nanToNull;
import static com.comet.opik.utils.SentinelTranslation.nullToEpoch;
import static com.comet.opik.utils.SentinelTranslation.nullToNaN;
import static com.comet.opik.utils.template.TemplateUtils.getQueryItemPlaceHolder;
import static java.util.function.Predicate.not;

@Singleton
@RequiredArgsConstructor(onConstructor_ = @Inject)
@Slf4j
public class SpanDAO {

    /**
     * The read/insert-facing span table, and the mutation target while the sharding-readiness wrap is off. Only
     * {@link #selectSpansMutationTable} may use these two constants to name a mutation's table — see its Javadoc
     * and {@code SpanMutationRoutingArchTest}.
     */
    private static final String SPANS_TABLE = "spans";

    private static final Comparator<Span> LATEST_SPAN_ORDER = Comparator.comparing(Span::lastUpdatedAt)
            .thenComparing(Span::projectId);

    /** The {@code MergeTree} shard beneath the {@code Distributed} wrapper, and the mutation target once it is live. */
    private static final String SPANS_LOCAL_TABLE = "spans_local";

    private static final int PRICING_CHUNK_SIZE = 100;

    /** Each metadata key pricing reads, by the column {@link #SELECT_PRICING_INPUTS_BY_IDS} extracts it into. */
    static final Map<String, String> PRICING_METADATA_COLUMNS = Map.of(
            CostService.METADATA_MODEL_KEY, "metadata_model",
            CostService.METADATA_COST_KEY, "metadata_cost");

    private static final String SPAN_SEARCH_CLAUSE = """
            (ilike(id, :search_text)
            OR ilike(trace_id, :search_text)
            OR ilike(name, :search_text)
            OR ilike(type, :search_text)
            OR ilike(input, :search_text)
            OR ilike(output, :search_text)
            OR ilike(metadata, :search_text)
            OR arrayExists(element -> ilike(element, :search_text), tags)
            OR ilike(model, :search_text)
            OR ilike(provider, :search_text))""";

    /**
     * This query handles the insertion of a new span into the database in two cases:
     * 1. When the span does not exist in the database.
     * 2. When the span exists in the database but the provided span has different values for the fields such as end_time, input, output, metadata and tags.
     **/
    // The old_span read carries the <id_weeks> bound, see SELECT_TARGET_PROJECTS_FOR_SPANS.
    // total_estimated_cost_version comes from the row the cost comes from: a 0 cost can carry a version now (a free
    // organization row, a failed price load), so picking the two separately could label a cost with another's version.
    // When both costs are 0 the cost is the same either way, so the version that says how it was priced wins, unless
    // the client sent the 0: its blank version is what marks a cost the client set, and it's blank like an unpriced 0,
    // so only cost_from_client tells the two apart.
    private static final String INSERT = """
            INSERT INTO spans (
                id,
                project_id,
                workspace_id,
                trace_id,
                parent_span_id,
                name,
                type,
                start_time,
                end_time,
                input,
                output,
                metadata,
                model,
                provider,
                total_estimated_cost,
                total_estimated_cost_version,
                tags,
                usage,
                error_info,
                created_at,
                created_by,
                last_updated_by,
                truncation_threshold,
                input_slim,
                output_slim,
                ttft,
                source,
                environment
            )
            SELECT
                new_span.id as id,
                multiIf(
                    LENGTH(CAST(old_span.project_id AS Nullable(String))) > 0 AND notEquals(old_span.project_id, new_span.project_id), leftPad('', 40, '*'),
                    LENGTH(CAST(old_span.project_id AS Nullable(String))) > 0, old_span.project_id,
                    new_span.project_id
                ) as project_id,
                new_span.workspace_id as workspace_id,
                multiIf(
                    LENGTH(CAST(old_span.trace_id AS Nullable(String))) > 0 AND notEquals(old_span.trace_id, new_span.trace_id), leftPad('', 40, '*'),
                    LENGTH(CAST(old_span.trace_id AS Nullable(String))) > 0, old_span.trace_id,
                    new_span.trace_id
                ) as trace_id,
                multiIf(
                    LENGTH(CAST(old_span.parent_span_id AS Nullable(String))) > 0 AND notEquals(old_span.parent_span_id, new_span.parent_span_id), CAST(leftPad(new_span.parent_span_id, 40, '*') AS FixedString(19)),
                    LENGTH(CAST(old_span.parent_span_id AS Nullable(String))) > 0, old_span.parent_span_id,
                    new_span.parent_span_id
                ) as parent_span_id,
                multiIf(
                    LENGTH(old_span.name) > 0, old_span.name,
                    new_span.name
                ) as name,
                multiIf(
                    notEquals(old_span.type, 'unknown'), old_span.type,
                    new_span.type
                ) as type,
                multiIf(
                    notEquals(old_span.start_time, toDateTime64('1970-01-01 00:00:00.000', 9)) AND old_span.start_time >= toDateTime64('1970-01-01 00:00:00.000', 9), old_span.start_time,
                    new_span.start_time
                ) as start_time,
                multiIf(
                    notEquals(old_span.end_time, toDateTime64('1970-01-01 00:00:00.000', 9)) AND old_span.end_time >= toDateTime64('1970-01-01 00:00:00.000', 9), old_span.end_time,
                    new_span.end_time
                ) as end_time,
                multiIf(
                    LENGTH(old_span.input) > 0, old_span.input,
                    new_span.input
                ) as input,
                multiIf(
                    LENGTH(old_span.output) > 0, old_span.output,
                    new_span.output
                ) as output,
                multiIf(
                    LENGTH(old_span.metadata) > 0, old_span.metadata,
                    new_span.metadata
                ) as metadata,
                multiIf(
                    LENGTH(old_span.model) > 0, old_span.model,
                    new_span.model
                ) as model,
                multiIf(
                    LENGTH(old_span.provider) > 0, old_span.provider,
                    new_span.provider
                ) as provider,
                multiIf(
                    old_span.total_estimated_cost > 0, old_span.total_estimated_cost,
                    new_span.total_estimated_cost
                ) as total_estimated_cost,
                multiIf(
                    old_span.total_estimated_cost > 0, old_span.total_estimated_cost_version,
                    new_span.total_estimated_cost > 0 OR new_span.cost_from_client, new_span.total_estimated_cost_version,
                    notEmpty(old_span.total_estimated_cost_version), old_span.total_estimated_cost_version,
                    new_span.total_estimated_cost_version
                ) as total_estimated_cost_version,
                multiIf(
                    notEmpty(old_span.tags), old_span.tags,
                    new_span.tags
                ) as tags,
                multiIf(
                    notEmpty(mapKeys(old_span.usage)), old_span.usage,
                    new_span.usage
                ) as usage,
                multiIf(
                    LENGTH(old_span.error_info) > 0, old_span.error_info,
                    new_span.error_info
                ) as error_info,
                multiIf(
                    notEquals(old_span.created_at, toDateTime64('1970-01-01 00:00:00.000', 9)) AND old_span.created_at >= toDateTime64('1970-01-01 00:00:00.000', 9), old_span.created_at,
                    new_span.created_at
                ) as created_at,
                multiIf(
                    LENGTH(old_span.created_by) > 0, old_span.created_by,
                    new_span.created_by
                ) as created_by,
                new_span.last_updated_by as last_updated_by,
                new_span.truncation_threshold as truncation_threshold,
                multiIf(
                    notEmpty(old_span.input) AND notEmpty(old_span.input_slim), old_span.input_slim,
                    new_span.input_slim
                ) as input_slim,
                multiIf(
                    notEmpty(old_span.output) AND notEmpty(old_span.output_slim), old_span.output_slim,
                    new_span.output_slim
                ) as output_slim,
                multiIf(
                    old_span.id != '' AND NOT isNaN(old_span.ttft), old_span.ttft,
                    new_span.ttft
                ) as ttft,
                multiIf(
                    notEquals(old_span.source, 'unknown'), old_span.source,
                    new_span.source
                ) as source,
                multiIf(
                    notEmpty(old_span.environment), old_span.environment,
                    new_span.environment
                ) as environment
            FROM (
                SELECT
                    :id as id,
                    :project_id as project_id,
                    :workspace_id as workspace_id,
                    :trace_id as trace_id,
                    :parent_span_id as parent_span_id,
                    :name as name,
                    :type as type,
                    parseDateTime64BestEffort(:start_time, 9) as start_time,
                    parseDateTime64BestEffort(:end_time, 9) as end_time,
                    payload.input as input,
                    payload.output as output,
                    payload.metadata as metadata,
                    :model as model,
                    :provider as provider,
                    toDecimal128(:total_estimated_cost, 12) as total_estimated_cost,
                    :total_estimated_cost_version as total_estimated_cost_version,
                    <if(cost_from_client)> true <else> false <endif> as cost_from_client,
                    :tags as tags,
                    mapFromArrays(:usage_keys, :usage_values) as usage,
                    :error_info as error_info,
                    now64(9) as created_at,
                    :user_name as created_by,
                    :user_name as last_updated_by,
                    :truncation_threshold as truncation_threshold,
                    payload.input_slim as input_slim,
                    payload.output_slim as output_slim,
                    :ttft as ttft,
                    :source as source,
                    :environment as environment
                FROM input('input String, output String, metadata String, input_slim String, output_slim String') AS payload
            ) as new_span
            LEFT JOIN (
                SELECT
                    *, truncated_input, truncated_output
                FROM spans
                WHERE workspace_id = :workspace_id
                AND id = :id
                <if(id_weeks)>AND toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1))) IN :id_weeks<endif>
                ORDER BY (workspace_id, project_id, trace_id, id) DESC, last_updated_at DESC
                LIMIT 1
            ) as old_span
            ON new_span.id = old_span.id
            SETTINGS log_comment = '<log_comment>'
            FORMAT Values (:input, :output, :metadata, :input_slim, :output_slim)
            """;

    /***
     * Handles the update of a span when the span already exists in the database.
     ***/
    //TODO: refactor to implement proper conflict resolution
    // The spans read carries the <id_weeks> bound, see SELECT_TARGET_PROJECTS_FOR_SPANS.
    private static final String UPDATE = """
            INSERT INTO spans (
            	id,
            	project_id,
            	workspace_id,
            	trace_id,
            	parent_span_id,
            	name,
            	type,
            	start_time,
            	end_time,
            	input,
            	output,
            	metadata,
            	model,
            	provider,
            	total_estimated_cost,
                total_estimated_cost_version,
            	tags,
            	usage,
            	error_info,
            	created_at,
            	created_by,
            	last_updated_by,
            	truncation_threshold,
            	input_slim,
            	output_slim,
            	ttft,
            	source,
            	environment
            )
            SELECT
            	stored_span.id,
            	stored_span.project_id,
            	stored_span.workspace_id,
            	stored_span.trace_id,
            	stored_span.parent_span_id,
                <if(name)> :name <else> stored_span.name <endif> as name,
            	<if(type)> :type <else> stored_span.type <endif> as type,
            	stored_span.start_time,
            	<if(end_time)> parseDateTime64BestEffort(:end_time, 9) <else> stored_span.end_time <endif> as end_time,
            	<if(input)> payload.input <else> stored_span.input <endif> as input,
            	<if(output)> payload.output <else> stored_span.output <endif> as output,
            	<if(metadata)> payload.metadata <else> stored_span.metadata <endif> as metadata,
            	<if(model)> :model <else> stored_span.model <endif> as model,
            	<if(provider)> :provider <else> stored_span.provider <endif> as provider,
            	<if(total_estimated_cost)> toDecimal128(:total_estimated_cost, 12) <else> stored_span.total_estimated_cost <endif> as total_estimated_cost,
            	<if(total_estimated_cost_version)> :total_estimated_cost_version <else> stored_span.total_estimated_cost_version <endif> as total_estimated_cost_version,
            	<if(tags)> :tags <else> stored_span.tags <endif> as tags,
            	<if(usage)> CAST((:usage_keys, :usage_values), 'Map(String, Int64)') <else> stored_span.usage <endif> as usage,
            	<if(error_info)> :error_info <else> stored_span.error_info <endif> as error_info,
            	stored_span.created_at,
            	stored_span.created_by,
                :user_name as last_updated_by,
                :truncation_threshold,
                <if(input)> payload.input_slim <else> stored_span.input_slim <endif> as input_slim,
                <if(output)> payload.output_slim <else> stored_span.output_slim <endif> as output_slim,
                <if(ttft)> :ttft <else> stored_span.ttft <endif> as ttft,
                <if(source)> :source <else> stored_span.source <endif> as source,
                <if(environment)> :environment <else> stored_span.environment <endif> as environment
            FROM input('input String, output String, metadata String, input_slim String, output_slim String') AS payload
            CROSS JOIN (
                SELECT *
                FROM spans
                WHERE id = :id
                AND workspace_id = :workspace_id
                <if(id_weeks)>AND toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1))) IN :id_weeks<endif>
                ORDER BY (workspace_id, project_id, trace_id, id) DESC, last_updated_at DESC
                LIMIT 1
            ) AS stored_span
            SETTINGS log_comment = '<log_comment>'
            FORMAT Values (:input, :output, :metadata, :input_slim, :output_slim)
            """;

    /**
     * This query is used when updates are processed before inserts, and the span does not exist in the database.
     * <p>
     * The query will insert/update a new span with the provided values such as end_time, input, output, metadata, tags etc.
     * In case the values are not provided, the query will use the default values such value are interpreted in other queries as null.
     * <p>
     * This happens because the query is used in a patch endpoint which allows partial updates, so the query will update only the provided fields.
     * The remaining fields will be updated/inserted once the POST arrives with the all mandatory fields to create the trace.
     */
    //TODO: refactor to implement proper conflict resolution
    // The old_span read carries the <id_weeks> bound, see SELECT_TARGET_PROJECTS_FOR_SPANS.
    // The cost and its version are the update's whenever it sets them, even at 0, as UPDATE writes them: a cost the
    // client sent or the organization's rows priced is a real 0, not a missing price. An update that can't price the
    // span sets neither, or only the version that marks it, and keeps the stored cost.
    private static final String PARTIAL_INSERT = """
            INSERT INTO spans (
                id, project_id, workspace_id, trace_id, parent_span_id, name, type,
                start_time, end_time, input, output, metadata, model, provider, total_estimated_cost, total_estimated_cost_version, tags, usage, error_info, created_at,
                created_by, last_updated_by, truncation_threshold, input_slim, output_slim, ttft, source, environment
            )
            SELECT
                new_span.id as id,
                multiIf(
                    LENGTH(CAST(old_span.project_id AS Nullable(String))) > 0 AND notEquals(old_span.project_id, new_span.project_id), leftPad('', 40, '*'),
                    LENGTH(CAST(old_span.project_id AS Nullable(String))) > 0, old_span.project_id,
                    new_span.project_id
                ) as project_id,
                new_span.workspace_id as workspace_id,
                multiIf(
                    LENGTH(CAST(old_span.trace_id AS Nullable(String))) > 0 AND notEquals(old_span.trace_id, new_span.trace_id), leftPad('', 40, '*'),
                    LENGTH(CAST(old_span.trace_id AS Nullable(String))) > 0, old_span.trace_id,
                    new_span.trace_id
                ) as trace_id,
                multiIf(
                    LENGTH(CAST(old_span.parent_span_id AS Nullable(String))) > 0 AND notEquals(old_span.parent_span_id, new_span.parent_span_id), leftPad('', 40, '*'),
                    LENGTH(CAST(old_span.parent_span_id AS Nullable(String))) > 0, old_span.parent_span_id,
                    new_span.parent_span_id
                ) as parent_span_id,
                multiIf(
                    LENGTH(new_span.name) > 0, new_span.name,
                    LENGTH(old_span.name) > 0, old_span.name,
                    new_span.name
                ) as name,
                multiIf(
                    notEquals(new_span.type, 'unknown'), new_span.type,
                    notEquals(old_span.type, 'unknown'), old_span.type,
                    new_span.type
                ) as type,
                multiIf(
                    notEquals(old_span.start_time, toDateTime64('1970-01-01 00:00:00.000', 9)) AND old_span.start_time >= toDateTime64('1970-01-01 00:00:00.000', 9), old_span.start_time,
                    new_span.start_time
                ) as start_time,
                multiIf(
                    notEquals(new_span.end_time, toDateTime64('1970-01-01 00:00:00.000', 9)) AND new_span.end_time >= toDateTime64('1970-01-01 00:00:00.000', 9), new_span.end_time,
                    notEquals(old_span.end_time, toDateTime64('1970-01-01 00:00:00.000', 9)) AND old_span.end_time >= toDateTime64('1970-01-01 00:00:00.000', 9), old_span.end_time,
                    new_span.end_time
                ) as end_time,
                multiIf(
                    LENGTH(new_span.input) > 0, new_span.input,
                    LENGTH(old_span.input) > 0, old_span.input,
                    new_span.input
                ) as input,
                multiIf(
                    LENGTH(new_span.output) > 0, new_span.output,
                    LENGTH(old_span.output) > 0, old_span.output,
                    new_span.output
                ) as output,
                multiIf(
                    LENGTH(new_span.metadata) > 0, new_span.metadata,
                    LENGTH(old_span.metadata) > 0, old_span.metadata,
                    new_span.metadata
                ) as metadata,
                multiIf(
                    LENGTH(new_span.model) > 0, new_span.model,
                    LENGTH(old_span.model) > 0, old_span.model,
                    new_span.model
                ) as model,
                multiIf(
                    LENGTH(new_span.provider) > 0, new_span.provider,
                    LENGTH(old_span.provider) > 0, old_span.provider,
                    new_span.provider
                ) as provider,
                <if(total_estimated_cost)> new_span.total_estimated_cost <else> old_span.total_estimated_cost <endif> as total_estimated_cost,
                <if(total_estimated_cost_version)> new_span.total_estimated_cost_version <else> old_span.total_estimated_cost_version <endif> as total_estimated_cost_version,
                multiIf(
                    notEmpty(new_span.tags), new_span.tags,
                    notEmpty(old_span.tags), old_span.tags,
                    new_span.tags
                ) as tags,
                multiIf(
                    notEmpty(mapKeys(new_span.usage)), new_span.usage,
                    notEmpty(mapKeys(old_span.usage)), old_span.usage,
                    new_span.usage
                ) as usage,
                multiIf(
                    LENGTH(new_span.error_info) > 0, new_span.error_info,
                    LENGTH(old_span.error_info) > 0, old_span.error_info,
                    new_span.error_info
                ) as error_info,
                multiIf(
                    notEquals(old_span.created_at, toDateTime64('1970-01-01 00:00:00.000', 9)) AND old_span.created_at >= toDateTime64('1970-01-01 00:00:00.000', 9), old_span.created_at,
                    new_span.created_at
                ) as created_at,
                multiIf(
                    LENGTH(old_span.created_by) > 0, old_span.created_by,
                    new_span.created_by
                ) as created_by,
                new_span.last_updated_by as last_updated_by,
                new_span.truncation_threshold as truncation_threshold,
                multiIf(
                    notEmpty(new_span.input_slim), new_span.input_slim,
                    notEmpty(old_span.input) AND notEmpty(old_span.input_slim), old_span.input_slim,
                    new_span.input_slim
                ) as input_slim,
                multiIf(
                    notEmpty(new_span.output_slim), new_span.output_slim,
                    notEmpty(old_span.output) AND notEmpty(old_span.output_slim), old_span.output_slim,
                    new_span.output_slim
                ) as output_slim,
                multiIf(
                    NOT isNaN(new_span.ttft), new_span.ttft,
                    old_span.id != '' AND NOT isNaN(old_span.ttft), old_span.ttft,
                    new_span.ttft
                ) as ttft,
                multiIf(
                    notEquals(old_span.source, 'unknown'), old_span.source,
                    new_span.source
                ) as source,
                multiIf(
                    notEmpty(new_span.environment), new_span.environment,
                    old_span.environment
                ) as environment
            FROM (
                SELECT
                    :id as id,
                    :project_id as project_id,
                    :workspace_id as workspace_id,
                    :trace_id as trace_id,
                    :parent_span_id as parent_span_id,
                    <if(name)> :name <else> '' <endif> as name,
                    <if(type)> :type <else> 'unknown' <endif> as type,
                    toDateTime64('1970-01-01 00:00:00.000', 9) as start_time,
                    parseDateTime64BestEffort(:end_time, 9) as end_time,
                    <if(input)> payload.input <else> '' <endif> as input,
                    <if(output)> payload.output <else> '' <endif> as output,
                    <if(metadata)> payload.metadata <else> '' <endif> as metadata,
                    <if(model)> :model <else> '' <endif> as model,
                    <if(provider)> :provider <else> '' <endif> as provider,
                    <if(total_estimated_cost)> toDecimal128(:total_estimated_cost, 12) <else> toDecimal128(0, 12) <endif> as total_estimated_cost,
                    <if(total_estimated_cost_version)> :total_estimated_cost_version <else> '' <endif> as total_estimated_cost_version,
                    <if(tags)> :tags <else> [] <endif> as tags,
                    <if(usage)> CAST((:usage_keys, :usage_values), 'Map(String, Int64)') <else>  mapFromArrays([], []) <endif> as usage,
                    <if(error_info)> :error_info <else> '' <endif> as error_info,
                    now64(9) as created_at,
                    :user_name as created_by,
                    :user_name as last_updated_by,
                    :truncation_threshold as truncation_threshold,
                    <if(input)> payload.input_slim <else> '' <endif> as input_slim,
                    <if(output)> payload.output_slim <else> '' <endif> as output_slim,
                    :ttft as ttft,
                    :source as source,
                    <if(environment)> :environment <else> '' <endif> as environment
                FROM input('input String, output String, metadata String, input_slim String, output_slim String') AS payload
            ) as new_span
            LEFT JOIN (
                SELECT
                    *, truncated_input, truncated_output
                FROM spans
                WHERE id = :id
                AND workspace_id = :workspace_id
                <if(id_weeks)>AND toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1))) IN :id_weeks<endif>
                ORDER BY (workspace_id, project_id, trace_id, id) DESC, last_updated_at DESC
                LIMIT 1
            ) as old_span
            ON new_span.id = old_span.id
            SETTINGS log_comment = '<log_comment>'
            FORMAT Values (:input, :output, :metadata, :input_slim, :output_slim)
            """;

    /**
     * Query to get target project_ids from spans (executed separately to reduce table scans).
     * <p>
     * <b>The {@code <id_weeks>} slot is the week bound the span-id reads carry (OPIK-8361); the others point here.</b>
     * The same bound {@code TraceDAO.SELECT_TARGET_PROJECTS_FOR_TRACES} documents (OPIK-8332), for the same reason:
     * the {@code spans_local_v2} partition key verbatim, since an id predicate alone prunes no weekly partition.
     * Single-id reads use it too, rather than a week-start equality: {@link WeeklyPartitions#weeksOf} also names the
     * wrapped week the legacy 32-bit {@code id_at} files a far-future id under, where an equality on the honest week
     * matches nothing. Absent when the ids cannot be derived exactly (at or past 2300), leaving the read unbounded.
     */
    private static final String SELECT_TARGET_PROJECTS_FOR_SPANS = """
            SELECT DISTINCT project_id
            FROM spans
            WHERE workspace_id = :workspace_id
            AND id IN :ids
            <if(id_weeks)>AND toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1))) IN :id_weeks<endif>
            SETTINGS log_comment = '<log_comment>'
            ;
            """;

    /** The {@code spans} access carries the {@code <id_weeks>} bound — see {@link #SELECT_TARGET_PROJECTS_FOR_SPANS}. */
    private static final String SELECT_BY_IDS = """
            WITH feedback_scores_deduped AS (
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
                       author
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
                           feedback_scores.last_updated_by AS author
                    FROM feedback_scores
                    WHERE entity_type = 'span'
                      AND workspace_id = :workspace_id
                      AND entity_id IN :ids
                      <if(has_target_projects)>AND project_id IN :target_project_ids<endif>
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
                           author
                    FROM authored_feedback_scores
                    WHERE entity_type = 'span'
                      AND workspace_id = :workspace_id
                      AND entity_id IN :ids
                      <if(has_target_projects)>AND project_id IN :target_project_ids<endif>
                )
                ORDER BY last_updated_at DESC
                LIMIT 1 BY workspace_id, project_id, entity_id, name, author
            ), feedback_scores_grouped AS (
                SELECT
                    workspace_id,
                    project_id,
                    entity_id,
                    name,
                    groupArray(tuple(value, reason, category_name, source, author, created_by, last_updated_by, created_at, last_updated_at)) AS entries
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
                            arrayMap(e -> e.5, entries),
                            arrayMap(e -> tuple(e.1, e.2, e.3, e.4, e.9, '', '', '', e.5), entries)
                    ) AS value_by_author,
                    arrayStringConcat(arrayMap(e -> e.6, entries), ', ') AS created_by,
                    arrayStringConcat(arrayMap(e -> e.7, entries), ', ') AS last_updated_by,
                    arrayMin(arrayMap(e -> e.8, entries)) AS created_at,
                    arrayMax(arrayMap(e -> e.9, entries)) AS last_updated_at
                FROM feedback_scores_grouped
            )
            SELECT
                s.*,
                s.project_id as project_id,
                groupArray(tuple(
                    c.comment_id,
                    c.text,
                    c.comment_created_at,
                    c.comment_last_updated_at,
                    c.comment_created_by,
                    c.comment_last_updated_by,
                    c.source_queue_id
                )) AS comments,
                any(fs.feedback_scores) as feedback_scores_list
            FROM (
                SELECT
                    *,
                    duration
                FROM spans
                WHERE id IN :ids
                AND workspace_id = :workspace_id
                <if(has_target_projects)>AND project_id IN :target_project_ids<endif>
                <if(id_weeks)>AND toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1))) IN :id_weeks<endif>
                ORDER BY (workspace_id, project_id, trace_id, id) DESC, last_updated_at DESC
                <if(has_target_projects)>LIMIT 1 BY workspace_id, project_id, id<else>LIMIT 1 BY id<endif>
            ) AS s
            LEFT JOIN (
                SELECT
                    id AS comment_id,
                    text,
                    created_at AS comment_created_at,
                    last_updated_at AS comment_last_updated_at,
                    created_by AS comment_created_by,
                    last_updated_by AS comment_last_updated_by,
                    source_queue_id,
                    entity_id
                FROM comments
                WHERE workspace_id = :workspace_id
                AND entity_id IN :ids
                <if(has_target_projects)>AND project_id IN :target_project_ids<endif>
                ORDER BY (workspace_id, project_id, entity_id, id) DESC, last_updated_at DESC
                <if(has_target_projects)>LIMIT 1 BY workspace_id, project_id, id<else>LIMIT 1 BY id<endif>
            ) AS c ON s.id = c.entity_id
            LEFT JOIN (
                SELECT
                    workspace_id,
                    project_id,
                    entity_id,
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
                    )) AS feedback_scores
                FROM feedback_scores_final
                GROUP BY workspace_id, project_id, entity_id
            ) AS fs ON s.id = fs.entity_id
            GROUP BY
                s.*
            SETTINGS log_comment = '<log_comment>'
            ;
            """;

    /** Carries the {@code <id_weeks>} bound — see {@link #SELECT_TARGET_PROJECTS_FOR_SPANS}. */
    private static final String SELECT_ONLY_SPAN_BY_ID = """
            SELECT
                *,
                duration
            FROM spans
            WHERE id = :id
            AND project_id = :project_id
            AND workspace_id = :workspace_id
            <if(id_weeks)>AND toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1))) IN :id_weeks<endif>
            ORDER BY (workspace_id, project_id, trace_id, id) DESC, last_updated_at DESC
            LIMIT 1
            SETTINGS log_comment = '<log_comment>'
            ;
            """;

    /** Carries the {@code <id_weeks>} bound — see {@link #SELECT_TARGET_PROJECTS_FOR_SPANS}. */
    private static final String SELECT_PARTIAL_BY_ID = """
            SELECT
                start_time
            FROM spans
            WHERE workspace_id = :workspace_id
            AND id = :id
            <if(id_weeks)>AND toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1))) IN :id_weeks<endif>
            ORDER BY (workspace_id, project_id, trace_id, id) DESC, last_updated_at DESC
            LIMIT 1
            SETTINGS log_comment = '<log_comment>'
            ;
            """;

    /**
     * With {@code <span_weeks_bound>}, both {@code spans} accesses are bound to the weeks the {@code span_weeks} index
     * holds for the traces (OPIK-8837). A trace-id predicate prunes no weekly partition, and in nearly every partition
     * a boundary granule straddles the key range and has to be read, so the unbounded read pays for every week. The
     * read has no project, so the {@code span_weeks.trace_id} skip indexes serve the lookup. The other trace-keyed
     * reads carry the same bound and point here; the trace-delete cascade deliberately does not, see
     * {@link #SELECT_SPAN_IDS_BY_TRACE_ID}.
     */
    private static final String SELECT_BY_TRACE_IDS = """
            WITH target_projects AS (
                SELECT DISTINCT project_id
                FROM spans
                WHERE workspace_id = :workspace_id
                AND trace_id IN :trace_ids
                <if(span_weeks_bound)>AND toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1))) IN (SELECT id_week FROM span_weeks WHERE workspace_id = :workspace_id AND trace_id IN :trace_ids)<endif>
            )
            SELECT
                s.*,
                duration
            FROM spans s
            WHERE workspace_id = :workspace_id
            AND project_id IN (SELECT project_id FROM target_projects)
            AND trace_id IN :trace_ids
            <if(span_weeks_bound)>AND toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1))) IN (SELECT id_week FROM span_weeks WHERE workspace_id = :workspace_id AND trace_id IN :trace_ids)<endif>
            ORDER BY (workspace_id, project_id, trace_id, id) DESC, last_updated_at DESC
            LIMIT 1 BY workspace_id, project_id, id
            SETTINGS log_comment = '<log_comment>'
            ;
            """;

    /**
     * Cheap size estimate for all spans across a set of trace ids, used only to route trace-thread online
     * scoring between the inline and agentic-tools paths without materializing spans. Sums the
     * pre-computed {@code *_length} materialized columns, so ClickHouse reads only small numeric columns
     * instead of the (potentially large) {@code input}/{@code output}/{@code metadata} text. The latest
     * version of each span is taken with {@code argMax(..., last_updated_at)} grouped by {@code id} —
     * a hash aggregation that dedups the {@code ReplacingMergeTree} versions without the full-row
     * {@code ORDER BY} + {@code LIMIT 1 BY workspace_id, project_id, id} sort that {@link #SELECT_BY_TRACE_IDS} pays. See OPIK-7454.
     * <p>
     * Both {@code spans} accesses carry the {@code <span_weeks_bound>} — see {@link #SELECT_BY_TRACE_IDS}.
     */
    private static final String SELECT_SPANS_SIZE_BY_TRACE_IDS = """
            WITH target_projects AS (
                SELECT DISTINCT project_id
                FROM spans
                WHERE workspace_id = :workspace_id
                AND trace_id IN :trace_ids
                <if(span_weeks_bound)>AND toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1))) IN (SELECT id_week FROM span_weeks WHERE workspace_id = :workspace_id AND trace_id IN :trace_ids)<endif>
            )
            SELECT sum(span_size) AS size_bytes
            FROM (
                SELECT argMax(input_length + output_length + metadata_length, last_updated_at) AS span_size
                FROM spans
                WHERE workspace_id = :workspace_id
                AND project_id IN (SELECT project_id FROM target_projects)
                AND trace_id IN :trace_ids
                <if(span_weeks_bound)>AND toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1))) IN (SELECT id_week FROM span_weeks WHERE workspace_id = :workspace_id AND trace_id IN :trace_ids)<endif>
                GROUP BY id
            )
            SETTINGS log_comment = '<log_comment>'
            ;
            """;

    /**
     * Two-phase, wide-column-deferred span page query.
     * <p>
     * Phase 1 ({@code page_ids}) paginates on the light, deduped id + sort-key set only — wide text columns
     * (input/output/metadata) are dropped from the scanned {@code spans_deduped} CTE unless the sort targets them
     * ({@code sort_needs_wide}). Phase 2 ({@code page_wide}) re-reads the full rows, including wide columns, for just
     * the page ids. The custom {@code sort_fields} are rendered into both the {@code page_ids} ORDER BY (so pagination
     * picks the right page) and the final ORDER BY (so the page is returned in order); {@code page_wide}'s own order is
     * immaterial since it is id-bounded and {@code LIMIT 1 BY id}. Field exclusion ({@code exclude_fields}) and
     * truncation are layered on top without dropping the sort key.
     * <p>
     * <b>When the page order is the dedup order</b> ({@code page_in_dedup_order}: the stream, and the list with no
     * custom sort), {@code page_ids} dedups and paginates in the level that reads {@code spans}, and
     * {@code spans_deduped} is not rendered. When {@code spans} is a {@code Distributed} table, each subquery reading it
     * runs on the shard, so a page {@code LIMIT} one level above the dedup would make the shard dedup and ship the whole
     * project to the initiator (OPIK-8833). The page is the same either way, since {@code LIMIT BY} applies before
     * {@code LIMIT} within a level, and it stays correct across shards: rows shard by {@code project_id}, so every
     * version of a span is on one shard, and the initiator merges the shards' top rows. A custom sort orders differently
     * from the dedup, so it keeps both levels and reads the whole project either way.
     * <p>
     * Each {@code spans} id-range bound carries a parallel week-start bound: a strict consequence of the
     * id-range — and, unlike a {@code created_at} predicate, safe against late-arriving rows since it derives from
     * {@code id} — that lets the planner prune partitions once {@code spans} is partitioned. The {@code page_wide}
     * re-read carries the same week bounds via the window it re-reads.
     * <p>
     * When the request is scoped to a trace, {@code page_wide} also repeats the {@code trace_id} predicate. The page
     * ids already belong to that trace, so the result is unchanged, but {@code id} follows {@code trace_id} in the
     * {@code spans} sort key: without it the re-read can't use the primary key past {@code project_id} and scans the
     * whole project.
     * <p>
     * <b>Both</b> operands are the partition expression of 000115, {@code toDate32(E) -
     * toIntervalDay(toDayOfWeek(E, 1))}, and never {@code toMonday(E)} (OPIK-8241): {@code toMonday} returns a 16-bit
     * {@code Date} that wraps past 2149, folding a far-future week into a past one, so the bound would filter rather
     * than prune. {@code Date32} saturates, and still prunes, being the key's own expression.
     * <p>
     * The <em>bound</em> side is what makes this reachable before the spans cutover, while {@code spans.id_at} is
     * still a 32-bit {@code DateTime} (migration 000105): it reads the id directly, so it is honest on either schema.
     * {@code :last_received_span_id} is a cursor lifted from a row this query returned, and far-future spans sort
     * first under {@code ORDER BY id DESC}, so page two's cursor can be one. The <em>upper</em> bound is the damaging
     * direction: every ordinary row has a later week, fails {@code <=}, and the page comes back empty.
     * <p>
     * <b>The column side is only honest on the partitioned successor, which leaves one accepted residual</b> — the
     * same one traces carries (see {@code TraceDAO.SELECT_BY_PROJECT_ID}). On the pre-cutover table {@code id_at} has
     * already truncated a far-future timestamp into a plausible year, and no read predicate can recover the honest
     * week from it, so a far-future <em>lower</em> bound admits nothing there. {@code toMonday} passed that case only
     * incidentally, both sides having wrapped into agreement.
     * <p>
     * It is accepted rather than fixed. Reaching it needs a caller supplying a {@code startTime} beyond 2106, which
     * the UI cannot produce, and it is not the cursor shape — a cursor is an upper bound, where this form is the
     * better one. It changes only whether far-future rows are visible, never ordinary ones, and it resolves at the
     * cutover, when {@code id_at} becomes honest. Deriving each bound as a union over both {@code id_at} widths
     * instead — what {@code WeeklyPartitions} does for mutations — was rejected as disproportionate: it would touch
     * every predicate here to buy a case no real client reaches.
     * <p>
     * When aggregates are enrichment-only ({@code page_keyed_aggregates}, see
     * {@code shouldPageKeyAggregates}), the feedback-score and comment CTEs are keyed on
     * {@code IN (SELECT arrayJoin((SELECT groupArray(id) FROM page_ids)))} instead of
     * {@code span_id_prefilter}: the inner scalar subquery is evaluated once and cached for the whole query,
     * so each aggregate scans only the page's spans instead of the full filtered project. The aggregate CTEs
     * referencing {@code page_ids} before its definition is fine — CTE names resolve independently of
     * declaration order.
     * <p>
     * Scoped to a trace, every {@code spans} access carries the span_weeks bound
     * ({@code <trace_span_weeks_bound>}, see {@link #SELECT_BY_TRACE_IDS}), {@code page_wide} included: its page-id
     * predicate prunes no partition either. The lookup takes the project, so it is served by the {@code span_weeks}
     * primary key. A search then skips its week pre-pass: the bound already prunes, and the pre-pass reads the trace's
     * keys in every partition.
     * <p>
     * Not scoped to a trace, every {@code spans} access carries the project's span weeks instead
     * ({@code <project_span_weeks_bound>}, OPIK-8910), and a search skips its week pre-pass too. Unbounded, a project
     * read lands on a boundary granule of the project's key range in nearly every weekly partition, which dominates
     * the cost of a small project's read. The lookup is served by the {@code prj_project_weeks} projection of
     * {@code span_weeks}, which only a {@code DISTINCT} read uses. Its id-range bounds become the week range each access
     * already applies to {@code id_at}, so the set holds every week the access can return a row from; a week left by a
     * deleted span only widens it.
     */
    private static final String SELECT_BY_PROJECT_ID = """
            WITH <if(span_id_prefilter)>span_id_prefilter AS (
                SELECT DISTINCT id FROM spans
                WHERE project_id = :project_id
                AND workspace_id = :workspace_id
                <if(last_received_span_id)> AND id \\< :last_received_span_id
                    AND (toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1)))
                        \\<= (toDate32(UUIDv7ToDateTime(toUUID(:last_received_span_id), 'UTC')) - toIntervalDay(toDayOfWeek(UUIDv7ToDateTime(toUUID(:last_received_span_id), 'UTC'), 1))) <endif>
                <if(uuid_from_time)> AND id >= :uuid_from_time
                    AND (toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1)))
                        >= (toDate32(UUIDv7ToDateTime(toUUID(:uuid_from_time), 'UTC')) - toIntervalDay(toDayOfWeek(UUIDv7ToDateTime(toUUID(:uuid_from_time), 'UTC'), 1))) <endif>
                <if(uuid_to_time)> AND id \\<= :uuid_to_time
                    AND (toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1)))
                        \\<= (toDate32(UUIDv7ToDateTime(toUUID(:uuid_to_time), 'UTC')) - toIntervalDay(toDayOfWeek(UUIDv7ToDateTime(toUUID(:uuid_to_time), 'UTC'), 1))) <endif>
                <if(trace_id)> AND trace_id = :trace_id <endif>
                <if(trace_span_weeks_bound)>AND toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1))) IN (
                    SELECT id_week FROM span_weeks
                    WHERE workspace_id = :workspace_id AND project_id = :project_id AND trace_id = :trace_id)<endif>
                <if(project_span_weeks_bound)>AND toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1))) IN (
                    SELECT DISTINCT id_week FROM span_weeks
                    WHERE workspace_id = :workspace_id AND project_id = :project_id
                    <if(uuid_from_time)> AND id_week >= toYYYYMMDD(toDate32(UUIDv7ToDateTime(toUUID(:uuid_from_time), 'UTC')) - toIntervalDay(toDayOfWeek(UUIDv7ToDateTime(toUUID(:uuid_from_time), 'UTC'), 1)))<endif>
                    <if(uuid_to_time)> AND id_week \\<= toYYYYMMDD(toDate32(UUIDv7ToDateTime(toUUID(:uuid_to_time), 'UTC')) - toIntervalDay(toDayOfWeek(UUIDv7ToDateTime(toUUID(:uuid_to_time), 'UTC'), 1)))<endif>
                    <if(last_received_span_id)> AND id_week \\<= toYYYYMMDD(toDate32(UUIDv7ToDateTime(toUUID(:last_received_span_id), 'UTC')) - toIntervalDay(toDayOfWeek(UUIDv7ToDateTime(toUUID(:last_received_span_id), 'UTC'), 1)))<endif>)<endif>
                <if(type)> AND type = :type <endif>
                <if(filters)> AND <filters> <endif>
                <if(search_text)> AND <search_text> <endif>
                <if(spans_partitioned && search_text && !trace_span_weeks_bound && !project_span_weeks_bound)>
                AND toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1))) IN (
                    SELECT DISTINCT toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1)))
                    FROM spans
                    WHERE workspace_id = :workspace_id AND project_id = :project_id
                    <if(uuid_from_time)> AND id >= :uuid_from_time<endif>
                    <if(uuid_to_time)> AND id \\<= :uuid_to_time<endif>
                    <if(last_received_span_id)> AND id \\< :last_received_span_id<endif>
                    <if(trace_id)> AND trace_id = :trace_id<endif>)
                <endif>
            ), <endif>comments_final AS (
              SELECT
                   entity_id,
                   groupArray(tuple(
                       id AS comment_id,
                       text,
                       created_at AS comment_created_at,
                       last_updated_at AS comment_last_updated_at,
                       created_by AS comment_created_by,
                       last_updated_by AS comment_last_updated_by,
                       source_queue_id
                   )) as comments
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
                <if(page_keyed_aggregates)> AND entity_id IN (SELECT arrayJoin((SELECT groupArray(id) FROM page_ids)))
                <elseif(span_id_prefilter)> AND entity_id IN (SELECT id FROM span_id_prefilter)
                <else>
                <if(uuid_from_time)> AND entity_id >= :uuid_from_time <endif>
                <if(uuid_to_time)> AND entity_id \\<= :uuid_to_time <endif>
                <endif>
                ORDER BY (workspace_id, project_id, entity_id, id) DESC, last_updated_at DESC
                LIMIT 1 BY id
              )
              GROUP BY workspace_id, project_id, entity_id
            )<if(!exclude_feedback_scores)>, feedback_scores_deduped AS (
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
                       author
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
                           feedback_scores.last_updated_by AS author
                    FROM feedback_scores
                    WHERE entity_type = 'span'
                      AND workspace_id = :workspace_id
                      AND project_id = :project_id
                      <if(page_keyed_aggregates)> AND entity_id IN (SELECT arrayJoin((SELECT groupArray(id) FROM page_ids)))
                      <elseif(span_id_prefilter)> AND entity_id IN (SELECT id FROM span_id_prefilter)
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
                           author
                    FROM authored_feedback_scores
                    WHERE entity_type = 'span'
                      AND workspace_id = :workspace_id
                      AND project_id = :project_id
                      <if(page_keyed_aggregates)> AND entity_id IN (SELECT arrayJoin((SELECT groupArray(id) FROM page_ids)))
                      <elseif(span_id_prefilter)> AND entity_id IN (SELECT id FROM span_id_prefilter)
                      <else>
                      <if(uuid_from_time)> AND entity_id >= :uuid_from_time <endif>
                      <if(uuid_to_time)> AND entity_id \\<= :uuid_to_time <endif>
                      <endif>
                )
                ORDER BY last_updated_at DESC
                LIMIT 1 BY workspace_id, project_id, entity_id, name, author
            ), feedback_scores_grouped AS (
                SELECT
                    workspace_id,
                    project_id,
                    entity_id,
                    name,
                    groupArray(tuple(value, reason, category_name, source, author, created_by, last_updated_by, created_at, last_updated_at)) AS entries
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
                            arrayMap(e -> e.5, entries),
                            arrayMap(e -> tuple(e.1, e.2, e.3, e.4, e.9, '', '', '', e.5), entries)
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
            )
            <if(feedback_scores_empty_filters)>
             , fsc AS (SELECT entity_id, COUNT(entity_id) AS feedback_scores_count
                 FROM feedback_scores_final
                 GROUP BY entity_id
                 HAVING <feedback_scores_empty_filters>
            )
            <endif>
            <endif>, <if(page_in_dedup_order)>page_ids AS (
                SELECT id
            <else>spans_deduped AS (
                SELECT
                      s.* EXCEPT (input_slim, output_slim<if(!sort_needs_wide)><if(!exclude_input)>, input<endif><if(!exclude_output)>, output<endif><if(!exclude_metadata)>, metadata<endif><endif>) <if(exclude_fields)>EXCEPT (<exclude_fields>) <endif>,
                      input_length,
                      output_length,
                      duration
            <endif>
                FROM spans s
                WHERE project_id = :project_id
                AND workspace_id = :workspace_id
                <if(last_received_span_id)> AND id \\< :last_received_span_id
                    AND (toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1)))
                        \\<= (toDate32(UUIDv7ToDateTime(toUUID(:last_received_span_id), 'UTC')) - toIntervalDay(toDayOfWeek(UUIDv7ToDateTime(toUUID(:last_received_span_id), 'UTC'), 1))) <endif>
                <if(uuid_from_time)> AND id >= :uuid_from_time
                    AND (toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1)))
                        >= (toDate32(UUIDv7ToDateTime(toUUID(:uuid_from_time), 'UTC')) - toIntervalDay(toDayOfWeek(UUIDv7ToDateTime(toUUID(:uuid_from_time), 'UTC'), 1))) <endif>
                <if(uuid_to_time)> AND id \\<= :uuid_to_time
                    AND (toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1)))
                        \\<= (toDate32(UUIDv7ToDateTime(toUUID(:uuid_to_time), 'UTC')) - toIntervalDay(toDayOfWeek(UUIDv7ToDateTime(toUUID(:uuid_to_time), 'UTC'), 1))) <endif>
                <if(trace_id)> AND trace_id = :trace_id <endif>
                <if(trace_span_weeks_bound)>AND toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1))) IN (
                    SELECT id_week FROM span_weeks
                    WHERE workspace_id = :workspace_id AND project_id = :project_id AND trace_id = :trace_id)<endif>
                <if(project_span_weeks_bound)>AND toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1))) IN (
                    SELECT DISTINCT id_week FROM span_weeks
                    WHERE workspace_id = :workspace_id AND project_id = :project_id
                    <if(uuid_from_time)> AND id_week >= toYYYYMMDD(toDate32(UUIDv7ToDateTime(toUUID(:uuid_from_time), 'UTC')) - toIntervalDay(toDayOfWeek(UUIDv7ToDateTime(toUUID(:uuid_from_time), 'UTC'), 1)))<endif>
                    <if(uuid_to_time)> AND id_week \\<= toYYYYMMDD(toDate32(UUIDv7ToDateTime(toUUID(:uuid_to_time), 'UTC')) - toIntervalDay(toDayOfWeek(UUIDv7ToDateTime(toUUID(:uuid_to_time), 'UTC'), 1)))<endif>
                    <if(last_received_span_id)> AND id_week \\<= toYYYYMMDD(toDate32(UUIDv7ToDateTime(toUUID(:last_received_span_id), 'UTC')) - toIntervalDay(toDayOfWeek(UUIDv7ToDateTime(toUUID(:last_received_span_id), 'UTC'), 1)))<endif>)<endif>
                <if(type)> AND type = :type <endif>
                <if(filters)> AND <filters> <endif>
                <if(search_text)> AND <search_text> <endif>
                <if(spans_partitioned && search_text && !trace_span_weeks_bound && !project_span_weeks_bound)>
                AND toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1))) IN (
                    SELECT DISTINCT toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1)))
                    FROM spans
                    WHERE workspace_id = :workspace_id AND project_id = :project_id
                    <if(uuid_from_time)> AND id >= :uuid_from_time<endif>
                    <if(uuid_to_time)> AND id \\<= :uuid_to_time<endif>
                    <if(last_received_span_id)> AND id \\< :last_received_span_id<endif>
                    <if(trace_id)> AND trace_id = :trace_id<endif>)
                <endif>
                <if(feedback_scores_filters)>
                AND id in (
                  SELECT
                      entity_id
                  FROM feedback_scores_final
                  GROUP BY entity_id
                  HAVING <feedback_scores_filters>
                )
                <endif>
                <if(feedback_scores_empty_filters)>
                 AND id NOT IN (SELECT entity_id FROM fsc)
                <endif>
                <if(stream)>
                ORDER BY (workspace_id, project_id, id) DESC, last_updated_at DESC
                <else>
                ORDER BY (workspace_id, project_id, trace_id, id) DESC, last_updated_at DESC
                <endif>
                LIMIT 1 BY id
            <if(page_in_dedup_order)>
                LIMIT :limit <if(offset)>OFFSET :offset <endif>
            <else>
            ), page_ids AS (
                SELECT sd.id
                FROM spans_deduped sd
                <if(sort_has_feedback_scores)>
                LEFT JOIN feedback_scores_agg fsagg ON fsagg.entity_id = sd.id
                <endif>
                <if(stream)>
                ORDER BY (workspace_id, project_id, id) DESC, last_updated_at DESC
                <else>
                ORDER BY <if(sort_fields)> <sort_fields>, <endif>(workspace_id, project_id, trace_id, id) DESC, last_updated_at DESC
                <endif>
                LIMIT :limit <if(offset)>OFFSET :offset <endif>
            <endif>
            ), page_wide AS (
                SELECT
                    s.* EXCEPT (input_slim, output_slim)<if(exclude_fields)> EXCEPT (<exclude_fields>)<endif>,
                    <if(truncate)><if(!exclude_input)>truncated_input,<endif><if(!exclude_output)>truncated_output,<endif><endif>
                    input_length,
                    output_length,
                    duration
                FROM spans s
                WHERE workspace_id = :workspace_id
                AND project_id = :project_id
                AND id IN (SELECT arrayJoin((SELECT groupArray(id) FROM page_ids)))
                <if(trace_id)> AND trace_id = :trace_id <endif>
                <if(trace_span_weeks_bound)>AND toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1))) IN (
                    SELECT id_week FROM span_weeks
                    WHERE workspace_id = :workspace_id AND project_id = :project_id AND trace_id = :trace_id)<endif>
                <if(project_span_weeks_bound)>AND toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1))) IN (
                    SELECT DISTINCT id_week FROM span_weeks
                    WHERE workspace_id = :workspace_id AND project_id = :project_id
                    <if(uuid_from_time)> AND id_week >= toYYYYMMDD(toDate32(UUIDv7ToDateTime(toUUID(:uuid_from_time), 'UTC')) - toIntervalDay(toDayOfWeek(UUIDv7ToDateTime(toUUID(:uuid_from_time), 'UTC'), 1)))<endif>
                    <if(uuid_to_time)> AND id_week \\<= toYYYYMMDD(toDate32(UUIDv7ToDateTime(toUUID(:uuid_to_time), 'UTC')) - toIntervalDay(toDayOfWeek(UUIDv7ToDateTime(toUUID(:uuid_to_time), 'UTC'), 1)))<endif>
                    <if(last_received_span_id)> AND id_week \\<= toYYYYMMDD(toDate32(UUIDv7ToDateTime(toUUID(:last_received_span_id), 'UTC')) - toIntervalDay(toDayOfWeek(UUIDv7ToDateTime(toUUID(:last_received_span_id), 'UTC'), 1)))<endif>)<endif>
                <if(uuid_from_time)> AND (toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1)))
                    >= (toDate32(UUIDv7ToDateTime(toUUID(:uuid_from_time), 'UTC')) - toIntervalDay(toDayOfWeek(UUIDv7ToDateTime(toUUID(:uuid_from_time), 'UTC'), 1))) <endif>
                <if(uuid_to_time)> AND (toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1)))
                    \\<= (toDate32(UUIDv7ToDateTime(toUUID(:uuid_to_time), 'UTC')) - toIntervalDay(toDayOfWeek(UUIDv7ToDateTime(toUUID(:uuid_to_time), 'UTC'), 1))) <endif>
                <if(last_received_span_id)> AND (toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1)))
                    \\<= (toDate32(UUIDv7ToDateTime(toUUID(:last_received_span_id), 'UTC')) - toIntervalDay(toDayOfWeek(UUIDv7ToDateTime(toUUID(:last_received_span_id), 'UTC'), 1))) <endif>
                <if(stream)>
                ORDER BY (workspace_id, project_id, id) DESC, last_updated_at DESC
                <else>
                ORDER BY (workspace_id, project_id, trace_id, id) DESC, last_updated_at DESC
                <endif>
                LIMIT 1 BY id
            )
            SELECT
                s.* <if(exclude_fields)>EXCEPT (<exclude_fields><if(!exclude_input)>, input<endif><if(!exclude_output)>, output<endif><if(!exclude_metadata)>, metadata<endif><if(truncate)><if(!exclude_input)>, truncated_input<endif><if(!exclude_output)>, truncated_output<endif><endif>) <else> EXCEPT (input, output, metadata<if(truncate)>, truncated_input, truncated_output<endif>)<endif>
                <if(!exclude_input)>, <if(truncate)> replaceRegexpAll(s.truncated_input, '<truncate>', '"[image]"') as input <else> s.input as input<endif> <endif>
                <if(!exclude_output)>, <if(truncate)> replaceRegexpAll(s.truncated_output, '<truncate>', '"[image]"') as output <else> s.output as output<endif> <endif>
                <if(!exclude_metadata)>, <if(truncate)> replaceRegexpAll(s.metadata, '<truncate>', '"[image]"') as metadata <else> s.metadata as metadata<endif> <endif>
                <if(truncate)>, input_length >= truncation_threshold as input_truncated<endif>
                <if(truncate)>, output_length >= truncation_threshold as output_truncated<endif>
                <if(!exclude_feedback_scores)>
                , fsa.feedback_scores_list as feedback_scores_list
                , fsa.feedback_scores as feedback_scores
                <endif>
                <if(!exclude_comments)>, c.comments AS comments <endif>
            FROM page_wide s
            LEFT JOIN comments_final c ON s.id = c.entity_id
            <if(!exclude_feedback_scores)>LEFT JOIN feedback_scores_agg fsa ON fsa.entity_id = s.id<endif>
            <if(stream)>
            ORDER BY (workspace_id, project_id, id) DESC, last_updated_at DESC
            <else>
            ORDER BY <if(sort_fields)> <sort_fields>, <endif>(workspace_id, project_id, trace_id, id) DESC, last_updated_at DESC
            <endif>
            SETTINGS log_comment = '<log_comment>'
            ;
            """;

    /**
     * Cheap "does the project have any span?" probe for the Logs empty state. Deliberately minimal — project
     * scope only — so it is always a primary-key-prunable {@code LIMIT 1}. It intentionally does not support
     * filters, search, trace_id, type, or time ranges: no consumer needs them, and adding them back would
     * reintroduce a full-project COUNT fallback.
     * <p>
     * With {@code <recent_weeks>}, only the previous, current and next week (see {@link #existsByProjectId}). The
     * week set is the partition key of the partitioned table, so it opens no other week; the id lower bound serves
     * the unpartitioned table through its {@code id} minmax index.
     */
    private static final String EXISTS_BY_PROJECT_ID = """
            SELECT 1 AS exist
            FROM spans
            WHERE workspace_id = :workspace_id
            AND project_id = :project_id
            <if(recent_weeks)>AND id >= :recent_from_id
            AND toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1))) IN :recent_weeks<endif>
            <if(source)> AND source IN (:source<if(source_legacy)>, :source_legacy<endif>) <endif>
            LIMIT 1
            SETTINGS log_comment = '<log_comment>'
            """;

    /**
     * The total of the spans list: the distinct spans with at least one version matching the filters, the set
     * {@link #SELECT_BY_PROJECT_ID} pages through.
     * <p>
     * It counts in the level that reads {@code spans}. When {@code spans} is a {@code Distributed} table, each subquery
     * reading it runs on the shard, so a count one level up would make the shard ship every id of the project to the
     * initiator; this one comes back from the shard as one finished row, as {@link #SELECT_SPANS_STATS} does
     * (OPIK-8833).
     * <p>
     * Carries the span_weeks bound of the trace, or else of the project, and skips the search week pre-pass, as
     * {@link #SELECT_BY_PROJECT_ID} does.
     */
    private static final String COUNT_BY_PROJECT_ID = """
            <if(feedback_scores_filters || feedback_scores_empty_filters)>
            WITH <if(span_id_prefilter)>span_id_prefilter AS (
                SELECT DISTINCT id
                FROM spans
                WHERE workspace_id = :workspace_id
                AND project_id = :project_id
                <if(uuid_from_time)> AND id >= :uuid_from_time
                    AND (toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1)))
                        >= (toDate32(UUIDv7ToDateTime(toUUID(:uuid_from_time), 'UTC')) - toIntervalDay(toDayOfWeek(UUIDv7ToDateTime(toUUID(:uuid_from_time), 'UTC'), 1))) <endif>
                <if(uuid_to_time)> AND id \\<= :uuid_to_time
                    AND (toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1)))
                        \\<= (toDate32(UUIDv7ToDateTime(toUUID(:uuid_to_time), 'UTC')) - toIntervalDay(toDayOfWeek(UUIDv7ToDateTime(toUUID(:uuid_to_time), 'UTC'), 1))) <endif>
                <if(trace_id)> AND trace_id = :trace_id <endif>
                <if(trace_span_weeks_bound)>AND toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1))) IN (
                    SELECT id_week FROM span_weeks
                    WHERE workspace_id = :workspace_id AND project_id = :project_id AND trace_id = :trace_id)<endif>
                <if(project_span_weeks_bound)>AND toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1))) IN (
                    SELECT DISTINCT id_week FROM span_weeks
                    WHERE workspace_id = :workspace_id AND project_id = :project_id
                    <if(uuid_from_time)> AND id_week >= toYYYYMMDD(toDate32(UUIDv7ToDateTime(toUUID(:uuid_from_time), 'UTC')) - toIntervalDay(toDayOfWeek(UUIDv7ToDateTime(toUUID(:uuid_from_time), 'UTC'), 1)))<endif>
                    <if(uuid_to_time)> AND id_week \\<= toYYYYMMDD(toDate32(UUIDv7ToDateTime(toUUID(:uuid_to_time), 'UTC')) - toIntervalDay(toDayOfWeek(UUIDv7ToDateTime(toUUID(:uuid_to_time), 'UTC'), 1)))<endif>)<endif>
                <if(type)> AND type = :type <endif>
                <if(filters)> AND <filters> <endif>
                <if(search_text)> AND <search_text> <endif>
                <if(spans_partitioned && search_text && !trace_span_weeks_bound && !project_span_weeks_bound)>
                AND toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1))) IN (
                    SELECT DISTINCT toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1)))
                    FROM spans
                    WHERE workspace_id = :workspace_id AND project_id = :project_id
                    <if(uuid_from_time)> AND id >= :uuid_from_time<endif>
                    <if(uuid_to_time)> AND id \\<= :uuid_to_time<endif>
                    <if(trace_id)> AND trace_id = :trace_id<endif>)
                <endif>
            ), <endif>feedback_scores_deduped AS (
                SELECT workspace_id,
                       project_id,
                       entity_id,
                       name,
                       value,
                       last_updated_at,
                       author
                FROM (
                    SELECT workspace_id,
                           project_id,
                           entity_id,
                           name,
                           value,
                           last_updated_at,
                           feedback_scores.last_updated_by AS author
                    FROM feedback_scores
                    WHERE entity_type = 'span'
                      AND workspace_id = :workspace_id
                      AND project_id = :project_id
                      <if(span_id_prefilter)> AND entity_id IN (SELECT id FROM span_id_prefilter)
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
                           author
                    FROM authored_feedback_scores
                    WHERE entity_type = 'span'
                      AND workspace_id = :workspace_id
                      AND project_id = :project_id
                      <if(span_id_prefilter)> AND entity_id IN (SELECT id FROM span_id_prefilter)
                      <else>
                      <if(uuid_from_time)> AND entity_id >= :uuid_from_time <endif>
                      <if(uuid_to_time)> AND entity_id \\<= :uuid_to_time <endif>
                      <endif>
                )
                ORDER BY last_updated_at DESC
                LIMIT 1 BY workspace_id, project_id, entity_id, name, author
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
            )
            <endif>
            <if(feedback_scores_empty_filters)>
             , fsc AS (SELECT entity_id, COUNT(entity_id) AS feedback_scores_count
                 FROM feedback_scores_final
                 GROUP BY entity_id
                 HAVING <feedback_scores_empty_filters>
            )
            <endif>
            SELECT count(DISTINCT id) AS count
            FROM spans
            <if(feedback_scores_empty_filters)>
                LEFT JOIN fsc ON fsc.entity_id = spans.id
            <endif>
            WHERE project_id = :project_id
            AND workspace_id = :workspace_id
            <if(uuid_from_time)> AND id >= :uuid_from_time
                AND (toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1)))
                    >= (toDate32(UUIDv7ToDateTime(toUUID(:uuid_from_time), 'UTC')) - toIntervalDay(toDayOfWeek(UUIDv7ToDateTime(toUUID(:uuid_from_time), 'UTC'), 1))) <endif>
            <if(uuid_to_time)> AND id \\<= :uuid_to_time
                AND (toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1)))
                    \\<= (toDate32(UUIDv7ToDateTime(toUUID(:uuid_to_time), 'UTC')) - toIntervalDay(toDayOfWeek(UUIDv7ToDateTime(toUUID(:uuid_to_time), 'UTC'), 1))) <endif>
            <if(trace_id)> AND trace_id = :trace_id <endif>
            <if(trace_span_weeks_bound)>AND toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1))) IN (
                SELECT id_week FROM span_weeks
                WHERE workspace_id = :workspace_id AND project_id = :project_id AND trace_id = :trace_id)<endif>
            <if(project_span_weeks_bound)>AND toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1))) IN (
                SELECT DISTINCT id_week FROM span_weeks
                WHERE workspace_id = :workspace_id AND project_id = :project_id
                <if(uuid_from_time)> AND id_week >= toYYYYMMDD(toDate32(UUIDv7ToDateTime(toUUID(:uuid_from_time), 'UTC')) - toIntervalDay(toDayOfWeek(UUIDv7ToDateTime(toUUID(:uuid_from_time), 'UTC'), 1)))<endif>
                <if(uuid_to_time)> AND id_week \\<= toYYYYMMDD(toDate32(UUIDv7ToDateTime(toUUID(:uuid_to_time), 'UTC')) - toIntervalDay(toDayOfWeek(UUIDv7ToDateTime(toUUID(:uuid_to_time), 'UTC'), 1)))<endif>)<endif>
            <if(type)> AND type = :type <endif>
            <if(filters)> AND <filters> <endif>
            <if(search_text)> AND <search_text> <endif>
            <if(spans_partitioned && search_text && !trace_span_weeks_bound && !project_span_weeks_bound)>
            AND toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1))) IN (
                SELECT DISTINCT toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1)))
                FROM spans
                WHERE workspace_id = :workspace_id AND project_id = :project_id
                <if(uuid_from_time)> AND id >= :uuid_from_time<endif>
                <if(uuid_to_time)> AND id \\<= :uuid_to_time<endif>
                <if(trace_id)> AND trace_id = :trace_id<endif>)
            <endif>
            <if(feedback_scores_filters)>
            AND id in (
                SELECT
                    entity_id
                FROM feedback_scores_final
                GROUP BY entity_id
                HAVING <feedback_scores_filters>
            )
            <endif>
            <if(feedback_scores_empty_filters)>
            AND fsc.feedback_scores_count = 0
            <endif>
            SETTINGS log_comment = '<log_comment>'
            ;
            """;

    /**
     * Cascade delete of the spans belonging to deleted traces, scoped to the {@code (workspace_id, project_id, id)}
     * prefix of the sort key.
     * <p>
     * {@code project_id} is mandatory rather than an optional branch: a project-less {@code (workspace_id, id)} delete
     * would scan every project's spans in the workspace, and post-wrap would reach the shard without the column
     * {@code spans} is distributed on. The sole caller is {@code SpanService.deleteByTraceIds}, which always carries
     * the owning project the trace delete resolved (OPIK-7483).
     * <p>
     * {@code <if(partition)>} adds {@code IN PARTITION}, which scopes which <b>parts</b> the mutation is registered
     * against — a {@code WHERE} clause cannot, since parts are selected before it is considered, which is why an
     * unscoped delete of a few rows rewrites every part of the table and times out (OPIK-8230). Omitted for the
     * unbounded fallback.
     * <p>
     * {@code <partition>} is interpolated, not bound: {@code IN PARTITION {p:UInt32}} is a ClickHouse syntax error. Safe
     * because the value is always a {@code long} from {@link WeeklyPartitions}.
     */
    private static final String DELETE_BY_IDS = """
            DELETE FROM <spans_mutation_table>
            <if(partition)>IN PARTITION <partition><endif>
            WHERE id IN :ids
            AND workspace_id = :workspace_id
            AND project_id = :project_id
            SETTINGS log_comment = '<log_comment>'
            ;
            """;

    /**
     * Retention sweep for the applyToPast=true window: spans whose {@code trace_id} is in
     * {@code [lower_bound, cutoff_id)} and not linked to experiments.
     * <p>
     * Filters on {@code trace_id} only. Unlike {@code TraceDAO}, the spans retention range is keyed on
     * {@code trace_id} while the future partition column {@code id_at} is MATERIALIZED from the span's own UUIDv7 id
     * (migration 000105). A span's id can land in a later week than its {@code trace_id}, so a week bound on
     * {@code id_at} derived from the trace-id range would wrongly exclude valid candidates — whatever the
     * expression's width, since the objection is which column the range keys on.
     *
     * <h2>Decision (OPIK-8364): this sweep stays unbounded</h2>
     *
     * <p>{@link #deleteByIds(Set, UUID)} scopes itself per partition because it is keyed on the span's own id. This
     * sweep cannot borrow that, and the alternatives were measured on OPIK-8364 and rejected:</p>
     * <ul>
     *     <li><b>A margin over the span-after-trace lag.</b> The distribution is bimodal — a margin of a few weeks
     *     covers the bulk and then gains nothing however far it is widened, because the residual sits centuries beyond
     *     its trace. Any margin small enough to prune is small enough to under-delete, which for retention is a
     *     compliance failure, not a latency one.</li>
     *     <li><b>A column aligned with {@code trace_id}</b> (OPIK-8241's suggestion). It prunes nothing unless it
     *     becomes the partition key, a separate DDL decision, and a trace-week key measured no better overall.</li>
     *     <li><b>Per-workspace treatment</b> — an exact window where a workspace's lag is clean, unbounded where it is
     *     not. Viable, and the upgrade path if the timing below disappoints; not taken now because it narrows the
     *     blast radius without removing the failure mode.</li>
     * </ul>
     *
     * <p>{@code IN PARTITION} would not rescue it either: {@code parts_to_do} counts every part that has not yet
     * advanced to the mutation's version, not the parts holding matching data, so scoping bounds the work per part
     * rather than the number of parts visited — nothing, for a range spanning every partition.</p>
     *
     * <p><b>One question is left open.</b> Partition pruning is also what lets a lightweight delete reclaim storage:
     * unpruned parts stay version-stamped, never go quiet, and never reach the force-merge that drops masked rows
     * (OPIK-5295), so an unprunable sweep may mask rows without releasing bytes. The measurements do not settle it —
     * {@code IN PARTITION} did not reduce {@code parts_to_do} either — and the condition below is what will.</p>
     *
     * <p>Accepted on one condition, binding the pair rather than either step, so that neither ordering slips past it:
     * <b>retention and a cut-over {@code spans} must not both be live until one sweep has been measured</b> —
     * {@code parts_to_do} and wall time from {@code system.mutations}, <em>and</em> whether the bytes come back. The
     * cost scales with the table's partition count rather than with the rows the window matches.</p>
     */
    private static final String DELETE_FOR_RETENTION = """
            DELETE FROM <spans_mutation_table>
            WHERE workspace_id IN :workspace_ids
            AND trace_id >= :lower_bound
            AND trace_id \\< :cutoff_id
            AND trace_id NOT IN (
                SELECT trace_id FROM experiment_items
                WHERE workspace_id IN :workspace_ids
                AND trace_id >= :lower_bound
                AND trace_id \\< :cutoff_id
            )
            SETTINGS log_comment = '<log_comment>', lightweight_deletes_sync = 1, allow_nondeterministic_mutations = 1
            ;
            """;

    /**
     * The per-workspace bounded counterpart of {@link #DELETE_FOR_RETENTION} (applyToPast=false): each workspace
     * carries its own {@code trace_id} floor, so the windows are OR-ed rather than sharing one {@code :lower_bound}.
     * <p>
     * The OR-ed predicates are a template loop over {@code getQueryItemPlaceHolder}, matching the other
     * variable-arity queries in this DAO, so the query text is declared once and every value is bound.
     * Declaring it rather than assembling it at runtime is also what puts it in reach of the routing guard, which
     * reads these constants.
     * <p>
     * As in {@link #DELETE_FOR_RETENTION}, no partition-pruning predicate is applied: the range keys on
     * {@code trace_id} while the partition column {@code id_at} derives from the span's own id. That statement's
     * Javadoc carries the decision and the measurements behind it (OPIK-8364, half B), which govern this sweep
     * identically — its per-workspace floors narrow which rows match, never which partitions the mutation visits.
     */
    private static final String DELETE_FOR_RETENTION_BOUNDED = """
            DELETE FROM <spans_mutation_table>
            WHERE (
                <items:{item |
                    (workspace_id = :ws_<item.index> AND trace_id >= :lb_<item.index> AND trace_id \\< :cutoff_id)
                    <if(item.hasNext)>OR<endif>
                }>
            )
            AND trace_id NOT IN (
                SELECT trace_id FROM experiment_items
                WHERE workspace_id IN :workspace_ids_flat
                AND trace_id >= :min_lower_bound
                AND trace_id \\< :cutoff_id
            )
            SETTINGS log_comment = '<log_comment>', lightweight_deletes_sync = 1, allow_nondeterministic_mutations = 1
            ;
            """;

    // Lightweight pre-delete count for observability. Omits the experiment_items exclusion subquery
    // to avoid the join cost; this makes it an upper-bound ceiling with >99% precision in practice
    // (very few traces are linked to experiments).
    private static final String COUNT_FOR_RETENTION = """
            SELECT count() FROM spans
            WHERE workspace_id IN :workspace_ids
            AND trace_id >= :lower_bound
            AND trace_id \\< :cutoff_id
            SETTINGS log_comment = '<log_comment>'
            ;
            """;

    private static final String ESTIMATE_VELOCITY_FOR_RETENTION = """
            SELECT
                toUInt64(if(count() = 0, 0,
                    uniq(id) / greatest(dateDiff('week', UUIDv7ToDateTime(toUUID(min(id))), now()), 1)
                )) AS spans_per_week,
                UUIDv7ToDateTime(toUUID(min(id))) AS oldest_span_time
            FROM spans
            WHERE workspace_id = :workspace_id
            AND trace_id >= :lower_bound
            AND trace_id \\< :cutoff_id
            SETTINGS log_comment = '<log_comment>'
            ;
            """;

    /** Carries the {@code <id_weeks>} bound — see {@link #SELECT_TARGET_PROJECTS_FOR_SPANS}. */
    private static final String SELECT_SPAN_ID_AND_WORKSPACE = """
            SELECT
                DISTINCT id, workspace_id
            FROM spans
            WHERE id IN :spanIds
            <if(id_weeks)>AND toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1))) IN :id_weeks<endif>
            SETTINGS log_comment = '<log_comment>'
            ;
            """;

    /** Carries the {@code <id_weeks>} bound — see {@link #SELECT_TARGET_PROJECTS_FOR_SPANS}. */
    public static final String SELECT_PROJECT_ID_FROM_SPAN = """
            SELECT
                  DISTINCT project_id
            FROM spans
            WHERE id = :id
            AND workspace_id = :workspace_id
            <if(id_weeks)>AND toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1))) IN :id_weeks<endif>
            SETTINGS log_comment = '<log_comment>'
            ;
            """;

    private static final String SELECT_TRACE_IDS_BY_SPAN_IDS = """
            SELECT DISTINCT trace_id
            FROM spans
            WHERE workspace_id = :workspace_id
            AND id IN :ids
            <if(id_weeks)>AND toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1))) IN :id_weeks<endif>
            SETTINGS log_comment = '<log_comment>'
            ;
            """;

    /**
     * Split-A of the span stats: the per-project span aggregates, computed in the level that reads {@code spans FINAL}
     * ({@code spans_stats}). When {@code spans} is a {@code Distributed} table, each subquery reading it runs on the
     * shard, so an aggregate one level up would make the shard ship every row of the project to the initiator. Here
     * the shard returns the finished row instead (OPIK-8833): a read filtered on {@code project_id}, the sharding key,
     * reaches only the project's shard ({@code optimize_skip_unused_shards}, which the app sets), and ClickHouse
     * completes a single-shard read on that shard.
     * <p>
     * The aggregates get their output names one level up, because ClickHouse resolves a {@code WHERE} identifier to a
     * same-named {@code SELECT} alias first: an alias such as {@code duration}, {@code tags}, {@code usage},
     * {@code input}, {@code output} or {@code metadata} at the reading level would turn a user filter on that column
     * into an aggregate in {@code WHERE}, and the query would fail.
     * <p>
     * On partitioned spans the read is bound to the weeks of the project's (or the trace's) spans. Under a span_weeks
     * bound they come from the index, as in {@link #SELECT_BY_PROJECT_ID}; otherwise from a pre-pass over
     * {@code spans}, which has no week bound of its own and so reads a boundary granule in nearly every partition.
     */
    private static final String SELECT_SPANS_STATS = """
            WITH feedback_scores_deduped AS (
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
                       author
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
                           feedback_scores.last_updated_by AS author
                    FROM feedback_scores
                    WHERE entity_type = 'span'
                      AND workspace_id = :workspace_id
                      AND project_id = :project_id
                      <if(uuid_from_time)> AND entity_id >= :uuid_from_time <endif>
                      <if(uuid_to_time)> AND entity_id \\<= :uuid_to_time <endif>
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
                           author
                    FROM authored_feedback_scores
                    WHERE entity_type = 'span'
                      AND workspace_id = :workspace_id
                      AND project_id = :project_id
                      <if(uuid_from_time)> AND entity_id >= :uuid_from_time <endif>
                      <if(uuid_to_time)> AND entity_id \\<= :uuid_to_time <endif>
                )
                ORDER BY last_updated_at DESC
                LIMIT 1 BY workspace_id, project_id, entity_id, name, author
            ), feedback_scores_grouped AS (
                SELECT
                    workspace_id,
                    project_id,
                    entity_id,
                    name,
                    groupArray(tuple(value, reason, category_name, source, author, created_by, last_updated_by, created_at, last_updated_at)) AS entries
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
                            arrayMap(e -> e.5, entries),
                            arrayMap(e -> tuple(e.1, e.2, e.3, e.4, e.9, '', '', '', e.5), entries)
                    ) AS value_by_author,
                    arrayStringConcat(arrayMap(e -> e.6, entries), ', ') AS created_by,
                    arrayStringConcat(arrayMap(e -> e.7, entries), ', ') AS last_updated_by,
                    arrayMin(arrayMap(e -> e.8, entries)) AS created_at,
                    arrayMax(arrayMap(e -> e.9, entries)) AS last_updated_at
                FROM feedback_scores_grouped
            )
            <if(feedback_scores_empty_filters)>
             , fsc AS (SELECT entity_id, COUNT(entity_id) AS feedback_scores_count
                 FROM feedback_scores_final
                 GROUP BY entity_id
                 HAVING <feedback_scores_empty_filters>
            )
            <endif>
            , spans_stats AS (
                SELECT
                     project_id,
                     count(DISTINCT id) AS span_count,
                     quantiles(0.5, 0.9, 0.99)(duration) AS duration_quantiles,
                     sum(if(input_length > 0, 1, 0)) AS input_count,
                     sum(if(output_length > 0, 1, 0)) AS output_count,
                     sum(if(metadata_length > 0, 1, 0)) AS metadata_count,
                     avg(length(tags)) AS tags_avg,
                     avgMap(usage) AS usage_avg,
                     sumMap(usage) AS usage_total,
                     avgIf(total_estimated_cost, total_estimated_cost > 0) AS cost_avg,
                     sumIf(total_estimated_cost, total_estimated_cost > 0) AS cost_sum,
                     countIf(error_info, error_info != '') AS error_count
                FROM spans final
                <if(feedback_scores_empty_filters)>
                    LEFT JOIN fsc ON fsc.entity_id = spans.id
                <endif>
                WHERE project_id = :project_id
                AND workspace_id = :workspace_id
                <if(uuid_from_time)> AND id >= :uuid_from_time
                    AND (toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1)))
                        >= (toDate32(UUIDv7ToDateTime(toUUID(:uuid_from_time), 'UTC')) - toIntervalDay(toDayOfWeek(UUIDv7ToDateTime(toUUID(:uuid_from_time), 'UTC'), 1))) <endif>
                <if(uuid_to_time)> AND id \\<= :uuid_to_time
                    AND (toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1)))
                        \\<= (toDate32(UUIDv7ToDateTime(toUUID(:uuid_to_time), 'UTC')) - toIntervalDay(toDayOfWeek(UUIDv7ToDateTime(toUUID(:uuid_to_time), 'UTC'), 1))) <endif>
                <if(trace_id)> AND trace_id = :trace_id <endif>
                <if(type)> AND type = :type <endif>
                <if(filters)> AND <filters> <endif>
                <if(search_text)> AND <search_text> <endif>
                <if(trace_span_weeks_bound || project_span_weeks_bound)>
                AND toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1))) IN (
                    SELECT DISTINCT id_week FROM span_weeks
                    WHERE workspace_id = :workspace_id AND project_id = :project_id
                    <if(uuid_from_time)> AND id_week >= toYYYYMMDD(toDate32(UUIDv7ToDateTime(toUUID(:uuid_from_time), 'UTC')) - toIntervalDay(toDayOfWeek(UUIDv7ToDateTime(toUUID(:uuid_from_time), 'UTC'), 1)))<endif>
                    <if(uuid_to_time)> AND id_week \\<= toYYYYMMDD(toDate32(UUIDv7ToDateTime(toUUID(:uuid_to_time), 'UTC')) - toIntervalDay(toDayOfWeek(UUIDv7ToDateTime(toUUID(:uuid_to_time), 'UTC'), 1)))<endif>
                    <if(trace_id)> AND trace_id = :trace_id<endif>)
                <elseif(spans_partitioned)>
                AND toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1))) IN (
                    SELECT DISTINCT toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1)))
                    FROM spans
                    WHERE workspace_id = :workspace_id AND project_id = :project_id
                    <if(uuid_from_time)> AND id >= :uuid_from_time<endif>
                    <if(uuid_to_time)> AND id \\<= :uuid_to_time<endif>
                    <if(trace_id)> AND trace_id = :trace_id<endif>)
                <endif>
                <if(feedback_scores_filters)>
                AND id in (
                    SELECT
                        entity_id
                    FROM feedback_scores_final
                    GROUP BY entity_id
                    HAVING <feedback_scores_filters>
                )
                <endif>
                <if(feedback_scores_empty_filters)>
                AND fsc.feedback_scores_count = 0
                <endif>
                GROUP BY project_id
            )
            SELECT
                project_id,
                span_count,
                arrayMap(
                  v -> toDecimal64(
                         greatest(
                           least(if(isFinite(v), v, 0),  999999999.999999999),
                           -999999999.999999999
                         ),
                         9
                       ),
                  duration_quantiles
                ) AS duration,
                input_count AS input,
                output_count AS output,
                metadata_count AS metadata,
                tags_avg AS tags,
                usage_avg AS usage,
                usage_total AS usage_sum,
                toDecimal128(if(isNaN(cost_avg), 0, cost_avg), 12) AS total_estimated_cost_avg,
                toDecimal128(cost_sum, 12) AS total_estimated_cost_sum,
                error_count
            FROM spans_stats
            SETTINGS log_comment = '<log_comment>'
            ;
            """;

    /**
     * Split-B of the span stats: the per-project feedback-score averages, run alongside {@link #SELECT_SPANS_STATS}
     * (split-A) and merged with it by {@code StatsMerger}, as {@code TraceDAO.SELECT_FEEDBACK_SCORES_STATS} is for
     * traces.
     * <ul>
     * <li>{@code filters_present} adds a {@code spans_final} CTE that narrows the scores to the filtered spans. It must
     * select the same spans as {@link #SELECT_SPANS_STATS}; only its week-pruning hint may differ. Under a span_weeks
     * bound it carries the same index lookup; otherwise only a search adds the spans pre-pass.</li>
     * <li>{@code has_legacy_scores} adds the legacy {@code feedback_scores} table as a {@code UNION ALL} branch.</li>
     * <li>Only {@code value} is projected, not the per-score tuples the listing queries build.</li>
     * </ul>
     */
    private static final String SELECT_SPAN_FEEDBACK_SCORES_STATS = """
            <if(filters_present)>
            WITH feedback_scores_deduped AS (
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
                       author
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
                           feedback_scores.last_updated_by AS author
                    FROM feedback_scores
                    WHERE entity_type = 'span'
                      AND workspace_id = :workspace_id
                      AND project_id = :project_id
                      <if(uuid_from_time)> AND entity_id >= :uuid_from_time <endif>
                      <if(uuid_to_time)> AND entity_id \\<= :uuid_to_time <endif>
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
                           author
                    FROM authored_feedback_scores
                    WHERE entity_type = 'span'
                      AND workspace_id = :workspace_id
                      AND project_id = :project_id
                      <if(uuid_from_time)> AND entity_id >= :uuid_from_time <endif>
                      <if(uuid_to_time)> AND entity_id \\<= :uuid_to_time <endif>
                )
                ORDER BY last_updated_at DESC
                LIMIT 1 BY workspace_id, project_id, entity_id, name, author
            ), feedback_scores_grouped AS (
                SELECT workspace_id, project_id, entity_id, name,
                       groupArray(tuple(value, reason, category_name, source, author, created_by, last_updated_by, created_at, last_updated_at)) AS entries
                FROM feedback_scores_deduped
                GROUP BY workspace_id, project_id, entity_id, name
            ), feedback_scores_final AS (
                SELECT workspace_id, project_id, entity_id, name,
                       IF(length(entries) = 1, entries[1].1, toDecimal64(arrayAvg(arrayMap(e -> e.1, entries)), 9)) AS value
                FROM feedback_scores_grouped
            )
            <if(feedback_scores_empty_filters)>
            , fsc AS (SELECT entity_id, COUNT(entity_id) AS feedback_scores_count
                 FROM feedback_scores_final
                 GROUP BY entity_id
                 HAVING <feedback_scores_empty_filters>
            )
            <endif>
            , spans_final AS (
                SELECT id, project_id
                FROM spans final
                <if(feedback_scores_empty_filters)>
                LEFT JOIN fsc ON fsc.entity_id = spans.id
                <endif>
                WHERE project_id = :project_id
                AND workspace_id = :workspace_id
                <if(uuid_from_time)> AND id >= :uuid_from_time
                    AND (toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1)))
                        >= (toDate32(UUIDv7ToDateTime(toUUID(:uuid_from_time), 'UTC')) - toIntervalDay(toDayOfWeek(UUIDv7ToDateTime(toUUID(:uuid_from_time), 'UTC'), 1))) <endif>
                <if(uuid_to_time)> AND id \\<= :uuid_to_time
                    AND (toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1)))
                        \\<= (toDate32(UUIDv7ToDateTime(toUUID(:uuid_to_time), 'UTC')) - toIntervalDay(toDayOfWeek(UUIDv7ToDateTime(toUUID(:uuid_to_time), 'UTC'), 1))) <endif>
                <if(trace_id)> AND trace_id = :trace_id <endif>
                <if(type)> AND type = :type <endif>
                <if(filters)> AND <filters> <endif>
                <if(search_text)> AND <search_text> <endif>
                <if(trace_span_weeks_bound || project_span_weeks_bound)>
                AND toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1))) IN (
                    SELECT DISTINCT id_week FROM span_weeks
                    WHERE workspace_id = :workspace_id AND project_id = :project_id
                    <if(uuid_from_time)> AND id_week >= toYYYYMMDD(toDate32(UUIDv7ToDateTime(toUUID(:uuid_from_time), 'UTC')) - toIntervalDay(toDayOfWeek(UUIDv7ToDateTime(toUUID(:uuid_from_time), 'UTC'), 1)))<endif>
                    <if(uuid_to_time)> AND id_week \\<= toYYYYMMDD(toDate32(UUIDv7ToDateTime(toUUID(:uuid_to_time), 'UTC')) - toIntervalDay(toDayOfWeek(UUIDv7ToDateTime(toUUID(:uuid_to_time), 'UTC'), 1)))<endif>
                    <if(trace_id)> AND trace_id = :trace_id<endif>)
                <elseif(spans_partitioned && search_text)>
                AND toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1))) IN (
                    SELECT DISTINCT toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1)))
                    FROM spans
                    WHERE workspace_id = :workspace_id AND project_id = :project_id
                    <if(uuid_from_time)> AND id >= :uuid_from_time<endif>
                    <if(uuid_to_time)> AND id \\<= :uuid_to_time<endif>
                    <if(trace_id)> AND trace_id = :trace_id<endif>)
                <endif>
                <if(feedback_scores_filters)>
                AND id in (
                    SELECT entity_id
                    FROM feedback_scores_final
                    GROUP BY entity_id
                    HAVING <feedback_scores_filters>
                )
                <endif>
                <if(feedback_scores_empty_filters)>
                AND fsc.feedback_scores_count = 0
                <endif>
            ),
            <else>
            WITH
            <endif>
            span_fs AS (
                <if(has_legacy_scores)>
                SELECT project_id, entity_id, name, value,
                       feedback_scores.last_updated_by AS author
                FROM feedback_scores FINAL
                WHERE entity_type = 'span'
                  AND workspace_id = :workspace_id
                  AND project_id = :project_id
                  <if(uuid_from_time)> AND entity_id >= :uuid_from_time <endif>
                  <if(uuid_to_time)> AND entity_id \\<= :uuid_to_time <endif>
                  <if(filters_present)> AND entity_id IN (SELECT id FROM spans_final) <endif>
                UNION ALL
                <endif>
                SELECT project_id, entity_id, name, value, author
                FROM authored_feedback_scores FINAL
                WHERE entity_type = 'span'
                  AND workspace_id = :workspace_id
                  AND project_id = :project_id
                  <if(uuid_from_time)> AND entity_id >= :uuid_from_time <endif>
                  <if(uuid_to_time)> AND entity_id \\<= :uuid_to_time <endif>
                  <if(filters_present)> AND entity_id IN (SELECT id FROM spans_final) <endif>
            ), span_fs_per_name AS (
                SELECT project_id, entity_id, name, avg(value) AS value
                FROM span_fs GROUP BY project_id, entity_id, name
            ), span_fs_per_project AS (
                SELECT project_id, name, avg(value) AS value
                FROM span_fs_per_name GROUP BY project_id, name
            )
            SELECT project_id,
                   mapFromArrays(groupArray(name), groupArray(value)) AS feedback_scores
            FROM span_fs_per_project
            GROUP BY project_id
            SETTINGS log_comment = '<log_comment>'
            ;
            """;

    /**
     * Deliberately not bound by {@code span_weeks}, unlike the other trace-keyed reads (see
     * {@link #SELECT_BY_TRACE_IDS}). Its ids feed the trace-delete cascade, and the index has no fallback, so a span
     * whose week is not indexed, as after a partition import, which bypasses {@code span_weeks_mv} until a backfill,
     * would be left behind by the delete. Correctness wins on a write path that is not user-latency critical.
     */
    public static final String SELECT_SPAN_IDS_BY_TRACE_ID = """
            SELECT
                  DISTINCT id
            FROM spans
            WHERE trace_id IN :trace_ids
            AND workspace_id = :workspace_id
            AND project_id = :project_id
            SETTINGS log_comment = '<log_comment>'
            ;
            """;

    /** Carries the {@code span_weeks} bound of the traces, see {@link #SELECT_BY_TRACE_IDS}. */
    private static final String SELECT_USAGE_NODES_BY_TRACE_IDS = """
            SELECT
                id,
                parent_span_id,
                arrayExists(tokens -> tokens > 0, mapValues(usage)) AS has_usage
            FROM spans
            WHERE workspace_id = :workspace_id
            AND project_id = :project_id
            AND trace_id IN :trace_ids
            <if(span_weeks_bound)>AND toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1))) IN (SELECT id_week FROM span_weeks WHERE workspace_id = :workspace_id AND trace_id IN :trace_ids)<endif>
            ORDER BY (workspace_id, project_id, trace_id, id) DESC, last_updated_at DESC
            LIMIT 1 BY id
            SETTINGS log_comment = '<log_comment>'
            ;
            """;

    /**
     * Previous-day span counts per workspace, at project granularity so that
     * {@link DemoDataExclusionUtils#foldByWorkspace} can drop demo projects and re-aggregate in Java.
     *
     * <p><b>The demo-project exclusion must not render into this query text.</b> It used to, as an inline
     * {@code project_id NOT IN [...]} literal holding one UUID per demo project across all workspaces. One demo
     * project is created per signup, so that literal grows without bound, and a {@code Distributed} table re-parses
     * the query text per shard — on {@code traces} that is what eventually pushed the equivalent queries past
     * {@code max_execution_time}, after which the daily counts silently stopped being produced, because the callers
     * consuming them cannot tell an empty result from a failed one. Keeping the text constant is what makes growth
     * in the demo set unable to reintroduce that; see {@link DemoDataExclusionUtils}.
     *
     * <p><b>No {@code id_at} week bound, deliberately.</b> See {@link #SPAN_DAILY_COUNT_BY_WORKSPACE_PROJECT_USER}.
     */
    private static final String SPAN_DAILY_COUNT_BY_WORKSPACE_PROJECT = """
            SELECT
                 workspace_id,
                 project_id,
                 COUNT(DISTINCT id) AS span_count
             FROM spans
             WHERE created_at BETWEEN toStartOfDay(yesterday()) AND toStartOfDay(today())
             GROUP BY workspace_id, project_id
            SETTINGS log_comment = '<log_comment>'
            ;
            """;

    /**
     * Previous-day span counts per workspace, project and user. Serves both the BI events — which
     * {@link DemoDataExclusionUtils#foldByWorkspaceAndUser} re-aggregates by workspace and user — and the
     * per-project usage breakdown, which reports the rows as they come back and only drops the demo projects. One
     * text, two log comments, so the two consumers stay distinguishable in {@code system.query_log}. Same constraint
     * on the query text as {@link #SPAN_DAILY_COUNT_BY_WORKSPACE_PROJECT}.
     *
     * <p><b>No {@code id_at} week bound, by decision rather than omission (OPIK-8375).</b> Once {@code spans} is
     * partitioned weekly on {@code id_at} this opens parts in every partition, which is expensive, and a bound is
     * derivable in principle: the window is on {@code created_at}, so with UUIDv7 ingestion validation enforcing
     * that every id's embedded timestamp sits within {@link com.comet.opik.infrastructure.UuidValidationConfig}'s
     * window of ingest, {@code id_at} would fall within that window of {@code created_at} too.
     *
     * <p>It is rejected because that premise is a runtime setting, not an invariant, and this is a billing count —
     * a bound that drops rows under-bills silently, the exact failure this query set exists to avoid. Validation has
     * a kill-switch and an audit mode that deliberately admits out-of-window ids; its window is operator-tunable up
     * to 45 days, with a wider per-workspace bypass on top; and none of it applies to rows already written. A bound
     * would therefore have to be correct for whatever configuration was in force when each row was ingested, which
     * nothing in a query over a past day can know. Widening it to the maximum does not rescue it, since the
     * kill-switch and audit mode void it at any width. The partition cost is answered by reducing the partition
     * count instead.
     */
    private static final String SPAN_DAILY_COUNT_BY_WORKSPACE_PROJECT_USER = """
            SELECT
                 workspace_id,
                 project_id,
                 created_by AS user,
                 COUNT(DISTINCT id) AS span_count
             FROM spans
             WHERE created_at BETWEEN toStartOfDay(yesterday()) AND toStartOfDay(today())
             GROUP BY workspace_id, project_id, created_by
            SETTINGS log_comment = '<log_comment>'
            ;
            """;

    /**
     * What a batch update prices each span from, read as {@link #BULK_UPDATE} reads the row it writes over. Of the
     * metadata it reads only the keys pricing reads, into {@link #PRICING_METADATA_COLUMNS}, so a span's whole metadata
     * never reaches the service. Carries the {@code <id_weeks>} bound — see {@link #SELECT_TARGET_PROJECTS_FOR_SPANS}.
     */
    static final String SELECT_PRICING_INPUTS_BY_IDS = """
            SELECT
                id,
                model,
                provider,
                usage,
                JSONExtractRaw(metadata, 'model') AS metadata_model,
                JSONExtractRaw(metadata, 'cost') AS metadata_cost,
                total_estimated_cost,
                total_estimated_cost_version
            FROM spans
            WHERE id IN :ids AND workspace_id = :workspace_id
            <if(id_weeks)>AND toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1))) IN :id_weeks<endif>
            ORDER BY (workspace_id, project_id, trace_id, id) DESC, last_updated_at DESC
            LIMIT 1 BY id
            SETTINGS log_comment = '<log_comment>'
            ;
            """;

    /**
     * The {@code spans} read carries the {@code <id_weeks>} bound — see {@link #SELECT_TARGET_PROJECTS_FOR_SPANS}.
     * <p>
     * With {@code <priced_spans>}, each span gets its own cost and version from the parallel {@code :priced_*} arrays,
     * found by its id; a span missing from them keeps its stored ones. A blank priced cost writes only the version, and
     * {@code short_circuit_function_evaluation = 'force_enable'} keeps {@code toDecimal128} off the rows it skips.
     */
    private static final String BULK_UPDATE = """
            INSERT INTO spans (
                id,
                project_id,
                workspace_id,
                trace_id,
                parent_span_id,
                name,
                type,
                start_time,
                end_time,
                input,
                output,
                metadata,
                model,
                provider,
                total_estimated_cost,
                total_estimated_cost_version,
                tags,
                usage,
                error_info,
                created_at,
                created_by,
                last_updated_by,
                truncation_threshold,
                input_slim,
                output_slim,
                ttft,
                source,
                environment
            )
            SELECT
                stored_span.id,
                stored_span.project_id,
                stored_span.workspace_id,
                stored_span.trace_id,
                stored_span.parent_span_id,
                <if(name)> :name <else> stored_span.name <endif> as name,
                <if(type)> :type <else> stored_span.type <endif> as type,
                stored_span.start_time,
                <if(end_time)> parseDateTime64BestEffort(:end_time, 9) <else> stored_span.end_time <endif> as end_time,
                <if(input)> payload.input <else> stored_span.input <endif> as input,
                <if(output)> payload.output <else> stored_span.output <endif> as output,
                <if(metadata)> payload.metadata <else> stored_span.metadata <endif> as metadata,
                <if(model)> :model <else> stored_span.model <endif> as model,
                <if(provider)> :provider <else> stored_span.provider <endif> as provider,
                <if(total_estimated_cost)> toDecimal128(:total_estimated_cost, 12) <elseif(priced_spans)> if(notEmpty(stored_span.priced_cost), toDecimal128(stored_span.priced_cost, 12), stored_span.total_estimated_cost) <else> stored_span.total_estimated_cost <endif> as total_estimated_cost,
                <if(total_estimated_cost_version)> :total_estimated_cost_version <elseif(priced_spans)> if(stored_span.priced_index > 0, arrayElement(:priced_versions, stored_span.priced_index), stored_span.total_estimated_cost_version) <else> stored_span.total_estimated_cost_version <endif> as total_estimated_cost_version,
                """
            + TagOperations.tagUpdateFragment("stored_span.tags")
            + """
                        as tags,
                        <if(usage)> CAST((:usage_keys, :usage_values), 'Map(String, Int64)') <else> stored_span.usage <endif> as usage,
                        <if(error_info)> :error_info <else> stored_span.error_info <endif> as error_info,
                        stored_span.created_at,
                        stored_span.created_by,
                        :user_name as last_updated_by,
                        :truncation_threshold,
                        <if(input)> payload.input_slim <else> stored_span.input_slim <endif> as input_slim,
                        <if(output)> payload.output_slim <else> stored_span.output_slim <endif> as output_slim,
                        <if(ttft)> :ttft <else> stored_span.ttft <endif> as ttft,
                        stored_span.source,
                        <if(environment)> :environment <else> stored_span.environment <endif> as environment
                    FROM input('input String, output String, metadata String, input_slim String, output_slim String') AS payload
                    CROSS JOIN (
                        SELECT *<if(priced_spans)>, indexOf(:priced_ids, toString(id)) AS priced_index, arrayElement(:priced_costs, priced_index) AS priced_cost<endif>
                        FROM spans
                        WHERE id IN :ids AND workspace_id = :workspace_id
                        <if(id_weeks)>AND toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1))) IN :id_weeks<endif>
                        ORDER BY (workspace_id, project_id, trace_id, id) DESC, last_updated_at DESC
                        LIMIT 1 BY id
                    ) AS stored_span
                    SETTINGS log_comment = '<log_comment>', short_circuit_function_evaluation = 'force_enable'
                    FORMAT Values (:input, :output, :metadata, :input_slim, :output_slim)
                    """;

    /**
     * Sort mapping applied under {@code spanColumnsNonNullable}: {@code nullIf} restores an absent (epoch)
     * {@code end_time} to {@code NULL} so it sorts last in ASC like a Nullable column did. Mirrors the trace-side
     * mapping; {@code duration} needs no entry — ClickHouse sorts {@code NaN} like {@code NULL}.
     */
    private static final Map<String, String> SORT_FIELD_MAPPING_END_TIME_SENTINEL = Map.of(
            SortableFields.END_TIME, "nullIf(end_time, toDateTime64('1970-01-01 00:00:00.000', 9))");

    private final @NonNull ConnectionFactory connectionFactory;
    private final @NonNull FilterQueryBuilder filterQueryBuilder;
    private final @NonNull SpanSortingFactory sortingFactory;
    private final @NonNull SortingQueryBuilder sortingQueryBuilder;
    private final @NonNull OpikConfiguration configuration;
    private final @NonNull WorkspacesService workspacesService;
    private final @NonNull JsonEachRowBulkInsert jsonBulkInsert;
    private final @NonNull InstantToUUIDMapper instantToUUIDMapper;

    @WithSpan
    public Mono<Void> insert(@NonNull Span span, @NonNull PriceLayers priceLayers) {
        return Mono.from(connectionFactory.create())
                .flatMapMany(connection -> insert(span, connection, priceLayers))
                .then();
    }

    @WithSpan
    public Mono<Long> batchInsert(List<Span> spans, @NonNull PriceLayers priceLayers) {

        Preconditions.checkArgument(CollectionUtils.isNotEmpty(spans), "Spans list must not be empty");

        return insertJsonEachRow(spans, priceLayers);
    }

    /**
     * Span rows streamed as JSONEachRow through the v2 client. Replaced an R2DBC insert that bound 27
     * named parameters per row. See {@link SpanJsonRowMapper} for the per-column notes.
     */
    private Mono<Long> insertJsonEachRow(List<Span> spans, PriceLayers priceLayers) {
        return makeMonoContextAware((userName, workspaceId) -> {
            // One value for the whole batch, rendered once rather than per row. makeMonoContextAware is
            // deferContextual, so this already runs on subscription and again on a resubscription.
            String nowForBatch = Instant.now().toString();

            // Resolved here, not in the mapper: pricing belongs to this DAO, and the prices were loaded once for
            // the whole batch before the rows are mapped. The pricer resolves each of the batch's models once.
            var pricer = CostService.batchPricer(priceLayers, PriceLookupCaller.SPAN);
            boolean nonNullable = spanColumnsNonNullable();
            int truncationSize = configuration.getResponseFormatting().getTruncationSize();
            return jsonBulkInsert.insert(
                    SPANS_TABLE,
                    getLogComment("batch_insert_spans", workspaceId, userName, spans.size()),
                    spans,
                    span -> {
                        var cost = costOf(span, pricer);

                        return SpanJsonRowMapper.toJsonRow(span, userName, workspaceId, nowForBatch, cost.cost(),
                                cost.version(), nonNullable, truncationSize);
                    });
        });
    }

    private Publisher<? extends Result> insert(Span span, Connection connection, PriceLayers priceLayers) {
        return makeFluxContextAware((userName, workspaceId) -> {
            var template = newInsertTemplate(workspaceId, userName);
            var idWeeks = idWeeks(Set.of(span.id()));
            idWeeks.ifPresent(_ -> template.add("id_weeks", true));
            if (span.totalEstimatedCost() != null) {
                template.add("cost_from_client", true);
            }
            var statement = connection.createStatement(template.render())
                    .bind("id", span.id())
                    .bind("project_id", span.projectId())
                    .bind("trace_id", span.traceId())
                    .bind("name", StringUtils.defaultIfBlank(span.name(), ""))
                    .bind("type", Objects.toString(span.type(), SpanType.UNKNOWN_VALUE))
                    .bind("start_time", span.startTime().toString())
                    .bind("model", StringUtils.defaultIfBlank(span.model(), ""))
                    .bind("provider", StringUtils.defaultIfBlank(span.provider(), ""));
            StreamedPayload.bind(statement, span.input(), span.output(),
                    Objects.toString(span.metadata(), ""));
            if (span.parentSpanId() != null) {
                statement.bind("parent_span_id", span.parentSpanId());
            } else {
                statement.bind("parent_span_id", "");
            }
            idWeeks.ifPresent(weeks -> statement.bind("id_weeks", weeks));
            bindEpochSentinel(statement, "end_time", span.endTime());

            if (span.tags() != null) {
                statement.bind("tags", span.tags().toArray(String[]::new));
            } else {
                statement.bind("tags", new String[]{});
            }
            if (span.usage() != null) {

                Stream.Builder<String> keys = Stream.builder();
                Stream.Builder<Integer> values = Stream.builder();

                span.usage().forEach((key, value) -> {
                    if (Objects.nonNull(value)) {
                        keys.add(key);
                        values.add(value);
                    }
                });

                statement.bind("usage_keys", keys.build().toArray(String[]::new));
                statement.bind("usage_values", values.build().toArray(Integer[]::new));
            } else {
                statement.bind("usage_keys", new String[]{});
                statement.bind("usage_values", new Integer[]{});
            }

            if (span.errorInfo() != null) {
                statement.bind("error_info", JsonUtils.readTree(span.errorInfo()).toString());
            } else {
                statement.bind("error_info", "");
            }

            TruncationUtils.bindTruncationThreshold(statement, "truncation_threshold", configuration);

            bindCost(span, statement, "", priceLayers);

            bindNanSentinel(statement, "ttft", span.ttft());

            statement.bind("source", span.source() == null
                    ? Source.UNKNOWN_VALUE
                    : span.source().getValue());

            statement.bind("environment", StringUtils.defaultString(span.environment()));

            bindUserNameAndWorkspace(statement, userName, workspaceId);

            Segment segment = startSegment("spans", "Clickhouse", "insert");

            return Flux.from(statement.execute())
                    .doFinally(signalType -> endSegment(segment));
        });
    }

    private boolean spanColumnsNonNullable() {
        return configuration.getDatabaseAnalyticsDataModel().spanColumnsNonNullable();
    }

    /**
     * Binds the physical table a span <b>mutation</b> must target, and the <b>only</b> place that name is decided.
     * <p>
     * While the sharding-readiness wrap is live, {@code spans} is a {@code Distributed} table that rejects mutations
     * (code 36 / 48), so every {@code DELETE} / {@code ALTER} / {@code OPTIMIZE} must target the {@code spans_local}
     * shard instead; while it is off, {@code spans} is still a {@code MergeTree} where deletes work directly.
     * Resolving here keeps the mutation templates topology-agnostic
     * ({@code DELETE FROM <spans_mutation_table>}) and leaves exactly one line to audit, rather than a two-branch
     * conditional repeated in every template where a correct new mutation would be a matter of remembering to copy the
     * branch. {@code SpanMutationRoutingArchTest} enforces both halves: no other code unit may read the wrap flag, and
     * no mutation SQL may spell either table name out.
     * <p>
     * Reads and inserts are deliberately not routed through this: they always go to {@code spans}, which is the
     * {@code Distributed} wrapper post-cutover and the {@code MergeTree} before it, and is correct either way.
     * <p>
     * Liquibase migrations split by kind instead: {@code DELETE} / {@code MATERIALIZE COLUMN} / {@code ADD INDEX} /
     * {@code MODIFY TTL} target {@code spans_local} only, but {@code ADD}/{@code DROP}/{@code MODIFY COLUMN} must
     * target <b>both</b> {@code spans_local} and {@code spans} — the wrapper takes them as metadata-only, and skipping
     * it leaves reads unable to see the column (code 47).
     * <p>
     * The cluster is single-shard today and {@code spans_local} is a {@code ReplicatedMergeTree}, so a lightweight
     * delete fans out to every replica via the replication log and reaches every matching row — no {@code ON CLUSTER}
     * needed (no DAO uses it). Only activating sharding, a separate and deferred effort, makes a delete issued on one
     * shard miss rows on the others.
     */
    private void selectSpansMutationTable(ST template) {
        template.add("spans_mutation_table",
                configuration.getDatabaseAnalyticsDataModel().spansDistributedWrapEnabled()
                        ? SPANS_LOCAL_TABLE
                        : SPANS_TABLE);
    }

    /**
     * Binds a {@code DateTime64} write parameter, applying the epoch sentinel for an absent value once the column is
     * non-nullable (a {@code null} bind would be rejected); while still Nullable an absent value binds {@code null}.
     * The span sibling of the trace-side helper.
     */
    private void bindEpochSentinel(Statement statement, String parameter, Instant value) {
        if (spanColumnsNonNullable()) {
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
        if (spanColumnsNonNullable()) {
            statement.bind(parameter, nullToNaN(value));
        } else if (value != null) {
            statement.bind(parameter, value);
        } else {
            statement.bindNull(parameter, Double.class);
        }
    }

    /**
     * Reads a {@code DateTime64} column, translating the epoch sentinel to {@code null} only once the columns are
     * non-nullable. While still {@code Nullable} the value is returned as-is so a legitimate epoch timestamp is
     * preserved (the column distinguishes it from {@code null}). Symmetric with the flag-gated write binding.
     */
    private Instant readEpochSentinel(Set<SpanField> exclude, SpanField field, Row row, String fieldName) {
        var value = getValue(exclude, field, row, fieldName, Instant.class);
        return spanColumnsNonNullable() ? epochToNull(value) : value;
    }

    /**
     * Reads a {@code Float64} column and maps the {@code NaN} sentinel to {@code null}. No flag is needed (unlike
     * {@code end_time}): neither {@code duration} (materialized, never {@code NaN} today) nor {@code ttft} (cannot
     * arrive as {@code NaN} via JSON) is ever {@code NaN} while the column is still {@code Nullable}, so the
     * translation is always a no-op today and correct once the column is non-nullable.
     */
    private Double readNanSentinel(Set<SpanField> exclude, SpanField field, Row row, String fieldName) {
        return nanToNull(getValue(exclude, field, row, fieldName, Double.class));
    }

    private ST newInsertTemplate(String workspaceId, String userName) {
        return getSTWithLogComment(INSERT, "insert_span", workspaceId, userName, "");
    }

    @WithSpan
    public Mono<Long> update(@NonNull UUID id, @NonNull SpanUpdate spanUpdate, Span existingSpan,
            @NonNull PriceLayers priceLayers) {
        return Mono.from(connectionFactory.create())
                .flatMapMany(connection -> update(id, spanUpdate, connection, existingSpan, priceLayers))
                .flatMap(Result::getRowsUpdated)
                .reduce(0L, Long::sum);
    }

    @WithSpan
    public Mono<Long> partialInsert(@NonNull UUID id, @NonNull UUID projectId, @NonNull SpanUpdate spanUpdate,
            @NonNull PriceLayers priceLayers) {
        // The span's create can still bring the client's own cost, and INSERT keeps a stored cost over it.
        var cost = costToWrite(spanUpdate, false,
                CostService.batchPricer(priceLayers, PriceLookupCaller.SPAN).withoutFullNamePrices());
        return Mono.from(connectionFactory.create())
                .flatMapMany(connection -> makeFluxContextAware((userName, workspaceId) -> {
                    var template = newUpdateTemplate(spanUpdate, PARTIAL_INSERT, cost, "partial_insert_span",
                            workspaceId, userName);
                    var idWeeks = idWeeks(Set.of(id));
                    idWeeks.ifPresent(_ -> template.add("id_weeks", true));

                    var statement = connection.createStatement(template.render());

                    statement.bind("id", id);
                    idWeeks.ifPresent(weeks -> statement.bind("id_weeks", weeks));
                    statement.bind("project_id", projectId);
                    statement.bind("trace_id", spanUpdate.traceId());

                    if (spanUpdate.parentSpanId() != null) {
                        statement.bind("parent_span_id", spanUpdate.parentSpanId());
                    } else {
                        statement.bind("parent_span_id", "");
                    }

                    bindUpdateParams(spanUpdate, statement, cost);

                    // PARTIAL_INSERT builds the full new_span row, so end_time/ttft are referenced unconditionally and
                    // must always be bound (sentinel or null for an absent value) — unlike the conditional UPDATE
                    // keep-column path.
                    bindEpochSentinel(statement, "end_time", spanUpdate.endTime());
                    bindNanSentinel(statement, "ttft", spanUpdate.ttft());

                    // 'unknown' is also what the merge above treats as "no source supplied".
                    statement.bind("source", spanUpdate.source() == null
                            ? Source.UNKNOWN_VALUE
                            : spanUpdate.source().getValue());

                    bindUserNameAndWorkspace(statement, userName, workspaceId);

                    Segment segment = startSegment("spans", "Clickhouse", "partial_insert");

                    return Flux.from(statement.execute())
                            .doFinally(signalType -> endSegment(segment));
                }))
                .flatMap(Result::getRowsUpdated)
                .reduce(0L, Long::sum);
    }

    private Publisher<? extends Result> update(UUID id, SpanUpdate spanUpdate, Connection connection,
            Span existingSpan, PriceLayers priceLayers) {
        // Priced once, so the SQL names the cost columns exactly when the binder binds them. The stored values fill in
        // the pricing only: written back, the stored metadata would carry the provider its read adds.
        var cost = costToWrite(withStoredPricingInputs(spanUpdate, existingSpan), isManualCost(existingSpan),
                priceLayers);
        return makeFluxContextAware((userName, workspaceId) -> {
            var template = newUpdateTemplate(spanUpdate, UPDATE, cost, "update_span", workspaceId, userName);
            var idWeeks = idWeeks(Set.of(id));
            idWeeks.ifPresent(_ -> template.add("id_weeks", true));
            var statement = connection.createStatement(template.render());
            statement.bind("id", id);
            idWeeks.ifPresent(weeks -> statement.bind("id_weeks", weeks));

            bindUpdateParams(spanUpdate, statement, cost);

            bindUserNameAndWorkspace(statement, userName, workspaceId);

            Segment segment = startSegment("spans", "Clickhouse", "update");

            return Flux.from(statement.execute())
                    .doFinally(signalType -> endSegment(segment));
        });
    }

    private void bindUpdateParams(SpanUpdate spanUpdate, Statement statement, Optional<SpanCost> cost) {
        if (StringUtils.isNotBlank(spanUpdate.name())) {
            statement.bind("name", spanUpdate.name());
        }
        Optional.ofNullable(spanUpdate.type())
                .ifPresent(type -> statement.bind("type", type.toString()));
        bindStreamedPayload(spanUpdate, statement);
        Optional.ofNullable(spanUpdate.tags())
                .ifPresent(tags -> statement.bind("tags", tags.toArray(String[]::new)));
        Optional.ofNullable(spanUpdate.usage())
                .ifPresent(usage -> bindUsage(statement, usage));
        Optional.ofNullable(spanUpdate.endTime())
                .ifPresent(endTime -> statement.bind("end_time", endTime.toString()));
        if (StringUtils.isNotBlank(spanUpdate.model())) {
            statement.bind("model", spanUpdate.model());
        }
        if (StringUtils.isNotBlank(spanUpdate.provider())) {
            statement.bind("provider", spanUpdate.provider());
        }
        Optional.ofNullable(spanUpdate.errorInfo())
                .ifPresent(errorInfo -> statement.bind("error_info", JsonUtils.readTree(errorInfo).toString()));

        cost.ifPresent(spanCost -> {
            if (spanCost.cost() != null) {
                statement.bind("total_estimated_cost", spanCost.cost().toString());
            }
            statement.bind("total_estimated_cost_version", spanCost.version());
        });

        TruncationUtils.bindTruncationThreshold(statement, "truncation_threshold", configuration);

        Optional.ofNullable(spanUpdate.ttft())
                .ifPresent(ttft -> statement.bind("ttft", ttft));

        Optional.ofNullable(spanUpdate.source())
                .ifPresent(source -> statement.bind("source", source.getValue()));

        Optional.ofNullable(spanUpdate.environment())
                .ifPresent(environment -> statement.bind("environment", environment));
    }

    private void bindStreamedPayload(SpanUpdate spanUpdate, Statement statement) {
        StreamedPayload.bind(statement, spanUpdate.input(), spanUpdate.output(),
                Objects.toString(spanUpdate.metadata(), null));
    }

    private ST newUpdateTemplate(SpanUpdate spanUpdate, String sql, Optional<SpanCost> cost, String queryName,
            String workspaceId, String userName) {
        var template = getSTWithLogComment(sql, queryName, workspaceId, userName, "");
        if (StringUtils.isNotBlank(spanUpdate.name())) {
            template.add("name", spanUpdate.name());
        }
        Optional.ofNullable(spanUpdate.type())
                .ifPresent(type -> template.add("type", type.toString()));
        Optional.ofNullable(spanUpdate.input())
                .ifPresent(input -> template.add("input", input.toString()));
        Optional.ofNullable(spanUpdate.output())
                .ifPresent(output -> template.add("output", output.toString()));
        Optional.ofNullable(spanUpdate.tags())
                .ifPresent(tags -> template.add("tags", tags.toString()));
        Optional.ofNullable(spanUpdate.metadata())
                .ifPresent(metadata -> template.add("metadata", metadata.toString()));
        if (StringUtils.isNotBlank(spanUpdate.model())) {
            template.add("model", spanUpdate.model());
        }
        if (StringUtils.isNotBlank(spanUpdate.provider())) {
            template.add("provider", spanUpdate.provider());
        }
        Optional.ofNullable(spanUpdate.endTime())
                .ifPresent(endTime -> template.add("end_time", endTime.toString()));
        Optional.ofNullable(spanUpdate.usage())
                .ifPresent(usage -> template.add("usage", usage.toString()));
        Optional.ofNullable(spanUpdate.errorInfo())
                .ifPresent(errorInfo -> template.add("error_info", JsonUtils.readTree(errorInfo).toString()));

        cost.ifPresent(spanCost -> {
            if (spanCost.cost() != null) {
                template.add("total_estimated_cost", "total_estimated_cost");
            }
            template.add("total_estimated_cost_version", "total_estimated_cost_version");
        });
        Optional.ofNullable(spanUpdate.ttft())
                .ifPresent(ttft -> template.add("ttft", ttft));
        Optional.ofNullable(spanUpdate.source())
                .ifPresent(source -> template.add("source", source.getValue()));
        Optional.ofNullable(spanUpdate.environment())
                .ifPresent(environment -> template.add("environment", environment));
        return template;
    }

    @WithSpan
    public Mono<Span> getById(@NonNull UUID id) {
        log.info("Getting span by id '{}'", id);
        return Mono.deferContextual(ctx -> getByIds(Set.of(id))
                .index()
                .reduce((current, next) -> Tuples.of(next.getT1(),
                        LATEST_SPAN_ORDER.compare(current.getT2(), next.getT2()) >= 0 ? current.getT2() : next.getT2()))
                .doOnNext(lastIndexed -> logFanOut(lastIndexed.getT1() + 1, id,
                        ctx.getOrDefault(RequestContext.WORKSPACE_ID, "unknown")))
                .map(Tuple2::getT2));
    }

    /**
     * The rows returned for a single span id are reduced to at most one {@link Span} as they stream, keeping the
     * current pick and the last row's index. The by-ids query dedups per {@code (workspace_id, project_id, id)}, so a
     * span id written under more than one project returns one row per project; a strict single-item reducer throws
     * {@code IndexOutOfBoundsException} ("Source emitted more than one item"), which surfaces as a 500. The latest write
     * wins, as it does within a project, the project id breaks a tie so repeated reads return the same span, and the
     * fan-out is logged once per read so the duplication stays visible.
     */
    private static void logFanOut(long rows, UUID id, String workspaceId) {
        if (rows > 1) {
            log.warn("Span get-by-id fanned out, returning the latest. rows '{}', workspaceId '{}', spanId '{}'",
                    rows, workspaceId, id);
        }
    }

    @WithSpan
    public Mono<Span> getOnlySpanDataById(@NonNull UUID id, @NonNull UUID projectId) {
        log.info("Getting span by id '{}'", id);
        return Mono.from(connectionFactory.create())
                .flatMapMany(connection -> makeFluxContextAware((userName, workspaceId) -> {
                    var template = getSTWithLogComment(SELECT_ONLY_SPAN_BY_ID, "get_only_span_by_id", workspaceId,
                            userName, "");
                    var idWeeks = idWeeks(Set.of(id));
                    idWeeks.ifPresent(_ -> template.add("id_weeks", true));
                    var statement = connection.createStatement(template.render())
                            .bind("id", id)
                            .bind("project_id", projectId)
                            .bind("workspace_id", workspaceId);
                    idWeeks.ifPresent(weeks -> statement.bind("id_weeks", weeks));

                    Segment segment = startSegment("spans", "Clickhouse", "select_only_span_by_id");

                    return Flux.from(statement.execute())
                            .doFinally(signalType -> endSegment(segment));
                }))
                .flatMap(this::mapToDto)
                .singleOrEmpty();
    }

    @WithSpan
    public Mono<Span> getPartialById(@NonNull UUID id) {
        log.info("Getting partial span by id '{}'", id);
        return Mono.from(connectionFactory.create())
                .flatMapMany(connection -> getPartialById(id, connection))
                .flatMap(this::mapToPartialDto)
                .singleOrEmpty();
    }

    private Publisher<? extends Result> getPartialById(UUID id, Connection connection) {
        return makeFluxContextAware((userName, workspaceId) -> {
            var template = getSTWithLogComment(SELECT_PARTIAL_BY_ID, "get_partial_span_by_id", workspaceId, userName,
                    "");
            var idWeeks = idWeeks(Set.of(id));
            idWeeks.ifPresent(_ -> template.add("id_weeks", true));
            var statement = connection.createStatement(template.render())
                    .bind("id", id)
                    .bind("workspace_id", workspaceId);
            idWeeks.ifPresent(weeks -> statement.bind("id_weeks", weeks));
            var segment = startSegment("spans", "Clickhouse", "get_partial_by_id");
            return Flux.from(statement.execute())
                    .doFinally(signalType -> endSegment(segment));
        });
    }

    @WithSpan
    public Flux<Span> getByTraceIds(@NonNull Set<UUID> traceIds) {
        if (traceIds.isEmpty()) {
            return Flux.empty();
        }

        log.info("Getting spans for '{}' traces", traceIds.size());

        return Mono.from(connectionFactory.create())
                .flatMapMany(connection -> makeFluxContextAware((userName, workspaceId) -> {
                    var template = getSTWithLogComment(SELECT_BY_TRACE_IDS, "get_spans_by_trace_ids", workspaceId,
                            userName,
                            traceIds.size());
                    addSpanWeeksBound(template);
                    var statement = connection.createStatement(template.render())
                            .bind("trace_ids", traceIds.toArray(new UUID[0]))
                            .bind("workspace_id", workspaceId);

                    Segment segment = startSegment("spans", "Clickhouse", "get_by_trace_ids");

                    return Flux.from(statement.execute())
                            .doFinally(signalType -> endSegment(segment));
                }))
                .flatMap(this::mapToDto);
    }

    /**
     * Cheap approximate size (bytes) of all spans across the given trace ids, used to route trace-thread
     * online scoring without materializing spans. Streaming aggregate — see
     * {@link #SELECT_SPANS_SIZE_BY_TRACE_IDS}. Returns 0 for an empty input or when no spans match.
     */
    public Mono<Long> getSpansSizeByTraceIds(Set<UUID> traceIds) {
        if (CollectionUtils.isEmpty(traceIds)) {
            return Mono.just(0L);
        }

        log.info("Getting spans size estimate for '{}' traces", traceIds.size());

        return Mono.from(connectionFactory.create())
                .flatMapMany(connection -> makeFluxContextAware((userName, workspaceId) -> {
                    var template = getSTWithLogComment(SELECT_SPANS_SIZE_BY_TRACE_IDS, "get_spans_size_by_trace_ids",
                            workspaceId, userName, "traces_size=%s".formatted(traceIds.size()));
                    addSpanWeeksBound(template);
                    var statement = connection.createStatement(template.render())
                            .bind("trace_ids", traceIds.toArray(new UUID[0]))
                            .bind("workspace_id", workspaceId);

                    Segment segment = startSegment("spans", "Clickhouse", "get_spans_size_by_trace_ids");

                    return Flux.from(statement.execute())
                            .doFinally(signalType -> endSegment(segment));
                }))
                .flatMap(result -> result.map((row, rowMetadata) -> {
                    var size = row.get("size_bytes", Long.class);
                    return size == null ? 0L : size;
                }))
                .reduce(0L, Long::sum);
    }

    private Mono<List<UUID>> getTargetProjectIdsForSpans(Set<UUID> ids) {
        return Mono.deferContextual(ctx -> {
            String workspaceId = ctx.get(RequestContext.WORKSPACE_ID);
            String userName = ctx.get(RequestContext.USER_NAME);

            return Mono.from(connectionFactory.create())
                    .flatMap(connection -> {
                        var template = getSTWithLogComment(SELECT_TARGET_PROJECTS_FOR_SPANS,
                                "get_target_project_ids_for_spans", workspaceId, userName, ids.size());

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

    @WithSpan
    public Flux<Span> getByIds(Set<UUID> ids) {
        if (CollectionUtils.isEmpty(ids)) {
            return Flux.empty();
        }

        log.info("Getting '{}' spans by IDs", ids.size());

        return getTargetProjectIdsForSpans(ids)
                .flatMapMany(targetProjectIds -> Mono.deferContextual(ctx -> {
                    String workspaceId = ctx.get(RequestContext.WORKSPACE_ID);
                    String userName = ctx.get(RequestContext.USER_NAME);

                    return Mono.from(connectionFactory.create())
                            .flatMap(connection -> {
                                var template = getSTWithLogComment(SELECT_BY_IDS, "get_spans_by_ids", workspaceId,
                                        userName,
                                        ids.size());

                                if (CollectionUtils.isNotEmpty(targetProjectIds)) {
                                    template.add("has_target_projects", true);
                                }

                                var idWeeks = idWeeks(ids);
                                idWeeks.ifPresent(_ -> template.add("id_weeks", true));

                                var statement = connection.createStatement(template.render())
                                        .bind("ids", ids.toArray(new UUID[0]));

                                if (CollectionUtils.isNotEmpty(targetProjectIds)) {
                                    statement.bind("target_project_ids", targetProjectIds.toArray(UUID[]::new));
                                }

                                idWeeks.ifPresent(weeks -> statement.bind("id_weeks", weeks));

                                Segment segment = startSegment("spans", "Clickhouse", "get_by_ids");

                                return makeMonoContextAware(bindWorkspaceIdToMono(statement))
                                        .doFinally(signalType -> endSegment(segment));
                            });
                }))
                .flatMap(this::mapToDto);
    }

    /**
     * Deletes the given spans within {@code projectId}, which is required: the delete is always scoped to the full
     * {@code (workspace_id, project_id, id)} sort-key prefix, never to {@code (workspace_id, id)} alone.
     * <p>
     * Chunked at {@code ANALYTICS_DELETE_BATCH_SIZE}, each chunk split into one {@code IN PARTITION} statement per
     * partition its ids resolve to (OPIK-8230) — possible here, unlike the retention sweeps, because the statement is
     * keyed on the span's <b>own</b> id, so {@link WeeklyPartitions} derives its partitions exactly.
     * <p>
     * <b>Ordering the ids before chunking is what keeps the statement count a sum rather than a product.</b> They
     * arrive in hash order, so chunking them directly puts every week the delete spans into every chunk, and each
     * chunk re-groups the same weeks: W weeks in C chunks would register W×C mutations where W would do, breaching
     * ClickHouse's {@code number_of_mutations_to_delay}/{@code number_of_mutations_to_throw} ceilings, which fail a
     * cascade rather than slow it. Ordered, each week is contiguous, so only a week split by a chunk boundary costs a
     * second statement. It also confines the unbounded fallback to the final chunk, since underivable ids sort last.
     * <p>
     * Returns the driver's update count, which is {@code 0} — ClickHouse reports no row count for a lightweight
     * delete — not a count of deleted rows, and no caller reads it. Each statement does wait for its mutation
     * ({@code lightweight_deletes_sync} defaults to {@code 2}), so a wide cascade's wall time is the sum of those
     * waits; lowering it would trade that for a window where a replica still serves deleted rows, and is not decided
     * here.
     * <p>
     * A statement failing part-way does not roll back the ones before it, and no {@code SpansDeleted} follows. The
     * deletion-events bridge is unaffected, since {@code SpanService.captureDeletions} runs first, and a durable retry
     * belongs with the trace-delete cascade, whose steps already strand each other the same way.
     */
    @WithSpan
    public Mono<Long> deleteByIds(Set<UUID> spanIds, @NonNull UUID projectId) {
        Preconditions.checkArgument(
                CollectionUtils.isNotEmpty(spanIds), "Argument 'spanIds' must not be empty");
        // Checked before the ids are stringified, so it holds whichever branch deleteBatch takes: the partitioned path
        // would otherwise read a null as "underivable", silently take the unbounded fallback, and only then NPE.
        Preconditions.checkArgument(spanIds.stream().noneMatch(Objects::isNull),
                "Argument 'spanIds' must not contain null ids");
        var segment = startSegment("spans", "Clickhouse", "delete_by_span_ids");

        return Mono.from(connectionFactory.create())
                .flatMapMany(connection -> Flux
                        .fromIterable(Lists.partition(orderedByIdAt(spanIds), ANALYTICS_DELETE_BATCH_SIZE))
                        .concatMap(batch -> deleteBatch(batch, projectId, connection)))
                .reduce(0L, Long::sum)
                .doFinally(_ -> endSegment(segment));
    }

    /**
     * The ids ordered by the timestamp their UUIDv7 embeds — the value {@link WeeklyPartitions} derives a partition
     * from, so one week's ids come out contiguous; see {@link #deleteByIds(Set, UUID)} for why that matters before
     * chunking. A non-UUIDv7 id sorts arbitrarily, which costs nothing: its chunk is rejected by the derivation and
     * takes the unbounded form whatever the order.
     */
    private static List<UUID> orderedByIdAt(Set<UUID> spanIds) {
        return spanIds.stream()
                .sorted(Comparator.comparingLong(id -> id.getMostSignificantBits() >>> 16))
                .toList();
    }

    /**
     * Deletes one chunk: one {@code IN PARTITION} statement per partition its ids resolve to, or a single unbounded
     * statement when they cannot all be derived, or when the target is not partitioned.
     * <p>
     * Sequential on purpose: bounded concurrency was measured and deferred (OPIK-8230).
     */
    private Flux<Long> deleteBatch(List<UUID> batch, UUID projectId, Connection connection) {
        // spanColumnsNonNullable doubles as "the mutation target is weekly-partitioned": the same cutover EXCHANGE
        // drops the Nullable(...) columns and puts the partitioned successor behind the name mutations target. Not the
        // wrap flag, which governs routing and is still false between the EXCHANGE and the wrap - reading that one
        // leaves production's deletes unpruned.
        var grouped = spanColumnsNonNullable()
                ? WeeklyPartitions.groupByPartition(batch)
                : Optional.<Map<Long, Set<UUID>>>empty();

        // For a far-future id the derivation also names the week a 32-bit id_at would wrap it to - load-bearing for
        // traces, whose successor carried a 32-bit id_at between 000101 and 000114, and dead weight here: legacy
        // `spans` is unpartitioned and spans_local_v2 was created DateTime64(0) at 000115. One no-op statement per
        // far-future id, kept rather than adding a per-family mode to a derivation shared with traces.
        return grouped
                .map(idsByPartition -> Flux.fromIterable(idsByPartition.entrySet())
                        .concatMap(entry -> executeDelete(List.copyOf(entry.getValue()), entry.getKey(), projectId,
                                connection)))
                .orElseGet(() -> executeDelete(batch, null, projectId, connection));
    }

    /**
     * Renders and executes one delete statement - unbounded when {@code partition} is null, scoped to it otherwise -
     * emitting the driver's update count, which is {@code 0}; see {@link #deleteByIds(Set, UUID)} for why.
     */
    private Flux<Long> executeDelete(List<UUID> ids, Long partition, UUID projectId, Connection connection) {
        return makeFluxContextAware((userName, workspaceId) -> {
            // project_id is in the log comment as well as in the statement: the statement's own copy sits after the
            // inlined id list, past where ClickHouse truncates query_log.query for a full chunk, so without this a
            // delete's largest statements are the ones that cannot be attributed.
            var template = getSTWithLogComment(DELETE_BY_IDS, "delete_spans_by_ids", workspaceId, userName,
                    "project_id=%s, ids_size=%s".formatted(projectId, ids.size()));
            selectSpansMutationTable(template);
            if (partition != null) {
                template.add("partition", partition);
            }

            var statement = connection.createStatement(template.render())
                    .bind("ids", ids.toArray(UUID[]::new))
                    .bind("workspace_id", workspaceId)
                    .bind("project_id", projectId);

            return Flux.from(statement.execute());
        }).flatMap(Result::getRowsUpdated);
    }

    private Publisher<Span> mapToDto(Result result) {
        return mapToDto(result, Set.of());
    }

    private <T> T getValue(Set<SpanField> exclude, SpanField field, Row row, String fieldName, Class<T> clazz) {
        if (exclude.contains(field) || !row.getMetadata().contains(fieldName)) {
            return null;
        }

        return row.get(fieldName, clazz);
    }

    private Publisher<Span> mapToDto(Result result, Set<SpanField> exclude) {

        return result.map((row, rowMetadata) -> mapRowToSpan(row, rowMetadata, exclude));
    }

    private Span mapRowToSpan(Row row, RowMetadata rowMetadata, Set<SpanField> exclude) {
        String provider = StringUtils.defaultIfBlank(
                getValue(exclude, SpanField.PROVIDER, row, SpanField.PROVIDER.getValue(), String.class), null);

        JsonNode metadata = getMetadataWithProvider(row, exclude, provider);
        String costVersion = StringUtils.defaultIfBlank(getValue(exclude, SpanField.TOTAL_ESTIMATED_COST_VERSION, row,
                "total_estimated_cost_version", String.class), null);

        return Span.builder()
                .id(row.get("id", UUID.class))
                .projectId(row.get("project_id", UUID.class))
                .traceId(row.get("trace_id", UUID.class))
                // Not an isBlank guard: on the partitioned successor the column is FixedString(36), whose empty
                // (root-span) value reaches Java NUL-padded, and NUL is not whitespace. See
                // SentinelTranslation#emptyUuidToNullableUuid.
                .parentSpanId(emptyUuidToNullableUuid(row.get("parent_span_id", String.class)))
                .name(StringUtils.defaultIfBlank(getValue(exclude, SpanField.NAME, row, "name", String.class),
                        null))
                .type(SpanType.fromString(getValue(exclude, SpanField.TYPE, row, "type", String.class)))
                .startTime(getValue(exclude, SpanField.START_TIME, row, "start_time", Instant.class))
                .endTime(readEpochSentinel(exclude, SpanField.END_TIME, row, "end_time"))
                .input(Optional.ofNullable(getValue(exclude, SpanField.INPUT, row, "input", String.class))
                        .filter(str -> !str.isBlank())
                        .map(value -> TruncationUtils.getJsonNodeOrTruncatedString(rowMetadata, "input_truncated",
                                row,
                                value))
                        .orElse(null))
                .output(Optional.ofNullable(getValue(exclude, SpanField.OUTPUT, row, "output", String.class))
                        .filter(str -> !str.isBlank())
                        .map(value -> TruncationUtils.getJsonNodeOrTruncatedString(rowMetadata, "output_truncated",
                                row,
                                value))
                        .orElse(null))
                .metadata(metadata)
                .model(StringUtils.defaultIfBlank(getValue(exclude, SpanField.MODEL, row, "model", String.class),
                        null))
                .provider(provider)
                .totalEstimatedCost(storedCostOf(
                        getValue(exclude, SpanField.TOTAL_ESTIMATED_COST, row, "total_estimated_cost",
                                BigDecimal.class),
                        costVersion))
                .totalEstimatedCostVersion(costVersion)
                .feedbackScores(Optional
                        .ofNullable(getValue(exclude, SpanField.FEEDBACK_SCORES, row, "feedback_scores_list",
                                List.class))
                        .filter(not(List::isEmpty))
                        .map(FeedbackScoreMapper::mapFeedbackScores)
                        .filter(not(List::isEmpty))
                        .orElse(null))
                .tags(Optional.ofNullable(getValue(exclude, SpanField.TAGS, row, "tags", String[].class))
                        .map(tags -> Arrays.stream(tags).collect(Collectors.toSet()))
                        .filter(set -> !set.isEmpty())
                        .orElse(null))
                .usage(UsageUtils.toIntegerUsage(getValue(exclude, SpanField.USAGE, row, "usage", Map.class)))
                .comments(Optional
                        .ofNullable(getValue(exclude, SpanField.COMMENTS, row, "comments", List[].class))
                        .map(CommentResultMapper::getComments)
                        .filter(not(List::isEmpty))
                        .orElse(null))
                .errorInfo(Optional
                        .ofNullable(getValue(exclude, SpanField.ERROR_INFO, row, "error_info", String.class))
                        .filter(str -> !str.isBlank())
                        .map(errorInfo -> JsonUtils.readValue(errorInfo, ERROR_INFO_TYPE))
                        .orElse(null))
                .createdAt(getValue(exclude, SpanField.CREATED_AT, row, "created_at", Instant.class))
                .lastUpdatedAt(row.get("last_updated_at", Instant.class))
                .createdBy(getValue(exclude, SpanField.CREATED_BY, row, "created_by", String.class))
                .lastUpdatedBy(
                        getValue(exclude, SpanField.LAST_UPDATED_BY, row, "last_updated_by", String.class))
                .duration(readNanSentinel(exclude, SpanField.DURATION, row, "duration"))
                .ttft(readNanSentinel(exclude, SpanField.TTFT, row, "ttft"))
                .source(Optional.ofNullable(
                        getValue(exclude, SpanField.SOURCE, row, "source", String.class))
                        .flatMap(Source::fromString)
                        .orElse(null))
                .environment(getValue(exclude, SpanField.ENVIRONMENT, row, "environment", String.class))
                .build();
    }

    private Publisher<Span> mapToPartialDto(Result result) {
        return result.map((row, rowMetadata) -> Span.builder()
                .startTime(row.get("start_time", Instant.class))
                .build());
    }

    @WithSpan
    public Mono<SpanPage> find(int page, int size, @NonNull SpanSearchCriteria spanSearchCriteria) {
        log.info("Finding span by '{}'", spanSearchCriteria);
        return countTotal(spanSearchCriteria).flatMap(total -> find(page, size, spanSearchCriteria, total))
                .onErrorResume(e -> ErrorUtils.handleMalformedJsonPath(e,
                        SpanPage.empty(page, sortingFactory.getSortableFields())));
    }

    /**
     * Probes the recent weeks first, as the traces probe does, and every week only for a project with no span in
     * them, so the answer is that of the unbounded probe.
     */
    @WithSpan
    public Mono<Boolean> existsByProjectId(@NonNull SpanSearchCriteria spanSearchCriteria) {
        return existsByProjectId(spanSearchCriteria, true)
                .filter(Boolean::booleanValue)
                .switchIfEmpty(Mono.defer(() -> existsByProjectId(spanSearchCriteria, false)));
    }

    private Mono<Boolean> existsByProjectId(SpanSearchCriteria spanSearchCriteria, boolean recentWeeksOnly) {
        return Mono.from(connectionFactory.create())
                .flatMap(connection -> makeMonoContextAware((userName, workspaceId) -> {
                    var source = spanSearchCriteria.source();
                    var details = source == null
                            ? "project_id=%s".formatted(spanSearchCriteria.projectId())
                            : "project_id=%s, source=%s".formatted(spanSearchCriteria.projectId(), source);
                    var template = getSTWithLogComment(EXISTS_BY_PROJECT_ID,
                            recentWeeksOnly ? "exists_spans_by_project_id" : "exists_spans_by_project_id_all_weeks",
                            workspaceId, userName, details);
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
                            .bind("project_id", spanSearchCriteria.projectId())
                            .bind("workspace_id", workspaceId);

                    if (source != null) {
                        statement.bind("source", source.getValue());
                        sourceLegacy.ifPresent(legacy -> statement.bind("source_legacy", legacy));
                    }
                    if (recentWeeksOnly) {
                        var previousMonday = WeeklyPartitions.previousMonday();
                        statement.bind("recent_from_id", instantToUUIDMapper.toLowerBound(previousMonday).toString());
                        statement.bind("recent_weeks",
                                WeeklyPartitions.recentWeeks(previousMonday).toArray(Long[]::new));
                    }

                    Segment segment = startSegment("spans", "Clickhouse",
                            recentWeeksOnly ? "existsByProjectId" : "existsByProjectIdAllWeeks");

                    return Mono.from(statement.execute())
                            .doFinally(signalType -> endSegment(segment))
                            .flatMap(result -> Mono.from(result.map((row, metadata) -> true)))
                            .defaultIfEmpty(false);
                }));
    }

    private Mono<SpanPage> find(int page, int size, SpanSearchCriteria spanSearchCriteria, Long total) {
        return Mono.from(connectionFactory.create())
                .flatMapMany(connection -> find(page, size, spanSearchCriteria, connection))
                .flatMap(result -> mapToDto(result, spanSearchCriteria.exclude()))
                .collectList()
                .map(spans -> new SpanPage(page, spans.size(), total, spans, sortingFactory.getSortableFields()));
    }

    @WithSpan
    public Flux<Span> search(int limit, @NonNull SpanSearchCriteria criteria) {
        return Mono.from(connectionFactory.create())
                .flatMapMany(connection -> findSpanStream(limit, criteria, connection))
                .flatMap(this::mapToDto)
                .buffer(limit > 100 ? limit / 2 : limit)
                .concatWith(Mono.just(List.of()))
                .filter(CollectionUtils::isNotEmpty)
                .flatMap(Flux::fromIterable)
                .onErrorResume(ErrorUtils::isMalformedJsonPath, e -> Flux.empty());
    }

    // A null cost writes only the version and keeps the stored cost.
    record SpanCost(@Nullable BigDecimal cost, String version) {
    }

    // A cost the client sent always wins, even 0, and gets a blank version.
    private SpanCost costOf(Span span, PriceLayers priceLayers) {
        return costOf(span, CostService.batchPricer(priceLayers, PriceLookupCaller.SPAN));
    }

    private SpanCost costOf(Span span, BatchPricer pricer) {
        if (span.totalEstimatedCost() != null) {
            return new SpanCost(span.totalEstimatedCost(), "");
        }
        var priced = pricer.price(modelToPrice(span.model(), span.metadata()), span.provider(), span.usage(),
                span.metadata());
        return new SpanCost(priced.cost(), CostVersion.of(priced, pricer.layers(), span.usage()));
    }

    // An update recomputes the cost only for a span whose cost the client never set, and only when the new cost is
    // positive or the organization's rows set it, so a missing price never wipes a cost already stored. When the
    // organization's prices failed to load, a span with usage still gets the 1.1;fb mark, so it can be found later.
    static Optional<SpanCost> costToWrite(SpanUpdate spanUpdate, boolean manualCostExists, PriceLayers priceLayers) {
        return costToWrite(spanUpdate, manualCostExists, CostService.batchPricer(priceLayers, PriceLookupCaller.SPAN));
    }

    private static Optional<SpanCost> costToWrite(SpanUpdate spanUpdate, boolean manualCostExists,
            BatchPricer pricer) {
        if (spanUpdate.totalEstimatedCost() != null) {
            return Optional.of(new SpanCost(spanUpdate.totalEstimatedCost(), ""));
        }
        if (manualCostExists) {
            return Optional.empty();
        }
        var priced = pricer.price(modelToPrice(spanUpdate.model(), spanUpdate.metadata()), spanUpdate.provider(),
                spanUpdate.usage(), spanUpdate.metadata());
        var version = CostVersion.of(priced, pricer.layers(), spanUpdate.usage());
        if (priced.cost().signum() > 0 || priced.source() == CostSource.ORGANIZATION) {
            return Optional.of(new SpanCost(priced.cost(), version));
        }
        if (CostVersion.isLoadFailed(version)) {
            return Optional.of(new SpanCost(null, version));
        }
        return Optional.empty();
    }

    // Later we could just use the model, but some clients still log it only inside metadata.
    private static String modelToPrice(@Nullable String model, @Nullable JsonNode metadata) {
        return StringUtils.isNotBlank(model)
                ? model
                : Optional.ofNullable(metadata)
                        .map(node -> node.get(CostService.METADATA_MODEL_KEY))
                        .map(JsonNode::asText)
                        .orElse("");
    }

    static boolean repricesSpan(@NonNull SpanUpdate spanUpdate) {
        return spanUpdate.totalEstimatedCost() == null && changesPricingInputs(spanUpdate);
    }

    // Blank as the writes read it: they keep the stored model or provider when the update's is blank.
    private static boolean changesPricingInputs(SpanUpdate spanUpdate) {
        return spanUpdate.usage() != null || StringUtils.isNotBlank(spanUpdate.model())
                || StringUtils.isNotBlank(spanUpdate.provider());
    }

    private static SpanUpdate withStoredPricingInputs(SpanUpdate spanUpdate, Span storedSpan) {
        if (!changesPricingInputs(spanUpdate)) {
            return spanUpdate;
        }
        return spanUpdate.toBuilder()
                .model(StringUtils.isNotBlank(spanUpdate.model()) ? spanUpdate.model() : storedSpan.model())
                .provider(StringUtils.isNotBlank(spanUpdate.provider())
                        ? spanUpdate.provider()
                        : storedSpan.provider())
                .usage(spanUpdate.usage() != null ? spanUpdate.usage() : storedSpan.usage())
                .metadata(spanUpdate.metadata() != null ? spanUpdate.metadata() : storedSpan.metadata())
                .build();
    }

    private Flux<? extends Result> findSpanStream(int limit, SpanSearchCriteria criteria, Connection connection) {
        log.info("Searching spans by '{}'", criteria);
        return makeFluxContextAware((userName, workspaceId) -> {
            var template = newFindTemplate(SELECT_BY_PROJECT_ID, criteria, "find_span_stream", workspaceId, userName);

            // The stream has no custom sorting, so only filters can make aggregates drive page selection.
            addAggregateKeyingFlags(template, criteria, false);

            bindTemplateExcludeFieldVariables(criteria, template);

            addSortNeedsWideFlag(template, criteria.sortingFields());

            template = ImageUtils.addTruncateToTemplate(template, criteria.truncate());
            template = template.add("truncationSize", configuration.getResponseFormatting().getTruncationSize());

            template = template.add("stream", true);
            template = template.add("page_in_dedup_order", true);

            var statement = connection.createStatement(template.render())
                    .bind("project_id", criteria.projectId())
                    .bind("workspace_id", workspaceId)
                    .bind("limit", limit);
            bindSearchCriteria(statement, criteria);

            Segment segment = startSegment("spans", "Clickhouse", "findSpanStream");

            return Flux.from(statement.execute())
                    .doFinally(signalType -> {
                        log.info("Closing span search stream");
                        endSegment(segment);
                    });
        });
    }

    private Publisher<? extends Result> find(Integer page, int size, SpanSearchCriteria spanSearchCriteria,
            Connection connection) {

        return makeFluxContextAware((userName, workspaceId) -> {
            var template = newFindTemplate(SELECT_BY_PROJECT_ID, spanSearchCriteria, "find_spans_by_project_id",
                    workspaceId, userName);
            template.add("offset", (page - 1) * size);

            template = ImageUtils.addTruncateToTemplate(template, spanSearchCriteria.truncate());
            template = template.add("truncationSize", configuration.getResponseFormatting().getTruncationSize());

            bindTemplateExcludeFieldVariables(spanSearchCriteria, template);

            addSortNeedsWideFlag(template, spanSearchCriteria.sortingFields());

            var orderBySql = sortingQueryBuilder.toOrderBySql(spanSearchCriteria.sortingFields(),
                    spanColumnsNonNullable() ? SORT_FIELD_MAPPING_END_TIME_SENTINEL : null);
            boolean sortHasFeedbackScores = Optional.ofNullable(orderBySql)
                    .map(sortFields -> sortFields.contains("feedback_scores"))
                    .orElse(false);

            addAggregateKeyingFlags(template, spanSearchCriteria, sortHasFeedbackScores);

            var finalTemplate = template;
            Optional.ofNullable(orderBySql)
                    .ifPresentOrElse(sortFields -> {
                        if (sortHasFeedbackScores) {
                            finalTemplate.add("sort_has_feedback_scores", true);
                        }
                        finalTemplate.add("sort_fields", sortFields);
                    }, () -> finalTemplate.add("page_in_dedup_order", true));

            var hasDynamicKeys = sortingQueryBuilder.hasDynamicKeys(spanSearchCriteria.sortingFields());

            var statement = connection.createStatement(template.render())
                    .bind("project_id", spanSearchCriteria.projectId())
                    .bind("workspace_id", workspaceId)
                    .bind("limit", size)
                    .bind("offset", (page - 1) * size);

            if (hasDynamicKeys) {
                statement = sortingQueryBuilder.bindDynamicKeys(statement, spanSearchCriteria.sortingFields());
            }

            bindSearchCriteria(statement, spanSearchCriteria);

            Segment segment = startSegment("spans", "Clickhouse", "stats");

            return Flux.from(statement.execute())
                    .doFinally(signalType -> endSegment(segment));
        });
    }

    private void bindTemplateExcludeFieldVariables(SpanSearchCriteria spanSearchCriteria, ST template) {
        Optional.ofNullable(spanSearchCriteria.exclude())
                .filter(Predicate.not(Set::isEmpty))
                .ifPresent(exclude -> {

                    // We need to keep the columns used for sorting in the select clause so that they are available when applying sorting.
                    Set<String> sortingFields = Optional.ofNullable(spanSearchCriteria.sortingFields())
                            .stream()
                            .flatMap(List::stream)
                            .map(SortingField::field)
                            .collect(Collectors.toSet());

                    Set<String> fields = exclude.stream()
                            .map(SpanField::getValue)
                            .filter(field -> !sortingFields.contains(field))
                            .collect(Collectors.toSet());

                    // check feedback_scores as well because it's a special case:
                    // skip exclusion when sorting or filtering by feedback scores,
                    // since the feedback score CTEs are needed for those operations
                    if (fields.contains(SpanField.FEEDBACK_SCORES.getValue())
                            && sortingFields.stream().noneMatch(this::isFeedBackScoresField)
                            && !hasFeedbackScoreFilters(template)) {

                        template.add("exclude_feedback_scores", true);
                    }

                    if (!fields.isEmpty()) {
                        template.add("exclude_fields", String.join(", ", fields));
                        template.add("exclude_input", fields.contains(SpanField.INPUT.getValue()));
                        template.add("exclude_output", fields.contains(SpanField.OUTPUT.getValue()));
                        template.add("exclude_metadata", fields.contains(SpanField.METADATA.getValue()));
                        template.add("exclude_comments", fields.contains(SpanField.COMMENTS.getValue()));
                    }
                });
    }

    private boolean isFeedBackScoresField(String field) {
        return field
                .startsWith(SortableFields.FEEDBACK_SCORES.substring(0, SortableFields.FEEDBACK_SCORES.length() - 1));
    }

    private Mono<Long> countTotal(SpanSearchCriteria spanSearchCriteria) {
        return Mono.from(connectionFactory.create())
                .flatMapMany(connection -> countTotal(spanSearchCriteria, connection))
                .flatMap(result -> result.map((row, rowMetadata) -> row.get("count", Long.class)))
                .reduce(0L, Long::sum);
    }

    private Publisher<? extends Result> countTotal(SpanSearchCriteria spanSearchCriteria, Connection connection) {
        return makeFluxContextAware((userName, workspaceId) -> {
            var template = newFindTemplate(COUNT_BY_PROJECT_ID, spanSearchCriteria, "count_spans_by_project_id",
                    workspaceId, userName);

            if (shouldUseSpanIdPrefilter(spanSearchCriteria, template)) {
                template.add("span_id_prefilter", true);
            }

            var statement = connection.createStatement(template.render())
                    .bind("project_id", spanSearchCriteria.projectId())
                    .bind("workspace_id", workspaceId);

            bindSearchCriteria(statement, spanSearchCriteria);

            Segment segment = startSegment("spans", "Clickhouse", "count_total");

            return Flux.from(statement.execute())
                    .doFinally(signalType -> endSegment(segment));
        });
    }

    private ST newFindTemplate(String query, SpanSearchCriteria spanSearchCriteria, String queryName,
            String workspaceId, String userName) {
        var template = getSTWithLogComment(query, queryName, workspaceId, userName, "");
        Optional.ofNullable(spanSearchCriteria.traceId())
                .ifPresent(traceId -> template.add("trace_id", traceId));
        Optional.ofNullable(spanSearchCriteria.type())
                .ifPresent(type -> template.add("type", type.toString()));
        Optional.ofNullable(spanSearchCriteria.filters())
                .ifPresent(filters -> {
                    filterQueryBuilder.toAnalyticsDbFilters(filters, FilterStrategy.SPAN, spanColumnsNonNullable())
                            .ifPresent(spanFilters -> template.add("filters", spanFilters));
                    filterQueryBuilder.toAnalyticsDbFilters(filters, FilterStrategy.FEEDBACK_SCORES)
                            .ifPresent(scoresFilters -> template.add("feedback_scores_filters", scoresFilters));
                    filterQueryBuilder.toAnalyticsDbFilters(filters, FilterStrategy.FEEDBACK_SCORES_IS_EMPTY)
                            .ifPresent(feedbackScoreIsEmptyFilters -> template.add("feedback_scores_empty_filters",
                                    feedbackScoreIsEmptyFilters));
                });
        Optional.ofNullable(spanSearchCriteria.lastReceivedSpanId())
                .ifPresent(lastReceivedSpanId -> template.add("last_received_span_id", lastReceivedSpanId));

        // Bind UUID bounds for time-based filtering
        Optional.ofNullable(spanSearchCriteria.uuidFromTime())
                .ifPresent(uuid_from_time -> template.add("uuid_from_time", uuid_from_time));
        Optional.ofNullable(spanSearchCriteria.uuidToTime())
                .ifPresent(uuid_to_time -> template.add("uuid_to_time", uuid_to_time));
        Optional.ofNullable(spanSearchCriteria.searchText())
                .ifPresent(searchText -> template.add("search_text", SPAN_SEARCH_CLAUSE));
        // Enables the spans pre-pass that bounds these reads to their weeks when no span_weeks bound applies; pure cost
        // on the unpartitioned legacy table.
        if (spanColumnsNonNullable()) {
            template.add("spans_partitioned", true);
        }
        if (configuration.getDatabaseAnalyticsDataModel().spanWeeksReadBounded()) {
            template.add(spanSearchCriteria.traceId() != null ? "trace_span_weeks_bound" : "project_span_weeks_bound",
                    true);
        }
        return template;
    }

    private void addSpanWeeksBound(ST template) {
        if (configuration.getDatabaseAnalyticsDataModel().spanWeeksReadBounded()) {
            template.add("span_weeks_bound", true);
        }
    }

    /**
     * Determines whether to activate the span_id_prefilter CTE for narrowing feedback_scores
     * and comments scans. Uses template attributes already computed by newFindTemplate to avoid
     * redundant toAnalyticsDbFilters calls.
     *
     * <p>Only activates for filters that narrow beyond what time-range alone provides:
     * uuidFromTime/uuidToTime are excluded because the if/else fallback applies them directly
     * to feedback_scores; lastReceivedSpanId is excluded because it's a pagination cursor,
     * not a semantic filter.
     *
     * <p>Feedback score filters use separate template variables ({@code feedback_scores_filters})
     * and are NOT injected into {@code <filters>}, so the prefilter CTE is safe to use
     * alongside them (OPIK-7076).
     */
    private boolean shouldUseSpanIdPrefilter(SpanSearchCriteria criteria, ST template) {
        boolean hasNarrowingFilters = criteria.traceId() != null
                || criteria.type() != null
                || criteria.searchText() != null
                || template.getAttribute("filters") != null;

        return hasNarrowingFilters;
    }

    /**
     * Determines whether the enrichment aggregate CTEs (feedback scores, comments) can be keyed on the page ids
     * instead of the full filtered span id set.
     *
     * <p>Those CTEs are joined to {@code page_wide} only to enrich the returned rows, so whenever neither
     * filtering nor sorting reads them, computing them for every candidate span is wasted work that grows with
     * project size: the final LEFT JOINs discard everything outside the page. Keying them on the page ids turns
     * whole-project scans into page-sized, primary-key-prunable lookups.
     *
     * <p>The page ids are consumed via {@code IN (SELECT arrayJoin((SELECT groupArray(id) FROM page_ids)))}:
     * the inner scalar subquery is evaluated once and cached for the whole query, so the {@code page_ids} CTE is
     * not re-executed at every reference (ClickHouse inlines plain CTE references), and the materialized constant
     * array is usable for primary-key index analysis.
     *
     * <p>Must stay disabled whenever page selection depends on an aggregate: feedback-score filters
     * ({@code spans_deduped} filters on feedback_scores_final/fsc) or sorting by feedback scores
     * ({@code page_ids} joins feedback_scores_agg).
     */
    private boolean shouldPageKeyAggregates(ST template, boolean sortHasFeedbackScores) {
        return !hasFeedbackScoreFilters(template) && !sortHasFeedbackScores;
    }

    /**
     * Applies the aggregate-keying decision shared by {@code find} and {@code findSpanStream}: page-keyed
     * aggregates when they are enrichment-only, otherwise the narrowing span id prefilter when filters allow it.
     *
     * <p>The prefilter branch fires for feedback-score-sorted queries with narrowing filters: page-keying is
     * unsafe there (page selection reads feedback_scores_agg), but the prefilter set — all filtered span ids —
     * is a superset of any page, so keying the aggregate CTEs on it preserves the sort while avoiding
     * whole-project feedback-score and comment scans.
     */
    private void addAggregateKeyingFlags(ST template, SpanSearchCriteria criteria, boolean sortHasFeedbackScores) {
        if (shouldPageKeyAggregates(template, sortHasFeedbackScores)) {
            template.add("page_keyed_aggregates", true);
        } else if (shouldUseSpanIdPrefilter(criteria, template)) {
            template.add("span_id_prefilter", true);
        }
    }

    private boolean hasFeedbackScoreFilters(ST template) {
        return template.getAttribute("feedback_scores_filters") != null
                || template.getAttribute("feedback_scores_empty_filters") != null;
    }

    private void bindSearchCriteria(Statement statement, SpanSearchCriteria spanSearchCriteria) {
        Optional.ofNullable(spanSearchCriteria.traceId())
                .ifPresent(traceId -> statement.bind("trace_id", traceId));
        Optional.ofNullable(spanSearchCriteria.type())
                .ifPresent(type -> statement.bind("type", type.toString()));
        Optional.ofNullable(spanSearchCriteria.filters())
                .ifPresent(filters -> {
                    filterQueryBuilder.bind(statement, filters, FilterStrategy.SPAN);
                    filterQueryBuilder.bind(statement, filters, FilterStrategy.FEEDBACK_SCORES);
                    filterQueryBuilder.bind(statement, filters, FilterStrategy.FEEDBACK_SCORES_IS_EMPTY);
                    FilterQueryBuilder.bindSpanTraceWindow(statement, filters, spanSearchCriteria.projectId(),
                            spanSearchCriteria.uuidFromTime(), spanSearchCriteria.uuidToTime());
                });
        Optional.ofNullable(spanSearchCriteria.lastReceivedSpanId())
                .ifPresent(lastReceivedSpanId -> statement.bind("last_received_span_id", lastReceivedSpanId));

        // Bind UUID bounds for time-based filtering
        Optional.ofNullable(spanSearchCriteria.uuidFromTime())
                .ifPresent(uuid_from_time -> statement.bind("uuid_from_time", uuid_from_time));
        Optional.ofNullable(spanSearchCriteria.uuidToTime())
                .ifPresent(uuid_to_time -> statement.bind("uuid_to_time", uuid_to_time));
        Optional.ofNullable(spanSearchCriteria.searchText())
                .ifPresent(searchText -> statement.bind("search_text", "%" + searchText + "%"));
    }

    @WithSpan
    public Mono<List<WorkspaceAndResourceId>> getSpanWorkspace(@NonNull Set<UUID> spanIds) {
        if (spanIds.isEmpty()) {
            return Mono.just(List.of());
        }

        var template = getSTWithLogComment(SELECT_SPAN_ID_AND_WORKSPACE, "get_span_workspace", "", "", spanIds.size());
        var idWeeks = idWeeks(spanIds);
        idWeeks.ifPresent(_ -> template.add("id_weeks", true));

        return Mono.from(connectionFactory.create())
                .flatMap(connection -> {

                    var statement = connection.createStatement(template.render())
                            .bind("spanIds", spanIds.toArray(UUID[]::new));
                    idWeeks.ifPresent(weeks -> statement.bind("id_weeks", weeks));

                    return Mono.from(statement.execute());
                })
                .flatMapMany(result -> result.map((row, rowMetadata) -> new WorkspaceAndResourceId(
                        row.get("workspace_id", String.class),
                        row.get("id", UUID.class))))
                .collectList();
    }

    /**
     * The values for the {@code <id_weeks>} bound, or empty when the query must run unbounded. An array because the
     * driver renders a {@code Collection} as a tuple, and the bound is an {@code IN} over a set.
     */
    private Optional<Long[]> idWeeks(Collection<UUID> ids) {
        return WeeklyPartitions.weeksOf(ids).map(weeks -> weeks.toArray(Long[]::new));
    }

    @WithSpan
    public Mono<Set<UUID>> getTraceIdsBySpanIds(@NonNull Set<UUID> spanIds) {
        if (spanIds.isEmpty()) {
            return Mono.just(Set.of());
        }

        return Mono.from(connectionFactory.create())
                .flatMapMany(connection -> makeFluxContextAware((userName, workspaceId) -> {
                    var template = getSTWithLogComment(SELECT_TRACE_IDS_BY_SPAN_IDS, "get_trace_ids_by_span_ids",
                            workspaceId, userName, spanIds.size());

                    var idWeeks = idWeeks(spanIds);
                    idWeeks.ifPresent(_ -> template.add("id_weeks", true));

                    var statement = connection.createStatement(template.render())
                            .bind("ids", spanIds.toArray(UUID[]::new))
                            .bind("workspace_id", workspaceId);

                    idWeeks.ifPresent(weeks -> statement.bind("id_weeks", weeks));

                    return Flux.from(statement.execute());
                }))
                .flatMap(result -> result.map((row, rowMetadata) -> row.get("trace_id", UUID.class)))
                .collect(Collectors.toSet());
    }

    @WithSpan
    public Mono<UUID> getProjectIdFromSpan(@NonNull UUID spanId) {

        return Mono.from(connectionFactory.create())
                .flatMapMany(connection -> makeFluxContextAware((userName, workspaceId) -> {

                    var template = getSTWithLogComment(SELECT_PROJECT_ID_FROM_SPAN, "get_project_id_from_span",
                            workspaceId, userName, "");

                    var idWeeks = idWeeks(Set.of(spanId));
                    idWeeks.ifPresent(_ -> template.add("id_weeks", true));

                    var statement = connection.createStatement(template.render())
                            .bind("id", spanId)
                            .bind("workspace_id", workspaceId);

                    idWeeks.ifPresent(weeks -> statement.bind("id_weeks", weeks));

                    return Flux.from(statement.execute());
                }))
                .flatMap(result -> result.map((row, rowMetadata) -> row.get("project_id", UUID.class)))
                .singleOrEmpty();
    }

    @WithSpan
    public Mono<ProjectStats> getStats(@NonNull SpanSearchCriteria searchCriteria) {
        // Split into a span-aggregation query and a span-feedback-scores aggregation query, run in
        // parallel on separate connections. Same pattern as TraceDAO.getStats — eliminates the
        // per-span JOIN against feedback_scores_agg and the groupArray-of-tuples materialisation.
        return makeMonoContextAware((userName, workspaceId) -> workspacesService.hasLegacyScores(workspaceId)
                .flatMap(hasLegacyScores -> {

                    Mono<ProjectStats> spansMono = Mono.from(connectionFactory.create())
                            .flatMapMany(connection -> {
                                var template = newFindTemplate(SELECT_SPANS_STATS, searchCriteria, "get_span_stats",
                                        workspaceId, userName);
                                template.add("has_legacy_scores", hasLegacyScores);

                                var statement = connection.createStatement(template.render())
                                        .bind("project_id", searchCriteria.projectId())
                                        .bind("workspace_id", workspaceId);
                                bindSearchCriteria(statement, searchCriteria);

                                Segment segment = startSegment("spans", "Clickhouse", "stats_spans");
                                return Flux.from(statement.execute())
                                        .doFinally(signalType -> endSegment(segment));
                            })
                            .flatMap(result -> result.map(
                                    (row, rowMetadata) -> StatsMapper.mapProjectStats(row, "span_count")))
                            .singleOrEmpty();

                    Mono<ProjectStats> feedbackMono = Mono.from(connectionFactory.create())
                            .flatMapMany(connection -> {
                                var template = newFindTemplate(SELECT_SPAN_FEEDBACK_SCORES_STATS, searchCriteria,
                                        "get_span_stats_feedback_scores", workspaceId, userName);
                                template.add("has_legacy_scores", hasLegacyScores);
                                if (hasAnySpanFilter(template)) {
                                    template.add("filters_present", true);
                                }

                                var statement = connection.createStatement(template.render())
                                        .bind("project_id", searchCriteria.projectId())
                                        .bind("workspace_id", workspaceId);
                                bindSearchCriteria(statement, searchCriteria);

                                Segment segment = startSegment("spans", "Clickhouse", "stats_feedback");
                                return Flux.from(statement.execute())
                                        .doFinally(signalType -> endSegment(segment));
                            })
                            .flatMap(result -> result.map((row, rowMetadata) -> mapProjectScoresStats(row)))
                            .singleOrEmpty();

                    return StatsMerger.zipAndMerge(spansMono, feedbackMono);
                }))
                .onErrorResume(e -> ErrorUtils.handleMalformedJsonPath(e, ProjectStats.empty()));
    }

    @SuppressWarnings("unchecked")
    private static ProjectStats mapProjectScoresStats(Row row) {
        var feedbackScores = (Map<String, Object>) row.get("feedback_scores", Map.class);
        return new ProjectStats(StatsMapper.toMapStats(feedbackScores, StatsMapper.FEEDBACK_SCORE));
    }

    private static boolean hasAnySpanFilter(ST template) {
        return template.getAttribute("filters") != null
                || template.getAttribute("search_text") != null
                || template.getAttribute("trace_id") != null
                || template.getAttribute("type") != null
                || template.getAttribute("feedback_scores_filters") != null
                || template.getAttribute("feedback_scores_empty_filters") != null;
    }

    /**
     * The ids of the spans belonging to {@code traceIds} within {@code projectId}, the first step of the trace-delete
     * cascade. The project is required for the same reason {@link #deleteByIds(Set, UUID)} requires it: an unscoped
     * lookup would collect spans from every project in the workspace sharing a trace id, and those ids feed the delete.
     */
    @WithSpan
    public Mono<Set<UUID>> getSpanIdsForTraces(@NonNull Set<UUID> traceIds, @NonNull UUID projectId) {
        if (traceIds.isEmpty()) {
            return Mono.just(Set.of());
        }

        return Mono.from(connectionFactory.create())
                .flatMapMany(connection -> makeFluxContextAware((userName, workspaceId) -> {
                    var template = getSTWithLogComment(SELECT_SPAN_IDS_BY_TRACE_ID, "get_span_ids_by_trace_ids",
                            workspaceId, userName, traceIds.size());

                    var statement = connection.createStatement(template.render())
                            .bind("trace_ids", traceIds)
                            .bind("workspace_id", workspaceId)
                            .bind("project_id", projectId);

                    return Flux.from(statement.execute());
                }))
                .flatMap(result -> result.map((row, rowMetadata) -> row.get("id", UUID.class)))
                .collect(Collectors.toSet());
    }

    /** The span tree of {@code traceIds} within {@code projectId}, with the spans that carry usage. */
    @WithSpan
    Flux<SpanUsageNode> getUsageNodesByTraceIds(@NonNull Set<UUID> traceIds, @NonNull UUID projectId) {
        if (traceIds.isEmpty()) {
            return Flux.empty();
        }

        return Mono.from(connectionFactory.create())
                .flatMapMany(connection -> makeFluxContextAware((userName, workspaceId) -> {
                    var template = getSTWithLogComment(SELECT_USAGE_NODES_BY_TRACE_IDS,
                            "get_span_usage_nodes_by_trace_ids", workspaceId, userName, traceIds.size());
                    addSpanWeeksBound(template);

                    var statement = connection.createStatement(template.render())
                            .bind("trace_ids", traceIds.toArray(new UUID[0]))
                            .bind("workspace_id", workspaceId)
                            .bind("project_id", projectId);

                    return Flux.from(statement.execute());
                }))
                .flatMap(result -> result.map((row, rowMetadata) -> SpanUsageNode.builder()
                        .id(row.get("id", UUID.class))
                        .parentSpanId(emptyUuidToNullableUuid(row.get("parent_span_id", String.class)))
                        .hasUsage(row.get("has_usage", Boolean.class))
                        .build()));
    }

    /**
     * Previous-day span counts per workspace and project, for {@link SpanService} to drop demo projects from and
     * fold by workspace. Returns per-project rows rather than the workspace totals the endpoint reports, because the
     * exclusion cannot be expressed in the query text — see {@link #SPAN_DAILY_COUNT_BY_WORKSPACE_PROJECT}.
     */
    @WithSpan
    public Flux<WorkspaceProjectCount> countSpansPerWorkspaceProject() {
        var template = getSTWithLogComment(SPAN_DAILY_COUNT_BY_WORKSPACE_PROJECT, "count_spans_per_workspace", "", "",
                "");

        return Mono.from(connectionFactory.create())
                .flatMapMany(connection -> connection.createStatement(template.render()).execute())
                .flatMap(result -> result.map((row, _) -> WorkspaceProjectCount.builder()
                        .workspaceId(row.get("workspace_id", String.class))
                        .projectId(row.get("project_id", UUID.class))
                        .count(row.get("span_count", Long.class))
                        .build()));
    }

    /** Same as {@link #countSpansPerWorkspaceProject()}, broken down by user for the BI events. */
    @WithSpan
    public Flux<WorkspaceProjectUserCount> getSpanBIInformationPerProject() {
        return countSpansPerWorkspaceProjectUser("get_span_bi_information");
    }

    /**
     * The same previous-day count as {@link #getSpanBIInformationPerProject()}, for the per-project usage breakdown,
     * which reports these rows as they are rather than folding them. Its own method so that the two consumers carry
     * different log comments.
     */
    @WithSpan
    public Flux<WorkspaceProjectUserCount> countSpansBreakdownPerWorkspace() {
        return countSpansPerWorkspaceProjectUser("count_spans_by_workspace_project_user");
    }

    private Flux<WorkspaceProjectUserCount> countSpansPerWorkspaceProjectUser(String logComment) {
        var template = getSTWithLogComment(SPAN_DAILY_COUNT_BY_WORKSPACE_PROJECT_USER, logComment, "", "", "");

        return Mono.from(connectionFactory.create())
                .flatMapMany(connection -> connection.createStatement(template.render()).execute())
                .flatMap(result -> result.map((row, _) -> WorkspaceProjectUserCount.builder()
                        .workspaceId(row.get("workspace_id", String.class))
                        .projectId(row.get("project_id", UUID.class))
                        .user(row.get("user", String.class))
                        .count(row.get("span_count", Long.class))
                        .build()));
    }

    private boolean isManualCost(Span span) {
        return span.totalEstimatedCost() != null && StringUtils.isBlank(span.totalEstimatedCostVersion());
    }

    // Bind the usage map as parallel key/value arrays for the Map(String, Int64) CAST. UsageUtils
    // drops null token counts (a null value would fail the CAST with CANNOT_CONVERT_TYPE, code 70).
    private static void bindUsage(Statement statement, Map<String, Integer> usage) {
        var sanitized = UsageUtils.sanitizeUsage(usage);
        statement.bind("usage_keys", sanitized.keySet().toArray(String[]::new));
        statement.bind("usage_values", sanitized.values().toArray(Integer[]::new));
    }

    private void bindCost(Span span, Statement statement, String index, PriceLayers priceLayers) {
        var cost = costOf(span, priceLayers);
        statement.bind("total_estimated_cost" + index, cost.cost().toString());
        statement.bind("total_estimated_cost_version" + index, cost.version());
    }

    /**
     * Unlike {@link #update}, it never creates a span: only the ids already stored are written. An update that changes
     * the usage, model or provider reprices each span from its own stored values, as {@link #update} does; any other
     * update reads nothing first and keeps the stored costs.
     */
    @WithSpan
    public Mono<Void> bulkUpdate(@NonNull Set<UUID> ids, @NonNull SpanUpdate update, boolean mergeTags,
            @NonNull PriceLayers priceLayers) {
        Preconditions.checkArgument(!ids.isEmpty(), "ids must not be empty");
        log.info("Bulk updating '{}' spans", ids.size());

        Mono<Map<UUID, SpanCost>> costs = repricesSpan(update)
                ? getPricingInputsByIds(ids)
                        .buffer(PRICING_CHUNK_SIZE)
                        .concatMap(storedSpans -> Offload.cpu(() -> costsToWrite(storedSpans, update, priceLayers)))
                        .<Map<UUID, SpanCost>>collect(HashMap::new, Map::putAll)
                : Mono.just(Map.of());
        return costs.flatMap(costsById -> bulkUpdate(ids, update, mergeTags, costsById))
                .doOnSuccess(__ -> log.info("Completed bulk update for '{}' spans", ids.size()));
    }

    private Mono<Void> bulkUpdate(Set<UUID> ids, SpanUpdate update, boolean mergeTags, Map<UUID, SpanCost> costs) {
        return Mono.from(connectionFactory.create())
                .flatMapMany(connection -> makeFluxContextAware((userName, workspaceId) -> {
                    var template = newBulkUpdateTemplate(update, BULK_UPDATE, mergeTags, workspaceId, userName);
                    var idWeeks = idWeeks(ids);
                    idWeeks.ifPresent(_ -> template.add("id_weeks", true));
                    if (!costs.isEmpty()) {
                        template.add("priced_spans", true);
                    }
                    var query = template.render();

                    var statement = connection.createStatement(query)
                            .bind("ids", ids);
                    idWeeks.ifPresent(weeks -> statement.bind("id_weeks", weeks));

                    bindUserNameAndWorkspace(statement, userName, workspaceId);
                    bindBulkUpdateParams(update, statement);
                    bindPricedSpans(statement, costs);
                    TruncationUtils.bindTruncationThreshold(statement, "truncation_threshold", configuration);

                    Segment segment = startSegment("spans", "Clickhouse", "bulk_update");

                    return Flux.from(statement.execute())
                            .doFinally(signalType -> endSegment(segment));
                }))
                .then();
    }

    private Flux<Span> getPricingInputsByIds(Set<UUID> ids) {
        return Mono.from(connectionFactory.create())
                .flatMapMany(connection -> makeFluxContextAware((userName, workspaceId) -> {
                    var template = getSTWithLogComment(SELECT_PRICING_INPUTS_BY_IDS, "get_span_pricing_inputs",
                            workspaceId, userName, ids.size());
                    var idWeeks = idWeeks(ids);
                    idWeeks.ifPresent(_ -> template.add("id_weeks", true));
                    var statement = connection.createStatement(template.render())
                            .bind("ids", ids.toArray(UUID[]::new))
                            .bind("workspace_id", workspaceId);
                    idWeeks.ifPresent(weeks -> statement.bind("id_weeks", weeks));

                    Segment segment = startSegment("spans", "Clickhouse", "get_pricing_inputs_by_ids");

                    return Flux.from(statement.execute())
                            .doFinally(signalType -> endSegment(segment));
                }))
                .flatMap(result -> result.map((row, rowMetadata) -> pricingInputsOf(row)));
    }

    private static Span pricingInputsOf(Row row) {
        String costVersion = StringUtils.defaultIfBlank(row.get("total_estimated_cost_version", String.class), null);
        return Span.builder()
                .id(row.get("id", UUID.class))
                .model(StringUtils.defaultIfBlank(row.get("model", String.class), null))
                .provider(StringUtils.defaultIfBlank(row.get("provider", String.class), null))
                .usage(UsageUtils.toIntegerUsage(row.get("usage", Map.class)))
                .metadata(pricingMetadataOf(row))
                .totalEstimatedCost(storedCostOf(row.get("total_estimated_cost", BigDecimal.class), costVersion))
                .totalEstimatedCostVersion(costVersion)
                .build();
    }

    private static JsonNode pricingMetadataOf(Row row) {
        var metadata = JsonUtils.createObjectNode();
        PRICING_METADATA_COLUMNS.forEach((key, column) -> putRawJson(metadata, key, row.get(column, String.class)));
        return metadata;
    }

    private static void putRawJson(ObjectNode node, String field, @Nullable String raw) {
        if (StringUtils.isNotBlank(raw)) {
            node.set(field, JsonUtils.getJsonNodeFromString(raw));
        }
    }

    // A stored 0 is a missing price, except one the organization's rows priced: that span is free
    private static @Nullable BigDecimal storedCostOf(@Nullable BigDecimal cost, @Nullable String costVersion) {
        return Optional.ofNullable(cost)
                .filter(value -> value.compareTo(BigDecimal.ZERO) > 0 || CostVersion.isOrganizationPriced(costVersion))
                .orElse(null);
    }

    private Map<UUID, SpanCost> costsToWrite(List<Span> storedSpans, SpanUpdate update, PriceLayers priceLayers) {
        var pricer = CostService.batchPricer(priceLayers, PriceLookupCaller.SPAN);
        var costs = new HashMap<UUID, SpanCost>();
        for (Span storedSpan : storedSpans) {
            costToWrite(withStoredPricingInputs(update, storedSpan), isManualCost(storedSpan), pricer)
                    .ifPresent(cost -> costs.put(storedSpan.id(), cost));
        }
        return costs;
    }

    private static void bindPricedSpans(Statement statement, Map<UUID, SpanCost> costs) {
        if (costs.isEmpty()) {
            return;
        }
        var priced = List.copyOf(costs.entrySet());
        statement.bind("priced_ids", priced.stream()
                .map(entry -> entry.getKey().toString())
                .toArray(String[]::new));
        statement.bind("priced_costs", priced.stream()
                .map(entry -> Optional.ofNullable(entry.getValue().cost()).map(BigDecimal::toPlainString).orElse(""))
                .toArray(String[]::new));
        statement.bind("priced_versions", priced.stream()
                .map(entry -> entry.getValue().version())
                .toArray(String[]::new));
    }

    private ST newBulkUpdateTemplate(SpanUpdate spanUpdate, String sql, boolean mergeTags, String workspaceId,
            String userName) {
        var template = getSTWithLogComment(sql, "bulk_update_spans", workspaceId, userName, "");

        if (StringUtils.isNotBlank(spanUpdate.name())) {
            template.add("name", spanUpdate.name());
        }
        Optional.ofNullable(spanUpdate.type())
                .ifPresent(type -> template.add("type", type.toString()));
        Optional.ofNullable(spanUpdate.input())
                .ifPresent(input -> template.add("input", input.toString()));
        Optional.ofNullable(spanUpdate.output())
                .ifPresent(output -> template.add("output", output.toString()));

        TagOperations.configureTagTemplate(template, spanUpdate, mergeTags);

        Optional.ofNullable(spanUpdate.metadata())
                .ifPresent(metadata -> template.add("metadata", metadata.toString()));
        if (StringUtils.isNotBlank(spanUpdate.model())) {
            template.add("model", spanUpdate.model());
        }
        if (StringUtils.isNotBlank(spanUpdate.provider())) {
            template.add("provider", spanUpdate.provider());
        }
        Optional.ofNullable(spanUpdate.endTime())
                .ifPresent(endTime -> template.add("end_time", endTime.toString()));
        Optional.ofNullable(spanUpdate.usage())
                .ifPresent(usage -> template.add("usage", usage.toString()));
        Optional.ofNullable(spanUpdate.errorInfo())
                .ifPresent(errorInfo -> template.add("error_info", JsonUtils.readTree(errorInfo).toString()));

        if (spanUpdate.totalEstimatedCost() != null) {
            template.add("total_estimated_cost", "total_estimated_cost");
            template.add("total_estimated_cost_version", "total_estimated_cost_version");
        }
        Optional.ofNullable(spanUpdate.ttft())
                .ifPresent(ttft -> template.add("ttft", ttft));
        Optional.ofNullable(spanUpdate.environment())
                .ifPresent(environment -> template.add("environment", environment));
        return template;
    }

    private void bindBulkUpdateParams(SpanUpdate spanUpdate, Statement statement) {
        if (StringUtils.isNotBlank(spanUpdate.name())) {
            statement.bind("name", spanUpdate.name());
        }
        Optional.ofNullable(spanUpdate.type())
                .ifPresent(type -> statement.bind("type", type.toString()));
        bindStreamedPayload(spanUpdate, statement);

        TagOperations.bindTagParams(statement, spanUpdate);

        Optional.ofNullable(spanUpdate.usage())
                .ifPresent(usage -> bindUsage(statement, usage));
        Optional.ofNullable(spanUpdate.endTime())
                .ifPresent(endTime -> statement.bind("end_time", endTime.toString()));
        if (StringUtils.isNotBlank(spanUpdate.model())) {
            statement.bind("model", spanUpdate.model());
        }
        if (StringUtils.isNotBlank(spanUpdate.provider())) {
            statement.bind("provider", spanUpdate.provider());
        }
        Optional.ofNullable(spanUpdate.errorInfo())
                .ifPresent(errorInfo -> statement.bind("error_info", JsonUtils.readTree(errorInfo).toString()));

        if (spanUpdate.totalEstimatedCost() != null) {
            statement.bind("total_estimated_cost", spanUpdate.totalEstimatedCost().toString());
            statement.bind("total_estimated_cost_version", "");
        }
        Optional.ofNullable(spanUpdate.ttft())
                .ifPresent(ttft -> statement.bind("ttft", ttft));

        Optional.ofNullable(spanUpdate.environment())
                .ifPresent(environment -> statement.bind("environment", environment));
    }

    private JsonNode getMetadataWithProvider(Row row, Set<SpanField> exclude, String provider) {
        // Parse base metadata from database
        JsonNode baseMetadata = Optional
                .ofNullable(getValue(exclude, SpanField.METADATA, row, "metadata", String.class))
                .filter(str -> !str.isBlank())
                .map(JsonUtils::getJsonNodeFromStringWithFallback)
                .orElse(null);

        // Inject provider as first field in metadata
        return JsonUtils.prependField(
                baseMetadata, SpanField.PROVIDER.getValue(), provider);
    }

    /**
     * Bulk delete spans for data retention enforcement (applyToPast=true).
     * Deletes spans whose trace_id is in [lowerBound, cutoffId) and not linked to experiments.
     */
    public Mono<Long> deleteForRetention(@NonNull List<String> workspaceIds, @NonNull UUID cutoffId,
            @NonNull UUID lowerBound) {
        Preconditions.checkArgument(
                CollectionUtils.isNotEmpty(workspaceIds), "Argument 'workspaceIds' must not be empty");

        log.info("Retention delete spans: workspaces='{}', cutoffId='{}', lowerBound='{}'",
                workspaceIds.size(), cutoffId, lowerBound);

        var template = getSTWithLogComment(DELETE_FOR_RETENTION, "retention_delete_spans", null, "",
                "workspaces_size=%s, cutoff_id=%s, lower_bound=%s".formatted(workspaceIds.size(), cutoffId,
                        lowerBound));
        selectSpansMutationTable(template);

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

    /**
     * Lightweight pre-delete count for observability.
     * Counts spans in [lowerBound, cutoffId) without the experiment_items exclusion subquery
     * to avoid join cost. This is an upper-bound ceiling with >99% precision (very few traces
     * are linked to experiments in practice).
     */
    public Mono<Long> countForRetention(@NonNull List<String> workspaceIds, @NonNull UUID cutoffId,
            @NonNull UUID lowerBound) {
        if (workspaceIds.isEmpty()) {
            return Mono.just(0L);
        }

        var template = getSTWithLogComment(COUNT_FOR_RETENTION, "retention_count_spans", null, "",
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

    /**
     * Bulk delete spans for data retention enforcement (applyToPast=false).
     * Each workspace has its own lower bound.
     */
    public Mono<Long> deleteForRetentionBounded(@NonNull Map<String, UUID> workspaceMinIds,
            @NonNull UUID cutoffId, @NonNull UUID lowerBound) {
        Preconditions.checkArgument(!workspaceMinIds.isEmpty(), "Argument 'workspaceMinIds' must not be empty");

        log.info("Retention delete spans (bounded): workspaces='{}', cutoffId='{}'", workspaceMinIds.size(), cutoffId);

        var entries = List.copyOf(workspaceMinIds.entrySet());

        var template = getSTWithLogComment(DELETE_FOR_RETENTION_BOUNDED, "retention_delete_spans_bounded", null, "",
                "workspaces_size=%s, cutoff_id=%s, min_lower_bound=%s".formatted(workspaceMinIds.size(), cutoffId,
                        lowerBound));
        selectSpansMutationTable(template);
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

    /**
     * Result of the velocity estimation query: spans/week and the oldest span timestamp.
     */
    public record VelocityEstimate(long spansPerWeek, Instant oldestSpanTime) {
    }

    /**
     * Estimate the span velocity (spans/week) for a workspace in the catch-up range.
     * Also returns the oldest span timestamp to use as the catch-up cursor start.
     *
     * @return velocity estimate with oldest span time, or empty Mono if no data exists
     * @throws io.r2dbc.spi.R2dbcException with code 158 (TOO_MANY_ROWS) for huge workspaces
     */
    public Mono<VelocityEstimate> estimateVelocityForRetention(@NonNull String workspaceId, @NonNull UUID lowerBound,
            @NonNull UUID cutoffId) {
        log.debug("Estimating retention velocity for workspace '{}'", workspaceId);

        var template = getSTWithLogComment(ESTIMATE_VELOCITY_FOR_RETENTION,
                "retention_estimate_velocity", workspaceId, "", "");

        return Mono.from(connectionFactory.create())
                .flatMap(connection -> {
                    var statement = connection.createStatement(template.render())
                            .bind("workspace_id", workspaceId)
                            .bind("lower_bound", lowerBound)
                            .bind("cutoff_id", cutoffId);

                    return Mono.from(statement.execute())
                            .flatMap(result -> Mono.from(result.map((row, metadata) -> new VelocityEstimate(
                                    row.get("spans_per_week", Long.class),
                                    row.get("oldest_span_time", Instant.class)))));
                });
    }

}
