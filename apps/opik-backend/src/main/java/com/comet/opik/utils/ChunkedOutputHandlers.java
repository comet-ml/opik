package com.comet.opik.utils;

import io.dropwizard.jersey.errors.ErrorMessage;
import lombok.NonNull;
import lombok.extern.slf4j.Slf4j;
import org.glassfish.jersey.server.ChunkedOutput;
import reactor.core.publisher.Sinks;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Duration;

/**
 * Streams chat chunks to the client. The LLM client calls these handlers on its own threads (OkHttp), so a slow
 * reader would hold one of them and queue every other LLM call: each write is queued here, in order, and done in
 * Offload.blockingEach instead.
 */
@Slf4j
public class ChunkedOutputHandlers {

    // The callbacks of one call can come from more than one thread (message, then error), so emits retry briefly
    // instead of failing when they overlap
    private static final Sinks.EmitFailureHandler RETRY_OVERLAPPING_EMITS = Sinks.EmitFailureHandler
            .busyLooping(Duration.ofSeconds(1));

    private final ChunkedOutput<String> chunkedOutput;
    private final Sinks.Many<Runnable> writes = Sinks.many().unicast().onBackpressureBuffer();

    public ChunkedOutputHandlers(@NonNull ChunkedOutput<String> chunkedOutput) {
        this.chunkedOutput = chunkedOutput;
        Offload.blockingEach(writes.asFlux())
                .subscribe(Runnable::run, error -> log.error("Chat stream writer failed", error));
    }

    /**
     * @throws ClientDisconnectedException when the output is closed, so the producer of the stream can stop; a write
     *                                     that fails closes it
     */
    public void handleMessage(@NonNull Object item) {
        if (chunkedOutput.isClosed()) {
            throw new ClientDisconnectedException(new IOException("the output stream is already closed"));
        }
        // Add "data: " prefix for SSE format compatibility with OpenAI SDK and LiteLLM
        String chunk = "data: %s".formatted(JsonUtils.writeValueAsString(item));
        if (!emit(() -> write(chunk))) {
            throw new ClientDisconnectedException(new IOException("the output stream is already closed"));
        }
    }

    public void handleClose() {
        // A second close finds the queue completed and does nothing, as closing twice did before
        if (emit(this::close)) {
            writes.tryEmitComplete();
        }
    }

    public void handleError(@NonNull ErrorMessage errorMessage) {
        try {
            handleMessage(errorMessage);
        } catch (UncheckedIOException uncheckedIOException) {
            log.error("Failed to stream error message to client", uncheckedIOException);
        }
        handleClose();
    }

    private boolean emit(Runnable write) {
        try {
            writes.emitNext(write, RETRY_OVERLAPPING_EMITS);
            return true;
        } catch (Sinks.EmissionException closed) {
            return false;
        }
    }

    private void write(String chunk) {
        if (chunkedOutput.isClosed()) {
            return;
        }
        try {
            chunkedOutput.write(chunk);
        } catch (IOException ioException) {
            log.debug("Failed to write chat chunk, closing the stream", ioException);
            closeQuietly();
        }
    }

    private void close() {
        try {
            // Send the [DONE] marker to signal end of stream per OpenAI SSE format
            if (!chunkedOutput.isClosed()) {
                chunkedOutput.write("data: [DONE]");
            }
            chunkedOutput.close();
        } catch (IOException ioException) {
            log.error("Failed to close output stream", ioException);
        }
    }

    private void closeQuietly() {
        try {
            chunkedOutput.close();
        } catch (IOException ioException) {
            log.debug("Failed to close output stream", ioException);
        }
    }
}
