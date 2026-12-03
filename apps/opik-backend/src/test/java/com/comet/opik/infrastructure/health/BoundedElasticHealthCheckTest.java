package com.comet.opik.infrastructure.health;

import com.comet.opik.infrastructure.BoundedElasticHealthCheckConfig;
import io.dropwizard.util.Duration;
import org.junit.jupiter.api.Test;
import reactor.core.scheduler.Scheduler;
import reactor.core.scheduler.Schedulers;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

class BoundedElasticHealthCheckTest {

    private static BoundedElasticHealthCheck newHealthCheck(Duration timeout) {
        var config = new BoundedElasticHealthCheckConfig();
        config.setTimeout(timeout);
        return new BoundedElasticHealthCheck(config);
    }

    @Test
    void checkWhenPoolRunsTasksReportsHealthy() throws InterruptedException {
        var actualResult = newHealthCheck(Duration.seconds(5)).check();

        assertThat(actualResult.isHealthy()).isTrue();
    }

    @Test
    void checkWhenEveryThreadIsHeldReportsUnhealthyUntilOneIsFree() throws InterruptedException {
        var threadHeld = new CountDownLatch(1);
        var releaseThread = new CountDownLatch(1);
        var threadReleased = new CountDownLatch(1);
        var schedulers = Schedulers.setFactoryWithSnapshot(new Schedulers.Factory() {
            @Override
            public Scheduler newBoundedElastic(int threadCap, int queuedTaskCap, ThreadFactory threadFactory,
                    int ttlSeconds) {
                return Schedulers.Factory.super.newBoundedElastic(1, queuedTaskCap, threadFactory, ttlSeconds);
            }
        });
        try {
            Schedulers.boundedElastic().schedule(() -> {
                threadHeld.countDown();
                try {
                    releaseThread.await();
                } catch (InterruptedException exception) {
                    Thread.currentThread().interrupt();
                }
                threadReleased.countDown();
            });
            assertThat(threadHeld.await(5, TimeUnit.SECONDS)).isTrue();

            var actualHeldResult = newHealthCheck(Duration.milliseconds(200)).check();

            assertThat(actualHeldResult.isHealthy()).isFalse();
            assertThat(actualHeldResult.getMessage())
                    .isEqualTo("boundedElastic ran no task in time, timeoutMillis '200'");

            releaseThread.countDown();
            assertThat(threadReleased.await(5, TimeUnit.SECONDS)).isTrue();

            var actualFreeResult = newHealthCheck(Duration.seconds(5)).check();

            assertThat(actualFreeResult.isHealthy()).isTrue();
        } finally {
            releaseThread.countDown();
            Schedulers.resetFrom(schedulers);
        }
    }
}
