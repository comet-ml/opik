package com.comet.opik.api.resources.v1.events;

import com.comet.opik.api.Trace;
import com.comet.opik.api.events.TracesCreated;
import com.comet.opik.domain.WorkspaceNameService;
import com.comet.opik.podam.PodamFactoryUtils;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.sdk.metrics.SdkMeterProvider;
import io.opentelemetry.sdk.testing.exporter.InMemoryMetricReader;
import org.junit.jupiter.api.Test;
import uk.co.jemos.podam.api.PodamFactory;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class TracesLoggedListenerTest {

    private final PodamFactory podamFactory = PodamFactoryUtils.newPodamFactory();

    @Test
    void countsTracesPerWorkspaceAndResolvesAMissingName() {
        var reader = InMemoryMetricReader.create();
        var workspaceNameService = mock(WorkspaceNameService.class);
        when(workspaceNameService.nameOrId("ws-b")).thenReturn("name-b");
        var listener = new TracesLoggedListener(
                SdkMeterProvider.builder().registerMetricReader(reader).build().get("opik.traces"),
                workspaceNameService);
        var trace = podamFactory.manufacturePojo(Trace.class);

        listener.onTracesCreated(new TracesCreated(List.of(trace, trace, trace), "ws-a", "user", "name-a"));
        listener.onTracesCreated(new TracesCreated(List.of(trace), "ws-a", "user", "name-a"));
        listener.onTracesCreated(new TracesCreated(List.of(trace, trace), "ws-b", "user", null));

        var counts = reader.collectAllMetrics().stream()
                .filter(metric -> metric.getName().equals("opik.traces.logged"))
                .flatMap(metric -> metric.getLongSumData().getPoints().stream())
                .collect(Collectors.toMap(
                        point -> point.getAttributes().get(AttributeKey.stringKey("workspace_id")) + "/"
                                + point.getAttributes().get(AttributeKey.stringKey("workspace_name")),
                        point -> point.getValue()));
        assertThat(counts).isEqualTo(Map.of("ws-a/name-a", 4L, "ws-b/name-b", 2L));
    }
}
