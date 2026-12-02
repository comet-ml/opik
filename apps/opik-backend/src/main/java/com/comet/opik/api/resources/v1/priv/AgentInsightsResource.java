package com.comet.opik.api.resources.v1.priv;

import com.codahale.metrics.annotation.Timed;
import com.comet.opik.api.AgentInsightsIssue;
import com.comet.opik.api.AgentInsightsIssueSeverity;
import com.comet.opik.api.AgentInsightsIssueStatus;
import com.comet.opik.api.AgentInsightsIssueUpdate;
import com.comet.opik.api.AgentInsightsIssueWithDetails;
import com.comet.opik.api.AgentInsightsReport;
import com.comet.opik.api.error.ErrorMessage;
import com.comet.opik.api.sorting.AgentInsightsIssueSortingFactory;
import com.comet.opik.api.sorting.SortingField;
import com.comet.opik.domain.AgentInsightsIssueService;
import com.comet.opik.infrastructure.auth.RequiredPermissions;
import com.comet.opik.infrastructure.auth.WorkspaceUserPermission;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.parameters.RequestBody;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.inject.Inject;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DefaultValue;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.PATCH;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static com.comet.opik.utils.ValidationUtils.validateDateRangeParameters;

@Path("/v1/private/agent-insights")
@Consumes(MediaType.APPLICATION_JSON)
@Produces(MediaType.APPLICATION_JSON)
@Timed
@RequiredArgsConstructor(onConstructor_ = @Inject)
@Tag(name = "Agent Insights", description = "Agent Insights report results")
public class AgentInsightsResource {

    private final @NonNull AgentInsightsIssueService agentInsightsIssueService;
    private final @NonNull AgentInsightsIssueSortingFactory sortingFactory;

    @GET
    @Path("/issues")
    @Operation(operationId = "findAgentInsightsIssues", summary = "Find agent insights issues", description = "Returns a paginated list of issues that have at least one detail row within the requested time window, with metrics aggregated over the window", responses = {
            @ApiResponse(responseCode = "200", description = "Issues page", content = @Content(schema = @Schema(implementation = AgentInsightsIssue.AgentInsightsIssuePage.class))),
            @ApiResponse(responseCode = "400", description = "Bad Request", content = @Content(schema = @Schema(implementation = ErrorMessage.class))),
            @ApiResponse(responseCode = "401", description = "Unauthorized", content = @Content(schema = @Schema(implementation = ErrorMessage.class)))
    })
    public Response findIssues(
            @QueryParam("project_id") @NotNull UUID projectId,
            @QueryParam("from_date") LocalDate fromDate,
            @QueryParam("to_date") LocalDate toDate,
            @QueryParam("status") AgentInsightsIssueStatus status,
            @QueryParam("severity") AgentInsightsIssueSeverity severity,
            @QueryParam("sorting") String sorting,
            @QueryParam("page") @Min(1) @DefaultValue("1") int page,
            @QueryParam("size") @Min(1) @Max(100) @DefaultValue("10") int size) {

        validateDateRangeParameters(fromDate, toDate);

        List<SortingField> sortingFields = sortingFactory.newSorting(sorting);
        AgentInsightsIssue.AgentInsightsIssuePage issuesPage = agentInsightsIssueService.findIssues(
                projectId, fromDate, toDate, status, severity, sortingFields, page, size);

        return Response.ok(issuesPage).build();
    }

    @GET
    @Path("/issues/{issue_id}")
    @Operation(operationId = "getAgentInsightsIssueById", summary = "Get agent insights issue by id", description = "Returns the issue together with its per-day breakdown within the requested time window", responses = {
            @ApiResponse(responseCode = "200", description = "Issue with details", content = @Content(schema = @Schema(implementation = AgentInsightsIssueWithDetails.class))),
            @ApiResponse(responseCode = "400", description = "Bad Request", content = @Content(schema = @Schema(implementation = ErrorMessage.class))),
            @ApiResponse(responseCode = "404", description = "Not Found", content = @Content(schema = @Schema(implementation = ErrorMessage.class))),
            @ApiResponse(responseCode = "401", description = "Unauthorized", content = @Content(schema = @Schema(implementation = ErrorMessage.class)))
    })
    public Response getIssueById(
            @PathParam("issue_id") UUID issueId,
            @QueryParam("project_id") @NotNull UUID projectId,
            @QueryParam("from_date") LocalDate fromDate,
            @QueryParam("to_date") LocalDate toDate) {

        validateDateRangeParameters(fromDate, toDate);

        AgentInsightsIssueWithDetails issue = agentInsightsIssueService.getIssue(issueId, projectId, fromDate,
                toDate);

        return Response.ok(issue).build();
    }

    @POST
    @Path("/issues")
    @Operation(operationId = "reportAgentInsightsIssues", summary = "Store agent insights report results", description = "Upserts the detected issues and their per-day metrics for the given report day in a single transaction. Issue status is never modified by this endpoint.", responses = {
            @ApiResponse(responseCode = "204", description = "Report stored"),
            @ApiResponse(responseCode = "400", description = "Bad Request", content = @Content(schema = @Schema(implementation = ErrorMessage.class))),
            @ApiResponse(responseCode = "404", description = "Project not found", content = @Content(schema = @Schema(implementation = ErrorMessage.class))),
            @ApiResponse(responseCode = "401", description = "Unauthorized", content = @Content(schema = @Schema(implementation = ErrorMessage.class)))
    })
    @RequiredPermissions(WorkspaceUserPermission.ONLINE_EVALUATION_RULE_UPDATE)
    public Response reportIssues(
            @RequestBody(content = @Content(schema = @Schema(implementation = AgentInsightsReport.class))) @NotNull @Valid AgentInsightsReport report) {

        agentInsightsIssueService.reportIssues(report);

        return Response.noContent().build();
    }

    @PATCH
    @Path("/issues/{issue_id}")
    @Operation(operationId = "updateAgentInsightsIssue", summary = "Update agent insights issue status", description = "Moves an issue through its lifecycle: open, resolved or closed. close_note is kept only with closed; any other status clears it", responses = {
            @ApiResponse(responseCode = "204", description = "Issue updated"),
            @ApiResponse(responseCode = "400", description = "Bad Request", content = @Content(schema = @Schema(implementation = ErrorMessage.class))),
            @ApiResponse(responseCode = "403", description = "Forbidden", content = @Content(schema = @Schema(implementation = ErrorMessage.class))),
            @ApiResponse(responseCode = "404", description = "Not Found", content = @Content(schema = @Schema(implementation = ErrorMessage.class))),
            @ApiResponse(responseCode = "422", description = "Missing project_id or status, or close_note over the length limit", content = @Content(schema = @Schema(implementation = ErrorMessage.class))),
            @ApiResponse(responseCode = "401", description = "Unauthorized", content = @Content(schema = @Schema(implementation = ErrorMessage.class)))
    })
    @RequiredPermissions(WorkspaceUserPermission.ONLINE_EVALUATION_RULE_UPDATE)
    public Response updateIssue(
            @PathParam("issue_id") UUID issueId,
            @RequestBody(content = @Content(schema = @Schema(implementation = AgentInsightsIssueUpdate.class))) @NotNull @Valid AgentInsightsIssueUpdate update) {

        agentInsightsIssueService.updateStatus(issueId, update);

        return Response.noContent().build();
    }
}
