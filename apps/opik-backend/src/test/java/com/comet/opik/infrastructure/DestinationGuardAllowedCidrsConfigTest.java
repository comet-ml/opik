package com.comet.opik.infrastructure;

import com.comet.opik.infrastructure.net.AllowedCidrs;
import com.comet.opik.utils.JsonUtils;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.Map;
import java.util.function.Function;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.params.provider.Arguments.arguments;

@DisplayName("destination guard allowed CIDRs in the shipped config.yml")
class DestinationGuardAllowedCidrsConfigTest {

    private static final Map<String, Function<OpikConfiguration, AllowedCidrs>> GUARDS = Map.of(
            "LLM_PROVIDER_DESTINATION_GUARD_ALLOWED_CIDRS",
            config -> config.getLlmProviderClient().getDestinationGuardAllowedCidrs(),
            "LLM_PROVIDER_VIDEO_URL_DESTINATION_GUARD_ALLOWED_CIDRS",
            config -> config.getLlmProviderClient().getVideoUrlDestinationGuardAllowedCidrs(),
            "LLM_PROVIDER_TOKEN_AUTH_DESTINATION_GUARD_ALLOWED_CIDRS",
            config -> config.getLlmProviderTokenAuth().getDestinationGuardAllowedCidrs(),
            "WEBHOOK_DESTINATION_GUARD_ALLOWED_CIDRS",
            config -> config.getWebhook().getDestinationGuardAllowedCidrs());

    static Stream<Arguments> guards() {
        return GUARDS.keySet().stream().sorted().map(Arguments::arguments);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("guards")
    @DisplayName("a variable sets its own guard's ranges and no other guard's")
    void variableSetsOnlyItsOwnGuard(String variable) throws Exception {
        var config = ShippedConfig.load(Map.of(variable, "10.20.30.40/32, 10.20.31.0/24"));

        GUARDS.forEach((envVariable, readAllowedCidrs) -> {
            if (envVariable.equals(variable)) {
                assertThat(readAllowedCidrs.apply(config)).hasToString("10.20.30.40/32,10.20.31.0/24");
            } else {
                assertThat(readAllowedCidrs.apply(config)).as(envVariable).isSameAs(AllowedCidrs.NONE);
            }
        });
    }

    static Stream<Arguments> unsetOrEmpty() {
        return guards().flatMap(guard -> Stream.of(
                arguments(guard.get()[0], Map.of()),
                arguments(guard.get()[0], Map.of((String) guard.get()[0], ""))));
    }

    @ParameterizedTest(name = "{0} {1}")
    @MethodSource("unsetOrEmpty")
    @DisplayName("an unset or empty variable allows nothing, as Helm and Docker Compose pass an empty one by default")
    void unsetOrEmptyVariableAllowsNothing(String variable, Map<String, String> environment) throws Exception {
        assertThat(GUARDS.get(variable).apply(ShippedConfig.load(environment))).isSameAs(AllowedCidrs.NONE);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("guards")
    @DisplayName("an invalid range stops the backend at startup, naming the setting and the range")
    void invalidRangeFailsToLoad(String variable) {
        assertThatThrownBy(() -> ShippedConfig.load(Map.of(variable, "10.20.30.40/32,0.0.0.0/0")))
                .hasMessageContaining("AllowedCidrs")
                .hasMessageContaining("'0.0.0.0/0' is not inside a private range");
    }

    @Test
    @DisplayName("the LLM provider config keeps its ranges through the JSON copy the OpenRouter client is built from")
    void llmProviderConfigKeepsRangesThroughJsonCopy() throws Exception {
        var config = ShippedConfig.load(Map.of(
                "LLM_PROVIDER_DESTINATION_GUARD_ALLOWED_CIDRS", "10.20.30.40/32,fd12:3456::/64"))
                .getLlmProviderClient();

        var copy = JsonUtils.readValue(JsonUtils.writeValueAsBytes(config), LlmProviderClientConfig.class);

        assertThat(copy.getDestinationGuardAllowedCidrs()).hasToString("10.20.30.40/32,fd12:3456::/64");
        assertThat(copy.getVideoUrlDestinationGuardAllowedCidrs()).isSameAs(AllowedCidrs.NONE);
    }
}
