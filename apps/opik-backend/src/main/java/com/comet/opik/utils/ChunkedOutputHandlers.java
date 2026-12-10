package com.comet.opik.utils;

import io.dropwizard.jersey.errors.ErrorMessage;
import lombok.NonNull;
import lombok.extern.slf4j.Slf4j;
import org.glassfish.jersey.server.ChunkedOutput;
import reactor.core.publisher.Sinks;
import reactor.util.concurrent.Queues;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.function.Supplier;

/**
 * Streams chat chunks to the client. The LLM client calls these handlers on its own threads (OkHttp), so a slow
 * reader would hold one of them and queue every other LLM call: each write is queued here, in order, and done in
 * Offload.blockingEach instead. The queue is bounded: a reader that falls a full queue behind is disconnected, which
 * stops the provider call, rather than letting the queue grow with the heap.
 */
@Slf4j
public class ChunkedOutputHandlers {

    // Two callbacks of one call overlap only for an instant (a message, then an error)
    private static final int MAX_EMIT_ATTEMPTS = 10_000;

    private final ChunkedOutput<String> chunkedOutput;
    private final Sinks.Many<Runnable> writes;

    public ChunkedOutputHandlers(@NonNull ChunkedOutput<String> chunkedOutput, int bufferChunks) {
        this.chunkedOutput = chunkedOutput;
        this.writes = Sinks.many().unicast().onBackpressureBuffer(Queues.<Runnable>get(bufferChunks).get());
        Offload.blockingEach(writes.asFlux())
                .subscribe(Runnable::run, error -> log.error("Chat stream writer failed", error));
    }

    /**
     * @throws ClientDisconnectedException when the output is closed, so the producer of the stream can stop; a write
     *                                     that fails, or a reader a full queue behind, closes it
     */
    public void handleMessage(@NonNull Object item) {
        if (chunkedOutput.isClosed()) {
            complete();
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
            complete();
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
        var result = tryEmit(() -> writes.tryEmitNext(write));
        if (result == Sinks.EmitResult.FAIL_OVERFLOW) {
            log.warn("Chat stream reader fell a full buffer behind, closing the stream");
            closeQuietly();
            complete();
        }
        return result.isSuccess();
    }

    // Completing releases the writer's worker once the queued writes are done; every way the stream ends goes here
    private void complete() {
        tryEmit(writes::tryEmitComplete);
    }

    /**
     * Retries only while another callback of the same call is emitting, which is brief, and at most
     * {@link #MAX_EMIT_ATTEMPTS} times; any other result is returned as it is.
     */
    private static Sinks.EmitResult tryEmit(Supplier<Sinks.EmitResult> emit) {
        var result = emit.get();
        for (int attempt = 1; result == Sinks.EmitResult.FAIL_NON_SERIALIZED
                && attempt < MAX_EMIT_ATTEMPTS; attempt++) {
            Thread.onSpinWait();
            result = emit.get();
        }
        return result;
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
            complete();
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
