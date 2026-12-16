package com.comet.opik.infrastructure.queues;

import io.dropwizard.util.Duration;
import io.dropwizard.validation.MaxDuration;
import io.dropwizard.validation.MinDuration;
import jakarta.validation.constraints.NotNull;
import lombok.Builder;

import java.util.concurrent.TimeUnit;

/**
 * Configuration for RQ queue behavior.
 *
 * TTL settings are configured at the queue level, not per message.
 * This ensures consistent behavior for all jobs in a queue.
 * Every setting but {@code jobTTl} is optional: unset, the queues.default* value applies
 * ({@code QueuesConfig#getQueueOrDefault}).
 */
@Builder(toBuilder = true)
public record RqQueueConfig(
        @NotNull Duration jobTTl,
        @MinDuration(value = 1, unit = TimeUnit.SECONDS) @MaxDuration(value = 1, unit = TimeUnit.DAYS) Duration resultTtl,
        @MinDuration(value = 1, unit = TimeUnit.MINUTES) @MaxDuration(value = 1, unit = TimeUnit.DAYS) Duration failureTtl,
        @MinDuration(value = 1, unit = TimeUnit.MINUTES) @MaxDuration(value = 2, unit = TimeUnit.DAYS) Duration jobTimeout) {
}
