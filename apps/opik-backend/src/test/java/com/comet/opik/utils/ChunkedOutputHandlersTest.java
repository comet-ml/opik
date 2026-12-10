package com.comet.opik.utils;

import org.glassfish.jersey.server.ChunkedOutput;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import reactor.test.StepVerifier;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ChunkedOutputHandlersTest {

    @Test
    @DisplayName("callbacks become ordered chunks that end with the done marker and complete")
    void callbacksBecomeOrderedChunks() {
        var handlers = new ChunkedOutputHandlers(new ChunkedOutput<>(String.class, "\n\n"));

        handlers.handleMessage(Map.of("index", 1));
        handlers.handleMessage(Map.of("index", 2));
        handlers.handleClose();

        StepVerifier.create(handlers.chunks())
                .expectNext("data: {\"index\":1}", "data: {\"index\":2}", "data: [DONE]")
                .verifyComplete();
    }

    @Test
    @DisplayName("a closed output ends the chunks and stops the producer, which then calls neither close nor error")
    void closedOutputEndsTheChunks() {
        var output = new ChunkedOutput<String>(String.class, "\n\n") {
            @Override
            public boolean isClosed() {
                return true;
            }
        };
        var handlers = new ChunkedOutputHandlers(output);

        assertThatThrownBy(() -> handlers.handleMessage(Map.of("index", 1)))
                .isInstanceOf(ClientDisconnectedException.class);
        StepVerifier.create(handlers.chunks()).verifyComplete();
    }
}
