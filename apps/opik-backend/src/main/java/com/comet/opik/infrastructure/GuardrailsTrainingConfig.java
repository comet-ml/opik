package com.comet.opik.infrastructure;

import com.fasterxml.jackson.annotation.JsonIgnore;
import io.dropwizard.util.Duration;
import io.dropwizard.validation.MaxDuration;
import io.dropwizard.validation.MinDuration;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.Builder;

import java.util.concurrent.TimeUnit;

/**
 * How guardrail models are trained on opik-inference: where their datasets and adapters live, how the runs in flight
 * are followed, and how many attempts one training gets. Behind {@code serviceToggles.guardrailsFineTuningEnabled}.
 *
 * @param bucket the bucket of a training run's files, when it is not {@code s3Config}'s: the one this deployment's
 *               opik-inference admits through its {@code training_s3_prefixes}
 * @param storagePrefix the key prefix, in that bucket, of a training run's dataset,
 *                      {@code <prefix><workspace_id>/datasets/<run_id>/train.jsonl}, and of the adapter it trains,
 *                      {@code <prefix><workspace_id>/adapters/<run_id>/}; opik-inference admits both as
 *                      {@code s3://<bucket>/<prefix>}. Both are fixed for the deployment's lifetime: a run's files are
 *                      read at the keys they derive, so changing either leaves the files of existing runs behind
 * @param pollInterval how often the runs in flight are polled, by one replica at a time
 * @param startupDelay how long after startup the first poll runs
 * @param lockDuration how long the poll holds its lock, below the interval so the next poll is never skipped
 * @param lostGracePeriod how long a run opik-inference doesn't report is left alone before it is submitted again
 *                        (QUEUED) or failed as lost (RUNNING), counted from the row's last write; at least three
 *                        poll intervals, so one status answer that misses a run does not lose it
 * @param acceptDeadline how long a QUEUED run opik-inference has not accepted (every submit refused, or unanswered
 *                       in time) is submitted again, counted from the run's creation, before it is failed as not
 *                       accepted; at least lostGracePeriod. A run opik-inference accepted and holds in its own queue
 *                       is not subject to it
 * @param callDeadline the deadline of each call to opik-inference about a run, retries included
 * @param maxAttempts how many attempts one training gets: a run that fails with {@code retryable} true is trained
 *                    again as a new attempt until this many were made
 * @param pollEnabled the poll job's kill switch; runs are still submitted on create and retrain
 */
@Builder(toBuilder = true)
public record GuardrailsTrainingConfig(
        @NotBlank String storagePrefix,
        @NotNull @MinDuration(value = 5, unit = TimeUnit.SECONDS) @MaxDuration(value = 1, unit = TimeUnit.HOURS) Duration pollInterval,
        @NotNull @MinDuration(value = 0, unit = TimeUnit.SECONDS) @MaxDuration(value = 30, unit = TimeUnit.MINUTES) Duration startupDelay,
        @NotNull @MinDuration(value = 1, unit = TimeUnit.SECONDS) @MaxDuration(value = 1, unit = TimeUnit.HOURS) Duration lockDuration,
        @NotNull @MinDuration(value = 0, unit = TimeUnit.SECONDS) @MaxDuration(value = 1, unit = TimeUnit.DAYS) Duration lostGracePeriod,
        @NotNull @MinDuration(value = 1, unit = TimeUnit.MINUTES) @MaxDuration(value = 30, unit = TimeUnit.DAYS) Duration acceptDeadline,
        @NotNull @MinDuration(value = 1, unit = TimeUnit.SECONDS) @MaxDuration(value = 5, unit = TimeUnit.MINUTES) Duration callDeadline,
        @Min(1) @Max(10) int maxAttempts,
        boolean pollEnabled,
        String bucket) {

    @JsonIgnore
    @AssertTrue(message = "guardrailsTraining.storagePrefix must be a folder: ending in '/', not starting with one") public boolean isStoragePrefixAFolder() {
        return storagePrefix == null || (storagePrefix.endsWith("/") && !storagePrefix.startsWith("/"));
    }

    @JsonIgnore
    @AssertTrue(message = "guardrailsTraining.lockDuration must be less than pollInterval") public boolean isLockDurationBelowPollInterval() {
        return lockDuration == null || pollInterval == null
                || lockDuration.toMilliseconds() < pollInterval.toMilliseconds();
    }

    @JsonIgnore
    @AssertTrue(message = "guardrailsTraining.lostGracePeriod must be at least three times pollInterval") public boolean isLostGracePeriodAtLeastThreePolls() {
        return lostGracePeriod == null || pollInterval == null
                || lostGracePeriod.toMilliseconds() >= 3 * pollInterval.toMilliseconds();
    }

    @JsonIgnore
    @AssertTrue(message = "guardrailsTraining.acceptDeadline must be at least lostGracePeriod") public boolean isAcceptDeadlineAtLeastLostGracePeriod() {
        return acceptDeadline == null || lostGracePeriod == null
                || acceptDeadline.toMilliseconds() >= lostGracePeriod.toMilliseconds();
    }
}
