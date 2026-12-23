package com.comet.opik.api.resources.v1.priv;

import com.codahale.metrics.annotation.Timed;
import com.comet.opik.api.DeleteIdsHolder;
import com.comet.opik.api.Experiment;
import com.comet.opik.api.ExperimentBatchUpdate;
import com.comet.opik.api.ExperimentExecutionRequest;
import com.comet.opik.api.ExperimentExecutionResponse;
import com.comet.opik.api.ExperimentGroupAggregationsResponse;
import com.comet.opik.api.ExperimentGroupCriteria;
import com.comet.opik.api.ExperimentGroupResponse;
import com.comet.opik.api.ExperimentItem;
import com.comet.opik.api.ExperimentItemBulkRecord;
import com.comet.opik.api.ExperimentItemBulkUpload;
import com.comet.opik.api.ExperimentItemStreamRequest;
import com.comet.opik.api.ExperimentItemsBatch;
import com.comet.opik.api.ExperimentItemsDelete;
import com.comet.opik.api.ExperimentSearchCriteria;
import com.comet.opik.api.ExperimentStreamRequest;
import com.comet.opik.api.ExperimentType;
import com.comet.opik.api.ExperimentUpdate;
import com.comet.opik.api.FeedbackDefinition;
import com.comet.opik.api.FeedbackScoreNames;
import com.comet.opik.api.IdsHolder;
import com.comet.opik.api.filter.DatasetItemFilter;
import com.comet.opik.api.filter.ExperimentFilter;
import com.comet.opik.api.filter.FiltersFactory;
import com.comet.opik.api.grouping.ExperimentGroupingFactory;
import com.comet.opik.api.grouping.GroupBy;
import com.comet.opik.api.resources.v1.priv.validate.ExperimentItemBulkValidator;
import com.comet.opik.api.resources.v1.priv.validate.ParamsValidator;
import com.comet.opik.api.sorting.ExperimentSortingFactory;
import com.comet.opik.api.sorting.SortingField;
import com.comet.opik.domain.EntityType;
import com.comet.opik.domain.ExperimentExecutionService;
import com.comet.opik.domain.ExperimentItemBulkIngestionService;
import com.comet.opik.domain.ExperimentItemSearchCriteria;
import com.comet.opik.domain.ExperimentItemService;
import com.comet.opik.domain.ExperimentService;
import com.comet.opik.domain.FeedbackScoreService;
import com.comet.opik.domain.IdGenerator;
import com.comet.opik.domain.ProjectService;
import com.comet.opik.domain.Streamer;
import com.comet.opik.domain.workspaces.WorkspaceMetadataService;
import com.comet.opik.infrastructure.auth.RequestContext;
import com.comet.opik.infrastructure.auth.RequiredPermissions;
import com.comet.opik.infrastructure.auth.WorkspaceUserPermission;
import com.comet.opik.infrastructure.ratelimit.RateLimited;
import com.comet.opik.infrastructure.usagelimit.UsageLimited;
import com.comet.opik.utils.Offload;
import com.comet.opik.utils.RetryUtils;
import com.fasterxml.jackson.annotation.JsonView;
import com.fasterxml.jackson.databind.JsonNode;
import io.dropwizard.jersey.errors.ErrorMessage;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.ArraySchema;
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
import jakarta.ws.rs.PATCH;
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
import org.glassfish.jersey.server.ChunkedOutput;

import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import static com.comet.opik.utils.AsyncUtils.setRequestContext;

@Path("/v1/private/experiments")
@Produces(MediaType.APPLICATION_JSON)
@Consumes(MediaType.APPLICATION_JSON)
@Timed
@Slf4j
@RequiredArgsConstructor(onConstructor_ = @Inject)
@Tag(name = "Experiments", description = "Experiment resources")
public class ExperimentsResource {

    private final @NonNull ExperimentService experimentService;
    private final @NonNull ExperimentItemService experimentItemService;
    private final @NonNull FeedbackScoreService feedbackScoreService;
    private final @NonNull Provider<RequestContext> requestContext;
    private final @NonNull IdGenerator idGenerator;
    private final @NonNull Streamer streamer;
    private final @NonNull ExperimentSortingFactory sortingFactory;
    private final @NonNull WorkspaceMetadataService workspaceMetadataService;
    private final @NonNull ExperimentItemBulkIngestionService experimentItemBulkIngestionService;
    private final @NonNull FiltersFactory filtersFactory;
    private final @NonNull ExperimentGroupingFactory groupingFactory;
    private final @NonNull ExperimentExecutionService experimentExecutionService;

    @GET
    @Operation(operationId = "findExperiments", summary = "Find experiments", description = "Find experiments", responses = {
            @ApiResponse(responseCode = "200", description = "Experiments resource", content = @Content(schema = @Schema(implementation = Experiment.ExperimentPage.class))),
            @ApiResponse(responseCode = "400", description = "Bad Request", content = @Content(schema = @Schema(implementation = ErrorMessage.class)))
    })
    @RequiredPermissions(WorkspaceUserPermission.EXPERIMENT_VIEW)
    @JsonView(Experiment.View.Public.class)
    public Response find(
            @QueryParam("page") @Min(1) @DefaultValue("1") int page,
            @QueryParam("size") @Min(1) @DefaultValue("10") int size,
            @QueryParam("datasetId") UUID datasetId,
            @QueryParam("optimization_id") UUID optimizationId,
            @QueryParam("types") String typesQueryParam,
            @QueryParam("name") @Schema(description = "Filter experiments by name (partial match, case insensitive)") String name,
            @QueryParam("dataset_deleted") boolean datasetDeleted,
            @QueryParam("prompt_id") UUID promptId,
            @QueryParam("project_id") UUID projectId,
            @QueryParam("project_deleted") boolean projectDeleted,
            @QueryParam("sorting") String sorting,
            @QueryParam("filters") String filters,
            @QueryParam("experiment_ids") @Schema(description = "Filter experiments by a list of experiment IDs") String experimentIds,
            @QueryParam("force_sorting") @DefaultValue("false") @Schema(description = "Force sorting even when exceeding the endpoint result set limit. May result in slower queries") boolean forceSorting) {

        List<SortingField> sortingFields = sortingFactory.newSorting(sorting);

        var metadata = workspaceMetadataService.getExperimentMetadata(
                requestContext.get().getWorkspaceId(), datasetId)
                .transform(Offload::subscribeOnOriginal)
                .contextWrite(ctx -> Offload.originalOn(ctx, Offload.virtualThreads()))
                .block();
        if (!forceSorting && !sortingFields.isEmpty() && metadata.cannotUseDynamicSorting()) {
            sortingFields = List.of();
        }

        var experimentFilters = filtersFactory.newFilters(filters, ExperimentFilter.LIST_TYPE_REFERENCE);

        var types = Optional.ofNullable(typesQueryParam)
                .map(queryParam -> ParamsValidator.get(queryParam, ExperimentType.class, "types"))
                .orElse(null);

        var experimentIdsParsed = Optional.ofNullable(experimentIds)
                .filter(param -> !param.isBlank())
                .map(ParamsValidator::getIds)
                .orElse(null);

        var experimentSearchCriteria = ExperimentSearchCriteria.builder()
                .datasetId(datasetId)
                .name(name)
                .entityType(EntityType.TRACE)
                .datasetDeleted(datasetDeleted)
                .promptId(promptId)
                .projectId(projectId)
                .projectDeleted(projectDeleted)
                .sortingFields(sortingFields)
                .optimizationId(optimizationId)
                .types(types)
                .filters(experimentFilters)
                .experimentIds(experimentIdsParsed)
                .build();

        log.info("Finding experiments by '{}', page '{}', size '{}'", experimentSearchCriteria, page, size);
        var experiments = experimentService.find(page, size, experimentSearchCriteria)
                .map(experimentPage -> {
                    if (!forceSorting && metadata.cannotUseDynamicSorting()) {
                        return experimentPage.toBuilder().sortableBy(List.of()).build();
                    }
                    return experimentPage;
                })
                .transform(Offload::subscribeOnOriginal)
                .contextWrite(ctx -> setRequestContext(ctx, requestContext))
                .block();
        log.info("Found experiments by '{}', count '{}', page '{}', size '{}'",
                experimentSearchCriteria, experiments.size(), page, size);

        return Response.ok().entity(experiments).build();
    }

    @GET
    @Path("/groups")
    @Operation(operationId = "findExperimentGroups", summary = "Find experiment groups", description = "Find experiments grouped by specified fields", responses = {
            @ApiResponse(responseCode = "200", description = "Experiment groups", content = @Content(schema = @Schema(implementation = ExperimentGroupResponse.class))),
            @ApiResponse(responseCode = "400", description = "Bad Request", content = @Content(schema = @Schema(implementation = ErrorMessage.class)))
    })
    @RequiredPermissions(WorkspaceUserPermission.EXPERIMENT_VIEW)
    public Response findGroups(
            @QueryParam("groups") String groupsQueryParam,
            @QueryParam("types") String typesQueryParam,
            @QueryParam("name") @Schema(description = "Filter experiments by name (partial match, case insensitive)") String name,
            @QueryParam("project_id") UUID projectId,
            @QueryParam("project_deleted") Boolean projectDeleted,
            @QueryParam("filters") String filters) {

        // Parse and validate groups parameter using GroupingFactory
        List<GroupBy> groups = groupingFactory.newGrouping(groupsQueryParam);

        // Parse optional parameters
        var types = Optional.ofNullable(typesQueryParam)
                .map(queryParam -> ParamsValidator.get(queryParam, ExperimentType.class, "types"))
                .orElse(null);

        var experimentFilters = filtersFactory.newFilters(filters, ExperimentFilter.LIST_TYPE_REFERENCE);

        var experimentGroupCriteria = ExperimentGroupCriteria.builder()
                .groups(groups)
                .name(name)
                .types(types)
                .filters(experimentFilters)
                .projectId(projectId)
                .projectDeleted(projectDeleted)
                .build();

        log.info("Finding experiment groups by criteria '{}'", experimentGroupCriteria);
        var groupResponse = experimentService.findGroups(experimentGroupCriteria)
                .transform(Offload::subscribeOnOriginal)
                .contextWrite(ctx -> setRequestContext(ctx, requestContext))
                .block();
        log.info("Found experiment groups, total top-level groups: {}", groupResponse.content().size());

        return Response.ok().entity(groupResponse).build();
    }

    @GET
    @Path("/groups/aggregations")
    @Operation(operationId = "findExperimentGroupsAggregations", summary = "Find experiment groups with aggregations", description = "Find experiments grouped by specified fields with aggregation metrics", responses = {
            @ApiResponse(responseCode = "200", description = "Experiment groups with aggregations", content = @Content(schema = @Schema(implementation = ExperimentGroupAggregationsResponse.class))),
            @ApiResponse(responseCode = "400", description = "Bad Request", content = @Content(schema = @Schema(implementation = ErrorMessage.class)))
    })
    @RequiredPermissions(WorkspaceUserPermission.EXPERIMENT_VIEW)
    public Response findGroupsAggregations(
            @QueryParam("groups") String groupsQueryParam,
            @QueryParam("types") String typesQueryParam,
            @QueryParam("name") @Schema(description = "Filter experiments by name (partial match, case insensitive)") String name,
            @QueryParam("project_id") UUID projectId,
            @QueryParam("project_deleted") @Schema(description = "Filter experiments by deleted projects") Boolean projectDeleted,
            @QueryParam("filters") String filters) {

        // Parse and validate groups parameter using GroupingFactory
        List<GroupBy> groups = groupingFactory.newGrouping(groupsQueryParam);

        // Parse optional parameters
        var types = Optional.ofNullable(typesQueryParam)
                .map(queryParam -> ParamsValidator.get(queryParam, ExperimentType.class, "types"))
                .orElse(null);

        var experimentFilters = filtersFactory.newFilters(filters, ExperimentFilter.LIST_TYPE_REFERENCE);

        var experimentGroupCriteria = ExperimentGroupCriteria.builder()
                .groups(groups)
                .name(name)
                .types(types)
                .filters(experimentFilters)
                .projectId(projectId)
                .projectDeleted(projectDeleted)
                .build();

        log.info("Finding experiment groups aggregations by criteria '{}'", experimentGroupCriteria);
        var groupAggregationsResponse = experimentService.findGroupsAggregations(experimentGroupCriteria)
                .transform(Offload::subscribeOnOriginal)
                .contextWrite(ctx -> setRequestContext(ctx, requestContext))
                .block();
        log.info("Found experiment groups aggregations, total top-level groups: {}",
                groupAggregationsResponse.content().size());

        return Response.ok().entity(groupAggregationsResponse).build();
    }

    @GET
    @Path("/{id}")
    @Operation(operationId = "getExperimentById", summary = "Get experiment by id", description = "Get experiment by id", responses = {
            @ApiResponse(responseCode = "200", description = "Experiment resource", content = @Content(schema = @Schema(implementation = Experiment.class))),
            @ApiResponse(responseCode = "404", description = "Not found", content = @Content(schema = @Schema(implementation = ErrorMessage.class)))})
    @RequiredPermissions(WorkspaceUserPermission.EXPERIMENT_VIEW)
    @JsonView(Experiment.View.Public.class)
    public Response get(@PathParam("id") UUID id) {

        log.info("Getting experiment by id '{}'", id);
        var experiment = experimentService.getById(id)
                .transform(Offload::subscribeOnOriginal)
                .contextWrite(ctx -> setRequestContext(ctx, requestContext))
                .block();
        log.info("Got experiment by id '{}', datasetId '{}'", experiment.id(), experiment.datasetId());
        return Response.ok().entity(experiment).build();
    }

    @POST
    @Operation(operationId = "createExperiment", summary = "Create experiment", description = "Create experiment", responses = {
            @ApiResponse(responseCode = "201", description = "Created", headers = {
                    @Header(name = "Location", required = true, example = "${basePath}/v1/private/experiments/{id}", schema = @Schema(implementation = String.class))})})
    @RequiredPermissions(WorkspaceUserPermission.EXPERIMENT_CREATE)
    @RateLimited
    public Response create(
            @RequestBody(content = @Content(schema = @Schema(implementation = Experiment.class))) @JsonView(Experiment.View.Write.class) @NotNull @Valid Experiment experiment,
            @Context UriInfo uriInfo) {
        var workspaceId = requestContext.get().getWorkspaceId();
        log.info("Creating experiment with id '{}', name '{}', datasetName '{}', workspaceId '{}'",
                experiment.id(), experiment.name(), experiment.datasetName(), workspaceId);
        var id = experimentService.create(experiment)
                .transform(Offload::subscribeOnOriginal)
                .contextWrite(ctx -> setRequestContext(ctx, requestContext))
                .block();
        var uri = uriInfo.getAbsolutePathBuilder().path("/%s".formatted(id)).build();
        log.info("Created experiment with id '{}', name '{}', datasetName '{}', workspaceId '{}'",
                id, experiment.name(), experiment.datasetName(), workspaceId);
        return Response.created(uri).build();
    }

    @PATCH
    @Path("/{id}")
    @Operation(operationId = "updateExperiment", summary = "Update experiment by id", description = "Update experiment by id", responses = {
            @ApiResponse(responseCode = "204", description = "No Content"),
            @ApiResponse(responseCode = "404", description = "Not found", content = @Content(schema = @Schema(implementation = ErrorMessage.class))),
            @ApiResponse(responseCode = "400", description = "Bad Request", content = @Content(schema = @Schema(implementation = ErrorMessage.class)))
    })
    @RequiredPermissions(WorkspaceUserPermission.EXPERIMENT_CREATE)
    @RateLimited
    public Response update(@PathParam("id") UUID id,
            @RequestBody(content = @Content(schema = @Schema(implementation = ExperimentUpdate.class))) @NotNull @Valid ExperimentUpdate experimentUpdate) {
        var workspaceId = requestContext.get().getWorkspaceId();
        log.info("Updating experiment with id '{}', workspaceId '{}'", id, workspaceId);
        experimentService.update(id, experimentUpdate)
                .transform(Offload::subscribeOnOriginal)
                .contextWrite(ctx -> setRequestContext(ctx, requestContext))
                .block();
        log.info("Updated experiment with id '{}', workspaceId '{}'", id, workspaceId);
        return Response.noContent().build();
    }

    @PATCH
    @Path("/batch")
    @Operation(operationId = "batchUpdateExperiments", summary = "Batch update experiments", description = "Update multiple experiments", responses = {
            @ApiResponse(responseCode = "204", description = "No Content"),
            @ApiResponse(responseCode = "400", description = "Bad Request", content = @Content(schema = @Schema(implementation = ErrorMessage.class)))})
    @RequiredPermissions(WorkspaceUserPermission.EXPERIMENT_CREATE)
    @RateLimited
    public Response batchUpdate(
            @RequestBody(content = @Content(schema = @Schema(implementation = ExperimentBatchUpdate.class))) @Valid @NotNull ExperimentBatchUpdate batchUpdate) {

        String workspaceId = requestContext.get().getWorkspaceId();

        log.info("Batch updating '{}' experiments on workspaceId '{}'", batchUpdate.ids().size(), workspaceId);

        experimentService.batchUpdate(batchUpdate)
                .transform(Offload::subscribeOnOriginal)
                .contextWrite(ctx -> setRequestContext(ctx, requestContext))
                .block();

        log.info("Batch updated '{}' experiments on workspaceId '{}'", batchUpdate.ids().size(), workspaceId);

        return Response.noContent().build();
    }

    @POST
    @Path("/delete")
    @Operation(operationId = "deleteExperimentsById", summary = "Delete experiments by id", description = "Delete experiments by id", responses = {
            @ApiResponse(responseCode = "204", description = "No content")})
    @RequiredPermissions(WorkspaceUserPermission.EXPERIMENT_CREATE)
    public Response deleteExperimentsById(
            @RequestBody(content = @Content(schema = @Schema(implementation = DeleteIdsHolder.class))) @NotNull @Valid DeleteIdsHolder request) {

        log.info("Deleting experiments, count '{}'", request.ids());
        experimentService.delete(request.ids())
                .transform(Offload::subscribeOnOriginal)
                .contextWrite(ctx -> setRequestContext(ctx, requestContext))
                .block();
        log.info("Deleted experiments, count '{}'", request.ids());
        return Response.noContent().build();
    }

    @POST
    @Path("/finish")
    @Operation(operationId = "finishExperiments", summary = "Finish experiments", description = "Finish experiments and trigger alert events", responses = {
            @ApiResponse(responseCode = "204", description = "No content"),
            @ApiResponse(responseCode = "400", description = "Bad Request", content = @Content(schema = @Schema(implementation = ErrorMessage.class)))
    })
    @RequiredPermissions(WorkspaceUserPermission.EXPERIMENT_CREATE)
    @RateLimited
    public Response finishExperiments(
            @RequestBody(content = @Content(schema = @Schema(implementation = DeleteIdsHolder.class))) @NotNull @Valid IdsHolder request) {

        log.info("Finishing experiments, count '{}'", request.ids().size());
        experimentService.finishExperiments(request.ids())
                .transform(Offload::subscribeOnOriginal)
                .contextWrite(ctx -> setRequestContext(ctx, requestContext))
                .block();
        log.info("Finished experiments, count '{}'", request.ids().size());

        return Response.noContent().build();
    }

    @POST
    @Path("/stream")
    @Produces(MediaType.APPLICATION_OCTET_STREAM)
    @Operation(operationId = "streamExperiments", summary = "Stream experiments", description = "Stream experiments", responses = {
            @ApiResponse(responseCode = "200", description = "Experiments stream or error during process", content = @Content(array = @ArraySchema(schema = @Schema(anyOf = {
                    Experiment.class,
                    ErrorMessage.class
            }), maxItems = 2000)))
    })
    @RequiredPermissions(WorkspaceUserPermission.EXPERIMENT_VIEW)
    @JsonView(Experiment.View.Public.class)
    public ChunkedOutput<JsonNode> streamExperiments(
            @RequestBody(content = @Content(schema = @Schema(implementation = ExperimentStreamRequest.class))) @NotNull @Valid ExperimentStreamRequest request) {
        var workspaceId = requestContext.get().getWorkspaceId();
        var userName = requestContext.get().getUserName();
        log.info("Streaming experiments by '{}', workspaceId '{}', userName '{}'", request, workspaceId, userName);
        var experiments = experimentService.get(request)
                .transform(Offload::resumeOriginal)
                .transform(Offload::subscribeOnOriginal)
                .contextWrite(
                        ctx -> Offload.originalOn(ctx, Offload.virtualThreads()).put(RequestContext.USER_NAME, userName)
                                .put(RequestContext.WORKSPACE_ID, workspaceId));
        var stream = streamer.getOutputStream(experiments);
        log.info("Streamed experiments by '{}', workspaceId '{}', userName '{}'", request, workspaceId, userName);
        return stream;
    }

    // Experiment Item Resources

    @GET
    @Path("/items/{id}")
    @Operation(operationId = "getExperimentItemById", summary = "Get experiment item by id", description = "Get experiment item by id", responses = {
            @ApiResponse(responseCode = "200", description = "Experiment item resource", content = @Content(schema = @Schema(implementation = ExperimentItem.class))),
            @ApiResponse(responseCode = "404", description = "Not found", content = @Content(schema = @Schema(implementation = ErrorMessage.class)))})
    @RequiredPermissions(WorkspaceUserPermission.EXPERIMENT_VIEW)
    @JsonView(ExperimentItem.View.Public.class)
    public Response getExperimentItem(@PathParam("id") UUID id) {

        log.info("Getting experiment item by id '{}'", id);
        var experimentItem = experimentItemService.get(id)
                .transform(Offload::subscribeOnOriginal)
                .contextWrite(ctx -> setRequestContext(ctx, requestContext))
                .block();

        log.info("Got experiment item by id '{}', experimentId '{}', datasetItemId '{}', traceId '{}'",
                experimentItem.id(),
                experimentItem.experimentId(),
                experimentItem.datasetItemId(),
                experimentItem.traceId());
        return Response.ok().entity(experimentItem).build();
    }

    @POST
    @Path("/items/stream")
    @Produces(MediaType.APPLICATION_OCTET_STREAM)
    @Operation(operationId = "streamExperimentItems", summary = "Stream experiment items", description = "Stream experiment items", responses = {
            @ApiResponse(responseCode = "200", description = "Experiment items stream or error during process", content = @Content(array = @ArraySchema(schema = @Schema(anyOf = {
                    ExperimentItem.class,
                    ErrorMessage.class
            }), maxItems = 2000)))
    })
    @RequiredPermissions(WorkspaceUserPermission.EXPERIMENT_VIEW)
    public ChunkedOutput<JsonNode> streamExperimentItems(
            @RequestBody(content = @Content(schema = @Schema(implementation = ExperimentItemStreamRequest.class))) @NotNull @Valid ExperimentItemStreamRequest request) {
        var workspaceId = requestContext.get().getWorkspaceId();
        var userName = requestContext.get().getUserName();
        log.info("Streaming experiment items by '{}', workspaceId '{}'", request, workspaceId);
        var criteria = ExperimentItemSearchCriteria.builder()
                .experimentName(request.experimentName())
                .limit(request.limit())
                .lastRetrievedId(request.lastRetrievedId())
                .truncate(request.truncate())
                .projectName(request.projectName())
                .build();
        var items = experimentItemService.getExperimentItems(criteria)
                .transform(Offload::resumeOriginal)
                .transform(Offload::subscribeOnOriginal)
                .contextWrite(
                        ctx -> Offload.originalOn(ctx, Offload.virtualThreads()).put(RequestContext.USER_NAME, userName)
                                .put(RequestContext.WORKSPACE_ID, workspaceId));
        var stream = streamer.getOutputStream(items);
        log.info("Streamed experiment items by '{}', workspaceId '{}'", request, workspaceId);
        return stream;
    }

    @POST
    @Path("/items")
    @Operation(operationId = "createExperimentItems", summary = "Create experiment items", description = "Create experiment items", responses = {
            @ApiResponse(responseCode = "204", description = "No content")})
    @RequiredPermissions(WorkspaceUserPermission.EXPERIMENT_CREATE)
    @RateLimited
    @UsageLimited
    public Response createExperimentItems(
            @RequestBody(content = @Content(schema = @Schema(implementation = ExperimentItemsBatch.class))) @NotNull @Valid ExperimentItemsBatch request) {

        // Generate ids for items without ids before the retryable operation
        Set<ExperimentItem> newRequest = request.experimentItems()
                .stream()
                .map(item -> {
                    if (item.id() == null) {
                        return item.toBuilder().id(idGenerator.generateId()).build();
                    }
                    return item;
                }).collect(Collectors.toSet());

        log.info("Creating experiment items, count '{}'", newRequest.size());
        experimentItemService.create(newRequest)
                .transform(Offload::subscribeOnOriginal)
                .contextWrite(ctx -> setRequestContext(ctx, requestContext))
                .retryWhen(RetryUtils.handleConnectionError())
                .block();
        log.info("Created experiment items, count '{}'", newRequest.size());
        return Response.noContent().build();
    }

    @POST
    @Path("/items/delete")
    @Operation(operationId = "deleteExperimentItems", summary = "Delete experiment items", description = "Delete experiment items", responses = {
            @ApiResponse(responseCode = "204", description = "No content"),
    })
    @RequiredPermissions(WorkspaceUserPermission.EXPERIMENT_CREATE)
    public Response deleteExperimentItems(
            @RequestBody(content = @Content(schema = @Schema(implementation = ExperimentItemsDelete.class))) @NotNull @Valid ExperimentItemsDelete request) {

        log.info("Deleting experiment items, count '{}'", request.ids().size());
        experimentItemService.delete(request.ids())
                .transform(Offload::subscribeOnOriginal)
                .contextWrite(ctx -> setRequestContext(ctx, requestContext))
                .block();
        log.info("Deleted experiment items, count '{}'", request.ids().size());
        return Response.noContent().build();
    }

    @PUT
    @Path("/items/bulk")
    @Operation(operationId = "experimentItemsBulk", summary = "Record experiment items in bulk", description = "Record experiment items in bulk with traces, spans, and feedback scores. "
            +
            "Maximum request size is 4MB.", responses = {
                    @ApiResponse(responseCode = "204", description = "No content"),
                    @ApiResponse(responseCode = "400", description = "Bad Request", content = @Content(schema = @Schema(implementation = ErrorMessage.class))),
                    @ApiResponse(responseCode = "409", description = "Conflict", content = @Content(schema = @Schema(implementation = ErrorMessage.class))),
                    @ApiResponse(responseCode = "422", description = "Unprocessable Content", content = @Content(schema = @Schema(implementation = com.comet.opik.api.error.ErrorMessage.class))),
            })
    @RequiredPermissions({WorkspaceUserPermission.EXPERIMENT_CREATE, WorkspaceUserPermission.TRACE_SPAN_THREAD_LOG})
    @RateLimited
    @UsageLimited
    public Response experimentItemsBulk(
            @RequestBody(content = @Content(schema = @Schema(implementation = ExperimentItemBulkUpload.class))) @NotNull @Valid @JsonView(ExperimentItemBulkUpload.View.ExperimentItemBulkWriteView.class) ExperimentItemBulkUpload request) {

        log.info("Recording experiment items in bulk, count '{}', experimentId '{}'", request.items().size(),
                request.experimentId());

        List<ExperimentItemBulkRecord> items = request.items()
                .stream()
                .map(item -> ExperimentItemBulkMapper.addIdsIfRequired(idGenerator, item))
                .map(item -> {
                    ExperimentItemBulkValidator.validate(item);
                    return item;
                })
                .toList();

        Experiment experiment = Experiment.builder()
                .id(request.experimentId())
                .datasetName(request.datasetName())
                .name(request.experimentName())
                .projectName(request.projectName())
                .build();

        // The service resolves the project (explicit project_name, else derived from the existing experiment
        // or dataset, else the default project) and reports which deprecated fallback (if any) it used.
        ExperimentItemBulkIngestionService.ProjectFallback fallback = experimentItemBulkIngestionService
                .ingest(experiment, request.projectName(), items)
                .transform(Offload::subscribeOnOriginal)
                .contextWrite(ctx -> setRequestContext(ctx, requestContext))
                .retryWhen(RetryUtils.handleConnectionError())
                .block();

        log.info("Recorded experiment items in bulk, count '{}', experimentId '{}'", request.items().size(),
                request.experimentId());

        Response.ResponseBuilder responseBuilder = Response.noContent();

        // Surface the deprecated implicit-fallback as the X-Opik-Deprecation header (on the request thread, so
        // the request-scoped fallback message can be set/read safely — same mechanism as other resources).
        switch (fallback) {
            case DATASET -> {
                requestContext.get().setWorkspaceFallbackFor("Dataset", request.datasetName());
                responseBuilder.header(RequestContext.WORKSPACE_FALLBACK_HEADER,
                        requestContext.get().getWorkspaceFallbackMessage());
            }
            case DEFAULT -> responseBuilder.header(RequestContext.WORKSPACE_FALLBACK_HEADER,
                    ("project_name could not be resolved; traces without a project were placed in the default "
                            + "project '%s'. This fallback is deprecated, please provide project_name.")
                            .formatted(ProjectService.DEFAULT_PROJECT));
            case NONE -> {
                // no deprecation
            }
        }

        return responseBuilder.build();
    }

    @GET
    @Path("/feedback-scores/names")
    @Operation(operationId = "findFeedbackScoreNames", summary = "Find Feedback Score names", description = "Find Feedback Score names", responses = {
            @ApiResponse(responseCode = "200", description = "Feedback Scores resource", content = @Content(schema = @Schema(implementation = FeedbackScoreNames.class)))
    })
    @RequiredPermissions(WorkspaceUserPermission.EXPERIMENT_VIEW)
    @JsonView({FeedbackDefinition.View.Public.class})
    public Response findFeedbackScoreNames(
            @QueryParam("experiment_ids") String experimentIdsQueryParam,
            @QueryParam("project_id") UUID projectId) {

        var experimentIds = Optional.ofNullable(experimentIdsQueryParam)
                .map(ParamsValidator::getIds)
                .orElse(Collections.emptySet());

        String workspaceId = requestContext.get().getWorkspaceId();

        log.info("Find feedback score names by experiment_ids '{}', project_id '{}', on workspaceId '{}'",
                experimentIds, projectId, workspaceId);
        FeedbackScoreNames feedbackScoreNames = feedbackScoreService
                .getExperimentsFeedbackScoreNames(experimentIds, projectId)
                .transform(Offload::subscribeOnOriginal)
                .contextWrite(ctx -> setRequestContext(ctx, requestContext))
                .block();
        log.info("Found feedback score names '{}' by experiment_ids '{}', project_id '{}', on workspaceId '{}'",
                feedbackScoreNames.scores().size(), experimentIds, projectId, workspaceId);

        return Response.ok(feedbackScoreNames).build();
    }

    @PUT
    @Path("/cancel")
    @Operation(operationId = "cancelExperiments", summary = "Cancel running experiments", description = "Stops the given experiments: queued items are skipped and the experiments are marked cancelled", responses = {
            @ApiResponse(responseCode = "204", description = "No content"),
            @ApiResponse(responseCode = "403", description = "Forbidden", content = @Content(schema = @Schema(implementation = ErrorMessage.class))),
            @ApiResponse(responseCode = "429", description = "Too many requests", content = @Content(schema = @Schema(implementation = ErrorMessage.class)))
    })
    @RequiredPermissions(WorkspaceUserPermission.EXPERIMENT_CREATE)
    @RateLimited
    public Response cancelExperiments(
            @RequestBody(content = @Content(schema = @Schema(implementation = IdsHolder.class))) @NotNull @Valid IdsHolder idsHolder) {

        var workspaceId = requestContext.get().getWorkspaceId();

        log.info("Cancelling experiments '{}', workspaceId '{}'", idsHolder.ids(), workspaceId);

        experimentExecutionService.cancel(idsHolder.ids())
                .transform(Offload::subscribeOnOriginal)
                .contextWrite(ctx -> setRequestContext(ctx, requestContext))
                .block();

        log.info("Cancelled experiments '{}', workspaceId '{}'", idsHolder.ids(), workspaceId);

        return Response.noContent().build();
    }

    @POST
    @Path("/execute")
    @Operation(operationId = "executeExperiment", summary = "Create and execute experiment", description = "Creates experiments for each prompt variant and asynchronously processes all dataset items", responses = {
            @ApiResponse(responseCode = "202", description = "Experiments created and processing started", content = @Content(schema = @Schema(implementation = ExperimentExecutionResponse.class))),
            @ApiResponse(responseCode = "400", description = "Bad Request", content = @Content(schema = @Schema(implementation = ErrorMessage.class))),
            @ApiResponse(responseCode = "403", description = "Forbidden", content = @Content(schema = @Schema(implementation = ErrorMessage.class))),
            @ApiResponse(responseCode = "429", description = "Too many requests", content = @Content(schema = @Schema(implementation = ErrorMessage.class)))
    })
    @RequiredPermissions(WorkspaceUserPermission.EXPERIMENT_CREATE)
    @RateLimited
    public Response execute(@NotNull @Valid ExperimentExecutionRequest request) {
        var workspaceId = requestContext.get().getWorkspaceId();

        List<DatasetItemFilter> datasetItemFilters = Optional
                .ofNullable(filtersFactory.newFilters(request.filters(), DatasetItemFilter.LIST_TYPE_REFERENCE))
                .orElse(List.of())
                .stream()
                .map(DatasetItemFilter.class::cast)
                .toList();

        log.info("Executing experiment for dataset '{}', workspaceId '{}', prompts '{}', filters '{}'",
                request.datasetName(), workspaceId, request.prompts().size(), datasetItemFilters.size());

        var response = experimentExecutionService.createAndExecute(request, datasetItemFilters)
                .transform(Offload::subscribeOnOriginal)
                .contextWrite(ctx -> setRequestContext(ctx, requestContext))
                .block();

        return Response.status(Response.Status.ACCEPTED)
                .entity(response)
                .build();
    }

}
