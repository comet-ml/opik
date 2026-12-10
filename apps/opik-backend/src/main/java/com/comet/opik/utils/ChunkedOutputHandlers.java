package com.comet.opik.utils;

import io.dropwizard.jersey.errors.ErrorMessage;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.glassfish.jersey.server.ChunkedOutput;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Sinks;

import java.io.IOException;
import java.io.UncheckedIOException;

/**
 * Turns the LLM client's streaming callbacks into chunks. The callbacks run on the client's threads (OkHttp), so they
 * only push each chunk: the resource writes {@link #chunks()} on its request scheduler (resumeOriginal), so a slow
 * reader holds a request thread, not one that other LLM calls wait for.
 */
@Slf4j
@RequiredArgsConstructor
public class ChunkedOutputHandlers {

    private final @NonNull ChunkedOutput<String> chunkedOutput;
    private final Sinks.Many<String> chunks = Sinks.many().unicast().onBackpressureBuffer();

    /** The chunks in order, completing after the [DONE] marker. */
    public Flux<String> chunks() {
        return chunks.asFlux();
    }

    /**
     * @throws ClientDisconnectedException when the output is closed, so the producer of the stream can stop
     */
    public void handleMessage(@NonNull Object item) {
        if (chunkedOutput.isClosed()) {
            // The producer cancels on this and calls neither close nor error, so the chunks end here
            complete();
            throw new ClientDisconnectedException(new IOException("the output stream is already closed"));
        }
        // Add "data: " prefix for SSE format compatibility with OpenAI SDK and LiteLLM
        emit("data: %s".formatted(JsonUtils.writeValueAsString(item)));
    }

    public void handleClose() {
        // Send the [DONE] marker to signal end of stream per OpenAI SSE format
        emit("data: [DONE]");
        complete();
    }

    public void handleError(@NonNull ErrorMessage errorMessage) {
        try {
            handleMessage(errorMessage);
        } catch (UncheckedIOException uncheckedIOException) {
            log.error("Failed to stream error message to client", uncheckedIOException);
        }
        handleClose();
    }

    /**
     * Writes one chunk. A closed output, or a write that fails and closes it, ends the chunks, so the writer's
     * subscription ends even if the producer never calls back; the producer's next chunk then stops it.
     */
    public void write(@NonNull String chunk) {
        if (chunkedOutput.isClosed()) {
            complete();
            return;
        }
        try {
            chunkedOutput.write(chunk);
        } catch (IOException ioException) {
            log.debug("Failed to write chat chunk, closing the stream", ioException);
            close();
            complete();
        }
    }

    public void close() {
        try {
            chunkedOutput.close();
        } catch (IOException ioException) {
            log.error("Failed to close output stream", ioException);
        }
    }

    // The callbacks of one call can overlap (a message, then an error), and a unicast sink takes one emitter at a time
    private synchronized void emit(String chunk) {
        chunks.tryEmitNext(chunk);
    }

    private synchronized void complete() {
        chunks.tryEmitComplete();
    }
}
