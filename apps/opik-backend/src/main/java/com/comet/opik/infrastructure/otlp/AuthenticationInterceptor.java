package com.comet.opik.infrastructure.otlp;

import com.comet.opik.api.resources.v1.priv.OpenTelemetryResource;
import com.comet.opik.infrastructure.auth.RequestAuthenticator;
import com.comet.opik.infrastructure.auth.RequestContext;
import com.comet.opik.infrastructure.auth.WorkspaceUserPermission;
import com.comet.opik.infrastructure.usagelimit.UsageLimitService;
import com.google.inject.servlet.RequestScoper;
import com.google.inject.servlet.ServletScopes;
import io.grpc.Context;
import io.grpc.Contexts;
import io.grpc.Metadata;
import io.grpc.ServerCall;
import io.grpc.ServerCallHandler;
import io.grpc.ServerInterceptor;
import io.grpc.Status;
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
 * Authenticates a call from its metadata and applies the usage limit as soon as its headers arrive, before the server
 * asks for its message, as {@code AuthFilter} does before the HTTP endpoint reads the body. A rejected call closes
 * right away and gives its admission permit back, so a client without a valid key can't hold one by stalling.
 * <p>
 * The call authenticates as the HTTP headers, for the HTTP endpoint's path, so the same permission and public-endpoint
 * rules apply whichever transport the spans come in on. The authenticated {@link RequestContext} goes on in the gRPC
 * context, since a unary service method receives only the message.
 */
@Slf4j
@Singleton
@RequiredArgsConstructor(onConstructor_ = @Inject)
class AuthenticationInterceptor implements ServerInterceptor {

    static final Context.Key<RequestContext> REQUEST_CONTEXT = Context.key("otlp-request-context");
    static final Context.Key<GrpcMetadataHeaders> HEADERS = Context.key("otlp-headers");

    static final FixedPathUriInfo TRACES_URI_INFO = new FixedPathUriInfo(
            "%s%s".formatted(OpenTelemetryResource.RESOURCE_PATH, OpenTelemetryResource.TRACES_PATH));

    private final @NonNull RequestAuthenticator requestAuthenticator;
    private final @NonNull UsageLimitService usageLimitService;
    private final @NonNull Provider<RequestContext> requestContext;

    @Override
    public <ReqT, RespT> ServerCall.Listener<ReqT> interceptCall(ServerCall<ReqT, RespT> call, Metadata headers,
            ServerCallHandler<ReqT, RespT> next) {
        var grpcHeaders = new GrpcMetadataHeaders(headers);
        RequestContext authenticated;
        try (RequestScoper.CloseableScope ignored = ServletScopes.scopeRequest(Map.of()).open()) {
            authenticated = authenticate(grpcHeaders);
        } catch (WebApplicationException exception) {
            int httpStatus = exception.getResponse().getStatus();
            log.debug("Rejected OpenTelemetry gRPC call with HTTP status '{}'", httpStatus);
            call.close(OtlpGrpcStatus.fromHttpStatus(httpStatus).withDescription(exception.getMessage()),
                    new Metadata());
            return new ServerCall.Listener<>() {
            };
        } catch (RuntimeException exception) {
            // The class only: the message of an auth or cache failure can carry the API key
            log.error("Failed to authenticate OpenTelemetry gRPC call, exception '{}'", exception.getClass().getName());
            call.close(Status.INTERNAL.withDescription("Internal server error"), new Metadata());
            return new ServerCall.Listener<>() {
            };
        }
        return Contexts.interceptCall(Context.current()
                .withValue(REQUEST_CONTEXT, authenticated)
                .withValue(HEADERS, grpcHeaders), call, headers, next);
    }

    private RequestContext authenticate(GrpcMetadataHeaders headers) {
        requestAuthenticator.authenticate(headers, TRACES_URI_INFO, HttpMethod.POST,
                List.of(WorkspaceUserPermission.TRACE_SPAN_THREAD_LOG.getValue()));
        var context = requestContext.get();
        context.setHeaders(headers.getRequestHeaders());
        usageLimitService.isQuotaExceeded(context)
                .ifPresent(message -> {
                    throw new ClientErrorException(message, HttpStatus.SC_PAYMENT_REQUIRED);
                });
        return context;
    }
}
