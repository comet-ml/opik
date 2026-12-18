package com.comet.opik.api.error;

import com.comet.opik.infrastructure.auth.RequestContext;
import com.comet.opik.infrastructure.db.ClickHouseErrorCodes;
import com.comet.opik.infrastructure.metrics.HttpErrorMetrics;
import io.dropwizard.jersey.errors.LoggingExceptionMapper;
import jakarta.annotation.Priority;
import jakarta.inject.Inject;
import jakarta.inject.Provider;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Request;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.UriInfo;
import lombok.extern.slf4j.Slf4j;

import java.util.List;

/**
 * Catch-all for uncaught throwables (the 5xx path). Counts the error under {@code opik.errors.count}
 * tagged with the root-cause class name, then delegates to {@link LoggingExceptionMapper} to keep the
 * existing logging and {@code 500} rendering behaviour unchanged. A ClickHouse query stopped by its time limit
 * ({@code TIMEOUT_EXCEEDED}) is the one exception: load can pass, so it answers 503 with Retry-After and logs a warning.
 */
@Slf4j
@jakarta.ws.rs.ext.Provider
@Priority(1)
public class OpikGenericExceptionMapper extends LoggingExceptionMapper<Throwable> {

    static final String RETRY_AFTER_SECONDS = "5";

    private final HttpErrorMetrics errorMetrics;
    private final Provider<RequestContext> requestContext;
    private final Provider<Request> request;
    private final Provider<UriInfo> uriInfo;

    @Inject
    public OpikGenericExceptionMapper(HttpErrorMetrics errorMetrics, Provider<RequestContext> requestContext,
            Provider<Request> request, Provider<UriInfo> uriInfo) {
        this.errorMetrics = errorMetrics;
        this.requestContext = requestContext;
        this.request = request;
        this.uriInfo = uriInfo;
    }

    @Override
    public Response toResponse(Throwable exception) {
        errorMetrics.record(exception, request, uriInfo.get(), requestContext);
        if (ClickHouseErrorCodes.hasCode(exception, ClickHouseErrorCodes.TIMEOUT_EXCEEDED)) {
            log.warn("ClickHouse query stopped by its time limit", exception);
            return Response.status(Response.Status.SERVICE_UNAVAILABLE)
                    .header(HttpHeaders.RETRY_AFTER, RETRY_AFTER_SECONDS)
                    .type(MediaType.APPLICATION_JSON_TYPE)
                    .entity(new ErrorMessage(List.of("The query took too long; retry shortly")))
                    .build();
        }
        return super.toResponse(exception);
    }
}
