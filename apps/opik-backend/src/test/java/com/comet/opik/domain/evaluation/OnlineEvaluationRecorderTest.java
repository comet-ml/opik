package com.comet.opik.domain.evaluation;

import com.comet.opik.api.FeedbackScoreItem.FeedbackScoreBatchItem;
import com.comet.opik.api.Source;
import com.comet.opik.api.Span;
import com.comet.opik.api.Trace;
import com.comet.opik.api.VisibilityMode;
import com.comet.opik.domain.IdGenerator;
import com.comet.opik.domain.SpanService;
import com.comet.opik.domain.SpanType;
import com.comet.opik.domain.TestIdGeneratorFactory;
import com.comet.opik.domain.TraceService;
import com.comet.opik.domain.cost.CustomModelPrice;
import com.comet.opik.domain.cost.ModelPriceService;
import com.comet.opik.domain.cost.PriceLayers;
import com.comet.opik.domain.llm.LlmProviderFactory;
import com.comet.opik.domain.llm.LlmProviderFactory.ResolvedModelInfo;
import com.comet.opik.domain.llm.ProviderFailures;
import com.comet.opik.domain.observability.ObservabilityTraceRecorder;
import com.comet.opik.infrastructure.ResponseFormattingConfig;
import com.comet.opik.infrastructure.llm.decisions.DecisionsQuestion;
import com.comet.opik.infrastructure.llm.decisions.DecisionsRequest;
import com.comet.opik.infrastructure.llm.decisions.DecisionsResponse;
import com.comet.opik.utils.JsonUtils;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.anthropic.AnthropicTokenUsage;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.googleai.GoogleAiGeminiTokenUsage;
import dev.langchain4j.model.openai.OpenAiTokenUsage;
import org.apache.commons.lang3.RandomStringUtils;
import org.apache.commons.lang3.RandomUtils;
import org.apache.commons.lang3.StringUtils;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.ArgumentCaptor;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * High-value unit test for the trace/span MAPPING and the fire-and-forget write contract — the only
 * part of the recorder reachable without a live LLM-judge run against a real provider. End-to-end
 * behavior (sampling, real persistence) is covered by the scorer integration tests. TraceService /
 * SpanService / LlmProviderFactory are external collaborators and are mocked; the IdGenerator is the
 * real time-ordered (UUID v7) implementation from the test factory, not a mock, so ids match prod.
 */
class OnlineEvaluationRecorderTest {

    private static final String ACTUAL_MODEL = "claude-" + RandomStringUtils.secure().nextAlphanumeric(16);
    private static final String PROVIDER = "provider-" + RandomStringUtils.secure().nextAlphanumeric(16);
    private static final String PROJECT_NAME = "project-" + RandomStringUtils.secure().nextAlphanumeric(16);

    private final TraceService traceService = mock(TraceService.class);
    private final SpanService spanService = mock(SpanService.class);
    private final LlmProviderFactory llmProviderFactory = mock(LlmProviderFactory.class);
    private final ModelPriceService modelPriceService = mock(ModelPriceService.class);
    private final IdGenerator idGenerator = TestIdGeneratorFactory.create();
    private final ResponseFormattingConfig responseFormattingConfig = new ResponseFormattingConfig();
    private final OnlineEvaluationRecorder onlineEvaluationRecorder = new OnlineEvaluationRecorder(
            new ObservabilityTraceRecorder(traceService, spanService), llmProviderFactory, modelPriceService,
            idGenerator, new EvaluationEntityFactory(idGenerator, responseFormattingConfig));

    @BeforeEach
    void setUp() {
        stubRequestedModel(ACTUAL_MODEL, PROVIDER);
        when(modelPriceService.layersFor()).thenReturn(Mono.just(PriceLayers.BUILT_IN_ONLY));
    }

    private void stubRequestedModel(String model, String provider) {
        when(llmProviderFactory.getResolvedModelInfo(anyString())).thenReturn(new ResolvedModelInfo(model, provider));
    }

    private EvaluationRecorder recorder() {
        return onlineEvaluationRecorder.begin(
                EvaluatedTrace.builder().id("trace-1").projectId(UUID.randomUUID()).projectName(PROJECT_NAME)
                        .name("name").build(),
                UUID.randomUUID(), "rule", "model", "workspace", "user");
    }

    private void stubSpanWrites() {
        when(spanService.create(any(Span.class))).thenReturn(Mono.just(idGenerator.generateId()));
    }

    private void stubTraceWrites() {
        when(traceService.create(any(Trace.class))).thenReturn(Mono.just(idGenerator.generateId()));
    }

    // Writes are fire-and-forget on a separate scheduler; wait for the create call before capturing.
    private Span capturedSpan() {
        var captor = ArgumentCaptor.forClass(Span.class);
        verify(spanService, timeout(5_000)).create(captor.capture());
        return captor.getValue();
    }

    private Trace capturedTrace() {
        var captor = ArgumentCaptor.forClass(Trace.class);
        verify(traceService, timeout(5_000)).create(captor.capture());
        return captor.getValue();
    }

    private static ChatRequest request() {
        return ChatRequest.builder().messages(UserMessage.from("score this")).build();
    }

    private static ChatResponse responseWith(dev.langchain4j.model.output.TokenUsage usage) {
        return ChatResponse.builder().aiMessage(AiMessage.from("ok")).tokenUsage(usage).build();
    }

    @Test
    void capturesAnthropicCacheTokensInSpanUsage() {
        stubSpanWrites();
        var usage = AnthropicTokenUsage.builder()
                .inputTokenCount(100).outputTokenCount(20)
                .cacheCreationInputTokens(30).cacheReadInputTokens(40)
                .build();

        recorder().recordLlmCall(request(), Mono.just(responseWith(usage))).block();

        assertThat(capturedSpan().usage()).isEqualTo(Map.of(
                "prompt_tokens", 100, "completion_tokens", 20, "total_tokens", 120,
                "cache_creation_input_tokens", 30, "cache_read_input_tokens", 40));
    }

    @Test
    void capturesOpenAiCachedTokensInSpanUsage() {
        stubSpanWrites();
        var usage = OpenAiTokenUsage.builder()
                .inputTokenCount(200).outputTokenCount(50).totalTokenCount(250)
                .inputTokensDetails(OpenAiTokenUsage.InputTokensDetails.builder().cachedTokens(75).build())
                .build();

        recorder().recordLlmCall(request(), Mono.just(responseWith(usage))).block();

        assertThat(capturedSpan().usage()).isEqualTo(Map.of(
                "prompt_tokens", 200, "completion_tokens", 50, "total_tokens", 250,
                "cache_read_input_tokens", 75));
    }

    @Test
    void capturesGeminiCachedContentTokensInSpanUsage() {
        stubSpanWrites();
        var usage = GoogleAiGeminiTokenUsage.builder()
                .inputTokenCount(300).outputTokenCount(60).cachedContentTokenCount(120)
                .build();

        recorder().recordLlmCall(request(), Mono.just(responseWith(usage))).block();

        assertThat(capturedSpan().usage()).isEqualTo(Map.of(
                "prompt_tokens", 300, "completion_tokens", 60, "cache_read_input_tokens", 120));
    }

    @Test
    void capturesGeminiThinkingTokensInSpanUsage() {
        stubSpanWrites();
        var usage = GoogleAiGeminiTokenUsage.builder()
                .inputTokenCount(1614).outputTokenCount(13).totalTokenCount(1943).thoughtsTokenCount(316)
                .build();

        recorder().recordLlmCall(request(), Mono.just(responseWith(usage))).block();

        assertThat(capturedSpan().usage()).isEqualTo(Map.of(
                "prompt_tokens", 1614, "completion_tokens", 329, "total_tokens", 1943,
                "completion_tokens_details.reasoning_tokens", 316));
    }

    @Test
    void omitsCacheKeysWhenProviderReportsNone() {
        stubSpanWrites();
        var usage = AnthropicTokenUsage.builder().inputTokenCount(10).outputTokenCount(5).build();

        recorder().recordLlmCall(request(), Mono.just(responseWith(usage))).block();

        assertThat(capturedSpan().usage()).isEqualTo(Map.of(
                "prompt_tokens", 10, "completion_tokens", 5, "total_tokens", 15));
    }

    private static CustomModelPrice organizationPrice(String model, String provider) {
        return CustomModelPrice.builder()
                .modelName(model)
                .provider(provider)
                .kind(CustomModelPrice.Kind.FIXED)
                .inputPerMillion(new BigDecimal("2.22"))
                .outputPerMillion(new BigDecimal("22.2"))
                .build();
    }

    private static PriceLayers organizationPricing(CustomModelPrice... rows) {
        return PriceLayers.of(RandomStringUtils.secure().nextAlphanumeric(10), 1, List.of(rows));
    }

    private static Stream<Arguments> recordsLlmSpanModel() {
        var reportedModel = ACTUAL_MODEL + "-" + RandomStringUtils.secure().nextNumeric(8);
        return Stream.of(
                Arguments.of("both have a built-in price", "gemini-3.5-flash", "gemini", "gemini-3.6-flash",
                        PriceLayers.BUILT_IN_ONLY, "gemini-3.5-flash"),
                Arguments.of("the organization prices the requested model", "gemini-3.5-flash", "gemini",
                        "gemini-3.6-flash", organizationPricing(organizationPrice("gemini-3.5-flash", "gemini")),
                        "gemini-3.5-flash"),
                Arguments.of("only the organization prices the requested model", ACTUAL_MODEL, "openai",
                        "gpt-4o-2024-08-06", organizationPricing(organizationPrice(ACTUAL_MODEL, "openai")),
                        ACTUAL_MODEL),
                Arguments.of("only the reported model has a price", "openrouter/auto", "openrouter",
                        "openai/gpt-4o-mini", PriceLayers.BUILT_IN_ONLY, "openai/gpt-4o-mini"),
                Arguments.of("neither has a price", ACTUAL_MODEL, PROVIDER, reportedModel, PriceLayers.BUILT_IN_ONLY,
                        ACTUAL_MODEL),
                Arguments.of("the provider answers under the requested name", ACTUAL_MODEL, PROVIDER, ACTUAL_MODEL,
                        PriceLayers.BUILT_IN_ONLY, ACTUAL_MODEL),
                Arguments.of("no reported name", ACTUAL_MODEL, PROVIDER, null, PriceLayers.BUILT_IN_ONLY,
                        ACTUAL_MODEL),
                Arguments.of("empty reported name", ACTUAL_MODEL, PROVIDER, "", PriceLayers.BUILT_IN_ONLY,
                        ACTUAL_MODEL),
                Arguments.of("blank reported name", ACTUAL_MODEL, PROVIDER, "   ", PriceLayers.BUILT_IN_ONLY,
                        ACTUAL_MODEL));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource
    void recordsLlmSpanModel(String description, String requestedModel, String provider, String reportedModel,
            PriceLayers priceLayers, String expectedModel) {
        stubSpanWrites();
        stubRequestedModel(requestedModel, provider);
        when(modelPriceService.layersFor()).thenReturn(Mono.just(priceLayers));
        var prompt = RandomStringUtils.secure().nextAlphanumeric(32);
        var answer = RandomStringUtils.secure().nextAlphanumeric(32);
        var inputTokens = RandomUtils.secure().randomInt(1, 1_000);
        var outputTokens = RandomUtils.secure().randomInt(1, 1_000);
        var request = ChatRequest.builder().messages(UserMessage.from(prompt)).build();
        var response = ChatResponse.builder().aiMessage(AiMessage.from(answer))
                .modelName(reportedModel)
                .tokenUsage(AnthropicTokenUsage.builder()
                        .inputTokenCount(inputTokens).outputTokenCount(outputTokens).build())
                .build();

        recorder().recordLlmCall(request, Mono.just(response)).block();

        var expectedSpan = Span.builder()
                .projectName(PROJECT_NAME)
                .type(SpanType.llm)
                .name("llm_call")
                .input(JsonUtils.valueToTree(
                        Map.of("messages", List.of(Map.of("role", "user", "content", prompt)))))
                .output(JsonUtils.valueToTree(Map.of("output", answer)))
                .metadata(StringUtils.isBlank(reportedModel)
                        ? null
                        : JsonUtils.valueToTree(Map.of("reported_model", reportedModel)))
                .model(expectedModel)
                .provider(provider)
                .usage(Map.of("prompt_tokens", inputTokens, "completion_tokens", outputTokens,
                        "total_tokens", inputTokens + outputTokens))
                .source(Source.EVALUATOR)
                .build();
        assertThat(capturedSpan())
                .usingRecursiveComparison()
                .ignoringFields("id", "traceId", "startTime", "endTime")
                .isEqualTo(expectedSpan);
    }

    @Test
    void recordsDecisionCallWithReportedCostModelAndUsage() {
        stubSpanWrites();
        var request = DecisionsRequest.builder()
                .model("~typesafe/jev-latest")
                .state("Question: q\nAnswer: a")
                .questions(Map.of("answer_relevant", DecisionsQuestion.noul("Does the answer respond?")))
                .build();
        var response = DecisionsResponse.builder()
                .model("typesafe/jev-1.13-20260917")
                .answers(Map.of("answer_relevant",
                        DecisionsResponse.Answer.builder().type(DecisionsQuestion.NOUL_TYPE).noul(0.99).build()))
                .usage(DecisionsResponse.Usage.builder().inputTokens(340).outputTokens(40)
                        .cost(new BigDecimal("0.00001428")).build())
                .build();

        var result = recorder().recordDecisionCall(request, Mono.just(response)).block();

        assertThat(result).isSameAs(response);
        var span = capturedSpan();
        assertThat(span.type()).isEqualTo(SpanType.llm);
        // OpenRouter reported the cost of the dated slug that answered, so the span is named after it.
        assertThat(span.model()).isEqualTo("typesafe/jev-1.13-20260917");
        assertThat(span.metadata()).isEqualTo(
                JsonUtils.valueToTree(Map.of("reported_model", "typesafe/jev-1.13-20260917")));
        assertThat(span.totalEstimatedCost()).isEqualByComparingTo("0.00001428");
        assertThat(span.usage()).isEqualTo(Map.of(
                "prompt_tokens", 340, "completion_tokens", 40, "total_tokens", 380));
        assertThat(span.input().get("state").asText()).isEqualTo("Question: q\nAnswer: a");
        assertThat(span.output().at("/answers/answer_relevant/noul").asDouble()).isEqualTo(0.99);
    }

    @Test
    void recordsOpenAiDecisionCallWithCachedTokensAndNoReportedCost() {
        stubSpanWrites();
        stubRequestedModel("gpt-6-luna", "openai");
        var request = DecisionsRequest.builder()
                .model("gpt-6-luna")
                .state("Question: q\nAnswer: a")
                .questions(Map.of("q0", DecisionsQuestion.noul("Does the answer respond?")))
                .build();
        var response = DecisionsResponse.builder()
                .model("gpt-6-luna-2026-09-22")
                .answers(Map.of("q0", DecisionsResponse.Answer.builder().type("predicate").noul(0.99).build()))
                .usage(DecisionsResponse.Usage.builder().inputTokens(2_000).outputTokens(0).cachedInputTokens(1_024)
                        .build())
                .build();

        recorder().recordDecisionCall(request, Mono.just(response)).block();

        var span = capturedSpan();
        // OpenAI reports no cost: left empty, the span is priced from the price table when stored.
        assertThat(span.totalEstimatedCost()).isNull();
        assertThat(span.model()).isEqualTo("gpt-6-luna");
        assertThat(span.metadata()).isEqualTo(JsonUtils.valueToTree(Map.of("reported_model", "gpt-6-luna-2026-09-22")));
        assertThat(span.usage()).isEqualTo(Map.of(
                "prompt_tokens", 2_000, "completion_tokens", 0, "total_tokens", 2_000,
                "cache_read_input_tokens", 1_024));
    }

    @Test
    void recordsErrorOnSpanAndRepropagatesWhenDecisionCallFails() {
        stubSpanWrites();
        var request = DecisionsRequest.builder()
                .model("~typesafe/jev-latest")
                .state("state")
                .questions(Map.of("q", DecisionsQuestion.noul("Is it?")))
                .build();
        var failure = new RuntimeException("OpenRouter down");

        StepVerifier.create(recorder().recordDecisionCall(request, Mono.error(failure)))
                .expectErrorMatches(error -> error == failure)
                .verify();

        assertThat(capturedSpan().errorInfo()).isNotNull();
    }

    @Test
    void recordsErrorOnSpanAndRepropagatesWhenLlmCallFails() {
        stubSpanWrites();
        var boom = new RuntimeException("provider down");

        StepVerifier.create(recorder().recordLlmCall(request(), Mono.error(boom)))
                .expectErrorMatches(error -> error == boom)
                .verify();

        var span = capturedSpan();
        assertThat(span.errorInfo()).isNotNull();
        assertThat(span.errorInfo().exceptionType()).isEqualTo("RuntimeException");
        assertThat(span.source()).isEqualTo(Source.EVALUATOR);
    }

    @Test
    void recordsRealErrorTypeWhenFailureIsRedacted() {
        stubSpanWrites();
        var marker = "marker-%s".formatted(UUID.randomUUID());
        var failure = new IllegalArgumentException("Invalid template",
                ProviderFailures.redacted(new IllegalStateException(marker)));

        StepVerifier.create(recorder().recordLlmCall(request(), Mono.error(failure)))
                .expectErrorMatches(error -> error == failure)
                .verify();

        var errorInfo = capturedSpan().errorInfo();
        assertThat(errorInfo.exceptionType()).isEqualTo("IllegalStateException");
        assertThat(errorInfo.message()).doesNotContain(marker);
        assertThat(errorInfo.traceback()).doesNotContain(marker);
    }

    @Test
    void finalizesHiddenEvaluatorTraceWithErrorOnFail() {
        stubTraceWrites();
        var boom = new IllegalStateException("bad");

        // monitor() taps the scoring result: on error it finalizes the trace and re-propagates unchanged.
        StepVerifier.create(recorder().monitor(Mono.<List<FeedbackScoreBatchItem>>error(boom)))
                .expectErrorMatches(error -> error == boom)
                .verify();

        var trace = capturedTrace();
        assertThat(trace.errorInfo()).isNotNull();
        assertThat(trace.source()).isEqualTo(Source.EVALUATOR);
        assertThat(trace.visibilityMode()).isEqualTo(VisibilityMode.HIDDEN);
    }

    @Test
    void finalizesHiddenEvaluatorTraceWithScoresOnComplete() {
        stubTraceWrites();
        var scores = List.of(FeedbackScoreBatchItem.builder()
                .name("Relevance").value(BigDecimal.valueOf(0.8)).reason("relevant").build());

        // monitor() passes the scores through unchanged and finalizes the trace on success.
        var result = recorder().monitor(Mono.just(scores)).block();
        assertThat(result).isSameAs(scores);

        var trace = capturedTrace();
        assertThat(trace.source()).isEqualTo(Source.EVALUATOR);
        assertThat(trace.visibilityMode()).isEqualTo(VisibilityMode.HIDDEN);
        assertThat(trace.output().toString()).contains("Relevance").contains("relevant");
        // No wrap-up happened -> no budget tag.
        assertThat(trace.tags()).isNull();
    }

    @Test
    void tagsFinalizedTraceWhenBudgetExceededFlagged() {
        stubTraceWrites();
        var scores = List.of(FeedbackScoreBatchItem.builder()
                .name("Relevance").value(BigDecimal.valueOf(0.8)).reason("relevant").build());

        var recorder = recorder();
        // The scorer flags this once the spend budget trips and the agentic loop wraps up early.
        recorder.flagBudgetExceeded();
        var result = recorder.monitor(Mono.just(scores)).block();

        // Flagging the budget must not alter monitor()'s pass-through contract.
        assertThat(result).isSameAs(scores);
        assertThat(capturedTrace().tags()).containsExactly("budget_exceeded");
    }

    @Test
    void tagsFinalizedTraceWhenBudgetExceededFlaggedOnErrorPath() {
        stubTraceWrites();
        var boom = new IllegalStateException("bad");

        var recorder = recorder();
        // Budget can trip and the scoring Mono still error afterwards — the failed trace must carry
        // the tag too, since failedTrace() applies it.
        recorder.flagBudgetExceeded();
        StepVerifier.create(recorder.monitor(Mono.<List<FeedbackScoreBatchItem>>error(boom)))
                .expectErrorMatches(error -> error == boom)
                .verify();

        assertThat(capturedTrace().tags()).containsExactly("budget_exceeded");
    }

    @Test
    void prepareSpanCarriesEvaluatedInputOutputForPrettyRenderingAndMetadata() {
        stubSpanWrites();
        var projectId = UUID.randomUUID();
        var evaluatedInput = JsonUtils.createObjectNode();
        evaluatedInput.put("input", "What is 2+2?");
        var evaluatedOutput = JsonUtils.createObjectNode();
        evaluatedOutput.put("output", "4");
        var recorder = onlineEvaluationRecorder.begin(
                EvaluatedTrace.builder().id("trace-9").projectId(projectId).projectName("proj").name("Q&A")
                        .input(evaluatedInput).output(evaluatedOutput).build(),
                UUID.randomUUID(), "rule", "claude-x", "workspace", "user");

        recorder.recordPreparation(3, 1234, false);

        var span = capturedSpan();
        assertThat(span.name()).isEqualTo("prepare_evaluation");
        assertThat(span.type()).isEqualTo(SpanType.general);
        assertThat(span.source()).isEqualTo(Source.EVALUATOR);
        // Evaluated input/output land on the span's own input/output (so the UI pretty-renders them)
        // and stay structurally intact, not as an escaped blob.
        assertThat(span.input()).isEqualTo(evaluatedInput);
        assertThat(span.output()).isEqualTo(evaluatedOutput);
        // Bookkeeping lives in metadata, not in input/output — assert the whole metadata object.
        var expectedMetadata = JsonUtils.createObjectNode();
        expectedMetadata.put("evaluated_trace_id", "trace-9");
        expectedMetadata.put("evaluated_project_id", projectId.toString());
        expectedMetadata.put("evaluated_name", "Q&A");
        expectedMetadata.put("model", "claude-x");
        expectedMetadata.put("fetched_span_count", 3);
        expectedMetadata.put("estimated_tokens", 1234);
        expectedMetadata.put("mode", "inline");
        assertThat(span.metadata()).isEqualTo(expectedMetadata);
    }

    @Test
    void noopRecorderWritesNothingAndPassesResponseThrough() {
        var response = responseWith(AnthropicTokenUsage.builder().inputTokenCount(1).build());

        var result = EvaluationRecorder.NOOP.recordLlmCall(request(), Mono.just(response)).block();

        assertThat(result).isSameAs(response);
        verifyNoInteractions(spanService, traceService);
    }
}
