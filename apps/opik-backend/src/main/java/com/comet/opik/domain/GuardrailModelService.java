package com.comet.opik.domain;

import com.comet.opik.api.GuardrailModel;
import com.comet.opik.api.GuardrailModel.GuardrailModelPage;
import com.comet.opik.api.GuardrailModelConfig;
import com.comet.opik.api.GuardrailTrainingRun;
import com.comet.opik.api.GuardrailTrainingRun.GuardrailTrainingRunPage;
import com.comet.opik.api.GuardrailTrainingRunStatus;
import com.comet.opik.api.error.EntityAlreadyExistsException;
import com.comet.opik.api.error.ErrorMessage;
import com.comet.opik.api.sorting.SortingFactoryGuardrailModels;
import com.comet.opik.api.sorting.SortingField;
import com.comet.opik.domain.sorting.SortingQueryBuilder;
import com.comet.opik.infrastructure.auth.RequestContext;
import com.comet.opik.infrastructure.cache.CacheEvict;
import com.comet.opik.infrastructure.cache.Cacheable;
import com.google.inject.ImplementedBy;
import jakarta.inject.Inject;
import jakarta.inject.Provider;
import jakarta.inject.Singleton;
import jakarta.ws.rs.ClientErrorException;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.core.Response;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.jdbi.v3.core.statement.UnableToExecuteStatementException;
import ru.vyarus.guicey.jdbi3.tx.TransactionTemplate;

import java.sql.SQLIntegrityConstraintViolationException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static com.comet.opik.infrastructure.db.TransactionTemplateAsync.READ_ONLY;
import static com.comet.opik.infrastructure.db.TransactionTemplateAsync.WRITE;

/**
 * The guardrail models a workspace trains, in the request's workspace: each asked with the prompt in its config. Their
 * runs are the {@link GuardrailTrainingService}'s, which every write here calls inside its own transaction.
 */
@ImplementedBy(GuardrailModelServiceImpl.class)
public interface GuardrailModelService {

    /**
     * A model and its first training run, in one transaction, trained on the dataset: stored first, then the rows, then
     * the run submitted to opik-inference. 409 for a name the workspace has, ignoring case; 503, with nothing created,
     * when the dataset could not be stored.
     */
    UUID create(String name, String description, GuardrailModelConfig config, byte[] dataset);

    GuardrailModel get(UUID id);

    GuardrailModelPage find(int page, int size, String name, boolean usableOnly,
            GuardrailTrainingRunStatus latestRunStatus, List<SortingField> sortingFields);

    /** Sets what is given; a null description or config is left as it is, and a blank description is removed. */
    void update(UUID id, String description, GuardrailModelConfig config);

    /** The model's runs, newest first. 404 for a model the workspace does not have, rather than an empty page. */
    GuardrailTrainingRunPage findRuns(UUID id, int page, int size);

    /** A new training of the model on the dataset, its run's id. 409 while a run of the model is in flight. */
    UUID retrain(UUID id, byte[] dataset);

    /** 409 while a policy rule references the model. Deletes its runs with it. */
    void delete(UUID id);

    /**
     * As {@link #delete(UUID)}, for several: all of them or none, with a 409 naming each model a policy rule
     * references. Ids the workspace does not have are skipped.
     */
    void delete(Set<UUID> ids);

    /**
     * What a check with the model reads: its current prompt and its serving run, cached under
     * {@link GuardrailModelCheck#CACHE} so no check reads MySQL. Null for a model the workspace does not have, which
     * is never cached. The writes that change the prompt or the serving run call {@link #evictCheck}; the cache's TTL
     * is the safety net for one they miss.
     */
    GuardrailModelCheck findForCheck(String workspaceId, UUID id);

    /** Drops the model's cached {@link #findForCheck} entry, after a write that changes its prompt or serving run. */
    void evictCheck(String workspaceId, UUID id);
}

@Slf4j
@Singleton
@RequiredArgsConstructor(onConstructor_ = @Inject)
class GuardrailModelServiceImpl implements GuardrailModelService {

    private static final String MODEL_NOT_FOUND = "Guardrail model not found";
    private static final String MODEL_ALREADY_EXISTS = "Guardrail model already exists";

    private final @NonNull TransactionTemplate template;
    private final @NonNull Provider<RequestContext> requestContext;
    private final @NonNull IdGenerator idGenerator;
    private final @NonNull GuardrailTrainingService trainingService;
    private final @NonNull SortingFactoryGuardrailModels sortingFactory;
    private final @NonNull SortingQueryBuilder sortingQueryBuilder;

    @Override
    public UUID create(@NonNull String name, String description, @NonNull GuardrailModelConfig config,
            byte @NonNull [] dataset) {
        var id = idGenerator.generateId();
        var runId = idGenerator.generateId();
        String workspaceId = requestContext.get().getWorkspaceId();
        String userName = requestContext.get().getUserName();

        // The dataset first, under the run's key: the submit names it, and a row is never left without its file.
        trainingService.storeDataset(runId, dataset);
        try {
            template.inTransaction(WRITE, handle -> {
                try {
                    handle.attach(GuardrailModelDAO.class).save(id, workspaceId, name, description, versioned(config),
                            userName);
                } catch (UnableToExecuteStatementException exception) {
                    if (exception.getCause() instanceof SQLIntegrityConstraintViolationException) {
                        throw new EntityAlreadyExistsException(new ErrorMessage(List.of(MODEL_ALREADY_EXISTS)));
                    }
                    throw exception;
                }
                trainingService.create(id, runId);
                return null;
            });
        } catch (RuntimeException exception) {
            trainingService.discardDataset(runId);
            throw exception;
        }
        log.info("Created guardrail model, id '{}', name '{}', workspaceId '{}'", id, name, workspaceId);
        trainingService.submit(runId, versioned(config));
        return id;
    }

    @Override
    public GuardrailModel get(@NonNull UUID id) {
        String workspaceId = requestContext.get().getWorkspaceId();

        var model = template.inTransaction(READ_ONLY, handle -> handle.attach(GuardrailModelDAO.class)
                .findById(id, workspaceId)
                .orElseThrow(() -> new NotFoundException(MODEL_NOT_FOUND)));
        return withRuns(List.of(model)).getFirst();
    }

    @Override
    public GuardrailModelPage find(int page, int size, String name, boolean usableOnly,
            GuardrailTrainingRunStatus latestRunStatus, @NonNull List<SortingField> sortingFields) {
        String workspaceId = requestContext.get().getWorkspaceId();
        String nameTerm = Optional.ofNullable(StringUtils.trimToNull(name))
                .map(GuardrailPolicyDAO::escapeLike)
                .orElse(null);
        String sortingFieldsSql = sortingQueryBuilder.toOrderBySql(sortingFields);

        return template.inTransaction(READ_ONLY, handle -> {
            var dao = handle.attach(GuardrailModelDAO.class);
            long total = dao.count(workspaceId, nameTerm, usableOnly, latestRunStatus);
            var pageIds = dao.findPageIds(workspaceId, nameTerm, usableOnly, latestRunStatus, sortingFieldsSql, size,
                    (page - 1) * size);
            Map<UUID, GuardrailModel> byId = pageIds.isEmpty()
                    ? Map.of()
                    : dao.findByIds(pageIds, workspaceId).stream()
                            .collect(Collectors.toMap(GuardrailModel::id, Function.identity()));
            var models = withRuns(pageIds.stream().map(byId::get).toList());
            return GuardrailModelPage.builder()
                    .content(models)
                    .page(page)
                    .size(models.size())
                    .total(total)
                    .sortableBy(sortingFactory.getSortableFields())
                    .build();
        });
    }

    @Override
    public void update(@NonNull UUID id, String description, GuardrailModelConfig config) {
        String workspaceId = requestContext.get().getWorkspaceId();
        String userName = requestContext.get().getUserName();
        // Blank removes the description, as on create; the DAO stores an empty one as none.
        String newDescription = description != null && description.isBlank() ? "" : description;

        var newConfig = config == null ? null : versioned(config);

        int updated = template.inTransaction(WRITE, handle -> handle.attach(GuardrailModelDAO.class)
                .update(id, workspaceId, newDescription, newConfig, userName));
        if (updated == 0) {
            throw new NotFoundException(MODEL_NOT_FOUND);
        }
        if (newConfig != null) {
            evictCheck(workspaceId, id);
        }
        log.info("Updated guardrail model, id '{}', workspaceId '{}'", id, workspaceId);
    }

    @Override
    public GuardrailTrainingRunPage findRuns(@NonNull UUID id, int page, int size) {
        String workspaceId = requestContext.get().getWorkspaceId();

        // One transaction, whose snapshot both reads see, so a model deleted in between is a 404, not an empty page.
        return template.inTransaction(READ_ONLY, handle -> {
            if (!handle.attach(GuardrailModelDAO.class).exists(id, workspaceId)) {
                throw new NotFoundException(MODEL_NOT_FOUND);
            }
            return trainingService.find(id, page, size);
        });
    }

    @Override
    public UUID retrain(@NonNull UUID id, byte @NonNull [] dataset) {
        var runId = idGenerator.generateId();
        String workspaceId = requestContext.get().getWorkspaceId();

        // The dataset first, under the run's key, as on create.
        trainingService.storeDataset(runId, dataset);
        GuardrailModelConfig config;
        try {
            // One run in flight per model is the in-flight check below. The model row's lock only keeps two retrains
            // from racing past that check together: taken first, before any read, it makes a second retrain wait
            // until the first commits, so the second one's check sees the first one's run. Its absence is also the
            // 404.
            config = template.inTransaction(WRITE, handle -> {
                var dao = handle.attach(GuardrailModelDAO.class);
                if (dao.lock(id, workspaceId).isEmpty()) {
                    throw new NotFoundException(MODEL_NOT_FOUND);
                }
                if (trainingService.findInFlight(id).isPresent()) {
                    throw new ClientErrorException(Response.status(Response.Status.CONFLICT)
                            .entity(new ErrorMessage(List.of("Guardrail model has a training run in flight")))
                            .build());
                }
                trainingService.create(id, runId);
                return dao.findById(id, workspaceId).orElseThrow().config();
            });
        } catch (RuntimeException exception) {
            trainingService.discardDataset(runId);
            throw exception;
        }
        log.info("Retraining guardrail model, id '{}', workspaceId '{}', runId '{}'", id, workspaceId, runId);
        trainingService.submit(runId, config);
        return runId;
    }

    @Override
    public void delete(@NonNull UUID id) {
        String workspaceId = requestContext.get().getWorkspaceId();

        // Under the model row's lock, so no retrain starts a run between the runs' delete and the model's, and no
        // policy rule that names the model is committed between the check below and the delete: the policies
        // service takes the same lock before it writes such a rule.
        var runs = template.inTransaction(WRITE, handle -> {
            var dao = handle.attach(GuardrailModelDAO.class);
            if (dao.lock(id, workspaceId).isEmpty()) {
                return List.<GuardrailTrainingRun>of();
            }
            if (dao.isUsedByCustomClassifierRule(id, workspaceId)) {
                throw new ClientErrorException(Response.status(Response.Status.CONFLICT)
                        .entity(new ErrorMessage(List.of("Guardrail model is used by a policy rule")))
                        .build());
            }
            var deleted = trainingService.deleteByModel(id);
            dao.delete(id, workspaceId);
            return deleted;
        });
        evictCheck(workspaceId, id);
        // After the rows, best effort: a file left behind is storage to clean, not state.
        trainingService.deleteFiles(runs);
        log.info("Deleted guardrail model, id '{}', workspaceId '{}'", id, workspaceId);
    }

    @Override
    public void delete(@NonNull Set<UUID> ids) {
        String workspaceId = requestContext.get().getWorkspaceId();

        // The locks and the guard as for one model, over all of them at once, so no used model is passed over.
        var deleted = template.inTransaction(WRITE, handle -> {
            var dao = handle.attach(GuardrailModelDAO.class);
            var found = dao.lockAll(ids, workspaceId);
            if (found.isEmpty()) {
                return new Deleted(List.of(), List.of());
            }
            var used = dao.usedByCustomClassifierRule(found, workspaceId);
            if (!used.isEmpty()) {
                throw new ClientErrorException(Response.status(Response.Status.CONFLICT)
                        .entity(new ErrorMessage(used.stream().sorted()
                                .map("Guardrail model is used by a policy rule, id '%s'"::formatted)
                                .toList()))
                        .build());
            }
            var runs = new ArrayList<GuardrailTrainingRun>();
            found.forEach(id -> runs.addAll(trainingService.deleteByModel(id)));
            dao.deleteAll(found, workspaceId);
            return new Deleted(found, runs);
        });
        deleted.ids().forEach(id -> evictCheck(workspaceId, id));
        trainingService.deleteFiles(deleted.runs());
        log.info("Deleted guardrail models, workspaceId '{}', count '{}'", workspaceId, deleted.ids().size());
    }

    private record Deleted(List<UUID> ids, List<GuardrailTrainingRun> runs) {
    }

    @Override
    @Cacheable(name = GuardrailModelCheck.CACHE, key = "$workspaceId + '-' + $id", returnType = GuardrailModelCheck.class)
    public GuardrailModelCheck findForCheck(@NonNull String workspaceId, @NonNull UUID id) {
        return template.inTransaction(READ_ONLY, handle -> handle.attach(GuardrailModelDAO.class)
                .findById(id, workspaceId))
                .map(model -> GuardrailModelCheck.builder()
                        .id(model.id())
                        .prompt(model.config().prompt())
                        .servingRunId(model.servingRunId())
                        .build())
                .orElse(null);
    }

    @Override
    @CacheEvict(name = GuardrailModelCheck.CACHE, key = "$workspaceId + '-' + $id")
    public void evictCheck(@NonNull String workspaceId, @NonNull UUID id) {
        // The interceptor evicts the entry; there is nothing else to do.
    }

    /** The models with their serving and latest runs, read in one query. */
    private List<GuardrailModel> withRuns(List<GuardrailModel> models) {
        var runIds = models.stream()
                .flatMap(model -> Stream.of(model.servingRunId(), model.latestRunId()))
                .filter(Objects::nonNull)
                .distinct()
                .toList();
        var runsById = trainingService.findByIds(runIds).stream()
                .collect(Collectors.toMap(GuardrailTrainingRun::id, Function.identity()));
        return models.stream()
                .map(model -> model.toBuilder()
                        .servingRun(runsById.get(model.servingRunId()))
                        .latestRun(runsById.get(model.latestRunId()))
                        .build())
                .toList();
    }

    /** The config as stored: the server sets its version, whatever a request says. */
    private static GuardrailModelConfig versioned(GuardrailModelConfig config) {
        return config.toBuilder().version(GuardrailModelConfig.VERSION).build();
    }
}
