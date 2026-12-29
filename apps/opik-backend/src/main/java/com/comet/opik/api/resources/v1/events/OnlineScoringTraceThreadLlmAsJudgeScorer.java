package com.comet.opik.api.resources.v1.events;

import com.comet.opik.api.Project;
import com.comet.opik.api.ScoreSource;
import com.comet.opik.api.Span;
import com.comet.opik.api.Trace;
import com.comet.opik.api.Visibility;
import com.comet.opik.api.attachment.EntityType;
import com.comet.opik.api.evaluators.AutomationRuleEvaluator;
import com.comet.opik.api.evaluators.LlmAsJudgeMessage;
import com.comet.opik.api.events.TraceThreadToScoreLlmAsJudge;
import com.comet.opik.api.resources.v1.events.tools.TraceToolContext;
import com.comet.opik.domain.FeedbackScoreService;
import com.comet.opik.domain.ProjectService;
import com.comet.opik.domain.SpanService;
import com.comet.opik.domain.TraceSearchCriteria;
import com.comet.opik.domain.TraceService;
import com.comet.opik.domain.attachment.AttachmentService;
import com.comet.opik.domain.cost.ModelPriceService;
import com.comet.opik.domain.evaluation.EvaluatedThread;
import com.comet.opik.domain.evaluation.EvaluationRecorder;
import com.comet.opik.domain.evaluation.OnlineEvaluationRecorder;
import com.comet.opik.domain.evaluators.AutomationRuleEvaluatorService;
import com.comet.opik.domain.evaluators.UserLog;
import com.comet.opik.domain.llm.ChatCompletionService;
import com.comet.opik.domain.llm.LlmProviderFactory;
import com.comet.opik.domain.template.RenderBudget;
import com.comet.opik.domain.threads.TraceThreadService;
import com.comet.opik.infrastructure.OnlineScoringConfig;
import com.comet.opik.infrastructure.ServiceTogglesConfig;
import com.comet.opik.infrastructure.TemplateConfig;
import com.comet.opik.infrastructure.auth.RequestContext;
import com.comet.opik.infrastructure.llm.decisions.DecisionModels;
import com.comet.opik.infrastructure.log.UserFacingLoggingFactory;
import com.comet.opik.utils.JsonUtils;
import com.comet.opik.utils.Offload;
import com.google.common.collect.Lists;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import jakarta.inject.Inject;
import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.NotFoundException;
import lombok.NonNull;
import lombok.extern.slf4j.Slf4j;
import org.redisson.api.RedissonReactiveClient;
import org.slf4j.Logger;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;
import ru.vyarus.dropwizard.guice.module.installer.feature.eager.EagerSingleton;
import ru.vyarus.dropwizard.guice.module.yaml.bind.Config;

import java.math.BigDecimal;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;

import static com.comet.opik.api.FeedbackScoreItem.FeedbackScoreBatchItemThread;
import static com.comet.opik.api.evaluators.AutomationRuleEvaluatorType.Constants;
import static com.comet.opik.api.evaluators.AutomationRuleEvaluatorType.TRACE_THREAD_LLM_AS_JUDGE;
import static com.comet.opik.infrastructure.log.LogContextAware.withMdc;
import static com.comet.opik.infrastructure.log.LogContextAware.wrapWithMdc;

@EagerSingleton
@Slf4j
public class OnlineScoringTraceThreadLlmAsJudgeScorer extends OnlineScoringBaseScorer<TraceThreadToScoreLlmAsJudge> {

    private static final Set<Trace.TraceField> SKELETON_EXCLUDE = Set.copyOf(EnumSet.complementOf(EnumSet.of(
            Trace.TraceField.NAME, Trace.TraceField.START_TIME, Trace.TraceField.END_TIME,
            Trace.TraceField.DURATION, Trace.TraceField.SPAN_COUNT, Trace.TraceField.LLM_SPAN_COUNT)));
    // Excluding everything but the trace bodies drops the enrichment CTEs from the read.
    private static final Set<Trace.TraceField> BODY_EXCLUDE = Set.copyOf(EnumSet.complementOf(EnumSet.of(
            Trace.TraceField.INPUT, Trace.TraceField.OUTPUT)));

    private final ChatCompletionService aiProxyService;

    private final TemplateConfig templateConfig;
    private final Logger userFacingLogger;
    private final LlmProviderFactory llmProviderFactory;
    private final TraceThreadService traceThreadService;
    private final ProjectService projectService;
    private final AutomationRuleEvaluatorService automationRuleEvaluatorService;
    private final AgenticScoringService agenticScoringService;
    private final ServiceTogglesConfig serviceTogglesConfig;
    private final OnlineEvaluationRecorder onlineEvaluationRecorder;
    private final AttachmentService attachmentService;
    private final ModelPriceService modelPriceService;

    @Inject
    public OnlineScoringTraceThreadLlmAsJudgeScorer(@NonNull @Config("onlineScoring") OnlineScoringConfig config,
            @NonNull @Config("serviceToggles") ServiceTogglesConfig serviceTogglesConfig,
            @NonNull @Config("templates") TemplateConfig templateConfig,
            @NonNull RedissonReactiveClient redisson,
            @NonNull FeedbackScoreService feedbackScoreService,
            @NonNull ChatCompletionService aiProxyService,
            @NonNull LlmProviderFactory llmProviderFactory,
            @NonNull TraceService traceService,
            @NonNull TraceThreadService traceThreadService,
            @NonNull ProjectService projectService,
            @NonNull AutomationRuleEvaluatorService automationRuleEvaluatorService,
            @NonNull AgenticScoringService agenticScoringService,
            @NonNull SpanService spanService,
            @NonNull OnlineEvaluationRecorder onlineEvaluationRecorder,
            @NonNull AttachmentService attachmentService,
            @NonNull ModelPriceService modelPriceService) {
        super(config, redisson, feedbackScoreService, traceService, spanService, TRACE_THREAD_LLM_AS_JUDGE,
                Constants.TRACE_THREAD_LLM_AS_JUDGE);
        this.templateConfig = templateConfig;
        this.modelPriceService = modelPriceService;
        this.aiProxyService = aiProxyService;
        this.llmProviderFactory = llmProviderFactory;
        this.traceThreadService = traceThreadService;
        this.projectService = projectService;
        this.automationRuleEvaluatorService = automationRuleEvaluatorService;
        this.agenticScoringService = agenticScoringService;
        this.serviceTogglesConfig = serviceTogglesConfig;
        this.onlineEvaluationRecorder = onlineEvaluationRecorder;
        this.attachmentService = attachmentService;
        this.userFacingLogger = UserFacingLoggingFactory.getLogger(OnlineScoringTraceThreadLlmAsJudgeScorer.class);
    }

    /**
     * Use AI Proxy to score the trace thread and store it as a feedback scores.
     * If the evaluator has multiple score definitions, it calls the LLM once per score definition.
     *
     * @param message a Redis message with the trace thread to score with an Evaluator code, workspace and username.
     */
    @Override
    protected Mono<Void> score(@NonNull TraceThreadToScoreLlmAsJudge message) {
        var model = message.code().model();
        return withinFreeModelLimit(aiProxyService, model == null ? null : model.name(), message.workspaceId(),
                message.ruleId(), userFacingLogger, Mono.defer(() -> judgeWithinLimit(message)));
    }

    private Mono<Void> judgeWithinLimit(TraceThreadToScoreLlmAsJudge message) {

        log.info("Message received with projectId: '{}', ruleId: '{}', threadIds: '{}' for workspace '{}'",
                message.projectId(), message.ruleId(), message.threadIds(), message.workspaceId());

        return Flux.fromIterable(message.threadIds())
                // Score each thread id independently: a single thread's failure must not stop scoring the
                // sibling thread ids. Per-thread errors are materialized (onErrorResume) so the flatMap
                // completes for every thread; the batch's first failure is then re-surfaced below. This keeps
                // the failure on the Mono error path handled by BaseRedisSubscriber.processMessage's
                // onErrorResume — classified as a processing error, following the normal retryable/
                // non-retryable path — instead of leaking into the enclosing onErrorContinue via Flux.flatMap
                // (which would drop the element and count it as an "unexpected" error).
                .flatMap(threadId -> processThreadScores(message, threadId)
                        .then(Mono.<Throwable>empty())
                        .onErrorResume(Mono::just))
                .collectList()
                .flatMap(errors -> errors.isEmpty() ? Mono.<Void>empty() : Mono.error(errors.getFirst()))
                .contextWrite(context -> context.put(RequestContext.WORKSPACE_ID, message.workspaceId())
                        .put(RequestContext.USER_NAME, message.userName())
                        .put(RequestContext.VISIBILITY, Visibility.PRIVATE))
                .doOnSuccess(unused -> log.info(
                        "Processed trace threads for projectId '{}', ruleId '{}' for workspace '{}'",
                        message.projectId(), message.ruleId(), message.workspaceId()))
                .doOnError(error -> log.error(
                        "Error processing trace thread for projectId '{}', ruleId '{}' for workspace '{}'",
                        message.projectId(), message.ruleId(), message.workspaceId(), error))
                .then();
    }

    private Mono<Void> processThreadScores(TraceThreadToScoreLlmAsJudge message, String currentThreadId) {
        var mdc = Map.of(
                UserLog.MARKER, UserLog.AUTOMATION_RULE_EVALUATOR.name(),
                UserLog.WORKSPACE_ID, message.workspaceId(),
                UserLog.RULE_ID, message.ruleId().toString());
        return readThread(message, currentThreadId)
                .flatMap(threadTraces -> {
                    if (threadTraces.ids().isEmpty()) {
                        return skipEmptyThread(mdc, currentThreadId, message.projectId());
                    }
                    return traceThreadService.getThreadModelId(message.projectId(), currentThreadId)
                            .switchIfEmpty(Mono.defer(() -> {
                                try (var logContext = wrapWithMdc(mdc)) {
                                    userFacingLogger.info(
                                            "Thread model not found for threadId '{}' in projectId '{}'. Skipping scoring.",
                                            currentThreadId, message.projectId());
                                }
                                return Mono.empty();
                            }))
                            .flatMap(threadModelId -> processScoring(message, threadTraces, threadModelId,
                                    currentThreadId));
                })
                .then();
    }

    /**
     * Scores a single thread for a given rule and persists the resulting feedback scores.
     */
    private Mono<Void> processScoring(TraceThreadToScoreLlmAsJudge message, ThreadTraces threadTraces,
            UUID threadModelId, String threadId) {
        var mdc = Map.of(
                UserLog.MARKER, UserLog.AUTOMATION_RULE_EVALUATOR.name(),
                UserLog.WORKSPACE_ID, message.workspaceId(),
                UserLog.THREAD_MODEL_ID, threadModelId.toString(),
                UserLog.RULE_ID, message.ruleId().toString());
        return Mono.fromCallable(() -> findRule(message, threadId, mdc))
                .subscribeOn(Schedulers.boundedElastic())
                .doOnError(withMdc(mdc, error -> userFacingLogger
                        .error("Unexpected error while looking up rule for threadId '{}': \n\n{}",
                                threadId,
                                Optional.ofNullable(error.getCause()).map(Throwable::getMessage)
                                        .orElse(error.getMessage()))))
                .flatMap(maybeRule -> maybeRule
                        .filter(rule -> !skipDecisionModel(message, threadId, mdc))
                        .map(rule -> scoreThread(message, threadTraces, threadModelId, threadId, rule, mdc))
                        .orElseGet(Mono::empty));
    }

    /**
     * Decisions models are trace/span only: a thread often exceeds their context, and rule validation rejects
     * thread rules on them. This guards rules stored before that validation.
     */
    private boolean skipDecisionModel(TraceThreadToScoreLlmAsJudge message, String threadId,
            Map<String, String> mdc) {
        var model = message.code().model();
        if (model == null || !DecisionModels.isDecisionsRule(model)) {
            return false;
        }
        try (var _ = wrapWithMdc(mdc)) {
            userFacingLogger.warn("Skipped threadId '{}': thread rules don't support decisions models, model '{}'",
                    threadId, model.name());
        }
        return true;
    }

    /**
     * Resolves the automation rule for this scoring run. Returns {@link Optional#empty()} if the rule
     * has been deleted, signalling the caller to skip without throwing.
     */
    private Optional<AutomationRuleEvaluator<?, ?>> findRule(TraceThreadToScoreLlmAsJudge message, String threadId,
            Map<String, String> mdc) {
        try (var logContext = wrapWithMdc(mdc)) {
            try {
                var rule = automationRuleEvaluatorService.findById(message.ruleId(),
                        Set.of(message.projectId()), message.workspaceId());
                return Optional.of(rule);
            } catch (NotFoundException ex) {
                log.warn(
                        "Automation rule with ID '{}' not found in projectId '{}' for workspace '{}'. Skipping scoring for threadId '{}'.",
                        message.ruleId(), message.projectId(), message.workspaceId(), threadId);
                return Optional.empty();
            }
        }
    }

    /**
     * Runs the scoring chain for a known rule and persists the resulting feedback scores. Caller
     * guarantees the thread has trace ids.
     */
    private Mono<Void> scoreThread(TraceThreadToScoreLlmAsJudge message, ThreadTraces threadTraces,
            UUID threadModelId, String threadId, AutomationRuleEvaluator<?, ?> rule, Map<String, String> mdc) {
        var traceIds = threadTraces.ids();
        // OPIK-7454 — route before fetch. Size the whole thread with a cheap ClickHouse aggregate (sum
        // of span field lengths) that materializes no spans: a large thread is detected from this number
        // alone and takes the tools path (skeleton + per-trace ReadTool drill-down) without any bulk
        // fetch. Spans are fetched further down only on the inline path, where the thread is under the
        // threshold by construction.
        // Sizing is advisory, not a prerequisite — see spansSizeOrUnavailable. Degrading keeps the
        // evaluation alive on the unenriched inline route, matching the best-effort treatment the
        // attachment probe below already gets.
        var spansSizeMono = spansSizeOrUnavailable(traceIds, message.workspaceId(), message.userName(),
                threadId);
        // Monitoring recorder (OPIK-6994): one hidden evaluator trace per thread evaluation, with an
        // llm span per LLM round and tool spans for the agentic loop.
        // Resolved reactively because the project-name lookup is blocking.
        Mono<EvaluationRecorder> recorderMono = Mono.fromCallable(
                () -> onlineEvaluationRecorder.begin(
                        EvaluatedThread.builder()
                                .id(threadId)
                                .projectId(message.projectId())
                                .projectName(projectService.get(message.projectId(),
                                        message.workspaceId()).name())
                                .build(),
                        rule.getId(), rule.getName(), message.code().model().name(),
                        message.workspaceId(), message.userName()))
                .subscribeOn(Schedulers.boundedElastic())
                // Monitoring is best-effort: a project-name lookup failure (e.g. missing project) must
                // not abort the actual thread scoring, so degrade to NOOP instead of failing the zip.
                .onErrorResume(error -> {
                    log.warn("Failed to start online-evaluation monitoring for thread '{}', "
                            + "proceeding without it", threadId, error);
                    return Mono.just(EvaluationRecorder.NOOP);
                });

        // Check whether any trace in the thread has attachments — if so, force the agentic-tools
        // path regardless of context size (the judge needs get_attachment to fetch them). Best-effort:
        // a transient listing error returns false and falls back to the normal size-based routing.
        Mono<Boolean> hasAttachmentsMono = attachmentService
                .hasAnyAttachmentByEntityIds(EntityType.TRACE, traceIds)
                .onErrorReturn(false)
                .contextWrite(ctx -> ctx
                        .put(RequestContext.WORKSPACE_ID, message.workspaceId())
                        .put(RequestContext.USER_NAME, message.userName()));

        return Mono.zip(recorderMono, spansSizeMono, hasAttachmentsMono)
                .flatMap(tuple -> {
                    var recorder = tuple.getT1();
                    var spanBytes = tuple.getT2();
                    var hasAttachments = tuple.getT3();

                    // Estimate the inline prompt size (trace bodies + span content) to route. spanBytes
                    // comes from the cheap aggregate; the service adds the in-heap trace bodies.
                    //
                    // When the aggregate is unavailable, still estimate from the trace bodies with
                    // spanBytes 0 rather than assuming 0 tokens: the bodies are already in heap, so they
                    // cost nothing to measure, and a thread whose bodies alone clear the threshold must
                    // still route to tools. Assuming 0 would send exactly those full inline and overflow
                    // the context window. The estimate is a lower bound in this case, never an over-count.
                    var sizingUnavailable = spanBytes == SPAN_SIZE_UNAVAILABLE;
                    return readForScoring(message, threadId, threadTraces, sizingUnavailable ? 0L : spanBytes,
                            hasAttachments)
                            .flatMap(read -> {
                                if (read.traces().isEmpty()) {
                                    return skipEmptyThread(mdc, threadId, message.projectId());
                                }
                                return scoreRead(message, read, traceIds, sizingUnavailable, hasAttachments,
                                        threadModelId, threadId, rule, mdc, recorder);
                            });
                })
                .doOnNext(withMdc(mdc, loggedScores -> userFacingLogger
                        .info("Scores for threadId '{}' stored successfully:\n\n{}", threadId, loggedScores)))
                .doOnError(withMdc(mdc,
                        error -> logScoringFailure(userFacingLogger, "threadId", threadId, rule.getName(), error)))
                .then();
    }

    private Mono<Map<String, List<BigDecimal>>> scoreRead(TraceThreadToScoreLlmAsJudge message,
            ScoringRead read, Set<UUID> traceIds, boolean sizingUnavailable, boolean hasAttachments,
            UUID threadModelId, String threadId, AutomationRuleEvaluator<?, ?> rule, Map<String, String> mdc,
            EvaluationRecorder recorder) {
        var estimatedTokens = read.estimatedTokens();
        // Fetch spans only for the inline/enriched path: under the routing threshold and no
        // attachments (attachments force the tools path). Such a thread is small by
        // construction, so the fetch is bounded; the streaming byte-cap stays a backstop. The
        // tools path fetches nothing here — it drills per-trace via ReadTool on demand.
        var maxPreloadBytes = agenticToolsMaxPreloadBytes();
        // Skip the preload when sizing is unavailable: without a size we can't tell a small
        // thread from one that would blow the heap, and the aggregate failing is itself a
        // signal not to follow it with a bulk fetch.
        var fetchSpansForInline = !sizingUnavailable
                && estimatedTokens < onlineScoringConfig.getAgenticToolsThresholdTokens()
                && !hasAttachments;
        var spansMono = fetchSpansForInline
                ? agenticScoringService.preloadThreadSpansBounded(
                        spanService.getByTraceIds(traceIds), maxPreloadBytes)
                        .map(preload -> getSpansFromPreloadAndLogOverflow(preload, userFacingLogger,
                                threadId, mdc))
                        .contextWrite(ctx -> ctx
                                .put(RequestContext.WORKSPACE_ID, message.workspaceId())
                                .put(RequestContext.USER_NAME, message.userName()))
                : Mono.just(List.<Span>of());

        return spansMono.flatMap(spans -> recorder.monitor(
                evaluate(message, read, spans, hasAttachments, threadModelId,
                        threadId, rule, mdc, recorder))
                .flatMap(scores -> storeThreadScores(scores, threadId, message.userName(),
                        message.workspaceId())));
    }

    /**
     * A judge that can take the tools path reads the thread's ids first and its bodies later, only as far as routing
     * needs. One that can't renders the whole thread inline, so it loads the whole thread page by page.
     */
    private Mono<ThreadTraces> readThread(TraceThreadToScoreLlmAsJudge message, String threadId) {
        return Mono.defer(() -> readsIdsFirst(message)
                ? readThreadIds(message.projectId(), threadId)
                : loadWholeThread(message.projectId(), threadId));
    }

    /**
     * Runs before the rule and the thread model are checked, so a model that resolves to no provider must not fail
     * here: it can't take the tools path, and scoring reports it later, as for any thread.
     */
    private boolean readsIdsFirst(TraceThreadToScoreLlmAsJudge message) {
        var model = message.code().model();
        if (model == null) {
            return false;
        }
        try {
            return toolsEligible(model.name(), message.code().messages());
        } catch (BadRequestException exception) {
            return false;
        }
    }

    private Mono<ThreadTraces> readThreadIds(UUID projectId, String threadId) {
        return traceService.getTraceIdsByThreadId(projectId, threadId)
                .map(ids -> new ThreadTraces(ids, null));
    }

    private Mono<ThreadTraces> loadWholeThread(UUID projectId, String threadId) {
        return retrieveFullThreadContext(threadId, new AtomicReference<>(null), projectId)
                .sort(Comparator.comparing(Trace::id))
                .collectList()
                .map(traces -> new ThreadTraces(traces.stream().map(Trace::id).collect(Collectors.toSet()), traces));
    }

    private <T> Mono<T> skipEmptyThread(Map<String, String> mdc, String threadId, UUID projectId) {
        try (var logContext = wrapWithMdc(mdc)) {
            userFacingLogger.info("No traces found for threadId '{}' in projectId '{}'. Skipping scoring.",
                    threadId, projectId);
        }
        return Mono.empty();
    }

    /**
     * The traces the judge renders and the routing estimate. A thread loaded whole is only measured. Otherwise
     * attachments send it to the tools path, so it reads the skeleton; without them the bodies stream until the
     * inline budget is crossed, which is exactly when the estimate would reach the threshold, so every thread takes
     * the path it would take with the whole thread in heap. A trace deleted after the ids read is simply absent, so
     * the traces read can be fewer than the ids, or none.
     */
    private Mono<ScoringRead> readForScoring(TraceThreadToScoreLlmAsJudge message, String threadId,
            ThreadTraces threadTraces,
            long spanChars, boolean hasAttachments) {
        if (threadTraces.loaded() != null) {
            return Mono.just(measured(threadTraces.loaded(), spanChars));
        }
        var ids = threadTraces.ids().stream().sorted().toList();
        return hasAttachments
                ? readSkeleton(message.projectId(), threadId, ids,
                        agenticScoringService.estimateThreadContextTokens(List.of(), spanChars))
                : readBodiesOrSkeleton(message.projectId(), threadId, ids, spanChars);
    }

    /** The bodies when they fit under the routing threshold, otherwise the skeleton, estimated at the threshold. */
    private Mono<ScoringRead> readBodiesOrSkeleton(UUID projectId, String threadId, List<UUID> ids, long spanChars) {
        var thresholdTokens = onlineScoringConfig.getAgenticToolsThresholdTokens();
        var budgetChars = (long) thresholdTokens * onlineScoringConfig.getAgenticToolsCharsPerToken() - spanChars;
        return readWithinBudget(projectId, threadId, ids, budgetChars)
                .map(traces -> measured(traces, spanChars))
                .switchIfEmpty(Mono.defer(() -> readSkeleton(projectId, threadId, ids, thresholdTokens)));
    }

    private Mono<ScoringRead> readSkeleton(UUID projectId, String threadId, List<UUID> ids, int estimatedTokens) {
        return readTraces(projectId, threadId, ids, SKELETON_EXCLUDE)
                .map(traces -> new ScoringRead(traces, estimatedTokens, true));
    }

    private ScoringRead measured(List<Trace> traces, long spanChars) {
        return new ScoringRead(traces, agenticScoringService.estimateThreadContextTokens(traces, spanChars), false);
    }

    /** The guards {@link #shouldUseAgenticTools} applies besides size and attachments. */
    private boolean toolsEligible(String modelName, List<LlmAsJudgeMessage> templateMessages) {
        return providerSupportsTools(modelName) && templateSupportsTools(templateMessages);
    }

    /** The tools render path substitutes only string content, so a multimodal template stays inline. */
    private boolean templateSupportsTools(List<LlmAsJudgeMessage> templateMessages) {
        return !OnlineScoringEngine.hasMultimodalTemplate(templateMessages);
    }

    private boolean providerSupportsTools(String modelName) {
        return agenticScoringService.supportsToolCalling(llmProviderFactory.getLlmProvider(modelName));
    }

    /** Empty once the bodies reach {@code budgetChars}; the rest of the thread is never read. */
    private Mono<List<Trace>> readWithinBudget(UUID projectId, String threadId, List<UUID> ids, long budgetChars) {
        if (budgetChars <= 0) {
            return Mono.empty();
        }
        return searchByIds(projectId, threadId, ids, onlineScoringConfig.getThreadIdsFirstReadChunkSize(), BODY_EXCLUDE,
                true)
                .concatMap(this::measureBody)
                .scan((previous, next) -> next.after(previous))
                .takeUntil(read -> read.threadChars() >= budgetChars)
                .collectList()
                .filter(reads -> reads.isEmpty() || reads.getLast().threadChars() < budgetChars)
                .map(OnlineScoringTraceThreadLlmAsJudgeScorer::sortedTraces);
    }

    private Mono<ReadTrace> measureBody(Trace trace) {
        return Offload.cpu(() -> JsonUtils.getSerializedLength(trace.input())
                + JsonUtils.getSerializedLength(trace.output()))
                .map(length -> new ReadTrace(trace, length, length));
    }

    private static List<Trace> sortedTraces(List<ReadTrace> reads) {
        return reads.stream().map(ReadTrace::trace).sorted(Comparator.comparing(Trace::id)).toList();
    }

    private Mono<List<Trace>> readTraces(UUID projectId, String threadId, List<UUID> ids,
            Set<Trace.TraceField> exclude) {
        return searchByIds(projectId, threadId, ids, TRACE_PAGE_LIMIT, exclude, false)
                .sort(Comparator.comparing(Trace::id))
                .collectList();
    }

    /** {@code unbuffered} for a read that may cancel mid-chunk: no trace is mapped beyond the one that crossed. */
    private Flux<Trace> searchByIds(UUID projectId, String threadId, List<UUID> ids, int chunkSize,
            Set<Trace.TraceField> exclude, boolean unbuffered) {
        return Flux.fromIterable(Lists.partition(ids, chunkSize))
                .concatMap(chunk -> unbuffered
                        ? traceService.searchUnbuffered(chunk.size(), byIds(projectId, threadId, chunk, exclude))
                        : traceService.search(chunk.size(), byIds(projectId, threadId, chunk, exclude)));
    }

    /**
     * Filters on the thread as well, as the whole-thread read does: a trace moved to another thread keeps its id in
     * the ids read until the old row merges away.
     */
    private static TraceSearchCriteria byIds(UUID projectId, String threadId, List<UUID> ids,
            Set<Trace.TraceField> exclude) {
        return TraceSearchCriteria.builder()
                .projectId(projectId)
                .traceIds(Set.copyOf(ids))
                .filters(threadFilters(threadId))
                .exclude(exclude)
                .build();
    }

    /** {@code loaded} is the whole thread for a judge that can't take the tools path, otherwise null. */
    private record ThreadTraces(Set<UUID> ids, List<Trace> loaded) {
    }

    /** {@code skeleton} reads carry no bodies, so they can only be scored on the tools path. */
    private record ScoringRead(List<Trace> traces, int estimatedTokens, boolean skeleton) {
    }

    /**
     * {@code bodyChars} is this trace's serialized input and output; {@code threadChars} is the running total of the
     * thread read so far, this trace included.
     */
    private record ReadTrace(Trace trace, long bodyChars, long threadChars) {
        ReadTrace after(ReadTrace previous) {
            return new ReadTrace(trace, bodyChars, previous.threadChars() + bodyChars);
        }
    }

    /**
     * Builds and runs the LLM scoring chain for the thread. Routes through the agentic-tools
     * branch (skeleton + ReadTool/JqTool/SearchTool drill-down) when either the inline-rendered
     * thread would exceed the configured size threshold OR the thread has attachments (so the judge
     * can call get_attachment). Provider must support tool-calling and the template must be
     * text-only. Otherwise the inline path runs, rendering the enriched {{context}} shape.
     */
    private Mono<List<FeedbackScoreBatchItemThread>> evaluate(TraceThreadToScoreLlmAsJudge message,
            ScoringRead read, List<Span> spans, boolean hasAttachments,
            UUID threadModelId, String threadId, AutomationRuleEvaluator<?, ?> rule, Map<String, String> mdc,
            EvaluationRecorder recorder) {
        // One guard per thread evaluation; UNLIMITED when the rule sets no maxCostUsd. Charges every
        // LLM call (initial + tool rounds + wrap-up) and tells the tool loop when to start wrapping up.
        return BudgetGuard.load(message.code().maxCostUsd(), message.code().model().name(), llmProviderFactory,
                modelPriceService)
                .flatMap(costGuard -> evaluate(message, read, spans, hasAttachments,
                        threadModelId, threadId, rule, mdc, recorder, costGuard));
    }

    private Mono<List<FeedbackScoreBatchItemThread>> evaluate(TraceThreadToScoreLlmAsJudge message,
            ScoringRead read, List<Span> spans, boolean hasAttachments,
            UUID threadModelId, String threadId, AutomationRuleEvaluator<?, ?> rule, Map<String, String> mdc,
            EvaluationRecorder recorder, BudgetGuard costGuard) {
        // `spans` is empty on the tools path (nothing was fetched — the model drills per-trace via
        // ReadTool) and the bounded inline span list otherwise. `estimatedTokens` was computed up front
        // from the cheap size aggregate, so no spans are needed to size the routing decision.
        return Mono.fromCallable(
                () -> prepareEvaluation(message, read, spans, hasAttachments, threadId, rule,
                        mdc))
                .subscribeOn(Schedulers.parallel())
                .flatMap(prepared -> {
                    // Uniform structure with trace evals: prepare_evaluation span (fetched spans,
                    // size estimate, mode) before the first LLM round. The agentic flag also sets
                    // the parent trace's mode.
                    recorder.recordPreparation(spans.size(), prepared.estimatedTokens(), prepared.useTools());
                    return scoreTraceReactive(prepared.scoreRequest(), message, recorder, costGuard)
                            .doOnNext(withMdc(mdc, chatResponse -> {
                                if (userFacingLogger.isInfoEnabled()) {
                                    userFacingLogger.info("Received response for threadId '{}': '{}'",
                                            threadId, agenticScoringService.summarizeResponse(chatResponse));
                                }
                            }))
                            .flatMap(initialResponse -> prepared.useTools()
                                    ? handleToolCalls(initialResponse, prepared.scoreRequest(),
                                            prepared.structuredRequest(), message, mdc, recorder, costGuard)
                                    : Mono.just(initialResponse));
                })
                .map(chatResponse -> {
                    try (var logContext = wrapWithMdc(mdc)) {
                        Project project = projectService.get(message.projectId(), message.workspaceId());
                        if (costGuard.wasBudgetEnforced()) {
                            // Keyed on wasBudgetEnforced() (the loop's budget gate actually cut the run
                            // short), not shouldWrapUp() (mere spend >= limit): this warn claims the
                            // investigation was stopped, so it must not fire on the inline single-call path
                            // or a natural stop that only crossed spend. Same authoritative signal as the
                            // budget_exceeded trace tag flagged inside ToolCallLoop.
                            userFacingLogger.warn(
                                    "Spend budget of '{}' USD reached for threadId '{}' (spent '{}'); "
                                            + "stopped investigating and wrapped up with the scores gathered so far.",
                                    costGuard.limitUsd(), threadId, costGuard.spentUsd());
                        }
                        var parsed = OnlineScoringEngine.toFeedbackScores(chatResponse, message.code().schema());
                        OnlineScoringEngine.logSkippedNullScores(userFacingLogger, parsed, "threadId", threadId);
                        OnlineScoringEngine.logResponseIssues(userFacingLogger, parsed, "threadId", threadId);
                        return parsed.scores().stream()
                                .map(item -> FeedbackScoresMapper.INSTANCE.map(
                                        item.toBuilder()
                                                .id(threadModelId)
                                                .projectId(message.projectId())
                                                .projectName(project.name())
                                                .source(ScoreSource.ONLINE_SCORING)
                                                .build(),
                                        threadId))
                                .toList();
                    }
                });
    }

    /**
     * Sync preparation step — picks the path (inline vs agentic-tools) and builds the chat
     * request(s). Wrapped in {@code Mono.fromCallable} on {@code Schedulers.parallel()} by the
     * caller because the body is CPU-bound (prompt rendering / JSON serialization of the inline
     * context); no blocking I/O happens here. The size estimate is supplied by the caller (from the
     * cheap ClickHouse aggregate), so this step no longer serializes spans just to size the route.
     */
    private PreparedEvaluation prepareEvaluation(TraceThreadToScoreLlmAsJudge message, ScoringRead read,
            List<Span> spans, boolean hasAttachments, String threadId,
            AutomationRuleEvaluator<?, ?> rule, Map<String, String> mdc) {
        try (var logContext = wrapWithMdc(mdc)) {
            var traces = read.traces();
            var estimatedContextTokens = read.estimatedTokens();
            userFacingLogger.info("Evaluating threadId '{}' sampled by rule '{}'", threadId, rule.getName());

            String modelName = message.code().model().name();
            // estimatedContextTokens was derived up front from the cheap ClickHouse size aggregate.
            // shouldUseAgenticTools re-checks the size threshold, provider tool-support and template
            // modality; `spans` is used only to render the inline path (empty on the tools path).
            // A skeleton has no bodies to render inline, so it is scored with tools or not at all.
            if (read.skeleton() && !toolsEligible(modelName, message.code().messages())) {
                throw new IllegalStateException(
                        "Thread read for the tools path, but model '%s' can no longer take it, threadId '%s'"
                                .formatted(modelName, threadId));
            }
            boolean useTools = read.skeleton()
                    || shouldUseAgenticTools(estimatedContextTokens, hasAttachments, modelName,
                            threadId, message.code().messages());

            ChatRequest scoreRequest;
            ChatRequest structuredRequest;
            try {
                var strategy = llmProviderFactory.getStructuredOutputStrategy(modelName);
                if (useTools) {
                    // Tools path: skeleton + drill-down hint instead of full trace dump. The agent
                    // drills into specific traces via read(type=trace, id=X) — same lazy pattern
                    // the trace-level path uses. Spans for any one trace are fetched reactively in
                    // ReadTool.readTrace only when the model actually asks for that trace.
                    scoreRequest = OnlineScoringEngine.prepareThreadLlmRequestWithTools(
                            message.code(), traces, strategy, new RenderBudget(templateConfig.maxRenderedChars()));
                    // The post-tool-loop wrap-up uses the same structured-output strategy — for
                    // threads there is no separate InstructionStrategy variant, so the initial and
                    // wrap-up requests share a shape (modulo tool specs).
                    structuredRequest = scoreRequest;
                } else {
                    // Inline path: render {{context}} with the enriched per-assistant `spans`
                    // shape. When `spans` is empty the JSON is wire-identical to the legacy
                    // [{role, content}, ...] shape.
                    scoreRequest = OnlineScoringEngine.prepareThreadLlmRequest(message.code(), traces, strategy,
                            spans, new RenderBudget(templateConfig.maxRenderedChars()));
                    structuredRequest = scoreRequest;
                }
            } catch (Exception exception) {
                OnlineScoringEngine.logPreparingLlmRequestError(userFacingLogger, log, "threadId",
                        threadId, exception);
                throw exception;
            }

            if (useTools) {
                // REQUIRED on the first call only — same reasoning as the trace scorer: forces
                // ≥1 tool call before the model can answer from skeleton alone. Follow-up rounds
                // switch to AUTO so the wrap-up turn can emit JSON without invoking a tool.
                // Providers that reject a forced choice outright get AUTO here too — see
                // firstRoundToolChoice.
                scoreRequest = agenticScoringService.addToolSpecs(scoreRequest,
                        agenticScoringService.firstRoundToolChoice(llmProviderFactory.getLlmProvider(modelName),
                                message.code().model()));
            }

            // summarizeRequest is cheap (no per-message toString streaming). At INFO to mirror
            // the trace scorer's symmetric Evaluating / Sending / Received chain.
            userFacingLogger.info("Sending threadId '{}' to LLM: {}",
                    threadId, agenticScoringService.summarizeRequest(scoreRequest, modelName, useTools));
            return new PreparedEvaluation(scoreRequest, structuredRequest, useTools, estimatedContextTokens);
        }
    }

    /**
     * Routing decision for whether to attach tool specs + run the tool-call loop for a thread.
     * Requires at least one of:
     * <ul>
     *   <li>estimated thread context exceeds the configured token threshold, OR</li>
     *   <li>the thread has attachments (the judge needs get_attachment to fetch them)</li>
     * </ul>
     * Both cases also require the provider to support tool-calling and the template to be
     * text-only. Falls back to inline with a user-facing warn when those secondary guards fail.
     */
    boolean shouldUseAgenticTools(int estimatedContextTokens, boolean hasAttachments, String modelName,
            String threadId, List<LlmAsJudgeMessage> templateMessages) {
        boolean overSizeThreshold = estimatedContextTokens >= onlineScoringConfig.getAgenticToolsThresholdTokens();
        // Skip the provider lookup when neither trigger is met — most evaluations have neither large
        // contexts nor attachments.
        if (!overSizeThreshold && !hasAttachments) {
            return false;
        }
        if (!providerSupportsTools(modelName)) {
            userFacingLogger.warn(
                    "Thread has attachments or context exceeds '{}' tokens but provider for model '{}'"
                            + " does not support tool calling; falling back to inline path for threadId"
                            + " '{}' — may overflow context window.",
                    onlineScoringConfig.getAgenticToolsThresholdTokens(), modelName, threadId);
            return false;
        }
        // The thread agentic-tools render path only substitutes string content; multimodal
        // templates (image / audio / video parts alongside text) would otherwise hit the
        // safety throw in renderThreadMessagesWithReplacement and fail the evaluation.
        if (!templateSupportsTools(templateMessages)) {
            userFacingLogger.warn(
                    "Thread has attachments or context exceeds '{}' tokens but evaluator template has"
                            + " multimodal content; falling back to inline path for threadId '{}'"
                            + " — may overflow context window.",
                    onlineScoringConfig.getAgenticToolsThresholdTokens(), threadId);
            return false;
        }
        if (hasAttachments) {
            log.debug("Thread has attachments; switching to agentic-tools mode for threadId '{}'", threadId);
        } else {
            log.debug("Thread context exceeds '{}' tokens; switching to agentic-tools mode for threadId '{}'",
                    onlineScoringConfig.getAgenticToolsThresholdTokens(), threadId);
        }
        return true;
    }

    /**
     * Wraps the synchronous {@code ChatLanguageModel.chat} call in a Mono and schedules it on
     * {@link Schedulers#boundedElastic()} so the blocking Jersey-client I/O doesn't pin the
     * per-stream worker scheduler thread (OPIK-6308). Mirrors the trace scorer.
     */
    private Mono<ChatResponse> scoreTraceReactive(ChatRequest request, TraceThreadToScoreLlmAsJudge message,
            EvaluationRecorder recorder, BudgetGuard costGuard) {
        var call = Mono.fromCallable(() -> aiProxyService.scoreTrace(
                request, message.code().model(), message.workspaceId()))
                .subscribeOn(Schedulers.boundedElastic());
        return costGuard.track(recorder.recordLlmCall(request, call));
    }

    // Package-private for unit tests.
    Mono<ChatResponse> handleToolCalls(ChatResponse chatResponse, ChatRequest toolRequest,
            ChatRequest structuredRequest, TraceThreadToScoreLlmAsJudge message, Map<String, String> mdc,
            EvaluationRecorder recorder, BudgetGuard costGuard) {
        // Shared loop orchestration lives in AgenticScoringService; here we provide only the
        // thread-scoped context — no single active trace. ReadTool fetches any trace from the
        // thread on demand via the standard read(type=trace, id=X) path. GetTraceSpansTool
        // returns a redirect error on this context (see GetTraceSpansTool#execute).
        return agenticScoringService.runToolCallLoop(chatResponse, toolRequest, structuredRequest,
                () -> TraceToolContext.forThread(message.workspaceId(), message.userName(), message.projectId(),
                        onlineScoringConfig.getAgenticToolsMaxInjectedBytes()),
                request -> scoreTraceReactive(request, message, recorder, costGuard),
                costGuard,
                () -> message.code().model().name(), "threadId/ruleId=" + message.ruleId(), userFacingLogger, mdc,
                recorder);
    }

    private record PreparedEvaluation(ChatRequest scoreRequest, ChatRequest structuredRequest, boolean useTools,
            int estimatedTokens) {
    }
}
