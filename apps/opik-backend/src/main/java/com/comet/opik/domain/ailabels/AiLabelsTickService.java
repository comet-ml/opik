package com.comet.opik.domain.ailabels;

import com.comet.opik.domain.ailabels.AiLabelItemPlan.JobKey;
import com.comet.opik.domain.ailabels.AiLabelSweepDAO.Candidate;
import com.comet.opik.domain.ailabels.AiLabelSweepDAO.SweepTask;
import com.comet.opik.domain.topics.TopicVectorsDAO;
import com.comet.opik.domain.topics.TraceTopicsDAO;
import com.comet.opik.infrastructure.AiLabelsConfig;
import com.comet.opik.infrastructure.InferenceConfig;
import com.comet.opik.infrastructure.auth.RequestContext;
import com.comet.opik.infrastructure.inference.BatchSubmitResponse;
import com.comet.opik.infrastructure.inference.InferenceClient;
import com.comet.opik.infrastructure.inference.InferenceErrorCode;
import com.comet.opik.infrastructure.inference.InferenceException;
import com.comet.opik.infrastructure.inference.JobView;
import com.comet.opik.infrastructure.inference.Usage;
import com.comet.opik.infrastructure.lock.LockService;
import com.comet.opik.infrastructure.metrics.ErrorMetricsResolver;
import com.comet.opik.utils.Offload;
import com.google.common.collect.Lists;
import io.opentelemetry.api.GlobalOpenTelemetry;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.metrics.DoubleHistogram;
import io.opentelemetry.api.metrics.LongCounter;
import io.opentelemetry.api.metrics.LongHistogram;
import io.opentelemetry.api.metrics.ObservableLongMeasurement;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import jakarta.ws.rs.core.Response;
import lombok.NonNull;
import lombok.extern.slf4j.Slf4j;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;
import ru.vyarus.dropwizard.guice.module.yaml.bind.Config;
import ru.vyarus.guicey.jdbi3.tx.TransactionTemplate;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.function.ToLongFunction;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static com.comet.opik.infrastructure.FilterUtils.ANALYTICS_DELETE_BATCH_SIZE;
import static com.comet.opik.infrastructure.db.TransactionTemplateAsync.READ_ONLY;
import static com.comet.opik.infrastructure.db.TransactionTemplateAsync.WRITE;
import static com.comet.opik.infrastructure.lock.LockService.Lock;
import static io.opentelemetry.api.common.AttributeKey.stringKey;

/**
 * One ai-labels tick (design §6, spec 10): poll every in-flight job in one call and load the finished ones, sweep, then
 * submit within the global in-flight budget in shuffled turns across workspaces. Runs on the leader only.
 *
 * <p>The leader can change between ticks, so nothing a later tick relies on is kept in memory: in-flight work is in
 * MySQL, candidates are submitted in the tick that swept them (the next sweep finds whatever is left), and the sweep,
 * health and housekeeping cadences are cluster-wide locks held until they expire. Only the per-workspace 429 backoff is
 * local, and losing it costs at most one more 429.
 *
 * <p>No tick outlives the leader lease, so two pods never run one at once: every opik-inference call stops at its
 * phase's deadline, and once a submit fails with the service down (5xx or timeout) the tick starts no other one. Turns
 * stop at the tick budget; the jobs they filled may still be sent, in parallel, for one read timeout past it.
 */
@Slf4j
@Singleton
public class AiLabelsTickService {

    static final String JOB_LOST = "job_lost";
    static final String RENDER_OVER_BUDGET = "render_over_budget";
    static final String RENDER_ERROR = "render_error";
    static final String MISSING_RESULT = "missing_result";
    static final String ITEM_TOO_LARGE = "item_too_large";
    static final String OVER_BUDGET_LEVEL = "over_budget";

    // Shares of the tick budget at which each phase stops starting work: loading, then the sweep. Submit takes the rest.
    private static final double LOAD_SHARE = 0.4;
    private static final double SWEEP_SHARE = 0.7;

    private static final Duration DEFAULT_THROTTLE_BACKOFF = Duration.ofSeconds(30);
    private static final Duration LOADED_JOB_RETENTION = Duration.ofDays(7);
    private static final Duration HOUSEKEEPING_INTERVAL = Duration.ofDays(1);
    /** The user the deletes of {@link #dropDeleted} log as. */
    private static final String DELETE_USER = "ai-labels";
    // Headroom for the request envelope around the items when filling a job up to maxJobBytes.
    private static final long JOB_ENVELOPE_BYTES = 4_096;

    private static final Lock SWEEP_LOCK = new Lock("ai_labels:sweep");
    private static final Lock HEALTH_LOCK = new Lock("ai_labels:health");
    private static final Lock HOUSEKEEPING_LOCK = new Lock("ai_labels:housekeeping");

    private final AiLabelsConfig config;
    private final InferenceConfig inference;
    private final TransactionTemplate template;
    private final InferenceClient client;
    private final LockService lockService;
    private final AiLabelSweepService sweepService;
    private final AiLabelTaskRegistry registry;
    private final AiLabelRenderer renderer;
    private final AiLabelItemBuilder itemBuilder;
    private final AiLabelResultMapper resultMapper;
    private final AiLabelStatusDAO statusDAO;
    private final AiLabelsDAO labelsDAO;
    private final TopicVectorsDAO topicVectorsDAO;
    private final TraceTopicsDAO traceTopicsDAO;

    // The throttle and the gauges' freshness read the clock: the tick's deadlines are measured from its own start.
    private final Clock clock;
    private final Map<String, Instant> throttledUntil = new ConcurrentHashMap<>();
    // Like the sweep and the jobs below, exported only while fresh, so a pod that lost the leader lock stops reporting.
    private final FreshSnapshot<Long> inFlightBytes;
    private long sweeps;
    // What the latest sweep saw, for the tick's dashboard: one immutable record, assigned once per sweep after all of
    // it is known, so a scrape never mixes two sweeps. Null until the first sweep, so its gauges report nothing rather
    // than a sweep of 0 buckets that never happened. A tick that skips the sweep (budget full, or not due on this pod)
    // keeps its value, and keeps it fresh, so the gauges describe the latest sweep while this pod is still ticking.
    private final FreshSnapshot<SweepObservation> lastSweep;

    /** What one sweep found: its candidates, the workspaces they span, and the buckets swept before its deadline. */
    record SweepObservation(long candidates, long workspaces, long bucketsReached) {
    }

    // The open jobs (submitted, not yet loaded) as this pod last knew them: one immutable record, assigned whenever the
    // tick changes the set (a poll, the loads it wrote, an accepted submit), so a scrape never pairs one moment's count
    // with another's oldest. Null until the first poll, so the gauges report nothing on a pod that never ticked.
    private final FreshSnapshot<JobsObservation> lastJobs;

    /** The open jobs at one moment: how many, and when the oldest was submitted (null with none open). */
    record JobsObservation(long open, Instant oldestSubmittedAt) {

        static final JobsObservation NONE = new JobsObservation(0, null);

        static JobsObservation of(List<AiLabelJob> open) {
            return new JobsObservation(open.size(),
                    open.stream().map(AiLabelJob::submittedAt).min(Instant::compareTo).orElse(null));
        }

        JobsObservation plus(Instant submittedAt) {
            return new JobsObservation(open + 1,
                    oldestSubmittedAt == null || submittedAt.isBefore(oldestSubmittedAt)
                            ? submittedAt
                            : oldestSubmittedAt);
        }

        /** The oldest open job's age at {@code now}, in seconds; 0 with none open. */
        double oldestOpenSeconds(Instant now) {
            return oldestSubmittedAt == null ? 0 : Duration.between(oldestSubmittedAt, now).toMillis() / 1_000.0;
        }
    }

    private final LongCounter jobsSubmitted;
    private final LongCounter itemsSubmitted;
    private final LongCounter itemsDone;
    private final LongCounter itemsFailed;
    private final LongCounter itemsSkipped;
    private final LongCounter throttled;
    private final LongCounter rejected;
    private final LongCounter orphanSuspected;
    private final LongCounter sweepOverrun;
    private final LongCounter compactionLevels;
    private final LongCounter tracesRendered;
    private final LongCounter tracesAdmitted;
    private final LongHistogram renderedBytes;
    private final LongHistogram inputTokens;
    private final LongHistogram outputTokens;
    private final LongHistogram historyTurns;
    private final LongHistogram historyBytes;
    private final DoubleHistogram jobAge;
    private final DoubleHistogram phaseDuration;
    private final DoubleHistogram renderDuration;

    @Inject
    public AiLabelsTickService(@NonNull @Config("aiLabels") AiLabelsConfig config,
            @NonNull @Config("inference") InferenceConfig inference,
            @NonNull TransactionTemplate template, @NonNull InferenceClient client,
            @NonNull LockService lockService, @NonNull AiLabelSweepService sweepService,
            @NonNull AiLabelTaskRegistry registry, @NonNull AiLabelRenderer renderer,
            @NonNull AiLabelItemBuilder itemBuilder, @NonNull AiLabelResultMapper resultMapper,
            @NonNull AiLabelStatusDAO statusDAO, @NonNull AiLabelsDAO labelsDAO,
            @NonNull TopicVectorsDAO topicVectorsDAO, @NonNull TraceTopicsDAO traceTopicsDAO) {
        this(config, inference, template, client, lockService, sweepService, registry, renderer, itemBuilder,
                resultMapper, statusDAO, labelsDAO, topicVectorsDAO, traceTopicsDAO, Clock.systemUTC());
    }

    AiLabelsTickService(@NonNull AiLabelsConfig config, @NonNull InferenceConfig inference,
            @NonNull TransactionTemplate template,
            @NonNull InferenceClient client, @NonNull LockService lockService,
            @NonNull AiLabelSweepService sweepService, @NonNull AiLabelTaskRegistry registry,
            @NonNull AiLabelRenderer renderer, @NonNull AiLabelItemBuilder itemBuilder,
            @NonNull AiLabelResultMapper resultMapper, @NonNull AiLabelStatusDAO statusDAO,
            @NonNull AiLabelsDAO labelsDAO, @NonNull TopicVectorsDAO topicVectorsDAO,
            @NonNull TraceTopicsDAO traceTopicsDAO, @NonNull Clock clock) {
        this.config = config;
        this.inference = inference;
        this.template = template;
        this.client = client;
        this.lockService = lockService;
        this.sweepService = sweepService;
        this.registry = registry;
        this.renderer = renderer;
        this.itemBuilder = itemBuilder;
        this.resultMapper = resultMapper;
        this.statusDAO = statusDAO;
        this.labelsDAO = labelsDAO;
        this.topicVectorsDAO = topicVectorsDAO;
        this.traceTopicsDAO = traceTopicsDAO;
        this.clock = clock;
        Supplier<Duration> tickInterval = () -> config.getTickInterval().toJavaDuration();
        this.inFlightBytes = new FreshSnapshot<>(clock, tickInterval);
        this.lastJobs = new FreshSnapshot<>(clock, tickInterval);
        // A sweep runs at most once a tick, and no more often than sweepInterval.
        this.lastSweep = new FreshSnapshot<>(clock, () -> Collections.max(
                List.of(tickInterval.get(), config.getSweepInterval().toJavaDuration())));

        var meter = GlobalOpenTelemetry.get().getMeter("opik.ai_labels");
        meter.gaugeBuilder("ai_labels.budget.in_flight").ofLongs().setUnit("By")
                .setDescription("Cost of submitted, not yet loaded, jobs")
                .buildWithCallback(measurement -> inFlightBytes.fresh().ifPresent(measurement::record));
        meter.gaugeBuilder("ai_labels.budget.limit").ofLongs().setUnit("By")
                .setDescription("The global in-flight budget")
                .buildWithCallback(measurement -> measurement.record(config.getBudgetBytes()));
        meter.gaugeBuilder("ai_labels.tick.interval_seconds").setUnit("s")
                .setDescription("How often the leader ticks")
                .buildWithCallback(measurement -> measurement.record(config.getTickInterval().toMilliseconds() / 1e3));
        meter.gaugeBuilder("ai_labels.tick.budget_seconds").setUnit("s")
                .setDescription(
                        "The time a tick may use: loading stops starting work at %.0f%% of it, the sweep at %.0f%%"
                                .formatted(LOAD_SHARE * 100, SWEEP_SHARE * 100))
                .buildWithCallback(measurement -> measurement.record(config.getTickBudget().toMilliseconds() / 1e3));
        meter.gaugeBuilder("ai_labels.tick.workspaces").ofLongs()
                .setDescription("Workspaces with candidates in the latest sweep")
                .buildWithCallback(measurement -> observed(measurement, SweepObservation::workspaces));
        meter.gaugeBuilder("ai_labels.sweep.candidates").ofLongs()
                .setDescription("Traces the latest sweep found to label")
                .buildWithCallback(measurement -> observed(measurement, SweepObservation::candidates));
        meter.gaugeBuilder("ai_labels.sweep.buckets_reached").ofLongs()
                .setDescription(
                        "Buckets the latest sweep swept before its deadline; under ai_labels.sweep.buckets, it overran")
                .buildWithCallback(measurement -> observed(measurement, SweepObservation::bucketsReached));
        meter.gaugeBuilder("ai_labels.jobs.open").ofLongs()
                .setDescription("Jobs submitted to opik-inference whose results are not yet loaded")
                .buildWithCallback(measurement -> lastJobs.fresh().ifPresent(jobs -> measurement.record(jobs.open())));
        meter.gaugeBuilder("ai_labels.jobs.oldest_open_seconds").setUnit("s")
                .setDescription("Age of the oldest open job, from its submit to now; 0 with none open")
                .buildWithCallback(measurement -> lastJobs.fresh()
                        .ifPresent(jobs -> measurement.record(jobs.oldestOpenSeconds(clock.instant()))));
        this.jobsSubmitted = meter.counterBuilder("ai_labels.jobs.submitted")
                .setDescription("Jobs opik-inference accepted and the tick recorded as open")
                .build();
        this.itemsSubmitted = meter.counterBuilder("ai_labels.items.submitted").build();
        this.itemsDone = meter.counterBuilder("ai_labels.items.done").build();
        this.itemsFailed = meter.counterBuilder("ai_labels.items.failed").build();
        this.itemsSkipped = meter.counterBuilder("ai_labels.items.skipped")
                .setDescription("(trace, task) pairs never submitted because the trace has nothing to label, by reason")
                .build();
        this.throttled = meter.counterBuilder("ai_labels.submit.throttled").build();
        this.rejected = meter.counterBuilder("ai_labels.submit.rejected")
                .setDescription("Submits rejected with 400: a renderer or task bug")
                .build();
        this.orphanSuspected = meter.counterBuilder("ai_labels.submit.orphan_suspected")
                .setDescription("Jobs accepted after the leader's lease ran out")
                .build();
        this.sweepOverrun = meter.counterBuilder("ai_labels.sweep.overrun")
                .setDescription("Sweeps that ran out of time before every bucket was swept")
                .build();
        this.compactionLevels = meter.counterBuilder("ai_labels.render.compaction_level").build();
        this.tracesRendered = meter.counterBuilder("ai_labels.render.traces")
                .setDescription("Traces rendered by submit turns; compare with ai_labels.submit.traces")
                .build();
        this.tracesAdmitted = meter.counterBuilder("ai_labels.submit.traces")
                .setDescription("Rendered traces admitted to the budget")
                .build();
        this.renderedBytes = meter.histogramBuilder("ai_labels.render.bytes").ofLongs().setUnit("By").build();
        this.inputTokens = meter.histogramBuilder("ai_labels.items.input_tokens").ofLongs().setUnit("{token}")
                .setDescription("Input tokens opik-inference ran per item, cache hits excluded")
                .build();
        this.outputTokens = meter.histogramBuilder("ai_labels.items.output_tokens").ofLongs().setUnit("{token}")
                .setDescription("Output tokens opik-inference generated per item, cache hits excluded")
                .build();
        this.historyTurns = meter.histogramBuilder("ai_labels.render.history_turns").ofLongs()
                .setDescription("Earlier turns left in a fitted history")
                .build();
        this.historyBytes = meter.histogramBuilder("ai_labels.render.history_bytes").ofLongs().setUnit("By").build();
        this.jobAge = meter.histogramBuilder("ai_labels.jobs.age_seconds").setUnit("s").build();
        this.phaseDuration = meter.histogramBuilder("ai_labels.tick.phase_seconds").setUnit("s")
                .setDescription("Duration of each tick phase: load, sweep, submit")
                .build();
        this.renderDuration = meter.histogramBuilder("ai_labels.render.duration_seconds").setUnit("s")
                .setDescription("Wall time to read and render one chunk, by outcome: ok or one_at_a_time")
                .build();
    }

    /**
     * How long the leader lock must last: the tick budget, plus whichever runs longer past its end, a sweep query that
     * started just before it or the sends of the jobs its turns filled.
     */
    public Duration leaderLease() {
        var sweep = config.getSweep().getMaxExecutionTime().toJavaDuration();
        var send = inference.getReadTimeout().toJavaDuration();
        return config.getTickBudget().toJavaDuration()
                .plus(sweep.compareTo(send) >= 0 ? sweep : send)
                .plusSeconds(5);
    }

    public void tick(@NonNull Instant start) {
        // This pod is ticking: a sweep it ran stays current while it skips the next ones (a full budget, say).
        lastSweep.keepFresh();
        var budget = config.getTickBudget().toJavaDuration();
        timed("load", () -> pollAndLoad(start.plus(share(budget, LOAD_SHARE)), start.plus(budget)));

        var tasks = registry.tasks();
        if (tasks.isEmpty()) {
            return;
        }
        var sweepTasks = tasks.stream().map(SweepTask::of).toList();
        long free = freeBudget();
        // With no room for even one item, a sweep would only find traces that can't go out.
        if (free >= config.getMinItemBytes()) {
            var candidates = whenDue(SWEEP_LOCK, config.getSweepInterval().toJavaDuration(),
                    () -> timed("sweep", () -> sweep(sweepTasks, start.plus(share(budget, SWEEP_SHARE)))))
                    .orElse(List.of());
            timed("submit", () -> submit(candidates, tasks, free, start, start.plus(budget)));
        }
        // After submitting, so the health query never eats the time this sweep's candidates need.
        whenDue(HEALTH_LOCK, config.getHealthInterval().toJavaDuration(),
                () -> sweepService.refreshHealth(sweepService.buckets(), sweepTasks).block());
        whenDue(HOUSEKEEPING_LOCK, HOUSEKEEPING_INTERVAL, this::deleteLoadedJobs);
    }

    private static Duration share(Duration budget, double share) {
        return Duration.ofMillis((long) (budget.toMillis() * share));
    }

    private <T> T timed(String phase, Supplier<T> action) {
        long start = System.nanoTime();
        try {
            return action.get();
        } finally {
            phaseDuration.record((System.nanoTime() - start) / 1e9, Attributes.of(stringKey("phase"), phase));
        }
    }

    private void timed(String phase, Runnable action) {
        timed(phase, () -> {
            action.run();
            return null;
        });
    }

    /** Runs {@code action} only if no pod has run it within {@code interval}. */
    private <T> Optional<T> whenDue(Lock lock, Duration interval, Supplier<T> action) {
        return Optional.ofNullable(lockService.bestEffortLock(lock, Mono.fromSupplier(action), Mono.empty(), interval,
                Duration.ZERO, true).block());
    }

    // --- 1. Poll and load ---

    /**
     * Polls every submitted job in groups of up to 1,000 per call, then loads the finished ones and the lost ones (left
     * out of the response) until {@code deadline} or {@code loadMaxRows}. Their rows are written as one insert per
     * table, and only then are the jobs marked loaded, so a crash in between means they load again. The check of the
     * written rows for deleted traces starts no query after {@code tickEnd}, and caps each query's time limit at the
     * time left. It is bounded by the tick's end and not by the sweep's share, so on a slow ClickHouse it can take the
     * time this tick's sweep and submit would use. That is accepted: a job the check did not reach stays submitted,
     * keeps its bytes in flight and loads again next tick, which costs the next tick more than a sweep that starts one
     * tick late.
     */
    void pollAndLoad(Instant deadline, Instant tickEnd) {
        var jobs = template.inTransaction(READ_ONLY, handle -> handle.attach(AiLabelJobDAO.class).submitted());
        // Before loading, so a status call that fails still reports them; write() publishes what is left after.
        lastJobs.set(JobsObservation.of(jobs));
        if (jobs.isEmpty()) {
            return;
        }
        var views = new HashMap<String, JobView>();
        try {
            for (var group : Lists.partition(jobs.stream().map(AiLabelJob::jobId).toList(),
                    inference.getLimits().getMaxStatusJobIds())) {
                client.getJobs(group, deadline).block().forEach(view -> views.put(view.jobId(), view));
            }
        } catch (InferenceException exception) {
            log.warn("ai-labels status call failed, code '{}'; loading nothing this tick", exception.getCode(),
                    exception);
            return;
        }
        var lost = jobs.stream().filter(job -> !views.containsKey(job.jobId())).toList();
        var finished = jobs.stream()
                .filter(job -> views.containsKey(job.jobId()) && views.get(job.jobId()).status().isTerminal())
                .toList();

        var rows = new AtomicInteger();
        var loaded = new ArrayList<LoadedJob>();
        lost.forEach(job -> loaded.add(loseJob(job)));
        loaded.addAll(Flux.fromIterable(finished)
                .takeWhile(job -> Instant.now().isBefore(deadline) && rows.get() < config.getLoadMaxRows())
                .flatMap(job -> Mono.fromCallable(() -> loadJob(job, deadline))
                        .subscribeOn(Schedulers.boundedElastic())
                        .doOnNext(result -> rows.addAndGet(result.labels().size() + result.statuses().size()))
                        .onErrorResume(exception -> {
                            if (exception instanceof InferenceException inferenceException) {
                                log.warn("ai-labels failed to load job '{}', workspace '{}', code '{}'; loading it "
                                        + "again later", job.jobId(), job.workspaceId(), inferenceException.getCode(),
                                        inferenceException);
                            } else {
                                log.error("ai-labels failed to load job '{}', workspace '{}'; loading it again later",
                                        job.jobId(), job.workspaceId(), exception);
                            }
                            return Mono.empty();
                        }), config.getLoadConcurrency())
                .collectList()
                .block());
        write(jobs, loaded, tickEnd);
    }

    /** {@code usages}: the GPU work of the job's items, cache hits excluded. */
    private record LoadedJob(AiLabelJob job, List<AiLabel> labels, List<AiLabelStatus> statuses, List<Usage> usages) {
    }

    private record WrittenTrace(String workspaceId, UUID projectId, UUID traceId) {

        WrittenProject project() {
            return new WrittenProject(workspaceId, projectId);
        }
    }

    private record WrittenProject(String workspaceId, UUID projectId) {
    }

    /**
     * Writes the loaded jobs' rows and marks loaded the ones {@link #dropDeleted} checked, then publishes the jobs
     * still open: {@code polled}, every job the poll found, less the ones marked.
     */
    private void write(List<AiLabelJob> polled, List<LoadedJob> loaded, Instant tickEnd) {
        if (loaded.isEmpty()) {
            return;
        }
        try {
            labelsDAO.insert(loaded.stream().flatMap(result -> result.labels().stream()).toList()).block();
            statusDAO.insert(loaded.stream().flatMap(result -> result.statuses().stream()).toList()).block();
        } catch (RuntimeException exception) {
            // Writes are idempotent, so the jobs stay submitted and load again next tick.
            log.error("ai-labels failed to write '{}' loaded jobs; loading them again next tick", loaded.size(),
                    exception);
            return;
        }
        var checkedJobs = dropDeleted(loaded, tickEnd);
        if (checkedJobs.isEmpty()) {
            return;
        }
        var jobIds = checkedJobs.stream().map(result -> result.job().jobId()).toList();
        var now = Instant.now();
        template.inTransaction(WRITE, handle -> {
            var dao = handle.attach(AiLabelJobDAO.class);
            dao.markLoaded(jobIds, now);
            dao.deleteItems(jobIds);
            return null;
        });
        var loadedIds = Set.copyOf(jobIds);
        lastJobs.set(JobsObservation.of(polled.stream().filter(job -> !loadedIds.contains(job.jobId())).toList()));
        for (var result : checkedJobs) {
            countOutcomes(result.job().endpoint(), result.statuses());
            recordUsage(result);
            inFlightBytes.update(0L, bytes -> bytes - result.job().bytes());
            jobAge.record(Duration.between(result.job().submittedAt(), now).toMillis() / 1_000.0,
                    Attributes.of(stringKey("endpoint"), result.job().endpoint().getValue()));
        }
    }

    /**
     * Deletes the rows just written for traces deleted while their jobs were in flight, which the trace-delete cascade
     * ran too early to find. A trace's row goes before its cascade starts, so a cascade that missed these rows shows
     * here as a trace with no row. The trace's topic vectors and topics go too, in the cascade's order: the vectors
     * tick may have embedded the done status in between, its own check trusts that status, and a topic may have been
     * assigned to that vector. Returns the jobs whose rows were all checked. That is fewer than {@code loaded} when the
     * check or a delete fails, or when {@code tickEnd} passes before the last check query starts, so the queries stay
     * within the leader lease: the other jobs stay submitted, and the next tick writes and checks them again.
     */
    private List<LoadedJob> dropDeleted(List<LoadedJob> loaded, Instant tickEnd) {
        var traceIdsByProject = loaded.stream().flatMap(AiLabelsTickService::written)
                .collect(Collectors.groupingBy(WrittenTrace::project,
                        Collectors.mapping(WrittenTrace::traceId, Collectors.toSet())));
        var checkedProjects = new HashSet<WrittenProject>();
        try {
            for (var project : traceIdsByProject.entrySet()) {
                if (!dropDeletedOf(project.getKey(), project.getValue(), tickEnd)) {
                    var checkedJobs = checkedJobs(loaded, checkedProjects);
                    log.info("ai-labels reached the tick's budget before the deleted-trace check finished; loading "
                            + "the unchecked jobs again next tick, jobs '{}'", loaded.size() - checkedJobs.size());
                    return checkedJobs;
                }
                checkedProjects.add(project.getKey());
            }
        } catch (RuntimeException exception) {
            var checkedJobs = checkedJobs(loaded, checkedProjects);
            log.error("ai-labels failed to check the loaded jobs for deleted traces; loading the unchecked ones again "
                    + "next tick, jobs '{}'", loaded.size() - checkedJobs.size(), exception);
            return checkedJobs;
        }
        return loaded;
    }

    /**
     * Checks one project's traces. False when {@code tickEnd} passes before its last check query starts. Each check
     * query's time limit is the smaller of {@code renderMaxExecutionTime} and the time left until {@code tickEnd}.
     */
    private boolean dropDeletedOf(WrittenProject project, Set<UUID> traceIds, Instant tickEnd) {
        var gone = new HashSet<>(traceIds);
        for (var batch : Lists.partition(List.copyOf(traceIds), ANALYTICS_DELETE_BATCH_SIZE)) {
            var timeLeft = Duration.between(Instant.now(), tickEnd);
            if (!timeLeft.isPositive()) {
                return false;
            }
            // ClickHouse takes whole seconds and reads 0 as no limit, so the time left is rounded up.
            var maxExecutionSeconds = Math.min(config.getRenderMaxExecutionTime().toSeconds(),
                    Math.max(1, Math.ceilDiv(timeLeft.toMillis(), 1_000)));
            gone.removeAll(labelsDAO.findLiveTraceIds(project.workspaceId(), project.projectId(), batch,
                    maxExecutionSeconds).block());
        }
        if (!gone.isEmpty()) {
            labelsDAO.deleteByTraceIds(gone, project.projectId())
                    .then(statusDAO.deleteByTraceIds(gone, project.projectId()))
                    .then(topicVectorsDAO.deleteByTraceIds(gone, project.projectId()))
                    .then(traceTopicsDAO.deleteByTraceIds(gone, project.projectId()))
                    .contextWrite(ctx -> ctx.put(RequestContext.WORKSPACE_ID, project.workspaceId())
                            .put(RequestContext.USER_NAME, DELETE_USER))
                    .block();
            log.info("ai-labels dropped the rows of traces deleted while in flight, workspace '{}', project "
                    + "'{}', traces '{}'", project.workspaceId(), project.projectId(), gone.size());
        }
        return true;
    }

    /** The traces a loaded job wrote rows for. */
    private static Stream<WrittenTrace> written(LoadedJob loaded) {
        return Stream.concat(
                loaded.labels().stream()
                        .map(label -> new WrittenTrace(label.workspaceId(), label.projectId(), label.traceId())),
                loaded.statuses().stream()
                        .map(status -> new WrittenTrace(status.workspaceId(), status.projectId(), status.traceId())));
    }

    /** The jobs whose rows are all in {@code checkedProjects}. */
    private static List<LoadedJob> checkedJobs(List<LoadedJob> loaded, Set<WrittenProject> checkedProjects) {
        return loaded.stream()
                .filter(job -> written(job).map(WrittenTrace::project).allMatch(checkedProjects::contains))
                .toList();
    }

    /** Pages through a finished job's results and maps them; an item it never reports is retryable. */
    private LoadedJob loadJob(AiLabelJob job, Instant deadline) {
        var jobItems = findItems(job);
        var planned = plannedItems(job, jobItems);
        var labels = new ArrayList<AiLabel>();
        var statuses = new ArrayList<AiLabelStatus>();
        var usages = new ArrayList<Usage>();
        var seen = new HashSet<String>();
        Integer cursor = 0;
        while (cursor != null) {
            JobView page;
            try {
                page = client.getJob(job.jobId(), cursor, true, deadline).block();
            } catch (InferenceException exception) {
                if (InferenceErrorCode.NOT_FOUND.getValue().equals(exception.getCode())) {
                    // Its results expired between the status call and this read.
                    return lost(job, jobItems);
                }
                throw exception;
            }
            for (var result : page.results()) {
                // The service's cursor can repeat items across pages.
                if (!seen.add(result.itemId())) {
                    continue;
                }
                var item = planned.get(result.itemId());
                if (item == null) {
                    continue;
                }
                var mapped = resultMapper.map(result, item.plan(), item.items());
                var response = result.response();
                if (response != null && !response.cacheHit()) {
                    usages.add(response.usage());
                }
                labels.addAll(mapped.labels());
                statuses.addAll(mapped.statuses());
            }
            cursor = page.nextCursor();
        }
        // An in-flight row no reported item covered (never reported, or of a task this pod doesn't know) is retried.
        var reported = planned.entrySet().stream()
                .filter(entry -> seen.contains(entry.getKey()))
                .flatMap(entry -> entry.getValue().items().stream())
                .collect(Collectors.toSet());
        jobItems.stream()
                .filter(row -> !reported.contains(row))
                .map(row -> row.failed(MISSING_RESULT, true))
                .forEach(statuses::add);
        return new LoadedJob(job, labels, statuses, usages);
    }

    /** The job is gone or its results expired: its items become retryable failures, with the same attempt. */
    private LoadedJob loseJob(AiLabelJob job) {
        return lost(job, findItems(job));
    }

    private LoadedJob lost(AiLabelJob job, List<AiLabelJobItem> jobItems) {
        log.warn("ai-labels job '{}' not found, workspace '{}'; '{}' pairs will be retried", job.jobId(),
                job.workspaceId(), jobItems.size());
        return new LoadedJob(job, List.of(), jobItems.stream().map(row -> row.failed(JOB_LOST, true)).toList(),
                List.of());
    }

    private List<AiLabelJobItem> findItems(AiLabelJob job) {
        return template.inTransaction(READ_ONLY,
                handle -> handle.attach(AiLabelJobDAO.class).findItems(List.of(job.jobId())));
    }

    private record PlannedItem(AiLabelItemPlan plan, List<AiLabelJobItem> items) {
    }

    /**
     * The job's items, rebuilt from its rows: a trace's items for one job are always submitted together, so planning
     * that trace's tasks in the job again gives the same items and ids.
     */
    private Map<String, PlannedItem> plannedItems(AiLabelJob job, List<AiLabelJobItem> rows) {
        var jobKey = new JobKey(job.endpoint(), job.cache());
        var items = new HashMap<String, PlannedItem>();
        rows.stream()
                .collect(Collectors.groupingBy(AiLabelJobItem::traceId))
                .forEach((traceId, traceRows) -> {
                    var rowsByTask = traceRows.stream()
                            .collect(Collectors.toMap(AiLabelJobItem::task, Function.identity()));
                    var tasks = rowsByTask.keySet().stream()
                            .map(registry::find)
                            .flatMap(Optional::stream)
                            .toList();
                    itemBuilder.plan(traceId, tasks).stream()
                            .filter(plan -> plan.jobKey().equals(jobKey))
                            .forEach(plan -> items.put(plan.itemId(), new PlannedItem(plan, plan.tasks().stream()
                                    .map(task -> rowsByTask.get(task.name()))
                                    .toList())));
                });
        return items;
    }

    private Integer deleteLoadedJobs() {
        return template.inTransaction(WRITE, handle -> handle.attach(AiLabelJobDAO.class)
                .deleteLoadedBefore(Instant.now().minus(LOADED_JOB_RETENTION)));
    }

    // --- 2. Sweep ---

    /**
     * Sweeps bucket by bucket until the deadline, starting one bucket later each time so that a slow sweep never
     * starves the same buckets. The first bucket always runs.
     */
    private List<Candidate> sweep(List<SweepTask> tasks, Instant deadline) {
        var buckets = sweepService.buckets();
        int offset = (int) Math.floorMod(sweeps++, buckets.size());
        var candidates = new ArrayList<Candidate>();
        // A bucket whose query a guard stopped still counts as swept: it ran, and ai_labels.sweep.guard_trips has it.
        int swept = 0;
        for (int i = 0; i < buckets.size(); i++) {
            if (i > 0 && Instant.now().isAfter(deadline)) {
                sweepOverrun.add(1);
                log.warn("ai-labels sweep ran out of time after '{}' of '{}' buckets", i, buckets.size());
                break;
            }
            int index = (offset + i) % buckets.size();
            candidates.addAll(sweepService.sweep(buckets.get(index), index, tasks).collectList().block());
            swept++;
        }
        lastSweep.set(new SweepObservation(candidates.size(),
                candidates.stream().map(Candidate::workspaceId).distinct().count(), swept));
        return candidates;
    }

    /** Records one value of the latest sweep, or nothing before the first or once it is stale. */
    private void observed(ObservableLongMeasurement measurement, ToLongFunction<SweepObservation> value) {
        lastSweep.fresh().ifPresent(sweep -> measurement.record(value.applyAsLong(sweep)));
    }

    /** The latest sweep on this pod, or null before the first. */
    SweepObservation lastSweep() {
        return lastSweep.latest();
    }

    /** The open jobs as this pod last knew them, or null before its first poll. */
    JobsObservation lastJobs() {
        return lastJobs.latest();
    }

    // --- 3. Submit ---

    private long freeBudget() {
        long inFlightNow = template.inTransaction(READ_ONLY,
                handle -> handle.attach(AiLabelJobDAO.class).inFlightBytes());
        inFlightBytes.set(inFlightNow);
        return config.getBudgetBytes() - inFlightNow;
    }

    /** A rendered trace's items and what they cost against the budget together. */
    private record Admissible(Candidate candidate, List<AiLabelItem> items, long cost) {
    }

    private record Turn(long admitted, boolean done) {
    }

    /**
     * Shares the free budget out in passes over the workspaces, shuffled each tick so none is always first. In each
     * pass a workspace's turn gets {@code free ÷ workspaces left in the pass}, renders about as many traces as that
     * share can take, and admits whole traces within it. Admitted items fill a job per (workspace, job key), sent when
     * full and at the end. Turns admit one after another, but the chunks of the next {@code renderConcurrency} turns
     * render while they wait, so a tick's render time grows with its workspaces over that, not with each of them.
     */
    void submit(List<Candidate> candidates, List<AiLabelTask> tasks, long free, Instant start, Instant deadline) {
        if (candidates.isEmpty()) {
            return;
        }
        var tasksByName = tasks.stream().collect(Collectors.toMap(AiLabelTask::name, Function.identity()));
        var queues = new LinkedHashMap<String, Deque<Candidate>>();
        // Item ids are trace ids, so one trace id in two of a workspace's projects can't share a job: the second waits.
        // It's left out of later sweeps while the first is in flight, and goes out after that loads.
        var seen = new HashSet<String>();
        candidates.stream()
                .filter(candidate -> seen.add(candidate.workspaceId() + "/" + candidate.traceId()))
                .forEach(candidate -> queues
                        .computeIfAbsent(candidate.workspaceId(), workspaceId -> new ArrayDeque<>())
                        .add(candidate));
        var ready = new HashMap<String, Deque<Admissible>>();
        // Chunks rendering ahead of their workspace's turn.
        var rendering = new HashMap<String, CompletableFuture<Rendered>>();
        // Turns stop at the deadline, and the jobs they filled are sent after it, so sends get one read timeout more.
        var jobs = new Jobs(start, deadline, deadline.plus(inference.getReadTimeout().toJavaDuration()));

        var active = new ArrayList<>(queues.keySet());
        Collections.shuffle(active);
        while (!active.isEmpty() && free >= config.getMinItemBytes() && !jobs.serviceDown
                && Instant.now().isBefore(deadline)) {
            var pass = List.copyOf(active);
            for (int i = 0; i < pass.size() && free >= config.getMinItemBytes() && !jobs.serviceDown
                    && Instant.now().isBefore(deadline); i++) {
                long share = free / (pass.size() - i);
                // This turn's chunk and the next turns', each sized for this share: the one a later turn gets when the
                // turns before it take theirs. A workspace's queue and ready traces change only in its own turn.
                for (int next = i; next < Math.min(pass.size(), i + config.getRenderConcurrency()); next++) {
                    var nextId = pass.get(next);
                    if (!rendering.containsKey(nextId)
                            && ready.computeIfAbsent(nextId, key -> new ArrayDeque<>()).isEmpty()
                            && !isThrottled(nextId)) {
                        startRender(nextId, queues.get(nextId), share, tasksByName, jobs.turnsEnd)
                                .ifPresent(chunk -> rendering.put(nextId, chunk));
                    }
                }
                var workspaceId = pass.get(i);
                Turn turn;
                if (isThrottled(workspaceId)) {
                    turn = new Turn(0, true);
                } else {
                    try {
                        turn = turn(workspaceId, queues.get(workspaceId), ready.get(workspaceId),
                                rendering.remove(workspaceId), share, free, tasksByName, jobs);
                    } catch (RuntimeException exception) {
                        log.error("ai-labels failed a submit turn, workspace '{}'", workspaceId, exception);
                        turn = new Turn(0, true);
                    }
                }
                free -= turn.admitted();
                if (turn.done()) {
                    active.remove(workspaceId);
                }
            }
        }
        jobs.sendAll();
        // Chunks rendered ahead for turns that never came: their admissible traces are left for the next sweep, but they
        // are built here so their failed and skipped statuses are recorded now, as a turn would. Waited for so the tick
        // ends with its reads, after the sends that ran meanwhile.
        rendering.values().forEach(chunk -> Optional.ofNullable(chunk.exceptionally(exception -> null).join())
                .ifPresent(rendered -> jobs.failures.addAll(build(rendered, tasksByName).failures())));
        try {
            statusDAO.insert(jobs.failures).block();
        } catch (RuntimeException exception) {
            // Not in flight, so the next sweep finds these pairs again and fails them again.
            log.error("ai-labels failed to write '{}' submit failures; they are retried by the next sweep",
                    jobs.failures.size(), exception);
            return;
        }
        countOutcomes(null, jobs.failures);
    }

    /**
     * One workspace's turn: if nothing rendered is waiting, wait for the chunk rendered ahead for it (or render one),
     * then admit whole traces while they fit the share. The turn's first trace needs only to fit {@code free}, so a
     * trace bigger than any share still goes out. Rendered traces that don't fit wait for the workspace's next turn;
     * one that doesn't fit {@code free} ends the workspace for this tick.
     */
    private Turn turn(String workspaceId, Deque<Candidate> queue, Deque<Admissible> ready,
            CompletableFuture<Rendered> rendered, long share, long free, Map<String, AiLabelTask> tasksByName,
            Jobs jobs) {
        if (ready.isEmpty()) {
            var chunk = Optional.ofNullable(rendered)
                    .or(() -> startRender(workspaceId, queue, share, tasksByName, jobs.turnsEnd));
            if (chunk.isEmpty()) {
                return new Turn(0, true);
            }
            var done = build(chunk.get().join(), tasksByName);
            jobs.failures.addAll(done.failures());
            ready.addAll(done.admissible());
        }
        long admitted = 0;
        while (!ready.isEmpty()) {
            var next = ready.peek();
            if (admitted == 0 ? next.cost() > free : admitted + next.cost() > share) {
                break;
            }
            ready.poll();
            admitted += next.cost();
            tracesAdmitted.add(1);
            if (!jobs.add(workspaceId, next)) {
                return new Turn(admitted, true);
            }
        }
        boolean blocked = admitted == 0 && !ready.isEmpty();
        return new Turn(admitted, blocked || (ready.isEmpty() && queue.isEmpty()));
    }

    /**
     * What an item costs against the budget: its request bytes plus a charge per engine call, at least the floor.
     */
    private long cost(AiLabelItem item) {
        return Math.max(item.bytes() + config.getPerCallBytes() * item.engineCalls(), config.getMinItemBytes());
    }

    /** A rendered chunk's traces with items to admit, and the failed and skipped statuses of the others. */
    private record Chunk(List<Admissible> admissible, List<AiLabelStatus> failures) {
    }

    /**
     * Takes the chunk a turn with {@code share} renders off the queue, about as many traces as the share can take, and
     * starts rendering it. Empty with the queue empty.
     */
    private Optional<CompletableFuture<Rendered>> startRender(String workspaceId, Deque<Candidate> queue, long share,
            Map<String, AiLabelTask> tasksByName, Instant deadline) {
        long traces = Math.max(1, (share + config.getMinItemBytes() - 1) / config.getMinItemBytes());
        var chunk = new ArrayList<Candidate>();
        while (chunk.size() < Math.min(config.getChunkTraces(), traces) && !queue.isEmpty()) {
            chunk.add(queue.poll());
        }
        if (chunk.isEmpty()) {
            return Optional.empty();
        }
        tracesRendered.add(chunk.size());
        return Optional.of(renderChunk(workspaceId, chunk, tasksByName, deadline).toFuture());
    }

    /**
     * A chunk as read, before its items are built: the render's outcomes, and the statuses of traces that failed it.
     * Rendering is ClickHouse I/O and runs ahead of the turns; building is CPU and runs on the tick's own thread in
     * {@link #build}, as it did before renders ran ahead, so a tick never fills the shared parallel scheduler.
     */
    private record Rendered(String workspaceId, List<Candidate> chunk, Map<UUID, Candidate> byTrace,
            List<RenderOutcome> outcomes, List<AiLabelStatus> failures) {
    }

    /** Renders a chunk, in candidate order; traces that can't be rendered become failures in its {@code failures}. */
    private Mono<Rendered> renderChunk(String workspaceId, List<Candidate> chunk, Map<String, AiLabelTask> tasksByName,
            Instant deadline) {
        var byTrace = chunk.stream().collect(Collectors.toMap(Candidate::traceId, Function.identity()));
        var refs = chunk.stream()
                .map(candidate -> new TraceRef(candidate.projectId(), candidate.traceId(), candidate.createdAt()))
                .toList();
        var failures = new ArrayList<AiLabelStatus>();
        return Offload.blocking(() -> new Rendered(workspaceId, chunk, byTrace,
                render(workspaceId, refs, failures, byTrace, tasksByName, deadline), failures));
    }

    /**
     * Builds a rendered chunk's items. A trace rendered for both kinds of task (with and without {@code {{history}}})
     * is admitted with all its items together, and traces with nothing to label get skipped statuses in its
     * {@code failures}.
     */
    private Chunk build(Rendered rendered, Map<String, AiLabelTask> tasksByName) {
        return new Chunk(admissible(rendered.workspaceId(), rendered.chunk(), rendered.byTrace(), rendered.outcomes(),
                tasksByName, rendered.failures()), rendered.failures());
    }

    /** Builds the items of a chunk's rendered traces; the traces with none get their statuses in {@code failures}. */
    private List<Admissible> admissible(String workspaceId, List<Candidate> chunk, Map<UUID, Candidate> byTrace,
            List<RenderOutcome> outcomes, Map<String, AiLabelTask> tasksByName, List<AiLabelStatus> failures) {
        var itemsByTrace = new HashMap<UUID, List<AiLabelItem>>();
        for (var outcome : outcomes) {
            var candidate = byTrace.get(outcome.trace().traceId());
            // The trace is rendered for each kind of task the chunk misses; this outcome serves only its own kind.
            var missing = missingTasks(candidate, tasksByName).stream()
                    .filter(task -> task.usesHistory() == outcome.withHistory())
                    .toList();
            if (missing.isEmpty()) {
                continue;
            }
            switch (outcome) {
                case RenderOutcome.OverBudget overBudget -> {
                    compactionLevels.add(1, Attributes.of(stringKey("level"), OVER_BUDGET_LEVEL));
                    failures.addAll(failedStatuses(workspaceId, candidate, missing, RENDER_OVER_BUDGET, false,
                            OVER_BUDGET_LEVEL));
                }
                case RenderOutcome.Skipped skipped -> failures.addAll(statuses(workspaceId, candidate, missing,
                        AiLabelStatus.Status.SKIPPED, skipped.reason().getValue(), false, ""));
                case RenderOutcome.Rendered rendered -> {
                    compactionLevels.add(1, Attributes.of(stringKey("level"), levelOf(rendered.compactionLevel())));
                    renderedBytes.record(rendered.bytes(),
                            Attributes.of(ErrorMetricsResolver.WORKSPACE_ID_KEY, workspaceId));
                    if (rendered.withHistory()) {
                        historyTurns.record(rendered.history().size());
                        historyBytes.record(AiLabelJson.sizeOf(rendered.history()));
                    }
                    try {
                        itemsByTrace.computeIfAbsent(candidate.traceId(), key -> new ArrayList<>())
                                .addAll(itemBuilder.build(workspaceId, rendered, missing));
                    } catch (RuntimeException exception) {
                        // E.g. a span chain too deep to serialize: retried up to X attempts like any failure.
                        log.warn("ai-labels failed to build items, trace '{}', workspace '{}'",
                                candidate.traceId(), workspaceId, exception);
                        failures.addAll(failedStatuses(workspaceId, candidate, missing, RENDER_ERROR, true,
                                rendered.compactionLevel()));
                    }
                }
            }
        }
        return chunk.stream()
                .filter(candidate -> itemsByTrace.containsKey(candidate.traceId()))
                .map(candidate -> {
                    var items = itemsByTrace.get(candidate.traceId());
                    return new Admissible(candidate, items, items.stream().mapToLong(this::cost).sum());
                })
                .toList();
    }

    /**
     * Renders the chunk. If the chunk's read fails, its traces are rendered one at a time until {@code deadline}, so
     * that one bad trace can't hold back the rest; a trace that still fails becomes a retryable {@code render_error}.
     * Traces left when the deadline passes aren't in flight and have no failure, so a later sweep finds them.
     */
    private List<RenderOutcome> render(String workspaceId, List<TraceRef> refs, List<AiLabelStatus> failures,
            Map<UUID, Candidate> byTrace, Map<String, AiLabelTask> tasksByName, Instant deadline) {
        var tasks = refs.stream()
                .flatMap(ref -> missingTasks(byTrace.get(ref.traceId()), tasksByName).stream())
                .collect(Collectors.toSet());
        long start = System.nanoTime();
        try {
            var outcomes = renderer.render(workspaceId, refs, tasks).collectList().block();
            recordRenderDuration(start, "ok");
            return outcomes;
        } catch (RuntimeException chunkError) {
            log.warn("ai-labels failed to render a chunk, workspace '{}', traces '{}'; rendering one at a time",
                    workspaceId, refs.size(), chunkError);
        }
        var outcomes = new ArrayList<RenderOutcome>();
        for (var ref : refs) {
            if (!Instant.now().isBefore(deadline)) {
                log.warn("ai-labels ran out of tick time rendering one at a time, workspace '{}', traces left '{}'",
                        workspaceId, refs.size() - refs.indexOf(ref));
                break;
            }
            var candidate = byTrace.get(ref.traceId());
            var missing = missingTasks(candidate, tasksByName);
            try {
                outcomes.addAll(renderer.render(workspaceId, List.of(ref), missing).collectList().block());
            } catch (RuntimeException exception) {
                log.warn("ai-labels failed to render trace '{}', workspace '{}'", ref.traceId(), workspaceId,
                        exception);
                failures.addAll(failedStatuses(workspaceId, candidate, missing, RENDER_ERROR, true, ""));
            }
        }
        recordRenderDuration(start, "one_at_a_time");
        return outcomes;
    }

    private void recordRenderDuration(long startNanos, String outcome) {
        renderDuration.record((System.nanoTime() - startNanos) / 1e9, Attributes.of(stringKey("outcome"), outcome));
    }

    /** One open job: its items, their traces' candidates (for the attempts), its request size and its cost. */
    private static final class JobBuffer {
        private final List<AiLabelItem> items = new ArrayList<>();
        private final Map<UUID, Candidate> candidates = new HashMap<>();
        private long requestBytes = JOB_ENVELOPE_BYTES;
        private long cost;
    }

    /**
     * The tick's open jobs, one per (workspace, job key), and the failed and skipped statuses to write at the end of
     * submit.
     */
    private class Jobs {

        private final Instant start;
        private final Instant turnsEnd;
        private final Instant deadline;
        private final Map<String, Map<JobKey, JobBuffer>> open = new LinkedHashMap<>();
        // Synchronized: rejected submits add to it from the parallel sends.
        private final List<AiLabelStatus> failures = Collections.synchronizedList(new ArrayList<>());
        // A submit failed with the service down: the tick starts no other one, and the next tick tries again.
        private volatile boolean serviceDown;

        Jobs(Instant start, Instant turnsEnd, Instant deadline) {
            this.start = start;
            this.turnsEnd = turnsEnd;
            this.deadline = deadline;
        }

        /**
         * Adds a trace's items, sending a job first if they'd overfill it. False once the workspace is throttled or the
         * service is down.
         */
        boolean add(String workspaceId, Admissible trace) {
            var byKey = trace.items().stream()
                    .collect(Collectors.groupingBy(item -> item.plan().jobKey(), LinkedHashMap::new,
                            Collectors.toList()));
            for (var entry : byKey.entrySet()) {
                // Plus one comma per item in the request's items array.
                long bytes = entry.getValue().stream().mapToLong(item -> item.bytes() + 1L).sum();
                if (JOB_ENVELOPE_BYTES + bytes > config.getMaxJobBytes()) {
                    // No job can carry them, so they'd be swept and refused forever: terminal, never retried.
                    failTooLarge(workspaceId, trace, entry.getValue(), bytes);
                    continue;
                }
                var buffers = open.computeIfAbsent(workspaceId, key -> new LinkedHashMap<>());
                var buffer = buffers.computeIfAbsent(entry.getKey(), key -> new JobBuffer());
                if (!buffer.items.isEmpty()
                        && (buffer.items.size() + entry.getValue().size() > inference.getLimits().getMaxBatchItems()
                                || buffer.requestBytes + bytes > config.getMaxJobBytes())) {
                    buffers.remove(entry.getKey());
                    if (!send(workspaceId, entry.getKey(), buffer)) {
                        open.remove(workspaceId);
                        return false;
                    }
                    buffer = buffers.computeIfAbsent(entry.getKey(), key -> new JobBuffer());
                }
                buffer.items.addAll(entry.getValue());
                buffer.candidates.put(trace.candidate().traceId(), trace.candidate());
                buffer.requestBytes += bytes;
                buffer.cost += entry.getValue().stream().mapToLong(AiLabelsTickService.this::cost).sum();
            }
            return true;
        }

        private void failTooLarge(String workspaceId, Admissible trace, List<AiLabelItem> items, long bytes) {
            log.warn("ai-labels items too large for any job, trace '{}', workspace '{}', bytes '{}', max '{}'",
                    trace.candidate().traceId(), workspaceId, bytes, config.getMaxJobBytes());
            var tooLarge = new JobBuffer();
            tooLarge.items.addAll(items);
            tooLarge.candidates.put(trace.candidate().traceId(), trace.candidate());
            jobItems("", tooLarge).stream()
                    .map(row -> row.failed(ITEM_TOO_LARGE, false))
                    .forEach(failures::add);
        }

        /**
         * Sends the open jobs, {@code loadConcurrency} workspaces at once. A workspace's jobs go one after another, so
         * a 429 stops the rest of them, and once the service is down no send starts.
         */
        void sendAll() {
            Flux.fromIterable(List.copyOf(open.entrySet()))
                    .flatMap(workspace -> Offload.blocking(() -> sendWorkspace(workspace)), config.getLoadConcurrency())
                    .then()
                    .block();
            open.clear();
        }

        private void sendWorkspace(Map.Entry<String, Map<JobKey, JobBuffer>> workspace) {
            for (var job : workspace.getValue().entrySet()) {
                if (!send(workspace.getKey(), job.getKey(), job.getValue())) {
                    return;
                }
            }
        }

        /**
         * False when the workspace is throttled, or when the service is down: the caller drops the workspace's other
         * open jobs, and with the service down no other send starts. A job that fails otherwise is dropped alone. A
         * dropped job's traces aren't in flight, so a later sweep finds them.
         */
        private boolean send(String workspaceId, JobKey jobKey, JobBuffer buffer) {
            if (serviceDown) {
                return false;
            }
            SubmitOutcome outcome;
            try {
                outcome = submitJob(workspaceId, jobKey, buffer, start, deadline, failures);
            } catch (RuntimeException exception) {
                log.error("ai-labels failed to submit a job, workspace '{}', items '{}'", workspaceId,
                        buffer.items.size(), exception);
                return true;
            }
            return switch (outcome) {
                case THROTTLED -> false;
                case SERVICE_DOWN -> {
                    serviceDown = true;
                    yield false;
                }
                case ACCEPTED, DROPPED -> true;
            };
        }
    }

    private enum SubmitOutcome {
        ACCEPTED,
        THROTTLED,
        SERVICE_DOWN,
        DROPPED
    }

    /**
     * Submits one job, then records it and its items in one transaction. A crash after the 202 leaves a job nobody
     * loads, and the next sweep resubmits its traces.
     */
    private SubmitOutcome submitJob(String workspaceId, JobKey jobKey, JobBuffer buffer, Instant start,
            Instant deadline, List<AiLabelStatus> failures) {
        var items = buffer.items;
        BatchSubmitResponse response;
        try {
            response = switch (jobKey.endpoint()) {
                case DECIDE ->
                    client.submitDecide(itemBuilder.decideRequest(workspaceId, jobKey.cache(), items), deadline)
                            .block();
                case GENERATE ->
                    client.submitGenerate(itemBuilder.generateRequest(workspaceId, jobKey.cache(), items), deadline)
                            .block();
            };
        } catch (InferenceException exception) {
            return onSubmitError(workspaceId, jobKey, buffer, exception, failures);
        }

        if (Duration.between(start, Instant.now()).compareTo(leaderLease()) > 0) {
            orphanSuspected.add(1);
        }
        var job = AiLabelJob.builder()
                .jobId(response.jobId())
                .workspaceId(workspaceId)
                .endpoint(jobKey.endpoint())
                .cache(jobKey.cache())
                .itemCount(items.size())
                .bytes(buffer.cost)
                .status(AiLabelJob.Status.SUBMITTED)
                .submittedAt(Instant.now())
                .build();
        var jobItems = jobItems(response.jobId(), buffer);
        template.inTransaction(WRITE, handle -> {
            var dao = handle.attach(AiLabelJobDAO.class);
            dao.insert(job);
            dao.insertItems(jobItems);
            return null;
        });
        var endpoint = Attributes.of(stringKey("endpoint"), jobKey.endpoint().getValue());
        jobsSubmitted.add(1, endpoint);
        itemsSubmitted.add(items.size(), endpoint);
        inFlightBytes.update(0L, bytes -> bytes + buffer.cost);
        lastJobs.update(JobsObservation.NONE, jobs -> jobs.plus(job.submittedAt()));
        return SubmitOutcome.ACCEPTED;
    }

    /** Synchronized: the tick's sends accept jobs in parallel. */
    private static List<AiLabelJobItem> jobItems(String jobId, JobBuffer buffer) {
        return buffer.items.stream()
                .flatMap(item -> item.jobItems(jobId, AiLabelRenderer.RENDERER_VERSION,
                        nextAttempts(buffer.candidates.get(item.trace().traceId()))).stream())
                .toList();
    }

    private SubmitOutcome onSubmitError(String workspaceId, JobKey jobKey, JobBuffer buffer,
            InferenceException exception, List<AiLabelStatus> failures) {
        if (exception.isQuotaExceeded()) {
            var backoff = Optional.ofNullable(exception.getRetryAfter()).orElse(DEFAULT_THROTTLE_BACKOFF);
            throttledUntil.put(workspaceId, clock.instant().plus(backoff));
            throttled.add(1, Attributes.of(stringKey("workspace_id"), workspaceId));
            log.info("ai-labels submit throttled, workspace '{}', backing off '{}'", workspaceId, backoff);
            return SubmitOutcome.THROTTLED;
        }
        if (exception.isOutOfTime()) {
            log.info("ai-labels submit out of tick time, workspace '{}', items '{}'; the next sweep finds them again",
                    workspaceId, buffer.items.size());
            return SubmitOutcome.DROPPED;
        }
        if (exception.isRetryable()) {
            log.warn("ai-labels submit failed with opik-inference down, workspace '{}', code '{}', status '{}'; "
                    + "submitting nothing more this tick", workspaceId, exception.getCode(), exception.getHttpStatus(),
                    exception);
            return SubmitOutcome.SERVICE_DOWN;
        }
        if (exception.getHttpStatus() == Response.Status.BAD_REQUEST.getStatusCode()) {
            // One invalid item rejects the whole job: a renderer or task bug, never retried.
            rejected.add(1);
            log.error("ai-labels submit rejected, workspace '{}', endpoint '{}', items '{}', code '{}'", workspaceId,
                    jobKey.endpoint().getValue(), buffer.items.size(), exception.getCode());
            jobItems("", buffer).stream()
                    .map(row -> row.failed(exception.getCode(), false))
                    .forEach(failures::add);
            return SubmitOutcome.DROPPED;
        }
        log.warn("ai-labels submit failed, workspace '{}', items '{}', code '{}'; the next sweep finds them again",
                workspaceId, buffer.items.size(), exception.getCode(), exception);
        return SubmitOutcome.DROPPED;
    }

    private boolean isThrottled(String workspaceId) {
        var until = throttledUntil.get(workspaceId);
        if (until == null) {
            return false;
        }
        if (clock.instant().isBefore(until)) {
            return true;
        }
        throttledUntil.remove(workspaceId, until);
        return false;
    }

    private List<AiLabelTask> missingTasks(Candidate candidate, Map<String, AiLabelTask> tasksByName) {
        return candidate.missing().keySet().stream()
                .map(tasksByName::get)
                .filter(Objects::nonNull)
                .toList();
    }

    private static Map<String, Integer> nextAttempts(Candidate candidate) {
        return candidate.missing().entrySet().stream()
                .collect(Collectors.toMap(Map.Entry::getKey, entry -> entry.getValue() + 1));
    }

    private static List<AiLabelStatus> failedStatuses(String workspaceId, Candidate candidate,
            List<AiLabelTask> tasks, String errorCode, boolean retryable, String compactionLevel) {
        return statuses(workspaceId, candidate, tasks, AiLabelStatus.Status.FAILED, errorCode, retryable,
                compactionLevel);
    }

    private static List<AiLabelStatus> statuses(String workspaceId, Candidate candidate, List<AiLabelTask> tasks,
            AiLabelStatus.Status status, String errorCode, boolean retryable, String compactionLevel) {
        return tasks.stream()
                .map(task -> AiLabelStatus.builder()
                        .workspaceId(workspaceId)
                        .projectId(candidate.projectId())
                        .task(task.name())
                        .traceId(candidate.traceId())
                        .traceCreatedAt(candidate.createdAt())
                        .taskVersion(task.version())
                        .rendererVersion(AiLabelRenderer.RENDERER_VERSION)
                        .status(status)
                        .retryable(retryable)
                        .attempt(candidate.missing().get(task.name()) + 1)
                        .errorCode(errorCode)
                        .jobId("")
                        .compactionLevel(compactionLevel)
                        .build())
                .toList();
    }

    /** Runs once the job is marked loaded, so a job loaded again after a failed write is not counted twice. */
    private void recordUsage(LoadedJob loaded) {
        var attributes = Attributes.of(ErrorMetricsResolver.WORKSPACE_ID_KEY, loaded.job().workspaceId(),
                stringKey("endpoint"), loaded.job().endpoint().getValue());
        for (var usage : loaded.usages()) {
            inputTokens.record(usage.inputTokens(), attributes);
            outputTokens.record(usage.outputTokens(), attributes);
        }
    }

    /**
     * The level without its parameter ({@code output_truncated:4096} → {@code output_truncated}), to keep the metric
     * bounded.
     */
    static String levelOf(String compactionLevel) {
        int colon = compactionLevel.indexOf(':');
        return colon < 0 ? compactionLevel : compactionLevel.substring(0, colon);
    }

    private void countOutcomes(AiLabelEndpoint endpoint, List<AiLabelStatus> statuses) {
        for (var status : statuses) {
            var attributes = outcomeAttributes(endpoint, status);
            switch (status.status()) {
                case DONE -> itemsDone.add(1, attributes);
                case FAILED -> itemsFailed.add(1, attributes);
                case SKIPPED -> itemsSkipped.add(1, Attributes.of(stringKey("workspace_id"), status.workspaceId(),
                        stringKey("reason"), status.errorCode()));
            }
        }
    }

    static Attributes outcomeAttributes(AiLabelEndpoint endpoint, AiLabelStatus status) {
        var builder = Attributes.builder()
                .put(ErrorMetricsResolver.WORKSPACE_ID_KEY, status.workspaceId())
                .put("task", status.task())
                .put("error_code", status.errorCode());
        if (endpoint != null) {
            builder.put("endpoint", endpoint.getValue());
        }
        return builder.build();
    }
}
