package com.comet.opik.api;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.annotation.Nullable;
import lombok.Builder;

import java.util.List;

@Builder(toBuilder = true)
@JsonIgnoreProperties(ignoreUnknown = true)
@JsonInclude(JsonInclude.Include.NON_NULL)
public record LlmModelDefinition(
        String id,
        String qualifiedName,
        String label,
        boolean structuredOutput,
        boolean reasoning,
        @Nullable List<String> supportedParameters,
        @Nullable List<String> reasoningEfforts,
        // The OpenRouter hosts that serve the model (global, eu, us). Null means nobody checked, which is not the
        // same as an empty list: callers must not treat a model with null regions as unavailable anywhere.
        @Nullable List<String> regions,
        ModelParams params) {
}
