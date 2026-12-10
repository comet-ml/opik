package com.comet.opik.infrastructure;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import lombok.Builder;

import java.util.Objects;

/**
 * Bounds of {@link com.comet.opik.utils.Offload#virtualThreads()}, the request scheduler every resource chain starts
 * on. Defaults live in {@code config.yml}; {@link OpikConfiguration#isOffloadCapAtLeastServerMaxThreads()} keeps the
 * cap at or above {@code server.maxThreads}.
 *
 * @param virtualThreadsCap       unset by default because its default is {@code server.maxThreads}, which only the
 *                                server factory knows: the cap can't be lower, so a request blocked on its Jetty
 *                                thread always finds a slot. Capped well above any Jetty pool to catch a typo; virtual
 *                                threads cost little memory each
 * @param virtualThreadsQueueSize tasks queued per thread beyond the cap; once full, new tasks are rejected
 */
@Builder(toBuilder = true)
public record OffloadConfig(
        @Min(1) @Max(100_000) Integer virtualThreadsCap,
        @Min(1) @Max(1_000_000) int virtualThreadsQueueSize) {

    /** The configured cap, or {@code server.maxThreads} when unset. */
    public int threadCap(int serverMaxThreads) {
        return Objects.requireNonNullElse(virtualThreadsCap, serverMaxThreads);
    }
}
