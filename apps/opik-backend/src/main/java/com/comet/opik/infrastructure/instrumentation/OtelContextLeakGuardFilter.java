package com.comet.opik.infrastructure.instrumentation;

import io.opentelemetry.api.GlobalOpenTelemetry;
import io.opentelemetry.api.metrics.LongCounter;
import io.opentelemetry.context.Context;
import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;

import java.io.IOException;

/**
 * Restores the OTel context a request started with, if the request leaves a different one current on its thread.
 * <p>
 * Server threads are pooled. A scope that is opened during a request and never closed on that thread leaves its
 * context behind, and the OTel agent then treats every later request on the thread as nested: no HTTP server span
 * and no {@code http.server.request.duration} sample. This filter runs first, so it can put back the context the
 * agent's server instrumentation attached, count the leak and name the request that caused it.
 */
@Slf4j
public class OtelContextLeakGuardFilter implements Filter {

    private final LongCounter leaks = GlobalOpenTelemetry.get()
            .getMeter("opik.otel")
            .counterBuilder("opik_otel_context_leaks_total")
            .setDescription("Requests that left a different OTel context current on their server thread")
            .build();

    @Override
    public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain)
            throws IOException, ServletException {
        var expected = Context.current();
        try {
            chain.doFilter(request, response);
        } finally {
            if (Context.current() != expected) {
                leaks.add(1);
                var httpRequest = (HttpServletRequest) request;
                log.warn(
                        "Request left a different OTel context current on its thread, restored it, method '{}', path '{}'",
                        httpRequest.getMethod(), httpRequest.getRequestURI());
                // Not closed on purpose: this re-attaches the context the agent's server scope expects, so that scope
                // closes cleanly and leaves the thread at the context it had before the request.
                expected.makeCurrent();
            }
        }
    }
}
