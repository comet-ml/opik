package com.comet.opik.domain;

import com.comet.opik.api.FeedbackScore;
import com.comet.opik.api.FeedbackScoreItem.FeedbackScoreBatchItem;
import com.comet.opik.api.Project;
import com.comet.opik.api.Span;
import com.comet.opik.api.SpanBatch;
import com.comet.opik.api.Trace;
import com.comet.opik.api.TraceBatch;
import com.comet.opik.api.error.EntityAlreadyExistsException;
import com.comet.opik.domain.mapping.OpenTelemetryEventsMapper;
import com.comet.opik.domain.mapping.otel.GeneralMappingRules;
import com.comet.opik.domain.threads.TraceThreadService;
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
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import jakarta.ws.rs.ServiceUnavailableException;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.redisson.api.BatchOptions;
import org.redisson.api.RedissonClient;
import org.redisson.api.RedissonReactiveClient;
import org.redisson.client.RedisException;
import reactor.core.Exceptions;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.util.function.Tuple2;
import reactor.util.retry.Retry;
import ru.vyarus.dropwizard.guice.module.yaml.bind.Config;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

@ImplementedBy(OpenTelemetryServiceImpl.class)
public interface OpenTelemetryService {

    /**
     * Stores the spans of the request and their traces. The GenAI evaluations of the spans become feedback scores
     * only with {@code storeScores}, the caller's permission to annotate; without it they stay in the span metadata.
     */
    Mono<Long> parseAndStoreSpans(@NonNull ExportTraceServiceRequest traceRequest,
            @NonNull String fallbackProjectName, boolean storeScores);
}

@Singleton
@RequiredArgsConstructor
@Slf4j
class OpenTelemetryServiceImpl implements OpenTelemetryService {

    private static final int MAX_LOGGED_PROJECT_NAMES = 10;
    private static final int MAX_LOGGED_SKIPPED_PROJECT_NAME_LENGTH = 300;
    private static final String OTEL_METRICS_SCOPE = "opik.otel";
    private static final String THREAD_TAGS_FAILED = "Failed to add the thread tags, send the request again";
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
    private final @NonNull TraceThreadService traceThreadService;
    private final @NonNull RedissonReactiveClient redisson;
    /** The trace id mapping's batches: a failed reactive batch drops one error per command, each logged at ERROR. */
    private final @NonNull RedissonClient redissonClient;
    private final @NonNull OpenTelemetryConfig config;
    private final @NonNull JacksonConfig jacksonConfig;

    @Inject
    public OpenTelemetryServiceImpl(@NonNull @Config("openTelemetry") OpenTelemetryConfig config,
            @NonNull @Config JacksonConfig jacksonConfig,
            @NonNull TraceService traceService,
            @NonNull SpanService spanService,
            @NonNull ProjectService projectService,
            @NonNull FeedbackScoreService feedbackScoreService,
            @NonNull TraceThreadService traceThreadService,
            @NonNull RedissonReactiveClient redisson,
            @NonNull RedissonClient redissonClient) {
        this.config = config;
        this.jacksonConfig = jacksonConfig;
        this.traceService = traceService;
        this.spanService = spanService;
        this.projectService = projectService;
        this.feedbackScoreService = feedbackScoreService;
        this.traceThreadService = traceThreadService;
        this.redisson = redisson;
        this.redissonClient = redissonClient;
    }

    @Override
    public Mono<Long> parseAndStoreSpans(@NonNull ExportTraceServiceRequest traceRequest,
            @NonNull String fallbackProjectName, boolean storeScores) {

        // OTLP allows an export with no spans. Return before any project is created.
        if (!OpenTelemetrySpansMapper.carriesSpans(traceRequest)) {
            log.info("Received an OpenTelemetry batch with no spans; nothing to store");
            return Mono.just(0L);
        }

        var parsed = OpenTelemetrySpansMapper.parse(traceRequest, jacksonConfig.getMaxDocumentLength());
        var parsedSpans = parsed.spans();
        var invalidOpikIdSpanCount = parsedSpans.stream().filter(span -> span.opikIds().invalid()).count();

        return Mono.deferContextual(ctx -> {
            String workspaceId = ctx.get(RequestContext.WORKSPACE_ID);

            if (parsed.skippedSpans() > 0) {
                log.warn("Ignored '{}' on {} in workspaceId '{}' because the value is longer than {} characters: {}",
                        GeneralMappingRules.OPIK_PROJECT_NAME_ATTR, spans(parsed.skippedSpans()), workspaceId,
                        Project.NAME_MAX_LENGTH, describeSkippedProjectNames(parsed.skippedProjectNames()));
            }
            if (parsed.skippedResourceMetadataSpans() > 0) {
                log.warn(
                        "Stored spans without their resource attributes, the copies exceed the JSON document limit, maxDocumentLength '{}', spans '{}', workspaceId '{}'",
                        jacksonConfig.getMaxDocumentLength(), parsed.skippedResourceMetadataSpans(), workspaceId);
            }
            if (parsed.skippedEnvironmentSpans() > 0) {
                log.warn(
                        "Ignored environment attributes longer than the limit, maxLength '{}', spans '{}', workspaceId '{}'",
                        OpenTelemetryMapper.ENVIRONMENT_MAX_LENGTH, parsed.skippedEnvironmentSpans(), workspaceId);
            }
            if (invalidOpikIdSpanCount > 0) {
                log.warn(
                        "Ignored Opik id attributes that are not UUIDv7, attributes '{}, {}, {}', spans '{}', workspaceId '{}'",
                        GeneralMappingRules.OPIK_TRACE_ID_ATTR, GeneralMappingRules.OPIK_SPAN_ID_ATTR,
                        GeneralMappingRules.OPIK_PARENT_SPAN_ID_ATTR, invalidOpikIdSpanCount, workspaceId);
            }

            // One MySQL read for every project name the request can resolve to; only a name it misses goes through
            // getOrCreate, which creates the project.
            var candidateNames = OpenTelemetrySpansMapper.projectNameCandidates(parsedSpans, fallbackProjectName);
            return findKnownProjects(workspaceId, candidateNames)
                    .flatMap(knownProjects -> spansByProject(parsedSpans, fallbackProjectName, knownProjects,
                            workspaceId))
                    .flatMap(spansByProjectId -> storeByProject(spansByProjectId, fallbackProjectName,
                            parsed.integrationName(), workspaceId, storeScores));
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
                .flatMap(inHeaderProject -> Offload
                        .cpu(() -> OpenTelemetrySpansMapper.spansByProjectName(parsedSpans, inHeaderProject,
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
            String fallbackProjectName, String integrationName, String workspaceId, boolean storeScores) {
        log.info(
                "Storing OpenTelemetry spans, spans without a project on the span, its resource or an ancestor go to the fallback project, workspaceId '{}', projects '{}', attribute '{}', fallbackProject '{}'",
                workspaceId, describeProjects(spansByProjectId.values()),
                GeneralMappingRules.OPIK_PROJECT_NAME_ATTR, fallbackProjectName);
        return Flux.fromIterable(spansByProjectId.values())
                .flatMap(entry -> storeProjectSpans(entry.getValue(), entry.getKey(), integrationName, storeScores))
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
        var otelTraceIds = OpenTelemetrySpansMapper.otelTraceIdsNamingAnotherProject(parsedSpans, headerProject);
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
                .flatMap(inProject -> Offload.cpu(
                        () -> OpenTelemetrySpansMapper.otelTraceIdsByOpikTrace(parsedSpans, otelTraceIds, inProject))
                        .flatMap(otelTraceIdsByOpikTrace -> withOtelTracesFoundByOpikTraceId(inProject,
                                otelTraceIdsByOpikTrace, projectId)));
    }

    private Mono<Set<ByteString>> otelTracesMappedInRedis(Set<ByteString> otelTraceIds, UUID projectId,
            String workspaceId) {
        Map<String, ByteString> otelTraceIdByKey = otelTraceIds.stream()
                .collect(Collectors.toMap(
                        otelTraceId -> redisKey(workspaceId, projectId,
                                OpenTelemetrySpansMapper.base64OtelId(otelTraceId)),
                        Function.identity()));
        return redisson.getBuckets().get(otelTraceIdByKey.keySet().toArray(String[]::new))
                .defaultIfEmpty(Map.of())
                .onErrorResume(RedisException.class,
                        error -> onRedisError("header project lookup", "otelTraceId", error).then(Mono.just(Map.of())))
                .map(mapped -> mapped.keySet().stream()
                        .map(otelTraceIdByKey::get)
                        .collect(Collectors.toCollection(HashSet::new)));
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
            String integrationName, boolean storeScores) {
        return Mono.deferContextual(ctx -> {
            String workspaceId = ctx.get(RequestContext.WORKSPACE_ID);

            var links = OpenTelemetrySpanLinker.of(otelSpans);

            var otelTracesAndMinTimestamp = OpenTelemetrySpansMapper.minStartTimeByOtelTrace(otelSpans);

            // get or create a mapping of otel trace id -> opik trace id. Every OTel trace keeps one, including one
            // whose spans all join an existing Opik trace: span ids derive from the mapped trace id, so the mapping
            // keeps a parent and a child exported in different requests on the same ids.
            return otelToOpikTraceIdMapper(otelTracesAndMinTimestamp, project.id(), workspaceId)
                    // The mapping resumes on the redisson-netty thread that answered: convert the spans on the CPU pool.
                    .flatMap(traceIds -> Offload.cpu(
                            () -> doStoreSpans(otelSpans, links, traceIds, project, integrationName, storeScores)))
                    .flatMap(Function.identity());
        });
    }

    private String redisKey(String workspaceId, UUID projectId, String otelId) {
        return "otelTraceId:" + workspaceId + ":" + projectId + ":" + otelId;
    }

    private Mono<Long> doStoreSpans(List<ParsedOtelSpan> otelSpans, OpenTelemetrySpanLinker links,
            Map<String, UUID> traceIdMapper, ProjectIdName project, String integrationName, boolean storeScores) {
        var convertedSpans = OpenTelemetrySpansMapper.toOpikSpans(otelSpans, traceIdMapper, project.name(),
                integrationName);
        var opikSpans = OpenTelemetrySpansMapper.withoutDoubleCountedUsage(links.link(convertedSpans));
        var rootSpans = OpenTelemetrySpansMapper.rootSpansByTraceId(opikSpans, links.overriddenTraceIds());
        // The GenAI evaluations of a span become its feedback scores, and those of a root span its trace's: the root
        // becomes the trace. Roots are matched by position, not id, since opik.span_id can repeat an id in a batch;
        // linking keeps the order. A resent batch maps to the same ids and score names, so it replaces the scores
        // rather than adding to them. Without the caller's permission to annotate, no span is scored.
        Set<Span> roots = Collections.newSetFromMap(new IdentityHashMap<>());
        roots.addAll(rootSpans);
        var scoresByRoot = IntStream.range(0, opikSpans.size())
                .filter(__ -> storeScores)
                .boxed()
                .flatMap(index -> {
                    var span = opikSpans.get(index);
                    var isRoot = roots.contains(span);
                    var entityId = isRoot ? span.traceId() : span.id();
                    return OpenTelemetryEventsMapper.extractFeedbackScores(otelSpans.get(index).span()).stream()
                            .map(score -> Map.entry(isRoot, toScoreItem(entityId, project.name(), score)));
                })
                .collect(Collectors.partitioningBy(Map.Entry::getKey,
                        Collectors.mapping(Map.Entry::getValue, Collectors.toList())));
        var spanScores = scoresByRoot.get(false);
        var traceScores = scoresByRoot.get(true);
        var threadTagsByTraceId = threadTagsByTraceId(otelSpans, opikSpans, rootSpans, project.name());
        // One policy for both batch inserts: a repeated insert collapses on the table key.
        var backoff = config.getInsertBackoff().toJavaDuration();
        var insertRetry = RetryUtils.handleClickHouseErrors(config.getInsertRetries(), backoff,
                backoff.multipliedBy(1L << config.getInsertRetries()));

        Mono<Long> createSpans = Mono.defer(() -> {
            log.info("Parsed OpenTelemetry span batch for project '{}' into {} spans", project.name(),
                    opikSpans.size());
            return spanService.create(SpanBatch.builder().spans(opikSpans).build(), project)
                    .retryWhen(insertRetry);
        });

        Mono<Long> createAll = rootSpans.isEmpty()
                ? createSpans
                : createTracesAndSpans(rootSpans, project, createSpans, insertRetry, threadTagsByTraceId);
        // After the spans and traces, not alongside them: the score events lead to span and trace lookups (annotation
        // queue routing). The score inserts retry their transient failures with the same policy as the span and trace
        // inserts, since the exporter doesn't resend a batch answered with a 500: a repeated insert replaces the score.
        return createAll.flatMap(storedSpans -> Mono.when(
                storeScores(EntityType.SPAN, project, spanScores, insertRetry),
                storeScores(EntityType.TRACE, project, traceScores, insertRetry))
                .thenReturn(storedSpans));
    }

    private Mono<Void> storeScores(EntityType entityType, ProjectIdName project,
            List<FeedbackScoreBatchItem> scores, Retry insertRetry) {
        return scores.isEmpty()
                ? Mono.empty()
                : feedbackScoreService.scoreBatchOfProject(entityType, project.id(), scores).retryWhen(insertRetry);
    }

    private static FeedbackScoreBatchItem toScoreItem(UUID entityId, String projectName, FeedbackScore score) {
        return FeedbackScoreBatchItem.builder()
                .id(entityId)
                .projectName(projectName)
                .name(score.name())
                .value(score.value())
                .categoryName(score.categoryName())
                .reason(score.reason())
                .source(score.source())
                .build();
    }

    /**
     * The opik.thread_tags of the request, by the trace whose root span set them. Only the root span of a trace with
     * a thread id tags that thread, as only it sets the trace's thread id. The root is matched as the same span
     * instance, not by span id, so another top-level span of the trace, or a span of another trace whose id collides
     * with the root's, can't tag the root's thread. The other spans' tags are logged and ignored.
     *
     * @param opikSpans the Opik spans converted from {@code otelSpans}, in the same order
     * @param rootSpans the roots of {@code opikSpans}, one per trace
     */
    private static Map<UUID, Set<String>> threadTagsByTraceId(List<ParsedOtelSpan> otelSpans, List<Span> opikSpans,
            List<Span> rootSpans, String projectName) {
        Map<UUID, Span> rootSpanByTraceId = rootSpans.stream()
                .collect(Collectors.toMap(Span::traceId, Function.identity()));
        Map<UUID, Set<String>> threadTagsByTraceId = new HashMap<>();
        Set<UUID> ignoredThreadTagSpanIds = new HashSet<>();
        for (int i = 0; i < otelSpans.size(); i++) {
            var threadTags = OpenTelemetryMapper.extractThreadTags(otelSpans.get(i).span());
            if (threadTags.isEmpty()) {
                continue;
            }
            var span = opikSpans.get(i);
            if (rootSpanByTraceId.get(span.traceId()) != span || OpenTelemetrySpansMapper.threadIdOf(span) == null) {
                ignoredThreadTagSpanIds.add(span.id());
                continue;
            }
            OpenTelemetryMapper.addThreadTags(
                    threadTagsByTraceId.computeIfAbsent(span.traceId(), _ -> new LinkedHashSet<>()), threadTags);
        }
        if (!ignoredThreadTagSpanIds.isEmpty()) {
            log.warn(
                    "Ignored thread tags of spans that are not a thread's root span, attribute '{}', projectName '{}', spans '{}'",
                    GeneralMappingRules.OPIK_THREAD_TAGS_ATTR, projectName, ignoredThreadTagSpanIds);
        }
        return threadTagsByTraceId;
    }

    /**
     * Tags the threads of new traces, and of stored traces only when the stored trace is in that thread. Threads over
     * the tag limit are skipped and logged; any other failure fails the export, which the exporter retries.
     */
    private Mono<Void> addThreadTags(ProjectIdName project, List<Span> newTraceRoots, List<Span> storedTraceRoots,
            Map<UUID, Set<String>> threadTagsByTraceId) {
        if (threadTagsByTraceId.isEmpty()) {
            return Mono.empty();
        }
        var taggingStoredRoots = storedTraceRoots.stream()
                .filter(root -> threadTagsByTraceId.containsKey(root.traceId()))
                .toList();
        Mono<List<Span>> taggingRoots = taggingStoredRoots.isEmpty()
                ? Mono.just(newTraceRoots)
                : traceService.getByIds(taggingStoredRoots.stream().map(Span::traceId).toList())
                        .filter(trace -> trace.threadId() != null)
                        .collectMap(Trace::id, Trace::threadId)
                        .map(storedThreadIds -> Stream.concat(newTraceRoots.stream(), taggingStoredRoots.stream()
                                .filter(root -> OpenTelemetrySpansMapper.threadIdOf(root)
                                        .equals(storedThreadIds.get(root.traceId()))))
                                .toList());
        return taggingRoots
                .flatMap(roots -> {
                    Map<String, Set<String>> threadTagsByThreadId = new HashMap<>();
                    roots.stream()
                            .filter(root -> threadTagsByTraceId.containsKey(root.traceId()))
                            .forEach(root -> OpenTelemetryMapper.addThreadTags(threadTagsByThreadId
                                    .computeIfAbsent(OpenTelemetrySpansMapper.threadIdOf(root),
                                            _ -> new LinkedHashSet<>()),
                                    threadTagsByTraceId.get(root.traceId())));
                    return threadTagsByThreadId.isEmpty()
                            ? Mono.<Set<String>>empty()
                            : traceThreadService.addTags(project.id(), threadTagsByThreadId);
                })
                .doOnNext(overLimitThreadIds -> {
                    if (!overLimitThreadIds.isEmpty()) {
                        log.warn("Ignored thread tags over the limit of tags per thread, limit '{}', attribute '{}', "
                                + "projectName '{}', threadIds '{}'", TagOperations.MAX_TAGS_PER_ITEM,
                                GeneralMappingRules.OPIK_THREAD_TAGS_ATTR, project.name(), overLimitThreadIds);
                    }
                })
                .then()
                // The spans are stored by now: a 503 is the status exporters retry, a 404 or 500 drops the batch
                .onErrorMap(error -> {
                    log.error("Failed to add thread tags, projectName '{}', error '{}'", project.name(),
                            error.getClass().getSimpleName());
                    return new ServiceUnavailableException(THREAD_TAGS_FAILED);
                });
    }

    /**
     * Only a stored trace needs the per-trace create, which merges into it and answers a trace in another project
     * with a conflict. One lookup per request finds them, across the workspace: a Redis miss doesn't rule a stored
     * trace out, since the mapping is per project and the Opik id derives from the OTel one. Every root without a
     * stored trace goes into one batch insert, without the per-trace lock: two concurrent requests that both miss the
     * lookup both insert the trace, and the last write wins, as on the SDK batch endpoint.
     */
    private Mono<Long> createTracesAndSpans(List<Span> rootSpans, ProjectIdName project, Mono<Long> createSpans,
            Retry insertRetry, Map<UUID, Set<String>> threadTagsByTraceId) {
        Set<UUID> rootTraceIds = rootSpans.stream()
                .map(Span::traceId)
                .collect(Collectors.toSet());

        return traceService.getProjectIdsByTraceIds(rootTraceIds)
                .flatMap(storedProjectIds -> {
                    var rootsByStored = rootSpans.stream()
                            .collect(Collectors.partitioningBy(span -> storedProjectIds.containsKey(span.traceId())));
                    var newTraces = rootsByStored.get(false).stream().map(OpenTelemetrySpansMapper::toTrace).toList();

                    Mono<Void> createNewTraces = newTraces.isEmpty()
                            ? Mono.empty()
                            : traceService.create(TraceBatch.builder().traces(newTraces).build(), project)
                                    .retryWhen(insertRetry)
                                    .then();

                    // Exporters batch by time, so another top-level span of a trace that an earlier batch created can
                    // arrive later; the trace exists and the batch's spans still belong to it. Failing would drop the
                    // whole batch: a lone conflict as a 409 the exporter doesn't retry, several as a 500 that every
                    // retry repeats. A trace in another project stays an IdentifierMismatchException.
                    Mono<Void> createOnStoredTraces = Flux.fromIterable(rootsByStored.get(true))
                            .flatMap(rootSpan -> traceService
                                    .create(OpenTelemetrySpansMapper.toTrace(rootSpan), project)
                                    .onErrorResume(EntityAlreadyExistsException.class, _ -> {
                                        log.info(
                                                "Trace already exists, storing its spans, projectName '{}', traceId '{}'",
                                                project.name(), rootSpan.traceId());
                                        return Mono.empty();
                                    }))
                            .then();

                    // A stored trace in another project fails the request before any write. The new traces' batch
                    // and the spans are written concurrently: a span row does not need its trace row, and each batch
                    // retries its own transient failures. A new trace whose spans start in the same millisecond in two
                    // projects of the request gets the same id in both, and both rows are written: last write wins.
                    // Errors are delayed so a failed span write never cancels the trace write, whose row would still
                    // land without its TracesCreated event.
                    // When both writes fail, the composite error is unwrapped so the client still gets the first
                    // write's own error and status, such as the 400 of an id outside the ingestion window.
                    return createOnStoredTraces.then(Mono.zipDelayError(createNewTraces.thenReturn(Boolean.TRUE),
                            createSpans).map(Tuple2::getT2))
                            .onErrorMap(Exceptions::isMultiple, error -> Exceptions.unwrapMultiple(error).getFirst())
                            .flatMap(storedSpans -> addThreadTags(project, rootsByStored.get(false),
                                    rootsByStored.get(true), threadTagsByTraceId).thenReturn(storedSpans));
                });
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
            var otelTraceIdBase64 = OpenTelemetrySpansMapper.base64OtelId(otelTraceId);
            otelTraceIdsBase64.add(otelTraceIdBase64);
            redisKeys.add(redisKey(workspaceId, projectId, otelTraceIdBase64));
            freshOpikTraceIds.add(OpenTelemetryMapper.convertOtelIdToUUIDv7(otelTraceId.toByteArray(),
                    Duration.ofNanos(otelTimestampNanos).toMillis()).toString());
        });

        var lookup = redissonClient.createBatch(BatchOptions.defaults());
        redisKeys.forEach(redisKey -> lookup.getBucket(redisKey).getAndExpireAsync(ttl));

        // A Redis error must not fail the batch: exporters retry a few times and then drop the spans. Fall back
        // to fresh ids, at the cost of possibly splitting a trace spread across batches. A failed lookup skips
        // the store, so a mapping that may still exist is never overwritten.
        return Mono.fromCompletionStage(lookup::executeAsync)
                .<Optional<List<?>>>map(result -> Optional.of(result.getResponses()))
                .onErrorResume(RedisException.class,
                        error -> onRedisError("lookup", redisKeys.size(), error).thenReturn(Optional.empty()))
                .flatMap(cached -> {
                    Map<String, UUID> opikTraceIds = HashMap.newHashMap(redisKeys.size());
                    var store = redissonClient.createBatch(BatchOptions.defaults());
                    int misses = 0;
                    for (int i = 0; i < redisKeys.size(); i++) {
                        var cachedOpikTraceId = cached.isPresent() ? (String) cached.get().get(i) : null;
                        var opikTraceId = cachedOpikTraceId != null ? cachedOpikTraceId : freshOpikTraceIds.get(i);
                        if (cached.isPresent() && cachedOpikTraceId == null) {
                            log.debug(
                                    "Creating the OTel to Opik trace id mapping in Redis, otelTraceIdRedisKey '{}', opikTraceId '{}'",
                                    redisKeys.get(i), opikTraceId);
                            store.getBucket(redisKeys.get(i)).setAsync(opikTraceId, ttl);
                            misses++;
                        }
                        opikTraceIds.put(otelTraceIdsBase64.get(i), UUID.fromString(opikTraceId));
                    }
                    if (misses == 0) {
                        return Mono.just(opikTraceIds);
                    }
                    int storedKeys = misses;
                    return Mono.fromCompletionStage(store::executeAsync)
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
