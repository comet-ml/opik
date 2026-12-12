package com.comet.opik.infrastructure.inference;

import com.comet.opik.utils.Offload;
import lombok.NonNull;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import reactor.core.publisher.Mono;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicReference;

/**
 * The bearer token in {@code inference.tokenFile}, such as a Kubernetes projected ServiceAccount token. Kubernetes
 * rewrites the file before the token expires, so it is re-read once {@code refreshInterval} has passed since the last
 * read. While the file is missing or empty, the fallback, {@code inference.credential}, is sent instead. The token is
 * never logged.
 */
@Slf4j
final class InferenceTokenFile {

    private record Read(String token, Instant at) {
    }

    private final Path path;
    private final Duration refreshInterval;
    private final String fallback;
    private final AtomicReference<Read> last = new AtomicReference<>();

    InferenceTokenFile(@NonNull String path, @NonNull Duration refreshInterval, String fallback) {
        this.path = Path.of(path);
        this.refreshInterval = refreshInterval;
        this.fallback = StringUtils.trimToNull(fallback);
    }

    /** The token to send, or empty when neither the file nor the fallback has one. */
    Mono<String> current() {
        var read = last.get();
        if (read != null && Instant.now().isBefore(read.at().plus(refreshInterval))) {
            return Mono.justOrEmpty(read.token());
        }
        // Concurrent calls past the interval may each read the file: harmless, the last read wins.
        return Offload.blocking(() -> store(readFile()).token());
    }

    /**
     * Reads the file now, whatever the interval, for a call the service refused as unauthorized: the file's token, or
     * empty when it has none. Never the fallback, which would hide why the file's token was refused.
     */
    Mono<String> reread() {
        return Offload.blocking(() -> {
            var token = readFile();
            store(token);
            return token;
        });
    }

    private Read store(String fileToken) {
        var read = new Read(fileToken != null ? fileToken : fallback, Instant.now());
        last.set(read);
        return read;
    }

    private String readFile() {
        try {
            var token = StringUtils.trimToNull(Files.readString(path, StandardCharsets.UTF_8));
            if (token == null) {
                logUnusable("empty");
            }
            return token;
        } catch (IOException exception) {
            // The type tells why; the message is left out of the logs.
            logUnusable(exception.getClass().getSimpleName());
            return null;
        }
    }

    private void logUnusable(String reason) {
        if (fallback != null) {
            log.warn("opik-inference token file unusable, sending inference.credential instead, path '{}', reason '{}'",
                    path, reason);
        } else {
            log.warn("opik-inference token file unusable and inference.credential not set, path '{}', reason '{}'",
                    path, reason);
        }
    }
}
