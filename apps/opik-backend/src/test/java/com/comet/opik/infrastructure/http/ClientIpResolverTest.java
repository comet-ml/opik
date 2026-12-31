package com.comet.opik.infrastructure.http;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

@DisplayName("Client IP Resolver")
class ClientIpResolverTest {

    private static final String REMOTE_ADDRESS = "10.0.0.9";

    static Stream<Arguments> resolve() {
        return Stream.of(
                arguments("203.0.113.7", "203.0.113.7"),
                arguments("1.1.1.1, 2.2.2.2,  203.0.113.7 ", "203.0.113.7"),
                arguments("1.1.1.1, 2001:db8::7", "2001:db8::7"),
                arguments("1.1.1.1, ", REMOTE_ADDRESS),
                arguments("1.1.1.1,", REMOTE_ADDRESS),
                arguments(",", REMOTE_ADDRESS),
                arguments(" ", REMOTE_ADDRESS),
                arguments("", REMOTE_ADDRESS),
                arguments(null, REMOTE_ADDRESS));
    }

    @ParameterizedTest
    @MethodSource
    @DisplayName("takes the right-most hop, or the remote address when there is none")
    void resolve(String forwardedFor, String expected) {
        assertThat(ClientIpResolver.resolve(forwardedFor, REMOTE_ADDRESS)).isEqualTo(expected);
    }
}
