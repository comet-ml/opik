package com.comet.opik.domain.cost;

import com.comet.opik.api.ModelCostData;
import com.comet.opik.domain.token_usage.SpanUsageFactory;
import com.comet.opik.utils.JsonUtils;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.apache.commons.lang3.StringUtils;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mockito;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;

/**
 * These tests guard what every span is billed: add a case for each cost path and each bug found, and never remove one.
 * When a fix shows a case expected the wrong cost, correct that case in the same change and say why.
 */
class CostServiceTest {

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    @Test
    void calculateCostForVideoGenerationUsesDuration() {
        BigDecimal cost = CostService.calculateCost("sora-2", "openai",
                Map.of("video_duration_seconds", 4), null);

        assertThat(cost).isEqualByComparingTo("0.4");
    }

    @Test
    void calculateCostUsesCacheAwareCalculatorWhenCachePricesConfigured() {
        Map<String, Integer> usage = Map.of(
                "original_usage.inputTokens", 100,
                "original_usage.outputTokens", 20,
                "original_usage.cacheReadInputTokens", 10,
                "original_usage.cacheWriteInputTokens", 5);

        BigDecimal cost = CostService.calculateCost("anthropic.claude-3-5-haiku-20241022-v1:0", "bedrock", usage, null);

        assertThat(cost).isEqualByComparingTo("0.0001658");
    }

    /**
     * Covers every branch of the new audio-token handling in
     * {@link SpanCostCalculator#textGenerationCost}:
     * <ul>
     *   <li>{@code gpt-audio-1.5} publishes {@code input_cost_per_audio_token} (3.2e-5),
     *       which is 12.8x the standard input rate (2.5e-6). The Python SDK
     *       ({@code openai_chat_completions_usage.PromptTokensDetails.audio_tokens}) flattens the
     *       count under {@code original_usage.prompt_tokens_details.audio_tokens}; the bare OTel
     *       key {@code prompt_tokens_details.audio_tokens} is the documented fallback.</li>
     *   <li>{@code gpt-4o-mini} has no {@code input_cost_per_audio_token}, so
     *       {@code inputAudioRate == 0} and the audio token key in usage is ignored — every
     *       prompt token bills at the standard input rate.</li>
     * </ul>
     */
    @ParameterizedTest(name = "{0} with key={1}")
    @MethodSource("provideAudioPromptTokenCases")
    void calculateCostBillsAudioPromptTokensAtTheConfiguredRate(
            String model, String audioUsageKey, String expectedCost) {
        Map<String, Integer> usage = Map.of(
                "prompt_tokens", 1_000,
                "completion_tokens", 200,
                audioUsageKey, 300);

        BigDecimal cost = CostService.calculateCost(model, "openai", usage, null);

        assertThat(cost).isEqualByComparingTo(expectedCost);
    }

    private static Stream<Arguments> provideAudioPromptTokenCases() {
        // gpt-audio-1.5: input 2.5e-6, output 1e-5, input_audio 3.2e-5
        // non-audio prompt = 1000 - 300 = 700
        // 700 * 2.5e-6 + 300 * 3.2e-5 + 200 * 1e-5 = 0.00175 + 0.0096 + 0.002 = 0.01335
        // gpt-4o-mini: input 1.5e-7, output 6e-7 (no audio rate; audio key is ignored)
        // 1000 * 1.5e-7 + 200 * 6e-7 = 0.00015 + 0.00012 = 0.00027
        return Stream.of(
                Arguments.of("gpt-audio-1.5",
                        "original_usage.prompt_tokens_details.audio_tokens", "0.01335"),
                Arguments.of("gpt-audio-1.5",
                        "prompt_tokens_details.audio_tokens", "0.01335"),
                Arguments.of("gpt-4o-mini",
                        "original_usage.prompt_tokens_details.audio_tokens", "0.00027"));
    }

    /**
     * Covers every branch of the new audio-completion handling in
     * {@link SpanCostCalculator#textGenerationCost}:
     * <ul>
     *   <li>{@code gpt-audio-1.5} publishes {@code output_cost_per_audio_token} (6.4e-5),
     *       which is 6.4x the standard output rate (1e-5). The Python SDK
     *       ({@code openai_chat_completions_usage.CompletionTokensDetails.audio_tokens}) flattens
     *       the count under {@code original_usage.completion_tokens_details.audio_tokens}; the
     *       bare OTel key {@code completion_tokens_details.audio_tokens} is the documented
     *       fallback.</li>
     *   <li>{@code gpt-4o-mini} has no {@code output_cost_per_audio_token}, so
     *       {@code outputAudioRate == 0} and the audio token key in usage is ignored — every
     *       completion token bills at the standard output rate.</li>
     * </ul>
     */
    @ParameterizedTest(name = "{0} with key={1}")
    @MethodSource("provideAudioCompletionTokenCases")
    void calculateCostBillsAudioCompletionTokensAtTheConfiguredRate(
            String model, String audioUsageKey, String expectedCost) {
        Map<String, Integer> usage = Map.of(
                "prompt_tokens", 200,
                "completion_tokens", 500,
                audioUsageKey, 200);

        BigDecimal cost = CostService.calculateCost(model, "openai", usage, null);

        assertThat(cost).isEqualByComparingTo(expectedCost);
    }

    private static Stream<Arguments> provideAudioCompletionTokenCases() {
        // gpt-audio-1.5: input 2.5e-6, output 1e-5, output_audio 6.4e-5
        // non-audio completion = 500 - 200 = 300
        // 200 * 2.5e-6 + 300 * 1e-5 + 200 * 6.4e-5 = 0.0005 + 0.003 + 0.0128 = 0.0163
        // gpt-4o-mini: input 1.5e-7, output 6e-7 (no audio rate; audio key is ignored)
        // 200 * 1.5e-7 + 500 * 6e-7 = 0.00003 + 0.0003 = 0.00033
        return Stream.of(
                Arguments.of("gpt-audio-1.5",
                        "original_usage.completion_tokens_details.audio_tokens", "0.0163"),
                Arguments.of("gpt-audio-1.5",
                        "completion_tokens_details.audio_tokens", "0.0163"),
                Arguments.of("gpt-4o-mini",
                        "original_usage.completion_tokens_details.audio_tokens", "0.00033"));
    }

    @Test
    void calculateCostUsesAnthropicCacheCalculatorForClaudeOnVertexAI() {
        // Claude models hosted on Google Vertex AI ship under the litellm_provider
        // "vertex_ai-anthropic_models" (canonical provider "anthropic_vertexai"), separate from
        // the bare-Anthropic and Bedrock paths. Without an entry in PROVIDERS_CACHE_COST_CALCULATOR
        // these requests fell through to textGenerationCost, so prompt-cache tokens were billed
        // at the full input rate instead of the configured cache-read rate.
        Map<String, Integer> usage = Map.of(
                "prompt_tokens", 1000,
                "completion_tokens", 100,
                "original_usage.input_tokens", 1000,
                "original_usage.output_tokens", 100,
                "original_usage.cache_read_input_tokens", 200,
                "original_usage.cache_creation_input_tokens", 50);

        BigDecimal cost = CostService.calculateCost("vertex_ai/claude-haiku-4-5", "anthropic_vertexai", usage, null);

        // vertex_ai/claude-haiku-4-5 (vertex_ai-anthropic_models):
        // input 1e-6, output 5e-6, cache_read 1e-7, cache_creation 1.25e-6
        // Anthropic shape: prompt_tokens EXCLUDES cached tokens, so we sum each bucket at its own rate.
        // 1000*1e-6 + 100*5e-6 + 50*1.25e-6 + 200*1e-7
        // = 0.001 + 0.0005 + 0.0000625 + 0.00002 = 0.0015825
        assertThat(cost).isEqualByComparingTo("0.0015825");
    }

    /**
     * Whole-prompt tier semantics for {@code *_above_200k_tokens} rates (issue #6982):
     * once the prompt strictly exceeds 200K every token bills at the tier rate; exactly at
     * the threshold the base rate still applies.
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("provideGeminiAbove200kTierCases")
    void calculateCostAppliesAbove200kTierPricingForGemini_issue6982(String description, int promptTokens,
            String expectedCost) {
        Map<String, Integer> usage = Map.of(
                "prompt_tokens", promptTokens,
                "completion_tokens", 1_000,
                "original_usage.prompt_token_count", promptTokens,
                "original_usage.candidates_token_count", 1_000);

        BigDecimal cost = CostService.calculateCost("gemini-2.5-pro", "google_vertexai", usage, null);

        assertThat(cost).isEqualByComparingTo(expectedCost);
    }

    private static Stream<Arguments> provideGeminiAbove200kTierCases() {
        // gemini-2.5-pro base: input 1.25e-6 / output 1e-5; above_200k: input 2.5e-6 / output 1.5e-5.
        return Stream.of(
                // 200_000 * 1.25e-6 + 1_000 * 1e-5 = 0.25 + 0.01 = 0.26
                Arguments.of("at threshold uses base rate", 200_000, "0.26"),
                // 300_000 * 2.5e-6 + 1_000 * 1.5e-5 = 0.75 + 0.015 = 0.765
                Arguments.of("above threshold uses tier rate", 300_000, "0.765"));
    }

    /**
     * Whole-prompt tier semantics for {@code *_above_128k_tokens} rates: once the prompt strictly
     * exceeds 128K every token bills at the tier rate; exactly at the threshold the base rate
     * still applies. Only OpenRouter rows still publish a priced 128K tier, since LiteLLM retired
     * the Gemini 1.5 generation that used to carry it.
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("provideAbove128kTierCases")
    void calculateCostAppliesAbove128kTierPricing(String description, int promptTokens, String expectedCost) {
        Map<String, Integer> usage = Map.of(
                "prompt_tokens", promptTokens,
                "completion_tokens", 1_000);

        BigDecimal cost = CostService.calculateCost("openrouter/bytedance-seed/seed-2.0-lite", "openrouter", usage,
                null);

        assertThat(cost).isEqualByComparingTo(expectedCost);
    }

    private static Stream<Arguments> provideAbove128kTierCases() {
        // bytedance-seed/seed-2.0-lite base: input 2.5e-7 / output 2e-6; above_128k: input 5e-7 / output 4e-6.
        return Stream.of(
                // 128_000 * 2.5e-7 + 1_000 * 2e-6 = 0.032 + 0.002 = 0.034
                Arguments.of("at threshold uses base rate", 128_000, "0.034"),
                // 200_000 * 5e-7 + 1_000 * 4e-6 = 0.1 + 0.004 = 0.104
                Arguments.of("above threshold uses tier rate", 200_000, "0.104"));
    }

    /**
     * Whole-prompt tier semantics for {@code *_above_272k_tokens} rates: once the prompt strictly
     * exceeds 272K every token bills at the tier rate. Reachable models include the OpenAI GPT-5.4
     * and GPT-5.5 families (and their Azure-hosted twins). {@code gpt-5.4} publishes cache rates
     * too, so it routes through {@link SpanCostCalculator#textGenerationWithCacheCostOpenAI} —
     * confirming that the effective-rate helpers cover the OpenAI cache path, not just the Google
     * and Anthropic ones.
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("provideGpt54Above272kTierCases")
    void calculateCostAppliesAbove272kTierPricingForOpenAI(String description, int promptTokens,
            String expectedCost) {
        Map<String, Integer> usage = Map.of(
                "prompt_tokens", promptTokens,
                "completion_tokens", 1_000,
                "original_usage.prompt_tokens", promptTokens,
                "original_usage.completion_tokens", 1_000);

        BigDecimal cost = CostService.calculateCost("gpt-5.4", "openai", usage, null);

        assertThat(cost).isEqualByComparingTo(expectedCost);
    }

    /**
     * A gpt-6-luna Decisions call as its online-evaluation span records it: OpenAI's usage, no output tokens and no
     * reported cost. Its Decisions rates equal its chat rates, so the chat price applies, under the dated model id
     * the response names.
     */
    @Test
    void calculateCostPricesGpt6LunaDecisionsUsage() {
        Map<String, Integer> usage = Map.of(
                "prompt_tokens", 2_000,
                "completion_tokens", 0,
                "total_tokens", 2_000,
                "cache_read_input_tokens", 1_024);

        BigDecimal cost = CostService.calculateCost("gpt-6-luna-2026-09-22", "openai", usage, null);

        // (2_000 - 1_024) * 1e-7 + 1_024 * 1e-8
        assertThat(cost).isEqualByComparingTo("0.00010784");
    }

    private static Stream<Arguments> provideGpt54Above272kTierCases() {
        // gpt-5.4 base: input 2.5e-6 / output 1.5e-5; above_272k: input 5e-6 / output 2.25e-5.
        return Stream.of(
                // 272_000 * 2.5e-6 + 1_000 * 1.5e-5 = 0.68 + 0.015 = 0.695
                Arguments.of("at threshold uses base rate", 272_000, "0.695"),
                // 300_000 * 5e-6 + 1_000 * 2.25e-5 = 1.5 + 0.0225 = 1.5225
                Arguments.of("above threshold uses tier rate", 300_000, "1.5225"));
    }

    /**
     * Tier thresholds are parsed while the price table loads. An int overflow would bill every prompt at the tier rate,
     * and a NumberFormatException would stop the price table, and with it span ingestion, from loading. So a threshold
     * of seven digits or more, too large for any prompt, isn't read as a tier.
     */
    @Test
    void promptTierRateSkipsAThresholdTooLargeForAnyPrompt() {
        assertThat(ModelPriceTable.PROMPT_TIER_RATE.matcher("input_cost_per_token_above_99999999999k_tokens").matches())
                .isFalse();
        assertThat(ModelPriceTable.PROMPT_TIER_RATE.matcher("input_cost_per_token_above_1000000k_tokens").matches())
                .isFalse();
        assertThat(ModelPriceTable.PROMPT_TIER_RATE.matcher("input_cost_per_token_above_999999k_tokens").matches())
                .isTrue();

        var modelCost = JsonUtils.treeToValue(JsonUtils.getJsonNodeFromString("""
                {"litellm_provider": "openai", "input_cost_per_token": 1e-06,
                 "input_cost_per_token_above_999999k_tokens": 2e-06,
                 "input_cost_per_token_above_1000000k_tokens": 3e-06,
                 "input_cost_per_token_above_99999999999k_tokens": 4e-06}"""), ModelCostData.class);

        assertThat(ModelPriceTable.buildModelPrice("gpt-huge-tiers", modelCost).promptTiers())
                .singleElement()
                .satisfies(tier -> {
                    assertThat(tier.threshold()).isEqualTo(999_999_000);
                    assertThat(tier.inputPrice()).isEqualByComparingTo("2e-06");
                });
    }

    /** A price row that doesn't read as one would stop the price table from loading, and with it span ingestion. */
    @Test
    void aPriceRowThatDoesNotReadAsAPriceSkipsOnlyItsModel() {
        var rows = Map.of(
                "gpt-good", JsonUtils.getJsonNodeFromString(
                        "{\"litellm_provider\": \"openai\", \"input_cost_per_token\": 1e-06}"),
                "gpt-rate-as-object", JsonUtils.getJsonNodeFromString(
                        "{\"litellm_provider\": \"openai\", \"input_cost_per_token\": {\"usd\": 1e-06}}"),
                "gpt-null-row", JsonUtils.getJsonNodeFromString("null"),
                "gpt-number-row", JsonUtils.getJsonNodeFromString("1e-06"));

        assertThat(ModelPriceTable.toModelCosts("test prices", rows)).containsOnlyKeys("gpt-good");
    }

    @ParameterizedTest
    @ValueSource(strings = {"n/a", ""})
    void aRateThatIsNotANumberSkipsOnlyItsModel(String rate) {
        var modelCost = ModelCostData.builder().litellmProvider("openai").inputCostPerToken(rate).build();

        assertThat(ModelPriceTable.buildModelPrice("gpt-bad-rate", modelCost)).isNull();
    }

    /** Base rates are read as strings, so a tier rate written as one is billed like them, not dropped. */
    @Test
    void aTierRateWrittenAsAStringIsBilled() {
        var modelCost = JsonUtils.treeToValue(JsonUtils.getJsonNodeFromString("""
                {"litellm_provider": "anthropic", "input_cost_per_token": "3e-06",
                 "input_cost_per_token_above_200k_tokens": "6e-06"}"""), ModelCostData.class);

        assertThat(ModelPriceTable.buildModelPrice("claude-string-tier", modelCost).promptTiers())
                .singleElement()
                .satisfies(tier -> {
                    assertThat(tier.threshold()).isEqualTo(200_000);
                    assertThat(tier.inputPrice()).isEqualByComparingTo("6e-06");
                });
    }

    @ParameterizedTest
    @ValueSource(strings = {"n/a", ""})
    void aTierRateThatIsNotANumberSkipsOnlyItsModel(String rate) {
        var modelCost = ModelCostData.builder().litellmProvider("anthropic").inputCostPerToken("3e-06")
                .otherFields(Map.of("input_cost_per_token_above_200k_tokens", JsonUtils.valueToTree(rate)))
                .build();

        assertThat(ModelPriceTable.buildModelPrice("claude-bad-tier-rate", modelCost)).isNull();
    }

    @Test
    void calculateCostUsesGoogleCacheCalculatorWhenCachePricesConfigured_issue6976() {
        Map<String, Integer> usage = Map.of(
                "prompt_tokens", 1000,
                "completion_tokens", 100,
                "original_usage.prompt_token_count", 1000,
                "original_usage.candidates_token_count", 100,
                "original_usage.cached_content_token_count", 400);

        BigDecimal cost = CostService.calculateCost("gemini-2.5-flash", "google_vertexai", usage, null);

        // gemini-2.5-flash: input 3e-7, output 2.5e-6, cache_read 3e-8
        // non-cached input = 1000 - 400 = 600 -> 600*3e-7 + 100*2.5e-6 + 400*3e-8
        // = 0.00018 + 0.00025 + 0.000012 = 0.000442
        assertThat(cost).isEqualByComparingTo("0.000442");
    }

    /**
     * Cache tokens are read from whichever usage shape the client sent, whatever the provider (issue #7773). The
     * payloads are the ones of PR #8723.
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("provideCacheUsageShapeCases")
    void calculateCostReadsCacheTokensFromAnyUsageShape_issue7773(String description, String model,
            String provider, Map<String, Integer> usage, String expectedCost) {
        BigDecimal cost = CostService.calculateCost(model, provider, usage, null);

        assertThat(cost).isEqualByComparingTo(expectedCost);
    }

    private static Stream<Arguments> provideCacheUsageShapeCases() {
        // claude-haiku-4-5 (anthropic): input 1e-6, output 5e-6, cache_read 1e-7, cache_creation 1.25e-6
        // gpt-4o (openai): input 2.5e-6, output 1e-5, cache_read 1.25e-6, no cache_creation rate
        // deepinfra/anthropic/claude-3-7-sonnet-latest: input 3.3e-6, output 1.65e-5, cache_read 3.3e-7,
        // no cache_creation rate
        // anthropic.claude-3-5-haiku-20241022-v1:0 (bedrock): input 8e-7, output 4e-6, cache_read 8e-8,
        // cache_creation 1e-6
        return Stream.of(
                // 800*1e-6 + 200*1e-7 + 100*5e-6
                Arguments.of("OpenAI shape on anthropic provider", "claude-haiku-4-5", "anthropic",
                        Map.of("prompt_tokens", 1000, "completion_tokens", 100,
                                "original_usage.prompt_tokens", 1000,
                                "original_usage.completion_tokens", 100,
                                "original_usage.prompt_tokens_details.cached_tokens", 200),
                        "0.00132"),
                Arguments.of("OpenAI shape with zero Anthropic cache key", "claude-haiku-4-5", "anthropic",
                        Map.of("prompt_tokens", 1000, "completion_tokens", 100,
                                "original_usage.prompt_tokens", 1000,
                                "original_usage.completion_tokens", 100,
                                "original_usage.prompt_tokens_details.cached_tokens", 200,
                                "original_usage.cache_read_input_tokens", 0),
                        "0.00132"),
                // OpenAI Responses usage: input_tokens includes input_tokens_details.cached_tokens.
                Arguments.of("OpenAI responses shape on anthropic provider", "claude-haiku-4-5", "anthropic",
                        Map.of("prompt_tokens", 1000, "completion_tokens", 100,
                                "original_usage.input_tokens", 1000,
                                "original_usage.output_tokens", 100,
                                "original_usage.input_tokens_details.cached_tokens", 200),
                        "0.00132"),
                // The SDK's prompt_tokens (1200) is input_tokens plus the cache, so input_tokens excludes it:
                // 1000*3.3e-6 + 200*3.3e-7 + 100*1.65e-5
                Arguments.of("Anthropic shape on deepinfra provider",
                        "deepinfra/anthropic/claude-3-7-sonnet-latest", "deepinfra",
                        Map.of("prompt_tokens", 1200, "completion_tokens", 100,
                                "original_usage.input_tokens", 1000,
                                "original_usage.output_tokens", 100,
                                "original_usage.cache_read_input_tokens", 200),
                        "0.005016"),
                // Cache writes without a rate of their own bill at the input rate:
                // 1000*3.3e-6 + 200*3.3e-7 + 50*3.3e-6 + 100*1.65e-5. #8723 expected 0.005775, which bills the
                // 200 cache reads at the full input rate.
                Arguments.of("Anthropic shape with unpriced cache creation falls back",
                        "deepinfra/anthropic/claude-3-7-sonnet-latest", "deepinfra",
                        Map.of("prompt_tokens", 1250, "completion_tokens", 100,
                                "original_usage.input_tokens", 1000,
                                "original_usage.output_tokens", 100,
                                "original_usage.cache_read_input_tokens", 200,
                                "original_usage.cache_creation_input_tokens", 50),
                        "0.005181"),
                Arguments.of("Bedrock shape on anthropic provider", "claude-haiku-4-5", "anthropic",
                        Map.of("prompt_tokens", 1000, "completion_tokens", 100,
                                "original_usage.inputTokens", 800,
                                "original_usage.outputTokens", 100,
                                "original_usage.cacheReadInputTokens", 200),
                        "0.00132"),
                // 800*1e-6 + 200*1e-7 + 50*1.25e-6 + 100*5e-6
                Arguments.of("Bedrock shape with cache writes on anthropic provider", "claude-haiku-4-5",
                        "anthropic",
                        Map.of("prompt_tokens", 1050, "completion_tokens", 100,
                                "original_usage.inputTokens", 800,
                                "original_usage.outputTokens", 100,
                                "original_usage.cacheReadInputTokens", 200,
                                "original_usage.cacheWriteInputTokens", 50),
                        "0.0013825"),
                // 1000*8e-7 + 200*8e-8 + 50*1e-6 + 100*4e-6
                Arguments.of("Anthropic shape with cache creation on bedrock provider",
                        "anthropic.claude-3-5-haiku-20241022-v1:0", "bedrock",
                        Map.of("prompt_tokens", 1250, "completion_tokens", 100,
                                "original_usage.input_tokens", 1000,
                                "original_usage.output_tokens", 100,
                                "original_usage.cache_read_input_tokens", 200,
                                "original_usage.cache_creation_input_tokens", 50),
                        "0.001266"),
                Arguments.of("OpenAI responses shape without aliases", "claude-haiku-4-5", "anthropic",
                        Map.of("original_usage.input_tokens", 1000,
                                "original_usage.output_tokens", 100,
                                "original_usage.input_tokens_details.cached_tokens", 200),
                        "0.00132"),
                // 800*2.5e-6 + 200*1.25e-6 + 100*1e-5
                Arguments.of("Gemini shape on openai provider", "gpt-4o", "openai",
                        Map.of("prompt_tokens", 1000, "completion_tokens", 100,
                                "original_usage.prompt_token_count", 1000,
                                "original_usage.candidates_token_count", 100,
                                "original_usage.cached_content_token_count", 200),
                        "0.00325"),
                Arguments.of("OpenAI shape without cache tokens unchanged", "claude-haiku-4-5", "anthropic",
                        Map.of("prompt_tokens", 1000, "completion_tokens", 100,
                                "original_usage.prompt_tokens", 1000,
                                "original_usage.completion_tokens", 100,
                                "original_usage.prompt_tokens_details.cached_tokens", 0),
                        "0.0015"),
                // Bare keys on an Anthropic span read as Anthropic's, cache on top of the input:
                // 1000*1e-6 + 200*1e-7 + 100*5e-6
                Arguments.of("bare cache key unchanged", "claude-haiku-4-5", "anthropic",
                        Map.of("prompt_tokens", 1000, "completion_tokens", 100,
                                "cache_read_input_tokens", 200),
                        "0.00152"),
                // Without an input count of its own, the prompt count is taken to include the cache:
                // 800*2.5e-6 + 200*1.25e-6 + 100*1e-5. #8723 expected 0.0035, which ignores the cache reads.
                Arguments.of("Anthropic cache key without its input count", "gpt-4o", "openai",
                        Map.of("prompt_tokens", 1000, "completion_tokens", 100,
                                "original_usage.cache_read_input_tokens", 200),
                        "0.00325"),
                // LiteLLM reports one cache read under both names, and its prompt_tokens includes it:
                // 1000*1e-6 + 200*1e-7 + 100*5e-6. #8723 expected 0.00172, which bills the cache twice.
                Arguments.of("mixed shapes", "claude-haiku-4-5", "anthropic",
                        Map.of("prompt_tokens", 1200, "completion_tokens", 100,
                                "original_usage.prompt_tokens", 1200,
                                "original_usage.prompt_tokens_details.cached_tokens", 200,
                                "original_usage.cache_read_input_tokens", 200),
                        "0.00152"));
    }

    @ParameterizedTest
    @MethodSource("provideAudioSpeechModels")
    void calculateCostForAudioSpeech(String model, int inputCharacters, String expectedCost) {
        BigDecimal cost = CostService.calculateCost(model, "openai",
                Map.of("input_characters", inputCharacters), null);

        assertThat(cost).isEqualByComparingTo(expectedCost);
    }

    private static Stream<Arguments> provideAudioSpeechModels() {
        return Stream.of(
                // tts-1 at $0.000015 per character, 1000 characters → $0.015
                Arguments.of("tts-1", 1000, "0.015"),
                // tts-1-hd at $0.000030 per character, 500 characters → $0.015
                Arguments.of("tts-1-hd", 500, "0.015"));
    }

    @Test
    void calculateCostForAudioSpeechWithOriginalUsagePrefix() {
        // SDK 1.6.0+ sends usage with original_usage. prefix
        BigDecimal cost = CostService.calculateCost("tts-1", "openai",
                Map.of("original_usage.input_characters", 1000), null);

        assertThat(cost).isEqualByComparingTo("0.015");
    }

    @Test
    void calculateCostFallsBackToMetadataWhenNoMatchingModelFound() {
        ObjectNode metadata = OBJECT_MAPPER.createObjectNode();
        metadata.putObject("cost")
                .put("currency", "USD")
                .put("total_cost", 0.42);

        BigDecimal cost = CostService.calculateCost("unknown-model", "unknown", Map.of(), metadata);

        assertThat(cost).isEqualByComparingTo("0.42");
    }

    @ParameterizedTest
    @CsvSource({
            "openai.responses, openai, gpt-6-luna",
            "openai.completion, text-completion-openai, gpt-3.5-turbo-instruct",
            "azure.responses, azure, gpt-4o",
            "azure.completion, azure_text, gpt-3.5-turbo-instruct-0914",
            "anthropic.messages, anthropic, claude-sonnet-4-5",
            "google.generative-ai, gemini, gemini-2.5-flash",
            "google.vertex.chat, vertex_ai, gemini-2.5-flash",
            "vertex.anthropic.messages, vertex_ai-anthropic_models, claude-sonnet-4-5",
            "amazon-bedrock, bedrock, anthropic.claude-3-5-sonnet-20241022-v2:0",
            "bedrock.anthropic.messages, bedrock, anthropic.claude-sonnet-4-5-20250929-v1:0",
            "azure.deepseek, azure_ai, deepseek-v3.2",
            "xai.responses, xai, grok-4.3"})
    void calculateCostPricesVercelAiSdkProviderNames(String aiSdkProvider, String provider, String model) {
        var usage = Map.of("prompt_tokens", 1000, "completion_tokens", 500, "total_tokens", 1500);

        BigDecimal cost = CostService.calculateCost(model, aiSdkProvider, usage, null);

        assertThat(cost).isPositive()
                .isEqualByComparingTo(CostService.calculateCost(model, provider, usage, null));
    }

    /**
     * Test for issue #4114: Cost estimate not showing for recent Claude models.
     *
     * This test verifies that model names with dots (e.g., "claude-3.5-sonnet")
     * are correctly normalized to hyphens (e.g., "claude-3-5-sonnet") to match
     * the pricing database format. It also tests case insensitivity and backwards
     * compatibility.
     *
     * Parameterized test covering both positive (cost > 0) and edge (cost = 0) cases.
     */
    @ParameterizedTest
    @MethodSource("provideModelNamesForNormalization")
    void calculateCost_shouldNormalizeModelNames_issue4114(String modelName, String provider, boolean shouldHaveCost) {
        Map<String, Integer> usage = Map.of(
                "original_usage.input_tokens", 1000,
                "original_usage.output_tokens", 500);

        BigDecimal cost = CostService.calculateCost(modelName, provider, usage, null);

        if (shouldHaveCost) {
            assertThat(cost).isGreaterThan(BigDecimal.ZERO);
        } else {
            assertThat(cost).isEqualTo(BigDecimal.ZERO);
        }
    }

    private static Stream<Arguments> provideModelNamesForNormalization() {
        return Stream.of(
                // Dot notation should work (normalized to hyphens)
                Arguments.of("claude-opus-4.5-20251101", "anthropic", true),
                Arguments.of("claude-sonnet-4.5", "anthropic", true),
                Arguments.of("claude-haiku-4.5", "anthropic", true),
                Arguments.of("claude-sonnet-4.5-20250929", "anthropic", true),
                Arguments.of("claude-haiku-4.5-20251001", "anthropic", true),

                // Case insensitivity should work
                Arguments.of("Claude-Opus-4.5-20251101", "anthropic", true),
                Arguments.of("CLAUDE-SONNET-4.5", "anthropic", true),

                // Backwards compatibility - exact matches still work
                Arguments.of("claude-opus-4-5-20251101", "anthropic", true),
                Arguments.of("claude-haiku-4-5", "anthropic", true),
                Arguments.of("claude-sonnet-4-5", "anthropic", true),

                // Provider prefix + dot notation should work (prefix stripped, then dots normalized)
                Arguments.of("anthropic/claude-opus-4.5-20251101", "anthropic", true),
                Arguments.of("anthropic/claude-sonnet-4.5", "anthropic", true),

                // Provider prefix + case variation should work
                Arguments.of("anthropic/Claude-Opus-4.5-20251101", "anthropic", true),

                // Unknown models should gracefully return zero
                Arguments.of("claude-3.5.1", "anthropic", false),
                Arguments.of("unknown-model-with-dots.1.2.3", "unknown", false));
    }

    /**
     * Before the fix these priced at $0: each lower-case retry was skipped when the name differed from its
     * lower-case form only in letter case, and these providers' price table keys are lower case.
     */
    @ParameterizedTest
    @MethodSource("provideUpperCaseModelNames")
    void calculateCost_upperCaseNamePricesLikeLowerCase(String upperCaseName, String lowerCaseName,
            String provider, String expectedCost) {
        Map<String, Integer> usage = Map.of(
                "prompt_tokens", 1000,
                "completion_tokens", 500);

        BigDecimal lowerCaseCost = CostService.calculateCost(lowerCaseName, provider, usage, null);
        BigDecimal upperCaseCost = CostService.calculateCost(upperCaseName, provider, usage, null);

        assertThat(lowerCaseCost).isEqualByComparingTo(expectedCost);
        assertThat(upperCaseCost).isEqualByComparingTo(expectedCost);
    }

    private static Stream<Arguments> provideUpperCaseModelNames() {
        return Stream.of(
                // 1000*2.5e-7 + 500*2e-6
                Arguments.of("GPT-5-MINI", "gpt-5-mini", "openai", "0.00125"),
                // 1000*2.5e-6 + 500*1e-5
                Arguments.of("Gpt-4o", "gpt-4o", "openai", "0.0075"),
                // 1000*2e-6 + 500*8e-6
                Arguments.of("GPT-4.1", "gpt-4.1", "openai", "0.006"),
                // 1000*1.75e-6 + 500*1.4e-5
                Arguments.of("GPT-5.2", "gpt-5.2", "openai", "0.00875"),
                Arguments.of("openai/GPT-5-MINI", "gpt-5-mini", "openai", "0.00125"),
                // 1000*5e-6 + 500*2.5e-5
                Arguments.of("ANTHROPIC.CLAUDE-OPUS-4-6-V1", "anthropic.claude-opus-4-6-v1", "bedrock", "0.0175"),
                Arguments.of("GPT-5-MINI-2025-08-07", "gpt-5-mini-2025-08-07", "openai", "0.00125"));
    }

    @ParameterizedTest
    @MethodSource("provideModelNamesWithDateSuffixes")
    void calculateCost_shouldStripDateSuffixes_issue5018(String modelName, String provider) {
        Map<String, Integer> usage = Map.of(
                "prompt_tokens", 1000,
                "completion_tokens", 500);

        BigDecimal cost = CostService.calculateCost(modelName, provider, usage, null);

        assertThat(cost).isGreaterThan(BigDecimal.ZERO);
    }

    @Test
    void calculateCost_shouldReturnZeroForUnknownModelWithDateSuffix_issue5018() {
        Map<String, Integer> usage = Map.of(
                "prompt_tokens", 1000,
                "completion_tokens", 500);

        BigDecimal cost = CostService.calculateCost("unknown-model-2025-12-17", "openai", usage, null);

        assertThat(cost).isEqualTo(BigDecimal.ZERO);
    }

    /**
     * A compact-dated name must price at exactly the rate of the base model it normalizes to,
     * not merely at some non-zero rate -- that is what distinguishes a real price-table hit from
     * an accidental one. Every case below was observed in production traffic routed through an
     * enterprise gateway, which emits Anthropic ids in reversed family/version order with a
     * compact date. Before the fix each of these resolved to DEFAULT_COST and reported $0.00.
     */
    @ParameterizedTest
    @MethodSource("provideCompactDatedModelNamesWithBaseEquivalent")
    void calculateCost_compactDateSuffixPricesSameAsBaseModel(String datedModelName, String baseModelName,
            String provider) {
        Map<String, Integer> usage = Map.of(
                "prompt_tokens", 1000,
                "completion_tokens", 500);

        BigDecimal datedCost = CostService.calculateCost(datedModelName, provider, usage, null);
        BigDecimal baseCost = CostService.calculateCost(baseModelName, provider, usage, null);

        assertThat(baseCost).isGreaterThan(BigDecimal.ZERO);
        assertThat(datedCost).isEqualByComparingTo(baseCost);
    }

    private static Stream<Arguments> provideCompactDatedModelNamesWithBaseEquivalent() {
        return Stream.of(
                // Reversed family/version order reaches the price row through an `alias_of` entry,
                // which is only reachable once the compact date is stripped.
                Arguments.of("anthropic/claude-4.6-opus-20260205", "claude-opus-4-6", "anthropic"),
                Arguments.of("anthropic/claude-4.6-sonnet-20260217", "claude-sonnet-4-6", "anthropic"),
                Arguments.of("anthropic/claude-4.5-haiku-20251001", "claude-haiku-4-5", "anthropic"),
                // Same path without the provider prefix.
                Arguments.of("claude-4.6-opus-20260205", "claude-opus-4-6", "anthropic"),
                // Canonical order, compact date, dot form: reaches the row via dot normalization.
                Arguments.of("claude-opus-4.6-20260205", "claude-opus-4-6", "anthropic"));
    }

    @Test
    void calculateCost_shouldReturnZeroForUnknownModelWithCompactDateSuffix() {
        Map<String, Integer> usage = Map.of(
                "prompt_tokens", 1000,
                "completion_tokens", 500);

        BigDecimal cost = CostService.calculateCost("unknown-model-20251217", "openai", usage, null);

        assertThat(cost).isEqualTo(BigDecimal.ZERO);
    }

    /**
     * The month/day ranges in the pattern keep an arbitrary 8-digit build or revision number from
     * being mistaken for a date and silently collapsing a distinct model onto another model's row.
     */
    @ParameterizedTest
    @ValueSource(strings = {"gpt-5.2-99999999", "gpt-5.2-20251345", "gpt-5.2-12345678"})
    void calculateCost_shouldNotStripNonDateEightDigitSuffix(String modelName) {
        Map<String, Integer> usage = Map.of(
                "prompt_tokens", 1000,
                "completion_tokens", 500);

        BigDecimal cost = CostService.calculateCost(modelName, "openai", usage, null);

        assertThat(cost).isEqualTo(BigDecimal.ZERO);
    }

    /**
     * Test for issue #5621: LiteLLM OTel model names with provider prefix not found in pricing table.
     *
     * LiteLLM sends model names with provider prefix via gen_ai.request.model
     * (e.g. "openai/gpt-4o", "anthropic/claude-3-5-sonnet-20241022").
     * These should be stripped before lookup to match the stored keys.
     */
    @ParameterizedTest
    @MethodSource("provideModelNamesWithProviderPrefix")
    void calculateCost_shouldStripProviderPrefix_issue5621(String modelName, String provider) {
        Map<String, Integer> usage = Map.of(
                "prompt_tokens", 1000,
                "completion_tokens", 500);

        BigDecimal cost = CostService.calculateCost(modelName, provider, usage, null);

        assertThat(cost).isGreaterThan(BigDecimal.ZERO);
    }

    private static Stream<Arguments> provideModelNamesWithProviderPrefix() {
        return Stream.of(
                Arguments.of("openai/gpt-4o", "openai"),
                Arguments.of("openai/gpt-4o-mini", "openai"),
                Arguments.of("anthropic/claude-opus-4-5-20251101", "anthropic"),
                Arguments.of("anthropic/claude-haiku-4-5-20251001", "anthropic"));
    }

    /**
     * Online evaluation resolves models to LlmProvider serialized values ("gemini", "vertex-ai") that
     * differ from the canonical price-table vocabulary ("google_ai", "google_vertexai"). calculateCost
     * must map them so every provider selectable for online evaluation is cost-tracked instead of
     * silently pricing at zero.
     */
    @ParameterizedTest
    @MethodSource
    void calculateCost_mapsOnlineEvaluationProviderNames(String modelName, String provider) {
        Map<String, Integer> usage = Map.of("prompt_tokens", 1000, "completion_tokens", 500);

        BigDecimal cost = CostService.calculateCost(modelName, provider, usage, null);

        assertThat(cost).isGreaterThan(BigDecimal.ZERO);
    }

    private static Stream<Arguments> calculateCost_mapsOnlineEvaluationProviderNames() {
        return Stream.of(
                Arguments.of("gemini-2.5-flash", "gemini"), // -> google_ai
                Arguments.of("vertex_ai/gemini-2.5-flash", "vertex-ai")); // -> google_vertexai
    }

    /**
     * Overrides file: alias entries should resolve to the target's pricing.
     */
    @ParameterizedTest
    @MethodSource("provideOverrideAliases")
    void calculateCost_overrideAliasResolvesToTargetPricing(String aliasName, String targetName, String provider) {
        Map<String, Integer> usage = Map.of(
                "prompt_tokens", 1000,
                "completion_tokens", 500);

        BigDecimal aliasCost = CostService.calculateCost(aliasName, provider, usage, null);
        BigDecimal targetCost = CostService.calculateCost(targetName, provider, usage, null);

        assertThat(aliasCost).isGreaterThan(BigDecimal.ZERO);
        assertThat(aliasCost).isEqualByComparingTo(targetCost);
    }

    private static Stream<Arguments> provideOverrideAliases() {
        return Stream.of(
                Arguments.of("claude-4-5-haiku", "claude-haiku-4-5", "anthropic"),
                Arguments.of("claude-4-5-opus", "claude-opus-4-5", "anthropic"),
                Arguments.of("claude-4-5-sonnet", "claude-sonnet-4-5", "anthropic"),
                Arguments.of("claude-4-6-opus", "claude-opus-4-6", "anthropic"),
                Arguments.of("claude-4-6-sonnet", "claude-sonnet-4-6", "anthropic"),
                Arguments.of("claude-4-7-opus", "claude-opus-4-7", "anthropic"));
    }

    /**
     * Overrides file: aliases must be reachable via the existing dot→hyphen normalization,
     * which is how EIS-style names like "claude-4.5-haiku" resolve to the alias key
     * "claude-4-5-haiku" and from there to the target "claude-haiku-4-5".
     */
    @Test
    void calculateCost_overrideAliasReachableViaDotNormalization() {
        Map<String, Integer> usage = Map.of(
                "prompt_tokens", 1000,
                "completion_tokens", 500);

        BigDecimal dotFormCost = CostService.calculateCost("claude-4.5-haiku", "anthropic", usage, null);
        BigDecimal canonicalCost = CostService.calculateCost("claude-haiku-4-5", "anthropic", usage, null);

        assertThat(dotFormCost).isGreaterThan(BigDecimal.ZERO);
        assertThat(dotFormCost).isEqualByComparingTo(canonicalCost);
    }

    /**
     * Overrides file: brand-new entries (models absent from upstream LiteLLM) must produce non-zero cost.
     */
    @ParameterizedTest
    @MethodSource("provideOverrideNewEntries")
    void calculateCost_overrideNewEntry(String model, String provider) {
        Map<String, Integer> usage = Map.of(
                "prompt_tokens", 1000,
                "completion_tokens", 500);

        BigDecimal cost = CostService.calculateCost(model, provider, usage, null);

        assertThat(cost).isGreaterThan(BigDecimal.ZERO);
    }

    private static Stream<Arguments> provideOverrideNewEntries() {
        return Stream.of(
                Arguments.of("gpt-oss-120b", "openai"),
                Arguments.of("gpt-oss-20b", "openai"),
                Arguments.of("jina-clip-v2", "jina_ai"),
                Arguments.of("jina-embeddings-v3", "jina_ai"),
                Arguments.of("jina-embeddings-v5-omni-nano", "jina_ai"),
                Arguments.of("jina-embeddings-v5-omni-small", "jina_ai"),
                Arguments.of("jina-embeddings-v5-text-nano", "jina_ai"),
                Arguments.of("jina-embeddings-v5-text-small", "jina_ai"),
                Arguments.of("elser_model_2", "elastic"),
                Arguments.of("gemini-3-flash", "google_ai"),
                Arguments.of("gemini-3.1-pro", "google_ai"),
                Arguments.of("gemini-embedding-002", "google_ai"));
    }

    /**
     * Mistral cost tracking: until `mistral` was registered in CostService the entire set of
     * upstream LiteLLM `litellm_provider: "mistral"` rows was dropped at startup, so every
     * Mistral span returned cost = 0. This locks in the upstream rows, Medium 3.5 and Small 4
     * among them, which Opik's overrides priced until upstream did.
     */
    @ParameterizedTest
    @MethodSource("provideMistralModels")
    void calculateCostForMistralModels(String model, String expectedCost) {
        Map<String, Integer> usage = Map.of("prompt_tokens", 1_000_000, "completion_tokens", 1_000_000);

        BigDecimal cost = CostService.calculateCost(model, "mistral", usage, null);

        assertThat(cost).isEqualByComparingTo(expectedCost);
    }

    private static Stream<Arguments> provideMistralModels() {
        return Stream.of(
                // Upstream LiteLLM row: $1.5e-07 in / $1.5e-07 out → 0.15 + 0.15 = 0.30
                // Pinned to a dated id rather than a `-latest` alias: aliases are re-priced upstream
                // whenever Mistral ships a new generation (Small 4 moved `mistral-small-latest` to
                // 1.5e-07 / 6e-07), which breaks an exact-cost assertion on every automated
                // model-prices update. The dated id must also carry no `deprecation_date`, because
                // LiteLLM drops retired rows (it removed `mistral-small-3-2-2506`).
                Arguments.of("ministral-8b-2512", "0.30"),
                // Upstream LiteLLM row: $5e-07 in / $1.5e-06 out → 0.5 + 1.5 = 2.00
                Arguments.of("mistral-large-3", "2.00"),
                // Upstream LiteLLM row: $3e-07 in / $9e-07 out → 0.3 + 0.9 = 1.20
                Arguments.of("codestral-2508", "1.20"),
                // Upstream LiteLLM row: $1.5e-06 in / $7.5e-06 out → 1.5 + 7.5 = 9.00
                Arguments.of("mistral-medium-3-5", "9.00"),
                // Upstream LiteLLM row: $1.5e-07 in / $6e-07 out → 0.15 + 0.6 = 0.75
                Arguments.of("mistral-small-2603", "0.75"));
    }

    /**
     * Overrides file: the Elastic Inference Service resolver stores `microsoft` models under
     * provider=`azure`, so the override row for `azure/multilingual-e5-large` is filed under
     * `azure` and a span emitted with provider=`azure` and the model name must hit it.
     */
    @Test
    void calculateCost_overrideMicrosoftProviderMapsToAzure() {
        Map<String, Integer> usage = Map.of("prompt_tokens", 1000);

        BigDecimal cost = CostService.calculateCost("multilingual-e5-large", "azure", usage, null);

        assertThat(cost).isGreaterThan(BigDecimal.ZERO);
    }

    /**
     * Covers both branches of registering {@code azure} as a canonical provider so that the 199
     * Azure-tagged entries in {@code model_prices_and_context_window.json} (e.g. {@code azure/gpt-4.1},
     * {@code azure/command-r-plus}, all {@code azure/gpt-4o*} and {@code azure/gpt-5*} variants) are
     * no longer silently dropped at load time:
     * <ul>
     *   <li>Azure model with no cache rates falls through to {@link SpanCostCalculator#textGenerationCost}.</li>
     *   <li>Azure model with cache rates routes through
     *       {@link SpanCostCalculator#textGenerationWithCacheCostOpenAI} — Azure-hosted OpenAI models share
     *       the OpenAI usage shape, so cached_tokens are subtracted from prompt_tokens before billing the
     *       remainder at the standard input rate.</li>
     * </ul>
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("provideAzureProviderCases")
    void calculateCostHandlesAzureHostedModels(String description, String model, Map<String, Integer> usage,
            String expectedCost) {
        BigDecimal cost = CostService.calculateCost(model, "azure", usage, null);

        assertThat(cost).isEqualByComparingTo(expectedCost);
    }

    private static Stream<Arguments> provideAzureProviderCases() {
        // azure/mistral-large-2402: input 8e-6, output 2.4e-5 (no cache rates) -> textGenerationCost
        // 1000 * 8e-6 + 200 * 2.4e-5 = 0.008 + 0.0048 = 0.0128
        // azure/gpt-4.1: input 2e-6, output 8e-6, cache_read 5e-7 -> textGenerationWithCacheCostOpenAI
        // non-cached input = 1000 - 300 = 700
        // 700 * 2e-6 + 200 * 8e-6 + 300 * 5e-7 = 0.0014 + 0.0016 + 0.00015 = 0.00315
        return Stream.of(
                Arguments.of("plain text-generation route", "azure/mistral-large-2402",
                        Map.of("prompt_tokens", 1000, "completion_tokens", 200), "0.0128"),
                Arguments.of("cache-aware route via OpenAI calc", "azure/gpt-4.1",
                        Map.of("original_usage.prompt_tokens", 1000,
                                "original_usage.completion_tokens", 200,
                                "original_usage.prompt_tokens_details.cached_tokens", 300),
                        "0.00315"));
    }

    /**
     * Covers registering {@code xai} as a canonical provider so that the xai-tagged entries in
     * {@code model_prices_and_context_window.json} (the grok-3, grok-4 and grok-code families) are
     * no longer silently dropped at load time, and that they route through
     * {@link SpanCostCalculator#textGenerationWithCacheCostOpenAI} — xAI's cost calculator in
     * LiteLLM delegates to {@code generic_cost_per_token} using OpenAI-shape
     * {@code prompt_tokens_details.cached_tokens}, so the same subtract-from-total logic used for
     * OpenAI/Azure applies unchanged here.
     * <p>
     * Both cases take that calculator, because every xai row carrying token rates also publishes
     * {@code cache_read_input_token_cost}. They differ only in whether the usage payload reports
     * cached tokens, which pins down that the subtraction leaves an uncached prompt billed in full.
     * The cache-free {@link SpanCostCalculator#textGenerationCost} route is covered for this same
     * usage shape by the {@code deepinfra} and {@code snowflake} cases.
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("provideXaiProviderCases")
    void calculateCostHandlesXaiModels(String description, String model, Map<String, Integer> usage,
            String expectedCost) {
        BigDecimal cost = CostService.calculateCost(model, "xai", usage, null);

        assertThat(cost).isEqualByComparingTo(expectedCost);
    }

    private static Stream<Arguments> provideXaiProviderCases() {
        // xai/grok-4.3: input 1.25e-6, output 2.5e-6, cache_read 2e-7. Pinned to this row because its
        // rates have held while the grok-2 generation was retired upstream and grok-3 / grok-4 were
        // re-priced; the above_200k tier rates it also publishes stay inactive at a 1000-token prompt.
        // No cached tokens in usage -> the whole prompt bills at the input rate
        // 1000 * 1.25e-6 + 200 * 2.5e-6 = 0.00125 + 0.0005 = 0.00175
        // With cached tokens -> non-cached input = 1000 - 300 = 700
        // 700 * 1.25e-6 + 200 * 2.5e-6 + 300 * 2e-7 = 0.000875 + 0.0005 + 0.00006 = 0.001435
        return Stream.of(
                // Bare usage keys, as logged by SDKs below 1.6.0.
                Arguments.of("cache-aware route, no cached tokens in usage", "xai/grok-4.3",
                        Map.of("prompt_tokens", 1000, "completion_tokens", 200), "0.00175"),
                Arguments.of("cache-aware route via OpenAI calc", "xai/grok-4.3",
                        Map.of("original_usage.prompt_tokens", 1000,
                                "original_usage.completion_tokens", 200,
                                "original_usage.prompt_tokens_details.cached_tokens", 300),
                        "0.001435"));
    }

    /**
     * Covers both branches of registering {@code deepseek} as a canonical provider so that the 12
     * deepseek-tagged entries in {@code model_prices_and_context_window.json} (the
     * {@code deepseek-chat} / {@code deepseek-reasoner} / {@code deepseek/deepseek-v3} /
     * {@code deepseek/deepseek-v4-*} families) are no longer silently dropped at load time:
     * <ul>
     *   <li>DeepSeek model with no cache rates falls through to {@link SpanCostCalculator#textGenerationCost}.</li>
     *   <li>DeepSeek model with cache rates routes through
     *       {@link SpanCostCalculator#textGenerationWithCacheCostOpenAI} — DeepSeek's cost calculator
     *       in LiteLLM ({@code litellm/llms/deepseek/cost_calculator.py}) delegates to
     *       {@code generic_cost_per_token}, so its usage payload follows the same OpenAI shape
     *       (cached tokens flattened under {@code prompt_tokens_details.cached_tokens}).</li>
     * </ul>
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("provideDeepseekProviderCases")
    void calculateCostHandlesDeepseekModels(String description, String model, Map<String, Integer> usage,
            String expectedCost) {
        BigDecimal cost = CostService.calculateCost(model, "deepseek", usage, null);

        assertThat(cost).isEqualByComparingTo(expectedCost);
    }

    private static Stream<Arguments> provideDeepseekProviderCases() {
        // deepseek/deepseek-coder: input 1.4e-7, output 2.8e-7 (no cache rates) -> textGenerationCost
        // 1000 * 1.4e-7 + 200 * 2.8e-7 = 0.00014 + 0.000056 = 0.000196
        // deepseek/deepseek-chat: input 2.8e-7, output 4.2e-7, cache_read 2.8e-8 -> textGenerationWithCacheCostOpenAI
        // non-cached input = 1000 - 300 = 700
        // 700 * 2.8e-7 + 200 * 4.2e-7 + 300 * 2.8e-8 = 0.000196 + 0.000084 + 0.0000084 = 0.0002884
        return Stream.of(
                Arguments.of("plain text-generation route", "deepseek/deepseek-coder",
                        Map.of("prompt_tokens", 1000, "completion_tokens", 200), "0.000196"),
                Arguments.of("cache-aware route via OpenAI calc", "deepseek/deepseek-chat",
                        Map.of("original_usage.prompt_tokens", 1000,
                                "original_usage.completion_tokens", 200,
                                "original_usage.prompt_tokens_details.cached_tokens", 300),
                        "0.0002884"));
    }

    /**
     * Covers registering {@code perplexity} as a canonical provider so that the 16 non-zero-cost
     * entries in {@code model_prices_and_context_window.json} tagged with
     * {@code litellm_provider: "perplexity"} (the {@code sonar} family and legacy
     * {@code perplexity/llama-*} / {@code perplexity/codellama-*} models) are no longer silently
     * dropped at load time. No Perplexity model publishes cache rates today, so all Perplexity
     * requests route through {@link SpanCostCalculator#textGenerationCost}.
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("providePerplexityProviderCases")
    void calculateCostHandlesPerplexityModels(String model, Map<String, Integer> usage, String expectedCost) {
        BigDecimal cost = CostService.calculateCost(model, "perplexity", usage, null);

        assertThat(cost).isEqualByComparingTo(expectedCost);
    }

    private static Stream<Arguments> providePerplexityProviderCases() {
        // perplexity/sonar: input 1e-6, output 1e-6
        // 1000 * 1e-6 + 200 * 1e-6 = 0.001 + 0.0002 = 0.0012
        // perplexity/sonar-pro: input 3e-6, output 1.5e-5 (distinct rates for the two dimensions)
        // 1000 * 3e-6 + 200 * 1.5e-5 = 0.003 + 0.003 = 0.006
        return Stream.of(
                Arguments.of("perplexity/sonar",
                        Map.of("prompt_tokens", 1000, "completion_tokens", 200), "0.0012"),
                Arguments.of("perplexity/sonar-pro",
                        Map.of("prompt_tokens", 1000, "completion_tokens", 200), "0.006"));
    }

    /**
     * Covers both branches of registering {@code fireworks_ai} as a canonical provider so that the
     * ~260 non-zero-cost entries in {@code model_prices_and_context_window.json} tagged with
     * {@code litellm_provider: "fireworks_ai"} (the {@code accounts/fireworks/models/*} catalog) are
     * no longer silently dropped at load time:
     * <ul>
     *   <li>Fireworks model with no cache rates falls through to
     *       {@link SpanCostCalculator#textGenerationCost}.</li>
     *   <li>Fireworks model with cache rates routes through
     *       {@link SpanCostCalculator#textGenerationWithCacheCostOpenAI} — Fireworks' cost calculator
     *       in LiteLLM ({@code litellm/llms/fireworks_ai/cost_calculator.py}) delegates to
     *       {@code generic_cost_per_token}, so its usage payload follows the same OpenAI shape
     *       (cached tokens flattened under {@code prompt_tokens_details.cached_tokens}).</li>
     * </ul>
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("provideFireworksProviderCases")
    void calculateCostHandlesFireworksModels(String description, String model, Map<String, Integer> usage,
            String expectedCost) {
        BigDecimal cost = CostService.calculateCost(model, "fireworks_ai", usage, null);

        assertThat(cost).isEqualByComparingTo(expectedCost);
    }

    private static Stream<Arguments> provideFireworksProviderCases() {
        // fireworks_ai/accounts/fireworks/models/llama-v3p1-70b-instruct: input 9e-7, output 9e-7
        // (no cache rates) -> textGenerationCost
        // 1000 * 9e-7 + 200 * 9e-7 = 0.0009 + 0.00018 = 0.00108
        // fireworks_ai/accounts/fireworks/models/kimi-k2p5: input 6e-7, output 3e-6, cache_read 1e-7
        // -> textGenerationWithCacheCostOpenAI
        // non-cached input = 1000 - 300 = 700
        // 700 * 6e-7 + 200 * 3e-6 + 300 * 1e-7 = 0.00042 + 0.0006 + 0.00003 = 0.00105
        return Stream.of(
                Arguments.of("plain text-generation route",
                        "fireworks_ai/accounts/fireworks/models/llama-v3p1-70b-instruct",
                        Map.of("prompt_tokens", 1000, "completion_tokens", 200), "0.00108"),
                Arguments.of("cache-aware route via OpenAI calc",
                        "fireworks_ai/accounts/fireworks/models/kimi-k2p5",
                        Map.of("original_usage.prompt_tokens", 1000,
                                "original_usage.completion_tokens", 200,
                                "original_usage.prompt_tokens_details.cached_tokens", 300),
                        "0.00105"));
    }

    /**
     * Covers both branches of registering {@code moonshot} as a canonical provider so that the
     * non-zero-cost entries in {@code model_prices_and_context_window.json} tagged with
     * {@code litellm_provider: "moonshot"} (the {@code moonshot-v1-*} legacy models and the
     * {@code kimi-*} family) are no longer silently dropped at load time:
     * <ul>
     *   <li>Moonshot model with no cache rates falls through to
     *       {@link SpanCostCalculator#textGenerationCost}.</li>
     *   <li>Moonshot model with cache rates routes through
     *       {@link SpanCostCalculator#textGenerationWithCacheCostOpenAI} — Moonshot's API is
     *       OpenAI-compatible and its LiteLLM cost calculator delegates to
     *       {@code generic_cost_per_token}, so cached tokens are flattened under
     *       {@code prompt_tokens_details.cached_tokens}, matching the OpenAI/Azure/xAI/DeepSeek/
     *       Fireworks routing.</li>
     * </ul>
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("provideMoonshotProviderCases")
    void calculateCostHandlesMoonshotModels(String description, String model, Map<String, Integer> usage,
            String expectedCost) {
        BigDecimal cost = CostService.calculateCost(model, "moonshot", usage, null);

        assertThat(cost).isEqualByComparingTo(expectedCost);
    }

    private static Stream<Arguments> provideMoonshotProviderCases() {
        // moonshot/moonshot-v1-8k: input 2e-7, output 2e-6 (no cache rates) -> textGenerationCost
        // 1000 * 2e-7 + 200 * 2e-6 = 0.0002 + 0.0004 = 0.0006
        // moonshot/kimi-k2.5: input 6e-7, output 3e-6, cache_read 1e-7
        // -> textGenerationWithCacheCostOpenAI
        // non-cached input = 1000 - 300 = 700
        // 700 * 6e-7 + 200 * 3e-6 + 300 * 1e-7 = 0.00042 + 0.0006 + 0.00003 = 0.00105
        return Stream.of(
                Arguments.of("plain text-generation route",
                        "moonshot/moonshot-v1-8k",
                        Map.of("prompt_tokens", 1000, "completion_tokens", 200), "0.0006"),
                Arguments.of("cache-aware route via OpenAI calc",
                        "moonshot/kimi-k2.5",
                        Map.of("original_usage.prompt_tokens", 1000,
                                "original_usage.completion_tokens", 200,
                                "original_usage.prompt_tokens_details.cached_tokens", 300),
                        "0.00105"));
    }

    @Test
    void calculateCostHandlesCerebrasModels() {
        // Registering cerebras as a canonical provider loads its 7 non-zero-cost entries in
        // model_prices_and_context_window.json (llama and qwen models served on Cerebras Cloud),
        // which drop at load time otherwise. No Cerebras model publishes cache rates, so requests
        // route through SpanCostCalculator.textGenerationCost.
        // cerebras/llama-3.3-70b: input 8.5e-7, output 1.2e-6
        // 1000 * 8.5e-7 + 200 * 1.2e-6 = 0.00085 + 0.00024 = 0.00109
        BigDecimal cost = CostService.calculateCost("cerebras/llama-3.3-70b", "cerebras",
                Map.of("prompt_tokens", 1000, "completion_tokens", 200), null);

        assertThat(cost).isEqualByComparingTo("0.00109");
    }

    /**
     * Covers registering {@code sambanova} as a canonical provider so that the 19 non-zero-cost
     * entries in {@code model_prices_and_context_window.json} tagged with
     * {@code litellm_provider: "sambanova"} (the deepseek, llama, qwen and minimax models served
     * on SambaNova Cloud) are no longer silently dropped at load time. No SambaNova model
     * publishes cache rates today, so all SambaNova requests route through
     * {@link SpanCostCalculator#textGenerationCost}.
     */
    @Test
    void calculateCostHandlesSambanovaModels() {
        // sambanova/MiniMax-M2.7: input 6e-7, output 2.4e-6
        // 1000 * 6e-7 + 200 * 2.4e-6 = 0.0006 + 0.00048 = 0.00108
        BigDecimal cost = CostService.calculateCost("sambanova/MiniMax-M2.7", "sambanova",
                Map.of("prompt_tokens", 1000, "completion_tokens", 200), null);

        assertThat(cost).isEqualByComparingTo("0.00108");
    }

    /**
     * Covers registering {@code nebius} as a canonical provider so that the 30 non-zero-cost
     * entries in {@code model_prices_and_context_window.json} tagged with
     * {@code litellm_provider: "nebius"} (the {@code nebius/<org>/<model>} catalog: deepseek,
     * qwen, llama and more) are no longer silently dropped at load time. No Nebius model
     * publishes cache rates today, so all Nebius requests route through
     * {@link SpanCostCalculator#textGenerationCost}.
     */
    @Test
    void calculateCostHandlesNebiusModels() {
        // nebius/deepseek-ai/DeepSeek-R1: input 8e-7, output 2.4e-6
        // 1000 * 8e-7 + 200 * 2.4e-6 = 0.0008 + 0.00048 = 0.00128
        BigDecimal cost = CostService.calculateCost("nebius/deepseek-ai/DeepSeek-R1", "nebius",
                Map.of("prompt_tokens", 1000, "completion_tokens", 200), null);

        assertThat(cost).isEqualByComparingTo("0.00128");
    }

    /**
     * Covers both branches of registering {@code snowflake} as a canonical provider so that the
     * 21 non-zero-cost entries in {@code model_prices_and_context_window.json} tagged with
     * {@code litellm_provider: "snowflake"} (Snowflake Cortex-hosted claude, deepseek and llama
     * models) are no longer silently dropped at load time:
     * <ul>
     *   <li>Snowflake model with no cache rates falls through to
     *       {@link SpanCostCalculator#textGenerationCost}.</li>
     *   <li>Snowflake model with cache rates routes through
     *       {@link SpanCostCalculator#textGenerationWithCacheCostOpenAI}; Snowflake's cost entry in
     *       LiteLLM exposes OpenAI-shape {@code cache_read_input_token_cost}, so cached tokens
     *       arrive flattened under {@code prompt_tokens_details.cached_tokens} like the other
     *       OpenAI-compatible providers.</li>
     * </ul>
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("provideSnowflakeProviderCases")
    void calculateCostHandlesSnowflakeModels(String description, String model, Map<String, Integer> usage,
            String expectedCost) {
        BigDecimal cost = CostService.calculateCost(model, "snowflake", usage, null);

        assertThat(cost).isEqualByComparingTo(expectedCost);
    }

    private static Stream<Arguments> provideSnowflakeProviderCases() {
        // snowflake/deepseek-r1: input 1.35e-6, output 5.4e-6 (no cache rates) -> textGenerationCost
        // 1000 * 1.35e-6 + 200 * 5.4e-6 = 0.00135 + 0.00108 = 0.00243
        // snowflake/claude-3-5-sonnet: input 3e-6, output 1.5e-5, cache_read 3e-7
        // -> textGenerationWithCacheCostOpenAI
        // non-cached input = 1000 - 300 = 700
        // 700 * 3e-6 + 200 * 1.5e-5 + 300 * 3e-7 = 0.0021 + 0.003 + 0.00009 = 0.00519
        return Stream.of(
                Arguments.of("plain text-generation route",
                        "snowflake/deepseek-r1",
                        Map.of("prompt_tokens", 1000, "completion_tokens", 200), "0.00243"),
                Arguments.of("cache-aware route via OpenAI calc",
                        "snowflake/claude-3-5-sonnet",
                        Map.of("original_usage.prompt_tokens", 1000,
                                "original_usage.completion_tokens", 200,
                                "original_usage.prompt_tokens_details.cached_tokens", 300),
                        "0.00519"));
    }

    /**
     * Covers the provider-prefix fallback in {@link CostService#findModelPrice}. Callers that
     * route a model through an aggregator ({@link com.comet.opik.api.resources.v1.events.BudgetGuard}
     * calls {@code CostService.calculateCost} via {@code LlmProviderFactoryImpl.getResolvedModelInfo},
     * which enumerates {@code perplexity/*} under OpenRouter and therefore returns
     * {@code provider="openrouter"}) still get the correct pricing row that lives under the
     * model's actual origin provider. Same rate math as the direct {@code perplexity} call —
     * only the routing changes.
     */
    @ParameterizedTest(name = "{0} via provider={1}")
    @MethodSource("provideAggregatorRoutedPerplexityCases")
    void calculateCostFindsPerplexityViaAggregatorProviderPrefix(String model, String provider,
            String expectedCost) {
        Map<String, Integer> usage = Map.of("prompt_tokens", 1000, "completion_tokens", 200);

        BigDecimal cost = CostService.calculateCost(model, provider, usage, null);

        assertThat(cost).isEqualByComparingTo(expectedCost);
    }

    private static Stream<Arguments> provideAggregatorRoutedPerplexityCases() {
        return Stream.of(
                // aggregator that we don't register as a canonical provider (openrouter): prefix
                // fallback kicks in and the perplexity row is found.
                Arguments.of("perplexity/sonar", "openrouter", "0.0012"),
                Arguments.of("perplexity/sonar-pro", "openrouter", "0.006"),
                // custom-llm and empty-adjacent providers hit the same fallback path.
                Arguments.of("perplexity/sonar", "custom-llm", "0.0012"));
    }

    @ParameterizedTest(name = "{0} via provider={1}")
    @CsvSource({
            // groq/openai/gpt-oss-120b: input 3.3e-7, output 7.1e-7 -> 1000 * 3.3e-7 + 200 * 7.1e-7
            "openai/gpt-oss-120b, groq, 0.000472",
            // groq/openai/gpt-oss-20b: input 1.7e-7, output 3.6e-7 -> 1000 * 1.7e-7 + 200 * 3.6e-7
            "openai/gpt-oss-20b, groq, 0.000242"})
    void calculateCostPricesAGatewaysModelAtTheGatewaysOwnPrice(String model, String provider, String expectedCost) {
        Map<String, Integer> usage = Map.of("prompt_tokens", 1000, "completion_tokens", 200);
        ObjectNode metadata = OBJECT_MAPPER.createObjectNode();
        metadata.putObject("cost").put("currency", "USD").put("total_cost", 0.42);

        assertThat(CostService.calculateCost(model, provider, usage, null)).isEqualByComparingTo(expectedCost);
        assertThat(CostService.calculateCost(model, provider, usage, metadata)).isEqualByComparingTo(expectedCost);
    }

    @ParameterizedTest(name = "{0} via provider={1}")
    @CsvSource({
            "llama-3.3-70b, api.cerebras.ai, 0.00109",
            "deepseek-chat, api.deepseek.com, 0.000364",
            "grok-4.3, api.x.ai:443, 0.00175"})
    void calculateCostPricesAProviderSentAsItsApiHost(String model, String provider, String expectedCost) {
        Map<String, Integer> usage = Map.of("prompt_tokens", 1000, "completion_tokens", 200);

        BigDecimal cost = CostService.calculateCost(model, provider, usage, null);

        assertThat(cost).isEqualByComparingTo(expectedCost);
    }

    /**
     * OpenRouter exposes Moonshot's Kimi family under a different namespace prefix
     * ({@code moonshotai/*}) than LiteLLM's canonical ({@code moonshot/*}) — see the
     * {@code MOONSHOTAI_*} entries in {@code OpenRouterModelName}. Without a
     * {@code moonshotai -> moonshot} alias in {@link ProviderRegistry}, the
     * provider-prefix fallback returns null and the aggregator-routed request resolves to
     * {@code DEFAULT_COST}, silently under-charging every Kimi call routed through OpenRouter.
     * With the alias, the fallback maps {@code moonshotai} to the canonical {@code moonshot}
     * and the pricing row is found.
     */
    @ParameterizedTest(name = "{0} via provider={1}")
    @MethodSource("provideAggregatorRoutedMoonshotCases")
    void calculateCostFindsMoonshotViaAggregatorProviderPrefix(String model, String provider,
            String expectedCost) {
        Map<String, Integer> usage = Map.of("prompt_tokens", 1000, "completion_tokens", 200);

        BigDecimal cost = CostService.calculateCost(model, provider, usage, null);

        assertThat(cost).isEqualByComparingTo(expectedCost);
    }

    private static Stream<Arguments> provideAggregatorRoutedMoonshotCases() {
        // moonshot/kimi-k2.5: input 6e-7, output 3e-6 (cache rates ignored here
        // because usage carries no cached_tokens key -> textGenerationCost path)
        // 1000 * 6e-7 + 200 * 3e-6 = 0.0006 + 0.0006 = 0.0012
        // moonshot/moonshot-v1-8k: input 2e-7, output 2e-6
        // 1000 * 2e-7 + 200 * 2e-6 = 0.0002 + 0.0004 = 0.0006
        return Stream.of(
                // OpenRouter-style routing: model carries the moonshotai/ prefix and caller
                // passes provider="openrouter" (or any non-canonical). Alias makes the lookup
                // find the underlying moonshot/ price row.
                Arguments.of("moonshotai/kimi-k2.5", "openrouter", "0.0012"),
                Arguments.of("moonshotai/moonshot-v1-8k", "openrouter", "0.0006"),
                // custom-llm and other pass-through providers hit the same fallback.
                Arguments.of("moonshotai/kimi-k2.5", "custom-llm", "0.0012"));
    }

    /**
     * Test for issue #5130: Bedrock model names carry a version-pin suffix like
     * "anthropic.claude-opus-4-6-v1:0" while the pricing database stores the base name
     * "anthropic.claude-opus-4-6-v1". Stripping the ":N" pin lets these price correctly.
     */
    @ParameterizedTest
    @MethodSource("provideBedrockModelNamesWithVersionSuffix")
    void calculateCost_shouldStripVersionSuffix_issue5130(String modelName) {
        Map<String, Integer> usage = Map.of(
                "prompt_tokens", 1000,
                "completion_tokens", 500);

        BigDecimal cost = CostService.calculateCost(modelName, "bedrock", usage, null);

        assertThat(cost).isGreaterThan(BigDecimal.ZERO);
    }

    private static Stream<Arguments> provideBedrockModelNamesWithVersionSuffix() {
        return Stream.of(
                // Base key stored without ":0"; Bedrock appends the version pin.
                Arguments.of("anthropic.claude-opus-4-6-v1:0"),
                Arguments.of("us.anthropic.claude-opus-4-6-v1:0"),
                // Provider prefix + version pin: prefix stripped first, then version suffix removed.
                Arguments.of("bedrock/anthropic.claude-opus-4-6-v1:0"));
    }

    private static Stream<Arguments> provideModelNamesWithDateSuffixes() {
        return Stream.of(
                // 1. Stripped date on original name (base model has dots, date suffix removed before lookup)
                Arguments.of("gpt-5.2-2025-12-17", "openai"),
                // 2. Stripped date on normalized name (dots normalized to hyphens, then date suffix removed)
                Arguments.of("claude-sonnet-4.5-2025-12-17", "anthropic"),
                // 3. Base models without date suffix should still work
                Arguments.of("gpt-5.2", "openai"),
                Arguments.of("claude-sonnet-4.5", "anthropic"),
                // 4. Provider prefix + date suffix: prefix stripped first, then date suffix removed
                Arguments.of("anthropic/claude-sonnet-4.5-2025-12-17", "anthropic"),
                Arguments.of("openai/gpt-5.2-2025-12-17", "openai"),
                // 5. Compact YYYYMMDD dates, the form Anthropic actually ships on every dated id.
                Arguments.of("gpt-5.2-20251217", "openai"),
                Arguments.of("claude-sonnet-4.5-20251217", "anthropic"),
                Arguments.of("anthropic/claude-sonnet-4.5-20251217", "anthropic"),
                Arguments.of("openai/gpt-5.2-20251217", "openai"));
    }

    /**
     * Same gap as the {@code moonshotai} alias, for five more vendors OpenRouter resells.
     * {@code ai21}, {@code morph}, {@code inception}, {@code meta} and {@code zai} all carry
     * non-zero-cost rows in {@code model_prices_and_context_window.json}, but none were registered
     * in {@link CostService}, so {@code buildModelPrice} dropped every one of them at load time and
     * the provider-prefix fallback had nothing to resolve against. Any call routed through
     * OpenRouter fell through to {@code DEFAULT_COST}.
     * <p>
     * Every provider in the price file now loads under its own name. {@code z-ai} still needs an
     * alias for the same reason {@code moonshotai} does: OpenRouter's model-name prefix
     * ({@code z-ai}) differs from the price file's {@code litellm_provider} ({@code zai}).
     * <p>
     * All of these take the {@link SpanCostCalculator#textGenerationCost} path. Four of the
     * models below publish a {@code cache_read_input_token_cost}, but none of these providers is
     * registered in {@code PROVIDERS_CACHE_COST_CALCULATOR}, so cached tokens are not discounted
     * yet. Registering them needs evidence of how each API reports cached tokens, which is a
     * separate change.
     */
    @ParameterizedTest(name = "{0} via provider={1}")
    @MethodSource("provideAggregatorRoutedVendorCases")
    void calculateCostFindsOpenRouterVendorPricesViaProviderPrefix(String model, String provider,
            String expectedCost) {
        Map<String, Integer> usage = Map.of("prompt_tokens", 1000, "completion_tokens", 200);

        BigDecimal cost = CostService.calculateCost(model, provider, usage, null);

        assertThat(cost).isEqualByComparingTo(expectedCost);
    }

    private static Stream<Arguments> provideAggregatorRoutedVendorCases() {
        // ai21/jamba-large-1.7:   input 2e-6,    output 8e-6    -> 1000*2e-6    + 200*8e-6    = 0.0036
        // ai21/jamba-mini-1.7:    input 2e-7,    output 4e-7    -> 1000*2e-7    + 200*4e-7    = 0.00028
        // zai/glm-4.5:            input 6e-7,    output 2.2e-6  -> 1000*6e-7    + 200*2.2e-6  = 0.00104
        // zai/glm-5:              input 1e-6,    output 3.2e-6  -> 1000*1e-6    + 200*3.2e-6  = 0.00164
        // morph/morph-v3-fast:    input 8e-7,    output 1.2e-6  -> 1000*8e-7    + 200*1.2e-6  = 0.00104
        // morph/morph-v3-large:   input 9e-7,    output 1.9e-6  -> 1000*9e-7    + 200*1.9e-6  = 0.00128
        // inception/mercury-2:    input 2.5e-7,  output 7.5e-7  -> 1000*2.5e-7  + 200*7.5e-7  = 0.0004
        // meta/muse-spark-1.1:    input 1.25e-6, output 4.25e-6 -> 1000*1.25e-6 + 200*4.25e-6 = 0.0021
        return Stream.of(
                Arguments.of("ai21/jamba-large-1.7", "openrouter", "0.0036"),
                Arguments.of("ai21/jamba-mini-1.7", "openrouter", "0.00028"),
                // OpenRouter namespaces Z.ai as z-ai/, the price file as zai/.
                Arguments.of("z-ai/glm-4.5", "openrouter", "0.00104"),
                Arguments.of("z-ai/glm-5", "openrouter", "0.00164"),
                Arguments.of("morph/morph-v3-fast", "openrouter", "0.00104"),
                Arguments.of("morph/morph-v3-large", "openrouter", "0.00128"),
                Arguments.of("inception/mercury-2", "openrouter", "0.0004"),
                Arguments.of("meta/muse-spark-1.1", "openrouter", "0.0021"),
                // custom-llm hits the same fallback, as it does for perplexity and moonshot.
                Arguments.of("z-ai/glm-4.5", "custom-llm", "0.00104"));
    }

    /**
     * Covers both branches of registering {@code deepinfra} as a canonical provider so that the
     * ~67 non-zero-cost entries in {@code model_prices_and_context_window.json} tagged with
     * {@code litellm_provider: "deepinfra"} (the {@code deepinfra/<org>/<model>} catalog) are no
     * longer silently dropped at load time:
     * <ul>
     *   <li>DeepInfra model with no cache rates falls through to
     *       {@link SpanCostCalculator#textGenerationCost}.</li>
     *   <li>DeepInfra model with cache rates routes through
     *       {@link SpanCostCalculator#textGenerationWithCacheCostOpenAI}; DeepInfra exposes an
     *       OpenAI-compatible API, so even Claude models it hosts report cached tokens under
     *       {@code prompt_tokens_details.cached_tokens} rather than the Anthropic shape.</li>
     * </ul>
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("provideDeepinfraProviderCases")
    void calculateCostHandlesDeepinfraModels(String description, String model, Map<String, Integer> usage,
            String expectedCost) {
        BigDecimal cost = CostService.calculateCost(model, "deepinfra", usage, null);

        assertThat(cost).isEqualByComparingTo(expectedCost);
    }

    private static Stream<Arguments> provideDeepinfraProviderCases() {
        // deepinfra/anthropic/claude-4-sonnet: input 3.3e-6, output 1.65e-5 (no cache) -> textGenerationCost
        // 1000 * 3.3e-6 + 200 * 1.65e-5 = 0.0033 + 0.0033 = 0.0066
        // Pinned to one of DeepInfra's Anthropic-hosted rows: it re-prices its open-weights catalog
        // in bulk, while none of the anthropic-hosted rows has been re-priced.
        // deepinfra/anthropic/claude-3-7-sonnet-latest: input 3.3e-6, output 1.65e-5, cache_read 3.3e-7
        // -> textGenerationWithCacheCostOpenAI
        // non-cached input = 1000 - 300 = 700
        // 700 * 3.3e-6 + 200 * 1.65e-5 + 300 * 3.3e-7 = 0.00231 + 0.0033 + 0.000099 = 0.005709
        return Stream.of(
                Arguments.of("plain text-generation route",
                        "deepinfra/anthropic/claude-4-sonnet",
                        Map.of("prompt_tokens", 1000, "completion_tokens", 200), "0.0066"),
                Arguments.of("cache-aware route via OpenAI calc",
                        "deepinfra/anthropic/claude-3-7-sonnet-latest",
                        Map.of("original_usage.prompt_tokens", 1000,
                                "original_usage.completion_tokens", 200,
                                "original_usage.prompt_tokens_details.cached_tokens", 300),
                        "0.005709"));
    }

    /**
     * Registers {@code typesafe} as a canonical provider so the LiteLLM rows tagged
     * {@code litellm_provider: "typesafe"} ({@code jev-latest}, {@code jev-preview} and the
     * served version names such as {@code jev-1.13.0}) load instead of being dropped at startup.
     * TypeSafe bills input tokens only (output tokens are free), and the rows use
     * {@code mode: "evaluation"}, which falls back to the default text-generation calculator.
     * The Opik TypeSafe integration logs the served model name returned by the API
     * ({@code jev-1.13.0}), not the requested alias, so that name must price directly.
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("provideTypeSafeProviderCases")
    void calculateCostHandlesTypeSafeModels(String description, String model, String expectedCost) {
        Map<String, Integer> usage = Map.of(
                "prompt_tokens", 1000,
                "completion_tokens", 200,
                "original_usage.input_tokens", 1000,
                "original_usage.output_tokens", 200);

        BigDecimal cost = CostService.calculateCost(model, "typesafe", usage, null);

        assertThat(cost).isEqualByComparingTo(expectedCost);
    }

    private static Stream<Arguments> provideTypeSafeProviderCases() {
        // typesafe/jev-1.13.0: input 4.2e-8, output 0 -> 1000 * 4.2e-8 + 200 * 0 = 0.000042
        return Stream.of(
                Arguments.of("served version name as logged by the SDK", "jev-1.13.0", "0.000042"),
                Arguments.of("requested alias", "jev-latest", listedCostOfAThousandInputTokens("typesafe/jev-latest")),
                Arguments.of("preview alias with provider prefix", "typesafe/jev-preview",
                        listedCostOfAThousandInputTokens("typesafe/jev-preview")));
    }

    // An alias moves to a newer version, with that version's price, in any price sync.
    private static String listedCostOfAThousandInputTokens(String priceFileKey) {
        return new BigDecimal(ModelPriceTable.readModelCosts().get(priceFileKey).inputCostPerToken())
                .movePointRight(3)
                .toPlainString();
    }

    /**
     * Covers providers that were once registered by hand, plus {@code cohere_chat}, which prices
     * {@code cohere} spans as its sibling provider, so that their entries in
     * {@code model_prices_and_context_window.json} load instead of being silently dropped at startup.
     * Each case pins one representative token-priced model routed through
     * {@link SpanCostCalculator#textGenerationCost}. Image, duration and per-second priced models
     * under these providers use pricing shapes that calculator does not cover and stay out of scope.
     */
    @ParameterizedTest(name = "provider={0}, model={1}")
    @MethodSource("provideNewlyRegisteredProviderCases")
    void calculateCostHandlesNewlyRegisteredProviderModels(String provider, String model, String expectedCost) {
        BigDecimal cost = CostService.calculateCost(model, provider,
                Map.of("prompt_tokens", 1000, "completion_tokens", 200), null);

        assertThat(cost).isEqualByComparingTo(expectedCost);
    }

    private static Stream<Arguments> provideNewlyRegisteredProviderCases() {
        return Stream.of(
                // hyperbolic/Qwen/QwQ-32B: input 2e-07, output 2e-07 -> 1000*2e-07 + 200*2e-07 = 0.00024
                Arguments.of("hyperbolic", "hyperbolic/Qwen/QwQ-32B", "0.00024"),
                // baseten/zai-org/GLM-5: input 9.5e-07, output 3.15e-06 -> 1000*9.5e-07 + 200*3.15e-06 = 0.00158
                Arguments.of("baseten", "baseten/zai-org/GLM-5", "0.00158"),
                // lambda_ai/lfm-7b: input 2.5e-08, output 4e-08 -> 1000*2.5e-08 + 200*4e-08 = 0.000033
                Arguments.of("lambda_ai", "lambda_ai/lfm-7b", "0.000033"),
                // nscale/Qwen/QwQ-32B: input 1.8e-07, output 2e-07 -> 1000*1.8e-07 + 200*2e-07 = 0.00022
                Arguments.of("nscale", "nscale/Qwen/QwQ-32B", "0.00022"),
                // oci/xai.grok-3: input 3e-06, output 1.5e-05 -> 1000*3e-06 + 200*1.5e-05 = 0.006
                Arguments.of("oci", "oci/xai.grok-3", "0.006"),
                // replicate/openai/o1: input 1.5e-05, output 6e-05 -> 1000*1.5e-05 + 200*6e-05 = 0.027
                Arguments.of("replicate", "replicate/openai/o1", "0.027"),
                // watsonx/openai/gpt-oss-120b: input 1.59e-07, output 6.36e-07
                // -> 1000*1.59e-07 + 200*6.36e-07 = 0.0002862
                Arguments.of("watsonx", "watsonx/openai/gpt-oss-120b", "0.0002862"),
                // command-nightly: input 1e-06, output 2e-06 -> 1000*1e-06 + 200*2e-06 = 0.0014
                Arguments.of("cohere", "command-nightly", "0.0014"),
                // The price file splits Cohere across two litellm_provider values: `cohere` and
                // `cohere_chat` (including command-r and command-r-plus). A `cohere` span finds the chat
                // rows because the two are sibling providers, which this case pins.
                // command-r-08-2024: input 1.5e-07, output 6e-07 -> 1000*1.5e-07 + 200*6e-07 = 0.00027
                Arguments.of("cohere", "command-r-08-2024", "0.00027"),
                // novita/zai-org/autoglm-phone-9b-multilingual: input 3.5e-08, output 1.38e-07
                // -> 1000*3.5e-08 + 200*1.38e-07 = 0.0000626
                Arguments.of("novita", "novita/zai-org/autoglm-phone-9b-multilingual", "0.0000626"),
                // cloudflare/@cf/meta/llama-2-7b-chat-fp16: input 1.923e-06, output 1.923e-06
                // -> 1000*1.923e-06 + 200*1.923e-06 = 0.0023076
                Arguments.of("cloudflare", "cloudflare/@cf/meta/llama-2-7b-chat-fp16", "0.0023076"),
                // anyscale/HuggingFaceH4/zephyr-7b-beta: input 1.5e-07, output 1.5e-07
                // -> 1000*1.5e-07 + 200*1.5e-07 = 0.00018
                Arguments.of("anyscale", "anyscale/HuggingFaceH4/zephyr-7b-beta", "0.00018"),
                // scaleway/qwen/qwen3.5-397b-a17b: input 6e-07, output 3.6e-06 -> 1000*6e-07 + 200*3.6e-06 = 0.00132
                Arguments.of("scaleway", "scaleway/qwen/qwen3.5-397b-a17b", "0.00132"),
                // ovhcloud/DeepSeek-R1-Distill-Llama-70B: input 6.7e-07, output 6.7e-07
                // -> 1000*6.7e-07 + 200*6.7e-07 = 0.000804
                Arguments.of("ovhcloud", "ovhcloud/DeepSeek-R1-Distill-Llama-70B", "0.000804"),
                // gmi/anthropic/claude-opus-4.5: input 5e-06, output 2.5e-05 -> 1000*5e-06 + 200*2.5e-05 = 0.01
                Arguments.of("gmi", "gmi/anthropic/claude-opus-4.5", "0.01"),
                // gradient_ai/anthropic-claude-3-opus: input 1.5e-05, output 7.5e-05
                // -> 1000*1.5e-05 + 200*7.5e-05 = 0.03
                Arguments.of("gradient_ai", "gradient_ai/anthropic-claude-3-opus", "0.03"),
                // libertai/hermes-3-8b-tee: input 1.5e-07, output 6e-07 -> 1000*1.5e-07 + 200*6e-07 = 0.00027
                Arguments.of("libertai", "libertai/hermes-3-8b-tee", "0.00027"),
                // azure_ai/gpt-oss-120b: input 1.5e-07, output 6e-07 -> 1000*1.5e-07 + 200*6e-07 = 0.00027
                Arguments.of("azure_ai", "azure_ai/gpt-oss-120b", "0.00027"),
                // vercel_ai_gateway/alibaba/qwen-3-14b: input 8e-08, output 2.4e-07
                // -> 1000*8e-08 + 200*2.4e-07 = 0.000128
                Arguments.of("vercel_ai_gateway", "vercel_ai_gateway/alibaba/qwen-3-14b", "0.000128"),
                // openrouter/anthropic/claude-sonnet-4.5: input 3e-06, output 1.5e-05
                // -> 1000*3e-06 + 200*1.5e-05 = 0.006
                Arguments.of("openrouter", "openrouter/anthropic/claude-sonnet-4.5", "0.006"));
    }

    /**
     * Every provider in the bundled LiteLLM and OpenRouter price files is priced under its exact
     * {@code litellm_provider} name, with no per-provider registration in {@link CostService}.
     * Covers providers that used to be dropped at load time, and price-file names that used to be
     * folded into another provider ({@code bedrock_converse}, {@code vertex_ai-language-models}, ...).
     * Each provider with a token-priced row must price at least one of its models at exactly that row's
     * rates, so a provider resolved to the wrong rows fails too.
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("provideTokenPricedProviders")
    void calculateCostPricesEveryProviderInThePriceFile(String provider, Map<String, ModelCostData> rowsByModel) {
        Map<String, Integer> usage = Map.of("prompt_tokens", 1000, "completion_tokens", 1000);

        assertThat(rowsByModel).anySatisfy((model, row) -> assertThat(
                CostService.calculateCost(model, provider, usage, null))
                .isEqualByComparingTo(price(row.inputCostPerToken()).add(price(row.outputCostPerToken()))
                        .multiply(BigDecimal.valueOf(1000))));
    }

    private static Stream<Arguments> provideTokenPricedProviders() {
        var modelCosts = ModelPriceTable.readModelCosts();
        Map<String, Map<String, ModelCostData>> rowsByModelByProvider = modelCosts.entrySet().stream()
                .filter(entry -> StringUtils.isNotBlank(entry.getValue().litellmProvider()))
                .filter(entry -> price(entry.getValue().inputCostPerToken()).signum() > 0
                        || price(entry.getValue().outputCostPerToken()).signum() > 0)
                .collect(Collectors.groupingBy(entry -> entry.getValue().litellmProvider(), TreeMap::new,
                        Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue)));
        return rowsByModelByProvider.entrySet().stream()
                .map(entry -> Arguments.of(entry.getKey(), entry.getValue()));
    }

    private static BigDecimal price(String price) {
        return StringUtils.isBlank(price) ? BigDecimal.ZERO : new BigDecimal(price);
    }

    /**
     * LiteLLM files some of a vendor's models under a sibling provider only, so a span is priced from its provider's
     * siblings when the model isn't under the provider itself.
     */
    @ParameterizedTest(name = "{0} span, {1}")
    @CsvSource({
            // Most Bedrock models are only under bedrock_converse.
            "bedrock, anthropic.claude-haiku-4-5-20251001-v1:0",
            // The newer Vertex Gemini models are only under vertex_ai, which used to be dropped at load time.
            "google_vertexai, gemini-2.0-flash",
            "vertex_ai-language-models, gemini-2.0-flash",
            "vertex-ai, gemini-2.0-flash"})
    void calculateCostPricesAModelFiledUnderASiblingProvider(String provider, String model) {
        Map<String, Integer> usage = Map.of("prompt_tokens", 1000, "completion_tokens", 1000);

        assertThat(CostService.calculateCost(model, provider, usage, null)).isPositive();
    }

    @ParameterizedTest
    @ValueSource(strings = {"OpenAI", "OPENAI", " openai "})
    void calculateCostResolvesTheProviderIgnoringCaseAndSurroundingSpaces(String provider) {
        Map<String, Integer> usage = Map.of("prompt_tokens", 1000, "completion_tokens", 1000);

        assertThat(CostService.calculateCost("gpt-4o", provider, usage, null))
                .isEqualByComparingTo(CostService.calculateCost("gpt-4o", "openai", usage, null))
                .isPositive();
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"  "})
    void calculateCostTakesTheProviderFromAnExplicitModelPrefixWhenNoneIsSent(String provider) {
        Map<String, Integer> usage = Map.of("prompt_tokens", 1000, "completion_tokens", 1000);

        assertThat(CostService.calculateCost("anthropic/claude-sonnet-4-5", provider, usage, null))
                .isEqualByComparingTo(CostService.calculateCost("claude-sonnet-4-5", "anthropic", usage, null))
                .isPositive();
    }

    @Test
    void calculateCostWithoutProviderNeverInfersItFromTheModelName() {
        Map<String, Integer> usage = Map.of("prompt_tokens", 1000, "completion_tokens", 1000);

        assertThat(CostService.calculateCost("claude-sonnet-4-5", null, usage, null)).isZero();
    }

    /** Pricing runs while spans are ingested: a failure leaves the span without an estimated cost, never fails it. */
    @Test
    void calculateCostGivesNoEstimateWhenPricingFails() {
        try (var spanUsageFactory = Mockito.mockStatic(SpanUsageFactory.class)) {
            spanUsageFactory.when(() -> SpanUsageFactory.create(any(), any()))
                    .thenThrow(new IllegalStateException("unreadable usage"));

            assertThat(CostService.calculateCost("gpt-4o", "openai", Map.of("prompt_tokens", 1000), null)).isZero();
        }
    }

    @Test
    void calculateCostFallsBackToTheMetadataCostWhenPricingFails() {
        ObjectNode metadata = new ObjectMapper().createObjectNode();
        metadata.putObject("cost").put("currency", "USD").put("total_cost", 0.42);

        try (var spanUsageFactory = Mockito.mockStatic(SpanUsageFactory.class)) {
            spanUsageFactory.when(() -> SpanUsageFactory.create(any(), any()))
                    .thenThrow(new IllegalStateException("unreadable usage"));

            assertThat(CostService.calculateCost("gpt-4o", "openai", Map.of("prompt_tokens", 1000), metadata))
                    .isEqualByComparingTo("0.42");
        }
    }

    /** Usage clients really send, malformed or extreme, always prices without an error. */
    @ParameterizedTest(name = "{0}")
    @MethodSource
    void calculateCostNeverFailsOnOddUsage(String description, String provider, Map<String, Integer> usage) {
        assertThatCode(() -> CostService.calculateCost("gpt-4o", provider, usage, null)).doesNotThrowAnyException();
        assertThatCode(() -> CostService.calculateCost("claude-sonnet-4-5", provider, usage, null))
                .doesNotThrowAnyException();
    }

    private static Stream<Arguments> calculateCostNeverFailsOnOddUsage() {
        var nullCounts = new HashMap<String, Integer>();
        nullCounts.put("prompt_tokens", null);
        nullCounts.put("original_usage.input_tokens", null);
        return Stream.of("openai", "anthropic", "gemini", "bedrock", "unknown-provider")
                .flatMap(provider -> Stream.of(
                        Arguments.of("null usage", provider, null),
                        Arguments.of("empty usage", provider, Map.of()),
                        Arguments.of("null counts", provider, nullCounts),
                        Arguments.of("negative counts", provider, Map.of("prompt_tokens", -5,
                                "completion_tokens", -1, "cache_read_input_tokens", -3, "input_tokens", -7)),
                        Arguments.of("counts at the integer limit", provider, Map.of("prompt_tokens",
                                Integer.MAX_VALUE, "completion_tokens", Integer.MAX_VALUE, "cache_read_input_tokens",
                                Integer.MAX_VALUE, "cache_creation_input_tokens", Integer.MAX_VALUE)),
                        Arguments.of("bare original_usage prefix", provider, Map.of("original_usage.", 5,
                                "original_usage.original_usage.", 3)),
                        Arguments.of("non-token keys", provider, Map.of("characters", 10, "latency_ms", 300)),
                        Arguments.of("malformed list items", provider, Map.of("iterations.x.input_tokens", 5,
                                "iterations..output_tokens", 2, "iterations.0", 1)),
                        Arguments.of("cache larger than the prompt", provider, Map.of("prompt_tokens", 1,
                                "cache_read_input_tokens", 1_000_000, "prompt_tokens_details.cached_tokens", 1_000_000,
                                "completion_tokens", 1))));
    }

    /**
     * A model routed through an aggregator is priced under the provider its prefix names, with the same name
     * normalization as a direct lookup: a dated release name finds its base model.
     */
    @Test
    void calculateCostNormalizesTheModelNameUnderTheProviderItsPrefixNames() {
        Map<String, Integer> usage = Map.of("prompt_tokens", 1000, "completion_tokens", 1000);

        // perplexity/sonar-pro: input 3e-6, output 1.5e-5 -> 1000 * 3e-6 + 1000 * 1.5e-5 = 0.018
        assertThat(CostService.calculateCost("perplexity/sonar-pro-2025-06-01", "openrouter", usage, null))
                .isEqualByComparingTo("0.018");
    }
}
