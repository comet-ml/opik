package com.comet.opik.domain;

import com.comet.opik.api.error.ErrorMessage;
import com.comet.opik.infrastructure.CustomChartsConfig;
import com.comet.opik.infrastructure.DatabaseAnalyticsReadOnlyFreeFormSqlConfig;
import com.comet.opik.infrastructure.FreeFormSqlPostRunCheckConfig;
import com.comet.opik.infrastructure.lock.LockService;
import io.opentelemetry.api.GlobalOpenTelemetry;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.metrics.LongCounter;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import jakarta.ws.rs.ClientErrorException;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.Response;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.redisson.client.RedisException;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Scheduler;
import reactor.core.scheduler.Schedulers;
import ru.vyarus.dropwizard.guice.module.yaml.bind.Config;

import java.time.Duration;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

import static io.opentelemetry.api.common.AttributeKey.stringKey;

/**
 * Caps how many free-form SQL queries one workspace runs at once, across every backend pod, with Redis semaphores. Each
 * {@link Pool} has its own semaphore and limit, so public analytics-queries callers cannot starve the dashboard and
 * Insights Views widgets. Ollie's chart authoring on the internal endpoint does not go through it: our internal model
 * runs those queries.
 * A widget query that finds every slot taken waits up to {@link CustomChartsConfig#getWidgetSlotWait()} for one, a
 * public one does not; either then gets 429 with Retry-After. When Redis fails ({@link RedisException}) the query runs
 * without the cap (fail open): ClickHouse's per-account concurrency cap still applies. Any other error fails the
 * request, so a bug cannot silently switch the cap off.
 */
@Slf4j
@Singleton
public class FreeFormSqlConcurrencyLimiter {

    public static final String TOO_MANY_QUERIES_MESSAGE = "Too many free-form SQL queries are running in this workspace. Please retry shortly.";

    /** The callers that share a workspace's slots. */
    @RequiredArgsConstructor
    public enum Pool {
        WIDGETS("widget"),
        PUBLIC("public");

        private final String value;
    }

    private record PoolSettings(int maxConcurrentQueries, Duration slotWait) {
    }

    private static final AttributeKey<String> OUTCOME_KEY = stringKey("outcome");
    private static final AttributeKey<String> POOL_KEY = stringKey("pool");

    /** Headroom over the query and the enforced log reads, for the EXPLAINs, the log reads' own queries and names. */
    private static final Duration LEASE_MARGIN = Duration.ofSeconds(60);

    private final LockService lockService;
    private final Map<Pool, PoolSettings> pools;
    private final Duration lease;
    private final Duration refreshInterval;
    private final Scheduler refreshScheduler;
    private final LongCounter outcomes;

    // Hand-written rather than Lombok's: image builds do not read lombok.config, so a generated constructor loses the
    // @Config qualifiers and the configs are injected as empty default instances.
    @Inject
    public FreeFormSqlConcurrencyLimiter(@NonNull LockService lockService,
            @NonNull @Config("customCharts") CustomChartsConfig customCharts,
            @NonNull @Config("databaseAnalyticsReadOnlyFreeFormExtendedSql") DatabaseAnalyticsReadOnlyFreeFormSqlConfig extended,
            @NonNull @Config("freeFormSqlPostRunCheck") FreeFormSqlPostRunCheckConfig postRunCheck) {
        this(lockService, customCharts, extended, postRunCheck, Schedulers.parallel());
    }

    FreeFormSqlConcurrencyLimiter(@NonNull LockService lockService, @NonNull CustomChartsConfig customCharts,
            @NonNull DatabaseAnalyticsReadOnlyFreeFormSqlConfig extended,
            @NonNull FreeFormSqlPostRunCheckConfig postRunCheck, @NonNull Scheduler refreshScheduler) {
        this.lockService = lockService;
        this.pools = new EnumMap<>(Map.of(
                Pool.WIDGETS, new PoolSettings(customCharts.getMaxConcurrentWidgetQueriesPerWorkspace(),
                        customCharts.getWidgetSlotWait().toJavaDuration()),
                Pool.PUBLIC, new PoolSettings(customCharts.getMaxConcurrentPublicQueriesPerWorkspace(),
                        Duration.ZERO)));
        this.lease = slotLease(extended, postRunCheck);
        this.refreshInterval = lease.dividedBy(3);
        this.refreshScheduler = refreshScheduler;
        this.outcomes = GlobalOpenTelemetry.get()
                .getMeter(FreeFormSqlQueryService.METRIC_NAMESPACE)
                .counterBuilder("opik.free_form_sql.concurrency_limit")
                .setDescription("Per-workspace free-form SQL slot outcomes by pool: acquired, rejected or "
                        + "limit_unavailable")
                .build();
    }

    /**
     * How long a slot outlives a pod that died mid-query: a running query refreshes its slot every third of it, so
     * the lease only has to cover one step of the run. Derived, not configured: the query up to the client's socket
     * timeout, plus every enforced log read, plus {@link #LEASE_MARGIN}. In audit mode the check runs after the
     * response, outside the slot.
     */
    private Duration slotLease(DatabaseAnalyticsReadOnlyFreeFormSqlConfig extended,
            FreeFormSqlPostRunCheckConfig postRunCheck) {
        var logReads = postRunCheck.getMode() == FreeFormSqlPostRunCheckConfig.Mode.ENFORCE
                ? postRunCheck.getLogReadDelay().toJavaDuration().multipliedBy(postRunCheck.getMaxLogReadAttempts())
                : Duration.ZERO;
        return extended.getSocketTimeout().toJavaDuration().plus(logReads).plus(LEASE_MARGIN);
    }

    /**
     * Runs {@code query} in one of the workspace's slots in {@code pool} and frees the slot when it completes, either
     * way. The slot is taken on the caller's thread, which also starts the query, so the query sees the request's
     * scope (the public endpoint's rate limit, for one). Throws the 429 when no slot frees up in time.
     */
    public <T> CompletableFuture<T> run(@NonNull String workspaceId, @NonNull Pool pool,
            @NonNull Supplier<CompletableFuture<T>> query) {
        var settings = pools.get(pool);
        var lock = slotLock(workspaceId, pool, settings.maxConcurrentQueries());
        return acquire(lock, pool, settings)
                .map(permitId -> runInSlot(lock, permitId, query))
                .orElseGet(() -> start(query));
    }

    /**
     * The workspace's semaphore for {@code pool}. The limit is in the key: Redisson sets a semaphore's permits only
     * when creating it, so a changed limit takes effect at once on a new semaphore instead of after the old one
     * expires. During a rolling deploy that changes the limit, pods on the old and on the new config count against
     * different semaphores, so until the rollout ends a workspace can run both limits at once (4 to 2 allows 6).
     */
    public static LockService.Lock slotLock(@NonNull String workspaceId, @NonNull Pool pool,
            int maxConcurrentQueries) {
        return new LockService.Lock(workspaceId, "free-form-sql-%s-slots-%d".formatted(pool.value,
                maxConcurrentQueries));
    }

    private Optional<String> acquire(LockService.Lock lock, Pool pool, PoolSettings settings) {
        return lockService.tryAcquireSlot(lock, settings.maxConcurrentQueries(), lease, settings.slotWait())
                .doOnNext(permitId -> count("acquired", pool))
                .map(Optional::of)
                .switchIfEmpty(Mono.defer(() -> {
                    count("rejected", pool);
                    return Mono.error(tooManyQueries());
                }))
                .onErrorResume(RedisException.class, error -> {
                    // The metric is the signal; the stack trace would repeat on every query while Redis is down.
                    log.warn("Free-form SQL slot unavailable, running without the workspace limit, lock '{}', "
                            + "error '{}'", lock.key(), error.toString());
                    log.debug("Free-form SQL slot unavailable, lock '{}'", lock.key(), error);
                    count("limit_unavailable", pool);
                    return Mono.just(Optional.empty());
                })
                .block();
    }

    private <T> CompletableFuture<T> runInSlot(LockService.Lock lock, String permitId,
            Supplier<CompletableFuture<T>> query) {
        var refresh = Flux.interval(refreshInterval, refreshInterval, refreshScheduler)
                .concatMap(tick -> lockService.refreshSlot(lock, permitId, lease)
                        .onErrorResume(error -> {
                            log.debug("Failed to refresh free-form SQL slot, lock '{}'", lock.key(), error);
                            return Mono.empty();
                        }))
                .subscribe(refreshed -> {
                    if (!refreshed) {
                        log.warn("Free-form SQL slot expired while its query ran, lock '{}'", lock.key());
                    }
                });
        return start(query).whenComplete((value, error) -> {
            refresh.dispose();
            release(lock, permitId);
        });
    }

    private static <T> CompletableFuture<T> start(Supplier<CompletableFuture<T>> query) {
        try {
            return query.get();
        } catch (RuntimeException error) {
            return CompletableFuture.failedFuture(error);
        }
    }

    private void release(LockService.Lock lock, String permitId) {
        lockService.releaseSlot(lock, permitId)
                .subscribe(released -> {
                }, error -> log.warn("Failed to release free-form SQL slot, it frees when its lease ends, lock '{}', "
                        + "error '{}'", lock.key(), error.toString()));
    }

    private void count(String outcome, Pool pool) {
        outcomes.add(1, Attributes.of(OUTCOME_KEY, outcome, POOL_KEY, pool.value));
    }

    private static ClientErrorException tooManyQueries() {
        return new ClientErrorException(Response.status(Response.Status.TOO_MANY_REQUESTS)
                .header(HttpHeaders.RETRY_AFTER, FreeFormSqlQueryService.RETRY_AFTER_SECONDS)
                .entity(new ErrorMessage(List.of(TOO_MANY_QUERIES_MESSAGE)))
                .build());
    }
}
