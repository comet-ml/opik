package com.comet.opik.infrastructure.llm;

import dev.langchain4j.model.google.genai.GoogleGenAiTokenUsage;
import dev.langchain4j.model.googleai.GoogleAiGeminiTokenUsage;
import dev.langchain4j.model.openai.internal.shared.CompletionTokensDetails;
import dev.langchain4j.model.openai.internal.shared.Usage;
import dev.langchain4j.model.output.TokenUsage;
import jakarta.annotation.Nullable;
import lombok.NonNull;
import lombok.experimental.UtilityClass;

/**
 * A LangChain4j {@link TokenUsage} in OpenAI's shape, where the completion includes the reasoning. Gemini, direct or
 * on Vertex AI, counts its thinking outside the answer (its total is prompt + candidates + thoughts), so LangChain4j's
 * output count leaves it out and only its Gemini usage types carry it.
 */
@UtilityClass
public class TokenUsageMapper {

    public static int reasoningTokens(@NonNull TokenUsage tokenUsage) {
        Integer thoughts = switch (tokenUsage) {
            case GoogleAiGeminiTokenUsage gemini -> gemini.thoughtsTokenCount();
            case GoogleGenAiTokenUsage vertex -> vertex.thoughtsTokenCount();
            default -> null;
        };
        return thoughts == null ? 0 : Math.max(0, thoughts);
    }

    // A thinking model can spend the whole output limit before answering, and then reports no candidates at all.
    public static @Nullable Integer completionTokens(@NonNull TokenUsage tokenUsage) {
        int reasoningTokens = reasoningTokens(tokenUsage);
        if (tokenUsage.outputTokenCount() == null) {
            return reasoningTokens > 0 ? reasoningTokens : null;
        }
        return tokenUsage.outputTokenCount() + reasoningTokens;
    }

    public static @Nullable Usage toOpenAiUsage(@Nullable TokenUsage tokenUsage) {
        if (tokenUsage == null) {
            return null;
        }
        int reasoningTokens = reasoningTokens(tokenUsage);
        var builder = Usage.builder()
                .promptTokens(tokenUsage.inputTokenCount())
                .completionTokens(completionTokens(tokenUsage))
                .totalTokens(tokenUsage.totalTokenCount());
        if (reasoningTokens > 0) {
            builder.completionTokensDetails(
                    CompletionTokensDetails.builder().reasoningTokens(reasoningTokens).build());
        }
        return builder.build();
    }
}
