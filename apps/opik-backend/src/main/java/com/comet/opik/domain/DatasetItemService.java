package com.comet.opik.domain;

import com.comet.opik.api.Dataset;
import com.comet.opik.api.DatasetExperimentItemStreamRequest;
import com.comet.opik.api.DatasetIdentifier;
import com.comet.opik.api.DatasetItem;
import com.comet.opik.api.DatasetItemBatch;
import com.comet.opik.api.DatasetItemBatchUpdate;
import com.comet.opik.api.DatasetItemChanges;
import com.comet.opik.api.DatasetItemEdit;
import com.comet.opik.api.DatasetItemSource;
import com.comet.opik.api.DatasetItemStreamRequest;
import com.comet.opik.api.DatasetType;
import com.comet.opik.api.DatasetVersion;
import com.comet.opik.api.EvaluationMethod;
import com.comet.opik.api.EvaluatorItem;
import com.comet.opik.api.ExecutionPolicy;
import com.comet.opik.api.Experiment;
import com.comet.opik.api.ExperimentItem;
import com.comet.opik.api.ExperimentStatus;
import com.comet.opik.api.PageColumns;
import com.comet.opik.api.PairItemsPage;
import com.comet.opik.api.Project;
import com.comet.opik.api.ProjectStats;
import com.comet.opik.api.Visibility;
import com.comet.opik.api.error.ErrorMessage;
import com.comet.opik.api.error.IdentifierMismatchException;
import com.comet.opik.api.filter.DatasetItemFilter;
import com.comet.opik.api.filter.ExperimentsComparisonFilter;
import com.comet.opik.api.sorting.SortingFactoryDatasets;
import com.comet.opik.api.validation.DatasetItemBatchValidator;
import com.comet.opik.infrastructure.FeatureFlags;
import com.comet.opik.infrastructure.OpikConfiguration;
import com.comet.opik.infrastructure.auth.RequestContext;
import com.comet.opik.infrastructure.lock.LockService;
import com.comet.opik.utils.JsonUtils;
import com.comet.opik.utils.Offload;
import com.comet.opik.utils.RetryUtils;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.google.inject.ImplementedBy;
import io.opentelemetry.instrumentation.annotations.WithSpan;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.ClientErrorException;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.core.Response;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.collections4.CollectionUtils;
import org.apache.commons.lang3.StringUtils;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;
import ru.vyarus.dropwizard.guice.module.yaml.bind.Config;
import ru.vyarus.guicey.jdbi3.tx.TransactionTemplate;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static com.comet.opik.api.DatasetItem.DatasetItemPage;
import static com.comet.opik.infrastructure.FilterUtils.generateUuidPool;
import static com.comet.opik.infrastructure.db.TransactionTemplateAsync.READ_ONLY;
import static com.comet.opik.infrastructure.db.TransactionTemplateAsync.WRITE;
import static java.util.stream.Collectors.toUnmodifiableSet;
import static org.apache.commons.collections4.SetUtils.emptyIfNull;

@ImplementedBy(DatasetItemServiceImpl.class)
public interface DatasetItemService {

    Mono<Long> saveBatch(UUID datasetId, List<DatasetItem> items);

    Mono<Void> createFromTraces(UUID datasetId, Set<UUID> traceIds, TraceEnrichmentOptions enrichmentOptions,
            List<EvaluatorItem> evaluators, ExecutionPolicy executionPolicy, Map<String, String> fieldMappings);

    Mono<Void> createFromSpans(UUID datasetId, Set<UUID> spanIds,
            SpanEnrichmentOptions enrichmentOptions, List<EvaluatorItem> evaluators,
            ExecutionPolicy executionPolicy, Map<String, String> fieldMappings);

    Mono<DatasetItem> get(UUID id);

    Mono<DatasetItem> get(UUID id, UUID datasetVersionId);

    Mono<Void> ensureDatasetMigrated(UUID datasetId, String workspaceId);

    Mono<Void> patch(UUID id, DatasetItem item);

    Mono<Void> batchUpdate(DatasetItemBatchUpdate batchUpdate);

    Mono<Void> delete(Set<UUID> ids, UUID datasetId, List<DatasetItemFilter> filters, UUID batchGroupId);

    Mono<DatasetItemPage> getItems(int page, int size, DatasetItemSearchCriteria datasetItemSearchCriteria);

    Flux<DatasetItem> getItems(DatasetItemStreamRequest request, List<DatasetItemFilter> filters);

    Flux<ExperimentItem> streamExperimentItems(UUID datasetId, DatasetExperimentItemStreamRequest request,
            List<DatasetItemFilter> filters, String workspaceId);

    Mono<PageColumns> getOutputColumns(UUID datasetId, Set<UUID> experimentIds);

    Mono<PairItemsPage> findTestSuitePairItems(PairItemsCriteria criteria);

    Mono<ProjectStats> getExperimentItemsStats(UUID datasetId, Set<UUID> experimentIds,
            List<ExperimentsComparisonFilter> filters);

    /**
     * Apply delta changes to a dataset version, creating a new version with the changes.
     * <p>
     * This operation:
     * <ul>
     *   <li>Validates baseVersion exists and belongs to the dataset</li>
     *   <li>Checks if baseVersion equals the latest version (unless override is true)</li>
     *   <li>Fetches items from baseVersion</li>
     *   <li>Applies delta: adds new items, updates edited items, removes deleted items</li>
     *   <li>Creates a new version record with provided metadata</li>
     *   <li>Updates 'latest' tag to point to the new version</li>
     * </ul>
     *
     * @param datasetId the dataset ID
     * @param changes the delta changes to apply (added, edited, deleted items plus metadata)
     * @param override if true, force create version even if baseVersion is stale
     * @return Mono emitting the newly created version
     * @throws NotFoundException if dataset or baseVersion not found
     * @throws ClientErrorException with 409 status if baseVersion is stale and override is false
     */
    Mono<DatasetVersion> applyDeltaChanges(UUID datasetId, DatasetItemChanges changes, boolean override);

    /**
     * Saves dataset items, routing to either versioned or legacy storage based on configuration.
     * <p>
     * When dataset versioning is enabled:
     * <ul>
     *   <li>Resolves dataset ID from batch (creates dataset if needed)</li>
     *   <li>If batchGroupId is null: Mutates the latest version by appending items (backwards compatibility)</li>
     *   <li>If batchGroupId is provided: Creates a new version with batch grouping (multiple batches can share the same version)</li>
     *   <li>If no versions exist, creates the first version regardless of batchGroupId</li>
     * </ul>
     * When versioning is disabled (legacy mode), saves items to the legacy dataset_items table.
     *
     * @param batch the batch of items to save (must include datasetId or datasetName, may include batchGroupId)
     * @return Mono completing when the batch is persisted. No version is emitted: appending to an existing version
     *         has nothing to read back, and the only caller discards the value, so the type says so rather than
     *         promising a value that arrives on some paths and not others.
     */
    Mono<Void> save(DatasetItemBatch batch);

}

@Singleton
@RequiredArgsConstructor(onConstructor_ = @Inject)
@Slf4j
class DatasetItemServiceImpl implements DatasetItemService {

    private static final String DATASET_VERSION_LOCK = DatasetVersionService.DATASET_VERSION_LOCK;

    private final @NonNull DatasetItemDAO dao;
    private final @NonNull DatasetItemVersionDAO versionDao;
    private final @NonNull DatasetService datasetService;
    private final @NonNull DatasetVersionService versionService;
    private final @NonNull ExperimentDAO experimentDAO;
    private final @NonNull TraceService traceService;
    private final @NonNull SpanService spanService;
    private final @NonNull TraceEnrichmentService traceEnrichmentService;
    private final @NonNull SpanEnrichmentService spanEnrichmentService;
    private final @NonNull IdGenerator idGenerator;
    private final @NonNull SortingFactoryDatasets sortingFactory;
    private final @NonNull TransactionTemplate template;
    private final @NonNull FeatureFlags featureFlags;
    private final @NonNull DatasetVersioningMigrationService migrationService;
    private final @NonNull ProjectService projectService;
    private final @NonNull @Config OpikConfiguration config;
    private final @NonNull LockService lockService;

    // Serialize the read-latest -> create-version -> flip-latest sequence per dataset so parallel
    // uploads can't race on the dataset's mutable 'latest' pointer (OPIK-7264).
    private <T> Mono<T> withDatasetVersionLock(UUID datasetId, Mono<T> action) {
        Duration lockLease = config.getDatasetVersioning().lockLease().toJavaDuration();
        return lockService.executeWithLockCustomExpire(
                new LockService.Lock(datasetId, DATASET_VERSION_LOCK), action, lockLease);
    }

    @WithSpan
    private Mono<Void> verifyDatasetExistsAndSave(@NonNull DatasetItemBatch batch) {
        if (batch.datasetId() == null && batch.datasetName() == null) {
            return Mono.error(failWithError("dataset_id or dataset_name must be provided"));
        }

        return getDatasetId(batch)
                .flatMap(it -> saveBatch(batch, it))
                .then();
    }

    @Override
    @WithSpan
    public Mono<Void> createFromTraces(
            @NonNull UUID datasetId,
            @NonNull Set<UUID> traceIds,
            @NonNull TraceEnrichmentOptions enrichmentOptions,
            List<EvaluatorItem> evaluators,
            ExecutionPolicy executionPolicy,
            Map<String, String> fieldMappings) {

        log.info("Creating dataset items from '{}' traces for dataset '{}'", traceIds.size(), datasetId);

        traceIds.forEach(traceId -> idGenerator.validateIdNotInFuture(traceId, "dataset_item trace"));

        // Verify dataset exists
        return Mono.deferContextual(ctx -> {
            String workspaceId = ctx.get(RequestContext.WORKSPACE_ID);

            return Mono.fromCallable(() -> template.inTransaction(READ_ONLY, handle -> {
                var dao = handle.attach(DatasetDAO.class);
                return dao.findById(datasetId, workspaceId)
                        .orElseThrow(() -> new NotFoundException("Dataset not found: '%s'".formatted(datasetId)));
            })).subscribeOn(Schedulers.boundedElastic());
        }).flatMap(dataset -> {
            var mappings = resolveFieldMappings(fieldMappings, dataset.type());

            // Enrich traces with metadata
            return traceEnrichmentService.enrichTraces(traceIds, enrichmentOptions, mappings)
                    .flatMap(enrichedTraces -> {
                        // Convert enriched traces to dataset items
                        List<DatasetItem> datasetItems = enrichedTraces.entrySet().stream()
                                .map(entry -> DatasetItem.builder()
                                        .id(idGenerator.generateId())
                                        .source(DatasetItemSource.TRACE)
                                        .traceId(entry.getKey())
                                        .data(filterDataForDatasetType(entry.getValue(), dataset.type()))
                                        .evaluators(evaluators)
                                        .executionPolicy(executionPolicy)
                                        .build())
                                .filter(item -> mappings.isEmpty() || !item.data().isEmpty())
                                .toList();

                        if (datasetItems.size() < enrichedTraces.size()) {
                            log.info("Skipped '{}' of '{}' items where no mapped field resolved, dataset '{}'",
                                    enrichedTraces.size() - datasetItems.size(), enrichedTraces.size(), datasetId);
                        }

                        // Save dataset items - route to versioned or legacy based on toggle
                        if (featureFlags.isDatasetVersioningEnabled()) {
                            log.info("Creating dataset items from traces with versioning for dataset '{}'", datasetId);
                            return withDatasetVersionLock(datasetId, saveItemsWithVersion(
                                    DatasetItemBatch.builder().datasetId(datasetId).items(datasetItems).build(),
                                    datasetId, null)
                                    .then(Mono.just(0L)));
                        }

                        // Legacy: save to legacy table
                        DatasetItemBatch batch = DatasetItemBatch.builder().datasetId(datasetId).items(datasetItems)
                                .build();
                        return saveBatch(batch, datasetId);
                    });
        }).then();
    }

    @Override
    @WithSpan
    public Mono<Void> createFromSpans(
            @NonNull UUID datasetId,
            @NonNull Set<UUID> spanIds,
            @NonNull SpanEnrichmentOptions enrichmentOptions,
            List<EvaluatorItem> evaluators,
            ExecutionPolicy executionPolicy,
            Map<String, String> fieldMappings) {

        log.info("Creating dataset items from '{}' spans for dataset '{}'", spanIds.size(), datasetId);

        spanIds.forEach(spanId -> idGenerator.validateIdNotInFuture(spanId, "dataset_item span"));

        // Verify dataset exists
        return Mono.deferContextual(ctx -> {
            String workspaceId = ctx.get(RequestContext.WORKSPACE_ID);

            return Mono.fromCallable(() -> template.inTransaction(READ_ONLY, handle -> {
                var dao = handle.attach(DatasetDAO.class);
                return dao.findById(datasetId, workspaceId)
                        .orElseThrow(() -> new NotFoundException("Dataset not found: '%s'".formatted(datasetId)));
            })).subscribeOn(Schedulers.boundedElastic());
        }).flatMap(dataset -> {
            var mappings = resolveFieldMappings(fieldMappings, dataset.type());

            // Enrich spans with metadata
            return spanEnrichmentService.enrichSpans(spanIds, enrichmentOptions, mappings)
                    .flatMap(enrichedSpans -> {
                        // Convert enriched spans to dataset items
                        List<DatasetItem> datasetItems = enrichedSpans.entrySet().stream()
                                .map(entry -> DatasetItem.builder()
                                        .id(idGenerator.generateId())
                                        .source(DatasetItemSource.SPAN)
                                        .spanId(entry.getKey())
                                        .data(filterDataForDatasetType(entry.getValue(), dataset.type()))
                                        .evaluators(evaluators)
                                        .executionPolicy(executionPolicy)
                                        .build())
                                .filter(item -> mappings.isEmpty() || !item.data().isEmpty())
                                .toList();

                        if (datasetItems.size() < enrichedSpans.size()) {
                            log.info("Skipped '{}' of '{}' items where no mapped field resolved, dataset '{}'",
                                    enrichedSpans.size() - datasetItems.size(), enrichedSpans.size(), datasetId);
                        }

                        // Save dataset items - route to versioned or legacy based on toggle
                        if (featureFlags.isDatasetVersioningEnabled()) {
                            log.info("Creating dataset items from spans with versioning for dataset '{}'", datasetId);
                            return withDatasetVersionLock(datasetId, saveItemsWithVersion(
                                    DatasetItemBatch.builder().datasetId(datasetId).items(datasetItems).build(),
                                    datasetId, null)
                                    .then(Mono.just(0L)));
                        }

                        // Legacy: save to legacy table
                        DatasetItemBatch batch = DatasetItemBatch.builder().datasetId(datasetId).items(datasetItems)
                                .build();
                        return saveBatch(batch, datasetId);
                    });
        }).then();
    }

    private static Map<String, String> resolveFieldMappings(
            Map<String, String> fieldMappings, DatasetType datasetType) {
        if (fieldMappings == null || datasetType == DatasetType.TEST_SUITE) {
            return Map.of();
        }
        return fieldMappings;
    }

    Map<String, JsonNode> filterDataForDatasetType(
            Map<String, JsonNode> data, DatasetType datasetType) {
        if (datasetType != DatasetType.TEST_SUITE) {
            return data;
        }

        // For test suites, use only the input value as top-level data
        var inputNode = data.get("input");
        if (inputNode == null || inputNode.isNull()) {
            return Map.of();
        }

        // Object inputs: unwrap fields as top-level keys (existing behavior)
        if (inputNode.isObject()) {
            return JsonUtils.convertValue(inputNode, new TypeReference<Map<String, JsonNode>>() {
            });
        }

        // Non-object inputs (array, string, number, boolean): wrap under "input" key
        return Map.of("input", inputNode);
    }

    private Mono<UUID> resolveProjectId(DatasetItemBatch batch) {
        return Mono.deferContextual(ctx -> Mono.fromCallable(() -> Optional.ofNullable(batch.projectId())
                .map(projectId -> projectService.get(projectId, ctx.get(RequestContext.WORKSPACE_ID)))
                .or(() -> Optional.ofNullable(batch.projectName())
                        .map(projectName -> projectService.getOrCreate(ctx.get(RequestContext.WORKSPACE_ID),
                                projectName, ctx.get(RequestContext.USER_NAME))))
                .map(Project::id)
                .orElse(null)))
                .subscribeOn(Schedulers.boundedElastic());
    }

    private Mono<UUID> getDatasetId(DatasetItemBatch batch) {
        return resolveProjectId(batch)
                .flatMap(projectId -> getDatasetIdForProject(batch, projectId))
                .switchIfEmpty(Mono.defer(() -> getDatasetIdForProject(batch, null)));
    }

    private Mono<UUID> getDatasetIdForProject(DatasetItemBatch batch, UUID projectId) {
        if (batch.datasetId() == null) {
            return datasetService.getOrCreateDataset(batch.datasetName(), projectId);
        }

        return Mono.deferContextual(ctx -> Mono.fromCallable(() -> {

            Dataset dataset = datasetService.findById(batch.datasetId(),
                    ctx.get(RequestContext.WORKSPACE_ID), ctx.get(RequestContext.VISIBILITY));

            if (dataset == null) {
                throw newConflict(
                        "workspace_name from dataset item batch and dataset_id from item does not match");
            }

            return dataset.id();
        })).subscribeOn(Schedulers.boundedElastic());
    }

    private Throwable failWithError(String error) {
        log.info(error);
        return new ClientErrorException(Response.status(422).entity(new ErrorMessage(List.of(error))).build());
    }

    private ClientErrorException newConflict(String error) {
        log.info(error);
        return new ClientErrorException(Response.status(409).entity(new ErrorMessage(List.of(error))).build());
    }

    @Override
    @WithSpan
    public Mono<DatasetItem> get(@NonNull UUID id) {
        if (featureFlags.isDatasetVersioningEnabled()) {
            return authorizeItem(versionDao.getItemById(id));
        }
        return authorizeItem(dao.get(id));
    }

    @Override
    @WithSpan
    public Mono<DatasetItem> get(@NonNull UUID id, UUID datasetVersionId) {
        if (featureFlags.isDatasetVersioningEnabled()) {
            return authorizeItem(versionDao.getItemById(id, datasetVersionId));
        }
        return authorizeItem(dao.get(id));
    }

    private Mono<DatasetItem> authorizeItem(Mono<DatasetItem> itemMono) {
        return itemMono
                .flatMap(item -> Mono.deferContextual(ctx -> {
                    String workspaceId = ctx.get(RequestContext.WORKSPACE_ID);
                    Visibility visibility = ctx.get(RequestContext.VISIBILITY);
                    return Offload.blocking(() -> datasetService.findById(item.datasetId(), workspaceId, visibility))
                            .thenReturn(item);
                }))
                .switchIfEmpty(Mono.defer(() -> Mono.error(failWithNotFound("Dataset item not found"))));
    }

    @Override
    @WithSpan
    public Mono<Void> patch(@NonNull UUID id, @NonNull DatasetItem item) {
        validateReferencedTraceAndSpan(item);
        return Mono.deferContextual(ctx -> {
            String workspaceId = ctx.get(RequestContext.WORKSPACE_ID);
            String userName = ctx.get(RequestContext.USER_NAME);

            if (featureFlags.isDatasetVersioningEnabled()) {
                log.info("Patching item '{}' with versioning", id);
                return patchItemWithVersion(id, item, workspaceId, userName);
            }

            // Legacy mode: get from draft table and update
            return get(id)
                    .flatMap(existingItem -> {
                        // Build patched item by merging provided fields with existing item
                        var builder = existingItem.toBuilder();
                        applyPatchFields(builder, item);
                        DatasetItem patchedItem = builder.build();

                        log.info("Patching item '{}' in legacy table for dataset '{}'",
                                id, existingItem.datasetId());
                        DatasetItemBatch batch = DatasetItemBatch.builder()
                                .datasetId(existingItem.datasetId())
                                .items(List.of(patchedItem))
                                .build();
                        return saveBatch(batch, existingItem.datasetId());
                    });
        }).then();
    }

    private Mono<Long> patchItemWithVersion(UUID datasetItemId, DatasetItem patchData,
            String workspaceId, String userName) {
        // Resolve which dataset contains this item
        return versionDao.resolveDatasetIdFromItemId(datasetItemId)
                .switchIfEmpty(Mono.defer(() -> {
                    log.warn("Item '{}' not found in versioned table", datasetItemId);
                    return Mono.error(failWithNotFound("Dataset item not found"));
                }))
                .flatMap(datasetId -> {
                    // Ensure dataset is migrated if lazy migration is enabled
                    return ensureDatasetMigrated(datasetId, workspaceId)
                            .thenReturn(datasetId);
                })
                .flatMap(datasetId -> withDatasetVersionLock(datasetId, Mono.defer(() -> {
                    // Get the latest version (using overload that takes workspaceId)
                    Optional<DatasetVersion> latestVersion = versionService.getLatestVersion(datasetId, workspaceId);

                    if (latestVersion.isEmpty()) {
                        log.info("No versions exist for dataset '{}', cannot patch in versioning mode", datasetId);
                        return Mono.error(failWithNotFound("No versions exist for dataset"));
                    }

                    UUID baseVersionId = latestVersion.get().id();
                    UUID newVersionId = idGenerator.generateId();

                    // Get the existing item from the latest version
                    return versionDao.getItemByDatasetItemId(datasetId, baseVersionId, datasetItemId)
                            .switchIfEmpty(Mono.defer(() -> {
                                log.warn("Item '{}' not found in dataset '{}' version '{}'",
                                        datasetItemId, datasetId, baseVersionId);
                                return Mono.error(failWithNotFound("Dataset item not found"));
                            }))
                            .flatMap(existingItem -> {
                                // Apply patch to the existing item
                                DatasetItem patchedItem = applyPatchToItem(existingItem, patchData, userName);

                                log.info("Creating version with single item edit for dataset '{}', baseVersion='{}'",
                                        datasetId, baseVersionId);

                                DatasetItem patchedItemWithId = patchedItem.toBuilder()
                                        .id(existingItem.id()) // Preserve the original row ID
                                        .build();

                                return applyEditDeleteWithLiveCount(datasetId, baseVersionId, newVersionId,
                                        List.of(patchedItemWithId), Set.of(), workspaceId)
                                        .flatMap(itemsTotal -> {
                                            log.info("Applied patch delta to dataset '{}': itemsTotal '{}'",
                                                    datasetId, itemsTotal);

                                            // Create version metadata
                                            return createVersionFromDelta(
                                                    datasetId,
                                                    newVersionId,
                                                    itemsTotal.intValue(),
                                                    baseVersionId,
                                                    null, // No tags
                                                    "Updated 1 item",
                                                    null, // Inherit evaluators from base version
                                                    null, // Inherit execution policy from base version
                                                    false, // Don't clear execution policy
                                                    null, // No batch group ID
                                                    true, // enforceLatestCas: diffs against current latest under lock
                                                    workspaceId,
                                                    userName)
                                                    .thenReturn(itemsTotal);
                                        });
                            });
                })));
    }

    /**
     * Applies patch fields from patchData to a builder.
     * Only non-null fields from patchData are applied.
     */
    private void applyPatchFields(DatasetItem.DatasetItemBuilder builder, DatasetItem patchData) {
        Optional.ofNullable(patchData.data()).ifPresent(builder::data);
        Optional.ofNullable(patchData.source()).ifPresent(builder::source);
        Optional.ofNullable(patchData.traceId()).ifPresent(builder::traceId);
        Optional.ofNullable(patchData.spanId()).ifPresent(builder::spanId);
        Optional.ofNullable(patchData.tags()).ifPresent(builder::tags);
    }

    /**
     * Applies patch data to an item, returning a new DatasetItem with the changes.
     */
    private DatasetItem applyPatchToItem(DatasetItem existingItem, DatasetItem patchData, String userName) {
        var builder = existingItem.toBuilder()
                .lastUpdatedAt(java.time.Instant.now())
                .lastUpdatedBy(userName);

        applyPatchFields(builder, patchData);

        return builder.build();
    }

    @WithSpan
    public Mono<Void> batchUpdate(@NonNull DatasetItemBatchUpdate batchUpdate) {
        return Mono.deferContextual(ctx -> {
            String workspaceId = ctx.get(RequestContext.WORKSPACE_ID);
            String userName = ctx.get(RequestContext.USER_NAME);

            if (featureFlags.isDatasetVersioningEnabled()) {
                log.info("Batch updating items with versioning, idsSize='{}', filtersSize='{}'",
                        batchUpdate.ids() != null ? batchUpdate.ids().size() : 0,
                        batchUpdate.filters() != null ? batchUpdate.filters().size() : 0);
                return batchUpdateWithVersion(batchUpdate, workspaceId, userName);
            }

            // Legacy: bulk update in legacy table
            log.info("Batch updating items in legacy table, idsSize='{}', filtersSize='{}'",
                    batchUpdate.ids() != null ? batchUpdate.ids().size() : 0,
                    batchUpdate.filters() != null ? batchUpdate.filters().size() : 0);
            return dao.bulkUpdate(batchUpdate.ids(), batchUpdate.datasetId(), batchUpdate.filters(),
                    batchUpdate.update(),
                    batchUpdate.mergeTags());
        }).onErrorResume(TagOperations::mapTagLimitError);
    }

    /**
     * Batch updates items and creates a new version with the edits.
     * <p>
     * This operation is used when dataset versioning is enabled.
     * It fetches items matching the criteria from the latest version,
     * applies the updates, and creates a new version with the edited items.
     */
    private Mono<Void> batchUpdateWithVersion(DatasetItemBatchUpdate batchUpdate, String workspaceId, String userName) {
        // Determine the dataset ID
        UUID datasetId;

        if (batchUpdate.datasetId() != null) {
            // Use the explicitly provided dataset ID (required for filter-based updates)
            datasetId = batchUpdate.datasetId();
            log.info("Using provided dataset ID '{}' for batch update by filters with versioning", datasetId);

            return withDatasetVersionLock(datasetId,
                    batchUpdateByFiltersWithVersioning(datasetId, batchUpdate, workspaceId, userName));
        }

        if (CollectionUtils.isNotEmpty(batchUpdate.ids())) {
            return resolveDatasetIdFromItemIds(batchUpdate.ids())
                    .switchIfEmpty(Mono.error(failWithNotFound("Dataset items not found")))
                    .flatMap(resolvedDatasetId -> withDatasetVersionLock(resolvedDatasetId,
                            batchUpdateByIdsWithVersioning(resolvedDatasetId, batchUpdate, workspaceId, userName)));
        }

        // This should not happen due to validation, but handle it gracefully
        log.error("Batch update with versioning requires either IDs or dataset ID with filters");
        return Mono.error(new BadRequestException(
                "Batch update requires either item IDs or dataset ID with filters"));
    }

    /**
     * Batch updates items by IDs and creates a new version.
     */
    private Mono<Void> batchUpdateByIdsWithVersioning(UUID datasetId, DatasetItemBatchUpdate batchUpdate,
            String workspaceId, String userName) {
        int updateSize = batchUpdate.ids().size();
        log.info("Batch updating items by IDs with versioning for dataset '{}' (count='{}')", datasetId, updateSize);

        return runVersionedBatchUpdate(datasetId, workspaceId, userName, latestVersion -> {
            UUID baseVersionId = latestVersion.id();
            UUID newVersionId = idGenerator.generateId();

            // UUIDs for the updated-item INSERT...SELECT. Generated first so they
            // sort before the unchanged-item UUIDs (which are generated below).
            List<UUID> updateUuids = generateUuidPool(idGenerator, updateSize);

            // Perform batch update
            return versionDao
                    .batchUpdateItems(datasetId, baseVersionId, newVersionId, batchUpdate, updateUuids)
                    .flatMap(updatedCount -> {
                        if (updatedCount == 0) {
                            log.info("No items found to update for dataset '{}'", datasetId);
                            return Mono.empty();
                        }

                        log.info("Batch updated items by IDs for dataset '{}' (count='{}', baseVersion='{}')",
                                datasetId, updatedCount, baseVersionId);

                        // OPIK-6390: pass the just-updated IDs as the "deleted" slot of
                        // applyDelta so they're excluded from the unchanged-items copy.
                        // The helper sizes the UUID pool from a live ClickHouse count.
                        return applyEditDeleteWithLiveCount(datasetId, baseVersionId,
                                newVersionId, List.of(), batchUpdate.ids(), workspaceId)
                                .flatMap(unchangedCount -> createVersionMetadata(
                                        datasetId, newVersionId, baseVersionId,
                                        updatedCount, unchangedCount, false,
                                        workspaceId, userName));
                    });
        });
    }

    /**
     * Shared scaffold for the versioned batch-update paths: defers so nothing runs until the caller's
     * per-dataset lock is held (OPIK-7264), ensures lazy migration, reads the latest version, and runs
     * {@code body} against it under the request context. Only the path-specific work (by-ids vs
     * by-filters) differs and is supplied as {@code body}.
     */
    private Mono<Void> runVersionedBatchUpdate(UUID datasetId, String workspaceId, String userName,
            Function<DatasetVersion, Mono<Void>> body) {
        return Mono.defer(() -> ensureDatasetMigrated(datasetId, workspaceId)
                .then(Mono.defer(() -> getLatestVersionOrError(datasetId, workspaceId).flatMap(body)))
                .contextWrite(ctx -> ctx
                        .put(RequestContext.WORKSPACE_ID, workspaceId)
                        .put(RequestContext.USER_NAME, userName))
                .then());
    }

    /**
     * Batch updates items by filters and creates a new version.
     */
    private Mono<Void> batchUpdateByFiltersWithVersioning(UUID datasetId, DatasetItemBatchUpdate batchUpdate,
            String workspaceId, String userName) {
        log.info("Batch updating items by filters with versioning for dataset '{}'", datasetId);

        return runVersionedBatchUpdate(datasetId, workspaceId, userName, latestVersion -> {
            UUID baseVersionId = latestVersion.id();
            UUID newVersionId = idGenerator.generateId();

            // OPIK-6390: size both UUID pools from a live ClickHouse count of the
            // base version rather than the (drift-prone) MySQL items_total. The
            // exact base count is an upper bound on both the matching (update)
            // and non-matching (copy) row counts, so no headroom multiplier is
            // needed; the defensive arrayElement fallback in COPY_VERSION_ITEMS
            // covers any residual mismatch without data loss.
            return versionDao
                    .countRowsInVersion(datasetId, baseVersionId, Set.of(), null, workspaceId)
                    .flatMap(baseRowCount -> {
                        int poolSize = baseRowCount.intValue();
                        List<UUID> updateUuids = generateUuidPool(idGenerator, poolSize);
                        // Select-all (empty filters) copies no unchanged rows, so skip the
                        // copy pool allocation for it.
                        boolean selectAll = batchUpdate.filters() != null && batchUpdate.filters().isEmpty();
                        List<UUID> copyUuids = selectAll ? List.of() : generateUuidPool(idGenerator, poolSize);

                        log.debug(
                                "Generated separate UUID pools for filter-based update: updateSize='{}', copySize='{}'",
                                updateUuids.size(), copyUuids.size());

                        // Perform batch update
                        return versionDao
                                .batchUpdateItems(datasetId, baseVersionId, newVersionId, batchUpdate, updateUuids)
                                .flatMap(updatedCount -> {
                                    if (updatedCount == 0) {
                                        log.info("No items found to update for dataset '{}'", datasetId);
                                        return Mono.empty();
                                    }

                                    log.info(
                                            "Batch updated items by filters for dataset '{}' (count='{}', baseVersion='{}')",
                                            datasetId, updatedCount, baseVersionId);

                                    // Copy unchanged items (those NOT matching the filters)
                                    // Special case: empty filters list means "select all" - no unchanged items to copy
                                    if (selectAll) {
                                        // Empty filters means all items were updated - nothing to copy
                                        log.info("Empty filters (select all) - skipping copy of unchanged items");
                                        return createVersionMetadata(
                                                datasetId, newVersionId, baseVersionId,
                                                updatedCount, 0L, true,
                                                workspaceId, userName);
                                    }

                                    // Copy unchanged items using copyVersionItems (exclude matching filters)
                                    return versionDao
                                            .copyVersionItems(datasetId, baseVersionId,
                                                    datasetId, newVersionId,
                                                    batchUpdate.filters(), copyUuids)
                                            .flatMap(unchangedCount -> createVersionMetadata(
                                                    datasetId, newVersionId, baseVersionId,
                                                    updatedCount, unchangedCount, true,
                                                    workspaceId, userName));
                                });
                    });
        });
    }

    /**
     * Shared helper: Gets the latest version or returns an error if none exists.
     */
    private Mono<DatasetVersion> getLatestVersionOrError(UUID datasetId, String workspaceId) {
        Optional<DatasetVersion> latestVersion = versionService.getLatestVersion(datasetId, workspaceId);

        if (latestVersion.isEmpty()) {
            log.error("No versions exist for dataset '{}'", datasetId);
            return Mono.error(failWithNotFound("No versions exist for dataset"));
        }

        return Mono.just(latestVersion.get());
    }

    /**
     * Shared helper: Creates version metadata after a successful batch update.
     */
    private Mono<Void> createVersionMetadata(UUID datasetId, UUID newVersionId, UUID baseVersionId,
            long updatedCount, long unchangedCount, boolean isFilterBased,
            String workspaceId, String userName) {

        long itemsTotal = updatedCount + unchangedCount;
        log.info("Applied batch update delta to dataset '{}': updated='{}', unchanged='{}', total='{}', type='{}'",
                datasetId, updatedCount, unchangedCount, itemsTotal, isFilterBased ? "filter" : "ids");

        // Create version metadata
        String changeDescription = createChangeDescription(updatedCount, isFilterBased);

        return createVersionFromDelta(
                datasetId,
                newVersionId,
                (int) itemsTotal,
                baseVersionId,
                null, // No tags
                changeDescription,
                null, // Inherit evaluators from base version
                null, // Inherit execution policy from base version
                false, // Don't clear execution policy
                null, // No batch group ID
                true, // enforceLatestCas: diffs against current latest under lock
                workspaceId,
                userName)
                .then();
    }

    /**
     * Creates a human-readable change description for version metadata.
     */
    private String createChangeDescription(long count, boolean isFilterBased) {
        if (count == 1) {
            return isFilterBased ? "Updated 1 item by filters" : "Updated 1 item";
        }
        return isFilterBased
                ? "Updated " + count + " items by filters"
                : "Updated " + count + " items";
    }

    @WithSpan
    public Flux<DatasetItem> getItems(@NonNull DatasetItemStreamRequest request,
            @NonNull List<DatasetItemFilter> filters) {
        return Flux.deferContextual(ctx -> {
            String workspaceId = ctx.get(RequestContext.WORKSPACE_ID);

            log.info("Getting dataset items for dataset '{}' (hasFilters={}), version='{}', workspaceId='{}'",
                    request.datasetName(), !filters.isEmpty(),
                    request.datasetVersion(), workspaceId);

            return datasetService.resolveDatasetByNameAsync(
                    DatasetIdentifier.builder()
                            .datasetName(request.datasetName())
                            .projectName(request.projectName())
                            .build())
                    .flatMap(dataset -> Mono.deferContextual(ctx2 -> {
                        return ensureDatasetMigrated(dataset.id(), workspaceId)
                                .thenReturn(dataset);
                    }))
                    .flatMapMany(dataset -> {
                        String versionHashOrTag = request.datasetVersion();

                        if (versionHashOrTag != null && !versionHashOrTag.isBlank()) {
                            log.info("Using explicitly provided version '{}' for streaming dataset '{}' items",
                                    versionHashOrTag, dataset.id());
                            return Mono.fromCallable(() -> versionService.resolveVersionId(workspaceId, dataset.id(),
                                    versionHashOrTag))
                                    .flatMapMany(versionId -> versionDao.getItems(dataset.id(), versionId,
                                            request.steamLimit(), request.lastRetrievedId(), filters));
                        }

                        if (featureFlags.isDatasetVersioningEnabled()) {
                            log.info("Feature toggle ON, using latest version for streaming dataset '{}' items",
                                    dataset.id());
                            return Mono
                                    .fromCallable(() -> versionService.getLatestVersionId(dataset.id(), workspaceId))
                                    .flatMapMany(latestVersionIdOpt -> {
                                        if (latestVersionIdOpt.isPresent()) {
                                            UUID versionId = latestVersionIdOpt.get();
                                            log.info("Streaming from latest version '{}' for dataset '{}'", versionId,
                                                    dataset.id());
                                            return versionDao.getItems(dataset.id(), versionId, request.steamLimit(),
                                                    request.lastRetrievedId(), filters);
                                        } else {
                                            log.warn("No versions exist for dataset '{}', returning empty stream",
                                                    dataset.id());
                                            return Flux.empty();
                                        }
                                    });
                        }

                        log.info("Feature toggle OFF, using legacy table for streaming dataset '{}' items",
                                dataset.id());
                        return dao.getItems(dataset.id(), request.steamLimit(), request.lastRetrievedId(), filters);
                    });
        });
    }

    @Override
    public Mono<PageColumns> getOutputColumns(@NonNull UUID datasetId, Set<UUID> experimentIds) {
        if (featureFlags.isDatasetVersioningEnabled()) {
            log.info("Getting output columns with versioning for dataset '{}', experimentIds '{}'", datasetId,
                    experimentIds);

            return versionDao.getExperimentItemsOutputColumns(datasetId, experimentIds)
                    .map(columns -> PageColumns.builder().columns(columns).build())
                    .switchIfEmpty(Mono.just(PageColumns.empty()));
        }

        // Versioning toggle is OFF: use legacy table
        return dao.getOutputColumns(datasetId, experimentIds)
                .map(columns -> PageColumns.builder().columns(columns).build())
                .switchIfEmpty(Mono.just(PageColumns.empty()));
    }

    @Override
    @WithSpan
    public Mono<Long> saveBatch(@NonNull UUID datasetId, @NonNull List<DatasetItem> items) {
        if (items.isEmpty()) {
            return Mono.just(0L);
        }

        // Create a batch with the items
        DatasetItemBatch batch = DatasetItemBatch.builder().datasetId(datasetId).items(items).build();

        // Route to versioned or legacy based on toggle
        if (featureFlags.isDatasetVersioningEnabled()) {
            log.info("Saving batch with versioning for dataset '{}', itemCount '{}'", datasetId, items.size());
            // Unlike the other callers of saveItemsWithVersion, this public overload has no prior
            // dataset-existence read, so guard here (under the lock) to fail fast on a missing dataset.
            // Mutate the latest version rather than minting one per batch: a multi-batch upload
            // (e.g. a large CSV/JSON file split into chunks) must land in a single version, matching
            // the null-batch_group_id contract the array API honors via save(DatasetItemBatch).
            return withDatasetVersionLock(datasetId, Mono.deferContextual(ctx -> {
                datasetService.findById(datasetId, ctx.get(RequestContext.WORKSPACE_ID), null);
                return mutateLatestVersionWithInsert(batch, datasetId,
                        ctx.get(RequestContext.WORKSPACE_ID), ctx.get(RequestContext.USER_NAME));
            })
                    .map(version -> (long) items.size())
                    .defaultIfEmpty((long) items.size()));
        }

        // Legacy: save to legacy table
        return saveBatch(batch, datasetId);
    }

    private Mono<Long> saveBatch(DatasetItemBatch batch, UUID id) {
        if (batch.items().isEmpty()) {
            return Mono.empty();
        }

        List<DatasetItem> items = addIdIfAbsent(batch);

        return Mono.deferContextual(ctx -> {

            String workspaceId = ctx.get(RequestContext.WORKSPACE_ID);

            return validateSpans(workspaceId, items)
                    .then(Mono.defer(() -> validateTraces(workspaceId, items)))
                    .then(Mono.defer(() -> dao.save(id, items)));
        });
    }

    private Mono<Void> validateSpans(String workspaceId, List<DatasetItem> items) {
        Set<UUID> spanIds = items.stream()
                .map(DatasetItem::spanId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());

        return spanService.validateSpanWorkspace(workspaceId, spanIds)
                .flatMap(valid -> {
                    if (Boolean.FALSE.equals(valid)) {
                        return failWithConflict("span workspace and dataset item workspace does not match");
                    }

                    return Mono.empty();
                });
    }

    private Mono<Boolean> validateTraces(String workspaceId, List<DatasetItem> items) {
        Set<UUID> traceIds = items.stream()
                .map(DatasetItem::traceId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());

        return traceService.validateTraceWorkspace(workspaceId, traceIds)
                .flatMap(valid -> {
                    if (Boolean.FALSE.equals(valid)) {
                        return failWithConflict("trace workspace and dataset item workspace does not match");
                    }

                    return Mono.empty();
                });
    }

    private List<DatasetItem> addIdIfAbsent(DatasetItemBatch batch) {
        return batch.items()
                .stream()
                .map(item -> {
                    IdGenerator.validateVersion(item.id(), "dataset_item");
                    validateReferencedTraceAndSpan(item);
                    return item;
                })
                .toList();
    }

    // The dataset_item's referenced trace_id / span_id must be a time-ordered UUIDv7 (past allowed:
    // items are commonly linked to older traces/spans). Reuses the shared referenced-id policy.
    private void validateReferencedTraceAndSpan(DatasetItem item) {
        if (item.traceId() != null) {
            idGenerator.validateIdNotInFuture(item.traceId(), "dataset_item trace");
        }
        if (item.spanId() != null) {
            idGenerator.validateIdNotInFuture(item.spanId(), "dataset_item span");
        }
    }

    private <T> Mono<T> failWithConflict(String message) {
        log.info(message);
        return Mono.error(new IdentifierMismatchException(new ErrorMessage(List.of(message))));
    }

    private NotFoundException failWithNotFound(String message) {
        log.info(message);
        return new NotFoundException(message,
                Response.status(Response.Status.NOT_FOUND).entity(new ErrorMessage(List.of(message))).build());
    }

    @Override
    @WithSpan
    public Mono<Void> delete(Set<UUID> ids, UUID datasetId, List<DatasetItemFilter> filters, UUID batchGroupId) {
        return Mono.deferContextual(ctx -> {
            String workspaceId = ctx.get(RequestContext.WORKSPACE_ID);
            String userName = ctx.get(RequestContext.USER_NAME);

            if (!featureFlags.isDatasetVersioningEnabled()) {
                // Legacy: delete from legacy table
                log.info("Deleting items from legacy table. datasetId='{}', itemIdsSize='{}', filtersSize='{}'",
                        datasetId, ids != null ? ids.size() : 0, filters != null ? filters.size() : 0);
                return dao.delete(ids, datasetId, filters).then();
            }

            if (batchGroupId == null) {
                // No batch_group_id: mutate the latest version (backwards compatibility)
                log.info(
                        "Mutating latest version with delete (no batch_group_id). datasetId='{}', itemIdsSize='{}', filtersSize='{}'",
                        datasetId, ids != null ? ids.size() : 0, filters != null ? filters.size() : 0);
                return getDatasetIdOrResolveItemDatasetId(datasetId, ids)
                        .flatMap(resolvedDatasetId -> withDatasetVersionLock(resolvedDatasetId,
                                deleteItemsWithVersion(ids, resolvedDatasetId, filters, workspaceId, userName, null)));
            }

            // batch_group_id provided: create new version with batch grouping
            log.info(
                    "Creating version with batch grouping for delete. batchGroupId='{}', datasetId='{}', itemIdsSize='{}', filtersSize='{}'",
                    batchGroupId, datasetId, ids != null ? ids.size() : 0, filters != null ? filters.size() : 0);
            return getDatasetIdOrResolveItemDatasetId(datasetId, ids)
                    .flatMap(resolvedDatasetId -> withDatasetVersionLock(resolvedDatasetId, handleGroupedDeletion(
                            batchGroupId, ids, resolvedDatasetId, filters, workspaceId, userName)));
        });
    }

    /**
     * Deletes items and creates a new version without the deleted items.
     * <p>
     * This operation is used when dataset versioning is enabled. Instead of deleting from
     * a legacy table, it creates a new version with the items excluded.
     * <ul>
     *   <li>Resolves the dataset ID (from the provided datasetId or by querying the items)</li>
     *   <li>Gets the latest version for the dataset</li>
     *   <li>If no versions exist, falls back to legacy delete</li>
     *   <li>Otherwise, applies a delta with the deletions to create a new version</li>
     * </ul>
     */
    private Mono<Void> deleteItemsWithVersion(Set<UUID> ids, UUID datasetId, List<DatasetItemFilter> filters,
            String workspaceId, String userName, UUID batchGroupId) {
        // Defer so nothing runs until the caller's withDatasetVersionLock is held (OPIK-7264).
        return Mono.defer(() -> {
            // Case 1: Deleting by item IDs
            if (CollectionUtils.isNotEmpty(ids)) {
                return deleteByItemIdsWithVersion(ids, datasetId, workspaceId, userName, batchGroupId);
            }

            // Case 2: Deleting by datasetId with filters
            if (datasetId != null) {
                return deleteByDatasetIdWithVersion(datasetId, filters, workspaceId, userName, batchGroupId);
            }

            // No valid input
            return Mono.empty();
        });
    }

    /**
     * Deletes items by datasetId with optional filters, creating a new version.
     * <p>
     * Uses an efficient SQL-based approach that copies items NOT matching the filters
     * to the new version, avoiding the need to load all item IDs into memory.
     */
    private Mono<Void> deleteByDatasetIdWithVersion(UUID datasetId, List<DatasetItemFilter> filters,
            String workspaceId, String userName, UUID batchGroupId) {
        // Derive createVersion from batchGroupId: null means mutate latest, non-null means create new
        boolean createVersion = batchGroupId != null;
        log.info(
                "Deleting items by datasetId '{}' with versioning, filtersSize='{}', batchGroupId='{}', createVersion='{}'",
                datasetId, filters != null ? filters.size() : 0, batchGroupId, createVersion);

        // Defer the dataset-existence read and everything after it so this runs under the caller's
        // per-dataset lock rather than at assembly time (OPIK-7264).
        return Mono.defer(() -> {
            // Verify dataset exists
            datasetService.findById(datasetId, workspaceId, null);

            // Ensure dataset is migrated if lazy migration is enabled
            return ensureDatasetMigrated(datasetId, workspaceId);
        })
                .then(Mono.defer(() -> {
                    // Get the latest version (using overload that takes workspaceId)
                    Optional<DatasetVersion> latestVersion = versionService.getLatestVersion(datasetId, workspaceId);

                    if (latestVersion.isEmpty()) {
                        // No versions exist - fall back to legacy delete
                        log.info("No versions exist for dataset '{}', falling back to legacy delete", datasetId);
                        return dao.delete(null, datasetId, filters).then();
                    }

                    // Handle in-place mutation for filter-based deletions when createVersion=false
                    if (!createVersion) {
                        log.info("Mutating latest version '{}' for dataset '{}' (createVersion=false)",
                                latestVersion.get().id(), datasetId);

                        return deleteItemsFromExistingVersionByFilters(datasetId, latestVersion.get().id(), filters,
                                workspaceId,
                                userName);
                    }

                    // Create a new version with deletions
                    UUID baseVersionId = latestVersion.get().id();
                    UUID newVersionId = idGenerator.generateId();

                    // OPIK-6390: pull the base row count from ClickHouse so the copy pool and the
                    // computed deletedCount are both grounded in real data, not items_total drift.
                    return versionDao
                            .countRowsInVersion(datasetId, baseVersionId, Set.of(), null, workspaceId)
                            .flatMap(baseRowCount -> {
                                int baseItemsCount = baseRowCount.intValue();

                                // Empty filters = delete all (copy nothing to new version)
                                Mono<Long> copyMono;
                                if (filters == null || filters.isEmpty()) {
                                    log.info("Empty filters = delete all. Creating empty version '{}' for dataset '{}'",
                                            newVersionId, datasetId);
                                    copyMono = Mono.just(0L);
                                } else {
                                    // Generate UUID pool for the copy operation (worst case = all items copied)
                                    List<UUID> uuids = generateUuidPool(idGenerator, baseItemsCount);

                                    // Use efficient filter-based copy - copies items NOT matching the filters
                                    copyMono = versionDao.copyVersionItems(datasetId, baseVersionId,
                                            datasetId, newVersionId,
                                            filters, uuids);
                                }

                                return copyMono
                                        .flatMap(newVersionItemCount -> {
                                            int deletedCount = baseItemsCount - newVersionItemCount.intValue();

                                            log.info(
                                                    "Creating version metadata: dataset='{}', baseVersion='{}', newVersion='{}', deletedCount='{}', newItemCount='{}'",
                                                    datasetId, baseVersionId, newVersionId, deletedCount,
                                                    newVersionItemCount);

                                            // Create version metadata
                                            String changeDescription = deletedCount == 1
                                                    ? "Deleted 1 item"
                                                    : "Deleted " + deletedCount + " items";

                                            return createVersionFromDelta(
                                                    datasetId,
                                                    newVersionId,
                                                    newVersionItemCount.intValue(),
                                                    baseVersionId,
                                                    null, // No tags
                                                    changeDescription,
                                                    null, // Inherit evaluators from base version
                                                    null, // Inherit execution policy from base version
                                                    false, // Don't clear execution policy
                                                    batchGroupId,
                                                    true, // enforceLatestCas: diffs against current latest under lock
                                                    workspaceId,
                                                    userName);
                                        });
                            })
                            .then();
                }));
    }

    /**
     * Deletes items by item IDs, creating a new version or mutating the latest version.
     */
    private Mono<Void> deleteByItemIdsWithVersion(Set<UUID> ids, UUID resolvedDatasetId, String workspaceId,
            String userName, UUID batchGroupId) {
        // Derive createVersion from batchGroupId: null means mutate latest, non-null means create new
        boolean createVersion = batchGroupId != null;
        log.info("Deleting '{}' items by IDs with versioning, batchGroupId='{}', createVersion='{}'",
                ids.size(), batchGroupId, createVersion);

        // Reuse the datasetId the caller already resolved (for the lock) instead of resolving from
        // ClickHouse a second time; only resolve here when the caller didn't have one.
        Mono<UUID> datasetIdMono = resolvedDatasetId != null
                ? Mono.just(resolvedDatasetId)
                : resolveDatasetIdFromItemIds(ids);

        return datasetIdMono
                .flatMap(datasetId -> {
                    log.info("Resolved dataset '{}' for deletion request with '{}' item IDs", datasetId, ids.size());
                    return deleteByDatasetItemIdsInDataset(ids, datasetId, workspaceId, userName,
                            batchGroupId, createVersion);
                });
    }

    /**
     * Deletes items by dataset_item_id values within a known dataset.
     */
    private Mono<Void> deleteByDatasetItemIdsInDataset(Set<UUID> datasetItemIds, UUID datasetId,
            String workspaceId, String userName, UUID batchGroupId, boolean createVersion) {
        log.info("Deleting '{}' items from dataset '{}' with versioning, batchGroupId='{}', createVersion='{}'",
                datasetItemIds.size(), datasetId, batchGroupId, createVersion);

        // Ensure dataset is migrated if lazy migration is enabled
        return ensureDatasetMigrated(datasetId, workspaceId)
                .then(Mono.defer(() -> {
                    // Get the latest version (use overload that takes workspaceId since we're in reactive context)
                    Optional<DatasetVersion> latestVersion = versionService.getLatestVersion(datasetId, workspaceId);

                    if (latestVersion.isEmpty()) {
                        // No versions exist
                        if (!createVersion) {
                            // createVersion=false: Nothing to mutate, just return empty (idempotent delete)
                            log.info("No versions exist for dataset '{}', nothing to delete (createVersion=false)",
                                    datasetId);
                            return Mono.empty();
                        }
                        // createVersion=true: Fall back to legacy delete
                        log.info("No versions exist for dataset '{}', falling back to legacy delete", datasetId);
                        return dao.delete(datasetItemIds, null, null).then();
                    }

                    UUID latestVersionId = latestVersion.get().id();

                    // If createVersion=false, mutate the latest version instead of creating a new one
                    if (!createVersion) {
                        log.info("Mutating latest version '{}' for dataset '{}' (createVersion=false)",
                                latestVersionId, datasetId);
                        return deleteItemsFromExistingVersion(datasetItemIds, datasetId, latestVersionId,
                                workspaceId,
                                userName);
                    }

                    // createVersion=true: Create a new version with deletions
                    UUID newVersionId = idGenerator.generateId();
                    log.info("Creating new version for dataset '{}' with '{}' items deleted",
                            datasetId, datasetItemIds.size());

                    return createVersionWithDeletion(datasetId, latestVersionId, newVersionId, datasetItemIds,
                            batchGroupId, workspaceId, userName);
                }));
    }

    /**
     * Creates a new version with the specified items deleted (excluded from the new version).
     */
    private Mono<Void> createVersionWithDeletion(UUID datasetId, UUID baseVersionId, UUID newVersionId,
            Set<UUID> deletedIds, UUID batchGroupId,
            String workspaceId, String userName) {

        return applyEditDeleteWithLiveCount(datasetId, baseVersionId, newVersionId,
                List.of(), deletedIds, workspaceId)
                .flatMap(itemsTotal -> {
                    log.info("Applied deletion delta to dataset '{}': itemsTotal '{}'", datasetId, itemsTotal);

                    // Create version metadata
                    return createVersionFromDelta(
                            datasetId,
                            newVersionId,
                            itemsTotal.intValue(),
                            baseVersionId,
                            null, // No tags
                            null, // No change description (auto-generated)
                            null, // Inherit evaluators from base version
                            null, // Inherit execution policy from base version
                            false, // Don't clear execution policy
                            batchGroupId,
                            true, // enforceLatestCas: diffs against current latest under lock
                            workspaceId,
                            userName);
                })
                .then();
    }

    @Override
    @WithSpan
    public Mono<DatasetItemPage> getItems(
            int page, int size, @NonNull DatasetItemSearchCriteria datasetItemSearchCriteria) {

        return Mono.deferContextual(ctx -> {
            String workspaceId = ctx.get(RequestContext.WORKSPACE_ID);
            Visibility visibility = ctx.get(RequestContext.VISIBILITY);

            return Mono.fromCallable(
                    () -> {
                        datasetService.verifyVisibilityIfExists(datasetItemSearchCriteria.datasetId(), workspaceId,
                                visibility);
                        return datasetItemSearchCriteria.datasetId();
                    })
                    .subscribeOn(Schedulers.boundedElastic())
                    .flatMap(__ -> ensureDatasetMigrated(datasetItemSearchCriteria.datasetId(), workspaceId)
                            .then(Mono.defer(() -> getItemsInternal(page, size, datasetItemSearchCriteria))));
        });
    }

    @Override
    public Mono<PairItemsPage> findTestSuitePairItems(@NonNull PairItemsCriteria criteria) {
        var pair = criteria.pair();
        if (pair.baselineId().equals(pair.candidateId())) {
            return Mono.error(new BadRequestException("Baseline and candidate must be distinct"));
        }

        return Mono.deferContextual(ctx -> {
            String workspaceId = ctx.get(RequestContext.WORKSPACE_ID);
            Visibility visibility = ctx.get(RequestContext.VISIBILITY);
            UUID datasetId = criteria.table().datasetId();
            return Offload.blocking(() -> datasetService.findById(datasetId, workspaceId, visibility))
                    .flatMap(dataset -> {
                        if (!featureFlags.isDatasetVersioningEnabled() || dataset.type() != DatasetType.TEST_SUITE) {
                            return Mono.error(failWithError("Comparison requires a versioned test suite"));
                        }
                        return Mono.zip(findPairExperiment(pair.baselineId(), datasetId),
                                findPairExperiment(pair.candidateId(), datasetId));
                    })
                    .flatMap(experiments -> {
                        var baseline = experiments.getT1();
                        var candidate = experiments.getT2();
                        if (baseline.evaluationMethod() != EvaluationMethod.TEST_SUITE
                                || candidate.evaluationMethod() != EvaluationMethod.TEST_SUITE) {
                            return Mono.error(failWithError("Both experiments must be test suite runs"));
                        }
                        if (baseline.status() != ExperimentStatus.COMPLETED
                                || candidate.status() != ExperimentStatus.COMPLETED) {
                            return Mono.error(failWithError("Both experiments must be completed"));
                        }
                        if (baseline.datasetVersionId() == null
                                || !baseline.datasetVersionId().equals(candidate.datasetVersionId())) {
                            return Mono.error(failWithError("Both experiments must reference the same suite version"));
                        }
                        var verified = VerifiedTestSuitePair.builder()
                                .pair(pair)
                                .versionId(baseline.datasetVersionId())
                                .build();
                        return versionDao.getTestSuitePairItems(verified, criteria);
                    });
        });
    }

    private Mono<Experiment> findPairExperiment(UUID experimentId, UUID datasetId) {
        return experimentDAO.getMetadataById(experimentId)
                .filter(experiment -> datasetId.equals(experiment.datasetId()))
                .switchIfEmpty(Mono.error(new NotFoundException("Experiment not found on this test suite")));
    }

    private Mono<DatasetItemPage> getItemsInternal(
            int page, int size, @NonNull DatasetItemSearchCriteria datasetItemSearchCriteria) {

        if (StringUtils.isNotBlank(datasetItemSearchCriteria.versionHashOrTag())) {
            // Fetch versioned (immutable) items from dataset_item_versions table
            log.info("Finding versioned dataset items by '{}', page '{}', size '{}'", datasetItemSearchCriteria, page,
                    size);

            return Mono.deferContextual(ctx -> {
                String workspaceId = ctx.get(RequestContext.WORKSPACE_ID);

                // Resolve version hash/tag to version ID
                UUID versionId = versionService.resolveVersionId(workspaceId,
                        datasetItemSearchCriteria.datasetId(),
                        datasetItemSearchCriteria.versionHashOrTag());
                log.info("Resolved version '{}' to version ID '{}' for dataset '{}'",
                        datasetItemSearchCriteria.versionHashOrTag(), versionId, datasetItemSearchCriteria.datasetId());

                // For versioned items, hasDraft is always false (concept doesn't apply to immutable versions)
                return versionDao.getItems(datasetItemSearchCriteria, page, size, versionId)
                        .defaultIfEmpty(DatasetItemPage.empty(page, sortingFactory.getSortableFields()));
            });
        } else if (featureFlags.isDatasetVersioningEnabled()) {
            // Versioning toggle is ON
            return Mono.deferContextual(ctx -> {
                String workspaceId = ctx.get(RequestContext.WORKSPACE_ID);

                if (datasetItemSearchCriteria.allDatasetExperiments()) {
                    return getItemsWithAllDatasetExperimentItems(datasetItemSearchCriteria, page, size,
                            workspaceId);
                }

                // If experimentIds are present, fetch items using experiment-specific versions
                if (CollectionUtils.isNotEmpty(datasetItemSearchCriteria.experimentIds())) {
                    log.info(
                            "Finding dataset items with experiment items by '{}', page '{}', size '{}' (using experiment-specific versions)",
                            datasetItemSearchCriteria, page, size);

                    return getItemsWithExperimentItems(datasetItemSearchCriteria, page, size,
                            workspaceId);
                }

                // Otherwise, fetch items from the latest version
                log.info("Finding latest version dataset items by '{}', page '{}', size '{}'",
                        datasetItemSearchCriteria, page, size);
                return getItemsFromLatestVersion(datasetItemSearchCriteria, page, size, workspaceId);
            });
        } else {
            // Versioning toggle is OFF: fetch items from dataset_items table
            log.info("Finding draft dataset items by '{}', page '{}', size '{}'",
                    datasetItemSearchCriteria, page, size);

            return dao.getItems(datasetItemSearchCriteria, page, size)
                    .defaultIfEmpty(DatasetItemPage.empty(page, sortingFactory.getSortableFields()));
        }
    }

    private Mono<DatasetItemPage> getItemsFromLatestVersion(DatasetItemSearchCriteria criteria, int page, int size,
            String workspaceId) {
        Optional<DatasetVersion> latestVersion = versionService.getLatestVersion(criteria.datasetId(), workspaceId);

        if (latestVersion.isEmpty()) {
            // No versions exist yet - fall back to legacy items
            log.info("No versions found for dataset '{}', falling back to draft items", criteria.datasetId());
            return dao.getItems(criteria, page, size)
                    .defaultIfEmpty(DatasetItemPage.empty(page, sortingFactory.getSortableFields()));
        }

        UUID versionId = latestVersion.get().id();
        log.info("Fetching items from latest version '{}' for dataset '{}'", versionId, criteria.datasetId());

        return versionDao.getItems(criteria, page, size, versionId)
                .defaultIfEmpty(DatasetItemPage.empty(page, sortingFactory.getSortableFields()));
    }

    /**
     * Helper method to get the fallback version ID for a dataset.
     * Returns the latest version ID if it exists, otherwise returns empty.
     *
     * @param datasetId The dataset ID
     * @param workspaceId The workspace ID
     * @return Optional containing the fallback version ID, or empty if no versions exist
     */
    private Optional<UUID> getFallbackVersionId(UUID datasetId, String workspaceId) {
        Optional<DatasetVersion> latestVersion = versionService.getLatestVersion(datasetId, workspaceId);

        if (latestVersion.isEmpty()) {
            log.error("No versions found for dataset '{}' when versioning is enabled", datasetId);
            return Optional.empty();
        }

        return Optional.of(latestVersion.get().id());
    }

    /**
     * Helper method to get experiment items stats using the legacy DAO.
     * This is used as a fallback when versioning is disabled or no versions exist yet.
     *
     * @param datasetId The dataset ID
     * @param experimentIds The experiment IDs
     * @param filters The filters to apply
     * @return Mono containing the project stats
     */
    private Mono<ProjectStats> getExperimentItemsStatsFromLegacyDao(UUID datasetId,
            Set<UUID> experimentIds,
            List<ExperimentsComparisonFilter> filters) {
        return dao.getExperimentItemsStats(datasetId, experimentIds, filters)
                .switchIfEmpty(Mono.just(ProjectStats.empty()))
                .doOnSuccess(stats -> log.info("Found experiment items stats for dataset '{}', count '{}'",
                        datasetId, stats.stats().size()));
    }

    private Mono<DatasetItemPage> getItemsWithAllDatasetExperimentItems(DatasetItemSearchCriteria criteria,
            int page, int size, String workspaceId) {
        log.info("Finding dataset items with all experiment items for dataset '{}', page '{}', size '{}'",
                criteria.datasetId(), page, size);

        return findDatasetExperimentIds(workspaceId, criteria.datasetId(), criteria.experimentsDatasetVersions())
                .flatMap(experimentIds -> {
                    if (experimentIds.isEmpty()) {
                        return Mono.just(DatasetItemPage.empty(page, sortingFactory.getSortableFields()));
                    }
                    return getItemsWithExperimentItems(criteria.toBuilder().experimentIds(experimentIds).build(),
                            page, size, workspaceId);
                });
    }

    @Override
    public Flux<ExperimentItem> streamExperimentItems(@NonNull UUID datasetId,
            @NonNull DatasetExperimentItemStreamRequest request, @NonNull List<DatasetItemFilter> filters,
            @NonNull String workspaceId) {
        // Resolves the versions eagerly, so an unknown version fails the request before the stream starts
        var experimentIdsMono = findDatasetExperimentIds(workspaceId, datasetId, request.datasetVersions());

        return experimentIdsMono.flatMapMany(experimentIds -> {
            if (experimentIds.isEmpty()) {
                return Flux.empty();
            }
            return versionDao.streamExperimentItems(DatasetExperimentItemStreamCriteria.builder()
                    .datasetId(datasetId)
                    .experimentIds(experimentIds)
                    .fallbackVersionId(
                            getFallbackVersionId(datasetId, workspaceId).map(UUID::toString).orElse(""))
                    .filters(filters)
                    .limit(request.limit())
                    .lastRetrievedExperimentId(request.lastRetrievedExperimentId())
                    .lastRetrievedId(request.lastRetrievedId())
                    .truncate(request.truncate())
                    .build());
        });
    }

    /**
     * Regular experiments on the dataset, optionally only those run against one of the given versions (hash or
     * tag; empty means every version). Experiments created before dataset versioning carry no version and match
     * only when the latest version is among the requested ones. Versions are resolved on call, not on
     * subscription, so an unknown one fails the request before any query runs.
     */
    private Mono<Set<UUID>> findDatasetExperimentIds(String workspaceId, UUID datasetId,
            Set<String> versionHashesOrTags) {
        Set<UUID> versionIds = emptyIfNull(versionHashesOrTags).stream()
                .map(hashOrTag -> versionService.resolveVersionId(workspaceId, datasetId, hashOrTag))
                .collect(toUnmodifiableSet());
        boolean includeUnversioned = !versionIds.isEmpty() && versionService
                .getLatestVersionId(datasetId, workspaceId).map(versionIds::contains).orElse(false);

        log.info("Finding experiments for dataset '{}', versions '{}', include unversioned '{}'", datasetId,
                versionIds, includeUnversioned);

        return experimentDAO.findIdsByDatasetId(datasetId, versionIds, includeUnversioned);
    }

    private Mono<DatasetItemPage> getItemsWithExperimentItems(DatasetItemSearchCriteria criteria,
            int page, int size, String workspaceId) {
        Optional<UUID> fallbackVersionId = getFallbackVersionId(criteria.datasetId(), workspaceId);

        // When the dataset no longer exists (e.g. test suite deleted), version records are gone from MySQL.
        // Use an empty string as a harmless placeholder: test suite experiments always carry their own explicit
        // dataset_version_id in ClickHouse, so the empty fallback is never used for matching, and assertion_results
        // are still returned correctly via the versioned query.
        String resolvedFallbackVersionId = fallbackVersionId.map(UUID::toString).orElseGet(() -> {
            log.info(
                    "No versions found for dataset '{}', using empty string as fallback version to query experiment items",
                    criteria.datasetId());
            return "";
        });

        log.info(
                "Fetching items with experiment items for dataset '{}', using version '{}' as fallback for experiments without explicit version",
                criteria.datasetId(), resolvedFallbackVersionId);

        return versionDao.getItemsWithExperimentItems(criteria, page, size, resolvedFallbackVersionId)
                .defaultIfEmpty(DatasetItemPage.empty(page, sortingFactory.getSortableFields()));
    }

    public Mono<ProjectStats> getExperimentItemsStats(@NonNull UUID datasetId,
            @NonNull Set<UUID> experimentIds,
            List<ExperimentsComparisonFilter> filters) {
        log.info("Getting experiment items stats for dataset '{}' and experiments '{}' with filters '{}'", datasetId,
                experimentIds, filters);

        if (!featureFlags.isDatasetVersioningEnabled()) {
            // Feature toggle OFF - use legacy DAO
            log.debug("Dataset versioning disabled, using legacy DAO for stats");
            return getExperimentItemsStatsFromLegacyDao(datasetId, experimentIds, filters);
        }

        // Feature toggle ON - use versioned DAO with experiment-specific versions
        return Mono.deferContextual(ctx -> {
            String workspaceId = ctx.get(RequestContext.WORKSPACE_ID);
            Optional<UUID> fallbackVersionId = getFallbackVersionId(datasetId, workspaceId);

            if (fallbackVersionId.isEmpty()) {
                // No versions exist yet - fall back to legacy DAO
                log.info("No versions found for dataset '{}', falling back to legacy DAO for stats", datasetId);
                return getExperimentItemsStatsFromLegacyDao(datasetId, experimentIds, filters);
            }

            log.debug(
                    "Dataset versioning enabled, using version '{}' as fallback for experiments without explicit version",
                    fallbackVersionId.get());
            return versionDao.getExperimentItemsStats(datasetId, fallbackVersionId.get(), experimentIds, filters)
                    .switchIfEmpty(Mono.just(ProjectStats.empty()))
                    .doOnSuccess(stats -> log.info(
                            "Found experiment items stats for dataset '{}', count '{}' (using experiment-specific versions with fallback '{}')",
                            datasetId, stats.stats().size(), fallbackVersionId.get()));
        });
    }

    @Override
    @WithSpan
    public Mono<DatasetVersion> applyDeltaChanges(@NonNull UUID datasetId,
            @NonNull DatasetItemChanges changes, boolean override) {

        // Serialize under the per-dataset lock like every other version-creating path so the
        // is-latest check and the 'latest' flip are atomic. Without it, the check-then-act at
        // isLatestVersion(...) below is a TOCTOU: a concurrent writer can move 'latest' between the
        // check and the flip, reopening the OPIK-7264 lost-update on this endpoint (OPIK-7383).
        return withDatasetVersionLock(datasetId, Mono.deferContextual(ctx -> {
            String workspaceId = ctx.get(RequestContext.WORKSPACE_ID);
            String userName = ctx.get(RequestContext.USER_NAME);

            log.info("Applying delta changes for dataset '{}', baseVersion '{}', override '{}'",
                    datasetId, changes.baseVersion(), override);

            // OPIK-6696: copy_from_dataset_id and copy_from_version_id must be set together. Shares the
            // rule and error text with DatasetItemBatchValidator (the DatasetItemBatch endpoint).
            if (!DatasetItemBatchValidator.isCopyFromPairConsistent(changes.copyFromDatasetId(),
                    changes.copyFromVersionId())) {
                return Mono.error(new BadRequestException(DatasetItemBatchValidator.COPY_FROM_PAIR_MESSAGE));
            }

            // Verify dataset exists (using explicit workspaceId since we're in reactive context)
            datasetService.findById(datasetId, workspaceId, null);

            // The baseVersion is the version ID directly (not a hash or tag)
            UUID baseVersionId = changes.baseVersion();

            // No base version: create the first version (metadata only, no item delta)
            if (baseVersionId == null) {
                if (!override) {
                    return Mono.error(new BadRequestException(
                            "baseVersion is required. Use override=true to create the first version without a base."));
                }
                if (versionService.hasVersions(workspaceId, datasetId)) {
                    return Mono.error(new BadRequestException(
                            "baseVersion is required when the dataset already has versions."));
                }
                boolean hasItems = (changes.addedItems() != null && !changes.addedItems().isEmpty())
                        || (changes.editedItems() != null && !changes.editedItems().isEmpty())
                        || (changes.deletedIds() != null && !changes.deletedIds().isEmpty());
                if (hasItems) {
                    return Mono.error(new BadRequestException(
                            "addedItems, editedItems, and deletedIds must be empty when baseVersion is null."));
                }
                // Goes through the canonical helper for its deadlock retry: the first version's 'latest' flip
                // deletes and inserts a tag row that doesn't exist yet, so concurrent first versions of
                // adjacent datasets contend on the same index gap.
                return createVersionFromDelta(
                        datasetId,
                        idGenerator.generateId(),
                        0,
                        null,
                        changes.tags(),
                        changes.changeDescription(),
                        changes.evaluators(),
                        changes.executionPolicy(),
                        Boolean.TRUE.equals(changes.clearExecutionPolicy()),
                        null,
                        // First version (baseVersionId == null): no prior 'latest' to CAS against.
                        false,
                        workspaceId,
                        userName);
            }

            // Verify the base version exists (throws NotFoundException otherwise).
            // OPIK-6390: no longer reads items_total here — UUID-pool sizing now comes from a live
            // ClickHouse count below.
            versionService.getVersionById(workspaceId, datasetId, baseVersionId);

            // Check if baseVersion is the latest (unless override is set)
            if (!override && !versionService.isLatestVersion(workspaceId, datasetId, baseVersionId)) {
                log.warn("Version conflict: baseVersion '{}' is not the latest for dataset '{}'",
                        changes.baseVersion(), datasetId);
                return Mono.error(new ClientErrorException(
                        Response.status(Response.Status.CONFLICT)
                                .entity(new ErrorMessage(List.of(
                                        "Version conflict: baseVersion is not the latest. " +
                                                "Use override=true to force creation.")))
                                .build()));
            }

            // Generate new version ID
            UUID newVersionId = idGenerator.generateId();
            log.info("Generated new version ID '{}' for dataset '{}'", newVersionId, datasetId);

            // Prepare added items (synchronous - no merging needed)
            List<DatasetItem> addedItems = prepareAddedItems(changes, datasetId);
            Set<UUID> deletedIds = changes.deletedIds() != null ? changes.deletedIds() : Set.of();

            List<DatasetItemEdit> editedItemEdits = changes.editedItems() != null ? changes.editedItems() : List.of();
            Set<UUID> editedDatasetItemIds = editedItemEdits.stream()
                    .map(DatasetItemEdit::id)
                    .filter(Objects::nonNull)
                    .collect(Collectors.toSet());

            // OPIK-6696: when copy-from coordinates are supplied, the COPY (and supporting reads:
            // pool sizing, edit-via-SELECT-INSERT) all run against the (dataset, version) pair the
            // caller supplied instead of the destination's just-minted prior version. For migrate
            // this is source v_i — stable and fully replicated, avoiding the multi-replica
            // read-after-write window.
            CopyFromCoordinates copyFrom = resolveAndValidateCopyFrom(workspaceId, changes.copyFromDatasetId(),
                    changes.copyFromVersionId(), datasetId, baseVersionId);
            UUID copyDatasetId = copyFrom.datasetId();
            UUID copyVersionId = copyFrom.versionId();

            // OPIK-6390: size the unchanged-UUID pool from a live ClickHouse count instead of the
            // MySQL items_total, which can drift below the actual row count and silently truncate
            // the copy. Excludes the same ids the subsequent applyDelta excludes from the COPY.
            Set<UUID> excludedFromCopy = new HashSet<>(deletedIds);
            excludedFromCopy.addAll(editedDatasetItemIds);

            return versionDao.countRowsInVersion(copyDatasetId, copyVersionId, excludedFromCopy, null, workspaceId)
                    .flatMap(unchangedCount -> {

                        // Generate UUIDs for all items in the correct order for ClickHouse's ORDER BY id DESC
                        // Since UUIDv7 is time-ordered (later = larger) and we sort DESC (largest first),
                        // we need to generate UUIDs in reverse order of desired appearance:
                        // 1. Unchanged items first (smallest UUIDs) - will appear LAST
                        // 2. Edited items second (middle UUIDs) - will appear in MIDDLE
                        // 3. Added items last (largest UUIDs) - will appear FIRST

                        // However, we reverse the unchanged UUID pool to maintain original order
                        List<UUID> unchangedUuids = generateUnchangedUuidsReversed(unchangedCount.intValue());
                        List<UUID> editedUuids = generateUuidPool(idGenerator, editedItemEdits.size());
                        List<UUID> addedUuids = generateUuidPool(idGenerator, addedItems.size());

                        List<DatasetItem> addedItemsWithIds = withAssignedRowIds(addedItems, addedUuids);

                        // Validate tag limits on all items being inserted or edited
                        Stream.concat(
                                addedItemsWithIds.stream().map(DatasetItem::tags),
                                editedItemEdits.stream().map(DatasetItemEdit::tags))
                                .filter(tags -> tags != null && tags.size() > TagOperations.MAX_TAGS_PER_ITEM)
                                .findFirst()
                                .ifPresent(tags -> {
                                    throw new ClientErrorException(
                                            Response.status(422)
                                                    .entity(new ErrorMessage(List.of(
                                                            TagOperations.TAG_LIMIT_ERROR)))
                                                    .build());
                                });

                        // Edit items via INSERT...SELECT (merge happens in SQL, not Java).
                        // OPIK-6696: reads source rows from copy-from coords, inserts into datasetId.
                        Mono<Long> editedCountMono = versionDao.editItemsViaSelectInsert(
                                copyDatasetId, copyVersionId,
                                datasetId, newVersionId,
                                editedItemEdits, editedUuids);

                        // Apply delta for added items + copy unchanged (exclude edited + deleted).
                        // OPIK-6696: COPY reads from copy-from coords, writes into datasetId/newVersionId.
                        return editedCountMono
                                .flatMap(editedCount -> versionDao.applyDelta(datasetId, newVersionId,
                                        addedItemsWithIds, List.of(), deletedIds, unchangedUuids,
                                        editedDatasetItemIds, copyDatasetId, copyVersionId)
                                        .map(otherCount -> editedCount + otherCount))
                                .flatMap(itemsTotal -> {
                                    log.info("Applied delta to dataset '{}': itemsTotal '{}'", datasetId, itemsTotal);

                                    return createVersionFromDelta(
                                            datasetId,
                                            newVersionId,
                                            itemsTotal.intValue(),
                                            baseVersionId,
                                            changes.tags(),
                                            changes.changeDescription(),
                                            changes.evaluators(),
                                            changes.executionPolicy(),
                                            Boolean.TRUE.equals(changes.clearExecutionPolicy()),
                                            null, // No batch group ID
                                            // CAS the 'latest' flip against baseVersionId unless override=true,
                                            // which intentionally branches off a possibly-non-latest base.
                                            !override,
                                            workspaceId,
                                            userName);
                                });
                    });
        }));
    }

    /**
     * Prepares added items by setting their stable IDs.
     * For new items, we generate a new stable ID.
     */
    private List<DatasetItem> prepareAddedItems(DatasetItemChanges changes, UUID datasetId) {
        if (changes.addedItems() == null || changes.addedItems().isEmpty()) {
            return List.of();
        }

        return changes.addedItems().stream()
                .map(item -> {
                    // Generate new stable ID for new items
                    UUID stableId = idGenerator.generateId();
                    // Set datasetItemId (stable ID) but leave id null - it will be assigned later in this method
                    return item.toBuilder()
                            .id(null)
                            .datasetItemId(stableId)
                            .datasetId(datasetId)
                            .build();
                })
                .toList();
    }

    @Override
    @WithSpan
    public Mono<Void> save(@NonNull DatasetItemBatch batch) {

        if (!featureFlags.isDatasetVersioningEnabled()) {
            // Legacy: save to legacy table
            log.info("Saving items to legacy table for dataset '{}'", batch.datasetId());
            return verifyDatasetExistsAndSave(batch).then();
        }

        return getDatasetId(batch)
                .flatMap(datasetId -> Mono.deferContextual(ctx -> {

                    String workspaceId = ctx.get(RequestContext.WORKSPACE_ID);
                    String userName = ctx.get(RequestContext.USER_NAME);

                    UUID batchGroupId = batch.batchGroupId();

                    if (batchGroupId == null) {
                        // No batch_group_id: mutate the latest version (backwards compatibility)
                        log.info("Mutating latest version for dataset '{}' (no batch_group_id)", datasetId);
                        return withDatasetVersionLock(datasetId, Mono.defer(
                                () -> mutateLatestVersionWithInsert(batch, datasetId, workspaceId, userName)));
                    }

                    // batch_group_id provided: create new version with batch grouping
                    log.info("Creating version with batch grouping for dataset '{}', batch_group_id: '{}'", datasetId,
                            batchGroupId);
                    return handleGroupedInsertion(batchGroupId, batch, datasetId, workspaceId, userName);
                }))
                .then();
    }

    /**
     * Mutates the latest version by inserting/updating items.
     * Used when batchGroupId is null (backwards compatibility).
     */
    private Mono<DatasetVersion> mutateLatestVersionWithInsert(DatasetItemBatch batch, UUID datasetId,
            String workspaceId, String userName) {
        log.info("Mutating latest version for dataset '{}' with '{}' items", datasetId, batch.items().size());

        // Get the latest version
        Optional<DatasetVersion> latestVersion = versionService.getLatestVersion(datasetId, workspaceId);

        if (latestVersion.isEmpty()) {
            // No versions exist - create the first version
            log.info("No versions exist for dataset '{}', creating first version", datasetId);
            return saveItemsWithVersion(batch, datasetId, null)
                    .contextWrite(c -> c.put(RequestContext.WORKSPACE_ID, workspaceId)
                            .put(RequestContext.USER_NAME, userName));
        }

        // Version exists - insert items directly into it
        UUID latestVersionId = latestVersion.get().id();
        log.info("Inserting '{}' items into existing version '{}'", batch.items().size(), latestVersionId);

        return insertItemsIntoVersion(batch, datasetId, latestVersionId, workspaceId, userName).then(Mono.empty());
    }

    /**
     * Shared method to insert items into an existing version.
     * Handles validation, classification of new vs updated items, and count updates.
     * Used by mutateLatestVersionWithInsert and handleGroupedInsertion.
     *
     * Completes empty: no caller reads the resulting version, so the counters are applied with a single atomic
     * increment and the row is not read back.
     *
     * @param batch the batch of items to insert
     * @param datasetId the dataset ID
     * @param versionId the version ID to insert into
     * @param workspaceId the workspace ID
     * @param userName the username
     * @return Mono completing when the items are inserted and the counts updated
     */
    private Mono<Void> insertItemsIntoVersion(DatasetItemBatch batch, UUID datasetId, UUID versionId,
            String workspaceId, String userName) {
        // Validate and prepare items
        List<DatasetItem> validatedItems = addIdIfAbsent(batch);

        // Ensure all items have datasetItemId set (use id field if datasetItemId is null)
        List<DatasetItem> normalizedItems = validatedItems.stream()
                .map(item -> {
                    if (item.datasetItemId() == null) {
                        UUID stableId = item.id() != null ? item.id() : idGenerator.generateId();
                        return item.toBuilder()
                                .datasetItemId(stableId)
                                .build();
                    }
                    return item;
                })
                .toList();

        return Mono.deferContextual(ctx -> {
            // Validate spans and traces
            return validateSpans(workspaceId, normalizedItems)
                    .then(validateTraces(workspaceId, normalizedItems))
                    .then(Mono.defer(() -> {
                        // Classify incoming items as new vs updates with a lookup bounded by the batch,
                        // rather than reading the whole version out of ClickHouse (OPIK-7705).
                        Set<UUID> incomingItemIds = normalizedItems.stream()
                                .map(DatasetItem::datasetItemId)
                                .collect(Collectors.toSet());

                        return versionDao.findExistingRowIds(datasetId, versionId, incomingItemIds)
                                .collectMap(DatasetItemRowId::datasetItemId, DatasetItemRowId::rowId)
                                .flatMap(existingRowIds -> {
                                    int finalUpdatedItemsCount = existingRowIds.size();
                                    int finalNewItemsCount = incomingItemIds.size() - finalUpdatedItemsCount;
                                    long onCopiedRowCount = existingRowIds.entrySet().stream()
                                            .filter(entry -> !entry.getKey().equals(entry.getValue()))
                                            .count();

                                    log.debug(
                                            "Classified items for existing version, versionId '{}', incoming '{}', existing '{}', onCopiedRow '{}'",
                                            versionId, incomingItemIds.size(), existingRowIds.size(),
                                            onCopiedRowCount);
                                    log.info("Inserting into version '{}': new='{}', updated='{}'",
                                            versionId, finalNewItemsCount, finalUpdatedItemsCount);

                                    // Write each updated item on its existing row, so the version keeps one row per
                                    // item: the copy into the next version keeps the highest row id, and a second
                                    // row would carry the old values forward.
                                    List<DatasetItem> rowItems = normalizedItems.stream()
                                            .map(item -> Optional.ofNullable(existingRowIds.get(item.datasetItemId()))
                                                    .map(rowId -> item.toBuilder().id(rowId).build())
                                                    .orElse(item))
                                            .toList();

                                    // Insert items directly into the existing version
                                    return versionDao
                                            .insertItems(datasetId, versionId, rowItems, workspaceId, userName)
                                            .then(Mono.fromRunnable(() -> updateVersionCountsForInsert(versionId,
                                                    workspaceId, finalNewItemsCount, finalUpdatedItemsCount, userName))
                                                    .subscribeOn(Schedulers.boundedElastic()))
                                            .then();
                                });
                    }));
        }).contextWrite(c -> c.put(RequestContext.WORKSPACE_ID, workspaceId)
                .put(RequestContext.USER_NAME, userName));
    }

    /**
     * Updates version counts after inserting items into an existing version.
     * Only the new items move the total; re-sent items count as modifications.
     *
     * @param versionId The version ID to update
     * @param workspaceId The workspace ID
     * @param newItemsCount Number of new items inserted
     * @param updatedItemsCount Number of items updated
     * @param userName The user performing the update
     * @throws NotFoundException if the version no longer exists or does not belong to the workspace
     */
    private void updateVersionCountsForInsert(UUID versionId, String workspaceId, int newItemsCount,
            int updatedItemsCount, String userName) {
        updateVersionCounts(versionId, workspaceId, newItemsCount, newItemsCount, updatedItemsCount, 0, userName);
    }

    /**
     * Updates version counts after deleting items from an existing version.
     * <p>
     * Expressing the update as a delta removed the last reason either caller had to read the version first, so
     * both now skip that round-trip entirely and the arithmetic no longer depends on a snapshot staying current.
     *
     * @param versionId The version ID to update
     * @param workspaceId The workspace ID
     * @param deletedCount Number of items deleted
     * @param userName The user performing the update
     * @throws NotFoundException if the version no longer exists or does not belong to the workspace
     */
    private void updateVersionCountsForDelete(UUID versionId, String workspaceId, int deletedCount, String userName) {
        updateVersionCounts(versionId, workspaceId, -deletedCount, 0, 0, deletedCount, userName);
    }

    /**
     * Applies signed counter deltas to a version in a single atomic statement, so the arithmetic does not depend on
     * {@code withDatasetVersionLock} for mutual exclusion. A zero affected-row count means the version was removed or
     * belongs to another workspace.
     *
     * @throws NotFoundException if the version no longer exists or does not belong to the workspace
     */
    private void updateVersionCounts(UUID versionId, String workspaceId, int totalDelta, int addedDelta,
            int modifiedDelta, int deletedDelta, String userName) {
        template.inTransaction(WRITE, handle -> {
            var dao = handle.attach(DatasetVersionDAO.class);

            int updated = dao.incrementCounts(versionId, totalDelta, addedDelta, modifiedDelta, deletedDelta,
                    workspaceId, userName);

            if (updated == 0) {
                throw new NotFoundException("Version not found: '%s'".formatted(versionId));
            }
            return null;
        });
    }

    /**
     * Creates a new version with batch_group_id by reusing existing version creation logic.
     * This delegates to either createFirstVersion or createVersionWithDelta, then associates
     * the batch_group_id with the created version.
     */
    private Mono<DatasetVersion> saveItemsWithVersion(DatasetItemBatch batch, UUID datasetId, UUID batchGroupId) {
        // Defer everything so callers can wrap this in withDatasetVersionLock and be guaranteed that
        // no work (not even the item validation below) runs until the lock is acquired (OPIK-7264).
        return Mono.defer(() -> {
            if (batch.items() == null || batch.items().isEmpty()) {
                log.debug("Empty batch, skipping version creation for dataset '{}'", datasetId);
                return Mono.empty();
            }

            // Validate UUID versions and add IDs if absent
            List<DatasetItem> validatedItems = addIdIfAbsent(batch);

            return Mono.deferContextual(ctx -> {
                String workspaceId = ctx.get(RequestContext.WORKSPACE_ID);
                String userName = ctx.get(RequestContext.USER_NAME);

                log.debug("Saving items with version for dataset '{}', itemCount '{}', batchGroupId '{}'",
                        datasetId, batch.items().size(), batchGroupId);

                // Ensure dataset is migrated if lazy migration is enabled. Dataset existence is already
                // guaranteed by every caller (createFromTraces/Spans, save(), saveBatch), so no redundant
                // findById here.
                return ensureDatasetMigrated(datasetId, workspaceId)
                        // Validate span and trace workspaces before proceeding
                        .then(Mono.defer(() -> validateSpans(workspaceId, validatedItems)))
                        .then(Mono.defer(() -> validateTraces(workspaceId, validatedItems)))
                        .then(Mono.defer(() -> {

                            // Get the latest version (if exists) - using overload that takes workspaceId
                            Optional<DatasetVersion> latestVersion = versionService.getLatestVersion(datasetId,
                                    workspaceId);

                            if (latestVersion.isEmpty()) {
                                // No versions exist yet - create the first version with all items as "added"
                                return createFirstVersion(datasetId, validatedItems, batchGroupId, workspaceId,
                                        userName);
                            }

                            // Versions exist - apply delta on top of the latest. OPIK-6696: if the caller
                            // supplied copy-from coordinates, the COPY of unchanged rows will read from that
                            // (dataset, version) pair instead of the destination's just-minted prior version.
                            UUID baseVersionId = latestVersion.get().id();
                            return createVersionWithDelta(datasetId, baseVersionId, validatedItems, batchGroupId,
                                    workspaceId, userName, batch.copyFromDatasetId(), batch.copyFromVersionId());
                        }));
            });
        });
    }

    private Mono<DatasetVersion> createFirstVersion(UUID datasetId, List<DatasetItem> items,
            UUID batchGroupId, String workspaceId, String userName) {
        log.info("Creating first version for dataset '{}' with '{}' items", datasetId, items.size());

        UUID newVersionId = idGenerator.generateId();

        // All items are "added" for the first version
        // Set datasetItemId as the stable ID for each item
        // Use datasetItemId if already set, otherwise use id, otherwise generate new
        List<DatasetItem> addedItems = items.stream()
                .map(item -> {
                    UUID stableId = item.id() != null ? item.id() : idGenerator.generateId();
                    return item.toBuilder()
                            .datasetItemId(stableId)
                            .datasetId(datasetId)
                            .build();
                })
                .toList();

        // Use applyDelta with no base version items (empty copy)
        // We need a special path since there's no base version
        return versionDao.insertItems(datasetId, newVersionId, addedItems, workspaceId, userName)
                .flatMap(itemsTotal -> {
                    log.info("Inserted '{}' items for first version of dataset '{}'", itemsTotal, datasetId);

                    // Determine change description based on whether this is a batch operation
                    String changeDescription = batchGroupId != null
                            ? "Auto-created from SDK batch operation"
                            : null;

                    // Create version metadata (first version - all items are "added")
                    return createVersionFromDelta(
                            datasetId,
                            newVersionId,
                            itemsTotal.intValue(),
                            null, // No base version for first version
                            null, // No tags
                            changeDescription,
                            null, // No evaluators for first version
                            null, // No execution policy for first version
                            false, // Don't clear execution policy
                            batchGroupId,
                            true, // enforceLatestCas (no-op for first version, base is null)
                            workspaceId,
                            userName);
                });
    }

    private record CopyFromCoordinates(UUID datasetId, UUID versionId) {
    }

    // OPIK-6696: resolves the source the carry-forward COPY (and supporting reads) runs against — the
    // caller-supplied (dataset, version) pair when provided, otherwise the destination's prior version.
    // When the caller supplies coordinates, validates they resolve to a real workspace-scoped version on
    // the named dataset, throwing NotFound otherwise — without this a bogus or cross-workspace pair would
    // silently produce a version with all incoming items classified as adds and zero carry-forwards.
    private CopyFromCoordinates resolveAndValidateCopyFrom(String workspaceId, UUID copyFromDatasetId,
            UUID copyFromVersionId, UUID fallbackDatasetId, UUID fallbackVersionId) {

        if (copyFromDatasetId == null) {
            return new CopyFromCoordinates(fallbackDatasetId, fallbackVersionId);
        }

        DatasetVersion sourceVersion = versionService.getVersionById(workspaceId, copyFromDatasetId,
                copyFromVersionId);
        if (!sourceVersion.datasetId().equals(copyFromDatasetId)) {
            throw new NotFoundException(
                    "Version '%s' does not belong to dataset '%s'".formatted(copyFromVersionId, copyFromDatasetId));
        }
        return new CopyFromCoordinates(copyFromDatasetId, copyFromVersionId);
    }

    private Mono<DatasetVersion> createVersionWithDelta(UUID datasetId, UUID baseVersionId,
            List<DatasetItem> items, UUID batchGroupId, String workspaceId, String userName,
            UUID copyFromDatasetId, UUID copyFromVersionId) {

        // OPIK-6696: when copy-from coordinates are supplied, the COPY of unchanged rows and the
        // classification SELECT both read from that (dataset, version) pair instead of the
        // destination's just-minted prior version. For migrate this is source v_i — stable, fully
        // replicated, free of the multi-replica read-after-write window.
        CopyFromCoordinates copyFrom = resolveAndValidateCopyFrom(workspaceId, copyFromDatasetId, copyFromVersionId,
                datasetId, baseVersionId);
        UUID copyDatasetId = copyFrom.datasetId();
        UUID copyVersionId = copyFrom.versionId();

        log.info(
                "Creating version with delta for dataset '{}', baseVersion '{}', itemCount '{}', copyFromDatasetId '{}', copyFromVersionId '{}'",
                datasetId, baseVersionId, items.size(), copyDatasetId, copyVersionId);

        UUID newVersionId = idGenerator.generateId();

        // Get existing item IDs from the copy-from version to determine adds vs edits
        return versionDao.getItemIdsAndHashes(copyDatasetId, copyVersionId)
                .collectList()
                .flatMap(existingItems -> {
                    Set<UUID> existingItemIds = existingItems.stream()
                            .map(DatasetItemIdAndHash::itemId)
                            .collect(Collectors.toSet());

                    // Classify incoming items as added or edited
                    List<DatasetItem> addedItems = new ArrayList<>();
                    List<DatasetItem> editedItems = new ArrayList<>();

                    for (DatasetItem item : items) {
                        // Try datasetItemId first, then fall back to id for backwards compatibility
                        UUID stableId = item.datasetItemId() != null ? item.datasetItemId() : item.id();
                        if (stableId != null && existingItemIds.contains(stableId)) {
                            // Existing item - treat as edit
                            editedItems.add(item.toBuilder()
                                    .datasetItemId(stableId)
                                    .datasetId(datasetId)
                                    .build());
                        } else {
                            // New item - treat as add
                            UUID newItemId = stableId != null ? stableId : idGenerator.generateId();
                            addedItems.add(item.toBuilder()
                                    .datasetItemId(newItemId)
                                    .datasetId(datasetId)
                                    .build());
                        }
                    }

                    log.info("Classified items: added='{}', edited='{}' for dataset '{}'",
                            addedItems.size(), editedItems.size(), datasetId);

                    // Calculate unchanged items: items in copy-from version that are NOT being edited
                    Set<UUID> editedItemIds = editedItems.stream()
                            .map(DatasetItem::datasetItemId)
                            .collect(Collectors.toSet());
                    int unchangedItemCount = (int) existingItems.stream()
                            .filter(item -> !editedItemIds.contains(item.itemId()))
                            .count();

                    // Generate UUIDs for unchanged, added, and edited items
                    List<UUID> unchangedUuids = generateUnchangedUuidsReversed(unchangedItemCount);
                    List<UUID> addedUuids = generateUuidPool(idGenerator, addedItems.size());

                    // Assign row IDs to added items
                    List<DatasetItem> addedItemsWithIds = withAssignedRowIds(addedItems, addedUuids);

                    // Apply delta changes - no deletions in PUT flow. COPY reads from copy-from coords.
                    return versionDao.applyDelta(datasetId, newVersionId,
                            addedItemsWithIds, editedItems, Set.of(), unchangedUuids,
                            Set.of(), copyDatasetId, copyVersionId)
                            .flatMap(itemsTotal -> {
                                log.info("Applied delta to dataset '{}': itemsTotal '{}'", datasetId, itemsTotal);

                                // Determine change description based on whether this is a batch operation
                                String changeDescription = batchGroupId != null
                                        ? "Auto-created from SDK batch operation"
                                        : null;

                                // Create version metadata
                                return createVersionFromDelta(
                                        datasetId,
                                        newVersionId,
                                        itemsTotal.intValue(),
                                        baseVersionId,
                                        null, // No tags
                                        changeDescription,
                                        null, // Inherit evaluators from base version
                                        null, // Inherit execution policy from base version
                                        false, // Don't clear execution policy
                                        batchGroupId,
                                        true, // enforceLatestCas: diffs against current latest under lock
                                        workspaceId,
                                        userName);
                            });
                });
    }

    /**
    * Canonical method to create a dataset version from delta changes.
    * All other createVersionFromDelta overloads delegate to this method.
    *
    * @param datasetId the dataset ID
    * @param newVersionId the new version ID
    * @param itemsTotal total number of items in the new version
    * @param baseVersionId base version ID (null for first version)
    * @param tags version tags (null if not specified)
    * @param changeDescription description of changes (null for auto-generated)
    * @param batchGroupId batch group ID (null if not a batch operation)
    * @param workspaceId workspace ID
    * @param userName user name
    * @return Mono emitting the created DatasetVersion
    */
    private Mono<DatasetVersion> createVersionFromDelta(
            UUID datasetId,
            UUID newVersionId,
            int itemsTotal,
            UUID baseVersionId,
            List<String> tags,
            String changeDescription,
            List<EvaluatorItem> evaluators,
            ExecutionPolicy executionPolicy,
            boolean clearExecutionPolicy,
            UUID batchGroupId,
            boolean enforceLatestCas,
            String workspaceId,
            String userName) {

        return Mono.fromCallable(() -> versionService.createVersionFromDelta(
                datasetId,
                newVersionId,
                itemsTotal,
                baseVersionId,
                tags,
                changeDescription,
                evaluators,
                executionPolicy,
                clearExecutionPolicy,
                batchGroupId,
                enforceLatestCas,
                workspaceId,
                userName))
                .subscribeOn(Schedulers.boundedElastic())
                .retryWhen(RetryUtils.handleOnDeadLocks())
                .doOnSuccess(version -> {
                    if (baseVersionId == null) {
                        log.info("Created first version '{}' for dataset '{}' with hash '{}'",
                                version.id(), datasetId, version.versionHash());
                    } else {
                        log.info("Created version '{}' for dataset '{}' with hash '{}'",
                                version.id(), datasetId, version.versionHash());
                    }
                });
    }

    /**
     * Generate UUIDs for unchanged items, reversed to maintain their original order.
     * This is necessary because ClickHouse sorts by id DESC, and UUIDv7 is time-ordered.
     */
    private List<UUID> generateUnchangedUuidsReversed(int count) {
        List<UUID> uuids = generateUuidPool(idGenerator, count);
        List<UUID> reversed = new ArrayList<>(uuids);
        Collections.reverse(reversed);
        return reversed;
    }

    /**
     * OPIK-6390 helper: applies a delta that only edits and/or deletes items, sizing the
     * unchanged-UUID pool from a live ClickHouse count of the base version (excluding the
     * stable IDs being edited or deleted). Replaces the previous use of
     * {@code DatasetVersion.itemsTotal()}, which can drift below the actual row count.
     *
     * <p>Callers that also INSERT new items (the full add/edit/delete flow in
     * {@code applyDeltaChanges}) keep their inline orchestration because they need to run
     * {@code editItemsViaSelectInsert} separately and combine its row count with the
     * {@code applyDelta} result.
     *
     * @param editedItems items to re-insert in the new version with the same stable id
     * @param deletedIds stable IDs to drop from the new version (callers that did an upstream
     *        batch update pass the updated IDs here so they're excluded from the copy)
     * @return total row count in the new version (passed through from applyDelta)
     */
    private Mono<Long> applyEditDeleteWithLiveCount(
            UUID datasetId, UUID baseVersionId, UUID newVersionId,
            List<DatasetItem> editedItems, Set<UUID> deletedIds,
            String workspaceId) {

        Set<UUID> excludedFromCopy = new HashSet<>(deletedIds);
        editedItems.stream()
                .map(DatasetItem::datasetItemId)
                .filter(Objects::nonNull)
                .forEach(excludedFromCopy::add);

        return versionDao.countRowsInVersion(datasetId, baseVersionId, excludedFromCopy, null, workspaceId)
                .flatMap(unchangedCount -> {
                    List<UUID> unchangedUuids = generateUnchangedUuidsReversed(unchangedCount.intValue());
                    // Same-dataset copy (no copy-from override) — source = target = (datasetId, baseVersionId).
                    return versionDao.applyDelta(datasetId, newVersionId,
                            List.of(), // no added items in this flow
                            editedItems,
                            deletedIds,
                            unchangedUuids,
                            Set.of(),
                            datasetId, baseVersionId);
                });
    }

    /**
     * Assigns row IDs to a list of dataset items.
     * Creates new DatasetItem instances with the specified UUIDs as their row IDs.
     *
     * @param items the items to assign row IDs to
     * @param uuids the UUIDs to use as row IDs (must have same size as items)
     * @return new list with items containing assigned row IDs
     */
    private List<DatasetItem> withAssignedRowIds(List<DatasetItem> items, List<UUID> uuids) {
        return IntStream.range(0, items.size())
                .mapToObj(i -> items.get(i).toBuilder()
                        .id(uuids.get(i))
                        .build())
                .toList();
    }

    /**
     * Deletes items from an existing version (subsequent batches with same batch_group_id).
     * Similar to appendItemsToVersion for inserts, but removes items instead.
     * Note: Only supports deletion by explicit item IDs. Filter-based deletions cannot be batched
     * because the client doesn't know which items will be deleted.
     */
    private Mono<Void> deleteItemsFromExistingVersion(
            Set<UUID> ids, UUID datasetId, UUID versionId, String workspaceId, String userName) {

        log.info("Deleting items from existing version '{}' for dataset '{}'", versionId, datasetId);

        // Only explicit IDs are supported for batched deletions
        if (CollectionUtils.isEmpty(ids)) {
            log.warn("Batched deletion requires explicit item IDs. Filters are not supported for batched deletions.");
            return Mono.empty();
        }

        return Mono.defer(() -> {
            // The counters are applied as a delta, so no pre-delete snapshot of the version is read here:
            // fetching one would be a synchronous MySQL round-trip per batch purely to enrich a log line.
            log.info("deleteItemsFromExistingVersion: attempting to remove '{}' items from version '{}'",
                    ids.size(), versionId);

            // Remove items from the version
            return versionDao.removeItemsFromVersion(datasetId, versionId, ids, workspaceId)
                    .flatMap(deletedCount -> {
                        log.info("deleteItemsFromExistingVersion: removeItemsFromVersion returned deletedCount='{}'",
                                deletedCount);

                        if (deletedCount == 0) {
                            log.info("No items deleted from version '{}'", versionId);
                            return Mono.<Void>empty();
                        }

                        // Update version counts in MySQL
                        return Mono.fromCallable(() -> {
                            updateVersionCountsForDelete(versionId, workspaceId, deletedCount.intValue(), userName);
                            log.info("Deleted '{}' items from version '{}'", deletedCount, versionId);
                            return null;
                        }).subscribeOn(Schedulers.boundedElastic());
                    })
                    .then();
        });
    }

    /**
     * Deletes items from an existing version using filters.
     * This is used for filter-based deletions when createVersion=false.
     * Null or empty filter list means "delete all" (no filters = match everything).
     */
    private Mono<Void> deleteItemsFromExistingVersionByFilters(UUID datasetId, UUID versionId,
            List<DatasetItemFilter> filters, String workspaceId, String userName) {

        log.info(
                "Deleting items from existing version '{}' for dataset '{}' using filters (null or empty = delete all)",
                versionId, datasetId);

        return Mono.defer(() -> {
            // Counters are applied as a delta, so no pre-delete version snapshot is read here -- see
            // deleteItemsFromExistingVersion for why.

            // Remove items matching filters from the version
            return versionDao.removeItemsFromVersionByFilters(datasetId, versionId, filters, workspaceId)
                    .flatMap(deletedCount -> {
                        log.info(
                                "deleteItemsFromExistingVersionByFilters: removeItemsFromVersionByFilters returned deletedCount='{}'",
                                deletedCount);

                        if (deletedCount == 0) {
                            log.info("No items deleted from version '{}'", versionId);
                            return Mono.<Void>empty();
                        }

                        // Update version counts in MySQL
                        return Mono.fromCallable(() -> {
                            updateVersionCountsForDelete(versionId, workspaceId, deletedCount.intValue(), userName);
                            log.info("Deleted '{}' items from version '{}'", deletedCount, versionId);
                            return null;
                        }).subscribeOn(Schedulers.boundedElastic());
                    })
                    .then();
        });
    }

    /**
     * Resolves the dataset ID that owns the given stable dataset item IDs.
     * Validates that all items belong to the same dataset.
     *
     * @param itemIds stable dataset_item_id values
     * @return Mono emitting the resolved datasetId, or empty if none found
     */
    private Mono<UUID> resolveDatasetIdFromItemIds(Set<UUID> itemIds) {
        return versionDao.resolveDatasetIdsFromItemIds(itemIds)
                .flatMap(datasetIds -> {
                    if (datasetIds.isEmpty()) {
                        return Mono.empty();
                    }
                    if (datasetIds.size() > 1) {
                        log.error("Item IDs span multiple datasets: '{}'", datasetIds);
                        return Mono.error(new BadRequestException(
                                "Cannot operate on items across multiple datasets"));
                    }
                    return Mono.just(datasetIds.getFirst());
                });
    }

    private Mono<UUID> getDatasetIdOrResolveItemDatasetId(UUID datasetId, Set<UUID> ids) {
        if (datasetId != null) {
            return Mono.just(datasetId);
        } else if (CollectionUtils.isNotEmpty(ids)) {
            return resolveDatasetIdFromItemIds(ids);
        } else {
            return Mono.error(new BadRequestException("Must provide either datasetId or itemIds"));
        }
    }

    /**
     * Handles grouped deletion operations using batch_group_id.
     * If a version exists for the batch_group_id, appends deletions to it.
     * Otherwise, creates a new version with the deletions.
     * Maps incoming row IDs to stable dataset_item_ids before processing.
     *
     * @param batchGroupId the batch group ID
     * @param ids          the item IDs to delete (maybe UI row IDs)
     * @param datasetId    the resolved dataset ID
     * @param filters      optional filters
     * @param workspaceId  the workspace ID
     * @param userName     the username
     * @return Mono completing when deletion is done
     */
    private Mono<Void> handleGroupedDeletion(UUID batchGroupId, Set<UUID> ids, UUID datasetId,
            List<DatasetItemFilter> filters, String workspaceId, String userName) {
        // Defer so nothing runs until the caller's withDatasetVersionLock is held (OPIK-7264).
        return Mono.defer(() -> {
            // For filter-based deletions, ids is null - skip mapping and proceed directly
            if (ids == null) {
                return proceedWithGroupedDeletion(batchGroupId, Set.of(), datasetId, filters, workspaceId, userName);
            }

            if (datasetId != null) {
                return proceedWithGroupedDeletion(batchGroupId, ids, datasetId, filters, workspaceId, userName);
            }

            return resolveDatasetIdFromItemIds(ids)
                    .flatMap(resolvedId -> {
                        log.info("Resolved dataset '{}' for batch_group_id '{}'", resolvedId, batchGroupId);
                        return proceedWithGroupedDeletion(batchGroupId, ids, resolvedId, filters, workspaceId,
                                userName);
                    });
        });
    }

    /**
     * Proceeds with grouped deletion after row IDs have been mapped to dataset_item_ids.
     */
    private Mono<Void> proceedWithGroupedDeletion(UUID batchGroupId, Set<UUID> datasetItemIds, UUID datasetId,
            List<DatasetItemFilter> filters, String workspaceId, String userName) {
        return Mono.fromCallable(() -> versionService.findByBatchGroupId(batchGroupId, datasetId, workspaceId))
                .subscribeOn(Schedulers.boundedElastic())
                .flatMap(optionalVersion -> {
                    if (optionalVersion.isPresent()) {
                        // Version exists - this is a subsequent batch of deletions
                        var existingVersion = optionalVersion.get();
                        log.info("Deleting '{}' items from existing version '{}' for batch_group_id '{}'",
                                datasetItemIds.size(), existingVersion.id(), batchGroupId);
                        return deleteItemsFromExistingVersion(datasetItemIds, datasetId,
                                existingVersion.id(), workspaceId, userName);
                    } else {
                        // No version with this batch_group_id - create new version with deletions
                        log.info("Creating new version with batch_group_id '{}' for dataset '{}' with '{}' deletions",
                                batchGroupId, datasetId, datasetItemIds.size());
                        return deleteItemsWithVersion(datasetItemIds, datasetId, filters, workspaceId, userName,
                                batchGroupId);
                    }
                });
    }

    /**
     * Handles grouped insertion operations using batch_group_id.
     * If a version exists for the batch_group_id, appends items to it.
     * Otherwise, creates a new version with the items.
     *
     * @param batchGroupId the batch group ID
     * @param batch the batch of items to insert
     * @param datasetId the dataset ID
     * @param workspaceId the workspace ID
     * @param userName the username
     * @return Mono emitting the newly created version when this batch mints one, or completing empty when the
     *         batch appends to a version an earlier batch in the same group already created
     */
    private Mono<DatasetVersion> handleGroupedInsertion(UUID batchGroupId, DatasetItemBatch batch,
            UUID datasetId, String workspaceId, String userName) {
        return findGroupVersion(batchGroupId, datasetId, workspaceId)
                .flatMap(optionalVersion -> {
                    if (optionalVersion.isPresent()) {
                        // Version exists - append items to it
                        var existingVersion = optionalVersion.get();
                        log.info("Appending items to existing group version; batchGroupId='{}' versionId='{}' "
                                + "itemCount='{}'", batchGroupId, existingVersion.id(), batch.items().size());
                        return appendToGroupVersion(batch, datasetId, existingVersion.id(), workspaceId, userName);
                    }
                    return withDatasetVersionLock(datasetId,
                            findGroupVersion(batchGroupId, datasetId, workspaceId)
                                    .flatMap(recheck -> {
                                        if (recheck.isPresent()) {
                                            log.debug(
                                                    "Concurrent group version creation detected; batchGroupId='{}' itemCount='{}'",
                                                    batchGroupId, batch.items().size());
                                            return appendToGroupVersion(batch, datasetId, recheck.get().id(),
                                                    workspaceId, userName);
                                        }
                                        log.info("Creating new group version; batchGroupId='{}' datasetId='{}'",
                                                batchGroupId, datasetId);
                                        return saveItemsWithVersion(batch, datasetId, batchGroupId)
                                                .contextWrite(ctx -> ctx
                                                        .put(RequestContext.WORKSPACE_ID, workspaceId)
                                                        .put(RequestContext.USER_NAME, userName));
                                    }));
                });
    }

    private Mono<Optional<DatasetVersion>> findGroupVersion(UUID batchGroupId, UUID datasetId, String workspaceId) {
        return Mono.fromCallable(() -> versionService.findByBatchGroupId(batchGroupId, datasetId, workspaceId))
                .subscribeOn(Schedulers.boundedElastic());
    }

    private Mono<DatasetVersion> appendToGroupVersion(DatasetItemBatch batch, UUID datasetId, UUID versionId,
            String workspaceId, String userName) {
        return Mono.defer(() -> insertItemsIntoVersion(batch, datasetId, versionId, workspaceId, userName))
                .then(Mono.<DatasetVersion>empty());
    }

    /**
     * Ensures a dataset is migrated to the versioning system if lazy migration is enabled.
     * <p>
     * This method checks if lazy migration is enabled in the configuration. If so, it calls
     * the migration service to ensure the dataset has been migrated before proceeding
     * with the CRUD operation.
     *
     * @param datasetId   the dataset ID to ensure is migrated
     * @param workspaceId the workspace ID
     * @return a Mono that completes when the dataset is ensured to be migrated (or immediately if lazy migration is disabled)
     */
    @Override
    public Mono<Void> ensureDatasetMigrated(UUID datasetId, String workspaceId) {
        if (!config.getDatasetVersioningMigration().isLazyEnabled()) {
            return Mono.empty();
        }

        log.debug("Lazy migration is enabled, ensuring dataset '{}' is migrated", datasetId);
        return migrationService.ensureDatasetMigrated(datasetId, workspaceId);
    }

}
