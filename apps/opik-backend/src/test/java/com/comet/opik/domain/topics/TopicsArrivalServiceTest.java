package com.comet.opik.domain.topics;

import com.comet.opik.TestConfigUtils;
import com.comet.opik.infrastructure.TopicsConfig;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.sdk.testing.exporter.InMemoryMetricReader;
import org.apache.commons.lang3.RandomStringUtils;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import reactor.core.publisher.Mono;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;

import static com.comet.opik.domain.topics.TopicsMetricsReader.points;
import static com.comet.opik.domain.topics.TopicsMetricsReader.sum;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Topic on arrival's steps on a mocked run store and algorithm: the saved lists read, the labelling and the insert, with
 * their failures, timeouts and budget. The arrival timeout here is short, so a step that hangs ends in milliseconds.
 */
@DisplayName("topics arrival service")
class TopicsArrivalServiceTest {

    private static final Duration TIMEOUT = Duration.ofMillis(400);
    private static final Duration MIN_STEP = Duration.ofMillis(100);
    private static final int TRACES = 5;

    private final InMemoryMetricReader reader = InMemoryMetricReader.create();
    private final TopicRunStore store = mock(TopicRunStore.class);
    private final TopicAlgorithm algorithm = mock(TopicAlgorithm.class);
    private final String workspaceId = TopicsTestData.newId().toString();
    private final TopicVectorsMetrics.Workspace workspace = TopicVectorsMetrics.Workspace.unnamed(workspaceId);
    private final UUID projectId = TopicsTestData.newId();
    private final UUID topicId = TopicsTestData.newId();
    private final List<TopicVector> vectors = IntStream.range(0, TRACES)
            .mapToObj(i -> TopicVectorsFixtures.vector(workspaceId, projectId, TopicsTestData.newId(), 1))
            .toList();
    private final TopicLabeller labeller = input -> {
        var topics = new UUID[input.size()];
        Arrays.fill(topics, topicId);
        return topics;
    };
    private final TopicsArrivalService arrival = new TopicsArrivalService(config(),
            store, algorithm, new TopicsArrivalMetrics(TopicsMetricsReader.meter(reader)));

    @Test
    @DisplayName("each read project's traces get the bound algorithm's labeller's topic, made from the list's topics "
            + "and known-Other vectors, as arrival rows with no run id; the insert skips the deleted-traces check")
    void label() {
        var list = savedList();
        when(store.readSavedLists(workspaceId, List.of(projectId))).thenReturn(Mono.just(List.of(list)));
        when(algorithm.labeller(list.topics(), list.project().otherVectors())).thenReturn(labeller);
        var rows = expectedRows();
        when(store.insertTraceTopics(storeWorkspace(), rows)).thenReturn(Mono.empty());

        var steps = run(ArrivalSteps.STARTED);

        assertThat(steps.stopped()).isFalse();
        verify(store, never()).insertTraceTopicsAndDropDeleted(storeWorkspace(), rows);
        assertThat(sum(reader, "topics.arrival.labelled", "outcome", "topic", "workspace_id", workspaceId))
                .isEqualTo(TRACES);
        assertThat(points(reader, "topics.arrival.failures")).isEmpty();
    }

    @ParameterizedTest
    @EnumSource(ArrivalPhase.class)
    @DisplayName("a failing step (the saved lists read, the labelling or the insert) stops arrival for the workspace: "
            + "it is counted once by phase and error type, and after a failed read the traces count as after_failure")
    void labelWhenStepFailsStopsArrival(ArrivalPhase phase) {
        var list = savedList();
        var error = new IllegalStateException(RandomStringUtils.secure().nextAlphanumeric(20));
        switch (phase) {
            case READ -> when(store.readSavedLists(workspaceId, List.of(projectId))).thenReturn(Mono.error(error));
            case ASSIGN -> {
                when(store.readSavedLists(workspaceId, List.of(projectId))).thenReturn(Mono.just(List.of(list)));
                when(algorithm.labeller(list.topics(), list.project().otherVectors())).thenReturn(input -> {
                    throw error;
                });
            }
            case INSERT -> {
                when(store.readSavedLists(workspaceId, List.of(projectId))).thenReturn(Mono.just(List.of(list)));
                when(algorithm.labeller(list.topics(), list.project().otherVectors())).thenReturn(labeller);
                when(store.insertTraceTopics(storeWorkspace(), expectedRows())).thenReturn(Mono.error(error));
            }
        }

        var steps = run(ArrivalSteps.STARTED);

        assertThat(steps.stopped()).isTrue();
        assertThat(points(reader, "topics.arrival.failures"))
                .containsExactly(failure(phase, "IllegalStateException"));
        assertThat(sum(reader, "topics.arrival.labelled", "outcome", "after_failure", "workspace_id", workspaceId))
                .isEqualTo(phase == ArrivalPhase.READ ? TRACES : 0);
        assertThat(sum(reader, "topics.arrival.labelled", "outcome", "topic", "workspace_id", workspaceId)).isZero();
    }

    @ParameterizedTest
    @EnumSource(value = ArrivalPhase.class, names = {"READ", "INSERT"})
    @DisplayName("a saved lists read or a trace_topics insert that hangs is cut at topics.arrival.timeout as a "
            + "TimeoutException, and the step's time is recorded")
    void labelWhenStepHangsCutsItAtTheTimeout(ArrivalPhase phase) {
        var list = savedList();
        if (phase == ArrivalPhase.READ) {
            when(store.readSavedLists(workspaceId, List.of(projectId))).thenReturn(Mono.never());
        } else {
            when(store.readSavedLists(workspaceId, List.of(projectId))).thenReturn(Mono.just(List.of(list)));
            when(algorithm.labeller(list.topics(), list.project().otherVectors())).thenReturn(labeller);
            when(store.insertTraceTopics(storeWorkspace(), expectedRows())).thenReturn(Mono.never());
        }

        var steps = run(ArrivalSteps.STARTED);

        assertThat(steps.stopped()).isTrue();
        assertThat(points(reader, "topics.arrival.failures")).containsExactly(failure(phase, "TimeoutException"));
        assertThat(sum(reader, "topics.arrival.duration_seconds", "workspace_id", workspaceId))
                .isGreaterThanOrEqualTo(TIMEOUT.minus(MIN_STEP).toNanos() / 1e9);
    }

    @Test
    @DisplayName("a slow trace_topics insert that still answers within topics.arrival.timeout writes the rows")
    void labelWhenInsertSlowButWithinTimeoutWritesTheRows() {
        var list = savedList();
        when(store.readSavedLists(workspaceId, List.of(projectId))).thenReturn(Mono.just(List.of(list)));
        when(algorithm.labeller(list.topics(), list.project().otherVectors())).thenReturn(labeller);
        when(store.insertTraceTopics(storeWorkspace(), expectedRows()))
                .thenReturn(Mono.delay(TIMEOUT.dividedBy(4)).then());

        var steps = run(ArrivalSteps.STARTED);

        assertThat(steps.stopped()).isFalse();
        assertThat(sum(reader, "topics.arrival.labelled", "outcome", "topic", "workspace_id", workspaceId))
                .isEqualTo(TRACES);
        assertThat(sum(reader, "topics.arrival.labelled", "outcome", "over_budget", "workspace_id", workspaceId))
                .isZero();
        assertThat(points(reader, "topics.arrival.failures")).isEmpty();
    }

    @Test
    @DisplayName("topics.arrival.timeout is each workspace's: a workspace whose steps spent its time labels nothing, "
            + "while another one's steps start whole")
    void labelWhenAnotherWorkspaceSpentItsTimeStillLabels() {
        var list = savedList();
        when(store.readSavedLists(workspaceId, List.of(projectId))).thenReturn(Mono.just(List.of(list)));
        when(algorithm.labeller(list.topics(), list.project().otherVectors())).thenReturn(labeller);
        when(store.insertTraceTopics(storeWorkspace(), expectedRows())).thenReturn(Mono.empty());

        var spent = run(ArrivalSteps.STARTED.spend(TIMEOUT));
        var fresh = run(ArrivalSteps.STARTED);

        assertThat(spent.stopped()).isFalse();
        assertThat(fresh.stopped()).isFalse();
        verify(store, times(1)).insertTraceTopics(storeWorkspace(), expectedRows());
        assertThat(sum(reader, "topics.arrival.labelled", "outcome", "over_budget", "workspace_id", workspaceId))
                .isEqualTo(TRACES);
        assertThat(sum(reader, "topics.arrival.labelled", "outcome", "topic", "workspace_id", workspaceId))
                .isEqualTo(TRACES);
    }

    @Test
    @DisplayName("with less than topics.arrival.minStepTime left after the read, the labelling step does not start: "
            + "its traces count as over_budget and get no row")
    void labelWhenLessThanAStepLeftCountsOverBudget() {
        var list = savedList();
        when(store.readSavedLists(workspaceId, List.of(projectId))).thenReturn(Mono.just(List.of(list)));
        when(algorithm.labeller(list.topics(), list.project().otherVectors())).thenReturn(labeller);
        var budget = TickBudget.of(Instant.now(), Duration.ofSeconds(50), Clock.systemUTC());

        var read = arrival.loadLabellers(workspace, List.of(projectId), budget, ArrivalSteps.STARTED).block();
        var steps = arrival.label(workspace, vectors, budget, read.spend(TIMEOUT.minus(MIN_STEP.dividedBy(2))))
                .block();

        assertThat(steps.stopped()).isFalse();
        verify(store, never()).insertTraceTopics(storeWorkspace(), expectedRows());
        assertThat(sum(reader, "topics.arrival.labelled", "outcome", "over_budget", "workspace_id", workspaceId))
                .isEqualTo(TRACES);
        assertThat(points(reader, "topics.arrival.failures")).isEmpty();
    }

    @Test
    @DisplayName("with less than a step left before the tick's deadline, arrival reads and writes nothing and counts "
            + "its traces as over_budget")
    void labelWhenTickBudgetSpentReadsNothing() {
        var budget = TickBudget.of(Instant.now(), MIN_STEP.dividedBy(2), Clock.systemUTC());

        var steps = arrival.loadLabellers(workspace, List.of(projectId), budget, ArrivalSteps.STARTED)
                .flatMap(read -> arrival.label(workspace, vectors, budget, read)).block();

        assertThat(steps).isEqualTo(ArrivalSteps.STARTED);
        verifyNoInteractions(store, algorithm);
        assertThat(sum(reader, "topics.arrival.labelled", "outcome", "over_budget", "workspace_id", workspaceId))
                .isEqualTo(TRACES);
        assertThat(points(reader, "topics.arrival.failures")).isEmpty();
    }

    /** The lists read, then the labelling and insert, of {@link #vectors}, on a tick budget far from its end. */
    private ArrivalSteps run(ArrivalSteps steps) {
        var budget = TickBudget.of(Instant.now(), Duration.ofSeconds(50), Clock.systemUTC());
        return arrival.loadLabellers(workspace, List.of(projectId), budget, steps)
                .flatMap(read -> arrival.label(workspace, vectors, budget, read))
                .block();
    }

    private TopicRunStore.SavedList savedList() {
        var topic = TopicVectorsTestSupport.topic(workspaceId, projectId, 0, TopicVectorsTestSupport.intent(0));
        var project = TopicProject.builder()
                .workspaceId(workspaceId)
                .projectId(projectId)
                .otherVectors(TopicVectorsTestSupport.others(TopicVectorsTestSupport.intent(500)))
                .build();
        return new TopicRunStore.SavedList(project, List.of(topic));
    }

    private List<TraceTopic> expectedRows() {
        return vectors.stream()
                .map(vector -> TraceTopic.builder()
                        .workspaceId(workspaceId)
                        .projectId(projectId)
                        .traceId(vector.traceId())
                        .traceCreatedAt(vector.traceCreatedAt())
                        .topicId(topicId)
                        .source(TraceTopic.Source.ARRIVAL)
                        .runId(null)
                        .build())
                .toList();
    }

    private TopicsMetrics.Workspace storeWorkspace() {
        return new TopicsMetrics.Workspace(workspaceId, workspace.name());
    }

    private TopicsMetricsReader.Point failure(ArrivalPhase phase, String errorType) {
        return new TopicsMetricsReader.Point(1, Attributes.builder()
                .put("workspace_id", workspaceId)
                .put("workspace_name", workspaceId)
                .put("phase", phase.getValue())
                .put("error_type", errorType)
                .build());
    }

    private static TopicsConfig config() {
        var topics = TestConfigUtils.loadConfigTest().getTopics();
        topics.getArrival().setTimeout(io.dropwizard.util.Duration.milliseconds(TIMEOUT.toMillis()));
        topics.getArrival().setMinStepTime(io.dropwizard.util.Duration.milliseconds(MIN_STEP.toMillis()));
        return topics;
    }
}
