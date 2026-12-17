package com.comet.opik.domain.mapping;

import com.comet.opik.domain.mapping.otel.GenAIMappingRules;
import com.comet.opik.domain.mapping.otel.GeneralMappingRules;
import com.comet.opik.domain.mapping.otel.LangFuseMappingRules;
import com.comet.opik.domain.mapping.otel.LiteLLMMappingRules;
import com.comet.opik.domain.mapping.otel.LiveKitMappingRules;
import com.comet.opik.domain.mapping.otel.LogfireMappingRules;
import com.comet.opik.domain.mapping.otel.OpenInferenceMappingRules;
import com.comet.opik.domain.mapping.otel.PydanticMappingRules;
import com.comet.opik.domain.mapping.otel.SmolagentsMappingRules;
import org.apache.commons.lang3.RandomStringUtils;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

class OpenTelemetryMappingRuleFactoryTest {

    /** Every rule in registration order: the first one that matches a key is the one it maps with. */
    private static final List<OpenTelemetryMappingRule> RULES_IN_ORDER = Stream.of(
            LogfireMappingRules.getRules(),
            GenAIMappingRules.getRules(),
            OpenInferenceMappingRules.getRules(),
            LiveKitMappingRules.getRules(),
            PydanticMappingRules.getRules(),
            LiteLLMMappingRules.getRules(),
            GeneralMappingRules.getRules(),
            SmolagentsMappingRules.getRules(),
            LangFuseMappingRules.getRules())
            .flatMap(List::stream)
            .toList();

    static Stream<String> keys() {
        return Stream.concat(
                RULES_IN_ORDER.stream()
                        .map(OpenTelemetryMappingRule::getRule)
                        .flatMap(rule -> Stream.of(rule, rule + "." + RandomStringUtils.secure().nextAlphanumeric(8))),
                Stream.of(RandomStringUtils.secure().nextAlphanumeric(16)));
    }

    @ParameterizedTest
    @MethodSource("keys")
    void findRuleReturnsTheFirstMatchingRuleInRegistrationOrder(String key) {
        var expected = RULES_IN_ORDER.stream().filter(rule -> rule.matches(key)).findFirst();

        var actual = OpenTelemetryMappingRuleFactory.findRule(key);

        assertThat(actual).isEqualTo(expected);
    }
}
