package com.comet.opik.api.resources.v1.events;

import com.comet.opik.api.events.TracesCreated;
import com.comet.opik.domain.WorkspaceNameService;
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
    private final WorkspaceNameService workspaceNameService;

    @Inject
    public TracesLoggedListener(@NonNull WorkspaceNameService workspaceNameService) {
        this(GlobalOpenTelemetry.get().getMeter("opik.traces"), workspaceNameService);
    }

    // No Meter binding exists to override in tests.
    @VisibleForTesting
    TracesLoggedListener(@NonNull Meter meter, @NonNull WorkspaceNameService workspaceNameService) {
        this.logged = meter.counterBuilder("opik.traces.logged")
                .setDescription("Traces written by trace create calls, by workspace; a re-sent trace counts again,"
                        + " a trace first written by an update (PATCH on an unknown id) is not counted")
                .build();
        this.workspaceNameService = workspaceNameService;
    }

    @Subscribe
    public void onTracesCreated(@NonNull TracesCreated event) {
        // Some create paths carry no name; resolve it so one workspace never splits into two series.
        var name = StringUtils.isNotBlank(event.workspaceName())
                ? event.workspaceName()
                : workspaceNameService.nameOrId(event.workspaceId());
        logged.add(event.traces().size(), Attributes.of(
                ErrorMetricsResolver.WORKSPACE_ID_KEY, event.workspaceId(), ErrorMetricsResolver.WORKSPACE_NAME_KEY,
                name));
    }
}
