package com.comet.opik.domain;

import com.comet.opik.api.FeedbackScore;
import com.comet.opik.api.FeedbackScoreItem.FeedbackScoreBatchItem;
import com.comet.opik.api.Project;
import com.comet.opik.api.Source;
import com.comet.opik.api.SpanBatch;
import com.comet.opik.api.Trace;
import com.comet.opik.api.error.EntityAlreadyExistsException;
import com.comet.opik.domain.mapping.OpenTelemetryEventsMapper;
import com.comet.opik.domain.mapping.OpenTelemetryMappingRuleFactory;
import com.comet.opik.domain.mapping.otel.GeneralMappingRules;
import com.comet.opik.infrastructure.JacksonConfig;
import com.comet.opik.infrastructure.OpenTelemetryConfig;
import com.comet.opik.infrastructure.auth.RequestContext;
import com.comet.opik.utils.Offload;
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
import org.redisson.api.RedissonReactiveClient;
import org.redisson.client.RedisException;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;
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
    private final @NonNull FeedbackScoreService feedbackScoreService;
    private final @NonNull RedissonReactiveClient redisson;
    private final @NonNull OpenTelemetryConfig config;
    private final @NonNull JacksonConfig jacksonConfig;

    @Inject
    public OpenTelemetryServiceImpl(@NonNull @Config("openTelemetry") OpenTelemetryConfig config,
            @NonNull @Config JacksonConfig jacksonConfig,
            @NonNull TraceService traceService,
            @NonNull SpanService spanService,
            @NonNull ProjectService projectService,
            @NonNull FeedbackScoreService feedbackScoreService,
            @NonNull RedissonReactiveClient redisson) {
        this.config = config;
        this.jacksonConfig = jacksonConfig;
        this.traceService = traceService;
        this.spanService = spanService;
        this.projectService = projectService;
        this.feedbackScoreService = feedbackScoreService;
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

            return otelTracesInHeaderProject(parsedSpans, fallbackProjectName, workspaceId)
                    .flatMap(inHeaderProject -> Offload.cpu(() -> spansByProjectName(parsedSpans, inHeaderProject,
                            fallbackProjectName, workspaceId)))
                    .flatMapMany(spansByProjectName -> Flux.fromIterable(spansByProjectName.entrySet()))
                    .flatMap(entry -> projectService.getOrCreate(entry.getKey())
                            .map(project -> Map.entry(project, entry.getValue())))
                    .collect(Collectors.toMap(entry -> entry.getKey().id(), Function.identity(),
                            OpenTelemetryServiceImpl::mergeSpans))
                    .flatMapMany(spansByProjectId -> {
                        log.info(
                                "Storing OpenTelemetry spans, spans without a project on the span, its resource or an ancestor go to the fallback project, workspaceId '{}', projects '{}', attribute '{}', fallbackProject '{}'",
                                workspaceId, describeProjects(spansByProjectId.values()),
                                GeneralMappingRules.OPIK_PROJECT_NAME_ATTR, fallbackProjectName);
                        return Flux.fromIterable(spansByProjectId.values());
                    })
                    .flatMap(entry -> storeProjectSpans(entry.getValue(), entry.getKey(), integrationName))
                    .reduce(0L, Long::sum);
        }).subscribeOn(Schedulers.boundedElastic());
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
            String fallbackProjectName, String workspaceId) {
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
        return Offload.blocking(() -> projectService.findByNames(workspaceId, List.of(headerProject)))
                .flatMap(projects -> projects.isEmpty()
                        ? Mono.just(Set.<ByteString>of())
                        : otelTracesInProject(parsedSpans, otelTraceIds, projects.getFirst().id(), workspaceId));
    }

    private Mono<Set<ByteString>> otelTracesInProject(List<ParsedOtelSpan> parsedSpans, Set<ByteString> otelTraceIds,
            UUID projectId, String workspaceId) {
        Map<String, ByteString> otelTraceIdByKey = otelTraceIds.stream()
                .collect(Collectors.toMap(otelTraceId -> redisKey(workspaceId, projectId, base64OtelId(otelTraceId)),
                        Function.identity()));
        return redisson.getBuckets().get(otelTraceIdByKey.keySet().toArray(String[]::new))
                .defaultIfEmpty(Map.of())
                .onErrorResume(RedisException.class,
                        error -> onRedisError("header project lookup", "otelTraceId", error).then(Mono.just(Map.of())))
                .flatMap(mapped -> {
                    Set<ByteString> inProject = mapped.keySet().stream()
                            .map(otelTraceIdByKey::get)
                            .collect(Collectors.toCollection(HashSet::new));
                    Map<UUID, Set<ByteString>> otelTraceIdsByOpikTrace = new HashMap<>();
                    for (var span : parsedSpans) {
                        var otelTraceId = span.span().getTraceId();
                        var opikTraceId = span.opikIds().traceId();
                        if (opikTraceId != null && otelTraceIds.contains(otelTraceId)
                                && !inProject.contains(otelTraceId)) {
                            otelTraceIdsByOpikTrace.computeIfAbsent(opikTraceId, _ -> new HashSet<>())
                                    .add(otelTraceId);
                        }
                    }
                    if (otelTraceIdsByOpikTrace.isEmpty()) {
                        return Mono.just(inProject);
                    }
                    return traceService.findTraceIdsInProject(otelTraceIdsByOpikTrace.keySet(), projectId)
                            .map(opikTraceIds -> {
                                opikTraceIds.forEach(opikTraceId -> inProject.addAll(
                                        otelTraceIdsByOpikTrace.getOrDefault(opikTraceId, Set.of())));
                                return inProject;
                            });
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

    private static Map.Entry<Project, List<ParsedOtelSpan>> mergeSpans(Map.Entry<Project, List<ParsedOtelSpan>> left,
            Map.Entry<Project, List<ParsedOtelSpan>> right) {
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

    private static String describeProjects(Collection<Map.Entry<Project, List<ParsedOtelSpan>>> spansByProject) {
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

    private Mono<Long> storeProjectSpans(List<ParsedOtelSpan> otelSpans, Project project, String integrationName) {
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
                    .flatMap(traceIds -> doStoreSpans(otelSpans, links, traceIds, project, integrationName));
        });
    }

    private String base64OtelId(ByteString idBytes) {
        return Base64.getEncoder().encodeToString(idBytes.toByteArray());
    }

    private String redisKey(String workspaceId, UUID projectId, String otelId) {
        return "otelTraceId:" + workspaceId + ":" + projectId + ":" + otelId;
    }

    private Mono<Long> doStoreSpans(List<ParsedOtelSpan> otelSpans, OpenTelemetrySpanLinker links,
            Map<String, UUID> traceIdMapper, Project project, String integrationName) {
        var projectName = project.name();

        // Track trace IDs that came from opik.trace_id attribute overrides.
        // These spans connect to existing OPIK traces, so we must not create new traces for them.
        Set<UUID> overriddenTraceIds = links.overriddenTraceIds();

        // converts otel spans into opik spans, using the mapped opik trace id
        var mappedSpans = otelSpans.stream()
                .map(otelSpan -> {
                    var opikSpan = OpenTelemetryMapper
                            .toOpikSpan(otelSpan.span(), otelSpan.opikIds(),
                                    traceIdMapper.get(base64OtelId(otelSpan.span().getTraceId())), integrationName)
                            .toBuilder()
                            .projectName(projectName)
                            .build();
                    return Map.entry(otelSpan.span(), opikSpan);
                })
                .toList();
        var convertedSpans = mappedSpans.stream().map(Map.Entry::getValue).toList();

        // The GenAI evaluations of a span become its feedback scores. A resent batch maps to the same span ids and
        // score names, so it replaces the scores rather than adding to them. Linking below keeps the span ids.
        var feedbackScores = mappedSpans.stream()
                .flatMap(entry -> OpenTelemetryEventsMapper.extractFeedbackScores(entry.getKey()).stream()
                        .map(score -> toSpanScore(entry.getValue(), score)))
                .toList();
        var opikSpans = links.link(convertedSpans);

        // Some integrations (e.g. PydanticAI/Logfire) put cumulative usage tokens on parent/agent spans
        // that already represent the sum of all child LLM call spans. Including both the parent and children
        // in sumMap() aggregation would double-count tokens. Clear usage from parent spans whose children
        // also carry usage, so only the leaf LLM spans contribute to the aggregated token counts.
        var parentIdsWithChildrenHavingUsage = opikSpans.stream()
                .filter(span -> span.parentSpanId() != null
                        && span.usage() != null
                        && !span.usage().isEmpty())
                .map(com.comet.opik.api.Span::parentSpanId)
                .collect(Collectors.toSet());

        var dedupedSpans = parentIdsWithChildrenHavingUsage.isEmpty()
                ? opikSpans
                : opikSpans.stream()
                        .map(span -> parentIdsWithChildrenHavingUsage.contains(span.id())
                                && span.usage() != null
                                && !span.usage().isEmpty()
                                        ? span.toBuilder().usage(null).build()
                                        : span)
                        .toList();

        // Use spans without parentId as Trace roots. Skip opik.trace_id overrides (they attach to
        // existing traces). Multiple roots can share one traceId (e.g. when parent_span_id==trace_id
        // is nulled in the mapper), so dedup by traceId to create only one trace per id. First
        // root in encounter order wins.
        var seenTraceIds = new HashSet<UUID>();
        var rootSpansByTraceId = dedupedSpans.stream()
                .filter(span -> span.parentSpanId() == null)
                .filter(span -> !overriddenTraceIds.contains(span.traceId()))
                .filter(span -> seenTraceIds.add(span.traceId()))
                .toList();
        return Flux.fromStream(rootSpansByTraceId.stream())
                .flatMap(rootSpan -> {
                    // Extract thread_id from root span metadata if present
                    String threadId = null;
                    if (rootSpan.metadata() != null && rootSpan.metadata().has("thread_id")) {
                        threadId = rootSpan.metadata().get("thread_id").asText();
                    }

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

                    if (StringUtils.isNotBlank(threadId)) {
                        traceBuilder.threadId(threadId);
                    }

                    // Exporters batch by time, so another top-level span of a trace that an earlier batch created can
                    // arrive later; the trace exists and the batch's spans still belong to it. Failing would drop the
                    // whole batch: a lone conflict as a 409 the exporter doesn't retry, several as a 500 that every
                    // retry repeats. A trace in another project stays an IdentifierMismatchException.
                    return traceService.create(traceBuilder.build())
                            .onErrorResume(EntityAlreadyExistsException.class, _ -> {
                                log.info("Trace already exists, storing its spans, projectName '{}', traceId '{}'",
                                        projectName, rootSpan.traceId());
                                return Mono.empty();
                            });
                })
                .doOnNext(traceId -> log.debug("Created trace, traceId '{}'", traceId))
                .then(Mono.defer(() -> {
                    var spanBatch = SpanBatch.builder().spans(dedupedSpans).build();

                    log.info("Parsed OpenTelemetry span batch for project '{}' into {} spans", projectName,
                            dedupedSpans.size());

                    return spanService.create(spanBatch);
                }))
                // After the spans, not alongside them: the score events lead to span lookups (annotation queue
                // routing). A failed score insert fails the export on purpose, so the exporter resends the batch,
                // which stores the same spans and scores again rather than losing the scores.
                .flatMap(storedSpans -> feedbackScores.isEmpty()
                        ? Mono.just(storedSpans)
                        : feedbackScoreService.scoreBatchOfProjectSpans(project.id(), feedbackScores)
                                .thenReturn(storedSpans));
    }

    private static FeedbackScoreBatchItem toSpanScore(com.comet.opik.api.Span span, FeedbackScore score) {
        return FeedbackScoreBatchItem.builder()
                .id(span.id())
                .projectName(span.projectName())
                .name(score.name())
                .value(score.value())
                .categoryName(score.categoryName())
                .reason(score.reason())
                .source(score.source())
                .build();
    }

    private Mono<Map<String, UUID>> otelToOpikTraceIdMapper(Map<ByteString, Long> otelTraceIds, UUID projectId,
            String workspaceId) {
        // checks Redis for the otel traceIds in the batch; have we seen them before?
        // maps (base64 otel id -> UUIDv7 opik id)
        return Flux.fromIterable(otelTraceIds.entrySet()).flatMap(otelPack -> {
            var otelTraceId = otelPack.getKey();
            var otelTimestamp = Duration.ofNanos(otelPack.getValue()).toMillis();

            var otelTraceIdBase64 = base64OtelId(otelTraceId);

            var otelTraceIdRedisKey = redisKey(workspaceId, projectId, otelTraceIdBase64);
            var ttl = config.getTtl().toJavaDuration();

            // for an unknown otel trace id, create an opik trace id with this span timestamp as we sorted otel
            // spans by time on previous step, it will be the closest time possible for the actual trace start
            var freshOpikTraceId = Mono.fromSupplier(() -> OpenTelemetryMapper
                    .convertOtelIdToUUIDv7(otelTraceId.toByteArray(), otelTimestamp).toString());

            // A Redis error must not fail the batch: exporters retry a few times and then drop the spans. Fall back
            // to a fresh id, at the cost of possibly splitting a trace spread across batches. A failed lookup skips
            // the store, so a mapping that may still exist is never overwritten.
            var cachedOpikTraceId = redisson.getBucket(otelTraceIdRedisKey).getAndExpire(ttl)
                    .onErrorResume(RedisException.class,
                            error -> onRedisError("lookup", otelTraceIdRedisKey, error).then(freshOpikTraceId));

            return cachedOpikTraceId.switchIfEmpty(Mono.defer(() -> freshOpikTraceId.flatMap(opikTraceId -> {
                log.debug(
                        "Creating the OTel to Opik trace id mapping in Redis, otelTraceIdRedisKey '{}', opikTraceId '{}'",
                        otelTraceIdRedisKey, opikTraceId);
                return redisson.getBucket(otelTraceIdRedisKey)
                        .set(opikTraceId, ttl)
                        .onErrorResume(RedisException.class,
                                error -> onRedisError("store", otelTraceIdRedisKey, error))
                        .thenReturn(opikTraceId);
            }))).map(opikTraceId -> Map.entry(otelTraceIdBase64, opikTraceId));
        }).collectMap(Map.Entry::getKey, entry -> UUID.fromString((String) entry.getValue()));
    }

    private Mono<Void> onRedisError(String operation, String redisKey, RedisException error) {
        log.warn("Redis operation failed, continuing without the mapping, operation '{}', redisKey '{}'",
                operation, redisKey, error);
        TRACE_ID_MAPPING_REDIS_ERRORS.add(1, Attributes.of(OPERATION_KEY, operation));
        return Mono.empty();
    }
}
