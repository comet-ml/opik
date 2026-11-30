package com.comet.opik.utils;

import com.clickhouse.client.api.Client;
import com.clickhouse.client.api.query.QueryResponse;
import com.comet.opik.api.resources.utils.ClickHouseContainerUtils;
import com.comet.opik.api.resources.utils.RedisContainerUtils;
import com.comet.opik.infrastructure.RedisConfig;
import com.redis.testcontainers.RedisContainer;
import io.r2dbc.spi.Connection;
import io.r2dbc.spi.ConnectionFactory;
import lombok.Builder;
import org.apache.commons.lang3.RandomStringUtils;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.redisson.Redisson;
import org.redisson.api.RedissonClient;
import org.redisson.api.RedissonReactiveClient;
import org.testcontainers.clickhouse.ClickHouseContainer;
import org.testcontainers.lifecycle.Startables;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Scheduler;
import reactor.core.scheduler.Schedulers;

import java.util.List;
import java.util.concurrent.Callable;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Runs each {@link Offload} helper after a reply from the backend's real clients (r2dbc and v2 ClickHouse, Redisson),
 * in the shapes the backend uses, and records the pool every step ran on.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class OffloadClientThreadsTest {

    private static final String CLICKHOUSE_WORKER = "ClickHouseWorker";
    private static final String REDISSON_NETTY = "redisson-netty";
    private static final String CHC_OPERATION = "chc-operation";
    private static final String BOUNDED_ELASTIC = "boundedElastic";
    private static final String PARALLEL = "parallel";

    private final ClickHouseContainer clickHouse = ClickHouseContainerUtils.newClickHouseContainer();
    private final RedisContainer redis = RedisContainerUtils.newRedisContainer();

    private ConnectionFactory connectionFactory;
    private Client clickHouseClient;
    private RedissonClient redissonClient;
    private RedissonReactiveClient redisClient;
    private final String redisKey = RandomStringUtils.secure().nextAlphanumeric(20);

    /** The pool the client replied on, the pool the next step ran on as written today, and with {@code Offload}. */
    @Builder(toBuilder = true)
    private record Pools(String reply, String withoutOffload, String withOffload) {
    }

    @BeforeAll
    void setUpAll() {
        Startables.deepStart(clickHouse, redis).join();

        var factory = ClickHouseContainerUtils.newDatabaseAnalyticsFactory(clickHouse, "default");
        connectionFactory = factory.build();
        clickHouseClient = factory.buildClient();

        var redisConfig = new RedisConfig();
        redisConfig.setSingleNodeUrl(redis.getRedisURI());
        redissonClient = Redisson.create(redisConfig.build());
        redisClient = redissonClient.reactive();
        redisClient.getBucket(redisKey).set(RandomStringUtils.secure().nextAlphanumeric(10)).block();
    }

    @AfterAll
    void tearDownAll() {
        clickHouseClient.close();
        redissonClient.shutdown();
    }

    Stream<Arguments> stepAfterClientReply() {
        Function<Callable<String>, Mono<String>> blocking = Offload::blocking;
        Function<Callable<String>, Mono<String>> cpu = Offload::cpu;
        return Stream.of(
                // The attachment delete cascade: a DAO read, then an S3 delete
                Arguments.of("blocking call after a ClickHouse read",
                        (Supplier<Mono<?>>) () -> clickHouseRows(1).next(),
                        blocking, expected(CLICKHOUSE_WORKER, BOUNDED_ELASTIC)),
                // The alert job: a Redis read, then a MySQL lookup
                Arguments.of("blocking call after a Redis reply",
                        (Supplier<Mono<?>>) () -> redisClient.getBucket(redisKey).get(),
                        blocking, expected(REDISSON_NETTY, BOUNDED_ELASTIC)),
                // The topics window build: rows from ClickHouse, then work that grows with them
                Arguments.of("CPU step after a ClickHouse read", (Supplier<Mono<?>>) () -> clickHouseRows(1).next(),
                        cpu, expected(CLICKHOUSE_WORKER, PARALLEL)),
                // The v2 client, which the JSONEachRow bulk insert uses, replies on its own pool
                Arguments.of("blocking call after the v2 ClickHouse client",
                        (Supplier<Mono<?>>) this::clickHouseV2Query,
                        blocking, expected(CHC_OPERATION, BOUNDED_ELASTIC)));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource
    void stepAfterClientReply(String name, Supplier<Mono<?>> reply, Function<Callable<String>, Mono<String>> offload,
            Pools expected) {
        var actual = Pools.builder()
                .reply(reply.get().map(__ -> pool()).block())
                .withoutOffload(reply.get().flatMap(__ -> Mono.fromCallable(this::pool)).block())
                .withOffload(reply.get().flatMap(__ -> offload.apply(this::pool)).block())
                .build();

        assertThat(actual).isEqualTo(expected);
    }

    @Test
    void perItemWorkOnClickHouseStreamRunsOnBoundedElastic() {
        // The streamer: subscribed on boundedElastic, each row written to the response in doOnNext
        var withoutOffload = clickHouseRows(5)
                .subscribeOn(Schedulers.boundedElastic())
                .map(__ -> pool())
                .distinct()
                .collectList()
                .block();
        var withOffload = Offload.blockingEach(clickHouseRows(5))
                .map(__ -> pool())
                .distinct()
                .collectList()
                .block();

        assertThat(List.of(withoutOffload, withOffload))
                .isEqualTo(List.of(List.of(CLICKHOUSE_WORKER), List.of(BOUNDED_ELASTIC)));
    }

    @Test
    void subscriberLogicResumesOnItsWorkersAfterClientCalls() {
        // A Redis subscriber: processEvent subscribed on workers, then Redis and ClickHouse calls
        Scheduler workers = Schedulers.newBoundedElastic(4, 100, "redis-subscriber-workers-scheduler-test");
        try {
            var key = RandomStringUtils.secure().nextAlphanumeric(20);
            redisClient.getBucket(key).set(RandomStringUtils.secure().nextAlphanumeric(10)).block();
            var flow = Mono.defer(() -> redisClient.getBucket(key).get()
                    .flatMap(__ -> clickHouseRows(1).next()));

            var actual = Pools.builder()
                    .reply(flow.map(__ -> pool()).subscribeOn(workers).block())
                    .withoutOffload(flow.map(__ -> pool()).subscribeOn(workers).block())
                    .withOffload(flow.transform(Offload::resumeOriginal)
                            .map(__ -> pool())
                            .subscribeOn(workers)
                            .contextWrite(context -> Offload.originalOn(context, workers))
                            .block())
                    .build();

            assertThat(actual).isEqualTo(Pools.builder()
                    .reply(CLICKHOUSE_WORKER)
                    .withoutOffload(CLICKHOUSE_WORKER)
                    .withOffload("redis-subscriber-workers-scheduler-test")
                    .build());
        } finally {
            workers.dispose();
        }
    }

    @Test
    void resourceLogicResumesOnAVirtualThreadAfterClientCalls() {
        // A resource that records the virtual-thread scheduler, then a ClickHouse read
        var resumed = clickHouseRows(1).next()
                .transform(Offload::resumeOriginal)
                .map(__ -> Thread.currentThread())
                .contextWrite(context -> Offload.originalOn(context, Offload.virtualThreads()))
                .block();

        assertThat(resumed.isVirtual()).isTrue();
        assertThat(resumed.getName()).startsWith("offload-request-");
    }

    private Pools expected(String reply, String withOffload) {
        return Pools.builder().reply(reply).withoutOffload(reply).withOffload(withOffload).build();
    }

    private Flux<Long> clickHouseRows(int count) {
        return Flux.usingWhen(connectionFactory.create(),
                connection -> Flux.from(connection.createStatement("SELECT number FROM system.numbers LIMIT :count")
                        .bind("count", count)
                        .execute())
                        .flatMap(result -> result.map((row, metadata) -> row.get("number", Long.class))),
                Connection::close);
    }

    private Mono<Long> clickHouseV2Query() {
        return AsyncUtils.usingClickHouseFuture(() -> clickHouseClient.query("SELECT 1"), QueryResponse::getReadRows);
    }

    private String pool() {
        return Thread.currentThread().getName().replaceAll("(-\\d+)+$", "");
    }
}
