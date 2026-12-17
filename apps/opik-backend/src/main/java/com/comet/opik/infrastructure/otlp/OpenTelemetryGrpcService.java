package com.comet.opik.infrastructure.otlp;

import com.comet.opik.api.validation.MaxSpans;
import com.comet.opik.domain.OpenTelemetryService;
import com.comet.opik.domain.ProjectService;
import com.comet.opik.infrastructure.auth.RequestContext;
import com.comet.opik.infrastructure.ratelimit.RateLimitEnforcer;
import com.comet.opik.utils.AsyncUtils;
import com.comet.opik.utils.Offload;
import com.google.inject.Key;
import com.google.inject.servlet.RequestScoper;
import com.google.inject.servlet.ServletScopes;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.stub.StreamObserver;
import io.opentelemetry.proto.collector.trace.v1.ExportTraceServiceRequest;
import io.opentelemetry.proto.collector.trace.v1.ExportTraceServiceResponse;
import io.opentelemetry.proto.collector.trace.v1.TraceServiceGrpc;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import jakarta.ws.rs.ClientErrorException;
import jakarta.ws.rs.WebApplicationException;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.hc.core5.http.HttpStatus;

import java.util.List;
import java.util.Map;

/**
 * The OTLP gRPC {@code TraceService}: the gRPC entry point of the OpenTelemetry trace ingestion, next to the HTTP one
 * in {@code OpenTelemetryResource}.
 * <p>
 * {@link AuthenticationInterceptor} has authenticated the call and applied the usage limit by the time its message
 * arrives. Each call stores the spans through {@link OpenTelemetryService} in a Guice request scope of its own, seeded
 * with the call's {@link RequestContext}. A failure answers the gRPC status the OTLP specification pairs with the HTTP
 * status the endpoint would have answered.
 */
@Slf4j
@Singleton
@RequiredArgsConstructor(onConstructor_ = @Inject)
class OpenTelemetryGrpcService extends TraceServiceGrpc.TraceServiceImplBase {

    private final @NonNull OpenTelemetryService openTelemetryService;
    private final @NonNull RateLimitEnforcer rateLimitEnforcer;

    @Override
    public void export(ExportTraceServiceRequest request,
            StreamObserver<ExportTraceServiceResponse> responseObserver) {
        var context = AuthenticationInterceptor.REQUEST_CONTEXT.get();
        var fallbackProjectName = context.getHeaders()
                .getOrDefault(RequestContext.PROJECT_NAME, List.of(ProjectService.DEFAULT_PROJECT))
                .getFirst();
        var userName = context.getUserName();
        var workspaceId = context.getWorkspaceId();

        log.info("Received spans batch via OpenTelemetry gRPC in workspaceId '{}'", workspaceId);

        // Subscribes instead of blocking, so the call holds no request-scheduler thread while the spans are stored;
        // the scope covers only the chain's assembly, which runs here
        try (RequestScoper.CloseableScope ignored = ServletScopes
                .scopeRequest(Map.of(Key.get(RequestContext.class), context)).open()) {
            long spans = RateLimitEnforcer.countSpans(request);
            if (spans > MaxSpans.MAX) {
                throw new ClientErrorException("The request body " + MaxSpans.MESSAGE,
                        HttpStatus.SC_UNPROCESSABLE_ENTITY);
            }
            rateLimitEnforcer.enforce(spans);
            openTelemetryService
                    .parseAndStoreSpans(request, fallbackProjectName)
                    .transform(Offload::subscribeOnOriginal)
                    .contextWrite(ctx -> AsyncUtils.setRequestContext(
                            Offload.originalOn(ctx, Offload.virtualThreads()), userName, workspaceId))
                    .subscribe(
                            stored -> {
                                log.info("Stored spans via OpenTelemetry gRPC in workspaceId '{}', count '{}'",
                                        workspaceId, stored);
                                responseObserver.onNext(ExportTraceServiceResponse.getDefaultInstance());
                                responseObserver.onCompleted();
                            },
                            exception -> responseObserver.onError(toStatusException(exception, context)));
        } catch (RuntimeException exception) {
            responseObserver.onError(toStatusException(exception, context));
        }
    }

    /**
     * A 429 from the rate limit carries {@code RateLimit-Reset} in the request context, which becomes the
     * {@code RetryInfo} delay.
     */
    private static StatusRuntimeException toStatusException(Throwable exception, RequestContext context) {
        if (exception instanceof WebApplicationException webApplicationException) {
            int httpStatus = webApplicationException.getResponse().getStatus();
            log.warn("Rejected spans batch via OpenTelemetry gRPC with HTTP status '{}'", httpStatus);
            var retryAfter = context.getHeaders().get(RequestContext.RATE_LIMIT_RESET);
            if (httpStatus == HttpStatus.SC_TOO_MANY_REQUESTS && retryAfter != null && !retryAfter.isEmpty()) {
                return OtlpRetryInfo.unavailable(exception.getMessage(), Long.parseLong(retryAfter.getFirst()));
            }
            return OtlpGrpcStatus.fromHttpStatus(httpStatus)
                    .withDescription(exception.getMessage())
                    .asRuntimeException();
        }
        log.error("Failed to store spans batch via OpenTelemetry gRPC", exception);
        return Status.INTERNAL.withDescription("Internal server error").asRuntimeException();
    }
}
