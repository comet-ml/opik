package com.comet.opik.api.resources.v1.events;

import com.comet.opik.api.events.TracesCreated;
import com.comet.opik.infrastructure.metrics.ErrorMetricsResolver;
import com.google.common.annotations.VisibleForTesting;
import com.google.common.eventbus.Subscribe;
import io.opentelemetry.api.GlobalOpenTelemetry;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.metrics.LongCounter;
import io.opentelemetry.api.metrics.Meter;
import jakarta.inject.Inject;
import lombok.NonNull;
import org.apache.commons.lang3.StringUtils;
import ru.vyarus.dropwizard.guice.module.installer.feature.eager.EagerSingleton;

/**
 * Counts the traces each workspace logs, so the traffic a workspace would bring to a per-trace feature can be read
 * from metrics instead of from ClickHouse. Counted after the insert, off the request path.
 */
@EagerSingleton
public class TracesLoggedListener {

    private final LongCounter logged;

    @Inject
    public TracesLoggedListener() {
        this(GlobalOpenTelemetry.get().getMeter("opik.traces"));
    }

    @VisibleForTesting
    TracesLoggedListener(@NonNull Meter meter) {
        this.logged = meter.counterBuilder("opik.traces.logged")
                .setDescription("Traces written by trace create calls, by workspace; a re-sent trace counts again")
                .build();
    }

    @Subscribe
    public void onTracesCreated(@NonNull TracesCreated event) {
        var name = StringUtils.defaultIfBlank(event.workspaceName(), event.workspaceId());
        logged.add(event.traces().size(), Attributes.of(
                ErrorMetricsResolver.WORKSPACE_ID_KEY, event.workspaceId(), ErrorMetricsResolver.WORKSPACE_NAME_KEY,
                name));
    }
}
