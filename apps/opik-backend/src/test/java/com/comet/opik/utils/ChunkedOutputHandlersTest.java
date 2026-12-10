package com.comet.opik.utils;

import org.glassfish.jersey.server.ChunkedOutput;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import reactor.util.concurrent.Queues;

import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ChunkedOutputHandlersTest {

    private static final int BUFFER_CHUNKS = 4;

    @Test
    @DisplayName("a reader a full buffer behind is disconnected, which closes the output and stops the producer")
    void readerAFullBufferBehindIsDisconnected() {
        var stuck = new CountDownLatch(1);
        var closed = new AtomicBoolean();
        var output = new ChunkedOutput<String>(String.class, "\n\n") {
            @Override
            public void write(String chunk) {
                try {
                    stuck.await();
                } catch (InterruptedException exception) {
                    Thread.currentThread().interrupt();
                }
            }

            @Override
            public void close() {
                closed.set(true);
                stuck.countDown();
            }

            @Override
            public boolean isClosed() {
                return closed.get();
            }
        };
        var handlers = new ChunkedOutputHandlers(output, BUFFER_CHUNKS);
        // The writer holds one chunk and prefetches up to SMALL_BUFFER_SIZE, then the sink holds BUFFER_CHUNKS
        int bound = 1 + Queues.SMALL_BUFFER_SIZE + BUFFER_CHUNKS;

        assertThatThrownBy(() -> {
            for (int i = 0; i <= bound; i++) {
                handlers.handleMessage(Map.of("index", i));
            }
        }).isInstanceOf(ClientDisconnectedException.class);
        assertThat(closed).isTrue();
    }
}
