package com.comet.opik.infrastructure;

import io.dropwizard.util.Duration;
import io.dropwizard.validation.MaxDuration;
import io.dropwizard.validation.MinDuration;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import lombok.Builder;

import java.util.concurrent.TimeUnit;

/**
 * The environment registry's cap and how ingestion auto-creates environments. Auto-create is best effort: a trace
 * batch that skips it leaves the name to the next batch that carries it. Defaults live in {@code config.yml}.
 *
 * @param maxPerWorkspace       environments a workspace can hold
 * @param autoCreateConcurrency trace batches one pod auto-creates environments for at once. A batch over the cap is
 *                              skipped
 * @param autoCreateLockWait    how long auto-create waits for the workspace's create lock before it skips the batch
 * @param autoCreateLockLease   how long auto-create holds the create lock at most
 */
@Builder(toBuilder = true)
public record EnvironmentConfig(
        @Min(1) @Max(1000) int maxPerWorkspace,
        @Min(1) @Max(100) int autoCreateConcurrency,
        @NotNull @MinDuration(value = 100, unit = TimeUnit.MILLISECONDS) //
        @MaxDuration(value = 1, unit = TimeUnit.MINUTES) Duration autoCreateLockWait,
        @NotNull @MinDuration(value = 100, unit = TimeUnit.MILLISECONDS) //
        @MaxDuration(value = 5, unit = TimeUnit.MINUTES) Duration autoCreateLockLease) {
}
