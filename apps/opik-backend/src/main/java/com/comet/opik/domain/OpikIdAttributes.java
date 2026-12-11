package com.comet.opik.domain;

import lombok.Builder;

import java.util.UUID;

/**
 * The {@code opik.trace_id}, {@code opik.span_id} and {@code opik.parent_span_id} values of an OpenTelemetry span,
 * parsed once per span. Each is null when the span does not set it to a UUIDv7.
 *
 * @param invalid whether the span sets any of them to a value that is not a UUIDv7, which Opik ignores
 */
@Builder(toBuilder = true)
public record OpikIdAttributes(UUID traceId, UUID spanId, UUID parentSpanId, boolean invalid) {

    public static final OpikIdAttributes NONE = OpikIdAttributes.builder().build();
}
