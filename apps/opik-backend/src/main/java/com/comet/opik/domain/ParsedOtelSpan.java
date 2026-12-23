package com.comet.opik.domain;

import io.opentelemetry.proto.trace.v1.Span;
import lombok.Builder;
import lombok.NonNull;

import java.util.Set;

/**
 * A received OpenTelemetry span with what ingestion reads from its attributes once.
 *
 * @param projectName          the valid {@code opik.project_name} of the span, else of its resource, or null
 * @param explicitMetadataKeys the {@code opik.metadata.*} keys the received span sets itself
 */
@Builder(toBuilder = true)
record ParsedOtelSpan(@NonNull Span span, @NonNull OpikIdAttributes opikIds, String projectName,
        @NonNull Set<String> explicitMetadataKeys) {
}
