package com.comet.opik.api.resources.v1.priv;

import com.codahale.metrics.annotation.Timed;
import com.comet.opik.domain.OpenTelemetryService;
import com.comet.opik.domain.ProjectService;
import com.comet.opik.domain.mapping.OpenTelemetryEventsMapper;
import com.comet.opik.infrastructure.auth.RequestAuthenticator;
import com.comet.opik.infrastructure.auth.RequestContext;
import com.comet.opik.infrastructure.auth.RequiredPermissions;
import com.comet.opik.infrastructure.auth.WorkspaceUserPermission;
import com.comet.opik.infrastructure.usagelimit.UsageLimited;
import com.comet.opik.utils.AsyncUtils;
import com.comet.opik.utils.Offload;
import com.fasterxml.jackson.databind.JsonNode;
import io.opentelemetry.proto.collector.trace.v1.ExportTraceServiceRequest;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.inject.Inject;
import jakarta.inject.Provider;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.HttpMethod;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.UriInfo;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import java.util.List;

@Path(OpenTelemetryResource.RESOURCE_PATH)
@Timed
@Slf4j
@RequiredArgsConstructor(onConstructor_ = @Inject)
@Tag(name = "OpenTelemetry Ingestion", description = "Resource to ingest Traces and Spans via OpenTelemetry")
public class OpenTelemetryResource {

    /**
     * The paths of the trace endpoint, which the OTLP gRPC entry point authorizes its calls for, so both transports
     * apply the same permission and public-endpoint rules.
     */
    public static final String RESOURCE_PATH = "/v1/private/otel/v1";
    public static final String TRACES_PATH = "/traces";

    private final @NonNull OpenTelemetryService openTelemetryService;
    private final @NonNull Provider<RequestContext> requestContext;
    private final @NonNull RequestAuthenticator authenticator;

    @Path(TRACES_PATH)
    @POST
    @Consumes("application/x-protobuf")
    @UsageLimited
    @RequiredPermissions(WorkspaceUserPermission.TRACE_SPAN_THREAD_LOG)
    public Response receiveProtobufTraces(
            @Schema(implementation = JsonNode.class, ref = "JsonNode") @NotNull @Valid ExportTraceServiceRequest request,
            @Context HttpHeaders headers, @Context UriInfo uriInfo) {
        return handleOtelTraceRequest(request, headers, uriInfo);
    }

    @Path(TRACES_PATH)
    @POST
    @Consumes(MediaType.APPLICATION_JSON)
    @UsageLimited
    @RequiredPermissions(WorkspaceUserPermission.TRACE_SPAN_THREAD_LOG)
    public Response receiveJsonTraces(
            @Schema(implementation = JsonNode.class, ref = "JsonNode") @NotNull @Valid ExportTraceServiceRequest request,
            @Context HttpHeaders headers, @Context UriInfo uriInfo) {
        return handleOtelTraceRequest(request, headers, uriInfo);
    }

    /**
     * The GenAI evaluations become feedback scores, which need the annotate permission the score endpoints require.
     * The endpoint can't require it, since a caller allowed to log but not annotate still stores its spans, so only a
     * request carrying scores is checked: the check is another authentication call. Checked on the request thread,
     * as authenticating sets the request context. A check that fails stores the spans without the scores rather
     * than failing the export, which would lose the spans too. The OTLP gRPC entry point checks its calls here too.
     */
    public static boolean mayStoreScores(@NonNull RequestAuthenticator authenticator,
            @NonNull ExportTraceServiceRequest traceRequest, @NonNull HttpHeaders headers, @NonNull UriInfo uriInfo,
            String workspaceId) {
        if (!OpenTelemetryEventsMapper.carriesFeedbackScores(traceRequest)) {
            return true;
        }
        var permission = WorkspaceUserPermission.TRACE_SPAN_THREAD_ANNOTATE.getValue();
        try {
            if (authenticator.isGranted(headers, uriInfo, HttpMethod.POST,
                    WorkspaceUserPermission.TRACE_SPAN_THREAD_ANNOTATE)) {
                return true;
            }
            log.info("Storing the spans without their scores, the caller lacks permission '{}', workspaceId '{}'",
                    permission, workspaceId);
        } catch (RuntimeException checkFailed) {
            // Only the type: an authentication error's message can quote the request's credentials
            log.warn(
                    "Storing the spans without their scores, checking permission '{}' failed, workspaceId '{}', exception '{}'",
                    permission, workspaceId, checkFailed.getClass().getSimpleName());
        }
        return false;
    }

    // A request with no entity arrives here as null, which parseAndStoreSpans declares @NonNull and so
    // raised an NPE from inside the service — answering 500 for a body the caller never sent. @NotNull on
    // both endpoints above rejects it in the validation layer instead, before this method runs and before
    // the "Received spans batch" log line announces a batch that never arrived.
    private Response handleOtelTraceRequest(ExportTraceServiceRequest traceRequest, HttpHeaders headers,
            UriInfo uriInfo) {
        var fallbackProjectName = requestContext.get().getHeaders()
                .getOrDefault(RequestContext.PROJECT_NAME, List.of(ProjectService.DEFAULT_PROJECT))
                .getFirst();
        var userName = requestContext.get().getUserName();
        var workspaceId = requestContext.get().getWorkspaceId();

        log.info("Received spans batch via OpenTelemetry in workspaceId '{}'", workspaceId);

        boolean storeScores = mayStoreScores(authenticator, traceRequest, headers, uriInfo, workspaceId);

        Long stored = openTelemetryService
                .parseAndStoreSpans(traceRequest, fallbackProjectName, storeScores)
                .transform(Offload::subscribeOnOriginal)
                .contextWrite(ctx -> AsyncUtils.setRequestContext(Offload.originalOn(ctx, Offload.virtualThreads()),
                        userName, workspaceId))
                .block();

        log.info("Stored {} spans via OpenTelemetry in workspaceId '{}'", stored, workspaceId);

        // Return a successful HTTP response
        return Response.ok().build();
    }
}
