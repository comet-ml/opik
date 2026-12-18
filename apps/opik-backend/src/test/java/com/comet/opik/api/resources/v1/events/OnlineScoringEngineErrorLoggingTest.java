package com.comet.opik.api.resources.v1.events;

import org.apache.commons.lang3.exception.ExceptionUtils;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.slf4j.Logger;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class OnlineScoringEngineErrorLoggingTest {

    @Test
    void shouldLogPreparationFailureWithoutMessageText() {
        var userFacingLogger = mock(Logger.class);
        var internalLogger = mock(Logger.class);
        var marker = "marker-%s".formatted(UUID.randomUUID());
        var failure = new IllegalStateException(marker, new IllegalArgumentException(marker));
        var traceId = UUID.randomUUID();

        OnlineScoringEngine.logPreparingLlmRequestError(userFacingLogger, internalLogger, "traceId", traceId,
                failure);

        var logged = ArgumentCaptor.forClass(Throwable.class);
        verify(internalLogger).error(anyString(), eq("traceId"), eq(traceId), eq("IllegalArgumentException"),
                logged.capture());
        assertThat(ExceptionUtils.getStackTrace(logged.getValue())).doesNotContain(marker);
        verify(userFacingLogger).error(anyString(), eq("traceId"), eq(traceId), eq("unexpected error"));
    }
}
