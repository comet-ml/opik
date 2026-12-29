package com.comet.opik.api.resources.v1.events;

import com.comet.opik.api.PromptType;
import com.comet.opik.api.Span;
import com.comet.opik.api.attachment.AttachmentInfo;
import com.comet.opik.api.events.SpanToScoreLlmAsJudge;
import com.comet.opik.api.resources.v1.events.tools.AttachmentSummaries;
import com.comet.opik.api.resources.v1.events.tools.EntityRef;
import com.comet.opik.api.resources.v1.events.tools.EntityType;
import com.comet.opik.api.resources.v1.events.tools.TraceToolContext;
import com.comet.opik.domain.FeedbackScoreService;
import com.comet.opik.domain.SpanService;
import com.comet.opik.domain.TraceService;
import com.comet.opik.domain.attachment.AttachmentService;
import com.comet.opik.domain.evaluation.EvaluationRecorder;
import com.comet.opik.domain.evaluation.OnlineEvaluationRecorder;
import com.comet.opik.domain.evaluators.UserLog;
import com.comet.opik.domain.llm.ChatCompletionService;
import com.comet.opik.domain.llm.LlmProviderFactory;
import com.comet.opik.domain.llm.structuredoutput.InstructionStrategy;
import com.comet.opik.domain.template.RenderBudget;
import com.comet.opik.infrastructure.OnlineScoringConfig;
import com.comet.opik.infrastructure.ServiceTogglesConfig;
import com.comet.opik.infrastructure.TemplateConfig;
import com.comet.opik.infrastructure.auth.RequestContext;
import com.comet.opik.infrastructure.llm.decisions.DecisionModels;
import com.comet.opik.infrastructure.llm.decisions.DecisionsRequest;
import com.comet.opik.infrastructure.log.UserFacingLoggingFactory;
import com.comet.opik.utils.JsonUtils;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import jakarta.inject.Inject;
import lombok.Builder;
import lombok.NonNull;
import lombok.extern.slf4j.Slf4j;
import org.redisson.api.RedissonReactiveClient;
import org.slf4j.Logger;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;
import ru.vyarus.dropwizard.guice.module.installer.feature.eager.EagerSingleton;
import ru.vyarus.dropwizard.guice.module.yaml.bind.Config;

import java.util.List;
import java.util.Map;

import static com.comet.opik.api.FeedbackScoreItem.FeedbackScoreBatchItem;
import static com.comet.opik.api.evaluators.AutomationRuleEvaluatorType.Constants;
import static com.comet.opik.api.evaluators.AutomationRuleEvaluatorType.SPAN_LLM_AS_JUDGE;
import static com.comet.opik.infrastructure.log.LogContextAware.withMdc;
import static com.comet.opik.infrastructure.log.LogContextAware.wrapWithMdc;

/**
 * This service listens to a Redis stream for Spans to be scored in a LLM provider. It renders the
 * evaluator's message templates with values from the Span and prepares the structured-output schema.
 *
 * <p>By default scoring is inline (template variables substituted, one LLM call). When a rule's prompt
 * references the {@code {{span}}} structure variable (and the provider supports tool-calling), the
 * scorer instead injects a compact span structure (span id + the span's own attachment
 * {@code file_name}s) and runs the agentic tool loop, so the judge can call
 * {@code get_attachment(type=span, ...)} / {@code read} / {@code jq} to load and inspect the span's
 * attachments. Span-level analogue of the {@code {{trace}}} path in {@link OnlineScoringLlmAsJudgeScorer}.
 */
@EagerSingleton
@Slf4j
public class OnlineScoringSpanLlmAsJudgeScorer extends OnlineScoringBaseScorer<SpanToScoreLlmAsJudge> {

    private final ServiceTogglesConfig serviceTogglesConfig;

    private final TemplateConfig templateConfig;
    private final ChatCompletionService aiProxyService;
    private final Logger userFacingLogger;
    private final LlmProviderFactory llmProviderFactory;
    private final AgenticScoringService agenticScoringService;
    private final AttachmentService attachmentService;
    private final OnlineEvaluationRecorder onlineEvaluationRecorder;
    private final DecisionScoringService decisionScoringService;

    @Inject
    public OnlineScoringSpanLlmAsJudgeScorer(@NonNull @Config("onlineScoring") OnlineScoringConfig config,
            @NonNull @Config("serviceToggles") ServiceTogglesConfig serviceTogglesConfig,
            @NonNull @Config("templates") TemplateConfig templateConfig,
            @NonNull RedissonReactiveClient redisson,
            @NonNull FeedbackScoreService feedbackScoreService,
            @NonNull ChatCompletionService aiProxyService,
            @NonNull TraceService traceService,
            @NonNull SpanService spanService,
            @NonNull LlmProviderFactory llmProviderFactory,
            @NonNull AgenticScoringService agenticScoringService,
            @NonNull AttachmentService attachmentService,
            @NonNull OnlineEvaluationRecorder onlineEvaluationRecorder,
            @NonNull DecisionScoringService decisionScoringService) {
        super(config, redisson, feedbackScoreService, traceService, spanService, SPAN_LLM_AS_JUDGE,
                Constants.SPAN_LLM_AS_JUDGE);
        this.templateConfig = templateConfig;
        this.serviceTogglesConfig = serviceTogglesConfig;
        this.aiProxyService = aiProxyService;
        this.userFacingLogger = UserFacingLoggingFactory.getLogger(OnlineScoringSpanLlmAsJudgeScorer.class);
        this.llmProviderFactory = llmProviderFactory;
        this.agenticScoringService = agenticScoringService;
        this.attachmentService = attachmentService;
        this.onlineEvaluationRecorder = onlineEvaluationRecorder;
        this.decisionScoringService = decisionScoringService;
    }

    @Override
    public void start() {
        if (serviceTogglesConfig.isSpanLlmAsJudgeEnabled()) {
            super.start();
        } else {
            log.info("Online Scoring Span LLM as Judge consumer won't start as it is disabled");
        }
    }

    /**
     * Use AI Proxy to score the span and store it as a FeedbackScore.
     * If the evaluator has multiple score definitions, it calls the LLM once per score definition.
     *
     * @param message a Redis message with the Span to score with an Evaluator code, workspace and username.
     */
    @Override
    protected Mono<Void> score(@NonNull SpanToScoreLlmAsJudge message) {
        return withinFreeModelLimit(aiProxyService, message.llmAsJudgeCode().model().name(), message.workspaceId(),
                message.ruleId(), userFacingLogger, Mono.defer(() -> judgeWithinLimit(message)));
    }

    private Mono<Void> judgeWithinLimit(SpanToScoreLlmAsJudge message) {
        var span = message.span();
        log.info("Message received with spanId '{}', userName '{}', to be scored in '{}'",
                span.id(), message.userName(), message.llmAsJudgeCode().model().name());

        var mdc = Map.of(
                UserLog.MARKER, UserLog.AUTOMATION_RULE_EVALUATOR.name(),
                UserLog.WORKSPACE_ID, message.workspaceId(),
                UserLog.SPAN_ID, span.id().toString(),
                UserLog.RULE_ID, message.ruleId().toString());

        // Monitoring recorder (OPIK-6994): one hidden source=evaluator trace per span evaluation with an
        // llm span for the scoring call.
        EvaluationRecorder recorder = onlineEvaluationRecorder.begin(span,
                message.ruleId(), message.ruleName(), message.llmAsJudgeCode().model().name(),
                message.workspaceId(), message.userName());

        // Decisions models have no chat, tools or structured output: one Decisions API call answers every score.
        // Rule validation keeps {{span}} out of their prompts.
        Mono<List<FeedbackScoreBatchItem>> scoresMono = DecisionModels.isDecisionsRule(
                message.llmAsJudgeCode().model())
                        ? evaluateWithDecisionModel(message, mdc, recorder)
                        : evaluateWithChatModel(message, mdc, recorder);

        return recorder.monitor(scoresMono)
                // Nothing to store when the evaluation was skipped or yielded no readable score; the skip or the
                // response issues were already logged, so don't follow them with a success line.
                .filter(scores -> !scores.isEmpty())
                .flatMap(scores -> storeSpanScores(scores, span, message.userName(), message.workspaceId()))
                .doOnNext(withMdc(mdc, loggedScores -> userFacingLogger
                        .info("Scores for spanId '{}' stored successfully:\n\n{}", span.id(), loggedScores)))
                .doOnError(withMdc(mdc,
                        error -> logScoringFailure(userFacingLogger, "spanId", span.id(), message.ruleName(), error)))
                .then();
    }

    /**
     * Scores with a chat judge. The {@code {{span}}} variable is the declarative agentic trigger: it builds the real
     * span structure (span id + attachment file_names) and, when the provider supports tools, runs the agentic loop
     * so the judge can call get_attachment.
     */
    private Mono<List<FeedbackScoreBatchItem>> evaluateWithChatModel(SpanToScoreLlmAsJudge message,
            Map<String, String> mdc, EvaluationRecorder recorder) {
        boolean referencesSpan = OnlineScoringEngine.templateReferencesSpanStructure(
                message.llmAsJudgeCode().messages(),
                message.llmAsJudgeCode().variables(),
                PromptType.MUSTACHE);
        if (!referencesSpan) {
            return evaluate(message, null, false, mdc, recorder);
        }
        return buildSpanStructure(message.span(), message)
                .flatMap(structure -> evaluate(message, structure, true, mdc, recorder));
    }

    /**
     * Builds the {@code {{span}}} structure injected into the prompt: a small envelope
     * ({@code span_id} + the span's own {@code attachments} list + {@code data} = the span JSON) so the
     * judge has the real span id and attachment {@code file_name}s inline and can call
     * {@code get_attachment(type=span, id=<span_id>, file_name=...)} with correct values. The attachment
     * metadata isn't carried on the {@link Span} object, so it's fetched via a single best-effort lookup
     * — a listing failure degrades to no attachments rather than blocking scoring.
     */
    private Mono<String> buildSpanStructure(Span span, SpanToScoreLlmAsJudge message) {
        return fetchSpanAttachments(span, message)
                .map(spanAttachments -> {
                    ObjectNode envelope = JsonUtils.getMapper().createObjectNode();
                    envelope.put("span_id", span.id() != null ? span.id().toString() : null);
                    envelope.set("attachments", AttachmentSummaries.toJsonArray(spanAttachments));
                    envelope.set("data", JsonUtils.getMapper().valueToTree(span));
                    return envelope.toString();
                });
    }

    /**
     * Lists the span's own attachments, tolerating the upload race via
     * {@link AgenticScoringService#listAttachmentsToleratingUploadRace} (gated on the span body
     * referencing an attachment).
     */
    private Mono<List<AttachmentInfo>> fetchSpanAttachments(Span span, SpanToScoreLlmAsJudge message) {
        Mono<List<AttachmentInfo>> fetch = attachmentService
                .getAttachmentInfoByEntity(span.id(), com.comet.opik.api.attachment.EntityType.SPAN,
                        span.projectId())
                .contextWrite(ctx -> ctx
                        .put(RequestContext.WORKSPACE_ID, message.workspaceId())
                        .put(RequestContext.USER_NAME, message.userName()));
        return agenticScoringService.listAttachmentsToleratingUploadRace(fetch, message.workspaceId(), span.id(),
                span.input(), span.output(), span.metadata());
    }

    private Mono<List<FeedbackScoreBatchItem>> evaluate(SpanToScoreLlmAsJudge message,
            String spanStructureJson, boolean referencesSpan, Map<String, String> mdc,
            EvaluationRecorder recorder) {
        var span = message.span();
        // Sync prep (prompt rendering) is CPU-bound — schedule on Schedulers.parallel() so we don't tax
        // the R2DBC scheduler that emits the attachment fetch upstream. MDC is re-applied via withMdc()
        // on the reactive operators below because they may run on a different thread.
        return Mono.fromCallable(() -> prepareEvaluation(message, spanStructureJson, referencesSpan, mdc))
                .subscribeOn(Schedulers.parallel())
                .flatMap(prepared -> {
                    // No span-fetch or token estimate on the span path; record the mode decision so the
                    // parent monitoring trace still reflects agentic vs inline.
                    recorder.recordPreparation(0, 0, prepared.useTools());
                    return scoreSpanReactive(prepared.scoreRequest(), message, recorder)
                            .doOnNext(withMdc(mdc, chatResponse -> {
                                if (userFacingLogger.isInfoEnabled()) {
                                    userFacingLogger.info("Received response for spanId '{}': '{}'",
                                            span.id(), agenticScoringService.summarizeResponse(chatResponse));
                                }
                            }))
                            .flatMap(initialResponse -> prepared.useTools()
                                    ? handleToolCalls(initialResponse, prepared.scoreRequest(),
                                            prepared.structuredRequest(), message, mdc, recorder)
                                    : Mono.just(initialResponse));
                })
                .map(chatResponse -> {
                    try (var logContext = wrapWithMdc(mdc)) {
                        var parsed = OnlineScoringEngine.toFeedbackScores(chatResponse,
                                message.llmAsJudgeCode().schema());
                        OnlineScoringEngine.logSkippedNullScores(userFacingLogger, parsed, "spanId", span.id());
                        OnlineScoringEngine.logResponseIssues(userFacingLogger, parsed, "spanId", span.id());
                        return toSpanScores(parsed, span);
                    }
                });
    }

    /**
     * Scores with a decisions model: the rendered prompt is the state, and each score is a yes/no question,
     * all answered by one call (see {@link DecisionScoringService}). Skipped with a user-facing warning when no
     * Boolean score is left or the span doesn't fit the model's context.
     */
    private Mono<List<FeedbackScoreBatchItem>> evaluateWithDecisionModel(SpanToScoreLlmAsJudge message,
            Map<String, String> mdc, EvaluationRecorder recorder) {
        var span = message.span();
        var code = message.llmAsJudgeCode();
        // A null from the callable (skipped evaluation) completes empty; it still emits an empty list so the
        // monitoring recorder finalizes the evaluation, and score() stores nothing for it.
        return Mono.<DecisionsRequest>fromCallable(() -> {
            try (var _ = wrapWithMdc(mdc)) {
                userFacingLogger.info("Evaluating with decision model spanId '{}' sampled by rule '{}'", span.id(),
                        message.ruleName());
                var request = decisionScoringService.buildRequest(code.model().name(),
                        OnlineScoringEngine.renderMessages(code.messages(), code.variables(), span,
                                new RenderBudget(templateConfig.maxRenderedChars())),
                        code.schema());
                var unsupported = DecisionScoringService.unsupportedScoreNames(code.schema());
                if (!unsupported.isEmpty()) {
                    userFacingLogger.warn("Skipped non-Boolean scores, decisions models only answer yes/no questions,"
                            + " spanId '{}', scores '{}'", span.id(), unsupported);
                }
                if (request.questions().isEmpty()) {
                    return null;
                }
                int estimatedTokens = DecisionScoringService.estimateTokens(request,
                        onlineScoringConfig.getAgenticToolsCharsPerToken());
                recorder.recordPreparation(0, estimatedTokens, false);
                if (DecisionScoringService.exceedsContext(code.model().name(), estimatedTokens)) {
                    userFacingLogger.warn("Skipped evaluation, the prompt is too large for the decision model,"
                            + " spanId '{}', model '{}', estimated tokens '{}', limit '{}'", span.id(),
                            code.model().name(),
                            estimatedTokens, DecisionScoringService.maxContextTokens(code.model().name()));
                    return null;
                }
                userFacingLogger.info("Sending spanId '{}' to decision model '{}' with '{}' questions", span.id(),
                        code.model().name(), request.questions().size());
                return request;
            }
        })
                .subscribeOn(Schedulers.parallel())
                .flatMap(request -> decisionScoringService
                        .decide(request, message.workspaceId(), recorder)
                        .map(response -> {
                            try (var _ = wrapWithMdc(mdc)) {
                                userFacingLogger.info("Received response from decision model for spanId '{}': '{}'",
                                        span.id(), DecisionScoringService.summarize(response, code.schema()));
                                var parsed = DecisionScoringService.toFeedbackScores(response, code.schema());
                                OnlineScoringEngine.logResponseIssues(userFacingLogger, parsed, "spanId",
                                        span.id());
                                return toSpanScores(parsed, span);
                            }
                        }))
                .defaultIfEmpty(List.of());
    }

    private static List<FeedbackScoreBatchItem> toSpanScores(OnlineScoringEngine.ParsedFeedbackScores parsed,
            Span span) {
        return parsed.scores().stream()
                .map(item -> (FeedbackScoreBatchItem) item.toBuilder()
                        .id(span.id())
                        .projectId(span.projectId())
                        .projectName(span.projectName())
                        .build())
                .toList();
    }

    private PreparedEvaluation prepareEvaluation(SpanToScoreLlmAsJudge message, String spanStructureJson,
            boolean referencesSpan, Map<String, String> mdc) {
        var span = message.span();
        try (var logContext = wrapWithMdc(mdc)) {
            userFacingLogger.info("Evaluating spanId '{}' sampled by rule '{}'", span.id(), message.ruleName());

            String modelName = message.llmAsJudgeCode().model().name();
            boolean providerSupportsTools = agenticScoringService.supportsToolCalling(
                    llmProviderFactory.getLlmProvider(modelName));
            // Tools require the {{span}} trigger AND a tool-calling provider. The {{span}} substitution
            // itself is independent of tools — see the inline branch below.
            boolean useTools = referencesSpan && providerSupportsTools;

            if (referencesSpan && !providerSupportsTools) {
                // Actionable misconfiguration: the prompt references {{span}} (so the user expects
                // tool-driven inspection / attachment loading) but the chosen model's provider can't
                // call tools. We still inject the structure inline so the judge at least sees the ids.
                userFacingLogger.warn(
                        "Span '{}' rule references {{span}} but provider for model '{}' does not support tool"
                                + " calling; falling back to inline path — the judge cannot load attachments."
                                + " Pick a tool-calling provider (OpenAI / Anthropic / Gemini / OpenRouter /"
                                + " Vertex / Bedrock).",
                        span.id(), modelName);
            }

            LlmRequests requests;
            try {
                if (useTools) {
                    requests = buildToolCallingRequests(message, span, modelName, spanStructureJson);
                } else if (referencesSpan) {
                    requests = buildInlineStructureRequests(message, span, modelName, spanStructureJson);
                } else {
                    requests = buildPlainRequests(message, span, modelName);
                }
            } catch (Exception exception) {
                OnlineScoringEngine.logPreparingLlmRequestError(userFacingLogger, log, "spanId", span.id(),
                        exception);
                throw exception;
            }

            userFacingLogger.info("Sending spanId '{}' to LLM: {}",
                    span.id(), agenticScoringService.summarizeRequest(requests.score(), modelName, useTools));

            return PreparedEvaluation.builder()
                    .scoreRequest(requests.score())
                    .structuredRequest(requests.structured())
                    .useTools(useTools)
                    .build();
        }
    }

    /** Score and structured-output requests produced by one of the {@code build*Requests} branches. */
    @Builder(toBuilder = true)
    private record LlmRequests(ChatRequest score, ChatRequest structured) {
    }

    /**
     * {@code useTools}: {{span}} + a tool-calling provider. The tool-loop request uses the
     * soft InstructionStrategy; the wrap-up uses the provider-native structured-output strategy (same
     * asymmetry as the trace scorer — Anthropic in particular returns prose at the wrap-up turn under
     * InstructionStrategy).
     */
    private LlmRequests buildToolCallingRequests(SpanToScoreLlmAsJudge message, Span span, String modelName,
            String spanStructureJson) {
        String drillDownHint = ("call read(type=span, id=%s, tier=MEDIUM) for the full span"
                + " with per-string truncation hints, or jq(type=span, id=%s,"
                + " expression='<path>') for a specific section")
                .formatted(span.id(), span.id());
        // One render, one budget: both requests carry the same messages.
        var renderedMessages = OnlineScoringEngine.renderCappedSpanMessages(message.llmAsJudgeCode(), span,
                onlineScoringConfig.getMaxPromptFieldChars(), drillDownHint, spanStructureJson,
                new RenderBudget(templateConfig.maxRenderedChars()));
        ChatRequest scoreRequest = OnlineScoringEngine.buildChatRequest(renderedMessages,
                message.llmAsJudgeCode().schema(),
                InstructionStrategy.forProvider(llmProviderFactory.getLlmProvider(modelName)));
        ChatRequest structuredRequest = OnlineScoringEngine.buildChatRequest(renderedMessages,
                message.llmAsJudgeCode().schema(), llmProviderFactory.getStructuredOutputStrategy(modelName));
        // REQUIRED on the first call only forces ≥1 tool call; follow-ups switch to AUTO in
        // handleToolCalls so the model can decide when to stop investigating. Providers that reject
        // a forced choice outright get AUTO here too — see firstRoundToolChoice.
        scoreRequest = agenticScoringService.addToolSpecs(scoreRequest,
                agenticScoringService.firstRoundToolChoice(llmProviderFactory.getLlmProvider(modelName),
                        message.llmAsJudgeCode().model()));
        return LlmRequests.builder().score(scoreRequest).structured(structuredRequest).build();
    }

    /**
     * Inline fallback: {{span}} on a non-tool-calling provider, so the real structure is injected
     * inline. No read/jq tools to drill in, so cap the substitutions to bound the context window —
     * otherwise a large span
     * would inject uncapped and could overflow the model's context. No drill-down hint: the model can't
     * act on one, so over-cap values are just truncated.
     */
    private LlmRequests buildInlineStructureRequests(SpanToScoreLlmAsJudge message, Span span,
            String modelName, String spanStructureJson) {
        ChatRequest scoreRequest = OnlineScoringEngine.prepareSpanLlmRequest(
                message.llmAsJudgeCode(), span,
                llmProviderFactory.getStructuredOutputStrategy(modelName),
                onlineScoringConfig.getMaxPromptFieldChars(), INLINE_TRUNCATION_HINT, spanStructureJson,
                new RenderBudget(templateConfig.maxRenderedChars()));
        return LlmRequests.builder().score(scoreRequest).structured(scoreRequest).build();
    }

    /** Normal inline path: no {{span}} reference, so no structure injection. */
    private LlmRequests buildPlainRequests(SpanToScoreLlmAsJudge message, Span span, String modelName) {
        ChatRequest scoreRequest = OnlineScoringEngine.prepareSpanLlmRequest(
                message.llmAsJudgeCode(), span,
                llmProviderFactory.getStructuredOutputStrategy(modelName),
                new RenderBudget(templateConfig.maxRenderedChars()));
        return LlmRequests.builder().score(scoreRequest).structured(scoreRequest).build();
    }

    /**
     * Wraps the synchronous {@code ChatLanguageModel.chat} call in a Mono scheduled on
     * {@link Schedulers#boundedElastic()} so the blocking Jersey-client I/O doesn't pin the per-stream
     * worker scheduler thread.
     */
    private Mono<ChatResponse> scoreSpanReactive(ChatRequest request, SpanToScoreLlmAsJudge message,
            EvaluationRecorder recorder) {
        var call = Mono.fromCallable(() -> aiProxyService.scoreTrace(
                request, message.llmAsJudgeCode().model(), message.workspaceId()))
                .subscribeOn(Schedulers.boundedElastic());
        return recorder.recordLlmCall(request, call);
    }

    // Package-private for unit tests.
    Mono<ChatResponse> handleToolCalls(ChatResponse chatResponse, ChatRequest toolRequest,
            ChatRequest structuredRequest, SpanToScoreLlmAsJudge message, Map<String, String> mdc,
            EvaluationRecorder recorder) {
        var span = message.span();
        // Shared loop orchestration lives in the base scorer; here we provide only the span-specific
        // context seeding — pre-seed the active span so read(type=span) / jq(type=span) resolve it
        // without a re-fetch. This method runs the same multi-turn agentic tool loop as the trace/thread
        // scorers, but the span evaluator DTO exposes no maxCostUsd field (unlike trace/thread), so there
        // is no per-evaluation spend budget to enforce — always pass the unlimited guard.
        return agenticScoringService.runToolCallLoop(chatResponse, toolRequest, structuredRequest,
                () -> {
                    var ctx = TraceToolContext.forActiveSpan(span, message.workspaceId(),
                            message.userName(), onlineScoringConfig.getAgenticToolsMaxInjectedBytes());
                    ctx.cache(new EntityRef(EntityType.SPAN, span.id().toString()),
                            JsonUtils.getMapper().valueToTree(span));
                    return ctx;
                },
                request -> scoreSpanReactive(request, message, recorder),
                BudgetGuard.UNLIMITED,
                () -> message.llmAsJudgeCode().model().name(), span.id().toString(), userFacingLogger, mdc,
                recorder);
    }

    /**
     * Carry from {@link #prepareEvaluation} to {@link #evaluate}. {@code useTools} drives whether
     * {@code handleToolCalls} runs the agentic loop after the first response.
     */
    @Builder(toBuilder = true)
    private record PreparedEvaluation(ChatRequest scoreRequest, ChatRequest structuredRequest, boolean useTools) {
    }
}
