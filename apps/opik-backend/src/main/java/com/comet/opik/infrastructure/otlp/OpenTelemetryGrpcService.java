package com.comet.opik.infrastructure.otlp;

import com.comet.opik.api.resources.v1.priv.OpenTelemetryResource;
import com.comet.opik.domain.OpenTelemetryService;
import com.comet.opik.domain.ProjectService;
import com.comet.opik.infrastructure.auth.ContextInfoHolder;
import com.comet.opik.infrastructure.auth.RequestAuthenticator;
import com.comet.opik.infrastructure.auth.RequestContext;
import com.comet.opik.infrastructure.usagelimit.UsageLimitService;
import com.comet.opik.utils.AsyncUtils;
import com.comet.opik.utils.Offload;
import com.google.inject.servlet.RequestScoper;
import com.google.inject.servlet.ServletScopes;
import io.grpc.Context;
import io.grpc.Metadata;
import io.grpc.Status;
import io.grpc.stub.StreamObserver;
import io.opentelemetry.proto.collector.trace.v1.ExportTraceServiceRequest;
import io.opentelemetry.proto.collector.trace.v1.ExportTraceServiceResponse;
import io.opentelemetry.proto.collector.trace.v1.TraceServiceGrpc;
import jakarta.inject.Inject;
import jakarta.inject.Provider;
import jakarta.inject.Singleton;
import jakarta.ws.rs.ClientErrorException;
import jakarta.ws.rs.HttpMethod;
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
 * Each call runs the same steps as the HTTP endpoint, in a Guice request scope of its own: {@link RequestAuthenticator}
 * authenticates the metadata as the HTTP headers, for the HTTP endpoint's path, the usage limit applies, and
 * {@link OpenTelemetryService} stores the spans. A failure answers the gRPC status the OTLP specification pairs with
 * the HTTP status the endpoint would have answered.
 */
@Slf4j
@Singleton
@RequiredArgsConstructor(onConstructor_ = @Inject)
class OpenTelemetryGrpcService extends TraceServiceGrpc.TraceServiceImplBase {

    /**
     * The metadata of the current call, which {@link OtlpGrpcServer} puts in the gRPC context, since a unary service
     * method receives only the message.
     */
    static final Context.Key<Metadata> METADATA = Context.key("otlp-metadata");

    /**
     * The path of the HTTP endpoint. Authorizing the call for it applies the same permission and public-endpoint rules
     * as the HTTP endpoint, whichever transport the spans come in on.
     */
    private static final String TRACES_PATH = "%s%s".formatted(OpenTelemetryResource.RESOURCE_PATH,
            OpenTelemetryResource.TRACES_PATH);
    private static final FixedPathUriInfo TRACES_URI_INFO = new FixedPathUriInfo(TRACES_PATH);

    private final @NonNull RequestAuthenticator requestAuthenticator;
    private final @NonNull UsageLimitService usageLimitService;
    private final @NonNull OpenTelemetryService openTelemetryService;
    private final @NonNull Provider<RequestContext> requestContext;

    @Override
    public void export(ExportTraceServiceRequest request,
            StreamObserver<ExportTraceServiceResponse> responseObserver) {
        try (RequestScoper.CloseableScope ignored = ServletScopes.scopeRequest(Map.of()).open()) {
            storeSpans(request, new GrpcMetadataHeaders(METADATA.get()));
        } catch (WebApplicationException exception) {
            int httpStatus = exception.getResponse().getStatus();
            log.warn("Rejected spans batch via OpenTelemetry gRPC with HTTP status '{}'", httpStatus);
            responseObserver.onError(toGrpcStatus(httpStatus)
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

    private void storeSpans(ExportTraceServiceRequest request, GrpcMetadataHeaders headers) {
        var contextInfo = ContextInfoHolder.builder()
                .uriInfo(TRACES_URI_INFO)
                .method(HttpMethod.POST)
                .requiredPermissions(List.of())
                .build();
        requestAuthenticator.authenticate(headers, contextInfo);
        requestContext.get().setHeaders(headers.getRequestHeaders());

        usageLimitService.isQuotaExceeded(requestContext.get())
                .ifPresent(message -> {
                    throw new ClientErrorException(message, HttpStatus.SC_PAYMENT_REQUIRED);
                });

        var fallbackProjectName = headers.getRequestHeaders()
                .getOrDefault(RequestContext.PROJECT_NAME, List.of(ProjectService.DEFAULT_PROJECT))
                .getFirst();
        var userName = requestContext.get().getUserName();
        var workspaceId = requestContext.get().getWorkspaceId();

        log.info("Received spans batch via OpenTelemetry gRPC in workspaceId '{}'", workspaceId);

        Long stored = openTelemetryService
                .parseAndStoreSpans(request, fallbackProjectName)
                .transform(Offload::subscribeOnOriginal)
                .contextWrite(ctx -> AsyncUtils.setRequestContext(Offload.originalOn(ctx, Offload.virtualThreads()),
                        userName, workspaceId))
                .block();

        log.info("Stored spans via OpenTelemetry gRPC in workspaceId '{}', count '{}'", workspaceId, stored);
    }

    /**
     * The gRPC status the OTLP specification pairs with an HTTP status. The client retries {@code UNAVAILABLE} and
     * gives up on the others, as an OTLP/HTTP client does on the HTTP status.
     */
    private static Status toGrpcStatus(int httpStatus) {
        return switch (httpStatus) {
            case HttpStatus.SC_BAD_REQUEST -> Status.INVALID_ARGUMENT;
            case HttpStatus.SC_UNAUTHORIZED -> Status.UNAUTHENTICATED;
            case HttpStatus.SC_PAYMENT_REQUIRED -> Status.RESOURCE_EXHAUSTED;
            case HttpStatus.SC_FORBIDDEN -> Status.PERMISSION_DENIED;
            case HttpStatus.SC_NOT_FOUND -> Status.NOT_FOUND;
            case HttpStatus.SC_CONFLICT -> Status.ABORTED;
            case HttpStatus.SC_TOO_MANY_REQUESTS, HttpStatus.SC_BAD_GATEWAY, HttpStatus.SC_SERVICE_UNAVAILABLE,
                    HttpStatus.SC_GATEWAY_TIMEOUT ->
                Status.UNAVAILABLE;
            default -> httpStatus < HttpStatus.SC_INTERNAL_SERVER_ERROR ? Status.INVALID_ARGUMENT : Status.INTERNAL;
        };
    }
}
