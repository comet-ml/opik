package com.comet.opik.api.resources.v1.internal;

import com.codahale.metrics.annotation.Timed;
import com.comet.opik.api.EvaluationStarterBuild;
import com.comet.opik.api.EvaluationStarterBuildReport;
import com.comet.opik.api.error.ErrorMessage;
import com.comet.opik.domain.EvaluationStarterService;
import com.comet.opik.infrastructure.ServiceTogglesConfig;
import com.comet.opik.infrastructure.auth.RequestContext;
import com.comet.opik.infrastructure.auth.RequiredPermissions;
import com.comet.opik.infrastructure.auth.WorkspaceUserPermission;
import com.comet.opik.utils.Offload;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.parameters.RequestBody;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.inject.Inject;
import jakarta.inject.Provider;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import ru.vyarus.dropwizard.guice.module.yaml.bind.Config;

import java.util.UUID;

import static com.comet.opik.utils.AsyncUtils.setRequestContext;

/**
 * Where an evaluation starter build reports its result. Internal, so it is reachable only from inside the
 * cluster: Ollie is its one caller. Unlike most {@code /v1/internal} resources it is authenticated by
 * {@code AuthFilter}: Ollie calls with the key the Platform gave its pod, the workspace owner's, which bounds the
 * report to that workspace. It is not the key of the user who asked for the build.
 */
@Path("/v1/internal/evaluation-starters/builds")
@Produces(MediaType.APPLICATION_JSON)
@Consumes(MediaType.APPLICATION_JSON)
@Timed
@Slf4j
@RequiredArgsConstructor(onConstructor_ = @Inject)
@Tag(name = "Evaluation starter build reports", description = "Internal endpoint for evaluation starter build results")
public class EvaluationStarterBuildReportsResource {

    private final @NonNull EvaluationStarterService service;
    private final @NonNull Provider<RequestContext> requestContext;
    private final @NonNull @Config("serviceToggles") ServiceTogglesConfig serviceToggles;

    @POST
    @Path("/{id}/report")
    @Operation(operationId = "reportEvaluationStarterBuild", summary = "Report the result of an evaluation starter build", description = "Called by the build when it finishes: its outcome and, when ready, the proposed cases and checks. Accepted once.", responses = {
            @ApiResponse(responseCode = "200", description = "Build", content = @Content(schema = @Schema(implementation = EvaluationStarterBuild.class))),
            @ApiResponse(responseCode = "400", description = "Bad Request", content = @Content(schema = @Schema(implementation = ErrorMessage.class))),
            @ApiResponse(responseCode = "404", description = "Build not found", content = @Content(schema = @Schema(implementation = ErrorMessage.class))),
            @ApiResponse(responseCode = "409", description = "The build already has a result", content = @Content(schema = @Schema(implementation = ErrorMessage.class)))
    })
    @RequiredPermissions({WorkspaceUserPermission.DATASET_CREATE, WorkspaceUserPermission.PROJECT_DATA_VIEW})
    public Response reportBuild(@PathParam("id") @NotNull UUID id,
            @RequestBody(content = @Content(schema = @Schema(implementation = EvaluationStarterBuildReport.class))) @NotNull @Valid EvaluationStarterBuildReport report) {
        if (!serviceToggles.isEvaluationStartersEnabled()) {
            throw new NotFoundException();
        }
        EvaluationStarterBuild build = service.reportBuild(id, report)
                .transform(Offload::subscribeOnOriginal)
                .contextWrite(ctx -> setRequestContext(ctx, requestContext))
                .block();
        return Response.ok(build).build();
    }
}
