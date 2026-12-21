package com.comet.opik.domain.ailabels;

import com.comet.opik.domain.ailabels.AiLabelStatus.Status;
import com.comet.opik.domain.ailabels.AiLabelSweepDAO.SweepTask;
import com.comet.opik.domain.ailabels.AiLabelSweepDAO.WorkspaceHealth;
import com.comet.opik.domain.topics.TopicsTestClock;
import com.comet.opik.infrastructure.AiLabelsConfig;
import com.comet.opik.podam.PodamFactoryUtils;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.sdk.metrics.SdkMeterProvider;
import io.opentelemetry.sdk.metrics.data.LongPointData;
import io.opentelemetry.sdk.metrics.data.MetricData;
import io.opentelemetry.sdk.metrics.data.MetricDataType;
import io.opentelemetry.sdk.testing.exporter.InMemoryMetricReader;
import org.apache.commons.lang3.RandomStringUtils;
import org.apache.commons.lang3.RandomUtils;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import ru.vyarus.guicey.jdbi3.tx.TransactionTemplate;
import ru.vyarus.guicey.jdbi3.tx.TxConfig;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AiLabelSweepServiceTest {

    private static final List<List<String>> BUCKETS = List.of(List.of("workspace-a"), List.of("workspace-b"));
    private static final List<SweepTask> TASKS = List.of(
            new SweepTask("summary", List.of(1), List.of(Instant.parse("2026-01-01T00:00:00Z"))));

    private final AiLabelSweepDAO sweepDAO = mock(AiLabelSweepDAO.class);
    private final TransactionTemplate template = mock(TransactionTemplate.class);
    private final AiLabelWorkspaceService workspaceService = mock(AiLabelWorkspaceService.class);
    private final AiLabelSweepService service = new AiLabelSweepService(sweepDAO, workspaceService, template,
            new AiLabelsConfig());

    @Test
    void healthKeepsTheLastCompleteSnapshotWhenABucketsHealthQueryFails() {
        assertKeepsTheLastCompleteSnapshot(() -> when(sweepDAO.health(eq(BUCKETS.get(1)), anyList(), eq(1)))
                .thenReturn(Flux.error(new IllegalStateException("bucket down"))));
    }

    @Test
    void healthKeepsTheLastCompleteSnapshotWhenABucketsNeverEndedQueryFails() {
        assertKeepsTheLastCompleteSnapshot(() -> when(sweepDAO.neverEnded(eq(BUCKETS.get(1)), eq(1)))
                .thenReturn(Mono.error(new IllegalStateException("bucket down"))));
    }

    private void assertKeepsTheLastCompleteSnapshot(Runnable failBucket) {
        var a = WorkspaceHealth.builder().workspaceId("workspace-a").unsettled(10).unsettledPastSlo(2).build();
        var b = WorkspaceHealth.builder().workspaceId("workspace-b").unsettled(5).unsettledPastSlo(1).build();
        when(sweepDAO.health(eq(BUCKETS.get(0)), anyList(), eq(0))).thenReturn(Flux.just(a));
        when(sweepDAO.health(eq(BUCKETS.get(1)), anyList(), eq(1))).thenReturn(Flux.just(b));
        when(sweepDAO.neverEnded(anyList(), anyInt())).thenReturn(Mono.just(3L));

        var complete = service.refreshHealth(BUCKETS, TASKS).block();

        failBucket.run();
        var afterFailure = service.refreshHealth(BUCKETS, TASKS).block();

        assertThat(complete.workspaces()).containsExactly(a, b);
        assertThat(complete.neverEnded()).isEqualTo(6);
        assertThat(afterFailure).isEqualTo(complete);
    }

    @Test
    void healthReportsNothingUntilARefreshCompletes() {
        when(sweepDAO.health(anyList(), anyList(), anyInt()))
                .thenReturn(Flux.error(new IllegalStateException("bucket down")));
        when(sweepDAO.neverEnded(anyList(), anyInt())).thenReturn(Mono.just(3L));

        var snapshot = service.refreshHealth(BUCKETS, TASKS).blockOptional();

        assertThat(snapshot).isEmpty();
    }

    @Test
    void healthGaugesReportNothingOnceTheSnapshotIsStale() {
        var reader = InMemoryMetricReader.create();
        var start = Instant.ofEpochSecond(RandomUtils.secure().randomLong(0, 4_000_000_000L));
        var clock = new TopicsTestClock(start);
        var healthInterval = Duration.ofSeconds(RandomUtils.secure().randomLong(1, 3_600));
        var config = new AiLabelsConfig();
        config.setHealthInterval(io.dropwizard.util.Duration.seconds(healthInterval.toSeconds()));
        config.getSweep().setBuckets(BUCKETS.size());
        var measured = new AiLabelSweepService(sweepDAO, workspaceService, template, config,
                SdkMeterProvider.builder().registerMetricReader(reader).build().get("opik.ai_labels"), clock);
        var a = WorkspaceHealth.builder().workspaceId(RandomStringUtils.secure().nextAlphanumeric(32))
                .unsettled(RandomUtils.secure().randomLong(1, 1_000))
                .unsettledPastSlo(RandomUtils.secure().randomLong(1, 1_000))
                .build();
        var b = WorkspaceHealth.builder().workspaceId(RandomStringUtils.secure().nextAlphanumeric(32))
                .unsettled(RandomUtils.secure().randomLong(1, 1_000))
                .unsettledPastSlo(RandomUtils.secure().randomLong(1, 1_000))
                .build();
        var neverEnded = RandomUtils.secure().randomLong(1, 1_000);
        when(sweepDAO.health(eq(BUCKETS.get(0)), anyList(), eq(0))).thenReturn(Flux.just(a));
        when(sweepDAO.health(eq(BUCKETS.get(1)), anyList(), eq(1))).thenReturn(Flux.just(b));
        when(sweepDAO.neverEnded(anyList(), anyInt())).thenReturn(Mono.just(neverEnded));
        var buckets = Map.of(Attributes.empty(), (long) BUCKETS.size());

        measured.refreshHealth(BUCKETS, TASKS).block();
        clock.set(start.plus(healthInterval.multipliedBy(2)));
        var actualFresh = longGauges(reader);
        clock.set(start.plus(healthInterval.multipliedBy(2)).plusMillis(1));
        var actualStale = longGauges(reader);

        assertThat(actualFresh).isEqualTo(Map.of(
                "ai_labels.unsettled", Map.of(Attributes.empty(), a.unsettled() + b.unsettled()),
                "ai_labels.unsettled_past_slo", Map.of(
                        Attributes.of(AttributeKey.stringKey("workspace_id"), a.workspaceId()), a.unsettledPastSlo(),
                        Attributes.of(AttributeKey.stringKey("workspace_id"), b.workspaceId()), b.unsettledPastSlo()),
                "ai_labels.never_ended", Map.of(Attributes.empty(), 2 * neverEnded),
                "ai_labels.sweep.buckets", buckets));
        assertThat(actualStale).isEqualTo(Map.of("ai_labels.sweep.buckets", buckets));
    }

    /** Every long gauge that reported at least one point, by name, with its points' values by attributes. */
    private static Map<String, Map<Attributes, Long>> longGauges(InMemoryMetricReader reader) {
        return reader.collectAllMetrics().stream()
                .filter(metric -> metric.getType() == MetricDataType.LONG_GAUGE
                        && !metric.getLongGaugeData().getPoints().isEmpty())
                .collect(Collectors.toMap(MetricData::getName, metric -> metric.getLongGaugeData().getPoints()
                        .stream()
                        .collect(Collectors.toMap(LongPointData::getAttributes, LongPointData::getValue))));
    }

    @Test
    void failedInFlightReadSkipsOnlyItsBucket() {
        when(template.inTransaction(any(TxConfig.class), any()))
                .thenThrow(new IllegalStateException("mysql down"));

        var candidates = service.sweep(BUCKETS.getFirst(), 0, TASKS).collectList().block();

        assertThat(candidates).isEmpty();
        verify(sweepDAO, never()).sweep(anyList(), anyList(), anyInt(), any());
    }

    @Test
    void eachReadOfTheEnabledListCountsEveryEnabledWorkspace() {
        var reader = InMemoryMetricReader.create();
        var counted = new AiLabelSweepService(sweepDAO, workspaceService, template, new AiLabelsConfig(),
                SdkMeterProvider.builder().registerMetricReader(reader).build().get("opik.ai_labels"),
                Clock.systemUTC());
        when(workspaceService.enabledWorkspaceIds()).thenReturn(List.of("workspace-a", "workspace-b"));

        counted.buckets();
        counted.buckets();

        var points = reader.collectAllMetrics().stream()
                .filter(metric -> metric.getName().equals("ai_labels.enabled_workspace.reads"))
                .flatMap(metric -> metric.getLongSumData().getPoints().stream())
                .collect(Collectors.toMap(
                        point -> point.getAttributes().get(AttributeKey.stringKey("workspace_id")),
                        point -> point.getValue()));
        assertThat(points).isEqualTo(Map.of("workspace-a", 2L, "workspace-b", 2L));
    }

    @Test
    void outcomesCarryWorkspaceTaskErrorCodeAndEndpoint() {
        var status = PodamFactoryUtils.newPodamFactory().manufacturePojo(AiLabelStatus.class).toBuilder()
                .workspaceId("workspace-a").task("summary").status(Status.FAILED).errorCode("invalid_request")
                .build();

        var withEndpoint = AiLabelsTickService.outcomeAttributes(AiLabelEndpoint.GENERATE, status).asMap();
        var withoutEndpoint = AiLabelsTickService.outcomeAttributes(null, status).asMap();

        assertThat(withEndpoint).isEqualTo(Map.of(
                AttributeKey.stringKey("workspace_id"), "workspace-a", AttributeKey.stringKey("task"), "summary",
                AttributeKey.stringKey("error_code"), "invalid_request", AttributeKey.stringKey("endpoint"),
                "generate"));
        assertThat(withoutEndpoint).doesNotContainKey(AttributeKey.stringKey("endpoint")).hasSize(3);
    }
}
