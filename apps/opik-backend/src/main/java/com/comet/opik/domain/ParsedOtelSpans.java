package com.comet.opik.domain;

import lombok.Builder;
import lombok.NonNull;

import java.util.List;
import java.util.Set;

/**
 * The spans of one OTLP export, parsed once, with what parsing dropped so the service can log it.
 *
 * @param integrationName the first valid instrumentation scope name, or null
 */
@Builder(toBuilder = true)
record ParsedOtelSpans(
        @NonNull List<ParsedOtelSpan> spans,
        String integrationName,
        long skippedSpans,
        @NonNull Set<String> skippedProjectNames,
        long skippedEnvironmentSpans,
        long skippedResourceMetadataSpans) {
}
