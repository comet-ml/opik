package com.comet.opik.domain;

import com.clickhouse.client.ClickHouseException;
import com.comet.opik.api.Dataset;
import com.comet.opik.api.DatasetLastOptimizationCreated;
import com.comet.opik.api.ErrorInfo;
import com.comet.opik.api.Optimization;
import com.comet.opik.api.OptimizationStatus;
import com.comet.opik.api.OptimizationStudioLog;
import com.comet.opik.api.OptimizationUpdate;
import com.comet.opik.api.events.OptimizationCreated;
import com.comet.opik.api.events.OptimizationsDeleted;
import com.comet.opik.domain.attachment.PreSignerService;
import com.comet.opik.domain.optimization.OptimizationLogSyncService;
import com.comet.opik.infrastructure.OpikConfiguration;
import com.comet.opik.infrastructure.auth.RequestContext;
import com.comet.opik.infrastructure.bi.AnalyticsService;
import com.comet.opik.infrastructure.lock.LockService;
import com.comet.opik.infrastructure.queues.Queue;
import com.comet.opik.infrastructure.queues.QueueProducer;
import com.comet.opik.utils.JsonUtils;
import com.google.common.base.Preconditions;
import com.google.common.eventbus.EventBus;
import com.google.inject.ImplementedBy;
import io.opentelemetry.instrumentation.annotations.WithSpan;
import jakarta.annotation.Nullable;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.ClientErrorException;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.core.Response;
import lombok.Builder;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.collections4.CollectionUtils;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.time.DurationFormatUtils;
import org.redisson.api.RedissonReactiveClient;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;
import reactor.util.context.Context;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.AbstractMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.stream.Collectors;

import static com.comet.opik.utils.ErrorUtils.failWithNotFound;

@ImplementedBy(OptimizationServiceImpl.class)
public interface OptimizationService {

    Mono<UUID> upsert(@NonNull Optimization optimization);

    Mono<Optimization> getById(UUID id);

    Mono<Optimization.OptimizationPage> find(int page, int size, OptimizationSearchCriteria searchCriteria);

    Mono<Long> count(OptimizationSearchCriteria searchCriteria);

    Mono<Void> delete(@NonNull Set<UUID> ids);

    Flux<DatasetLastOptimizationCreated> getMostRecentCreatedOptimizationFromDatasets(Set<UUID> datasetIds);

    Mono<Long> update(UUID commentId, OptimizationUpdate update);

    Mono<Long> updateDatasetDeleted(Set<UUID> datasetIds);

    // Studio methods
    Mono<OptimizationStudioLog> generateStudioLogsResponse(UUID optimizationId);

    /**
     * Transition studio runs stuck in a non-terminal status past the given thresholds to {@code ERROR},
     * recording a human-readable reason in their logs (OPIK-7159). Called by the stalled-run reaper.
     *
     * @return the number of runs transitioned to ERROR in this pass.
     */
    Mono<Long> reconcileStalledStudioOptimizations(Duration initializedTimeout, Duration runningTimeout,
            Duration runningHardTimeout, Duration lookbackMargin, int batchSize, int candidateScanFactor);
}

@Singleton
@RequiredArgsConstructor(onConstructor = @__(@Inject))
@Slf4j
class OptimizationServiceImpl implements OptimizationService {

    private final @NonNull OptimizationDAO optimizationDAO;
    private final @NonNull DatasetService datasetService;
    private final @NonNull ProjectService projectService;
    private final @NonNull IdGenerator idGenerator;
    private final @NonNull NameGenerator nameGenerator;
    private final @NonNull EventBus eventBus;
    private final @NonNull PreSignerService preSignerService;
    private final @NonNull QueueProducer queueProducer;
    private final @NonNull WorkspaceNameService workspaceNameService;
    private final @NonNull OpikConfiguration config;
    private final @NonNull OptimizationLogSyncService logSyncService;
    private final @NonNull RedissonReactiveClient redisClient;
    private final @NonNull AnalyticsService analyticsService;
    private final @NonNull LockService lockService;
    private final @NonNull OptimizationJobCredentialEncryptor jobCredentialEncryptor;

    // Redis key pattern for cancellation signals (Python worker checks this)
    private static final String CANCEL_KEY_PATTERN = "opik:cancel:%s";
    // Statuses that can be cancelled
    private static final Set<OptimizationStatus> CANCELLABLE_STATUSES = EnumSet.of(
            OptimizationStatus.INITIALIZED,
            OptimizationStatus.RUNNING);
    // ErrorInfo for a failure the platform observed instead of the worker reporting it. There is no
    // stack to attach, and ErrorInfo#traceback is @NotBlank, so it says that explicitly.
    private static final String SYSTEM_ERROR_TYPE = "SystemDetectedFailure";
    private static final String SYSTEM_ERROR_TRACEBACK = "[System] No traceback: this failure was detected by "
            + "the platform, not reported by the optimizer worker.";

    @Override
    @WithSpan
    public Mono<Optimization> getById(@NonNull UUID id) {
        log.info("Getting optimization by id '{}'", id);
        return optimizationDAO.getById(id)
                .flatMap(optimization -> Mono.deferContextual(ctx -> {
                    String workspaceId = ctx.get(RequestContext.WORKSPACE_ID);
                    var enriched = enrichOptimizations(List.of(optimization), workspaceId).getFirst();
                    return Mono.just(enriched);
                }))
                .switchIfEmpty(Mono.defer(
                        () -> Mono.error(new NotFoundException("Not found optimization with id '%s'".formatted(id)))));
    }

    @Override
    @WithSpan
    public Mono<Optimization.OptimizationPage> find(int page, int size,
            @NonNull OptimizationSearchCriteria searchCriteria) {
        return Mono.deferContextual(ctx -> {
            String workspaceId = ctx.get(RequestContext.WORKSPACE_ID);

            var resolvedCriteria = resolveDatasetNameFilter(searchCriteria, workspaceId);

            if (resolvedCriteria == null) {
                return Mono.just(Optimization.OptimizationPage.empty(page, List.of()));
            }

            return optimizationDAO.find(page, size, resolvedCriteria)
                    .flatMap(optimizationPage -> {
                        var enrichedOptimizations = enrichOptimizations(optimizationPage.content(), workspaceId);
                        return Mono.just(optimizationPage.toBuilder()
                                .content(enrichedOptimizations).build());
                    });
        });
    }

    @Override
    @WithSpan
    public Mono<Long> count(@NonNull OptimizationSearchCriteria searchCriteria) {
        return Mono.deferContextual(ctx -> {
            var resolvedCriteria = resolveDatasetNameFilter(searchCriteria, ctx.get(RequestContext.WORKSPACE_ID));

            return resolvedCriteria == null ? Mono.just(0L) : optimizationDAO.count(resolvedCriteria);
        });
    }

    private Mono<Optional<UUID>> resolveProjectId(Optimization optimization) {
        return projectService.resolveProjectIdOrCreate(optimization.projectId(), optimization.projectName());
    }

    /**
     * @return resolved criteria, or {@code null} if dataset name filter matched no datasets (caller should return empty results)
     */
    private OptimizationSearchCriteria resolveDatasetNameFilter(
            OptimizationSearchCriteria searchCriteria, String workspaceId) {
        if (StringUtils.isBlank(searchCriteria.datasetName())) {
            return searchCriteria;
        }

        var datasetIds = datasetService.findIdsByPartialName(workspaceId, searchCriteria.datasetName());

        if (datasetIds.isEmpty()) {
            return null;
        }

        return searchCriteria.toBuilder()
                .datasetIds(datasetIds)
                .build();
    }

    @Override
    @WithSpan
    public Mono<UUID> upsert(@NonNull Optimization optimization) {
        UUID id = optimization.id() == null ? idGenerator.generateId() : optimization.id();
        IdGenerator.validateVersion(id, "Optimization");

        // Detect if this is a Studio optimization (has studioConfig in the request)
        boolean isStudioOptimization = optimization.studioConfig() != null;

        return resolveProjectId(optimization)
                // A bad project_id supplied on create is a client mistake, not a missing resource on this
                // endpoint — map the shared ProjectService NotFoundException (404) to a 400 here only, so
                // we don't change ProjectService.validateProjectIdExists (used elsewhere) (OPIK-7029, C5).
                .onErrorMap(NotFoundException.class,
                        e -> new BadRequestException(e.getMessage(), e))
                .flatMap(resolvedProjectId -> datasetService.getOrCreateDataset(optimization.datasetName(),
                        resolvedProjectId.orElse(null))
                        .map(datasetId -> new AbstractMap.SimpleEntry<>(resolvedProjectId.orElse(null), datasetId)))
                .flatMap(projectAndDataset -> Mono.deferContextual(ctx -> {
                    UUID resolvedProjectId = projectAndDataset.getKey();
                    UUID datasetId = projectAndDataset.getValue();
                    String workspaceId = ctx.get(RequestContext.WORKSPACE_ID);
                    String userName = ctx.get(RequestContext.USER_NAME);

                    // Check if optimization already exists to preserve certain fields. Only columns of
                    // the row are used, so this reads the row alone, like applyUpdate. This path needs
                    // that independence from related data most: an empty result here is not a skipped
                    // update but a run treated as brand new — forced INITIALIZED, a regenerated name, and
                    // no preservation of studioConfig, errorInfo or createdAt, which would resurrect a
                    // live run as a fresh one and reset the reaper's hard ceiling along with it.
                    return optimizationDAO.getRowById(id)
                            .map(Optional::of)
                            .defaultIfEmpty(Optional.empty())
                            .flatMap(existingOpt -> {
                                var builder = optimization.toBuilder()
                                        .id(id)
                                        .datasetId(datasetId)
                                        .projectId(resolvedProjectId);

                                // Preserve existing fields when updating (SDK doesn't know about studioConfig)
                                if (existingOpt.isPresent()) {
                                    var existing = existingOpt.get();
                                    log.info("Optimization '{}' already exists, preserving studioConfig", id);

                                    // Preserve studioConfig if not provided in update
                                    if (optimization.studioConfig() == null
                                            && existing.studioConfig() != null) {
                                        builder.studioConfig(existing.studioConfig());
                                    }

                                    // A re-upsert that moves a finished run back to a non-terminal status is
                                    // a RESTART of that id, not another write to the same attempt: the
                                    // preservations below are scoped to exclude it. Carrying createdAt over
                                    // would give the new attempt the first attempt's clock, so a run whose
                                    // original start is older than runningHardTimeout is born past the
                                    // ceiling — isPastHardCap short-circuits the veto and the reaper ERRORs
                                    // it on the next tick, seconds after it started. Carrying errorInfo over
                                    // would likewise pin the previous attempt's failure on it forever, since
                                    // nothing ever clears that field.
                                    boolean isRestart = existing.status() != null
                                            && existing.status().isTerminal()
                                            && optimization.status() != null
                                            && !optimization.status().isTerminal();

                                    // Clearing the reason is scoped more tightly than the restart itself,
                                    // to stay consistent with the supersede rule on the update path: only
                                    // a failure the PLATFORM guessed is discarded. A user CANCELLED or a
                                    // worker-reported ERROR is a real outcome, and re-upserting over it
                                    // must still preserve it — that is the pre-existing contract this
                                    // path was built for (SDK re-upserts carry a null errorInfo).
                                    boolean discardsGuessedFailure = isRestart && isSystemDetectedFailure(existing);

                                    // Preserve the persisted failure reason if not provided in update
                                    // (upsert does a full-row replace; the SDK re-upserts with a null
                                    // errorInfo and would otherwise clobber a previously recorded failure).
                                    // errorInfo is normally set through the PATCH/update path.
                                    if (!discardsGuessedFailure && optimization.errorInfo() == null
                                            && existing.errorInfo() != null) {
                                        builder.errorInfo(existing.errorInfo());
                                    }

                                    // Preserve the original creation time: the upsert is a full-row
                                    // replace, so without this the column DEFAULT re-stamps created_at on
                                    // every re-upsert. Beyond the wrong timestamp on screen, the
                                    // stalled-run reaper's hard ceiling is measured from created_at, and a
                                    // drifting value would let non-status writes postpone it forever
                                    // (OPIK-7459). A restart is the one case that must NOT inherit it.
                                    if (!isRestart && existing.createdAt() != null) {
                                        builder.createdAt(existing.createdAt());
                                    }

                                    if (isRestart) {
                                        // Force a server-stamped last_updated_at. Unlike createdAt, that
                                        // column IS in View.Write, so a client can send a stale value —
                                        // and the UPSERT binds whatever arrives. A restart carrying a
                                        // timestamp older than the terminal version it replaces loses
                                        // ReplacingMergeTree dedup outright: argMax keeps returning the
                                        // old terminal row, so the run reads as still finished and the
                                        // reaper never sees the new attempt.
                                        builder.lastUpdatedAt(null);
                                        log.info(
                                                "Optimization '{}' restarted from terminal status '{}': resetting createdAt and lastUpdatedAt, discardingGuessedFailure '{}'",
                                                id, existing.status(), discardsGuessedFailure);
                                    }

                                    // Preserve original name only if incoming name is blank
                                    // (SDK sends blank name, but explicit updates should be honored)
                                    if (StringUtils.isBlank(optimization.name())) {
                                        builder.name(existing.name());
                                    } else {
                                        builder.name(optimization.name());
                                    }

                                    // Don't re-enqueue job for existing optimizations
                                } else {
                                    // New optimization: generate name if not provided
                                    var name = StringUtils.getIfBlank(optimization.name(),
                                            nameGenerator::generateName);
                                    builder.name(name);
                                }

                                // Force INITIALIZED status for NEW Studio optimizations only
                                if (isStudioOptimization && existingOpt.isEmpty()) {
                                    builder.status(OptimizationStatus.INITIALIZED);
                                    log.info(
                                            "Force INITIALIZED (was '{}') status for NEW Studio optimization id '{}'",
                                            optimization.status(), id);
                                }

                                var newOptimization = builder.build();
                                boolean shouldEnqueueJob = isStudioOptimization && existingOpt.isEmpty();

                                return optimizationDAO.upsert(newOptimization)
                                        .thenReturn(newOptimization.id())
                                        .doOnSuccess(__ -> {
                                            postOptimizationCreatedEvent(newOptimization, workspaceId,
                                                    userName);
                                            if (existingOpt.isEmpty()) {
                                                Schedulers.boundedElastic().schedule(
                                                        () -> analyticsService.trackEvent(
                                                                "opik_optimization_created",
                                                                Map.of(
                                                                        "optimization_id",
                                                                        newOptimization.id().toString(),
                                                                        "dataset_name",
                                                                        String.valueOf(
                                                                                newOptimization.datasetName()),
                                                                        "objective_name",
                                                                        String.valueOf(
                                                                                newOptimization.objectiveName()),
                                                                        "project_id",
                                                                        String.valueOf(
                                                                                newOptimization.projectId()),
                                                                        "workspace_id", workspaceId),
                                                                userName));
                                            }

                                            // Only enqueue job for NEW Studio optimizations
                                            if (shouldEnqueueJob) {
                                                String workspaceName = ctx.getOrDefault(
                                                        RequestContext.WORKSPACE_NAME,
                                                        null);
                                                if (StringUtils.isBlank(workspaceName)) {
                                                    try {
                                                        workspaceName = workspaceNameService.getWorkspaceName(
                                                                workspaceId,
                                                                config.getAuthentication().getReactService()
                                                                        .url());
                                                    } catch (Exception e) {
                                                        log.warn(
                                                                "Failed to get workspace name for workspaceId '{}', using workspaceId as name: {}",
                                                                workspaceId, e.getMessage());
                                                        workspaceName = workspaceId;
                                                    }
                                                }

                                                String opikApiKey = newOptimization.studioConfig() != null
                                                        ? newOptimization.studioConfig().opikApiKey()
                                                        : null;

                                                enqueueStudioOptimizationJob(newOptimization, workspaceId,
                                                        workspaceName, opikApiKey);
                                            }
                                        });
                            });
                }))
                .subscribeOn(Schedulers.boundedElastic())
                // If a conflict occurs, we just return the id of the existing experiment.
                // If any other error occurs, we throw it. The event is not posted for both cases.
                .onErrorResume(throwable -> handleCreateError(throwable, id));
    }

    @Override
    @WithSpan
    public Mono<Void> delete(@NonNull Set<UUID> ids) {
        Preconditions.checkArgument(CollectionUtils.isNotEmpty(ids), "Argument 'ids' must not be empty");

        return optimizationDAO.getOptimizationDatasetIds(ids)
                .flatMap(optimizationDatasetIds -> Mono.deferContextual(ctx -> optimizationDAO.delete(ids)
                        .doOnSuccess(unused -> eventBus.post(new OptimizationsDeleted(
                                optimizationDatasetIds.stream()
                                        .map(DatasetEventInfoHolder::datasetId)
                                        .collect(Collectors.toSet()),
                                ctx.get(RequestContext.WORKSPACE_ID),
                                ctx.get(RequestContext.USER_NAME))))))
                .then();
    }

    @Override
    @WithSpan
    public Flux<DatasetLastOptimizationCreated> getMostRecentCreatedOptimizationFromDatasets(Set<UUID> datasetIds) {
        Preconditions.checkArgument(CollectionUtils.isNotEmpty(datasetIds), "Argument 'datasetIds' must not be empty");

        return optimizationDAO.getMostRecentCreatedExperimentFromDatasets(datasetIds);
    }

    @Override
    public Mono<Long> update(@NonNull UUID id, @NonNull OptimizationUpdate update) {
        if (update.name() == null && update.status() == null && update.errorInfo() == null
                && update.metadata() == null) {
            return Mono.empty();
        }

        // Serialize every per-id state change under the lock. The DAO's UPDATE_BY_ID is an INSERT...SELECT
        // that copies each non-updated column forward from the base version it reads, so two concurrent
        // partial writes (a rename racing a status write, or the worker racing the reaper) would drop one
        // side — and a dropped terminal status strands a finished run non-terminal. The lock is lightweight
        // and guards every write against that lost update. A Redis outage failing the write is acceptable:
        // the stalled-run reaper is the backstop for a run left non-terminal, so protecting against data loss
        // is preferred over a lock-free fallback here. NOTE: prod ClickHouse has no
        // read-your-own-writes (async insert, 2 replicas), so studio metadata must still stay effectively
        // single-writer — the lock hardens the in-process race, not the cross-replica one.
        var lock = new LockService.Lock(id, "optimization-update");
        return lockService.executeWithLock(lock, Mono.defer(() -> applyUpdate(id, update)))
                .flatMap(applied -> (applied.isCompletion(update)
                        ? trackCompletion(applied.previous(), update.status())
                        : Mono.empty())
                        .then(Mono.justOrEmpty(applied.updatedRows())));
    }

    private Mono<AppliedUpdate> applyUpdate(@NonNull UUID id, @NonNull OptimizationUpdate update) {
        // Every decision below uses columns of the row only, so it reads the row alone. A status write
        // must land whatever state the run's related data is in (a worker killed mid-trial leaves a
        // trial item pointing at a still-unfinished trace), or neither the worker's terminal report nor
        // the stalled-run reaper could move such a run off RUNNING.
        return optimizationDAO.getRowById(id)
                .switchIfEmpty(Mono.error(failWithNotFound("Optimization", id)))
                .flatMap(optimization -> Mono.deferContextual(ctx -> {
                    String workspaceId = ctx.get(RequestContext.WORKSPACE_ID);

                    // Validate cancellation request for Studio optimizations. What counts as cancellable —
                    // including a run parked on a platform-detected failure, for the same reason a worker
                    // report supersedes that ERROR below — lives in isCancellable, which the Redis signal
                    // below shares: rejecting the request and signalling the worker have to agree.
                    boolean isStudioCancellation = update.status() == OptimizationStatus.CANCELLED
                            && optimization.studioConfig() != null;

                    if (isStudioCancellation && !isCancellable(optimization)) {
                        return Mono.error(new ClientErrorException(
                                "Cannot cancel optimization with status '%s'. Only optimizations with status %s can be cancelled."
                                        .formatted(optimization.status(), CANCELLABLE_STATUSES),
                                Response.Status.CONFLICT));
                    }

                    // A reaper-written ERROR is a GUESS — "no worker has reported for a while" — and the
                    // worker is the authority on its own run. If it reports afterwards the guess was
                    // wrong, so the run recovers instead of being frozen on a failure that never
                    // happened. This is what makes a wrongful reap self-healing, and it matters most for
                    // a run that sat queued behind OPTSTUDIO_MAX_CONCURRENT_JOBS longer than
                    // initializedTimeout: previously the reaper ERRORed it, every later worker write was
                    // dropped by the guard below, and the subprocess ran to completion spending the full
                    // LLM budget on a run permanently displayed as failed (review: thiagohora).
                    //
                    // Deliberately narrow. Only ERROR, and only an ERROR this service wrote itself
                    // (SYSTEM_ERROR_TYPE) — a worker-reported failure and a user CANCELLED are real
                    // outcomes and still win. A genuinely dead run reports nothing, so nothing supersedes
                    // it, and the hard ceiling still bounds a zombie that reports without ever finishing.
                    // CANCELLED is admitted along with the non-terminal statuses: it is the user acting on
                    // the same doubt, and the cancellation signal above needs the write to land.
                    boolean supersedesSystemFailure = isSystemDetectedFailure(optimization)
                            && update.status() != null
                            && update.status() != OptimizationStatus.ERROR;

                    // Never let a late status write overwrite an already-terminal Studio run with a
                    // different terminal status — e.g. the worker's delayed ERROR after a user CANCELLED,
                    // or the reaper racing a COMPLETED that landed just after its stale read (OPIK-7159).
                    // Same-status writes and name-only updates still pass through; explicit cancellation
                    // keeps its 409 above.
                    boolean isTerminalOverwrite = optimization.studioConfig() != null
                            && update.status() != null
                            && optimization.status().isTerminal()
                            && update.status() != optimization.status()
                            && !supersedesSystemFailure;
                    if (isTerminalOverwrite) {
                        log.info(
                                "Skipping status update for optimization '{}': already terminal '{}', ignoring requested '{}'",
                                id, optimization.status(), update.status());
                        return Mono.just(AppliedUpdate.builder().previous(optimization).updatedRows(0L).build());
                    }

                    // Merge any incoming metadata onto the existing metadata BEFORE handing it to the DAO,
                    // so the new ReplacingMergeTree row carries the full object (provided keys overwrite,
                    // existing keys like optimizer/model are preserved). When update.metadata() is null the
                    // effective update stays null and the DAO carries the existing column forward untouched
                    // — this keeps Wave-0 status-only updates from wiping metadata (OPIK-7159 regression risk).
                    OptimizationUpdate effectiveUpdate = update.metadata() == null
                            ? update
                            : update.toBuilder()
                                    .metadata(JsonUtils.merge(optimization.metadata(), update.metadata()))
                                    .build();

                    // Superseding also clears the recorded reason: it described a failure that did not
                    // happen, and nothing else ever clears that column, so it would otherwise ride along
                    // into the run's eventual COMPLETED version.
                    return signalCancellationIfNeeded(id, optimization, update)
                            .then(optimizationDAO.update(id, effectiveUpdate,
                                    supersedesSystemFailure && update.errorInfo() == null))
                            .doOnSuccess(__ -> {
                                // Sync logs when optimization reaches terminal status
                                // Safe to call multiple times - just syncs and reduces TTL
                                if (update.status() != null && update.status().isTerminal()) {
                                    finalizeLogsAsync(workspaceId, id);
                                }
                            })
                            .map(updatedRows -> AppliedUpdate.builder()
                                    .previous(optimization)
                                    .updatedRows(updatedRows)
                                    .build())
                            .defaultIfEmpty(AppliedUpdate.builder().previous(optimization).build());
                }));
    }

    /**
     * The row an update was applied to, as it was before the write. {@code updatedRows} is null when ClickHouse
     * reports no count for the write.
     */
    @Builder(toBuilder = true)
    private record AppliedUpdate(@NonNull Optimization previous, @Nullable Long updatedRows) {

        /** Only the transition into a terminal status counts, not a repeated one. */
        private boolean isCompletion(OptimizationUpdate update) {
            return update.status() != null && update.status().isTerminal() && !previous.status().isTerminal();
        }
    }

    /**
     * Sends the completion event with the run's aggregates, which only the full read over its experiments, traces
     * and scores gives. That read can be slow, so callers run it after the status write and outside the lock. If it
     * fails or finds nothing, the event carries the row's null aggregates. A stop during the read loses the event.
     */
    private Mono<Void> trackCompletion(Optimization row, OptimizationStatus status) {
        return Mono.deferContextual(ctx -> {
            String workspaceId = ctx.get(RequestContext.WORKSPACE_ID);
            // Internal paths (markOptimizationFailedToStart, the stalled-run reaper) seed USER_NAME
            // with SYSTEM_USER; getOrDefault keeps the analytics identity resolution tolerant.
            String userName = ctx.getOrDefault(RequestContext.USER_NAME, null);
            return optimizationDAO.getById(row.id())
                    .onErrorResume(error -> {
                        log.warn("Failed to read the aggregates for the completion event of optimization '{}'",
                                row.id(), error);
                        return Mono.empty();
                    })
                    .defaultIfEmpty(row)
                    .doOnNext(run -> Schedulers.boundedElastic().schedule(() -> analyticsService.trackEvent(
                            "opik_optimization_completed",
                            Map.of(
                                    "optimization_id", run.id().toString(),
                                    "status", status.getValue(),
                                    "workspace_id", workspaceId,
                                    "num_trials", String.valueOf(run.numTrials()),
                                    "baseline_objective_score", String.valueOf(run.baselineObjectiveScore()),
                                    "best_objective_score", String.valueOf(run.bestObjectiveScore())),
                            userName)))
                    .then();
        });
    }

    /**
     * Signals cancellation to Redis if this is a valid cancellation request for a Studio optimization.
     * The Python worker polls this Redis key to detect cancellation requests.
     *
     * @param id The optimization ID
     * @param optimization The current optimization state
     * @param update The requested update
     * @return Mono that completes when the signal is set, or empty if no signal is needed
     */
    private Mono<Void> signalCancellationIfNeeded(UUID id, Optimization optimization, OptimizationUpdate update) {
        boolean isStudioCancellation = update.status() == OptimizationStatus.CANCELLED
                && optimization.studioConfig() != null;

        if (!isStudioCancellation || !isCancellable(optimization)) {
            return Mono.empty();
        }

        log.info("Signalling cancellation for Studio optimization '{}' (current status: '{}')",
                id, optimization.status());

        String cancelKey = String.format(CANCEL_KEY_PATTERN, id);
        long ttlSeconds = config.getOptimizationLogs().getCancellationKeyTtlSeconds();

        return redisClient.getBucket(cancelKey)
                .set("1", ttlSeconds, TimeUnit.SECONDS)
                .doOnSuccess(__ -> log.debug("Set cancellation signal in Redis for optimization '{}'", id))
                // Best-effort: a Redis blip must not 500 the cancel request nor block the CANCELLED status
                // write. The worker also polls the DB status, so the missed signal is not the only stop
                // path; swallowing it (like OptimizationLogSyncService.appendSystemLogLine) keeps cancel
                // idempotent and lets the .then(update) still persist CANCELLED (OPIK-7029, U1).
                .onErrorResume(error -> {
                    log.warn("Failed to set cancellation signal in Redis for optimization '{}'; "
                            + "persisting CANCELLED status anyway", id, error);
                    return Mono.empty();
                })
                .then();
    }

    private void finalizeLogsAsync(String workspaceId, UUID optimizationId) {
        logSyncService.finalizeLogsOnCompletion(workspaceId, optimizationId)
                .doOnError(error -> log.error("Failed to finalize logs for optimization '{}'",
                        optimizationId, error))
                .subscribe();
    }

    @Override
    public Mono<Long> updateDatasetDeleted(@NonNull Set<UUID> datasetIds) {
        if (datasetIds.isEmpty()) {
            return Mono.empty();
        }

        return optimizationDAO.updateDatasetDeleted(datasetIds);
    }

    private Mono<UUID> handleCreateError(Throwable throwable, UUID id) {
        if (throwable instanceof ClickHouseException
                && throwable.getMessage().contains("TOO_LARGE_STRING_SIZE")
                && throwable.getMessage().contains("_CAST(id, FixedString(36))")) {
            log.warn("Already exists optimization with id '{}'", id);
            return Mono.just(id);
        }
        log.error("Unexpected exception creating optimization with id '{}'", id);
        return Mono.error(throwable);
    }

    private void postOptimizationCreatedEvent(Optimization newOptimization, String workspaceId, String userName) {
        log.info("Posting optimization created event for optimization id '{}', datasetId '{}', workspaceId '{}'",
                newOptimization.id(), newOptimization.datasetId(), workspaceId);
        eventBus.post(new OptimizationCreated(
                newOptimization.id(),
                newOptimization.datasetId(),
                Instant.now(),
                workspaceId,
                userName));
        log.info("Posted optimization created event for optimization id '{}', datasetId '{}', workspaceId '{}'",
                newOptimization.id(), newOptimization.datasetId(), workspaceId);
    }

    private void enqueueStudioOptimizationJob(Optimization optimization, String workspaceId, String workspaceName,
            String opikApiKey) {
        if (workspaceName == null) {
            log.error(
                    "Cannot enqueue Studio optimization job for id: '{}' - workspaceName is null, marking as ERROR",
                    optimization.id());
            markOptimizationFailedToStart(optimization.id(), workspaceId);
            return;
        }

        String opikApiKeyEnc = null;
        if (StringUtils.isNotBlank(opikApiKey)) {
            if (!jobCredentialEncryptor.isConfigured()) {
                log.error(
                        "Cannot enqueue Studio optimization job, optimizerJobCredential.key is not configured, marking as ERROR for id: '{}'",
                        optimization.id());
                markOptimizationFailedToStart(optimization.id(), workspaceId);
                return;
            }
            try {
                opikApiKeyEnc = jobCredentialEncryptor.encrypt(opikApiKey, optimization.id(), workspaceId);
            } catch (RuntimeException exception) {
                log.error("Failed to encrypt the Studio optimization job credential, marking as ERROR for id: '{}'",
                        optimization.id(), exception);
                markOptimizationFailedToStart(optimization.id(), workspaceId);
                return;
            }
        }

        log.info("Enqueuing Optimization Studio job for id: '{}', workspace: '{}' (name: '{}')",
                optimization.id(), workspaceId, workspaceName);

        String projectName = resolveProjectNameForJob(optimization, workspaceId);

        // Build job message (use workspace name for SDK, workspace ID for log storage)
        var jobMessage = OptimizationStudioJobMessage.builder()
                .optimizationId(optimization.id())
                .workspaceId(workspaceId)
                .workspaceName(workspaceName)
                .config(optimization.studioConfig().toBuilder().opikApiKey(null).build())
                .opikApiKeyEnc(opikApiKeyEnc)
                .projectName(projectName)
                .build();

        var queue = resolveQueue(optimization);
        queueProducer.enqueue(queue, jobMessage)
                .doOnSuccess(
                        jobId -> log.info("Studio optimization job enqueued successfully for id: '{}', jobId: '{}'",
                                optimization.id(), jobId))
                .doOnError(error -> {
                    log.error("Failed to enqueue Studio optimization job for id: '{}', marking as ERROR",
                            optimization.id(), error);
                    markOptimizationFailedToStart(optimization.id(), workspaceId);
                })
                .subscribe();
    }

    private Queue resolveQueue(Optimization optimization) {
        return Queue.OPTIMIZER_CLOUD;
    }

    private String resolveProjectNameForJob(Optimization optimization, String workspaceId) {
        if (optimization.projectId() == null) {
            return null;
        }
        try {
            return projectService.get(optimization.projectId(), workspaceId).name();
        } catch (NotFoundException exception) {
            // Project may have been deleted between optimization create and job enqueue.
            // Degrade gracefully: the studio runner will fall back to the SDK default
            // project. Anything else is unexpected and is allowed to propagate.
            log.warn("Project '{}' not found while resolving project name for optimization '{}'",
                    optimization.projectId(), optimization.id(), exception);
            return null;
        }
    }

    /**
     * The job could not be queued (Redis unreachable, the workspace name never resolved, or the job credential
     * could not be encrypted), so the worker will never run and the run would otherwise sit INITIALIZED until the
     * reaper collects it.
     * Mark it ERROR now with a human-readable reason — modeled on {@link #markStalledOptimizationAsError}:
     * record the reason in the run's logs first (so the UI surfaces it even though the worker produced
     * no logs), then reuse the standard {@link #update} path. Enqueue failure is not user-initiated, so
     * ERROR (not CANCELLED) is the honest status (OPIK-7029, Q1).
     */
    private void markOptimizationFailedToStart(UUID optimizationId, String workspaceId) {
        String reason = "[System] Optimization failed to start: the run could not be queued.";

        appendSystemReasonAndMarkError(workspaceId, optimizationId, reason)
                .contextWrite(headlessSystemContext(workspaceId))
                .subscribeOn(Schedulers.boundedElastic())
                .subscribe(
                        unused -> log.info("Marked optimization '{}' in workspace '{}' as ERROR (failed to start)",
                                optimizationId, workspaceId),
                        error -> log.error("Failed to mark optimization '{}' in workspace '{}' as ERROR",
                                optimizationId, workspaceId, error));
    }

    /**
     * Shared "record a system reason, then flip to ERROR" workflow used by both the enqueue-failure path
     * ({@link #markOptimizationFailedToStart}) and the stalled-run reaper ({@link #markStalledOptimizationAsError}):
     * append the {@code [System]} line to the run's logs first (so the UI can surface it even when the worker
     * produced no logs), then reuse the standard {@link #update} path (which finalizes logs + emits the
     * completion event). Callers apply {@link #headlessSystemContext} and their own subscribe/guard semantics.
     * <p>
     * The reason is recorded twice on purpose: the UI prefers {@code error_info.message} and only falls back to
     * scraping the studio log, so a run whose log cannot be fetched (S3 error, expired presigned URL) would
     * otherwise show a generic "ended with an error" and lose a reason the platform already knows exactly.
     */
    private Mono<Long> appendSystemReasonAndMarkError(String workspaceId, UUID optimizationId, String reason) {
        var errorUpdate = OptimizationUpdate.builder()
                .status(OptimizationStatus.ERROR)
                .errorInfo(ErrorInfo.builder()
                        .exceptionType(SYSTEM_ERROR_TYPE)
                        .message(reason)
                        .traceback(SYSTEM_ERROR_TRACEBACK)
                        .build())
                .build();
        return logSyncService.appendSystemLogLine(workspaceId, optimizationId, reason)
                .then(Mono.defer(() -> update(optimizationId, errorUpdate)));
    }

    /**
     * Headless reactive context both system-driven transitions need. Seed BOTH keys: getById/update resolve
     * through makeFluxContextAware / bindUserNameAndWorkspaceContextToStream, which call ctx.get(USER_NAME)
     * and throw NoSuchElementException if it is absent — so WORKSPACE_ID alone silently fails the whole
     * update (this is why enqueue-failure / stalled runs otherwise stayed non-terminal, OPIK-7159/7029).
     */
    private static Function<Context, Context> headlessSystemContext(String workspaceId) {
        return ctx -> ctx
                .put(RequestContext.WORKSPACE_ID, workspaceId)
                .put(RequestContext.USER_NAME, RequestContext.SYSTEM_USER);
    }

    private List<Optimization> enrichOptimizations(List<Optimization> optimizations, String workspaceId) {
        var ids = optimizations.stream().map(Optimization::datasetId).collect(Collectors.toUnmodifiableSet());
        var datasetMap = datasetService.findByIds(ids, workspaceId)
                .stream().collect(Collectors.toMap(Dataset::id, Function.identity()));

        return optimizations.stream()
                .map(optimization -> optimization.toBuilder()
                        .datasetName(Optional
                                .ofNullable(datasetMap.get(optimization.datasetId()))
                                .map(Dataset::name)
                                .orElse(null))
                        .build())
                .toList();
    }

    // ==================== Studio Methods ====================

    @Override
    public Mono<OptimizationStudioLog> generateStudioLogsResponse(@NonNull UUID optimizationId) {
        return Mono.deferContextual(ctx -> {
            String workspaceId = ctx.get(RequestContext.WORKSPACE_ID);
            log.debug("Generating logs response for Studio optimization: '{}' in workspace: '{}'", optimizationId,
                    workspaceId);

            // Build S3 key using the shared method from OptimizationLogSyncService
            String s3Key = OptimizationLogSyncService.formatS3Key(workspaceId, optimizationId);

            // TODO: Check if log file exists in S3 and get last modified
            // For now, return null for lastModified (file doesn't exist yet for new optimizations)
            Instant lastModified = null;

            // Generate presigned URL and calculate expiration
            String presignedUrl = preSignerService.presignDownloadUrl(s3Key);
            long expirationSeconds = preSignerService.getPresignedUrlExpirationSeconds();
            Instant expiresAt = Instant.now().plus(Duration.ofSeconds(expirationSeconds));

            return Mono.just(OptimizationStudioLog.builder()
                    .url(presignedUrl)
                    .lastModified(lastModified)
                    .expiresAt(expiresAt)
                    .build());
        });
    }

    @Override
    @WithSpan
    public Mono<Long> reconcileStalledStudioOptimizations(@NonNull Duration initializedTimeout,
            @NonNull Duration runningTimeout, @NonNull Duration runningHardTimeout, @NonNull Duration lookbackMargin,
            int batchSize, int candidateScanFactor) {
        // Truncate to whole seconds up front, because that is the resolution the SQL side has: the DAO
        // binds these as :..._seconds. Leaving the sub-second remainder on the Java copies would make the
        // query and the guards below disagree by up to a second — the query would select a run the guard
        // then vetoes, and buildStalledReason could quote a bound the query did not use. Truncating in one
        // place keeps every consumer on the same numbers (review: baz-reviewer).
        var initialized = initializedTimeout.truncatedTo(ChronoUnit.SECONDS);
        var running = runningTimeout.truncatedTo(ChronoUnit.SECONDS);
        var hardCap = runningHardTimeout.truncatedTo(ChronoUnit.SECONDS);
        var lookback = lookbackMargin.truncatedTo(ChronoUnit.SECONDS);

        return optimizationDAO
                .findStalledStudioOptimizations(initialized, running, hardCap, lookback, batchSize,
                        candidateScanFactor)
                // Sequential: stalled runs are rare and this keeps the reaper's DB/Redis footprint small.
                .concatMap(stalled -> markStalledOptimizationAsError(stalled, initialized, running, hardCap))
                .reduce(0L, Long::sum);
    }

    /**
     * Best-effort transition of a single stalled run to ERROR. Records the reason in the run's logs first
     * (so the UI can surface it even when the worker never produced any logs), then reuses the standard
     * {@link #update} path — which finalizes logs and emits the completion analytics event. Never fails
     * the overall pass: a single row's failure is logged and counted as 0.
     */
    private Mono<Long> markStalledOptimizationAsError(OptimizationDAO.StalledOptimization stalled,
            Duration initializedTimeout, Duration runningTimeout, Duration runningHardTimeout) {
        UUID id = stalled.id();
        String workspaceId = stalled.workspaceId();

        // Re-read under the workspace context and only flip if the run is still non-terminal AND still
        // dead by the same liveness the reaper query used: the fleet-wide query and this update are not
        // atomic, so a terminal status reported in between (status filter) or a trial/item written in
        // between (activity re-check, OPIK-7459) must veto the transition — otherwise a genuine
        // completion or a slow-but-alive trial straddling the window boundary gets overwritten with ERROR.
        // The re-read is a bare status snapshot, NOT getById: see OptimizationDAO#getStatusSnapshotById
        // for why the full FIND must not gate reaping.
        return optimizationDAO.getStatusSnapshotById(id)
                .filter(current -> CANCELLABLE_STATUSES.contains(current.status()))
                .filterWhen(current -> isStillDead(current, id, initializedTimeout, runningTimeout,
                        runningHardTimeout))
                .flatMap(current -> {
                    // Build the reason from the RE-READ current status, not the reaper's stale query
                    // status: a run that moved INITIALIZED -> RUNNING between the query and here must get
                    // the "no activity" message, not the "failed to start" one.
                    String reason = buildStalledReason(current, initializedTimeout, runningTimeout,
                            runningHardTimeout);
                    log.warn(
                            "Reconciling stalled studio optimization '{}' in workspace '{}' (status '{}') to ERROR: {}",
                            id, workspaceId, current.status(), reason);
                    // Count this row only if update() actually transitioned it. update() returns
                    // Mono.just(0L) when its own terminal-overwrite guard fires (the worker reported a
                    // terminal status in the sliver between the re-read above and update()'s own re-read),
                    // so a bare thenReturn(1L) would over-count that no-op. An empty
                    // completion means the row was written but ClickHouse reported no count -> still 1.
                    return appendSystemReasonAndMarkError(workspaceId, id, reason)
                            .map(rowsUpdated -> rowsUpdated > 0 ? 1L : 0L)
                            .defaultIfEmpty(1L);
                })
                .switchIfEmpty(Mono.fromSupplier(() -> {
                    log.info(
                            "Skipping stalled reconciliation for optimization '{}' in workspace '{}': no longer stalled",
                            id, workspaceId);
                    return 0L;
                }))
                .contextWrite(headlessSystemContext(workspaceId))
                .onErrorResume(error -> {
                    log.error("Failed to reconcile stalled studio optimization '{}' in workspace '{}'",
                            id, workspaceId, error);
                    return Mono.just(0L);
                });
    }

    /**
     * Re-check that a candidate is still dead by the reaper's own liveness definition. Runs past the hard
     * ceiling are reaped regardless of recent trial/item writes (that ceiling exists precisely for zombies
     * that keep producing rows), so the activity probe only runs — and only costs a query — for the rare
     * non-hard-capped candidate.
     *
     * <p>The probe covers {@code INITIALIZED} as well as {@code RUNNING}, and with the same
     * {@code runningTimeout} window the fleet query uses for both: a run writing trial experiments is alive
     * whichever status its row got stuck on, and this guard must stay identical to the query's veto or a run
     * the query spared could still be reaped here (or vice versa). A run that genuinely never started has no
     * trials, so the probe finds nothing and it is still reaped on {@code initializedTimeout}.
     *
     * <p>Liveness is the newest of three signals, and all three are checked here — the row's own
     * {@code last_updated_at} included. Checking only the trial/item probe left the guard strictly weaker
     * than the fleet query it is supposed to mirror: the batch drains sequentially (up to {@code batchSize}
     * runs, each a snapshot read + activity probe + log append + update), so seconds to minutes pass between
     * the scan and a given row's update. A run selected as a stale {@code INITIALIZED} candidate whose
     * worker calls {@code mark_running} in that gap comes back {@code RUNNING} with a fresh row timestamp
     * and no trials yet — the fleet query would not select it under the {@code RUNNING} branch, so neither
     * may this guard. The threshold therefore follows the RE-READ status, exactly like
     * the query's {@code HAVING} branches.
     */
    private Mono<Boolean> isStillDead(OptimizationDAO.OptimizationStatusSnapshot current, UUID id,
            Duration initializedTimeout, Duration runningTimeout, Duration runningHardTimeout) {
        if (isPastHardCap(current, runningHardTimeout)) {
            return Mono.just(true);
        }
        Duration rowTimeout = current.status() == OptimizationStatus.INITIALIZED
                ? initializedTimeout
                : runningTimeout;
        if (current.lastUpdatedAt().isAfter(Instant.now().minus(rowTimeout))) {
            return Mono.just(false);
        }
        return optimizationDAO.hasRecentStudioActivity(id, runningTimeout).map(active -> !active);
    }

    /**
     * May a cancellation be accepted for this run? The two sides of cancelling — rejecting the request with a
     * 409 and signalling the worker over Redis — MUST ask this one predicate, never
     * {@link #CANCELLABLE_STATUSES} directly. They diverged once: admitting a system-detected failure only on
     * the 409 side let the status flip to {@code CANCELLED} while {@code opik:cancel:<id>} was never written,
     * and that key is the worker's only cancellation channel (it polls it via MGET, with no DB-status
     * fallback). The run then read as cancelled in the UI while its subprocess ran on and spent the full LLM
     * budget — the exact outcome admitting the status was meant to prevent (review: thiagohora).
     *
     * <p>Beyond the non-terminal statuses this admits a run parked on a reaper-written ERROR: that ERROR is a
     * guess, its worker may still be running, and refusing to cancel would deny the user the one action that
     * stops the work. A worker-reported failure is a real outcome and stays uncancellable.
     */
    private static boolean isCancellable(Optimization optimization) {
        return CANCELLABLE_STATUSES.contains(optimization.status()) || isSystemDetectedFailure(optimization);
    }

    /**
     * Was this run's ERROR written by the platform observing a stall, rather than reported by the worker?
     * Keyed on the {@code exceptionType} this service stamps, which is the only marker distinguishing the
     * two — both land in the same column through the same update path.
     */
    private static boolean isSystemDetectedFailure(Optimization optimization) {
        return optimization.studioConfig() != null
                && optimization.status() == OptimizationStatus.ERROR
                && optimization.errorInfo() != null
                && SYSTEM_ERROR_TYPE.equals(optimization.errorInfo().exceptionType());
    }

    /**
     * The ceiling runs from the run's creation, not from {@code last_updated_at}: any write to the row
     * refreshes the latter (a metadata PATCH, an SDK re-upsert), which would let a run postpone the
     * backstop forever — exactly the eternal spinner this job exists to end. {@code created_at} is now
     * preserved across re-upserts (see the upsert path in this class), so an ordinary client write cannot
     * move it (review: baz-reviewer, OPIK-7459).
     *
     * <p>Restarting a finished run under the same id is the one case that DOES reset it, deliberately: that
     * is a new attempt, and inheriting the old clock would make it born past the ceiling. The upsert path
     * scopes its {@code createdAt} preservation to exclude that transition.
     *
     * <p>{@code startedAt} is only comparable across the fleet query and this re-read because both derive
     * it over the same lookback window — see {@link OptimizationDAO#getStatusSnapshotById}.
     */
    private static boolean isPastHardCap(OptimizationDAO.OptimizationStatusSnapshot current,
            Duration runningHardTimeout) {
        return current.startedAt().isBefore(Instant.now().minus(runningHardTimeout));
    }

    /**
     * The hard-ceiling case is checked before the status split, because that ceiling now applies to
     * {@code INITIALIZED} runs too — a run stuck on INITIALIZED while a zombie worker keeps writing rows is
     * reaped by the ceiling, and "failed to start" would be the wrong thing to tell the user about it.
     * Every duration is rendered with {@link DurationFormatUtils} rather than a fixed unit, so sub-hour and
     * multi-hour configurations both read correctly (a raw {@code toMinutes()} rendered the 24h maximum
     * {@code initializedTimeout} allows as "1440 minutes").
     */
    private String buildStalledReason(OptimizationDAO.OptimizationStatusSnapshot current,
            Duration initializedTimeout, Duration runningTimeout, Duration runningHardTimeout) {
        if (isPastHardCap(current, runningHardTimeout)) {
            return ("[System] Optimization failed: the run exceeded the maximum running time of %s without "
                    + "completing and was marked as failed. The optimizer worker may be stuck.")
                    .formatted(DurationFormatUtils.formatDurationWords(runningHardTimeout.toMillis(), true, true));
        }
        if (current.status() == OptimizationStatus.RUNNING) {
            return ("[System] Optimization failed: the run made no progress (no status change, new trial, or "
                    + "evaluated item) for over %s and was marked as failed. The optimizer worker may have crashed "
                    + "or been terminated.")
                    .formatted(DurationFormatUtils.formatDurationWords(runningTimeout.toMillis(), true, true));
        }
        return ("[System] Optimization failed to start: the optimizer worker did not begin processing within %s "
                + "and may be unavailable. The run was marked as failed.")
                .formatted(DurationFormatUtils.formatDurationWords(initializedTimeout.toMillis(), true, true));
    }
}
