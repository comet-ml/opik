package com.comet.opik.domain;

import jakarta.ws.rs.ProcessingException;
import org.apache.hc.client5.http.ConnectTimeoutException;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

class EvaluationStarterBuildTriggerTest {

    static Stream<Arguments> neverSentIsTrueOnlyWhenTheCallBrokeBeforeConnecting() {
        return Stream.of(
                // The call broke before it connected: the build did not start.
                Arguments.of(new ConnectException(), true),
                Arguments.of(new ConnectTimeoutException("connect timed out"), true),
                Arguments.of(new UnknownHostException(), true),
                Arguments.of(new NoRouteToHostException(), true),
                // It may have arrived: the build stays in progress for its report.
                Arguments.of(new SocketTimeoutException("Read timed out"), false),
                Arguments.of(new SocketException("Connection reset"), false));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource
    void neverSentIsTrueOnlyWhenTheCallBrokeBeforeConnecting(Exception cause, boolean expected) {
        // The client wraps the cause, as it reaches the trigger.
        assertThat(EvaluationStarterBuildTrigger.neverSent(new ProcessingException(cause))).isEqualTo(expected);
    }
}
