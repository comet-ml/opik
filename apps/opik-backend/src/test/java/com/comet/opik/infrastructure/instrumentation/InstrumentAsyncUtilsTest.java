package com.comet.opik.infrastructure.instrumentation;

import io.opentelemetry.context.Context;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import static com.comet.opik.infrastructure.instrumentation.InstrumentAsyncUtils.endSegment;
import static com.comet.opik.infrastructure.instrumentation.InstrumentAsyncUtils.startSegment;
import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("InstrumentAsyncUtils")
class InstrumentAsyncUtilsTest {

    @Test
    @DisplayName("a segment ended on another thread leaves the starting thread's context unchanged")
    void endSegment_whenEndedOnAnotherThread_leavesStartingThreadContextUnchanged() {
        var expected = Context.current();

        var segment = startSegment("traces", "Clickhouse", "insert");
        Mono.fromRunnable(() -> endSegment(segment))
                .subscribeOn(Schedulers.boundedElastic())
                .block();

        assertThat(Context.current()).isEqualTo(expected);
    }
}
