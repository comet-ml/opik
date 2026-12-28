package com.comet.opik.domain.evaluation;

import dev.langchain4j.model.anthropic.AnthropicTokenUsage;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.google.genai.GoogleGenAiTokenUsage;
import dev.langchain4j.model.googleai.GoogleAiGeminiTokenUsage;
import dev.langchain4j.model.openai.OpenAiTokenUsage;
import dev.langchain4j.model.openaiofficial.OpenAiOfficialTokenUsage;
import dev.langchain4j.model.output.TokenUsage;
import lombok.NonNull;

import java.util.HashMap;
import java.util.Map;

/**
 * Turns a langchain4j {@link ChatResponse}'s token usage into the flat {@code Map<String, Integer>}
 * shape that {@link com.comet.opik.domain.cost.CostService#calculateCost} and the span usage field
 * expect. Shared by {@link EvaluationEntityFactory} (monitoring spans) and
 * {@link com.comet.opik.api.resources.v1.events.BudgetGuard} (in-loop cost accounting) so the
 * prompt-cache- and thinking-aware key mapping lives in exactly one place.
 */
public final class LlmUsageExtractor {

    private static final String REASONING_TOKENS = "completion_tokens_details.reasoning_tokens";

    private LlmUsageExtractor() {
    }

    /**
     * Returns null when the response carries no usage, so callers can skip costing entirely.
     * <p>
     * Prompt/completion/total tokens are read from the generic {@link TokenUsage} interface, so they
     * are captured for <b>every</b> provider Opik supports (Anthropic, OpenAI chat + Responses,
     * Gemini, Vertex AI, and the OpenAI-compatible providers — OpenRouter, Ollama, custom-llm, free —
     * which all return either {@link OpenAiTokenUsage} or the base {@link TokenUsage}). The
     * per-provider switch below <i>adds</i> the prompt-cache and thinking token counts, which each SDK
     * exposes under a different subtype.
     */
    public static Map<String, Integer> toUsageMap(@NonNull ChatResponse response) {
        var tokenUsage = response.tokenUsage();
        if (tokenUsage == null) {
            return null;
        }
        var usage = new HashMap<String, Integer>();
        if (tokenUsage.inputTokenCount() != null) {
            usage.put("prompt_tokens", tokenUsage.inputTokenCount());
        }
        if (tokenUsage.outputTokenCount() != null) {
            usage.put("completion_tokens", tokenUsage.outputTokenCount());
        }
        if (tokenUsage.totalTokenCount() != null) {
            usage.put("total_tokens", tokenUsage.totalTokenCount());
        }
        addProviderDetails(tokenUsage, usage);
        return usage.isEmpty() ? null : usage;
    }

    /**
     * Records provider-reported prompt-cache and thinking token counts under the keys
     * {@link com.comet.opik.domain.cost.SpanCostCalculator} prices: cache-read tokens are billed at a
     * reduced rate, cache-creation tokens at a surcharge, and thinking tokens as the part of
     * {@code completion_tokens} they are. No-op for providers/responses without cache or thinking usage.
     */
    private static void addProviderDetails(TokenUsage tokenUsage, Map<String, Integer> usage) {
        switch (tokenUsage) {
            case AnthropicTokenUsage anthropic -> {
                putPositive(usage, "cache_creation_input_tokens", anthropic.cacheCreationInputTokens());
                putPositive(usage, "cache_read_input_tokens", anthropic.cacheReadInputTokens());
            }
            // OpenAI-family providers (OpenAI, OpenRouter, custom-llm, Ollama, free) all return this type.
            case OpenAiTokenUsage openai -> {
                if (openai.inputTokensDetails() != null) {
                    putPositive(usage, "cache_read_input_tokens", openai.inputTokensDetails().cachedTokens());
                }
                if (openai.outputTokensDetails() != null) {
                    putPositive(usage, REASONING_TOKENS, openai.outputTokensDetails().reasoningTokens());
                }
            }
            // OpenAI Responses API path (OpenAiOfficialResponsesChatModel) reports its own subtype.
            case OpenAiOfficialTokenUsage official -> {
                if (official.inputTokensDetails() != null) {
                    putPositive(usage, "cache_read_input_tokens", official.inputTokensDetails().cachedTokens());
                }
                if (official.outputTokensDetails() != null) {
                    putPositive(usage, REASONING_TOKENS, official.outputTokensDetails().reasoningTokens());
                }
            }
            case GoogleAiGeminiTokenUsage gemini ->
                addGeminiTokens(usage, gemini.cachedContentTokenCount(), gemini.thoughtsTokenCount());
            // Gemini on Vertex AI (langchain4j's google-genai module) reports its own subtype.
            case GoogleGenAiTokenUsage vertexAi ->
                addGeminiTokens(usage, vertexAi.cachedContentTokenCount(), vertexAi.thoughtsTokenCount());
            default -> {
            }
        }
    }

    // Gemini reports the context-cache hit as cachedContentTokenCount, which the Google cost path subtracts from
    // prompt_tokens and prices at the cache-read rate. It counts thinking outside its output tokens. OpenAI's and
    // Anthropic's output already includes it, so adding theirs too would bill it twice.
    private static void addGeminiTokens(Map<String, Integer> usage, Integer cachedTokens, Integer thinkingTokens) {
        putPositive(usage, "cache_read_input_tokens", cachedTokens);
        if (thinkingTokens != null && thinkingTokens > 0) {
            usage.merge("completion_tokens", thinkingTokens, Integer::sum);
            usage.put(REASONING_TOKENS, thinkingTokens);
        }
    }

    private static void putPositive(Map<String, Integer> usage, String key, Integer value) {
        if (value != null && value > 0) {
            usage.put(key, value);
        }
    }
}
