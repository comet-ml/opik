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
    private final AtomicReference<Instant> lastUnusableWarning = new AtomicReference<>();
    private final AtomicReference<Instant> lastRefusalWarning = new AtomicReference<>();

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
            if (token == null) {
                return fallback;
            }
            last.set(new Read(token, clock.instant()));
            return token;
        });
    }

    /**
     * Reads the file now, whatever the interval, for a call the service refused as unauthorized: a token to send once
     * more, or empty when the file holds none other than the refused one. Never the fallback, which would hide why the
     * file's token was refused. A file holding no token drops the refused one, so the next call reads the file again;
     * a file still holding it keeps its first read's time, so the refused token isn't kept any longer for it.
     */
    Mono<String> reread(@NonNull String refused) {
        return Offload.blocking(() -> {
            var token = readFile();
            if (token == null) {
                last.set(null);
                return null;
            }
            if (token.equals(refused)) {
                warnOncePerInterval(lastRefusalWarning,
                        "opik-inference refused the token, and the token file holds no other, path '{}'");
                return null;
            }
            last.set(new Read(token, clock.instant()));
            warnOncePerInterval(lastRefusalWarning,
                    "opik-inference refused the token, sending the call once more with the token file's new one, path '{}'");
            return token;
        });
    }

    /** The file's token, or null when the file is missing or empty. */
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
        }
        return token;
    }

    private void logUnusable(String reason) {
        if (isWarningDue(lastUnusableWarning)) {
            log.warn("opik-inference token file unusable, path '{}', reason '{}', credentialFallback '{}'",
                    path, reason, fallback != null);
        }
    }

    private void warnOncePerInterval(AtomicReference<Instant> lastWarning, String message) {
        if (isWarningDue(lastWarning)) {
            log.warn(message, path);
        }
    }

    /** At most once per refresh interval: while the file is unusable or its token refused, every call gets here. */
    private boolean isWarningDue(AtomicReference<Instant> lastWarning) {
        var now = clock.instant();
        var previous = lastWarning.get();
        return (previous == null || !now.isBefore(previous.plus(refreshInterval)))
                && lastWarning.compareAndSet(previous, now);
    }
}
