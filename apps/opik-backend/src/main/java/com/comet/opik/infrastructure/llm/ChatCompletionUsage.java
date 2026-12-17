package com.comet.opik.infrastructure.llm;

import dev.langchain4j.model.anthropic.AnthropicTokenUsage;
import dev.langchain4j.model.anthropic.internal.api.AnthropicUsage;
import dev.langchain4j.model.googleai.GoogleAiGeminiTokenUsage;
import dev.langchain4j.model.openai.OpenAiTokenUsage;
import dev.langchain4j.model.openai.internal.shared.CompletionTokensDetails;
import dev.langchain4j.model.openai.internal.shared.PromptTokensDetails;
import dev.langchain4j.model.openai.internal.shared.Usage;
import dev.langchain4j.model.openaiofficial.OpenAiOfficialTokenUsage;
import dev.langchain4j.model.output.TokenUsage;
import lombok.experimental.UtilityClass;

import javax.annotation.Nullable;

import java.util.Objects;

/**
 * A chat completion's usage in OpenAI's shape whatever the provider answered: the prompt includes the cached tokens
 * and its details split them out, as the playground and experiments log it on their spans for the cost to read.
 */
@UtilityClass
public class ChatCompletionUsage {

    public static @Nullable Usage of(@Nullable TokenUsage tokenUsage) {
        if (tokenUsage == null) {
            return null;
        }
        if (tokenUsage instanceof AnthropicTokenUsage anthropic) {
            return anthropic(anthropic.inputTokenCount(), anthropic.outputTokenCount(),
                    anthropic.cacheReadInputTokens(), anthropic.cacheCreationInputTokens());
        }
        var builder = Usage.builder()
                .promptTokens(tokenUsage.inputTokenCount())
                .completionTokens(tokenUsage.outputTokenCount())
                .totalTokens(tokenUsage.totalTokenCount());
        switch (tokenUsage) {
            case OpenAiTokenUsage openAi -> {
                if (openAi.inputTokensDetails() != null) {
                    builder.promptTokensDetails(promptDetails(openAi.inputTokensDetails().cachedTokens(),
                            openAi.inputTokensDetails().cacheWriteTokens()));
                }
                if (openAi.outputTokensDetails() != null) {
                    builder.completionTokensDetails(
                            completionDetails(openAi.outputTokensDetails().reasoningTokens()));
                }
            }
            case OpenAiOfficialTokenUsage official -> {
                if (official.inputTokensDetails() != null) {
                    builder.promptTokensDetails(promptDetails(official.inputTokensDetails().cachedTokens(),
                            official.inputTokensDetails().cacheWriteTokens()));
                }
                if (official.outputTokensDetails() != null) {
                    builder.completionTokensDetails(
                            completionDetails(official.outputTokensDetails().reasoningTokens()));
                }
            }
            case GoogleAiGeminiTokenUsage gemini -> {
                if (gemini.cachedContentTokenCount() != null) {
                    builder.promptTokensDetails(promptDetails(gemini.cachedContentTokenCount(), null));
                }
            }
            default -> {
            }
        }
        return builder.build();
    }

    public static @Nullable Usage ofAnthropic(@Nullable AnthropicUsage usage) {
        return usage == null
                ? null
                : anthropic(usage.inputTokens, usage.outputTokens, usage.cacheReadInputTokens,
                        usage.cacheCreationInputTokens);
    }

    // Claude's input leaves out the tokens it read from or wrote to the cache, while OpenAI's prompt includes them.
    private static Usage anthropic(Integer inputTokens, Integer outputTokens, Integer cacheReads,
            Integer cacheWrites) {
        int reads = Objects.requireNonNullElse(cacheReads, 0);
        int writes = Objects.requireNonNullElse(cacheWrites, 0);
        Integer promptTokens = inputTokens == null ? null : inputTokens + reads + writes;
        var builder = Usage.builder()
                .promptTokens(promptTokens)
                .completionTokens(outputTokens)
                .totalTokens(promptTokens == null || outputTokens == null ? null : promptTokens + outputTokens);
        if (reads > 0 || writes > 0) {
            builder.promptTokensDetails(promptDetails(reads, writes));
        }
        return builder.build();
    }

    private static PromptTokensDetails promptDetails(Integer cachedTokens, Integer cacheWriteTokens) {
        return PromptTokensDetails.builder().cachedTokens(cachedTokens).cacheWriteTokens(cacheWriteTokens).build();
    }

    private static CompletionTokensDetails completionDetails(Integer reasoningTokens) {
        return CompletionTokensDetails.builder().reasoningTokens(reasoningTokens).build();
    }
}
