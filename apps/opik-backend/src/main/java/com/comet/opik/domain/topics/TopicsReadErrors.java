package com.comet.opik.domain.topics;

import com.clickhouse.client.ClickHouseException;
import com.comet.opik.api.error.ConflictException;
import com.comet.opik.api.error.ErrorMessage;
import com.google.common.base.Throwables;
import jakarta.ws.rs.ServiceUnavailableException;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.Response;
import lombok.NonNull;
import lombok.experimental.UtilityClass;
import lombok.extern.slf4j.Slf4j;
import reactor.core.publisher.Mono;

import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeoutException;

import static com.comet.opik.infrastructure.db.ClickHouseErrorCodes.MEMORY_LIMIT_EXCEEDED;
import static com.comet.opik.infrastructure.db.ClickHouseErrorCodes.TIMEOUT_EXCEEDED;
import static com.comet.opik.infrastructure.db.ClickHouseErrorCodes.TOO_MANY_BYTES;
import static com.comet.opik.infrastructure.db.ClickHouseErrorCodes.TOO_MANY_ROWS;
import static com.comet.opik.infrastructure.db.ClickHouseErrorCodes.TOO_MANY_ROWS_OR_BYTES;

/**
 * How a failed ClickHouse read of the Topics DAOs shows after {@code block()}. The DAOs read through the r2dbc http
 * driver, which fails with the v1 client's checked {@link ClickHouseException}; Reactor wraps it in a runtime exception.
 */
@Slf4j
@UtilityClass
public class TopicsReadErrors {

    static final String RETRY_AFTER_SECONDS = "5";

    private static final Set<Integer> TOO_LARGE_CODES = Set.of(TOO_MANY_ROWS, MEMORY_LIMIT_EXCEEDED, TOO_MANY_BYTES,
            TOO_MANY_ROWS_OR_BYTES);
    private static final Set<Integer> LIMIT_CODES = Set.of(TIMEOUT_EXCEEDED, MEMORY_LIMIT_EXCEEDED);

    /**
     * A size guard of a read API query: rows, bytes or memory. The project is too large for the read and a retry fails
     * the same way, so the read API answers {@code status: too_large}, not an error.
     */
    static boolean isTooLarge(@NonNull Throwable error) {
        return hasCode(error, TOO_LARGE_CODES);
    }

    /**
     * A time guard of a read API query (159), its request budget running out ({@link BudgetExceededException}) or the
     * client timeout: the per-day counts of a large project take a fraction of the budget, so this is a busy cluster,
     * and a retry can pass. The read API answers {@link #busy}.
     */
    static boolean isBusy(@NonNull Throwable error) {
        return hasCode(error, Set.of(TIMEOUT_EXCEEDED)) || Throwables.getCausalChain(error).stream()
                .anyMatch(cause -> cause instanceof BudgetExceededException || cause instanceof TimeoutException);
    }

    /** The read API's {@code topics.read.budget} ran out before a day's query started: the time guard of the request. */
    static final class BudgetExceededException extends RuntimeException {

        BudgetExceededException(String message) {
            super(message);
        }
    }

    /**
     * A time or memory limit, or the client timeout anywhere in the causal chain, of a query that is not the read
     * API's counts: the traces list filtered by topic and the trace summaries, where load can pass and a 503 with
     * Retry-After fits. False for the rows and bytes limits.
     */
    static boolean isLimit(@NonNull Throwable error) {
        return hasCode(error, LIMIT_CODES) || Throwables.getCausalChain(error).stream()
                .anyMatch(TimeoutException.class::isInstance);
    }

    /**
     * Answers a guard trip of {@code topics.filter} ({@link #isLimit}) as a 503 with Retry-After when the query is
     * filtered by topic. Other errors, the rows and bytes limits included, pass as they are.
     */
    public static <T> Mono<T> busyOnFilterGuard(boolean topicFiltered, @NonNull Mono<T> read) {
        if (!topicFiltered) {
            return read;
        }
        return read.onErrorMap(TopicsReadErrors::isLimit, error -> {
            log.warn("Trace query filtered by topic hit a guard", error);
            return busy();
        });
    }

    /**
     * Answers a guard trip of a run by hand's window count ({@code topics.run.read}) as the read API classifies it: a
     * size trip ({@link #isTooLarge}) fails the same way on a retry, so it is a 409; a time trip or the client timeout
     * ({@link #isBusy}) is {@link #busy}. Other errors pass as they are.
     */
    static <T> Mono<T> byHandOnGuard(@NonNull String workspaceId, @NonNull UUID projectId, @NonNull Mono<T> run) {
        return run.onErrorMap(error -> isTooLarge(error) || isBusy(error), error -> {
            if (isTooLarge(error)) {
                log.warn("Topics run by hand: the window is too large to count, workspace '{}', project '{}'",
                        workspaceId, projectId, error);
                return new ConflictException(("Project's window is too large to count under the topics.run.read "
                        + "guards, project '%s'").formatted(projectId));
            }
            log.warn("Topics run by hand: the window count is busy, workspace '{}', project '{}'", workspaceId,
                    projectId, error);
            return busy();
        });
    }

    static ServiceUnavailableException busy() {
        return new ServiceUnavailableException(Response.status(Response.Status.SERVICE_UNAVAILABLE)
                .header(HttpHeaders.RETRY_AFTER, RETRY_AFTER_SECONDS)
                .entity(new ErrorMessage(List.of("Topics are busy; retry shortly")))
                .build());
    }

    private static boolean hasCode(Throwable error, Set<Integer> codes) {
        return Throwables.getCausalChain(error).stream()
                .anyMatch(cause -> cause instanceof ClickHouseException clickHouse
                        && codes.contains(clickHouse.getErrorCode()));
    }
}
