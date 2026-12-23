package com.comet.opik.api.resources.v1.jobs;

import com.comet.opik.domain.AgentInsightsJobService;
import com.comet.opik.domain.AgentInsightsMetrics;
import com.comet.opik.domain.AgentInsightsReportPublisher;
import com.comet.opik.domain.CipxSkillFlagsDAO;
import com.comet.opik.domain.TraceService;
import com.comet.opik.infrastructure.OpikConfiguration;
import com.comet.opik.infrastructure.lock.LockService;
import com.comet.opik.infrastructure.redis.RedisErrors;
import com.google.common.annotations.VisibleForTesting;
import io.dropwizard.jobs.Job;
import io.opentelemetry.api.metrics.LongHistogram;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.tuple.Pair;
import org.quartz.DisallowConcurrentExecution;
import org.quartz.JobExecutionContext;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.publisher.SignalType;
import reactor.core.scheduler.Schedulers;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;

import static com.comet.opik.infrastructure.lock.LockService.Lock;

/**
 * Daily cron that triggers Agent Insights report generation for enabled projects that had traces during
 * the previous UTC day. The schedule is configured programmatically (OpikGuiceyLifecycleEventListener)
 * from {@code agentInsightsReport.schedule}, so it is env-configurable. A distributed lock guarantees a
 * single replica runs the sweep per day, so no extra once-per-day guard is needed. Mirrors
 * {@code OllieDailyReportJob} (distributed lock + per-item failure isolation).
 * <p>
 * When skill reviews are on, the same run also enqueues one skill reviews run per project with skill flags analyzed in
 * that day, up to {@code skillReviewsMaxProjectsPerWorkspace} a workspace. The two sweeps are independent.
 * <p>
 * Projects enrolled in the auto-first-run rollout get their free first diagnostic from
 * {@link AgentInsightsAutoFirstRunJob} instead; this sweep only runs projects whose daily schedule is enabled.
 */
@Slf4j
@Singleton
@DisallowConcurrentExecution
@RequiredArgsConstructor(onConstructor_ = @Inject)
public class AgentInsightsReportJob extends Job {

    private static final Lock JOB_LOCK = new Lock("agent_insights_report_job:lock");

    private final @NonNull AgentInsightsJobService agentInsightsJobService;
    private final @NonNull TraceService traceService;
    private final @NonNull AgentInsightsReportPublisher reportPublisher;
    private final @NonNull CipxSkillFlagsDAO skillFlagsDAO;
    private final @NonNull LockService lockService;
    private final @NonNull OpikConfiguration config;

    @Override
    public void doJob(JobExecutionContext context) {
        LocalDate runDate = LocalDate.now(ZoneOffset.UTC);
        Instant periodStart = runDate.minusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant();
        Instant periodEnd = runDate.atStartOfDay(ZoneOffset.UTC).toInstant();

        log.info("Agent Insights report job running for previous UTC day ['{}', '{}')", periodStart, periodEnd);

        var reportConfig = config.getAgentInsightsReport();
        var serviceToggles = config.getServiceToggles();
        // Record duration only when the sweep actually runs (lock acquired), so a lock miss is not counted
        // as a successful sweep. Timing starts at sweep subscription, excluding the lock-wait.
        Mono<Void> timedSweep = Mono.defer(() -> {
            Mono<Void> diagnosticsSweep = serviceToggles.isAgentInsightsActive()
                    ? timed(runSweep(periodStart, periodEnd), AgentInsightsMetrics.SWEEP_DURATION_MS)
                    : Mono.empty();
            Mono<Void> skillReviewsSweep = serviceToggles.isSkillReviewsActive()
                    ? timed(runSkillReviewsSweep(periodStart, periodEnd),
                            AgentInsightsMetrics.SKILL_REVIEWS_SWEEP_DURATION_MS)
                    : Mono.empty();
            // Delay errors so a failed Diagnostics sweep does not skip the skill reviews one.
            return Mono.whenDelayError(diagnosticsSweep, skillReviewsSweep)
                    .doOnSuccess(__ -> log.info("Agent Insights report job completed"));
        });
        // holdUntilExpiry: only one replica runs the sweep per day (idempotent across replicas).
        lockService.bestEffortLock(
                JOB_LOCK,
                timedSweep,
                Mono.defer(() -> {
                    log.debug("Could not acquire lock for Agent Insights report job, another instance is running");
                    return Mono.empty();
                }),
                reportConfig.getJobTimeout().toJavaDuration(),
                reportConfig.getLockWaitTime().toJavaDuration(),
                true)
                .subscribe(
                        __ -> {
                        },
                        error -> log.error("Agent Insights report job failed", error));
    }

    private static Mono<Void> timed(Mono<Void> sweep, LongHistogram histogram) {
        return Mono.defer(() -> {
            long startMillis = System.currentTimeMillis();
            return sweep.doFinally(signalType -> histogram.record(System.currentTimeMillis() - startMillis,
                    signalType == SignalType.ON_COMPLETE
                            ? AgentInsightsMetrics.OUTCOME_SUCCESS
                            : AgentInsightsMetrics.OUTCOME_FAILURE));
        });
    }

    /** Fails if the flags can't be read, so that isn't mistaken for a day without flags. */
    @VisibleForTesting
    public Mono<Void> runSkillReviewsSweep(Instant periodStart, Instant periodEnd) {
        return skillFlagsDAO
                .findFlaggedWorkspaceProjects(periodStart, periodEnd,
                        config.getAgentInsightsReport().getSkillReviewsMaxProjectsPerWorkspace())
                .concatMap(project -> reportPublisher
                        .enqueueSkillReviews(project.projectId(), project.workspaceId(), periodStart, periodEnd)
                        .doOnNext(__ -> AgentInsightsMetrics.REPORTS_ENQUEUED.add(1,
                                AgentInsightsMetrics.ENQUEUE_SKILL_REVIEWS_SUCCESS))
                        .then()
                        .onErrorResume(e -> {
                            AgentInsightsMetrics.REPORTS_ENQUEUED.add(1,
                                    AgentInsightsMetrics.ENQUEUE_SKILL_REVIEWS_FAILURE);
                            log.error("Failed to enqueue skill reviews run for project '{}'", project.projectId(),
                                    RedisErrors.sanitized(e));
                            return Mono.empty();
                        }))
                .then();
    }

    // Visible for testing: the sweep does ONE trace query for the whole enabled set (no per-workspace or
    // per-project loop), filters to projects that had traces, and enqueues each (per-job failure isolated).
    @VisibleForTesting
    public Mono<Void> runSweep(Instant periodStart, Instant periodEnd) {
        return Mono.fromCallable(agentInsightsJobService::findAllEnabled)
                .subscribeOn(Schedulers.boundedElastic())
                .flatMap(jobs -> {
                    if (jobs.isEmpty()) {
                        return Mono.empty();
                    }
                    var pairs = jobs.stream()
                            .map(job -> Pair.of(job.workspaceId(), job.projectId()))
                            .toList();
                    return traceService.getProjectsWithTracesInRange(pairs, periodStart, periodEnd)
                            .flatMapMany(withTraces -> Flux.fromIterable(jobs)
                                    .filter(job -> withTraces.contains(job.projectId())))
                            .concatMap(job -> reportPublisher
                                    .enqueue(job.projectId(), job.workspaceId(), periodStart, periodEnd,
                                            AgentInsightsMetrics.SCHEDULED)
                                    .doOnNext(__ -> AgentInsightsMetrics.REPORTS_ENQUEUED.add(1,
                                            AgentInsightsMetrics.ENQUEUE_SCHEDULED_SUCCESS))
                                    .then()
                                    .onErrorResume(e -> {
                                        // Per-job isolation: a failed enqueue must not skip the rest.
                                        AgentInsightsMetrics.REPORTS_ENQUEUED.add(1,
                                                AgentInsightsMetrics.ENQUEUE_SCHEDULED_FAILURE);
                                        log.error("Failed to enqueue Agent Insights run for project '{}'",
                                                job.projectId(), RedisErrors.sanitized(e));
                                        return Mono.empty();
                                    }))
                            .then();
                });
    }
}
