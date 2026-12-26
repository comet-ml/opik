package com.comet.opik.infrastructure.db;

import lombok.NonNull;
import lombok.extern.slf4j.Slf4j;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;
import reactor.util.retry.Retry;

import java.time.Duration;
import java.util.List;

/**
 * Application-level retry for ClickHouse writes that report zero rows (OPIK-6674)
 * and replica reads that return fewer rows than the preceding write reported.
 *
 * <p>This is intentionally a high-level, reactor-based policy rather than the v2 client's
 * built-in retry: {@code Client.Builder#setMaxRetries} / {@code retryOnFailures} only cover
 * transport-level {@code ClientFaultCause}s (connection errors, 503s). They have no concept
 * of a successful INSERT reporting zero rows or a replica returning too few rows.
 * This policy checks those row counts at the application layer.
 *
 * <p>Reusable across operations that issue {@code INSERT ... SELECT} on replicated tables; it is
 * decoupled from any specific config class — callers pass the resolved retry parameters.
 */
@Slf4j
public class IncompleteRowsRetryPolicy {

    private final int maxAttempts;
    private final Duration minBackoff;
    private final Duration maxBackoff;

    public IncompleteRowsRetryPolicy(int maxAttempts, @NonNull Duration minBackoff, @NonNull Duration maxBackoff) {
        this.maxAttempts = maxAttempts;
        this.minBackoff = minBackoff;
        this.maxBackoff = maxBackoff;
    }

    /**
     * Wraps {@code operation} so that a 0-row result (when {@code expectedRows > 0}) is surfaced
     * as {@link ZeroRowsWrittenException} and retried with exponential backoff. After the
     * attempts are exhausted the exception propagates instead of resolving to the truncated 0.
     *
     * <p>When {@code expectedRows <= 0} the guard is a no-op: 0 written rows is a valid outcome.
     */
    public Mono<Long> retryOnZeroRows(@NonNull Mono<Long> operation, long expectedRows,
            @NonNull String operationLabel) {
        if (expectedRows <= 0L) {
            return operation;
        }
        return operation
                .flatMap(actual -> actual == 0L
                        ? Mono.error(new ZeroRowsWrittenException(
                                "%s returned 0 rows; expected %d".formatted(operationLabel, expectedRows)))
                        : Mono.just(actual))
                .retryWhen(backoff(ZeroRowsWrittenException.class, operationLabel));
    }

    /** The retry budget starts on the first short read, not when the original query starts. */
    public <T> Mono<List<T>> retryOnShortRead(@NonNull Mono<List<T>> read, long expectedRows,
            @NonNull String operationLabel, @NonNull Duration retryBudget) {
        if (expectedRows <= 0L) {
            return read;
        }
        return Mono.defer(() -> {
            var firstShortRead = Sinks.empty();
            return read.map(rows -> {
                if (rows.size() < expectedRows) {
                    firstShortRead.tryEmitEmpty();
                    throw new IncompleteReadException(
                            "Expected %d rows but only %d were visible".formatted(expectedRows, rows.size()));
                }
                return rows;
            }).retryWhen(backoff(IncompleteReadException.class, operationLabel))
                    .timeout(firstShortRead.asMono().then(Mono.delay(retryBudget)));
        });
    }

    private Retry backoff(Class<? extends RuntimeException> failure, String operationLabel) {
        return Retry.backoff(maxAttempts, minBackoff)
                .maxBackoff(maxBackoff)
                .filter(failure::isInstance)
                .doBeforeRetry(rs -> log.warn("Retrying attempt {}/{} for [{}]",
                        rs.totalRetries() + 1, maxAttempts, operationLabel, rs.failure()))
                .onRetryExhaustedThrow((spec, signal) -> signal.failure());
    }
}
