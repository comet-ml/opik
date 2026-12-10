package com.comet.opik.domain;

import com.comet.opik.api.BiInformationResponse;
import com.comet.opik.api.Dataset;
import com.comet.opik.api.DatasetIdentifier;
import com.comet.opik.api.DatasetLastExperimentCreated;
import com.comet.opik.api.DatasetLastOptimizationCreated;
import com.comet.opik.api.DatasetStatus;
import com.comet.opik.api.DatasetUpdate;
import com.comet.opik.api.DatasetVersion;
import com.comet.opik.api.ExperimentType;
import com.comet.opik.api.Visibility;
import com.comet.opik.api.error.ConflictException;
import com.comet.opik.api.error.EntityAlreadyExistsException;
import com.comet.opik.api.error.ErrorMessage;
import com.comet.opik.api.events.DatasetsDeleted;
import com.comet.opik.api.sorting.SortingFactoryDatasets;
import com.comet.opik.api.sorting.SortingField;
import com.comet.opik.domain.filter.FilterQueryBuilder;
import com.comet.opik.domain.filter.FilterStrategy;
import com.comet.opik.domain.sorting.SortingQueryBuilder;
import com.comet.opik.infrastructure.BatchOperationsConfig;
import com.comet.opik.infrastructure.FeatureFlags;
import com.comet.opik.infrastructure.auth.RequestContext;
import com.comet.opik.utils.AsyncUtils;
import com.comet.opik.utils.Offload;
import com.google.common.base.Preconditions;
import com.google.common.collect.Lists;
import com.google.common.eventbus.EventBus;
import com.google.inject.ImplementedBy;
import io.opentelemetry.instrumentation.annotations.WithSpan;
import jakarta.inject.Inject;
import jakarta.inject.Provider;
import jakarta.inject.Singleton;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.core.Response;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.collections4.CollectionUtils;
import org.apache.commons.lang3.StringUtils;
import org.jdbi.v3.core.Handle;
import org.jdbi.v3.core.statement.UnableToExecuteStatementException;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;
import ru.vyarus.dropwizard.guice.module.yaml.bind.Config;
import ru.vyarus.guicey.jdbi3.tx.TransactionTemplate;

import java.sql.SQLIntegrityConstraintViolationException;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;

import static com.comet.opik.api.Dataset.DatasetPage;
import static com.comet.opik.domain.ExperimentItemDAO.ExperimentSummary;
import static com.comet.opik.infrastructure.db.TransactionTemplateAsync.READ_ONLY;
import static com.comet.opik.infrastructure.db.TransactionTemplateAsync.WRITE;
import static java.util.stream.Collectors.toMap;
import static java.util.stream.Collectors.toSet;

@ImplementedBy(DatasetServiceImpl.class)
public interface DatasetService {

    Dataset save(Dataset dataset);

    Mono<UUID> getOrCreateDataset(String datasetName, UUID projectId);

    Optional<Dataset> getById(UUID id, String workspaceId);

    void update(UUID id, DatasetUpdate dataset);

    Dataset findById(UUID id);

    String findWorkspaceIdByDatasetId(UUID id);

    Dataset findById(UUID id, String workspaceId, Visibility visibility);

    void verifyVisibilityIfExists(UUID id, String workspaceId, Visibility visibility);

    List<Dataset> findByIds(Set<UUID> ids, String workspaceId);

    Dataset findByNameDetailed(DatasetIdentifier identifier, Visibility visibility);

    Mono<Dataset> resolveDatasetByNameAsync(DatasetIdentifier identifier);

    void delete(DatasetIdentifier identifier);

    void delete(UUID id);

    void delete(Set<UUID> ids);

    DatasetPage find(int page, int size, DatasetCriteria criteria, List<SortingField> sortingFields);

    Mono<Void> recordExperiments(Set<DatasetLastExperimentCreated> datasetsLastExperimentCreated);

    Mono<Void> recordOptimizations(Set<DatasetLastOptimizationCreated> datasetsLastOptimizationCreated);

    BiInformationResponse getDatasetBIInformation();

    Set<UUID> exists(Set<UUID> datasetIds, String workspaceId);

    List<UUID> findIdsByPartialName(String workspaceId, String name);

    long getDailyCreatedCount();

    void updateStatus(UUID id, String workspaceId, DatasetStatus status);

    Dataset resolveDatasetByName(DatasetIdentifier identifier);
}

@Singleton
@RequiredArgsConstructor(onConstructor_ = @Inject)
@Slf4j
class DatasetServiceImpl implements DatasetService {

    private final @NonNull IdGenerator idGenerator;
    private final @NonNull TransactionTemplate template;
    private final @NonNull Provider<RequestContext> requestContext;
    private final @NonNull ExperimentItemDAO experimentItemDAO;
    private final @NonNull DatasetItemDAO datasetItemDAO;
    private final @NonNull ExperimentDAO experimentDAO;
    private final @NonNull SortingQueryBuilder sortingQueryBuilder;
    private final @NonNull FilterQueryBuilder filterQueryBuilder;
    private final @NonNull SortingFactoryDatasets sortingFactory;
    private final @NonNull @Config BatchOperationsConfig batchOperationsConfig;
    private final @NonNull OptimizationDAO optimizationDAO;
    private final @NonNull EventBus eventBus;
    private final @NonNull FeatureFlags featureFlags;
    private final @NonNull ProjectService projectService;

    private static String formatDatasetAlreadyExistsMessage(String datasetName) {
        return "Dataset already exists with name '%s'".formatted(datasetName);
    }

    @Override
    public Dataset save(@NonNull Dataset dataset) {

        var builder = dataset.id() == null
                ? dataset.toBuilder().id(idGenerator.generateId())
                : dataset.toBuilder();

        String userName = requestContext.get().getUserName();
        String workspaceId = requestContext.get().getWorkspaceId();

        builder
                .createdBy(userName)
                .lastUpdatedBy(userName);

        if (dataset.projectId() == null) {
            var projectName = StringUtils.defaultIfBlank(dataset.projectName(), ProjectService.DEFAULT_PROJECT);
            builder.projectId(projectService.getOrCreate(workspaceId, projectName, userName).id());
        }

        var newDataset = builder.build();

        IdGenerator.validateVersion(newDataset.id(), "dataset");

        projectService.validateProjectIdExists(newDataset.projectId(), workspaceId);

        return template.inTransaction(WRITE, handle -> {
            var dao = handle.attach(DatasetDAO.class);

            try {
                dao.save(newDataset, workspaceId);
                return dao.findById(newDataset.id(), workspaceId).orElseThrow();
            } catch (UnableToExecuteStatementException e) {
                if (e.getCause() instanceof SQLIntegrityConstraintViolationException) {
                    String message = formatDatasetAlreadyExistsMessage(dataset.name());
                    log.info(message);
                    throw new EntityAlreadyExistsException(new ErrorMessage(List.of(message)));
                } else {
                    throw e;
                }
            }
        });
    }

    private UUID getOrCreate(@NonNull String workspaceId, @NonNull String name, @NonNull String userName,
            UUID projectId) {
        var dataset = template.inTransaction(READ_ONLY, handle -> {
            var dao = handle.attach(DatasetDAO.class);
            var result = findSingleByName(dao, workspaceId, name, projectId, null);
            if (result.isEmpty() && projectId != null) {
                result = findSingleByName(dao, workspaceId, name, null, null);
            }
            return result;
        });

        if (dataset.isEmpty()) {

            UUID id = idGenerator.generateId();
            UUID datasetProjectId = projectId != null
                    ? projectId
                    : projectService.getOrCreate(workspaceId, ProjectService.DEFAULT_PROJECT, userName).id();
            log.info("Creating dataset with id '{}', name '{}', workspaceId '{}', projectId '{}'", id, name,
                    workspaceId, datasetProjectId);
            template.inTransaction(WRITE, handle -> {
                handle.attach(DatasetDAO.class)
                        .save(
                                Dataset.builder()
                                        .id(id)
                                        .name(name)
                                        .projectId(datasetProjectId)
                                        .visibility(Visibility.PRIVATE)
                                        .createdBy(userName)
                                        .lastUpdatedBy(userName)
                                        .build(),
                                workspaceId);
                return null;
            });
            log.info("Created dataset with id '{}', name '{}', workspaceId '{}'", id, name, workspaceId);
            return id;
        }

        UUID id = dataset.get().id();
        log.info("Got dataset with id '{}', name '{}', workspaceId '{}'", id, name, workspaceId);
        return id;
    }

    @Override
    public Mono<UUID> getOrCreateDataset(String datasetName, UUID projectId) {
        return Mono.deferContextual(ctx -> {
            String userName = ctx.get(RequestContext.USER_NAME);
            String workspaceId = ctx.get(RequestContext.WORKSPACE_ID);

            return Mono.fromCallable(() -> getOrCreate(workspaceId, datasetName, userName, projectId))
                    .subscribeOn(Schedulers.boundedElastic());
        })
                .onErrorResume(throwable -> handleDatasetCreationError(throwable, datasetName, projectId)
                        .map(Dataset::id));
    }

    @Override
    public Optional<Dataset> getById(@NonNull UUID id, @NonNull String workspaceId) {
        log.info("Getting dataset with id '{}', workspaceId '{}'", id, workspaceId);
        return template.inTransaction(READ_ONLY, handle -> {
            var dao = handle.attach(DatasetDAO.class);
            var dataset = dao.findById(id, workspaceId);
            log.info("Got dataset with id '{}', workspaceId '{}'", id, workspaceId);
            return dataset;
        });
    }

    @Override
    public void update(@NonNull UUID id, @NonNull DatasetUpdate dataset) {
        String workspaceId = requestContext.get().getWorkspaceId();
        String userName = requestContext.get().getUserName();

        template.inTransaction(WRITE, handle -> {
            var dao = handle.attach(DatasetDAO.class);

            try {
                int result = dao.update(workspaceId, id, dataset, userName);

                if (result == 0) {
                    throw newNotFoundException();
                }
            } catch (UnableToExecuteStatementException e) {
                if (e.getCause() instanceof SQLIntegrityConstraintViolationException) {
                    String message = formatDatasetAlreadyExistsMessage(dataset.name());
                    log.info(message);
                    throw new EntityAlreadyExistsException(new ErrorMessage(List.of(message)));
                } else {
                    throw e;
                }
            }

            return null;
        });
    }

    @Override
    public Dataset findById(@NonNull UUID id) {
        String workspaceId = requestContext.get().getWorkspaceId();
        Visibility visibility = requestContext.get().getVisibility();

        return enrichDatasetWithAdditionalInformation(List.of(findById(id, workspaceId, visibility))).getFirst();
    }

    @Override
    public String findWorkspaceIdByDatasetId(@NonNull UUID id) {
        log.info("Finding workspaceId by dataset id '{}'", id);
        return template.inTransaction(READ_ONLY, handle -> {
            var dao = handle.attach(DatasetDAO.class);
            var workspaceId = dao.findWorkspaceIdByDatasetId(id).orElseThrow(this::newNotFoundException);
            log.info("Found workspaceId by dataset id '{}'", id);
            return workspaceId;
        });
    }

    @Override
    public void verifyVisibilityIfExists(@NonNull UUID id, @NonNull String workspaceId, Visibility visibility) {
        template.inTransaction(READ_ONLY, handle -> {
            var dao = handle.attach(DatasetDAO.class);
            dao.findById(id, workspaceId).ifPresentOrElse(
                    dataset -> verifyVisibility(dataset, visibility),
                    // Dataset not found (e.g. deleted test suite) — intentionally do not fail,
                    // so callers can still retrieve experiment items after the dataset is gone.
                    () -> log.debug("Dataset '{}' not found in workspace '{}'; skipping visibility check", id,
                            workspaceId));
            return null;
        });
    }

    @Override
    public Dataset findById(@NonNull UUID id, @NonNull String workspaceId, Visibility visibility) {
        log.info("Finding dataset with id '{}', workspaceId '{}'", id, workspaceId);
        Dataset dataset = template.inTransaction(READ_ONLY, handle -> {
            var dao = handle.attach(DatasetDAO.class);
            var d = dao.findById(id, workspaceId).orElseThrow(this::newNotFoundException);
            log.info("Found dataset with id '{}', workspaceId '{}'", id, workspaceId);
            return d;
        });

        return verifyVisibility(dataset, visibility);
    }

    @Override
    public List<Dataset> findByIds(@NonNull Set<UUID> ids, @NonNull String workspaceId) {
        if (ids.isEmpty()) {
            log.info("Returning empty datasets for empty ids, workspaceId '{}'", workspaceId);
            return List.of();
        }
        log.info("Finding datasets with ids '{}', workspaceId '{}'", ids, workspaceId);
        return template.inTransaction(READ_ONLY, handle -> {
            var dao = handle.attach(DatasetDAO.class);
            var datasets = dao.findByIds(ids, workspaceId);
            log.info("Found datasets with ids '{}', workspaceId '{}'", ids, workspaceId);
            return datasets;
        });
    }

    /**
     * Finds the dataset with this name in the given project, or anywhere in the workspace when {@code projectId} is
     * null. Dataset names are unique per project, so a workspace-wide lookup can match datasets in several projects:
     * that case is ambiguous and is rejected with a conflict instead of picking one of them. A public-only workspace
     * lookup counts only public datasets, so a private dataset can't make it ambiguous. A project lookup is not
     * filtered, so the caller's visibility check still rejects a private match there.
     */
    private Optional<Dataset> findSingleByName(DatasetDAO dao, String workspaceId, String name, UUID projectId,
            Visibility visibility) {
        boolean publicOnly = projectId == null && visibility == Visibility.PUBLIC;
        List<Dataset> datasets = dao.findByName(workspaceId, name, projectId).stream()
                .filter(dataset -> !publicOnly || dataset.visibility() == Visibility.PUBLIC)
                .toList();
        if (datasets.size() > 1) {
            throw new ConflictException(
                    "Multiple datasets with this name exist in different projects, specify a project that contains it or use the dataset id. Dataset name: '%s'"
                            .formatted(name));
        }
        return datasets.stream().findFirst();
    }

    private Dataset findByNameNoContext(String workspaceId, String name, UUID projectId, Visibility visibility) {
        Dataset dataset = template.inTransaction(READ_ONLY, handle -> {
            var dao = handle.attach(DatasetDAO.class);

            Dataset d = findSingleByName(dao, workspaceId, name, projectId, visibility)
                    .or(() -> findSingleByName(dao, workspaceId, name, null, visibility))
                    .orElseThrow(this::newNotFoundException);

            log.info("Found dataset with name '{}', id '{}', workspaceId '{}'", name, d.id(), workspaceId);
            return d;
        });

        return verifyVisibility(dataset, visibility);
    }

    private Dataset findByName(String workspaceId, String name, UUID projectId, Visibility visibility) {
        Dataset dataset = template.inTransaction(READ_ONLY, handle -> {
            var dao = handle.attach(DatasetDAO.class);

            return findSingleByName(dao, workspaceId, name, projectId, visibility)
                    .or(() -> {
                        if (projectId == null) {
                            return Optional.empty();
                        }
                        return findSingleByName(dao, workspaceId, name, null, visibility).map(d -> {
                            requestContext.get().setWorkspaceFallbackFor("Dataset", name);
                            return d;
                        });
                    })
                    .orElseThrow(this::newNotFoundException);
        });

        log.info("Found dataset with name '{}', id '{}', workspaceId '{}', projectId '{}'",
                name, dataset.id(), workspaceId, projectId);

        return verifyVisibility(dataset, visibility);
    }

    private Dataset findByName(@NonNull DatasetIdentifier identifier, Visibility visibility) {
        var workspaceId = requestContext.get().getWorkspaceId();
        UUID projectId = null;

        boolean projectNameProvided = StringUtils.isNotBlank(identifier.projectName());
        if (projectNameProvided) {
            projectId = projectService.findProjectIdByName(workspaceId, identifier.projectName()).orElse(null);
        }

        Dataset dataset = findByName(workspaceId, identifier.datasetName(), projectId, visibility);

        if (projectNameProvided && projectId == null) {
            requestContext.get().setWorkspaceFallbackFor("Dataset", identifier.datasetName());
        }

        return verifyVisibility(dataset, visibility);
    }

    @Override
    public Dataset findByNameDetailed(@NonNull DatasetIdentifier identifier, Visibility visibility) {
        return enrichDatasetWithAdditionalInformation(List.of(findByName(identifier, visibility))).getFirst();
    }

    @Override
    public Dataset resolveDatasetByName(@NonNull DatasetIdentifier identifier) {
        return findByName(identifier, requestContext.get().getVisibility());
    }

    @Override
    public Mono<Dataset> resolveDatasetByNameAsync(@NonNull DatasetIdentifier identifier) {
        return Mono.deferContextual(ctx -> {
            String workspaceId = ctx.get(RequestContext.WORKSPACE_ID);
            Visibility visibility = ctx.get(RequestContext.VISIBILITY);
            return Mono.fromCallable(() -> {
                UUID projectId = null;
                if (StringUtils.isNotBlank(identifier.projectName())) {
                    projectId = projectService.findProjectIdByName(workspaceId, identifier.projectName()).orElse(null);
                }
                return findByNameNoContext(workspaceId, identifier.datasetName(), projectId, visibility);
            }).subscribeOn(Schedulers.boundedElastic());
        });
    }

    /**
     * Deletes a dataset by name.
     * <br>
     * The dataset items are not deleted, because they may be linked to experiments.
     **/
    @Override
    public void delete(@NonNull DatasetIdentifier identifier) {
        String workspaceId = requestContext.get().getWorkspaceId();

        Dataset dataset = StringUtils.isNotBlank(identifier.projectName())
                ? findInProjectOrProjectlessByName(workspaceId, identifier)
                : findByName(identifier, Visibility.PRIVATE);

        template.inTransaction(WRITE, handle -> {
            deleteDatasetVersionData(handle, Set.of(dataset.id()), workspaceId);

            var datasetDao = handle.attach(DatasetDAO.class);
            datasetDao.delete(dataset.id(), workspaceId);
            return null;
        });

        eventBus.post(new DatasetsDeleted(
                Set.of(dataset.id()),
                workspaceId,
                requestContext.get().getUserName()));
    }

    /**
     * Finds a dataset by name in the named project, falling back only to a dataset with no project, created before
     * project scoping. Unlike {@link #findByName(DatasetIdentifier, Visibility)}, it never falls back to a same-named
     * dataset in another project, so a delete can't remove another project's dataset. It doesn't reuse that lookup
     * because a missing project there means a name-only search across all projects. SDKs always send a project name,
     * hence the project-less fallback. The project lookup joins the read transaction, so both lookups share a snapshot.
     */
    private Dataset findInProjectOrProjectlessByName(String workspaceId, DatasetIdentifier identifier) {
        Dataset dataset = template.inTransaction(READ_ONLY, handle -> {
            var dao = handle.attach(DatasetDAO.class);
            return projectService.findProjectIdByName(workspaceId, identifier.projectName())
                    .flatMap(id -> findSingleByName(dao, workspaceId, identifier.datasetName(), id,
                            Visibility.PRIVATE))
                    .or(() -> findProjectlessByName(dao, workspaceId, identifier.datasetName()));
        }).orElseThrow(this::newNotFoundException);

        return verifyVisibility(dataset, Visibility.PRIVATE);
    }

    /**
     * The unique key allows one dataset with no project per name, so there is at most one match.
     */
    private Optional<Dataset> findProjectlessByName(DatasetDAO dao, String workspaceId, String name) {
        return dao.findByName(workspaceId, name, null).stream()
                .filter(dataset -> dataset.projectId() == null)
                .findFirst();
    }

    private NotFoundException newNotFoundException() {
        String message = "Dataset not found";
        log.info(message);
        return new NotFoundException(message,
                Response.status(Response.Status.NOT_FOUND).entity(new ErrorMessage(List.of(message))).build());
    }

    /**
     * Deletes a dataset by id.
     * <br>
     * The dataset items are not deleted, because they may be linked to experiments.
     **/
    @Override
    public void delete(@NonNull UUID id) {
        String workspaceId = requestContext.get().getWorkspaceId();

        template.inTransaction(WRITE, handle -> {
            deleteDatasetVersionData(handle, Set.of(id), workspaceId);

            var datasetDao = handle.attach(DatasetDAO.class);
            datasetDao.delete(id, workspaceId);
            return null;
        });

        eventBus.post(new DatasetsDeleted(
                Set.of(id),
                workspaceId,
                requestContext.get().getUserName()));
    }

    @Override
    public void delete(Set<UUID> ids) {
        if (ids.isEmpty()) {
            log.info("ids list is empty, returning");
            return;
        }

        String workspaceId = requestContext.get().getWorkspaceId();

        template.inTransaction(WRITE, handle -> {
            deleteDatasetVersionData(handle, ids, workspaceId);

            var datasetDao = handle.attach(DatasetDAO.class);
            datasetDao.delete(ids, workspaceId);
            return null;
        });

        eventBus.post(new DatasetsDeleted(
                ids,
                workspaceId,
                requestContext.get().getUserName()));
    }

    /**
     * Deletes version-related data for datasets to avoid foreign key constraint violations.
     * <p>
     * This method must be called before deleting datasets to ensure proper cleanup of:
     * <ul>
     *   <li>dataset_version_tags (child table with FK to datasets)</li>
     *   <li>dataset_versions (child table with FK to datasets)</li>
     * </ul>
     *
     * @param handle the JDBI handle for the current transaction
     * @param datasetIds the set of dataset IDs to delete version data for
     * @param workspaceId the workspace ID
     */
    private void deleteDatasetVersionData(Handle handle, Set<UUID> datasetIds, String workspaceId) {
        var versionDao = handle.attach(DatasetVersionDAO.class);

        // Delete in the correct order to respect foreign key constraints
        versionDao.deleteAllTagsByDatasetIds(datasetIds, workspaceId);
        versionDao.deleteAllVersionsByDatasetIds(datasetIds, workspaceId);
    }

    @Override
    public DatasetPage find(int page, int size, @NonNull DatasetCriteria criteria, List<SortingField> sortingFields) {
        String workspaceId = requestContext.get().getWorkspaceId();
        String userName = requestContext.get().getUserName();
        Visibility visibility = requestContext.get().getVisibility();

        String sortingFieldsSql = sortingQueryBuilder.toOrderBySql(sortingFields);

        String filtersSQL = Optional.ofNullable(criteria.filters())
                .flatMap(f -> filterQueryBuilder.toAnalyticsDbFilters(f, FilterStrategy.DATASET))
                .orElse(null);

        Map<String, Object> filterMapping = Optional.ofNullable(criteria.filters())
                .map(filterQueryBuilder::toStateSQLMapping)
                .orElse(Map.of());

        // withExperimentsOnly refers to Regular experiments only
        if (criteria.withExperimentsOnly() || criteria.promptId() != null) {

            Mono<Set<UUID>> datasetIds = experimentDAO.findAllDatasetIds(criteria)
                    .contextWrite(ctx -> AsyncUtils.setRequestContext(ctx, userName, workspaceId))
                    .map(dto -> dto.stream()
                            .filter(datasetEventInfoHolder -> datasetEventInfoHolder.type() == ExperimentType.REGULAR)
                            .map(DatasetEventInfoHolder::datasetId)
                            .collect(toSet()));

            DatasetPage datasetPage = datasetIds.flatMap(ids -> {

                int maxExperimentInClauseSize = batchOperationsConfig.getDatasets().getMaxExperimentInClauseSize();

                if (ids.isEmpty()) {
                    return Mono.just(DatasetPage.empty(page, sortingFactory.getSortableFields()));
                } else {
                    if (ids.size() <= maxExperimentInClauseSize) {
                        return fetchUsingMemory(page, size, criteria, ids, workspaceId, sortingFieldsSql, visibility,
                                filtersSQL, filterMapping);
                    } else {
                        return fetchUsingTempTable(page, size, criteria, ids, workspaceId, sortingFieldsSql,
                                visibility, filtersSQL, filterMapping);
                    }
                }
            }).subscribeOn(Schedulers.boundedElastic()).block();

            return DatasetPage.builder()
                    .content(enrichDatasetWithAdditionalInformation(datasetPage.content()))
                    .page(datasetPage.page())
                    .size(datasetPage.size())
                    .total(datasetPage.total())
                    .sortableBy(sortingFactory.getSortableFields())
                    .build();
        }

        // For now, we are not going to use the criteria.withExperimentsOnly() method due to the migration.
        // Enrichment runs outside the transaction so the MySQL connection is not held open across the three
        // ClickHouse round-trips it makes. Trade-off: the page rows and the dataset versions were previously
        // read in one READ_ONLY transaction and are now two, so a version written between them is observable
        // where it was not before. Benign for count/summary metadata, and only find() is affected -- findById,
        // findByNameDetailed and the experiments-only branch already enriched outside any transaction.
        DatasetPage rawPage = template.inTransaction(READ_ONLY, handle -> {

            var repository = handle.attach(DatasetDAO.class);
            int offset = (page - 1) * size;

            long count = repository.findCount(workspaceId, criteria.name(), criteria.projectId(),
                    criteria.withExperimentsOnly(),
                    criteria.withOptimizationsOnly(), visibility, filtersSQL, filterMapping);

            List<Dataset> datasets = repository.find(size, offset, workspaceId, criteria.name(), criteria.projectId(),
                    criteria.withExperimentsOnly(),
                    criteria.withOptimizationsOnly(),
                    sortingFieldsSql, visibility, filtersSQL, filterMapping);

            return new DatasetPage(datasets, page, datasets.size(), count, sortingFactory.getSortableFields());
        });

        List<Dataset> datasets = enrichDatasetWithAdditionalInformation(rawPage.content());

        return new DatasetPage(datasets, page, datasets.size(), rawPage.total(), sortingFactory.getSortableFields());
    }

    private Mono<DatasetPage> fetchUsingTempTable(int page, int size, DatasetCriteria criteria, Set<UUID> ids,
            String workspaceId, String sortingFields, Visibility visibility, String filters,
            Map<String, Object> filterMapping) {

        String tableName = idGenerator.generateId().toString().replace("-", "_");
        int maxExperimentInClauseSize = batchOperationsConfig.getDatasets().getMaxExperimentInClauseSize();

        return Offload.blocking(() -> {
            try {
                return findUsingTempTable(page, size, criteria, ids, workspaceId, sortingFields, visibility,
                        filters, filterMapping, tableName, maxExperimentInClauseSize);
            } finally {
                dropTempTable(tableName);
            }
        });
    }

    // A failed drop is logged, not thrown: it must not replace the page that was read, or the query's own error
    private void dropTempTable(String tableName) {
        try {
            template.inTransaction(WRITE, handle -> {
                var repository = handle.attach(DatasetDAO.class);
                repository.dropTempTable(tableName);
                return null;
            });
        } catch (RuntimeException exception) {
            log.warn("Failed to drop temporary dataset ids table '{}'", tableName, exception);
        }
    }

    private DatasetPage findUsingTempTable(int page, int size, DatasetCriteria criteria, Set<UUID> ids,
            String workspaceId, String sortingFields, Visibility visibility, String filters,
            Map<String, Object> filterMapping, String tableName, int maxExperimentInClauseSize) {
        // Create a temporary table to store the dataset ids
        template.inTransaction(WRITE, handle -> {
            var repository = handle.attach(DatasetDAO.class);
            repository.createTempTable(tableName);
            return null;
        });

        // Insert the dataset ids into the temporary table
        Lists.partition(List.copyOf(ids), maxExperimentInClauseSize).forEach(chunk -> {
            template.inTransaction(WRITE, handle -> {
                var repository = handle.attach(DatasetDAO.class);
                return repository.insertTempTable(tableName, chunk);
            });
        });

        return template.inTransaction(READ_ONLY, handle -> {
            var repository = handle.attach(DatasetDAO.class);
            long count = repository.findCountByTempTable(workspaceId, tableName, criteria.name(), visibility,
                    filters, filterMapping);
            int offset = (page - 1) * size;
            List<Dataset> datasets = repository.findByTempTable(workspaceId, tableName, criteria.name(), size,
                    offset, sortingFields, visibility, filters, filterMapping);
            return new DatasetPage(datasets, page, datasets.size(), count, sortingFactory.getSortableFields());
        });
    }

    private Mono<DatasetPage> fetchUsingMemory(int page, int size, DatasetCriteria criteria, Set<UUID> ids,
            String workspaceId, String sortingFields, Visibility visibility, String filters,
            Map<String, Object> filterMapping) {
        return Offload.blocking(() -> template.inTransaction(READ_ONLY, handle -> {
            var repository = handle.attach(DatasetDAO.class);
            long count = repository.findCountByIds(workspaceId, ids, criteria.name(), visibility, filters,
                    filterMapping);
            int offset = (page - 1) * size;
            List<Dataset> datasets = repository.findByIds(workspaceId, ids, criteria.name(), size, offset,
                    sortingFields, visibility, filters, filterMapping);
            return new DatasetPage(datasets, page, datasets.size(), count, sortingFactory.getSortableFields());
        }));
    }

    @Override
    public BiInformationResponse getDatasetBIInformation() {
        log.info("Getting dataset BI events daily data");
        return template.inTransaction(READ_ONLY, handle -> {
            var dao = handle.attach(DatasetDAO.class);
            var biInformation = dao.getDatasetsBIInformation(DemoData.DATASETS);
            return BiInformationResponse.builder()
                    .biInformation(biInformation)
                    .build();
        });
    }

    @Override
    public Set<UUID> exists(@NonNull Set<UUID> datasetIds, @NonNull String workspaceId) {

        if (datasetIds.isEmpty()) {
            return Set.of();
        }

        int maxExperimentInClauseSize = batchOperationsConfig.getDatasets().getMaxExperimentInClauseSize();

        if (datasetIds.size() > maxExperimentInClauseSize) {

            log.info("Checking dataset existence using temporary table");

            String tableName = idGenerator.generateId().toString().replace("-", "_");

            template.inTransaction(WRITE, handle -> {
                var dao = handle.attach(DatasetDAO.class);
                dao.createTempTable(tableName);
                return null;
            });

            Lists.partition(List.copyOf(datasetIds), maxExperimentInClauseSize).forEach(chunk -> {
                template.inTransaction(WRITE, handle -> {
                    var dao = handle.attach(DatasetDAO.class);
                    return dao.insertTempTable(tableName, chunk);
                });
            });

            try {
                return template.inTransaction(READ_ONLY, handle -> {
                    var dao = handle.attach(DatasetDAO.class);
                    return dao.existsByTempTable(workspaceId, tableName);
                });
            } finally {
                template.inTransaction(WRITE, handle -> {
                    var dao = handle.attach(DatasetDAO.class);
                    dao.dropTempTable(tableName);
                    return null;
                });
            }
        }

        log.info("Checking dataset existence using memory");

        return template.inTransaction(READ_ONLY, handle -> {
            var dao = handle.attach(DatasetDAO.class);
            return dao.exists(datasetIds, workspaceId);
        });
    }

    @Override
    public List<UUID> findIdsByPartialName(@NonNull String workspaceId, @NonNull String name) {
        return template.inTransaction(READ_ONLY, handle -> {
            var dao = handle.attach(DatasetDAO.class);
            return dao.findIdsByPartialName(workspaceId, DatasetDAO.escapeLikeMetacharacters(name));
        });
    }

    private List<Dataset> enrichDatasetWithAdditionalInformation(List<Dataset> datasets) {
        Set<UUID> ids = datasets.stream().map(Dataset::id).collect(toSet());

        if (ids.isEmpty()) {
            return datasets;
        }

        // RequestContext is @RequestScoped and therefore thread-bound: resolve it here, on the request thread,
        // so the concurrent subscriptions below never call requestContext.get() from a worker thread.
        String workspaceId = requestContext.get().getWorkspaceId();
        String userName = requestContext.get().getUserName();

        // The dataset_items count cannot join the zip directly: it is O(N) in each dataset's item count, and
        // which datasets need it is only known once the latest versions are in hand. So it is chained off the
        // version lookup alone -- not off the whole zip, which would make it wait on the experiment and
        // optimization summaries it has no dependency on and serialize a round trip on fallback-heavy pages.
        // cache() lets the version result feed both the chain and the zip from one execution.
        //
        // collect(...) with Collectors.toMap rather than Flux.collectMap: collectMap is last-wins, whereas the
        // serial code this replaces threw on a duplicate dataset_id. All queries GROUP BY dataset_id so
        // duplicates should not occur; keeping the loud form means a query change that broke that assumption
        // fails instead of silently dropping one row's summary.
        //
        // defaultIfEmpty guards the zip: a Mono that completes empty makes zip emit nothing at all, which
        // would turn an absent-versions result into a null and NPE below.
        Mono<Map<UUID, DatasetVersion>> latestVersions = Mono
                .fromCallable(() -> fetchLatestVersionsByDatasetIds(ids, workspaceId))
                .subscribeOn(Schedulers.boundedElastic())
                .defaultIfEmpty(Map.of())
                .cache();

        var enrichmentData = Mono.zip(
                experimentItemDAO.findExperimentSummaryByDatasetIds(ids)
                        .collect(toMap(ExperimentSummary::datasetId, Function.identity())),
                optimizationDAO.findOptimizationSummaryByDatasetIds(ids)
                        .collect(toMap(OptimizationDAO.OptimizationSummary::datasetId, Function.identity())),
                latestVersions,
                latestVersions.flatMap(
                        versions -> fetchDatasetItemSummaries(idsNeedingItemCount(datasets, versions))))
                .contextWrite(ctx -> AsyncUtils.setRequestContext(ctx, userName, workspaceId))
                .block();

        Map<UUID, ExperimentSummary> experimentSummaryMap = enrichmentData.getT1();
        Map<UUID, OptimizationDAO.OptimizationSummary> optimizationSummaryMap = enrichmentData.getT2();
        Map<UUID, DatasetVersion> latestVersionsByDatasetId = enrichmentData.getT3();
        Map<UUID, DatasetItemSummary> datasetItemSummaryMap = enrichmentData.getT4();

        return datasets.stream()
                .map(dataset -> {
                    var experimentSummary = experimentSummaryMap.getOrDefault(dataset.id(),
                            ExperimentSummary.empty(dataset.id()));
                    var optimizationSummary = optimizationSummaryMap.getOrDefault(dataset.id(),
                            OptimizationDAO.OptimizationSummary.empty(dataset.id()));
                    var latestVersion = latestVersionsByDatasetId.get(dataset.id());

                    // When versioning is enabled and a latest version supplies itemsTotal, use it.
                    // Otherwise, fall back to the legacy dataset_items count.
                    Long itemsCount = versionItemsTotal(latestVersion);
                    if (itemsCount == null) {
                        var datasetItemSummary = datasetItemSummaryMap.get(dataset.id());
                        itemsCount = datasetItemSummary != null
                                ? datasetItemSummary.datasetItemsCount()
                                : DatasetItemSummary.empty(dataset.id()).datasetItemsCount();
                    }

                    return dataset.toBuilder()
                            .experimentCount(experimentSummary.experimentCount())
                            .datasetItemsCount(itemsCount)
                            .optimizationCount(optimizationSummary.optimizationCount())
                            .mostRecentExperimentAt(experimentSummary.mostRecentExperimentAt())
                            .mostRecentOptimizationAt(optimizationSummary.mostRecentOptimizationAt())
                            .latestVersion(DatasetVersionMapper.INSTANCE.toDatasetVersionSummary(latestVersion))
                            .build();
                })
                .toList();
    }

    private Set<UUID> idsNeedingItemCount(List<Dataset> datasets,
            Map<UUID, DatasetVersion> latestVersionsByDatasetId) {
        return datasets.stream()
                .map(Dataset::id)
                .filter(id -> versionItemsTotal(latestVersionsByDatasetId.get(id)) == null)
                .collect(toSet());
    }

    private Long versionItemsTotal(DatasetVersion latestVersion) {
        if (!featureFlags.isDatasetVersioningEnabled() || latestVersion == null
                || latestVersion.itemsTotal() == null
                || latestVersion.itemsTotal() == DatasetVersionDAO.ITEMS_TOTAL_NOT_MIGRATED) {
            return null;
        }
        return latestVersion.itemsTotal().longValue();
    }

    private Mono<Map<UUID, DatasetItemSummary>> fetchDatasetItemSummaries(Set<UUID> datasetIds) {
        if (datasetIds.isEmpty()) {
            return Mono.just(Map.of());
        }

        return datasetItemDAO.findDatasetItemSummaryByDatasetIds(datasetIds)
                .collect(toMap(DatasetItemSummary::datasetId, Function.identity()));
    }

    private Map<UUID, DatasetVersion> fetchLatestVersionsByDatasetIds(Set<UUID> datasetIds, String workspaceId) {
        if (datasetIds.isEmpty()) {
            return Map.of();
        }

        return template.inTransaction(READ_ONLY, handle -> {
            var dao = handle.attach(DatasetVersionDAO.class);
            List<DatasetVersion> latestVersions = dao.findLatestVersionsByDatasetIds(datasetIds, workspaceId);
            return latestVersions.stream()
                    .collect(toMap(DatasetVersion::datasetId, Function.identity()));
        });
    }

    @Override
    @WithSpan
    public Mono<Void> recordExperiments(Set<DatasetLastExperimentCreated> datasetsLastExperimentCreated) {
        Preconditions.checkArgument(CollectionUtils.isNotEmpty(datasetsLastExperimentCreated),
                "Argument 'datasetsLastExperimentCreated' must not be empty");

        return Mono.deferContextual(ctx -> {
            String workspaceId = ctx.get(RequestContext.WORKSPACE_ID);

            return Mono.fromRunnable(() -> template.inTransaction(WRITE, handle -> {

                var dao = handle.attach(DatasetDAO.class);

                int[] results = dao.recordExperiments(workspaceId, datasetsLastExperimentCreated);

                log.info("Updated '{}' datasets with last experiment created time", results.length);

                return Mono.empty();
            }));
        }).subscribeOn(Schedulers.boundedElastic())
                .then();
    }

    @Override
    @WithSpan
    public Mono<Void> recordOptimizations(Set<DatasetLastOptimizationCreated> datasetsLastOptimizationCreated) {
        Preconditions.checkArgument(CollectionUtils.isNotEmpty(datasetsLastOptimizationCreated),
                "Argument 'datasetsLastOptimizationCreated' must not be empty");

        return Mono.deferContextual(ctx -> {
            String workspaceId = ctx.get(RequestContext.WORKSPACE_ID);

            return Mono.fromRunnable(() -> template.inTransaction(WRITE, handle -> {

                var dao = handle.attach(DatasetDAO.class);

                int[] results = dao.recordOptimizations(workspaceId, datasetsLastOptimizationCreated);

                log.info("Updated '{}' datasets with last optimization created time", results.length);

                return Mono.empty();
            }));
        }).subscribeOn(Schedulers.boundedElastic())
                .then();
    }

    @Override
    @WithSpan
    public long getDailyCreatedCount() {
        return template.inTransaction(READ_ONLY, handle -> {
            var dao = handle.attach(DatasetDAO.class);
            return dao.getDatasetsBIInformation(DemoData.DATASETS)
                    .stream()
                    .mapToLong(BiInformationResponse.BiInformation::count)
                    .sum();
        });
    }

    @Override
    @WithSpan
    public void updateStatus(@NonNull UUID id, @NonNull String workspaceId,
            @NonNull DatasetStatus status) {
        log.info("Updating status for dataset '{}' on workspaceId '{}' to '{}'", id, workspaceId, status);
        template.inTransaction(WRITE, handle -> {
            var dao = handle.attach(DatasetDAO.class);
            int result = dao.updateStatus(workspaceId, id, status);

            if (result == 0) {
                log.warn("Dataset '{}' not found on workspaceId '{}' - status update skipped", id, workspaceId);
                return null;
            }

            log.info("Successfully updated status for dataset '{}' on workspaceId '{}' to '{}'", id,
                    workspaceId, status);
            return null;
        });
    }

    private Dataset verifyVisibility(@NonNull Dataset dataset, Visibility visibility) {
        boolean publicOnly = Optional.ofNullable(visibility)
                .map(v -> v == Visibility.PUBLIC)
                .orElse(false);

        return Optional.of(dataset)
                .filter(d -> !publicOnly || d.visibility() == Visibility.PUBLIC)
                .orElseThrow(this::newNotFoundException);
    }

    private Mono<Dataset> handleDatasetCreationError(Throwable throwable, String datasetName, UUID projectId) {
        if (throwable instanceof EntityAlreadyExistsException) {
            return Mono.deferContextual(ctx -> {
                String workspaceId = ctx.get(RequestContext.WORKSPACE_ID);
                Visibility visibility = ctx.get(RequestContext.VISIBILITY);

                return Mono.fromCallable(() -> findByNameNoContext(workspaceId, datasetName, projectId, visibility))
                        .subscribeOn(Schedulers.boundedElastic());
            });
        }
        return Mono.error(throwable);
    }

}