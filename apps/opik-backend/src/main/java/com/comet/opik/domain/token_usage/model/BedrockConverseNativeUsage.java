package com.comet.opik.domain.token_usage.model;

import lombok.Builder;
import lombok.NonNull;

/**
 * @param cacheWrite1hInputTokens the part of {@code cacheWriteInputTokens} written with a 1-hour TTL.
 * @param audioInputTokens       the audio part of {@code inputTokens}, so outside the cache like it.
 * @param imageInputTokens       the image part of {@code inputTokens}, so outside the cache like it.
 * @param audioOutputTokens      the audio part of {@code outputTokens}.
 */
@Builder(toBuilder = true)
public record BedrockConverseNativeUsage(
        @NonNull String provider,
        @NonNull String variant,
        long inputTokens,
        long cacheReadInputTokens,
        long cacheWriteInputTokens,
        long cacheWrite1hInputTokens,
        long outputTokens,
        long audioInputTokens,
        long imageInputTokens,
        long audioOutputTokens) implements NativeUsage {

    @Override
    public OpenAiLikeUsage toOpenAiLike() {
        // Bedrock reports cached tokens outside inputTokens, so the prompt adds them back.
        long promptTokens = inputTokens + cacheReadInputTokens + cacheWriteInputTokens;
        return OpenAiLikeUsage.of(promptTokens, outputTokens, promptTokens + outputTokens, cacheReadInputTokens);
    }
}
