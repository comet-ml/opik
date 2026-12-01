package com.comet.opik.infrastructure;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.constraints.Min;
import lombok.Data;
import reactor.core.scheduler.Schedulers;

import java.util.Objects;

/**
 * Bounds of {@link com.comet.opik.utils.Offload#virtualThreads()}, the request scheduler every resource chain starts
 * on. The thread cap defaults to Jetty's {@code server.maxThreads} and can't be lower, so a request blocked on its
 * Jetty thread always finds a slot; the queue defaults to {@link Schedulers#boundedElastic()}'s.
 */
@Data
public class OffloadConfig {

    @JsonProperty
    private @Min(1) Integer virtualThreadsCap;

    @JsonProperty
    private @Min(1) Integer virtualThreadsQueueSize;

    public int threadCap(int serverMaxThreads) {
        var threadCap = Objects.requireNonNullElse(virtualThreadsCap, serverMaxThreads);
        if (threadCap < serverMaxThreads) {
            throw new IllegalStateException(
                    "offload.virtualThreadsCap must be at least server.maxThreads, or requests queue behind it, cap '%s', server.maxThreads '%s'"
                            .formatted(threadCap, serverMaxThreads));
        }
        return threadCap;
    }

    public int queuedTaskCap() {
        return Objects.requireNonNullElse(virtualThreadsQueueSize, Schedulers.DEFAULT_BOUNDED_ELASTIC_QUEUESIZE);
    }
}
