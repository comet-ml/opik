package com.comet.opik.api.resources.v1.events;

import com.comet.opik.api.Source;
import com.comet.opik.api.events.TracesCreated;
import com.comet.opik.domain.WorkspaceNameService;
import com.comet.opik.infrastructure.metrics.ErrorMetricsResolver;
import com.fasterxml.jackson.databind.JsonNode;
import com.google.common.annotations.VisibleForTesting;
import com.google.common.eventbus.Subscribe;
import io.opentelemetry.api.GlobalOpenTelemetry;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.metrics.LongCounter;
import io.opentelemetry.api.metrics.Meter;
import jakarta.annotation.Nullable;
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

    private static final AttributeKey<String> SOURCE_KEY = AttributeKey.stringKey("source");
    private static final AttributeKey<Boolean> HAS_IO_KEY = AttributeKey.booleanKey("has_io");

    private static final Source[] SOURCES = Source.values();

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
                .setDescription("Traces written by trace create calls, by workspace, source and has_io (the trace's"
                        + " own input or output is non-empty at create time); a re-sent trace counts again, a trace"
                        + " first written by an update (PATCH on an unknown id) is not counted")
                .build();
        this.workspaceNameService = workspaceNameService;
    }

    @Subscribe
    public void onTracesCreated(@NonNull TracesCreated event) {
        // Some create paths carry no name; resolve it so one workspace never splits into two series.
        var name = StringUtils.isNotBlank(event.workspaceName())
                ? event.workspaceName()
                : workspaceNameService.nameOrId(event.workspaceId());
        // Slot 2 * ordinal (+1 with I/O); the last pair is a null source.
        var counts = new long[(SOURCES.length + 1) * 2];
        for (var trace : event.traces()) {
            var sourceSlot = trace.source() == null ? SOURCES.length : trace.source().ordinal();
            var hasIo = isPresent(trace.input()) || isPresent(trace.output());
            counts[sourceSlot * 2 + (hasIo ? 1 : 0)]++;
        }
        for (int slot = 0; slot < counts.length; slot++) {
            if (counts[slot] == 0) {
                continue;
            }
            var sourceSlot = slot / 2;
            var source = sourceSlot == SOURCES.length ? Source.UNKNOWN_VALUE : SOURCES[sourceSlot].getValue();
            logged.add(counts[slot], Attributes.of(
                    ErrorMetricsResolver.WORKSPACE_ID_KEY, event.workspaceId(),
                    ErrorMetricsResolver.WORKSPACE_NAME_KEY, name,
                    SOURCE_KEY, source,
                    HAS_IO_KEY, slot % 2 == 1));
        }
    }

    // Constant time on purpose: no tree walk, so a container of blanks counts as present.
    private static boolean isPresent(@Nullable JsonNode node) {
        if (node == null || node.isNull() || node.isMissingNode()) {
            return false;
        }
        if (node.isTextual()) {
            return !node.textValue().isEmpty();
        }
        return !node.isContainerNode() || !node.isEmpty();
    }
}
