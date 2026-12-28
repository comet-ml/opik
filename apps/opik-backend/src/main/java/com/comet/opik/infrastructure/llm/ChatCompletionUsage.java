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
import lombok.experimental.UtilityClass;

import javax.annotation.Nullable;

import java.util.Objects;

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
            case GoogleAiGeminiTokenUsage gemini -> addGeminiDetails(builder, gemini.outputTokenCount(),
                    gemini.cachedContentTokenCount(), gemini.thoughtsTokenCount());
            case GoogleGenAiTokenUsage vertexAi -> addGeminiDetails(builder, vertexAi.outputTokenCount(),
                    vertexAi.cachedContentTokenCount(), vertexAi.thoughtsTokenCount());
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

    // Gemini counts its thinking tokens outside the output, while OpenAI's completion includes them.
    private static void addGeminiDetails(Usage.Builder builder, Integer outputTokens, Integer cachedTokens,
            Integer thinkingTokens) {
        if (cachedTokens != null) {
            builder.promptTokensDetails(promptDetails(cachedTokens, null));
        }
        if (thinkingTokens != null) {
            builder.completionTokens(Objects.requireNonNullElse(outputTokens, 0) + thinkingTokens)
                    .completionTokensDetails(completionDetails(thinkingTokens));
        }
    }

    private static PromptTokensDetails promptDetails(Integer cachedTokens, Integer cacheWriteTokens) {
        return PromptTokensDetails.builder().cachedTokens(cachedTokens).cacheWriteTokens(cacheWriteTokens).build();
    }

    private static CompletionTokensDetails completionDetails(Integer reasoningTokens) {
        return CompletionTokensDetails.builder().reasoningTokens(reasoningTokens).build();
    }
}
