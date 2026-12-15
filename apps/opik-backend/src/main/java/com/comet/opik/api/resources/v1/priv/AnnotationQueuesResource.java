package com.comet.opik.api.resources.v1.priv;

import com.codahale.metrics.annotation.Timed;
import com.comet.opik.api.AnnotationQueue;
import com.comet.opik.api.AnnotationQueueBatch;
import com.comet.opik.api.AnnotationQueueItem;
import com.comet.opik.api.AnnotationQueueItemIds;
import com.comet.opik.api.AnnotationQueueItemSource;
import com.comet.opik.api.AnnotationQueueSearchCriteria;
import com.comet.opik.api.AnnotationQueueUpdate;
import com.comet.opik.api.BatchDelete;
import com.comet.opik.api.LockResponse;
import com.comet.opik.api.LocksResponse;
import com.comet.opik.api.filter.AnnotationQueueFilter;
import com.comet.opik.api.filter.FiltersFactory;
import com.comet.opik.api.sorting.AnnotationQueueSortingFactory;
import com.comet.opik.api.sorting.SortingField;
import com.comet.opik.domain.AnnotationQueueItemLockService;
import com.comet.opik.domain.AnnotationQueueService;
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

import java.util.List;
import java.util.UUID;

import static com.comet.opik.utils.AsyncUtils.setRequestContext;

@Path("/v1/private/annotation-queues")
@Produces(MediaType.APPLICATION_JSON)
@Consumes(MediaType.APPLICATION_JSON)
@Timed
@Slf4j
@RequiredArgsConstructor(onConstructor_ = @Inject)
@Tag(name = "Annotation Queues", description = "Private annotation queue operations")
public class AnnotationQueuesResource {

    private final @NonNull AnnotationQueueService annotationQueueService;
    private final @NonNull Provider<RequestContext> requestContext;
    private final @NonNull AnnotationQueueSortingFactory sortingFactory;
    private final @NonNull FiltersFactory filtersFactory;
    private final @NonNull AnnotationQueueItemLockService lockService;

    @GET
    @Operation(operationId = "findAnnotationQueues", summary = "Find annotation queues", description = "Find annotation queues with filtering and sorting", responses = {
            @ApiResponse(responseCode = "200", description = "Annotation queues page", content = @Content(schema = @Schema(implementation = AnnotationQueue.AnnotationQueuePage.class)))
    })
    @RequiredPermissions(WorkspaceUserPermission.ANNOTATION_QUEUE_VIEW)
    @JsonView(AnnotationQueue.View.Public.class)
    public Response findAnnotationQueues(
            @QueryParam("page") @Min(1) @DefaultValue("1") int page,
            @QueryParam("size") @Min(1) @DefaultValue("10") int size,
            @QueryParam("name") @Schema(description = "Filter annotation queues by name (partial match, case insensitive)") String name,
            @QueryParam("filters") String filters,
            @QueryParam("sorting") String sorting) {

        List<SortingField> sortingFields = sortingFactory.newSorting(sorting);
        var annotationQueueFilters = filtersFactory.newFilters(filters, AnnotationQueueFilter.LIST_TYPE_REFERENCE);

        var searchCriteria = AnnotationQueueSearchCriteria.builder()
                .name(name)
                .filters(annotationQueueFilters)
                .sortingFields(sortingFields)
                .build();

        log.info("Finding annotation queues by '{}', page '{}', size '{}'", searchCriteria, page, size);
        var annotationQueues = annotationQueueService.find(page, size, searchCriteria)
                .transform(Offload::subscribeOnOriginal)
                .contextWrite(ctx -> setRequestContext(ctx, requestContext))
                .block();
        log.info("Found annotation queues by '{}', count '{}', page '{}', size '{}'",
                searchCriteria, annotationQueues.size(), page, size);
        return Response.ok().entity(annotationQueues).build();
    }

    @GET
    @Path("/{id}")
    @Operation(operationId = "getAnnotationQueueById", summary = "Get annotation queue by id", description = "Get annotation queue by id", responses = {
            @ApiResponse(responseCode = "200", description = "Annotation queue resource", content = @Content(schema = @Schema(implementation = AnnotationQueue.class))),
            @ApiResponse(responseCode = "404", description = "Not Found", content = @Content(schema = @Schema(implementation = ErrorMessage.class)))
    })
    @RequiredPermissions(WorkspaceUserPermission.ANNOTATION_QUEUE_VIEW)
    @JsonView(AnnotationQueue.View.Public.class)
    public Response getAnnotationQueueById(@PathParam("id") UUID id) {

        String workspaceId = requestContext.get().getWorkspaceId();

        log.info("Finding annotation queue by id '{}' on workspaceId '{}'", id, workspaceId);

        var annotationQueue = annotationQueueService.findById(id)
                .transform(Offload::subscribeOnOriginal)
                .contextWrite(ctx -> setRequestContext(ctx, requestContext))
                .block();

        log.info("Found annotation queue by id '{}' on workspaceId '{}'", id, workspaceId);

        return Response.ok().entity(annotationQueue).build();
    }

    @POST
    @Path("/batch")
    @Operation(operationId = "createAnnotationQueueBatch", summary = "Create annotation queue batch", description = "Create multiple annotation queues for human annotation workflows", responses = {
            @ApiResponse(responseCode = "204", description = "No Content"),
            @ApiResponse(responseCode = "422", description = "Unprocessable Content", content = @Content(schema = @Schema(implementation = ErrorMessage.class))),
            @ApiResponse(responseCode = "400", description = "Bad Request", content = @Content(schema = @Schema(implementation = ErrorMessage.class))),
            @ApiResponse(responseCode = "409", description = "Conflict", content = @Content(schema = @Schema(implementation = ErrorMessage.class)))
    })
    @RateLimited
    @RequiredPermissions(WorkspaceUserPermission.ANNOTATION_QUEUE_CREATE)
    public Response createAnnotationQueueBatch(
            @RequestBody(content = @Content(schema = @Schema(implementation = AnnotationQueueBatch.class))) @JsonView(AnnotationQueue.View.Write.class) @NotNull @Valid AnnotationQueueBatch batch) {

        String workspaceId = requestContext.get().getWorkspaceId();
        log.info("Creating annotation queue batch with '{}' items, workspaceId '{}'",
                batch.annotationQueues().size(), workspaceId);

        var items = annotationQueueService.createBatch(batch)
                .transform(Offload::subscribeOnOriginal)
                .contextWrite(ctx -> setRequestContext(ctx, requestContext))
                .block();

        log.info("Created annotation queue batch with '{}' items, workspaceId '{}'",
                items, workspaceId);

        return Response.noContent().build();
    }

    @POST
    @Operation(operationId = "createAnnotationQueue", summary = "Create annotation queue", description = "Create annotation queue for human annotation workflows", responses = {
            @ApiResponse(responseCode = "201", description = "Created", headers = {
                    @Header(name = "Location", required = true, example = "${basePath}/v1/private/traces/{annotationId}", schema = @Schema(implementation = String.class))}),
            @ApiResponse(responseCode = "422", description = "Unprocessable Content", content = @Content(schema = @Schema(implementation = ErrorMessage.class))),
            @ApiResponse(responseCode = "400", description = "Bad Request", content = @Content(schema = @Schema(implementation = ErrorMessage.class)))
    })
    @RateLimited
    @RequiredPermissions(WorkspaceUserPermission.ANNOTATION_QUEUE_CREATE)
    public Response createAnnotationQueue(
            @RequestBody(content = @Content(schema = @Schema(implementation = AnnotationQueue.class))) @JsonView(AnnotationQueue.View.Write.class) @NotNull @Valid AnnotationQueue request,
            @Context UriInfo uriInfo) {

        String workspaceId = requestContext.get().getWorkspaceId();
        log.info("Creating annotation queue with id '{}' on workspaceId '{}'",
                request.id(), workspaceId);

        var id = annotationQueueService.create(request)
                .transform(Offload::subscribeOnOriginal)
                .contextWrite(ctx -> setRequestContext(ctx, requestContext))
                .block();

        log.info("Created annotation queue with id '{}' on workspaceId '{}'",
                id, workspaceId);

        var uri = uriInfo.getAbsolutePathBuilder().path("/%s".formatted(id)).build();

        return Response.created(uri).build();
    }

    @PATCH
    @Path("/{id}")
    @Operation(operationId = "updateAnnotationQueue", summary = "Update annotation queue", description = "Update annotation queue by id", responses = {
            @ApiResponse(responseCode = "204", description = "No Content"),
            @ApiResponse(responseCode = "400", description = "Bad Request", content = @Content(schema = @Schema(implementation = ErrorMessage.class)))
    })
    @RequiredPermissions(WorkspaceUserPermission.ANNOTATION_QUEUE_EDIT)
    @RateLimited
    public Response updateAnnotationQueue(
            @PathParam("id") UUID id,
            @RequestBody(content = @Content(schema = @Schema(implementation = AnnotationQueueUpdate.class))) @NotNull @Valid AnnotationQueueUpdate request) {

        String workspaceId = requestContext.get().getWorkspaceId();

        log.info("Updating annotation queue with id '{}' on workspaceId '{}'", id, workspaceId);

        annotationQueueService.update(id, request)
                .transform(Offload::subscribeOnOriginal)
                .contextWrite(ctx -> setRequestContext(ctx, requestContext))
                .block();

        log.info("Updated annotation queue with id '{}' on workspaceId '{}'", id, workspaceId);

        return Response.noContent().build();
    }

    @POST
    @Path("/delete")
    @Operation(operationId = "deleteAnnotationQueueBatch", summary = "Delete annotation queue batch", description = "Delete multiple annotation queues by their IDs", responses = {
            @ApiResponse(responseCode = "204", description = "No Content"),
            @ApiResponse(responseCode = "400", description = "Bad Request", content = @Content(schema = @Schema(implementation = ErrorMessage.class)))
    })
    @RequiredPermissions(WorkspaceUserPermission.ANNOTATION_QUEUE_DELETE)
    public Response deleteAnnotationQueueBatch(
            @RequestBody(content = @Content(schema = @Schema(implementation = BatchDelete.class))) @NotNull @Valid BatchDelete batch) {

        String workspaceId = requestContext.get().getWorkspaceId();
        log.info("Deleting annotation queue batch with '{}' items, workspaceId '{}'",
                batch.ids().size(), workspaceId);

        var deletedCount = annotationQueueService.deleteBatch(batch.ids())
                .transform(Offload::subscribeOnOriginal)
                .contextWrite(ctx -> setRequestContext(ctx, requestContext))
                .block();

        log.info("Deleted annotation queue batch with '{}' items deleted, workspaceId '{}'",
                deletedCount, workspaceId);

        return Response.noContent().build();
    }

    //    annotation queue items

    @POST
    @Path("/{id}/items/add")
    @RequiredPermissions(WorkspaceUserPermission.ANNOTATION_QUEUE_ANNOTATE)
    @Operation(operationId = "addItemsToAnnotationQueue", summary = "Add items to annotation queue", description = "Add traces or threads to annotation queue", responses = {
            @ApiResponse(responseCode = "204", description = "No content"),
            @ApiResponse(responseCode = "404", description = "Not Found", content = @Content(schema = @Schema(implementation = ErrorMessage.class)))
    })
    public Response addItemsToAnnotationQueue(
            @PathParam("id") UUID queueId,
            @RequestBody(content = @Content(schema = @Schema(implementation = AnnotationQueueItemIds.class))) @Valid AnnotationQueueItemIds request) {

        String workspaceId = requestContext.get().getWorkspaceId();

        log.info("Adding '{}' items to annotation queue with id '{}' on workspaceId '{}'",
                request.ids().size(), queueId, workspaceId);

        annotationQueueService.addItems(queueId, request.ids(), AnnotationQueueItemSource.MANUAL)
                .transform(Offload::subscribeOnOriginal)
                .contextWrite(ctx -> setRequestContext(ctx, requestContext))
                .block();

        log.info("Added '{}' items to annotation queue with id '{}' on workspaceId '{}'",
                request.ids().size(), queueId, workspaceId);

        return Response.noContent().build();
    }

    @POST
    @Path("/{id}/items/search")
    // VIEW, not ANNOTATE: this is a read, and the items table calls it on every page load to render the
    // Source column. Gating it on ANNOTATE would 403 a view-only user who is allowed to open the page at
    // all - GET /{id} is VIEW - and leave them a blank column with an error in the console.
    @RequiredPermissions(WorkspaceUserPermission.ANNOTATION_QUEUE_VIEW)
    @Operation(operationId = "searchAnnotationQueueItems", summary = "Search annotation queue items", description = "Returns queue membership metadata — how each item got into the queue — for the given item ids. A lookup rather than a listing: the caller renders the items table from the traces or threads API with its own sort and filters, so it asks for exactly the ids it is displaying. Ids that are not in the queue are omitted.", responses = {
            @ApiResponse(responseCode = "200", description = "Annotation queue items", content = @Content(schema = @Schema(implementation = AnnotationQueueItem.AnnotationQueueItems.class))),
            @ApiResponse(responseCode = "404", description = "Not Found", content = @Content(schema = @Schema(implementation = ErrorMessage.class)))
    })
    @JsonView(AnnotationQueueItem.View.Public.class)
    public Response searchAnnotationQueueItems(
            @PathParam("id") UUID queueId,
            @RequestBody(content = @Content(schema = @Schema(implementation = AnnotationQueueItemIds.class))) @NotNull @Valid AnnotationQueueItemIds request) {

        log.info("Finding items of annotation queue, itemCount '{}', queueId '{}'", request.ids().size(), queueId);

        var items = annotationQueueService.findItemsByIds(queueId, request.ids())
                .transform(Offload::subscribeOnOriginal)
                .contextWrite(ctx -> setRequestContext(ctx, requestContext))
                .block();

        return Response.ok(items).build();
    }

    @POST
    @Path("/{id}/items/delete")
    @Operation(operationId = "removeItemsFromAnnotationQueue", summary = "Remove items from annotation queue", description = "Remove items from annotation queue", responses = {
            @ApiResponse(responseCode = "204", description = "No content"),
            @ApiResponse(responseCode = "404", description = "Not Found", content = @Content(schema = @Schema(implementation = ErrorMessage.class)))
    })
    @RequiredPermissions(WorkspaceUserPermission.ANNOTATION_QUEUE_DELETE)
    public Response removeItemsFromAnnotationQueue(
            @PathParam("id") UUID queueId,
            @RequestBody(content = @Content(schema = @Schema(implementation = AnnotationQueueItemIds.class))) @Valid AnnotationQueueItemIds request) {

        String workspaceId = requestContext.get().getWorkspaceId();

        log.info("Removing '{}' items from annotation queue with id '{}' on workspaceId '{}'",
                request.ids().size(), queueId, workspaceId);

        annotationQueueService.removeItems(queueId, request.ids())
                .transform(Offload::subscribeOnOriginal)
                .contextWrite(ctx -> setRequestContext(ctx, requestContext))
                .block();

        log.info("Removed '{}' items from annotation queue with id '{}' on workspaceId '{}'",
                request.ids().size(), queueId, workspaceId);

        return Response.noContent().build();
    }

    //    annotation queue item locks

    @PUT
    @Path("/{queueId}/items/{itemId}/lock")
    @Operation(operationId = "lockAnnotationQueueItem", summary = "Create or extend annotation queue item lock", description = "Claim an annotation queue item for the current user, or extend an existing lock", responses = {
            @ApiResponse(responseCode = "200", description = "Lock result", content = @Content(schema = @Schema(implementation = LockResponse.class)))
    })
    @RequiredPermissions(WorkspaceUserPermission.ANNOTATION_QUEUE_ANNOTATE)
    public Response lockItem(
            @PathParam("queueId") UUID queueId,
            @PathParam("itemId") UUID itemId) {

        var result = annotationQueueService.tryLockItem(queueId, itemId)
                .transform(Offload::subscribeOnOriginal)
                .contextWrite(ctx -> setRequestContext(ctx, requestContext))
                .block();

        return Response.ok().entity(result).build();
    }

    @GET
    @Path("/{queueId}/locks")
    @Operation(operationId = "getAnnotationQueueLocks", summary = "Get all active locks for an annotation queue", description = "Returns lock status for all actively locked items in the queue", responses = {
            @ApiResponse(responseCode = "200", description = "Queue locks", content = @Content(schema = @Schema(implementation = LocksResponse.class)))
    })
    @RequiredPermissions(WorkspaceUserPermission.ANNOTATION_QUEUE_ANNOTATE)
    public Response getQueueLocks(@PathParam("queueId") UUID queueId) {

        String workspaceId = requestContext.get().getWorkspaceId();

        var locks = lockService.getLocksForQueue(workspaceId, queueId)
                .transform(Offload::subscribeOnOriginal)
                .contextWrite(ctx -> Offload.originalOn(ctx, Offload.virtualThreads()))
                .block();

        return Response.ok()
                .entity(LocksResponse.builder().locks(locks).build())
                .build();
    }
}
