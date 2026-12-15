package com.comet.opik.infrastructure.llm.decisions;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import lombok.Builder;

import java.math.BigDecimal;
import java.util.Map;

/**
 * Result of a Decisions API call, in OpenRouter's wire format; other {@link DecisionsClient}s map their provider's
 * response onto it. {@code model} is the dated slug that answered (e.g. {@code typesafe/jev-1.13-20260917}), also
 * when the request used an alias. {@code answers} is keyed like the request's {@code questions}.
 */
@Builder(toBuilder = true)
@JsonIgnoreProperties(ignoreUnknown = true)
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record DecisionsResponse(String id, String model, String provider, Map<String, Answer> answers,
        Usage usage) {

    /**
     * A {@code noul} answer carries {@code noul}, the probability of yes. A {@code choice} answer carries
     * {@code choice}, the picked option, and may carry {@code probabilities}, each option's probability. Other types
     * carry fields ignored here.
     */
    @Builder(toBuilder = true)
    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record Answer(String type, Double noul, String choice, Map<String, Double> probabilities) {
    }

    /**
     * {@code cost} is in USD, reported by OpenRouter. {@code cachedInputTokens}, the part of {@code inputTokens} read
     * from the prompt cache, is reported by OpenAI.
     */
    @Builder(toBuilder = true)
    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record Usage(Integer inputTokens, Integer outputTokens, BigDecimal cost, Integer cachedInputTokens) {
    }
}
