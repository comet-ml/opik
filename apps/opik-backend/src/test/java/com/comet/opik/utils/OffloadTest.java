package com.comet.opik.utils;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Scheduler;
import reactor.core.scheduler.Schedulers;
import reactor.util.context.Context;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * What {@link OffloadClientThreadsTest} can't cover with real clients: {@code resumeOriginal} on a {@code Flux} and
 * with no pool set, and the bounds of {@link Offload#virtualThreads()}.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class OffloadTest {

    private static final String CLIENT = "offload-test-client";
    private static final String WORKERS = "offload-test-workers";

    private Scheduler client;
    private Scheduler workers;

    @BeforeAll
    void setUpAll() {
        client = Schedulers.newSingle(CLIENT);
        workers = Schedulers.newSingle(WORKERS);
    }

    @AfterAll
    void tearDownAll() {
        client.dispose();
        workers.dispose();
    }

    Stream<Arguments> resumeOriginal() {
        UnaryOperator<Context> withWorkers = context -> Offload.originalOn(context, workers);
        UnaryOperator<Context> unset = UnaryOperator.identity();
        Supplier<Flux<Integer>> flux = () -> Flux.just(1, 2, 3).publishOn(client).transform(Offload::resumeOriginal);
        Supplier<Flux<Integer>> mono = () -> Mono.just(1).publishOn(client).transform(Offload::resumeOriginal).flux();
        return Stream.of(
                Arguments.of("Flux with a pool set", flux, withWorkers, WORKERS),
                Arguments.of("Mono with no pool set", mono, unset, CLIENT),
                Arguments.of("Flux with no pool set", flux, unset, CLIENT));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource
    void resumeOriginal(String name, Supplier<Flux<Integer>> replies, UnaryOperator<Context> context, String expected) {
        var actual = replies.get().map(__ -> pool())
                .distinct()
                .collectList()
                .contextWrite(context::apply)
                .block();

        assertThat(actual).isEqualTo(List.of(expected));
    }

    Stream<Arguments> subscribeOnOriginal() {
        UnaryOperator<Context> withWorkers = context -> Offload.originalOn(context, workers);
        UnaryOperator<Context> unset = UnaryOperator.identity();
        Supplier<Flux<String>> flux = () -> Flux.defer(() -> Flux.just(pool())).transform(Offload::subscribeOnOriginal);
        Supplier<Flux<String>> mono = () -> Mono.fromCallable(OffloadTest::pool)
                .transform(Offload::subscribeOnOriginal)
                .flux();
        return Stream.of(
                Arguments.of("Mono with a pool set", mono, withWorkers, WORKERS),
                Arguments.of("Flux with a pool set", flux, withWorkers, WORKERS),
                Arguments.of("Mono with no pool set", mono, unset, CLIENT),
                Arguments.of("Flux with no pool set", flux, unset, CLIENT));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource
    void subscribeOnOriginal(String name, Supplier<Flux<String>> source, UnaryOperator<Context> context,
            String expected) {
        // Subscribed from the client thread, as a resource subscribes from its Jetty thread
        var actual = Mono.defer(() -> source.get().contextWrite(context::apply).collectList())
                .subscribeOn(client)
                .block();

        assertThat(actual).isEqualTo(List.of(expected));
    }

    @Test
    void virtualThreadsRunAtMostTheConfiguredCapAtOnceAndQueueTheRest() {
        var cap = 3;
        var tasks = cap + 10;
        Offload.configure(cap, Schedulers.DEFAULT_BOUNDED_ELASTIC_QUEUESIZE);
        try {
            assertCapHolds(cap, tasks);
        } finally {
            Offload.configure(Schedulers.DEFAULT_BOUNDED_ELASTIC_SIZE, Schedulers.DEFAULT_BOUNDED_ELASTIC_QUEUESIZE);
        }
    }

    private void assertCapHolds(int cap, int tasks) {
        var running = new AtomicInteger();
        var maxRunning = new AtomicInteger();
        var release = new CountDownLatch(1);

        var done = Flux.range(0, tasks)
                .flatMap(__ -> Mono.fromCallable(() -> {
                    maxRunning.accumulateAndGet(running.incrementAndGet(), Math::max);
                    release.await();
                    running.decrementAndGet();
                    return Thread.currentThread();
                }).subscribeOn(Offload.virtualThreads()), tasks)
                .collectList()
                .toFuture();

        await().untilAsserted(() -> assertThat(running.get()).isEqualTo(cap));
        release.countDown();
        var threads = done.join();

        assertThat(threads).hasSize(tasks).allMatch(Thread::isVirtual)
                .allMatch(thread -> thread.getName().startsWith("offload-request-"));
        assertThat(maxRunning.get()).isEqualTo(cap);
    }

    @Test
    void virtualThreadsRunTimers() {
        var actual = Mono.delay(Duration.ofMillis(10), Offload.virtualThreads())
                .map(__ -> Thread.currentThread())
                .block();

        assertThat(actual.isVirtual()).isTrue();
        assertThat(actual.getName()).startsWith("offload-request-");
    }

    /** The current thread's pool: its name without the numeric suffixes ({@code ClickHouseWorker-3-1}). */
    static String pool() {
        return Thread.currentThread().getName().replaceAll("(-\\d+)+$", "");
    }
}
