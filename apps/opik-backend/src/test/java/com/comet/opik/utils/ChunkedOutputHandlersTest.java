package com.comet.opik.utils;

import org.glassfish.jersey.server.ChunkedOutput;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import reactor.test.StepVerifier;

import java.util.Map;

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
}
