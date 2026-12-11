package com.comet.opik.api.resources.v1.priv;

import com.codahale.metrics.annotation.Timed;
import com.comet.opik.api.AnalyticsQueryResponse;
import com.comet.opik.api.BatchDelete;
import com.comet.opik.api.Dashboard;
import com.comet.opik.api.Dashboard.DashboardPage;
import com.comet.opik.api.DashboardScope;
import com.comet.opik.api.DashboardUpdate;
import com.comet.opik.api.DashboardWidgetQueryRequest;
import com.comet.opik.api.PinnedInsightsViews;
import com.comet.opik.api.error.ErrorMessage;
import com.comet.opik.api.filter.DashboardFilter;
import com.comet.opik.api.filter.FiltersFactory;
import com.comet.opik.api.resources.v1.priv.validate.ParamsValidator;
import com.comet.opik.api.sorting.SortingFactoryDashboards;
import com.comet.opik.api.sorting.SortingField;
import com.comet.opik.domain.DashboardService;
import com.comet.opik.domain.DashboardWidgetQueryService;
import com.comet.opik.domain.IdGenerator;
import com.comet.opik.infrastructure.auth.RequestContext;
import com.comet.opik.infrastructure.auth.RequiredPermissions;
import com.comet.opik.infrastructure.auth.WorkspaceUserPermission;
import com.comet.opik.infrastructure.ratelimit.RateLimited;
import com.fasterxml.jackson.annotation.JsonView;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.parameters.RequestBody;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.inject.Inject;
import jakarta.inject.Provider;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.DefaultValue;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.PATCH;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.UriInfo;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import java.net.URI;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

@Path("/v1/private/insights-views")
@Produces(MediaType.APPLICATION_JSON)
@Consumes(MediaType.APPLICATION_JSON)
@Timed
@Slf4j
@RequiredArgsConstructor(onConstructor_ = @Inject)
@Tag(name = "Insights Views", description = "Insights View resources")
public class InsightsViewsResource {

    private final @NonNull DashboardService service;
    private final @NonNull DashboardWidgetQueryService widgetQueryService;
    private final @NonNull Provider<RequestContext> requestContext;
    private final @NonNull IdGenerator idGenerator;
    private final @NonNull SortingFactoryDashboards sortingFactory;
    private final @NonNull FiltersFactory filtersFactory;

    @POST
    @Operation(operationId = "createInsightsView", summary = "Create insights view", description = "Create a new insights view in a workspace", responses = {
            @ApiResponse(responseCode = "201", description = "Created", headers = {
                    @Header(name = "Location", required = true, example = "${basePath}/v1/private/insights-views/{insightsViewId}", schema = @Schema(implementation = String.class))}, content = @Content(schema = @Schema(implementation = Dashboard.class)))
    })
    @RequiredPermissions(WorkspaceUserPermission.DASHBOARD_CREATE)
    @JsonView(Dashboard.View.Public.class)
    @RateLimited
    public Response createInsightsView(
            @RequestBody(content = @Content(schema = @Schema(implementation = Dashboard.class))) @JsonView(Dashboard.View.Write.class) @NotNull @Valid Dashboard dashboard,
            @Context UriInfo uriInfo) {

        String workspaceId = requestContext.get().getWorkspaceId();
        log.info("Creating insights view with name '{}' in workspace '{}'", dashboard.name(), workspaceId);

        Dashboard savedDashboard = service.create(dashboard, DashboardScope.INSIGHTS);

        log.info("Created insights view with id '{}', name '{}' in workspace '{}'",
                savedDashboard.id(), savedDashboard.name(), workspaceId);

        URI uri = uriInfo.getAbsolutePathBuilder().path("/%s".formatted(savedDashboard.id().toString())).build();
        return Response.created(uri).entity(savedDashboard).build();
    }

    @GET
    @Path("/pinned")
    @Operation(operationId = "findPinnedInsightsViews", summary = "Find pinned insights views", description = "Find the requested insights views of a project and the project's default insights views. Not read-only: the first call for a project creates its default insights views, once per project, also for a user who may only view dashboards. A default that was deleted is not created again", responses = {
            @ApiResponse(responseCode = "200", description = "Pinned and default insights views", content = @Content(schema = @Schema(implementation = PinnedInsightsViews.class))),
            @ApiResponse(responseCode = "400", description = "Bad Request", content = @Content(schema = @Schema(implementation = ErrorMessage.class))),
            @ApiResponse(responseCode = "404", description = "Project not found", content = @Content(schema = @Schema(implementation = ErrorMessage.class)))
    })
    @RequiredPermissions(WorkspaceUserPermission.DASHBOARD_VIEW)
    public Response findPinnedInsightsViews(
            @QueryParam("project_id") @NotNull UUID projectId,
            @QueryParam("insights_view_ids") @Schema(description = "JSON array of insights view ids, at most "
                    + DashboardService.FIND_IDS_MAX_SIZE) String idsQueryParam) {

        String workspaceId = requestContext.get().getWorkspaceId();
        var ids = Optional.ofNullable(idsQueryParam)
                .filter(param -> !param.isBlank())
                .map(param -> ParamsValidator.getIds(param, DashboardService.FIND_IDS_MAX_SIZE,
                        "insights_view_ids"))
                .orElse(Set.of());
        log.info("Finding pinned insights views for project '{}' in workspace '{}'", projectId, workspaceId);

        var pinnedViews = service.findPinned(projectId, ids);

        log.info("Found '{}' pinned and '{}' default insights views for project '{}' in workspace '{}'",
                pinnedViews.pinned().size(), pinnedViews.defaults().size(), projectId, workspaceId);
        return Response.ok(pinnedViews).build();
    }

    @GET
    @Path("/{insightsViewId}")
    @Operation(operationId = "getInsightsViewById", summary = "Get insights view by id", description = "Get insights view by id", responses = {
            @ApiResponse(responseCode = "200", description = "Insights view resource", content = @Content(schema = @Schema(implementation = Dashboard.class))),
            @ApiResponse(responseCode = "404", description = "Insights view not found")
    })
    @RequiredPermissions(WorkspaceUserPermission.DASHBOARD_VIEW)
    @JsonView(Dashboard.View.Public.class)
    public Response getInsightsViewById(@PathParam("insightsViewId") UUID id) {

        String workspaceId = requestContext.get().getWorkspaceId();
        log.info("Finding insights view by id '{}' in workspace '{}'", id, workspaceId);

        Dashboard dashboard = service.findById(id, DashboardScope.INSIGHTS);

        log.info("Found insights view by id '{}', name '{}' in workspace '{}'", id, dashboard.name(), workspaceId);
        return Response.ok().entity(dashboard).build();
    }

    @GET
    @Operation(operationId = "findInsightsViews", summary = "Find insights views", description = "Find insights views in a workspace", responses = {
            @ApiResponse(responseCode = "200", description = "Insights view page", content = @Content(schema = @Schema(implementation = DashboardPage.class))),
            @ApiResponse(responseCode = "400", description = "Bad Request", content = @Content(schema = @Schema(implementation = ErrorMessage.class)))
    })
    @RequiredPermissions(WorkspaceUserPermission.DASHBOARD_VIEW)
    @JsonView(Dashboard.View.Public.class)
    public Response findInsightsViews(
            @QueryParam("page") @Min(1) @DefaultValue("1") int page,
            @QueryParam("size") @Min(1) @DefaultValue("10") int size,
            @QueryParam("name") @Schema(description = "Filter insights views by name (partial match, case insensitive)") String name,
            @QueryParam("project_id") UUID projectId,
            @QueryParam("insights_view_ids") @Schema(description = "Filter insights views by a JSON array of ids, at most "
                    + DashboardService.FIND_IDS_MAX_SIZE
                    + ". An empty array returns no insights views; omit it to skip the filter") String idsQueryParam,
            @QueryParam("sorting") String sorting,
            @QueryParam("filters") String filters) {

        String workspaceId = requestContext.get().getWorkspaceId();
        List<SortingField> sortingFields = sortingFactory.newSorting(sorting);
        var dashboardFilters = filtersFactory.newFilters(filters, DashboardFilter.LIST_TYPE_REFERENCE);
        var ids = Optional.ofNullable(idsQueryParam)
                .filter(param -> !param.isBlank())
                .map(param -> ParamsValidator.getIds(param, DashboardService.FIND_IDS_MAX_SIZE,
                        "insights_view_ids"))
                .orElse(null);

        log.info(
                "Finding insights views in workspace '{}', page '{}', size '{}', name '{}', project_id '{}', ids '{}', sorting '{}'",
                workspaceId, page, size, name, projectId, ids, sorting);

        DashboardPage dashboardPage = service.find(page, size, name, projectId, ids, sortingFields,
                dashboardFilters, DashboardScope.INSIGHTS);

        log.info("Found '{}' insights views in workspace '{}'", dashboardPage.total(), workspaceId);

        return Response.ok(dashboardPage).build();
    }

    @PATCH
    @Path("/{insightsViewId}")
    @Operation(operationId = "updateInsightsView", summary = "Update insights view", description = "Update insights view by id. Partial updates are supported - only provided fields will be updated.", responses = {
            @ApiResponse(responseCode = "200", description = "Updated insights view", content = @Content(schema = @Schema(implementation = Dashboard.class))),
            @ApiResponse(responseCode = "404", description = "Insights view not found")
    })
    @RequiredPermissions(WorkspaceUserPermission.DASHBOARD_EDIT)
    @JsonView(Dashboard.View.Public.class)
    @RateLimited
    public Response updateInsightsView(
            @PathParam("insightsViewId") UUID id,
            @RequestBody(content = @Content(schema = @Schema(implementation = DashboardUpdate.class))) @NotNull @Valid DashboardUpdate dashboardUpdate) {

        String workspaceId = requestContext.get().getWorkspaceId();
        log.info("Updating insights view by id '{}' in workspace '{}'", id, workspaceId);

        Dashboard updatedDashboard = service.update(id, dashboardUpdate, DashboardScope.INSIGHTS);

        log.info("Updated insights view by id '{}', name '{}' in workspace '{}'",
                id, updatedDashboard.name(), workspaceId);

        return Response.ok().entity(updatedDashboard).build();
    }

    @POST
    @Path("/{insightsViewId}/widgets/{widgetId}/query")
    @Operation(operationId = "runInsightsViewWidgetQuery", summary = "Run a saved widget query", description = "Runs the query saved on an Ollie chart widget of this insights view, or the query of the given input of the view version a view widget pins, over the given date range and returns its rows. The query is read from the saved widget; the request carries no SQL. Returns 501 when Ollie or Custom Charts is not enabled for the workspace.", responses = {
            @ApiResponse(responseCode = "200", description = "Query results", content = @Content(schema = @Schema(implementation = AnalyticsQueryResponse.class))),
            @ApiResponse(responseCode = "400", description = "Bad Request", content = @Content(schema = @Schema(implementation = ErrorMessage.class))),
            @ApiResponse(responseCode = "404", description = "Insights view not found, or the widget has no dashboard saved query"),
            @ApiResponse(responseCode = "422", description = "Unprocessable Content", content = @Content(schema = @Schema(implementation = ErrorMessage.class))),
            @ApiResponse(responseCode = "429", description = "Too many queries are running; retry after the Retry-After delay", content = @Content(schema = @Schema(implementation = ErrorMessage.class))),
            @ApiResponse(responseCode = "501", description = "Ollie or Custom Charts is not enabled for this workspace")
    })
    // The rows are project data, so this is gated like the endpoints behind the built-in charts.
    @RequiredPermissions({WorkspaceUserPermission.DASHBOARD_VIEW, WorkspaceUserPermission.PROJECT_DATA_VIEW})
    public Response runWidgetQuery(
            @PathParam("insightsViewId") UUID id,
            @PathParam("widgetId") String widgetId,
            @RequestBody(content = @Content(schema = @Schema(implementation = DashboardWidgetQueryRequest.class))) @NotNull @Valid DashboardWidgetQueryRequest request) {

        return Response.ok(widgetQueryService.runSavedQuery(id, DashboardScope.INSIGHTS, widgetId, request)).build();
    }

    @DELETE
    @Path("/{insightsViewId}")
    @Operation(operationId = "deleteInsightsView", summary = "Delete insights view", description = "Delete insights view by id", responses = {
            @ApiResponse(responseCode = "204", description = "No content")
    })
    @RequiredPermissions(WorkspaceUserPermission.DASHBOARD_DELETE)
    public Response deleteInsightsView(@PathParam("insightsViewId") UUID id) {

        String workspaceId = requestContext.get().getWorkspaceId();
        log.info("Deleting insights view by id '{}' in workspace '{}'", id, workspaceId);

        service.delete(id, DashboardScope.INSIGHTS);

        log.info("Deleted insights view by id '{}' in workspace '{}'", id, workspaceId);
        return Response.noContent().build();
    }

    @POST
    @Path("/delete-batch")
    @Operation(operationId = "deleteInsightsViewsBatch", summary = "Delete insights views", description = "Delete insights views batch", responses = {
            @ApiResponse(responseCode = "204", description = "No content"),
    })
    @RequiredPermissions(WorkspaceUserPermission.DASHBOARD_DELETE)
    public Response deleteInsightsViewsBatch(
            @NotNull @RequestBody(content = @Content(schema = @Schema(implementation = BatchDelete.class))) @Valid BatchDelete batchDelete) {

        String workspaceId = requestContext.get().getWorkspaceId();

        log.info("Deleting insights views by ids, count '{}' in workspace '{}'", batchDelete.ids().size(), workspaceId);
        service.delete(batchDelete.ids(), DashboardScope.INSIGHTS);
        log.info("Deleted insights views by ids, count '{}' in workspace '{}'", batchDelete.ids().size(), workspaceId);

        return Response.noContent().build();
    }
}
