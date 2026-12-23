package com.comet.opik.infrastructure;

import com.comet.opik.infrastructure.net.AllowedCidrs;
import com.comet.opik.utils.JsonUtils;
import io.dropwizard.configuration.ConfigurationParsingException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.HashMap;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.params.provider.Arguments.arguments;

@DisplayName("destination guard allowed CIDRs in the shipped config.yml")
class DestinationGuardAllowedCidrsConfigTest {

    private static final String PROVIDER_VARIABLE = "LLM_PROVIDER_DESTINATION_GUARD_ALLOWED_CIDRS";
    private static final String VIDEO_URL_VARIABLE = "LLM_PROVIDER_VIDEO_URL_DESTINATION_GUARD_ALLOWED_CIDRS";

    private static final Map<String, Function<OpikConfiguration, AllowedCidrs>> GUARDS = Map.of(
            PROVIDER_VARIABLE,
            config -> config.getLlmProviderClient().getDestinationGuardAllowedCidrs(),
            VIDEO_URL_VARIABLE,
            config -> config.getLlmProviderClient().getVideoUrlDestinationGuardAllowedCidrs(),
            "LLM_PROVIDER_TOKEN_AUTH_DESTINATION_GUARD_ALLOWED_CIDRS",
            config -> config.getLlmProviderTokenAuth().getDestinationGuardAllowedCidrs(),
            "WEBHOOK_DESTINATION_GUARD_ALLOWED_CIDRS",
            config -> config.getWebhook().getDestinationGuardAllowedCidrs());

    // spelled out rather than shared with the production code, so a changed message fails here
    private static final String NOT_A_RANGE = "CIDR range is not an IP literal with a prefix length, such as 10.0.0.0/24";
    private static final String PREFIX_TOO_LONG = "CIDR range has a prefix length outside 0 to 32 for IPv4 or 0 to 128"
            + " for IPv6";
    private static final String HOST_BITS_SET = "CIDR range has address bits set past its prefix length, a single"
            + " address is written /32 or /128";
    private static final String NOT_ALLOWABLE = "CIDR range is not inside an allowable private range, allowable:"
            + " '10.0.0.0/8,172.16.0.0/12,192.168.0.0/16,100.64.0.0/10,fc00::/7'";
    private static final String WIDER_THAN_SITE = "CIDR range is wider than one IPv6 site, an IPv6 prefix length must"
            + " be at least 48";
    private static final String METADATA_ENDPOINT = "CIDR range holds a cloud metadata endpoint address, which can"
            + " never be allowed";

    static Stream<Arguments> guards() {
        return GUARDS.keySet().stream().sorted().map(Arguments::arguments);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("guards")
    @DisplayName("a variable sets its own guard's ranges and no other guard's")
    void variableSetsOnlyItsOwnGuard(String variable) throws Exception {
        var ranges = "10.20.30.40/32, 10.20.31.0/24";
        var expected = new HashMap<String, AllowedCidrs>();
        GUARDS.keySet().forEach(guard -> expected.put(guard, AllowedCidrs.NONE));
        expected.put(variable, AllowedCidrs.parse(ranges));

        var config = ShippedConfig.load(Map.of(variable, ranges));

        assertThat(readAll(config)).isEqualTo(expected);
    }

    static Stream<Arguments> unsetOrBlank() {
        return GUARDS.keySet().stream().sorted().flatMap(variable -> Stream.of(
                arguments(variable, Map.of()),
                arguments(variable, Map.of(variable, "")),
                arguments(variable, Map.of(variable, " ")),
                arguments(variable, Map.of(variable, " , ,"))));
    }

    @ParameterizedTest(name = "{0} {1}")
    @MethodSource("unsetOrBlank")
    @DisplayName("an unset or blank variable allows nothing, as Helm and Docker Compose pass an empty one by default")
    void unsetOrBlankVariableAllowsNothing(String variable, Map<String, String> environment) throws Exception {
        assertThat(GUARDS.get(variable).apply(ShippedConfig.load(environment))).isEqualTo(AllowedCidrs.NONE);
    }

    static Stream<Arguments> invalidRanges() {
        return Stream.of(
                invalid("10.20.30.40", NOT_A_RANGE),
                invalid("10.20.30.40/", NOT_A_RANGE),
                invalid("/24", NOT_A_RANGE),
                invalid("10.20.30.40/24/1", NOT_A_RANGE),
                invalid("10.20.30.0/+24", NOT_A_RANGE),
                invalid("10.20.30.0/-1", NOT_A_RANGE),
                invalid("10.20.30.0/ 24", NOT_A_RANGE),
                invalid("10.20.30.0/abc", NOT_A_RANGE),
                invalid("private.example.com/32", NOT_A_RANGE),
                invalid("10.20.30.256/32", NOT_A_RANGE),
                invalid("10.0.0.0/33", PREFIX_TOO_LONG),
                invalid("fd00::/129", PREFIX_TOO_LONG),
                invalid("10.20.30.40/8", HOST_BITS_SET),
                invalid("10.20.30.40/24", HOST_BITS_SET),
                invalid("fd12:3456::1/64", HOST_BITS_SET),
                invalid("0.0.0.0/0", NOT_ALLOWABLE),
                invalid("8.8.8.8/32", NOT_ALLOWABLE),
                invalid("127.0.0.1/32", NOT_ALLOWABLE),
                invalid("169.254.169.254/32", NOT_ALLOWABLE),
                invalid("169.254.0.0/16", NOT_ALLOWABLE),
                invalid("0.0.0.0/8", NOT_ALLOWABLE),
                invalid("10.0.0.0/7", NOT_ALLOWABLE),
                invalid("100.0.0.0/9", NOT_ALLOWABLE),
                invalid("172.32.0.0/16", NOT_ALLOWABLE),
                invalid("192.0.0.0/24", NOT_ALLOWABLE),
                invalid("198.18.0.0/15", NOT_ALLOWABLE),
                invalid("224.0.0.0/4", NOT_ALLOWABLE),
                invalid("::/0", NOT_ALLOWABLE),
                invalid("::1/128", NOT_ALLOWABLE),
                invalid("fe80::/10", NOT_ALLOWABLE),
                invalid("64:ff9b::a00:1/128", NOT_ALLOWABLE),
                invalid("2002:a00:1::/48", NOT_ALLOWABLE),
                invalid("fc00::/6", NOT_ALLOWABLE),
                invalid("fc00::/7", WIDER_THAN_SITE),
                invalid("fd00::/8", WIDER_THAN_SITE),
                invalid("fd00:ec2::/32", WIDER_THAN_SITE),
                invalid("fd12::/47", WIDER_THAN_SITE),
                invalid("100.100.100.200/32", METADATA_ENDPOINT),
                invalid("100.100.0.0/16", METADATA_ENDPOINT),
                invalid("100.64.0.0/10", METADATA_ENDPOINT),
                invalid("fd00:ec2::254/128", METADATA_ENDPOINT),
                invalid("fd00:ec2::23/128", METADATA_ENDPOINT),
                invalid("fd00:ec2::/48", METADATA_ENDPOINT),
                invalid("fd20:ce::254/128", METADATA_ENDPOINT),
                invalid("fd20:ce::/48", METADATA_ENDPOINT),
                invalid("fd00:c1::a9fe:a9fe/128", METADATA_ENDPOINT),
                invalid("fd00:c1::/48", METADATA_ENDPOINT),
                invalid("fd00:a9fe:a9fe::1/128", METADATA_ENDPOINT),
                invalid("fd00:a9fe:a9fe::/48", METADATA_ENDPOINT),
                invalid("fd00:42::42/128", METADATA_ENDPOINT),
                invalid("fd00:42::/48", METADATA_ENDPOINT),
                arguments("10.20.30.40/32,127.0.0.1/32", "%s, range: '127.0.0.1/32'".formatted(NOT_ALLOWABLE)));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("invalidRanges")
    @DisplayName("an invalid range stops the backend at startup, naming the setting and the range")
    void invalidRangeFailsToLoad(String value, String message) {
        assertThatThrownBy(() -> ShippedConfig.load(Map.of(PROVIDER_VARIABLE, value)))
                .isExactlyInstanceOf(ConfigurationParsingException.class)
                .hasMessageContaining("llmProviderClient.destinationGuardAllowedCidrs")
                .hasMessageContaining(message);
    }

    @ParameterizedTest
    @ValueSource(strings = {"10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16", "100.64.0.0/16", "fd12:3456::/48",
            "100.100.100.199/32", "fd00:ec2::255/128", "fd20:ce::253/128", "fd00:c1::a9fe:a9fd/128",
            "fd00:a9fe:a9fe::2/128", "fd00:42::43/128"})
    @DisplayName("a range inside a private range loads as written, right up to a metadata endpoint")
    void allowableRangeLoads(String value) throws Exception {
        assertThat(GUARDS.get(PROVIDER_VARIABLE).apply(ShippedConfig.load(Map.of(PROVIDER_VARIABLE, value))))
                .hasToString(value);
    }

    @Test
    @DisplayName("the LLM provider config keeps every field through the JSON copy the OpenRouter client is built from")
    void llmProviderConfigSurvivesJsonCopy() throws Exception {
        var config = ShippedConfig.load(Map.of(
                PROVIDER_VARIABLE, "10.20.30.40/32,fd12:3456::/64",
                VIDEO_URL_VARIABLE, "10.20.31.0/24"))
                .getLlmProviderClient();

        var copy = JsonUtils.readValue(JsonUtils.writeValueAsBytes(config), LlmProviderClientConfig.class);

        // the copy drops the unset Vertex endpoints' null entries, which read the same
        assertThat(copy)
                .usingRecursiveComparison()
                .ignoringFields("vertexAIClient.multiRegionApiEndpoints")
                .isEqualTo(config);
    }

    private static Arguments invalid(String value, String message) {
        return arguments(value, "%s, range: '%s'".formatted(message, value));
    }

    private static Map<String, AllowedCidrs> readAll(OpikConfiguration config) {
        return GUARDS.entrySet().stream()
                .collect(Collectors.toMap(Map.Entry::getKey, guard -> guard.getValue().apply(config)));
    }
}
