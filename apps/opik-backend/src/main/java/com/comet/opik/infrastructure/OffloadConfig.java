package com.comet.opik.infrastructure;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import lombok.Data;

import java.util.Objects;

/**
 * Bounds of {@link com.comet.opik.utils.Offload#virtualThreads()}, the request scheduler every resource chain starts
 * on.
 */
@Data
public class OffloadConfig {

    /**
     * Unset by default because its default is {@code server.maxThreads}, which only the server factory knows: the
     * cap can't be lower, so a request blocked on its Jetty thread always finds a slot. Capped well above any Jetty
     * pool to catch a typo; virtual threads cost little memory each.
     */
    @JsonProperty
    private @Min(1) @Max(100_000) Integer virtualThreadsCap;

    /** Tasks queued per thread beyond the cap; once full, new tasks are rejected. */
    @JsonProperty
    private @Min(1) @Max(1_000_000) int virtualThreadsQueueSize;

    public int threadCap(int serverMaxThreads) {
        var threadCap = Objects.requireNonNullElse(virtualThreadsCap, serverMaxThreads);
        if (threadCap < serverMaxThreads) {
            throw new IllegalStateException(
                    "offload.virtualThreadsCap must be at least server.maxThreads, or requests queue behind it, cap '%s', server.maxThreads '%s'"
                            .formatted(threadCap, serverMaxThreads));
        }
        return threadCap;
    }
}
