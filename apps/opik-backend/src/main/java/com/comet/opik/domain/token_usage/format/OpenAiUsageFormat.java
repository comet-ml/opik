package com.comet.opik.domain.token_usage.format;

import com.comet.opik.domain.token_usage.model.NativeUsage;
import com.comet.opik.domain.token_usage.model.OpenAiNativeUsage;

import java.util.List;

/**
 * OpenAI usage, and the default for every provider without a format of its own. Every variant counts the cache, read
 * and written, inside the input unless the numbers show otherwise, so they differ only in key names.
 */
final class OpenAiUsageFormat implements UsageFormat {

    private static final List<InputVariant> INPUT_VARIANTS = List.of(
            new InputVariant("deepseek",
                    keys -> keys.has("prompt_tokens")
                            && keys.hasAny("prompt_cache_hit_tokens", "prompt_cache_miss_tokens"),
                    OpenAiUsageFormat::fromDeepSeek),
            new InputVariant("chat_completions",
                    keys -> keys.hasAny("prompt_tokens", "completion_tokens"),
                    OpenAiUsageFormat::fromChatCompletions),
            new InputVariant("responses",
                    keys -> keys.hasAny("input_tokens", "output_tokens"),
                    OpenAiUsageFormat::fromResponses),
            new InputVariant("openinference",
                    keys -> keys.hasAny("prompt", "completion"),
                    OpenAiUsageFormat::fromOpenInference),
            new InputVariant("audio_only",
                    keys -> keys.hasAny("audio_input_tokens", "audio_output_tokens", "audio.input_tokens",
                            "audio.output_tokens"),
                    OpenAiUsageFormat::fromChatCompletions));

    @Override
    public List<InputVariant> inputVariants() {
        return INPUT_VARIANTS;
    }

    private static NativeUsage fromDeepSeek(VariantInput input) {
        return chatCompletions(input, input.keys().get("prompt_cache_hit_tokens"), 0);
    }

    private static NativeUsage fromChatCompletions(VariantInput input) {
        // Bare cache_read_input_tokens comes from flat OTel spans, cache_read.input_tokens from OTel GenAI spans (whose
        // input_tokens OTel ingestion stores as prompt_tokens), bare cached_tokens from flattened detail leaves.
        // OpenRouter reports writes for the providers that bill them (Anthropic) in the prompt details. Gemini's
        // cached_content_token_count comes from Gemini usage the SDK logged under another provider.
        var keys = input.keys();
        return chatCompletions(input,
                keys.first("prompt_tokens_details.cached_tokens", "input_tokens_details.cached_tokens",
                        "cache_read_input_tokens", "cache_read.input_tokens", "cached_tokens", "cache_read_tokens",
                        "cached_content_token_count"),
                keys.first("prompt_tokens_details.cache_write_tokens", "prompt_tokens_details.cache_creation_tokens",
                        "cache_creation_input_tokens", "cache_creation.input_tokens", "cache_write_tokens",
                        "cache_creation_tokens"));
    }

    private static NativeUsage chatCompletions(VariantInput input, long cachedTokens, long cacheWriteTokens) {
        var keys = input.keys();
        var cacheWrites = CacheWrites.of(keys, cacheWriteTokens);
        long audioPromptTokens = keys.first("prompt_tokens_details.audio_tokens", "audio.input_tokens",
                "audio_input_tokens");
        long audioCompletionTokens = keys.first("completion_tokens_details.audio_tokens", "audio.output_tokens",
                "audio_output_tokens");
        long promptTokens = input.includingCache(keys.get("prompt_tokens"), cachedTokens + cacheWrites.total(),
                keys.get("completion_tokens")) + input.audioOutside("prompt_tokens", audioPromptTokens);
        return builder(input)
                .promptTokens(promptTokens)
                .cachedTokens(cachedTokens)
                .cacheWriteTokens(cacheWrites.total())
                .cacheWrite1hTokens(cacheWrites.oneHour())
                .audioPromptTokens(audioPromptTokens)
                .completionTokens(keys.get("completion_tokens")
                        + input.audioOutside("completion_tokens", audioCompletionTokens))
                .reasoningTokens(keys.first("completion_tokens_details.reasoning_tokens", "reasoning.output_tokens",
                        "reasoning_tokens"))
                .audioCompletionTokens(audioCompletionTokens)
                .totalTokens(keys.get("total_tokens"))
                .textPromptTokens(keys.find("prompt_tokens_details.text_tokens"))
                .textCompletionTokens(keys.find("completion_tokens_details.text_tokens"))
                .build();
    }

    private static NativeUsage fromResponses(VariantInput input) {
        var keys = input.keys();
        long cachedTokens = keys.first("input_tokens_details.cached_tokens", "cache_read.input_tokens",
                "cache_read_input_tokens", "cached_tokens");
        var cacheWrites = CacheWrites.of(keys,
                keys.first("cache_creation.input_tokens", "cache_creation_input_tokens"));
        long audioPromptTokens = keys.first("input_tokens_details.audio_tokens", "audio.input_tokens",
                "audio_input_tokens");
        long audioCompletionTokens = keys.first("output_tokens_details.audio_tokens", "audio.output_tokens",
                "audio_output_tokens");
        long promptTokens = input.includingCache(keys.get("input_tokens"), cachedTokens + cacheWrites.total(),
                keys.get("output_tokens")) + input.audioOutside("input_tokens", audioPromptTokens);
        return builder(input)
                .promptTokens(promptTokens)
                .cachedTokens(cachedTokens)
                .cacheWriteTokens(cacheWrites.total())
                .cacheWrite1hTokens(cacheWrites.oneHour())
                .audioPromptTokens(audioPromptTokens)
                .completionTokens(
                        keys.get("output_tokens") + input.audioOutside("output_tokens", audioCompletionTokens))
                .reasoningTokens(keys.first("output_tokens_details.reasoning_tokens", "reasoning.output_tokens",
                        "reasoning_tokens"))
                .audioCompletionTokens(audioCompletionTokens)
                // gpt-image-1 reports its image tokens under its own details keys
                .imagePromptTokens(keys.first("input_tokens_details.image_tokens", "image.input_tokens"))
                .imageCompletionTokens(keys.first("output_tokens_details.image_tokens", "image.output_tokens"))
                .totalTokens(keys.get("total_tokens"))
                .textPromptTokens(keys.find("input_tokens_details.text_tokens"))
                .textCompletionTokens(keys.find("output_tokens_details.text_tokens"))
                .build();
    }

    private static NativeUsage fromOpenInference(VariantInput input) {
        var keys = input.keys();
        long cachedTokens = keys.get("prompt_details.cache_read");
        long cacheWriteTokens = keys.get("prompt_details.cache_write");
        long audioPromptTokens = keys.first("prompt_details.audio", "audio.input_tokens", "audio_input_tokens");
        long audioCompletionTokens = keys.first("completion_details.audio", "audio.output_tokens",
                "audio_output_tokens");
        long promptTokens = input.includingCache(keys.get("prompt"), cachedTokens + cacheWriteTokens,
                keys.get("completion")) + input.audioOutside("prompt", audioPromptTokens);
        return builder(input)
                .promptTokens(promptTokens)
                .cachedTokens(cachedTokens)
                .cacheWriteTokens(cacheWriteTokens)
                .audioPromptTokens(audioPromptTokens)
                .completionTokens(keys.get("completion") + input.audioOutside("completion", audioCompletionTokens))
                .reasoningTokens(keys.get("completion_details.reasoning"))
                .audioCompletionTokens(audioCompletionTokens)
                .totalTokens(keys.get("total"))
                .build();
    }

    // Cached-modality counts are read only under their semconv names, in every variant; image counts too, except in
    // the responses variant, which also reads the details keys.
    private static OpenAiNativeUsage.OpenAiNativeUsageBuilder builder(VariantInput input) {
        var modalities = SemconvModalities.of(input.keys());
        return OpenAiNativeUsage.builder().provider(input.provider()).variant(input.variant())
                .cachedAudioTokens(modalities.audioCacheRead())
                .imagePromptTokens(modalities.imageInput())
                .cachedImageTokens(modalities.imageCacheRead())
                .imageCompletionTokens(modalities.imageOutput());
    }
}
