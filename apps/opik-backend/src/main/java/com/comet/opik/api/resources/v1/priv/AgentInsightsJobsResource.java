package com.comet.opik.api.resources.v1.priv;

import com.codahale.metrics.annotation.Timed;
import com.comet.opik.api.AgentInsightsGuidanceUpdate;
import com.comet.opik.api.AgentInsightsJob;
import com.comet.opik.api.AgentInsightsJobUpdate;
import com.comet.opik.api.error.ErrorMessage;
import com.comet.opik.domain.AgentInsightsJobService;
import com.comet.opik.infrastructure.auth.RequiredPermissions;
import com.comet.opik.infrastructure.auth.WorkspaceUserPermission;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.inject.Inject;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.PATCH;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.UriInfo;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;

import java.util.UUID;

@Path("/v1/private/agent-insights/jobs")
@Produces(MediaType.APPLICATION_JSON)
@Consumes(MediaType.APPLICATION_JSON)
@Timed
@RequiredArgsConstructor(onConstructor_ = @Inject)
@Tag(name = "Agent Insights Jobs", description = "Per-(workspace, project) Agent Insights report configuration")
public class AgentInsightsJobsResource {

    private final @NonNull AgentInsightsJobService service;

    @POST
    @Path("/{projectId}")
    @Operation(operationId = "createAgentInsightsJob", summary = "Create Agent Insights job", description = "Creates the Agent Insights job for a project, disabled: the daily schedule stays off until the job is enabled with PATCH. 409 if one already exists.", responses = {
            @ApiResponse(responseCode = "201", description = "Job created", headers = @Header(name = "Location", description = "URI of the created job", schema = @Schema(type = "string")), content = @Content(schema = @Schema(implementation = AgentInsightsJob.class))),
            @ApiResponse(responseCode = "404", description = "Project not found"),
            @ApiResponse(responseCode = "409", description = "Job already exists")
    })
    @RequiredPermissions(WorkspaceUserPermission.WORKSPACE_SETTINGS_CONFIGURE)
    public Response create(@PathParam("projectId") @NotNull UUID projectId, @Context UriInfo uriInfo) {
        AgentInsightsJob job = service.create(projectId);

        return Response.created(uriInfo.getAbsolutePathBuilder().build()).entity(job).build();
    }

    @GET
    @Path("/{projectId}")
    @Operation(operationId = "getAgentInsightsJob", summary = "Get Agent Insights job", description = "Returns the Agent Insights job for the (workspace, project), or 404 if none exists.", responses = {
            @ApiResponse(responseCode = "200", description = "Job", content = @Content(schema = @Schema(implementation = AgentInsightsJob.class))),
            @ApiResponse(responseCode = "404", description = "Job not found")
    })
    @RequiredPermissions(WorkspaceUserPermission.PROJECT_DATA_VIEW)
    public Response get(@PathParam("projectId") @NotNull UUID projectId) {
        AgentInsightsJob job = service.getByProject(projectId);

        return Response.ok(job).build();
    }

    @PATCH
    @Path("/{projectId}")
    @Operation(operationId = "updateAgentInsightsJob", summary = "Update Agent Insights job", description = "Partially updates the Agent Insights job for a project (e.g. status; never deletes). Returns the updated job, or 404 if none exists.", responses = {
            @ApiResponse(responseCode = "200", description = "Job updated", content = @Content(schema = @Schema(implementation = AgentInsightsJob.class))),
            @ApiResponse(responseCode = "404", description = "Job not found")
    })
    @RequiredPermissions(WorkspaceUserPermission.WORKSPACE_SETTINGS_CONFIGURE)
    public Response update(@PathParam("projectId") @NotNull UUID projectId,
            @Valid @NotNull AgentInsightsJobUpdate update) {
        AgentInsightsJob job = service.update(projectId, update.status());

        return Response.ok(job).build();
    }

    @PUT
    @Path("/{projectId}/guidance")
    @Operation(operationId = "updateAgentInsightsGuidance", summary = "Update Agent Insights project guidance", description = "Saves the project guidance sent to every Agent Insights run, creating the job (disabled) if the project has none. Empty or whitespace-only clears it. The guidance version is bumped only when the text changes. 404 while guidance is not enabled.", responses = {
            @ApiResponse(responseCode = "200", description = "Job with the saved guidance", content = @Content(schema = @Schema(implementation = AgentInsightsJob.class))),
            @ApiResponse(responseCode = "403", description = "Forbidden", content = @Content(schema = @Schema(implementation = ErrorMessage.class))),
            @ApiResponse(responseCode = "404", description = "Project not found, or guidance not enabled", content = @Content(schema = @Schema(implementation = ErrorMessage.class))),
            @ApiResponse(responseCode = "422", description = "Guidance missing or over the length limit", content = @Content(schema = @Schema(implementation = ErrorMessage.class)))
    })
    @RequiredPermissions(WorkspaceUserPermission.ONLINE_EVALUATION_RULE_UPDATE)
    public Response updateGuidance(@PathParam("projectId") @NotNull UUID projectId,
            @Valid @NotNull AgentInsightsGuidanceUpdate update) {
        AgentInsightsJob job = service.updateGuidance(projectId, update.guidance());

        return Response.ok(job).build();
    }

    @POST
    @Path("/{projectId}/trigger")
    @Operation(operationId = "triggerAgentInsightsJob", summary = "Trigger Agent Insights job", description = "Triggers an immediate report run for an existing job (over the last 24h). Fire-and-forget; returns 202. 404 if none exists.", responses = {
            @ApiResponse(responseCode = "202", description = "Run accepted"),
            @ApiResponse(responseCode = "404", description = "Job not found")
    })
    @RequiredPermissions(WorkspaceUserPermission.WORKSPACE_SETTINGS_CONFIGURE)
    public Response trigger(@PathParam("projectId") @NotNull UUID projectId) {
        service.triggerNow(projectId);

        return Response.accepted().build();
    }
}
