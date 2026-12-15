package com.comet.opik.domain;

import com.comet.opik.api.error.ErrorMessage;
import com.comet.opik.domain.FreeFormSqlConcurrencyLimiter.Pool;
import com.comet.opik.infrastructure.CustomChartsConfig;
import com.comet.opik.infrastructure.DatabaseAnalyticsReadOnlyFreeFormSqlConfig;
import com.comet.opik.infrastructure.FreeFormSqlPostRunCheckConfig;
import com.comet.opik.infrastructure.lock.LockService;
import jakarta.ws.rs.ClientErrorException;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.Response;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.redisson.client.RedisConnectionException;
import reactor.core.publisher.Mono;
import reactor.test.scheduler.VirtualTimeScheduler;

import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.params.provider.Arguments.arguments;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class FreeFormSqlConcurrencyLimiterTest {

    private static final int WIDGET_LIMIT = 3;
    private static final int PUBLIC_LIMIT = 2;
    private static final Duration WIDGET_WAIT = Duration.ofSeconds(30);
    private static final Pool PUBLIC_POOL = Pool.PUBLIC;
    /** AUDIT mode: socket timeout 200s plus the 60s margin. */
    private static final Duration LEASE = Duration.ofSeconds(260);

    private final LockService lockService = mock(LockService.class);
    private final VirtualTimeScheduler scheduler = VirtualTimeScheduler.create();
    private final String workspaceId = UUID.randomUUID().toString();
    private final String permitId = UUID.randomUUID().toString();
    private final LockService.Lock lock = FreeFormSqlConcurrencyLimiter.slotLock(workspaceId, PUBLIC_POOL,
            PUBLIC_LIMIT);

    private final FreeFormSqlConcurrencyLimiter limiter = newLimiter(FreeFormSqlPostRunCheckConfig.Mode.AUDIT);

    /** Socket timeout 200s; enforced log reads 3 x 10s. */
    private FreeFormSqlConcurrencyLimiter newLimiter(FreeFormSqlPostRunCheckConfig.Mode mode) {
        var customCharts = new CustomChartsConfig();
        customCharts.setMaxConcurrentWidgetQueriesPerWorkspace(WIDGET_LIMIT);
        customCharts.setMaxConcurrentPublicQueriesPerWorkspace(PUBLIC_LIMIT);
        customCharts.setWidgetSlotWait(io.dropwizard.util.Duration.seconds(WIDGET_WAIT.toSeconds()));
        var extended = new DatabaseAnalyticsReadOnlyFreeFormSqlConfig();
        extended.setSocketTimeout(io.dropwizard.util.Duration.seconds(200));
        var postRunCheck = new FreeFormSqlPostRunCheckConfig();
        postRunCheck.setMode(mode);
        postRunCheck.setLogReadDelay(io.dropwizard.util.Duration.seconds(10));
        postRunCheck.setMaxLogReadAttempts(3);
        when(lockService.releaseSlot(any(), any())).thenReturn(Mono.just(true));
        when(lockService.refreshSlot(any(), any(), any())).thenReturn(Mono.just(true));
        return new FreeFormSqlConcurrencyLimiter(lockService, customCharts, extended, postRunCheck, scheduler);
    }

    private void slotFree() {
        when(lockService.tryAcquireSlot(eq(lock), eq(PUBLIC_LIMIT), any(), any())).thenReturn(Mono.just(permitId));
    }

    @ParameterizedTest
    @CsvSource({"OFF, 260", "AUDIT, 260", "ENFORCE, 290"})
    @DisplayName("the slot lease covers the socket timeout, the enforced log reads and a 60s margin")
    void run__whenAcquiring__thenLeaseDerivedFromTimeouts(FreeFormSqlPostRunCheckConfig.Mode mode,
            long expectedLeaseSeconds) {
        when(lockService.tryAcquireSlot(eq(lock), eq(PUBLIC_LIMIT), eq(Duration.ofSeconds(expectedLeaseSeconds)),
                any()))
                .thenReturn(Mono.just(permitId));
        var result = UUID.randomUUID().toString();

        assertThat(
                newLimiter(mode).run(workspaceId, PUBLIC_POOL, () -> CompletableFuture.completedFuture(result)).join())
                .isEqualTo(result);
        verify(lockService).releaseSlot(lock, permitId);
    }

    static Stream<Arguments> pools() {
        return Stream.of(
                arguments(Pool.WIDGETS, WIDGET_LIMIT, WIDGET_WAIT),
                arguments(Pool.PUBLIC, PUBLIC_LIMIT, Duration.ZERO));
    }

    @ParameterizedTest
    @MethodSource("pools")
    @DisplayName("each pool takes its slot from its own semaphore, with its own limit and wait")
    void run__thenAcquiresFromThePoolsOwnSemaphore(Pool pool, int limit, Duration wait) {
        var poolLock = FreeFormSqlConcurrencyLimiter.slotLock(workspaceId, pool, limit);
        when(lockService.tryAcquireSlot(poolLock, limit, LEASE, wait)).thenReturn(Mono.just(permitId));
        var result = UUID.randomUUID().toString();

        assertThat(limiter.run(workspaceId, pool, () -> CompletableFuture.completedFuture(result)).join())
                .isEqualTo(result);
        verify(lockService).releaseSlot(poolLock, permitId);
    }

    @Test
    @DisplayName("the slot key is per workspace and pool, and carries the limit")
    void slotLock__thenKeyedByWorkspacePoolAndLimit() {
        assertThat(FreeFormSqlConcurrencyLimiter.slotLock(workspaceId, Pool.WIDGETS, WIDGET_LIMIT).key())
                .isEqualTo(workspaceId + "-free-form-sql-widget-slots-" + WIDGET_LIMIT);
        assertThat(lock.key()).isEqualTo(workspaceId + "-free-form-sql-public-slots-" + PUBLIC_LIMIT);
    }

    @Test
    @DisplayName("a free slot runs the query and is released only once it completes")
    void run__whenSlotFree__thenRunsAndReleasesOnCompletion() {
        slotFree();
        var query = new CompletableFuture<String>();
        var result = UUID.randomUUID().toString();

        var actual = limiter.run(workspaceId, PUBLIC_POOL, () -> query);
        verify(lockService, never()).releaseSlot(any(), any());

        query.complete(result);
        assertThat(actual.join()).isEqualTo(result);
        verify(lockService).releaseSlot(lock, permitId);
    }

    @Test
    @DisplayName("a running query refreshes its slot every third of the lease, and stops once it completes")
    void run__whileQueryRuns__thenRefreshesSlotUntilCompletion() {
        slotFree();
        var query = new CompletableFuture<String>();

        var actual = limiter.run(workspaceId, PUBLIC_POOL, () -> query);
        scheduler.advanceTimeBy(LEASE.dividedBy(3).multipliedBy(2));
        verify(lockService, times(2)).refreshSlot(lock, permitId, LEASE);

        query.complete(UUID.randomUUID().toString());
        actual.join();
        scheduler.advanceTimeBy(LEASE);
        verify(lockService, times(2)).refreshSlot(lock, permitId, LEASE);
    }

    @Test
    @DisplayName("a failed or lost slot refresh does not fail the query")
    void run__whenRefreshFails__thenReturnsResult() {
        slotFree();
        when(lockService.refreshSlot(lock, permitId, LEASE))
                .thenReturn(Mono.error(new RedisConnectionException(UUID.randomUUID().toString())))
                .thenReturn(Mono.just(false));
        var query = new CompletableFuture<String>();
        var result = UUID.randomUUID().toString();

        var actual = limiter.run(workspaceId, PUBLIC_POOL, () -> query);
        scheduler.advanceTimeBy(LEASE);

        query.complete(result);
        assertThat(actual.join()).isEqualTo(result);
        verify(lockService, times(3)).refreshSlot(lock, permitId, LEASE);
        verify(lockService).releaseSlot(lock, permitId);
    }

    @Test
    @DisplayName("a query that throws before returning its future still releases its slot")
    void run__whenQueryThrowsSynchronously__thenReleases() {
        slotFree();
        var failure = new IllegalStateException(UUID.randomUUID().toString());

        assertThatThrownBy(limiter.run(workspaceId, PUBLIC_POOL, () -> {
            throw failure;
        })::join)
                .isInstanceOf(CompletionException.class)
                .hasCause(failure);
        verify(lockService).releaseSlot(lock, permitId);
    }

    @Test
    @DisplayName("a failed slot release does not fail the query")
    void run__whenReleaseFails__thenReturnsResult() {
        slotFree();
        when(lockService.releaseSlot(lock, permitId))
                .thenReturn(Mono.error(new RedisConnectionException(UUID.randomUUID().toString())));
        var result = UUID.randomUUID().toString();

        assertThat(limiter.run(workspaceId, PUBLIC_POOL, () -> CompletableFuture.completedFuture(result)).join())
                .isEqualTo(result);
        verify(lockService).releaseSlot(lock, permitId);
    }

    @Test
    @DisplayName("a failed query releases its slot only once it fails")
    void run__whenQueryFails__thenReleasesOnFailure() {
        slotFree();
        var query = new CompletableFuture<String>();
        var failure = new IllegalStateException(UUID.randomUUID().toString());

        var actual = limiter.run(workspaceId, PUBLIC_POOL, () -> query);
        verify(lockService, never()).releaseSlot(any(), any());

        query.completeExceptionally(failure);
        assertThatThrownBy(actual::join)
                .isInstanceOf(CompletionException.class)
                .hasCause(failure);
        verify(lockService).releaseSlot(lock, permitId);
    }

    @Test
    @DisplayName("every slot taken returns 429 with Retry-After and the limiter's message, without running the query")
    void run__whenSlotsFull__thenTooManyRequests() {
        when(lockService.tryAcquireSlot(eq(lock), eq(PUBLIC_LIMIT), any(), any())).thenReturn(Mono.empty());
        var ran = new AtomicBoolean();

        assertThatThrownBy(() -> limiter.run(workspaceId, PUBLIC_POOL, () -> {
            ran.set(true);
            return CompletableFuture.completedFuture(UUID.randomUUID().toString());
        }))
                .isInstanceOfSatisfying(ClientErrorException.class, error -> {
                    assertThat(error.getResponse().getStatus())
                            .isEqualTo(Response.Status.TOO_MANY_REQUESTS.getStatusCode());
                    assertThat(error.getResponse().getHeaderString(HttpHeaders.RETRY_AFTER)).isEqualTo("1");
                    assertThat(error.getResponse().getEntity()).isEqualTo(
                            new ErrorMessage(List.of(FreeFormSqlConcurrencyLimiter.TOO_MANY_QUERIES_MESSAGE)));
                });
        assertThat(ran).isFalse();
        verify(lockService, never()).releaseSlot(any(), any());
    }

    @Test
    @DisplayName("a Redis failure runs the query without the limit")
    void run__whenRedisFails__thenRunsWithoutLimit() {
        when(lockService.tryAcquireSlot(eq(lock), eq(PUBLIC_LIMIT), any(), any()))
                .thenReturn(Mono.error(new RedisConnectionException(UUID.randomUUID().toString())));
        var result = UUID.randomUUID().toString();

        assertThat(limiter.run(workspaceId, PUBLIC_POOL, () -> CompletableFuture.completedFuture(result)).join())
                .isEqualTo(result);
        verify(lockService, never()).releaseSlot(any(), any());
        verify(lockService, never()).refreshSlot(any(), any(), any());
    }

    @Test
    @DisplayName("an error other than a Redis failure fails the request instead of dropping the limit")
    void run__whenNonRedisError__thenFails() {
        var failure = new IllegalArgumentException(UUID.randomUUID().toString());
        when(lockService.tryAcquireSlot(eq(lock), eq(PUBLIC_LIMIT), any(), any())).thenReturn(Mono.error(failure));
        var ran = new AtomicBoolean();

        assertThatThrownBy(() -> limiter.run(workspaceId, PUBLIC_POOL, () -> {
            ran.set(true);
            return CompletableFuture.completedFuture(UUID.randomUUID().toString());
        }))
                .isSameAs(failure);
        assertThat(ran).isFalse();
    }
}
