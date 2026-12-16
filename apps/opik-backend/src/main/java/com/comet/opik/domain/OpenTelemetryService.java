package com.comet.opik.domain;

import com.comet.opik.api.Project;
import com.comet.opik.api.Source;
import com.comet.opik.api.SpanBatch;
import com.comet.opik.api.Trace;
import com.comet.opik.api.TraceBatch;
import com.comet.opik.api.error.EntityAlreadyExistsException;
import com.comet.opik.domain.mapping.OpenTelemetryMappingRuleFactory;
import com.comet.opik.domain.mapping.otel.GeneralMappingRules;
import com.comet.opik.infrastructure.JacksonConfig;
import com.comet.opik.infrastructure.OpenTelemetryConfig;
import com.comet.opik.infrastructure.auth.RequestContext;
import com.comet.opik.utils.Offload;
import com.comet.opik.utils.RetryUtils;
import com.comet.opik.utils.WorkspaceUtils;
import com.google.inject.ImplementedBy;
import com.google.protobuf.ByteString;
import io.opentelemetry.api.GlobalOpenTelemetry;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.metrics.LongCounter;
import io.opentelemetry.api.metrics.Meter;
import io.opentelemetry.proto.collector.trace.v1.ExportTraceServiceRequest;
import io.opentelemetry.proto.common.v1.KeyValue;
import io.opentelemetry.proto.trace.v1.Span;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.redisson.api.BatchOptions;
import org.redisson.api.RedissonReactiveClient;
import org.redisson.client.RedisException;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import ru.vyarus.dropwizard.guice.module.yaml.bind.Config;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

@ImplementedBy(OpenTelemetryServiceImpl.class)
public interface OpenTelemetryService {

    Mono<Long> parseAndStoreSpans(@NonNull ExportTraceServiceRequest traceRequest,
            @NonNull String fallbackProjectName);
}

@Singleton
@RequiredArgsConstructor
@Slf4j
class OpenTelemetryServiceImpl implements OpenTelemetryService {

    private static final int MAX_LOGGED_PROJECT_NAMES = 10;
    private static final int MAX_LOGGED_SKIPPED_PROJECT_NAME_LENGTH = 300;
    private static final String OTEL_METRICS_SCOPE = "opik.otel";
    private static final Meter METER = GlobalOpenTelemetry.get().getMeter(OTEL_METRICS_SCOPE);
    private static final AttributeKey<String> OPERATION_KEY = AttributeKey.stringKey("operation");
    private static final LongCounter TRACE_ID_MAPPING_REDIS_ERRORS = METER
            .counterBuilder(OTEL_METRICS_SCOPE + ".trace_id_mapping.redis_errors")
            .setDescription("Redis errors while mapping OTel trace ids to Opik trace ids (tagged by operation)")
            .build();

    private final @NonNull TraceService traceService;
    private final @NonNull SpanService spanService;
    private final @NonNull ProjectService projectService;
    private final @NonNull RedissonReactiveClient redisson;
    private final @NonNull OpenTelemetryConfig config;
    private final @NonNull JacksonConfig jacksonConfig;

    @Inject
    public OpenTelemetryServiceImpl(@NonNull @Config("openTelemetry") OpenTelemetryConfig config,
            @NonNull @Config JacksonConfig jacksonConfig,
            @NonNull TraceService traceService,
            @NonNull SpanService spanService,
            @NonNull ProjectService projectService,
            @NonNull RedissonReactiveClient redisson) {
        this.config = config;
        this.jacksonConfig = jacksonConfig;
        this.traceService = traceService;
        this.spanService = spanService;
        this.projectService = projectService;
        this.redisson = redisson;
    }

    @Override
    public Mono<Long> parseAndStoreSpans(@NonNull ExportTraceServiceRequest traceRequest,
            @NonNull String fallbackProjectName) {

        // OTLP allows an export with no spans. Return before any project is created.
        var carriesSpans = traceRequest.getResourceSpansList().stream()
                .flatMap(resourceSpans -> resourceSpans.getScopeSpansList().stream())
                .anyMatch(scopeSpans -> scopeSpans.getSpansCount() > 0);
        if (!carriesSpans) {
            log.info("Received an OpenTelemetry batch with no spans; nothing to store");
            return Mono.just(0L);
        }

        // find out whats the name of the integration library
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
        // Resource attributes are sent once but copied onto every span of their resource, so their copies are
        // bounded by the same limit as a whole JSON document; past it, the spans are stored without them.
        long maxResourceMetadataBytes = jacksonConfig.getMaxDocumentLength();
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
                            .build());
                }
            }
        }
        var skippedSpanCount = skippedSpans;
        var skippedEnvironmentSpanCount = skippedEnvironmentSpans;
        var invalidOpikIdSpanCount = parsedSpans.stream().filter(span -> span.opikIds().invalid()).count();
        var skippedResourceMetadataSpanCount = skippedResourceMetadataSpans;

        return Mono.deferContextual(ctx -> {
            String workspaceId = ctx.get(RequestContext.WORKSPACE_ID);

            if (skippedSpanCount > 0) {
                log.warn("Ignored '{}' on {} in workspaceId '{}' because the value is longer than {} characters: {}",
                        GeneralMappingRules.OPIK_PROJECT_NAME_ATTR, spans(skippedSpanCount), workspaceId,
                        Project.NAME_MAX_LENGTH, describeSkippedProjectNames(skippedProjectNames));
            }
            if (skippedResourceMetadataSpanCount > 0) {
                log.warn(
                        "Stored spans without their resource attributes, the copies exceed the JSON document limit, maxDocumentLength '{}', spans '{}', workspaceId '{}'",
                        maxResourceMetadataBytes, skippedResourceMetadataSpanCount, workspaceId);
            }
            if (skippedEnvironmentSpanCount > 0) {
                log.warn(
                        "Ignored environment attributes longer than the limit, maxLength '{}', spans '{}', workspaceId '{}'",
                        OpenTelemetryMapper.ENVIRONMENT_MAX_LENGTH, skippedEnvironmentSpanCount, workspaceId);
            }
            if (invalidOpikIdSpanCount > 0) {
                log.warn(
                        "Ignored Opik id attributes that are not UUIDv7, attributes '{}, {}, {}', spans '{}', workspaceId '{}'",
                        GeneralMappingRules.OPIK_TRACE_ID_ATTR, GeneralMappingRules.OPIK_SPAN_ID_ATTR,
                        GeneralMappingRules.OPIK_PARENT_SPAN_ID_ATTR, invalidOpikIdSpanCount, workspaceId);
            }

            // One MySQL read for every project name the request can resolve to; only a name it misses goes through
            // getOrCreate, which creates the project.
            var candidateNames = projectNameCandidates(parsedSpans, fallbackProjectName);
            return findKnownProjects(workspaceId, candidateNames)
                    .flatMap(knownProjects -> spansByProject(parsedSpans, fallbackProjectName, knownProjects,
                            workspaceId))
                    .flatMap(spansByProjectId -> storeByProject(spansByProjectId, fallbackProjectName,
                            integrationName, workspaceId));
        });
    }

    private Mono<Map<String, ProjectIdName>> findKnownProjects(String workspaceId, Set<String> candidateNames) {
        return Offload.blocking(() -> ProjectService.groupByName(
                projectService.findIdNamesByNames(workspaceId, List.copyOf(candidateNames)),
                WorkspaceUtils::stripProjectName));
    }

    private Mono<Map<UUID, Map.Entry<ProjectIdName, List<ParsedOtelSpan>>>> spansByProject(
            List<ParsedOtelSpan> parsedSpans, String fallbackProjectName, Map<String, ProjectIdName> knownProjects,
            String workspaceId) {
        return otelTracesInHeaderProject(parsedSpans, fallbackProjectName, knownProjects, workspaceId)
                .flatMap(inHeaderProject -> Offload.cpu(() -> spansByProjectName(parsedSpans, inHeaderProject,
                        fallbackProjectName, workspaceId)))
                .flatMapMany(spansByProjectName -> Flux.fromIterable(spansByProjectName.entrySet()))
                .flatMap(entry -> resolveProject(entry.getKey(), knownProjects)
                        .map(project -> Map.entry(project, entry.getValue())))
                .collect(Collectors.toMap(entry -> entry.getKey().id(), Function.identity(),
                        OpenTelemetryServiceImpl::mergeSpans));
    }

    private Mono<ProjectIdName> resolveProject(String projectName, Map<String, ProjectIdName> knownProjects) {
        var knownProject = knownProjects.get(projectName);
        return knownProject != null
                ? Mono.just(knownProject)
                : projectService.getOrCreate(projectName).map(ProjectIdName::from);
    }

    private Mono<Long> storeByProject(Map<UUID, Map.Entry<ProjectIdName, List<ParsedOtelSpan>>> spansByProjectId,
            String fallbackProjectName, String integrationName, String workspaceId) {
        log.info(
                "Storing OpenTelemetry spans, spans without a project on the span, its resource or an ancestor go to the fallback project, workspaceId '{}', projects '{}', attribute '{}', fallbackProject '{}'",
                workspaceId, describeProjects(spansByProjectId.values()),
                GeneralMappingRules.OPIK_PROJECT_NAME_ATTR, fallbackProjectName);
        return Flux.fromIterable(spansByProjectId.values())
                .flatMap(entry -> storeProjectSpans(entry.getValue(), entry.getKey(), integrationName))
                .reduce(0L, Long::sum);
    }

    /**
     * The OTel traces of the request that already live in the request's header project, the only project looked up:
     * no other project the client did not name for the request is searched.
     * <p>
     * Only a trace with a span that names another project is looked up; the others go to the header project anyway
     * or stay where their own spans put them. The trace id mapping that an earlier request left in Redis answers
     * first. Only on a Redis miss, the database answers whether the header project holds an Opik trace that one of
     * the trace's spans names with {@code opik.trace_id}. A Redis error counts as a miss. Each answer covers a whole
     * OTel trace, so a lookup never splits a trace across projects.
     */
    private Mono<Set<ByteString>> otelTracesInHeaderProject(List<ParsedOtelSpan> parsedSpans,
            String fallbackProjectName, Map<String, ProjectIdName> knownProjects, String workspaceId) {
        var headerProject = WorkspaceUtils.getProjectName(fallbackProjectName);
        Set<ByteString> otelTraceIds = new HashSet<>();
        for (var span : parsedSpans) {
            if (span.projectName() != null
                    && !WorkspaceUtils.getProjectName(span.projectName()).equals(headerProject)) {
                otelTraceIds.add(span.span().getTraceId());
            }
        }
        if (otelTraceIds.isEmpty()) {
            return Mono.just(Set.of());
        }
        var knownHeaderProject = knownProjects.get(headerProject);
        Mono<List<ProjectIdName>> headerProjects = knownHeaderProject != null
                ? Mono.just(List.of(knownHeaderProject))
                : Offload.blocking(() -> projectService.findIdNamesByNames(workspaceId, List.of(headerProject)));
        return headerProjects
                .flatMap(projects -> projects.isEmpty()
                        ? Mono.just(Set.<ByteString>of())
                        : otelTracesInProject(parsedSpans, otelTraceIds, projects.getFirst().id(), workspaceId));
    }

    private Mono<Set<ByteString>> otelTracesInProject(List<ParsedOtelSpan> parsedSpans, Set<ByteString> otelTraceIds,
            UUID projectId, String workspaceId) {
        // The Redis reply resumes on a redisson-netty thread: walk the request's spans on the CPU pool.
        return otelTracesMappedInRedis(otelTraceIds, projectId, workspaceId)
                .flatMap(inProject -> Offload.cpu(() -> otelTraceIdsByOpikTrace(parsedSpans, otelTraceIds, inProject))
                        .flatMap(otelTraceIdsByOpikTrace -> withOtelTracesFoundByOpikTraceId(inProject,
                                otelTraceIdsByOpikTrace, projectId)));
    }

    private Mono<Set<ByteString>> otelTracesMappedInRedis(Set<ByteString> otelTraceIds, UUID projectId,
            String workspaceId) {
        Map<String, ByteString> otelTraceIdByKey = otelTraceIds.stream()
                .collect(Collectors.toMap(otelTraceId -> redisKey(workspaceId, projectId, base64OtelId(otelTraceId)),
                        Function.identity()));
        return redisson.getBuckets().get(otelTraceIdByKey.keySet().toArray(String[]::new))
                .defaultIfEmpty(Map.of())
                .onErrorResume(RedisException.class,
                        error -> onRedisError("header project lookup", "otelTraceId", error).then(Mono.just(Map.of())))
                .map(mapped -> mapped.keySet().stream()
                        .map(otelTraceIdByKey::get)
                        .collect(Collectors.toCollection(HashSet::new)));
    }

    /** The OTel traces Redis missed, by the Opik trace their spans name with {@code opik.trace_id}. */
    private static Map<UUID, Set<ByteString>> otelTraceIdsByOpikTrace(List<ParsedOtelSpan> parsedSpans,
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

    /** Adds the OTel traces whose named Opik trace is stored in the project. */
    private Mono<Set<ByteString>> withOtelTracesFoundByOpikTraceId(Set<ByteString> inProject,
            Map<UUID, Set<ByteString>> otelTraceIdsByOpikTrace, UUID projectId) {
        if (otelTraceIdsByOpikTrace.isEmpty()) {
            return Mono.just(inProject);
        }
        return traceService.findTraceIdsInProject(otelTraceIdsByOpikTrace.keySet(), projectId)
                .map(opikTraceIds -> {
                    opikTraceIds.forEach(opikTraceId -> inProject.addAll(
                            otelTraceIdsByOpikTrace.getOrDefault(opikTraceId, Set.of())));
                    return inProject;
                });
    }

    /**
     * The request's spans by project name. The spans of an OTel trace that already lives in the header project go
     * there, over their own {@code opik.project_name} and their resource's, because a span stored in another project
     * than its trace shows under no trace. The other spans take their own project, else their nearest ancestor's in
     * the request, else the header's.
     */
    private Map<String, List<ParsedOtelSpan>> spansByProjectName(List<ParsedOtelSpan> parsedSpans,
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
    private static Set<String> projectNameCandidates(List<ParsedOtelSpan> parsedSpans, String fallbackProjectName) {
        Set<String> names = new HashSet<>();
        names.add(WorkspaceUtils.getProjectName(fallbackProjectName));
        for (var span : parsedSpans) {
            if (span.projectName() != null) {
                names.add(WorkspaceUtils.getProjectName(span.projectName()));
            }
        }
        return names;
    }

    private static Map.Entry<ProjectIdName, List<ParsedOtelSpan>> mergeSpans(
            Map.Entry<ProjectIdName, List<ParsedOtelSpan>> left, Map.Entry<ProjectIdName, List<ParsedOtelSpan>> right) {
        return Map.entry(left.getKey(), Stream.concat(left.getValue().stream(), right.getValue().stream()).toList());
    }

    private static String describeSkippedProjectNames(Set<String> names) {
        var described = names.stream()
                .limit(MAX_LOGGED_PROJECT_NAMES)
                .map(name -> "'" + StringUtils.abbreviate(name, MAX_LOGGED_SKIPPED_PROJECT_NAME_LENGTH) + "'")
                .collect(Collectors.joining(", "));
        var hidden = names.size() - MAX_LOGGED_PROJECT_NAMES;
        return hidden > 0 ? described + " and " + hidden + " more" : described;
    }

    private static String describeProjects(
            Collection<Map.Entry<ProjectIdName, List<ParsedOtelSpan>>> spansByProject) {
        var described = spansByProject.stream()
                .sorted(Map.Entry.comparingByValue(Comparator.comparingInt(List<ParsedOtelSpan>::size).reversed()))
                .limit(MAX_LOGGED_PROJECT_NAMES)
                .map(entry -> spans(entry.getValue().size()) + " to project '" + entry.getKey().name() + "'")
                .collect(Collectors.joining(", "));
        var hidden = spansByProject.size() - MAX_LOGGED_PROJECT_NAMES;
        return hidden > 0
                ? described + " and " + hidden + " more " + (hidden == 1 ? "project" : "projects")
                : described;
    }

    private static String spans(long count) {
        return count + (count == 1 ? " span" : " spans");
    }

    private Mono<Long> storeProjectSpans(List<ParsedOtelSpan> otelSpans, ProjectIdName project,
            String integrationName) {
        return Mono.deferContextual(ctx -> {
            String workspaceId = ctx.get(RequestContext.WORKSPACE_ID);

            var links = OpenTelemetrySpanLinker.of(otelSpans);

            // otelTraceId -> minimum timestamp seen with that traceId
            var otelTracesAndMinTimestamp = otelSpans.stream()
                    .map(ParsedOtelSpan::span)
                    .collect(Collectors.toMap(Span::getTraceId, Span::getStartTimeUnixNano, Math::min));

            // get or create a mapping of otel trace id -> opik trace id. Every OTel trace keeps one, including one
            // whose spans all join an existing Opik trace: span ids derive from the mapped trace id, so the mapping
            // keeps a parent and a child exported in different requests on the same ids.
            return otelToOpikTraceIdMapper(otelTracesAndMinTimestamp, project.id(), workspaceId)
                    // The mapping resumes on the redisson-netty thread that answered: convert the spans on the CPU pool.
                    .flatMap(traceIds -> Offload.cpu(
                            () -> doStoreSpans(otelSpans, links, traceIds, project, integrationName)))
                    .flatMap(Function.identity());
        });
    }

    private String base64OtelId(ByteString idBytes) {
        return Base64.getEncoder().encodeToString(idBytes.toByteArray());
    }

    private String redisKey(String workspaceId, UUID projectId, String otelId) {
        return "otelTraceId:" + workspaceId + ":" + projectId + ":" + otelId;
    }

    private Mono<Long> doStoreSpans(List<ParsedOtelSpan> otelSpans, OpenTelemetrySpanLinker links,
            Map<String, UUID> traceIdMapper, ProjectIdName project, String integrationName) {
        var opikSpans = withoutDoubleCountedUsage(
                links.link(toOpikSpans(otelSpans, traceIdMapper, project.name(), integrationName)));
        var rootSpans = rootSpansByTraceId(opikSpans, links.overriddenTraceIds());

        Mono<Long> createSpans = Mono.defer(() -> {
            log.info("Parsed OpenTelemetry span batch for project '{}' into {} spans", project.name(),
                    opikSpans.size());
            return spanService.create(SpanBatch.builder().spans(opikSpans).build(), project)
                    .retryWhen(RetryUtils.handleClickHouseErrors(config.getInsertRetries(),
                            config.getInsertBackoff().toJavaDuration(),
                            config.getInsertBackoff().toJavaDuration().multipliedBy(1L << config.getInsertRetries())));
        });

        return rootSpans.isEmpty() ? createSpans : createTracesAndSpans(rootSpans, project, createSpans);
    }

    /** Converts the OTel spans into Opik spans of the project, under their mapped Opik trace id. */
    private List<com.comet.opik.api.Span> toOpikSpans(List<ParsedOtelSpan> otelSpans, Map<String, UUID> traceIdMapper,
            String projectName, String integrationName) {
        return otelSpans.stream()
                .map(otelSpan -> OpenTelemetryMapper
                        .toOpikSpan(otelSpan.span(), otelSpan.opikIds(),
                                traceIdMapper.get(base64OtelId(otelSpan.span().getTraceId())), integrationName)
                        .toBuilder()
                        .projectName(projectName)
                        .build())
                .toList();
    }

    /**
     * Some integrations (e.g. PydanticAI/Logfire) put cumulative usage tokens on parent/agent spans that already
     * represent the sum of all child LLM call spans. Including both the parent and children in sumMap() aggregation
     * would double-count tokens. Clear usage from parent spans whose children also carry usage, so only the leaf LLM
     * spans contribute to the aggregated token counts.
     */
    private static List<com.comet.opik.api.Span> withoutDoubleCountedUsage(List<com.comet.opik.api.Span> spans) {
        var parentIdsWithChildrenHavingUsage = spans.stream()
                .filter(span -> span.parentSpanId() != null
                        && span.usage() != null
                        && !span.usage().isEmpty())
                .map(com.comet.opik.api.Span::parentSpanId)
                .collect(Collectors.toSet());

        return parentIdsWithChildrenHavingUsage.isEmpty()
                ? spans
                : spans.stream()
                        .map(span -> parentIdsWithChildrenHavingUsage.contains(span.id())
                                && span.usage() != null
                                && !span.usage().isEmpty()
                                        ? span.toBuilder().usage(null).build()
                                        : span)
                        .toList();
    }

    /**
     * Use spans without parentId as Trace roots. Skip opik.trace_id overrides (they attach to existing traces).
     * Multiple roots can share one traceId (e.g. when parent_span_id==trace_id is nulled in the mapper), so dedup by
     * traceId to create only one trace per id. First root in encounter order wins.
     */
    private static List<com.comet.opik.api.Span> rootSpansByTraceId(List<com.comet.opik.api.Span> spans,
            Set<UUID> overriddenTraceIds) {
        var seenTraceIds = new HashSet<UUID>();
        return spans.stream()
                .filter(span -> span.parentSpanId() == null)
                .filter(span -> !overriddenTraceIds.contains(span.traceId()))
                .filter(span -> seenTraceIds.add(span.traceId()))
                .toList();
    }

    /**
     * Only a stored trace needs the per-trace create, which merges into it and answers a trace in another project
     * with a conflict. One lookup per request finds them, across the workspace: a Redis miss doesn't rule a stored
     * trace out, since the mapping is per project and the Opik id derives from the OTel one. Every root without a
     * stored trace goes into one batch insert, without the per-trace lock: two concurrent requests that both miss the
     * lookup both insert the trace, and the last write wins, as on the SDK batch endpoint.
     */
    private Mono<Long> createTracesAndSpans(List<com.comet.opik.api.Span> rootSpans, ProjectIdName project,
            Mono<Long> createSpans) {
        Set<UUID> rootTraceIds = rootSpans.stream()
                .map(com.comet.opik.api.Span::traceId)
                .collect(Collectors.toSet());

        return traceService.getProjectIdsByTraceIds(rootTraceIds)
                .flatMap(storedProjectIds -> {
                    var rootsByStored = rootSpans.stream()
                            .collect(Collectors.partitioningBy(span -> storedProjectIds.containsKey(span.traceId())));
                    var newTraces = rootsByStored.get(false).stream().map(OpenTelemetryServiceImpl::toTrace).toList();

                    Mono<Void> createNewTraces = newTraces.isEmpty()
                            ? Mono.empty()
                            : traceService.create(TraceBatch.builder().traces(newTraces).build(), project)
                                    .retryWhen(RetryUtils.handleClickHouseErrors(config.getInsertRetries(),
                                            config.getInsertBackoff().toJavaDuration(),
                                            config.getInsertBackoff().toJavaDuration()
                                                    .multipliedBy(1L << config.getInsertRetries())))
                                    .then();

                    // Exporters batch by time, so another top-level span of a trace that an earlier batch created can
                    // arrive later; the trace exists and the batch's spans still belong to it. Failing would drop the
                    // whole batch: a lone conflict as a 409 the exporter doesn't retry, several as a 500 that every
                    // retry repeats. A trace in another project stays an IdentifierMismatchException.
                    Mono<Void> createOnStoredTraces = Flux.fromIterable(rootsByStored.get(true))
                            .flatMap(rootSpan -> traceService.create(toTrace(rootSpan), project)
                                    .onErrorResume(EntityAlreadyExistsException.class, _ -> {
                                        log.info(
                                                "Trace already exists, storing its spans, projectName '{}', traceId '{}'",
                                                project.name(), rootSpan.traceId());
                                        return Mono.empty();
                                    }))
                            .then();

                    // A stored trace in another project fails the request before any write. New traces can't
                    // conflict, so their batch and the spans are written concurrently: a span row does not need its
                    // trace row, and each batch retries its own transient failures.
                    return createOnStoredTraces.then(Mono.zip(createNewTraces.thenReturn(Boolean.TRUE), createSpans,
                            (__, spans) -> spans));
                });
    }

    private static Trace toTrace(com.comet.opik.api.Span rootSpan) {
        var traceBuilder = Trace.builder()
                .id(rootSpan.traceId())
                .name(rootSpan.name())
                .projectName(rootSpan.projectName())
                .startTime(rootSpan.startTime())
                .endTime(rootSpan.endTime())
                .duration(rootSpan.duration())
                .input(rootSpan.input())
                .output(rootSpan.output())
                .metadata(rootSpan.metadata())
                .tags(rootSpan.tags())
                .errorInfo(rootSpan.errorInfo())
                .environment(rootSpan.environment())
                .source(Source.SDK);

        if (rootSpan.metadata() != null && rootSpan.metadata().has("thread_id")) {
            String threadId = rootSpan.metadata().get("thread_id").asText();
            if (StringUtils.isNotBlank(threadId)) {
                traceBuilder.threadId(threadId);
            }
        }
        return traceBuilder.build();
    }

    private Mono<Map<String, UUID>> otelToOpikTraceIdMapper(Map<ByteString, Long> otelTraceIds, UUID projectId,
            String workspaceId) {
        // checks Redis for the otel traceIds in the batch; have we seen them before?
        // maps (base64 otel id -> UUIDv7 opik id). One pipelined Redis batch looks up every trace of the request
        // and a second stores the ids of those it missed, instead of one or two round trips per trace.
        if (otelTraceIds.isEmpty()) {
            return Mono.just(Map.of());
        }
        var ttl = config.getTtl().toJavaDuration();
        List<String> otelTraceIdsBase64 = new ArrayList<>(otelTraceIds.size());
        List<String> redisKeys = new ArrayList<>(otelTraceIds.size());
        // for an unknown otel trace id, create an opik trace id with this span timestamp as we sorted otel
        // spans by time on previous step, it will be the closest time possible for the actual trace start
        List<String> freshOpikTraceIds = new ArrayList<>(otelTraceIds.size());
        otelTraceIds.forEach((otelTraceId, otelTimestampNanos) -> {
            var otelTraceIdBase64 = base64OtelId(otelTraceId);
            otelTraceIdsBase64.add(otelTraceIdBase64);
            redisKeys.add(redisKey(workspaceId, projectId, otelTraceIdBase64));
            freshOpikTraceIds.add(OpenTelemetryMapper.convertOtelIdToUUIDv7(otelTraceId.toByteArray(),
                    Duration.ofNanos(otelTimestampNanos).toMillis()).toString());
        });

        var lookup = redisson.createBatch(BatchOptions.defaults());
        redisKeys.forEach(redisKey -> lookup.getBucket(redisKey).getAndExpire(ttl));

        // A Redis error must not fail the batch: exporters retry a few times and then drop the spans. Fall back
        // to fresh ids, at the cost of possibly splitting a trace spread across batches. A failed lookup skips
        // the store, so a mapping that may still exist is never overwritten.
        return lookup.execute()
                .<Optional<List<?>>>map(result -> Optional.of(result.getResponses()))
                .onErrorResume(RedisException.class,
                        error -> onRedisError("lookup", redisKeys.size(), error).thenReturn(Optional.empty()))
                .flatMap(cached -> {
                    Map<String, UUID> opikTraceIds = HashMap.newHashMap(redisKeys.size());
                    var store = redisson.createBatch(BatchOptions.defaults());
                    int misses = 0;
                    for (int i = 0; i < redisKeys.size(); i++) {
                        var cachedOpikTraceId = cached.isPresent() ? (String) cached.get().get(i) : null;
                        var opikTraceId = cachedOpikTraceId != null ? cachedOpikTraceId : freshOpikTraceIds.get(i);
                        if (cached.isPresent() && cachedOpikTraceId == null) {
                            log.debug(
                                    "Creating the OTel to Opik trace id mapping in Redis, otelTraceIdRedisKey '{}', opikTraceId '{}'",
                                    redisKeys.get(i), opikTraceId);
                            store.getBucket(redisKeys.get(i)).set(opikTraceId, ttl);
                            misses++;
                        }
                        opikTraceIds.put(otelTraceIdsBase64.get(i), UUID.fromString(opikTraceId));
                    }
                    if (misses == 0) {
                        return Mono.just(opikTraceIds);
                    }
                    int storedKeys = misses;
                    return store.execute()
                            .then()
                            .onErrorResume(RedisException.class, error -> onRedisError("store", storedKeys, error))
                            .thenReturn(opikTraceIds);
                });
    }

    private Mono<Void> onRedisError(String operation, String redisKey, RedisException error) {
        return onRedisError(operation, "redisKey", redisKey, error);
    }

    private Mono<Void> onRedisError(String operation, int keys, RedisException error) {
        return onRedisError(operation, "keys", keys, error);
    }

    private Mono<Void> onRedisError(String operation, String targetName, Object target, RedisException error) {
        log.warn("Redis operation failed, continuing without the mapping, operation '{}', {} '{}'",
                operation, targetName, target, error);
        TRACE_ID_MAPPING_REDIS_ERRORS.add(1, Attributes.of(OPERATION_KEY, operation));
        return Mono.empty();
    }
}
