package com.comet.opik.infrastructure.otlp;

import com.comet.opik.domain.OpenTelemetryService;
import com.comet.opik.domain.ProjectService;
import com.comet.opik.infrastructure.auth.RequestContext;
import com.comet.opik.utils.AsyncUtils;
import com.comet.opik.utils.Offload;
import com.google.inject.Key;
import com.google.inject.servlet.RequestScoper;
import com.google.inject.servlet.ServletScopes;
import io.grpc.Status;
import io.grpc.stub.StreamObserver;
import io.opentelemetry.proto.collector.trace.v1.ExportTraceServiceRequest;
import io.opentelemetry.proto.collector.trace.v1.ExportTraceServiceResponse;
import io.opentelemetry.proto.collector.trace.v1.TraceServiceGrpc;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import jakarta.ws.rs.WebApplicationException;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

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

    @Override
    public void export(ExportTraceServiceRequest request,
            StreamObserver<ExportTraceServiceResponse> responseObserver) {
        var context = AuthenticationInterceptor.REQUEST_CONTEXT.get();
        try (RequestScoper.CloseableScope ignored = ServletScopes
                .scopeRequest(Map.of(Key.get(RequestContext.class), context)).open()) {
            storeSpans(request, context);
        } catch (WebApplicationException exception) {
            int httpStatus = exception.getResponse().getStatus();
            log.warn("Rejected spans batch via OpenTelemetry gRPC with HTTP status '{}'", httpStatus);
            responseObserver.onError(OtlpGrpcStatus.fromHttpStatus(httpStatus)
                    .withDescription(exception.getMessage())
                    .asRuntimeException());
            return;
        } catch (RuntimeException exception) {
            log.error("Failed to store spans batch via OpenTelemetry gRPC", exception);
            responseObserver.onError(Status.INTERNAL
                    .withDescription("Internal server error")
                    .asRuntimeException());
            return;
        }
        responseObserver.onNext(ExportTraceServiceResponse.getDefaultInstance());
        responseObserver.onCompleted();
    }

    private void storeSpans(ExportTraceServiceRequest request, RequestContext context) {
        var fallbackProjectName = context.getHeaders()
                .getOrDefault(RequestContext.PROJECT_NAME, List.of(ProjectService.DEFAULT_PROJECT))
                .getFirst();
        var userName = context.getUserName();
        var workspaceId = context.getWorkspaceId();

        log.info("Received spans batch via OpenTelemetry gRPC in workspaceId '{}'", workspaceId);

        Long stored = openTelemetryService
                .parseAndStoreSpans(request, fallbackProjectName)
                .transform(Offload::subscribeOnOriginal)
                .contextWrite(ctx -> AsyncUtils.setRequestContext(Offload.originalOn(ctx, Offload.virtualThreads()),
                        userName, workspaceId))
                .block();

        log.info("Stored spans via OpenTelemetry gRPC in workspaceId '{}', count '{}'", workspaceId, stored);
    }
}
