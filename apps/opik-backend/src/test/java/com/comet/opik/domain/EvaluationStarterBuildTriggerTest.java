package com.comet.opik.domain;

import com.comet.opik.api.EvaluationStarter;
import com.comet.opik.infrastructure.EvaluationStartersConfig;
import jakarta.ws.rs.ProcessingException;
import jakarta.ws.rs.client.Client;
import jakarta.ws.rs.client.Entity;
import org.apache.hc.client5.http.ConnectTimeoutException;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.Answers;

import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class EvaluationStarterBuildTriggerTest {

    static Stream<Arguments> triggerWhenTheCallBreaks() {
        return Stream.of(
                // The request never left: the build did not start.
                Arguments.of(new ConnectException(), Optional.of(EvaluationStarterBuildTrigger.DID_NOT_START)),
                Arguments.of(new ConnectTimeoutException("connect timed out"),
                        Optional.of(EvaluationStarterBuildTrigger.DID_NOT_START)),
                Arguments.of(new UnknownHostException(), Optional.of(EvaluationStarterBuildTrigger.DID_NOT_START)),
                Arguments.of(new NoRouteToHostException(), Optional.of(EvaluationStarterBuildTrigger.DID_NOT_START)),
                // It may have arrived: the build stays in progress for its report.
                Arguments.of(new SocketTimeoutException("Read timed out"), Optional.empty()),
                Arguments.of(new SocketException("Connection reset"), Optional.empty()));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource
    void triggerWhenTheCallBreaks(Exception cause, Optional<String> expectedReason) {
        var client = mock(Client.class, Answers.RETURNS_DEEP_STUBS);
        when(client.target(anyString()).request(anyString()).post(any(Entity.class)))
                .thenThrow(new ProcessingException(cause));
        var trigger = new EvaluationStarterBuildTrigger(client, EvaluationStartersConfig.builder()
                .triggerUrl("http://platform.invalid/trigger")
                .build());

        var actualReason = trigger.trigger(EvaluationStarterBuildTrigger.Request.builder()
                .buildId(UUID.randomUUID())
                .projectId(UUID.randomUUID())
                .workspaceId(UUID.randomUUID().toString())
                .starterId(EvaluationStarter.GROUNDED)
                .maxCases(15)
                .build());

        assertThat(actualReason).isEqualTo(expectedReason);
    }
}
