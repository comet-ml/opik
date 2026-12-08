package com.comet.opik.api.resources.v1.events;

import com.comet.opik.api.Trace;
import com.comet.opik.api.events.TracesCreated;
import com.comet.opik.domain.EnvironmentService;
import com.comet.opik.infrastructure.EnvironmentConfig;
import com.comet.opik.utils.Offload;
import com.google.common.eventbus.Subscribe;
import io.dropwizard.lifecycle.Managed;
import io.opentelemetry.api.GlobalOpenTelemetry;
import io.opentelemetry.api.metrics.LongCounter;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import lombok.NonNull;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Scheduler;
import reactor.core.scheduler.Schedulers;
import ru.vyarus.dropwizard.guice.module.installer.feature.eager.EagerSingleton;
import ru.vyarus.dropwizard.guice.module.yaml.bind.Config;

import java.util.Set;
import java.util.concurrent.Semaphore;
import java.util.stream.Collectors;

/**
 * Auto-creates the environments a trace batch names. At most {@code environment.autoCreateConcurrency} batches run at
 * once on a pod: a batch over the cap is skipped with a warning, and the next batch with the same name creates it.
 */
@Slf4j
@Singleton
@EagerSingleton
public class EnvironmentAutoCreateListener implements Managed {

    private static final String METER_NAME = "opik.environment_auto_create";
    private static final int WORKERS_TTL_SECONDS = 60;

    private final EnvironmentService environmentService;
    private final int concurrency;
    private final Semaphore permits;
    private final Scheduler workers;
    private final LongCounter skipped;

    @Inject
    public EnvironmentAutoCreateListener(@NonNull EnvironmentService environmentService,
            @NonNull @Config("environment") EnvironmentConfig config) {
        this.environmentService = environmentService;
        this.concurrency = config.autoCreateConcurrency();
        // A batch holds its permit until its chain ends, so the permits bound auto-create's use of boundedElastic, where
        // bulkCreate runs its MySQL read and insert: at most `concurrency` tasks per pod
        this.permits = new Semaphore(concurrency);
        // Runs only the chain's steps between those calls. As many threads as permits, so no task waits in the queue
        this.workers = Schedulers.newBoundedElastic(concurrency, concurrency, "environment-auto-create",
                WORKERS_TTL_SECONDS, true);

        var meter = GlobalOpenTelemetry.get().getMeter(METER_NAME);
        meter.gaugeBuilder(METER_NAME + ".in_flight")
                .setDescription("Trace batches auto-creating environments on this pod")
                .ofLongs()
                .buildWithCallback(measurement -> measurement.record(concurrency - permits.availablePermits()));
        this.skipped = meter.counterBuilder(METER_NAME + ".skipped")
                .setDescription("Trace batches that skipped environment auto-create because the cap was reached")
                .build();
    }

    @Subscribe
    public void onTracesCreated(@NonNull TracesCreated event) {
        Set<String> names = event.traces().stream()
                .map(Trace::environment)
                .filter(StringUtils::isNotBlank)
                .collect(Collectors.toSet());

        if (names.isEmpty()) {
            log.debug("Skipping environment auto-create, no environment in the batch, workspace_id '{}'",
                    event.workspaceId());
            return;
        }

        if (!permits.tryAcquire()) {
            skipped.add(1);
            log.warn("Skipping environment auto-create, concurrency cap reached, workspace_id '{}', concurrency '{}'",
                    event.workspaceId(), concurrency);
            return;
        }

        Mono.defer(() -> environmentService.bulkCreate(names, event.workspaceId(), event.userName()))
                .subscribeOn(workers)
                .contextWrite(context -> Offload.originalOn(context, workers))
                .doFinally(signal -> permits.release())
                .subscribe(null, error -> log.error("Failed to auto-create environments for workspace_id '{}'",
                        event.workspaceId(), error));
    }

    @Override
    public void stop() {
        workers.dispose();
    }
}
