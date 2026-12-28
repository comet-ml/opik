package com.comet.opik.domain;

import com.comet.opik.api.AssertionScoreAverage;
import com.comet.opik.api.BiInformationResponse;
import com.comet.opik.api.DatasetLastExperimentCreated;
import com.comet.opik.api.EvaluationMethod;
import com.comet.opik.api.ExecutionPolicy;
import com.comet.opik.api.Experiment;
import com.comet.opik.api.Experiment.ExperimentPage;
import com.comet.opik.api.Experiment.PromptVersionLink;
import com.comet.opik.api.ExperimentGroupAggregationItem;
import com.comet.opik.api.ExperimentGroupCriteria;
import com.comet.opik.api.ExperimentGroupItem;
import com.comet.opik.api.ExperimentScore;
import com.comet.opik.api.ExperimentSearchCriteria;
import com.comet.opik.api.ExperimentStatus;
import com.comet.opik.api.ExperimentStreamRequest;
import com.comet.opik.api.ExperimentType;
import com.comet.opik.api.ExperimentUpdate;
import com.comet.opik.api.FeedbackScoreAverage;
import com.comet.opik.api.filter.Filter;
import com.comet.opik.api.sorting.ExperimentSortingFactory;
import com.comet.opik.domain.experiments.aggregations.AggregatedExperimentCounts;
import com.comet.opik.domain.experiments.aggregations.AggregationBranchCountsCriteria;
import com.comet.opik.domain.experiments.aggregations.ExperimentAggregatesDAO;
import com.comet.opik.domain.filter.FilterQueryBuilder;
import com.comet.opik.domain.filter.FilterStrategy;
import com.comet.opik.domain.sorting.SortingQueryBuilder;
import com.comet.opik.infrastructure.OpikConfiguration;
import com.comet.opik.infrastructure.auth.RequestContext;
import com.comet.opik.infrastructure.db.TransactionTemplateAsync;
import com.comet.opik.utils.JsonUtils;
import com.comet.opik.utils.RowUtils;
import com.comet.opik.utils.template.TemplateUtils;
import com.google.common.base.Function;
import com.google.common.base.Preconditions;
import io.opentelemetry.instrumentation.annotations.WithSpan;
import io.r2dbc.spi.Connection;
import io.r2dbc.spi.ConnectionFactory;
import io.r2dbc.spi.Result;
import io.r2dbc.spi.Row;
import io.r2dbc.spi.Statement;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.collections4.CollectionUtils;
import org.apache.commons.collections4.MapUtils;
import org.apache.commons.lang3.StringUtils;
import org.reactivestreams.Publisher;
import org.stringtemplate.v4.ST;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.publisher.SignalType;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiFunction;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static com.comet.opik.domain.AsyncContextUtils.bindWorkspaceIdToFlux;
import static com.comet.opik.domain.CommentResultMapper.parseCommentsFromJson;
import static com.comet.opik.infrastructure.FilterUtils.getSTWithLogComment;
import static com.comet.opik.utils.AsyncUtils.makeFluxContextAware;
import static com.comet.opik.utils.JsonUtils.getJsonNodeOrDefault;
import static com.comet.opik.utils.JsonUtils.getStringOrDefault;
import static com.comet.opik.utils.ValidationUtils.SCALE;
import static java.util.stream.Collectors.groupingBy;
import static java.util.stream.Collectors.mapping;
import static java.util.stream.Collectors.toList;
import static java.util.stream.Collectors.toSet;

@Singleton
@RequiredArgsConstructor(onConstructor_ = @Inject)
@Slf4j
public class ExperimentDAO {

    /**
     * Common parameters for target project IDs query.
     * Used to reduce traces, spans, and feedback_scores table scans.
     */
    private record TargetProjectsCriteria(
            UUID datasetId,
            String name,
            Collection<UUID> datasetIds,
            UUID promptId,
            UUID optimizationId,
            Set<ExperimentType> types,
            Set<UUID> experimentIds,
            List<? extends Filter> filters,
            Boolean projectDeleted) {

        static TargetProjectsCriteria from(ExperimentGroupCriteria criteria) {
            return new TargetProjectsCriteria(
                    null,
                    criteria.name(),
                    null,
                    null,
                    null,
                    criteria.types(),
                    null,
                    criteria.filters(),
                    criteria.projectDeleted());
        }

        static TargetProjectsCriteria from(ExperimentSearchCriteria criteria) {
            return new TargetProjectsCriteria(
                    criteria.datasetId(),
                    criteria.name(),
                    criteria.datasetIds(),
                    criteria.promptId(),
                    criteria.optimizationId(),
                    criteria.types(),
                    criteria.experimentIds(),
                    criteria.filters(),
                    criteria.projectDeleted());
        }

        /**
         * Check if optimization should be skipped.
         * Skip when filtering by projectDeleted=true, because we're specifically looking for
         * experiments with deleted/missing projects. The optimization would find project IDs
         * from experiments with valid projects and incorrectly filter out the experiments we're looking for.
         */
        boolean shouldSkipOptimization() {
            return Boolean.TRUE.equals(projectDeleted);
        }
    }

    /**
     * Filter strategies used for experiment search binding.
     * Reused across all experiment search operations to avoid repeated allocations.
     */
    private static final List<FilterStrategy> FILTER_STRATEGIES = List.of(
            FilterStrategy.EXPERIMENT,
            FilterStrategy.FEEDBACK_SCORES,
            FilterStrategy.FEEDBACK_SCORES_IS_EMPTY,
            FilterStrategy.FEEDBACK_SCORES_AGGREGATED,
            FilterStrategy.FEEDBACK_SCORES_AGGREGATED_IS_EMPTY,
            FilterStrategy.EXPERIMENT_SCORES,
            FilterStrategy.EXPERIMENT_SCORES_IS_EMPTY,
            FilterStrategy.EXPERIMENT_SCORES_AGGREGATED,
            FilterStrategy.EXPERIMENT_SCORES_AGGREGATED_IS_EMPTY);

    /**
     * The query validates if already exists with this id. Failing if so.
     * That way only insert is allowed, but not update.
     */
    private static final String INSERT = """
            INSERT INTO experiments (
                id,
                dataset_id,
                name,
                workspace_id,
                metadata,
                tags,
                created_by,
                last_updated_by,
                prompt_version_id,
                prompt_id,
                prompt_versions,
                type,
                evaluation_method,
                optimization_id,
                status,
                experiment_scores,
                dataset_version_id,
                execution_policy,
                project_id
            )
            SELECT
                if(
                    LENGTH(CAST(old.id AS Nullable(String))) > 0,
                    leftPad('', 40, '*'),
                    new.id
                ) as id,
                new.dataset_id,
                new.name,
                new.workspace_id,
                new.metadata,
                new.tags,
                new.created_by,
                new.last_updated_by,
                new.prompt_version_id,
                new.prompt_id,
                new.prompt_versions,
                new.type,
                new.evaluation_method,
                new.optimization_id,
                new.status,
                new.experiment_scores,
                new.dataset_version_id,
                new.execution_policy,
                new.project_id
            FROM (
                SELECT
                :id AS id,
                :dataset_id AS dataset_id,
                :name AS name,
                :workspace_id AS workspace_id,
                :metadata AS metadata,
                :tags AS tags,
                :created_by AS created_by,
                :last_updated_by AS last_updated_by,
                :prompt_version_id AS prompt_version_id,
                :prompt_id AS prompt_id,
                mapFromArrays(:prompt_ids, :prompt_version_ids) AS prompt_versions,
                :type AS type,
                :evaluation_method AS evaluation_method,
                :optimization_id AS optimization_id,
                :status AS status,
                :experiment_scores AS experiment_scores,
                :dataset_version_id AS dataset_version_id,
                :execution_policy AS execution_policy,
                :project_id AS project_id
            ) AS new
            LEFT JOIN (
                SELECT
                id
                FROM experiments
                WHERE id = :id
                ORDER BY last_updated_at DESC
                LIMIT 1 BY id
            ) AS old
            ON new.id = old.id
            SETTINGS log_comment = '<log_comment>'
            ;
            """;

    // join_algorithm='hash': the default parallel_hash preallocates a hash table per thread; on these joins a single hash
    // table uses a fraction of the memory and less CPU (OPIK-9795).
    private static final String FIND = """
            WITH experiments_resolved AS (
                SELECT
                    *, arrayConcat([prompt_id], mapKeys(prompt_versions)) AS prompt_ids
                FROM (
                    SELECT *
                    FROM experiments
                    WHERE workspace_id = :workspace_id
                    <if(dataset_id)> AND dataset_id = :dataset_id <endif>
                    <if(dataset_ids)> AND dataset_id IN :dataset_ids <endif>
                    <if(id)> AND id = :id <endif>
                    <if(ids_list)> AND id IN :ids_list <endif>
                    <if(experiment_ids)> AND id IN :experiment_ids <endif>
                    <if(lastRetrievedId)> AND id \\< :lastRetrievedId <endif>
                    ORDER BY (workspace_id, dataset_id, id) DESC, last_updated_at DESC
                    LIMIT 1 BY workspace_id, dataset_id, id
                )
                WHERE 1=1
                <if(optimization_id)> AND optimization_id = :optimization_id <endif>
                <if(types)> AND type IN :types <endif>
                <if(name)> AND ilike(name, CONCAT('%', :name, '%')) <endif>
                <if(prompt_ids)>AND hasAny(arrayConcat([prompt_id], mapKeys(prompt_versions)), :prompt_ids)<endif>
                <if(filters)> AND <filters> <endif>
                <if(limit &&
                !feedback_scores_filters &&
                !feedback_scores_empty_filters &&
                !feedback_scores_aggregated_filters &&
                !feedback_scores_aggregated_empty_filters &&
                !experiment_scores_filters &&
                !experiment_scores_empty_filters &&
                !project_id &&
                !project_deleted &&
                !sort_fields
                )>
                LIMIT :limit <if(offset)> OFFSET :offset <endif>
                <endif>
            ), experiments_from_aggregates AS (
                SELECT id
                FROM experiment_aggregates
                WHERE workspace_id = :workspace_id
                <if(experiment_ids)> AND id IN :experiment_ids <endif>
                AND id IN (SELECT id FROM experiments_resolved)
            ), experiments_final AS (
                SELECT *
                FROM experiments_resolved
                WHERE id NOT IN (SELECT id FROM experiments_from_aggregates)
            ), experiments_from_aggregates_final AS (
                SELECT
                    ea.id AS experiment_id,
                    if(ea.project_id = :zero_uuid, cast([] AS Array(String)), cast([ea.project_id] AS Array(String))) AS project_ids,
                    if(notEmpty(ea.duration_percentiles),
                        mapApply((k, v) -> (k, toDecimal64(greatest(least(if(isFinite(v), v, 0), 999999999.999999999), -999999999.999999999), 9)), ea.duration_percentiles),
                        map()
                    ) AS duration_values,
                    ea.trace_count AS trace_count,
                    ea.usage_avg AS usage,
                    if(isFinite(ea.total_estimated_cost_sum), toDecimal128(ea.total_estimated_cost_sum, 12), toDecimal128(0, 12)) AS total_estimated_cost_sum,
                    if(isFinite(ea.total_estimated_cost_avg), toDecimal128(ea.total_estimated_cost_avg, 12), toDecimal128(0, 12)) AS total_estimated_cost_avg,
                    mapApply((k, v) -> (k, toDecimal64(v, 9)), ea.feedback_scores_avg) AS feedback_scores_avg,
                    ea.experiment_scores AS experiment_scores,
                    ea.comments_array_agg AS comments_array_agg,
                    if(ea.total_count = 0, NULL, ea.pass_rate) AS pass_rate,
                    if(ea.total_count = 0, NULL, ea.passed_count) AS passed_count,
                    if(ea.total_count = 0, NULL, ea.total_count) AS total_count,
                    mapApply((k, v) -> (k, toDecimal64(v, 9)), ea.assertion_scores_avg) AS assertion_scores
                FROM experiment_aggregates ea
                WHERE ea.workspace_id = :workspace_id
                <if(experiment_ids)> AND id IN :experiment_ids <endif>
                AND ea.id IN (SELECT id FROM experiments_resolved)
                ORDER BY (ea.workspace_id, ea.dataset_id, ea.id) DESC, ea.last_updated_at DESC
                LIMIT 1 BY ea.workspace_id, ea.dataset_id, ea.id
            ), experiment_items_final AS (
                SELECT DISTINCT
                    id, experiment_id, trace_id, dataset_item_id, execution_policy
                FROM experiment_items
                WHERE workspace_id = :workspace_id
                <if(experiment_ids)> AND experiment_id IN :experiment_ids <endif>
                AND experiment_id IN (SELECT id FROM experiments_final)
                ORDER BY (workspace_id, experiment_id, dataset_item_id, trace_id, id) DESC, last_updated_at DESC
                LIMIT 1 BY workspace_id, experiment_id, dataset_item_id, trace_id, id
            ), experiment_durations AS (
                SELECT
                    experiment_id,
                    groupUniqArrayIf(project_id, notEmpty(project_id)) AS project_ids,
                    mapFromArrays(
                        ['p50', 'p90', 'p99'],
                        arrayMap(
                          v -> toDecimal64(
                                 greatest(
                                   least(if(isFinite(v), v, 0),  999999999.999999999),
                                   -999999999.999999999
                                 ),
                                 9
                               ),
                          quantiles(0.5, 0.9, 0.99)(duration)
                        )
                    ) AS duration_values,
                    count(DISTINCT ei.trace_id) as trace_count,
                    avgMap(usage) as usage,
                    sum(total_estimated_cost) as total_estimated_cost_sum,
                    if(isFinite(avg(total_estimated_cost)), toDecimal128(avg(total_estimated_cost), 12), toDecimal128(0, 12)) as total_estimated_cost_avg
                FROM experiment_items_final ei
                LEFT JOIN (
                    SELECT
                        id,
                        duration,
                        project_id
                    FROM traces
                    WHERE workspace_id = :workspace_id
                    <if(has_target_projects)>
                    AND project_id IN :target_project_ids
                    <endif>
                    AND id IN (SELECT trace_id FROM experiment_items_final)
                    <if(traces_partitioned)>
                    AND toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1))) IN (
                        SELECT toYYYYMMDD(toDate32(trace_id_at) - toIntervalDay(toDayOfWeek(trace_id_at, 1)))
                        FROM (
                            SELECT toDateTime64(UUIDv7ToDateTime(toUUIDOrZero(trace_id), 'UTC'), 0, 'UTC') AS trace_id_at
                            FROM experiment_items_final
                        )
                    )
                    <endif>
                    ORDER BY (workspace_id, project_id, id) DESC, last_updated_at DESC
                    LIMIT 1 BY workspace_id, project_id, id
                ) AS t ON ei.trace_id = t.id
                LEFT JOIN (
                    SELECT
                        trace_id,
                        sumMap(usage) as usage,
                        sum(total_estimated_cost) as total_estimated_cost
                    FROM (
                        SELECT workspace_id, project_id, trace_id, id, usage, total_estimated_cost, last_updated_at
                        FROM spans
                        WHERE workspace_id = :workspace_id
                        <if(has_target_projects)>
                        AND project_id IN :target_project_ids
                        <endif>
                        AND trace_id IN (SELECT trace_id FROM experiment_items_final)
                        <if(span_weeks_bound)>AND toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1))) IN (SELECT id_week FROM span_weeks WHERE workspace_id = :workspace_id <if(has_target_projects)>AND project_id IN :target_project_ids<endif> AND trace_id IN (SELECT trace_id FROM experiment_items_final))<endif>
                        ORDER BY (workspace_id, project_id, trace_id, id) DESC, last_updated_at DESC
                        <if(has_target_projects)>LIMIT 1 BY workspace_id, project_id, id<else>LIMIT 1 BY id<endif>
                    )
                    GROUP BY workspace_id, project_id, trace_id
                ) AS s ON t.id = s.trace_id
                GROUP BY experiment_id
            ), feedback_scores_deduped AS (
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
                           feedback_scores.last_updated_by AS author,
                           CAST('' AS FixedString(36)) AS source_queue_id
                    FROM feedback_scores
                    WHERE entity_type = 'trace'
                    AND workspace_id = :workspace_id
                    <if(has_target_projects)>
                    AND project_id IN :target_project_ids
                    <endif>
                    AND entity_id IN (SELECT trace_id FROM experiment_items_final)
                    UNION ALL
                    SELECT
                        workspace_id,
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
                    <if(has_target_projects)>
                    AND project_id IN :target_project_ids
                    <endif>
                    AND entity_id IN (SELECT trace_id FROM experiment_items_final)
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
            feedback_scores_agg AS (
                SELECT
                    experiment_id,
                    mapFromArrays(
                        groupArray(fs_avg.name),
                        groupArray(fs_avg.avg_value)
                    ) AS feedback_scores
                FROM (
                    SELECT
                        et.experiment_id,
                        fs.name,
                        toDecimal64(greatest(least(if(isFinite(avg(fs.value)), avg(fs.value), 0), 999999999.999999999), -999999999.999999999), 9) AS avg_value
                    FROM experiment_items_final as et
                    INNER JOIN (
                        SELECT DISTINCT id FROM traces
                        WHERE workspace_id = :workspace_id
                        <if(has_target_projects)>
                        AND project_id IN :target_project_ids
                        <endif>
                        AND id IN (SELECT trace_id FROM experiment_items_final)
                        <if(traces_partitioned)>
                        AND toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1))) IN (
                            SELECT toYYYYMMDD(toDate32(trace_id_at) - toIntervalDay(toDayOfWeek(trace_id_at, 1)))
                            FROM (
                                SELECT toDateTime64(UUIDv7ToDateTime(toUUIDOrZero(trace_id), 'UTC'), 0, 'UTC') AS trace_id_at
                                FROM experiment_items_final
                            )
                        )
                        <endif>
                    ) AS t ON et.trace_id = t.id
                    LEFT JOIN feedback_scores_final fs ON fs.entity_id = et.trace_id
                    GROUP BY et.experiment_id, fs.name
                    HAVING length(fs.name) > 0
                ) as fs_avg
                GROUP BY experiment_id
            ),
            assertion_results_final AS (
                SELECT
                    entity_id,
                    name,
                    if(count() = 1, any(toFloat64(passed = 'passed')), avg(toFloat64(passed = 'passed'))) AS value
                FROM (
                    SELECT
                        entity_id,
                        name,
                        passed
                    FROM assertion_results
                    WHERE entity_type = 'trace'
                    AND workspace_id = :workspace_id
                    <if(has_target_projects)>
                    AND project_id IN :target_project_ids
                    <endif>
                    AND entity_id IN (SELECT trace_id FROM experiment_items_final)
                    ORDER BY last_updated_at DESC
                    LIMIT 1 BY workspace_id, project_id, entity_id, name, author
                )
                GROUP BY entity_id, name
            ),
            assertion_scores_agg AS (
                SELECT
                    experiment_id,
                    mapFromArrays(
                        groupArray(ar_avg.name),
                        groupArray(ar_avg.avg_value)
                    ) AS assertion_scores
                FROM (
                    SELECT
                        et.experiment_id,
                        ar.name,
                        toDecimal64(greatest(least(if(isFinite(avg(ar.value)), avg(ar.value), 0), 1.0), 0.0), 9) AS avg_value
                    FROM experiment_items_final as et
                    LEFT JOIN assertion_results_final ar ON ar.entity_id = et.trace_id
                    GROUP BY et.experiment_id, ar.name
                    HAVING length(ar.name) > 0
                ) as ar_avg
                GROUP BY experiment_id
            ),
            <if(feedback_scores_empty_filters)>
             fsc AS (SELECT entity_id, COUNT(entity_id) AS feedback_scores_count
                 FROM feedback_scores_final
                 GROUP BY entity_id
                 HAVING <feedback_scores_empty_filters>
            ),
            <endif>
            experiment_scores_final AS (
                SELECT
                    e.id AS experiment_id,
                    JSON_VALUE(score, '$.name') AS name,
                    CAST(JSON_VALUE(score, '$.value') AS Decimal(18, 9)) AS value
                FROM experiments_final AS e
                ARRAY JOIN JSONExtractArrayRaw(e.experiment_scores) AS score
                WHERE length(e.experiment_scores) > 2
                  AND length(JSON_VALUE(score, '$.name')) > 0
            ),
            <if(experiment_scores_empty_filters)>
             esc AS (SELECT experiment_id, COUNT(experiment_id) AS experiment_scores_count
                 FROM experiment_scores_final
                 GROUP BY experiment_id
                 HAVING <experiment_scores_empty_filters>
            ),
            <endif>
            experiment_scores_agg AS (
                SELECT
                    experiment_id,
                    mapFromArrays(
                        groupArray(name),
                        groupArray(toFloat64(value))
                    ) AS experiment_scores
                FROM experiment_scores_final
                GROUP BY experiment_id
            ),
            comments_agg AS (
                SELECT
                    ei.experiment_id,
                    groupUniqArrayArray(tc.comments_array) as comments_array_agg
                FROM experiment_items_final ei
                LEFT JOIN (
                    SELECT
                        entity_id,
                        groupArray(CAST(tuple(
                            id,
                            text,
                            concat(replaceOne(toString(created_at), ' ', 'T'), 'Z'),
                            concat(replaceOne(toString(last_updated_at), ' ', 'T'), 'Z'),
                            created_by,
                            last_updated_by,
                            entity_id
                        ), 'Tuple(
                            id FixedString(36),
                            text String,
                            created_at String,
                            last_updated_at String,
                            created_by String,
                            last_updated_by String,
                            entity_id FixedString(36)
                        )')) AS comments_array
                    FROM (
                        SELECT
                            id,
                            text,
                            created_at,
                            last_updated_at,
                            created_by,
                            last_updated_by,
                            entity_id
                        FROM comments
                        WHERE workspace_id = :workspace_id
                        AND entity_type = :entity_type
                        <if(has_target_projects)>
                        AND project_id IN :target_project_ids
                        <endif>
                        AND entity_id IN (SELECT trace_id FROM experiment_items_final)
                        ORDER BY (workspace_id, project_id, entity_id, id) DESC, last_updated_at DESC
                        LIMIT 1 BY id
                    )
                    GROUP BY entity_id
                ) AS tc ON ei.trace_id = tc.entity_id
                GROUP BY ei.experiment_id
            ),
            pass_rate_agg AS (
                SELECT
                    experiment_id,
                    toNullable(sumIf(item_passed, has_assertions)) AS passed_count,
                    toNullable(countIf(has_assertions)) AS total_count,
                    if(countIf(has_assertions) = 0, NULL, toNullable(toDecimal64(ifNull(sumIf(item_passed, has_assertions) / nullIf(toFloat64(countIf(has_assertions)), 0), 0), 9))) AS pass_rate
                FROM (
                    SELECT
                        experiment_id,
                        dataset_item_id,
                        max(has_assertions) AS has_assertions,
                        if(sum(run_passed) >=
                           if(item_pass_threshold > 0, item_pass_threshold,
                              if(suite_pass_threshold > 0, suite_pass_threshold, 1)),
                           1, 0) AS item_passed
                    FROM (
                        SELECT
                            ei.experiment_id AS experiment_id,
                            ei.dataset_item_id AS dataset_item_id,
                            ei.trace_id AS trace_id,
                            JSONExtractUInt(ei.execution_policy, 'pass_threshold') AS item_pass_threshold,
                            JSONExtractUInt(ef.execution_policy, 'pass_threshold') AS suite_pass_threshold,
                            countIf(ar.name != '') > 0 AS has_assertions,
                            if(
                                countIf(ar.name != '') = 0,
                                0,
                                if(minIf(ar.value, ar.name != '') >= 1.0, 1, 0)
                            ) AS run_passed
                        FROM experiment_items_final ei
                        INNER JOIN experiments_final ef
                            ON ei.experiment_id = ef.id
                            AND ef.evaluation_method = 'evaluation_suite'
                        LEFT JOIN assertion_results_final ar ON ar.entity_id = ei.trace_id
                        GROUP BY ei.experiment_id, ei.dataset_item_id, ei.trace_id,
                                 item_pass_threshold, suite_pass_threshold
                    )
                    GROUP BY experiment_id, dataset_item_id, item_pass_threshold, suite_pass_threshold
                )
                GROUP BY experiment_id
            )
            SELECT
                *
            FROM (
                <if(has_aggregated)>
                SELECT
                    e.workspace_id as workspace_id,
                    e.dataset_id as dataset_id,
                    if(notEmpty(agg.project_ids), agg.project_ids[1], e.project_id) as project_id,
                    e.id as id,
                    e.name as name,
                    e.metadata as metadata,
                    e.tags as tags,
                    e.created_at as created_at,
                    e.last_updated_at as last_updated_at,
                    e.created_by as created_by,
                    e.last_updated_by as last_updated_by,
                    e.prompt_version_id as prompt_version_id,
                    e.prompt_id as prompt_id,
                    e.prompt_versions as prompt_versions,
                    e.optimization_id as optimization_id,
                    e.type as type,
                    e.evaluation_method as evaluation_method,
                    e.status as status,
                    e.finished_at as finished_at,
                    e.experiment_scores as experiment_scores,
                    e.dataset_version_id as dataset_version_id,
                    agg.feedback_scores_avg as feedback_scores,
                    agg.experiment_scores as experiment_scores_agg,
                    agg.trace_count as trace_count,
                    agg.duration_values AS duration,
                    agg.usage as usage,
                    agg.total_estimated_cost_sum as total_estimated_cost,
                    agg.total_estimated_cost_avg as total_estimated_cost_avg,
                    agg.comments_array_agg as comments_array_agg,
                    if(agg.total_count = 0, NULL, agg.pass_rate) AS pass_rate,
                    if(agg.total_count = 0, NULL, agg.passed_count) AS passed_count,
                    if(agg.total_count = 0, NULL, agg.total_count) AS total_count,
                    agg.assertion_scores as assertion_scores,
                    multiIf(notEmpty(agg.project_ids), agg.project_ids, notEmpty(e.project_id), cast([e.project_id] AS Array(String)), cast([] AS Array(String))) as combined_project_ids
                FROM experiments_resolved AS e
                INNER JOIN experiments_from_aggregates_final AS agg ON e.id = agg.experiment_id
                WHERE 1=1
                <if(feedback_scores_aggregated_filters)>
                AND (<feedback_scores_aggregated_filters>)
                <endif>
                <if(feedback_scores_aggregated_empty_filters)>
                AND (<feedback_scores_aggregated_empty_filters>)
                <endif>
                <if(experiment_scores_agg_filters)>
                AND (<experiment_scores_agg_filters>)
                <endif>
                <if(experiment_scores_agg_empty_filters)>
                AND (<experiment_scores_agg_empty_filters>)
                <endif>
                <if(project_id)>
                AND (has(agg.project_ids, :project_id) OR (empty(agg.project_ids) AND e.project_id = :project_id))
                <endif>
                <if(project_deleted)>
                AND (has(agg.project_ids, '') OR (empty(agg.project_ids) AND empty(e.project_id)))
                <endif>
                <endif>

                <if(has_aggregated)><if(has_raw)>UNION ALL<endif><endif>

                <if(has_raw)>
                SELECT
                    e.workspace_id as workspace_id,
                    e.dataset_id as dataset_id,
                    if(notEmpty(e.project_id), e.project_id, if(empty(ed.project_ids), '', ed.project_ids[1])) as project_id,
                    e.id as id,
                    e.name as name,
                    e.metadata as metadata,
                    e.tags as tags,
                    e.created_at as created_at,
                    e.last_updated_at as last_updated_at,
                    e.created_by as created_by,
                    e.last_updated_by as last_updated_by,
                    e.prompt_version_id as prompt_version_id,
                    e.prompt_id as prompt_id,
                    e.prompt_versions as prompt_versions,
                    e.optimization_id as optimization_id,
                    e.type as type,
                    e.evaluation_method as evaluation_method,
                    e.status as status,
                    e.finished_at as finished_at,
                    e.experiment_scores as experiment_scores,
                    e.dataset_version_id as dataset_version_id,
                    fs.feedback_scores as feedback_scores,
                    es.experiment_scores as experiment_scores_agg,
                    ed.trace_count as trace_count,
                    ed.duration_values AS duration,
                    ed.usage as usage,
                    ed.total_estimated_cost_sum as total_estimated_cost,
                    ed.total_estimated_cost_avg as total_estimated_cost_avg,
                    toJSONString(ca.comments_array_agg) as comments_array_agg,
                    pra.pass_rate as pass_rate,
                    pra.passed_count as passed_count,
                    pra.total_count as total_count,
                    asa.assertion_scores as assertion_scores,
                    arrayConcat(ed.project_ids, if(empty(e.project_id), [], [e.project_id])) as combined_project_ids
                FROM experiments_final AS e
                LEFT JOIN experiment_durations AS ed ON e.id = ed.experiment_id
                LEFT JOIN feedback_scores_agg AS fs ON e.id = fs.experiment_id
                LEFT JOIN experiment_scores_agg AS es ON e.id = es.experiment_id
                LEFT JOIN comments_agg AS ca ON e.id = ca.experiment_id
                LEFT JOIN pass_rate_agg AS pra ON e.id = pra.experiment_id
                LEFT JOIN assertion_scores_agg AS asa ON e.id = asa.experiment_id
                WHERE 1=1
                <if(feedback_scores_filters)>
                AND e.id IN (
                    SELECT DISTINCT experiment_id FROM experiment_items_final
                    WHERE trace_id IN (
                        SELECT entity_id AS trace_id
                        FROM feedback_scores_final
                        GROUP BY entity_id
                        HAVING <feedback_scores_filters>
                    )
                )
                <endif>
                <if(feedback_scores_empty_filters)>
                AND e.id NOT IN (
                    SELECT DISTINCT experiment_id FROM experiment_items_final
                    WHERE trace_id IN (SELECT entity_id FROM fsc)
                )
                <endif>
                <if(experiment_scores_filters)>
                AND e.id IN (
                    SELECT experiment_id
                    FROM experiment_scores_final
                    GROUP BY experiment_id
                    HAVING <experiment_scores_filters>
                )
                <endif>
                <if(experiment_scores_empty_filters)>
                AND e.id NOT IN (SELECT experiment_id FROM esc)
                <endif>
                <if(project_id)>
                AND has(combined_project_ids, :project_id)
                <endif>
                <if(project_deleted)>
                AND (has(ed.project_ids, '') OR empty(ed.project_ids))
                <endif>
                <endif>
            )
            ORDER BY <if(sort_fields)><sort_fields>,<endif> id DESC
            <if(limit && (
                feedback_scores_filters ||
                feedback_scores_empty_filters ||
                feedback_scores_aggregated_filters ||
                feedback_scores_aggregated_empty_filters ||
                experiment_scores_filters ||
                experiment_scores_empty_filters ||
                project_id ||
                project_deleted ||
                sort_fields
                )
            )>
            LIMIT :limit <if(offset)> OFFSET :offset <endif>
            <endif>
            SETTINGS join_algorithm = 'hash', log_comment = '<log_comment>'
            ;
            """;

    // join_algorithm='hash': the default parallel_hash preallocates a hash table per thread; on these joins a single hash
    // table uses a fraction of the memory and less CPU (OPIK-9795).
    private static final String FIND_COUNT = """
            WITH experiments_initial AS (
                SELECT id, arrayConcat([prompt_id], mapKeys(prompt_versions)) AS prompt_ids, experiment_scores, project_id
                FROM (
                    SELECT *
                    FROM experiments
                    WHERE workspace_id = :workspace_id
                    <if(dataset_id)> AND dataset_id = :dataset_id <endif>
                    <if(dataset_ids)> AND dataset_id IN :dataset_ids <endif>
                    <if(experiment_ids)> AND id IN :experiment_ids <endif>
                    ORDER BY (workspace_id, dataset_id, id) DESC, last_updated_at DESC
                    LIMIT 1 BY workspace_id, dataset_id, id
                )
                WHERE 1=1
                <if(optimization_id)> AND optimization_id = :optimization_id <endif>
                <if(types)> AND type IN :types <endif>
                <if(name)> AND ilike(name, CONCAT('%', :name, '%')) <endif>
                <if(prompt_ids)>AND hasAny(arrayConcat([prompt_id], mapKeys(prompt_versions)), :prompt_ids)<endif>
                <if(filters)> AND <filters> <endif>
            ), experiments_from_aggregates AS (
                SELECT id
                FROM experiment_aggregates
                WHERE workspace_id = :workspace_id
                <if(experiment_ids)> AND id IN :experiment_ids <endif>
                AND id IN (SELECT id FROM experiments_initial)
            ), experiments_final AS (
                SELECT *
                FROM experiments_initial
                WHERE id NOT IN (SELECT id FROM experiments_from_aggregates)
            ), experiments_from_aggregates_final AS (
                SELECT
                    ea.id AS experiment_id,
                    if(ea.project_id = :zero_uuid, cast([] AS Array(String)), cast([ea.project_id] AS Array(String))) AS project_ids,
                    mapApply((k, v) -> (k, toDecimal64(v, 9)), ea.feedback_scores_avg) AS feedback_scores_avg,
                    ea.experiment_scores AS experiment_scores
                FROM experiment_aggregates ea
                WHERE ea.workspace_id = :workspace_id
                <if(experiment_ids)> AND ea.id IN :experiment_ids <endif>
                AND ea.id IN (SELECT id FROM experiments_initial)
                ORDER BY (ea.workspace_id, ea.dataset_id, ea.id) DESC, ea.last_updated_at DESC
                LIMIT 1 BY ea.workspace_id, ea.dataset_id, ea.id
            ), experiment_items_final AS (
                SELECT
                    DISTINCT id, experiment_id, trace_id
                FROM experiment_items
                WHERE workspace_id = :workspace_id
                <if(experiment_ids)> AND experiment_id IN :experiment_ids <endif>
                AND experiment_id IN (SELECT id FROM experiments_final)
            ), feedback_scores_deduped AS (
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
                           feedback_scores.last_updated_by AS author,
                           CAST('' AS FixedString(36)) AS source_queue_id
                    FROM feedback_scores
                    WHERE entity_type = 'trace'
                    AND workspace_id = :workspace_id
                    <if(has_target_projects)>
                    AND project_id IN :target_project_ids
                    <endif>
                    AND entity_id IN (SELECT trace_id FROM experiment_items_final)
                    UNION ALL
                    SELECT
                        workspace_id,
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
                    <if(has_target_projects)>
                    AND project_id IN :target_project_ids
                    <endif>
                    AND entity_id IN (SELECT trace_id FROM experiment_items_final)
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
            )
            <if(feedback_scores_empty_filters)>
             , fsc AS (SELECT entity_id, COUNT(entity_id) AS feedback_scores_count
                 FROM (
                    SELECT *
                    FROM feedback_scores_final
                    ORDER BY (workspace_id, project_id, entity_id, name) DESC, last_updated_at DESC
                    LIMIT 1 BY entity_id, name
                 )
                 GROUP BY entity_id
                 HAVING <feedback_scores_empty_filters>
            )
            <endif>
            <if(experiment_scores_filters || experiment_scores_empty_filters)>
             , experiment_scores_final AS (
                SELECT
                    e.id AS experiment_id,
                    JSON_VALUE(score, '$.name') AS name,
                    CAST(JSON_VALUE(score, '$.value') AS Decimal(18, 9)) AS value
                FROM experiments_final AS e
                ARRAY JOIN JSONExtractArrayRaw(e.experiment_scores) AS score
                WHERE length(e.experiment_scores) > 2
                  AND length(JSON_VALUE(score, '$.name')) > 0
            )
            <endif>
            <if(experiment_scores_empty_filters)>
             , esc AS (SELECT experiment_id, COUNT(experiment_id) AS experiment_scores_count
                 FROM experiment_scores_final
                 GROUP BY experiment_id
                 HAVING <experiment_scores_empty_filters>
            )
            <endif>
            <if(project_id || project_deleted)>
            , experiment_projects_non_agg AS (
                SELECT
                    ei.experiment_id,
                    groupUniqArray(t.project_id) AS project_ids
                FROM experiment_items_final ei
                LEFT JOIN (
                    SELECT
                        id,
                        project_id
                    FROM traces
                    WHERE workspace_id = :workspace_id
                    <if(has_target_projects)>
                    AND project_id IN :target_project_ids
                    <else>
                    AND id IN (SELECT trace_id FROM experiment_items_final)
                    <endif>
                    AND id IN (SELECT trace_id FROM experiment_items_final)
                    <if(traces_partitioned)>
                    AND toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1))) IN (
                        SELECT toYYYYMMDD(toDate32(trace_id_at) - toIntervalDay(toDayOfWeek(trace_id_at, 1)))
                        FROM (
                            SELECT toDateTime64(UUIDv7ToDateTime(toUUIDOrZero(trace_id), 'UTC'), 0, 'UTC') AS trace_id_at
                            FROM experiment_items_final
                        )
                    )
                    <endif>
                ) t ON ei.trace_id = t.id
                GROUP BY ei.experiment_id
            )
            <endif>
            SELECT sum(count) as count FROM (
                <if(has_aggregated)>
                SELECT count(e.id) as count
                FROM experiments_initial e
                INNER JOIN experiments_from_aggregates_final agg ON e.id = agg.experiment_id
                WHERE 1=1
                <if(feedback_scores_aggregated_filters)>
                AND (<feedback_scores_aggregated_filters>)
                <endif>
                <if(feedback_scores_aggregated_empty_filters)>
                AND (<feedback_scores_aggregated_empty_filters>)
                <endif>
                <if(experiment_scores_agg_filters)>
                AND (<experiment_scores_agg_filters>)
                <endif>
                <if(experiment_scores_agg_empty_filters)>
                AND (<experiment_scores_agg_empty_filters>)
                <endif>
                <if(project_id)>
                AND (has(agg.project_ids, :project_id) OR (empty(agg.project_ids) AND e.project_id = :project_id))
                <endif>
                <if(project_deleted)>
                AND (has(agg.project_ids, '') OR (empty(agg.project_ids) AND empty(e.project_id)))
                <endif>
                <endif>

                <if(has_aggregated)><if(has_raw)>UNION ALL<endif><endif>

                <if(has_raw)>
                SELECT count(e.id) as count
                FROM experiments_final e
                <if(project_id || project_deleted)>
                LEFT JOIN experiment_projects_non_agg ep ON e.id = ep.experiment_id
                <endif>
                WHERE 1=1
                <if(feedback_scores_filters)>
                AND id in (
                    SELECT DISTINCT experiment_id FROM experiment_items_final
                    WHERE trace_id IN (
                        SELECT
                        entity_id AS trace_id
                        FROM (
                            SELECT *
                            FROM feedback_scores_final
                            ORDER BY (workspace_id, project_id, entity_id, name) DESC, last_updated_at DESC
                            LIMIT 1 BY entity_id, name
                        )
                        GROUP BY entity_id
                        HAVING <feedback_scores_filters>
                    )
                )
                <endif>
                <if(feedback_scores_empty_filters)>
                AND id NOT IN (
                   SELECT DISTINCT experiment_id FROM experiment_items_final
                   WHERE trace_id IN (SELECT entity_id FROM fsc)
                )
                <endif>
                <if(experiment_scores_filters)>
                AND id IN (
                    SELECT experiment_id
                    FROM experiment_scores_final
                    GROUP BY experiment_id
                    HAVING <experiment_scores_filters>
                )
                <endif>
                <if(experiment_scores_empty_filters)>
                AND e.id NOT IN (SELECT experiment_id FROM esc)
                <endif>
                <if(project_id)>
                AND has(arrayConcat(ep.project_ids, if(empty(e.project_id), [], [e.project_id])), :project_id)
                <endif>
                <if(project_deleted)>
                AND (has(ep.project_ids, '') OR empty(ep.project_ids))
                <endif>
                <endif>
            )
            SETTINGS join_algorithm = 'hash', log_comment = '<log_comment>'
            ;
            """;

    private static final String FIND_GROUPS = """
            WITH experiments_filtered AS (
                SELECT
                    id,
                    dataset_id,
                    metadata,
                    tags,
                    arrayConcat([prompt_id], mapKeys(prompt_versions)) AS prompt_ids,
                    created_at,
                    project_id AS experiment_project_id
                FROM (
                    SELECT *
                    FROM experiments
                    WHERE workspace_id = :workspace_id
                    ORDER BY (workspace_id, dataset_id, id) DESC, last_updated_at DESC
                    LIMIT 1 BY workspace_id, dataset_id, id
                )
                WHERE 1=1
                <if(types)> AND type IN :types <endif>
                <if(name)> AND ilike(name, CONCAT('%', :name, '%')) <endif>
                <if(filters)> AND <filters> <endif>
            ), experiments_from_aggregates AS (
                SELECT id
                FROM experiment_aggregates
                WHERE workspace_id = :workspace_id
                AND id IN (SELECT id FROM experiments_filtered)
            ), experiments_final AS (
                SELECT *
                FROM experiments_filtered
                WHERE id NOT IN (SELECT id FROM experiments_from_aggregates)
            ), experiments_from_aggregates_final AS (
                SELECT
                    ea.id AS experiment_id,
                    if(ea.project_id = :zero_uuid, cast([] AS Array(String)), cast([ea.project_id] AS Array(String))) AS project_ids
                FROM experiments_filtered ef
                INNER JOIN (
                    SELECT id, project_id, workspace_id
                    FROM experiment_aggregates
                    WHERE workspace_id = :workspace_id
                    ORDER BY (workspace_id, dataset_id, id) DESC, last_updated_at DESC
                    LIMIT 1 BY workspace_id, dataset_id, id
                ) AS ea
                    ON ef.id = ea.id AND ea.workspace_id = :workspace_id
                WHERE 1=1
                <if(has_target_projects)>
                AND (ea.project_id IN :target_project_ids OR ea.project_id = :zero_uuid)
                <endif>
            ), experiment_items_final AS (
                SELECT
                    DISTINCT id, experiment_id, trace_id
                FROM experiment_items
                WHERE workspace_id = :workspace_id
                AND experiment_id IN (SELECT id FROM experiments_final)
            )
            SELECT <groupSelects>, max(created_at) AS last_created_experiment_at
            FROM (
                <if(has_aggregated)>
                SELECT
                    ef.id,
                    ef.dataset_id,
                    ef.metadata,
                    ef.tags,
                    ef.prompt_ids,
                    ef.created_at,
                    multiIf(notEmpty(agg.project_ids), agg.project_ids, notEmpty(ef.experiment_project_id), cast([ef.experiment_project_id] AS Array(String)), cast([] AS Array(String))) as project_ids,
                    if(notEmpty(agg.project_ids), agg.project_ids[1], ef.experiment_project_id) as project_id
                FROM experiments_filtered ef
                INNER JOIN experiments_from_aggregates_final agg ON ef.id = agg.experiment_id
                WHERE 1=1
                <if(project_id)>
                AND (has(agg.project_ids, :project_id) OR (empty(agg.project_ids) AND ef.experiment_project_id = :project_id))
                <endif>
                <if(project_deleted)>
                AND (has(agg.project_ids, '') OR (empty(agg.project_ids) AND empty(ef.experiment_project_id)))
                <endif>
                <endif>
                <if(has_aggregated)><if(has_raw)>UNION ALL<endif><endif>
                <if(has_raw)>
                SELECT
                    ef.id,
                    ef.dataset_id,
                    ef.metadata,
                    ef.tags,
                    ef.prompt_ids,
                    ef.created_at,
                    arrayConcat(ep.project_ids, if(empty(ef.experiment_project_id), [], [ef.experiment_project_id])) as project_ids,
                    if(notEmpty(ef.experiment_project_id), ef.experiment_project_id, if(empty(ep.project_ids), '', ep.project_ids[1])) as project_id
                FROM experiments_final ef
                LEFT JOIN (
                    SELECT
                        ei.experiment_id,
                        groupUniqArray(t.project_id) AS project_ids
                    FROM experiment_items_final ei
                    LEFT JOIN (
                        SELECT
                            id,
                            project_id
                        FROM traces
                        WHERE workspace_id = :workspace_id
                        <if(has_target_projects)>
                        AND project_id IN :target_project_ids
                        <endif>
                        AND id IN (SELECT trace_id FROM experiment_items_final)
                        <if(traces_partitioned)>
                        AND toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1))) IN (
                            SELECT toYYYYMMDD(toDate32(trace_id_at) - toIntervalDay(toDayOfWeek(trace_id_at, 1)))
                            FROM (
                                SELECT toDateTime64(UUIDv7ToDateTime(toUUIDOrZero(trace_id), 'UTC'), 0, 'UTC') AS trace_id_at
                                FROM experiment_items_final
                            )
                        )
                        <endif>
                    ) t ON ei.trace_id = t.id
                    GROUP BY ei.experiment_id
                ) ep ON ef.id = ep.experiment_id
                WHERE 1=1
                <if(project_id)>
                AND has(project_ids, :project_id)
                <endif>
                <if(project_deleted)>
                AND (has(ep.project_ids, '') OR empty(ep.project_ids))
                <endif>
                <endif>
            ) experiments_with_projects
            GROUP BY <groupBy>
            SETTINGS log_comment = '<log_comment>'
            ;
            """;

    /**
     * Target project IDs for FIND / FIND_COUNT / FIND_GROUPS / FIND_GROUPS_AGGREGATIONS scoping.
     * Fast path reads {@code project_id} from {@code experiment_aggregates} (skipping the ZERO_UUID
     * placeholder that the aggregation job writes when no traces exist yet). Experiments without a
     * valid aggregate project_id fall back to the {@code experiment_items -> traces} traversal.
     */
    private static final String SELECT_TARGET_PROJECTS = """
            WITH experiments_final AS (
                SELECT
                    id,
                    arrayConcat([prompt_id], mapKeys(prompt_versions)) AS prompt_ids
                FROM (
                    SELECT *
                    FROM experiments
                    WHERE workspace_id = :workspace_id
                    <if(dataset_id)> AND dataset_id = :dataset_id <endif>
                    <if(dataset_ids)> AND dataset_id IN :dataset_ids <endif>
                    <if(experiment_ids)> AND id IN :experiment_ids <endif>
                    ORDER BY (workspace_id, dataset_id, id) DESC, last_updated_at DESC
                    LIMIT 1 BY workspace_id, dataset_id, id
                )
                WHERE 1=1
                <if(optimization_id)> AND optimization_id = :optimization_id <endif>
                <if(types)> AND type IN :types <endif>
                <if(name)> AND ilike(name, CONCAT('%', :name, '%')) <endif>
                <if(prompt_ids)>AND hasAny(arrayConcat([prompt_id], mapKeys(prompt_versions)), :prompt_ids)<endif>
                <if(filters)> AND <filters> <endif>
            ),
            eia_projects AS (
                SELECT id, project_id
                FROM (
                    SELECT workspace_id, dataset_id, id, project_id
                    FROM experiment_aggregates
                    WHERE workspace_id = :workspace_id
                      AND id IN (SELECT id FROM experiments_final)
                    ORDER BY (workspace_id, dataset_id, id) DESC, last_updated_at DESC
                    LIMIT 1 BY (workspace_id, dataset_id, id)
                )
                WHERE project_id != :zero_uuid
            ),
            legacy_scope AS (
                SELECT id
                FROM experiments_final
                WHERE id NOT IN (SELECT id FROM eia_projects)
            ),
            legacy_trace_scope AS (
                SELECT DISTINCT ei.trace_id
                FROM experiment_items ei
                WHERE ei.workspace_id = :workspace_id
                  AND ei.experiment_id IN (SELECT id FROM legacy_scope)
            ),
            legacy_projects AS (
                SELECT DISTINCT project_id
                FROM traces
                WHERE workspace_id = :workspace_id
                  AND id IN (SELECT trace_id FROM legacy_trace_scope)
                  <if(traces_partitioned)>
                  AND toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1))) IN (
                      SELECT toYYYYMMDD(toDate32(trace_id_at) - toIntervalDay(toDayOfWeek(trace_id_at, 1)))
                      FROM (
                          SELECT toDateTime64(UUIDv7ToDateTime(toUUIDOrZero(trace_id), 'UTC'), 0, 'UTC') AS trace_id_at
                          FROM legacy_trace_scope
                      )
                  )
                  <endif>
            )
            SELECT DISTINCT project_id
            FROM (
                SELECT project_id FROM eia_projects
                UNION DISTINCT SELECT project_id FROM legacy_projects
            )
            WHERE project_id != ''
            SETTINGS log_comment = '<log_comment>'
            ;
            """;

    // join_algorithm='hash': the default parallel_hash preallocates a hash table per thread; on these joins a single hash
    // table uses a fraction of the memory and less CPU (OPIK-9795).
    private static final String FIND_GROUPS_AGGREGATIONS = """
            WITH experiments_resolved AS (
                SELECT
                    id, dataset_id, dataset_version_id, metadata, tags, experiment_scores, evaluation_method, execution_policy, arrayConcat([prompt_id], mapKeys(prompt_versions)) AS prompt_ids, project_id AS experiment_project_id
                FROM (
                    SELECT *
                    FROM experiments
                    WHERE workspace_id = :workspace_id
                    ORDER BY (workspace_id, dataset_id, id) DESC, last_updated_at DESC
                    LIMIT 1 BY workspace_id, dataset_id, id
                )
                WHERE 1=1
                <if(types)> AND type IN :types <endif>
                <if(name)> AND ilike(name, CONCAT('%', :name, '%')) <endif>
                <if(filters)> AND <filters> <endif>
            ), experiments_from_aggregates AS (
                SELECT id
                FROM experiment_aggregates
                WHERE workspace_id = :workspace_id
                AND id IN (SELECT id FROM experiments_resolved)
            ), experiments_final AS (
                SELECT *
                FROM experiments_resolved
                WHERE id NOT IN (SELECT id FROM experiments_from_aggregates)
            ), experiments_from_aggregates_final AS (
                SELECT
                    ea.id AS experiment_id,
                    if(ea.project_id = :zero_uuid, cast([] AS Array(String)), cast([ea.project_id] AS Array(String))) AS project_ids,
                    if(notEmpty(ea.duration_percentiles),
                        mapApply((k, v) -> (k, toDecimal64(greatest(least(if(isFinite(v), v, 0), 999999999.999999999), -999999999.999999999), 9)), ea.duration_percentiles),
                        map()
                    ) AS duration_values,
                    ea.trace_count AS trace_count,
                    if(isFinite(ea.total_estimated_cost_sum), toDecimal128(ea.total_estimated_cost_sum, 12), toDecimal128(0, 12)) AS total_estimated_cost_sum,
                    if(isFinite(ea.total_estimated_cost_avg), toDecimal128(ea.total_estimated_cost_avg, 12), toDecimal128(0, 12)) AS total_estimated_cost_avg,
                    mapApply((k, v) -> (k, toDecimal64(v, 9)), ea.feedback_scores_avg) AS feedback_scores,
                    ea.experiment_scores AS experiment_scores,
                    if(ea.total_count = 0, NULL, ea.pass_rate) AS pass_rate,
                    if(ea.total_count = 0, NULL, ea.passed_count) AS passed_count,
                    if(ea.total_count = 0, NULL, ea.total_count) AS total_count,
                    mapApply((k, v) -> (k, toDecimal64(v, 9)), ea.assertion_scores_avg) AS assertion_scores
                FROM experiment_aggregates AS ea
                WHERE ea.workspace_id = :workspace_id
                AND ea.id IN (SELECT id FROM experiments_from_aggregates)
                ORDER BY (ea.workspace_id, ea.dataset_id, ea.id) DESC, ea.last_updated_at DESC
                LIMIT 1 BY ea.workspace_id, ea.dataset_id, ea.id
            ), experiment_items_final AS (
                SELECT DISTINCT
                    id, experiment_id, trace_id, dataset_item_id, execution_policy
                FROM experiment_items
                WHERE workspace_id = :workspace_id
                AND experiment_id IN (SELECT id FROM experiments_final)
                ORDER BY (workspace_id, experiment_id, dataset_item_id, trace_id, id) DESC, last_updated_at DESC
                LIMIT 1 BY workspace_id, experiment_id, dataset_item_id, trace_id, id
            ), experiment_durations AS (
                SELECT
                    experiment_id,
                    groupUniqArrayIf(project_id, notEmpty(project_id)) AS project_ids,
                    mapFromArrays(
                        ['p50', 'p90', 'p99'],
                        arrayMap(
                          v -> toDecimal64(
                                 greatest(
                                   least(if(isFinite(v), v, 0),  999999999.999999999),
                                   -999999999.999999999
                                 ),
                                 9
                               ),
                          quantiles(0.5, 0.9, 0.99)(duration)
                        )
                    ) AS duration_values,
                    count(DISTINCT ei.trace_id) as trace_count,
                    sum(total_estimated_cost) as total_estimated_cost_sum,
                    if(isFinite(avg(total_estimated_cost)), toDecimal128(avg(total_estimated_cost), 12), toDecimal128(0, 12)) as total_estimated_cost_avg
                FROM experiment_items_final ei
                LEFT JOIN (
                    SELECT
                        id,
                        duration,
                        project_id
                    FROM traces
                    WHERE workspace_id = :workspace_id
                    <if(has_target_projects)>
                    AND project_id IN :target_project_ids
                    <endif>
                    AND id IN (SELECT trace_id FROM experiment_items_final)
                    <if(traces_partitioned)>
                    AND toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1))) IN (
                        SELECT toYYYYMMDD(toDate32(trace_id_at) - toIntervalDay(toDayOfWeek(trace_id_at, 1)))
                        FROM (
                            SELECT toDateTime64(UUIDv7ToDateTime(toUUIDOrZero(trace_id), 'UTC'), 0, 'UTC') AS trace_id_at
                            FROM experiment_items_final
                        )
                    )
                    <endif>
                    ORDER BY (workspace_id, project_id, id) DESC, last_updated_at DESC
                    LIMIT 1 BY workspace_id, project_id, id
                ) AS t ON ei.trace_id = t.id
                LEFT JOIN (
                    SELECT
                        trace_id,
                        sum(total_estimated_cost) as total_estimated_cost
                    FROM (
                        SELECT workspace_id, project_id, trace_id, id, total_estimated_cost, last_updated_at
                        FROM spans
                        WHERE workspace_id = :workspace_id
                        <if(has_target_projects)>
                        AND project_id IN :target_project_ids
                        <endif>
                        AND trace_id IN (SELECT trace_id FROM experiment_items_final)
                        <if(span_weeks_bound)>AND toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1))) IN (SELECT id_week FROM span_weeks WHERE workspace_id = :workspace_id <if(has_target_projects)>AND project_id IN :target_project_ids<endif> AND trace_id IN (SELECT trace_id FROM experiment_items_final))<endif>
                        ORDER BY (workspace_id, project_id, trace_id, id) DESC, last_updated_at DESC
                        <if(has_target_projects)>LIMIT 1 BY workspace_id, project_id, id<else>LIMIT 1 BY id<endif>
                    )
                    GROUP BY workspace_id, project_id, trace_id
                ) AS s ON t.id = s.trace_id
                GROUP BY experiment_id
            ), feedback_scores_deduped AS (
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
                           feedback_scores.last_updated_by AS author,
                           CAST('' AS FixedString(36)) AS source_queue_id
                    FROM feedback_scores
                    WHERE entity_type = 'trace'
                    AND workspace_id = :workspace_id
                    <if(has_target_projects)>
                    AND project_id IN :target_project_ids
                    <endif>
                    AND entity_id IN (SELECT trace_id FROM experiment_items_final)
                    UNION ALL
                    SELECT
                        workspace_id,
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
                    <if(has_target_projects)>
                    AND project_id IN :target_project_ids
                    <endif>
                    AND entity_id IN (SELECT trace_id FROM experiment_items_final)
                )
                ORDER BY last_updated_at DESC
                LIMIT 1 BY workspace_id, project_id, entity_id, name, author, source_queue_id
            ), feedback_scores_final AS (
                SELECT
                    fsc.workspace_id,
                    fsc.project_id,
                    fsc.entity_id,
                    fsc.name,
                    if(count() = 1, any(fsc.value), toDecimal64(avg(fsc.value), 9)) AS value
                FROM feedback_scores_deduped fsc
                GROUP BY fsc.workspace_id, fsc.project_id, fsc.entity_id, fsc.name
            ),
            feedback_scores_agg AS (
                SELECT
                    experiment_id,
                    mapFromArrays(
                        groupArray(fs_avg.name),
                        groupArray(fs_avg.avg_value)
                    ) AS feedback_scores
                FROM (
                    SELECT
                        et.experiment_id,
                        fs.name,
                        toDecimal64(greatest(least(if(isFinite(avg(fs.value)), avg(fs.value), 0), 999999999.999999999), -999999999.999999999), 9) AS avg_value
                    FROM experiment_items_final as et
                    INNER JOIN (
                        SELECT DISTINCT id FROM traces
                        WHERE workspace_id = :workspace_id
                        <if(has_target_projects)>
                        AND project_id IN :target_project_ids
                        <endif>
                        AND id IN (SELECT trace_id FROM experiment_items_final)
                        <if(traces_partitioned)>
                        AND toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1))) IN (
                            SELECT toYYYYMMDD(toDate32(trace_id_at) - toIntervalDay(toDayOfWeek(trace_id_at, 1)))
                            FROM (
                                SELECT toDateTime64(UUIDv7ToDateTime(toUUIDOrZero(trace_id), 'UTC'), 0, 'UTC') AS trace_id_at
                                FROM experiment_items_final
                            )
                        )
                        <endif>
                    ) AS t ON et.trace_id = t.id
                    LEFT JOIN feedback_scores_final fs ON fs.entity_id = et.trace_id
                    GROUP BY et.experiment_id, fs.name
                    HAVING length(fs.name) > 0
                ) as fs_avg
                GROUP BY experiment_id
            ),
            assertion_results_final AS (
                SELECT
                    entity_id,
                    name,
                    if(count() = 1, any(toFloat64(passed = 'passed')), avg(toFloat64(passed = 'passed'))) AS value
                FROM (
                    SELECT
                        entity_id,
                        name,
                        passed
                    FROM assertion_results
                    WHERE entity_type = 'trace'
                    AND workspace_id = :workspace_id
                    <if(has_target_projects)>
                    AND project_id IN :target_project_ids
                    <endif>
                    AND entity_id IN (SELECT trace_id FROM experiment_items_final)
                    ORDER BY last_updated_at DESC
                    LIMIT 1 BY workspace_id, project_id, entity_id, name, author
                )
                GROUP BY entity_id, name
            ),
            assertion_scores_agg AS (
                SELECT
                    experiment_id,
                    mapFromArrays(
                        groupArray(ar_avg.name),
                        groupArray(ar_avg.avg_value)
                    ) AS assertion_scores
                FROM (
                    SELECT
                        et.experiment_id,
                        ar.name,
                        toDecimal64(greatest(least(if(isFinite(avg(ar.value)), avg(ar.value), 0), 1.0), 0.0), 9) AS avg_value
                    FROM experiment_items_final as et
                    LEFT JOIN assertion_results_final ar ON ar.entity_id = et.trace_id
                    GROUP BY et.experiment_id, ar.name
                    HAVING length(ar.name) > 0
                ) as ar_avg
                GROUP BY experiment_id
            ),
            experiment_scores_agg AS (
                SELECT
                    experiment_id,
                    mapFromArrays(
                        groupArray(name),
                        groupArray(value)
                    ) AS experiment_scores
                FROM (
                    SELECT
                        e.id AS experiment_id,
                        JSON_VALUE(score, '$.name') AS name,
                        CAST(JSON_VALUE(score, '$.value') AS Float64) AS value
                    FROM experiments_final AS e
                    ARRAY JOIN JSONExtractArrayRaw(e.experiment_scores) AS score
                    WHERE length(e.experiment_scores) > 2
                      AND length(JSON_VALUE(score, '$.name')) > 0
                ) AS es
                GROUP BY experiment_id
            ),
            pass_rate_agg AS (
                SELECT
                    experiment_id,
                    toNullable(sumIf(item_passed, has_assertions)) AS passed_count,
                    toNullable(countIf(has_assertions)) AS total_count,
                    if(countIf(has_assertions) = 0, NULL, toNullable(toDecimal64(ifNull(sumIf(item_passed, has_assertions) / nullIf(toFloat64(countIf(has_assertions)), 0), 0), 9))) AS pass_rate
                FROM (
                    SELECT
                        experiment_id,
                        dataset_item_id,
                        max(has_assertions) AS has_assertions,
                        if(sum(run_passed) >=
                           if(item_pass_threshold > 0, item_pass_threshold,
                              if(suite_pass_threshold > 0, suite_pass_threshold, 1)),
                           1, 0) AS item_passed
                    FROM (
                        SELECT
                            ei.experiment_id AS experiment_id,
                            ei.dataset_item_id AS dataset_item_id,
                            ei.trace_id AS trace_id,
                            JSONExtractUInt(ei.execution_policy, 'pass_threshold') AS item_pass_threshold,
                            JSONExtractUInt(ef.execution_policy, 'pass_threshold') AS suite_pass_threshold,
                            countIf(ar.name != '') > 0 AS has_assertions,
                            if(
                                countIf(ar.name != '') = 0,
                                0,
                                if(minIf(ar.value, ar.name != '') >= 1.0, 1, 0)
                            ) AS run_passed
                        FROM experiment_items_final ei
                        INNER JOIN experiments_final ef
                            ON ei.experiment_id = ef.id
                            AND ef.evaluation_method = 'evaluation_suite'
                        LEFT JOIN assertion_results_final ar ON ar.entity_id = ei.trace_id
                        GROUP BY ei.experiment_id, ei.dataset_item_id, ei.trace_id,
                                 item_pass_threshold, suite_pass_threshold
                    )
                    GROUP BY experiment_id, dataset_item_id, item_pass_threshold, suite_pass_threshold
                )
                GROUP BY experiment_id
            )
            SELECT
                count(DISTINCT id) as experiment_count,
                sum(trace_count) as trace_count,
                sum(total_estimated_cost) as total_estimated_cost,
                avg(total_estimated_cost_avg) as total_estimated_cost_avg,
                avgMap(feedback_scores) as feedback_scores,
                avgMap(experiment_scores) as experiment_scores,
                avgMap(duration) as duration,
                avg(pass_rate) as pass_rate_avg,
                sum(passed_count) as passed_count_sum,
                sum(total_count) as total_count_sum,
                avgMap(assertion_scores) as assertion_scores,
                <groupSelects>
            FROM (
                <if(has_aggregated)>
                SELECT
                    e.id as id,
                    e.dataset_id AS dataset_id,
                    e.metadata AS metadata,
                    e.tags AS tags,
                    agg.feedback_scores as feedback_scores,
                    agg.experiment_scores as experiment_scores,
                    agg.trace_count as trace_count,
                    agg.duration_values AS duration,
                    agg.total_estimated_cost_sum as total_estimated_cost,
                    agg.total_estimated_cost_avg as total_estimated_cost_avg,
                    multiIf(notEmpty(agg.project_ids), agg.project_ids, notEmpty(e.experiment_project_id), cast([e.experiment_project_id] AS Array(String)), cast([] AS Array(String))) as project_ids,
                    if(notEmpty(agg.project_ids), agg.project_ids[1], e.experiment_project_id) as project_id,
                    agg.pass_rate as pass_rate,
                    agg.passed_count as passed_count,
                    agg.total_count as total_count,
                    agg.assertion_scores as assertion_scores
                FROM experiments_resolved AS e
                INNER JOIN experiments_from_aggregates_final AS agg ON e.id = agg.experiment_id
                WHERE 1=1
                <if(project_id)>
                AND (has(agg.project_ids, :project_id) OR (empty(agg.project_ids) AND e.experiment_project_id = :project_id))
                <endif>
                <if(project_deleted)>
                AND (has(agg.project_ids, '') OR (empty(agg.project_ids) AND empty(e.experiment_project_id)))
                <endif>
                <endif>
                <if(has_aggregated)><if(has_raw)>UNION ALL<endif><endif>
                <if(has_raw)>
                SELECT
                    e.id as id,
                    e.dataset_id AS dataset_id,
                    e.metadata AS metadata,
                    e.tags AS tags,
                    fs.feedback_scores as feedback_scores,
                    es.experiment_scores as experiment_scores,
                    ed.trace_count as trace_count,
                    ed.duration_values AS duration,
                    ed.total_estimated_cost_sum as total_estimated_cost,
                    ed.total_estimated_cost_avg as total_estimated_cost_avg,
                    arrayConcat(ed.project_ids, if(empty(e.experiment_project_id), [], [e.experiment_project_id])) as project_ids,
                    if(notEmpty(e.experiment_project_id), e.experiment_project_id, if(empty(ed.project_ids), '', ed.project_ids[1])) as project_id,
                    pra.pass_rate as pass_rate,
                    pra.passed_count as passed_count,
                    pra.total_count as total_count,
                    asa.assertion_scores as assertion_scores
                FROM experiments_final AS e
                LEFT JOIN experiment_durations AS ed ON e.id = ed.experiment_id
                LEFT JOIN feedback_scores_agg AS fs ON e.id = fs.experiment_id
                LEFT JOIN experiment_scores_agg AS es ON e.id = es.experiment_id
                LEFT JOIN pass_rate_agg AS pra ON e.id = pra.experiment_id
                LEFT JOIN assertion_scores_agg AS asa ON e.id = asa.experiment_id
                WHERE 1=1
                <if(project_id)>
                AND has(project_ids, :project_id)
                <endif>
                <if(project_deleted)>
                AND (has(project_ids, '') OR empty(project_ids))
                <endif>
                <endif>
            ) experiments_full
            GROUP BY <groupBy>
            SETTINGS join_algorithm = 'hash', log_comment = '<log_comment>'
            ;
            """;

    private static final String FIND_BY_NAME = """
            SELECT
                *,
                null AS feedback_scores,
                null AS trace_count,
                null AS duration,
                null AS total_estimated_cost,
                null AS total_estimated_cost_avg,
                null AS usage,
                null AS comments_array_agg,
                null AS pass_rate,
                null AS passed_count,
                null AS total_count,
                null AS assertion_scores
            FROM experiments
            WHERE workspace_id = :workspace_id
            AND ilike(name, CONCAT('%', :name, '%'))
            <if(project_id)> AND project_id = :project_id <endif>
            ORDER BY id DESC, last_updated_at DESC
            LIMIT 1 BY id
            SETTINGS log_comment = '<log_comment>'
            ;
            """;

    /**
     * The experiment row on its own, with the aggregation columns nulled out exactly as {@code FIND_BY_NAME}
     * does, so the result maps to the same DTO.
     * <p>
     * For callers that only need the experiment's own fields (its dataset and project, say), {@code FIND} is
     * the wrong query: it joins nine tables and re-reads every item of the experiment, which grows with the
     * experiment while the answer here does not.
     * <p>
     * <b>{@code project_id} is the effective project, not the stored column.</b> An experiment created without
     * a {@code project_name} stores none ({@code ProjectService.resolveProjectIdOrCreate} returns empty for a
     * blank name), and {@code FIND} fills that gap from the experiment's items. Callers act on the result —
     * bulk ingestion reuses it for new traces and rejects a mismatching {@code project_name} — so returning the
     * bare column instead re-homes such an experiment's traces into the default project and turns the correct
     * {@code project_name} into a 409.
     * <p>
     * <b>The fallback reads the project off the experiment's traces, not off
     * {@code experiment_items.project_id}.</b> That column holds the project the <i>item</i> named and is only
     * filled from the trace when the item named none, so an item naming a different project than where its
     * trace was logged makes the two disagree — and {@code FIND} derives from the traces
     * ({@code experiment_items_final} LEFT JOIN {@code traces}), so reading the denormalized column here
     * inverts which {@code project_name} bulk ingestion accepts. Same reason
     * {@code SELECT_TARGET_PROJECTS} resolves through traces rather than that column.
     * <p>
     * It takes the first project found rather than reproducing {@code FIND}'s dedup: {@code FIND} picks
     * {@code groupUniqArrayIf(...)[1]} off a {@code groupUniqArray} whose order is undefined, so both sides are
     * arbitrary when an experiment's traces span several projects, and a superseded item row winning is
     * accepted. The trace ids are matched as a set rather than by picking one item, so an item whose trace is
     * missing or not yet written does not shadow the ones that do resolve; when none resolves the result is
     * empty, which is what {@code FIND} returns in that case too.
     */
    private static final String FIND_METADATA_BY_ID = """
            WITH experiment_items_trace_scope AS (
                SELECT ei.trace_id
                FROM experiment_items ei
                WHERE ei.workspace_id = :workspace_id
                AND ei.experiment_id = :id
            )
            SELECT
                * EXCEPT (project_id),
                if(notEmpty(project_id), project_id, (
                    SELECT t.project_id
                    FROM traces t
                    WHERE t.workspace_id = :workspace_id
                    AND t.id IN (SELECT trace_id FROM experiment_items_trace_scope)
                    <if(traces_partitioned)>
                    AND toYYYYMMDD(toDate32(t.id_at) - toIntervalDay(toDayOfWeek(t.id_at, 1))) IN (
                        SELECT toYYYYMMDD(toDate32(trace_id_at) - toIntervalDay(toDayOfWeek(trace_id_at, 1)))
                        FROM (
                            SELECT toDateTime64(UUIDv7ToDateTime(toUUIDOrZero(trace_id), 'UTC'), 0, 'UTC') AS trace_id_at
                            FROM experiment_items_trace_scope
                        )
                    )
                    <endif>
                    AND notEmpty(t.project_id)
                    LIMIT 1
                )) AS project_id,
                null AS feedback_scores,
                null AS trace_count,
                null AS duration,
                null AS total_estimated_cost,
                null AS total_estimated_cost_avg,
                null AS usage,
                null AS comments_array_agg,
                null AS pass_rate,
                null AS passed_count,
                null AS total_count,
                null AS assertion_scores
            FROM experiments
            WHERE workspace_id = :workspace_id
            AND id = :id
            ORDER BY (workspace_id, dataset_id, id) DESC, last_updated_at DESC
            LIMIT 1 BY id
            SETTINGS log_comment = '<log_comment>'
            ;
            """;

    private static final String FIND_EXPERIMENT_AND_WORKSPACE_BY_EXPERIMENT_IDS = """
            SELECT
                DISTINCT id, workspace_id
            FROM experiments
            WHERE id in :experiment_ids
            SETTINGS log_comment = '<log_comment>'
            ;
            """;

    private static final String FIND_EXECUTION_POLICY_BY_EXPERIMENT_IDS = """
            SELECT
                DISTINCT id, execution_policy, dataset_version_id
            FROM experiments
            WHERE id in :experiment_ids
            AND workspace_id = :workspace_id
            SETTINGS log_comment = '<log_comment>'
            ;
            """;

    private static final String DELETE_BY_IDS = """
            DELETE FROM experiments
            WHERE id IN :ids
            AND workspace_id = :workspace_id
            SETTINGS log_comment = '<log_comment>'
            ;
            """;
    private static final String FIND_MOST_RECENT_CREATED_EXPERIMENT_BY_DATASET_IDS = """
            SELECT
                dataset_id,
                max(created_at) as created_at
            FROM experiments
            WHERE dataset_id IN :dataset_ids
            AND workspace_id = :workspace_id
            GROUP BY dataset_id
            SETTINGS log_comment = '<log_comment>'
            ;
            """;

    // Experiments created before dataset versioning have an empty dataset_version_id and resolve to the
    // latest version at read time, so they only match when the requested version is the latest one.
    private static final String FIND_IDS_BY_DATASET_ID = """
            SELECT id
            FROM (
                SELECT id, dataset_version_id, type
                FROM experiments
                WHERE workspace_id = :workspace_id
                AND dataset_id = :dataset_id
                ORDER BY (workspace_id, dataset_id, id) DESC, last_updated_at DESC
                LIMIT 1 BY id
            )
            WHERE type = 'regular'
            <if(dataset_version_ids)>
            AND (dataset_version_id IN :dataset_version_ids
            <if(include_unversioned)>OR dataset_version_id = ''<endif>)
            <endif>
            SETTINGS log_comment = '<log_comment>'
            ;
            """;

    private static final String FIND_EXPERIMENT_DATASET_ID_EXPERIMENT_IDS = """
            SELECT
                distinct dataset_id, type
            FROM experiments
            WHERE workspace_id = :workspace_id
            <if(experiment_ids)> AND id IN :experiment_ids <endif>
            <if(prompt_ids)>AND (prompt_id IN :prompt_ids OR hasAny(mapKeys(prompt_versions), :prompt_ids))<endif>
            SETTINGS log_comment = '<log_comment>'
            ;
            """;

    private static final String EXPERIMENT_DAILY_BI_INFORMATION = """
            SELECT
                 workspace_id,
                 created_by AS user,
                 COUNT(DISTINCT id) AS experiment_count
            FROM experiments
            WHERE created_at BETWEEN toStartOfDay(yesterday()) AND toStartOfDay(today())
            AND id NOT IN (
                SELECT id
                FROM experiments
                WHERE name IN :excluded_names
            )
            GROUP BY workspace_id, created_by
            SETTINGS log_comment = '<log_comment>'
            ;
            """;

    /**
     * Partial update as a new {@code ReplacingMergeTree} row version: every column not being written is
     * copied forward from the latest existing version.
     *
     * <p>{@code created_at} is one of those carried-forward columns and must stay that way — the stalled-run
     * reaper reads {@code experiments.created_at} as its trial-level liveness signal
     * ({@code OptimizationDAO#FIND_STALLED_STUDIO_OPTIMIZATIONS}, OPIK-7459), and it reads raw row versions
     * rather than deduped ones. Re-stamping it here (or in {@link #BATCH_SET_PROJECT_ID}, which preserves it
     * via {@code SELECT * REPLACE}) would make an update to any long-finished trial register as fresh
     * progress and pin a dead run alive up to the reaper's hard ceiling.
     */
    private static final String UPDATE = """
            INSERT INTO experiments (
                id,
                dataset_id,
                name,
                workspace_id,
                metadata,
                tags,
                created_by,
                last_updated_by,
                prompt_version_id,
                prompt_id,
                prompt_versions,
                type,
                evaluation_method,
                optimization_id,
                status,
                experiment_scores,
                dataset_version_id,
                execution_policy,
                project_id,
                finished_at,
                created_at,
                last_updated_at
            )
            SELECT
                id,
                dataset_id,
                <if(name)> :name <else> name <endif> as name,
                workspace_id,
                <if(metadata)> :metadata <else> metadata <endif> as metadata,
                """ + TagOperations.tagUpdateFragment("tags") + """
                as tags,
                created_by,
                :user_name as last_updated_by,
                prompt_version_id,
                prompt_id,
                prompt_versions,
                <if(type)> :type <else> type <endif> as type,
                evaluation_method,
                optimization_id,
                <if(status)> :status <else> status <endif> as status,
                <if(experiment_scores)> :experiment_scores <else> experiment_scores <endif> as experiment_scores,
                dataset_version_id,
                execution_policy,
                project_id,
                <if(finished)> now64(9) <else> finished_at <endif> as finished_at,
                created_at,
                now64(9) as last_updated_at
            FROM experiments
            WHERE id IN (:ids)
            AND workspace_id = :workspace_id
            ORDER BY (workspace_id, dataset_id, id) DESC, last_updated_at DESC
            LIMIT 1 BY id
            SETTINGS log_comment = '<log_comment>', short_circuit_function_evaluation = 'force_enable';
            """;

    private final @NonNull ConnectionFactory connectionFactory;
    private final @NonNull TransactionTemplateAsync asyncTemplate;
    private final @NonNull SortingQueryBuilder sortingQueryBuilder;
    private final @NonNull ExperimentSortingFactory sortingFactory;
    private final @NonNull FilterQueryBuilder filterQueryBuilder;
    private final @NonNull GroupingQueryBuilder groupingQueryBuilder;
    private final @NonNull ExperimentAggregatesDAO experimentAggregatesDAO;
    private final @NonNull OpikConfiguration configuration;

    @WithSpan
    Mono<Void> insert(@NonNull Experiment experiment, @NonNull String executionPolicyJson) {
        return Mono.from(connectionFactory.create())
                .flatMapMany(connection -> insert(experiment, executionPolicyJson, connection))
                .then();
    }

    private Publisher<? extends Result> insert(Experiment experiment, String executionPolicyJson,
            Connection connection) {
        var statement = connection.createStatement(INSERT)
                .bind("id", experiment.id())
                .bind("dataset_id", experiment.datasetId())
                .bind("name", experiment.name())
                .bind("metadata", getStringOrDefault(experiment.metadata()))
                .bind("type", Optional.ofNullable(experiment.type()).orElse(ExperimentType.REGULAR).getValue())
                .bind("evaluation_method",
                        Optional.ofNullable(experiment.evaluationMethod()).orElse(EvaluationMethod.DATASET).getValue())
                .bind("optimization_id", Optional.ofNullable(experiment.optimizationId())
                        .map(UUID::toString)
                        .orElse(""))
                .bind("status", Optional.ofNullable(experiment.status()).orElse(ExperimentStatus.COMPLETED).getValue())
                .bind("experiment_scores", Optional.ofNullable(experiment.experimentScores())
                        .filter(scores -> !scores.isEmpty())
                        .map(JsonUtils::writeValueAsString)
                        .orElse(""))
                .bind("dataset_version_id", Optional.ofNullable(experiment.datasetVersionId())
                        .map(UUID::toString)
                        .orElse(""))
                .bind("execution_policy", executionPolicyJson);

        statement.bind("project_id", Optional.ofNullable(experiment.projectId())
                .map(UUID::toString)
                .orElse(""));

        if (CollectionUtils.isNotEmpty(experiment.tags())) {
            statement.bind("tags", experiment.tags().toArray(String[]::new));
        } else {
            statement.bind("tags", new String[]{});
        }

        if (experiment.promptVersion() != null) {
            statement.bind("prompt_version_id", experiment.promptVersion().id());
            statement.bind("prompt_id", experiment.promptVersion().promptId());
        } else {
            statement.bindNull("prompt_version_id", UUID.class);
            statement.bindNull("prompt_id", UUID.class);
        }

        if (experiment.promptVersions() != null) {

            var versionMap = experiment.promptVersions()
                    .stream()
                    .collect(groupingBy(PromptVersionLink::promptId, mapping(PromptVersionLink::id, toList())));

            UUID[][] values = versionMap.keySet().stream()
                    .map(versionMap::get)
                    .map(ids -> ids.toArray(UUID[]::new))
                    .toArray(UUID[][]::new);

            statement.bind("prompt_ids", versionMap.keySet().toArray(UUID[]::new));
            statement.bind("prompt_version_ids", values);
        } else {
            statement.bind("prompt_ids", new UUID[]{});
            statement.bind("prompt_version_ids", new UUID[]{});
        }

        return makeFluxContextAware((userName, workspaceId) -> {
            log.info("Inserting experiment with id '{}', datasetId '{}', datasetName '{}', workspaceId '{}'",
                    experiment.id(), experiment.datasetId(), experiment.datasetName(), workspaceId);
            statement.bind("created_by", userName)
                    .bind("last_updated_by", userName)
                    .bind("workspace_id", workspaceId);
            return Flux.from(statement.execute());
        });
    }

    @WithSpan
    Mono<Experiment> getById(@NonNull UUID id) {
        log.info("Getting experiment by id '{}'", id);
        var limit = 1;
        var aggregationCriteria = AggregationBranchCountsCriteria.builder().id(id).build();

        return getAggregationBranchCounts(aggregationCriteria)
                .flatMap(counts -> {
                    boolean hasAggregated = counts.hasAggregated();
                    boolean hasRaw = counts.hasRaw();

                    return Mono.from(connectionFactory.create())
                            .flatMapMany(connection -> makeFluxContextAware((userName, workspaceId) -> {
                                var template = getSTWithLogComment(FIND, "get_experiment_by_id", workspaceId, userName,
                                        "");
                                addTracesPartitionedFlag(template);
                                addSpanWeeksBound(template);
                                template.add("id", id.toString());
                                template.add("limit", limit);
                                template.add("has_aggregated", hasAggregated);
                                template.add("has_raw", hasRaw);
                                return Flux.from(get(template.render(), connection,
                                        statement -> statement.bind("id", id).bind("limit", limit)
                                                .bind("workspace_id", workspaceId)
                                                .bind("zero_uuid", ExperimentGroupMappers.ZERO_UUID)));
                            }))
                            .flatMap(this::mapToDto)
                            .singleOrEmpty();
                });
    }

    /**
     * The experiment's own row, without any of the aggregations {@link #getById(UUID)} computes.
     * Aggregation columns come back null, so only callers that don't read them may use this.
     */
    @WithSpan
    Mono<Experiment> getMetadataById(@NonNull UUID id) {
        log.info("Getting experiment metadata by id '{}'", id);

        return Mono.from(connectionFactory.create())
                .flatMapMany(connection -> makeFluxContextAware((userName, workspaceId) -> {
                    var template = getSTWithLogComment(FIND_METADATA_BY_ID, "get_experiment_metadata_by_id",
                            workspaceId, userName, "experimentId=%s".formatted(id));
                    addTracesPartitionedFlag(template);
                    var statement = connection.createStatement(template.render())
                            .bind("id", id)
                            .bind("workspace_id", workspaceId);
                    return Flux.from(statement.execute());
                }))
                .flatMap(this::mapToDto)
                .singleOrEmpty();
    }

    @WithSpan
    Flux<Experiment> getByIds(@NonNull Set<UUID> ids) {
        log.info("Getting experiment by ids '{}'", ids);

        var aggregationCriteria = AggregationBranchCountsCriteria.builder()
                .idsList(ids)
                .build();

        return getAggregationBranchCounts(aggregationCriteria)
                .flatMapMany(counts -> {
                    boolean hasAggregated = counts.hasAggregated();
                    boolean hasRaw = counts.hasRaw();

                    return Mono.from(connectionFactory.create())
                            .flatMapMany(connection -> makeFluxContextAware((userName, workspaceId) -> {
                                var template = getSTWithLogComment(FIND, "get_experiments_by_ids", workspaceId,
                                        userName,
                                        ids.size());
                                addTracesPartitionedFlag(template);
                                addSpanWeeksBound(template);
                                template.add("ids_list", ids);
                                template.add("has_aggregated", hasAggregated);
                                template.add("has_raw", hasRaw);
                                return Flux.from(get(template.render(), connection,
                                        statement -> statement.bind("ids_list", ids.toArray(UUID[]::new))
                                                .bind("workspace_id", workspaceId)
                                                .bind("zero_uuid", ExperimentGroupMappers.ZERO_UUID)));
                            }));
                })
                .flatMap(this::mapToDto);
    }

    @WithSpan
    Flux<Experiment> get(@NonNull ExperimentStreamRequest request, UUID projectId) {
        log.info("Getting experiment by '{}'", request);
        return Mono.from(connectionFactory.create())
                .flatMapMany(connection -> makeFluxContextAware((userName, workspaceId) -> {
                    var template = getSTWithLogComment(FIND, "get_experiments_stream", workspaceId, userName, "");
                    addTracesPartitionedFlag(template);
                    addSpanWeeksBound(template);
                    template.add("name", request.name());
                    if (request.lastRetrievedId() != null) {
                        template.add("lastRetrievedId", request.lastRetrievedId());
                    }
                    template.add("has_aggregated", true);
                    template.add("has_raw", true);
                    template.add("limit", request.limit());
                    if (projectId != null) {
                        template.add("project_id", projectId);
                    }
                    return Flux.from(get(template.render(), connection,
                            statement -> {
                                statement.bind("name", request.name());
                                if (request.lastRetrievedId() != null) {
                                    statement = statement.bind("lastRetrievedId", request.lastRetrievedId());
                                }
                                if (projectId != null) {
                                    statement = statement.bind("project_id", projectId);
                                }
                                return statement.bind("limit", request.limit()).bind("workspace_id", workspaceId)
                                        .bind("zero_uuid", ExperimentGroupMappers.ZERO_UUID);
                            }));
                }))
                .flatMap(this::mapToDto);
    }

    private Publisher<? extends Result> get(String query, Connection connection, Function<Statement, Statement> bind) {
        var statement = connection.createStatement(query)
                .bind("entity_type", EntityType.TRACE.getType());
        return makeFluxContextAware(bindWorkspaceIdToFlux(bind.apply(statement)));
    }

    private Publisher<Experiment> mapToDto(Result result) {
        return result.map((row, rowMetadata) -> {
            List<PromptVersionLink> promptVersions = getPromptVersions(row);
            return Experiment.builder()
                    .id(row.get("id", UUID.class))
                    .datasetId(row.get("dataset_id", UUID.class))
                    .projectId(RowUtils.getOptionalValue(row, "project_id", UUID.class))
                    .name(row.get("name", String.class))
                    .metadata(getJsonNodeOrDefault(row.get("metadata", String.class)))
                    .tags(Optional.ofNullable(row.get("tags", String[].class))
                            .map(tags -> Arrays.stream(tags).collect(toSet()))
                            .filter(CollectionUtils::isNotEmpty)
                            .orElse(null))
                    .createdAt(row.get("created_at", Instant.class))
                    .lastUpdatedAt(row.get("last_updated_at", Instant.class))
                    .createdBy(row.get("created_by", String.class))
                    .lastUpdatedBy(row.get("last_updated_by", String.class))
                    .feedbackScores(getFeedbackScores(row, "feedback_scores"))
                    .comments(parseCommentsFromJson(row.get("comments_array_agg", String.class)))
                    .traceCount(row.get("trace_count", Long.class))
                    .duration(ExperimentGroupMappers.getDuration(row))
                    .totalEstimatedCost(ExperimentGroupMappers.getCostValue(row, "total_estimated_cost"))
                    .totalEstimatedCostAvg(ExperimentGroupMappers.getCostValue(row, "total_estimated_cost_avg"))
                    .usage(row.get("usage", Map.class))
                    .promptVersion(promptVersions.stream().findFirst().orElse(null))
                    .promptVersions(promptVersions.isEmpty() ? null : promptVersions)
                    .optimizationId(Optional.ofNullable(row.get("optimization_id", String.class))
                            .filter(str -> !str.isBlank())
                            .map(UUID::fromString)
                            .orElse(null))
                    .type(ExperimentType.fromString(row.get("type", String.class)))
                    .evaluationMethod(
                            EvaluationMethod.fromString(row.get("evaluation_method", String.class)).orElse(null))
                    .status(ExperimentStatus.fromString(row.get("status", String.class)))
                    .finishedAt(row.get("finished_at", Instant.class))
                    .experimentScores(getExperimentScores(row))
                    .datasetVersionId(Optional.ofNullable(row.get("dataset_version_id", String.class))
                            .filter(str -> !str.isBlank())
                            .map(UUID::fromString)
                            .orElse(null))
                    .passRate(getPassRateValue(row, "pass_rate"))
                    .passedCount(row.get("passed_count", Long.class))
                    .totalCount(row.get("total_count", Long.class))
                    .assertionScores(getAssertionScores(row, "assertion_scores"))
                    .build();
        });
    }

    private static BigDecimal getPassRateValue(Row row, String fieldName) {
        return row.get(fieldName, BigDecimal.class);
    }

    private List<PromptVersionLink> getPromptVersions(Row row) {
        Map<String, String[]> promptVersions = row.get("prompt_versions", Map.class);
        Optional<PromptVersionLink> promptVersion = Optional.ofNullable(row.get("prompt_version_id", UUID.class))
                .map(id -> PromptVersionLink.builder().promptId(row.get("prompt_id", UUID.class)).id(id).build());

        if (MapUtils.isEmpty(promptVersions)) {
            return promptVersion.stream().toList();
        }

        return Stream.concat(
                promptVersion.stream(),
                promptVersions.entrySet()
                        .stream()
                        .flatMap(entry -> Arrays.stream(entry.getValue())
                                .map(UUID::fromString)
                                .map(promptVersionId -> PromptVersionLink.builder()
                                        .promptId(UUID.fromString(entry.getKey()))
                                        .id(promptVersionId)
                                        .build())))
                .distinct()
                .toList();
    }

    public static List<FeedbackScoreAverage> getFeedbackScores(Row row, String columnName) {
        return getScoresAggregation(row, columnName);
    }

    public static List<AssertionScoreAverage> getAssertionScores(Row row, String columnName) {
        List<AssertionScoreAverage> scores = Optional
                .ofNullable(row.get(columnName, Map.class))
                .map(map -> (Map<String, ? extends Number>) map)
                .orElse(Map.of())
                .entrySet()
                .stream()
                .map(e -> new AssertionScoreAverage(e.getKey(),
                        BigDecimal.valueOf(e.getValue().doubleValue()).setScale(SCALE, RoundingMode.HALF_EVEN)))
                .toList();
        return scores.isEmpty() ? null : scores;
    }

    private static List<FeedbackScoreAverage> getScoresAggregation(Row row, String columnName) {
        List<FeedbackScoreAverage> scoresAvg = Optional
                .ofNullable(row.get(columnName, Map.class))
                .map(map -> (Map<String, ? extends Number>) map)
                .orElse(Map.of())
                .entrySet()
                .stream()
                .map(scores -> {
                    return new FeedbackScoreAverage(scores.getKey(),
                            BigDecimal.valueOf(scores.getValue().doubleValue()).setScale(SCALE,
                                    RoundingMode.HALF_EVEN));
                })
                .toList();

        return scoresAvg.isEmpty() ? null : scoresAvg;
    }

    public static List<ExperimentScore> getExperimentScores(Row row) {
        String experimentScoresJson = row.get("experiment_scores", String.class);
        if (StringUtils.isBlank(experimentScoresJson)) {
            return null;
        }
        try {
            List<ExperimentScore> scores = JsonUtils.readValue(experimentScoresJson,
                    ExperimentScore.LIST_TYPE_REFERENCE);
            return CollectionUtils.isEmpty(scores) ? null : scores;
        } catch (Exception e) {
            log.warn("Failed to deserialize experiment_scores from JSON: {}", experimentScoresJson, e);
            return null;
        }
    }

    @WithSpan
    Mono<ExperimentPage> find(
            int page, int size, @NonNull ExperimentSearchCriteria experimentSearchCriteria) {
        return Mono.deferContextual(ctx -> {
            // Run pre-queries in parallel: target project IDs and aggregated experiment counts
            var aggregationCriteria = AggregationBranchCountsCriteria.builder()
                    .experimentIds(experimentSearchCriteria.experimentIds())
                    .datasetId(experimentSearchCriteria.datasetId())
                    .projectId(experimentSearchCriteria.projectId())
                    .build();

            var targetProjectIdsMono = getTargetProjectIdsForExperiments(
                    TargetProjectsCriteria.from(experimentSearchCriteria));
            var branchCountsMono = getAggregationBranchCounts(aggregationCriteria);

            return Mono.zip(targetProjectIdsMono, branchCountsMono)
                    .flatMap(preQueryResults -> {
                        var targetProjectIds = preQueryResults.getT1();
                        var counts = preQueryResults.getT2();

                        boolean hasAggregated = counts.hasAggregated();
                        boolean hasRaw = counts.hasRaw();

                        return countTotal(experimentSearchCriteria, targetProjectIds, hasAggregated, hasRaw)
                                .flatMap(total -> find(page, size, experimentSearchCriteria, total,
                                        targetProjectIds, hasAggregated, hasRaw));
                    });
        });
    }

    private Mono<ExperimentPage> find(
            int page, int size, ExperimentSearchCriteria experimentSearchCriteria, Long total,
            Set<UUID> targetProjectIds, boolean hasAggregated, boolean hasRaw) {
        return Mono.from(connectionFactory.create())
                .flatMapMany(connection -> find(page, size, experimentSearchCriteria, connection,
                        targetProjectIds, hasAggregated, hasRaw))
                .flatMap(this::mapToDto)
                .collectList()
                .map(experiments -> new ExperimentPage(page, experiments.size(), total, experiments,
                        sortingFactory.getSortableFields()));
    }

    private Publisher<? extends Result> find(
            int page, int size, ExperimentSearchCriteria experimentSearchCriteria, Connection connection,
            Set<UUID> targetProjectIds, boolean hasAggregated, boolean hasRaw) {
        log.info("Finding experiments by '{}', page '{}', size '{}'", experimentSearchCriteria, page, size);

        return makeFluxContextAware((userName, workspaceId) -> {
            var sorting = sortingQueryBuilder.toOrderBySql(experimentSearchCriteria.sortingFields());

            var hasDynamicKeys = sortingQueryBuilder.hasDynamicKeys(experimentSearchCriteria.sortingFields());

            int offset = (page - 1) * size;

            var template = newFindTemplate(FIND, experimentSearchCriteria, "find_experiments", workspaceId);

            if (CollectionUtils.isNotEmpty(targetProjectIds)) {
                template.add("has_target_projects", true);
            }

            // Add branch flags to conditionally include/exclude UNION ALL branches
            template.add("has_aggregated", hasAggregated);
            template.add("has_raw", hasRaw);

            template.add("sort_fields", sorting);
            template.add("limit", size);
            template.add("offset", offset);

            var statement = connection.createStatement(template.render())
                    .bind("limit", size)
                    .bind("offset", offset)
                    .bind("workspace_id", workspaceId)
                    .bind("zero_uuid", ExperimentGroupMappers.ZERO_UUID);

            if (CollectionUtils.isNotEmpty(targetProjectIds)) {
                statement.bind("target_project_ids", targetProjectIds.toArray(UUID[]::new));
            }

            if (hasDynamicKeys) {
                statement = sortingQueryBuilder.bindDynamicKeys(statement, experimentSearchCriteria.sortingFields());
            }

            bindSearchCriteria(statement, experimentSearchCriteria, false);
            return Flux.from(statement.execute());
        });
    }

    private Mono<Long> countTotal(ExperimentSearchCriteria experimentSearchCriteria, Set<UUID> targetProjectIds,
            boolean hasAggregated, boolean hasRaw) {
        return Mono.from(connectionFactory.create())
                .flatMapMany(connection -> countTotal(experimentSearchCriteria, connection, targetProjectIds,
                        hasAggregated, hasRaw))
                .flatMap(result -> result.map((row, rowMetadata) -> row.get("count", Long.class)))
                .reduce(0L, Long::sum);
    }

    private Publisher<? extends Result> countTotal(
            ExperimentSearchCriteria experimentSearchCriteria, Connection connection, Set<UUID> targetProjectIds,
            boolean hasAggregated, boolean hasRaw) {
        log.info("Counting experiments by '{}'", experimentSearchCriteria);
        return makeFluxContextAware((userName, workspaceId) -> {
            var template = newFindTemplate(FIND_COUNT, experimentSearchCriteria, "count_experiments", workspaceId);

            // Add target project IDs flag to template (from separate query to reduce table scans)
            if (CollectionUtils.isNotEmpty(targetProjectIds)) {
                template.add("has_target_projects", true);
            }

            // Add branch flags to conditionally include/exclude UNION ALL branches
            template.add("has_aggregated", hasAggregated);
            template.add("has_raw", hasRaw);

            var statement = connection.createStatement(template.render())
                    .bind("workspace_id", workspaceId)
                    .bind("zero_uuid", ExperimentGroupMappers.ZERO_UUID);

            // Bind target project IDs (from separate query to reduce table scans)
            if (CollectionUtils.isNotEmpty(targetProjectIds)) {
                statement.bind("target_project_ids", targetProjectIds.toArray(UUID[]::new));
            }

            bindSearchCriteria(statement, experimentSearchCriteria, true);
            return Flux.from(statement.execute());
        });
    }

    private Mono<AggregatedExperimentCounts> getAggregationBranchCounts(
            @NonNull AggregationBranchCountsCriteria criteria) {
        return experimentAggregatesDAO.getAggregationBranchCounts(criteria);
    }

    /**
     * Enables the week bound the experiment reads of {@code traces} carry (OPIK-8343). They reach {@code traces}
     * through a trace-id set drawn from {@code experiment_items}, and that set prunes no partition on its own:
     * {@code traces} is partitioned on {@code id_at}, MATERIALIZED from the UUIDv7 {@code id} through
     * {@code UUIDv7ToDateTime}, a derivation the planner cannot see through. The bound names the weeks those same ids
     * resolve to, written as the partition key's own expression so ClickHouse matches it directly.
     * <p>
     * It cannot change results: every id in the {@code id IN} subquery contributes its own week, so no row that set
     * admits can fail the week set. That holds only while the two read the <b>same</b> relation, which is what to
     * check per site. Deriving through {@code toDateTime64(..., 0, 'UTC')} — the column's own type — is what keeps it
     * exact for an id past that type's range, where the stored value saturates and the derived one saturates with it;
     * {@code toUUIDOrZero} rather than {@code toUUID} so an unparseable id cannot fail the read, since such an id
     * matches no trace and the extra week it contributes is never load-bearing. {@code Date32} throughout rather than
     * {@code toMonday}, which wraps a far-future {@code id_at} and would turn the hint into a filter (OPIK-8241).
     * <p>
     * Gated because on the legacy {@code traces} the bound would be wrong rather than merely useless: that
     * {@code id_at} is a 32-bit {@code DateTime}, so a far-future id is filed under a wrapped past week this set does
     * not name, and there are no partitions to prune in exchange. {@code traceColumnsNonNullable} is what says which
     * table is live — the EXCHANGE that makes those columns non-nullable is the same one that puts the partitioned
     * successor behind the name, so {@code TraceDAO#deleteBatch} and {@code OptimizationDAO} already read it that way.
     */
    private void addTracesPartitionedFlag(ST template) {
        if (configuration.getDatabaseAnalyticsDataModel().traceColumnsNonNullable()) {
            template.add("traces_partitioned", true);
        }
    }

    private void addSpanWeeksBound(ST template) {
        if (configuration.getDatabaseAnalyticsDataModel().spanWeeksReadBounded()) {
            template.add("span_weeks_bound", true);
        }
    }

    private ST newFindTemplate(String query, ExperimentSearchCriteria criteria, String queryName, String workspaceId) {
        var template = getSTWithLogComment(query, queryName, workspaceId, "", "");
        addTracesPartitionedFlag(template);
        addSpanWeeksBound(template);
        Optional.ofNullable(criteria.datasetId())
                .ifPresent(datasetId -> template.add("dataset_id", datasetId));
        Optional.ofNullable(criteria.name())
                .ifPresent(name -> template.add("name", name));
        Optional.ofNullable(criteria.datasetIds())
                .ifPresent(datasetIds -> template.add("dataset_ids", datasetIds));
        Optional.ofNullable(criteria.promptId())
                .ifPresent(promptId -> template.add("prompt_ids", promptId));
        Optional.ofNullable(criteria.projectId())
                .ifPresent(projectId -> template.add("project_id", projectId));
        if (criteria.projectDeleted()) {
            template.add("project_deleted", true);
        }
        Optional.ofNullable(criteria.optimizationId())
                .ifPresent(optimizationId -> template.add("optimization_id", optimizationId));
        Optional.ofNullable(criteria.types())
                .filter(CollectionUtils::isNotEmpty)
                .ifPresent(types -> template.add("types", types));
        Optional.ofNullable(criteria.experimentIds())
                .filter(CollectionUtils::isNotEmpty)
                .ifPresent(experimentIds -> template.add("experiment_ids", experimentIds));
        Optional.ofNullable(criteria.filters())
                .flatMap(filters -> filterQueryBuilder.toAnalyticsDbFilters(filters, FilterStrategy.EXPERIMENT))
                .ifPresent(experimentFilters -> template.add("filters", experimentFilters));
        Optional.ofNullable(criteria.filters())
                .flatMap(filters -> filterQueryBuilder.toAnalyticsDbFilters(filters,
                        FilterStrategy.FEEDBACK_SCORES))
                .ifPresent(feedbackScoresFilters -> template.add("feedback_scores_filters", feedbackScoresFilters));
        Optional.ofNullable(criteria.filters())
                .flatMap(filters -> filterQueryBuilder.toAnalyticsDbFilters(filters,
                        FilterStrategy.FEEDBACK_SCORES_IS_EMPTY))
                .ifPresent(feedbackScoresEmptyFilters -> template.add("feedback_scores_empty_filters",
                        feedbackScoresEmptyFilters));
        Optional.ofNullable(criteria.filters())
                .flatMap(filters -> filterQueryBuilder.toAnalyticsDbFilters(filters,
                        FilterStrategy.FEEDBACK_SCORES_AGGREGATED))
                .ifPresent(
                        aggFilters -> template.add("feedback_scores_aggregated_filters", aggFilters));
        Optional.ofNullable(criteria.filters())
                .flatMap(filters -> filterQueryBuilder.toAnalyticsDbFilters(filters,
                        FilterStrategy.FEEDBACK_SCORES_AGGREGATED_IS_EMPTY))
                .ifPresent(aggEmptyFilters -> template.add("feedback_scores_aggregated_empty_filters",
                        aggEmptyFilters));
        Optional.ofNullable(criteria.filters())
                .flatMap(filters -> filterQueryBuilder.toAnalyticsDbFilters(filters,
                        FilterStrategy.EXPERIMENT_SCORES))
                .ifPresent(
                        experimentScoresFilters -> template.add("experiment_scores_filters", experimentScoresFilters));
        Optional.ofNullable(criteria.filters())
                .flatMap(filters -> filterQueryBuilder.toAnalyticsDbFilters(filters,
                        FilterStrategy.EXPERIMENT_SCORES_IS_EMPTY))
                .ifPresent(experimentScoresEmptyFilters -> template.add("experiment_scores_empty_filters",
                        experimentScoresEmptyFilters));
        Optional.ofNullable(criteria.filters())
                .flatMap(filters -> filterQueryBuilder.toAnalyticsDbFilters(filters,
                        FilterStrategy.EXPERIMENT_SCORES_AGGREGATED))
                .ifPresent(f -> template.add("experiment_scores_agg_filters", f));
        Optional.ofNullable(criteria.filters())
                .flatMap(filters -> filterQueryBuilder.toAnalyticsDbFilters(filters,
                        FilterStrategy.EXPERIMENT_SCORES_AGGREGATED_IS_EMPTY))
                .ifPresent(f -> template.add("experiment_scores_agg_empty_filters", f));
        return template;
    }

    private void bindSearchCriteria(Statement statement, ExperimentSearchCriteria criteria, boolean isCount) {
        ExperimentSearchCriteriaBinder.bindSearchCriteria(
                statement,
                criteria,
                filterQueryBuilder,
                FILTER_STRATEGIES,
                !isCount // Bind entity_type when not a count query
        );
    }

    @WithSpan
    Flux<Experiment> findByName(String name) {
        Preconditions.checkArgument(StringUtils.isNotBlank(name), "Argument 'name' must not be blank");
        return Mono.from(connectionFactory.create())
                .flatMapMany(connection -> findByName(name, null, connection))
                .flatMap(this::mapToDto);
    }

    @WithSpan
    Flux<Experiment> findByName(String name, @NonNull UUID projectId) {
        Preconditions.checkArgument(StringUtils.isNotBlank(name), "Argument 'name' must not be blank");
        return Mono.from(connectionFactory.create())
                .flatMapMany(connection -> findByName(name, projectId, connection))
                .flatMap(this::mapToDto);
    }

    private Publisher<? extends Result> findByName(String name, UUID projectId, Connection connection) {
        return makeFluxContextAware((userName, workspaceId) -> {
            log.info("Finding experiment by name '{}'", name);
            var template = getSTWithLogComment(FIND_BY_NAME, "find_experiments_by_name", workspaceId, userName, "");
            if (projectId != null) {
                template.add("project_id", true);
            }
            var statement = connection.createStatement(template.render())
                    .bind("name", name)
                    .bind("workspace_id", workspaceId);
            if (projectId != null) {
                statement.bind("project_id", projectId);
            }
            return Flux.from(statement.execute());
        });
    }

    @WithSpan
    public Flux<WorkspaceAndResourceId> getExperimentWorkspaces(@NonNull Set<UUID> experimentIds) {
        if (experimentIds.isEmpty()) {
            return Flux.empty();
        }
        return Mono.from(connectionFactory.create())
                .flatMapMany(connection -> {
                    var statement = connection.createStatement(FIND_EXPERIMENT_AND_WORKSPACE_BY_EXPERIMENT_IDS);
                    statement.bind("experiment_ids", experimentIds.toArray(UUID[]::new));
                    return statement.execute();
                })
                .flatMap(result -> result.map((row, rowMetadata) -> new WorkspaceAndResourceId(
                        row.get("workspace_id", String.class),
                        row.get("id", UUID.class))));
    }

    public record ExperimentPolicyInfo(UUID experimentId, ExecutionPolicy policy, UUID datasetVersionId) {
    }

    public Flux<ExperimentPolicyInfo> getExecutionPoliciesByIds(@NonNull Set<UUID> experimentIds) {
        if (experimentIds.isEmpty()) {
            return Flux.empty();
        }
        return Mono.from(connectionFactory.create())
                .flatMapMany(connection -> {
                    var statement = connection.createStatement(FIND_EXECUTION_POLICY_BY_EXPERIMENT_IDS)
                            .bind("experiment_ids", experimentIds.toArray(UUID[]::new));
                    return makeFluxContextAware(bindWorkspaceIdToFlux(statement));
                })
                .flatMap(result -> result.map((row, rowMetadata) -> {
                    var id = row.get("id", UUID.class);
                    var policy = ExecutionPolicyMapper.fromJson(row.get("execution_policy", String.class));
                    var versionIdStr = row.get("dataset_version_id", String.class);
                    var versionId = (versionIdStr != null && !versionIdStr.isBlank())
                            ? UUID.fromString(versionIdStr)
                            : null;
                    return new ExperimentPolicyInfo(id,
                            policy != null ? policy : ExecutionPolicy.DEFAULT, versionId);
                }));
    }

    @WithSpan
    public Mono<Long> delete(Set<UUID> ids) {

        Preconditions.checkArgument(CollectionUtils.isNotEmpty(ids), "Argument 'ids' must not be empty");

        log.info("Deleting experiments by ids, size '{}'", ids.size());

        return Mono.from(connectionFactory.create())
                .flatMapMany(connection -> delete(ids, connection))
                .flatMap(Result::getRowsUpdated)
                .reduce(Long::sum)
                .doFinally(signalType -> {
                    if (signalType == SignalType.ON_COMPLETE) {
                        log.info("Deleted experiments by ids, size '{}'", ids.size());
                    }
                });
    }

    @WithSpan
    Flux<BiInformationResponse.BiInformation> getExperimentBIInformation() {
        return Mono.from(connectionFactory.create())
                .flatMapMany(this::getBiDailyData)
                .flatMap(result -> result.map((row, rowMetadata) -> BiInformationResponse.BiInformation.builder()
                        .workspaceId(row.get("workspace_id", String.class))
                        .user(row.get("user", String.class))
                        .count(row.get("experiment_count", Long.class)).build()));
    }

    private Publisher<? extends Result> getBiDailyData(Connection connection) {
        return connection.createStatement(EXPERIMENT_DAILY_BI_INFORMATION)
                .bind("excluded_names", DemoData.EXPERIMENTS)
                .execute();
    }

    private Flux<? extends Result> delete(Set<UUID> ids, Connection connection) {

        var statement = connection.createStatement(DELETE_BY_IDS)
                .bind("ids", ids.toArray(UUID[]::new));

        return makeFluxContextAware(bindWorkspaceIdToFlux(statement));
    }

    @WithSpan
    public Flux<DatasetLastExperimentCreated> getMostRecentCreatedExperimentFromDatasets(Set<UUID> datasetIds) {
        Preconditions.checkArgument(CollectionUtils.isNotEmpty(datasetIds), "Argument 'datasetIds' must not be empty");

        return Mono.from(connectionFactory.create())
                .flatMapMany(connection -> {
                    var statement = connection.createStatement(FIND_MOST_RECENT_CREATED_EXPERIMENT_BY_DATASET_IDS);
                    statement.bind("dataset_ids", datasetIds.toArray(UUID[]::new));
                    return makeFluxContextAware(bindWorkspaceIdToFlux(statement));
                })
                .flatMap(result -> result.map((row, rowMetadata) -> new DatasetLastExperimentCreated(
                        row.get("dataset_id", UUID.class),
                        row.get("created_at", Instant.class))));
    }

    @WithSpan
    /**
     * @param datasetVersionIds empty for every version, otherwise only experiments run against one of them
     */
    public Mono<Set<UUID>> findIdsByDatasetId(@NonNull UUID datasetId, @NonNull Set<UUID> datasetVersionIds,
            boolean includeUnversioned) {
        return Mono.from(connectionFactory.create())
                .flatMapMany(connection -> makeFluxContextAware((userName, workspaceId) -> {
                    var template = getSTWithLogComment(FIND_IDS_BY_DATASET_ID,
                            "find_experiment_ids_by_dataset_id", workspaceId, userName, datasetId);
                    if (!datasetVersionIds.isEmpty()) {
                        template.add("dataset_version_ids", true);
                        template.add("include_unversioned", includeUnversioned);
                    }
                    var statement = connection.createStatement(template.render())
                            .bind("workspace_id", workspaceId)
                            .bind("dataset_id", datasetId);
                    if (!datasetVersionIds.isEmpty()) {
                        statement.bind("dataset_version_ids",
                                datasetVersionIds.stream().map(UUID::toString).toArray(String[]::new));
                    }
                    return Flux.from(statement.execute());
                }))
                .flatMap(result -> result.map((row, rowMetadata) -> row.get("id", UUID.class)))
                .collect(toSet());
    }

    @WithSpan
    public Mono<List<DatasetEventInfoHolder>> getExperimentsDatasetInfo(Set<UUID> ids) {
        Preconditions.checkArgument(CollectionUtils.isNotEmpty(ids), "Argument 'ids' must not be empty");

        return Mono.from(connectionFactory.create())
                .flatMapMany(connection -> makeFluxContextAware((userName, workspaceId) -> {
                    var template = getSTWithLogComment(FIND_EXPERIMENT_DATASET_ID_EXPERIMENT_IDS,
                            "get_experiments_dataset_info", workspaceId, userName, ids.size());
                    template.add("experiment_ids", ids);
                    var statement = connection.createStatement(template.render())
                            .bind("experiment_ids", ids.toArray(UUID[]::new))
                            .bind("workspace_id", workspaceId);
                    return Flux.from(statement.execute());
                }))
                .flatMap(this::mapDatasetInfo)
                .collectList();
    }

    @WithSpan
    public Mono<List<DatasetEventInfoHolder>> findAllDatasetIds(@NonNull DatasetCriteria criteria) {
        return Mono.from(connectionFactory.create())
                .flatMapMany(connection -> makeFluxContextAware((userName, workspaceId) -> {
                    var template = getSTWithLogComment(FIND_EXPERIMENT_DATASET_ID_EXPERIMENT_IDS,
                            "find_all_dataset_ids", workspaceId, userName, "");

                    bindFindAllDatasetIdsTemplateParams(criteria, template);

                    var statement = connection.createStatement(template.render())
                            .bind("workspace_id", workspaceId);

                    bindFindAllDatasetIdsParams(criteria, statement);

                    return Flux.from(statement.execute());
                }))
                .flatMap(this::mapDatasetInfo)
                .collectList();
    }

    private void bindFindAllDatasetIdsTemplateParams(DatasetCriteria criteria, ST template) {
        if (criteria.promptId() != null) {
            template.add("prompt_ids", criteria.promptId());
        }
    }

    private void bindFindAllDatasetIdsParams(DatasetCriteria criteria, Statement statement) {
        if (criteria.promptId() != null) {
            statement.bind("prompt_ids", List.of(criteria.promptId()).toArray(UUID[]::new));
        }
    }

    private Publisher<DatasetEventInfoHolder> mapDatasetInfo(Result result) {
        return result.map((row, rowMetadata) -> new DatasetEventInfoHolder(row.get("dataset_id", UUID.class),
                ExperimentType.fromString(row.get("type", String.class))));
    }

    public Mono<Long> getDailyCreatedCount() {
        return Mono.from(connectionFactory.create())
                .flatMapMany(connection -> connection.createStatement(EXPERIMENT_DAILY_BI_INFORMATION)
                        .bind("excluded_names", DemoData.EXPERIMENTS)
                        .execute())
                .flatMap(result -> result.map((row, rowMetadata) -> row.get("experiment_count", Long.class)))
                .reduce(0L, Long::sum);
    }

    @WithSpan
    public Flux<ExperimentGroupItem> findGroups(@NonNull ExperimentGroupCriteria criteria) {
        log.info("Finding experiment groups by criteria '{}'", criteria);

        return executeQueryWithTargetProjects(
                FIND_GROUPS,
                "find_experiment_groups",
                criteria,
                this::mapExperimentGroupItem);
    }

    @WithSpan
    public Flux<ExperimentGroupAggregationItem> findGroupsAggregations(
            @NonNull ExperimentGroupCriteria criteria) {
        log.info("Finding experiment groups aggregations by criteria '{}'", criteria);

        return executeQueryWithTargetProjects(
                FIND_GROUPS_AGGREGATIONS,
                "find_experiment_groups_aggregations",
                criteria,
                this::mapExperimentGroupAggregationItem);
    }

    private <T> Flux<T> executeQueryWithTargetProjects(
            String queryTemplate,
            String queryName,
            ExperimentGroupCriteria criteria,
            BiFunction<Result, Integer, Publisher<T>> resultMapper) {

        return Flux.deferContextual(ctx -> {
            String workspaceId = ctx.get(RequestContext.WORKSPACE_ID);

            var targetProjectIdsMono = getTargetProjectIdsForExperiments(TargetProjectsCriteria.from(criteria));
            // Scoped by project so a single non-aggregated experiment elsewhere in the workspace doesn't keep
            // the raw branch for every grouping request; project is the only scope the grouping criteria has.
            var branchCountsMono = getAggregationBranchCounts(AggregationBranchCountsCriteria.builder()
                    .projectId(criteria.projectId())
                    .build());

            return Mono.zip(targetProjectIdsMono, branchCountsMono)
                    .flatMapMany(preQueryResults -> {
                        var targetProjectIds = preQueryResults.getT1();
                        var counts = preQueryResults.getT2();

                        boolean hasTargetProjects = CollectionUtils.isNotEmpty(targetProjectIds);
                        boolean hasAggregated = counts.hasAggregated();
                        boolean hasRaw = counts.hasRaw();

                        return Mono.from(connectionFactory.create())
                                .flatMapMany(connection -> {
                                    var template = newGroupTemplate(queryTemplate, criteria, queryName, workspaceId);

                                    if (hasTargetProjects) {
                                        template.add("has_target_projects", true);
                                    }
                                    template.add("has_aggregated", hasAggregated);
                                    template.add("has_raw", hasRaw);

                                    var statement = connection.createStatement(template.render());

                                    bindGroupCriteria(statement, criteria);

                                    if (hasTargetProjects) {
                                        statement.bind("target_project_ids", targetProjectIds.toArray(UUID[]::new));
                                    }

                                    return makeFluxContextAware(bindWorkspaceIdToFlux(statement));
                                })
                                .flatMap(result -> resultMapper.apply(result, criteria.groups().size()));
                    });
        });
    }

    private ST newGroupTemplate(String query, ExperimentGroupCriteria criteria, String queryName, String workspaceId) {
        var template = getSTWithLogComment(query, queryName, workspaceId, "", "");
        addTracesPartitionedFlag(template);
        addSpanWeeksBound(template);

        ExperimentGroupMappers.applyGroupCriteriaToTemplate(template, criteria, filterQueryBuilder);
        groupingQueryBuilder.addGroupingTemplateParams(criteria.groups(), template);

        return template;
    }

    private void bindGroupCriteria(Statement statement, ExperimentGroupCriteria criteria) {
        ExperimentGroupMappers.bindGroupCriteria(statement, criteria, filterQueryBuilder);
        statement.bind("zero_uuid", ExperimentGroupMappers.ZERO_UUID);
    }

    /**
     * Get target project IDs from traces for the given experiments.
     * This is executed as a separate query to reduce traces, spans, and feedback_scores table scans in the main query.
     */
    private Mono<Set<UUID>> getTargetProjectIdsForExperiments(TargetProjectsCriteria criteria) {
        // Skip optimization when shouldSkipOptimization() returns true (e.g., projectDeleted=true)
        if (criteria.shouldSkipOptimization()) {
            log.info("Skipping target project IDs optimization due to projectDeleted='{}', criteria='{}'",
                    criteria.projectDeleted(), criteria);
            return Mono.just(Set.of());
        }

        return Mono.from(connectionFactory.create())
                .flatMap(connection -> {
                    var template = TemplateUtils.newST(SELECT_TARGET_PROJECTS);
                    addTracesPartitionedFlag(template);

                    Optional.ofNullable(criteria.datasetId())
                            .ifPresent(datasetId -> template.add("dataset_id", datasetId));
                    Optional.ofNullable(criteria.name())
                            .ifPresent(name -> template.add("name", name));
                    Optional.ofNullable(criteria.datasetIds())
                            .filter(CollectionUtils::isNotEmpty)
                            .ifPresent(datasetIds -> template.add("dataset_ids", datasetIds));
                    Optional.ofNullable(criteria.promptId())
                            .ifPresent(promptId -> template.add("prompt_ids", promptId));
                    Optional.ofNullable(criteria.optimizationId())
                            .ifPresent(optimizationId -> template.add("optimization_id", optimizationId));
                    Optional.ofNullable(criteria.types())
                            .filter(CollectionUtils::isNotEmpty)
                            .ifPresent(types -> template.add("types", types));
                    Optional.ofNullable(criteria.experimentIds())
                            .filter(CollectionUtils::isNotEmpty)
                            .ifPresent(experimentIds -> template.add("experiment_ids", experimentIds));
                    Optional.ofNullable(criteria.filters())
                            .flatMap(filters -> filterQueryBuilder.toAnalyticsDbFilters(filters,
                                    FilterStrategy.EXPERIMENT))
                            .ifPresent(experimentFilters -> template.add("filters", experimentFilters));

                    template.add("log_comment", "get_target_project_ids_for_experiments");

                    String query = template.render();

                    var statement = connection.createStatement(query);

                    // Bind the same criteria as the main query
                    Optional.ofNullable(criteria.datasetId())
                            .ifPresent(datasetId -> statement.bind("dataset_id", datasetId));
                    Optional.ofNullable(criteria.name())
                            .ifPresent(name -> statement.bind("name", name));
                    Optional.ofNullable(criteria.datasetIds())
                            .filter(CollectionUtils::isNotEmpty)
                            .ifPresent(datasetIds -> statement.bind("dataset_ids", datasetIds.toArray(UUID[]::new)));
                    Optional.ofNullable(criteria.promptId())
                            .ifPresent(
                                    promptId -> statement.bind("prompt_ids", List.of(promptId).toArray(UUID[]::new)));
                    Optional.ofNullable(criteria.optimizationId())
                            .ifPresent(optimizationId -> statement.bind("optimization_id", optimizationId));
                    Optional.ofNullable(criteria.types())
                            .filter(CollectionUtils::isNotEmpty)
                            .ifPresent(types -> statement.bind("types", types));
                    Optional.ofNullable(criteria.experimentIds())
                            .filter(CollectionUtils::isNotEmpty)
                            .ifPresent(experimentIds -> statement.bind("experiment_ids",
                                    experimentIds.toArray(UUID[]::new)));
                    Optional.ofNullable(criteria.filters())
                            .ifPresent(filters -> {
                                filterQueryBuilder.bind(statement, filters, FilterStrategy.EXPERIMENT);
                            });

                    statement.bind("zero_uuid", ExperimentGroupMappers.ZERO_UUID);

                    return makeFluxContextAware(bindWorkspaceIdToFlux(statement))
                            .flatMap(result -> result.map((row, metadata) -> {
                                var projectId = row.get("project_id", String.class);
                                return projectId != null && !projectId.isEmpty() ? UUID.fromString(projectId) : null;
                            }))
                            .filter(Objects::nonNull)
                            .collect(Collectors.toSet())
                            .doOnNext(projectIds -> log.info(
                                    "Target project IDs query returned '{}' project IDs: '{}', criteria='{}'",
                                    projectIds.size(), projectIds, criteria));
                });
    }

    private Publisher<ExperimentGroupItem> mapExperimentGroupItem(Result result, int groupsCount) {
        return result.map((row, rowMetadata) -> ExperimentGroupMappers.toExperimentGroupItem(row, groupsCount));
    }

    private Publisher<ExperimentGroupAggregationItem> mapExperimentGroupAggregationItem(Result result,
            int groupsCount) {
        return result.map((row, rowMetadata) -> {

            var groupValues = IntStream.range(0, groupsCount)
                    .mapToObj(i -> "group_" + i)
                    .map(columnName -> row.get(columnName, String.class))
                    .toList();

            var experimentCount = row.get("experiment_count", Long.class);
            var traceCount = row.get("trace_count", Long.class);
            var totalEstimatedCost = ExperimentGroupMappers.getCostValue(row, "total_estimated_cost");
            var totalEstimatedCostAvg = ExperimentGroupMappers.getCostValue(row, "total_estimated_cost_avg");
            var duration = ExperimentGroupMappers.getDuration(row);
            var feedbackScores = getFeedbackScores(row, "feedback_scores");
            var experimentScores = getFeedbackScores(row, "experiment_scores");

            var passRateAvg = getPassRateValue(row, "pass_rate_avg");
            var passedCountSum = row.get("passed_count_sum", Long.class);
            var totalCountSum = row.get("total_count_sum", Long.class);
            var assertionScores = getAssertionScores(row, "assertion_scores");

            return ExperimentGroupAggregationItem.builder()
                    .groupValues(groupValues)
                    .experimentCount(experimentCount)
                    .traceCount(traceCount)
                    .totalEstimatedCost(totalEstimatedCost)
                    .totalEstimatedCostAvg(totalEstimatedCostAvg)
                    .duration(duration)
                    .feedbackScores(feedbackScores)
                    .experimentScores(experimentScores)
                    .passRateAvg(passRateAvg)
                    .passedCountSum(passedCountSum)
                    .totalCountSum(totalCountSum)
                    .assertionScores(assertionScores)
                    .build();
        });
    }

    @WithSpan
    Mono<Void> update(@NonNull UUID id, @NonNull ExperimentUpdate experimentUpdate) {
        log.info("Updating experiment with id '{}'", id);
        return Mono.from(connectionFactory.create())
                .flatMapMany(connection -> updateWithInsert(Set.of(id), experimentUpdate, false, "update_experiment",
                        connection))
                .then();
    }

    Mono<Void> update(@NonNull Set<UUID> ids, @NonNull ExperimentUpdate update, boolean mergeTags) {
        Preconditions.checkArgument(!ids.isEmpty(), "experiment IDs must not be empty");
        log.info("Updating batch of '{}' experiments", ids.size());
        return Mono.from(connectionFactory.create())
                .flatMapMany(
                        connection -> updateWithInsert(ids, update, mergeTags, "bulk_update_experiments", connection))
                .then();
    }

    private Publisher<? extends Result> updateWithInsert(@NonNull Set<UUID> ids,
            @NonNull ExperimentUpdate experimentUpdate,
            boolean mergeTags, String queryName, Connection connection) {

        return makeFluxContextAware((userName, workspaceId) -> {
            var template = buildUpdateTemplate(experimentUpdate, mergeTags, queryName, workspaceId);
            String sql = template.render();

            Statement statement = connection.createStatement(sql);
            bindUpdateParams(experimentUpdate, statement);
            statement.bind("ids", ids.toArray(UUID[]::new))
                    .bind("workspace_id", workspaceId)
                    .bind("user_name", userName);

            return Flux.from(statement.execute());
        });
    }

    private ST buildUpdateTemplate(ExperimentUpdate experimentUpdate, boolean mergeTags, String queryName,
            String workspaceId) {
        var template = getSTWithLogComment(UPDATE, queryName, workspaceId, "", "");

        if (StringUtils.isNotBlank(experimentUpdate.name())) {
            template.add("name", experimentUpdate.name());
        }

        if (experimentUpdate.metadata() != null) {
            template.add("metadata", experimentUpdate.metadata().toString());
        }

        TagOperations.configureTagTemplate(template, experimentUpdate, mergeTags);

        if (experimentUpdate.type() != null) {
            template.add("type", experimentUpdate.type().getValue());
        }

        if (experimentUpdate.status() != null) {
            template.add("status", experimentUpdate.status().getValue());
        }

        if (experimentUpdate.finished()) {
            template.add("finished", true);
        }

        if (experimentUpdate.experimentScores() != null) {
            template.add("experiment_scores", true);
        }

        return template;
    }

    private void bindUpdateParams(ExperimentUpdate experimentUpdate, Statement statement) {
        if (StringUtils.isNotBlank(experimentUpdate.name())) {
            statement.bind("name", experimentUpdate.name());
        }

        if (experimentUpdate.metadata() != null) {
            statement.bind("metadata", experimentUpdate.metadata().toString());
        }

        TagOperations.bindTagParams(statement, experimentUpdate);

        if (experimentUpdate.type() != null) {
            statement.bind("type", experimentUpdate.type().getValue());
        }

        if (experimentUpdate.status() != null) {
            statement.bind("status", experimentUpdate.status().getValue());
        }

        if (experimentUpdate.experimentScores() != null) {
            String scoresJson = experimentUpdate.experimentScores().isEmpty()
                    ? ""
                    : JsonUtils.writeValueAsString(experimentUpdate.experimentScores());
            statement.bind("experiment_scores", scoresJson);
        }
    }

}
