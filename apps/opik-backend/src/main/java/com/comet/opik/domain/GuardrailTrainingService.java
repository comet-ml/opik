package com.comet.opik.domain;

import com.comet.opik.api.GuardrailModelConfig;
import com.comet.opik.api.GuardrailTrainingRun;
import com.comet.opik.api.GuardrailTrainingRun.GuardrailTrainingRunPage;
import com.comet.opik.api.GuardrailTrainingRunStatus;
import com.comet.opik.api.error.ErrorMessage;
import com.comet.opik.infrastructure.GuardrailsTrainingConfig;
import com.comet.opik.infrastructure.InferenceConfig;
import com.comet.opik.infrastructure.auth.RequestContext;
import com.comet.opik.infrastructure.inference.InferenceClient;
import com.comet.opik.infrastructure.inference.InferenceErrorCode;
import com.comet.opik.infrastructure.inference.InferenceException;
import com.comet.opik.infrastructure.inference.TrainingRunRequest;
import com.comet.opik.infrastructure.inference.TrainingRunStatus;
import com.comet.opik.infrastructure.inference.TrainingRunView;
import com.comet.opik.utils.JsonUtils;
import com.fasterxml.jackson.databind.JsonNode;
import com.google.common.collect.Lists;
import com.google.inject.ImplementedBy;
import jakarta.inject.Inject;
import jakarta.inject.Provider;
import jakarta.inject.Singleton;
import jakarta.ws.rs.ClientErrorException;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.ServiceUnavailableException;
import jakarta.ws.rs.core.Response;
import lombok.NonNull;
import lombok.extern.slf4j.Slf4j;
import ru.vyarus.dropwizard.guice.module.yaml.bind.Config;
import ru.vyarus.guicey.jdbi3.tx.TransactionTemplate;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static com.comet.opik.infrastructure.db.TransactionTemplateAsync.READ_ONLY;
import static com.comet.opik.infrastructure.db.TransactionTemplateAsync.WRITE;

/**
 * The training runs of guardrail models, end to end: their rows in MySQL, the dataset each trains on in this
 * deployment's storage, their submission to opik-inference, and the poll that follows the runs in flight to their end
 * and records the outcome. The rows are written in the request's workspace; the poll reads runs across workspaces and
 * takes each run's workspace from its row. The row methods join a transaction their caller has open, so the models
 * service writes a model and its run together.
 * <p>
 * The boundary with opik-inference: this side sends only what its rows hold (the workspace as the tenant, the run id,
 * the labelled rows or where they are, the model's config) and learns everything from the run's view, which it
 * copies into the row (the status, the failure reason, the retryable flag, the metrics). Base model, recipe, time
 * limit, queueing, the training's own retries and where the adapter is written are opik-inference's; this side
 * never names or reads an adapter. One run is one training: training again after a failure is a new row,
 * attempt + 1, submitted as a new run on the same dataset.
 */
@ImplementedBy(GuardrailTrainingServiceImpl.class)
public interface GuardrailTrainingService {

    /**
     * The first attempt of a new training, QUEUED, in the caller's transaction. The run id is the caller's: its
     * dataset is stored under it before the row exists.
     */
    GuardrailTrainingRun create(UUID modelId, UUID runId, GuardrailTrainingRunMetadata.DatasetStats dataset);

    GuardrailTrainingRun get(UUID modelId, UUID runId);

    /** The model's runs, newest first. */
    GuardrailTrainingRunPage find(UUID modelId, int page, int size);

    List<GuardrailTrainingRun> findByIds(Collection<UUID> ids);

    Optional<GuardrailTrainingRun> findInFlight(UUID modelId);

    /**
     * Stores the validated training data under the run's dataset key, before the run's row exists, so a row is never
     * left without its file. 503 when the storage fails, with nothing created.
     */
    void storeDataset(UUID runId, byte[] dataset);

    /** Removes the dataset of a run whose row was not created after all; best effort. */
    void discardDataset(UUID runId);

    /**
     * The run's dataset as stored for the trainer, to be closed by the caller: an attempt after the first reads the
     * file of the attempt it trains on. 404 when the file is gone, 503 when storage could not be read.
     */
    InputStream dataset(GuardrailTrainingRun run);

    /**
     * Submits the run to opik-inference, with the model's config, which the trainer renders the adapter's question
     * from, and the run's rows as {@code guardrailsTraining.datasetTransport} sends them: in the submit itself, or
     * as the object opik-inference reads. Called once the row and the dataset are in place, outside any
     * transaction. A submit that fails leaves the run QUEUED: the poll submits it again with the same run id, which
     * opik-inference treats as the same run, so nothing trains twice. A submit opik-inference refuses for good,
     * with a code it marks as not retryable about the request, fails the run with its reason instead: a retrain is
     * the way on. A 401 is this deployment's credential, not an answer about the run, so it stays queued like a
     * transport failure.
     */
    void submit(UUID runId, GuardrailModelConfig config);

    /**
     * Cancels a run in flight: the row at once, then opik-inference, best effort. Cancelling a cancelled run again
     * does nothing; 404 for a run the model does not have, 409 for a run that has completed or failed.
     */
    void cancel(UUID modelId, UUID runId);

    /** Deletes the model's runs' rows, in the caller's transaction, and returns them for {@link #deleteFiles}. */
    List<GuardrailTrainingRun> deleteByModel(UUID modelId);

    /**
     * Deletes the runs' datasets and cancels the ones in flight on opik-inference. Best effort, once the rows are
     * gone: a file left behind is storage to clean, not state. The adapters are opik-inference's to keep or drop.
     */
    void deleteFiles(Collection<GuardrailTrainingRun> runs);

    /**
     * One poll of the runs in flight, by the poll job: reads their views from opik-inference in one status call per
     * {@code inference.limits.maxStatusRunIds} runs and writes what changed; submits again a QUEUED run opik-inference
     * does not know, fails as lost a RUNNING one it stopped reporting, both after the grace period; fails as not
     * accepted a QUEUED one opik-inference has not taken within {@code guardrailsTraining.acceptDeadline} of its
     * creation; and trains a retryable failure again as a new attempt. Returns how many runs moved: changed status, were submitted again or
     * failed as lost.
     */
    int poll();
}

@Slf4j
@Singleton
class GuardrailTrainingServiceImpl implements GuardrailTrainingService {

    private static final String RUN_NOT_FOUND = "Guardrail training run not found";
    static final String DATASET_NOT_FOUND = "Training run dataset not found";
    static final String STORAGE_UNAVAILABLE_MESSAGE = "Could not store the training data; retry later";
    static final String STORAGE_READ_UNAVAILABLE_MESSAGE = "Could not read the training data; retry later";
    static final String LOST_MESSAGE = "Lost by opik-inference: it stopped reporting the run";
    static final String FAILED_MESSAGE = "Failed on opik-inference";
    static final String REFUSED_MESSAGE = "Refused by opik-inference";
    static final String NOT_ACCEPTED_MESSAGE = "Not accepted by opik-inference within %s";
    /** Runs in flight read per poll: a bound, not a page, since runs in flight are a handful. */
    private static final int POLL_LIMIT = 5_000;

    private final @NonNull TransactionTemplate template;
    private final @NonNull Provider<RequestContext> requestContext;
    private final @NonNull IdGenerator idGenerator;
    private final @NonNull InferenceClient inferenceClient;
    private final @NonNull InferenceConfig inferenceConfig;
    private final @NonNull GuardrailTrainingStorage storage;
    private final @NonNull GuardrailsTrainingConfig config;
    // A provider: the models service depends on this one, and this one evicts the models' check cache.
    private final @NonNull Provider<GuardrailModelService> modelService;

    @Inject
    public GuardrailTrainingServiceImpl(@NonNull TransactionTemplate template,
            @NonNull Provider<RequestContext> requestContext, @NonNull IdGenerator idGenerator,
            @NonNull InferenceClient inferenceClient, @NonNull @Config("inference") InferenceConfig inferenceConfig,
            @NonNull GuardrailTrainingStorage storage,
            @NonNull @Config("guardrailsTraining") GuardrailsTrainingConfig config,
            @NonNull Provider<GuardrailModelService> modelService) {
        this.template = template;
        this.requestContext = requestContext;
        this.idGenerator = idGenerator;
        this.inferenceClient = inferenceClient;
        this.inferenceConfig = inferenceConfig;
        this.storage = storage;
        this.config = config;
        this.modelService = modelService;
    }

    @Override
    public GuardrailTrainingRun create(@NonNull UUID modelId, @NonNull UUID runId,
            @NonNull GuardrailTrainingRunMetadata.DatasetStats dataset) {
        String workspaceId = requestContext.get().getWorkspaceId();
        String userName = requestContext.get().getUserName();

        var run = template.inTransaction(WRITE, handle -> {
            var dao = handle.attach(GuardrailTrainingRunDAO.class);
            dao.insert(runId, modelId, workspaceId, 1,
                    JsonUtils.valueToTree(GuardrailTrainingRunMetadata.firstAttempt(runId, dataset)), userName);
            return dao.findById(runId, workspaceId).orElseThrow();
        });
        log.info("Created guardrail training run, id '{}', modelId '{}', workspaceId '{}'", runId, modelId,
                workspaceId);
        return run;
    }

    @Override
    public GuardrailTrainingRun get(@NonNull UUID modelId, @NonNull UUID runId) {
        String workspaceId = requestContext.get().getWorkspaceId();

        return template.inTransaction(READ_ONLY, handle -> handle.attach(GuardrailTrainingRunDAO.class)
                .findById(runId, workspaceId)
                .filter(run -> run.modelId().equals(modelId))
                .orElseThrow(() -> new NotFoundException(RUN_NOT_FOUND)));
    }

    @Override
    public GuardrailTrainingRunPage find(@NonNull UUID modelId, int page, int size) {
        String workspaceId = requestContext.get().getWorkspaceId();

        return template.inTransaction(READ_ONLY, handle -> {
            var dao = handle.attach(GuardrailTrainingRunDAO.class);
            var runs = dao.findByModel(modelId, workspaceId, size, (page - 1) * size);
            return GuardrailTrainingRunPage.builder()
                    .content(runs)
                    .page(page)
                    .size(runs.size())
                    .total(dao.countByModel(modelId, workspaceId))
                    .build();
        });
    }

    @Override
    public List<GuardrailTrainingRun> findByIds(@NonNull Collection<UUID> ids) {
        if (ids.isEmpty()) {
            return List.of();
        }
        String workspaceId = requestContext.get().getWorkspaceId();

        return template.inTransaction(READ_ONLY,
                handle -> handle.attach(GuardrailTrainingRunDAO.class).findByIds(ids, workspaceId));
    }

    @Override
    public Optional<GuardrailTrainingRun> findInFlight(@NonNull UUID modelId) {
        String workspaceId = requestContext.get().getWorkspaceId();

        return template.inTransaction(READ_ONLY,
                handle -> handle.attach(GuardrailTrainingRunDAO.class).findInFlight(modelId, workspaceId));
    }

    @Override
    public void storeDataset(@NonNull UUID runId, byte @NonNull [] dataset) {
        String workspaceId = requestContext.get().getWorkspaceId();
        try {
            storage.storeDataset(workspaceId, runId, dataset);
        } catch (RuntimeException exception) {
            log.error("Storing the training dataset failed, runId '{}', workspaceId '{}'", runId, workspaceId,
                    exception);
            throw new ServiceUnavailableException(STORAGE_UNAVAILABLE_MESSAGE, (Long) null, exception);
        }
    }

    @Override
    public InputStream dataset(@NonNull GuardrailTrainingRun run) {
        try {
            return storage.downloadDataset(run.workspaceId(), datasetRunId(run, metadata(run)));
        } catch (NotFoundException exception) {
            // Not the storage's message: the key is this side's business.
            throw new NotFoundException(DATASET_NOT_FOUND, exception);
        } catch (RuntimeException exception) {
            log.error("Reading the training dataset failed, runId '{}', workspaceId '{}'", run.id(),
                    run.workspaceId(), exception);
            throw new ServiceUnavailableException(STORAGE_READ_UNAVAILABLE_MESSAGE, (Long) null, exception);
        }
    }

    @Override
    public void discardDataset(@NonNull UUID runId) {
        String workspaceId = requestContext.get().getWorkspaceId();
        try {
            storage.deleteDataset(workspaceId, runId);
        } catch (RuntimeException exception) {
            log.warn("Could not discard the training dataset of a run that was not created, runId '{}', "
                    + "workspaceId '{}'", runId, workspaceId, exception);
        }
    }

    @Override
    public void submit(@NonNull UUID runId, @NonNull GuardrailModelConfig config) {
        String workspaceId = requestContext.get().getWorkspaceId();
        var run = template.inTransaction(READ_ONLY, handle -> handle.attach(GuardrailTrainingRunDAO.class)
                .findById(runId, workspaceId));
        if (run.isEmpty()) {
            // The model was deleted between the create and this submit: nothing to train.
            log.info("Guardrail training run is gone before its submit, nothing sent, runId '{}', workspaceId '{}'",
                    runId, workspaceId);
            return;
        }
        submit(run.get(), config, requestContext.get().getUserName());
    }

    @Override
    public void cancel(@NonNull UUID modelId, @NonNull UUID runId) {
        String workspaceId = requestContext.get().getWorkspaceId();
        String userName = requestContext.get().getUserName();

        int cancelled = template.inTransaction(WRITE, handle -> handle.attach(GuardrailTrainingRunDAO.class)
                .cancel(runId, modelId, workspaceId, "Cancelled by %s".formatted(userName), userName));
        if (cancelled > 0) {
            log.info("Cancelled guardrail training run, id '{}', modelId '{}', workspaceId '{}'", runId, modelId,
                    workspaceId);
            cancelOnInference(runId, workspaceId);
            return;
        }
        // Nothing written: the read tells a run the model does not have (404) from one already cancelled, which a
        // repeated cancel leaves as it is, and from one that completed or failed (409).
        if (get(modelId, runId).status() != GuardrailTrainingRunStatus.CANCELLED) {
            throw new ClientErrorException(Response.status(Response.Status.CONFLICT)
                    .entity(new ErrorMessage(List.of("Guardrail training run has already ended")))
                    .build());
        }
    }

    @Override
    public List<GuardrailTrainingRun> deleteByModel(@NonNull UUID modelId) {
        String workspaceId = requestContext.get().getWorkspaceId();

        var runs = template.inTransaction(WRITE, handle -> {
            var dao = handle.attach(GuardrailTrainingRunDAO.class);
            var found = dao.findAllByModel(modelId, workspaceId);
            dao.deleteByModel(modelId, workspaceId);
            return found;
        });
        log.info("Deleted guardrail training runs, modelId '{}', workspaceId '{}', count '{}'", modelId, workspaceId,
                runs.size());
        return runs;
    }

    @Override
    public void deleteFiles(@NonNull Collection<GuardrailTrainingRun> runs) {
        for (var run : runs) {
            // The adapter is opik-inference's: one call removes it, and cancels the run first if it still trains.
            deleteAdapterOnInference(run.id(), run.workspaceId());
            // Whatever became of the adapter: the dataset is this side's own file.
            try {
                storage.deleteDataset(run.workspaceId(), run.id());
            } catch (RuntimeException exception) {
                log.warn("Could not delete the dataset of guardrail training run, runId '{}', workspaceId '{}'",
                        run.id(), run.workspaceId(), exception);
            }
        }
    }

    @Override
    public int poll() {
        var runs = template.inTransaction(READ_ONLY,
                handle -> handle.attach(GuardrailTrainingRunDAO.class).findInFlight(POLL_LIMIT));
        if (runs.isEmpty()) {
            return 0;
        }
        Map<UUID, TrainingRunView> views = new HashMap<>();
        try {
            for (var group : Lists.partition(runs.stream().map(GuardrailTrainingRun::id).toList(),
                    inferenceConfig.getLimits().getMaxStatusRunIds())) {
                inferenceClient.getTrainingRuns(group, deadline()).block()
                        .forEach(view -> views.put(view.runId(), view));
            }
        } catch (InferenceException exception) {
            log.warn("Guardrail training runs status call failed, nothing written this poll, runs '{}', code '{}'",
                    runs.size(), exception.getCode(), exception);
            return 0;
        }
        var seenSince = Instant.now().minus(config.lostGracePeriod().toJavaDuration());
        var acceptedBy = Instant.now().minus(config.acceptDeadline().toJavaDuration());
        int written = 0;
        for (var run : runs) {
            try {
                var view = views.get(run.id());
                if (view != null) {
                    if (view.status() == TrainingRunStatus.UNKNOWN) {
                        // Reported, with a status this side does not know: left as it is, neither moved nor lost.
                        log.warn("Guardrail training run reported with an unknown status, left as it is, runId '{}', "
                                + "workspaceId '{}'", run.id(), run.workspaceId());
                        continue;
                    }
                    var status = apply(run, view, metadata(run), RequestContext.SYSTEM_USER);
                    // Written every poll, as the grace period counts from the row's last write; counted when it moved.
                    if (status.filter(moved -> moved != run.status()).isPresent()) {
                        written++;
                    }
                    if (status.filter(GuardrailTrainingRunStatus::isFinal).isPresent()) {
                        ended(run, status.get() == GuardrailTrainingRunStatus.FAILED
                                && Boolean.TRUE.equals(view.retryable()));
                    }
                } else if (run.lastUpdatedAt().isAfter(seenSince)) {
                    // Written within the grace period: a submit may be under way, or just failed and is tried again
                    // once the period has passed.
                    log.debug("Guardrail training run not reported yet, runId '{}'", run.id());
                } else if (run.status() == GuardrailTrainingRunStatus.QUEUED) {
                    if (metadata(run).submittedAt() == null && run.createdAt().isBefore(acceptedBy)) {
                        if (failNotAccepted(run)) {
                            written++;
                            ended(run, false);
                        }
                    } else if (resubmit(run)) {
                        written++;
                    }
                } else if (markLost(run)) {
                    written++;
                    ended(run, true);
                }
            } catch (RuntimeException exception) {
                log.error("Guardrail training runs poll failed on a run, runId '{}', workspaceId '{}'", run.id(),
                        run.workspaceId(), exception);
            }
        }
        return written;
    }

    /**
     * One submit of a QUEUED run; whether its row was written: accepted, with its view recorded, or refused for good
     * and failed.
     */
    private boolean submit(GuardrailTrainingRun run, GuardrailModelConfig config, String userName) {
        if (run.status() != GuardrailTrainingRunStatus.QUEUED) {
            return false;
        }
        var metadata = metadata(run);
        TrainingRunRequest request;
        try {
            request = request(run, metadata, config);
        } catch (NotFoundException exception) {
            // The rows are gone from storage, so no attempt of this run can be submitted: it fails here with a
            // reason of its own, and a retrain on a new upload is the way on.
            boolean failed = fail(run, DATASET_NOT_FOUND, false, userName);
            log.error("Guardrail training run has no dataset to submit, failed, runId '{}', workspaceId '{}'",
                    run.id(), run.workspaceId(), exception);
            return failed;
        } catch (RuntimeException exception) {
            // Reading them failed: a failure of the moment, like a transport one below. The run stays queued and
            // the poll submits it again once the grace period has passed.
            log.warn("Could not read the training dataset to submit, the run stays queued, runId '{}', "
                    + "workspaceId '{}'", run.id(), run.workspaceId(), exception);
            return false;
        }
        TrainingRunView view;
        try {
            view = inferenceClient.submitTrainingRun(request, deadline()).block();
        } catch (InferenceException exception) {
            if (exception.isRefusal()) {
                return refuse(run, exception, userName);
            }
            // Not the service's answer about this run: a failure of the moment, a credential this deployment has to
            // fix, or this side's own verdict. It stays queued, and the poll submits it again under the same id once
            // the grace period has passed.
            log.warn("Submitting guardrail training run failed, it stays queued for the poll, runId '{}', "
                    + "workspaceId '{}', code '{}'", run.id(), run.workspaceId(), exception.getCode(), exception);
            return false;
        }
        if (view == null || !run.id().equals(view.runId())) {
            log.error("opik-inference answered a submit with another run, runId '{}', answered '{}'", run.id(),
                    view == null ? null : view.runId());
            return false;
        }
        if (view.status() == TrainingRunStatus.UNKNOWN) {
            // Taken, with a status this side does not know: the row stays QUEUED, and the poll follows the run.
            log.warn("opik-inference answered a submit with an unknown status, the run stays queued, runId '{}', "
                    + "workspaceId '{}'", run.id(), run.workspaceId());
            return false;
        }
        log.info("Submitted guardrail training run, runId '{}', workspaceId '{}', attempt '{}', status '{}'", run.id(),
                run.workspaceId(), run.attempt(), view.status());
        var submitted = metadata.toBuilder()
                .submittedAt(Optional.ofNullable(metadata.submittedAt()).orElse(Instant.now()))
                .build();
        if (apply(run, view, submitted, userName).isEmpty()) {
            // The row ended, or its model was deleted, while the submit was in flight: opik-inference now holds a
            // run nobody follows, so it is told to stop. Checked after the call rather than under the model row's
            // lock, which no HTTP call may hold.
            cancelOnInference(run.id(), run.workspaceId());
        }
        return true;
    }

    /**
     * The submit's body, with the run's rows where {@code guardrailsTraining.datasetTransport} puts them: INLINE
     * carries them, read back from the file this side stored, so opik-inference reads no storage of this
     * deployment's; S3_URI names that file instead, and opik-inference must be allowed to read it. An attempt after
     * the first trains on the file of the attempt it retries.
     *
     * @throws NotFoundException from INLINE when the file is gone
     */
    private TrainingRunRequest request(GuardrailTrainingRun run, GuardrailTrainingRunMetadata metadata,
            GuardrailModelConfig modelConfig) {
        var datasetRunId = datasetRunId(run, metadata);
        var request = TrainingRunRequest.builder()
                .orgId(run.workspaceId())
                .runId(run.id())
                // The prompt as the checks ask it, so the adapter learns the question it will be asked.
                .question(GuardrailQuestions.custom(modelConfig.prompt()));
        return switch (config.datasetTransport()) {
            case INLINE -> request.dataset(rows(run.workspaceId(), datasetRunId)).build();
            case S3_URI -> request.datasetUri(storage.datasetUri(run.workspaceId(), datasetRunId)).build();
        };
    }

    /** The stored file's rows, one per line, as the validator wrote them: whatever a row carried travels with it. */
    private List<JsonNode> rows(String workspaceId, UUID datasetRunId) {
        try (var file = storage.downloadDataset(workspaceId, datasetRunId);
                var lines = new BufferedReader(new InputStreamReader(file, StandardCharsets.UTF_8))) {
            var rows = new ArrayList<JsonNode>();
            String line;
            for (int number = 1; (line = lines.readLine()) != null; number++) {
                rows.add(row(line, number));
            }
            return rows;
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }

    /**
     * One stored line as its row. A line that does not parse, which the validator does not write, fails with the
     * line's number and nothing of the line, and with no cause: a parser names the text it choked on in its
     * message, and these lines are the member's own data.
     */
    private static JsonNode row(String line, int number) {
        try {
            return JsonUtils.getJsonNodeFromString(line);
        } catch (RuntimeException exception) {
            throw new IllegalStateException("the stored training dataset is not one row per line, line " + number);
        }
    }

    /**
     * A submit opik-inference refused for good: the run fails with the cell's reason and is not submitted again, since
     * the same request would be refused again. The reason is on the run for the caller, and a retrain is the way on.
     */
    private boolean refuse(GuardrailTrainingRun run, InferenceException exception, String userName) {
        var message = Optional.ofNullable(exception.getServiceMessage())
                .filter(reason -> !reason.isBlank())
                .map(reason -> "%s: %s".formatted(REFUSED_MESSAGE, reason))
                .orElseGet(() -> "%s, code '%s'".formatted(REFUSED_MESSAGE, exception.getCode()));
        boolean written = fail(run, message, false, userName);
        log.warn("Guardrail training run refused by opik-inference, failed, runId '{}', workspaceId '{}', code '{}'",
                run.id(), run.workspaceId(), exception.getCode(), exception);
        return written;
    }

    /** The row failed from in flight, with the message for the caller and whether a retry may redo the training. */
    private boolean fail(GuardrailTrainingRun run, String message, boolean retryable, String userName) {
        var metadata = metadata(run).toBuilder().retryable(retryable).build();
        int written = template.inTransaction(WRITE, handle -> handle.attach(GuardrailTrainingRunDAO.class)
                .updateInFlight(run.id(), run.workspaceId(), GuardrailTrainingRunStatus.FAILED, message,
                        JsonUtils.valueToTree(metadata), true, null, userName));
        return written > 0;
    }

    /**
     * Writes what the view says onto the run's row, from in flight only: the status it reached, the failure reason as
     * its message, and the rest of the view in the metadata. Empty when the row had already ended here, cancelled for
     * one, and was left as it was. The view's status is one this side knows: the callers skip an UNKNOWN one.
     */
    private Optional<GuardrailTrainingRunStatus> apply(GuardrailTrainingRun run, TrainingRunView view,
            GuardrailTrainingRunMetadata metadata, String userName) {
        var status = GuardrailTrainingRunStatus.valueOf(view.status().name());
        var updated = metadata.toBuilder()
                .detail(view.detail())
                .retryable(view.retryable())
                .startedAt(view.startedAt())
                .epochsCompleted(view.epochsCompleted())
                .partial(view.partial())
                .metrics(view.metrics())
                .build();
        String statusMessage = switch (status) {
            case FAILED -> Optional.ofNullable(view.failureReason()).orElse(FAILED_MESSAGE);
            case CANCELLED -> Optional.ofNullable(view.detail()).orElse("Cancelled on opik-inference");
            default -> null;
        };
        int written = template.inTransaction(WRITE, handle -> handle.attach(GuardrailTrainingRunDAO.class)
                .updateInFlight(run.id(), run.workspaceId(), status, statusMessage, JsonUtils.valueToTree(updated),
                        status.isFinal(), view.finishedAt(), userName));
        if (written == 0) {
            log.info("Guardrail training run had already ended here, its view is ignored, runId '{}', view '{}'",
                    run.id(), view.status());
            return Optional.empty();
        }
        if (status == GuardrailTrainingRunStatus.COMPLETED) {
            // The model's serving run changed: the next check with the model reads it anew.
            modelService.get().evictCheck(run.workspaceId(), run.modelId());
            log.info("Guardrail training run completed, runId '{}', modelId '{}', workspaceId '{}'", run.id(),
                    run.modelId(), run.workspaceId());
        } else if (status.isFinal()) {
            log.info("Guardrail training run ended, runId '{}', modelId '{}', workspaceId '{}', status '{}', "
                    + "message '{}'", run.id(), run.modelId(), run.workspaceId(), status, statusMessage);
        }
        return Optional.of(status);
    }

    /** A QUEUED run opik-inference does not know, submitted again under the same run id. */
    private boolean resubmit(GuardrailTrainingRun run) {
        var config = template.inTransaction(READ_ONLY, handle -> handle.attach(GuardrailModelDAO.class)
                .findById(run.modelId(), run.workspaceId()))
                .map(model -> model.config());
        if (config.isEmpty()) {
            log.warn("Guardrail training run queued for a model that is gone, left as it is, runId '{}', modelId '{}'",
                    run.id(), run.modelId());
            return false;
        }
        log.info("Submitting guardrail training run again, runId '{}', workspaceId '{}'", run.id(), run.workspaceId());
        return submit(run, config.get(), RequestContext.SYSTEM_USER);
    }

    /**
     * A QUEUED run opik-inference has not accepted within the accept deadline of its creation: failed for good, so the
     * model can be trained again once whatever kept the run out, this deployment's fault, is fixed.
     */
    private boolean failNotAccepted(GuardrailTrainingRun run) {
        boolean written = fail(run, NOT_ACCEPTED_MESSAGE.formatted(config.acceptDeadline()), false,
                RequestContext.SYSTEM_USER);
        if (written) {
            log.warn("Guardrail training run not accepted by opik-inference within '{}', failed, runId '{}', "
                    + "modelId '{}', workspaceId '{}'", config.acceptDeadline(), run.id(), run.modelId(),
                    run.workspaceId());
        }
        return written;
    }

    /** A RUNNING run opik-inference stopped reporting past the grace period: failed as lost, which a retry may redo. */
    private boolean markLost(GuardrailTrainingRun run) {
        boolean written = fail(run, LOST_MESSAGE, true, RequestContext.SYSTEM_USER);
        if (written) {
            log.warn(
                    "Guardrail training run lost by opik-inference, failed, runId '{}', modelId '{}', workspaceId '{}'",
                    run.id(), run.modelId(), run.workspaceId());
        }
        return written;
    }

    /**
     * A run that ended on this side's row: trained again as a new attempt on the same dataset when its failure may be
     * retried and an attempt is left. Its dataset stays either way, for people to download, until the model goes.
     */
    private void ended(GuardrailTrainingRun run, boolean retryable) {
        if (retryable) {
            retry(run);
        }
    }

    /**
     * Trains again as a new attempt on the failed run's dataset, while attempts are left and the model exists with no
     * run in flight. Under the model row's lock, as a retrain, so one run is in flight per model.
     */
    private boolean retry(GuardrailTrainingRun failed) {
        if (failed.attempt() >= config.maxAttempts()) {
            log.info("Guardrail training run failed with no attempt left, runId '{}', attempt '{}', maxAttempts '{}'",
                    failed.id(), failed.attempt(), config.maxAttempts());
            return false;
        }
        var runId = idGenerator.generateId();
        var metadata = GuardrailTrainingRunMetadata.builder()
                .layout(GuardrailTrainingRunMetadata.LAYOUT)
                .datasetRunId(datasetRunId(failed, metadata(failed)))
                .dataset(metadata(failed).dataset())
                .build();
        var next = template.inTransaction(WRITE, handle -> {
            var models = handle.attach(GuardrailModelDAO.class);
            if (models.lock(failed.modelId(), failed.workspaceId()).isEmpty()) {
                return null;
            }
            var dao = handle.attach(GuardrailTrainingRunDAO.class);
            if (dao.findInFlight(failed.modelId(), failed.workspaceId()).isPresent()) {
                return null;
            }
            dao.insert(runId, failed.modelId(), failed.workspaceId(), failed.attempt() + 1,
                    JsonUtils.valueToTree(metadata), RequestContext.SYSTEM_USER);
            var config = models.findById(failed.modelId(), failed.workspaceId()).orElseThrow().config();
            return new Attempt(dao.findById(runId, failed.workspaceId()).orElseThrow(), config);
        });
        if (next == null) {
            log.info("Guardrail training run not retried: the model is gone or has a run in flight, runId '{}', "
                    + "modelId '{}'", failed.id(), failed.modelId());
            return false;
        }
        log.info("Retrying guardrail training, failed runId '{}', new runId '{}', attempt '{}', modelId '{}', "
                + "workspaceId '{}'", failed.id(), runId, failed.attempt() + 1, failed.modelId(),
                failed.workspaceId());
        submit(next.run(), next.config(), RequestContext.SYSTEM_USER);
        return true;
    }

    /** Tells opik-inference, best effort: a run it never had, or let expire, is a 404 and nothing more to do. */
    private void cancelOnInference(UUID runId, String workspaceId) {
        try {
            inferenceClient.cancelTrainingRun(runId, deadline()).block();
        } catch (InferenceException exception) {
            if (InferenceErrorCode.NOT_FOUND.getValue().equals(exception.getCode())) {
                log.debug("opik-inference does not have the cancelled guardrail training run, runId '{}'", runId);
                return;
            }
            // The row is cancelled and stays so whatever the view says later; opik-inference trains on for nothing.
            log.warn("Cancelling guardrail training run on opik-inference failed, runId '{}', workspaceId '{}', "
                    + "code '{}'", runId, workspaceId, exception.getCode(), exception);
        }
    }

    /** Tells opik-inference to remove the run's adapter, best effort: a folder left behind is storage, not state. */
    private void deleteAdapterOnInference(UUID runId, String workspaceId) {
        try {
            var deleted = inferenceClient.deleteTrainingRunAdapter(runId, deadline()).block();
            if (deleted != null && deleted.files() > 0) {
                log.info("Deleted the adapter of guardrail training run on opik-inference, runId '{}', "
                        + "workspaceId '{}', files '{}'", runId, workspaceId, deleted.files());
            }
        } catch (InferenceException exception) {
            log.warn("Deleting the adapter of guardrail training run on opik-inference failed, runId '{}', "
                    + "workspaceId '{}', code '{}'", runId, workspaceId, exception.getCode(), exception);
        }
    }

    private Instant deadline() {
        return Instant.now().plus(config.callDeadline().toJavaDuration());
    }

    private static GuardrailTrainingRunMetadata metadata(GuardrailTrainingRun run) {
        return run.metadata() == null || run.metadata().isNull()
                ? GuardrailTrainingRunMetadata.builder().build()
                : JsonUtils.treeToValue(run.metadata(), GuardrailTrainingRunMetadata.class);
    }

    /** The run whose dataset key the run trains on: a row written before the metadata named one trains on its own. */
    private static UUID datasetRunId(GuardrailTrainingRun run, GuardrailTrainingRunMetadata metadata) {
        return Optional.ofNullable(metadata.datasetRunId()).orElse(run.id());
    }

    private record Attempt(GuardrailTrainingRun run, GuardrailModelConfig config) {
    }
}
