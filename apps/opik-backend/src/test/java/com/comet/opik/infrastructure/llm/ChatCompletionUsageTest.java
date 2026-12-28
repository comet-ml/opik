package com.comet.opik.infrastructure.llm;

import dev.langchain4j.model.anthropic.AnthropicTokenUsage;
import dev.langchain4j.model.anthropic.internal.api.AnthropicUsage;
import dev.langchain4j.model.google.genai.GoogleGenAiTokenUsage;
import dev.langchain4j.model.googleai.GoogleAiGeminiTokenUsage;
import dev.langchain4j.model.openai.OpenAiTokenUsage;
import dev.langchain4j.model.openai.internal.shared.CompletionTokensDetails;
import dev.langchain4j.model.openai.internal.shared.PromptTokensDetails;
import dev.langchain4j.model.openai.internal.shared.Usage;
import dev.langchain4j.model.openaiofficial.OpenAiOfficialTokenUsage;
import dev.langchain4j.model.output.TokenUsage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

class ChatCompletionUsageTest {

    private static final Usage WITH_CACHE = Usage.builder()
            .promptTokens(1000)
            .completionTokens(100)
            .totalTokens(1100)
            .promptTokensDetails(PromptTokensDetails.builder().cachedTokens(150).cacheWriteTokens(50).build())
            .build();

    @Test
    void openAiUsageKeepsItsCacheAndReasoningDetails() {
        var usage = OpenAiTokenUsage.builder()
                .inputTokenCount(1000)
                .outputTokenCount(100)
                .totalTokenCount(1100)
                .inputTokensDetails(OpenAiTokenUsage.InputTokensDetails.builder()
                        .cachedTokens(150)
                        .cacheWriteTokens(50)
                        .build())
                .outputTokensDetails(OpenAiTokenUsage.OutputTokensDetails.builder().reasoningTokens(40).build())
                .build();

        assertThat(ChatCompletionUsage.of(usage)).isEqualTo(Usage.builder()
                .promptTokens(1000)
                .completionTokens(100)
                .totalTokens(1100)
                .promptTokensDetails(PromptTokensDetails.builder().cachedTokens(150).cacheWriteTokens(50).build())
                .completionTokensDetails(CompletionTokensDetails.builder().reasoningTokens(40).build())
                .build());
    }

    @Test
    void responsesApiUsageKeepsItsCacheAndReasoningDetails() {
        var usage = OpenAiOfficialTokenUsage.builder()
                .inputTokenCount(1000)
                .outputTokenCount(100)
                .totalTokenCount(1100)
                .inputTokensDetails(OpenAiOfficialTokenUsage.InputTokensDetails.builder().cachedTokens(150).build())
                .outputTokensDetails(OpenAiOfficialTokenUsage.OutputTokensDetails.builder()
                        .reasoningTokens(40)
                        .build())
                .build();

        var mapped = ChatCompletionUsage.of(usage);

        assertThat(mapped.promptTokensDetails().cachedTokens()).isEqualTo(150);
        assertThat(mapped.completionTokensDetails().reasoningTokens()).isEqualTo(40);
    }

    @Test
    void claudesInputGetsItsCacheAddedBackAsOpenAisPromptIncludesIt() {
        var usage = AnthropicTokenUsage.builder()
                .inputTokenCount(800)
                .outputTokenCount(100)
                .cacheReadInputTokens(150)
                .cacheCreationInputTokens(50)
                .build();

        assertThat(ChatCompletionUsage.of(usage)).isEqualTo(WITH_CACHE);
    }

    @Test
    void claudesOwnClientUsageGetsItsCacheAddedBackToo() {
        var usage = new AnthropicUsage();
        usage.inputTokens = 800;
        usage.outputTokens = 100;
        usage.cacheReadInputTokens = 150;
        usage.cacheCreationInputTokens = 50;

        assertThat(ChatCompletionUsage.ofAnthropic(usage)).isEqualTo(WITH_CACHE);
    }

    @Test
    void geminiUsageKeepsItsCachedContent() {
        var usage = GoogleAiGeminiTokenUsage.builder()
                .inputTokenCount(1000)
                .outputTokenCount(100)
                .totalTokenCount(1100)
                .cachedContentTokenCount(200)
                .build();

        assertThat(ChatCompletionUsage.of(usage).promptTokensDetails().cachedTokens()).isEqualTo(200);
    }

    private static Stream<Arguments> geminisThinkingIsAddedToTheCompletionAsOpenAisIncludesIt() {
        var expectedUsage = Usage.builder()
                .promptTokens(8)
                .completionTokens(123)
                .totalTokens(131)
                .promptTokensDetails(PromptTokensDetails.builder().cachedTokens(5).build())
                .completionTokensDetails(CompletionTokensDetails.builder().reasoningTokens(122).build())
                .build();
        var expectedCutOffUsage = Usage.builder()
                .promptTokens(8)
                .completionTokens(122)
                .totalTokens(130)
                .completionTokensDetails(CompletionTokensDetails.builder().reasoningTokens(122).build())
                .build();
        return Stream.of(
                Arguments.of("Google AI Studio", GoogleAiGeminiTokenUsage.builder()
                        .inputTokenCount(8).outputTokenCount(1).totalTokenCount(131)
                        .thoughtsTokenCount(122).cachedContentTokenCount(5)
                        .build(), expectedUsage),
                Arguments.of("Vertex AI", GoogleGenAiTokenUsage.builder()
                        .inputTokenCount(8).outputTokenCount(1).totalTokenCount(131)
                        .thoughtsTokenCount(122).cachedContentTokenCount(5)
                        .build(), expectedUsage),
                Arguments.of("cut off while thinking, with no output count", GoogleAiGeminiTokenUsage.builder()
                        .inputTokenCount(8).totalTokenCount(130).thoughtsTokenCount(122)
                        .build(), expectedCutOffUsage));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource
    void geminisThinkingIsAddedToTheCompletionAsOpenAisIncludesIt(String name, TokenUsage tokenUsage,
            Usage expectedUsage) {
        assertThat(ChatCompletionUsage.of(tokenUsage)).isEqualTo(expectedUsage);
    }

    @Test
    void usageWithoutDetailsKeepsItsTotals() {
        assertThat(ChatCompletionUsage.of(new TokenUsage(1000, 100, 1100))).isEqualTo(Usage.builder()
                .promptTokens(1000)
                .completionTokens(100)
                .totalTokens(1100)
                .build());
        assertThat(ChatCompletionUsage.of(null)).isNull();
        assertThat(ChatCompletionUsage.ofAnthropic(null)).isNull();
    }
}
