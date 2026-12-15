package com.comet.opik.domain.attachment;

import com.comet.opik.api.Span;
import com.comet.opik.api.Trace;
import com.comet.opik.api.attachment.AttachmentInfo;
import com.comet.opik.api.attachment.EntityType;
import com.comet.opik.infrastructure.AttachmentsConfig;
import com.comet.opik.infrastructure.auth.RequestContext;
import com.comet.opik.utils.Offload;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.opentelemetry.instrumentation.annotations.WithSpan;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.io.IOUtils;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.util.concurrent.Queues;
import ru.vyarus.dropwizard.guice.module.yaml.bind.Config;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Service responsible for reinjecting attachment data back into trace/span payloads
 * when strip_attachments=false is requested by the client.
 *
 * This service reverses the work done by AttachmentStripperService by:
 * 1. Finding attachment references like [{context}-attachment-{num}-{timestamp}.{ext}] in JSON payloads
 * 2. Fetching the actual attachment data from S3/MinIO
 * 3. Re-encoding as base64 and injecting back into the payload
 *
 * Example attachment reference: [input-attachment-1-1704067200000.png]
 *
 * One call runs at most {@code attachmentsConfig.reinjectConcurrency} downloads at a time, across every span or
 * trace it handles: downloads hold the boundedElastic threads and S3 connections every request shares.
 */
@Slf4j
@Singleton
@RequiredArgsConstructor(onConstructor_ = @Inject)
public class AttachmentReinjectorService {

    private static final Payload<Trace> TRACES = new Payload<>(EntityType.TRACE, Trace::id, Trace::projectId,
            trace -> Arrays.asList(trace.input(), trace.output(), trace.metadata()),
            (trace, fields) -> trace.toBuilder()
                    .input(fields.get(0))
                    .output(fields.get(1))
                    .metadata(fields.get(2))
                    .build());

    private static final Payload<Span> SPANS = new Payload<>(EntityType.SPAN, Span::id, Span::projectId,
            span -> Arrays.asList(span.input(), span.output(), span.metadata()),
            (span, fields) -> span.toBuilder()
                    .input(fields.get(0))
                    .output(fields.get(1))
                    .metadata(fields.get(2))
                    .build());

    private final @NonNull ObjectMapper objectMapper;
    private final @NonNull AttachmentService attachmentService;
    private final @NonNull @Config("attachmentsConfig") AttachmentsConfig attachmentsConfig;

    /**
     * How one entity type exposes and rebuilds the input, output and metadata payloads.
     */
    private record Payload<T>(
            EntityType entityType,
            Function<T, UUID> id,
            Function<T, UUID> projectId,
            Function<T, List<JsonNode>> fields,
            BiFunction<T, List<JsonNode>, T> withFields) {
    }

    private record Scanned<T>(T entity, List<String> jsonFields, Set<String> references) {
    }

    /**
     * An entity with the serialized fields to rewrite and its referenced attachments by file name; no fields when it
     * stays as it is.
     */
    private record Found<T>(T entity, List<String> jsonFields, Map<String, AttachmentInfo> attachments) {

        static <T> Found<T> unchanged(T entity) {
            return new Found<>(entity, null, Map.of());
        }
    }

    @WithSpan
    public Mono<Trace> reinjectAttachments(@NonNull Trace trace, boolean reinjectAttachments) {
        return reinjectAttachments ? reinjectTraces(Flux.just(trace)).single() : Mono.just(trace);
    }

    @WithSpan
    public Mono<Span> reinjectAttachments(@NonNull Span span, boolean reinjectAttachments) {
        return reinjectAttachments ? reinjectSpans(Flux.just(span)).single() : Mono.just(span);
    }

    /**
     * Reinjects attachments into every trace, in order, within one download limit for the whole call.
     */
    @WithSpan
    public Flux<Trace> reinjectTraces(@NonNull Flux<Trace> traces) {
        return reinject(traces, TRACES);
    }

    /**
     * Reinjects attachments into every span, in order, within one download limit for the whole call.
     */
    @WithSpan
    public Flux<Span> reinjectSpans(@NonNull Flux<Span> spans) {
        return reinject(spans, SPANS);
    }

    private <T> Flux<T> reinject(Flux<T> entities, Payload<T> payload) {
        // Batches run one after another, so the download limit holds for the whole call and a stream is never
        // collected whole; the batch size matches concatMap's prefetch
        return entities.buffer(Queues.SMALL_BUFFER_SIZE)
                .concatMap(batch -> reinjectBatch(batch, payload))
                .flatMapIterable(Function.identity());
    }

    private <T> Mono<List<T>> reinjectBatch(List<T> batch, Payload<T> payload) {
        return Mono.deferContextual(ctx -> {
            String workspaceId = ctx.get(RequestContext.WORKSPACE_ID);
            return Flux.fromIterable(batch)
                    .flatMapSequential(entity -> scan(entity, payload))
                    .collectList()
                    .flatMap(scanned -> findAttachments(scanned, payload))
                    .flatMap(found -> download(found, workspaceId)
                            .flatMap(contents -> Flux.fromIterable(found)
                                    .flatMapSequential(entityFound -> replace(entityFound, contents, payload))
                                    .collectList()));
        });
    }

    private <T> Mono<Scanned<T>> scan(T entity, Payload<T> payload) {
        List<JsonNode> fields = payload.fields().apply(entity);
        // The scan grows with the payload
        return Offload.cpu(() -> {
            List<String> jsonFields = fields.stream()
                    .map(node -> node == null || node.isNull() ? null : node.toString())
                    .toList();
            Set<String> references = new LinkedHashSet<>();
            jsonFields.stream()
                    .filter(Objects::nonNull)
                    .forEach(json -> references.addAll(AttachmentUtils.extractAttachmentReferences(json)));
            return new Scanned<>(entity, jsonFields, references);
        });
    }

    /**
     * Looks up the stored attachments of every entity in the batch that references one, in one query scoped to the
     * workspace of the call. Only attachments stored under the entity's own project count.
     */
    private <T> Mono<List<Found<T>>> findAttachments(List<Scanned<T>> scanned, Payload<T> payload) {
        Set<UUID> entityIds = scanned.stream()
                .filter(entityScan -> !entityScan.references().isEmpty())
                .map(entityScan -> payload.id().apply(entityScan.entity()))
                .collect(Collectors.toSet());
        if (entityIds.isEmpty()) {
            return Mono.just(scanned.stream().map(entityScan -> Found.unchanged(entityScan.entity())).toList());
        }
        return attachmentService.getAttachmentInfoByEntityIds(payload.entityType(), entityIds)
                .map(stored -> {
                    Map<UUID, List<AttachmentInfo>> storedByEntity = stored.stream()
                            .collect(Collectors.groupingBy(AttachmentInfo::entityId));
                    return scanned.stream()
                            .map(entityScan -> found(entityScan, storedByEntity, payload))
                            .toList();
                });
    }

    private static <T> Found<T> found(Scanned<T> entityScan, Map<UUID, List<AttachmentInfo>> storedByEntity,
            Payload<T> payload) {
        T entity = entityScan.entity();
        UUID projectId = payload.projectId().apply(entity);
        List<AttachmentInfo> stored = storedByEntity.getOrDefault(payload.id().apply(entity), List.of()).stream()
                .filter(attachment -> projectId.equals(attachment.containerId()))
                .toList();
        if (entityScan.references().isEmpty() || stored.isEmpty()) {
            return Found.unchanged(entity);
        }
        Map<String, AttachmentInfo> matched = match(entityScan.references(), stored);
        return matched.isEmpty()
                ? Found.unchanged(entity)
                : new Found<>(entity, entityScan.jsonFields(), matched);
    }

    private static Map<String, AttachmentInfo> match(Set<String> references, List<AttachmentInfo> stored) {
        Map<String, AttachmentInfo> matched = new LinkedHashMap<>();
        for (String fileName : references) {
            stored.stream()
                    .filter(attachment -> attachment.fileName().equals(fileName))
                    .findFirst()
                    .ifPresentOrElse(attachment -> matched.put(fileName, attachment),
                            () -> log.warn("Attachment not found, keeping its reference: '{}'", fileName));
        }
        return matched;
    }

    private <T> Mono<Map<AttachmentInfo, String>> download(List<Found<T>> found, String workspaceId) {
        return Flux.fromIterable(found)
                .flatMapIterable(entityFound -> entityFound.attachments().values())
                .distinct()
                .flatMap(attachment -> Offload.blocking(() -> downloadAttachmentBytes(attachment, workspaceId))
                        .flatMap(data -> Offload.cpu(() -> Map.entry(attachment,
                                Base64.getEncoder().encodeToString(data))))
                        .onErrorResume(exception -> {
                            log.error("Failed to download attachment, keeping its reference: '{}'",
                                    attachment.fileName(), exception);
                            return Mono.empty();
                        }), attachmentsConfig.getReinjectConcurrency())
                .collectMap(Map.Entry::getKey, Map.Entry::getValue);
    }

    private <T> Mono<T> replace(Found<T> found, Map<AttachmentInfo, String> contents, Payload<T> payload) {
        if (found.jsonFields() == null) {
            return Mono.just(found.entity());
        }
        List<JsonNode> fields = payload.fields().apply(found.entity());
        // Rewriting and parsing grow with the payload
        return Offload.cpu(() -> {
            List<JsonNode> replaced = new ArrayList<>(fields.size());
            for (int i = 0; i < fields.size(); i++) {
                replaced.add(replaceReferences(fields.get(i), found.jsonFields().get(i), found.attachments(),
                        contents));
            }
            return payload.withFields().apply(found.entity(), replaced);
        });
    }

    private JsonNode replaceReferences(JsonNode node, String json, Map<String, AttachmentInfo> attachments,
            Map<AttachmentInfo, String> contents) {
        if (json == null) {
            return objectMapper.getNodeFactory().nullNode();
        }
        String modified = json;
        boolean changed = false;
        for (var attachment : attachments.entrySet()) {
            String reference = AttachmentUtils.wrapReference(attachment.getKey());
            String base64 = contents.get(attachment.getValue());
            if (base64 != null && modified.contains(reference)) {
                modified = modified.replace(reference, base64);
                changed = true;
            }
        }
        if (!changed) {
            return node;
        }
        try {
            return objectMapper.readTree(modified);
        } catch (JsonProcessingException exception) {
            log.error("Failed to parse the reinjected JSON, returning the original", exception);
            return node;
        }
    }

    private byte[] downloadAttachmentBytes(AttachmentInfo attachment, String workspaceId) throws IOException {
        try (InputStream inputStream = attachmentService.downloadAttachmentInternal(attachment, workspaceId)) {
            return IOUtils.toByteArray(inputStream);
        }
    }
}
