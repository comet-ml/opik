package com.comet.opik.infrastructure.health;

import com.comet.opik.infrastructure.BoundedElasticHealthCheckConfig;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import lombok.NonNull;
import lombok.extern.slf4j.Slf4j;
import reactor.core.scheduler.Schedulers;
import ru.vyarus.dropwizard.guice.module.installer.feature.health.NamedHealthCheck;
import ru.vyarus.dropwizard.guice.module.yaml.bind.Config;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Detects a {@code boundedElastic} pool that runs nothing. Every MySQL, S3 and sync HTTP call goes through that pool,
 * span and trace writes included, so once all its threads wait on work that needs the same pool, each request hangs
 * until its caller gives up, while the pod keeps answering probes (OPIK-9508). Such a pool never recovers, so this is
 * wired to liveness: Kubernetes restarts the pod instead of leaving it to collect requests it can't serve.
 *
 * <p>A busy pool also runs no new task for a while, and restarting a pod for that makes an overload worse. The
 * timeout is therefore long, and the probe fails only after several checks in a row do (see {@code bounded_elastic}
 * under {@code health.healthChecks}).
 */
@Singleton
@Slf4j
public class BoundedElasticHealthCheck extends NamedHealthCheck {

    public static final String NAME = "bounded_elastic";

    private final long timeoutMillis;

    @Inject
    public BoundedElasticHealthCheck(
            @NonNull @Config("boundedElasticHealthCheck") BoundedElasticHealthCheckConfig config) {
        this.timeoutMillis = config.getTimeout().toMilliseconds();
    }

    @Override
    public String getName() {
        return NAME;
    }

    @Override
    protected Result check() throws InterruptedException {
        var taskRan = new CountDownLatch(1);
        var task = Schedulers.boundedElastic().schedule(taskRan::countDown);
        if (taskRan.await(timeoutMillis, TimeUnit.MILLISECONDS)) {
            return Result.healthy();
        }
        task.dispose();
        log.error("boundedElastic ran no task in time, reporting unhealthy to trigger restart, timeoutMillis '{}'",
                timeoutMillis);
        return Result.unhealthy("boundedElastic ran no task in time, timeoutMillis '%d'".formatted(timeoutMillis));
    }
}
