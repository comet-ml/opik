package com.comet.opik.domain;

import com.clickhouse.client.api.Client;
import com.clickhouse.client.api.query.QuerySettings;
import com.comet.opik.api.Column;
import com.comet.opik.api.DatasetItem;
import com.comet.opik.api.DatasetItem.DatasetItemPage;
import com.comet.opik.api.DatasetItemBatchUpdate;
import com.comet.opik.api.DatasetItemEdit;
import com.comet.opik.api.ExecutionPolicy;
import com.comet.opik.api.ExperimentItem;
import com.comet.opik.api.PairCounts;
import com.comet.opik.api.PairItemsPage;
import com.comet.opik.api.PairItemsView;
import com.comet.opik.api.ProjectStats;
import com.comet.opik.api.filter.DatasetItemFilter;
import com.comet.opik.api.filter.ExperimentsComparisonFilter;
import com.comet.opik.api.filter.Filter;
import com.comet.opik.api.sorting.Direction;
import com.comet.opik.api.sorting.SortableFields;
import com.comet.opik.api.sorting.SortingFactoryDatasets;
import com.comet.opik.api.sorting.SortingField;
import com.comet.opik.domain.experiments.aggregations.AggregatedExperimentCounts;
import com.comet.opik.domain.experiments.aggregations.AggregationBranchCountsCriteria;
import com.comet.opik.domain.experiments.aggregations.ExperimentAggregatesDAO;
import com.comet.opik.domain.filter.FilterQueryBuilder;
import com.comet.opik.domain.filter.FilterStrategy;
import com.comet.opik.domain.sorting.SortingQueryBuilder;
import com.comet.opik.infrastructure.FilterUtils;
import com.comet.opik.infrastructure.OpikConfiguration;
import com.comet.opik.infrastructure.auth.RequestContext;
import com.comet.opik.infrastructure.cache.Cacheable;
import com.comet.opik.infrastructure.db.JsonEachRowBulkInsert;
import com.comet.opik.infrastructure.db.TransactionTemplateAsync;
import com.comet.opik.infrastructure.db.ZeroRowsRetryPolicy;
import com.comet.opik.utils.AsyncUtils;
import com.comet.opik.utils.ErrorUtils;
import com.comet.opik.utils.template.TemplateUtils;
import com.fasterxml.jackson.databind.JsonNode;
import com.google.inject.ImplementedBy;
import io.opentelemetry.instrumentation.annotations.WithSpan;
import io.r2dbc.spi.Result;
import io.r2dbc.spi.Statement;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import jakarta.ws.rs.InternalServerErrorException;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.codec.digest.DigestUtils;
import org.apache.commons.collections4.CollectionUtils;
import org.apache.commons.lang3.StringUtils;
import org.stringtemplate.v4.ST;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import static com.comet.opik.domain.AsyncContextUtils.bindWorkspaceIdToFlux;
import static com.comet.opik.domain.DatasetItemResultMapper.serializeEvaluators;
import static com.comet.opik.domain.DatasetItemResultMapper.serializeExecutionPolicy;
import static com.comet.opik.infrastructure.FilterUtils.getLogComment;
import static com.comet.opik.infrastructure.FilterUtils.getSTWithLogComment;
import static com.comet.opik.infrastructure.instrumentation.InstrumentAsyncUtils.Segment;
import static com.comet.opik.infrastructure.instrumentation.InstrumentAsyncUtils.endSegment;
import static com.comet.opik.infrastructure.instrumentation.InstrumentAsyncUtils.startSegment;
import static com.comet.opik.utils.AsyncUtils.makeFluxContextAware;
import static com.comet.opik.utils.AsyncUtils.makeMonoContextAware;
import static com.comet.opik.utils.JsonUtils.getJsonNodeFromStringWithFallback;
import static java.util.Collections.emptyList;

@ImplementedBy(DatasetItemVersionDAOImpl.class)
public interface DatasetItemVersionDAO {
    Mono<DatasetItemPage> getItems(DatasetItemSearchCriteria searchCriteria, int page, int size, UUID versionId);

    /**
     * Get dataset items with their associated experiment items.
     * This method joins dataset items with experiment items, traces, feedback scores, and comments.
     *
     * @param searchCriteria the search criteria including experiment IDs
     * @param page the page number
     * @param size the page size
     * @param versionId the dataset version ID
     * @return a Mono containing the page of dataset items with experiment items
     */
    Mono<DatasetItemPage> getItemsWithExperimentItems(DatasetItemSearchCriteria searchCriteria, int page, int size,
            String versionId);

    Mono<PairItemsPage> getTestSuitePairItems(VerifiedTestSuitePair pair, PairItemsCriteria criteria);

    Flux<ExperimentItem> streamExperimentItems(DatasetExperimentItemStreamCriteria criteria);

    Mono<List<Column>> getExperimentItemsOutputColumns(UUID datasetId, Set<UUID> experimentIds);

    Mono<ProjectStats> getExperimentItemsStats(UUID datasetId, UUID versionId, Set<UUID> experimentIds,
            List<ExperimentsComparisonFilter> filters);

    Flux<DatasetItem> getItems(UUID datasetId, UUID versionId, int limit, UUID lastRetrievedId);

    Flux<DatasetItem> getItems(UUID datasetId, UUID versionId, int limit, UUID lastRetrievedId,
            @NonNull List<DatasetItemFilter> filters);

    Flux<DatasetItemIdAndHash> getItemIdsAndHashes(UUID datasetId, UUID versionId);

    /**
     * Finds the row id that each of {@code itemIds} already has in the given version.
     * <p>
     * Bounded alternative to {@link #getItemIdsAndHashes(UUID, UUID)} for the insert path, which classifies an
     * incoming batch as new vs. updated and rewrites an updated item on its existing row, so the version keeps
     * one row per item. Rows read scale with the batch size instead of the version size.
     *
     * @param itemIds the stable ids to look up. Null or empty yields an empty result without querying.
     * @return one entry per {@code itemIds} present in the version; when an item has several rows, the highest
     *         row id, the one the copy into the next version, the batch update and the item edit keep
     */
    Flux<DatasetItemRowId> findExistingRowIds(UUID datasetId, UUID versionId, Set<UUID> itemIds);

    /**
     * Copies items from a source version to a new target version directly within dataset_item_versions.
     * Each copied item gets a new UUIDv7 but retains the same dataset_item_id.
     * <p>
     * Optionally excludes items matching filters (items matching filters will NOT be copied).
     * If excludeFilters is null or empty, all items are copied.
     *
     * @param datasetId the dataset ID
     * @param sourceDatasetId the source dataset to copy rows from (typically equals targetDatasetId;
     *                        OPIK-6696 allows them to differ when the caller wants to read carry-forward
     *                        rows from a stable upstream dataset to avoid multi-replica read-after-write)
     * @param sourceVersionId the source version to copy from
     * @param targetDatasetId the destination dataset (inserted rows carry this dataset_id, not source's)
     * @param targetVersionId the new version ID to copy to
     * @param excludeFilters optional filters to exclude items (null or empty = copy all)
     * @param uuids pre-generated UUIDv7 pool for the new item IDs (should be at least 2x expected item count)
     * @return the number of items copied
     */
    Mono<Long> copyVersionItems(UUID sourceDatasetId, UUID sourceVersionId,
            UUID targetDatasetId, UUID targetVersionId,
            List<DatasetItemFilter> excludeFilters, List<UUID> uuids);

    /**
     * Apply delta changes to create a new dataset version.
     * Added and edited items should already have their row IDs (id field) set.
     * Unchanged items will be copied with UUIDs from unchangedUuids.
     *
     * @param datasetId         Dataset ID
     * @param datasetId         Dataset whose versions are being mutated (destination)
     * @param newVersionId      New version ID to create
     * @param addedItems        Items to add (with id already set)
     * @param editedItems       Items to edit (with id already set)
     * @param deletedIds        Stable dataset_item_ids to delete
     * @param unchangedUuids    UUIDs to assign to unchanged items (pre-generated in correct order)
     * @param additionalExcludeIds  Extra stable IDs to exclude from the copy (callers that ran a separate
     *                              edit/insert step pass those IDs here)
     * @param copyFromDatasetId Dataset to read carry-forward rows from. OPIK-6696: when this differs
     *                          from {@code datasetId}, the COPY reads from a (typically stable) source
     *                          version instead of the destination's just-minted prior version,
     *                          avoiding the multi-replica read-after-write window.
     * @param copyFromVersionId Version within {@code copyFromDatasetId} to read carry-forward rows from
     * @return Number of items in the new version
     */
    Mono<Long> applyDelta(UUID datasetId, UUID newVersionId,
            List<DatasetItem> addedItems, List<DatasetItem> editedItems, Set<UUID> deletedIds,
            List<UUID> unchangedUuids, Set<UUID> additionalExcludeIds,
            UUID copyFromDatasetId, UUID copyFromVersionId);

    /**
     * Edit items via INSERT...SELECT. Reads each item's base row from
     * {@code (sourceDatasetId, sourceVersionId)} and inserts the edited row into
     * {@code (targetDatasetId, newVersionId)}. OPIK-6696: source coords may point at a stable
     * upstream version to avoid the destination's read-after-write window.
     */
    Mono<Long> editItemsViaSelectInsert(UUID sourceDatasetId, UUID sourceVersionId,
            UUID targetDatasetId, UUID newVersionId,
            List<DatasetItemEdit> editedItems, List<UUID> newRowIds);

    /**
     * Applies batch updates to items from a base version, creating updated copies in a new version.
     * This is an efficient database-side operation using INSERT ... SELECT with conditional updates.
     * <p>
     * Supports both ID-based updates (via batchUpdate.ids()) and filter-based updates (via batchUpdate.filters()).
     * Only non-null fields in the update are applied.
     *
     * @param datasetId the dataset ID
     * @param baseVersionId the base version to copy from
     * @param newVersionId the new version to insert into
     * @param batchUpdate the batch update containing either IDs or filters and the update to apply
     * @param uuids pre-generated UUIDv7 pool for new row IDs
     * @return the number of items updated
     */
    Mono<Long> batchUpdateItems(UUID datasetId, UUID baseVersionId, UUID newVersionId,
            DatasetItemBatchUpdate batchUpdate, List<UUID> uuids);

    /**
     * Inserts items directly into a new version without copying from any base version.
     * <p>
     * For items passed to this method:
     * - Use {@code datasetItemId} field as the stable ID (maintained across versions)
     * - The {@code id} field is ignored (row IDs are generated internally)
     *
     * @param datasetId the dataset ID
     * @param versionId the version ID to insert into
     * @param items the items to insert
     * @param workspaceId the workspace ID
     * @param userName the username
     * @return the number of items inserted
     */
    Mono<Long> insertItems(UUID datasetId, UUID versionId, List<DatasetItem> items,
            String workspaceId, String userName);

    /**
     * Removes items from an existing version in ClickHouse.
     * This is used for batch delete operations where multiple batches share the same batch_group_id.
     *
     * @param datasetId the dataset ID
     * @param versionId the version ID to remove items from
     * @param itemIds the set of dataset_item_id values to remove
     * @param workspaceId the workspace ID
     * @return the number of items removed
     */
    Mono<Long> removeItemsFromVersion(UUID datasetId, UUID versionId, Set<UUID> itemIds, String workspaceId);

    /**
     * Removes items from an existing version in ClickHouse based on filters.
     * This is used for filter-based delete operations where items matching the filters should be removed.
     * Null or empty filter list means "delete all" (no filters = match everything).
     *
     * @param datasetId the dataset ID
     * @param versionId the version ID to remove items from
     * @param filters the filters to match items to remove (null or empty = delete all)
     * @param workspaceId the workspace ID
     * @return the number of items removed
     */
    Mono<Long> removeItemsFromVersionByFilters(UUID datasetId, UUID versionId, List<DatasetItemFilter> filters,
            String workspaceId);

    /**
     * Resolves which dataset contains the given item by looking across all versions.
     * This is used for initial lookup when only the item ID is known.
     * Note: This method queries across versions to find which dataset contains the item.
     * It's only used for dataset resolution - actual data retrieval should use version-specific methods.
     *
     * @param datasetItemId the stable item ID (dataset_item_id)
     * @return Mono emitting the dataset ID, or empty if item not found
     */
    Mono<UUID> resolveDatasetIdFromItemId(UUID datasetItemId);

    /**
     * Resolves the dataset ID from a set of dataset_item_ids in a single query.
     * Returns the first valid dataset ID found.
     * This is more efficient than calling resolveDatasetIdFromItemId multiple times.
     *
     * @param datasetItemIds the set of stable item IDs (dataset_item_ids)
     * @return Mono emitting the list of distinct dataset IDs found, or empty list if none exist
     */
    Mono<List<UUID>> resolveDatasetIdsFromItemIds(Set<UUID> datasetItemIds);

    /**
     * Gets an item by its dataset_item_id from a specific version.
     *
     * @param datasetId the dataset ID
     * @param versionId the version ID to retrieve the item from
     * @param datasetItemId the stable item ID (dataset_item_id)
     * @return Mono emitting the DatasetItem, or empty if not found
     */
    Mono<DatasetItem> getItemByDatasetItemId(UUID datasetId, UUID versionId, UUID datasetItemId);

    /**
     * Gets an item by its ID (id field).
     * This is used when the frontend sends the ID from the API response.
     *
     * @param id the item ID (id field value)
     * @return Mono emitting the DatasetItem, or empty if not found
     */
    Mono<DatasetItem> getItemById(UUID id);

    Mono<DatasetItem> getItemById(UUID id, UUID datasetVersionId);

    /**
     * Gets workspace IDs for stable dataset item IDs (dataset_item_id field from dataset_item_versions).
     * Used for validating that dataset items belong to the correct workspace.
     * Intentionally unscoped by workspace so cross-workspace items return their true workspace_id.
     *
     * @param datasetItemIds the stable dataset_item_id values
     * @return Mono emitting a list of workspace and resource ID pairs
     */
    Mono<List<WorkspaceAndResourceId>> getDatasetItemWorkspace(Set<UUID> datasetItemIds);

    record DatasetItemPolicyEntry(UUID datasetVersionId, UUID datasetItemId, ExecutionPolicy policy) {
    }

    Flux<DatasetItemPolicyEntry> getExecutionPoliciesByDatasetItemIds(Set<UUID> datasetItemIds,
            Set<UUID> datasetVersionIds);

    /**
     * Soft deletes all items from a specific dataset version.
     *
     * @param datasetId the dataset ID
     * @param versionId the version ID
     * @param workspaceId the workspace ID
     * @return Mono emitting the number of deleted rows
     */
    Mono<Long> deleteItemsFromVersion(UUID datasetId, UUID versionId, String workspaceId);

    /**
     * Copies all items from legacy dataset_items table to dataset_item_versions for a specific dataset.
     * Preserves all original timestamps and user information.
     *
     * @param datasetId the dataset ID
     * @param versionId the version ID (should equal datasetId for version 1)
     * @param workspaceId the workspace ID
     * @return Mono emitting the number of copied rows
     */
    Mono<Long> copyItemsFromLegacy(UUID datasetId, UUID versionId, String workspaceId);

    /**
     * Counts items in a specific dataset version.
     *
     * @param datasetId the dataset ID
     * @param versionId the version ID
     * @param workspaceId the workspace ID
     * @return Mono emitting the count of items
     */
    Mono<Long> countItemsInVersion(UUID datasetId, UUID versionId, String workspaceId);

    /**
     * Counts distinct {@code dataset_item_id}s in a version after applying the same exclusion
     * semantics used by the copy-from-base path: exclude a set of stable item IDs and/or exclude
     * rows matching a set of filters.
     *
     * <p>Source of truth for sizing the UUID pool passed into {@link #copyVersionItems} and
     * {@link #applyDelta}. Replaces the previous reliance on the MySQL-stored {@code items_total},
     * which can drift away from the actual ClickHouse row count and silently truncate copies
     * (OPIK-6390).
     *
     * @param datasetId the dataset ID
     * @param versionId the source version ID
     * @param excludedIds stable {@code dataset_item_id}s to exclude (deletes + edits); may be empty
     * @param excludeFilters filters whose matching rows should be excluded; may be null/empty
     * @param workspaceId the workspace ID
     * @return Mono emitting the count of rows that would be copied
     */
    Mono<Long> countRowsInVersion(UUID datasetId, UUID versionId, Set<UUID> excludedIds,
            List<DatasetItemFilter> excludeFilters, String workspaceId);

    /**
     * Counts items for multiple dataset versions in a single query.
     * This is used for batch migration of items_total field.
     * Uses workspace_id, dataset_id, and dataset_version_id to optimize the query
     * according to the table's ordering key: (workspace_id, dataset_id, dataset_version_id, id).
     *
     * @param versions list of version info (workspace_id, dataset_id, version_id) to count items for
     * @return Flux emitting item counts for each version
     */
    Flux<DatasetVersionItemsCount> countItemsInVersionsBatch(List<DatasetVersionInfo> versions);

}

@Singleton
@RequiredArgsConstructor(onConstructor_ = @Inject)
@Slf4j
class DatasetItemVersionDAOImpl implements DatasetItemVersionDAO {

    private static final String DATASET_ITEM_VERSIONS = "dataset_item_versions";
    private static final String CLICKHOUSE = "Clickhouse";

    /**
     * Cache group for the compare-view target projects, whose answer does not depend on {@code page} /
     * {@code size}. One read of a large experiment is dozens of requests that differ only by page, so without
     * this each of them re-runs the same query. TTL is a few seconds — see {@code cacheManager.caches} in
     * config.yml.
     * <p>
     * <b>This relies on an experiment belonging to one project</b>, which is the v2 contract but is not
     * enforced in the write path: {@code POST /v1/private/experiments/items} resolves each item's project
     * individually. Hold that invariant when changing either side. If an experiment's items are ever allowed
     * to span projects, a set cached before the second project appears stays stale until the TTL expires, and
     * rows in the project the set is missing come back present but blank — right {@code trace_id}, null
     * {@code input} / {@code output} / {@code duration} — while {@code trace_count}, which does not go through
     * this cache, already counts them.
     */
    private static final String TARGET_PROJECTS_CACHE = "experiment_compare_target_projects";

    private static final List<FilterQueryBuilder.FilterStrategyParam> FILTER_STRATEGY_PARAMS = List.of(
            new FilterQueryBuilder.FilterStrategyParam(FilterStrategy.DATASET_ITEM, "dataset_item_filters"),
            new FilterQueryBuilder.FilterStrategyParam(FilterStrategy.EXPERIMENT_ITEM, "experiment_item_filters"),
            new FilterQueryBuilder.FilterStrategyParam(FilterStrategy.FEEDBACK_SCORES, "feedback_scores_filters"),
            new FilterQueryBuilder.FilterStrategyParam(FilterStrategy.FEEDBACK_SCORES_IS_EMPTY,
                    "feedback_scores_empty_filters"),
            new FilterQueryBuilder.FilterStrategyParam(FilterStrategy.FEEDBACK_SCORES_AGGREGATED,
                    "feedback_scores_filters_agg"),
            new FilterQueryBuilder.FilterStrategyParam(FilterStrategy.FEEDBACK_SCORES_AGGREGATED_IS_EMPTY,
                    "feedback_scores_empty_filters_agg"));

    private static final List<FilterStrategy> BIND_STRATEGIES = List.of(
            FilterStrategy.DATASET_ITEM,
            FilterStrategy.EXPERIMENT_ITEM,
            FilterStrategy.FEEDBACK_SCORES,
            FilterStrategy.FEEDBACK_SCORES_IS_EMPTY,
            FilterStrategy.FEEDBACK_SCORES_AGGREGATED,
            FilterStrategy.FEEDBACK_SCORES_AGGREGATED_IS_EMPTY);

    private static final String SELECT_ITEM_IDS_AND_HASHES = """
            SELECT
                dataset_item_id,
                data_hash,
                tags,
                evaluators_hash,
                execution_policy_hash,
                description_hash
            FROM dataset_item_versions
            WHERE dataset_id = :datasetId
            AND dataset_version_id = :versionId
            AND workspace_id = :workspace_id
            ORDER BY dataset_item_id DESC, last_updated_at DESC
            LIMIT 1 BY dataset_item_id
            """;

    /**
     * Returns the highest row id of each of the given stable ids in a version. The highest one, because it is the
     * row that the copy into the next version ({@code COPY_VERSION_ITEMS}), the batch update
     * ({@code BATCH_UPDATE_ITEMS}) and the item edit ({@code EDIT_ITEM_VIA_SELECT_INSERT}) keep.
     * <p>
     * The first three predicates are a prefix of the table's ordering key
     * {@code (workspace_id, dataset_id, dataset_version_id, id)}, narrowing to the version's granules;
     * {@code dataset_item_id} is not in the sort key and is instead served by the bloom-filter and
     * minmax skip indexes added in migration {@code 000074}. This keeps rows read bounded by the
     * incoming batch rather than by the size of the version being written to.
     */
    private static final String FIND_EXISTING_ROW_IDS = """
            SELECT dataset_item_id, max(id) AS id
            FROM dataset_item_versions
            WHERE workspace_id = :workspace_id
            AND dataset_id = :dataset_id
            AND dataset_version_id = :version_id
            AND dataset_item_id IN :item_ids
            GROUP BY dataset_item_id
            """;

    /**
     * Reads one page of a dataset version.
     * <p>
     * Resolved in two phases so the wide {@code data} column never enters a sort. The table's ordering key is
     * {@code (workspace_id, dataset_id, dataset_version_id, id)}, so ordering by {@code dataset_item_id} cannot
     * use {@code optimize_read_in_order} and forces a full blocking sort over the whole version. Carrying
     * {@code data} through that sort makes peak memory scale with the version's total payload rather than with
     * the page size, so a version whose total payload exceeds the per-query memory cap fails with
     * MEMORY_LIMIT_EXCEEDED even when a single row is requested (OPIK-8109).
     * <p>
     * Phase 1 resolves the page's {@code dataset_item_id}s from narrow columns only; phase 2 fetches the payload
     * for just those ids, served by the {@code dataset_item_id} skip indexes from migration {@code 000074}.
     * Truncation stays in phase 2 so the image regex runs over the page instead of the whole version.
     * <p>
     * Three invariants hold this together. Each one broke a draft of this query, and each has a regression test
     * in {@code DatasetItemVersionQueryShapeTest}:
     * <ol>
     *   <li>Both phases order by {@code dataset_item_id DESC} first. A mismatch reorders the page.</li>
     *   <li>The ordering's leading key, {@code dataset_item_id}, is unique per output row after
     *       {@code LIMIT 1 BY dataset_item_id}, so the page order is fully determined and the trailing
     *       timestamp only picks a winner among duplicate rows for the same id. If custom sorting is ever
     *       added here, the sort must still <em>end</em> in {@code dataset_item_id}: with a non-unique sort
     *       key and no unique tiebreak, the two phases sort different column sets and can order tied rows
     *       differently.</li>
     *   <li>Phase 2 repeats {@code dataset_item_filters}. Without it, an id selected in phase 1 via a superseded
     *       row that matches the filter resolves in phase 2 to the newest row for that id, which may not match,
     *       returning rows the caller filtered out.</li>
     *   <li>Phase 1 projects the same aliases as phase 2. ClickHouse binds {@code WHERE} and {@code ORDER BY} to
     *       {@code SELECT} aliases, and the dataset item filters emit bare {@code id}, {@code created_at},
     *       {@code last_updated_at}, {@code created_by} and {@code last_updated_by}. Drop the aliases and those
     *       predicates bind to this table's physical columns instead. Where a version's rows were snapshotted
     *       well after its items were authored the two clocks diverge, and the filter then selects an entirely
     *       different set of items.</li>
     * </ol>
     * <p>
     * One caveat for whoever edits this next: alias binding is the default of a ClickHouse setting, not a
     * language guarantee. Under {@code prefer_column_name_to_alias=1} resolution flips back to the source
     * columns and every filter below silently returns to the broken behaviour. That setting is off by default
     * in every version we run and is set nowhere in this repo, which is why these queries filter against the
     * projection instead of paying for an extra subquery on the read path. The two facts are linked: flipping
     * it would reintroduce exactly the defect this shape exists to prevent.
     */
    private static final String SELECT_DATASET_ITEM_VERSIONS = """
            WITH page AS (
                SELECT
                    dataset_item_id,
                    dataset_item_id AS id,
                    item_created_at AS created_at,
                    item_last_updated_at AS last_updated_at,
                    item_created_by AS created_by,
                    item_last_updated_by AS last_updated_by
                FROM dataset_item_versions
                WHERE dataset_id = :datasetId
                AND dataset_version_id = :versionId
                AND workspace_id = :workspace_id
                <if(lastRetrievedId)>AND dataset_item_id \\< :lastRetrievedId<endif>
                <if(dataset_item_filters)>AND (<dataset_item_filters>)<endif>
                ORDER BY dataset_item_id DESC, last_updated_at DESC
                LIMIT 1 BY dataset_item_id
                <if(lastRetrievedId)>
                LIMIT :limit
                <else>
                LIMIT :limit OFFSET :offset
                <endif>
            )
            SELECT
                dataset_item_id AS id,
                dataset_id,
                <if(truncate)> mapApply((k, v) -> (k, substring(replaceRegexpAll(v, '<truncate>', '"[image]"'), 1, <truncationSize>)), data) as data <else> data <endif>,
                description,
                trace_id,
                span_id,
                source,
                tags,
                evaluators,
                execution_policy,
                item_created_at as created_at,
                item_last_updated_at as last_updated_at,
                item_created_by as created_by,
                item_last_updated_by as last_updated_by,
                null AS experiment_items_array
            FROM dataset_item_versions
            WHERE dataset_id = :datasetId
            AND dataset_version_id = :versionId
            AND workspace_id = :workspace_id
            <if(dataset_item_filters)>AND (<dataset_item_filters>)<endif>
            AND dataset_item_id IN (SELECT dataset_item_id FROM page)
            ORDER BY dataset_item_id DESC, last_updated_at DESC
            LIMIT 1 BY dataset_item_id
            """;

    /**
     * Counts the items a page request would return.
     * <p>
     * The subquery exists to put the item-level aliases in scope before the filters are applied. ClickHouse
     * binds {@code WHERE} to {@code SELECT} aliases, and the dataset item filters emit bare {@code id},
     * {@code created_at}, {@code last_updated_at}, {@code created_by} and {@code last_updated_by} — all of
     * which also exist physically on this table with different meanings. Counting against the physical columns
     * while {@code SELECT_DATASET_ITEM_VERSIONS} selects rows against the item-level ones made the two
     * disagree, so a filtered page could report a total its own rows could not account for.
     * <p>
     * {@code * EXCEPT} keeps every other column in scope so filters on {@code data}, {@code source},
     * {@code tags}, {@code trace_id} and {@code span_id} still resolve. It costs nothing: ClickHouse prunes
     * the unread payload through the wrapper, and the read is byte-identical to the unwrapped form.
     * <p>
     * Alias binding here is the default of {@code prefer_column_name_to_alias} rather than a language
     * guarantee; see the note on {@code SELECT_DATASET_ITEM_VERSIONS}.
     */
    private static final String SELECT_DATASET_ITEM_VERSIONS_COUNT = """
            SELECT count(DISTINCT dataset_item_id) as count
            FROM (
                SELECT
                    * EXCEPT (id, created_at, last_updated_at, created_by, last_updated_by),
                    dataset_item_id AS id,
                    item_created_at AS created_at,
                    item_last_updated_at AS last_updated_at,
                    item_created_by AS created_by,
                    item_last_updated_by AS last_updated_by
                FROM dataset_item_versions
                WHERE dataset_id = :datasetId
                AND dataset_version_id = :versionId
                AND workspace_id = :workspace_id
                <if(dataset_item_filters)>AND (<dataset_item_filters>)<endif>
            )
            """;

    private static final String DELETE_ITEMS_FROM_VERSION = """
            DELETE FROM dataset_item_versions
            WHERE dataset_id = :dataset_id
              AND dataset_version_id = :version_id
              AND workspace_id = :workspace_id
              <if(item_ids)>AND dataset_item_id IN (:item_ids)<endif>
              <if(dataset_item_filters)>AND (<dataset_item_filters>)<endif>
            """;

    private static final String COUNT_ITEMS = """
            SELECT count(DISTINCT dataset_item_id) as count
            FROM dataset_item_versions
            WHERE dataset_id = :dataset_id
              AND dataset_version_id = :version_id
              AND workspace_id = :workspace_id
              <if(item_ids)>AND dataset_item_id IN :item_ids<endif>
              <if(dataset_item_filters)>AND (<dataset_item_filters>)<endif>
            """;

    // OPIK-6390: count distinct stable items that would be copied from a source version after
    // applying the same exclusion semantics as COPY_VERSION_ITEMS. Used to size the UUID pool
    // from the actual ClickHouse row count rather than the (drift-prone) MySQL items_total.
    private static final String COUNT_ROWS_IN_VERSION = """
            SELECT count(DISTINCT dataset_item_id) as count
            FROM dataset_item_versions
            WHERE dataset_id = :dataset_id
              AND dataset_version_id = :version_id
              AND workspace_id = :workspace_id
              <if(exclude_filters)>AND NOT (<exclude_filters>)<endif>
              <if(exclude_ids)>AND dataset_item_id NOT IN :excluded_ids<endif>
            SETTINGS log_comment = '<log_comment>'
            """;

    /**
     * Counts dataset items with experiment items. The {@code slim_count} branch routes the count
     * through {@code experiment_item_aggregates}; the legacy branch keeps the full CTE chain for
     * search and raw-only inputs. OPIK-6177 stable-id resolution shape is preserved in both.
     *
     * <p>The slim branch's {@code dataset_items_filtered_ids} CTE mirrors the one in
     * {@link #SELECT_DATASET_ITEM_VERSIONS_WITH_EXPERIMENT_ITEMS}'s {@code push_top_limit} branch,
     * minus the {@code dataset_version_id} predicate (the slim path doesn't have
     * {@code experiment_aggregated_scope_ids} in scope). Keep the column list and dataset scoping
     * aligned across both call sites.
     */
    private static final String SELECT_DATASET_ITEM_VERSIONS_WITH_EXPERIMENT_ITEMS_COUNT = """
            <if(slim_count)>
            <if(dataset_item_filters)>
            WITH dataset_items_filtered_ids AS (
                SELECT id, row_id
                FROM (
                    SELECT
                        dataset_item_id AS id,
                        id AS row_id,
                        data,
                        description,
                        source,
                        trace_id,
                        span_id,
                        tags,
                        evaluators,
                        execution_policy,
                        item_created_at AS created_at,
                        item_last_updated_at AS last_updated_at,
                        item_created_by AS created_by,
                        item_last_updated_by AS last_updated_by
                    FROM dataset_item_versions FINAL
                    WHERE workspace_id = :workspace_id
                      AND dataset_id = :datasetId
                ) AS resolved
                WHERE <dataset_item_filters>
            )
            <endif>
            SELECT count(DISTINCT
                if(notEmpty(lookup_div.dataset_item_id),
                   lookup_div.dataset_item_id,
                   eia.dataset_item_id)
            ) AS count
            FROM experiment_item_aggregates AS eia FINAL
            LEFT JOIN (
                SELECT id, dataset_item_id
                FROM dataset_item_versions
                WHERE workspace_id = :workspace_id
                  AND dataset_id = :datasetId
                  AND id != dataset_item_id
                ORDER BY (workspace_id, dataset_id, dataset_version_id, id) DESC, last_updated_at DESC
                LIMIT 1 BY id
            ) AS lookup_div
                ON lookup_div.id = eia.dataset_item_id
            WHERE eia.workspace_id = :workspace_id
            AND eia.experiment_id IN (
                SELECT id
                FROM experiment_aggregates
                WHERE workspace_id = :workspace_id
                  AND dataset_id = :datasetId
                  <if(experiment_ids)>AND id IN :experiment_ids<endif>
            )
            <if(experiment_item_filters)>AND <experiment_item_filters><endif>
            <if(feedback_scores_filters_agg)>AND <feedback_scores_filters_agg><endif>
            <if(feedback_scores_empty_filters_agg)>AND <feedback_scores_empty_filters_agg><endif>
            <if(dataset_item_filters)>AND eia.dataset_item_id IN (SELECT arrayJoin([id, row_id]) FROM dataset_items_filtered_ids)<endif>
            SETTINGS log_comment = '<log_comment>'
            <else>
            WITH legacy_dataset_item_aliases AS (
                SELECT id, dataset_item_id
                FROM dataset_item_versions
                WHERE workspace_id = :workspace_id
                AND dataset_id = :datasetId
                AND id != dataset_item_id
                ORDER BY (workspace_id, dataset_id, dataset_version_id, id) DESC, last_updated_at DESC
                LIMIT 1 BY id
            ), experiment_aggregated_scope_ids AS (
                SELECT
                    id,
                    COALESCE(nullIf(dataset_version_id, ''), :versionId) AS resolved_dataset_version_id
                FROM experiment_aggregates FINAL
                WHERE workspace_id = :workspace_id
                AND dataset_id = :datasetId
                <if(experiment_ids)>AND id IN :experiment_ids<endif>
            ),
            experiments_resolved AS (
                SELECT
                    id,
                    COALESCE(nullIf(dataset_version_id, ''), :versionId) AS resolved_dataset_version_id
                FROM experiments
                WHERE workspace_id = :workspace_id
                AND dataset_id = :datasetId
                <if(experiment_ids)>AND id IN :experiment_ids<endif>
                AND id NOT IN (SELECT id FROM experiment_aggregated_scope_ids)
                ORDER BY (workspace_id, dataset_id, id) DESC, last_updated_at DESC
                LIMIT 1 BY id
            )
            , dataset_items_resolved AS (
                SELECT
                    div_dedup.dataset_item_id AS id,
                    div_dedup.id AS row_id,
                    div_dedup.dataset_version_id AS dataset_version_id,
                    div_dedup.data AS data,
                    div_dedup.source AS source,
                    div_dedup.trace_id AS trace_id,
                    div_dedup.span_id AS span_id,
                    div_dedup.tags AS tags,
                    div_dedup.item_created_at AS created_at,
                    div_dedup.item_last_updated_at AS last_updated_at,
                    div_dedup.item_created_by AS created_by,
                    div_dedup.item_last_updated_by AS last_updated_by
                FROM (
                    SELECT *
                    FROM dataset_item_versions
                    WHERE workspace_id = :workspace_id
                    AND dataset_id = :datasetId
                    AND dataset_version_id IN (SELECT resolved_dataset_version_id FROM experiments_resolved)
                    ORDER BY (workspace_id, dataset_id, dataset_version_id, id) DESC, last_updated_at DESC
                    LIMIT 1 BY dataset_item_id
                ) AS div_dedup
            )<if(dataset_item_filters)>
            , filtered_dataset_item_ids AS (
                SELECT arrayJoin([dataset_item_id, id]) AS id
                FROM dataset_item_versions
                WHERE workspace_id = :workspace_id
                AND dataset_id = :datasetId
                AND dataset_item_id IN (
                    SELECT id
                    FROM (
                        SELECT
                            dataset_item_id AS id,
                            id AS row_id,
                            dataset_version_id,
                            data,
                            description,
                            source,
                            trace_id,
                            span_id,
                            tags,
                            evaluators,
                            execution_policy,
                            item_created_at AS created_at,
                            item_last_updated_at AS last_updated_at,
                            item_created_by AS created_by,
                            item_last_updated_by AS last_updated_by
                        FROM dataset_item_versions
                        WHERE workspace_id = :workspace_id
                        AND dataset_id = :datasetId
                    ) AS resolved
                    WHERE <dataset_item_filters>
                )
            )<endif>,
            experiment_items_scope AS (
            	SELECT
            	    ei.id AS id,
            	    ei.experiment_id AS experiment_id,
            	    ei.dataset_item_id AS dataset_item_id,
            	    ei.trace_id AS trace_id,
            	    ei.workspace_id AS workspace_id,
            	    ei.created_at AS created_at,
            	    ei.last_updated_at AS last_updated_at,
            	    ei.created_by AS created_by,
            	    ei.last_updated_by AS last_updated_by,
            	    ei.project_id AS project_id,
            	    ei.execution_policy AS execution_policy,
            	    e.resolved_dataset_version_id AS resolved_dataset_version_id,
            	    if(notEmpty(lookup_div.dataset_item_id), lookup_div.dataset_item_id, ei.dataset_item_id) AS stable_dataset_item_id
            	FROM experiment_items ei
            	INNER JOIN experiments_resolved e ON e.id = ei.experiment_id
            	LEFT JOIN legacy_dataset_item_aliases AS lookup_div ON lookup_div.id = ei.dataset_item_id
            	WHERE ei.workspace_id = :workspace_id
            	<if(experiment_ids)>AND ei.experiment_id IN :experiment_ids<endif>
            	<if(dataset_item_filters)>AND ei.dataset_item_id IN (SELECT id FROM filtered_dataset_item_ids)<endif>
            	ORDER BY (ei.workspace_id, ei.experiment_id, ei.dataset_item_id, ei.trace_id, ei.id) DESC, ei.last_updated_at DESC
            	LIMIT 1 BY ei.id
            ),
            experiment_items_trace_scope AS (
                SELECT DISTINCT ei.trace_id
                FROM experiment_items ei
                INNER JOIN experiments_resolved e ON e.id = ei.experiment_id
                WHERE ei.workspace_id = :workspace_id
                <if(experiment_ids)>AND ei.experiment_id IN :experiment_ids<endif>
                <if(dataset_item_filters)>AND ei.dataset_item_id IN (SELECT id FROM filtered_dataset_item_ids)<endif>
            ),
            trace_ids AS (
                SELECT
                    id
                FROM traces
                WHERE workspace_id = :workspace_id
                <if(has_target_projects)>AND project_id IN :target_project_ids<endif>
                AND id IN (SELECT DISTINCT trace_id FROM experiment_items_trace_scope)
                <if(traces_partitioned)>
                AND toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1))) IN (
                    SELECT toYYYYMMDD(toDate32(trace_id_at) - toIntervalDay(toDayOfWeek(trace_id_at, 1)))
                    FROM (
                        SELECT toDateTime64(UUIDv7ToDateTime(toUUIDOrZero(trace_id), 'UTC'), 0, 'UTC') AS trace_id_at
                        FROM experiment_items_trace_scope
                    )
                )
                <endif>
            ),
            feedback_scores_deduped AS (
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
                      <if(has_target_projects)>AND project_id IN :target_project_ids<endif>
                      AND entity_id IN (SELECT trace_id FROM experiment_items_trace_scope)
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
                      <if(has_target_projects)>AND project_id IN :target_project_ids<endif>
                      AND entity_id IN (SELECT trace_id FROM experiment_items_trace_scope)
                )
                ORDER BY last_updated_at DESC
                LIMIT 1 BY workspace_id, project_id, entity_id, name, author, source_queue_id
            ),
            feedback_scores_final AS (
                SELECT
                    workspace_id,
                    project_id,
                    entity_id,
                    name,
                    if(count() = 1, any(value), toDecimal64(avg(value), 9)) AS value,
                    max(last_updated_at) AS last_updated_at
                FROM feedback_scores_deduped fsc
                INNER JOIN trace_ids td ON td.id = fsc.entity_id
                GROUP BY workspace_id, project_id, entity_id, name
            )
            <if(feedback_scores_empty_filters)>
            , fsc AS (
                SELECT entity_id, COUNT(entity_id) AS feedback_scores_count
                FROM feedback_scores_final
                GROUP BY entity_id
                HAVING <feedback_scores_empty_filters>
            )
            <endif>
            , experiment_items_final AS (
            	SELECT
            	    ei.id AS id,
            	    ei.experiment_id AS experiment_id,
            	    ei.dataset_item_id AS dataset_item_id,
            	    ei.stable_dataset_item_id AS stable_dataset_item_id,
            	    ei.trace_id AS trace_id,
            	    ei.workspace_id AS workspace_id,
            	    ei.created_at AS created_at,
            	    ei.last_updated_at AS last_updated_at,
            	    ei.created_by AS created_by,
            	    ei.last_updated_by AS last_updated_by,
            	    ei.project_id AS project_id,
            	    ei.execution_policy AS execution_policy,
            	    ei.resolved_dataset_version_id AS resolved_dataset_version_id
            	FROM experiment_items_scope ei
            	WHERE ei.workspace_id = :workspace_id
            	<if(experiment_item_filters || feedback_scores_filters || feedback_scores_empty_filters || dataset_item_filters)>
                AND ei.trace_id IN (
                    SELECT
                        id
                    FROM (
                       SELECT
                            id
                       FROM (
                            SELECT
                                id,
                                duration,
                                output,
                                input,
                                metadata
                           FROM traces
                           WHERE workspace_id = :workspace_id
                           <if(has_target_projects)>AND project_id IN :target_project_ids<endif>
                           AND id IN (SELECT trace_id FROM experiment_items_scope)
                           <if(traces_partitioned)>
                           AND toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1))) IN (
                               SELECT toYYYYMMDD(toDate32(trace_id_at) - toIntervalDay(toDayOfWeek(trace_id_at, 1)))
                               FROM (
                                   SELECT toDateTime64(UUIDv7ToDateTime(toUUIDOrZero(trace_id), 'UTC'), 0, 'UTC') AS trace_id_at
                                   FROM experiment_items_scope
                               )
                           )
                           <endif>
                           ORDER BY (workspace_id, project_id, id) DESC, last_updated_at DESC
                           LIMIT 1 BY id
                       )
                       <if(experiment_item_filters)>
                       WHERE <experiment_item_filters>
                       <endif>
                    ) t
                    <if(feedback_scores_empty_filters)>
                    LEFT JOIN fsc ON fsc.entity_id = t.id
                    <endif>
                    WHERE 1=1
                    <if(feedback_scores_filters)>
                    AND t.id IN (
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
                )
                <endif>
                <if(dataset_item_filters)>
                AND ei.stable_dataset_item_id IN (SELECT id FROM dataset_items_resolved WHERE <dataset_item_filters>)
                <endif>
            	ORDER BY id DESC, last_updated_at DESC
            ), dataset_items_agg_resolved AS (
                SELECT
                    div_dedup.dataset_item_id AS id,
                    div_dedup.id AS row_id,
                    div_dedup.dataset_version_id AS dataset_version_id,
                    div_dedup.data AS data,
                    div_dedup.source AS source,
                    div_dedup.trace_id AS trace_id,
                    div_dedup.span_id AS span_id,
                    div_dedup.tags AS tags,
                    div_dedup.item_created_at AS created_at,
                    div_dedup.item_last_updated_at AS last_updated_at,
                    div_dedup.item_created_by AS created_by,
                    div_dedup.item_last_updated_by AS last_updated_by
                FROM (
                    SELECT *
                    FROM dataset_item_versions
                    WHERE workspace_id = :workspace_id
                    AND dataset_id = :datasetId
                    AND dataset_version_id IN (SELECT resolved_dataset_version_id FROM experiment_aggregated_scope_ids)
                    ORDER BY (workspace_id, dataset_id, dataset_version_id, id) DESC, last_updated_at DESC
                    LIMIT 1 BY dataset_item_id
                ) AS div_dedup
            ),
            <if(dataset_item_filters)>
            lookup_for_count AS (
                SELECT
                    arrayJoin([div.id, latest_passing.id]) AS lookup_id
                FROM (
                    SELECT id FROM dataset_items_agg_resolved WHERE <dataset_item_filters>
                ) AS latest_passing
                INNER JOIN dataset_item_versions AS div FINAL
                    ON div.workspace_id = :workspace_id
                    AND div.dataset_id = :datasetId
                    AND div.dataset_version_id IN (SELECT resolved_dataset_version_id FROM experiment_aggregated_scope_ids)
                    AND div.dataset_item_id = latest_passing.id
            ),
            <endif>
            item_agg_count AS (
                SELECT
                    eia.id AS id,
                    eia.experiment_id AS experiment_id,
                    if(notEmpty(lookup_div.dataset_item_id), lookup_div.dataset_item_id, eia.dataset_item_id) AS stable_dataset_item_id,
                    eia.trace_id AS trace_id,
                    eia.input AS input,
                    eia.output AS output
                FROM experiment_item_aggregates AS eia FINAL
                LEFT JOIN legacy_dataset_item_aliases AS lookup_div ON lookup_div.id = eia.dataset_item_id
                WHERE eia.workspace_id = :workspace_id
                AND eia.experiment_id IN (SELECT id FROM experiment_aggregated_scope_ids)
                <if(experiment_item_filters)> AND <experiment_item_filters> <endif>
                <if(feedback_scores_filters_agg)> AND <feedback_scores_filters_agg> <endif>
                <if(feedback_scores_empty_filters_agg)> AND <feedback_scores_empty_filters_agg> <endif>
                <if(dataset_item_filters)>
                AND eia.dataset_item_id IN (SELECT lookup_id FROM lookup_for_count)
                <endif>
                -- all duplicated rows share the same stable_dataset_item_id, so arbitrary pick is safe
                LIMIT 1 BY eia.id
            )
            SELECT COUNT(DISTINCT di_id) AS count
            FROM (
                <if(has_aggregated)>
                SELECT eia.stable_dataset_item_id AS di_id
                FROM item_agg_count AS eia
                <if(search)>
                LEFT JOIN dataset_items_agg_resolved di ON di.id = eia.stable_dataset_item_id
                WHERE multiSearchAnyCaseInsensitive(toString(COALESCE(di.data, map())), :searchTerms) OR multiSearchAnyCaseInsensitive(toString(eia.input), :searchTerms) OR multiSearchAnyCaseInsensitive(toString(eia.output), :searchTerms)
                <endif>
                <endif>

                <if(has_aggregated)><if(has_raw)>UNION ALL<endif><endif>

                <if(has_raw)>
                SELECT ei.stable_dataset_item_id AS di_id
                FROM experiment_items_final AS ei
                LEFT JOIN dataset_items_resolved AS di ON di.id = ei.stable_dataset_item_id
                <if(search)>
                LEFT JOIN (
                    SELECT
                        id,
                        input,
                        output
                    FROM traces
                    WHERE workspace_id = :workspace_id
                    <if(has_target_projects)>AND project_id IN :target_project_ids<endif>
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
                    LIMIT 1 BY id
                ) AS tfs ON ei.trace_id = tfs.id
                WHERE multiSearchAnyCaseInsensitive(toString(COALESCE(di.data, map())), :searchTerms) OR multiSearchAnyCaseInsensitive(toString(tfs.input), :searchTerms) OR multiSearchAnyCaseInsensitive(toString(tfs.output), :searchTerms)
                <endif>
                <endif>
            )
            SETTINGS log_comment = '<log_comment>'
            <endif>
            """;

    /**
     * Query to extract columns from trace output for experiment items view.
     * <p>
     * {@code traces FINAL} stays, for the reason its unversioned twin
     * {@code DatasetItemDAO#SELECT_DATASET_EXPERIMENT_ITEMS_COLUMNS_BY_DATASET_ID} gives: a superseded version would
     * contribute {@code output_keys} the trace no longer has (OPIK-8343).
     */
    private static final String SELECT_EXPERIMENT_ITEMS_OUTPUT_COLUMNS = """
            WITH experiments_resolved AS (
                SELECT DISTINCT
                    id
                FROM experiments
                WHERE workspace_id = :workspace_id
                AND dataset_id = :datasetId
                <if(experiment_ids)>AND id IN :experiment_ids<endif>
            ),
            experiment_items_scope AS (
                SELECT DISTINCT
                    ei.trace_id
                FROM experiment_items ei
                WHERE ei.workspace_id = :workspace_id
                <if(experiment_ids)>AND ei.experiment_id IN (SELECT id FROM experiments_resolved)<endif>
            )
            SELECT
                mapFromArrays(
                    groupArray(key),
                    groupArray(types)
                ) AS columns
            FROM (
                SELECT
                    tupleElement(key_type, 1) AS key,
                    arrayDistinct(groupArray(tupleElement(key_type, 2))) AS types
                FROM (
                    SELECT
                        output_keys
                    FROM traces FINAL
                    WHERE workspace_id = :workspace_id
                    AND id IN (SELECT trace_id FROM experiment_items_scope)
                    <if(traces_partitioned)>
                    AND toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1))) IN (
                        SELECT toYYYYMMDD(toDate32(trace_id_at) - toIntervalDay(toDayOfWeek(trace_id_at, 1)))
                        FROM (
                            SELECT toDateTime64(UUIDv7ToDateTime(toUUIDOrZero(trace_id), 'UTC'), 0, 'UTC') AS trace_id_at
                            FROM experiment_items_scope
                        )
                    )
                    <endif>
                ) AS traces_with_keys
                ARRAY JOIN output_keys AS key_type
                GROUP BY key
            )
            SETTINGS log_comment = '<log_comment>'
            """;

    /**
     * Query to get target project_ids from traces for experiment items (executed separately to reduce table scans).
     * <p>
     * The projects have to be resolved through {@code traces}, not read off the denormalized
     * {@code experiment_items.project_id}: that column holds the project the <i>item</i> named, and is only
     * filled in from the item's trace when the item named none (see {@code ExperimentItemService}). An item
     * whose {@code project_name} differs from where its trace was logged therefore contributes the wrong
     * project. The result prunes {@code traces} / {@code spans} / {@code comments} by project, so a project
     * missing from it silently drops that trace's data from the response rather than erroring.
     */
    private static final String SELECT_TARGET_PROJECTS = """
            WITH experiments_scope AS (
                SELECT id
                FROM experiments
                WHERE workspace_id = :workspace_id
                AND dataset_id = :datasetId
                <if(experiment_ids)>AND id IN :experiment_ids<endif>
                ORDER BY (workspace_id, dataset_id, id) DESC, last_updated_at DESC
                LIMIT 1 BY id
            ),
            experiment_items_trace_scope AS (
                SELECT DISTINCT ei.trace_id
                FROM experiment_items ei
                WHERE ei.workspace_id = :workspace_id
                AND ei.experiment_id IN (SELECT id FROM experiments_scope)
                <if(experiment_ids)>AND ei.experiment_id IN :experiment_ids<endif>
            )
            SELECT DISTINCT project_id
            FROM traces
            WHERE workspace_id = :workspace_id
            AND id IN (SELECT DISTINCT trace_id FROM experiment_items_trace_scope)
            <if(traces_partitioned)>
            AND toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1))) IN (
                SELECT toYYYYMMDD(toDate32(trace_id_at) - toIntervalDay(toDayOfWeek(trace_id_at, 1)))
                FROM (
                    SELECT toDateTime64(UUIDv7ToDateTime(toUUIDOrZero(trace_id), 'UTC'), 0, 'UTC') AS trace_id_at
                    FROM experiment_items_trace_scope
                )
            )
            <endif>
            SETTINGS log_comment = '<log_comment>'
            ;
            """;

    /**
     * Fetch versioned dataset items with their associated experiment items.
     *
     * <p><b>OPIK-6177 stable-id resolution.</b> {@code experiment_items_scope} LEFT JOINs
     * {@code dataset_item_versions} on {@code lookup_div.id = ei.dataset_item_id} to project a
     * {@code stable_dataset_item_id}. This resolves legacy rows (pre-OPIK-4518 BE cutover) where
     * {@code ei.dataset_item_id} was a per-version {@code dataset_item_versions.id}; for modern
     * rows it is already the stable id and the JOIN misses, falling back via
     * {@code if(notEmpty(...))} to the raw value.
     *
     * <p><b>The {@code lookup_div.dataset_id = :datasetId} predicate is load-bearing, not redundant.</b>
     * It looks superfluous beside {@code lookup_div.id = ei.dataset_item_id}, but the ordering key is
     * {@code (workspace_id, dataset_id, dataset_version_id, id)}: constraining only components 1 and 4
     * leaves no usable prefix, so the join read every row in the workspace to resolve a handful of experiment
     * items — enough on a large install to exhaust the per-query memory cap. With {@code dataset_id} the
     * prefix widens to two components and the read is bounded by the dataset. It is still not a full key
     * match, since {@code dataset_version_id} stays unconstrained and the key cannot reach {@code id}.
     * <p>Note the predicate is a behaviour narrowing as well as a pruning one: a legacy id pointing at a row
     * in a different dataset now misses where it previously matched. The {@code LEFT JOIN} plus the
     * {@code if(notEmpty(...))} fallback absorb that, so no row drops, but the grouping key for such a row
     * changes. Nothing validates that an experiment item's dataset item belongs to the experiment's dataset
     * — only that the workspace matches — so this is empirically safe rather than structurally guaranteed.
     *
     * <p><b>Each item column is projected twice in the resolved CTEs, under its {@code item_*} name and its
     * bare name.</b> That is not redundancy: the outer query consumes the {@code item_*} names for the
     * response, while the dataset item filters resolve the bare ones. Dropping the bare half reintroduces the
     * filter-binding defect; dropping the {@code item_*} half breaks the response projection. Both halves must
     * source the {@code item_*} columns — sourcing the snapshot row's columns is what made this view report
     * snapshot timestamps as authoring times.
     *
     * <p>The JOIN uses the direct {@code dataset_item_versions} table — NOT a CTE-based lookup.
     * A CTE-based LEFT JOIN drops rows in deletion-cascade scenarios in ClickHouse (known
     * analyzer behavior; direct table reference works correctly).
     *
     * <p><b>{@code lookup_for_count} CTE.</b> Used by the aggregated branch (count +
     * row {@code !push_top_limit}) to build a skip-index-friendly IN list when DI filters are
     * active: it narrows by {@code <dataset_item_filters>} first, then INNER JOINs
     * {@code dataset_item_versions FINAL} on {@code div.dataset_item_id = latest_passing.id}
     * and emits {@code arrayJoin([div.id, latest_passing.id])} so the IN list covers every
     * version's {@code row_id} (legacy EIA referencing an older version's {@code row_id})
     * plus the stable id. The {@code dataset_item_id}-narrowed inner-join lets the
     * {@code bloom_filter} skip index on
     * {@code idx_experiment_item_aggregates_dataset_item_id} prune as in #6567. The
     * {@code push_top_limit} branch doesn't use this CTE — it filters via
     * {@code top_dataset_items} (already stable-id-resolved through {@code lookup_div}).
     *
     * <p><b>{@code FINAL} on {@code dataset_item_versions} reads is load-bearing.</b> The
     * table is a {@code ReplicatedReplacingMergeTree} ordered by
     * {@code (workspace_id, dataset_id, dataset_version_id, id)} with {@code last_updated_at}
     * as the version column. The upsert flow (PUT {@code /datasets/items} →
     * {@link #insertItemsJsonEachRow}) re-INSERTs the same {@code (ws, ds, dvid, id)} tuple when a
     * client PUTs the same item ids twice with changed {@code data} / {@code description} /
     * {@code tags} / {@code evaluators} / {@code execution_policy} (the endpoint contract
     * says: "Each item's id is the stable identifier and upsert key"). Pre-merge duplicates
     * are routine; {@code FINAL} is required so reads see only the latest row per PK.
     * Subqueries that already do {@code LIMIT 1 BY dataset_item_id ORDER BY dvid DESC,
     * last_updated_at DESC} dedupe at read time and don't need {@code FINAL} on the inner
     * scan.
     *
     * <p>The outer SELECT over the aggregated/raw UNION dedupes across branches so a stable
     * id that appears in both branches yields one row with a flattened
     * {@code experiment_items_array}. The {@code argMax} tiebreaker on
     * {@code dataset_version_id} matches single-branch's "latest version wins" semantic
     * ({@code dataset_items_(aggr_)resolved} orders by {@code dataset_version_id} DESC).
     *
     * <p><b>The raw paging scan is keyed once, not re-inlined per reference.</b>
     * {@code top_dataset_items_raw} full-scans the experiment's {@code experiment_items},
     * dedupes with {@code LIMIT 1 BY}, groups and applies the page limit. As a plain table CTE
     * ClickHouse re-inlines it at every reference, and it is referenced by
     * {@code experiment_items_scope} and by {@code experiment_items_trace_scope} — the latter
     * referenced five more times — so the scan ran roughly six times per page. Both reference
     * sites therefore key on
     * {@code IN (SELECT arrayJoin((SELECT groupArray(dataset_item_id) FROM top_dataset_items_raw)))}:
     * the inner scalar subquery is evaluated once and cached for the whole query. This is the
     * same idiom {@code TraceDAO} and {@code SpanDAO} use for their {@code page_ids} aggregates
     * (see {@code TraceDAO}'s {@code SELECT_BY_PROJECT_ID} javadoc) — keep the three in step.
     * Verified on a 100k-item un-aggregated experiment: ~3.0x fewer rows read per page, and
     * ~2.6x faster on a full paged read.
     *
     * <p>A ClickHouse upgrade must re-verify the behaviors this relies on (validated on 26.3):
     * scalar-subquery caching (one evaluation reused across both reference sites — if the cache
     * stops applying, results stay correct but every page silently regresses to re-running the
     * whole paging scan per reference) and primary-key pruning of the materialized IN-set.
     * Correctness does not depend on the caching; the entire benefit does, and nothing in the
     * query or the test suite fails if it stops applying.
     */
    private static final String SELECT_DATASET_ITEM_VERSIONS_WITH_EXPERIMENT_ITEMS = """
            WITH legacy_dataset_item_aliases AS (
                SELECT id, dataset_item_id
                FROM dataset_item_versions
                WHERE workspace_id = :workspace_id
                AND dataset_id = :datasetId
                AND id != dataset_item_id
                ORDER BY (workspace_id, dataset_id, dataset_version_id, id) DESC, last_updated_at DESC
                LIMIT 1 BY id
            ), experiment_aggregated_scope_ids AS (
                SELECT
                    id,
                    COALESCE(nullIf(dataset_version_id, ''), :versionId) AS resolved_dataset_version_id
                FROM experiment_aggregates FINAL
                WHERE workspace_id = :workspace_id
                AND dataset_id = :datasetId
                <if(experiment_ids)>AND id IN :experiment_ids<endif>
            ), experiments_resolved AS (
                SELECT
                    *,
                    COALESCE(nullIf(dataset_version_id, ''), :versionId) AS resolved_dataset_version_id
                FROM experiments
                WHERE workspace_id = :workspace_id
                AND dataset_id = :datasetId
                <if(experiment_ids)>AND id IN :experiment_ids<endif>
                AND id NOT IN (SELECT id FROM experiment_aggregated_scope_ids)
                ORDER BY (workspace_id, dataset_id, id) DESC, last_updated_at DESC
                LIMIT 1 BY id
            ),
            dataset_items_resolved AS (
                SELECT
                    div_dedup.dataset_item_id AS id,
                    div_dedup.id AS row_id,
                    div_dedup.dataset_version_id AS dataset_version_id,
                    div_dedup.data AS data,
                    div_dedup.description AS description,
                    div_dedup.source AS source,
                    div_dedup.trace_id AS trace_id,
                    div_dedup.span_id AS span_id,
                    div_dedup.tags AS tags,
                    div_dedup.evaluators AS evaluators,
                    div_dedup.execution_policy AS execution_policy,
                    div_dedup.item_created_at AS item_created_at,
                    div_dedup.item_last_updated_at AS item_last_updated_at,
                    div_dedup.item_created_by AS item_created_by,
                    div_dedup.item_last_updated_by AS item_last_updated_by,
                    div_dedup.item_created_at AS created_at,
                    div_dedup.item_last_updated_at AS last_updated_at,
                    div_dedup.item_created_by AS created_by,
                    div_dedup.item_last_updated_by AS last_updated_by
                FROM (
                    SELECT *
                    FROM dataset_item_versions
                    WHERE workspace_id = :workspace_id
                    AND dataset_id  = :datasetId
                    AND dataset_version_id IN (SELECT resolved_dataset_version_id FROM experiments_resolved)
                    <if(push_top_limit_raw)>
                    AND dataset_item_id IN (
                        SELECT if(notEmpty(lookup_div.dataset_item_id), lookup_div.dataset_item_id, top.dataset_item_id)
                        FROM top_dataset_items_raw AS top
                        LEFT JOIN legacy_dataset_item_aliases AS lookup_div ON lookup_div.id = top.dataset_item_id
                    )
                    <endif>
                    ORDER BY (workspace_id, dataset_id, dataset_version_id, id) DESC, last_updated_at DESC
                    LIMIT 1 BY dataset_item_id
                ) AS div_dedup
            )<if(dataset_item_filters && !pair)>
            , filtered_dataset_item_ids AS (
                SELECT arrayJoin([dataset_item_id, id]) AS id
                FROM dataset_item_versions
                WHERE workspace_id = :workspace_id
                AND dataset_id = :datasetId
                AND dataset_item_id IN (
                    SELECT id
                    FROM (
                        SELECT
                            dataset_item_id AS id,
                            id AS row_id,
                            dataset_version_id,
                            data,
                            description,
                            source,
                            trace_id,
                            span_id,
                            tags,
                            evaluators,
                            execution_policy,
                            item_created_at AS created_at,
                            item_last_updated_at AS last_updated_at,
                            item_created_by AS created_by,
                            item_last_updated_by AS last_updated_by
                        FROM dataset_item_versions
                        WHERE workspace_id = :workspace_id
                        AND dataset_id = :datasetId
                    ) AS resolved
                    WHERE <dataset_item_filters>
                )
            )<endif><if(push_top_limit_raw)>
            , top_dataset_items_raw AS (
                SELECT arrayJoin(raw_dataset_item_ids) AS dataset_item_id
                FROM (
                    SELECT
                        ei_top.stable_dataset_item_id AS stable_dataset_item_id,
                        groupUniqArray(ei_top.dataset_item_id) AS raw_dataset_item_ids
                    FROM (
                        SELECT
                            ei.id AS id,
                            ei.dataset_item_id AS dataset_item_id,
                            if(notEmpty(lookup_div.dataset_item_id), lookup_div.dataset_item_id, ei.dataset_item_id) AS stable_dataset_item_id
                        FROM experiment_items ei
                        LEFT JOIN legacy_dataset_item_aliases AS lookup_div ON lookup_div.id = ei.dataset_item_id
                        WHERE ei.workspace_id = :workspace_id
                        AND ei.experiment_id IN (SELECT id FROM experiments_resolved)
                        <if(experiment_ids)>AND ei.experiment_id IN :experiment_ids<endif>
                        ORDER BY (ei.workspace_id, ei.experiment_id, ei.dataset_item_id, ei.trace_id, ei.id) DESC, ei.last_updated_at DESC
                        LIMIT 1 BY ei.id
                    ) AS ei_top
                    GROUP BY ei_top.stable_dataset_item_id
                    ORDER BY <if(top_sorting_raw)><top_sorting_raw><else>stable_dataset_item_id DESC<endif>
                    LIMIT :top_limit OFFSET :top_offset
                ) AS top_stable_items_raw
            )<endif>, experiment_items_scope AS (
            	SELECT
            	    ei.id AS id,
            	    ei.experiment_id AS experiment_id,
            	    ei.dataset_item_id AS dataset_item_id,
            	    ei.trace_id AS trace_id,
            	    ei.workspace_id AS workspace_id,
            	    ei.created_at AS created_at,
            	    ei.last_updated_at AS last_updated_at,
            	    ei.created_by AS created_by,
            	    ei.last_updated_by AS last_updated_by,
            	    ei.project_id AS project_id,
            	    ei.execution_policy AS execution_policy,
            	    e.resolved_dataset_version_id AS resolved_dataset_version_id,
            	    if(notEmpty(lookup_div.dataset_item_id), lookup_div.dataset_item_id, ei.dataset_item_id) AS stable_dataset_item_id
                FROM experiment_items ei <if(pair)>FINAL<endif>
            	INNER JOIN experiments_resolved e ON e.id = ei.experiment_id
            	LEFT JOIN legacy_dataset_item_aliases AS lookup_div ON lookup_div.id = ei.dataset_item_id
            	WHERE ei.workspace_id = :workspace_id
            	<if(experiment_ids)>AND ei.experiment_id IN :experiment_ids<endif>
                <if(dataset_item_filters && !pair)>AND ei.dataset_item_id IN (SELECT id FROM filtered_dataset_item_ids)<endif>
            	<if(push_top_limit_raw)>AND ei.dataset_item_id IN (SELECT arrayJoin((SELECT groupArray(dataset_item_id) FROM top_dataset_items_raw)))<endif>
            	ORDER BY (ei.workspace_id, ei.experiment_id, ei.dataset_item_id, ei.trace_id, ei.id) DESC, ei.last_updated_at DESC
                <if(!pair)>LIMIT 1 BY ei.id<endif>
            ), experiment_items_trace_scope AS (
                SELECT DISTINCT ei.trace_id
                FROM experiment_items ei
                INNER JOIN experiments_resolved e ON e.id = ei.experiment_id
                WHERE ei.workspace_id = :workspace_id
                <if(experiment_ids)>AND ei.experiment_id IN :experiment_ids<endif>
                <if(dataset_item_filters && !pair)>AND ei.dataset_item_id IN (SELECT id FROM filtered_dataset_item_ids)<endif>
                <if(push_top_limit_raw)>AND ei.dataset_item_id IN (SELECT arrayJoin((SELECT groupArray(dataset_item_id) FROM top_dataset_items_raw)))<endif>
            ), experiment_item_aggr_trace_scope AS (
                SELECT DISTINCT trace_id
                FROM experiment_item_aggregates ei
                WHERE workspace_id = :workspace_id
                AND experiment_id IN (SELECT id FROM experiment_aggregated_scope_ids)
                <if(experiment_ids)>AND experiment_id IN :experiment_ids<endif>
            ), trace_data AS (
                SELECT
                    id,
                    if(isNaN(duration), NULL, duration) AS duration,
                    <if(truncate)> replaceRegexpAll(if(notEmpty(input_slim), input_slim, truncated_input), '<truncate>', '"[image]"') as input <else> input <endif>,
                    <if(truncate)> replaceRegexpAll(if(notEmpty(output_slim), output_slim, truncated_output), '<truncate>', '"[image]"') as output <else> output <endif>,
                    <if(search)>
                    <if(pair)>
                    trace_row.output AS full_output,
                    trace_row.input AS full_input,
                    <else>
                    output AS full_output,
                    input AS full_input,
                    <endif>
                    <endif>
                    metadata,
                    visibility_mode
                FROM traces <if(pair)>AS trace_row<endif>
                WHERE workspace_id = :workspace_id
                <if(has_target_projects)>AND project_id IN :target_project_ids<endif>
                AND id IN (SELECT DISTINCT trace_id FROM experiment_items_trace_scope)
                <if(traces_partitioned)>
                AND toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1))) IN (
                    SELECT toYYYYMMDD(toDate32(trace_id_at) - toIntervalDay(toDayOfWeek(trace_id_at, 1)))
                    FROM (
                        SELECT toDateTime64(UUIDv7ToDateTime(toUUIDOrZero(trace_id), 'UTC'), 0, 'UTC') AS trace_id_at
                        FROM experiment_items_trace_scope
                    )
                )
                <endif>
                ORDER BY (workspace_id, project_id, id) DESC, last_updated_at DESC
                LIMIT 1 BY id
            ),
            feedback_scores_deduped AS (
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
                FROM (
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
                      <if(has_target_projects)>AND project_id IN :target_project_ids<endif>
                      AND entity_id IN (SELECT trace_id FROM experiment_items_trace_scope)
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
                        source_queue_id
                    FROM authored_feedback_scores
                    WHERE entity_type = 'trace'
                      AND workspace_id = :workspace_id
                      <if(has_target_projects)>AND project_id IN :target_project_ids<endif>
                      AND entity_id IN (SELECT trace_id FROM experiment_items_trace_scope)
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
            ),
            feedback_scores_final AS (
                SELECT
                    workspace_id,
                    project_id,
                    entity_id,
                    name,
                    arrayStringConcat(arrayMap(e -> e.3, entries), ', ') AS category_name,
                    IF(length(entries) = 1, arrayElement(entries, 1).1, toDecimal64(arrayAvg(arrayMap(e -> e.1, entries)), 9)) AS value,
                    IF(length(entries) = 1, arrayElement(entries, 1).2, arrayStringConcat(arrayMap(x -> if(x = '', '\\<no reason>', x), arrayMap(e -> e.2, entries)), ', ')) AS reason,
                    arrayElement(entries, 1).4 AS source,
                    mapFromArrays(
                        arrayMap(e -> if(e.10 = '', e.5, concat(e.5, '_', toString(e.10))), entries),
                        arrayMap(e -> tuple(e.1, e.2, e.3, e.4, CAST(e.9 AS DateTime64(9, 'UTC')), '', '', e.10, e.5), entries)
                    ) AS value_by_author,
                    arrayStringConcat(arrayMap(e -> e.6, entries), ', ') AS created_by,
                    arrayStringConcat(arrayMap(e -> e.7, entries), ', ') AS last_updated_by,
                    CAST(arrayMin(arrayMap(e -> e.8, entries)) AS DateTime64(9, 'UTC')) AS created_at,
                    CAST(arrayMax(arrayMap(e -> e.9, entries)) AS DateTime64(9, 'UTC')) AS last_updated_at
                FROM feedback_scores_grouped
            )
            <if(feedback_scores_empty_filters)>
            , fsc AS (
                SELECT entity_id, COUNT(entity_id) AS feedback_scores_count
                FROM feedback_scores_final
                GROUP BY entity_id
                HAVING <feedback_scores_empty_filters>
            )
            <endif>
            , experiment_items_final AS (
            	SELECT
            	    ei.id AS id,
            	    ei.experiment_id AS experiment_id,
            	    ei.dataset_item_id AS dataset_item_id,
            	    ei.stable_dataset_item_id AS stable_dataset_item_id,
            	    ei.trace_id AS trace_id,
            	    ei.workspace_id AS workspace_id,
            	    ei.created_at AS created_at,
            	    ei.last_updated_at AS last_updated_at,
            	    ei.created_by AS created_by,
            	    ei.last_updated_by AS last_updated_by,
            	    ei.project_id AS project_id,
            	    ei.execution_policy AS execution_policy,
            	    ei.resolved_dataset_version_id AS resolved_dataset_version_id
            	FROM experiment_items_scope ei
            	WHERE ei.workspace_id = :workspace_id
                <if(experiment_item_filters || feedback_scores_filters || feedback_scores_empty_filters || (dataset_item_filters && !pair))>
                AND ei.trace_id IN (
                  SELECT
                    id
                  FROM (
                      SELECT
                          id,
                          output,
                          input,
                          duration,
                          metadata
                      FROM traces
                      WHERE workspace_id = :workspace_id
                      <if(has_target_projects)>AND project_id IN :target_project_ids<endif>
                      AND id IN (SELECT DISTINCT trace_id FROM experiment_items_trace_scope)
                      <if(traces_partitioned)>
                      AND toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1))) IN (
                          SELECT toYYYYMMDD(toDate32(trace_id_at) - toIntervalDay(toDayOfWeek(trace_id_at, 1)))
                          FROM (
                              SELECT toDateTime64(UUIDv7ToDateTime(toUUIDOrZero(trace_id), 'UTC'), 0, 'UTC') AS trace_id_at
                              FROM experiment_items_trace_scope
                          )
                      )
                      <endif>
                      ORDER BY (workspace_id, project_id, id) DESC, last_updated_at DESC
                      LIMIT 1 BY id
                  ) t
                  <if(feedback_scores_empty_filters)>
                  LEFT JOIN fsc ON fsc.entity_id = t.id
                  <endif>
                  WHERE 1 = 1
                  <if(experiment_item_filters)>
                  AND <experiment_item_filters>
                  <endif>
                  <if(feedback_scores_filters)>
                    AND id IN (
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
                )
                <endif>
                <if(dataset_item_filters && !pair)>
                AND ei.stable_dataset_item_id IN (SELECT id FROM dataset_items_resolved WHERE <dataset_item_filters>)
                <endif>
            )
            <if(pair)>
            , experiment_items_for_display AS (
                SELECT * FROM experiment_items_scope
            )
            <else>
            , experiment_items_for_display AS (
                SELECT * FROM experiment_items_final
            )
            <endif>
            , comments_final AS (
                SELECT
                    id AS comment_id,
                    text,
                    created_at AS comment_created_at,
                    last_updated_at AS comment_last_updated_at,
                    created_by AS comment_created_by,
                    last_updated_by AS comment_last_updated_by,
                    entity_id
                FROM comments
                WHERE workspace_id = :workspace_id
                <if(has_target_projects)>AND project_id IN :target_project_ids<endif>
                AND entity_id IN (SELECT trace_id FROM experiment_items_trace_scope)
                ORDER BY (workspace_id, project_id, entity_id, id) DESC, last_updated_at DESC
                LIMIT 1 BY id
            )
            , assertion_results_per_trace AS (
                SELECT
                    entity_id,
                    toJSONString(
                        groupArray(
                            CAST(
                                (name, toString(passed), reason),
                                'Tuple(value String, passed String, reason String)'
                            )
                        )
                    ) AS assertions_array
                FROM assertion_results FINAL
                WHERE entity_type = 'trace'
                  AND workspace_id = :workspace_id
                  <if(has_target_projects)>AND project_id IN :target_project_ids<endif>
                  AND entity_id IN (SELECT trace_id FROM experiment_items_for_display)
                GROUP BY entity_id
            )
            <if(push_top_limit && !push_top_needs_div && dataset_item_filters)>
            , dataset_items_filtered_ids AS (
                SELECT id, row_id
                FROM (
                    SELECT
                        dataset_item_id AS id,
                        id AS row_id,
                        data,
                        description,
                        source,
                        trace_id,
                        span_id,
                        tags,
                        evaluators,
                        execution_policy,
                        item_created_at AS created_at,
                        item_last_updated_at AS last_updated_at,
                        item_created_by AS created_by,
                        item_last_updated_by AS last_updated_by
                    FROM dataset_item_versions FINAL
                    WHERE workspace_id = :workspace_id
                    AND dataset_id  = :datasetId
                    AND dataset_version_id IN (SELECT resolved_dataset_version_id FROM experiment_aggregated_scope_ids)
                ) AS resolved
                WHERE <dataset_item_filters>
            )
            <endif>
            <if(push_top_limit && !push_top_needs_div)>
            , top_dataset_items AS (
                SELECT eia_t.dataset_item_id
                FROM experiment_item_aggregates AS eia_t FINAL
                WHERE eia_t.workspace_id = :workspace_id
                AND eia_t.experiment_id IN (SELECT id FROM experiment_aggregated_scope_ids)
                <if(experiment_item_filters)> AND <experiment_item_filters> <endif>
                <if(feedback_scores_filters_agg)> AND <feedback_scores_filters_agg> <endif>
                <if(feedback_scores_empty_filters_agg)> AND <feedback_scores_empty_filters_agg> <endif>
                <if(dataset_item_filters)>
                AND eia_t.dataset_item_id IN (SELECT arrayJoin([id, row_id]) FROM dataset_items_filtered_ids)
                <endif>
                GROUP BY eia_t.dataset_item_id
                ORDER BY <if(top_sorting)><top_sorting><else>eia_t.dataset_item_id DESC<endif>
                LIMIT :top_limit OFFSET :top_offset
            )
            <endif>
            , dataset_items_aggr_resolved AS (
                SELECT
                    div_dedup.dataset_item_id AS id,
                    div_dedup.id AS row_id,
                    div_dedup.dataset_version_id AS dataset_version_id,
                    div_dedup.data AS data,
                    div_dedup.description AS description,
                    div_dedup.source AS source,
                    div_dedup.trace_id AS trace_id,
                    div_dedup.span_id AS span_id,
                    div_dedup.tags AS tags,
                    div_dedup.evaluators AS evaluators,
                    div_dedup.execution_policy AS execution_policy,
                    div_dedup.item_created_at AS item_created_at,
                    div_dedup.item_last_updated_at AS item_last_updated_at,
                    div_dedup.item_created_by AS item_created_by,
                    div_dedup.item_last_updated_by AS item_last_updated_by,
                    div_dedup.item_created_at AS created_at,
                    div_dedup.item_last_updated_at AS last_updated_at,
                    div_dedup.item_created_by AS created_by,
                    div_dedup.item_last_updated_by AS last_updated_by
                FROM (
                    SELECT *
                    FROM dataset_item_versions
                    WHERE workspace_id = :workspace_id
                    AND dataset_id  = :datasetId
                    AND dataset_version_id IN (SELECT resolved_dataset_version_id FROM experiment_aggregated_scope_ids)
                    <if(push_top_limit && !push_top_needs_div)>
                    AND dataset_item_id IN (SELECT dataset_item_id FROM top_dataset_items)
                    <endif>
                    ORDER BY (workspace_id, dataset_id, dataset_version_id, id) DESC, last_updated_at DESC
                    LIMIT 1 BY dataset_item_id
                ) AS div_dedup
            )
            <if(!pair && !push_top_limit && dataset_item_filters)>
            , lookup_for_count AS (
                SELECT
                    arrayJoin([div.id, latest_passing.id]) AS lookup_id
                FROM (
                    SELECT id FROM dataset_items_aggr_resolved WHERE <dataset_item_filters>
                ) AS latest_passing
                INNER JOIN dataset_item_versions AS div FINAL
                    ON div.workspace_id = :workspace_id
                    AND div.dataset_id = :datasetId
                    AND div.dataset_version_id IN (SELECT resolved_dataset_version_id FROM experiment_aggregated_scope_ids)
                    AND div.dataset_item_id = latest_passing.id
            )
            <endif>
            <if(push_top_limit && push_top_needs_div)>
            , top_dataset_items AS (
                SELECT eia_t.dataset_item_id
                FROM experiment_item_aggregates AS eia_t FINAL
                LEFT JOIN dataset_items_aggr_resolved AS di_t
                    ON (di_t.id = eia_t.dataset_item_id OR di_t.row_id = eia_t.dataset_item_id)
                WHERE eia_t.workspace_id = :workspace_id
                AND eia_t.experiment_id IN (SELECT id FROM experiment_aggregated_scope_ids)
                GROUP BY eia_t.dataset_item_id
                ORDER BY <top_sorting>
                LIMIT :top_limit OFFSET :top_offset
            )
            <endif>
            <if(pair)>
            , pair_runs AS (
                SELECT id, experiment_id, dataset_item_id, stable_dataset_item_id, trace_id, execution_policy
                FROM experiment_items_scope
                UNION ALL
                SELECT eia.id, eia.experiment_id, eia.dataset_item_id,
                    if(notEmpty(aliases.dataset_item_id), aliases.dataset_item_id, eia.dataset_item_id),
                    eia.trace_id, eia.execution_policy
                FROM experiment_item_aggregates AS eia FINAL
                LEFT JOIN legacy_dataset_item_aliases AS aliases ON aliases.id = eia.dataset_item_id
                WHERE eia.workspace_id = :workspace_id
                AND eia.experiment_id IN (SELECT id FROM experiment_aggregated_scope_ids)
            ), pair_trace_projects AS (
                SELECT id AS trace_id, any(project_id) AS trace_project_id
                FROM traces
                WHERE workspace_id = :workspace_id
                AND id IN (SELECT trace_id FROM pair_runs)
                <if(traces_partitioned)>
                AND toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1))) IN (
                    SELECT toYYYYMMDD(toDate32(trace_id_at) - toIntervalDay(toDayOfWeek(trace_id_at, 1)))
                    FROM (
                        SELECT toDateTime64(UUIDv7ToDateTime(toUUIDOrZero(trace_id), 'UTC'), 0, 'UTC') AS trace_id_at
                        FROM pair_runs
                    )
                )
                <endif>
                GROUP BY id
                HAVING uniqExact(project_id) = 1
            ), pair_assertions AS (
                SELECT entity_id,
                    toJSONString(groupArray(CAST((name, toString(passed), reason),
                        'Tuple(value String, passed String, reason String)'))) AS assertions_array,
                    arraySort(a -> a.1, groupArray(tuple(name, toString(passed), toString(verdict_origin),
                        evaluation_version_id, evaluation_fingerprint, expected_assertions, trial_experiment_id,
                        trial_dataset_item_id, trial_ordinal, trial_runs, trial_pass_threshold))) AS assertions,
                    if(notEmpty(assertions) AND notEmpty(assertions[1].8)
                        AND assertions[1].9 BETWEEN 0 AND toInt64(assertions[1].10) - 1
                        AND arrayAll(a -> a.4 = :versionId AND a.7 = assertions[1].7
                            AND a.8 = assertions[1].8 AND a.9 = assertions[1].9
                            AND a.10 = assertions[1].10, assertions),
                        tuple(assertions[1].7, assertions[1].8, assertions[1].9),
                        tuple('', '', toInt32(-1))) AS trial_identity
                FROM assertion_results FINAL
                WHERE workspace_id = :workspace_id
                AND entity_type = 'trace'
                AND (project_id, entity_id) IN (SELECT trace_project_id, trace_id FROM pair_trace_projects)
                GROUP BY entity_id
            ), pair_run_facts AS (
                SELECT r.id AS run_id, r.experiment_id AS experiment_id, r.stable_dataset_item_id AS case_id,
                    count() OVER (PARTITION BY r.trace_id) AS trace_uses,
                    arrayMap(verdict -> verdict.1, a.assertions) AS names,
                    arrayMap(verdict -> tuple(verdict.1, verdict.5), a.assertions) AS fingerprints,
                    a.assertions[1].9 AS ordinal,
                    a.assertions[1].10 AS expected_runs,
                    a.assertions[1].11 AS threshold,
                    notEmpty(a.assertions)
                        AND case_id IN (SELECT dataset_item_id FROM dataset_item_versions
                            WHERE workspace_id = :workspace_id AND dataset_id = :datasetId
                            AND dataset_version_id = :versionId)
                        AND names = JSONExtract(a.assertions[1].6, 'Array(String)')
                        AND arrayUniq(names) = length(names)
                        AND expected_runs BETWEEN 1 AND 100 AND threshold BETWEEN 1 AND expected_runs
                        AND ordinal BETWEEN 0 AND expected_runs - 1
                        AND (JSONExtractUInt(r.execution_policy, 'runs_per_item') = 0
                            OR JSONExtractUInt(r.execution_policy, 'runs_per_item') = expected_runs)
                        AND (JSONExtractUInt(r.execution_policy, 'pass_threshold') = 0
                            OR JSONExtractUInt(r.execution_policy, 'pass_threshold') = threshold)
                        AND arrayAll(verdict -> verdict.3 = 'evaluated' AND verdict.4 = :versionId AND notEmpty(verdict.5)
                            AND verdict.6 = a.assertions[1].6 AND verdict.7 = r.experiment_id
                            AND notEmpty(verdict.8)
                            AND (verdict.8 = r.dataset_item_id OR verdict.8 = r.stable_dataset_item_id
                                OR verdict.8 = toString(trial_item_alias.id))
                            AND verdict.9 = ordinal AND verdict.10 = expected_runs
                            AND verdict.11 = threshold, a.assertions)
                        AS complete,
                    arrayAll(verdict -> verdict.2 = 'passed', a.assertions) AS run_passed
                FROM pair_runs AS r
                LEFT JOIN pair_assertions AS a ON a.entity_id = r.trace_id
                LEFT JOIN legacy_dataset_item_aliases AS trial_item_alias
                    ON trial_item_alias.id = CAST(a.assertions[1].8 AS FixedString(36))
                    AND trial_item_alias.dataset_item_id = r.stable_dataset_item_id
            ), pair_sides AS (
                SELECT case_id, experiment_id,
                    countIf(complete AND trace_uses = 1) = count()
                        AND uniqExact(run_id) = count()
                        AND uniqExact(ordinal) = count()
                        AND count() = any(expected_runs)
                        AND uniqExact(tuple(expected_runs, threshold, fingerprints)) = 1 AS eligible,
                    countIf(run_passed) >= any(threshold) AS case_passed,
                    any(tuple(expected_runs, threshold, fingerprints)) AS execution_context
                FROM pair_run_facts
                GROUP BY case_id, experiment_id
            ), pair_outcomes AS (
                SELECT case_id,
                    count() = 2 AND countIf(eligible) = 2 AND uniqExact(execution_context) = 1 AS comparable,
                    comparable
                        AND countIf(experiment_id = :baseline_id AND case_passed) = 1
                        AND countIf(experiment_id = :candidate_id AND NOT case_passed) = 1 AS new_failure
                FROM pair_sides
                GROUP BY case_id
            ), pair_display_rows AS (
            <endif>
            <if(late_materialize)>
            , ei_light AS (
                SELECT
                    eia.id AS id,
                    eia.experiment_id AS experiment_id,
                    if(notEmpty(lookup_div.dataset_item_id), lookup_div.dataset_item_id, eia.dataset_item_id) AS stable_dataset_item_id,
                    eia.trace_id AS trace_id,
                    eia.feedback_scores_array AS feedback_scores_array,
                    eia.created_at AS created_at,
                    eia.last_updated_at AS last_updated_at,
                    eia.created_by AS created_by,
                    eia.last_updated_by AS last_updated_by,
                    eia.comments_array_agg AS comments_array_agg,
                    eia.duration AS duration,
                    eia.total_estimated_cost AS total_estimated_cost,
                    eia.usage AS usage,
                    eia.visibility_mode AS visibility_mode,
                    eia.execution_policy AS execution_policy,
                    eia.assertions_array AS assertions_array,
                    eia.feedback_scores AS feedback_scores
                FROM experiment_item_aggregates AS eia FINAL
                LEFT JOIN legacy_dataset_item_aliases AS lookup_div ON lookup_div.id = eia.dataset_item_id
                WHERE eia.workspace_id = :workspace_id
                AND eia.experiment_id IN (SELECT id FROM experiment_aggregated_scope_ids)
                AND eia.dataset_item_id IN (SELECT dataset_item_id FROM top_dataset_items)
                LIMIT 1 BY eia.id
            ), ei_heavy AS (
                SELECT
                    eia.id AS id,
                    <if(truncate)>replaceRegexpAll(if(notEmpty(eia.input_slim), eia.input_slim, eia.input), '<truncate>', '"[image]"')<else>eia.input<endif> AS input,
                    <if(truncate)>replaceRegexpAll(if(notEmpty(eia.output_slim), eia.output_slim, eia.output), '<truncate>', '"[image]"')<else>eia.output<endif> AS output,
                    eia.metadata AS metadata
                FROM experiment_item_aggregates AS eia FINAL
                WHERE eia.workspace_id = :workspace_id
                AND eia.experiment_id IN (SELECT id FROM experiment_aggregated_scope_ids)
                AND eia.dataset_item_id IN (SELECT dataset_item_id FROM top_dataset_items)
                LIMIT 1 BY eia.id
            ), items_light AS (
                SELECT
                    l.stable_dataset_item_id AS id,
                    avg(l.duration) AS duration,
                    avg(l.total_estimated_cost) AS total_estimated_cost,
                    avgMap(l.usage) AS usage,
                    avgMap(l.feedback_scores) AS feedback_scores,
                    argMax(l.visibility_mode, l.id) AS visibility_mode,
                    argMax(l.comments_array_agg, l.id) AS comments,
                    max(l.id) AS last_experiment_item_id,
                    groupArray(tuple(
                        l.id,
                        l.experiment_id,
                        l.stable_dataset_item_id,
                        l.trace_id,
                        h.input,
                        h.output,
                        l.feedback_scores_array,
                        l.created_at,
                        l.last_updated_at,
                        l.created_by,
                        l.last_updated_by,
                        l.comments_array_agg,
                        l.duration,
                        l.total_estimated_cost,
                        l.usage,
                        l.visibility_mode,
                        h.metadata,
                        l.execution_policy,
                        l.assertions_array
                    )) AS items
                FROM ei_heavy AS h
                INNER JOIN ei_light AS l ON l.id = h.id
                GROUP BY l.stable_dataset_item_id
            )
            SELECT
                u.id AS id,
                :datasetId AS dataset_id,
                <if(truncate)> mapApply((k, v) -> (k, substring(replaceRegexpAll(v, '<truncate>', '"[image]"'), 1, <truncationSize>)), COALESCE(di.data, map())) <else> COALESCE(di.data, map()) <endif> AS data_final,
                COALESCE(di.data, map()) AS data,
                di.description AS description,
                di.trace_id AS trace_id,
                di.span_id AS span_id,
                di.source AS source,
                di.tags AS tags,
                di.evaluators AS evaluators,
                di.execution_policy AS execution_policy,
                di.item_created_at AS created_at,
                di.item_last_updated_at AS last_updated_at,
                di.item_created_by AS created_by,
                di.item_last_updated_by AS last_updated_by,
                u.duration AS duration,
                u.total_estimated_cost AS total_estimated_cost,
                u.usage AS usage,
                u.feedback_scores AS feedback_scores,
                arrayFirst(e -> e.1 = u.last_experiment_item_id, u.items).5 AS input,
                arrayFirst(e -> e.1 = u.last_experiment_item_id, u.items).6 AS output,
                arrayFirst(e -> e.1 = u.last_experiment_item_id, u.items).17 AS metadata,
                u.visibility_mode AS visibility_mode,
                u.comments AS comments,
                arrayMap(e -> tuple(e.1, e.2, e.3, e.4, e.5, e.6, e.7, e.8, e.9, e.10, e.11, e.12, e.13, e.14, e.15, e.16, e.17, di.description, e.18, e.19), u.items) AS experiment_items_array
            FROM items_light AS u
            LEFT JOIN dataset_items_aggr_resolved AS di ON di.id = u.id
            ORDER BY u.id DESC
            LIMIT :limit
            <elseif(late_materialize_raw)>
            , latest_trace_payloads AS (
                SELECT
                    id,
                    <if(truncate)> replaceRegexpAll(if(notEmpty(input_slim), input_slim, truncated_input), '<truncate>', '"[image]"') as input <else> input <endif>,
                    <if(truncate)> replaceRegexpAll(if(notEmpty(output_slim), output_slim, truncated_output), '<truncate>', '"[image]"') as output <else> output <endif>,
                    metadata
                FROM traces
                WHERE workspace_id = :workspace_id
                <if(has_target_projects)>AND project_id IN :target_project_ids<endif>
                AND id IN (SELECT arrayJoin((SELECT groupArray(DISTINCT trace_id) FROM experiment_items_trace_scope)))
                <if(traces_partitioned)>
                AND toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1))) IN (
                    SELECT toYYYYMMDD(toDate32(trace_id_at) - toIntervalDay(toDayOfWeek(trace_id_at, 1)))
                    FROM (
                        SELECT toDateTime64(UUIDv7ToDateTime(toUUIDOrZero(trace_id), 'UTC'), 0, 'UTC') AS trace_id_at
                        FROM experiment_items_trace_scope
                    )
                )
                <endif>
                AND (id, last_updated_at) IN (
                    SELECT arrayJoin((
                        SELECT groupArray(tuple(id, last_updated_at))
                        FROM (
                            SELECT id, max(last_updated_at) AS last_updated_at
                            FROM traces
                            WHERE workspace_id = :workspace_id
                            <if(has_target_projects)>AND project_id IN :target_project_ids<endif>
                            AND id IN (SELECT arrayJoin((SELECT groupArray(DISTINCT trace_id) FROM experiment_items_trace_scope)))
                            <if(traces_partitioned)>
                            AND toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1))) IN (
                                SELECT toYYYYMMDD(toDate32(trace_id_at) - toIntervalDay(toDayOfWeek(trace_id_at, 1)))
                                FROM (
                                    SELECT toDateTime64(UUIDv7ToDateTime(toUUIDOrZero(trace_id), 'UTC'), 0, 'UTC') AS trace_id_at
                                    FROM experiment_items_trace_scope
                                )
                            )
                            <endif>
                            GROUP BY id
                        )
                    ))
                )
                LIMIT 1 BY id
            ), raw_ei_light AS (
                SELECT
                    ei.id AS id,
                    ei.experiment_id AS experiment_id,
                    ei.stable_dataset_item_id AS stable_dataset_item_id,
                    ei.trace_id AS trace_id,
                    ei.created_at AS created_at,
                    ei.last_updated_at AS last_updated_at,
                    ei.created_by AS created_by,
                    ei.last_updated_by AS last_updated_by,
                    ei.execution_policy AS execution_policy,
                    tfs.feedback_scores_array AS feedback_scores_array,
                    tfs.feedback_scores AS feedback_scores,
                    tfs.comments_array_agg AS comments_array_agg,
                    tfs.duration AS duration,
                    tfs.total_estimated_cost AS total_estimated_cost,
                    tfs.usage AS usage,
                    tfs.visibility_mode AS visibility_mode,
                    arp.assertions_array AS assertions_array
                FROM experiment_items_for_display AS ei
                LEFT JOIN (
                    SELECT
                        ei2.id AS item_id,
                        t.duration,
                        t.visibility_mode,
                        s.total_estimated_cost,
                        s.usage,
                        any(fsa.feedback_scores_array) AS feedback_scores_array,
                        any(fsa.feedback_scores) AS feedback_scores,
                        any(co.comments_array_agg) AS comments_array_agg
                    FROM experiment_items_for_display ei2
                    INNER JOIN trace_data AS t ON ei2.trace_id = t.id
                    LEFT JOIN (
                        SELECT
                            entity_id,
                            toJSONString(
                                groupUniqArray(
                                    CAST(
                                        (
                                            name,
                                            category_name,
                                            value,
                                            reason,
                                            toString(source),
                                            concat(replaceOne(toString(created_at), ' ', 'T'), 'Z'),
                                            concat(replaceOne(toString(last_updated_at), ' ', 'T'), 'Z'),
                                            created_by,
                                            last_updated_by,
                                            mapFromArrays(
                                                mapKeys(value_by_author),
                                                arrayMap(
                                                    v -> CAST(
                                                        (
                                                            v.1,
                                                            v.2,
                                                            v.3,
                                                            toString(v.4),
                                                            concat(replaceOne(toString(v.5), ' ', 'T'), 'Z'),
                                                            v.6,
                                                            v.7,
                                                            v.8,
                                                            v.9
                                                        ),
                                                        'Tuple(
                                                            value Decimal(18,9),
                                                            reason String,
                                                            category_name String,
                                                            source String,
                                                            last_updated_at String,
                                                            span_type String,
                                                            span_id String,
                                                            source_queue_id String,
                                                            author String
                                                        )'
                                                    ),
                                                    mapValues(value_by_author)
                                                )
                                            )
                                        ),
                                        'Tuple(
                                            name String,
                                            category_name String,
                                            value Decimal(18,9),
                                            reason String,
                                            source String,
                                            created_at String,
                                            last_updated_at String,
                                            created_by String,
                                            last_updated_by String,
                                            value_by_author Map(
                                                String,
                                                Tuple(
                                                    value Decimal(18,9),
                                                    reason String,
                                                    category_name String,
                                                    source String,
                                                    last_updated_at String,
                                                    span_type String,
                                                    span_id String,
                                                    source_queue_id String,
                                                    author String
                                                )
                                            )
                                        )'
                                    )
                                )
                            ) AS feedback_scores_array,
                            mapFromArrays(
                                groupArray(name),
                                groupArray(value)
                            ) AS feedback_scores
                        FROM feedback_scores_final
                        GROUP BY entity_id
                    ) AS fsa ON t.id = fsa.entity_id
                    LEFT JOIN (
                        SELECT
                            entity_id,
                            toJSONString(groupUniqArray(CAST(tuple(
                                c.comment_id,
                                c.text,
                                concat(replaceOne(toString(c.comment_created_at), ' ', 'T'), 'Z'),
                                concat(replaceOne(toString(c.comment_last_updated_at), ' ', 'T'), 'Z'),
                                c.comment_created_by,
                                c.comment_last_updated_by,
                                c.entity_id
                            ), 'Tuple(
                                id FixedString(36),
                                text String,
                                created_at String,
                                last_updated_at String,
                                created_by String,
                                last_updated_by String,
                                entity_id FixedString(36)
                            )'))) AS comments_array_agg
                        FROM comments_final AS c
                        GROUP BY entity_id
                    ) AS co ON t.id = co.entity_id
                    LEFT JOIN (
                        SELECT
                            trace_id,
                            SUM(total_estimated_cost) AS total_estimated_cost,
                            sumMap(usage) AS usage
                        FROM spans final
                        WHERE workspace_id = :workspace_id
                        <if(has_target_projects)>AND project_id IN :target_project_ids<endif>
                        AND trace_id IN (SELECT trace_id FROM experiment_items_trace_scope)
                        <if(span_weeks_bound)>AND toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1))) IN (SELECT id_week FROM span_weeks WHERE workspace_id = :workspace_id <if(has_target_projects)>AND project_id IN :target_project_ids<endif> AND trace_id IN (SELECT trace_id FROM experiment_items_trace_scope))<endif>
                        GROUP BY workspace_id, project_id, trace_id
                    ) s ON t.id = s.trace_id
                    GROUP BY
                        ei2.id,
                        t.duration,
                        t.visibility_mode,
                        s.total_estimated_cost,
                        s.usage
                ) AS tfs ON ei.id = tfs.item_id
                LEFT JOIN assertion_results_per_trace AS arp ON ei.trace_id = arp.entity_id
            ), raw_items_light AS (
                SELECT
                    l.stable_dataset_item_id AS id,
                    avg(l.duration) AS duration,
                    avg(l.total_estimated_cost) AS total_estimated_cost,
                    avgMap(l.usage) AS usage,
                    avgMap(l.feedback_scores) AS feedback_scores,
                    argMax(l.visibility_mode, l.id) AS visibility_mode,
                    argMax(l.comments_array_agg, l.id) AS comments,
                    max(l.id) AS last_experiment_item_id,
                    groupArray(tuple(
                        l.id,
                        l.experiment_id,
                        l.stable_dataset_item_id,
                        l.trace_id,
                        t.input,
                        t.output,
                        toString(l.feedback_scores_array),
                        l.created_at,
                        l.last_updated_at,
                        l.created_by,
                        l.last_updated_by,
                        l.comments_array_agg,
                        l.duration,
                        l.total_estimated_cost,
                        l.usage,
                        l.visibility_mode,
                        t.metadata,
                        l.execution_policy,
                        l.assertions_array
                    )) AS items
                FROM raw_ei_light AS l
                LEFT JOIN latest_trace_payloads AS t ON t.id = l.trace_id
                GROUP BY l.stable_dataset_item_id
            )
            SELECT
                u.id AS id,
                :datasetId AS dataset_id,
                <if(truncate)> mapApply((k, v) -> (k, substring(replaceRegexpAll(v, '<truncate>', '"[image]"'), 1, <truncationSize>)), COALESCE(di.data, map())) <else> COALESCE(di.data, map()) <endif> AS data_final,
                COALESCE(di.data, map()) AS data,
                di.description AS description,
                di.trace_id AS trace_id,
                di.span_id AS span_id,
                di.source AS source,
                di.tags AS tags,
                di.evaluators AS evaluators,
                di.execution_policy AS execution_policy,
                di.item_created_at AS created_at,
                di.item_last_updated_at AS last_updated_at,
                di.item_created_by AS created_by,
                di.item_last_updated_by AS last_updated_by,
                u.duration AS duration,
                u.total_estimated_cost AS total_estimated_cost,
                u.usage AS usage,
                u.feedback_scores AS feedback_scores,
                arrayFirst(e -> e.1 = u.last_experiment_item_id, u.items).5 AS input,
                arrayFirst(e -> e.1 = u.last_experiment_item_id, u.items).6 AS output,
                arrayFirst(e -> e.1 = u.last_experiment_item_id, u.items).17 AS metadata,
                u.visibility_mode AS visibility_mode,
                u.comments AS comments,
                arrayMap(e -> tuple(e.1, e.2, e.3, e.4, e.5, e.6, e.7, e.8, e.9, e.10, e.11, e.12, e.13, e.14, e.15, e.16, e.17, di.description, e.18, e.19), u.items) AS experiment_items_array
            FROM raw_items_light AS u
            LEFT JOIN dataset_items_resolved AS di ON di.id = u.id
            ORDER BY u.id DESC
            LIMIT :limit
            <else>
            SELECT
                u.id AS id,
                any(u.dataset_id) AS dataset_id,
                argMax(u.data_final, u.dataset_version_id) AS data_final,
                argMax(u.data, u.dataset_version_id) AS data,
                argMax(u.description, u.dataset_version_id) AS description,
                argMax(u.trace_id, u.dataset_version_id) AS trace_id,
                argMax(u.span_id, u.dataset_version_id) AS span_id,
                argMax(u.source, u.dataset_version_id) AS source,
                argMax(u.tags, u.dataset_version_id) AS tags,
                argMax(u.evaluators, u.dataset_version_id) AS evaluators,
                argMax(u.execution_policy, u.dataset_version_id) AS execution_policy,
                argMax(u.created_at, u.dataset_version_id) AS created_at,
                argMax(u.last_updated_at, u.dataset_version_id) AS last_updated_at,
                argMax(u.created_by, u.dataset_version_id) AS created_by,
                argMax(u.last_updated_by, u.dataset_version_id) AS last_updated_by,
                argMax(u.duration, u.dataset_version_id) AS duration,
                argMax(u.total_estimated_cost, u.dataset_version_id) AS total_estimated_cost,
                argMax(u.usage, u.dataset_version_id) AS usage,
                argMax(u.feedback_scores, u.dataset_version_id) AS feedback_scores,
                argMax(u.input, u.dataset_version_id) AS input,
                argMax(u.output, u.dataset_version_id) AS output,
                argMax(u.metadata, u.dataset_version_id) AS metadata,
                argMax(u.visibility_mode, u.dataset_version_id) AS visibility_mode,
                argMax(u.comments, u.dataset_version_id) AS comments,
                groupArrayArray(u.experiment_items_array) AS experiment_items_array
                <if(pair)>, max(u.run_matches) AS case_matches<endif>
            FROM (
                <if(has_aggregated)>
                SELECT
                    ei.stable_dataset_item_id AS id,
                    :datasetId AS dataset_id,
                    di.dataset_version_id AS dataset_version_id,
                    <if(truncate)> mapApply((k, v) -> (k, substring(replaceRegexpAll(v, '<truncate>', '"[image]"'), 1, <truncationSize>)), COALESCE(di.data, map())) <else> COALESCE(di.data, map()) <endif> AS data_final,
                    COALESCE(di.data, map()) AS data,
                    di.description AS description,
                    di.trace_id AS trace_id,
                    di.span_id AS span_id,
                    di.source AS source,
                    di.tags AS tags,
                    di.evaluators AS evaluators,
                    di.execution_policy AS execution_policy,
                    di.item_created_at AS created_at,
                    di.item_last_updated_at AS last_updated_at,
                    di.item_created_by AS created_by,
                    di.item_last_updated_by AS last_updated_by,
                    avg(ei.duration) AS duration,
                    avg(ei.total_estimated_cost) AS total_estimated_cost,
                    avgMap(ei.usage) AS usage,
                    avgMap(ei.feedback_scores) AS feedback_scores,
                    <if(truncate)>replaceRegexpAll(if(notEmpty(argMax(ei.input_slim, ei.id)), argMax(ei.input_slim, ei.id), argMax(ei.input, ei.id)), '<truncate>', '"[image]"')<else>argMax(ei.input, ei.id)<endif> AS input,
                    <if(truncate)>replaceRegexpAll(if(notEmpty(argMax(ei.output_slim, ei.id)), argMax(ei.output_slim, ei.id), argMax(ei.output, ei.id)), '<truncate>', '"[image]"')<else>argMax(ei.output, ei.id)<endif> AS output,
                    argMax(ei.metadata, ei.id) AS metadata,
                    argMax(ei.visibility_mode, ei.id) AS visibility_mode,
                    argMax(ei.comments_array_agg, ei.id) AS comments,
                    <if(pair)>
                    max(ei.run_filters_match
                        <if(search)>
                        AND (multiSearchAnyCaseInsensitive(toString(di.data), :searchTerms)
                            OR multiSearchAnyCaseInsensitive(toString(ei.input), :searchTerms)
                            OR multiSearchAnyCaseInsensitive(toString(ei.output), :searchTerms))
                        <endif>) AS run_matches,
                    <endif>
                    groupArray(tuple(
                        ei.id,
                        ei.experiment_id,
                        ei.stable_dataset_item_id,
                        ei.trace_id,
                        <if(truncate)>replaceRegexpAll(if(notEmpty(ei.input_slim), ei.input_slim, ei.input), '<truncate>', '"[image]"')<else>ei.input<endif>,
                        <if(truncate)>replaceRegexpAll(if(notEmpty(ei.output_slim), ei.output_slim, ei.output), '<truncate>', '"[image]"')<else>ei.output<endif>,
                        ei.feedback_scores_array,
                        ei.created_at,
                        ei.last_updated_at,
                        ei.created_by,
                        ei.last_updated_by,
                        ei.comments_array_agg,
                        ei.duration,
                        ei.total_estimated_cost,
                        ei.usage,
                        ei.visibility_mode,
                        ei.metadata,
                        di.description,
                        ei.execution_policy,
                        <if(pair)>
                        arp.assertions_array,
                        if(arp.trial_identity.1 = toString(ei.experiment_id)
                            AND arp.trial_identity.2 IN (toString(ei.dataset_item_id),
                                toString(ei.stable_dataset_item_id), toString(di.row_id)),
                            arp.trial_identity.3, toInt32(-1))
                        <else> ei.assertions_array <endif>
                    )) AS experiment_items_array
                FROM (
                    SELECT
                        eia.id AS id,
                        eia.trace_id AS trace_id,
                        if(notEmpty(lookup_div.dataset_item_id), lookup_div.dataset_item_id, eia.dataset_item_id) AS stable_dataset_item_id,
                        eia.experiment_id AS experiment_id,
                        eia.project_id AS project_id,
                        eia.input AS input,
                        eia.output AS output,
                        eia.input_slim AS input_slim,
                        eia.output_slim AS output_slim,
                        eia.feedback_scores_array AS feedback_scores_array,
                        eia.duration AS duration,
                        eia.total_estimated_cost AS total_estimated_cost,
                        eia.usage AS usage,
                        eia.visibility_mode AS visibility_mode,
                        eia.created_at AS created_at,
                        eia.last_updated_at AS last_updated_at,
                        eia.created_by AS created_by,
                        eia.last_updated_by AS last_updated_by,
                        eia.metadata AS metadata,
                        eia.feedback_scores AS feedback_scores,
                        eia.comments_array_agg AS comments_array_agg,
                        eia.execution_policy AS execution_policy,
                        eia.assertions_array AS assertions_array
                        <if(pair)>
                        , eia.dataset_item_id AS dataset_item_id
                        , (1
                            <if(experiment_item_filters)> AND <experiment_item_filters> <endif>
                            <if(feedback_scores_filters_agg)> AND <feedback_scores_filters_agg> <endif>
                            <if(feedback_scores_empty_filters_agg)> AND <feedback_scores_empty_filters_agg> <endif>
                            ) AS run_filters_match
                        <endif>
                    FROM experiment_item_aggregates AS eia FINAL
                    LEFT JOIN legacy_dataset_item_aliases AS lookup_div ON lookup_div.id = eia.dataset_item_id
                    WHERE eia.workspace_id = :workspace_id
                    AND eia.experiment_id IN (SELECT id FROM experiment_aggregated_scope_ids)
                    <if(push_top_limit)>AND eia.dataset_item_id IN (SELECT dataset_item_id FROM top_dataset_items)<endif>
                    <if(!pair)>
                    <if(experiment_item_filters)> AND <experiment_item_filters> <endif>
                    <if(feedback_scores_filters_agg)> AND <feedback_scores_filters_agg> <endif>
                    <if(feedback_scores_empty_filters_agg)> AND <feedback_scores_empty_filters_agg> <endif>
                    <if(dataset_item_filters)>
                    <if(!push_top_limit)>
                    AND eia.dataset_item_id IN (SELECT lookup_id FROM lookup_for_count)
                    <else>
                    AND if(notEmpty(lookup_div.dataset_item_id), lookup_div.dataset_item_id, eia.dataset_item_id)
                        IN (SELECT id FROM dataset_items_aggr_resolved WHERE <dataset_item_filters>)
                    <endif>
                    <endif>
                    -- all duplicated rows share the same stable_dataset_item_id, so arbitrary pick is safe
                    LIMIT 1 BY eia.id
                    <endif>
                ) ei
                LEFT JOIN dataset_items_aggr_resolved AS di ON di.id = ei.stable_dataset_item_id
                <if(pair)>
                LEFT JOIN pair_assertions AS arp ON ei.trace_id = arp.entity_id
                <endif>
                GROUP BY
                    ei.stable_dataset_item_id,
                    :datasetId,
                    di.dataset_version_id,
                    COALESCE(di.data, map()),
                    di.trace_id,
                    di.description,
                    di.span_id,
                    di.source,
                    di.tags,
                    di.evaluators,
                    di.execution_policy,
                    di.item_created_at,
                    di.item_last_updated_at,
                    di.item_created_by,
                    di.item_last_updated_by
                <if(!pair && (search || filters))>
                  HAVING 1=1

                  <if(search)>
                  AND (multiSearchAnyCaseInsensitive(toString(data_final), :searchTerms) OR multiSearchAnyCaseInsensitive(toString(argMax(ei.input, ei.id)), :searchTerms) OR multiSearchAnyCaseInsensitive(toString(argMax(ei.output, ei.id)), :searchTerms))
                  <endif>

                  <if(filters)>
                  AND (<filters>)
                  <endif>

                <endif>
                <endif>

            <if(has_aggregated)><if(has_raw)>UNION ALL<endif><endif>

                <if(has_raw)>
                SELECT
                    ei.stable_dataset_item_id AS id,
                    :datasetId AS dataset_id,
                    di.dataset_version_id AS dataset_version_id,
                    <if(truncate)> mapApply((k, v) -> (k, substring(replaceRegexpAll(v, '<truncate>', '"[image]"'), 1, <truncationSize>)), COALESCE(di.data, map())) <else> COALESCE(di.data, map()) <endif> AS data_final,
                    COALESCE(di.data, map()) AS data,
                    di.description AS description,
                    di.trace_id AS trace_id,
                    di.span_id AS span_id,
                    di.source AS source,
                    di.tags AS tags,
                    di.evaluators AS evaluators,
                    di.execution_policy AS execution_policy,
                    di.item_created_at AS created_at,
                    di.item_last_updated_at AS last_updated_at,
                    di.item_created_by AS created_by,
                    di.item_last_updated_by AS last_updated_by,
                    avg(tfs.duration) AS duration,
                    avg(tfs.total_estimated_cost) AS total_estimated_cost,
                    avgMap(tfs.usage) AS usage,
                    avgMap(tfs.feedback_scores) AS feedback_scores,
                    argMax(tfs.input, ei.id) AS input,
                    argMax(tfs.output, ei.id) AS output,
                    argMax(tfs.metadata, ei.id) AS metadata,
                    argMax(tfs.visibility_mode, ei.id) AS visibility_mode,
                    argMax(tfs.comments_array_agg, ei.id) AS comments,
                    <if(pair)>
                    max(1
                        <if(experiment_item_filters || feedback_scores_filters || feedback_scores_empty_filters)>
                        AND (ei.experiment_id, ei.id) IN (SELECT experiment_id, id FROM experiment_items_final)
                        <endif>
                        <if(search)>
                        AND (multiSearchAnyCaseInsensitive(toString(di.data), :searchTerms)
                            OR multiSearchAnyCaseInsensitive(toString(tfs.full_input), :searchTerms)
                            OR multiSearchAnyCaseInsensitive(toString(tfs.full_output), :searchTerms))
                        <endif>) AS run_matches,
                    <endif>
                    groupArray(tuple(
                        ei.id,
                        ei.experiment_id,
                        ei.stable_dataset_item_id,
                        ei.trace_id,
                        tfs.input,
                        tfs.output,
                        toString(tfs.feedback_scores_array),
                        ei.created_at,
                        ei.last_updated_at,
                        ei.created_by,
                        ei.last_updated_by,
                        tfs.comments_array_agg,
                        tfs.duration,
                        tfs.total_estimated_cost,
                        tfs.usage,
                        tfs.visibility_mode,
                        tfs.metadata,
                        di.description,
                        ei.execution_policy,
                        arp.assertions_array
                        <if(pair)>
                        , if(arp.trial_identity.1 = toString(ei.experiment_id)
                            AND arp.trial_identity.2 IN (toString(ei.dataset_item_id),
                                toString(ei.stable_dataset_item_id), toString(di.row_id)),
                            arp.trial_identity.3, toInt32(-1))
                        <endif>
                    )) AS experiment_items_array
                FROM experiment_items_for_display AS ei
                LEFT JOIN dataset_items_resolved AS di ON di.id = ei.stable_dataset_item_id
                LEFT JOIN (
                    SELECT
                        ei2.id AS item_id,
                        t.input,
                        t.output,
                        <if(search)>
                        t.full_input,
                        t.full_output,
                        <endif>
                        t.metadata,
                        t.duration,
                        t.visibility_mode,
                        s.total_estimated_cost,
                        s.usage,
                        any(fsa.feedback_scores_array) AS feedback_scores_array,
                        any(fsa.feedback_scores) AS feedback_scores,
                        any(co.comments_array_agg) AS comments_array_agg
                    FROM experiment_items_for_display ei2
                    INNER JOIN trace_data AS t ON ei2.trace_id = t.id
                    LEFT JOIN (
                        SELECT
                            entity_id,
                            toJSONString(
                                groupUniqArray(
                                    CAST(
                                        (
                                            name,
                                            category_name,
                                            value,
                                            reason,
                                            toString(source),
                                            concat(replaceOne(toString(created_at), ' ', 'T'), 'Z'),
                                            concat(replaceOne(toString(last_updated_at), ' ', 'T'), 'Z'),
                                            created_by,
                                            last_updated_by,
                                            mapFromArrays(
                                                mapKeys(value_by_author),
                                                arrayMap(
                                                    v -> CAST(
                                                        (
                                                            v.1,
                                                            v.2,
                                                            v.3,
                                                            toString(v.4),
                                                            concat(replaceOne(toString(v.5), ' ', 'T'), 'Z'),
                                                            v.6,
                                                            v.7,
                                                            v.8,
                                                            v.9
                                                        ),
                                                        'Tuple(
                                                            value Decimal(18,9),
                                                            reason String,
                                                            category_name String,
                                                            source String,
                                                            last_updated_at String,
                                                            span_type String,
                                                            span_id String,
                                                            source_queue_id String,
                                                            author String
                                                        )'
                                                    ),
                                                    mapValues(value_by_author)
                                                )
                                            )
                                        ),
                                        'Tuple(
                                            name String,
                                            category_name String,
                                            value Decimal(18,9),
                                            reason String,
                                            source String,
                                            created_at String,
                                            last_updated_at String,
                                            created_by String,
                                            last_updated_by String,
                                            value_by_author Map(
                                                String,
                                                Tuple(
                                                    value Decimal(18,9),
                                                    reason String,
                                                    category_name String,
                                                    source String,
                                                    last_updated_at String,
                                                    span_type String,
                                                    span_id String,
                                                    source_queue_id String,
                                                    author String
                                                )
                                            )
                                        )'
                                    )
                                )
                            ) AS feedback_scores_array,
                            mapFromArrays(
                                groupArray(name),
                                groupArray(value)
                            ) AS feedback_scores
                        FROM feedback_scores_final
                        GROUP BY entity_id
                    ) AS fsa ON t.id = fsa.entity_id
                    LEFT JOIN (
                        SELECT
                            entity_id,
                            toJSONString(groupUniqArray(CAST(tuple(
                                c.comment_id,
                                c.text,
                                concat(replaceOne(toString(c.comment_created_at), ' ', 'T'), 'Z'),
                                concat(replaceOne(toString(c.comment_last_updated_at), ' ', 'T'), 'Z'),
                                c.comment_created_by,
                                c.comment_last_updated_by,
                                c.entity_id
                            ), 'Tuple(
                                id FixedString(36),
                                text String,
                                created_at String,
                                last_updated_at String,
                                created_by String,
                                last_updated_by String,
                                entity_id FixedString(36)
                            )'))) AS comments_array_agg
                        FROM comments_final AS c
                        GROUP BY entity_id
                    ) AS co ON t.id = co.entity_id
                    LEFT JOIN (
                        SELECT
                            trace_id,
                            SUM(total_estimated_cost) AS total_estimated_cost,
                            sumMap(usage) AS usage
                        FROM spans final
                        WHERE workspace_id = :workspace_id
                        <if(has_target_projects)>AND project_id IN :target_project_ids<endif>
                        AND trace_id IN (SELECT trace_id FROM experiment_items_trace_scope)
                        <if(span_weeks_bound)>AND toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1))) IN (SELECT id_week FROM span_weeks WHERE workspace_id = :workspace_id <if(has_target_projects)>AND project_id IN :target_project_ids<endif> AND trace_id IN (SELECT trace_id FROM experiment_items_trace_scope))<endif>
                        GROUP BY workspace_id, project_id, trace_id
                    ) s ON t.id = s.trace_id
                    GROUP BY
                        ei2.id,
                        t.input,
                        t.output,
                        t.metadata,
                        t.duration,
                        t.visibility_mode,
                        <if(search)>
                        t.full_input,
                        t.full_output,
                        <endif>
                        s.total_estimated_cost,
                        s.usage
                ) AS tfs ON ei.id = tfs.item_id
                <if(pair)>
                LEFT JOIN pair_assertions AS arp ON ei.trace_id = arp.entity_id
                <else>
                LEFT JOIN assertion_results_per_trace AS arp ON ei.trace_id = arp.entity_id
                <endif>
                GROUP BY
                    ei.stable_dataset_item_id,
                    :datasetId,
                    di.dataset_version_id,
                    COALESCE(di.data, map()),
                    di.trace_id,
                    di.description,
                    di.span_id,
                    di.source,
                    di.tags,
                    di.evaluators,
                    di.execution_policy,
                    di.item_created_at,
                    di.item_last_updated_at,
                    di.item_created_by,
                    di.item_last_updated_by
                <if(!pair && (search || filters))>
                  HAVING 1=1

                  <if(search)>
                  AND (multiSearchAnyCaseInsensitive(toString(data_final), :searchTerms) OR multiSearchAnyCaseInsensitive(toString(argMax(tfs.full_input, ei.id)), :searchTerms) OR multiSearchAnyCaseInsensitive(toString(argMax(tfs.full_output, ei.id)), :searchTerms))
                  <endif>

                  <if(filters)>
                  AND (<filters>)
                  <endif>

                <endif>
                <endif>
            ) AS u
            GROUP BY u.id
            <if(pair)>
            HAVING case_matches
            <if(dataset_item_filters)>
                AND id IN (
                    SELECT id FROM dataset_items_resolved WHERE <dataset_item_filters>
                    UNION DISTINCT
                    SELECT id FROM dataset_items_aggr_resolved WHERE <dataset_item_filters>
                )
            <endif>
            ), pair_matched AS (
                SELECT d.*, o.comparable AS comparable, o.new_failure AS new_failure
                FROM pair_display_rows AS d
                LEFT JOIN pair_outcomes AS o ON o.case_id = d.id
            ), pair_totals AS (
                SELECT 1 AS pair_key, countIf(new_failure) AS new_failures,
                    countIf(comparable) AS comparable_count,
                    countIf(NOT comparable) AS excluded_count,
                    <if(new_failures_only)>countIf(new_failure)<else>count()<endif> AS page_total
                FROM pair_matched
            ), pair_page AS (
                SELECT *, 1 AS pair_key,
                    row_number() OVER (ORDER BY <if(sorting)><sorting>, <endif>id DESC) AS page_position
                FROM pair_matched
                <if(new_failures_only)>WHERE new_failure<endif>
                ORDER BY page_position
                LIMIT :limit OFFSET :offset
            )
            SELECT p.*, t.new_failures, t.comparable_count, t.excluded_count, t.page_total
            FROM pair_totals AS t
            LEFT JOIN pair_page AS p ON p.pair_key = t.pair_key
            ORDER BY p.page_position
            <else>
            <if(sorting)>
            ORDER BY <sorting>, u.id DESC
            <else>
            ORDER BY u.id DESC
            <endif>
            LIMIT :limit
            <if(!push_top_limit && !push_top_limit_raw)>OFFSET :offset<endif>
            <endif>
            <endif>
            SETTINGS log_comment = '<log_comment>', output_format_json_named_tuples_as_objects = 1
            ;
            """;

    /**
     * Cursor stream over a dataset's experiment items: one flat row per experiment item, a page bounded by
     * {@code :limit} regardless of how many experiments each dataset item has.
     *
     * <p><b>Why a separate query.</b> {@link #SELECT_DATASET_ITEM_VERSIONS_WITH_EXPERIMENT_ITEMS} pages dataset
     * items and nests their experiment items; this pages the experiment items themselves. Experiment scope,
     * version scope, legacy item id aliases, dataset item filters and the per-item projection are the same, so
     * a row here equals the matching element of that query's {@code experiment_items_array}.
     *
     * <p><b>Page order follows the sort key.</b> Rows are ordered by
     * {@code (experiment_id, dataset_item_id, id) DESC}, the stored {@code dataset_item_id}, not the stable one
     * the row reports. That is the {@code experiment_items} key prefix
     * {@code (workspace_id, experiment_id, dataset_item_id, trace_id, id)}, so the cursor predicate is a key
     * range and a page reads about {@code :limit} rows instead of re-scanning the in-scope experiments; an
     * {@code id < :cursor_id} page predicate alone would prune nothing, since {@code id} is the last key column.
     * {@code trace_id} is
     * skipped: an (experiment, dataset item) pair holds one or two rows, and keeping it out keeps the cursor
     * to what a row identifies. {@code experiment_item_aggregates}
     * ({@code (workspace_id, experiment_id, id)}) is ordered the same way, which bounds its page by the
     * experiment prefix and keeps the order stable when an experiment moves from raw to aggregated mid-stream.
     *
     * <p><b>The cursor.</b> Callers send the last row's {@code id}, like every other stream. Its
     * {@code experiment_id} and stored {@code dataset_item_id} are looked up by
     * {@link #RESOLVE_EXPERIMENT_ITEM_STREAM_CURSOR} (pruned by the minmax skip index on {@code id}) and bound as
     * the key-range position. If that row is gone, the optional {@code last_retrieved_experiment_id} hint resumes
     * the stream from the start of that experiment ({@code cursor_unresolved}); without the hint it restarts from
     * the beginning. Either way it repeats rows rather than skipping any.
     *
     * <p><b>Item filters are applied before {@code LIMIT}.</b> A row dropped after the limit would shorten the
     * page, and a short page is how stream callers detect the end. The filtered id sets hold every row id and
     * stable id of the items whose newest referenced version passes, which is the paged query's final
     * stable-id filter expressed on the stored id.
     *
     * <p>The page is materialized once as a scalar {@code groupArray} ({@code page_rows}), the idiom
     * {@code top_dataset_items_raw} uses, since ClickHouse re-inlines a CTE at every reference.
     */
    private static final String STREAM_DATASET_EXPERIMENT_ITEMS = """
            WITH experiment_aggregated_scope_ids AS (
                SELECT
                    id,
                    COALESCE(nullIf(dataset_version_id, ''), :versionId) AS resolved_dataset_version_id
                FROM experiment_aggregates FINAL
                WHERE workspace_id = :workspace_id
                AND dataset_id = :datasetId
                AND id IN :experiment_ids
            ), experiments_resolved AS (
                SELECT
                    id,
                    COALESCE(nullIf(dataset_version_id, ''), :versionId) AS resolved_dataset_version_id
                FROM experiments
                WHERE workspace_id = :workspace_id
                AND dataset_id = :datasetId
                AND id IN :experiment_ids
                AND id NOT IN (SELECT id FROM experiment_aggregated_scope_ids)
                ORDER BY (workspace_id, dataset_id, id) DESC, last_updated_at DESC
                LIMIT 1 BY id
            )<if(has_raw)>
            , dataset_items_resolved AS (
                SELECT
                    div_dedup.dataset_item_id AS id,
                    div_dedup.id AS row_id,
                    div_dedup.dataset_version_id AS dataset_version_id,
                    div_dedup.data AS data,
                    div_dedup.description AS description,
                    div_dedup.source AS source,
                    div_dedup.trace_id AS trace_id,
                    div_dedup.span_id AS span_id,
                    div_dedup.tags AS tags,
                    div_dedup.evaluators AS evaluators,
                    div_dedup.execution_policy AS execution_policy,
                    div_dedup.item_created_at AS created_at,
                    div_dedup.item_last_updated_at AS last_updated_at,
                    div_dedup.item_created_by AS created_by,
                    div_dedup.item_last_updated_by AS last_updated_by
                FROM (
                    SELECT *
                    FROM dataset_item_versions
                    WHERE workspace_id = :workspace_id
                    AND dataset_id = :datasetId
                    AND dataset_version_id IN (SELECT resolved_dataset_version_id FROM experiments_resolved)
                    ORDER BY (workspace_id, dataset_id, dataset_version_id, id) DESC, last_updated_at DESC
                    LIMIT 1 BY dataset_item_id
                ) AS div_dedup
            )<if(dataset_item_filters)>
            , raw_passing_dataset_item_ids AS (
                SELECT arrayJoin([dataset_item_id, id]) AS id
                FROM dataset_item_versions
                WHERE workspace_id = :workspace_id
                AND dataset_id = :datasetId
                AND dataset_item_id IN (SELECT id FROM dataset_items_resolved WHERE <dataset_item_filters>)
            )<endif>
            , raw_page_keys AS (
                SELECT id, experiment_id, dataset_item_id, trace_id
                FROM experiment_items
                WHERE workspace_id = :workspace_id
                AND experiment_id IN :experiment_ids
                AND experiment_id IN (SELECT id FROM experiments_resolved)
                <if(dataset_item_filters)>AND dataset_item_id IN (SELECT id FROM raw_passing_dataset_item_ids)<endif>
                <if(cursor_resolved)>
                AND (experiment_id \\< :cursor_experiment_id
                    OR (experiment_id = :cursor_experiment_id
                        AND (dataset_item_id \\< :cursor_dataset_item_id
                            OR (dataset_item_id = :cursor_dataset_item_id AND id \\< :cursor_id))))
                <endif>
                <if(cursor_unresolved)>AND experiment_id \\<= :cursor_experiment_id<endif>
                ORDER BY experiment_id DESC, dataset_item_id DESC, id DESC, last_updated_at DESC
                LIMIT 1 BY id
                LIMIT :limit
            )<endif><if(has_aggregated)>
            , dataset_items_aggr_resolved AS (
                SELECT
                    div_dedup.dataset_item_id AS id,
                    div_dedup.id AS row_id,
                    div_dedup.dataset_version_id AS dataset_version_id,
                    div_dedup.data AS data,
                    div_dedup.description AS description,
                    div_dedup.source AS source,
                    div_dedup.trace_id AS trace_id,
                    div_dedup.span_id AS span_id,
                    div_dedup.tags AS tags,
                    div_dedup.evaluators AS evaluators,
                    div_dedup.execution_policy AS execution_policy,
                    div_dedup.item_created_at AS created_at,
                    div_dedup.item_last_updated_at AS last_updated_at,
                    div_dedup.item_created_by AS created_by,
                    div_dedup.item_last_updated_by AS last_updated_by
                FROM (
                    SELECT *
                    FROM dataset_item_versions
                    WHERE workspace_id = :workspace_id
                    AND dataset_id = :datasetId
                    AND dataset_version_id IN (SELECT resolved_dataset_version_id FROM experiment_aggregated_scope_ids)
                    ORDER BY (workspace_id, dataset_id, dataset_version_id, id) DESC, last_updated_at DESC
                    LIMIT 1 BY dataset_item_id
                ) AS div_dedup
            )<if(dataset_item_filters)>
            , aggr_passing_dataset_item_ids AS (
                SELECT arrayJoin([dataset_item_id, id]) AS id
                FROM dataset_item_versions
                WHERE workspace_id = :workspace_id
                AND dataset_id = :datasetId
                AND dataset_item_id IN (SELECT id FROM dataset_items_aggr_resolved WHERE <dataset_item_filters>)
            )<endif>
            , aggr_page_keys AS (
                SELECT id, experiment_id, dataset_item_id, trace_id
                FROM experiment_item_aggregates
                WHERE workspace_id = :workspace_id
                AND experiment_id IN :experiment_ids
                AND experiment_id IN (SELECT id FROM experiment_aggregated_scope_ids)
                <if(dataset_item_filters)>AND dataset_item_id IN (SELECT id FROM aggr_passing_dataset_item_ids)<endif>
                <if(cursor_resolved)>
                AND (experiment_id \\< :cursor_experiment_id
                    OR (experiment_id = :cursor_experiment_id
                        AND (dataset_item_id \\< :cursor_dataset_item_id
                            OR (dataset_item_id = :cursor_dataset_item_id AND id \\< :cursor_id))))
                <endif>
                <if(cursor_unresolved)>AND experiment_id \\<= :cursor_experiment_id<endif>
                ORDER BY experiment_id DESC, dataset_item_id DESC, id DESC, last_updated_at DESC
                LIMIT 1 BY id
                LIMIT :limit
            )<endif>
            , page AS (
                SELECT id, experiment_id, dataset_item_id, trace_id, aggregated
                FROM (
                    <if(has_raw)>SELECT id, experiment_id, dataset_item_id, trace_id, 0 AS aggregated FROM raw_page_keys<endif>
                    <if(has_raw && has_aggregated)>UNION ALL<endif>
                    <if(has_aggregated)>SELECT id, experiment_id, dataset_item_id, trace_id, 1 AS aggregated FROM aggr_page_keys<endif>
                )
                ORDER BY experiment_id DESC, dataset_item_id DESC, id DESC
                LIMIT :limit
            ), page_rows AS (
                SELECT
                    page_row.1 AS id,
                    page_row.2 AS experiment_id,
                    page_row.3 AS dataset_item_id,
                    page_row.4 AS trace_id,
                    page_row.5 AS aggregated
                FROM (
                    SELECT arrayJoin((
                        SELECT groupArray(tuple(id, experiment_id, dataset_item_id, trace_id, aggregated)) FROM page
                    )) AS page_row
                )
            ), legacy_dataset_item_aliases AS (
                SELECT id, dataset_item_id
                FROM dataset_item_versions
                WHERE workspace_id = :workspace_id
                AND dataset_id = :datasetId
                AND id != dataset_item_id
                AND id IN (SELECT dataset_item_id FROM page_rows)
                ORDER BY (workspace_id, dataset_id, dataset_version_id, id) DESC, last_updated_at DESC
                LIMIT 1 BY id
            )<if(has_raw)>
            , raw_items AS (
                SELECT
                    ei.id AS id,
                    ei.experiment_id AS experiment_id,
                    ei.dataset_item_id AS dataset_item_id,
                    if(notEmpty(lookup_div.dataset_item_id), lookup_div.dataset_item_id, ei.dataset_item_id) AS stable_dataset_item_id,
                    ei.trace_id AS trace_id,
                    ei.created_at AS created_at,
                    ei.last_updated_at AS last_updated_at,
                    ei.created_by AS created_by,
                    ei.last_updated_by AS last_updated_by,
                    ei.execution_policy AS execution_policy
                FROM (
                    SELECT *
                    FROM experiment_items
                    WHERE workspace_id = :workspace_id
                    AND experiment_id IN (SELECT experiment_id FROM page_rows WHERE aggregated = 0)
                    AND dataset_item_id IN (SELECT dataset_item_id FROM page_rows WHERE aggregated = 0)
                    AND id IN (SELECT id FROM page_rows WHERE aggregated = 0)
                    ORDER BY (workspace_id, experiment_id, dataset_item_id, trace_id, id) DESC, last_updated_at DESC
                    LIMIT 1 BY id
                ) AS ei
                LEFT JOIN legacy_dataset_item_aliases AS lookup_div ON lookup_div.id = ei.dataset_item_id
            ), raw_trace_ids AS (
                SELECT trace_id FROM page_rows WHERE aggregated = 0
            ), trace_data AS (
                SELECT
                    id,
                    if(isNaN(duration), NULL, duration) AS duration,
                    <if(truncate)> replaceRegexpAll(if(notEmpty(input_slim), input_slim, truncated_input), '<truncate>', '"[image]"') as input <else> input <endif>,
                    <if(truncate)> replaceRegexpAll(if(notEmpty(output_slim), output_slim, truncated_output), '<truncate>', '"[image]"') as output <else> output <endif>,
                    metadata,
                    visibility_mode
                FROM traces
                WHERE workspace_id = :workspace_id
                <if(has_target_projects)>AND project_id IN :target_project_ids<endif>
                AND id IN (SELECT trace_id FROM raw_trace_ids)
                <if(traces_partitioned)>
                AND toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1))) IN (
                    SELECT toYYYYMMDD(toDate32(trace_id_at) - toIntervalDay(toDayOfWeek(trace_id_at, 1)))
                    FROM (
                        SELECT toDateTime64(UUIDv7ToDateTime(toUUIDOrZero(trace_id), 'UTC'), 0, 'UTC') AS trace_id_at
                        FROM raw_trace_ids
                    )
                )
                <endif>
                ORDER BY (workspace_id, project_id, id) DESC, last_updated_at DESC
                LIMIT 1 BY id
            ), feedback_scores_deduped AS (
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
                FROM (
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
                      <if(has_target_projects)>AND project_id IN :target_project_ids<endif>
                      AND entity_id IN (SELECT trace_id FROM raw_trace_ids)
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
                        source_queue_id
                    FROM authored_feedback_scores
                    WHERE entity_type = 'trace'
                      AND workspace_id = :workspace_id
                      <if(has_target_projects)>AND project_id IN :target_project_ids<endif>
                      AND entity_id IN (SELECT trace_id FROM raw_trace_ids)
                )
                ORDER BY last_updated_at DESC
                LIMIT 1 BY workspace_id, project_id, entity_id, name, author, source_queue_id
            ), feedback_scores_grouped AS (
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
                    arrayStringConcat(arrayMap(e -> e.3, entries), ', ') AS category_name,
                    IF(length(entries) = 1, arrayElement(entries, 1).1, toDecimal64(arrayAvg(arrayMap(e -> e.1, entries)), 9)) AS value,
                    IF(length(entries) = 1, arrayElement(entries, 1).2, arrayStringConcat(arrayMap(x -> if(x = '', '\\<no reason>', x), arrayMap(e -> e.2, entries)), ', ')) AS reason,
                    arrayElement(entries, 1).4 AS source,
                    mapFromArrays(
                        arrayMap(e -> if(e.10 = '', e.5, concat(e.5, '_', toString(e.10))), entries),
                        arrayMap(e -> tuple(e.1, e.2, e.3, e.4, CAST(e.9 AS DateTime64(9, 'UTC')), '', '', e.10, e.5), entries)
                    ) AS value_by_author,
                    arrayStringConcat(arrayMap(e -> e.6, entries), ', ') AS created_by,
                    arrayStringConcat(arrayMap(e -> e.7, entries), ', ') AS last_updated_by,
                    CAST(arrayMin(arrayMap(e -> e.8, entries)) AS DateTime64(9, 'UTC')) AS created_at,
                    CAST(arrayMax(arrayMap(e -> e.9, entries)) AS DateTime64(9, 'UTC')) AS last_updated_at
                FROM feedback_scores_grouped
            ), comments_final AS (
                SELECT
                    id AS comment_id,
                    text,
                    created_at AS comment_created_at,
                    last_updated_at AS comment_last_updated_at,
                    created_by AS comment_created_by,
                    last_updated_by AS comment_last_updated_by,
                    entity_id
                FROM comments
                WHERE workspace_id = :workspace_id
                <if(has_target_projects)>AND project_id IN :target_project_ids<endif>
                AND entity_id IN (SELECT trace_id FROM raw_trace_ids)
                ORDER BY (workspace_id, project_id, entity_id, id) DESC, last_updated_at DESC
                LIMIT 1 BY id
            ), assertion_results_per_trace AS (
                SELECT
                    entity_id,
                    toJSONString(
                        groupArray(
                            CAST(
                                (name, toString(passed), reason),
                                'Tuple(value String, passed String, reason String)'
                            )
                        )
                    ) AS assertions_array
                FROM assertion_results FINAL
                WHERE entity_type = 'trace'
                  AND workspace_id = :workspace_id
                  <if(has_target_projects)>AND project_id IN :target_project_ids<endif>
                  AND entity_id IN (SELECT trace_id FROM raw_trace_ids)
                GROUP BY entity_id
            )<endif>
            SELECT
                experiment_id,
                sort_dataset_item_id,
                id,
                experiment_items_array
            FROM (
                <if(has_raw)>
                SELECT
                    ei.experiment_id AS experiment_id,
                    ei.dataset_item_id AS sort_dataset_item_id,
                    ei.id AS id,
                    [tuple(
                        ei.id,
                        ei.experiment_id,
                        ei.stable_dataset_item_id,
                        ei.trace_id,
                        tfs.input,
                        tfs.output,
                        toString(tfs.feedback_scores_array),
                        ei.created_at,
                        ei.last_updated_at,
                        ei.created_by,
                        ei.last_updated_by,
                        tfs.comments_array_agg,
                        tfs.duration,
                        tfs.total_estimated_cost,
                        tfs.usage,
                        tfs.visibility_mode,
                        tfs.metadata,
                        di.description,
                        ei.execution_policy,
                        arp.assertions_array,
                        <if(truncate)>mapApply((k, v) -> (k, substring(replaceRegexpAll(v, '<truncate>', '"[image]"'), 1, <truncationSize>)), COALESCE(di.data, map()))<else>COALESCE(di.data, map())<endif>
                    )] AS experiment_items_array
                FROM raw_items AS ei
                LEFT JOIN dataset_items_resolved AS di ON di.id = ei.stable_dataset_item_id
                LEFT JOIN (
                    SELECT
                        ei2.id AS item_id,
                        t.input,
                        t.output,
                        t.metadata,
                        t.duration,
                        t.visibility_mode,
                        s.total_estimated_cost,
                        s.usage,
                        any(fsa.feedback_scores_array) AS feedback_scores_array,
                        any(co.comments_array_agg) AS comments_array_agg
                    FROM raw_items ei2
                    INNER JOIN trace_data AS t ON ei2.trace_id = t.id
                    LEFT JOIN (
                        SELECT
                            entity_id,
                            toJSONString(
                                groupUniqArray(
                                    CAST(
                                        (
                                            name,
                                            category_name,
                                            value,
                                            reason,
                                            toString(source),
                                            concat(replaceOne(toString(created_at), ' ', 'T'), 'Z'),
                                            concat(replaceOne(toString(last_updated_at), ' ', 'T'), 'Z'),
                                            created_by,
                                            last_updated_by,
                                            mapFromArrays(
                                                mapKeys(value_by_author),
                                                arrayMap(
                                                    v -> CAST(
                                                        (
                                                            v.1,
                                                            v.2,
                                                            v.3,
                                                            toString(v.4),
                                                            concat(replaceOne(toString(v.5), ' ', 'T'), 'Z'),
                                                            v.6,
                                                            v.7,
                                                            v.8,
                                                            v.9
                                                        ),
                                                        'Tuple(
                                                            value Decimal(18,9),
                                                            reason String,
                                                            category_name String,
                                                            source String,
                                                            last_updated_at String,
                                                            span_type String,
                                                            span_id String,
                                                            source_queue_id String,
                                                            author String
                                                        )'
                                                    ),
                                                    mapValues(value_by_author)
                                                )
                                            )
                                        ),
                                        'Tuple(
                                            name String,
                                            category_name String,
                                            value Decimal(18,9),
                                            reason String,
                                            source String,
                                            created_at String,
                                            last_updated_at String,
                                            created_by String,
                                            last_updated_by String,
                                            value_by_author Map(
                                                String,
                                                Tuple(
                                                    value Decimal(18,9),
                                                    reason String,
                                                    category_name String,
                                                    source String,
                                                    last_updated_at String,
                                                    span_type String,
                                                    span_id String,
                                                    source_queue_id String,
                                                    author String
                                                )
                                            )
                                        )'
                                    )
                                )
                            ) AS feedback_scores_array
                        FROM feedback_scores_final
                        GROUP BY entity_id
                    ) AS fsa ON t.id = fsa.entity_id
                    LEFT JOIN (
                        SELECT
                            entity_id,
                            toJSONString(groupUniqArray(CAST(tuple(
                                c.comment_id,
                                c.text,
                                concat(replaceOne(toString(c.comment_created_at), ' ', 'T'), 'Z'),
                                concat(replaceOne(toString(c.comment_last_updated_at), ' ', 'T'), 'Z'),
                                c.comment_created_by,
                                c.comment_last_updated_by,
                                c.entity_id
                            ), 'Tuple(
                                id FixedString(36),
                                text String,
                                created_at String,
                                last_updated_at String,
                                created_by String,
                                last_updated_by String,
                                entity_id FixedString(36)
                            )'))) AS comments_array_agg
                        FROM comments_final AS c
                        GROUP BY entity_id
                    ) AS co ON t.id = co.entity_id
                    LEFT JOIN (
                        SELECT
                            trace_id,
                            SUM(total_estimated_cost) AS total_estimated_cost,
                            sumMap(usage) AS usage
                        FROM spans final
                        WHERE workspace_id = :workspace_id
                        <if(has_target_projects)>AND project_id IN :target_project_ids<endif>
                        AND trace_id IN (SELECT trace_id FROM raw_trace_ids)
                        <if(span_weeks_bound)>AND toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1))) IN (SELECT id_week FROM span_weeks WHERE workspace_id = :workspace_id <if(has_target_projects)>AND project_id IN :target_project_ids<endif> AND trace_id IN (SELECT trace_id FROM raw_trace_ids))<endif>
                        GROUP BY workspace_id, project_id, trace_id
                    ) s ON t.id = s.trace_id
                    GROUP BY
                        ei2.id,
                        t.input,
                        t.output,
                        t.metadata,
                        t.duration,
                        t.visibility_mode,
                        s.total_estimated_cost,
                        s.usage
                ) AS tfs ON ei.id = tfs.item_id
                LEFT JOIN assertion_results_per_trace AS arp ON ei.trace_id = arp.entity_id
                <endif>
                <if(has_raw && has_aggregated)>UNION ALL<endif>
                <if(has_aggregated)>
                SELECT
                    eia.experiment_id AS experiment_id,
                    eia.dataset_item_id AS sort_dataset_item_id,
                    eia.id AS id,
                    [tuple(
                        eia.id,
                        eia.experiment_id,
                        eia.stable_dataset_item_id,
                        eia.trace_id,
                        <if(truncate)>replaceRegexpAll(if(notEmpty(eia.input_slim), eia.input_slim, eia.input), '<truncate>', '"[image]"')<else>eia.input<endif>,
                        <if(truncate)>replaceRegexpAll(if(notEmpty(eia.output_slim), eia.output_slim, eia.output), '<truncate>', '"[image]"')<else>eia.output<endif>,
                        eia.feedback_scores_array,
                        eia.created_at,
                        eia.last_updated_at,
                        eia.created_by,
                        eia.last_updated_by,
                        eia.comments_array_agg,
                        eia.duration,
                        eia.total_estimated_cost,
                        eia.usage,
                        eia.visibility_mode,
                        eia.metadata,
                        di.description,
                        eia.execution_policy,
                        eia.assertions_array,
                        <if(truncate)>mapApply((k, v) -> (k, substring(replaceRegexpAll(v, '<truncate>', '"[image]"'), 1, <truncationSize>)), COALESCE(di.data, map()))<else>COALESCE(di.data, map())<endif>
                    )] AS experiment_items_array
                FROM (
                    SELECT
                        eia_dedup.*,
                        if(notEmpty(lookup_div.dataset_item_id), lookup_div.dataset_item_id, eia_dedup.dataset_item_id) AS stable_dataset_item_id
                    FROM (
                        SELECT *
                        FROM experiment_item_aggregates
                        WHERE workspace_id = :workspace_id
                        AND experiment_id IN (SELECT experiment_id FROM page_rows WHERE aggregated = 1)
                        AND id IN (SELECT id FROM page_rows WHERE aggregated = 1)
                        ORDER BY (workspace_id, experiment_id, id) DESC, last_updated_at DESC
                        LIMIT 1 BY id
                    ) AS eia_dedup
                    LEFT JOIN legacy_dataset_item_aliases AS lookup_div ON lookup_div.id = eia_dedup.dataset_item_id
                ) AS eia
                LEFT JOIN dataset_items_aggr_resolved AS di ON di.id = eia.stable_dataset_item_id
                <endif>
            )
            ORDER BY experiment_id DESC, sort_dataset_item_id DESC, id DESC
            SETTINGS log_comment = '<log_comment>', output_format_json_named_tuples_as_objects = 1
            ;
            """;

    // Finds the cursor row by id alone among the stream's experiments; the minmax skip index on id (000152) keeps
    // this to a granule or two per table instead of every in-scope experiment.
    // Reads each experiment from the table its page reads, with the same experiment_aggregated_scope_ids split as
    // STREAM_DATASET_EXPERIMENT_ITEMS: aggregation can rewrite a legacy dataset_item_id to the stable id, so the
    // raw row of an aggregated experiment does not hold the sort key its page compares against. The newest version
    // wins, as in ExperimentItemDAO's lookup by id.
    private static final String RESOLVE_EXPERIMENT_ITEM_STREAM_CURSOR = """
            WITH experiment_aggregated_scope_ids AS (
                SELECT id
                FROM experiment_aggregates FINAL
                WHERE workspace_id = :workspace_id
                AND dataset_id = :datasetId
                AND id IN :experiment_ids
            )
            SELECT experiment_id, dataset_item_id
            FROM (
                SELECT experiment_id, dataset_item_id, last_updated_at
                FROM experiment_items
                WHERE workspace_id = :workspace_id
                AND experiment_id IN :experiment_ids
                AND experiment_id NOT IN (SELECT id FROM experiment_aggregated_scope_ids)
                AND id = :id
                UNION ALL
                SELECT experiment_id, dataset_item_id, last_updated_at
                FROM experiment_item_aggregates
                WHERE workspace_id = :workspace_id
                AND experiment_id IN :experiment_ids
                AND experiment_id IN (SELECT id FROM experiment_aggregated_scope_ids)
                AND id = :id
            )
            ORDER BY last_updated_at DESC
            LIMIT 1
            SETTINGS log_comment = '<log_comment>'
            ;
            """;

    // Batch update items using INSERT ... SELECT with conditional field updates
    // Similar to legacy table's bulk update but for versioned items
    // Supports both ID-based and filter-based updates
    private static final String BATCH_UPDATE_ITEMS = """
            INSERT INTO dataset_item_versions (
                id,
                dataset_item_id,
                dataset_id,
                dataset_version_id,
                data,
                description,
                metadata,
                source,
                trace_id,
                span_id,
                tags,
                evaluators,
                execution_policy,
                item_created_at,
                item_last_updated_at,
                item_created_by,
                item_last_updated_by,
                created_at,
                last_updated_at,
                created_by,
                last_updated_by,
                workspace_id
            )
            SELECT
                arrayElement(:uuids, row_number() OVER ()) as id,
                src.dataset_item_id,
                src.dataset_id,
                :newVersionId as dataset_version_id,
                <if(data)> :data <else> src.data <endif> as data,
                <if(description)> :description <else> src.description <endif> as description,
                src.metadata,
                src.source,
                src.trace_id,
                src.span_id,
            """
            + TagOperations.tagUpdateFragment("src.tags")
            + """
                        as tags,
                        <if(evaluators)> :evaluators <else> src.evaluators <endif> as evaluators,
                        <if(clear_execution_policy)> '' <else><if(execution_policy)> :execution_policy <else> src.execution_policy <endif><endif> as execution_policy,
                        src.item_created_at,
                        now64(9) as item_last_updated_at,
                        src.item_created_by,
                        :userName as item_last_updated_by,
                        now64(9) as created_at,
                        now64(9) as last_updated_at,
                        :userName as created_by,
                        :userName as last_updated_by,
                        src.workspace_id
                    FROM (
                        SELECT *
                        FROM dataset_item_versions
                        WHERE workspace_id = :workspace_id
                        AND dataset_id = :datasetId
                        AND dataset_version_id = :baseVersionId
                        <if(item_ids)>
                        AND dataset_item_id IN :itemIds
                        <endif>
                        <if(dataset_item_filters)>
                        AND <dataset_item_filters>
                        <endif>
                        ORDER BY (workspace_id, dataset_id, dataset_version_id, id) DESC, last_updated_at DESC
                        LIMIT 1 BY dataset_item_id
                    ) AS src
                    SETTINGS short_circuit_function_evaluation = 'force_enable'
                    """;

    // OPIK-6696: the inserted rows carry :targetDatasetId, not the source's dataset_id. This supports
    // cross-dataset edit-via-SELECT-INSERT where the read source (:sourceDatasetId) differs from the
    // destination dataset.
    private static final String EDIT_ITEM_VIA_SELECT_INSERT = """
            INSERT INTO dataset_item_versions (
                id,
                dataset_item_id,
                dataset_id,
                dataset_version_id,
                data,
                description,
                metadata,
                source,
                trace_id,
                span_id,
                tags,
                evaluators,
                execution_policy,
                item_created_at,
                item_last_updated_at,
                item_created_by,
                item_last_updated_by,
                created_at,
                last_updated_at,
                created_by,
                last_updated_by,
                workspace_id
            )
            SELECT
                {newId:String} as id,
                src.dataset_item_id,
                {targetDatasetId:String} as dataset_id,
                {newVersionId:String} as dataset_version_id,
                <if(data)> mapFromArrays({data_keys:Array(String)}, {data_values:Array(String)}) <else> src.data <endif> as data,
                <if(description)> base64Decode({description:String}) <else> src.description <endif> as description,
                src.metadata,
                src.source,
                src.trace_id,
                src.span_id,
                <if(tags)> {tags:Array(String)} <else> src.tags <endif> as tags,
                <if(evaluators)> base64Decode({evaluators:String}) <else> src.evaluators <endif> as evaluators,
                <if(clear_execution_policy)> '' <else><if(execution_policy)> {execution_policy:String} <else> src.execution_policy <endif><endif> as execution_policy,
                src.item_created_at,
                now64(9) as item_last_updated_at,
                src.item_created_by,
                {userName:String} as item_last_updated_by,
                now64(9) as created_at,
                now64(9) as last_updated_at,
                {userName:String} as created_by,
                {userName:String} as last_updated_by,
                src.workspace_id
            FROM (
                SELECT *
                FROM dataset_item_versions
                WHERE workspace_id = {workspace_id:String}
                AND dataset_id = {sourceDatasetId:String}
                AND dataset_version_id = {sourceVersionId:String}
                AND dataset_item_id = {datasetItemId:String}
                ORDER by (workspace_id, dataset_id, dataset_version_id, id) DESC, last_updated_at DESC
                LIMIT 1
            ) AS src
            """;

    // Copy items from source version to target version
    // Optionally excludes items matching filters (when exclude_filters is set)
    // Optionally excludes specific item IDs (when exclude_ids is set)
    //
    // OPIK-6390:
    //   - LIMIT 1 BY dataset_item_id (not id) so that any duplicate physical rows for the same
    //     stable item within a version collapse to one, matching the dedup pattern used by every
    //     other read path in this file.
    //   - row_number() OVER (ORDER BY id DESC) AS rn is computed on the *post-dedup* result
    //     (inner `deduped` subquery wraps the WHERE + LIMIT 1 BY). Numbering before LIMIT 1 BY
    //     would leave sparse ranks (e.g. 1,3,5) on unmerged ReplacingMergeTree duplicates and
    //     the `rn <= length(:uuids)` predicate would push valid rows onto the generateUUIDv7
    //     fallback even when the pool size is correct, breaking the sort-order invariant.
    //   - if(rn <= length(:uuids), arrayElement(...), generateUUIDv7()) guarantees each copied row
    //     receives a unique id even when the Java-supplied pool is shorter than the source row
    //     count. Previously, out-of-range arrayElement returned an empty string which was padded
    //     to a NUL-byte FixedString(36); identical NUL ids then collapsed under ReplacingMergeTree
    //     and items disappeared silently. The fallback UUIDv7 preserves insert atomicity at the
    //     cost of putting overflowing rows ahead of added/edited rows in id-desc order — a
    //     visible-but-non-destructive degradation only reached if the pool is undersized.
    //
    // OPIK-6696:
    //   - the inserted rows carry :targetDatasetId, not the source's dataset_id. When
    //     copy_from_dataset_id differs from the destination, the read source is a different dataset
    //     (e.g. migrate replay reads from the source workspace's dataset and writes into the
    //     destination workspace's dataset), so the inserted rows must carry the destination dataset_id.
    private static final String COPY_VERSION_ITEMS = """
            INSERT INTO dataset_item_versions (
                id,
                dataset_item_id,
                dataset_id,
                dataset_version_id,
                data,
                description,
                metadata,
                source,
                trace_id,
                span_id,
                tags,
                evaluators,
                execution_policy,
                item_created_at,
                item_last_updated_at,
                item_created_by,
                item_last_updated_by,
                created_at,
                last_updated_at,
                created_by,
                last_updated_by,
                workspace_id
            )
            SELECT
                if(src.rn \\<= length(<uuids_literal>),
                   arrayElement(<uuids_literal>, src.rn),
                   toString(generateUUIDv7())) AS id,
                src.dataset_item_id,
                {targetDatasetId:String} as dataset_id,
                {targetVersionId:String} as dataset_version_id,
                src.data,
                src.description,
                src.metadata,
                src.source,
                src.trace_id,
                src.span_id,
                src.tags,
                src.evaluators,
                src.execution_policy,
                src.item_created_at,
                src.item_last_updated_at,
                src.item_created_by,
                src.item_last_updated_by,
                now64(9) as created_at,
                now64(9) as last_updated_at,
                {user_name:String} as created_by,
                {user_name:String} as last_updated_by,
                src.workspace_id
            FROM (
                SELECT
                    *,
                    row_number() OVER (ORDER BY id DESC) AS rn
                FROM (
                    SELECT *
                    FROM dataset_item_versions
                    WHERE dataset_id = {sourceDatasetId:String}
                    AND dataset_version_id = {sourceVersionId:String}
                    AND workspace_id = {workspace_id:String}
                    <if(exclude_filters)>
                    AND NOT (<exclude_filters>)
                    <endif>
                    <if(exclude_ids)>
                    AND dataset_item_id NOT IN <excluded_ids_literal>
                    <endif>
                    ORDER BY (workspace_id, dataset_id, dataset_version_id, id) DESC, last_updated_at DESC
                    LIMIT 1 BY dataset_item_id
                ) AS deduped
            ) AS src
            ORDER BY src.id DESC
            """;

    private static final String RESOLVE_DATASET_ID_FROM_ITEM_ID = """
            SELECT
                dataset_id
            FROM dataset_item_versions
            WHERE dataset_item_id = :datasetItemId
            AND workspace_id = :workspace_id
            ORDER BY last_updated_at DESC
            LIMIT 1
            """;

    private static final String RESOLVE_DATASET_ID_FROM_ITEM_IDS = """
            SELECT
                dataset_id
            FROM dataset_item_versions
            WHERE dataset_item_id IN :datasetItemIds
            AND workspace_id = :workspace_id
            GROUP BY dataset_id
            """;

    private static final String SELECT_COLUMNS_BY_VERSION = """
            SELECT
                mapFromArrays(
                    groupArray(key),
                    groupArray(types)
                ) AS columns
            FROM (
                SELECT
                    key,
                    arrayDistinct(groupArray(type)) AS types
                FROM (
                    SELECT
                        id,
                        column_types
                    FROM dataset_item_versions FINAL
                    WHERE dataset_id = :datasetId
                    AND dataset_version_id = :versionId
                    AND workspace_id = :workspace_id
                ) AS lastRows
                ARRAY JOIN mapKeys(column_types) AS key
                ARRAY JOIN column_types[key] AS type
                GROUP BY key
            )
            """;

    private static final String SELECT_ITEM_BY_ID = """
            SELECT
                dataset_item_id AS id,
                dataset_id,
                data,
                description,
                source,
                trace_id,
                span_id,
                tags,
                evaluators,
                execution_policy,
                item_created_at as created_at,
                item_last_updated_at as last_updated_at,
                item_created_by as created_by,
                item_last_updated_by as last_updated_by
            FROM dataset_item_versions
            WHERE workspace_id = :workspace_id
            AND dataset_item_id = :id
            <if(dataset_version_id)>AND dataset_version_id = :dataset_version_id<endif>
            ORDER BY last_updated_at DESC
            LIMIT 1
            """;

    private static final String SELECT_DATASET_WORKSPACE_ITEMS_BY_ROW_IDS = """
            SELECT DISTINCT
                dataset_item_id AS id,
                workspace_id
            FROM dataset_item_versions
            WHERE dataset_item_id IN :datasetItemRowIds OR id IN :datasetItemRowIds
            ORDER BY last_updated_at DESC
            LIMIT 1 BY dataset_item_id
            """;

    private static final String SELECT_EXECUTION_POLICIES_BY_DATASET_ITEM_IDS = """
            SELECT DISTINCT
                dataset_item_id AS id,
                dataset_version_id,
                execution_policy
            FROM dataset_item_versions
            WHERE (id IN :datasetItemIds OR dataset_item_id IN :datasetItemIds)
            AND dataset_version_id IN :datasetVersionIds
            AND workspace_id = :workspace_id
            """;

    private static final String SELECT_ITEMS_BY_DATASET_ITEM_IDS = """
            SELECT
                dataset_item_id AS id,
                dataset_id,
                data,
                description,
                source,
                trace_id,
                span_id,
                tags,
                evaluators,
                execution_policy,
                item_created_at as created_at,
                item_last_updated_at as last_updated_at,
                item_created_by as created_by,
                item_last_updated_by as last_updated_by
            FROM dataset_item_versions
            WHERE workspace_id = :workspace_id
            AND dataset_id = :datasetId
            AND dataset_version_id = :versionId
            AND dataset_item_id IN :datasetItemIds
            ORDER BY dataset_item_id DESC, last_updated_at DESC
            LIMIT 1 BY dataset_item_id
            """;

    private static final String SELECT_DATASET_ITEM_VERSIONS_WITH_EXPERIMENT_ITEMS_STATS = """
            WITH legacy_dataset_item_aliases AS (
                SELECT id, dataset_item_id
                FROM dataset_item_versions
                WHERE workspace_id = :workspace_id
                AND dataset_id = :datasetId
                AND id != dataset_item_id
                ORDER BY (workspace_id, dataset_id, dataset_version_id, id) DESC, last_updated_at DESC
                LIMIT 1 BY id
            ), experiment_aggregated_scope_ids AS (
                SELECT
                    id,
                    COALESCE(nullIf(dataset_version_id, ''), :versionId) AS resolved_dataset_version_id
                FROM experiment_aggregates FINAL
                WHERE workspace_id = :workspace_id
                AND dataset_id = :datasetId
                <if(experiment_ids)>AND id IN :experiment_ids<endif>
            ), experiments_resolved AS (
                SELECT
                    id,
                    COALESCE(nullIf(dataset_version_id, ''), :versionId) AS resolved_version_id
                FROM experiments
                WHERE workspace_id = :workspace_id
                AND dataset_id = :datasetId
                <if(experiment_ids)>AND id IN :experiment_ids<endif>
                AND id NOT IN (SELECT id FROM experiment_aggregated_scope_ids)
                ORDER BY (workspace_id, dataset_id, id) DESC, last_updated_at DESC
                LIMIT 1 BY id
            ), experiment_items_scope AS (
                SELECT
                    ei.id AS id,
                    ei.experiment_id AS experiment_id,
                    ei.dataset_item_id AS dataset_item_id,
                    ei.trace_id AS trace_id,
                    ei.workspace_id AS workspace_id,
                    e.resolved_version_id AS resolved_dataset_version_id,
                    if(notEmpty(lookup_div.dataset_item_id), lookup_div.dataset_item_id, ei.dataset_item_id) AS stable_dataset_item_id
                FROM experiment_items ei
                INNER JOIN experiments_resolved e ON e.id = ei.experiment_id
                LEFT JOIN legacy_dataset_item_aliases AS lookup_div ON lookup_div.id = ei.dataset_item_id
                WHERE ei.workspace_id = :workspace_id
                <if(experiment_ids)>AND ei.experiment_id IN :experiment_ids<endif>
                ORDER BY (ei.workspace_id, ei.experiment_id, ei.dataset_item_id, ei.trace_id, ei.id) DESC, ei.last_updated_at DESC
                LIMIT 1 BY ei.id
            ), experiment_items_trace_scope AS (
                SELECT DISTINCT ei.trace_id
                FROM experiment_items ei
                INNER JOIN experiments_resolved e ON e.id = ei.experiment_id
                WHERE ei.workspace_id = :workspace_id
                <if(experiment_ids)>AND ei.experiment_id IN :experiment_ids<endif>
            ), experiment_items_aggr_trace_scope AS (
                SELECT DISTINCT ei.trace_id
                FROM experiment_item_aggregates ei
                WHERE ei.workspace_id = :workspace_id
                AND experiment_id IN (SELECT id FROM experiment_aggregated_scope_ids)
                <if(experiment_ids)>AND ei.experiment_id IN :experiment_ids<endif>
            ), trace_data AS (
                SELECT
                    id,
                    duration
                FROM traces
                WHERE workspace_id = :workspace_id
                <if(has_target_projects)>AND project_id IN :target_project_ids<endif>
                AND id IN (SELECT DISTINCT trace_id FROM experiment_items_trace_scope)
                <if(traces_partitioned)>
                AND toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1))) IN (
                    SELECT toYYYYMMDD(toDate32(trace_id_at) - toIntervalDay(toDayOfWeek(trace_id_at, 1)))
                    FROM (
                        SELECT toDateTime64(UUIDv7ToDateTime(toUUIDOrZero(trace_id), 'UTC'), 0, 'UTC') AS trace_id_at
                        FROM experiment_items_trace_scope
                    )
                )
                <endif>
                ORDER BY (workspace_id, project_id, id) DESC, last_updated_at DESC
                LIMIT 1 BY id
            ), trace_ids AS (
                SELECT
                    id
                FROM traces
                WHERE workspace_id = :workspace_id
                <if(has_target_projects)>AND project_id IN :target_project_ids<endif>
                AND id IN (SELECT DISTINCT trace_id FROM experiment_items_trace_scope)
                <if(traces_partitioned)>
                AND toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1))) IN (
                    SELECT toYYYYMMDD(toDate32(trace_id_at) - toIntervalDay(toDayOfWeek(trace_id_at, 1)))
                    FROM (
                        SELECT toDateTime64(UUIDv7ToDateTime(toUUIDOrZero(trace_id), 'UTC'), 0, 'UTC') AS trace_id_at
                        FROM experiment_items_trace_scope
                    )
                )
                <endif>
            ), feedback_scores_deduped AS (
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
                    <if(has_target_projects)>
                    AND project_id IN :target_project_ids
                    <endif>
                    AND entity_id IN (SELECT trace_id FROM experiment_items_trace_scope)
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
                    AND entity_id IN (SELECT trace_id FROM experiment_items_trace_scope)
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
                FROM feedback_scores_deduped fsf
                INNER JOIN trace_ids td ON td.id = fsf.entity_id
                GROUP BY workspace_id, project_id, entity_id, name
            )<if(feedback_scores_empty_filters)>,
            fsc AS (
                SELECT entity_id, COUNT(entity_id) AS feedback_scores_count
                FROM (
                    SELECT *
                    FROM feedback_scores_final
                 )
                 GROUP BY entity_id
                 HAVING <feedback_scores_empty_filters>
            )
            <endif>,
             experiment_items_filtered AS (
                SELECT
                    ei.id,
                    ei.experiment_id,
                    ei.dataset_item_id,
                    ei.trace_id
                FROM experiment_items_scope ei
                INNER JOIN (
                    SELECT div_dedup.dataset_item_id, div_dedup.id AS row_id, div_dedup.dataset_version_id
                    FROM (
                        SELECT *
                        FROM dataset_item_versions div
                        WHERE div.workspace_id = :workspace_id
                        AND div.dataset_id = :datasetId
                        AND div.dataset_version_id IN (SELECT resolved_version_id FROM experiments_resolved)
                        ORDER BY (div.workspace_id, div.dataset_id, div.dataset_version_id, div.id) DESC, div.last_updated_at DESC
                        LIMIT 1 BY div.id
                    ) div_dedup
                ) dibv ON dibv.dataset_item_id = ei.stable_dataset_item_id
                WHERE ei.workspace_id = :workspace_id
                <if(experiment_item_filters)>
                AND ei.trace_id IN (
                    SELECT
                        id
                    FROM (
                        SELECT
                            id,
                            duration,
                            input,
                            output,
                            metadata
                        FROM traces
                        WHERE workspace_id = :workspace_id
                        <if(has_target_projects)>AND project_id IN :target_project_ids<endif>
                        AND id IN (SELECT DISTINCT trace_id FROM experiment_items_trace_scope)
                        <if(traces_partitioned)>
                        AND toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1))) IN (
                            SELECT toYYYYMMDD(toDate32(trace_id_at) - toIntervalDay(toDayOfWeek(trace_id_at, 1)))
                            FROM (
                                SELECT toDateTime64(UUIDv7ToDateTime(toUUIDOrZero(trace_id), 'UTC'), 0, 'UTC') AS trace_id_at
                                FROM experiment_items_trace_scope
                            )
                        )
                        <endif>
                        ORDER BY (workspace_id, project_id, id) DESC, last_updated_at DESC
                        LIMIT 1 BY id
                    )
                    WHERE <experiment_item_filters>
                )
                <endif>
                <if(feedback_scores_empty_filters)>
                AND ei.trace_id IN (
                    SELECT t.id
                    FROM trace_ids t
                    LEFT JOIN fsc ON fsc.entity_id = t.id
                    WHERE fsc.feedback_scores_count = 0
                )
                <endif>
                <if(feedback_scores_filters)>
                AND ei.trace_id IN (
                    SELECT entity_id
                    FROM feedback_scores_final
                    GROUP BY entity_id, name
                    HAVING <feedback_scores_filters>
                )
                <endif>
                <if(dataset_item_filters)>
                AND ei.dataset_item_id IN (
                    SELECT arrayJoin([id, row_id])
                    FROM (
                        SELECT
                            div_dedup.dataset_item_id AS id,
                            div_dedup.id AS row_id,
                            div_dedup.data AS data,
                            div_dedup.source AS source,
                            div_dedup.trace_id AS trace_id,
                            div_dedup.span_id AS span_id,
                            div_dedup.tags AS tags,
                            div_dedup.item_created_at AS created_at,
                            div_dedup.item_last_updated_at AS last_updated_at,
                            div_dedup.item_created_by AS created_by,
                            div_dedup.item_last_updated_by AS last_updated_by,
                            div_dedup.dataset_version_id AS dataset_version_id
                        FROM (
                            SELECT *
                            FROM dataset_item_versions
                            WHERE workspace_id = :workspace_id
                            AND dataset_id = :datasetId
                            AND dataset_version_id IN (SELECT resolved_version_id FROM experiments_resolved)
                            ORDER BY (workspace_id, dataset_id, dataset_version_id, id) DESC, last_updated_at DESC
                            LIMIT 1 BY id
                        ) AS div_dedup
                    ) AS versioned
                    WHERE <dataset_item_filters>
                )
                <endif>
            ), item_agg AS (
                SELECT
                    eia.id,
                    eia.experiment_id,
                    eia.dataset_item_id,
                    eia.trace_id,
                    toFloat64(eia.duration) AS duration,
                    eia.total_estimated_cost,
                    eia.usage,
                    eia.feedback_scores
                FROM experiment_item_aggregates AS eia FINAL
                WHERE eia.workspace_id = :workspace_id
                AND eia.experiment_id IN (SELECT id FROM experiment_aggregated_scope_ids)
                <if(experiment_item_filters)> AND <experiment_item_filters> <endif>
                <if(feedback_scores_filters_agg)> AND <feedback_scores_filters_agg> <endif>
                <if(feedback_scores_empty_filters_agg)> AND <feedback_scores_empty_filters_agg> <endif>
                <if(dataset_item_filters)>
                AND eia.dataset_item_id IN (
                    SELECT arrayJoin([id, row_id])
                    FROM (
                        SELECT
                            div_dedup.dataset_item_id AS id,
                            div_dedup.id AS row_id,
                            div_dedup.data AS data,
                            div_dedup.source AS source,
                            div_dedup.trace_id AS trace_id,
                            div_dedup.span_id AS span_id,
                            div_dedup.tags AS tags,
                            div_dedup.item_created_at AS created_at,
                            div_dedup.item_last_updated_at AS last_updated_at,
                            div_dedup.item_created_by AS created_by,
                            div_dedup.item_last_updated_by AS last_updated_by
                        FROM (
                            SELECT *
                            FROM dataset_item_versions
                            WHERE workspace_id = :workspace_id
                            AND dataset_id = :datasetId
                            AND dataset_version_id IN (SELECT resolved_dataset_version_id FROM experiment_aggregated_scope_ids)
                            ORDER BY (workspace_id, dataset_id, dataset_version_id, id) DESC, last_updated_at DESC
                            LIMIT 1 BY id
                        ) AS div_dedup
                    ) AS versioned
                    WHERE <dataset_item_filters>
                )
                <endif>
            ), traces_with_cost_and_duration AS (
                SELECT DISTINCT
                    eif.trace_id as trace_id,
                    t.duration as duration,
                    s.total_estimated_cost as total_estimated_cost,
                    s.usage as usage
                FROM experiment_items_filtered eif
                INNER JOIN trace_data t ON t.id = eif.trace_id
                LEFT JOIN (
                    SELECT
                        trace_id,
                        sum(total_estimated_cost) as total_estimated_cost,
                        sumMap(usage) as usage
                    FROM spans FINAL
                    WHERE workspace_id = :workspace_id
                    <if(has_target_projects)>AND project_id IN :target_project_ids<endif>
                    AND trace_id IN (SELECT trace_id FROM experiment_items_trace_scope)
                    <if(span_weeks_bound)>AND toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1))) IN (SELECT id_week FROM span_weeks WHERE workspace_id = :workspace_id <if(has_target_projects)>AND project_id IN :target_project_ids<endif> AND trace_id IN (SELECT trace_id FROM experiment_items_trace_scope))<endif>
                    GROUP BY workspace_id, project_id, trace_id
                ) AS s ON eif.trace_id = s.trace_id
            ), feedback_scores_raw_agg AS (
                SELECT
                    entity_id,
                    mapFromArrays(
                        groupArray(name),
                        groupArray(value)
                    ) AS feedback_scores
                FROM feedback_scores_final
                GROUP BY entity_id
            ), feedback_scores_percentiles AS (
                SELECT
                    name,
                    quantiles(0.5, 0.9, 0.99)(toFloat64(value)) AS percentiles
                FROM (
                    <if(has_aggregated)>
                    SELECT
                        name,
                        toDecimal64(value, 9) AS value
                    FROM item_agg
                    ARRAY JOIN mapKeys(feedback_scores) AS name, mapValues(feedback_scores) AS value
                    WHERE notEmpty(feedback_scores)
                    <endif>
                    <if(has_aggregated)><if(has_raw)>UNION ALL<endif><endif>
                    <if(has_raw)>
                    SELECT name, value
                    FROM feedback_scores_final
                    WHERE entity_id IN (SELECT trace_id FROM experiment_items_filtered)
                    <endif>
                )
                GROUP BY name
            )
            SELECT
                count(DISTINCT ei.id) as experiment_items_count,
                count(DISTINCT ei.trace_id) as trace_count,
                mapFromArrays(
                    ['p50', 'p90', 'p99'],
                    arrayMap(
                      v -> toDecimal64(
                             greatest(
                               least(if(isFinite(v), v, 0), 999999999.999999999),
                               -999999999.999999999
                             ),
                             9
                           ),
                      quantiles(0.5, 0.9, 0.99)(ei.duration)
                    )
                ) AS duration,
                avgMap(ei.feedback_scores) AS feedback_scores,
                (SELECT mapFromArrays(
                    groupArray(name),
                    groupArray(mapFromArrays(
                        ['p50', 'p90', 'p99'],
                        arrayMap(v -> toDecimal64(if(isFinite(v), v, 0), 9), percentiles)
                    ))
                ) FROM feedback_scores_percentiles) AS feedback_scores_percentiles,
                avgIf(ei.total_estimated_cost, ei.total_estimated_cost > 0) AS total_estimated_cost_,
                toDecimal128(if(isNaN(total_estimated_cost_), 0, total_estimated_cost_), 12) AS total_estimated_cost_avg,
                sumIf(ei.total_estimated_cost, ei.total_estimated_cost > 0) AS total_estimated_cost_sum_,
                toDecimal128(total_estimated_cost_sum_, 12) AS total_estimated_cost_sum,
                mapFromArrays(
                    ['p50', 'p90', 'p99'],
                    arrayMap(
                      v -> toDecimal128(
                             greatest(
                               least(if(isFinite(toFloat64(v)), toFloat64(v), 0), 999999999.999999999),
                               -999999999.999999999
                             ),
                             12
                           ),
                      quantilesIf(0.5, 0.9, 0.99)(ei.total_estimated_cost, ei.total_estimated_cost > 0)
                    )
                ) AS total_estimated_cost_percentiles,
                avgMap(ei.usage) AS usage,
                mapFromArrays(
                    ['p50', 'p90', 'p99'],
                    arrayMap(
                      v -> toInt64(greatest(least(if(isFinite(v), v, 0), 999999999.999999999), -999999999.999999999)),
                      quantilesIf(0.5, 0.9, 0.99)(
                          toFloat64(ei.usage['total_tokens']),
                          ei.usage['total_tokens'] IS NOT NULL AND ei.usage['total_tokens'] > 0
                      )
                    )
                ) AS usage_total_tokens_percentiles
            FROM (
                <if(has_aggregated)>
                SELECT
                    ia.id AS id,
                    ia.trace_id AS trace_id,
                    ia.duration AS duration,
                    ia.total_estimated_cost AS total_estimated_cost,
                    ia.usage AS usage,
                    ia.feedback_scores AS feedback_scores
                FROM item_agg ia
                <endif>
                <if(has_aggregated)><if(has_raw)>UNION ALL<endif><endif>
                <if(has_raw)>
                SELECT
                    eif.id AS id,
                    eif.trace_id AS trace_id,
                    tc.duration AS duration,
                    tc.total_estimated_cost AS total_estimated_cost,
                    tc.usage AS usage,
                    fr.feedback_scores AS feedback_scores
                FROM experiment_items_filtered eif
                LEFT JOIN traces_with_cost_and_duration tc ON tc.trace_id = eif.trace_id
                LEFT JOIN feedback_scores_raw_agg fr ON fr.entity_id = eif.trace_id
                <endif>
            ) ei
            SETTINGS log_comment = '<log_comment>'
            ;
            """;

    // Migration queries
    private static final String DELETE_ITEMS_FROM_VERSION_MIGRATION = """
            DELETE FROM dataset_item_versions
            WHERE workspace_id = :workspaceId
              AND dataset_id = :datasetId
              AND dataset_version_id = :versionId
            """;

    private static final String COPY_ITEMS_FROM_LEGACY = """
            INSERT INTO dataset_item_versions (
                id, dataset_item_id, dataset_id, dataset_version_id,
                data, metadata, source, trace_id, span_id, tags,
                item_created_at, item_last_updated_at,
                item_created_by, item_last_updated_by,
                created_at, last_updated_at, created_by, last_updated_by,
                workspace_id
            )
            SELECT
                id,
                id as dataset_item_id,
                dataset_id,
                :versionId as dataset_version_id,
                data, metadata, source, trace_id, span_id, tags,
                created_at as item_created_at,
                last_updated_at as item_last_updated_at,
                created_by as item_created_by,
                last_updated_by as item_last_updated_by,
                created_at,
                last_updated_at,
                created_by,
                last_updated_by,
                workspace_id
            FROM dataset_items
            WHERE workspace_id = :workspaceId
              AND dataset_id = :datasetId
            """;

    private static final String COUNT_ITEMS_IN_VERSION = """
            SELECT count(DISTINCT dataset_item_id) as count
            FROM dataset_item_versions
            WHERE workspace_id = :workspaceId
              AND dataset_id = :datasetId
              AND dataset_version_id = :versionId
            """;

    /**
     * Query to count items for multiple versions in a single statement.
     * Uses (workspace_id, dataset_id, dataset_version_id) tuples to optimize the query
     * according to the table's ordering key: (workspace_id, dataset_id, dataset_version_id, id).
     * This allows ClickHouse to efficiently skip irrelevant data partitions.
     */
    private static final String COUNT_ITEMS_IN_VERSIONS_BATCH = """
            SELECT
                dataset_version_id,
                count(DISTINCT dataset_item_id) as count
            FROM dataset_item_versions
            WHERE (workspace_id, dataset_id, dataset_version_id) IN (<version_tuples>)
            GROUP BY dataset_version_id
            """;

    private final @NonNull TransactionTemplateAsync asyncTemplate;
    private final @NonNull FilterQueryBuilder filterQueryBuilder;
    private final @NonNull SortingQueryBuilder sortingQueryBuilder;
    private final @NonNull SortingFactoryDatasets sortingFactory;
    private final @NonNull OpikConfiguration config;
    private final @NonNull JsonEachRowBulkInsert jsonBulkInsert;
    private final @NonNull ExperimentAggregatesDAO experimentAggregatesDAO;
    /**
     * v2 ClickHouse client used for {@code INSERT ... SELECT} on {@code dataset_item_versions},
     * which reports authoritative {@code written_rows} on the response. The r2dbc driver reads
     * from the interim progress event and is unreliable for this query shape; see
     * {@code ClickHouse/clickhouse-java#2860}.
     */
    private final @NonNull Client clickHouseClient;
    private final @NonNull ZeroRowsRetryPolicy zeroRowsRetryPolicy;

    @Override
    @WithSpan
    public Flux<DatasetItemIdAndHash> getItemIdsAndHashes(@NonNull UUID datasetId, @NonNull UUID versionId) {
        log.debug("Getting item IDs and hashes for dataset '{}', version '{}'", datasetId, versionId);

        return asyncTemplate.stream(connection -> {
            var statement = connection.createStatement(SELECT_ITEM_IDS_AND_HASHES)
                    .bind("datasetId", datasetId)
                    .bind("versionId", versionId);

            Segment segment = startSegment(DATASET_ITEM_VERSIONS, CLICKHOUSE, "get_version_item_ids_and_hashes");

            return makeFluxContextAware(bindWorkspaceIdToFlux(statement))
                    .doFinally(signalType -> endSegment(segment))
                    .flatMap(result -> result.map((row, metadata) -> {
                        var datasetItemId = UUID.fromString(row.get("dataset_item_id", String.class));
                        var hash = row.get("data_hash", Long.class);
                        Set<String> tags = Optional.ofNullable(row.get("tags", String[].class))
                                .map(arr -> new HashSet<>(Arrays.asList(arr)))
                                .orElseGet(HashSet::new);
                        var evaluatorsHash = row.get("evaluators_hash", Long.class);
                        var executionPolicyHash = row.get("execution_policy_hash", Long.class);
                        var descriptionHash = row.get("description_hash", Long.class);
                        log.debug("Retrieved versioned item: dataset_item_id='{}', hash='{}', tags='{}'",
                                datasetItemId, hash, tags);
                        return DatasetItemIdAndHash.builder()
                                .itemId(datasetItemId)
                                .dataHash(hash)
                                .tags(tags)
                                .evaluatorsHash(evaluatorsHash)
                                .executionPolicyHash(executionPolicyHash)
                                .descriptionHash(descriptionHash)
                                .build();
                    }))
                    .collectList()
                    .doOnSuccess(items -> log.info("Retrieved '{}' item IDs and hashes for version '{}'", items.size(),
                            versionId))
                    .flatMapMany(Flux::fromIterable);
        });
    }

    @Override
    @WithSpan
    public Flux<DatasetItemRowId> findExistingRowIds(@NonNull UUID datasetId, @NonNull UUID versionId,
            Set<UUID> itemIds) {
        if (CollectionUtils.isEmpty(itemIds)) {
            return Flux.empty();
        }

        return asyncTemplate.stream(connection -> {
            var statement = connection.createStatement(FIND_EXISTING_ROW_IDS)
                    .bind("dataset_id", datasetId)
                    .bind("version_id", versionId)
                    .bind("item_ids", itemIds.stream().map(UUID::toString).toArray(String[]::new));

            Segment segment = startSegment(DATASET_ITEM_VERSIONS, CLICKHOUSE, "find_existing_row_ids");

            return makeFluxContextAware(bindWorkspaceIdToFlux(statement))
                    .doFinally(signalType -> endSegment(segment))
                    .flatMap(result -> result.map((row, metadata) -> DatasetItemRowId.builder()
                            .datasetItemId(UUID.fromString(row.get("dataset_item_id", String.class)))
                            .rowId(UUID.fromString(row.get("id", String.class)))
                            .build()));
        });
    }

    @WithSpan
    public Flux<DatasetItem> getItems(@NonNull UUID datasetId, @NonNull UUID versionId, int limit,
            UUID lastRetrievedId) {
        return getItems(datasetId, versionId, limit, lastRetrievedId, emptyList());
    }

    @Override
    @WithSpan
    public Flux<DatasetItem> getItems(@NonNull UUID datasetId, @NonNull UUID versionId, int limit,
            UUID lastRetrievedId, @NonNull List<DatasetItemFilter> filters) {

        ST template = TemplateUtils.newST(SELECT_DATASET_ITEM_VERSIONS);
        if (lastRetrievedId != null) {
            template.add("lastRetrievedId", true);
        }

        addDatasetItemFiltersToTemplate(template, filters);

        String query = template.render();

        return asyncTemplate.stream(connection -> {
            var statement = connection.createStatement(query)
                    .bind("datasetId", datasetId.toString())
                    .bind("versionId", versionId.toString())
                    .bind("limit", limit);

            if (lastRetrievedId != null) {
                statement.bind("lastRetrievedId", lastRetrievedId.toString());
            } else {
                statement.bind("offset", 0);
            }

            bindDatasetItemFilters(statement, filters);

            Segment segment = startSegment(DATASET_ITEM_VERSIONS, CLICKHOUSE, "stream_version_items");

            return makeFluxContextAware(bindWorkspaceIdToFlux(statement))
                    .doFinally(signalType -> endSegment(segment))
                    .flatMap(DatasetItemResultMapper::mapItem);
        });
    }

    /**
     * Helper method to add common filter conditions to a StringTemplate.
     * This encapsulates the repeated pattern of adding filters and search criteria to templates.
     *
     * @param template The StringTemplate to add filters to
     * @param criteria The search criteria containing filters and search terms
     */
    private void addFiltersToTemplate(@NonNull ST template, @NonNull DatasetItemSearchCriteria criteria) {
        DatasetItemSearchCriteriaMapper.applyToTemplate(template, criteria, FILTER_STRATEGY_PARAMS);
    }

    /**
     * Adds dataset item filters to the StringTemplate if filters are present.
     *
     * @param template the StringTemplate to add filters to
     * @param filters the list of filters to apply, may be null or empty
     */
    private void addDatasetItemFiltersToTemplate(ST template, List<? extends Filter> filters) {
        if (CollectionUtils.isNotEmpty(filters)) {
            FilterQueryBuilder.toAnalyticsDbFilters(filters, FilterStrategy.DATASET_ITEM)
                    .ifPresent(datasetItemFilters -> template.add("dataset_item_filters",
                            datasetItemFilters));
        }
    }

    /**
     * Binds dataset item filter parameters to the R2DBC statement.
     *
     * @param statement the R2DBC statement to bind parameters to
     * @param filters the list of filters to bind, may be null or empty
     */
    private void bindDatasetItemFilters(Statement statement, List<? extends Filter> filters) {
        if (CollectionUtils.isNotEmpty(filters)) {
            FilterQueryBuilder.bind(statement, filters, FilterStrategy.DATASET_ITEM);
        }
    }

    /**
     * Helper method to bind search terms and filters to a statement.
     * This encapsulates the repeated pattern of binding search and filter parameters.
     *
     * @param statement The R2DBC statement to bind parameters to
     * @param criteria The search criteria containing search terms and filters
     * @return The statement with all parameters bound
     */
    private Statement bindSearchAndFilters(@NonNull Statement statement, @NonNull DatasetItemSearchCriteria criteria) {
        return DatasetItemSearchCriteriaMapper.bindSearchCriteria(statement, criteria, BIND_STRATEGIES,
                filterQueryBuilder);
    }

    @Override
    @WithSpan
    public Mono<DatasetItemPage> getItems(@NonNull DatasetItemSearchCriteria criteria, int page, int size,
            @NonNull UUID versionId) {
        return Mono.zip(
                getCount(criteria, versionId),
                getColumns(criteria.datasetId(), versionId.toString())).flatMap(tuple -> {
                    Long total = tuple.getT1();
                    Set<Column> columns = tuple.getT2();

                    return asyncTemplate.nonTransaction(connection -> {
                        // Build template with filters and truncation
                        ST template = TemplateUtils.newST(SELECT_DATASET_ITEM_VERSIONS);
                        template = ImageUtils.addTruncateToTemplate(template, criteria.truncate());
                        template.add("truncationSize", config.getResponseFormatting().getTruncationSize());
                        addDatasetItemFiltersToTemplate(template, criteria.filters());

                        var statement = connection.createStatement(template.render())
                                .bind("datasetId", criteria.datasetId().toString())
                                .bind("versionId", versionId.toString())
                                .bind("limit", size)
                                .bind("offset", (page - 1) * size);

                        // Bind filter parameters
                        bindDatasetItemFilters(statement, criteria.filters());

                        Segment segment = startSegment(DATASET_ITEM_VERSIONS, CLICKHOUSE,
                                "select_dataset_item_versions");

                        return makeFluxContextAware(bindWorkspaceIdToFlux(statement))
                                .doFinally(signalType -> endSegment(segment))
                                .flatMap(DatasetItemResultMapper::mapItem)
                                .collectList()
                                .onErrorResume(e -> ErrorUtils.handleMalformedJsonPath(e, List.of()))
                                .map(items -> new DatasetItemPage(items, page, items.size(), total, columns,
                                        sortingFactory.getSortableFields()));
                    });
                });
    }

    @Override
    public Mono<PairItemsPage> getTestSuitePairItems(VerifiedTestSuitePair verified, PairItemsCriteria criteria) {
        var table = criteria.table();
        String versionId = verified.versionId().toString();
        return Mono.deferContextual(ctx -> {
            String workspaceId = ctx.get(RequestContext.WORKSPACE_ID);
            var targetProjects = getTargetProjectIdsCached(workspaceId,
                    targetProjectsScopeKey(table.datasetId(), table.experimentIds()),
                    table.datasetId(), table.experimentIds()).defaultIfEmpty(List.of());
            return targetProjects.flatMap(projectIds -> asyncTemplate.nonTransaction(connection -> {
                var template = getSTWithLogComment(SELECT_DATASET_ITEM_VERSIONS_WITH_EXPERIMENT_ITEMS,
                        "get_test_suite_pair_items", workspaceId, "", "dataset_id=%s".formatted(table.datasetId()));
                template.add("pair", true);
                template.add("new_failures_only", criteria.view() == PairItemsView.NEW_FAILURES);
                template.add("has_raw", true);
                template.add("has_aggregated", true);
                template.add("experiment_ids", true);
                addTracesPartitionedFlag(template);
                addSpanWeeksBound(template);
                addFiltersToTemplate(template, table);
                ImageUtils.addTruncateToTemplate(template, table.truncate());
                template.add("truncationSize", config.getResponseFormatting().getTruncationSize());

                var sortingFields = table.sortingFields();
                if (CollectionUtils.isNotEmpty(sortingFields)) {
                    var fieldMapping = filterQueryBuilder.buildDatasetItemFieldMapping(sortingFields);
                    var sorting = sortingQueryBuilder.toOrderBySql(sortingFields, fieldMapping);
                    if (sorting != null) {
                        template.add("sorting", sorting);
                    }
                }
                if (!projectIds.isEmpty()) {
                    template.add("has_target_projects", true);
                }

                var statement = connection.createStatement(template.render())
                        .bind("workspace_id", workspaceId)
                        .bind("datasetId", table.datasetId())
                        .bind("versionId", versionId)
                        .bind("experiment_ids", table.experimentIds().toArray(UUID[]::new))
                        .bind("baseline_id", verified.pair().baselineId())
                        .bind("candidate_id", verified.pair().candidateId())
                        .bind("limit", criteria.size())
                        .bind("offset", (criteria.page() - 1L) * criteria.size());
                if (!projectIds.isEmpty()) {
                    statement.bind("target_project_ids", projectIds.toArray(UUID[]::new));
                }
                if (sortingFields != null && sortingQueryBuilder.hasDynamicKeys(sortingFields)) {
                    statement = sortingQueryBuilder.bindDynamicKeys(statement, sortingFields);
                }
                statement = bindSearchAndFilters(statement, table);

                return makeFluxContextAware(bindWorkspaceIdToFlux(statement))
                        .concatMap(result -> result.map((row, metadata) -> {
                            var counts = PairCounts.builder()
                                    .newFailures(row.get("new_failures", Long.class))
                                    .comparable(row.get("comparable_count", Long.class))
                                    .excluded(row.get("excluded_count", Long.class))
                                    .build();
                            Long position = row.get("page_position", Long.class);
                            var item = position == null || position == 0
                                    ? null
                                    : DatasetItemResultMapper.buildItemFromRow(row, metadata, true);
                            return new PairItemRow(item, counts, row.get("page_total", Long.class));
                        }))
                        .collectList();
            })).zipWith(getColumns(table.datasetId(), versionId)).map(result -> {
                var rows = result.getT1();
                var content = new ArrayList<DatasetItem>(rows.size());
                for (var row : rows) {
                    if (row.item() != null) {
                        content.add(row.item());
                    }
                }
                if (rows.isEmpty()) {
                    throw new InternalServerErrorException("Missing test suite comparison totals");
                }
                var countsRow = rows.getFirst();
                long offset = (criteria.page() - 1L) * criteria.size();
                long expectedSize = Math.clamp(countsRow.total() - offset, 0, (long) criteria.size());
                if (content.size() != expectedSize) {
                    throw new InternalServerErrorException(
                            "Could not load all items for the test suite comparison page");
                }
                var items = DatasetItemPage.builder()
                        .content(content)
                        .page(criteria.page())
                        .size(content.size())
                        .total(countsRow.total())
                        .columns(result.getT2())
                        .sortableBy(sortingFactory.getSortableFields())
                        .build();
                return PairItemsPage.builder().items(items).counts(countsRow.counts()).build();
            });
        });
    }

    private record PairItemRow(DatasetItem item, PairCounts counts, long total) {
    }

    @Override
    public Mono<DatasetItemPage> getItemsWithExperimentItems(@NonNull DatasetItemSearchCriteria criteria, int page,
            int size, @NonNull String versionId) {
        log.info(
                "Getting versioned dataset items with experiment items for dataset '{}', version '{}', experiments '{}'",
                criteria.datasetId(), versionId, criteria.experimentIds());

        return Mono.deferContextual(ctx -> {
            String workspaceId = ctx.get(RequestContext.WORKSPACE_ID);

            var aggregationCriteria = AggregationBranchCountsCriteria.builder()
                    .datasetId(criteria.datasetId())
                    .experimentIds(criteria.experimentIds())
                    .build();

            // Run pre-queries in parallel: target project IDs and aggregated experiment IDs
            var targetProjectIdsMono = getTargetProjectIdsCached(workspaceId,
                    targetProjectsScopeKey(criteria.datasetId(), criteria.experimentIds()),
                    criteria.datasetId(), criteria.experimentIds())
                    .defaultIfEmpty(List.of());
            var branchCountsMono = getAggregationBranchCounts(aggregationCriteria);

            return Mono.zip(targetProjectIdsMono, branchCountsMono)
                    .flatMap(preQueryResults -> {
                        var targetProjectIds = preQueryResults.getT1();
                        var counts = preQueryResults.getT2();

                        boolean hasAggregated = counts.hasAggregated();
                        boolean hasRaw = counts.hasRaw();

                        return asyncTemplate.nonTransaction(connection -> {
                            // Build the query using StringTemplate
                            ST template = getSTWithLogComment(
                                    SELECT_DATASET_ITEM_VERSIONS_WITH_EXPERIMENT_ITEMS,
                                    "get_dataset_item_versions_with_experiment_items", workspaceId, "",
                                    "dataset_id=%s, version_id=%s, experiment_ids=%s, page=%s, size=%s".formatted(
                                            criteria.datasetId(), versionId,
                                            CollectionUtils.size(criteria.experimentIds()), page, size));
                            addTracesPartitionedFlag(template);
                            addSpanWeeksBound(template);

                            template = ImageUtils.addTruncateToTemplate(template, criteria.truncate());
                            template.add("truncationSize",
                                    config.getResponseFormatting().getTruncationSize());

                            // Add experiment IDs to template
                            if (CollectionUtils.isNotEmpty(criteria.experimentIds())) {
                                template.add("experiment_ids", criteria.experimentIds());
                            }

                            // Add branch flags to conditionally include/exclude UNION ALL branches
                            template.add("has_aggregated", hasAggregated);
                            template.add("has_raw", hasRaw);

                            boolean pushTopLimit = applyPushTopLimit(template, criteria, hasAggregated,
                                    hasRaw);

                            // Default-sorted page with nothing evaluated on the large payloads: input/output/metadata
                            // are joined once per page instead of being carried through every aggregation state.
                            if (pushTopLimit
                                    && CollectionUtils.isEmpty(criteria.sortingFields())
                                    && CollectionUtils.isEmpty(criteria.filters())) {
                                template.add(hasAggregated ? "late_materialize" : "late_materialize_raw", true);
                            }

                            // Add filters and search criteria using helper method
                            addFiltersToTemplate(template, criteria);

                            // Add sorting if present
                            var fieldMapping = criteria.sortingFields() != null
                                    ? filterQueryBuilder
                                            .buildDatasetItemFieldMapping(criteria.sortingFields())
                                    : null;

                            var hasDynamicKeys = criteria.sortingFields() != null
                                    && sortingQueryBuilder.hasDynamicKeys(criteria.sortingFields());

                            if (criteria.sortingFields() != null && !criteria.sortingFields().isEmpty()) {
                                String sortingQuery = sortingQueryBuilder.toOrderBySql(
                                        criteria.sortingFields(), fieldMapping);
                                if (sortingQuery != null) {
                                    template.add("sorting", sortingQuery);
                                }
                            }

                            // Add target project IDs flag to template (from separate query to reduce traces table scans)
                            if (CollectionUtils.isNotEmpty(targetProjectIds)) {
                                template.add("has_target_projects", true);
                            }

                            String query = template.render();

                            var statement = connection.createStatement(query)
                                    .bind("workspace_id", workspaceId)
                                    .bind("datasetId", criteria.datasetId())
                                    .bind("versionId", versionId)
                                    .bind("limit", size);

                            if (pushTopLimit) {
                                statement.bind("top_limit", size);
                                statement.bind("top_offset", (page - 1) * size);
                            } else {
                                statement.bind("offset", (page - 1) * size);
                            }

                            // Bind target project IDs (from separate query to reduce traces table scans)
                            if (CollectionUtils.isNotEmpty(targetProjectIds)) {
                                statement.bind("target_project_ids",
                                        targetProjectIds.toArray(UUID[]::new));
                            }

                            // Bind experiment IDs as array
                            if (CollectionUtils.isNotEmpty(criteria.experimentIds())) {
                                statement.bind("experiment_ids",
                                        criteria.experimentIds().toArray(UUID[]::new));
                            }

                            // Bind dynamic sorting keys if present.
                            // Pass without fieldMapping so ALL dynamic keys are bound,
                            // including those used in the top_sorting SELECT expression.
                            if (hasDynamicKeys) {
                                statement = sortingQueryBuilder.bindDynamicKeys(statement,
                                        criteria.sortingFields());
                            }

                            // Bind search and filter parameters using helper method
                            statement = bindSearchAndFilters(statement, criteria);

                            Segment segment = startSegment(DATASET_ITEM_VERSIONS, CLICKHOUSE,
                                    "select_dataset_item_versions_with_experiment_items");

                            return makeFluxContextAware(bindWorkspaceIdToFlux(statement))
                                    .doFinally(signalType -> endSegment(segment))
                                    .flatMap(DatasetItemResultMapper::mapItem)
                                    .collectList()
                                    .onErrorResume(e -> ErrorUtils.handleMalformedJsonPath(e, List.of()))
                                    .zipWith(getCountWithExperimentFilters(criteria, versionId,
                                            targetProjectIds, hasAggregated, hasRaw))
                                    .zipWith(getColumns(criteria.datasetId(), versionId))

                                    .map(tuple -> {
                                        var itemsAndCount = tuple.getT1();
                                        List<DatasetItem> items = itemsAndCount.getT1();
                                        Long count = itemsAndCount.getT2();
                                        Set<Column> columns = tuple.getT2();

                                        return new DatasetItemPage(items, page, items.size(), count,
                                                columns, sortingFactory.getSortableFields());
                                    });
                        });
                    });
        });
    }

    @Override
    @WithSpan
    public Flux<ExperimentItem> streamExperimentItems(@NonNull DatasetExperimentItemStreamCriteria criteria) {
        log.debug("Streaming experiment items for dataset '{}', experiments '{}', limit '{}', cursor '{}'/'{}'",
                criteria.datasetId(), criteria.experimentIds().size(), criteria.limit(),
                criteria.lastRetrievedExperimentId(), criteria.lastRetrievedId());

        return Mono.deferContextual(ctx -> {
            String workspaceId = ctx.get(RequestContext.WORKSPACE_ID);

            var targetProjectIdsMono = getTargetProjectIdsCached(workspaceId,
                    targetProjectsScopeKey(criteria.datasetId(), criteria.experimentIds()),
                    criteria.datasetId(), criteria.experimentIds())
                    .defaultIfEmpty(List.of());
            var branchCountsMono = getAggregationBranchCounts(AggregationBranchCountsCriteria.builder()
                    .datasetId(criteria.datasetId())
                    .experimentIds(criteria.experimentIds())
                    .build());

            return Mono.zip(targetProjectIdsMono, branchCountsMono, resolveStreamCursor(criteria, workspaceId))
                    .map(preQueryResults -> new StreamPreQueryResults(workspaceId, preQueryResults.getT1(),
                            preQueryResults.getT2(), preQueryResults.getT3()));
        }).flatMapMany(preQueryResults -> streamExperimentItems(criteria, preQueryResults));
    }

    private record StreamPreQueryResults(String workspaceId, List<UUID> targetProjectIds,
            AggregatedExperimentCounts counts, Optional<StreamCursor> cursor) {
    }

    /** Sort-key position of the cursor row: its experiment and its stored {@code dataset_item_id}. */
    private record StreamCursor(String experimentId, String datasetItemId) {
    }

    private Mono<Optional<StreamCursor>> resolveStreamCursor(DatasetExperimentItemStreamCriteria criteria,
            String workspaceId) {
        if (criteria.lastRetrievedId() == null || criteria.experimentIds().isEmpty()) {
            return Mono.just(Optional.empty());
        }

        return asyncTemplate.nonTransaction(connection -> {
            var template = getSTWithLogComment(RESOLVE_EXPERIMENT_ITEM_STREAM_CURSOR,
                    "resolve_experiment_item_stream_cursor", workspaceId, "", criteria.datasetId());
            var statement = connection.createStatement(template.render())
                    .bind("workspace_id", workspaceId)
                    .bind("datasetId", criteria.datasetId())
                    .bind("experiment_ids", criteria.experimentIds().toArray(UUID[]::new))
                    .bind("id", criteria.lastRetrievedId().toString());

            return Flux.from(statement.execute())
                    .flatMap(result -> result.map((row, rowMetadata) -> new StreamCursor(
                            row.get("experiment_id", String.class), row.get("dataset_item_id", String.class))))
                    .next()
                    .map(Optional::of)
                    .defaultIfEmpty(Optional.empty());
        });
    }

    private Flux<ExperimentItem> streamExperimentItems(DatasetExperimentItemStreamCriteria criteria,
            StreamPreQueryResults preQueryResults) {
        var counts = preQueryResults.counts();
        if (!counts.hasAggregated() && !counts.hasRaw()) {
            return Flux.empty();
        }

        var cursor = preQueryResults.cursor();
        boolean cursorNotFound = criteria.lastRetrievedId() != null && cursor.isEmpty();
        // Without the row, the hint is the only position left: resume from the start of its experiment
        boolean resumeFromHint = cursorNotFound && criteria.lastRetrievedExperimentId() != null;
        if (resumeFromHint) {
            log.warn("Experiment item stream cursor '{}' not found, resuming from the start of experiment '{}'",
                    criteria.lastRetrievedId(), criteria.lastRetrievedExperimentId());
        } else if (cursorNotFound) {
            log.warn("Experiment item stream cursor '{}' not found and no experiment hint, restarting the stream",
                    criteria.lastRetrievedId());
        }

        return asyncTemplate.stream(connection -> {
            var template = getSTWithLogComment(STREAM_DATASET_EXPERIMENT_ITEMS,
                    "stream_dataset_experiment_items", preQueryResults.workspaceId(), "",
                    "dataset_id=%s, experiment_ids=%s, limit=%s".formatted(criteria.datasetId(),
                            criteria.experimentIds().size(), criteria.limit()));
            addTracesPartitionedFlag(template);
            addSpanWeeksBound(template);
            template = ImageUtils.addTruncateToTemplate(template, criteria.truncate());
            template.add("truncationSize", config.getResponseFormatting().getTruncationSize());
            template.add("has_raw", counts.hasRaw());
            template.add("has_aggregated", counts.hasAggregated());
            template.add("cursor_resolved", cursor.isPresent());
            template.add("cursor_unresolved", resumeFromHint);
            addDatasetItemFiltersToTemplate(template, criteria.filters());
            // Only the raw branch reads traces and spans, so only it references :target_project_ids. Binding it
            // when that branch isn't rendered (every experiment aggregated) fails the bind
            boolean bindTargetProjects = counts.hasRaw()
                    && CollectionUtils.isNotEmpty(preQueryResults.targetProjectIds());
            if (bindTargetProjects) {
                template.add("has_target_projects", true);
            }

            var statement = connection.createStatement(template.render())
                    .bind("datasetId", criteria.datasetId())
                    .bind("versionId", criteria.fallbackVersionId())
                    .bind("experiment_ids", criteria.experimentIds().toArray(UUID[]::new))
                    .bind("limit", criteria.limit());
            cursor.ifPresent(position -> statement
                    .bind("cursor_experiment_id", position.experimentId())
                    .bind("cursor_dataset_item_id", position.datasetItemId())
                    .bind("cursor_id", criteria.lastRetrievedId().toString()));
            if (resumeFromHint) {
                statement.bind("cursor_experiment_id", criteria.lastRetrievedExperimentId().toString());
            }
            if (bindTargetProjects) {
                statement.bind("target_project_ids", preQueryResults.targetProjectIds().toArray(UUID[]::new));
            }
            bindDatasetItemFilters(statement, criteria.filters());

            Segment segment = startSegment(DATASET_ITEM_VERSIONS, CLICKHOUSE, "stream_dataset_experiment_items");

            return makeFluxContextAware(bindWorkspaceIdToFlux(statement))
                    .doFinally(signalType -> endSegment(segment))
                    .flatMap(result -> result.map((row, rowMetadata) -> row.get("experiment_items_array",
                            List[].class)))
                    .flatMapIterable(experimentItemsArray -> Optional
                            .ofNullable(DatasetItemResultMapper.getExperimentItems(experimentItemsArray))
                            .orElseGet(List::of));
        });
    }

    /**
     * Key for {@link #TARGET_PROJECTS_CACHE}, covering every input that can change the target projects: the
     * dataset and the experiment set, order-independent.
     * <p>
     * The workspace id is <b>not</b> part of this key on purpose: the caching method prepends its own
     * {@code $workspaceId}, so that a caller cannot end up sharing an entry across tenants by forgetting to
     * include it here.
     */
    private static String targetProjectsScopeKey(UUID datasetId, Set<UUID> experimentIds) {
        String joinedExperimentIds = Optional.ofNullable(experimentIds)
                .orElseGet(Set::of)
                .stream()
                .map(UUID::toString)
                .sorted()
                .collect(Collectors.joining(","));

        return DigestUtils.sha256Hex(String.join("|", datasetId.toString(), joinedExperimentIds));
    }

    /**
     * Must not be private: Guice method interception (which implements {@link Cacheable}) cannot intercept
     * private methods, so a private modifier silently disables the cache.
     * <p>
     * <b>An empty result is never cached.</b> An empty set is not evidence that the experiment has no items.
     * The analytics store is replicated, so a read served by a replica that is momentarily behind returns no
     * projects for an experiment that plainly has them, and caching that would pin one replica's transient
     * view for the whole TTL. It is returned to the caller but not written, so the next read asks again. Do
     * not "optimise" this into caching the empty list, and do not swap it for a shorter TTL: a shorter window
     * narrows the exposure without removing it.
     * <p>
     * The mechanics: {@code CacheInterceptor} stores whatever the {@code Mono} emits, so emitting nothing
     * stores nothing, and the caller supplies the empty list because an empty {@code Mono} would drop the
     * {@code Mono.zip} it feeds.
     */
    @Cacheable(name = TARGET_PROJECTS_CACHE, key = "$workspaceId + '-' + $scopeKey", returnType = UUID.class, wrapperType = List.class)
    public Mono<List<UUID>> getTargetProjectIdsCached(String workspaceId, String scopeKey, UUID datasetId,
            Set<UUID> experimentIds) {
        return getTargetProjectIds(workspaceId, datasetId, experimentIds)
                .filter(CollectionUtils::isNotEmpty);
    }

    /**
     * Get target project IDs from traces for the given experiment items.
     * This is executed as a separate query to reduce traces table scans in the main query.
     */
    /**
     * Enables the week bound on this DAO's {@code traces} reads - see
     * {@code ExperimentDAO#addTracesPartitionedFlag} for what it is and why it is gated.
     */
    private void addTracesPartitionedFlag(ST template) {
        if (config.getDatabaseAnalyticsDataModel().traceColumnsNonNullable()) {
            template.add("traces_partitioned", true);
        }
    }

    private void addSpanWeeksBound(ST template) {
        if (config.getDatabaseAnalyticsDataModel().spanWeeksReadBounded()) {
            template.add("span_weeks_bound", true);
        }
    }

    private Mono<List<UUID>> getTargetProjectIds(String workspaceId, UUID datasetId, Set<UUID> experimentIds) {
        return asyncTemplate.nonTransaction(connection -> {
            ST template = getSTWithLogComment(SELECT_TARGET_PROJECTS, "get_target_project_ids", workspaceId, "",
                    datasetId);
            addTracesPartitionedFlag(template);

            if (CollectionUtils.isNotEmpty(experimentIds)) {
                template.add("experiment_ids", true);
            }

            String query = template.render();

            var statement = connection.createStatement(query)
                    .bind("workspace_id", workspaceId)
                    .bind("datasetId", datasetId.toString());

            if (CollectionUtils.isNotEmpty(experimentIds)) {
                statement.bind("experiment_ids", experimentIds.toArray(UUID[]::new));
            }

            return Flux.from(statement.execute())
                    .flatMap(result -> result.map((row, metadata) -> row.get("project_id", UUID.class)))
                    .collectList();
        });
    }

    private Mono<AggregatedExperimentCounts> getAggregationBranchCounts(
            @NonNull AggregationBranchCountsCriteria criteria) {
        return experimentAggregatesDAO.getAggregationBranchCounts(criteria);
    }

    @Override
    public Mono<List<Column>> getExperimentItemsOutputColumns(@NonNull UUID datasetId, Set<UUID> experimentIds) {
        log.debug("Getting experiment items output columns for dataset '{}'", datasetId);

        return Mono.deferContextual(ctx -> {
            String workspaceId = ctx.get(RequestContext.WORKSPACE_ID);

            return asyncTemplate.nonTransaction(connection -> {
                ST template = getSTWithLogComment(SELECT_EXPERIMENT_ITEMS_OUTPUT_COLUMNS,
                        "get_experiment_items_output_columns", workspaceId, "",
                        "dataset_id=%s, experiment_ids=%s".formatted(datasetId,
                                CollectionUtils.size(experimentIds)));
                addTracesPartitionedFlag(template);

                if (CollectionUtils.isNotEmpty(experimentIds)) {
                    template.add("experiment_ids", true);
                }

                var statement = connection.createStatement(template.render())
                        .bind("workspace_id", workspaceId)
                        .bind("datasetId", datasetId);

                if (CollectionUtils.isNotEmpty(experimentIds)) {
                    statement.bind("experiment_ids", experimentIds.toArray(UUID[]::new));
                }

                Segment segment = startSegment(DATASET_ITEM_VERSIONS, CLICKHOUSE,
                        "get_experiment_items_output_columns");

                return Flux.from(statement.execute())
                        .doFinally(signalType -> endSegment(segment))
                        .flatMap(result -> DatasetItemResultMapper.mapColumns(result, "output"))
                        .next()
                        .map(List::copyOf)
                        .defaultIfEmpty(List.of());
            });
        });
    }

    private Mono<Long> getCountWithExperimentFilters(@NonNull DatasetItemSearchCriteria criteria,
            @NonNull String versionId, List<UUID> targetProjectIds,
            boolean hasAggregated, boolean hasRaw) {
        log.debug("Getting filtered count for dataset '{}' version '{}' with experiment filters", criteria.datasetId(),
                versionId);

        // OPIK-6311: slim_count routes the count through EIA when search is absent; filters use
        // the same renderable strategies as the data path's top_dataset_items CTE.
        boolean slimCount = hasAggregated && !hasRaw && StringUtils.isBlank(criteria.search());

        return Mono.deferContextual(ctx -> {
            String workspaceId = ctx.get(RequestContext.WORKSPACE_ID);
            String userName = ctx.get(RequestContext.USER_NAME);

            return asyncTemplate.nonTransaction(connection -> {
                ST template = getSTWithLogComment(SELECT_DATASET_ITEM_VERSIONS_WITH_EXPERIMENT_ITEMS_COUNT,
                        slimCount
                                ? "count_dataset_item_versions_with_experiment_items_slim"
                                : "count_dataset_item_versions_with_experiment_items",
                        workspaceId, userName,
                        "dataset_id=%s, experiment_ids=%s".formatted(criteria.datasetId(),
                                CollectionUtils.size(criteria.experimentIds())));
                addTracesPartitionedFlag(template);

                if (slimCount) {
                    template.add("slim_count", true);
                }

                template = ImageUtils.addTruncateToTemplate(template, criteria.truncate());
                template.add("truncationSize", config.getResponseFormatting().getTruncationSize());

                // Add experiment IDs if present
                if (CollectionUtils.isNotEmpty(criteria.experimentIds())) {
                    template.add("experiment_ids", true);
                }

                // Add branch flags to conditionally include/exclude UNION ALL branches
                template.add("has_aggregated", hasAggregated);
                template.add("has_raw", hasRaw);

                // Add filters and search criteria using helper method
                addFiltersToTemplate(template, criteria);

                // Add target project IDs flag to template (from separate query to reduce traces table scans)
                if (CollectionUtils.isNotEmpty(targetProjectIds)) {
                    template.add("has_target_projects", true);
                }

                var statement = connection.createStatement(template.render())
                        .bind("datasetId", criteria.datasetId());

                if (!slimCount) {
                    statement.bind("versionId", versionId);

                    if (CollectionUtils.isNotEmpty(targetProjectIds)) {
                        statement.bind("target_project_ids", targetProjectIds.toArray(UUID[]::new));
                    }
                }

                if (CollectionUtils.isNotEmpty(criteria.experimentIds())) {
                    statement.bind("experiment_ids", criteria.experimentIds().toArray(UUID[]::new));
                }

                statement = bindSearchAndFilters(statement, criteria);

                Segment segment = startSegment(DATASET_ITEM_VERSIONS, CLICKHOUSE,
                        slimCount
                                ? "count_dataset_item_versions_with_experiment_items_slim"
                                : "count_dataset_item_versions_with_experiment_filters");

                return makeFluxContextAware(bindWorkspaceIdToFlux(statement))
                        .doFinally(signalType -> endSegment(segment))
                        .flatMap(result -> result.map((row, meta) -> row.get("count", Long.class)))
                        .reduce(0L, Long::sum)
                        .onErrorResume(e -> ErrorUtils.handleMalformedJsonPath(e, 0L));
            });
        });
    }

    private Mono<Long> getCount(DatasetItemSearchCriteria criteria, UUID versionId) {
        return asyncTemplate.nonTransaction(connection -> {
            // Build template with filters
            ST template = TemplateUtils.newST(SELECT_DATASET_ITEM_VERSIONS_COUNT);
            addDatasetItemFiltersToTemplate(template, criteria.filters());

            var statement = connection.createStatement(template.render())
                    .bind("datasetId", criteria.datasetId().toString())
                    .bind("versionId", versionId.toString());

            // Bind filter parameters
            bindDatasetItemFilters(statement, criteria.filters());

            Segment segment = startSegment(DATASET_ITEM_VERSIONS, CLICKHOUSE, "count_dataset_item_versions");

            return makeFluxContextAware(bindWorkspaceIdToFlux(statement))
                    .doFinally(signalType -> endSegment(segment))
                    .flatMap(result -> result.map((row, meta) -> row.get("count", Long.class)))
                    .reduce(0L, Long::sum)
                    .onErrorResume(e -> ErrorUtils.handleMalformedJsonPath(e, 0L));
        });
    }

    /**
     * Copies items from a source version into a target version via {@code INSERT ... SELECT}.
     *
     * <p>Executes against the v2 ClickHouse client (not r2dbc) so the returned count is the
     * authoritative {@code written_rows} from the server, not an interim progress reading
     * (see OPIK-6674 and {@code ClickHouse/clickhouse-java#2860}).
     *
     * <p>The result is wrapped in {@link ZeroRowsRetryPolicy} so that a 0-row outcome with a
     * non-empty input set is retried with backoff before being surfaced as an error.
     */
    @Override
    @WithSpan
    public Mono<Long> copyVersionItems(@NonNull UUID sourceDatasetId, @NonNull UUID sourceVersionId,
            @NonNull UUID targetDatasetId, @NonNull UUID targetVersionId,
            List<DatasetItemFilter> excludeFilters, @NonNull List<UUID> uuids) {

        log.debug(
                "Copying items from (dataset '{}', version '{}') to (dataset '{}', version '{}'), excludeFilters='{}', uuidPoolSize='{}'",
                sourceDatasetId, sourceVersionId, targetDatasetId, targetVersionId,
                excludeFilters != null ? excludeFilters.size() : 0, uuids.size());

        // With excludeFilters present the pool size is no longer a valid lower bound on the row
        // count: a filter can legitimately exclude every source row (e.g. a delete or batch-update
        // whose filter matches all items), making 0 written rows a valid outcome rather than the
        // catastrophic-zero replica-lag signature. Only assert the zero-rows guard on the unfiltered
        // carry-forward path (OPIK-6674); passing expectedRows=0 bypasses it for the filtered path.
        long expectedRows = CollectionUtils.isEmpty(excludeFilters)
                ? FilterUtils.expectedRowsFromPool(uuids)
                : 0L;

        return zeroRowsRetryPolicy.retryOnZeroRows(
                executeCopyVersionItems(sourceDatasetId, sourceVersionId, targetDatasetId, targetVersionId, uuids,
                        null /* excludedIds */, excludeFilters),
                expectedRows, "copyVersionItems");
    }

    /**
     * Builds and executes the COPY_VERSION_ITEMS query via the v2 client.
     * Shared between {@link #copyVersionItems} and the exclusion branch of
     * {@link #copyUnchangedItems}.
     *
     * <p>Returned via {@link com.comet.opik.utils.AsyncUtils#makeMonoContextAware} ({@code
     * Mono.deferContextual}) so SQL build, parameter formatting, and the {@code clickHouseClient.query()}
     * invocation re-run on every subscription, including retry-driven resubscriptions.
     */
    private Mono<Long> executeCopyVersionItems(UUID sourceDatasetId, UUID sourceVersionId, UUID targetDatasetId,
            UUID targetVersionId, List<UUID> uuids, Set<UUID> excludedIds, List<DatasetItemFilter> excludeFilters) {

        // makeMonoContextAware = Mono.deferContextual; the lambda re-runs on every subscription,
        // so each retry rebuilds the SQL/params and gets a fresh CompletableFuture.
        return makeMonoContextAware((userName, workspaceId) -> {
            boolean hasExcludedIds = CollectionUtils.isNotEmpty(excludedIds);
            boolean hasExcludeFilters = CollectionUtils.isNotEmpty(excludeFilters);

            ST template = TemplateUtils.newST(COPY_VERSION_ITEMS);
            // Inline the UUID arrays directly in the SQL body via StringTemplate. They can be
            // large (thousands of UUIDs at ~38 bytes each) and would otherwise be URL-encoded
            // as HTTP query params — the v2 client puts param values on the request line, which
            // has an ~8KB length limit. The SQL itself is sent in the request body and has no
            // such limit. Safe because UUID.toString() is [0-9a-f-] only — no injection vector.
            template.add("uuids_literal", uuidsToArrayLiteral(uuids));
            if (hasExcludedIds) {
                template.add("exclude_ids", true);
                template.add("excluded_ids_literal", uuidsToArrayLiteral(excludedIds));
            }
            if (hasExcludeFilters) {
                FilterQueryBuilder.toAnalyticsDbFiltersV2Client(excludeFilters, FilterStrategy.DATASET_ITEM)
                        .ifPresent(filters -> template.add("exclude_filters", filters));
            }
            String sql = template.render();

            Map<String, Object> params = new HashMap<>();
            params.put("sourceDatasetId", sourceDatasetId.toString());
            params.put("sourceVersionId", sourceVersionId.toString());
            params.put("targetDatasetId", targetDatasetId.toString());
            params.put("targetVersionId", targetVersionId.toString());
            params.put("workspace_id", workspaceId);
            params.put("user_name", userName);
            if (hasExcludeFilters) {
                FilterQueryBuilder.populateV2ClientParams(params, excludeFilters, FilterStrategy.DATASET_ITEM);
            }

            QuerySettings settings = new QuerySettings()
                    .setQueryId(UUID.randomUUID().toString())
                    .serverSetting("log_comment",
                            "copy_version_items:%s:%s:%s".formatted(workspaceId, targetDatasetId, targetVersionId));

            Segment segment = startSegment(DATASET_ITEM_VERSIONS, CLICKHOUSE, "copy_version_items");
            return AsyncUtils.usingClickHouseFuture(
                    () -> clickHouseClient.query(sql, params, settings),
                    response -> {
                        long written = response.getWrittenRows();
                        log.info(
                                "Copied '{}' items from (dataset '{}', version '{}') to (dataset '{}', version '{}')",
                                written, sourceDatasetId, sourceVersionId, targetDatasetId, targetVersionId);
                        return written;
                    },
                    Schedulers.boundedElastic())
                    .doFinally(signalType -> endSegment(segment));
        });
    }

    /** Delegates to the shared {@link FilterQueryBuilder#formatStringArrayLiteral} helper. */
    private static String uuidsToArrayLiteral(Collection<UUID> ids) {
        return FilterQueryBuilder.formatStringArrayLiteral(ids.stream().map(UUID::toString).toList());
    }

    @Override
    @WithSpan
    public Mono<Long> applyDelta(@NonNull UUID datasetId, @NonNull UUID newVersionId,
            @NonNull List<DatasetItem> addedItems, @NonNull List<DatasetItem> editedItems,
            @NonNull Set<UUID> deletedIds, @NonNull List<UUID> unchangedUuids,
            @NonNull Set<UUID> additionalExcludeIds,
            @NonNull UUID copyFromDatasetId, @NonNull UUID copyFromVersionId) {

        log.info(
                "Applying delta for dataset '{}': newVersion='{}', copyFromDataset='{}', copyFromVersion='{}', "
                        + "added='{}', edited='{}', deleted='{}', additionalExclude='{}'",
                datasetId, newVersionId, copyFromDatasetId, copyFromVersionId, addedItems.size(),
                editedItems.size(), deletedIds.size(), additionalExcludeIds.size());

        // Collect all stable item IDs that are being edited (so we don't copy them from base)
        Set<UUID> editedItemIds = editedItems.stream()
                .map(DatasetItem::datasetItemId)
                .collect(Collectors.toSet());

        // Combine deleted, edited, and additional IDs for exclusion when copying
        Set<UUID> excludedIds = new HashSet<>(deletedIds);
        excludedIds.addAll(editedItemIds);
        excludedIds.addAll(additionalExcludeIds);

        return Mono.deferContextual(ctx -> {
            String workspaceId = ctx.get(RequestContext.WORKSPACE_ID);
            String userName = ctx.get(RequestContext.USER_NAME);

            // Step 1: Insert added items (will sort first due to latest/largest UUIDs)
            Mono<Long> insertAdded = insertItems(datasetId, newVersionId, addedItems, workspaceId, userName);

            // Step 2: Insert edited items (will sort after added due to middle UUIDs)
            Mono<Long> insertEdited = insertItems(datasetId, newVersionId, editedItems, workspaceId, userName);

            // Step 3: Copy unchanged items (will sort last due to earliest/smallest UUIDs).
            // OPIK-6696: reads from caller-supplied source coordinates instead of destination prior version.
            // Source coords = (copyFromDatasetId, copyFromVersionId); target coords = (datasetId, newVersionId).
            Mono<Long> copyUnchanged = copyUnchangedItems(
                    copyFromDatasetId, copyFromVersionId,
                    datasetId, newVersionId,
                    excludedIds, unchangedUuids, workspaceId, userName);

            // Execute all operations and sum the results
            return insertAdded
                    .zipWith(insertEdited, Long::sum)
                    .zipWith(copyUnchanged, Long::sum)
                    .doOnSuccess(total -> log.info("Applied delta for dataset '{}': total items in new version '{}'",
                            datasetId, total));
        });
    }

    /**
     * Edits a batch of dataset items by INSERTing a new row per item via {@code INSERT ... SELECT}.
     *
     * <p>Each item runs against the v2 ClickHouse client (OPIK-6674) so {@code getWrittenRows()}
     * reflects the authoritative server count. The actual sum is fed to {@link ZeroRowsRetryPolicy};
     * on success we still report {@code itemCount} to preserve the original API contract.
     *
     * <p>Retries re-insert the same rows with the same {@code newRowIds}; ReplacingMergeTree
     * dedup on {@code (workspace_id, dataset_id, dataset_version_id, id)} keeps this idempotent.
     */
    @Override
    @WithSpan
    public Mono<Long> editItemsViaSelectInsert(@NonNull UUID sourceDatasetId, @NonNull UUID sourceVersionId,
            @NonNull UUID targetDatasetId, @NonNull UUID newVersionId,
            @NonNull List<DatasetItemEdit> editedItems, @NonNull List<UUID> newRowIds) {

        if (editedItems.isEmpty()) {
            return Mono.just(0L);
        }

        long itemCount = editedItems.size();

        return zeroRowsRetryPolicy.retryOnZeroRows(
                executeEditItemsViaSelectInsert(sourceDatasetId, sourceVersionId, targetDatasetId, newVersionId,
                        editedItems, newRowIds),
                itemCount, "editItemsViaSelectInsert")
                .map(actualSum -> itemCount);
    }

    private Mono<Long> executeEditItemsViaSelectInsert(UUID sourceDatasetId, UUID sourceVersionId,
            UUID targetDatasetId, UUID newVersionId, List<DatasetItemEdit> editedItems, List<UUID> newRowIds) {

        return makeMonoContextAware((userName, workspaceId) -> {
            Segment segment = startSegment(DATASET_ITEM_VERSIONS, CLICKHOUSE, "edit_items_via_select_insert");
            return Flux.range(0, editedItems.size())
                    .concatMap(i -> executeEditOneItem(editedItems.get(i), newRowIds.get(i),
                            sourceDatasetId, sourceVersionId, targetDatasetId, newVersionId, userName, workspaceId))
                    .reduce(0L, Long::sum)
                    .doOnSuccess(actualSum -> log.info(
                            "Edited '{}' items via SELECT INSERT into (dataset '{}', version '{}') (actual rows written: {})",
                            editedItems.size(), targetDatasetId, newVersionId, actualSum))
                    .doFinally(signalType -> endSegment(segment));
        });
    }

    private Mono<Long> executeEditOneItem(DatasetItemEdit edit, UUID newRowId,
            UUID sourceDatasetId, UUID sourceVersionId, UUID targetDatasetId, UUID newVersionId,
            String userName, String workspaceId) {

        ST template = TemplateUtils.newST(EDIT_ITEM_VIA_SELECT_INSERT);
        if (edit.data() != null) {
            template.add("data", true);
        }
        if (edit.tags() != null) {
            template.add("tags", true);
        }
        if (edit.description() != null) {
            template.add("description", true);
        }
        if (edit.evaluators() != null) {
            template.add("evaluators", true);
        }
        if (Boolean.TRUE.equals(edit.clearExecutionPolicy())) {
            template.add("clear_execution_policy", true);
        } else if (edit.executionPolicy() != null) {
            template.add("execution_policy", true);
        }
        String sql = template.render();

        Map<String, Object> params = new HashMap<>();
        params.put("workspace_id", workspaceId);
        params.put("sourceDatasetId", sourceDatasetId.toString());
        params.put("sourceVersionId", sourceVersionId.toString());
        params.put("targetDatasetId", targetDatasetId.toString());
        params.put("newVersionId", newVersionId.toString());
        params.put("datasetItemId", edit.id().toString());
        params.put("newId", newRowId.toString());
        params.put("userName", userName);

        if (edit.data() != null) {
            Map<String, String> dataAsStrings = DatasetItemResultMapper.getOrDefault(edit.data());
            // Array(String) params must be ClickHouse array literals — the v2 client serialises
            // Map values via String.valueOf and would otherwise emit Java's unquoted [a, b] form.
            params.put("data_keys", FilterQueryBuilder.formatStringArrayLiteral(dataAsStrings.keySet()));
            params.put("data_values", FilterQueryBuilder.formatStringArrayLiteral(dataAsStrings.values()));
        }
        // Free-text / JSON params bound via the v2-client {:String} substitution must be base64'd:
        // ClickHouse processes backslash escapes in the substituted value, so a raw '\n' is turned
        // into a literal newline — corrupting JSON (evaluators) or the stored text and even failing
        // the write (description). base64Decode in the SQL restores the exact bytes. Add the same
        // treatment to any new free-text/JSON {:String} param added here.
        if (edit.description() != null) {
            params.put("description", base64Encode(edit.description()));
        }
        if (edit.tags() != null) {
            params.put("tags", FilterQueryBuilder.formatStringArrayLiteral(edit.tags()));
        }
        if (edit.evaluators() != null) {
            params.put("evaluators", base64Encode(serializeEvaluators(edit.evaluators())));
        }
        if (!Boolean.TRUE.equals(edit.clearExecutionPolicy()) && edit.executionPolicy() != null) {
            params.put("execution_policy", serializeExecutionPolicy(edit.executionPolicy()));
        }

        QuerySettings settings = new QuerySettings()
                .setQueryId(UUID.randomUUID().toString())
                .serverSetting("log_comment",
                        "edit_item_via_select_insert:%s:%s:%s".formatted(workspaceId, targetDatasetId, newVersionId));

        return AsyncUtils.usingClickHouseFuture(
                () -> clickHouseClient.query(sql, params, settings),
                response -> response.getWrittenRows(),
                Schedulers.boundedElastic());
    }

    /**
     * Copies the unchanged subset of a version's items into the new version, optionally
     * excluding specific {@code dataset_item_id}s (e.g. items being deleted or replaced).
     *
     * <p>Routes through {@link #executeCopyVersionItems} so the underlying {@code INSERT ... SELECT}
     * runs on the v2 ClickHouse client and reports authoritative {@code written_rows} (OPIK-6674).
     *
     * <p>OPIK-6696: rows are read from {@code (sourceDatasetId, sourceVersionId)} and the inserted
     * rows carry {@code targetDatasetId} as their dataset_id, so cross-dataset copies (migrate replay
     * reading from a stable source dataset and writing into a destination dataset) land in the correct
     * dataset. When source == destination this is the legacy behavior.
     */
    private Mono<Long> copyUnchangedItems(UUID sourceDatasetId, UUID sourceVersionId,
            UUID targetDatasetId, UUID newVersionId,
            Set<UUID> excludedIds, List<UUID> uuids, String workspaceId, String userName) {

        Mono<Long> copy = executeCopyVersionItems(sourceDatasetId, sourceVersionId, targetDatasetId, newVersionId,
                uuids, CollectionUtils.isEmpty(excludedIds) ? null : excludedIds, null /* no filters in this path */)
                .contextWrite(ctx -> ctx
                        .put(RequestContext.WORKSPACE_ID, workspaceId)
                        .put(RequestContext.USER_NAME, userName));

        return zeroRowsRetryPolicy.retryOnZeroRows(copy, FilterUtils.expectedRowsFromPool(uuids),
                "copyUnchangedItems");
    }

    @Override
    @WithSpan
    public Mono<Long> batchUpdateItems(@NonNull UUID datasetId, @NonNull UUID baseVersionId,
            @NonNull UUID newVersionId, @NonNull DatasetItemBatchUpdate batchUpdate, @NonNull List<UUID> uuids) {

        // Early return ONLY if IDs are explicitly empty AND filters are null (not provided at all)
        // Note: empty filters list means "select all items", so we should NOT early return in that case
        boolean hasIds = CollectionUtils.isNotEmpty(batchUpdate.ids());
        boolean hasFilters = batchUpdate.filters() != null; // null means not provided, empty list means "select all"

        if (!hasIds && !hasFilters) {
            // Neither IDs nor filters provided - nothing to update
            return Mono.just(0L);
        }

        log.info(
                "Batch updating items in dataset '{}' from version '{}' to version '{}', idsSize='{}', filtersSize='{}'",
                datasetId, baseVersionId, newVersionId,
                batchUpdate.ids() != null ? batchUpdate.ids().size() : 0,
                batchUpdate.filters() != null ? batchUpdate.filters().size() : 0);

        return Mono.deferContextual(ctx -> {
            String workspaceId = ctx.get(RequestContext.WORKSPACE_ID);
            String userName = ctx.get(RequestContext.USER_NAME);

            return asyncTemplate.nonTransaction(connection -> {
                // Build query using StringTemplate for conditional fields
                ST template = new ST(BATCH_UPDATE_ITEMS);

                // Add conditional parameters based on what fields are being updated
                if (batchUpdate.update().data() != null) {
                    template.add("data", true);
                }
                if (batchUpdate.update().description() != null) {
                    template.add("description", true);
                }

                TagOperations.configureTagTemplate(template, batchUpdate.update(),
                        Boolean.TRUE.equals(batchUpdate.mergeTags()));

                if (batchUpdate.update().evaluators() != null) {
                    template.add("evaluators", true);
                }
                if (Boolean.TRUE.equals(batchUpdate.update().clearExecutionPolicy())) {
                    template.add("clear_execution_policy", true);
                } else if (batchUpdate.update().executionPolicy() != null) {
                    template.add("execution_policy", true);
                }

                // Add either item IDs or filters based on what's provided
                if (batchUpdate.ids() != null && !batchUpdate.ids().isEmpty()) {
                    template.add("item_ids", true);
                } else if (batchUpdate.filters() != null && !batchUpdate.filters().isEmpty()) {
                    FilterQueryBuilder.toAnalyticsDbFilters(batchUpdate.filters(), FilterStrategy.DATASET_ITEM)
                            .ifPresent(datasetItemFilters -> template.add("dataset_item_filters", datasetItemFilters));
                }

                String query = template.render();

                // Convert UUIDs to strings for ClickHouse
                String[] uuidStrings = uuids.stream()
                        .map(UUID::toString)
                        .toArray(String[]::new);

                var statement = connection.createStatement(query)
                        .bind("workspace_id", workspaceId)
                        .bind("datasetId", datasetId.toString())
                        .bind("baseVersionId", baseVersionId.toString())
                        .bind("newVersionId", newVersionId.toString())
                        .bind("uuids", uuidStrings)
                        .bind("userName", userName);

                // Bind item IDs if provided
                if (batchUpdate.ids() != null && !batchUpdate.ids().isEmpty()) {
                    String[] itemIdStrings = batchUpdate.ids().stream()
                            .map(UUID::toString)
                            .toArray(String[]::new);
                    statement.bind("itemIds", itemIdStrings);
                }

                // Bind filter parameters if provided
                if (batchUpdate.filters() != null && !batchUpdate.filters().isEmpty()) {
                    FilterQueryBuilder.bind(statement, batchUpdate.filters(), FilterStrategy.DATASET_ITEM);
                }

                // Bind optional update fields
                if (batchUpdate.update().data() != null) {
                    Map<String, String> dataAsStrings = DatasetItemResultMapper
                            .getOrDefault(batchUpdate.update().data());
                    statement.bind("data", dataAsStrings);
                }
                if (batchUpdate.update().description() != null) {
                    statement.bind("description", batchUpdate.update().description());
                }

                TagOperations.bindTagParams(statement, batchUpdate.update());

                if (batchUpdate.update().evaluators() != null) {
                    statement.bind("evaluators", serializeEvaluators(batchUpdate.update().evaluators()));
                }
                if (!Boolean.TRUE.equals(batchUpdate.update().clearExecutionPolicy())
                        && batchUpdate.update().executionPolicy() != null) {
                    statement.bind("execution_policy",
                            serializeExecutionPolicy(batchUpdate.update().executionPolicy()));
                }

                Segment segment = startSegment(DATASET_ITEM_VERSIONS, CLICKHOUSE, "batch_update_items");

                return Flux.from(statement.execute())
                        .flatMap(Result::getRowsUpdated)
                        .reduce(0L, Long::sum)
                        .doOnSuccess(count -> log.info("Batch updated '{}' items in dataset '{}'", count, datasetId))
                        .doFinally(signalType -> endSegment(segment));
            });
        });
    }

    @Override
    @WithSpan
    public Mono<Long> insertItems(@NonNull UUID datasetId, @NonNull UUID newVersionId,
            @NonNull List<DatasetItem> items, @NonNull String workspaceId, @NonNull String userName) {

        if (items.isEmpty()) {
            return Mono.just(0L);
        }

        // Note: ClickHouse with async inserts returns 0 immediately before commit.
        // We return the count of items we're inserting instead of relying on getRowsUpdated.
        //
        // Count DISTINCT stable ids, not rows handed in (OPIK-7891): reads collapse a repeated
        // dataset_item_id to one row via LIMIT 1 BY, so counting the raw list inflates every
        // version total derived from this value. Counting the same field the INSERT binds below
        // keeps one definition of identity -- every caller normalizes datasetItemId first, and a
        // null would fail at the bind regardless, so there is nothing to fall back to.
        long itemCount = items.stream()
                .map(DatasetItem::datasetItemId)
                .distinct()
                .count();

        return insertItemsJsonEachRow(datasetId, newVersionId, items, workspaceId, userName)
                // itemCount, not the server's row count: reads collapse a repeated stable id via
                // LIMIT 1 BY (OPIK-7891), so a version total derived from the raw row count would be
                // inflated. The DISTINCT dataset_item_id count is the number callers expect.
                .thenReturn(itemCount);
    }

    @Override
    @WithSpan
    public Mono<Long> removeItemsFromVersion(@NonNull UUID datasetId, @NonNull UUID versionId,
            @NonNull Set<UUID> itemIds, @NonNull String workspaceId) {

        if (itemIds.isEmpty()) {
            return Mono.just(0L);
        }

        log.info("Removing '{}' items from version '{}' for dataset '{}'", itemIds.size(), versionId, datasetId);

        return asyncTemplate.nonTransaction(connection -> {
            Segment segment = startSegment(DATASET_ITEM_VERSIONS, CLICKHOUSE, "remove_items_from_version");

            // First, count how many items actually exist (to handle non-existent IDs)
            return countItemsByIds(datasetId, versionId, itemIds, workspaceId)
                    .flatMap(existingCount -> {
                        if (existingCount == 0) {
                            log.info("No items found to delete for version '{}'", versionId);
                            return Mono.just(0L);
                        }

                        // Use StringTemplate to generate query with item_ids condition
                        var template = new ST(DELETE_ITEMS_FROM_VERSION);
                        template.add("item_ids", true); // Enable item_ids condition
                        String deleteQuery = template.render();

                        var statement = connection.createStatement(deleteQuery)
                                .bind("dataset_id", datasetId.toString())
                                .bind("version_id", versionId.toString())
                                .bind("workspace_id", workspaceId);

                        // Bind the item IDs array
                        String[] itemIdStrings = itemIds.stream()
                                .map(UUID::toString)
                                .toArray(String[]::new);
                        statement.bind("item_ids", itemIdStrings);

                        // delete async and returns 0, so return the count we calculated
                        return Flux.from(statement.execute())
                                .flatMap(Result::getRowsUpdated)
                                .reduce(0L, Long::sum)
                                .map(results -> existingCount) // Return the actual count of existing items
                                .doOnSuccess(count -> log.info(
                                        "Removed '{}' items from version '{}' (requested '{}' IDs, '{}' existed)",
                                        count, versionId, itemIds.size(), existingCount))
                                .doOnError(e -> log.error("Failed to remove items from version '{}' for dataset '{}'",
                                        versionId, datasetId, e));
                    })
                    .doFinally(signalType -> endSegment(segment));
        });
    }

    @Override
    @WithSpan
    public Mono<Long> removeItemsFromVersionByFilters(@NonNull UUID datasetId, @NonNull UUID versionId,
            List<DatasetItemFilter> filters, @NonNull String workspaceId) {

        // Null or empty filter list means "delete all" (no filters = match everything)
        log.info("Removing items from version '{}' for dataset '{}' using '{}' filters (null or empty = delete all)",
                versionId, datasetId, filters != null ? filters.size() : 0);

        return asyncTemplate.nonTransaction(connection -> {
            Segment segment = startSegment(DATASET_ITEM_VERSIONS, CLICKHOUSE,
                    "remove_items_from_version_by_filters");

            // First, count how many items will be deleted
            return countItemsMatchingFilters(datasetId, versionId, filters, workspaceId)
                    .flatMap(deletedCount -> {
                        if (deletedCount == 0) {
                            log.info("No items match filters for version '{}'", versionId);
                            return Mono.just(0L);
                        }

                        // Build the filter query using StringTemplate
                        // Empty filters means "delete all" - no filter conditions
                        Optional<String> filterConditionsOpt = CollectionUtils.isEmpty(filters)
                                ? Optional.empty()
                                : FilterQueryBuilder.toAnalyticsDbFilters(filters, FilterStrategy.DATASET_ITEM);

                        // Use StringTemplate to generate query with optional filter conditions
                        var template = new ST(DELETE_ITEMS_FROM_VERSION);
                        filterConditionsOpt.ifPresent(filterConditions -> template.add("dataset_item_filters",
                                filterConditions));
                        String deleteQuery = template.render();

                        var statement = connection.createStatement(deleteQuery)
                                .bind("dataset_id", datasetId.toString())
                                .bind("version_id", versionId.toString())
                                .bind("workspace_id", workspaceId);

                        // Bind filter parameters using FilterQueryBuilder (only if filters exist)
                        if (CollectionUtils.isNotEmpty(filters)) {
                            statement = FilterQueryBuilder.bind(statement, filters, FilterStrategy.DATASET_ITEM);
                        }

                        return Flux.from(statement.execute())
                                .flatMap(Result::getRowsUpdated)
                                .reduce(0L, Long::sum)
                                .map(results -> deletedCount) // Return the count we calculated earlier
                                .doOnSuccess(
                                        count -> log.info("Removed '{}' items from version '{}'", count, versionId))
                                .doOnError(e -> log.error(
                                        "Failed to remove items from version '{}' for dataset '{}' using filters",
                                        versionId, datasetId, e));
                    })
                    .doFinally(signalType -> endSegment(segment));
        });
    }

    /**
     * Counts items matching the given filters in a specific version.
     * Used to determine how many items will be deleted before performing the deletion.
     */
    private Mono<Long> countItemsMatchingFilters(UUID datasetId, UUID versionId, List<DatasetItemFilter> filters,
            String workspaceId) {

        return asyncTemplate.nonTransaction(connection -> {
            // Empty filters means "count all" - no filter conditions
            Optional<String> filterConditionsOpt = CollectionUtils.isEmpty(filters)
                    ? Optional.empty()
                    : FilterQueryBuilder.toAnalyticsDbFilters(filters, FilterStrategy.DATASET_ITEM);

            // Use StringTemplate to generate query with optional filter conditions
            var template = new ST(COUNT_ITEMS);
            filterConditionsOpt.ifPresent(filterConditions -> template.add("dataset_item_filters", filterConditions));
            String countQuery = template.render();

            var statement = connection.createStatement(countQuery)
                    .bind("dataset_id", datasetId.toString())
                    .bind("version_id", versionId.toString())
                    .bind("workspace_id", workspaceId);

            // Bind filter parameters (only if filters exist)
            if (CollectionUtils.isNotEmpty(filters)) {
                statement = FilterQueryBuilder.bind(statement, filters, FilterStrategy.DATASET_ITEM);
            }

            return Flux.from(statement.execute())
                    .flatMap(result -> result.map((row, metadata) -> row.get("count", Long.class)))
                    .next()
                    .defaultIfEmpty(0L);
        });
    }

    @Override
    @WithSpan
    public Mono<Long> countRowsInVersion(@NonNull UUID datasetId, @NonNull UUID versionId,
            @NonNull Set<UUID> excludedIds, List<DatasetItemFilter> excludeFilters,
            @NonNull String workspaceId) {

        return asyncTemplate.nonTransaction(connection -> {
            Optional<String> filterConditionsOpt = CollectionUtils.isEmpty(excludeFilters)
                    ? Optional.empty()
                    : FilterQueryBuilder.toAnalyticsDbFilters(excludeFilters, FilterStrategy.DATASET_ITEM);

            ST template = getSTWithLogComment(COUNT_ROWS_IN_VERSION, "count_rows_in_version", workspaceId, "",
                    datasetId);
            filterConditionsOpt.ifPresent(filterConditions -> template.add("exclude_filters", filterConditions));
            if (CollectionUtils.isNotEmpty(excludedIds)) {
                template.add("exclude_ids", true);
            }
            String countQuery = template.render();

            var statement = connection.createStatement(countQuery)
                    .bind("dataset_id", datasetId.toString())
                    .bind("version_id", versionId.toString())
                    .bind("workspace_id", workspaceId);

            if (CollectionUtils.isNotEmpty(excludedIds)) {
                String[] excludedIdStrings = excludedIds.stream()
                        .map(UUID::toString)
                        .toArray(String[]::new);
                statement.bind("excluded_ids", excludedIdStrings);
            }

            if (CollectionUtils.isNotEmpty(excludeFilters)) {
                statement = FilterQueryBuilder.bind(statement, excludeFilters, FilterStrategy.DATASET_ITEM);
            }

            return Flux.from(statement.execute())
                    .flatMap(result -> result.map((row, metadata) -> row.get("count", Long.class)))
                    .next()
                    .defaultIfEmpty(0L);
        });
    }

    /**
     * Counts items by their IDs in a specific version.
     * Used to determine how many of the requested IDs actually exist before deletion.
     */
    private Mono<Long> countItemsByIds(UUID datasetId, UUID versionId, Set<UUID> itemIds, String workspaceId) {
        return asyncTemplate.nonTransaction(connection -> {
            var template = new ST(COUNT_ITEMS);
            template.add("item_ids", true); // Enable item_ids condition
            String countQuery = template.render();

            var statement = connection.createStatement(countQuery)
                    .bind("dataset_id", datasetId.toString())
                    .bind("version_id", versionId.toString())
                    .bind("workspace_id", workspaceId)
                    .bind("item_ids", itemIds.toArray(UUID[]::new));

            return Flux.from(statement.execute())
                    .flatMap(result -> result.map((row, metadata) -> row.get("count", Long.class)))
                    .next()
                    .defaultIfEmpty(0L);
        });
    }

    /**
     * Dataset item version rows streamed as JSONEachRow. Replaced an R2DBC insert that bound 17 named
     * parameters per row plus 5 shared ones. See {@link DatasetItemVersionJsonRowMapper} for the
     * per-column notes.
     *
     * <p>The R2DBC template carries no {@code log_comment}; one is supplied here because the helper
     * requires it, which also makes the two paths comparable in {@code system.query_log}.
     */
    private Mono<Long> insertItemsJsonEachRow(UUID datasetId, UUID newVersionId, List<DatasetItem> items,
            String workspaceId, String userName) {

        // Everything here is deferred to subscription. The R2DBC path gets that from
        // asyncTemplate.nonTransaction's lambda and DatasetItemDAO from makeMonoContextAware's; this
        // path calls the helper directly, so without the defer both lines below would run at assembly
        // -- leaking a segment whenever the publisher is assembled and never subscribed, parenting it
        // to whatever Context.current() happened to be at assembly time, and reusing one Segment
        // across a resubscription.
        return Mono.defer(() -> {
            // One instant for the whole batch, resolved before serialization: the helper re-runs the
            // mapper on every attempt, so a per-row Instant.now() would give a retried row different
            // timestamp bytes under the same id. Inside the defer so a resubscription gets its own.
            Instant nowForBatch = Instant.now();
            // The R2DBC path opens and closes this segment, so without it a v2 insert vanishes from the
            // dataset-item instrumentation stream rather than showing as fast.
            Segment segment = startSegment(DATASET_ITEM_VERSIONS, CLICKHOUSE, "insert_delta_items");

            return jsonBulkInsert.insert(
                    DATASET_ITEM_VERSIONS,
                    getLogComment("insert_delta_items", workspaceId, userName, items.size()),
                    items,
                    item -> DatasetItemVersionJsonRowMapper.toJsonRow(
                            item, datasetId, newVersionId, workspaceId, userName, nowForBatch))
                    .doOnError(e -> log.error("Batch insert items failed for dataset '{}', version '{}'",
                            datasetId, newVersionId, e))
                    .doFinally(signalType -> endSegment(segment));
        });
    }

    /**
     * Formats an Instant for ClickHouse DateTime64(9, 'UTC'). The R2DBC path renders FORMAT Values, whose
     * parser rejects the ISO 'Z' suffix -- so it is stripped here. The JSONEachRow path has no such
     * constraint (its insert sets date_time_input_format=best_effort) and writes Instant.toString()
     * directly, which is why this stayed private to the binder rather than becoming shared.
     */
    private static String formatTimestamp(Instant timestamp) {
        if (timestamp == null) {
            return Instant.now().toString().replace("Z", "");
        }
        return timestamp.toString().replace("Z", "");
    }

    private static String base64Encode(String value) {
        return Base64.getEncoder().encodeToString(value.getBytes(StandardCharsets.UTF_8));
    }

    @Override
    @WithSpan
    public Mono<UUID> resolveDatasetIdFromItemId(@NonNull UUID datasetItemId) {
        log.debug("Resolving dataset ID for item '{}'", datasetItemId);

        return asyncTemplate.nonTransaction(connection -> {
            var statement = connection.createStatement(RESOLVE_DATASET_ID_FROM_ITEM_ID)
                    .bind("datasetItemId", datasetItemId.toString());

            Segment segment = startSegment(DATASET_ITEM_VERSIONS, CLICKHOUSE, "resolve_dataset_id_from_item_id");

            return makeMonoContextAware((userName, workspaceId) -> {
                statement.bind("workspace_id", workspaceId);

                return Flux.from(statement.execute())
                        .flatMap(result -> result
                                .map((row, rowMetadata) -> UUID.fromString(row.get("dataset_id", String.class))))
                        .next()
                        .doOnSuccess(datasetId -> {
                            if (datasetId != null) {
                                log.debug("Resolved dataset '{}' for item '{}'", datasetId, datasetItemId);
                            } else {
                                log.debug("No dataset found for item '{}'", datasetItemId);
                            }
                        })
                        .doFinally(signalType -> endSegment(segment));
            });
        });
    }

    @Override
    @WithSpan
    public Mono<List<UUID>> resolveDatasetIdsFromItemIds(@NonNull Set<UUID> datasetItemIds) {
        if (datasetItemIds.isEmpty()) {
            log.debug("Empty dataset_item_ids set provided, returning empty list");
            return Mono.just(List.of());
        }

        log.debug("Resolving dataset IDs from '{}' item IDs", datasetItemIds.size());

        return asyncTemplate.nonTransaction(connection -> {
            var statement = connection.createStatement(RESOLVE_DATASET_ID_FROM_ITEM_IDS)
                    .bind("datasetItemIds", datasetItemIds.stream()
                            .map(UUID::toString)
                            .toArray(String[]::new));

            Segment segment = startSegment(DATASET_ITEM_VERSIONS, CLICKHOUSE, "resolve_dataset_id_from_item_ids");

            return makeMonoContextAware((userName, workspaceId) -> {
                statement.bind("workspace_id", workspaceId);

                return Flux.from(statement.execute())
                        .flatMap(result -> result
                                .map((row, rowMetadata) -> UUID.fromString(row.get("dataset_id", String.class))))
                        .collectList()
                        .doOnSuccess(datasetIds -> log.debug("Resolved '{}' dataset(s) from '{}' item IDs",
                                datasetIds.size(), datasetItemIds.size()))
                        .doFinally(signalType -> endSegment(segment));
            });
        });
    }

    @Override
    @WithSpan
    public Mono<DatasetItem> getItemByDatasetItemId(@NonNull UUID datasetId, @NonNull UUID versionId,
            @NonNull UUID datasetItemId) {
        log.debug("Getting item by dataset_item_id '{}' from dataset '{}' version '{}'", datasetItemId, datasetId,
                versionId);

        // Use the batch method with a single item for consistency
        return getItemsByDatasetItemIds(datasetId, versionId, Set.of(datasetItemId)).next();
    }

    @WithSpan
    private Flux<DatasetItem> getItemsByDatasetItemIds(@NonNull UUID datasetId, @NonNull UUID versionId,
            @NonNull Set<UUID> datasetItemIds) {
        if (datasetItemIds.isEmpty()) {
            return Flux.empty();
        }

        log.debug("Getting '{}' items by dataset_item_ids from dataset '{}' version '{}'", datasetItemIds.size(),
                datasetId, versionId);

        return asyncTemplate.stream(connection -> {
            var statement = connection.createStatement(SELECT_ITEMS_BY_DATASET_ITEM_IDS)
                    .bind("datasetId", datasetId.toString())
                    .bind("versionId", versionId.toString())
                    .bind("datasetItemIds", datasetItemIds.toArray(UUID[]::new));

            Segment segment = startSegment(DATASET_ITEM_VERSIONS, CLICKHOUSE, "get_items_by_dataset_item_ids");

            return makeFluxContextAware(bindWorkspaceIdToFlux(statement))
                    .doFinally(signalType -> endSegment(segment))
                    .flatMap(result -> result
                            .map(this::mapVersionedItemToDatasetItem));
        });
    }

    private DatasetItem mapVersionedItemToDatasetItem(io.r2dbc.spi.Row row, io.r2dbc.spi.RowMetadata rowMetadata) {
        // Map data field - stored as Map<String, String> in ClickHouse
        Map<String, JsonNode> data = Optional.ofNullable(row.get("data", Map.class))
                .filter(m -> !m.isEmpty())
                .map(value -> (Map<String, String>) value)
                .stream()
                .map(Map::entrySet)
                .flatMap(Collection::stream)
                .collect(Collectors.toMap(
                        Map.Entry::getKey,
                        entry -> getJsonNodeFromStringWithFallback(entry.getValue())));

        UUID id = UUID.fromString(row.get("id", String.class));
        return DatasetItem.builder()
                .id(id)
                .datasetItemId(id)
                .datasetId(UUID.fromString(row.get("dataset_id", String.class)))
                .data(data.isEmpty() ? null : data)
                .description(DatasetItemResultMapper.getDescription(row, rowMetadata))
                .source(Optional.ofNullable(row.get("source", String.class))
                        .map(com.comet.opik.api.DatasetItemSource::fromString)
                        .orElse(null))
                .traceId(Optional.ofNullable(row.get("trace_id", String.class))
                        .filter(s -> !s.isBlank())
                        .map(UUID::fromString)
                        .orElse(null))
                .spanId(Optional.ofNullable(row.get("span_id", String.class))
                        .filter(s -> !s.isBlank())
                        .map(UUID::fromString)
                        .orElse(null))
                .tags(Optional.ofNullable(row.get("tags", String[].class))
                        .map(java.util.Arrays::asList)
                        .map(Set::copyOf)
                        .orElse(null))
                .evaluators(DatasetItemResultMapper.getEvaluators(row, rowMetadata))
                .executionPolicy(DatasetItemResultMapper.getExecutionPolicy(row, rowMetadata))
                .createdAt(DatasetItemResultMapper.nullIfEpoch(row.get("created_at", Instant.class)))
                .lastUpdatedAt(DatasetItemResultMapper.nullIfEpoch(row.get("last_updated_at", Instant.class)))
                .createdBy(row.get("created_by", String.class))
                .lastUpdatedBy(row.get("last_updated_by", String.class))
                .build();
    }

    private Mono<Set<Column>> getColumns(UUID datasetId, String versionId) {
        log.debug("Getting columns for dataset '{}', version '{}'", datasetId, versionId);

        return asyncTemplate.nonTransaction(connection -> {
            var statement = connection.createStatement(SELECT_COLUMNS_BY_VERSION)
                    .bind("datasetId", datasetId.toString())
                    .bind("versionId", versionId);

            Segment segment = startSegment(DATASET_ITEM_VERSIONS, CLICKHOUSE, "get_columns_by_version");

            return makeMonoContextAware((userName, workspaceId) -> {
                statement.bind("workspace_id", workspaceId);

                return Flux.from(statement.execute())
                        .flatMap(result -> DatasetItemResultMapper.mapColumns(result, "data"))
                        .next()
                        .defaultIfEmpty(Set.of())
                        .doFinally(signalType -> endSegment(segment));
            });
        });
    }

    @Override
    @WithSpan
    public Mono<DatasetItem> getItemById(@NonNull UUID id) {
        return getItemById(id, null);
    }

    @Override
    @WithSpan
    public Mono<DatasetItem> getItemById(@NonNull UUID id, UUID datasetVersionId) {
        log.debug("Getting item by ID '{}', version '{}'", id, datasetVersionId);

        var template = TemplateUtils.newST(SELECT_ITEM_BY_ID);
        if (datasetVersionId != null) {
            template.add("dataset_version_id", true);
        }
        var query = template.render();

        return asyncTemplate.nonTransaction(connection -> {
            var statement = connection.createStatement(query)
                    .bind("id", id.toString());

            if (datasetVersionId != null) {
                statement.bind("dataset_version_id", datasetVersionId.toString());
            }

            Segment segment = startSegment(DATASET_ITEM_VERSIONS, CLICKHOUSE, "get_item_by_id");

            return makeMonoContextAware((userName, workspaceId) -> {
                statement.bind("workspace_id", workspaceId);

                return Flux.from(statement.execute())
                        .flatMap(result -> result
                                .map(this::mapVersionedItemToDatasetItem))
                        .next()
                        .doOnSuccess(item -> {
                            if (item != null) {
                                log.debug("Found item by ID '{}', version '{}'", id, datasetVersionId);
                            } else {
                                log.debug("Item not found by ID '{}', version '{}'", id, datasetVersionId);
                            }
                        })
                        .doFinally(signalType -> endSegment(segment));
            });
        });
    }

    @Override
    @WithSpan
    public Mono<List<WorkspaceAndResourceId>> getDatasetItemWorkspace(@NonNull Set<UUID> datasetItemRowIds) {
        if (datasetItemRowIds.isEmpty()) {
            return Mono.just(List.of());
        }

        log.debug("Getting workspace IDs for '{}' dataset item row IDs", datasetItemRowIds.size());

        return asyncTemplate.nonTransaction(connection -> {
            var statement = connection.createStatement(SELECT_DATASET_WORKSPACE_ITEMS_BY_ROW_IDS)
                    .bind("datasetItemRowIds", datasetItemRowIds.toArray(UUID[]::new));

            Segment segment = startSegment(DATASET_ITEM_VERSIONS, CLICKHOUSE, "get_dataset_item_workspace");

            return Flux.from(statement.execute())
                    .flatMap(result -> result.map((row, rowMetadata) -> new WorkspaceAndResourceId(
                            row.get("workspace_id", String.class),
                            UUID.fromString(row.get("id", String.class)))))
                    .collectList()
                    .doFinally(signalType -> endSegment(segment));
        });
    }

    @Override
    @WithSpan
    public Flux<DatasetItemPolicyEntry> getExecutionPoliciesByDatasetItemIds(
            @NonNull Set<UUID> datasetItemIds,
            @NonNull Set<UUID> datasetVersionIds) {
        if (datasetItemIds.isEmpty() || datasetVersionIds.isEmpty()) {
            return Flux.empty();
        }

        return asyncTemplate.stream(connection -> {
            var statement = connection.createStatement(SELECT_EXECUTION_POLICIES_BY_DATASET_ITEM_IDS)
                    .bind("datasetItemIds", datasetItemIds.toArray(UUID[]::new))
                    .bind("datasetVersionIds", datasetVersionIds.toArray(UUID[]::new));

            Segment segment = startSegment(DATASET_ITEM_VERSIONS, CLICKHOUSE,
                    "get_execution_policies_by_dataset_item_ids");

            return makeFluxContextAware(bindWorkspaceIdToFlux(statement))
                    .doFinally(signalType -> endSegment(segment))
                    .flatMap(result -> result.map((row, rowMetadata) -> {
                        var datasetItemId = UUID.fromString(row.get("id", String.class));
                        var versionId = UUID.fromString(row.get("dataset_version_id", String.class));
                        var policy = ExecutionPolicyMapper.fromJson(row.get("execution_policy", String.class));
                        return new DatasetItemPolicyEntry(versionId, datasetItemId, policy);
                    }))
                    .filter(entry -> entry.policy() != null);
        });
    }

    @Override
    @WithSpan
    public Mono<ProjectStats> getExperimentItemsStats(
            @NonNull UUID datasetId,
            @NonNull UUID versionId,
            @NonNull Set<UUID> experimentIds,
            List<ExperimentsComparisonFilter> filters) {
        log.info("Getting experiment items stats for dataset '{}', version '{}', experiments '{}' with filters '{}'",
                datasetId, versionId, experimentIds, filters);

        return Mono.deferContextual(ctx -> {
            String workspaceId = ctx.get(RequestContext.WORKSPACE_ID);

            var aggregationCriteria = AggregationBranchCountsCriteria.builder()
                    .datasetId(datasetId)
                    .experimentIds(experimentIds)
                    .build();
            var targetProjectIdsMono = getTargetProjectIds(workspaceId, datasetId, experimentIds);
            var branchCountsMono = getAggregationBranchCounts(aggregationCriteria);

            return Mono.zip(targetProjectIdsMono, branchCountsMono)
                    .flatMap(preQueryResults -> {
                        var targetProjectIds = preQueryResults.getT1();
                        var counts = preQueryResults.getT2();

                        boolean hasAggregated = counts.hasAggregated();
                        boolean hasRaw = counts.hasRaw();

                        var template = getSTWithLogComment(
                                SELECT_DATASET_ITEM_VERSIONS_WITH_EXPERIMENT_ITEMS_STATS,
                                "get_dataset_item_versions_with_experiment_items_stats", workspaceId, "",
                                "dataset_id=%s, version_id=%s, experiment_ids=%s, filters=%s".formatted(datasetId,
                                        versionId, experimentIds.size(), CollectionUtils.size(filters)));
                        addTracesPartitionedFlag(template);
                        addSpanWeeksBound(template);

                        if (CollectionUtils.isNotEmpty(experimentIds)) {
                            template.add("experiment_ids", true);
                        }

                        template.add("has_aggregated", hasAggregated);
                        template.add("has_raw", hasRaw);

                        applyFiltersToTemplate(template, filters);

                        if (CollectionUtils.isNotEmpty(targetProjectIds)) {
                            template.add("has_target_projects", true);
                        }

                        String sql = template.render();

                        return asyncTemplate.nonTransaction(connection -> {
                            Statement statement = connection.createStatement(sql);
                            bindStatementParameters(statement, datasetId, versionId, experimentIds, filters);

                            if (CollectionUtils.isNotEmpty(targetProjectIds)) {
                                statement.bind("target_project_ids", targetProjectIds.toArray(UUID[]::new));
                            }

                            return makeFluxContextAware(bindWorkspaceIdToFlux(statement))
                                    .flatMap(result -> result.map(
                                            (row, rowMetadata) -> com.comet.opik.domain.stats.StatsMapper
                                                    .mapExperimentItemsStats(row)))
                                    .singleOrEmpty();
                        });
                    });
        })
                .doOnError(error -> log.error("Failed to get experiment items stats", error));
    }

    private void applyFiltersToTemplate(ST template, List<ExperimentsComparisonFilter> filters) {
        Optional.ofNullable(filters)
                .ifPresent(filtersParam -> {
                    FilterQueryBuilder.toAnalyticsDbFilters(filtersParam,
                            com.comet.opik.domain.filter.FilterStrategy.EXPERIMENT_ITEM)
                            .ifPresent(experimentItemFilters -> template.add("experiment_item_filters",
                                    experimentItemFilters));

                    FilterQueryBuilder.toAnalyticsDbFilters(filtersParam,
                            com.comet.opik.domain.filter.FilterStrategy.FEEDBACK_SCORES)
                            .ifPresent(feedbackScoresFilters -> template.add("feedback_scores_filters",
                                    feedbackScoresFilters));

                    FilterQueryBuilder.toAnalyticsDbFilters(filtersParam,
                            com.comet.opik.domain.filter.FilterStrategy.FEEDBACK_SCORES_IS_EMPTY)
                            .ifPresent(feedbackScoresEmptyFilters -> template.add("feedback_scores_empty_filters",
                                    feedbackScoresEmptyFilters));

                    FilterQueryBuilder.toAnalyticsDbFilters(filtersParam,
                            com.comet.opik.domain.filter.FilterStrategy.DATASET_ITEM)
                            .ifPresent(datasetItemFilters -> template.add("dataset_item_filters",
                                    datasetItemFilters));

                    FilterQueryBuilder.toAnalyticsDbFilters(filtersParam,
                            com.comet.opik.domain.filter.FilterStrategy.FEEDBACK_SCORES_AGGREGATED)
                            .ifPresent(feedbackScoresAggFilters -> template.add("feedback_scores_filters_agg",
                                    feedbackScoresAggFilters));

                    FilterQueryBuilder.toAnalyticsDbFilters(filtersParam,
                            com.comet.opik.domain.filter.FilterStrategy.FEEDBACK_SCORES_AGGREGATED_IS_EMPTY)
                            .ifPresent(feedbackScoresAggEmptyFilters -> template.add(
                                    "feedback_scores_empty_filters_agg", feedbackScoresAggEmptyFilters));
                });
    }

    private void bindStatementParameters(Statement statement, UUID datasetId, UUID versionId, Set<UUID> experimentIds,
            List<ExperimentsComparisonFilter> filters) {
        statement.bind("datasetId", datasetId);
        statement.bind("versionId", versionId);
        if (CollectionUtils.isNotEmpty(experimentIds)) {
            statement.bind("experiment_ids", experimentIds.toArray(UUID[]::new));
        }

        Optional.ofNullable(filters)
                .ifPresent(filtersParam -> {
                    FilterQueryBuilder.bind(statement, filtersParam,
                            com.comet.opik.domain.filter.FilterStrategy.EXPERIMENT_ITEM);
                    FilterQueryBuilder.bind(statement, filtersParam,
                            com.comet.opik.domain.filter.FilterStrategy.FEEDBACK_SCORES);
                    FilterQueryBuilder.bind(statement, filtersParam,
                            com.comet.opik.domain.filter.FilterStrategy.FEEDBACK_SCORES_IS_EMPTY);
                    FilterQueryBuilder.bind(statement, filtersParam,
                            com.comet.opik.domain.filter.FilterStrategy.DATASET_ITEM);
                    FilterQueryBuilder.bind(statement, filtersParam,
                            com.comet.opik.domain.filter.FilterStrategy.FEEDBACK_SCORES_AGGREGATED);
                    FilterQueryBuilder.bind(statement, filtersParam,
                            com.comet.opik.domain.filter.FilterStrategy.FEEDBACK_SCORES_AGGREGATED_IS_EMPTY);
                });
    }

    @Override
    public Mono<Long> deleteItemsFromVersion(UUID datasetId, UUID versionId, String workspaceId) {
        log.debug("Deleting items from version '{}' for dataset '{}' in workspace '{}'", versionId, datasetId,
                workspaceId);

        return asyncTemplate.nonTransaction(connection -> {
            var statement = connection.createStatement(DELETE_ITEMS_FROM_VERSION_MIGRATION)
                    .bind("workspaceId", workspaceId)
                    .bind("datasetId", datasetId.toString())
                    .bind("versionId", versionId.toString());

            Segment segment = startSegment(DATASET_ITEM_VERSIONS, CLICKHOUSE, "delete_items_from_version_migration");

            return Flux.from(statement.execute())
                    .flatMap(result -> Mono.from(result.getRowsUpdated()))
                    .next()
                    .defaultIfEmpty(0L)
                    .doOnSuccess(count -> log.debug("Deleted '{}' items from version '{}'", count, versionId))
                    .doFinally(signalType -> endSegment(segment));
        });
    }

    @Override
    public Mono<Long> copyItemsFromLegacy(UUID datasetId, UUID versionId, String workspaceId) {
        log.debug("Copying items from legacy table for dataset '{}' to version '{}' in workspace '{}'", datasetId,
                versionId, workspaceId);

        return asyncTemplate.nonTransaction(connection -> {
            var statement = connection.createStatement(COPY_ITEMS_FROM_LEGACY)
                    .bind("workspaceId", workspaceId)
                    .bind("versionId", versionId.toString())
                    .bind("datasetId", datasetId.toString());

            Segment segment = startSegment(DATASET_ITEM_VERSIONS, CLICKHOUSE, "copy_items_from_legacy");

            return Flux.from(statement.execute())
                    .flatMap(result -> Mono.from(result.getRowsUpdated()))
                    .next()
                    .defaultIfEmpty(0L)
                    .doOnSuccess(count -> log.debug("Copied '{}' items from legacy table for dataset '{}'", count,
                            datasetId))
                    .doFinally(signalType -> endSegment(segment));
        });
    }

    @Override
    public Mono<Long> countItemsInVersion(UUID datasetId, UUID versionId, String workspaceId) {
        log.debug("Counting items in version '{}' for dataset '{}' in workspace '{}'", versionId, datasetId,
                workspaceId);

        return asyncTemplate.nonTransaction(connection -> {
            var statement = connection.createStatement(COUNT_ITEMS_IN_VERSION)
                    .bind("workspaceId", workspaceId)
                    .bind("datasetId", datasetId.toString())
                    .bind("versionId", versionId.toString());

            Segment segment = startSegment(DATASET_ITEM_VERSIONS, CLICKHOUSE, "count_items_in_version");

            return Flux.from(statement.execute())
                    .flatMap(result -> result.map((row, rowMetadata) -> row.get("count", Long.class)))
                    .next()
                    .defaultIfEmpty(0L)
                    .doOnSuccess(count -> log.debug("Counted '{}' items in version '{}'", count, versionId))
                    .doFinally(signalType -> endSegment(segment));
        });
    }

    @Override
    public Flux<DatasetVersionItemsCount> countItemsInVersionsBatch(List<DatasetVersionInfo> versions) {
        if (versions.isEmpty()) {
            log.debug("No versions to count items for");
            return Flux.empty();
        }

        log.debug("Counting items for '{}' versions in batch", versions.size());

        // Build the tuple IN clause to match ClickHouse ordering key
        // Format: ('workspace1', 'dataset1', 'version1'), ('workspace2', 'dataset2', 'version2'), ...
        String versionTuples = versions.stream()
                .map(v -> "('" + v.workspaceId() + "', '" + v.datasetId() + "', '" + v.versionId() + "')")
                .collect(Collectors.joining(", "));

        String query = COUNT_ITEMS_IN_VERSIONS_BATCH.replace("<version_tuples>", versionTuples);

        Segment segment = startSegment(DATASET_ITEM_VERSIONS, CLICKHOUSE, "count_items_in_versions_batch");

        return asyncTemplate.stream(connection -> {
            var statement = connection.createStatement(query);

            // Note: We don't use bindWorkspaceIdToFlux here because workspace_id is explicitly
            // included in the query tuples. This is a cross-workspace migration query.
            return Flux.from(statement.execute())
                    .doFinally(signalType -> endSegment(segment))
                    .flatMap(result -> result.map((row, rowMetadata) -> {
                        UUID versionId = Optional.ofNullable(row.get("dataset_version_id", String.class))
                                .map(UUID::fromString)
                                .orElseThrow(() -> new IllegalStateException("dataset_version_id cannot be null"));
                        long count = Optional.ofNullable(row.get("count", Long.class))
                                .orElse(0L);
                        return DatasetVersionItemsCount.builder()
                                .versionId(versionId)
                                .count(count)
                                .build();
                    }));
        })
                .collectList()
                .doOnSuccess(itemCounts -> log.debug("Completed counting items for '{}' versions", itemCounts.size()))
                .flatMapMany(Flux::fromIterable);
    }

    /**
     * Conditionally enables the push-top-limit optimization on the dataset items + experiment
     * items query, returning whether it was applied so the caller can bind
     * {@code top_limit}/{@code top_offset} parameters accordingly.
     *
     * <p>There are two independent forms, one per branch; they are mutually exclusive because each
     * requires its own branch to be the only one present.
     *
     * <p><b>Aggregated branch ({@code push_top_limit}).</b> It wraps the result page in a
     * {@code top_dataset_items} CTE that
     * pre-resolves the page's {@code dataset_item_id}s, so the IN filter on
     * {@code dataset_item_id} can prune both the EIA outer scan and the
     * {@code dataset_items_aggr_resolved} dedup CTE via the existing minmax / bloom_filter
     * skip indexes.
     *
     * <p>Aggregated-branch filters are folded into the Top-N CTE before its {@code LIMIT}:
     * <ul>
     *     <li>EIA-only filters ({@code experiment_item_filters},
     *         {@code feedback_scores_filters_agg}, {@code feedback_scores_empty_filters_agg})
     *         are inlined directly.</li>
     *     <li>{@code dataset_item_filters} drives a slim {@code dataset_items_filtered_ids}
     *         CTE; its ID set feeds the Top-N CTE via {@code arrayJoin([id, row_id]) IN}.</li>
     * </ul>
     *
     * <p>The optimization is skipped when:
     * <ul>
     *     <li>The query is not on the aggregated-only branch ({@code !hasAggregated || hasRaw}).</li>
     *     <li>Search is active — search references {@code di.data} and forces post-DI placement,
     *         which was measured as a net regression in that placement.</li>
     *     <li>Sort requires DI fields and any filter is present — the post-DI Top-N CTE
     *         doesn't fold filters; folding them there duplicates the outer JOIN+GROUP BY.</li>
     *     <li>The supplied sorting field is unsupported by
     *         {@link SortingFactoryDatasets#supportsPushTopLimit}.</li>
     * </ul>
     *
     * <p><b>Raw branch ({@code push_top_limit_raw}).</b> Same idea, sourced from
     * {@code experiment_items} instead of {@code experiment_item_aggregates}. It matters more here:
     * without it the raw branch materialises the whole experiment on every page — it dedups every
     * trace, aggregates every span, and only applies {@code LIMIT/OFFSET} after
     * {@code GROUP BY u.id} over all items. The CTE's ids prune {@code experiment_items_scope} and,
     * decisively, {@code experiment_items_trace_scope}, which is what bounds the {@code traces},
     * {@code spans}, {@code feedback_scores} and {@code comments} reads.
     *
     * <p><b>It pages on {@code stable_dataset_item_id}, not on the raw {@code ei.dataset_item_id}.</b> The
     * outer query groups and orders by the stable id, so a CTE that paged the raw column would disagree with
     * it for legacy rows (pre-OPIK-4518, where {@code ei.dataset_item_id} holds a per-version
     * {@code dataset_item_versions.id}): two raw ids resolving to one stable id would take two slots on the
     * page and yield one output row, and the two orderings would select different slices. So the CTE resolves
     * through {@code lookup_div} exactly as {@code experiment_items_scope} does, groups by the stable id, and
     * then emits the underlying raw ids via {@code groupUniqArray}/{@code arrayJoin} — the downstream
     * predicate stays {@code ei.dataset_item_id IN (...)}, which is the form the index pruning needs.
     *
     * <p>Its guard is <b>stricter</b> than the aggregated one, and deliberately not the same test:
     * <ul>
     *     <li><b>No filters at all.</b> The aggregated Top-N CTE folds filters in before its
     *         {@code LIMIT}. The raw one cannot do so cheaply — raw filters resolve through
     *         {@code traces} / {@code feedback_scores} / {@code dataset_item_versions}, i.e. the
     *         very scans being avoided. Taking the top N ids and filtering afterwards would drop
     *         rows that belong on the page, so filters disable it outright.</li>
     *     <li><b>Sorting only by {@code id}, or not at all.</b>
     *         {@link SortingFactoryDatasets#supportsPushTopLimit} whitelists columns that exist on
     *         {@code experiment_item_aggregates} (duration, cost, usage, feedback scores, input /
     *         output / metadata); none of them exists on {@code experiment_items}, so that
     *         whitelist cannot be reused here. {@code id} is the one field the raw CTE can order
     *         by on its own, and it is the ordering key of the outer query.</li>
     * </ul>
     *
     * <p>Sets {@code push_top_limit}, {@code top_sorting} and {@code push_top_needs_div}, or
     * {@code push_top_limit_raw} and {@code top_sorting_raw}, as appropriate.
     *
     * @return {@code true} when either form was applied to the template, {@code false} otherwise.
     */
    private boolean applyPushTopLimit(ST template, DatasetItemSearchCriteria criteria,
            boolean hasAggregated, boolean hasRaw) {
        boolean hasSortingFields = CollectionUtils.isNotEmpty(criteria.sortingFields());
        boolean hasFilters = CollectionUtils.isNotEmpty(criteria.filters());
        boolean hasSearch = StringUtils.isNotBlank(criteria.search());
        boolean requiresDatasetItemVersionJoinForSort = hasSortingFields
                && sortingFactory.pushTopLimitNeedsDivJoin(criteria.sortingFields());
        boolean pushTopLimit = hasAggregated && !hasRaw
                && !hasSearch
                && !(requiresDatasetItemVersionJoinForSort && hasFilters)
                && (!hasSortingFields
                        || sortingFactory.supportsPushTopLimit(criteria.sortingFields()));

        if (pushTopLimit) {
            applyAggregatedTopLimit(template, criteria, hasSortingFields, requiresDatasetItemVersionJoinForSort);
            return true;
        }

        boolean pushTopLimitRaw = hasRaw && !hasAggregated
                && !hasSearch
                && !hasFilters
                && (!hasSortingFields || isRawPushableSorting(criteria.sortingFields()));

        if (pushTopLimitRaw) {
            applyRawTopLimit(template, criteria, hasSortingFields);
        }
        return pushTopLimitRaw;
    }

    private void applyAggregatedTopLimit(ST template, DatasetItemSearchCriteria criteria, boolean hasSortingFields,
            boolean requiresDatasetItemVersionJoinForSort) {
        template.add("push_top_limit", true);
        if (hasSortingFields) {
            template.add("top_sorting", buildTopItemsSorting(criteria.sortingFields()));
            if (requiresDatasetItemVersionJoinForSort) {
                template.add("push_top_needs_div", true);
            }
        }
    }

    private void applyRawTopLimit(ST template, DatasetItemSearchCriteria criteria, boolean hasSortingFields) {
        template.add("push_top_limit_raw", true);
        if (hasSortingFields) {
            // stable_dataset_item_id, not the raw column: it is what the outer query orders by.
            template.add("top_sorting_raw", "stable_dataset_item_id %s"
                    .formatted(rawSortDirection(criteria.sortingFields().getFirst())));
        }
    }

    /**
     * The raw Top-N CTE only sees {@code experiment_items} plus the {@code lookup_div} resolution, so the one
     * outer-query-visible column it can order by is {@code stable_dataset_item_id}. A single sort on
     * {@code id} is pushable and nothing else is.
     */
    private boolean isRawPushableSorting(List<SortingField> sortingFields) {
        return sortingFields.size() == 1
                && SortableFields.ID.equals(sortingFields.getFirst().field());
    }

    /**
     * Mirrors {@code SortingQueryBuilder.getDirection}, which defaults a null direction to ASC — the
     * CTE's ordering must match the outer {@code ORDER BY} exactly or the page is the wrong slice.
     */
    private String rawSortDirection(SortingField sortingField) {
        return sortingField.direction() != null
                ? sortingField.direction().name()
                : Direction.ASC.name();
    }

    /**
     * Builds the ORDER BY expression for the top_dataset_items CTE.
     * Maps outer query field names to CTE-context expressions using experiment_item_aggregates (eia_t)
     * and optionally dataset_items_aggr_resolved (di_t).
     */
    private String buildTopItemsSorting(List<SortingField> sortingFields) {
        String primarySort = sortingFields.stream()
                .map(sf -> {
                    String expr = getTopSortExpression(sf);
                    String dir = sf.direction() != null ? sf.direction().name() : "ASC";
                    return expr + " " + dir;
                })
                .collect(Collectors.joining(", "));
        return primarySort
                + ", eia_t.dataset_item_id DESC";
    }

    private String getTopSortExpression(SortingField sf) {
        String field = sf.field();

        if ("id".equals(field)) {
            return "eia_t.dataset_item_id";
        }
        if ("description".equals(field)) {
            return "any(di_t.description)";
        }
        if ("tags".equals(field)) {
            return "any(di_t.tags)";
        }
        if ("created_at".equals(field)) {
            return "any(di_t.item_created_at)";
        }
        if ("last_updated_at".equals(field)) {
            return "any(di_t.item_last_updated_at)";
        }
        if ("created_by".equals(field)) {
            return "any(di_t.item_created_by)";
        }
        if ("last_updated_by".equals(field)) {
            return "any(di_t.item_last_updated_by)";
        }
        if ("duration".equals(field)) {
            return "avg(eia_t.duration)";
        }
        if ("total_estimated_cost".equals(field)) {
            return "avg(eia_t.total_estimated_cost)";
        }
        if (field.startsWith("data.")) {
            return "any(di_t.data)[:%s]".formatted(sf.bindKey());
        }
        if (field.startsWith("usage.")) {
            return "avgMap(eia_t.usage)[:%s]".formatted(sf.bindKey());
        }
        if (field.startsWith("feedback_scores.")) {
            return "avgMap(eia_t.feedback_scores)[:%s]".formatted(sf.bindKey());
        }
        if (field.startsWith("input.")) {
            return "JSONExtractRaw(argMax(eia_t.input, eia_t.id), :%s)".formatted(sf.bindKey());
        }
        if (field.startsWith("output.")) {
            return "JSONExtractRaw(argMax(eia_t.output, eia_t.id), :%s)".formatted(sf.bindKey());
        }
        if (field.startsWith("metadata.")) {
            return "JSONExtractRaw(argMax(eia_t.metadata, eia_t.id), :%s)".formatted(sf.bindKey());
        }

        // Fallback — should not happen if supportsPushTopLimit is checked first
        return "eia_t.dataset_item_id";
    }

}
