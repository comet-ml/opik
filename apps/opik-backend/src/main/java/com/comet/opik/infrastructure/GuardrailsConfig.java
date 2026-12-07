package com.comet.opik.infrastructure;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotNull;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.NonNull;

import java.util.Map;

/**
 * Guardrail checks on opik-inference: the thresholds that turn the decision model's probabilities into verdicts.
 * Server-side only: the validations endpoint rejects a threshold sent by the caller. The defaults live in
 * {@code config.yml}, from the evaluation of 2026-10-21 (design OPIK-8803, section 04). The service's URL and
 * credential are the shared {@code inference} settings.
 */
@Data
@NoArgsConstructor
public class GuardrailsConfig {

    /** The threshold of a PII class with no entry in {@link #piiClassThresholds}. */
    @JsonProperty
    @DecimalMin("0") @DecimalMax("1") private double piiThreshold;

    /** The PII classes asked a tuned question, each with the threshold that question was evaluated at. */
    @JsonProperty
    @NotNull private Map<String, @NotNull @DecimalMin("0") @DecimalMax("1") Double> piiClassThresholds;

    @JsonProperty
    @DecimalMin("0") @DecimalMax("1") private double topicThreshold;

    @JsonProperty
    @DecimalMin("0") @DecimalMax("1") private double promptInjectionThreshold;

    /** A custom classifier answers yes/no like the PII questions, so it takes the same default. */
    @JsonProperty
    @DecimalMin("0") @DecimalMax("1") private double customClassifierThreshold;

    public double getPiiThreshold(@NonNull String entity) {
        return piiClassThresholds.getOrDefault(entity, piiThreshold);
    }
}
