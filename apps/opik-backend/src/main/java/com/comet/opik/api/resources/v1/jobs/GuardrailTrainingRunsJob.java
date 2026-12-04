package com.comet.opik.api.resources.v1.jobs;

import com.comet.opik.domain.GuardrailTrainingService;
import com.comet.opik.infrastructure.GuardrailsTrainingConfig;
import com.comet.opik.infrastructure.lock.LockService;
import io.dropwizard.jobs.Job;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import lombok.NonNull;
import lombok.extern.slf4j.Slf4j;
import org.quartz.DisallowConcurrentExecution;
import org.quartz.InterruptableJob;
import org.quartz.JobExecutionContext;
import org.quartz.UnableToInterruptJobException;
import reactor.core.Disposable;
import reactor.core.publisher.Mono;
import ru.vyarus.dropwizard.guice.module.yaml.bind.Config;

import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static com.comet.opik.infrastructure.lock.LockService.Lock;

/**
 * Follows the guardrail training runs in flight on opik-inference. Every replica fires it every
 * {@code guardrailsTraining.pollInterval}, and the leader lock, leased for {@code lockDuration}, lets one poll through
 * per interval across the replicas. The poll itself is {@link GuardrailTrainingService#poll()}. The lease bounds the
 * lock, not the poll: {@code doJob} returns once subscribed, so a poll slower than the lease overlaps the next one, on
 * this replica or another. An overlap is harmless: the rows are written from in flight only, so a final status is
 * never stepped back, a second lost mark writes nothing and retries nothing, and a submit under the same run id is the
 * same run on opik-inference. At most a run is submitted twice, or a RUNNING row reads QUEUED from an older view until
 * the next poll.
 */
@Slf4j
@Singleton
@DisallowConcurrentExecution
public class GuardrailTrainingRunsJob extends Job implements InterruptableJob {

    private static final Lock LEADER_LOCK = new Lock("guardrail_training_runs:leader");

    private final AtomicBoolean interrupted = new AtomicBoolean(false);
    private final AtomicReference<Disposable> subscription = new AtomicReference<>();
    private final GuardrailsTrainingConfig config;
    private final GuardrailTrainingService trainingService;
    private final LockService lockService;

    @Inject
    public GuardrailTrainingRunsJob(@NonNull @Config("guardrailsTraining") GuardrailsTrainingConfig config,
            @NonNull GuardrailTrainingService trainingService, @NonNull LockService lockService) {
        this.config = config;
        this.trainingService = trainingService;
        this.lockService = lockService;
    }

    @Override
    public void doJob(JobExecutionContext context) {
        if (interrupted.get()) {
            return;
        }
        Disposable disposable = lockService.bestEffortLock(
                LEADER_LOCK,
                Mono.fromRunnable(() -> {
                    int moved = trainingService.poll();
                    if (moved > 0) {
                        log.info("Guardrail training runs poll moved '{}' runs", moved);
                    }
                }),
                Mono.fromRunnable(
                        () -> log.debug("Another instance is polling the guardrail training runs, skipping")),
                config.lockDuration().toJavaDuration(),
                Duration.ZERO,
                true)
                .subscribe(
                        __ -> {
                        },
                        error -> log.error("Guardrail training runs poll failed", error));
        subscription.set(disposable);
    }

    @Override
    public void interrupt() throws UnableToInterruptJobException {
        interrupted.set(true);
        Optional.ofNullable(subscription.getAndSet(null)).ifPresent(Disposable::dispose);
        log.info("GuardrailTrainingRunsJob interrupted, cancelling any in-flight poll");
    }
}
