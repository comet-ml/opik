package com.comet.opik.domain.mapping.otel;

import com.comet.opik.domain.mapping.OpenTelemetryMappingRule;
import lombok.experimental.UtilityClass;

import java.util.List;

/**
 * Mapping rules for the provider-specific attributes of the GenAI semantic conventions (OpenAI, AWS Bedrock, Azure
 * AI Inference): they describe the API, the deployment or the resources a call used, so they are metadata rather
 * than input.
 *
 * @see <a href="https://opentelemetry.io/docs/specs/semconv/gen-ai/">OTel GenAI semantic conventions</a>
 */
@UtilityClass
public final class GenAiProviderMappingRules {

    private static final List<OpenTelemetryMappingRule> RULES = List.of(
            OpenTelemetryMappingRule.builder()
                    .rule("openai.api.type").source(GenAIMappingRules.SOURCE)
                    .outcome(OpenTelemetryMappingRule.Outcome.METADATA)
                    .build(),
            OpenTelemetryMappingRule.builder()
                    .rule("openai.response.system_fingerprint").source(GenAIMappingRules.SOURCE)
                    .outcome(OpenTelemetryMappingRule.Outcome.METADATA).build(),
            OpenTelemetryMappingRule.builder()
                    .rule("aws.bedrock.guardrail.id").source(GenAIMappingRules.SOURCE)
                    .outcome(OpenTelemetryMappingRule.Outcome.METADATA).build(),
            OpenTelemetryMappingRule.builder()
                    .rule("aws.bedrock.knowledge_base.id").source(GenAIMappingRules.SOURCE)
                    .outcome(OpenTelemetryMappingRule.Outcome.METADATA).build(),
            OpenTelemetryMappingRule.builder()
                    .rule("azure.resource_provider.namespace").source(GenAIMappingRules.SOURCE)
                    .outcome(OpenTelemetryMappingRule.Outcome.METADATA).build());

    public static List<OpenTelemetryMappingRule> getRules() {
        return RULES;
    }
}
