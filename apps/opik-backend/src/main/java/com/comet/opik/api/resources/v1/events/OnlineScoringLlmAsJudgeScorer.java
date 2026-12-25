package com.comet.opik.api.resources.v1.events;

import com.comet.opik.api.FeedbackScoreItem.FeedbackScoreBatchItem;
import com.comet.opik.api.ScoreSource;
import com.comet.opik.api.Span;
import com.comet.opik.api.Trace;
import com.comet.opik.api.attachment.AttachmentInfo;
import com.comet.opik.api.evaluators.AutomationRuleEvaluatorType.Constants;
import com.comet.opik.api.evaluators.OnlineScoringStatus.Reason;
import com.comet.opik.api.events.TraceToScoreLlmAsJudge;
import com.comet.opik.api.resources.v1.events.tools.CompressionTier;
import com.comet.opik.api.resources.v1.events.tools.EntityRef;
import com.comet.opik.api.resources.v1.events.tools.EntityType;
import com.comet.opik.api.resources.v1.events.tools.TraceCompressor;
import com.comet.opik.api.resources.v1.events.tools.TraceToolContext;
import com.comet.opik.domain.AssertionEvaluation;
import com.comet.opik.domain.AssertionVerdictOrigin;
import com.comet.opik.domain.FeedbackScoreService;
import com.comet.opik.domain.SpanService;
import com.comet.opik.domain.TestSuiteAssertionCounterService;
import com.comet.opik.domain.TraceService;
import com.comet.opik.domain.WorkspaceNameService;
import com.comet.opik.domain.attachment.AttachmentService;
import com.comet.opik.domain.attachment.AttachmentUtils;
import com.comet.opik.domain.cost.ModelPriceService;
import com.comet.opik.domain.evaluation.EvaluationRecorder;
import com.comet.opik.domain.evaluation.OnlineEvaluationRecorder;
import com.comet.opik.domain.evaluators.OnlineScoringStatusService;
import com.comet.opik.domain.evaluators.UserLog;
import com.comet.opik.domain.llm.ChatCompletionService;
import com.comet.opik.domain.llm.LlmProviderFactory;
import com.comet.opik.domain.llm.structuredoutput.InstructionStrategy;
import com.comet.opik.domain.template.RenderBudget;
import com.comet.opik.infrastructure.OnlineScoringConfig;
import com.comet.opik.infrastructure.OpikConfiguration;
import com.comet.opik.infrastructure.ServiceTogglesConfig;
import com.comet.opik.infrastructure.TemplateConfig;
import com.comet.opik.infrastructure.auth.RequestContext;
import com.comet.opik.infrastructure.llm.decisions.DecisionModels;
import com.comet.opik.infrastructure.log.UserFacingLoggingFactory;
import com.comet.opik.utils.HttpStatusRetryability;
import com.comet.opik.utils.JsonUtils;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.google.common.hash.Hashing;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.output.FinishReason;
import io.opentelemetry.api.GlobalOpenTelemetry;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.metrics.LongCounter;
import jakarta.inject.Inject;
import jakarta.ws.rs.ClientErrorException;
import lombok.Builder;
import lombok.NonNull;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.collections4.CollectionUtils;
import org.apache.commons.lang3.StringUtils;
import org.redisson.api.RedissonReactiveClient;
import org.slf4j.Logger;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;
import ru.vyarus.dropwizard.guice.module.installer.feature.eager.EagerSingleton;
import ru.vyarus.dropwizard.guice.module.yaml.bind.Config;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static com.comet.opik.api.evaluators.AutomationRuleEvaluatorType.LLM_AS_JUDGE;
import static com.comet.opik.infrastructure.log.LogContextAware.withMdc;
import static com.comet.opik.infrastructure.log.LogContextAware.wrapWithMdc;

@EagerSingleton
@Slf4j
public class OnlineScoringLlmAsJudgeScorer extends OnlineScoringBaseScorer<TraceToScoreLlmAsJudge> {

    private static final String ONLINE_SCORING_NAMESPACE = "online_scoring";
    private static final AttributeKey<String> WORKSPACE_ID_KEY = AttributeKey.stringKey("workspace_id");
    private static final AttributeKey<String> WORKSPACE_NAME_KEY = AttributeKey.stringKey("workspace_name");
    private static final AttributeKey<String> PATH_KEY = AttributeKey.stringKey("path");
    private static final AttributeKey<String> TRIGGER_KEY = AttributeKey.stringKey("trigger");
    private static final int MAX_LOGGED_REJECTION_LENGTH = 512;

    private final ChatCompletionService aiProxyService;

    private final TemplateConfig templateConfig;
    private final Logger userFacingLogger;
    private final LlmProviderFactory llmProviderFactory;
    private final TestSuiteAssertionCounterService testSuiteAssertionCounterService;
    private final AgenticScoringService agenticScoringService;
    private final TraceCompressor traceCompressor;
    private final WorkspaceNameService workspaceNameService;
    private final OpikConfiguration opikConfiguration;
    private final ServiceTogglesConfig serviceTogglesConfig;
    private final OnlineEvaluationRecorder onlineEvaluationRecorder;
    private final AttachmentService attachmentService;
    private final DecisionScoringService decisionScoringService;
    private final OnlineScoringStatusService scoringStatusService;
    private final ModelPriceService modelPriceService;
    private final LongCounter routingDecisions;

    @Inject
    public OnlineScoringLlmAsJudgeScorer(@NonNull @Config("onlineScoring") OnlineScoringConfig config,
            @NonNull @Config("serviceToggles") ServiceTogglesConfig serviceTogglesConfig,
            @NonNull @Config("templates") TemplateConfig templateConfig,
            @NonNull RedissonReactiveClient redisson,
            @NonNull FeedbackScoreService feedbackScoreService,
            @NonNull ChatCompletionService aiProxyService,
            @NonNull TraceService traceService,
            @NonNull TestSuiteAssertionCounterService testSuiteAssertionCounterService,
            @NonNull LlmProviderFactory llmProviderFactory,
            @NonNull SpanService spanService,
            @NonNull AgenticScoringService agenticScoringService,
            @NonNull TraceCompressor traceCompressor,
            @NonNull WorkspaceNameService workspaceNameService,
            @NonNull OpikConfiguration opikConfiguration,
            @NonNull OnlineEvaluationRecorder onlineEvaluationRecorder,
            @NonNull AttachmentService attachmentService,
            @NonNull DecisionScoringService decisionScoringService,
            @NonNull OnlineScoringStatusService scoringStatusService,
            @NonNull ModelPriceService modelPriceService) {
        super(config, redisson, feedbackScoreService, traceService, spanService,
                LLM_AS_JUDGE, Constants.LLM_AS_JUDGE);
        this.templateConfig = templateConfig;
        this.modelPriceService = modelPriceService;
        this.aiProxyService = aiProxyService;
        this.userFacingLogger = UserFacingLoggingFactory.getLogger(OnlineScoringLlmAsJudgeScorer.class);
        this.llmProviderFactory = llmProviderFactory;
        this.testSuiteAssertionCounterService = testSuiteAssertionCounterService;
        this.agenticScoringService = agenticScoringService;
        this.traceCompressor = traceCompressor;
        this.workspaceNameService = workspaceNameService;
        this.opikConfiguration = opikConfiguration;
        this.serviceTogglesConfig = serviceTogglesConfig;
        this.onlineEvaluationRecorder = onlineEvaluationRecorder;
        this.attachmentService = attachmentService;
        this.decisionScoringService = decisionScoringService;
        this.scoringStatusService = scoringStatusService;
        this.routingDecisions = GlobalOpenTelemetry.getMeter(ONLINE_SCORING_NAMESPACE)
                .counterBuilder("online_scoring_agentic_routing_total")
                .setDescription("Agentic vs inline routing decisions per evaluation, by trigger and workspace")
                .build();
    }

    /**
     * Resolves the workspaceName for the post-scoring chain. Needed because
     * {@link com.comet.opik.domain.ExperimentService#finishExperiments(Set)} reads
     * {@code WORKSPACE_NAME} from the reactive context, but {@link TraceToScoreLlmAsJudge}
     * only carries {@code workspaceId}. {@link WorkspaceNameService#getWorkspaceName}
     * is {@code @Cacheable} keyed on workspaceId, so subsequent calls per workspace
     * are free. On lookup failure we fall back to {@code workspaceId} so the chain
     * still completes — finishing the experiment matters more than the name being pretty.
     */
    private String resolveWorkspaceName(String workspaceId) {
        try {
            return workspaceNameService.getWorkspaceName(workspaceId,
                    opikConfiguration.getAuthentication().getReactService().url());
        } catch (Exception e) {
            log.warn("Failed to resolve workspaceName for '{}', falling back to using workspace id. Error: {}",
                    workspaceId, e.getMessage());
            return workspaceId;
        }
    }

    @Override
    protected Mono<Void> doScore(TraceToScoreLlmAsJudge message) {
        // Overriding doScore (not processEvent) keeps the post-scoring step inside the chain the
        // base wraps with the processed-success counter, so a failure there is not counted as processed.
        return super.doScore(message)
                .then(finishAssertion(message));
    }

    private Mono<List<FeedbackScoreBatchItem>> judgeFallingBackToNextModel(TraceToScoreLlmAsJudge message,
            List<Span> spans, Map<String, String> mdc, EvaluationRecorder recorder) {
        return judge(message, spans, mdc, recorder)
                .onErrorResume(error -> isRejectedByProvider(error)
                        && CollectionUtils.isNotEmpty(message.judgeFallbackModels()),
                        error -> judgeWithNextModel(message, spans, mdc, (ClientErrorException) error));
    }

    private Mono<List<FeedbackScoreBatchItem>> judgeWithNextModel(TraceToScoreLlmAsJudge message, List<Span> spans,
            Map<String, String> mdc, ClientErrorException rejection) {
        var next = withNextJudgeModel(message);
        log.warn("Judge provider rejected the request, falling back to the next judge model: traceId='{}',"
                + " model='{}', nextModel='{}', status='{}', reason='{}'",
                message.trace().id(), message.llmAsJudgeCode().model().name(), next.llmAsJudgeCode().model().name(),
                rejection.getResponse().getStatus(),
                StringUtils.abbreviate(rejection.getMessage(), MAX_LOGGED_REJECTION_LENGTH));
        return judgeFallingBackToNextModel(next, spans, mdc, beginRecorder(next));
    }

    private static boolean isRejectedByProvider(Throwable error) {
        return error instanceof ClientErrorException clientError
                && HttpStatusRetryability.isPermanent(clientError.getResponse().getStatus());
    }

    private static TraceToScoreLlmAsJudge withNextJudgeModel(TraceToScoreLlmAsJudge message) {
        var fallbackModels = message.judgeFallbackModels();
        var code = message.llmAsJudgeCode();
        return message.toBuilder()
                .llmAsJudgeCode(code.toBuilder()
                        .model(code.model().toBuilder().name(fallbackModels.getFirst()).build())
                        .build())
                .judgeFallbackModels(fallbackModels.subList(1, fallbackModels.size()))
                .build();
    }

    private Mono<Void> finishAssertion(TraceToScoreLlmAsJudge message) {
        UUID experimentId = message.experimentId();
        if (experimentId == null) {
            return Mono.empty();
        }
        // Resolve workspaceName lazily on subscription. ExperimentService.finishExperiments
        // (reached via decrementAndFinishIfComplete when the assertion counter hits zero) reads
        // WORKSPACE_NAME from the reactive context; without it the post-scoring chain throws
        // NoSuchElementException, the message isn't ack'd, and Redis Streams retries the whole
        // scoring run — re-running the LLM and re-inserting assertion rows.
        return Mono.fromCallable(() -> resolveWorkspaceName(message.workspaceId()))
                .subscribeOn(Schedulers.boundedElastic())
                .flatMap(workspaceName -> testSuiteAssertionCounterService
                        .decrementAndFinishIfComplete(message.workspaceId(), experimentId)
                        .contextWrite(ctx -> ctx
                                .put(RequestContext.WORKSPACE_ID, message.workspaceId())
                                .put(RequestContext.WORKSPACE_NAME, workspaceName)
                                .put(RequestContext.USER_NAME, message.userName())));
    }

    @Override
    protected Mono<Void> onRetrying(TraceToScoreLlmAsJudge message, Throwable error, int deliveryCount,
            int maxDeliveries) {
        return scoringStatusService.recordRetrying(message.trace(), message.workspaceId(), message.ruleId(),
                isSuiteAssertion(message), OnlineScoringStatusService.reasonOf(error), deliveryCount, maxDeliveries);
    }

    // Without this, a suite assertion the judge never scored leaves its item with no result and the
    // assertion counter above zero, so the experiment stays "running" forever.
    @Override
    protected Mono<Void> onRetired(TraceToScoreLlmAsJudge message, Throwable error) {
        var recordFailed = scoringStatusService.recordFailed(message.trace(), message.workspaceId(),
                message.ruleId(), isSuiteAssertion(message), OnlineScoringStatusService.reasonOf(error));
        if (!isSuiteAssertion(message)) {
            return recordFailed;
        }
        var trace = message.trace();
        var reason = unevaluatedReason(message, error);
        var unevaluated = Optional.ofNullable(message.llmAsJudgeCode().schema()).orElse(List.of()).stream()
                .<FeedbackScoreBatchItem>map(assertion -> FeedbackScoreBatchItem.builder()
                        .id(trace.id())
                        .projectId(trace.projectId())
                        .projectName(trace.projectName())
                        .name(message.scoreNameMapping().getOrDefault(assertion.name(), assertion.name()))
                        .value(BigDecimal.ZERO)
                        .reason(reason)
                        .categoryName(message.categoryName())
                        .source(ScoreSource.ONLINE_SCORING)
                        .assertionEvaluation(AssertionEvaluation.builder()
                                .origin(AssertionVerdictOrigin.JUDGE_ERROR)
                                .context(message.evaluation())
                                .build())
                        .build())
                .toList();
        Mono<Void> storeUnevaluated = unevaluated.isEmpty()
                ? Mono.empty()
                : storeScores(unevaluated, trace, message.userName(), message.workspaceId()).then();
        return recordFailed.then(storeUnevaluated).then(finishAssertion(message));
    }

    /** Whatever the judge left unscored, a retry would leave unscored too, so the rule is done with the trace. */
    private Mono<Void> recordScoredOrSkipped(TraceToScoreLlmAsJudge message, List<FeedbackScoreBatchItem> scores) {
        var stored = scores.stream().map(FeedbackScoreBatchItem::name).collect(Collectors.toSet());
        boolean allScored = Optional.ofNullable(message.llmAsJudgeCode().schema()).orElse(List.of()).stream()
                .map(score -> message.scoreNameMapping().getOrDefault(score.name(), score.name()))
                .allMatch(stored::contains);
        return allScored
                ? scoringStatusService.clear(message.trace(), message.workspaceId(), message.ruleId())
                : scoringStatusService.recordSkipped(message.trace(), message.workspaceId(), message.ruleId(),
                        isSuiteAssertion(message), Reason.NO_SCORE);
    }

    private static boolean isSuiteAssertion(TraceToScoreLlmAsJudge message) {
        return TestSuiteAssertionSampler.SUITE_ASSERTION_CATEGORY.equals(message.categoryName());
    }

    private static String unevaluatedReason(TraceToScoreLlmAsJudge message, Throwable error) {
        var judgeModels = Stream.concat(Stream.of(message.llmAsJudgeCode().model().name()),
                Optional.ofNullable(message.judgeFallbackModels()).orElse(List.of()).stream())
                .collect(Collectors.joining(", "));
        return "Not evaluated: the LLM judge failed (judge models: %s). %s".formatted(judgeModels,
                StringUtils.defaultIfBlank(error.getMessage(), error.getClass().getSimpleName()));
    }

    @Override
    protected Mono<Void> score(@NonNull TraceToScoreLlmAsJudge message) {
        var trace = message.trace();
        log.info("Message received with traceId '{}', userName '{}', to be scored in '{}'",
                trace.id(), message.userName(), message.llmAsJudgeCode().model().name());

        var mdc = Map.of(
                UserLog.MARKER, UserLog.AUTOMATION_RULE_EVALUATOR.name(),
                UserLog.WORKSPACE_ID, message.workspaceId(),
                UserLog.TRACE_ID, trace.id().toString(),
                UserLog.RULE_ID, message.ruleId().toString());

        // Spans are fetched here, in the reactive chain, only when they'll actually be consumed
        // downstream — either to pre-seed the agentic-tools cache (provider supports tools) OR to
        // substitute into a {{spans}} template variable on the inline path (sentinel: any variable
        // mapped to the bare string "spans"). Skip the I/O otherwise. Keeping the fetch reactive and out of
        // evaluate() avoids the .block() pattern that pinned a workersScheduler thread for the
        // upstream wait (OPIK-6308).
        Mono<List<Span>> spansMono = shouldFetchSpans(message)
                ? spanService.getByTraceIds(Set.of(trace.id()))
                        .collectList()
                        .contextWrite(ctx -> ctx
                                .put(RequestContext.WORKSPACE_ID, message.workspaceId())
                                .put(RequestContext.USER_NAME, message.userName()))
                : Mono.just(List.of());

        EvaluationRecorder recorder = beginRecorder(message);

        // A failed span fetch still finalizes the first attempt's monitoring trace, but it is not a judge
        // rejection, so it must not reach the fallback.
        return spansMono.materialize()
                .flatMap(fetched -> fetched.hasError()
                        ? recorder.<FeedbackScoreBatchItem>monitor(Mono.error(fetched.getThrowable()))
                        : judgeFallingBackToNextModel(message, fetched.get(), mdc, recorder))
                .defaultIfEmpty(List.of())
                // Nothing to store when the evaluation was skipped or yielded no readable score; the skip or the
                // response issues were already logged, so don't follow them with a success line.
                .flatMap(scores -> (scores.isEmpty()
                        ? Mono.<Void>empty()
                        : storeScores(scores, trace, message.userName(), message.workspaceId())
                                .doOnNext(withMdc(mdc, loggedScores -> userFacingLogger.info(
                                        "Scores for traceId '{}' stored successfully:\n\n{}", trace.id(),
                                        loggedScores)))
                                .then())
                        .then(recordScoredOrSkipped(message, scores)))
                .doOnError(withMdc(mdc,
                        error -> logScoringFailure(userFacingLogger, "traceId", trace.id(), message.ruleName(), error)))
                .then();
    }

    // Monitoring recorder for the evaluation loop (OPIK-6994): one hidden source=evaluator trace per
    // evaluation, one llm span per LLM round.
    private EvaluationRecorder beginRecorder(TraceToScoreLlmAsJudge message) {
        return onlineEvaluationRecorder.begin(message.trace(), message.ruleId(), message.ruleName(),
                message.llmAsJudgeCode().model().name(), message.workspaceId(), message.userName());
    }

    private Mono<List<FeedbackScoreBatchItem>> judge(TraceToScoreLlmAsJudge message, List<Span> spans,
            Map<String, String> mdc, EvaluationRecorder recorder) {
        // Decisions models have no chat, tools or structured output: one Decisions API call answers every score, so
        // they skip the chat judge's agentic routing. Rule validation keeps {{trace}} out of their prompts.
        boolean decisionModel = DecisionModels.isDecisionsRule(message.llmAsJudgeCode().model());
        return recorder.monitor(decisionModel
                ? evaluateWithDecisionModel(message, spans, mdc, recorder)
                : evaluateWithChatModel(message, spans, mdc, recorder));
    }

    /**
     * Scores with a chat judge. The {@code {{trace}}} variable is the declarative agentic trigger: it injects the
     * trace structure (trace id, span ids, attachment file_names) into the prompt so the judge can call
     * get_attachment with real ids instead of guessing.
     */
    private Mono<List<FeedbackScoreBatchItem>> evaluateWithChatModel(TraceToScoreLlmAsJudge message,
            List<Span> spans, Map<String, String> mdc, EvaluationRecorder recorder) {
        boolean referencesTrace = OnlineScoringEngine.templateReferencesTraceStructure(
                message.llmAsJudgeCode().messages(),
                message.llmAsJudgeCode().variables(),
                message.promptType());
        if (!referencesTrace) {
            return evaluate(message, spans, null, null, false, mdc, recorder);
        }
        return buildTraceStructure(message.trace(), spans, message)
                .flatMap(structure -> evaluate(message, spans, structure.envelopeJson(), structure.fullJson(), true,
                        mdc, recorder));
    }

    /**
     * Builds the {@code {{trace}}} structure injected into the prompt: the trace+spans content
     * (compressed via {@link TraceCompressor#compress} — the same path the {@code read} tool uses)
     * enriched with attachment {@code file_name}s at both levels — the trace's own attachments on the
     * trace node and each span's attachments on its {@code span_tree} / {@code spans[]} entry — wrapped
     * in a small id envelope ({@code trace_id} + {@code tier} + {@code data}). So the judge can call
     * {@code get_attachment} with the correct {@code (type, id, file_name)} for any attachment in the
     * trace, whether it lives on the trace or on one of its spans.
     *
     * <p>Trace-level attachment metadata isn't carried on the {@link Trace} object, and per-span
     * metadata isn't on the {@link Span} objects, so both are fetched: the trace's own via a
     * race-tolerant single lookup, and the spans' via a race-tolerant batched lookup. Both tolerate the
     * attachment-upload race (an attachment may not be persisted yet when scoring is enqueued) and
     * degrade to no attachments on a listing failure rather than blocking scoring.
     */
    private Mono<TraceStructure> buildTraceStructure(Trace trace, List<Span> spans, TraceToScoreLlmAsJudge message) {
        Mono<List<AttachmentInfo>> traceColdFetch = attachmentService
                .getAttachmentInfoByEntity(trace.id(), com.comet.opik.api.attachment.EntityType.TRACE,
                        trace.projectId())
                .contextWrite(ctx -> ctx
                        .put(RequestContext.WORKSPACE_ID, message.workspaceId())
                        .put(RequestContext.USER_NAME, message.userName()));
        // Trace's own attachments: race-tolerant (may not be uploaded yet), gated on the trace body
        // referencing an attachment.
        Mono<List<AttachmentInfo>> traceAttachmentsMono = agenticScoringService.listAttachmentsToleratingUploadRace(
                traceColdFetch, message.workspaceId(), trace.id(),
                trace.input(), trace.output(), trace.metadata());

        return Mono.zip(gatherSpanAttachments(trace, spans, message), traceAttachmentsMono)
                // buildFullJson + compress(FULL) is the most CPU-/GC-expensive part of routing (a
                // valueToTree of the trace + all its spans, plus a deepCopy for the enrich pass). The
                // zip above emits on the R2DBC/attachment scheduler thread that ran the attachment
                // lookups, so hop this serialization onto Schedulers.parallel() — mirroring evaluate()'s
                // prep hop — to avoid taxing the DB scheduler on the {{trace}} path.
                .flatMap(tuple -> Mono.fromCallable(() -> {
                    // Built once here and threaded downstream to prepareEvaluation (size estimate) and
                    // the tool-cache pre-seed, so the {{trace}} path serializes {trace, spans} a single
                    // time. compress() deep-copies before mutating (FULL/MEDIUM), so this node stays
                    // pristine and is safe to reuse.
                    JsonNode fullJson = traceCompressor.buildFullJson(trace, spans);
                    // Enrich with BOTH per-span and trace-level attachments so the judge can fetch any of them.
                    var compressed = traceCompressor.compress(fullJson, trace, spans, CompressionTier.FULL,
                            tuple.getT1(), tuple.getT2());
                    // compress() is id-agnostic; add the id envelope on top here, mirroring ReadTool.
                    ObjectNode envelope = JsonUtils.getMapper().createObjectNode();
                    envelope.put("trace_id", trace.id() != null ? trace.id().toString() : null);
                    envelope.put("tier", compressed.tier().name());
                    envelope.set("data", compressed.payload());
                    return TraceStructure.builder()
                            .envelopeJson(envelope.toString())
                            .fullJson(fullJson)
                            .build();
                }).subscribeOn(Schedulers.parallel()));
    }

    /**
     * Lists attachments for all of the trace's spans in one batched, upload-race-tolerant lookup, grouped
     * by span id. Spans whose body references an attachment drive a bounded retry until that attachment is
     * persisted and visible (so the injected {@code {{trace}}} payload isn't missing span-level
     * {@code file_name}s when scoring is enqueued immediately on trace create/update); transient
     * auto-stripped copies are dropped per span when a persistent copy exists. See
     * {@link AgenticScoringService#listSpanAttachmentsToleratingUploadRace}.
     */
    private Mono<Map<UUID, List<AttachmentInfo>>> gatherSpanAttachments(
            Trace trace, List<Span> spans, TraceToScoreLlmAsJudge message) {
        Set<UUID> spanIds = spans.stream()
                .map(Span::id)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        if (spanIds.isEmpty()) {
            return Mono.just(Map.of());
        }
        // Per-span set of attachment filenames referenced in that span's body. Used both to drive the
        // upload-race retry (spans expecting an attachment = non-empty set) and to keep referenced
        // auto-stripped copies when grouping (see AgenticScoringService#preferPersistentAttachments).
        Map<UUID, Set<String>> referencedNamesBySpan = spans.stream()
                .filter(span -> span.id() != null)
                .collect(Collectors.toMap(Span::id,
                        span -> AttachmentUtils.collectAttachmentReferences(
                                JsonUtils.getMapper(), span.input(), span.output(), span.metadata()),
                        (a, b) -> a));
        Set<UUID> spanIdsExpectingAttachment = referencedNamesBySpan.entrySet().stream()
                .filter(entry -> !entry.getValue().isEmpty())
                .map(Map.Entry::getKey)
                .collect(Collectors.toSet());
        Mono<List<AttachmentInfo>> coldBatchedFetch = attachmentService
                .getAttachmentInfoByEntityIds(com.comet.opik.api.attachment.EntityType.SPAN, spanIds)
                .contextWrite(ctx -> ctx
                        .put(RequestContext.WORKSPACE_ID, message.workspaceId())
                        .put(RequestContext.USER_NAME, message.userName()));
        return agenticScoringService.listSpanAttachmentsToleratingUploadRace(
                coldBatchedFetch, message.workspaceId(), trace.id(), spanIdsExpectingAttachment,
                referencedNamesBySpan);
    }

    private Mono<List<FeedbackScoreBatchItem>> evaluate(TraceToScoreLlmAsJudge message, List<Span> spans,
            String traceStructureJson, JsonNode prebuiltFullJson, boolean referencesTrace, Map<String, String> mdc,
            EvaluationRecorder recorder) {
        // One guard per trace evaluation; UNLIMITED when the rule sets no maxCostUsd. Charges every
        // LLM call (initial + tool rounds + wrap-up) and tells the tool loop when to start wrapping up.
        return BudgetGuard.load(message.llmAsJudgeCode().maxCostUsd(), message.llmAsJudgeCode().model().name(),
                llmProviderFactory, modelPriceService)
                .flatMap(costGuard -> evaluate(message, spans, traceStructureJson, prebuiltFullJson, referencesTrace,
                        mdc, recorder, costGuard));
    }

    private Mono<List<FeedbackScoreBatchItem>> evaluate(TraceToScoreLlmAsJudge message, List<Span> spans,
            String traceStructureJson, JsonNode prebuiltFullJson, boolean referencesTrace, Map<String, String> mdc,
            EvaluationRecorder recorder, BudgetGuard costGuard) {
        var trace = message.trace();
        // Sync prep is CPU-bound (JSON serialization for the size estimate + prompt rendering)
        // — schedule on Schedulers.parallel() so we don't tax the R2DBC scheduler that emits
        // the spans fetch upstream, and don't pin a workersScheduler thread on the inline path.
        // MDC is applied inside prepareEvaluation via try-with-resources; reactive operators
        // below re-apply MDC via withMdc() because they may run on a different thread than the
        // boundedElastic worker that emitted the chat response.
        return Mono.fromCallable(
                () -> prepareEvaluation(message, spans, traceStructureJson, prebuiltFullJson, referencesTrace, mdc))
                .subscribeOn(Schedulers.parallel())
                .flatMap(prepared -> {
                    // Record the upfront retrieval + context assembly (span fetch, size estimate, mode
                    // decision) as a preparation span before the first LLM round; the agentic flag also
                    // sets the parent trace's mode.
                    recorder.recordPreparation(spans.size(), prepared.estimatedTokens(), prepared.useTools());
                    return scoreTraceReactive(prepared.scoreRequest(), message, recorder, costGuard)
                            .doOnNext(withMdc(mdc, chatResponse -> {
                                if (userFacingLogger.isInfoEnabled()) {
                                    userFacingLogger.info("Received response for traceId '{}': '{}'",
                                            trace.id(), agenticScoringService.summarizeResponse(chatResponse));
                                }
                            }))
                            .flatMap(initialResponse -> prepared.useTools()
                                    ? handleToolCalls(initialResponse, prepared.scoreRequest(),
                                            prepared.structuredRequest(), message, spans, prepared.fullJson(), mdc,
                                            recorder, costGuard)
                                    : Mono.just(initialResponse))
                            .map(response -> Map.entry(response, prepared.useTools()));
                })
                .map(result -> {
                    var chatResponse = result.getKey();
                    try (var logContext = wrapWithMdc(mdc)) {
                        if (costGuard.wasBudgetEnforced()) {
                            // Keyed on wasBudgetEnforced() (the loop's budget gate actually cut the run
                            // short), not shouldWrapUp() (mere spend >= limit): this warn claims the
                            // investigation was stopped, so it must not fire on the inline single-call path
                            // or a natural stop that only crossed spend. Same authoritative signal as the
                            // budget_exceeded trace tag flagged inside ToolCallLoop.
                            userFacingLogger.warn(
                                    "Spend budget of '{}' USD reached for traceId '{}' (spent '{}'); "
                                            + "stopped investigating and wrapped up with the scores gathered so far.",
                                    costGuard.limitUsd(), trace.id(), costGuard.spentUsd());
                        }
                        // Re-keyed before logging so the rule's logs name the score the user configured, not
                        // the internal assertion_N key. Empty mapping (regular online scoring) is a no-op.
                        var parsed = OnlineScoringEngine
                                .toFeedbackScores(chatResponse, message.llmAsJudgeCode().schema())
                                .withUserFacingNames(message.scoreNameMapping());
                        OnlineScoringEngine.logSkippedNullScores(userFacingLogger, parsed, "traceId", trace.id());
                        OnlineScoringEngine.logResponseIssues(userFacingLogger, parsed, "traceId", trace.id());
                        var scores = toTraceScores(parsed, message);
                        if (message.evaluation() == null || costGuard.wasBudgetEnforced()
                                || !strictVerdicts(chatResponse, message)) {
                            return scores;
                        }
                        return withEvaluatedProvenance(scores, message,
                                evaluationFingerprint(message, chatResponse, result.getValue()));
                    }
                });
    }

    /**
     * Scores with a decisions model: the rendered prompt is the state and each score is a yes/no question,
     * all answered by one call (see {@link DecisionScoringService}). Skipped with a user-facing warning when no
     * Boolean score is left or the trace doesn't fit the model's context.
     */
    private Mono<List<FeedbackScoreBatchItem>> evaluateWithDecisionModel(TraceToScoreLlmAsJudge message,
            List<Span> spans, Map<String, String> mdc, EvaluationRecorder recorder) {
        var trace = message.trace();
        var code = message.llmAsJudgeCode();
        // A null from the callable (skipped evaluation) completes empty; it still emits an empty list so the
        // monitoring recorder finalizes the evaluation, and score() stores nothing for it.
        return Mono.fromCallable(() -> {
            try (var _ = wrapWithMdc(mdc)) {
                userFacingLogger.info("Evaluating with decision model traceId '{}' sampled by rule '{}'", trace.id(),
                        message.ruleName());
                var request = decisionScoringService.buildRequest(code.model().name(),
                        OnlineScoringEngine.renderTraceMessages(code, trace, message.promptType(), spans, null,
                                new RenderBudget(templateConfig.maxRenderedChars())),
                        code.schema());
                // Test-suite assertions key their scores as assertion_N; log the names the user configured.
                var unsupported = DecisionScoringService.unsupportedScoreNames(code.schema()).stream()
                        .map(name -> message.scoreNameMapping().getOrDefault(name, name))
                        .toList();
                if (!unsupported.isEmpty()) {
                    userFacingLogger.warn("Skipped non-Boolean scores, decisions models only answer yes/no questions,"
                            + " traceId '{}', scores '{}'", trace.id(), unsupported);
                }
                if (request.questions().isEmpty()) {
                    return null;
                }
                int estimatedTokens = DecisionScoringService.estimateTokens(request,
                        onlineScoringConfig.getAgenticToolsCharsPerToken());
                recorder.recordPreparation(spans.size(), estimatedTokens, false);
                if (DecisionScoringService.exceedsContext(code.model().name(), estimatedTokens)) {
                    userFacingLogger.warn("Skipped evaluation, the prompt is too large for the decision model,"
                            + " traceId '{}', model '{}', estimated tokens '{}', limit '{}'", trace.id(),
                            code.model().name(),
                            estimatedTokens, DecisionScoringService.maxContextTokens(code.model().name()));
                    return null;
                }
                userFacingLogger.info("Sending traceId '{}' to decision model '{}' with '{}' questions", trace.id(),
                        code.model().name(), request.questions().size());
                return request;
            }
        })
                .subscribeOn(Schedulers.parallel())
                .flatMap(request -> decisionScoringService
                        .decide(request, message.workspaceId(), recorder)
                        .map(response -> {
                            try (var _ = wrapWithMdc(mdc)) {
                                userFacingLogger.info("Received response from decision model for traceId '{}': '{}'",
                                        trace.id(), DecisionScoringService.summarize(response, code.schema()));
                                var parsed = DecisionScoringService.toFeedbackScores(response, code.schema())
                                        .withUserFacingNames(message.scoreNameMapping());
                                OnlineScoringEngine.logResponseIssues(userFacingLogger, parsed, "traceId",
                                        trace.id());
                                var scores = toTraceScores(parsed, message);
                                if (message.evaluation() == null || scores.size() != code.schema().size()
                                        || response.answers() == null
                                        || !response.answers().keySet().equals(request.questions().keySet())
                                        || StringUtils.isBlank(response.model())) {
                                    return scores;
                                }
                                var provider = DecisionModels.find(request.model()).orElseThrow().provider();
                                return withEvaluatedProvenance(scores, message, fingerprint(List.of(
                                        "test-suite-decisions-v1",
                                        code,
                                        message.promptType(),
                                        provider,
                                        response.model(),
                                        Objects.toString(response.provider(), ""),
                                        DecisionScoringService.TRUE_THRESHOLD)));
                            }
                        }))
                .defaultIfEmpty(List.of());
    }

    private static List<FeedbackScoreBatchItem> withEvaluatedProvenance(List<FeedbackScoreBatchItem> scores,
            TraceToScoreLlmAsJudge message, String fingerprint) {
        var provenance = AssertionEvaluation.builder()
                .origin(AssertionVerdictOrigin.EVALUATED)
                .context(message.evaluation())
                .fingerprint(fingerprint)
                .build();
        return scores.stream()
                .map(score -> (FeedbackScoreBatchItem) score.toBuilder().assertionEvaluation(provenance).build())
                .toList();
    }

    private static boolean strictVerdicts(ChatResponse response, TraceToScoreLlmAsJudge message) {
        String text = response.aiMessage().text();
        if (text == null || response.finishReason() != FinishReason.STOP) {
            return false;
        }
        String json = OnlineScoringEngine.extractJson(text, true);
        if (json == null) {
            return false;
        }
        try (var parser = JsonUtils.createParser(json)) {
            parser.enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION);
            JsonNode result = parser.readValueAsTree();
            return result != null && result.isObject() && parser.nextToken() == null
                    && result.size() == message.llmAsJudgeCode().schema().size()
                    && message.llmAsJudgeCode().schema().stream()
                            .allMatch(assertion -> result.path(assertion.name()).path("score").isBoolean());
        } catch (IOException | UncheckedIOException e) {
            return false;
        }
    }

    private String evaluationFingerprint(TraceToScoreLlmAsJudge message, ChatResponse response, boolean tools) {
        var model = llmProviderFactory.getResolvedModelInfo(message.llmAsJudgeCode().model().name());
        var configuration = List.of(
                "test-suite-chat-v1",
                message.llmAsJudgeCode(),
                message.promptType(),
                model.actualModel(),
                model.provider(),
                Objects.toString(response.modelName(), ""),
                llmProviderFactory.getStructuredOutputStrategy(message.llmAsJudgeCode().model().name())
                        .getClass().getName(),
                tools,
                onlineScoringConfig.getMaxPromptFieldChars(),
                onlineScoringConfig.getAgenticToolsMaxInjectedBytes());
        return fingerprint(configuration);
    }

    private static String fingerprint(List<?> configuration) {
        return Hashing.sha256()
                .hashString(JsonUtils.writeValueAsString(canonical(JsonUtils.valueToTree(configuration))),
                        StandardCharsets.UTF_8)
                .toString();
    }

    private static Object canonical(JsonNode value) {
        if (value.isObject()) {
            var sorted = new TreeMap<String, Object>();
            value.properties().forEach(entry -> sorted.put(entry.getKey(), canonical(entry.getValue())));
            return sorted;
        }
        if (value.isArray()) {
            var elements = new ArrayList<>();
            value.forEach(element -> elements.add(canonical(element)));
            return elements;
        }
        return value;
    }

    private static List<FeedbackScoreBatchItem> toTraceScores(OnlineScoringEngine.ParsedFeedbackScores parsed,
            TraceToScoreLlmAsJudge message) {
        var trace = message.trace();
        return parsed.scores().stream()
                .map(item -> (FeedbackScoreBatchItem) item.toBuilder()
                        .categoryName(message.categoryName())
                        .id(trace.id())
                        .projectId(trace.projectId())
                        .projectName(trace.projectName())
                        .build())
                .toList();
    }

    private PreparedEvaluation prepareEvaluation(TraceToScoreLlmAsJudge message, List<Span> spans,
            String traceStructureJson, JsonNode prebuiltFullJson, boolean referencesTrace, Map<String, String> mdc) {
        var trace = message.trace();
        // Logging tags for the rule + trace; covers every userFacingLogger call in this sync prep.
        try (var logContext = wrapWithMdc(mdc)) {
            userFacingLogger.info("Evaluating traceId '{}' sampled by rule '{}'", trace.id(), message.ruleName());

            // Spans were fetched reactively in score() and threaded through, so handleToolCalls
            // can seed the read-tool cache without a second query. estimateTraceContextTokens
            // works on the {trace, spans} composite — small trace with huge spans still trips
            // the size-based agentic-tools branch.
            //
            // The full JSON is serialized ONCE: on the {{trace}} path buildTraceStructure already
            // built it and threads it in here (prebuiltFullJson); otherwise we build it now for the
            // size estimate. If useTools resolves true, handleToolCalls reuses this same JsonNode to
            // pre-seed the cache instead of rebuilding — saving a full trace+spans serialization on
            // every big-trace run (the most CPU-/GC-expensive part of routing).
            String modelName = message.llmAsJudgeCode().model().name();
            JsonNode fullJson = prebuiltFullJson != null
                    ? prebuiltFullJson
                    : traceCompressor.buildFullJson(trace, spans);
            int estimatedContextTokens = agenticScoringService.estimateTokensFromJson(
                    fullJson, onlineScoringConfig.getAgenticToolsCharsPerToken());
            boolean useTools = shouldUseAgenticTools(message, estimatedContextTokens, modelName,
                    referencesTrace);

            ChatRequest scoreRequest;
            ChatRequest structuredRequest;
            try {
                if (useTools) {
                    // Tools path: cap variable substitutions so huge trace input/output JSON doesn't
                    // pre-load context. The agent has read/jq tools to drill in on demand. Drill-hint
                    // points the model at MEDIUM tier (path-truncated, structurally complete) and jq
                    // for path-targeted lookups — never tier=FULL, which can blow context on huge
                    // traces. ReadTool will silently downgrade tier=FULL anyway, but this avoids a
                    // wasted round.
                    String drillDownHint = ("call read(type=trace, id=%s, tier=MEDIUM) for full structure"
                            + " with per-string truncation hints, or jq(type=trace, id=%s,"
                            + " expression='<path>') for a specific section")
                            .formatted(trace.id(), trace.id());
                    // One render, one budget: both requests carry the same messages.
                    var renderedMessages = OnlineScoringEngine.renderCappedTraceMessages(
                            message.llmAsJudgeCode(), trace, message.promptType(),
                            onlineScoringConfig.getMaxPromptFieldChars(), drillDownHint, spans, traceStructureJson,
                            new RenderBudget(templateConfig.maxRenderedChars()));
                    scoreRequest = OnlineScoringEngine.buildChatRequest(renderedMessages,
                            message.llmAsJudgeCode().schema(),
                            InstructionStrategy.forProvider(llmProviderFactory.getLlmProvider(modelName)));
                    // The post-tool-loop wrap-up must use the provider-native structured-output
                    // strategy (e.g. response_format=json_schema on OpenAI). InstructionStrategy
                    // is a soft prompt and Anthropic in particular often returns conversational
                    // prose at the wrap-up turn ("Now let me check..."), which then fails JSON
                    // parsing in toFeedbackScores and yields zero scores.
                    structuredRequest = OnlineScoringEngine.buildChatRequest(renderedMessages,
                            message.llmAsJudgeCode().schema(),
                            llmProviderFactory.getStructuredOutputStrategy(modelName));
                } else if (referencesTrace) {
                    // Inline fallback for a {{trace}} rule on a non-tool-calling provider: the structure was
                    // built at FULL tier for the (unavailable) tools path, and there are no read/jq tools to
                    // drill in here, so cap the substitutions to bound the context window — otherwise a large
                    // trace would inject uncapped and could overflow the model's context. No drill-down hint:
                    // the model can't act on one, so over-cap values are simply truncated.
                    scoreRequest = OnlineScoringEngine.prepareLlmRequest(
                            message.llmAsJudgeCode(), trace,
                            llmProviderFactory.getStructuredOutputStrategy(modelName),
                            message.promptType(), onlineScoringConfig.getMaxPromptFieldChars(), INLINE_TRUNCATION_HINT,
                            spans,
                            traceStructureJson, new RenderBudget(templateConfig.maxRenderedChars()));
                    structuredRequest = scoreRequest;
                } else {
                    scoreRequest = OnlineScoringEngine.prepareLlmRequest(
                            message.llmAsJudgeCode(), trace,
                            llmProviderFactory.getStructuredOutputStrategy(modelName),
                            message.promptType(), spans, traceStructureJson,
                            new RenderBudget(templateConfig.maxRenderedChars()));
                    structuredRequest = scoreRequest;
                }
            } catch (Exception exception) {
                OnlineScoringEngine.logPreparingLlmRequestError(userFacingLogger, log, "traceId",
                        trace.id(), exception);
                throw exception;
            }

            if (useTools) {
                // REQUIRED on the FIRST call only: forces ≥1 tool call before the model can
                // emit an answer. OpenAI judges with tool_choice=AUTO consistently skip the
                // tool loop and answer from visible context, even with explicit "you MUST
                // call tools first" guidance in the system prompt — see SupportedJudgeProvider
                // for the empirical asymmetry. Follow-up rounds in handleToolCalls switch to
                // AUTO so the model can decide when it has enough info to stop investigating;
                // a uniform REQUIRED would loop forever because the wrap-up turn would also
                // be forced to call a tool. Providers that reject a forced choice outright get
                // AUTO here too — see firstRoundToolChoice.
                scoreRequest = agenticScoringService.addToolSpecs(scoreRequest,
                        agenticScoringService.firstRoundToolChoice(llmProviderFactory.getLlmProvider(modelName),
                                message.llmAsJudgeCode().model()));
            }

            // summarizeRequest is cheap (no per-message toString streaming since the chars-count
            // field was removed). At INFO so operators watching their rule's UI logs see a
            // matching "Sending" line between "Evaluating" and "Received response".
            userFacingLogger.info("Sending traceId '{}' to LLM: {}",
                    trace.id(), agenticScoringService.summarizeRequest(scoreRequest,
                            message.llmAsJudgeCode().model().name(), useTools));

            // fullJson is only useful downstream on the agentic-tools path (handleToolCalls
            // pre-seeds it into the tool cache). On the inline path we discard it — we already
            // paid for the build to compute the size estimate; skipping the carry avoids
            // holding a potentially-multi-MB JsonNode on the chain for an evaluation that
            // doesn't consume it.
            return new PreparedEvaluation(scoreRequest, structuredRequest, useTools,
                    useTools ? fullJson : null, estimatedContextTokens);
        }
    }

    /**
     * Wraps the synchronous {@code ChatLanguageModel.chat} call in a Mono and schedules it
     * on {@link Schedulers#boundedElastic()} so the blocking Jersey-client I/O doesn't
     * pin the per-stream worker scheduler thread (OPIK-6308).
     */
    private Mono<ChatResponse> scoreTraceReactive(ChatRequest request, TraceToScoreLlmAsJudge message,
            EvaluationRecorder recorder, BudgetGuard costGuard) {
        var call = Mono.fromCallable(() -> aiProxyService.scoreTrace(
                request, message.llmAsJudgeCode().model(), message.workspaceId()))
                .subscribeOn(Schedulers.boundedElastic());
        return costGuard.track(recorder.recordLlmCall(request, call));
    }

    /**
     * Routing decision for whether to fetch the trace's spans before running the LLM call.
     * Spans are needed in two cases:
     * <ul>
     *   <li>The provider supports tool-calling, so the agentic-tools path is possible — spans
     *       pre-seed the read-tool cache so the in-loop {@code get_trace_spans} call doesn't
     *       redo the fetch.
     *   <li>The inline prompt template references {@code {{spans}}} or {@code {{trace}}} — see
     *       {@link OnlineScoringEngine#templateReferencesSpans} for both opt-in shapes
     *       (sentinel-valued variable AND implicit template reference).
     * </ul>
     *
     * <p><strong>Deliberately broader than {@link #shouldUseAgenticTools}</strong>, which also weighs
     * the experimentId branch ({@link LlmAsJudgeToolsMode#shouldUseTools}), the size threshold and
     * {@code {{trace}}}. Those cannot be consulted here: the size estimate is computed <em>from</em> the
     * fetched spans, so the pre-fetch necessarily precedes the routing decision it feeds. Narrowing this
     * gate to the experimentId branch would starve the two triggers that depend on the estimate — a trace
     * over the token threshold would take the tools path with an unseeded read-tool cache.
     *
     * <p>This gates the {@code spanService.getByTraceIds} I/O only, not the substitution:
     * {@link OnlineScoringEngine#injectSpansIntoReplacements} runs unconditionally inside
     * {@code prepareLlmRequest}, so a trace whose spans were not fetched renders {@code {{spans}}}
     * as the empty JSON array {@code []} rather than leaking the bare sentinel word {@code spans}
     * through {@code toReplacements}' literal-value fallback.
     */
    // Package-private for unit tests.
    boolean shouldFetchSpans(TraceToScoreLlmAsJudge message) {
        String modelName = message.llmAsJudgeCode().model().name();
        // Decisions models never take the agentic path, so only the template can need spans.
        boolean agenticToolsPathPossible = !DecisionModels.isDecisionsRule(message.llmAsJudgeCode().model())
                && agenticScoringService.supportsToolCalling(llmProviderFactory.getLlmProvider(modelName));
        boolean templateNeedsSpans = OnlineScoringEngine.templateReferencesSpans(
                message.llmAsJudgeCode().messages(),
                message.llmAsJudgeCode().variables(),
                message.promptType())
                || OnlineScoringEngine.templateReferencesTraceStructure(
                        message.llmAsJudgeCode().messages(),
                        message.llmAsJudgeCode().variables(),
                        message.promptType());
        return agenticToolsPathPossible || templateNeedsSpans;
    }

    /**
     * Routing decision for whether to attach tool specs + run the tool-call loop. Tools fire
     * when ANY of (a) the experimentId-driven branch applies (test-suite assertion), (b) the
     * context is above the size threshold, or (c) the prompt references the {@code {{trace}}}
     * skeleton variable — AND the provider supports tool-calling.
     * Without the provider check, a non-tool-calling model (Ollama / Custom / OpikFree) selected
     * via {@code test_suite_model} metadata would crash inside the LangChain4j chat call when the
     * request carries {@code toolSpecifications}.
     *
     * <p>When a path wants tools but the provider can't handle them, we fall back to the inline
     * path with a user-facing warn — surfacing the misconfiguration loudly is better than the
     * silent crash the old code produced.
     *
     * <p>Side-effects: emits user-facing diagnostic logs whenever the decision is non-trivial,
     * so operators can correlate the routing with the trace.
     */
    // Package-private for unit tests.
    boolean shouldUseAgenticTools(TraceToScoreLlmAsJudge message, int estimatedContextTokens, String modelName,
            boolean referencesTrace) {
        boolean experimentIdPath = LlmAsJudgeToolsMode.shouldUseTools(message);
        boolean providerSupportsTools = agenticScoringService.supportsToolCalling(
                llmProviderFactory.getLlmProvider(modelName));
        boolean overSizeThreshold = estimatedContextTokens >= onlineScoringConfig
                .getAgenticToolsThresholdTokens();
        // The {{trace}} variable forces the agentic-tools path regardless of context size: the prompt
        // carries the trace skeleton (ids + attachment file_names) and the judge uses get_attachment /
        // read to drill in.
        boolean wantsTools = experimentIdPath || overSizeThreshold || referencesTrace;
        boolean useTools = wantsTools && providerSupportsTools;

        if (experimentIdPath && !providerSupportsTools) {
            userFacingLogger.warn(
                    "Test-suite assertion for traceId '{}' selected model '{}' which does not support tool"
                            + " calling; falling back to inline path — assertions that depend on tool-driven"
                            + " span inspection won't work for this model. Pick a tool-calling provider"
                            + " (OpenAI / Anthropic / Gemini / OpenRouter / Vertex / Bedrock) for the rule.",
                    message.trace().id(), modelName);
        } else if (!experimentIdPath && overSizeThreshold && !providerSupportsTools) {
            userFacingLogger.warn(
                    "Trace context exceeds '{}' tokens but provider for model '{}' does not support tool"
                            + " calling; falling back to inline path — may overflow context window.",
                    onlineScoringConfig.getAgenticToolsThresholdTokens(), modelName);
        } else if (!experimentIdPath && overSizeThreshold && useTools) {
            userFacingLogger.info(
                    "Trace context exceeds '{}' tokens; switching to agentic-tools mode for traceId '{}'",
                    onlineScoringConfig.getAgenticToolsThresholdTokens(), message.trace().id());
        } else if (!experimentIdPath && !overSizeThreshold && referencesTrace && !providerSupportsTools) {
            // Surface to the user: their prompt references {{trace}} (so they expect tool-driven
            // inspection of the trace skeleton / attachments) but the chosen model's provider can't
            // call tools — an actionable misconfiguration, unlike the purely-internal routing
            // decisions which stay on the internal log.
            userFacingLogger.warn(
                    "Trace '{}' rule references {{trace}} but provider for model '{}' does not support tool"
                            + " calling; falling back to inline path — the judge cannot inspect the trace"
                            + " skeleton or load attachments. Pick a tool-calling provider"
                            + " (OpenAI / Anthropic / Gemini / OpenRouter / Vertex / Bedrock).",
                    message.trace().id(), modelName);
        } else if (!experimentIdPath && !overSizeThreshold && referencesTrace && useTools) {
            log.debug("Agentic tools routing: rule references {{trace}}; switching to agentic-tools mode."
                    + " traceId='{}'", message.trace().id());
        }

        recordRoutingDecision(message, useTools, experimentIdPath, overSizeThreshold, referencesTrace);
        return useTools;
    }

    private void recordRoutingDecision(TraceToScoreLlmAsJudge message, boolean useTools,
            boolean experimentIdPath, boolean overSizeThreshold, boolean traceVariablePath) {
        String path = useTools ? "agentic" : "inline";
        String trigger = "none";
        if (useTools) {
            if (experimentIdPath) {
                trigger = "experiment_id";
            } else if (overSizeThreshold) {
                trigger = "size_threshold";
            } else if (traceVariablePath) {
                trigger = "trace_variable";
            } else {
                trigger = "attachments";
            }
        }
        String wsId = message.workspaceId();
        String wsName = StringUtils.defaultIfBlank(message.workspaceName(), wsId);
        routingDecisions.add(1, Attributes.of(
                PATH_KEY, path,
                TRIGGER_KEY, trigger,
                WORKSPACE_ID_KEY, wsId,
                WORKSPACE_NAME_KEY, wsName));
    }

    // Package-private for unit tests.
    Mono<ChatResponse> handleToolCalls(ChatResponse chatResponse, ChatRequest toolRequest,
            ChatRequest structuredRequest, TraceToScoreLlmAsJudge message, List<Span> spans,
            JsonNode fullJson, Map<String, String> mdc, EvaluationRecorder recorder, BudgetGuard costGuard) {
        var trace = message.trace();
        // Shared loop orchestration lives in the base scorer; here we provide only the trace-specific
        // context seeding. The cache is pre-seeded with the JSON prepareEvaluation already built for the
        // size estimate (saves a rebuild on big traces); fall back to rebuilding when the caller didn't
        // supply one (e.g. unit tests that call handleToolCalls directly).
        return agenticScoringService.runToolCallLoop(chatResponse, toolRequest, structuredRequest,
                () -> {
                    var ctx = TraceToolContext.forActiveTrace(trace, spans, message.workspaceId(),
                            message.userName(), onlineScoringConfig.getAgenticToolsMaxInjectedBytes());
                    ctx.cache(new EntityRef(EntityType.TRACE, trace.id().toString()),
                            fullJson != null ? fullJson : traceCompressor.buildFullJson(trace, spans));
                    return ctx;
                },
                request -> scoreTraceReactive(request, message, recorder, costGuard),
                costGuard,
                () -> message.llmAsJudgeCode().model().name(), trace.id().toString(), userFacingLogger, mdc,
                recorder);
    }

    /**
     * Carry from {@link #prepareEvaluation} to {@link #evaluate}. {@code fullJson} is the
     * pre-built {@code {trace, spans}} JSON used both for the size estimate and (when
     * {@code useTools} is true) for pre-seeding the tool context's cache — null on the
     * inline path so we don't hold a multi-MB JsonNode for evaluations that won't consume it.
     */
    private record PreparedEvaluation(ChatRequest scoreRequest, ChatRequest structuredRequest, boolean useTools,
            JsonNode fullJson, int estimatedTokens) {
    }

    /**
     * Carry from {@link #buildTraceStructure} to {@link #evaluate} on the {@code {{trace}}} path.
     * {@code envelopeJson} is the rendered structure injected into the prompt; {@code fullJson} is the
     * {@code {trace, spans}} composite built alongside it, threaded down so {@link #prepareEvaluation}
     * reuses it for the size estimate / tool-cache pre-seed instead of serializing the trace again.
     */
    @Builder(toBuilder = true)
    private record TraceStructure(@NonNull String envelopeJson, @NonNull JsonNode fullJson) {
    }

}
