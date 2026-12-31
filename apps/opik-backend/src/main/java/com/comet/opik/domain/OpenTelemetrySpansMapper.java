package com.comet.opik.domain;

import com.comet.opik.api.Source;
import com.comet.opik.api.Trace;
import com.comet.opik.domain.mapping.OpenTelemetryMappingRuleFactory;
import com.comet.opik.utils.WorkspaceUtils;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.google.protobuf.ByteString;
import io.opentelemetry.proto.collector.trace.v1.ExportTraceServiceRequest;
import io.opentelemetry.proto.common.v1.KeyValue;
import io.opentelemetry.proto.trace.v1.Span;
import lombok.experimental.UtilityClass;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;

import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Maps an OTLP export request to what {@link OpenTelemetryService} stores: the parsed spans, their projects, and the
 * Opik spans and traces built from them. No I/O: the service resolves projects, maps trace ids and writes.
 */
@Slf4j
@UtilityClass
class OpenTelemetrySpansMapper {

    /** OTLP allows an export with no spans. */
    static boolean carriesSpans(ExportTraceServiceRequest traceRequest) {
        return traceRequest.getResourceSpansList().stream()
                .flatMap(resourceSpans -> resourceSpans.getScopeSpansList().stream())
                .anyMatch(scopeSpans -> scopeSpans.getSpansCount() > 0);
    }

    /**
     * Parses every span of the request once, with its environment, Opik ids and project. Resource attributes are
     * sent once but copied onto every span of their resource, so their copies are bounded by
     * {@code maxResourceMetadataBytes}, the limit of a whole JSON document; past it, the spans are stored without
     * them.
     */
    static ParsedOtelSpans parse(ExportTraceServiceRequest traceRequest, long maxResourceMetadataBytes) {
        var integrationName = traceRequest.getResourceSpansList().stream()
                .flatMap(resourceSpans -> resourceSpans.getScopeSpansList().stream())
                .map(scopeSpans -> scopeSpans.getScope().getName())
                .distinct()
                .filter(OpenTelemetryMappingRuleFactory::isValidInstrumentation)
                .findFirst()
                .orElse(null);

        List<ParsedOtelSpan> parsedSpans = new ArrayList<>();
        Set<String> skippedProjectNames = new LinkedHashSet<>();
        long skippedSpans = 0;
        long skippedEnvironmentSpans = 0;
        long resourceMetadataBytes = 0;
        long skippedResourceMetadataSpans = 0;
        for (var resourceSpans : traceRequest.getResourceSpansList()) {
            var resourceAttributes = resourceSpans.getResource().getAttributesList();
            var resourceProjectName = OpenTelemetryMapper.extractOpikProjectName(resourceAttributes);
            for (var scopeSpans : resourceSpans.getScopeSpansList()) {
                var metadataAttributes = OpenTelemetryMapper.toMetadataAttributes(resourceAttributes,
                        scopeSpans.getScope());
                long copiesBytes = (long) metadataAttributes.stream().mapToInt(KeyValue::getSerializedSize).sum()
                        * scopeSpans.getSpansCount();
                if (maxResourceMetadataBytes > 0 && resourceMetadataBytes + copiesBytes > maxResourceMetadataBytes) {
                    skippedResourceMetadataSpans += scopeSpans.getSpansCount();
                    // The scope is kept: it is a few bytes per span, and it decides how agentgateway spans map.
                    metadataAttributes = OpenTelemetryMapper.toMetadataAttributes(List.of(), scopeSpans.getScope());
                } else {
                    resourceMetadataBytes += copiesBytes;
                }
                for (var receivedSpan : scopeSpans.getSpansList()) {
                    var otelSpan = OpenTelemetryMapper.withLeadingAttributes(receivedSpan, metadataAttributes);
                    var environments = OpenTelemetryMapper.extractEnvironments(otelSpan.getAttributesList(),
                            resourceAttributes);
                    if (!environments.isEmpty() && !OpenTelemetryMapper.isValidEnvironment(environments.getFirst())) {
                        skippedEnvironmentSpans++;
                    }
                    var span = environments.stream()
                            .filter(OpenTelemetryMapper::isValidEnvironment)
                            .findFirst()
                            .map(environment -> OpenTelemetryMapper.withEnvironment(otelSpan, environment))
                            .orElse(otelSpan);
                    var spanProjectName = OpenTelemetryMapper.extractOpikProjectName(span.getAttributesList());
                    var tooLong = Stream.of(spanProjectName, resourceProjectName)
                            .flatMap(Optional::stream)
                            .filter(name -> !OpenTelemetryMapper.isValidProjectName(name))
                            .toList();
                    if (!tooLong.isEmpty()) {
                        skippedSpans++;
                        skippedProjectNames.addAll(tooLong);
                    }
                    var projectName = spanProjectName.filter(OpenTelemetryMapper::isValidProjectName)
                            .or(() -> resourceProjectName.filter(OpenTelemetryMapper::isValidProjectName))
                            .orElse(null);
                    parsedSpans.add(ParsedOtelSpan.builder()
                            .span(span)
                            .opikIds(OpenTelemetryMapper.extractOpikIdAttributes(span))
                            .projectName(projectName)
                            .explicitMetadataKeys(
                                    OpenTelemetryMapper.explicitMetadataKeys(receivedSpan.getAttributesList()))
                            .build());
                }
            }
        }
        return ParsedOtelSpans.builder()
                .spans(parsedSpans)
                .integrationName(integrationName)
                .skippedSpans(skippedSpans)
                .skippedProjectNames(skippedProjectNames)
                .skippedEnvironmentSpans(skippedEnvironmentSpans)
                .skippedResourceMetadataSpans(skippedResourceMetadataSpans)
                .build();
    }

    /** The OTel traces with a span that names a project other than the header project. */
    static Set<ByteString> otelTraceIdsNamingAnotherProject(List<ParsedOtelSpan> parsedSpans, String headerProject) {
        Set<ByteString> otelTraceIds = new HashSet<>();
        for (var span : parsedSpans) {
            if (span.projectName() != null
                    && !WorkspaceUtils.getProjectName(span.projectName()).equals(headerProject)) {
                otelTraceIds.add(span.span().getTraceId());
            }
        }
        return otelTraceIds;
    }

    /** The OTel traces Redis missed, by the Opik trace their spans name with {@code opik.trace_id}. */
    static Map<UUID, Set<ByteString>> otelTraceIdsByOpikTrace(List<ParsedOtelSpan> parsedSpans,
            Set<ByteString> otelTraceIds, Set<ByteString> inProject) {
        Map<UUID, Set<ByteString>> otelTraceIdsByOpikTrace = new HashMap<>();
        for (var span : parsedSpans) {
            var otelTraceId = span.span().getTraceId();
            var opikTraceId = span.opikIds().traceId();
            if (opikTraceId != null && otelTraceIds.contains(otelTraceId) && !inProject.contains(otelTraceId)) {
                otelTraceIdsByOpikTrace.computeIfAbsent(opikTraceId, _ -> new HashSet<>()).add(otelTraceId);
            }
        }
        return otelTraceIdsByOpikTrace;
    }

    /**
     * The request's spans by project name. The spans of an OTel trace that already lives in the header project go
     * there, over their own {@code opik.project_name} and their resource's, because a span stored in another project
     * than its trace shows under no trace. The other spans take their own project, else their nearest ancestor's in
     * the request, else the header's.
     */
    static Map<String, List<ParsedOtelSpan>> spansByProjectName(List<ParsedOtelSpan> parsedSpans,
            Set<ByteString> otelTracesInHeaderProject, String fallbackProjectName, String workspaceId) {
        var headerProject = WorkspaceUtils.getProjectName(fallbackProjectName);
        long movedSpans = 0;
        List<ParsedOtelSpan> resolvedSpans = new ArrayList<>(parsedSpans.size());
        for (var span : parsedSpans) {
            if (!otelTracesInHeaderProject.contains(span.span().getTraceId())) {
                resolvedSpans.add(span);
                continue;
            }
            if (span.projectName() != null
                    && !WorkspaceUtils.getProjectName(span.projectName()).equals(headerProject)) {
                movedSpans++;
            }
            resolvedSpans.add(span.toBuilder().projectName(headerProject).build());
        }
        if (movedSpans > 0) {
            log.info(
                    "Stored spans in the header project their trace already lives in, instead of their own, spans '{}', workspaceId '{}'",
                    movedSpans, workspaceId);
        }
        var projectNames = OpenTelemetrySpanLinker.projectNames(resolvedSpans);
        Map<String, List<ParsedOtelSpan>> spansByProjectName = new HashMap<>();
        for (int i = 0; i < resolvedSpans.size(); i++) {
            var projectName = Objects.requireNonNullElse(projectNames[i], fallbackProjectName);
            spansByProjectName.computeIfAbsent(WorkspaceUtils.getProjectName(projectName),
                    name -> new ArrayList<>()).add(resolvedSpans.get(i));
        }
        return spansByProjectName;
    }

    /**
     * Every name {@link #spansByProjectName} can put a span under: the header project's and each span's own.
     */
    static Set<String> projectNameCandidates(List<ParsedOtelSpan> parsedSpans, String fallbackProjectName) {
        Set<String> names = new HashSet<>();
        names.add(WorkspaceUtils.getProjectName(fallbackProjectName));
        for (var span : parsedSpans) {
            if (span.projectName() != null) {
                names.add(WorkspaceUtils.getProjectName(span.projectName()));
            }
        }
        return names;
    }

    /** Converts the OTel spans into Opik spans of the project, under their mapped Opik trace id. */
    static List<com.comet.opik.api.Span> toOpikSpans(List<ParsedOtelSpan> otelSpans, Map<String, UUID> traceIdMapper,
            String projectName, String integrationName) {
        return otelSpans.stream()
                .map(otelSpan -> OpenTelemetryMapper
                        .toOpikSpan(otelSpan.span(), otelSpan.opikIds(),
                                traceIdMapper.get(base64OtelId(otelSpan.span().getTraceId())), integrationName,
                                otelSpan.explicitMetadataKeys())
                        .toBuilder()
                        .projectName(projectName)
                        .build())
                .toList();
    }

    /**
     * Some integrations (e.g. PydanticAI/Logfire, Strands Agents) put cumulative usage tokens on parent/agent spans
     * that already represent the sum of the LLM call spans under them. Including both in sumMap() aggregation would
     * double-count tokens, so such a span's usage is cleared: any span with a direct child that carries usage, and
     * any span that isn't a model call with a deeper descendant that does. A model call keeps its own usage when a
     * tool below it calls a model again.
     *
     * @param storedSpans the spans of the same traces that earlier requests stored
     */
    static List<com.comet.opik.api.Span> withoutDoubleCountedUsage(List<com.comet.opik.api.Span> spans,
            List<SpanUsageNode> storedSpans) {
        // The request's spans come last, so they replace their stored version
        var nodes = Stream.concat(storedSpans.stream(), spans.stream().map(OpenTelemetrySpansMapper::toUsageNode))
                .toList();
        Map<UUID, UUID> parentIds = HashMap.newHashMap(nodes.size());
        Set<UUID> parentIdsOfUsage = new HashSet<>();
        for (var node : nodes) {
            parentIds.put(node.id(), node.parentSpanId());
            if (node.hasUsage() && node.parentSpanId() != null) {
                parentIdsOfUsage.add(node.parentSpanId());
            }
        }
        if (parentIdsOfUsage.isEmpty()) {
            return spans;
        }
        // Each span is walked once, which also ends the walk of a parent cycle
        Set<UUID> ancestorIdsOfUsage = new HashSet<>();
        for (var parentId : parentIdsOfUsage) {
            for (var id = parentId; id != null && ancestorIdsOfUsage.add(id);) {
                id = parentIds.get(id);
            }
        }
        return spans.stream()
                .map(span -> hasUsage(span) && (parentIdsOfUsage.contains(span.id())
                        || (span.type() != SpanType.llm && ancestorIdsOfUsage.contains(span.id())))
                                ? span.toBuilder().usage(null).build()
                                : span)
                .toList();
    }

    /**
     * The traces where a span that isn't a model call carries usage. Exporters send a span once it ends, so the model
     * calls such a span may sum up can be stored already, by an earlier request.
     */
    static Set<UUID> traceIdsWithPossibleUsageTotals(List<com.comet.opik.api.Span> spans) {
        return spans.stream()
                .filter(span -> hasUsage(span) && span.type() != SpanType.llm)
                .map(com.comet.opik.api.Span::traceId)
                .collect(Collectors.toSet());
    }

    private static SpanUsageNode toUsageNode(com.comet.opik.api.Span span) {
        return SpanUsageNode.builder()
                .id(span.id())
                .parentSpanId(span.parentSpanId())
                .hasUsage(hasUsage(span))
                .build();
    }

    /** Zero counts are no usage: some instrumentations report them when the provider returns none. */
    private static boolean hasUsage(com.comet.opik.api.Span span) {
        return span.usage() != null && span.usage().values().stream().anyMatch(tokens -> tokens > 0);
    }

    /**
     * Use spans without parentId as Trace roots. Skip opik.trace_id overrides (they attach to existing traces).
     * Multiple roots can share one traceId (e.g. when parent_span_id==trace_id is nulled in the mapper), so dedup by
     * traceId to create only one trace per id. First root in encounter order wins.
     */
    static List<com.comet.opik.api.Span> rootSpansByTraceId(List<com.comet.opik.api.Span> spans,
            Set<UUID> overriddenTraceIds) {
        var seenTraceIds = new HashSet<UUID>();
        return spans.stream()
                .filter(span -> span.parentSpanId() == null)
                .filter(span -> !overriddenTraceIds.contains(span.traceId()))
                .filter(span -> seenTraceIds.add(span.traceId()))
                .toList();
    }

    static Trace toTrace(com.comet.opik.api.Span rootSpan) {
        var traceBuilder = Trace.builder()
                .id(rootSpan.traceId())
                .name(rootSpan.name())
                .projectName(rootSpan.projectName())
                .startTime(rootSpan.startTime())
                .endTime(rootSpan.endTime())
                .duration(rootSpan.duration())
                .input(rootSpan.input())
                .output(rootSpan.output())
                .metadata(traceMetadata(rootSpan.metadata()))
                .tags(rootSpan.tags())
                .errorInfo(rootSpan.errorInfo())
                .environment(rootSpan.environment())
                .source(Source.SDK);

        var threadId = threadIdOf(rootSpan);
        if (threadId != null) {
            traceBuilder.threadId(threadId);
        }
        return traceBuilder.build();
    }

    /** The thread id the mapper stored in a span's metadata, or null when it has none or a blank one. */
    static String threadIdOf(com.comet.opik.api.Span span) {
        if (span.metadata() != null && span.metadata().has("thread_id")) {
            String threadId = span.metadata().get("thread_id").asText();
            if (StringUtils.isNotBlank(threadId)) {
                return threadId;
            }
        }
        return null;
    }

    /** The root span's OTel span id identifies that span, not the trace. */
    private static JsonNode traceMetadata(JsonNode rootSpanMetadata) {
        if (rootSpanMetadata == null || !rootSpanMetadata.has(OpenTelemetryMapper.OTEL_SPAN_ID_METADATA_KEY)) {
            return rootSpanMetadata;
        }
        // A copy: the root span is stored with its metadata whole
        var metadata = (ObjectNode) rootSpanMetadata.deepCopy();
        metadata.remove(OpenTelemetryMapper.OTEL_SPAN_ID_METADATA_KEY);
        return metadata.isEmpty() ? null : metadata;
    }

    /** The earliest span start per OTel trace, which the Opik trace id derives from. */
    static Map<ByteString, Long> minStartTimeByOtelTrace(List<ParsedOtelSpan> otelSpans) {
        return otelSpans.stream()
                .map(ParsedOtelSpan::span)
                .collect(Collectors.toMap(Span::getTraceId, Span::getStartTimeUnixNano, Math::min));
    }

    static String base64OtelId(ByteString idBytes) {
        return Base64.getEncoder().encodeToString(idBytes.toByteArray());
    }

}
