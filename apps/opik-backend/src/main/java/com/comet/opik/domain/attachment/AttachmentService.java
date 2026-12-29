package com.comet.opik.domain.attachment;

import com.comet.opik.api.attachment.Attachment;
import com.comet.opik.api.attachment.AttachmentInfo;
import com.comet.opik.api.attachment.AttachmentInfoHolder;
import com.comet.opik.api.attachment.AttachmentSearchCriteria;
import com.comet.opik.api.attachment.CompleteMultipartUploadRequest;
import com.comet.opik.api.attachment.DeleteAttachmentsRequest;
import com.comet.opik.api.attachment.EntityType;
import com.comet.opik.api.attachment.StartMultipartUploadRequest;
import com.comet.opik.api.attachment.StartMultipartUploadResponse;
import com.comet.opik.domain.IdGenerator;
import com.comet.opik.domain.ProjectService;
import com.comet.opik.infrastructure.OpikConfiguration;
import com.comet.opik.infrastructure.auth.RequestContext;
import com.comet.opik.utils.Offload;
import com.comet.opik.utils.WorkspaceUtils;
import com.fasterxml.jackson.databind.JsonNode;
import com.google.inject.ImplementedBy;
import com.google.inject.Singleton;
import io.opentelemetry.instrumentation.annotations.WithSpan;
import jakarta.inject.Inject;
import jakarta.inject.Provider;
import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.ClientErrorException;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.UriBuilder;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.collections4.CollectionUtils;
import org.apache.commons.lang3.StringUtils;
import org.apache.tika.Tika;
import reactor.core.publisher.Mono;
import software.amazon.awssdk.services.s3.model.CreateMultipartUploadResponse;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import static com.comet.opik.domain.attachment.AttachmentUtils.KEY_TEMPLATE;
import static com.comet.opik.utils.AsyncUtils.setRequestContext;

@ImplementedBy(AttachmentServiceImpl.class)
public interface AttachmentService {
    StartMultipartUploadResponse startMultiPartUpload(StartMultipartUploadRequest request, String workspaceId,
            String userName);

    void completeMultiPartUpload(CompleteMultipartUploadRequest request, String workspaceId, String userName);

    void uploadAttachment(AttachmentInfo attachmentInfo, byte[] data, String workspaceId, String userName);

    /**
     * Internal method for backend async uploads - works in both transfer modes.
     * Bypasses the restriction that requires clients to use presigned URLs in direct transfer mode.
     */
    void uploadAttachmentInternal(AttachmentInfo attachmentInfo, byte[] data, String workspaceId, String userName);

    InputStream downloadAttachment(AttachmentInfo attachmentInfo, String workspaceId);

    /**
     * Internal read for backend features - works in both transfer modes. Never reachable from an endpoint in direct
     * transfer mode, where clients download through presigned URLs. The caller owns the scoping: {@code attachmentInfo}
     * must come from the stored attachments of an entity in {@code workspaceId}.
     */
    InputStream downloadAttachmentInternal(AttachmentInfo attachmentInfo, String workspaceId);

    Mono<Attachment.AttachmentPage> list(int page, int size, AttachmentSearchCriteria criteria, String baseUrlEncoded);

    Mono<Long> delete(DeleteAttachmentsRequest request);

    Mono<Long> deleteByEntityIds(EntityType entityType, Set<UUID> entityIds, UUID containerId);

    /**
     * Get existing attachments for a specific entity as AttachmentInfo objects.
     * This is a convenience method for services that need to work with AttachmentInfo.
     */
    Mono<List<AttachmentInfo>> getAttachmentInfoByEntity(UUID entityId, EntityType entityType, UUID containerId);

    /**
     * Returns true if any of the given entity IDs has at least one attachment.
     * Uses a single batch DB call instead of per-entity queries.
     */
    Mono<Boolean> hasAnyAttachmentByEntityIds(EntityType entityType, Set<UUID> entityIds);

    /**
     * Lists attachments for a set of entity IDs in a single batch DB call. Each returned
     * {@link AttachmentInfo} carries its owning {@code entityId} so callers can group by entity.
     */
    Mono<List<AttachmentInfo>> getAttachmentInfoByEntityIds(EntityType entityType, Set<UUID> entityIds);

    /**
     * Presigned (S3) download URL for a single attachment, reachable by an external
     * caller (e.g. an LLM provider fetching media during online evaluation). Uses the
     * same object-key layout as upload/download so it resolves the stored object.
     */
    String presignDownloadUrl(AttachmentInfo attachmentInfo, String workspaceId);

    String presignDownloadUrl(AttachmentInfo attachmentInfo, String workspaceId, Duration expiresIn);

    /**
     * Delete specific attachments by their filenames for a given entity.
     * This method handles errors gracefully and continues processing other deletions.
     */
    Mono<Void> deleteSpecificAttachments(List<AttachmentInfo> attachments, UUID entityId, EntityType entityType,
            UUID containerId);

    /**
     * Delete the auto-stripped attachments an update makes obsolete: the update replaces the field they were stripped
     * from, and none of the new values references them. A null input, output or metadata means the update keeps it.
     */
    Mono<Void> deleteReplacedAttachments(List<AttachmentInfo> existingAttachments, JsonNode input, JsonNode output,
            JsonNode metadata, UUID entityId, EntityType entityType, UUID containerId);

    /**
     * Delete only auto-stripped attachments (those matching the pattern {context}-attachment-{num}-{timestamp}.{ext})
     * for the given entity IDs. User-uploaded attachments are preserved.
     */
    Mono<Long> deleteAutoStrippedAttachments(EntityType entityType, Set<UUID> entityIds);
}

@Slf4j
@Singleton
@RequiredArgsConstructor(onConstructor_ = @Inject)
class AttachmentServiceImpl implements AttachmentService {

    private final @NonNull FileService fileService;
    private final @NonNull PreSignerService preSignerService;
    private final @NonNull AttachmentDAO attachmentDAO;
    private final @NonNull ProjectService projectService;
    private final @NonNull OpikConfiguration config;
    private final @NonNull Provider<RequestContext> requestContext;
    private final @NonNull IdGenerator idGenerator;
    private static final Tika tika = new Tika();
    private static final int MAX_ATTACHMENTS_PER_ENTITY = 1_000;

    @Override
    public StartMultipartUploadResponse startMultiPartUpload(@NonNull StartMultipartUploadRequest startUploadRequest,
            @NonNull String workspaceId, @NonNull String userName) {
        idGenerator.validateIdNotInFuture(startUploadRequest.entityId(), startUploadRequest.entityType().getValue());
        if (config.getS3Config().isProxyTransfer()) {
            return prepareProxyUploadResponse(startUploadRequest);
        }

        startUploadRequest = startUploadRequest.toBuilder()
                .containerId(getProjectIdByName(startUploadRequest.projectName(), workspaceId, userName))
                .build();
        String key = prepareKey(startUploadRequest, workspaceId);

        CreateMultipartUploadResponse createResponse = fileService.createMultipartUpload(key,
                getMimeType(startUploadRequest));
        List<String> presignedUrls = preSignerService.generatePresignedUrls(key, startUploadRequest.numOfFileParts(),
                createResponse.uploadId());

        return StartMultipartUploadResponse.builder()
                .preSignUrls(presignedUrls)
                .uploadId(createResponse.uploadId())
                .build();
    }

    @Override
    public void completeMultiPartUpload(@NonNull CompleteMultipartUploadRequest completeUploadRequest,
            @NonNull String workspaceId,
            @NonNull String userName) {
        idGenerator.validateIdNotInFuture(completeUploadRequest.entityId(),
                completeUploadRequest.entityType().getValue());
        // In proxy transfer mode complete is not needed, the file is uploaded through the BE
        if (config.getS3Config().isProxyTransfer()) {
            log.info("Skipping completeMultiPartUpload for proxy transfer mode");
            return;
        }

        completeUploadRequest = completeUploadRequest.toBuilder()
                .containerId(getProjectIdByName(completeUploadRequest.projectName(), workspaceId, userName))
                .build();
        String key = prepareKey(completeUploadRequest, workspaceId);
        fileService.completeMultipartUpload(key,
                completeUploadRequest.uploadId(), completeUploadRequest.uploadedFileParts());

        attachmentDAO
                .addAttachment(completeUploadRequest, getMimeType(completeUploadRequest),
                        completeUploadRequest.fileSize())
                .contextWrite(ctx -> setRequestContext(ctx, userName, workspaceId))
                .block();
    }

    @Override
    public void uploadAttachment(@NonNull AttachmentInfo attachmentInfo, byte[] data, @NonNull String workspaceId,
            @NonNull String userName) {
        if (!config.getS3Config().isProxyTransfer()) {
            log.warn("uploadAttachment is not available in direct transfer mode");
            throw new ClientErrorException(
                    "Attachment upload through the backend is not available in direct transfer mode, please use multi-part upload with presigned urls",
                    Response.Status.FORBIDDEN);
        }

        // Delegate to internal method for actual upload logic
        uploadAttachmentInternal(attachmentInfo, data, workspaceId, userName);
    }

    /**
     * Internal method for backend async uploads - works in both transfer modes
     * Does not enforce the presigned URL restriction that applies to frontend uploads
     */
    @Override
    public void uploadAttachmentInternal(@NonNull AttachmentInfo attachmentInfo, byte[] data,
            @NonNull String workspaceId, @NonNull String userName) {
        idGenerator.validateIdNotInFuture(attachmentInfo.entityId(), attachmentInfo.entityType().getValue());

        attachmentInfo = attachmentInfo.toBuilder()
                .containerId(getProjectIdByName(attachmentInfo.projectName(), workspaceId, userName))
                .build();
        String key = prepareKey(attachmentInfo, workspaceId);

        fileService.upload(key, data, getMimeType(attachmentInfo));

        attachmentDAO.addAttachment(attachmentInfo, getMimeType(attachmentInfo), data.length)
                .contextWrite(ctx -> setRequestContext(ctx, userName, workspaceId))
                .block();
    }

    @Override
    public InputStream downloadAttachment(@NonNull AttachmentInfo attachmentInfo, @NonNull String workspaceId) {
        if (!config.getS3Config().isProxyTransfer()) {
            log.warn("downloadAttachment is not available in direct transfer mode");
            throw new ClientErrorException(
                    "Attachment download through the backend is not available in direct transfer mode, please use presigned url",
                    Response.Status.FORBIDDEN);
        }
        return downloadAttachmentInternal(attachmentInfo, workspaceId);
    }

    @Override
    public InputStream downloadAttachmentInternal(@NonNull AttachmentInfo attachmentInfo,
            @NonNull String workspaceId) {
        return fileService.download(prepareKey(attachmentInfo, workspaceId));
    }

    @Override
    public Mono<Attachment.AttachmentPage> list(int page, int size, @NonNull AttachmentSearchCriteria criteria,
            @NonNull String baseUrlEncoded) {
        String baseUrl = decodeBaseUrl(baseUrlEncoded);

        return attachmentDAO.list(page, size, criteria)
                .flatMap(attachmentPage -> Mono.deferContextual(ctx -> {
                    String workspaceName = ctx.get(RequestContext.WORKSPACE_NAME);
                    String workspaceId = ctx.get(RequestContext.WORKSPACE_ID);

                    // Presigning can refresh the S3 credentials synchronously
                    return Offload.blocking(() -> attachmentPage.toBuilder()
                            .content(enhanceWithDownloadUrl(attachmentPage.content(), criteria, baseUrl, workspaceName,
                                    workspaceId))
                            .build());
                }));
    }

    @Override
    public Mono<Long> delete(@NonNull DeleteAttachmentsRequest request) {
        return Mono.deferContextual(ctx -> {
            String workspaceId = ctx.get(RequestContext.WORKSPACE_ID);
            Set<String> keys = request.fileNames().stream()
                    .map(fileName -> prepareKey(AttachmentInfo.builder()
                            .fileName(fileName)
                            .containerId(request.containerId())
                            .entityType(request.entityType())
                            .entityId(request.entityId())
                            .build(), workspaceId))
                    .collect(Collectors.toSet());

            return Offload.blocking(() -> fileService.deleteObjects(keys));
        }).then(Mono.defer(() -> attachmentDAO.delete(request)));
    }

    @Override
    public Mono<Long> deleteByEntityIds(@NonNull EntityType entityType, Set<UUID> entityIds, UUID containerId) {
        if (CollectionUtils.isEmpty(entityIds)) {
            return Mono.just(0L);
        }

        return attachmentDAO.getAttachmentsByEntityIds(entityType, entityIds, containerId)
                .flatMap(attachments -> Mono.deferContextual(ctx -> {
                    String workspaceId = ctx.get(RequestContext.WORKSPACE_ID);
                    Set<String> keys = attachments.stream()
                            .map(attachment -> prepareKey(attachment, workspaceId))
                            .collect(Collectors.toSet());

                    return Offload.blocking(() -> fileService.deleteObjects(keys));
                }))
                .then(attachmentDAO.deleteByEntityIds(entityType, entityIds, containerId));
    }

    private List<Attachment> enhanceWithDownloadUrl(List<Attachment> attachments, AttachmentSearchCriteria criteria,
            String baseUrl, String workspaceName, String workspaceId) {
        return attachments.stream()
                .map(attachment -> {
                    AttachmentInfo attachmentInfo = AttachmentInfo.builder()
                            .fileName(attachment.fileName())
                            .containerId(criteria.containerId())
                            .entityType(criteria.entityType())
                            .entityId(criteria.entityId())
                            .mimeType(attachment.mimeType())
                            .build();

                    String downloadUrl = config.getS3Config().isProxyTransfer()
                            ? prepareProxyDownloadUrl(attachmentInfo, baseUrl, workspaceName)
                            : prepareDownloadPresignUrl(attachmentInfo, workspaceId);

                    return attachment.toBuilder()
                            .link(downloadUrl)
                            .build();
                })
                .toList();
    }

    private String prepareKey(AttachmentInfoHolder infoHolder, String workspaceId) {
        return KEY_TEMPLATE.replace("{workspaceId}", workspaceId)
                .replace("{projectId}", infoHolder.containerId().toString())
                .replace("{entity_type}", infoHolder.entityType().getValue())
                .replace("{entity_id}", infoHolder.entityId().toString())
                .replace("{file_name}", infoHolder.fileName());
    }

    private UUID getProjectIdByName(String inputProjectName, String workspaceId, String userName) {
        String projectName = WorkspaceUtils.getProjectName(inputProjectName);

        var project = projectService.getOrCreate(projectName)
                .contextWrite(ctx -> setRequestContext(ctx, userName, workspaceId))
                .block();

        return project.id();
    }

    private String getMimeType(AttachmentInfoHolder infoHolder) {
        return Optional.ofNullable(infoHolder.mimeType())
                .filter(StringUtils::isNotBlank)
                .orElseGet(() -> tika.detect(infoHolder.fileName()));
    }

    private StartMultipartUploadResponse prepareProxyUploadResponse(StartMultipartUploadRequest uploadRequest) {

        String baseUrl = decodeBaseUrl(uploadRequest.path());

        UriBuilder uriBuilder = UriBuilder.fromUri(baseUrl)
                .path("v1/private/attachment/upload")
                .queryParam("file_name", uploadRequest.fileName())
                .queryParam("mime_type", getMimeType(uploadRequest))
                .queryParam("entity_type", uploadRequest.entityType().getValue())
                .queryParam("entity_id", uploadRequest.entityId());

        if (uploadRequest.projectName() != null) {
            uriBuilder.queryParam("project_name", uploadRequest.projectName());
        }

        return StartMultipartUploadResponse.builder()
                .preSignUrls(List.of(uriBuilder.build().toASCIIString()))
                .uploadId("BEMinIO")
                .build();
    }

    private String prepareDownloadPresignUrl(AttachmentInfo attachmentInfo, String workspaceId) {
        String key = prepareKey(attachmentInfo, workspaceId);
        return preSignerService.presignDownloadUrl(key);
    }

    @Override
    public String presignDownloadUrl(@NonNull AttachmentInfo attachmentInfo, @NonNull String workspaceId) {
        return prepareDownloadPresignUrl(attachmentInfo, workspaceId);
    }

    @Override
    public String presignDownloadUrl(@NonNull AttachmentInfo attachmentInfo, @NonNull String workspaceId,
            @NonNull Duration expiresIn) {
        String key = prepareKey(attachmentInfo, workspaceId);
        return preSignerService.presignDownloadUrl(key, expiresIn);
    }

    private String prepareProxyDownloadUrl(AttachmentInfo attachmentInfo, String baseUrl, String workspaceName) {
        var uri = UriBuilder.fromUri(baseUrl)
                .path("v1/private/attachment/download")
                .queryParam("workspace_name", workspaceName)
                .queryParam("container_id", attachmentInfo.containerId())
                .queryParam("file_name", attachmentInfo.fileName())
                .queryParam("mime_type", attachmentInfo.mimeType())
                .queryParam("entity_type", attachmentInfo.entityType().getValue())
                .queryParam("entity_id", attachmentInfo.entityId())
                .build();

        return uri.toASCIIString();
    }

    private String decodeBaseUrl(String baseUrlEncoded) {
        try {
            return new String(Base64.getUrlDecoder().decode(baseUrlEncoded), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            log.error("Failed to decode base URL: {}", baseUrlEncoded, e);
            throw new BadRequestException("Invalid base URL format");
        }
    }

    /**
     * Get existing attachments for a specific entity as AttachmentInfo objects.
     * This is a convenience method for services that need to work with AttachmentInfo.
     */
    public Mono<List<AttachmentInfo>> getAttachmentInfoByEntity(UUID entityId, EntityType entityType,
            UUID containerId) {
        AttachmentSearchCriteria criteria = AttachmentSearchCriteria.builder()
                .entityId(entityId)
                .entityType(entityType)
                .containerId(containerId)
                .build();

        // Query the DAO directly rather than list(): callers only need metadata
        // (fileName / mimeType), and list()'s download-URL enhancement reads
        // RequestContext.WORKSPACE_NAME from the reactive context — which is not
        // always present (e.g. the online-scoring thread path). The URL it builds is
        // discarded here anyway, so skipping it removes a latent context dependency.
        return attachmentDAO.list(1, MAX_ATTACHMENTS_PER_ENTITY, criteria)
                .map(attachmentPage -> attachmentPage.content().stream()
                        .map(attachment -> AttachmentInfo.builder()
                                .fileName(attachment.fileName())
                                .entityType(entityType)
                                .entityId(entityId)
                                .containerId(containerId)
                                .mimeType(attachment.mimeType())
                                .fileSize(attachment.fileSize())
                                .build())
                        .toList());
    }

    /**
     * Delete specific attachments by their filenames for a given entity.
     * Makes a single delete call with all filenames.
     */
    public Mono<Void> deleteSpecificAttachments(List<AttachmentInfo> attachments, UUID entityId,
            EntityType entityType, UUID containerId) {
        if (attachments.isEmpty()) {
            return Mono.empty();
        }

        Set<String> fileNames = attachments.stream()
                .map(AttachmentInfo::fileName)
                .collect(Collectors.toSet());

        DeleteAttachmentsRequest deleteRequest = DeleteAttachmentsRequest.builder()
                .entityId(entityId)
                .entityType(entityType)
                .containerId(containerId)
                .fileNames(fileNames)
                .build();

        return delete(deleteRequest)
                .onErrorResume(error -> {
                    log.warn("Failed to delete old attachments for entity '{}' of type '{}', filenames: {}, error: {}",
                            entityId, entityType, fileNames, error.getMessage());
                    return Mono.empty(); // Continue processing
                })
                .then();
    }

    @Override
    public Mono<Void> deleteReplacedAttachments(@NonNull List<AttachmentInfo> existingAttachments, JsonNode input,
            JsonNode output, JsonNode metadata, @NonNull UUID entityId, @NonNull EntityType entityType,
            @NonNull UUID containerId) {
        var candidates = AttachmentUtils.filterReplacedFieldAttachments(existingAttachments, input, output, metadata);
        if (candidates.isEmpty()) {
            return Mono.empty();
        }

        // Finding the references parses the new values, so it runs off the request thread
        return Offload.cpu(() -> AttachmentUtils.filterUnreferencedAttachments(candidates, input, output, metadata))
                .flatMap(replacedAttachments -> deleteSpecificAttachments(replacedAttachments, entityId, entityType,
                        containerId));
    }

    @Override
    public Mono<Boolean> hasAnyAttachmentByEntityIds(@NonNull EntityType entityType, @NonNull Set<UUID> entityIds) {
        if (entityIds.isEmpty()) {
            return Mono.just(false);
        }
        return attachmentDAO.getAttachmentsByEntityIds(entityType, entityIds, null)
                .map(list -> !list.isEmpty());
    }

    @Override
    @WithSpan
    public Mono<List<AttachmentInfo>> getAttachmentInfoByEntityIds(@NonNull EntityType entityType,
            Set<UUID> entityIds) {
        if (CollectionUtils.isEmpty(entityIds)) {
            return Mono.just(List.of());
        }
        return attachmentDAO.getAttachmentsByEntityIds(entityType, entityIds, null);
    }

    @Override
    @WithSpan
    public Mono<Long> deleteAutoStrippedAttachments(@NonNull EntityType entityType, @NonNull Set<UUID> entityIds) {
        if (entityIds.isEmpty()) {
            return Mono.just(0L);
        }

        return attachmentDAO.getAttachmentsByEntityIds(entityType, entityIds, null)
                .flatMap(attachments -> Mono.deferContextual(ctx -> {
                    // Filter to only auto-stripped attachments
                    List<AttachmentInfo> autoStrippedAttachments = AttachmentUtils
                            .filterAutoStrippedAttachments(attachments);

                    if (autoStrippedAttachments.isEmpty()) {
                        log.info("No auto-stripped attachments found for entityType '{}', entityIds count '{}'",
                                entityType, entityIds.size());
                        return Mono.just(0L);
                    }

                    log.info(
                            "Deleting '{}' auto-stripped attachments (out of '{}' total) for entityType '{}', entityIds count '{}'",
                            autoStrippedAttachments.size(), attachments.size(), entityType, entityIds.size());

                    Set<String> fileNames = autoStrippedAttachments.stream()
                            .map(AttachmentInfo::fileName)
                            .collect(Collectors.toSet());
                    String workspaceId = ctx.get(RequestContext.WORKSPACE_ID);
                    Set<String> keys = autoStrippedAttachments.stream()
                            .map(attachment -> prepareKey(attachment, workspaceId))
                            .collect(Collectors.toSet());

                    return Offload.blocking(() -> fileService.deleteObjects(keys))
                            .onErrorResume(error -> {
                                log.warn("Failed to delete files from storage: {}", error.getMessage());
                                return Mono.empty(); // Continue with DB deletion even if file deletion fails
                            })
                            .then(attachmentDAO.deleteByFileNames(entityType, entityIds, fileNames));
                }));
    }

}
