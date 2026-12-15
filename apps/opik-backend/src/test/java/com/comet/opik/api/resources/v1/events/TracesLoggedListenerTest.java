package com.comet.opik.api.resources.v1.events;

import com.comet.opik.api.Source;
import com.comet.opik.api.Trace;
import com.comet.opik.api.events.TracesCreated;
import com.comet.opik.domain.WorkspaceNameService;
import com.comet.opik.podam.PodamFactoryUtils;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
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

    private static final JsonNodeFactory JSON = JsonNodeFactory.instance;

    private final PodamFactory podamFactory = PodamFactoryUtils.newPodamFactory();

    @Test
    void countsTracesPerWorkspaceSourceAndIoAndResolvesAMissingName() {
        var reader = InMemoryMetricReader.create();
        var workspaceNameService = mock(WorkspaceNameService.class);
        when(workspaceNameService.nameOrId("ws-b")).thenReturn("name-b");
        var listener = new TracesLoggedListener(
                SdkMeterProvider.builder().registerMetricReader(reader).build().get("opik.traces"),
                workspaceNameService);
        var base = podamFactory.manufacturePojo(Trace.class);
        var sdkWithInput = base.toBuilder().source(Source.SDK)
                .input(JSON.objectNode().put("q", "hi")).output(null).build();
        var unknownWithOutput = base.toBuilder().source(null)
                .input(null).output(JSON.textNode("answer")).build();
        var sdkBlank = base.toBuilder().source(Source.SDK)
                .input(JSON.objectNode()).output(JSON.textNode("")).build();
        var playground = base.toBuilder().source(Source.PLAYGROUND)
                .input(JSON.objectNode().put("q", "hi")).output(null).build();
        var playgroundEmpty = base.toBuilder().source(Source.PLAYGROUND)
                .input(JSON.arrayNode()).output(JSON.nullNode()).build();

        listener.onTracesCreated(new TracesCreated(
                List.of(sdkWithInput, sdkWithInput, unknownWithOutput, sdkBlank), "ws-a", "user", "name-a"));
        listener.onTracesCreated(new TracesCreated(List.of(sdkWithInput), "ws-a", "user", "name-a"));
        listener.onTracesCreated(
                new TracesCreated(List.of(playground, playground, playgroundEmpty), "ws-b", "user", null));

        var counts = reader.collectAllMetrics().stream()
                .filter(metric -> metric.getName().equals("opik.traces.logged"))
                .flatMap(metric -> metric.getLongSumData().getPoints().stream())
                .collect(Collectors.toMap(
                        point -> String.join("/",
                                point.getAttributes().get(AttributeKey.stringKey("workspace_id")),
                                point.getAttributes().get(AttributeKey.stringKey("workspace_name")),
                                point.getAttributes().get(AttributeKey.stringKey("source")),
                                String.valueOf(point.getAttributes().get(AttributeKey.booleanKey("has_io")))),
                        point -> point.getValue()));
        assertThat(counts).isEqualTo(Map.of(
                "ws-a/name-a/sdk/true", 3L,
                "ws-a/name-a/unknown/true", 1L,
                "ws-a/name-a/sdk/false", 1L,
                "ws-b/name-b/playground/true", 2L,
                "ws-b/name-b/playground/false", 1L));
    }
}
