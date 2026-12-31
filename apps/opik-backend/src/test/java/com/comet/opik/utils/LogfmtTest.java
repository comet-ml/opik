package com.comet.opik.utils;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

@DisplayName("Logfmt")
class LogfmtTest {

    @Test
    @DisplayName("keeps the order of the fields and leaves out those with no value")
    void format() {
        var fields = new LinkedHashMap<String, Object>();
        fields.put("method", "GET");
        fields.put("apiKeyId", null);
        fields.put("status", 200);

        assertThat(Logfmt.format(fields)).isEqualTo("method=\"GET\" status=\"200\"");
    }

    static Stream<Arguments> escapesValues() {
        return Stream.of(
                arguments("x\" user=\"admin", "x\\\" user=\\\"admin"),
                arguments("x\\", "x\\\\"),
                arguments("x\r\ny", "x\\u000d\\u000ay"),
                arguments("x\u0085\u2028\u2029y", "x\\u0085\\u2028\\u2029y"),
                arguments("naïve 😀", "naïve 😀"));
    }

    @ParameterizedTest
    @MethodSource
    @DisplayName("a value can neither end its field nor start a new line")
    void escapesValues(String value, String expected) {
        assertThat(Logfmt.format(Map.of("key", value))).isEqualTo("key=\"%s\"".formatted(expected));
    }
}
