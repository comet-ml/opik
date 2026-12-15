package com.comet.opik.infrastructure;

import com.comet.opik.infrastructure.queues.RqQueueConfig;
import com.fasterxml.jackson.annotation.JsonProperty;
import io.dropwizard.util.Duration;
import io.dropwizard.validation.MaxDuration;
import io.dropwizard.validation.MinDuration;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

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

    public RqQueueConfig getQueueOrDefault(String queueName) {
        var queue = Optional.ofNullable(queues.get(queueName));
        return RqQueueConfig.builder()
                .jobTTl(queue.map(RqQueueConfig::getJobTTl).orElse(defaultJobTtl))
                .resultTtl(queue.map(RqQueueConfig::getResultTtl).orElse(defaultResultTtl))
                .failureTtl(queue.map(RqQueueConfig::getFailureTtl).orElse(defaultFailureTtl))
                .jobTimeout(queue.map(RqQueueConfig::getJobTimeout).orElse(defaultJobTimeout))
                .build();
    }

}
