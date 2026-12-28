package com.comet.opik.domain.evaluation;

import com.comet.opik.domain.cost.CostService;
import com.comet.opik.domain.cost.CustomModelPrice;
import com.comet.opik.domain.cost.PriceLayers;
import com.comet.opik.domain.cost.PriceLookupCaller;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.model.anthropic.AnthropicTokenUsage;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.google.genai.GoogleGenAiTokenUsage;
import dev.langchain4j.model.googleai.GoogleAiGeminiTokenUsage;
import dev.langchain4j.model.openai.OpenAiTokenUsage;
import dev.langchain4j.model.openaiofficial.OpenAiOfficialTokenUsage;
import dev.langchain4j.model.output.TokenUsage;
import org.apache.commons.lang3.RandomStringUtils;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The extractor must feed {@link com.comet.opik.domain.cost.CostService} for every provider opik
 * prices. Base prompt/completion/total tokens come from the generic {@link TokenUsage} interface, so
 * they are covered for any provider (including the ones that return the base type — Bedrock Converse).
 * The provider-specific subtypes additionally carry prompt-cache and thinking tokens.
 */
class LlmUsageExtractorTest {

    private static ChatResponse responseWith(TokenUsage usage) {
        return ChatResponse.builder().aiMessage(AiMessage.from("ok")).tokenUsage(usage).build();
    }

    @Test
    void nullUsageReturnsNull() {
        assertThat(LlmUsageExtractor.toUsageMap(
                ChatResponse.builder().aiMessage(AiMessage.from("ok")).build())).isNull();
    }

    @Test
    void baseTokenUsageIsCapturedForAnyProvider() {
        // The base type is what Bedrock Converse returns: no cache or thinking counts.
        // total (130) deliberately differs from prompt+completion (120) so the assertion verifies the
        // provider-reported total is passed through, not recomputed from the parts.
        var usage = LlmUsageExtractor.toUsageMap(responseWith(new TokenUsage(100, 20, 130)));

        assertThat(usage)
                .containsEntry("prompt_tokens", 100)
                .containsEntry("completion_tokens", 20)
                .containsEntry("total_tokens", 130)
                .doesNotContainKeys("cache_creation_input_tokens", "cache_read_input_tokens");
    }

    @Test
    void anthropicCacheTokensAreCaptured() {
        var usage = LlmUsageExtractor.toUsageMap(responseWith(AnthropicTokenUsage.builder()
                .inputTokenCount(100).outputTokenCount(20)
                .cacheCreationInputTokens(30).cacheReadInputTokens(40).build()));

        assertThat(usage)
                .containsEntry("prompt_tokens", 100)
                .containsEntry("completion_tokens", 20)
                .containsEntry("cache_creation_input_tokens", 30)
                .containsEntry("cache_read_input_tokens", 40);
    }

    @Test
    void openAiCacheTokensAreCaptured() {
        var usage = LlmUsageExtractor.toUsageMap(responseWith(OpenAiTokenUsage.builder()
                .inputTokenCount(200).outputTokenCount(50).totalTokenCount(250)
                .inputTokensDetails(OpenAiTokenUsage.InputTokensDetails.builder().cachedTokens(75).build())
                .build()));

        assertThat(usage)
                .containsEntry("prompt_tokens", 200)
                .containsEntry("cache_read_input_tokens", 75);
    }

    @Test
    void openAiOfficialResponsesApiCacheTokensAreCaptured() {
        var usage = LlmUsageExtractor.toUsageMap(responseWith(OpenAiOfficialTokenUsage.builder()
                .inputTokenCount(300).outputTokenCount(60).totalTokenCount(360)
                .inputTokensDetails(OpenAiOfficialTokenUsage.InputTokensDetails.builder().cachedTokens(90).build())
                .build()));

        assertThat(usage)
                .containsEntry("prompt_tokens", 300)
                .containsEntry("cache_read_input_tokens", 90);
    }

    @Test
    void geminiCachedContentTokensAreCaptured() {
        var usage = LlmUsageExtractor.toUsageMap(responseWith(GoogleAiGeminiTokenUsage.builder()
                .inputTokenCount(400).outputTokenCount(70).cachedContentTokenCount(120).build()));

        assertThat(usage)
                .containsEntry("prompt_tokens", 400)
                .containsEntry("cache_read_input_tokens", 120);
    }

    private static Stream<Arguments> thinkingTokensAreBilledOnce() {
        return Stream.of(
                Arguments.of("Gemini counts thinking outside its output", "gemini",
                        GoogleAiGeminiTokenUsage.builder()
                                .inputTokenCount(1614).outputTokenCount(13).totalTokenCount(1943)
                                .thoughtsTokenCount(316)
                                .build(),
                        Map.of("prompt_tokens", 1614, "completion_tokens", 329, "total_tokens", 1943,
                                "completion_tokens_details.reasoning_tokens", 316),
                        "0.01088688"),
                Arguments.of("Gemini with thinking and cached tokens", "gemini",
                        GoogleAiGeminiTokenUsage.builder()
                                .inputTokenCount(1614).outputTokenCount(13).totalTokenCount(1943)
                                .thoughtsTokenCount(316).cachedContentTokenCount(1000)
                                .build(),
                        Map.of("prompt_tokens", 1614, "completion_tokens", 329, "total_tokens", 1943,
                                "completion_tokens_details.reasoning_tokens", 316,
                                "cache_read_input_tokens", 1000),
                        "0.00888888"),
                Arguments.of("Gemini with as many thinking as cached tokens", "gemini",
                        GoogleAiGeminiTokenUsage.builder()
                                .inputTokenCount(1614).outputTokenCount(13).totalTokenCount(1943)
                                .thoughtsTokenCount(316).cachedContentTokenCount(316)
                                .build(),
                        Map.of("prompt_tokens", 1614, "completion_tokens", 329, "total_tokens", 1943,
                                "completion_tokens_details.reasoning_tokens", 316,
                                "cache_read_input_tokens", 316),
                        "0.010255512"),
                Arguments.of("Gemini cut off while thinking reports no output", "gemini",
                        GoogleAiGeminiTokenUsage.builder()
                                .inputTokenCount(1614).totalTokenCount(1930).thoughtsTokenCount(316)
                                .build(),
                        Map.of("prompt_tokens", 1614, "completion_tokens", 316, "total_tokens", 1930,
                                "completion_tokens_details.reasoning_tokens", 316),
                        "0.01059828"),
                Arguments.of("Gemini without thinking", "gemini",
                        GoogleAiGeminiTokenUsage.builder()
                                .inputTokenCount(1614).outputTokenCount(13).totalTokenCount(1627)
                                .build(),
                        Map.of("prompt_tokens", 1614, "completion_tokens", 13, "total_tokens", 1627),
                        "0.00387168"),
                Arguments.of("Gemini on Vertex AI, with its own usage type", "vertex-ai",
                        GoogleGenAiTokenUsage.builder()
                                .inputTokenCount(1614).outputTokenCount(13).totalTokenCount(1943)
                                .thoughtsTokenCount(316).cachedContentTokenCount(1000)
                                .build(),
                        Map.of("prompt_tokens", 1614, "completion_tokens", 329, "total_tokens", 1943,
                                "completion_tokens_details.reasoning_tokens", 316,
                                "cache_read_input_tokens", 1000),
                        "0.00888888"),
                Arguments.of("Gemini on Vertex AI without thinking", "vertex-ai",
                        GoogleGenAiTokenUsage.builder()
                                .inputTokenCount(1614).outputTokenCount(13).totalTokenCount(1627)
                                .build(),
                        Map.of("prompt_tokens", 1614, "completion_tokens", 13, "total_tokens", 1627),
                        "0.00387168"),
                Arguments.of("OpenAI's output already includes reasoning", "openai",
                        OpenAiTokenUsage.builder()
                                .inputTokenCount(1614).outputTokenCount(329).totalTokenCount(1943)
                                .outputTokensDetails(OpenAiTokenUsage.OutputTokensDetails.builder()
                                        .reasoningTokens(316)
                                        .build())
                                .build(),
                        Map.of("prompt_tokens", 1614, "completion_tokens", 329, "total_tokens", 1943,
                                "completion_tokens_details.reasoning_tokens", 316),
                        "0.01088688"),
                Arguments.of("OpenRouter normalizes to OpenAI's usage", "openrouter",
                        OpenAiTokenUsage.builder()
                                .inputTokenCount(1614).outputTokenCount(329).totalTokenCount(1943)
                                .outputTokensDetails(OpenAiTokenUsage.OutputTokensDetails.builder()
                                        .reasoningTokens(316)
                                        .build())
                                .build(),
                        Map.of("prompt_tokens", 1614, "completion_tokens", 329, "total_tokens", 1943,
                                "completion_tokens_details.reasoning_tokens", 316),
                        "0.01088688"),
                Arguments.of("the Responses API's output already includes reasoning", "openai",
                        OpenAiOfficialTokenUsage.builder()
                                .inputTokenCount(1614).outputTokenCount(329).totalTokenCount(1943)
                                .outputTokensDetails(OpenAiOfficialTokenUsage.OutputTokensDetails.builder()
                                        .reasoningTokens(316)
                                        .build())
                                .build(),
                        Map.of("prompt_tokens", 1614, "completion_tokens", 329, "total_tokens", 1943,
                                "completion_tokens_details.reasoning_tokens", 316),
                        "0.01088688"),
                Arguments.of("Anthropic's output already includes thinking, with no count of it", "anthropic",
                        AnthropicTokenUsage.builder().inputTokenCount(1614).outputTokenCount(329).build(),
                        Map.of("prompt_tokens", 1614, "completion_tokens", 329, "total_tokens", 1943),
                        "0.01088688"),
                Arguments.of("a total above input and output is never read as thinking", "bedrock",
                        new TokenUsage(1614, 13, 1943),
                        Map.of("prompt_tokens", 1614, "completion_tokens", 13, "total_tokens", 1943),
                        "0.00387168"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource
    void thinkingTokensAreBilledOnce(String name, String provider, TokenUsage tokenUsage,
            Map<String, Integer> expectedUsage, String expectedCost) {
        var modelName = RandomStringUtils.secure().nextAlphanumeric(32);
        var priceLayers = PriceLayers.of(RandomStringUtils.secure().nextAlphanumeric(10), 1,
                List.of(CustomModelPrice.builder()
                        .modelName(modelName)
                        .provider(provider)
                        .kind(CustomModelPrice.Kind.FIXED)
                        .inputPerMillion(new BigDecimal("2.22"))
                        .outputPerMillion(new BigDecimal("22.2"))
                        .cacheReadPerMillion(new BigDecimal("0.222"))
                        .build()));

        var actualUsage = LlmUsageExtractor.toUsageMap(responseWith(tokenUsage));
        var actualCost = CostService.price(modelName, provider, actualUsage, null, priceLayers,
                PriceLookupCaller.SPAN).cost();

        assertThat(actualUsage).isEqualTo(expectedUsage);
        assertThat(actualCost).isEqualByComparingTo(expectedCost);
    }

    // The value != null && value > 0 guard is what keeps the usage map (and therefore cost) unchanged
    // when a provider reports no caching. Each branch it protects is exercised independently below so a
    // regression in one is reported by name and never masked by an earlier failure.

    @Test
    void omitsCacheKeysWhenAnthropicCacheFieldsAreNull() {
        var usage = LlmUsageExtractor.toUsageMap(responseWith(AnthropicTokenUsage.builder()
                .inputTokenCount(100).outputTokenCount(20).build()));
        assertThat(usage)
                .containsEntry("prompt_tokens", 100)
                .doesNotContainKeys("cache_creation_input_tokens", "cache_read_input_tokens");
    }

    @Test
    void omitsCacheKeysWhenAnthropicCacheFieldsAreZero() {
        var usage = LlmUsageExtractor.toUsageMap(responseWith(AnthropicTokenUsage.builder()
                .inputTokenCount(100).outputTokenCount(20)
                .cacheCreationInputTokens(0).cacheReadInputTokens(0).build()));
        assertThat(usage)
                .doesNotContainKeys("cache_creation_input_tokens", "cache_read_input_tokens");
    }

    @Test
    void omitsCacheKeyWhenOpenAiInputDetailsAreNull() {
        var usage = LlmUsageExtractor.toUsageMap(responseWith(OpenAiTokenUsage.builder()
                .inputTokenCount(200).outputTokenCount(50).totalTokenCount(250).build()));
        assertThat(usage).doesNotContainKey("cache_read_input_tokens");
    }
}
