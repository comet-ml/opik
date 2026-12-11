package com.comet.opik.api.resources.v1.priv;

import com.codahale.metrics.annotation.Timed;
import com.comet.opik.domain.OpenTelemetryService;
import com.comet.opik.domain.ProjectService;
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
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import java.util.List;

@Path("/v1/private/otel/v1")
@Timed
@Slf4j
@RequiredArgsConstructor(onConstructor_ = @Inject)
@Tag(name = "OpenTelemetry Ingestion", description = "Resource to ingest Traces and Spans via OpenTelemetry")
public class OpenTelemetryResource {

    private final @NonNull OpenTelemetryService openTelemetryService;
    private final @NonNull Provider<RequestContext> requestContext;

    @Path("/traces")
    @POST
    @Consumes("application/x-protobuf")
    @UsageLimited
    @RequiredPermissions(WorkspaceUserPermission.TRACE_SPAN_THREAD_LOG)
    public Response receiveProtobufTraces(
            @Schema(implementation = JsonNode.class, ref = "JsonNode") @NotNull @Valid ExportTraceServiceRequest request) {
        return handleOtelTraceRequest(request);
    }

    @Path("/traces")
    @POST
    @Consumes(MediaType.APPLICATION_JSON)
    @UsageLimited
    @RequiredPermissions(WorkspaceUserPermission.TRACE_SPAN_THREAD_LOG)
    public Response receiveJsonTraces(
            @Schema(implementation = JsonNode.class, ref = "JsonNode") @NotNull @Valid ExportTraceServiceRequest request) {
        return handleOtelTraceRequest(request);
    }

    // A request with no entity arrives here as null, which parseAndStoreSpans declares @NonNull and so
    // raised an NPE from inside the service — answering 500 for a body the caller never sent. @NotNull on
    // both endpoints above rejects it in the validation layer instead, before this method runs and before
    // the "Received spans batch" log line announces a batch that never arrived.
    private Response handleOtelTraceRequest(ExportTraceServiceRequest traceRequest) {
        var fallbackProjectName = requestContext.get().getHeaders()
                .getOrDefault(RequestContext.PROJECT_NAME, List.of(ProjectService.DEFAULT_PROJECT))
                .getFirst();
        var userName = requestContext.get().getUserName();
        var workspaceId = requestContext.get().getWorkspaceId();

        log.info("Received spans batch via OpenTelemetry in workspaceId '{}'", workspaceId);

        Long stored = openTelemetryService
                .parseAndStoreSpans(traceRequest, fallbackProjectName)
                .transform(Offload::subscribeOnOriginal)
                .contextWrite(ctx -> AsyncUtils.setRequestContext(Offload.originalOn(ctx, Offload.virtualThreads()),
                        userName, workspaceId))
                .block();

        log.info("Stored {} spans via OpenTelemetry in workspaceId '{}'", stored, workspaceId);

        // Return a successful HTTP response
        return Response.ok().build();
    }
}
