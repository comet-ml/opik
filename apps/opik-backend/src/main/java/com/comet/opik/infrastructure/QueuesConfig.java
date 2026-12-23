package com.comet.opik.infrastructure;

import com.comet.opik.infrastructure.queues.RqQueueConfig;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonProperty;
import io.dropwizard.util.Duration;
import io.dropwizard.validation.MaxDuration;
import io.dropwizard.validation.MinDuration;
import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotNull;
import lombok.Data;
import lombok.NonNull;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

@Data
public class QueuesConfig {

    @Valid @NotNull @JsonProperty
    private boolean enabled;

    @Valid @NotNull @JsonProperty
    @MinDuration(value = 1, unit = TimeUnit.MINUTES)
    private Duration defaultJobTtl;

    @Valid @NotNull @JsonProperty
    @MinDuration(value = 1, unit = TimeUnit.SECONDS)
    @MaxDuration(value = 1, unit = TimeUnit.DAYS)
    private Duration defaultResultTtl;

    @Valid @NotNull @JsonProperty
    @MinDuration(value = 1, unit = TimeUnit.MINUTES)
    @MaxDuration(value = 1, unit = TimeUnit.DAYS)
    private Duration defaultFailureTtl;

    @Valid @NotNull @JsonProperty
    @MinDuration(value = 1, unit = TimeUnit.MINUTES)
    @MaxDuration(value = 2, unit = TimeUnit.DAYS)
    private Duration defaultJobTimeout;

    @Valid @NotNull @JsonProperty
    private Map<String, RqQueueConfig> queues = Map.of();

    public RqQueueConfig getQueueOrDefault(@NonNull String queueName) {
        return resolve(queues.get(queueName));
    }

    private RqQueueConfig resolve(RqQueueConfig queueOrNull) {
        var queue = Optional.ofNullable(queueOrNull);
        return RqQueueConfig.builder()
                .jobTTl(queue.map(RqQueueConfig::jobTTl).orElse(defaultJobTtl))
                .resultTtl(queue.map(RqQueueConfig::resultTtl).orElse(defaultResultTtl))
                .failureTtl(queue.map(RqQueueConfig::failureTtl).orElse(defaultFailureTtl))
                .jobTimeout(queue.map(RqQueueConfig::jobTimeout).orElse(defaultJobTimeout))
                .build();
    }

    /**
     * RQ can mark a job failed while it still runs, and then expires its hash after failureTtl: keeping failureTtl
     * at least jobTimeout, itself above the run timeout, means no valid config expires a running job.
     */
    @JsonIgnore
    @AssertTrue(message = "queues: failureTtl must be at least jobTimeout, for the defaults and every queue") public boolean isFailureTtlAtLeastJobTimeout() {
        // Left to @NotNull to report.
        if (defaultFailureTtl == null || defaultJobTimeout == null || queues == null) {
            return true;
        }
        return Stream.concat(Stream.of(resolve(null)), queues.values().stream().map(this::resolve))
                .allMatch(queue -> queue.failureTtl().toSeconds() >= queue.jobTimeout().toSeconds());
    }
}
