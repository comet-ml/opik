package com.comet.opik.domain.token_usage.format;

import lombok.Builder;
import lombok.NonNull;

/**
 * The OTel GenAI semantic conventions' per-modality counts, which any client may report next to a provider's own keys.
 * Each is a part of the input or the output total, and an input count includes its own cache reads. Text is what the
 * other modalities leave of each bucket, so its counts aren't read.
 */
@Builder(toBuilder = true)
record SemconvModalities(long audioInput, long audioCacheRead, long imageInput, long imageCacheRead, long audioOutput,
        long imageOutput) {

    static SemconvModalities of(@NonNull UsageKeys keys) {
        return SemconvModalities.builder()
                .audioInput(keys.get("audio.input_tokens"))
                .audioCacheRead(keys.get("audio.cache_read.input_tokens"))
                .imageInput(keys.get("image.input_tokens"))
                .imageCacheRead(keys.get("image.cache_read.input_tokens"))
                .audioOutput(keys.get("audio.output_tokens"))
                .imageOutput(keys.get("image.output_tokens"))
                .build();
    }

    /** The audio input outside the cache, for formats whose input excludes it. */
    long uncachedAudioInput() {
        return Math.max(0, audioInput - audioCacheRead);
    }

    /** The image input outside the cache, for formats whose input excludes it. */
    long uncachedImageInput() {
        return Math.max(0, imageInput - imageCacheRead);
    }
}
