package com.comet.opik.api;

import lombok.Builder;
import lombok.NonNull;

import java.time.Instant;
import java.util.Set;
import java.util.UUID;

/**
 * @param tags the tags the thread registration adds to the thread, at most one past the limit; null when none
 */
@Builder(toBuilder = true)
public record ThreadTimestamps(@NonNull UUID firstTraceId, @NonNull Instant maxLastUpdatedAt, Source firstTraceSource,
        String firstTraceEnvironment, Set<String> tags) {
}
