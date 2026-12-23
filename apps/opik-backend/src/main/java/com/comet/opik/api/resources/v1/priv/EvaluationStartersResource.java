package com.comet.opik.api.resources.v1.priv;

import com.codahale.metrics.annotation.Timed;
import com.comet.opik.api.Dataset;
import com.comet.opik.api.EvaluationStarter;
import com.comet.opik.api.EvaluationStarterBuild;
import com.comet.opik.api.EvaluationStarterBuildRequest;
import com.comet.opik.api.EvaluationStarterGuide;
import com.comet.opik.api.EvaluationStarterOffer;
import com.comet.opik.api.EvaluationStarterProposal;
import com.comet.opik.api.error.ErrorMessage;
import com.comet.opik.domain.EvaluationStarterService;
import com.comet.opik.infrastructure.ServiceTogglesConfig;
import com.comet.opik.infrastructure.auth.RequestContext;
import com.comet.opik.infrastructure.auth.RequiredPermissions;
import com.comet.opik.infrastructure.auth.WorkspaceUserPermission;
import com.comet.opik.infrastructure.ratelimit.RateLimited;
import com.comet.opik.infrastructure.redaction.RedactionGuard;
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
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.HeaderParam;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import ru.vyarus.dropwizard.guice.module.yaml.bind.Config;

import java.util.UUID;

import static com.comet.opik.utils.AsyncUtils.setRequestContext;

@Path("/v1/private/evaluation-starters")
@Produces(MediaType.APPLICATION_JSON)
@Consumes(MediaType.APPLICATION_JSON)
@Timed
@Slf4j
@RequiredArgsConstructor(onConstructor_ = @Inject)
@Tag(name = "Evaluation Starters", description = "Ready-made dataset and test suite definitions offered per project")
public class EvaluationStartersResource {

    private static final String IDEMPOTENCY_KEY = "Idempotency-Key";

    private final @NonNull EvaluationStarterService service;
    private final @NonNull Provider<RequestContext> requestContext;
    private final @NonNull @Config("serviceToggles") ServiceTogglesConfig serviceToggles;

    @GET
    @Operation(operationId = "getEvaluationStarters", summary = "Get evaluation starters of a project", description = "Returns the starter list for a project, which starters it already has a dataset or test suite for, and whether it has enough traces to build from.", responses = {
            @ApiResponse(responseCode = "200", description = "Evaluation starters", content = @Content(schema = @Schema(implementation = EvaluationStarterOffer.class))),
            @ApiResponse(responseCode = "403", description = "The caller lacks project data view or dataset create", content = @Content(schema = @Schema(implementation = ErrorMessage.class))),
            @ApiResponse(responseCode = "404", description = "Project not found", content = @Content(schema = @Schema(implementation = ErrorMessage.class)))
    })
    @RequiredPermissions({WorkspaceUserPermission.DATASET_CREATE, WorkspaceUserPermission.PROJECT_DATA_VIEW})
    public Response get(@QueryParam("project_id") @NotNull UUID projectId) {
        requireEnabled();
        EvaluationStarterOffer offer = service.getOffer(projectId)
                .transform(Offload::subscribeOnOriginal)
                .contextWrite(ctx -> setRequestContext(ctx, requestContext))
                .block();

        return Response.ok(offer).build();
    }

    @GET
    @Path("/guide")
    @Operation(operationId = "getEvaluationStarterGuide", summary = "Get the guide of an evaluation starter", description = "Returns which traces make good cases for a starter, what its checks look for, and recent traces of the project to read first. For a client that picks the traces itself.", responses = {
            @ApiResponse(responseCode = "200", description = "Guide", content = @Content(schema = @Schema(implementation = EvaluationStarterGuide.class))),
            @ApiResponse(responseCode = "400", description = "Bad Request", content = @Content(schema = @Schema(implementation = ErrorMessage.class))),
            @ApiResponse(responseCode = "403", description = "The caller lacks project data view or dataset create", content = @Content(schema = @Schema(implementation = ErrorMessage.class))),
            @ApiResponse(responseCode = "404", description = "Project not found", content = @Content(schema = @Schema(implementation = ErrorMessage.class)))
    })
    @RequiredPermissions({WorkspaceUserPermission.DATASET_CREATE, WorkspaceUserPermission.PROJECT_DATA_VIEW})
    public Response getGuide(@QueryParam("project_id") @NotNull UUID projectId,
            @QueryParam("starter_id") @NotBlank String starterId) {
        requireEnabled();
        EvaluationStarterGuide guide = service.getGuide(projectId, EvaluationStarter.fromId(starterId))
                .transform(Offload::subscribeOnOriginal)
                .contextWrite(ctx -> setRequestContext(ctx, requestContext))
                .block();

        return Response.ok(guide).build();
    }

    @PUT
    @Path("/dismissal")
    @Operation(operationId = "dismissEvaluationStarters", summary = "Dismiss evaluation starters for a project", description = "Records that the user does not want starters offered for the project. Starters can still be built on request.", responses = {
            @ApiResponse(responseCode = "204", description = "No Content"),
            @ApiResponse(responseCode = "403", description = "The caller lacks project data view or dataset create", content = @Content(schema = @Schema(implementation = ErrorMessage.class))),
            @ApiResponse(responseCode = "404", description = "Project not found", content = @Content(schema = @Schema(implementation = ErrorMessage.class)))
    })
    @RequiredPermissions({WorkspaceUserPermission.DATASET_CREATE, WorkspaceUserPermission.PROJECT_DATA_VIEW})
    public Response dismiss(@QueryParam("project_id") @NotNull UUID projectId) {
        requireEnabled();
        service.dismiss(projectId);

        return Response.noContent().build();
    }

    @DELETE
    @Path("/dismissal")
    @Operation(operationId = "undoEvaluationStartersDismissal", summary = "Offer evaluation starters for a project again", description = "Clears a dismissal, so the project's starters are suggested again. A project that was not dismissed is left as it is.", responses = {
            @ApiResponse(responseCode = "204", description = "No Content"),
            @ApiResponse(responseCode = "403", description = "The caller lacks project data view or dataset create", content = @Content(schema = @Schema(implementation = ErrorMessage.class))),
            @ApiResponse(responseCode = "404", description = "Project not found", content = @Content(schema = @Schema(implementation = ErrorMessage.class)))
    })
    @RequiredPermissions({WorkspaceUserPermission.DATASET_CREATE, WorkspaceUserPermission.PROJECT_DATA_VIEW})
    public Response undoDismissal(@QueryParam("project_id") @NotNull UUID projectId) {
        requireEnabled();
        service.undoDismissal(projectId);

        return Response.noContent().build();
    }

    @POST
    @Path("/proposals")
    @Operation(operationId = "createFromEvaluationStarterProposal", summary = "Create a dataset or test suite from a starter proposal", description = "Creates the dataset or test suite of a starter with the proposed cases and checks. The type follows the starter. Assertion checks are stored on a test suite; metric checks are for the client to run.", responses = {
            @ApiResponse(responseCode = "201", description = "Created", content = @Content(schema = @Schema(implementation = EvaluationStarterBuild.class))),
            @ApiResponse(responseCode = "200", description = "A repeat of a create sent with the same Idempotency-Key: what the first one made", content = @Content(schema = @Schema(implementation = EvaluationStarterBuild.class))),
            @ApiResponse(responseCode = "400", description = "Bad Request", content = @Content(schema = @Schema(implementation = ErrorMessage.class))),
            @ApiResponse(responseCode = "403", description = "The caller lacks project data view or dataset create", content = @Content(schema = @Schema(implementation = ErrorMessage.class))),
            @ApiResponse(responseCode = "404", description = "Project not found", content = @Content(schema = @Schema(implementation = ErrorMessage.class))),
            @ApiResponse(responseCode = "409", description = "A dataset with this name already exists, or the Idempotency-Key was used with a different request", content = @Content(schema = @Schema(implementation = ErrorMessage.class)))
    })
    @RequiredPermissions({WorkspaceUserPermission.DATASET_CREATE, WorkspaceUserPermission.PROJECT_DATA_VIEW})
    @RateLimited
    public Response createFromProposal(
            @HeaderParam(IDEMPOTENCY_KEY) @Size(max = 64) String clientId,
            @RequestBody(content = @Content(schema = @Schema(implementation = EvaluationStarterProposal.class))) @NotNull @Valid EvaluationStarterProposal request) {
        requireEnabled();
        EvaluationStarterProposal proposal = service.withFlow(request);
        String workspaceId = requestContext.get().getWorkspaceId();
        log.info("Creating from an evaluation starter, starter '{}', flow '{}', project '{}', workspace '{}'",
                proposal.starterId().getId(), proposal.flow().getValue(), proposal.projectId(), workspaceId);

        var created = service.findCreated(clientId, proposal);
        if (created.isPresent()) {
            return Response.ok(created.get()).build();
        }

        Dataset dataset = service.createDataset(proposal);
        EvaluationStarterBuild build;
        try {
            service.addCasesAndChecks(dataset, proposal)
                    .transform(Offload::subscribeOnOriginal)
                    .contextWrite(ctx -> setRequestContext(ctx, requestContext))
                    .block();
            build = service.recordBuild(dataset, proposal, clientId);
        } catch (RuntimeException exception) {
            try {
                service.discard(dataset.id());
            } catch (RuntimeException discardFailure) {
                log.error("Failed to discard the dataset of a failed evaluation starter create, dataset '{}'",
                        dataset.id(), discardFailure);
                exception.addSuppressed(discardFailure);
            }
            throw exception;
        }

        return Response.status(Response.Status.CREATED).entity(build).build();
    }

    @POST
    @Path("/builds")
    @Operation(operationId = "startEvaluationStarterBuild", summary = "Start an evaluation starter build", description = "Asks Ollie to pick traces and draft checks for a starter, or for a goal in the user's words. Returns at once; read the build until it leaves 'building'.", responses = {
            @ApiResponse(responseCode = "201", description = "Build", content = @Content(schema = @Schema(implementation = EvaluationStarterBuild.class))),
            @ApiResponse(responseCode = "400", description = "Bad Request", content = @Content(schema = @Schema(implementation = ErrorMessage.class))),
            @ApiResponse(responseCode = "403", description = "The caller lacks project data view or dataset create, or is shown masked data: a build answers with text written from the original", content = @Content(schema = @Schema(implementation = ErrorMessage.class))),
            @ApiResponse(responseCode = "404", description = "Project not found", content = @Content(schema = @Schema(implementation = ErrorMessage.class)))
    })
    @RequiredPermissions({WorkspaceUserPermission.DATASET_CREATE, WorkspaceUserPermission.PROJECT_DATA_VIEW})
    @RateLimited
    public Response startBuild(
            @RequestBody(content = @Content(schema = @Schema(implementation = EvaluationStarterBuildRequest.class))) @NotNull @Valid EvaluationStarterBuildRequest request) {
        requireEnabled();
        requireUnmaskedCaller();
        EvaluationStarterBuild build = service.startBuild(request);

        return Response.status(Response.Status.CREATED).entity(build).build();
    }

    @GET
    @Path("/builds/{id}")
    @Operation(operationId = "getEvaluationStarterBuild", summary = "Get an evaluation starter build", description = "Returns the build with its status and, once ready, the proposed cases and checks.", responses = {
            @ApiResponse(responseCode = "200", description = "Build", content = @Content(schema = @Schema(implementation = EvaluationStarterBuild.class))),
            @ApiResponse(responseCode = "403", description = "The caller lacks project data view or dataset create, or is shown masked data: a build answers with text written from the original", content = @Content(schema = @Schema(implementation = ErrorMessage.class))),
            @ApiResponse(responseCode = "404", description = "Build not found", content = @Content(schema = @Schema(implementation = ErrorMessage.class)))
    })
    @RequiredPermissions({WorkspaceUserPermission.DATASET_CREATE, WorkspaceUserPermission.PROJECT_DATA_VIEW})
    public Response getBuild(@PathParam("id") @NotNull UUID id) {
        requireEnabled();
        requireUnmaskedCaller();
        return Response.ok(service.getBuild(id)).build();
    }

    // A build reads the project's traces with the workspace owner's key and answers with text written from them, so
    // a caller who is shown masked data could read the original through it.
    private void requireUnmaskedCaller() {
        RedactionGuard.rejectUnmaskable(requestContext.get().isRedactResponse(), "An evaluation starter build");
    }

    // Off reads as a deployment without the feature, so clients need one case for both.
    private void requireEnabled() {
        if (!serviceToggles.isEvaluationStartersEnabled()) {
            throw new NotFoundException();
        }
    }
}
