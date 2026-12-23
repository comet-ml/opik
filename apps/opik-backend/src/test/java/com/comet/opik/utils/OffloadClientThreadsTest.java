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

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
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
    private final ReplyGate replies = new ReplyGate();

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
    void setUpAll() throws IOException {
        Startables.deepStart(clickHouse, redis).join();

        // Every client talks to its server through the gate, which forwards bytes as they are and is open unless a
        // test holds it
        var factory = ClickHouseContainerUtils.newDatabaseAnalyticsFactory(clickHouse, "default");
        factory.setHost(ReplyGate.HOST);
        factory.setPort(replies.forward(clickHouse.getHost(), clickHouse.getMappedPort(8123)));
        connectionFactory = factory.build();
        clickHouseClient = factory.buildClient();

        var redisUri = URI.create(redis.getRedisURI());
        var redisConfig = new RedisConfig();
        redisConfig.setSingleNodeUrl("redis://%s:%d".formatted(ReplyGate.HOST,
                replies.forward(redisUri.getHost(), redisUri.getPort())));
        redissonClient = Redisson.create(redisConfig.build());
        redisClient = redissonClient.reactive();
        redisClient.getBucket(redisKey).set(RandomStringUtils.secure().nextAlphanumeric(10)).block();
    }

    @AfterAll
    void tearDownAll() {
        clickHouseClient.close();
        redissonClient.shutdown();
        replies.close();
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
                .reply(afterSubscription(reply.get().map(__ -> OffloadTest.pool())))
                .withoutOffload(afterSubscription(reply.get().flatMap(__ -> Mono.fromCallable(OffloadTest::pool))))
                .withOffload(afterSubscription(reply.get().flatMap(__ -> offload.apply(OffloadTest::pool))))
                .build();

        assertThat(actual).isEqualTo(expected);
    }

    @Test
    void perItemWorkOnClickHouseStreamRunsOnBoundedElastic() {
        // The streamer: subscribed on boundedElastic, each row written to the response in doOnNext
        var withoutOffload = clickHouseRows(5)
                .subscribeOn(Schedulers.boundedElastic())
                .map(__ -> OffloadTest.pool())
                .distinct()
                .collectList()
                .block();
        var withOffload = Offload.blockingEach(clickHouseRows(5))
                .map(__ -> OffloadTest.pool())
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
                    .reply(flow.map(__ -> OffloadTest.pool()).subscribeOn(workers).block())
                    .withoutOffload(flow.map(__ -> OffloadTest.pool()).subscribeOn(workers).block())
                    .withOffload(flow.transform(Offload::resumeOriginal)
                            .map(__ -> OffloadTest.pool())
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

    /**
     * Subscribes {@code chain} while the servers' replies are held back, then lets them through. The client
     * registers its callback right after sending, on the subscribing thread; a reply already in by then runs the next
     * step on that thread instead of the client's ({@code main} when a fast local Redis beats a descheduled test
     * thread). Held, the reply can only arrive once the callback is in place, so the pools below are the clients' own
     * on every run.
     */
    private <T> T afterSubscription(Mono<T> chain) {
        CompletableFuture<T> result;
        replies.hold();
        try {
            // Subscribes now, on this thread: every client here registers its reply callback before returning
            result = chain.toFuture();
        } finally {
            replies.release();
        }
        return result.orTimeout(30, TimeUnit.SECONDS).join();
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

    /**
     * Forwards local ports to the test's servers and, while held, keeps every byte a server sends until released.
     * Requests pass straight through. Only when a reply reaches the client changes; the client's threads are its own.
     */
    private static final class ReplyGate implements AutoCloseable {

        static final String HOST = InetAddress.getLoopbackAddress().getHostAddress();

        private final List<AutoCloseable> sockets = new CopyOnWriteArrayList<>();
        private volatile CountDownLatch open = new CountDownLatch(0);

        /** Starts forwarding a new local port to {@code host:port} and returns that port. */
        int forward(String host, int port) throws IOException {
            var listener = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
            sockets.add(listener);
            Thread.ofVirtual().name("reply-gate-accept").start(() -> accept(listener, host, port));
            return listener.getLocalPort();
        }

        void hold() {
            open = new CountDownLatch(1);
        }

        void release() {
            open.countDown();
        }

        private void accept(ServerSocket listener, String host, int port) {
            while (!listener.isClosed()) {
                try {
                    var client = listener.accept();
                    Socket server;
                    try {
                        server = new Socket(host, port);
                    } catch (IOException exception) {
                        client.close();
                        throw exception;
                    }
                    client.setTcpNoDelay(true);
                    server.setTcpNoDelay(true);
                    sockets.add(client);
                    sockets.add(server);
                    Thread.ofVirtual().name("reply-gate-request").start(() -> pump(client, server, false));
                    Thread.ofVirtual().name("reply-gate-reply").start(() -> pump(server, client, true));
                } catch (IOException exception) {
                    // The listener was closed, or the server refused: the client sees its connection fail
                }
            }
        }

        private void pump(Socket from, Socket to, boolean gated) {
            var buffer = new byte[8192];
            try (from; to) {
                int read;
                while ((read = from.getInputStream().read(buffer)) >= 0) {
                    // Capped, so a client that waits for a reply before subscribe returns can't hang the gate: after
                    // 10 s the reply goes through and the thread assertions decide
                    if (gated) {
                        open.await(10, TimeUnit.SECONDS);
                    }
                    to.getOutputStream().write(buffer, 0, read);
                    to.getOutputStream().flush();
                }
            } catch (IOException exception) {
                // One side closed: closing both ends the other direction too
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
            }
        }

        @Override
        public void close() {
            release();
            sockets.forEach(socket -> {
                try {
                    socket.close();
                } catch (Exception exception) {
                    // Already closed
                }
            });
        }
    }
}
