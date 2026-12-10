package com.comet.opik.infrastructure.llm;

import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import lombok.Builder;

/** One of the safety settings in {@link GeminiCustomParameters}, under the names of Google's SafetySetting. */
@Builder(toBuilder = true)
@JsonNaming(PropertyNamingStrategies.LowerCamelCaseStrategy.class)
public record GeminiCustomSafetySetting(String category, String threshold) {
}
