package com.comet.opik.utils;

import io.dropwizard.jersey.errors.ErrorMessage;
import lombok.Locked;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.glassfish.jersey.server.ChunkedOutput;

import java.io.IOException;
import java.io.UncheckedIOException;

@Slf4j
@RequiredArgsConstructor
public class ChunkedOutputHandlers {
    private final @NonNull ChunkedOutput<String> chunkedOutput;

    /**
     * Runs the step that hands the output to Jersey while no message, error or close is running: one that overlaps
     * the hand-over can leave the response open for ever, or close it before a queued chunk is written.
     */
    @Locked
    public void attach(@NonNull Runnable handOver) {
        handOver.run();
    }

    /**
     * @throws ClientDisconnectedException when the output is closed or can't be written to, so the producer of the
     *                                     stream can stop
     */
    @Locked
    public void handleMessage(@NonNull Object item) {
        if (chunkedOutput.isClosed()) {
            throw new ClientDisconnectedException(new IOException("the output stream is already closed"));
        }
        try {
            // Add "data: " prefix for SSE format compatibility with OpenAI SDK and LiteLLM
            chunkedOutput.write("data: %s".formatted(JsonUtils.writeValueAsString(item)));
        } catch (IOException ioException) {
            throw new ClientDisconnectedException(ioException);
        }
    }

    @Locked
    public void handleClose() {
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

    /** Calls {@link #handleMessage} and {@link #handleClose} under the lock it holds: the lock must be reentrant. */
    @Locked
    public void handleError(@NonNull ErrorMessage errorMessage) {
        try {
            handleMessage(errorMessage);
        } catch (UncheckedIOException uncheckedIOException) {
            log.error("Failed to stream error message to client", uncheckedIOException);
        }
        handleClose();
    }
}
