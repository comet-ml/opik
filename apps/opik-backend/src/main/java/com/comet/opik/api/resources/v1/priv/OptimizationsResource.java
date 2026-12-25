package com.comet.opik.api.resources.v1.priv;

import com.codahale.metrics.annotation.Timed;
import com.comet.opik.api.CountResponse;
import com.comet.opik.api.DeleteIdsHolder;
import com.comet.opik.api.Optimization;
import com.comet.opik.api.OptimizationStudioLog;
import com.comet.opik.api.OptimizationUpdate;
import com.comet.opik.api.filter.FiltersFactory;
import com.comet.opik.api.filter.OptimizationFilter;
import com.comet.opik.domain.EntityType;
import com.comet.opik.domain.IdGenerator;
import com.comet.opik.domain.OptimizationSearchCriteria;
import com.comet.opik.domain.OptimizationService;
import com.comet.opik.domain.StudioModelParameters;
import com.comet.opik.infrastructure.ServiceTogglesConfig;
import com.comet.opik.infrastructure.auth.RequestContext;
import com.comet.opik.infrastructure.auth.RequiredPermissions;
import com.comet.opik.infrastructure.auth.WorkspaceUserPermission;
import com.comet.opik.infrastructure.ratelimit.RateLimited;
import com.comet.opik.utils.Offload;
import com.fasterxml.jackson.annotation.JsonView;
import io.dropwizard.jersey.errors.ErrorMessage;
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
import jakarta.ws.rs.DefaultValue;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.PUT;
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
import ru.vyarus.dropwizard.guice.module.yaml.bind.Config;

import java.util.List;
import java.util.UUID;

import static com.comet.opik.utils.AsyncUtils.setRequestContext;

@Path("/v1/private/optimizations")
@Produces(MediaType.APPLICATION_JSON)
@Consumes(MediaType.APPLICATION_JSON)
@Timed
@Slf4j
@RequiredArgsConstructor(onConstructor_ = @Inject)
@Tag(name = "Optimizations", description = "Optimization resources")
public class OptimizationsResource {

    static final String STUDIO_RUNS_PAUSED = "Optimization Studio is temporarily limited: new runs can't be started right now";

    private final @NonNull OptimizationService optimizationService;
    private final @NonNull Provider<RequestContext> requestContext;
    private final @NonNull IdGenerator idGenerator;
    private final @NonNull FiltersFactory filtersFactory;
    private final @NonNull @Config("serviceToggles") ServiceTogglesConfig serviceToggles;

    @PUT
    @Operation(operationId = "upsertOptimization", summary = "Upsert optimization", description = "Upsert optimization", responses = {
            @ApiResponse(responseCode = "201", description = "Created", headers = {
                    @Header(name = "Location", required = true, example = "${basePath}/v1/private/optimizations/{id}", schema = @Schema(implementation = String.class))})})
    @RateLimited
    @RequiredPermissions(WorkspaceUserPermission.OPTIMIZATION_STUDIO_USE)
    public Response upsert(
            @RequestBody(content = @Content(schema = @Schema(implementation = Optimization.class))) @JsonView(Optimization.View.Write.class) @NotNull @Valid Optimization optimization,
            @Context UriInfo uriInfo) {
        var workspaceId = requestContext.get().getWorkspaceId();
        log.info("Upserting optimization with id '{}', name '{}', datasetName '{}', workspaceId '{}'",
                optimization.id(), optimization.name(), optimization.datasetName(), workspaceId);
        if (optimization.studioConfig() != null) {
            if (!serviceToggles.isOptimizationStudioRunsEnabled()) {
                return studioRunsPaused();
            }
            StudioModelParameters.validate(optimization.studioConfig());
        }
        var id = optimizationService.upsert(optimization)
                .transform(Offload::subscribeOnOriginal)
                .contextWrite(ctx -> setRequestContext(ctx, requestContext))
                .block();
        var uri = uriInfo.getAbsolutePathBuilder().path("/%s".formatted(id)).build();
        log.info("Upserted optimization with id '{}', name '{}', datasetName '{}', workspaceId '{}'",
                id, optimization.name(), optimization.datasetName(), workspaceId);

        return Response.created(uri).build();
    }

    @GET
    @Operation(operationId = "findOptimizations", summary = "Find optimizations", description = "Find optimizations", responses = {
            @ApiResponse(responseCode = "200", description = "Optimizations resource", content = @Content(schema = @Schema(implementation = Optimization.OptimizationPage.class))),
            @ApiResponse(responseCode = "400", description = "Bad Request", content = @Content(schema = @Schema(implementation = ErrorMessage.class)))
    })
    @JsonView(Optimization.View.Public.class)
    @RequiredPermissions(WorkspaceUserPermission.OPTIMIZATION_RUN_VIEW)
    public Response find(
            @QueryParam("page") @Min(1) @DefaultValue("1") int page,
            @QueryParam("size") @Min(1) @DefaultValue("10") int size,
            @QueryParam("dataset_id") UUID datasetId,
            @QueryParam("name") @Schema(description = "Filter optimizations by name (partial match, case insensitive)") String name,
            @QueryParam("dataset_name") @Schema(description = "Filter optimizations by dataset name (partial match)") String datasetName,
            @QueryParam("dataset_deleted") Boolean datasetDeleted,
            @QueryParam("project_id") UUID projectId,
            @QueryParam("filters") String filters) {

        var searchCriteria = searchCriteria(datasetId, name, datasetName, datasetDeleted, projectId, filters);

        log.info("Finding optimizations by '{}', page '{}', size '{}'", searchCriteria, page, size);
        var optimizations = optimizationService.find(page, size, searchCriteria)
                .transform(Offload::subscribeOnOriginal)
                .contextWrite(ctx -> setRequestContext(ctx, requestContext))
                .block();

        log.info("Found optimizations by '{}', count '{}', page '{}', size '{}'",
                searchCriteria, optimizations.size(), page, size);
        return Response.ok().entity(optimizations).build();
    }

    @GET
    @Path("/count")
    @Operation(operationId = "countOptimizations", summary = "Count optimizations", description = "Count the optimizations matching the same filters as the list, without loading them", responses = {
            @ApiResponse(responseCode = "200", description = "Optimizations count", content = @Content(schema = @Schema(implementation = CountResponse.class))),
            @ApiResponse(responseCode = "400", description = "Bad Request", content = @Content(schema = @Schema(implementation = ErrorMessage.class)))
    })
    @RequiredPermissions(WorkspaceUserPermission.OPTIMIZATION_RUN_VIEW)
    public Response count(
            @QueryParam("dataset_id") UUID datasetId,
            @QueryParam("name") @Schema(description = "Filter optimizations by name (partial match, case insensitive)") String name,
            @QueryParam("dataset_name") @Schema(description = "Filter optimizations by dataset name (partial match)") String datasetName,
            @QueryParam("dataset_deleted") Boolean datasetDeleted,
            @QueryParam("project_id") UUID projectId,
            @QueryParam("filters") String filters) {

        var searchCriteria = searchCriteria(datasetId, name, datasetName, datasetDeleted, projectId, filters);

        log.info("Counting optimizations by '{}'", searchCriteria);
        long total = optimizationService.count(searchCriteria)
                .transform(Offload::subscribeOnOriginal)
                .contextWrite(ctx -> setRequestContext(ctx, requestContext))
                .block();

        log.info("Counted optimizations by '{}', total '{}'", searchCriteria, total);
        return Response.ok().entity(CountResponse.builder().total(total).build()).build();
    }

    private OptimizationSearchCriteria searchCriteria(UUID datasetId, String name, String datasetName,
            Boolean datasetDeleted, UUID projectId, String filters) {
        List<OptimizationFilter> parsedFilters = (List<OptimizationFilter>) filtersFactory.newFilters(filters,
                OptimizationFilter.LIST_TYPE_REFERENCE);

        return OptimizationSearchCriteria.builder()
                .datasetId(datasetId)
                .name(name)
                .datasetName(datasetName)
                .datasetDeleted(datasetDeleted)
                .filters(parsedFilters)
                .entityType(EntityType.TRACE)
                .projectId(projectId)
                .build();
    }

    @GET
    @Path("/{id}")
    @Operation(operationId = "getOptimizationById", summary = "Get optimization by id", description = "Get optimization by id", responses = {
            @ApiResponse(responseCode = "200", description = "Optimization resource", content = @Content(schema = @Schema(implementation = Optimization.class))),
            @ApiResponse(responseCode = "404", description = "Not found", content = @Content(schema = @Schema(implementation = ErrorMessage.class)))})
    @JsonView(Optimization.View.Public.class)
    @RequiredPermissions(WorkspaceUserPermission.OPTIMIZATION_RUN_VIEW)
    public Response get(@PathParam("id") UUID id) {
        log.info("Getting optimization by id '{}'", id);
        var optimization = optimizationService.getById(id)
                .transform(Offload::subscribeOnOriginal)
                .contextWrite(ctx -> setRequestContext(ctx, requestContext))
                .block();
        log.info("Got optimization by id '{}', datasetId '{}'", optimization.id(), optimization.datasetId());
        return Response.ok().entity(optimization).build();
    }

    @POST
    @Operation(operationId = "createOptimization", summary = "Create optimization", description = "Create optimization", responses = {
            @ApiResponse(responseCode = "201", description = "Created", headers = {
                    @Header(name = "Location", required = true, example = "${basePath}/v1/private/optimizations/{id}", schema = @Schema(implementation = String.class))})})
    @RateLimited
    @RequiredPermissions(WorkspaceUserPermission.OPTIMIZATION_STUDIO_USE)
    public Response create(
            @RequestBody(content = @Content(schema = @Schema(implementation = Optimization.class))) @JsonView(Optimization.View.Write.class) @NotNull @Valid Optimization optimization,
            @Context UriInfo uriInfo) {
        var workspaceId = requestContext.get().getWorkspaceId();
        log.info("Creating optimization with id '{}', name '{}', datasetName '{}', workspaceId '{}'",
                optimization.id(), optimization.name(), optimization.datasetName(), workspaceId);

        // For Studio optimizations, inject the API key from the request header
        var optimizationToCreate = optimization;
        if (optimization.studioConfig() != null) {
            if (!serviceToggles.isOptimizationStudioRunsEnabled()) {
                return studioRunsPaused();
            }
            StudioModelParameters.validate(optimization.studioConfig());
            var opikApiKey = requestContext.get().getHeaders().getFirst(RequestContext.OPIK_API_KEY);
            var enrichedConfig = optimization.studioConfig().toBuilder()
                    .opikApiKey(opikApiKey)
                    .build();
            optimizationToCreate = optimization.toBuilder()
                    .studioConfig(enrichedConfig)
                    .build();
        }

        var id = optimizationService.upsert(optimizationToCreate)
                .transform(Offload::subscribeOnOriginal)
                .contextWrite(ctx -> setRequestContext(ctx, requestContext))
                .block();
        var uri = uriInfo.getAbsolutePathBuilder().path("/%s".formatted(id)).build();
        log.info("Created optimization with id '{}', name '{}', datasetName '{}', workspaceId '{}'",
                id, optimization.name(), optimization.datasetName(), workspaceId);

        return Response.created(uri).build();
    }

    @POST
    @Path("/delete")
    @Operation(operationId = "deleteOptimizationsById", summary = "Delete optimizations by id", description = "Delete optimizations by id", responses = {
            @ApiResponse(responseCode = "204", description = "No content")})
    @RequiredPermissions(WorkspaceUserPermission.OPTIMIZATION_RUN_DELETE)
    public Response deleteOptimizationsById(
            @RequestBody(content = @Content(schema = @Schema(implementation = DeleteIdsHolder.class))) @NotNull @Valid DeleteIdsHolder request) {
        log.info("Deleting optimizations, count '{}'", request.ids().size());
        optimizationService.delete(request.ids())
                .transform(Offload::subscribeOnOriginal)
                .contextWrite(ctx -> setRequestContext(ctx, requestContext))
                .block();
        log.info("Deleted optimizations, count '{}'", request.ids().size());
        return Response.noContent().build();
    }

    @PUT
    @Path("/{id}")
    @Operation(operationId = "updateOptimizationsById", summary = "Update optimization by id", description = "Update optimization by id", responses = {
            @ApiResponse(responseCode = "204", description = "No content")})
    @RequiredPermissions(WorkspaceUserPermission.OPTIMIZATION_STUDIO_USE)
    public Response updateOptimizationsById(@PathParam("id") UUID id,
            @RequestBody(content = @Content(schema = @Schema(implementation = OptimizationUpdate.class))) @NotNull @Valid OptimizationUpdate request) {
        log.info("Update optimization with id '{}', with request '{}'", id, request);

        optimizationService.update(id, request)
                .transform(Offload::subscribeOnOriginal)
                .contextWrite(ctx -> setRequestContext(ctx, requestContext))
                .block();

        log.info("Updates optimization with id '{}'", id);

        return Response.noContent().build();
    }

    // ==================== Studio Endpoints ====================

    @GET
    @Path("/studio/{id}/logs")
    @Operation(operationId = "getStudioOptimizationLogs", summary = "Get Studio optimization logs", description = "Get presigned S3 URL for downloading optimization logs", responses = {
            @ApiResponse(responseCode = "200", description = "Logs response", content = @Content(schema = @Schema(implementation = OptimizationStudioLog.class))),
            @ApiResponse(responseCode = "404", description = "Not found", content = @Content(schema = @Schema(implementation = ErrorMessage.class)))
    })
    @RequiredPermissions(WorkspaceUserPermission.OPTIMIZATION_RUN_VIEW)
    public Response studioGetLogs(@PathParam("id") UUID id) {
        log.info("Getting logs for Studio optimization id: '{}'", id);

        var logs = optimizationService.generateStudioLogsResponse(id)
                .transform(Offload::subscribeOnOriginal)
                .contextWrite(ctx -> setRequestContext(ctx, requestContext))
                .block();

        log.info("Generated logs URL for Studio optimization id: '{}'", id);
        return Response.ok(logs).build();
    }

    private Response studioRunsPaused() {
        log.info("Refused a new Optimization Studio run, workspaceId '{}': Studio runs are paused",
                requestContext.get().getWorkspaceId());
        return Response.status(Response.Status.SERVICE_UNAVAILABLE)
                .entity(new ErrorMessage(Response.Status.SERVICE_UNAVAILABLE.getStatusCode(), STUDIO_RUNS_PAUSED))
                .build();
    }
}
