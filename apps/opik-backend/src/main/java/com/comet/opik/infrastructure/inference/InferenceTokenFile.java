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
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicReference;

/**
 * The bearer token in {@code inference.tokenFile}, such as a Kubernetes projected ServiceAccount token. Kubernetes
 * rewrites the file before the token expires, so a token read from it is used for {@code refreshInterval}, then the
 * file is read again. While the file is missing or empty, each call reads it again and sends the fallback,
 * {@code inference.credential}, instead; only a token read from the file is kept. The token is never logged.
 */
@Slf4j
final class InferenceTokenFile {

    private record Read(String token, Instant at) {
    }

    private final Path path;
    private final Duration refreshInterval;
    private final String fallback;
    private final Clock clock;
    private final AtomicReference<Read> last = new AtomicReference<>();
    private final AtomicReference<Instant> lastWarning = new AtomicReference<>();

    InferenceTokenFile(@NonNull String path, @NonNull Duration refreshInterval, String fallback,
            @NonNull Clock clock) {
        this.path = Path.of(path);
        this.refreshInterval = refreshInterval;
        this.fallback = StringUtils.trimToNull(fallback);
        this.clock = clock;
    }

    /** The token to send, or empty when neither the file nor the fallback has one. */
    Mono<String> current() {
        var read = last.get();
        if (read != null && clock.instant().isBefore(read.at().plus(refreshInterval))) {
            return Mono.just(read.token());
        }
        // Concurrent calls past the interval may each read the file: harmless, the last read wins.
        return Offload.blocking(() -> {
            var token = readFile();
            return token != null ? token : fallback;
        });
    }

    /**
     * Reads the file now, whatever the interval, for a call the service refused as unauthorized: the file's token, or
     * empty when it has none. Never the fallback, which would hide why the file's token was refused. When the file has
     * none, the refused token is dropped too, so the next call reads the file again.
     */
    Mono<String> reread() {
        return Offload.blocking(() -> {
            var token = readFile();
            if (token == null) {
                last.set(null);
            }
            return token;
        });
    }

    /** The file's token, kept for the next calls, or null when the file is missing or empty. */
    private String readFile() {
        String token;
        try {
            token = StringUtils.trimToNull(Files.readString(path, StandardCharsets.UTF_8));
        } catch (IOException exception) {
            // The type tells why; the message is left out of the logs.
            logUnusable(exception.getClass().getSimpleName());
            return null;
        }
        if (token == null) {
            logUnusable("empty");
            return null;
        }
        last.set(new Read(token, clock.instant()));
        return token;
    }

    /** At most once per refresh interval: while the file is unusable, every call reads it. */
    private void logUnusable(String reason) {
        var now = clock.instant();
        var previous = lastWarning.get();
        if ((previous != null && now.isBefore(previous.plus(refreshInterval)))
                || !lastWarning.compareAndSet(previous, now)) {
            return;
        }
        log.warn("opik-inference token file unusable, path '{}', reason '{}', credentialFallback '{}'",
                path, reason, fallback != null);
    }
}
