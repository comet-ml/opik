package com.comet.opik.domain.topics;

import com.comet.opik.api.resources.v1.events.BaseRedisSubscriber;
import com.comet.opik.domain.topics.TopicProject.RunError;
import com.comet.opik.domain.topics.TopicProject.RunMode;
import com.comet.opik.infrastructure.TopicsConfig;
import com.comet.opik.infrastructure.auth.RequestContext;
import jakarta.inject.Inject;
import lombok.NonNull;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.exception.ExceptionUtils;
import org.redisson.api.RedissonReactiveClient;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Scheduler;
import reactor.core.scheduler.Schedulers;
import reactor.util.function.Tuple2;
import ru.vyarus.dropwizard.guice.module.installer.feature.eager.EagerSingleton;
import ru.vyarus.dropwizard.guice.module.yaml.bind.Config;

import java.time.Duration;
import java.time.Instant;

/**
 * Runs the Topics runs the planner queued ({@link TopicsRunPlanner}), {@code topics.runs.consumerBatchSize} at a time
 * per pod. A pod runs a run only once it claims its row ({@code queued -> running}); a duplicate or late stream entry
 * finds the row claimed or ended and is acknowledged with no work. While a run goes on, its pod writes the row's
 * heartbeat every {@code topics.runs.heartbeatInterval}; a heartbeat that finds the row no longer {@code running}
 * (cancelled, or recorded abandoned) stops the run. A pod that stops puts its runs back to {@code queued}, so another
 * pod runs them, and the stop is not counted as a failure.
 */
@Slf4j
@EagerSingleton
public class TopicsRunSubscriber extends BaseRedisSubscriber<TopicsRunMessage> {

    private static final String METRICS_NAMESPACE = "opik";
    private static final String METRICS_BASE_NAME = "topics_runs";
    private static final String RUN_USER = "topics-runs";

    private final TopicsConfig config;
    private final TopicRunStore store;
    private final TopicsRunService runService;
    private final TopicWindowLabelService labelService;
    private final TopicsRunPlanner planner;
    private final TopicsRunPublisher publisher;
    private final TopicsAnalytics analytics;
    /**
     * The heartbeats' own timer, apart from {@code parallel()}: a run's CPU steps there cannot hold back a beat, so a
     * healthy run is never recorded abandoned. Created with the subscriber, so it is there for any run, and disposed on
     * stop; its thread starts with the first beat.
     */
    private final Scheduler heartbeats = Schedulers.newSingle("topics-heartbeat", true);

    @Inject
    TopicsRunSubscriber(@NonNull @Config("topics") TopicsConfig config, @NonNull RedissonReactiveClient redisson,
            @NonNull TopicRunStore store, @NonNull TopicsRunService runService,
            @NonNull TopicWindowLabelService labelService, @NonNull TopicsRunPlanner planner,
            @NonNull TopicsRunPublisher publisher, @NonNull TopicsAnalytics analytics) {
        super(config.getRuns(), redisson, TopicsConfig.RunsConfig.PAYLOAD_FIELD, METRICS_NAMESPACE,
                METRICS_BASE_NAME);
        this.config = config;
        this.store = store;
        this.runService = runService;
        this.labelService = labelService;
        this.planner = planner;
        this.publisher = publisher;
        this.analytics = analytics;
    }

    @Override
    public void start() {
        if (config.isEnabled()) {
            super.start();
        }
    }

    @Override
    public void stop() {
        if (config.isEnabled()) {
            super.stop();
        }
        heartbeats.dispose();
    }

    @Override
    protected Mono<Void> processEvent(@NonNull TopicsRunMessage message) {
        var limit = runLimit(message.mode());
        var deadline = Instant.now().plus(limit);
        return claim(message, deadline)
                .flatMap(claimed -> {
                    if (!claimed) {
                        log.info("Topics run '{}' not claimed, project '{}': another pod has it, or it ended",
                                message.runId(), message.projectId());
                        return Mono.empty();
                    }
                    log.info("Topics run '{}' claimed, workspace '{}', project '{}', mode '{}'", message.runId(),
                            message.workspaceId(), message.projectId(), message.mode().getValue());
                    return store.resolveWorkspace(message.workspaceId())
                            .flatMap(workspace -> run(message, workspace, deadline)
                                    .contextWrite(ctx -> ctx.put(RequestContext.WORKSPACE_ID, workspace.id())
                                            .put(RequestContext.WORKSPACE_NAME, workspace.name())
                                            .put(RequestContext.USER_NAME, RUN_USER))
                                    .onErrorResume(error -> failUnexpected(message, workspace, error)))
                            .takeUntilOther(stopped(message))
                            // A backstop: the run ends itself by its deadline, and the planner cancels it after.
                            .timeout(limit.plus(config.getRuns().getAbandonGrace().toJavaDuration()),
                                    Mono.defer(() -> store.resolveWorkspace(message.workspaceId())
                                            .flatMap(workspace -> fail(message, workspace, RunError.TIMEOUT))))
                            .then(Mono.defer(() -> store.endCancelled(message.workspaceId(), message.projectId(),
                                    message.runId())))
                            .doOnNext(code -> log.info("Topics run '{}' stopped, project '{}', code '{}'",
                                    message.runId(), message.projectId(), code.getValue()))
                            // Only the pod's stop cancels a run from outside: give it back to the queue.
                            .doOnCancel(() -> requeueOnStop(message))
                            // Its slot is free: fill it now rather than at the next interval.
                            .then(Mono.defer(planner::planAfterRun));
                })
                .onErrorResume(error -> {
                    log.error("Topics run '{}' ended with an error, project '{}'; the planner settles its row",
                            message.runId(), message.projectId(), error);
                    return Mono.empty();
                })
                .then()
                // The stream's onErrorContinue would otherwise reach up into the run: an error thrown in a map drops
                // the element, the run completes empty and its row stays running until the planner abandons it.
                .onErrorStop();
    }

    /**
     * An error the run did not record itself (a discovery run or nightly update records its own): ends the row
     * {@code internal} at once. Logs the error's types only, as a message can quote trace text.
     */
    private Mono<Void> failUnexpected(TopicsRunMessage message, TopicsMetrics.Workspace workspace, Throwable error) {
        return store.fail(message.runId(), workspace, message.projectId(), RunError.INTERNAL)
                .doOnNext(marked -> log.warn("Topics run '{}' failed, project '{}', mode '{}', code '{}', marked '{}', "
                        + "errors '{}'", message.runId(), message.projectId(), message.mode().getValue(),
                        RunError.INTERNAL.getValue(), marked,
                        ExceptionUtils.getThrowableList(error).stream().map(TopicsErrors::formatError).toList()))
                .then();
    }

    /** A nightly update's claim also re-checks that its night is still to do ({@link TopicRunStore#claimUpdate}). */
    private Mono<Boolean> claim(TopicsRunMessage message, Instant deadline) {
        return message.mode() == RunMode.UPDATE
                ? store.claimUpdate(message, deadline).map(claim -> claim == NightClaim.CLAIMED)
                : store.claim(message, deadline);
    }

    /**
     * Blocks the stop until the row is queued again and the run is published again, so another pod claims it at once.
     * The stop removes this pod's consumer from the group, so no other pod can claim the message it was delivered.
     * A failed publish leaves the run queued: the planner publishes it again after {@code topics.runs.republishAfter}.
     */
    private void requeueOnStop(TopicsRunMessage message) {
        try {
            var requeued = store.requeue(message)
                    .flatMap(done -> done ? publisher.publish(message).thenReturn(true) : Mono.just(false))
                    .block(config.getRuns().getRequeueWait().toJavaDuration());
            log.info("Topics run '{}' requeued and published again '{}', project '{}', its pod stops",
                    message.runId(), requeued, message.projectId());
        } catch (RuntimeException exception) {
            log.warn("Topics run '{}' not requeued or not published again, project '{}'; the planner settles it",
                    message.runId(), message.projectId(), exception);
        }
    }

    /** How long a run of {@code mode} may last: its deadline is the claim plus this. */
    private Duration runLimit(RunMode mode) {
        var timeout = config.getRun().getProjectTimeout().toJavaDuration();
        return mode == RunMode.LABELS ? timeout : timeout.plus(insertBound(config.getRun()));
    }

    /** The longest a saved run's {@code trace_topics} insert takes: every attempt to its stop, the backoffs, the slack. */
    static Duration insertBound(@NonNull TopicsConfig.RunConfig run) {
        int retries = run.getInsertRetries();
        var backoffs = run.getInsertBackoff().toJavaDuration().multipliedBy((1L << retries) - 1);
        return run.getReadTimeout().toJavaDuration().multipliedBy(retries + 1L).plus(backoffs)
                .plus(run.getInsertSlack().toJavaDuration());
    }

    private Mono<Void> run(TopicsRunMessage message, TopicsMetrics.Workspace workspace, Instant deadline) {
        return switch (message.mode()) {
            case DISCOVERY -> thenLabels(message, runService.discover(message.runId(), message.projectId(),
                    message.night(), message.windowTraces()));
            case UPDATE -> thenLabels(message, runService.nightlyUpdate(message.runId(), message.projectId(),
                    message.night(), message.windowTraces()));
            case LABELS -> label(message, workspace, deadline);
        };
    }

    /**
     * After a saved discovery run or nightly update, queues the saved list's labelling pass as a run of its own. A
     * nightly update that cleared the list leaves nothing to label: the queue takes a labelling run only for a project
     * with a saved list.
     */
    private Mono<Void> thenLabels(TopicsRunMessage message, Mono<TopicRunOutcome> run) {
        return run
                .filter(outcome -> outcome.status() == TopicProject.RunStatus.SAVED)
                .elapsed()
                .doOnNext(timed -> analytics.runSaved(message, timed.getT2(), Duration.ofMillis(timed.getT1())))
                .map(Tuple2::getT2)
                // A run saved after its project was deleted is discarded: nothing is left to label. When the check
                // fails, the labelling run is queued, and the planner cancels it if the project is gone.
                .filterWhen(outcome -> store.projectExists(message.projectId()).onErrorReturn(true))
                .flatMap(outcome -> planner.queueOne(PlannedRun.builder()
                        .workspaceId(message.workspaceId()).projectId(message.projectId()).mode(RunMode.LABELS)
                        .build()))
                .then();
    }

    /**
     * Goes on with the saved list's labelling pass until the deadline. A pass that finished or ran out of time ends
     * the run saved, and the next plan queues the rest while the labels are incomplete: a pass cut right after it
     * labelled everything is resumed too, and its resume marks them. A pass that failed ends it failed, and waits to
     * retry.
     */
    private Mono<Void> label(TopicsRunMessage message, TopicsMetrics.Workspace workspace, Instant deadline) {
        var passDeadline = deadline.minus(config.getRuns().getHeartbeatInterval().toJavaDuration());
        return labelService.labelWindow(message.projectId(), passDeadline, LabelTrigger.RESUME)
                .flatMap(outcome -> outcome == LabelPassOutcome.FAILED
                        ? fail(message, workspace, RunError.INTERNAL)
                        : store.endLabels(message.projectId(), message.runId()).then());
    }

    /** Fails the run unless it ended, counted in {@code topics.runs} as every run is ({@link TopicRunStore#fail}). */
    private Mono<Void> fail(TopicsRunMessage message, TopicsMetrics.Workspace workspace, RunError code) {
        return store.fail(message.runId(), workspace, message.projectId(), code).then();
    }

    /** A heartbeat's answer, and when the last one that reached MySQL was written; null for one that failed. */
    private record Beat(boolean alive, Instant at) {
    }

    /**
     * Emits once a heartbeat finds the run cancelled, abandoned or requeued, or once the last heartbeat that reached
     * MySQL is older than {@code topics.runs.abandonGrace}: the planner records such a run abandoned and may queue the
     * project again. A run that saved its row goes on to its end. A heartbeat that fails is retried at the next tick.
     */
    private Mono<Beat> stopped(TopicsRunMessage message) {
        var interval = config.getRuns().getHeartbeatInterval().toJavaDuration();
        var abandonGrace = config.getRuns().getAbandonGrace().toJavaDuration();
        // On its own timer, never behind the CPU steps on parallel(): a beat held back would get the run abandoned.
        return Flux.interval(interval, interval, heartbeats)
                .onBackpressureDrop()
                .concatMap(tick -> store.heartbeat(message)
                        .map(alive -> new Beat(alive, Instant.now()))
                        .onErrorResume(error -> {
                            log.warn("Topics run '{}' heartbeat failed, project '{}'", message.runId(),
                                    message.projectId(), error);
                            return Mono.just(new Beat(true, null));
                        }))
                .scan(new Beat(true, Instant.now()),
                        (last, beat) -> beat.at() != null ? beat : new Beat(true, last.at()))
                .filter(beat -> !beat.alive() || beat.at().plus(abandonGrace).isBefore(Instant.now()))
                .next()
                .doOnNext(beat -> log.info("Topics run '{}' stops, project '{}': {}", message.runId(),
                        message.projectId(), beat.alive()
                                ? "no heartbeat reached MySQL within topics.runs.abandonGrace"
                                : "its row is no longer running"));
    }
}
