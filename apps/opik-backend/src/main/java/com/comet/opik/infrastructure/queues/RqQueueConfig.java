package com.comet.opik.infrastructure.queues;

import com.fasterxml.jackson.annotation.JsonProperty;
import io.dropwizard.util.Duration;
import io.dropwizard.validation.MaxDuration;
import io.dropwizard.validation.MinDuration;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import lombok.Builder;
import lombok.Data;

import java.util.concurrent.TimeUnit;

/**
 * Configuration for RQ queue behavior.
 *
 * TTL settings are configured at the queue level, not per message.
 * This ensures consistent behavior for all jobs in a queue.
 */
@Data
@Builder
public class RqQueueConfig {

    @Valid @NotNull @JsonProperty
    private final Duration jobTTl;

    @Valid @NotNull @JsonProperty
    @MinDuration(value = 1, unit = TimeUnit.SECONDS)
    @MaxDuration(value = 1, unit = TimeUnit.DAYS)
    private final Duration resultTtl;

    @Valid @NotNull @JsonProperty
    @MinDuration(value = 1, unit = TimeUnit.MINUTES)
    @MaxDuration(value = 1, unit = TimeUnit.DAYS)
    private final Duration failureTtl;

    @Valid @NotNull @JsonProperty
    @MinDuration(value = 1, unit = TimeUnit.MINUTES)
    @MaxDuration(value = 2, unit = TimeUnit.DAYS)
    private final Duration jobTimeout;

}
