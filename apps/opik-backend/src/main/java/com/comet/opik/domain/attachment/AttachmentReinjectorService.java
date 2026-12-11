package com.comet.opik.domain.attachment;

import com.comet.opik.api.Span;
import com.comet.opik.api.Trace;
import com.comet.opik.api.attachment.AttachmentInfo;
import com.comet.opik.api.attachment.EntityType;
import com.comet.opik.infrastructure.JacksonConfig;
import com.comet.opik.infrastructure.auth.RequestContext;
import com.comet.opik.utils.Offload;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.opentelemetry.instrumentation.annotations.WithSpan;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.collections4.CollectionUtils;
import reactor.core.publisher.Mono;
import reactor.util.function.Tuple2;
import reactor.util.function.Tuples;
import ru.vyarus.dropwizard.guice.module.yaml.bind.Config;

import java.io.IOException;
import java.io.InputStream;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Service responsible for reinjecting attachment data back into trace/span payloads
 * when truncate=false is requested by the client.
 *
 * This service reverses the work done by AttachmentStripperService by:
 * 1. Finding attachment references like [{context}-attachment-{num}-{timestamp}.{ext}] in JSON payloads
 * 2. Fetching the actual attachment data from S3/MinIO
 * 3. Re-encoding as base64 and injecting back into the payload
 *
 * Example attachment reference: [input-attachment-1-1704067200000.png]
 */
@Slf4j
@Singleton
@RequiredArgsConstructor(onConstructor_ = @Inject)
public class AttachmentReinjectorService {

    private final @NonNull ObjectMapper objectMapper;
    private final @NonNull AttachmentService attachmentService;
    private final @NonNull @Config JacksonConfig jacksonConfig;

    /**
     * Reinjects attachments into a trace object.
     * Only processes if truncate=false.
     */
    @WithSpan
    public Mono<Trace> reinjectAttachments(@NonNull Trace trace, boolean reinjectAttachments) {
        if (!reinjectAttachments) {
            return Mono.just(trace);
        }

        // Quick check: scan for attachment references before querying DB; the scan grows with the payload
        return Offload.cpu(() -> AttachmentUtils.hasAttachmentReferences(objectMapper, trace.input(), trace.output(),
                trace.metadata()))
                .flatMap(hasRefs -> hasRefs ? reinject(trace) : Mono.just(trace));
    }

    private Mono<Trace> reinject(Trace trace) {
        return Mono.deferContextual(ctx -> {
            String workspaceId = ctx.get(RequestContext.WORKSPACE_ID);
            UUID entityId = trace.id();
            UUID projectId = trace.projectId();
            EntityType entityType = EntityType.TRACE;

            // Get attachment info using AttachmentService
            return attachmentService
                    .getAttachmentInfoByEntity(entityId, entityType, projectId)
                    .flatMap(attachments -> {
                        if (CollectionUtils.isEmpty(attachments)) {
                            return Mono.just(trace);
                        }

                        // Reinject attachments into input, output, and metadata in parallel
                        Mono<JsonNode> inputMono = reinjectIntoJson(trace.input(), attachments, workspaceId);
                        Mono<JsonNode> outputMono = reinjectIntoJson(trace.output(), attachments, workspaceId);
                        Mono<JsonNode> metadataMono = reinjectIntoJson(trace.metadata(), attachments, workspaceId);

                        return Mono.zip(inputMono, outputMono, metadataMono)
                                .map(tuple -> trace.toBuilder()
                                        .input(tuple.getT1())
                                        .output(tuple.getT2())
                                        .metadata(tuple.getT3())
                                        .build());
                    });
        });
    }

    /**
     * Reinjects attachments into a span object.
     * Only processes if truncate=false.
     */
    @WithSpan
    public Mono<Span> reinjectAttachments(@NonNull Span span, boolean reinjectAttachments) {
        if (!reinjectAttachments) {
            return Mono.just(span);
        }

        // Quick check: scan for attachment references before querying DB; the scan grows with the payload
        return Offload.cpu(() -> AttachmentUtils.hasAttachmentReferences(objectMapper, span.input(), span.output(),
                span.metadata()))
                .flatMap(hasRefs -> hasRefs ? reinject(span) : Mono.just(span));
    }

    private Mono<Span> reinject(Span span) {
        return Mono.deferContextual(ctx -> {
            String workspaceId = ctx.get(RequestContext.WORKSPACE_ID);
            UUID entityId = span.id();
            UUID projectId = span.projectId();
            EntityType entityType = EntityType.SPAN;

            // Get attachment info using AttachmentService
            return attachmentService
                    .getAttachmentInfoByEntity(entityId, entityType, projectId)
                    .flatMap(attachments -> {
                        if (CollectionUtils.isEmpty(attachments)) {
                            return Mono.just(span);
                        }

                        // Reinject attachments into input, output, and metadata in parallel
                        Mono<JsonNode> inputMono = reinjectIntoJson(span.input(), attachments, workspaceId);
                        Mono<JsonNode> outputMono = reinjectIntoJson(span.output(), attachments, workspaceId);
                        Mono<JsonNode> metadataMono = reinjectIntoJson(span.metadata(), attachments, workspaceId);

                        return Mono.zip(inputMono, outputMono, metadataMono)
                                .map(tuple -> span.toBuilder()
                                        .input(tuple.getT1())
                                        .output(tuple.getT2())
                                        .metadata(tuple.getT3())
                                        .build());
                    });
        });
    }

    /**
     * Async version: Find and replace attachment references in a JSON string.
     * Converts JsonNode to string, finds all [filename.ext] references, downloads
     * attachments asynchronously, and replaces references with base64 data.
     * Much simpler than recursive approach - just string find-and-replace!
     */
    private Mono<JsonNode> reinjectIntoJson(JsonNode node, List<AttachmentInfo> attachments,
            String workspaceId) {
        if (node == null || node.isNull()) {
            // Return a NullNode instead of null to avoid NPE in Mono.just()
            return Mono.just(objectMapper.getNodeFactory().nullNode());
        }

        return Offload.cpu(() -> {
            String jsonString = node.toString();
            return Tuples.of(jsonString, AttachmentUtils.extractAttachmentReferences(jsonString));
        })
                .flatMap(found -> found.getT2().isEmpty()
                        ? Mono.just(node)
                        : replaceReferences(node, found.getT1(), found.getT2(), attachments, workspaceId));
    }

    private Mono<JsonNode> replaceReferences(JsonNode node, String jsonString, List<String> references,
            List<AttachmentInfo> attachments, String workspaceId) {
        // Download all attachments asynchronously in parallel
        List<Mono<Tuple2<String, String>>> downloadMonos = references.stream()
                .distinct()
                .map(filename -> {
                    // Find matching attachment
                    AttachmentInfo attachInfo = attachments.stream()
                            .filter(att -> att.fileName().equals(filename))
                            .findFirst()
                            .orElse(null);

                    if (attachInfo == null) {
                        // Return reference as-is if attachment not found
                        log.warn("[Attachment not found] filename {} not found in attachments", filename);
                        String wrappedRef = AttachmentUtils.wrapReference(filename);
                        return Mono.just(Tuples.of(wrappedRef, wrappedRef));
                    }

                    if (!fitsInline(attachInfo.fileSize())) {
                        log.warn("Attachment is larger than an inline attachment can be, keeping its reference: '{}'",
                                filename);
                        String wrappedRef = AttachmentUtils.wrapReference(filename);
                        return Mono.just(Tuples.of(wrappedRef, wrappedRef));
                    }

                    // Async download and conversion to base64
                    return Offload.blocking(() -> downloadAttachmentBytes(attachInfo, workspaceId))
                            .flatMap(data -> Offload.cpu(() -> Tuples.of(AttachmentUtils.wrapReference(filename),
                                    Base64.getEncoder().encodeToString(data))))
                            .onErrorResume(e -> {
                                log.error("Failed to download attachment: {}", filename, e);
                                // Return reference as-is if download fails
                                String wrappedRef = AttachmentUtils.wrapReference(filename);
                                return Mono.just(Tuples.of(wrappedRef, wrappedRef));
                            });
                })
                .collect(Collectors.toList());

        // Wait for all downloads to complete, then replace references off the download threads
        return Mono.zip(downloadMonos, results -> results).flatMap(results -> Offload.cpu(() -> {
            String modifiedJson = jsonString;

            for (Object result : results) {
                @SuppressWarnings("unchecked")
                Tuple2<String, String> tuple = (Tuple2<String, String>) result;
                String reference = tuple.getT1();
                String base64 = tuple.getT2();

                // Replace all occurrences of this reference with base64
                // The reference is already wrapped in brackets, just replace it with the base64 data
                modifiedJson = modifiedJson.replace(reference, base64);
            }

            try {
                // Parse the modified JSON string back to JsonNode
                return objectMapper.readTree(modifiedJson);
            } catch (Exception e) {
                log.error("Failed to parse modified JSON, returning original", e);
                return node;
            }
        }));
    }

    // Only what ingestion accepts inline goes back inline: a base64 string of at most maxStringLength characters
    private boolean fitsInline(long fileSize) {
        return fileSize >= 0 && fileSize <= jacksonConfig.getMaxStringLength() / 4L * 3L;
    }

    // Reads no more than the recorded size, which fitsInline checked: a client-reported size can be wrong
    private byte[] downloadAttachmentBytes(AttachmentInfo attachInfo, String workspaceId) throws IOException {
        try (InputStream inputStream = attachmentService.downloadAttachmentInternal(attachInfo, workspaceId)) {
            byte[] data = inputStream.readNBytes(Math.toIntExact(attachInfo.fileSize()));
            if (inputStream.read() != -1) {
                throw new IOException("Attachment is larger than its recorded size");
            }
            return data;
        }
    }
}