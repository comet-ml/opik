package com.comet.opik.domain.token_usage.format;

import lombok.NonNull;
import lombok.experimental.UtilityClass;
import org.apache.commons.lang3.StringUtils;

import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** The keys the formats read; reached through {@link com.comet.opik.domain.token_usage.BilledUsageKeys}. */
@UtilityClass
public class BilledKeys {

    // The formats read the rest as literals; BilledKeysTest fails when one of those is missing here.
    private static final Set<String> KEYS = Stream.of(
            Stream.of("input_tokens", "output_tokens", "prompt_tokens", "completion_tokens", "prompt", "completion",
                    "cache_creation_input_tokens", "cache_read_input_tokens", "cache_creation.input_tokens",
                    "cache_write.input_tokens", "cache_read.input_tokens", "cache_creation_tokens", "cache_read_tokens",
                    "cache_write_input_tokens", "cache_write_tokens", "cached_tokens", "cached_content_token_count",
                    "candidates_token_count", "prompt_token_count", "thoughts_token_count",
                    "tool_use_prompt_token_count", "total_token_count", "prompt_cache_hit_tokens",
                    "prompt_cache_miss_tokens", "generation_token_count", "reasoning_tokens",
                    "reasoning.output_tokens", "completion_tokens_details.audio_tokens",
                    "completion_tokens_details.reasoning_tokens", "completion_tokens_details.text_tokens",
                    "input_tokens_details.audio_tokens", "input_tokens_details.cached_tokens",
                    "input_tokens_details.image_tokens", "output_tokens_details.image_tokens",
                    "input_tokens_details.text_tokens", "output_tokens_details.audio_tokens",
                    "output_tokens_details.reasoning_tokens", "output_tokens_details.text_tokens",
                    "prompt_tokens_details.audio_tokens", "prompt_tokens_details.cache_creation_tokens",
                    "prompt_tokens_details.cache_write_tokens", "prompt_tokens_details.cached_tokens",
                    "prompt_tokens_details.text_tokens", "completion_details.audio", "completion_details.reasoning",
                    "prompt_details.audio", "prompt_details.cache_read", "prompt_details.cache_write",
                    "audio.input_tokens", "audio.cache_read.input_tokens", "audio.output_tokens", "audio_input_tokens",
                    "audio_output_tokens", "image.input_tokens",
                    "image.cache_read.input_tokens", "image.output_tokens"),
            Arrays.stream(CacheWrites.FIVE_MINUTE_WRITES),
            Arrays.stream(CacheWrites.ONE_HOUR_WRITES),
            UsageKeys.TOTAL_NAMES.stream())
            .flatMap(keys -> keys)
            .collect(Collectors.toUnmodifiableSet());

    // Lists the formats sum item by item (iterations.0.input_tokens): every key under one is billed.
    private static final Set<String> LISTS = Set.of(AnthropicUsageFormat.ITERATIONS);

    public static boolean isBilled(@NonNull String key) {
        String normalized = UsageKeys.normalize(key);
        return KEYS.contains(normalized) || LISTS.contains(StringUtils.substringBefore(normalized, "."));
    }

    public static String normalize(@NonNull String key) {
        return UsageKeys.normalize(key);
    }
}
