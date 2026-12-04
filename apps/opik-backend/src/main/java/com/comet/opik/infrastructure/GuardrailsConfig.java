package com.comet.opik.infrastructure;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * Guardrail checks on opik-inference: the thresholds that turn the decision model's probabilities into verdicts.
 * Server-side only: the validations endpoint rejects a threshold sent by the caller. The defaults live in
 * {@code config.yml}, from the evaluation of 2026-10-21 (design OPIK-8803, section 04). The service's URL and
 * credential are the shared {@code inference} settings.
 */
@Data
@NoArgsConstructor
public class GuardrailsConfig {

    @JsonProperty
    @DecimalMin("0") @DecimalMax("1") private double piiThreshold;

    @JsonProperty
    @DecimalMin("0") @DecimalMax("1") private double topicThreshold;

    @JsonProperty
    @DecimalMin("0") @DecimalMax("1") private double promptInjectionThreshold;

    /** A custom classifier answers yes/no like the PII questions, so it takes the same default. */
    @JsonProperty
    @DecimalMin("0") @DecimalMax("1") private double customClassifierThreshold;
}
