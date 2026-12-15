package com.comet.opik.infrastructure.instrumentation;

import io.opentelemetry.api.GlobalOpenTelemetry;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.context.Context;
import lombok.experimental.UtilityClass;

@UtilityClass
public class InstrumentAsyncUtils {

    public static final String TRACER_NAME = "com.comet.opik";

    public record Segment(Span span) {
    }

    /**
     * Starts a span for a reactive operation, as a child of the caller's current context.
     * <p>
     * The span is never made current: a segment ends on whatever thread the reactive chain completes on, and a scope
     * closed on another thread leaves its context on the opening thread. On a server thread, that stale context makes
     * the OTel agent skip the HTTP server span, and the request metrics, of every later request on that thread.
     */
    public static Segment startSegment(String segmentName, String product, String operationName) {

        Tracer tracer = GlobalOpenTelemetry.get().getTracer(TRACER_NAME);

        Span span = tracer
                .spanBuilder("custom-reactive-%s".formatted(segmentName))
                .setParent(Context.current())
                .startSpan()
                .setAttribute("product", product)
                .setAttribute("operation", operationName);

        return new Segment(span);
    }

    public static void endSegment(Segment segment) {
        if (segment != null) {
            segment.span().end();
        }
    }
}
