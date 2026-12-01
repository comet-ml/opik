package com.comet.opik.domain;

import jakarta.annotation.Nullable;
import lombok.Builder;
import lombok.NonNull;

import java.util.UUID;

/**
 * What a guardrail check reads of a custom classifier model: its current prompt, which the question is rendered from,
 * and its serving run, which answers it. Cached under {@link #CACHE} between the writes that change either, so no
 * check reads MySQL; a model with no serving run has nothing to answer with yet.
 */
@Builder(toBuilder = true)
public record GuardrailModelCheck(@NonNull UUID id, @NonNull String prompt, @Nullable UUID servingRunId) {

    public static final String CACHE = "guardrail_model_checks";
}
