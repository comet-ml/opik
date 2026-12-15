package com.comet.opik.domain.topics;

import com.comet.opik.TestConfigUtils;
import com.comet.opik.infrastructure.TopicsConfig;
import com.comet.opik.infrastructure.TopicsStage;
import com.comet.opik.infrastructure.bi.AnalyticsService;
import com.comet.opik.infrastructure.lock.LockService;
import io.dropwizard.util.Duration;
import jakarta.ws.rs.ServiceUnavailableException;
import org.apache.commons.lang3.RandomStringUtils;
import org.apache.commons.lang3.RandomUtils;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;
import ru.vyarus.guicey.jdbi3.tx.TransactionTemplate;
import ru.vyarus.guicey.jdbi3.tx.TxConfig;

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The planner on mocked collaborators: its run by hand when its publish fails, where what the caller gets depends
 * only on what the store answers after the failure, and its plan's one deadline over the night pass and the discovery
 * phase. The store's compare-and-sets behind those answers are pinned against MySQL
 * in {@link TopicsDaoStorageTest#publishFailureMovesAreCompareAndSet}.
 */
@DisplayName("topics run planner")
class TopicsRunPlannerTest {

    private final TopicsConfig config = TestConfigUtils.loadConfigTest().getTopics();
    private final TopicWorkspaceService workspaceService = mock(TopicWorkspaceService.class);
    private final TopicRunStore store = mock(TopicRunStore.class);
    private final TopicsDiscoveryCandidates candidates = mock(TopicsDiscoveryCandidates.class);
    private final TopicsRunPublisher publisher = mock(TopicsRunPublisher.class);
    private final TransactionTemplate template = mock(TransactionTemplate.class);
    private final TopicsRunReconciler reconciler = mock(TopicsRunReconciler.class);
    private final TopicsNightPass nightPass = mock(TopicsNightPass.class);
    private final AnalyticsService analyticsService = mock(AnalyticsService.class);
    private final TopicsRunPlanner planner = new TopicsRunPlanner(config, template, workspaceService, store,
            reconciler, candidates, publisher, new TopicsBackfillGate(config), nightPass, mock(LockService.class),
            new TopicsAnalytics(analyticsService));

    private final String workspaceId = RandomStringUtils.secure().nextAlphanumeric(32);
    private final UUID projectId = TopicsTestData.newId();
    private final UUID runId = TopicsTestData.newId();
    private final LocalDate night = LocalDate.now(ZoneOffset.UTC).plusDays(1);
    private final long vectors = config.getRun().getMinVectors() + RandomUtils.secure().randomLong(0, 100);

    @BeforeEach
    void setUp() {
        when(workspaceService.reaches(workspaceId, TopicsStage.BUILD)).thenReturn(true);
        when(candidates.findListless(workspaceId, projectId, night)).thenReturn(Mono.just(ListlessProject.builder()
                .workspaceId(workspaceId).projectId(projectId).build()));
        when(candidates.windowVectors(workspaceId, projectId, night)).thenReturn(Mono.just(vectors));
        when(store.queue(workspaceId, projectId, TopicProject.RunMode.DISCOVERY)).thenReturn(Mono.just(runId));
        when(publisher.publish(TopicsRunMessage.builder().runId(runId).workspaceId(workspaceId).projectId(projectId)
                .mode(TopicProject.RunMode.DISCOVERY).night(night).windowTraces(vectors).build()))
                .thenReturn(Mono.error(new IllegalStateException(RandomStringUtils.secure().nextAlphanumeric(16))));
    }

    @Test
    @DisplayName("one deadline covers the night pass and the discovery phase: a night pass that takes the whole plan "
            + "budget leaves the discovery phase none, so the plan queues no discovery run")
    void oneDeadlinePerPlan() {
        config.getRuns().setPlanBudget(Duration.seconds(1));
        var start = night.minusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant();
        when(workspaceService.enabledWorkspaceIds(TopicsStage.BUILD)).thenReturn(List.of(workspaceId));
        when(store.findInFlight()).thenReturn(Mono.just(List.of()));
        when(reconciler.reconcile(List.of(), List.of(workspaceId), night, start)).thenReturn(Mono.just(List.of()));
        when(template.inTransaction(any(TxConfig.class), any())).thenAnswer(invocation -> List.of());
        // As a night pass whose count is cut by the plan's deadline: it ends at the deadline, having queued nothing.
        when(nightPass.plan(eq(start), any(), anyInt(), any())).thenAnswer(invocation -> invocation
                .<PlanDeadline>getArgument(1).timer().thenReturn(0));
        // A candidate whose count is already done: only the deadline can keep the discovery phase from queueing it.
        when(candidates.find(eq(List.of(workspaceId)), eq(night), eq(start), any())).thenAnswer(invocation -> Mono
                .just(TopicsDiscoveryCandidates.Due.builder()
                        .turns(List.of(TopicsDiscoveryCandidates.Turn.builder().workspaceId(workspaceId).round(0)
                                .build()))
                        .at(0)
                        .counts(Map.of(workspaceId, Mono.just(List.of(TopicsDiscoveryCandidates.Candidate.builder()
                                .workspaceId(workspaceId).projectId(projectId).vectors(vectors).build()))))
                        .deadline(invocation.getArgument(3))
                        .build()));

        assertThat(planner.plan(start).block()).isZero();

        verify(candidates).find(eq(List.of(workspaceId)), eq(night), eq(start), any());
        verify(store, never()).queue(any(), any(), any());
    }

    @Test
    @DisplayName("a run by hand whose publish fails before any pod saw it is dropped, and the caller gets an error")
    void runByHandUnpublishedIsDropped() {
        when(store.dropUnclaimed(workspaceId, projectId, runId)).thenReturn(Mono.just(true));

        assertThatThrownBy(() -> planner.runByHand(workspaceId, projectId, night, true).block())
                .isInstanceOf(ServiceUnavailableException.class);

        verify(store, never()).isClaimed(workspaceId, projectId, runId);
        verify(analyticsService, never()).trackEvent(any(), any());
    }

    @Test
    @DisplayName("a run by hand whose publish fails after a pod claimed it, requeued since or not, is reported as "
            + "started: the stream took it")
    void runByHandClaimedDuringAFailedPublish() {
        when(store.dropUnclaimed(workspaceId, projectId, runId)).thenReturn(Mono.just(false));
        when(store.isClaimed(workspaceId, projectId, runId)).thenReturn(Mono.just(true));

        assertThat(planner.runByHand(workspaceId, projectId, night, true).block()).isEqualTo(runId);

        verify(analyticsService).trackEvent(TopicsAnalytics.BUILD_QUEUED, Map.of(
                "workspace_id", workspaceId,
                "project_id", projectId.toString(),
                "run_id", runId.toString(),
                "window_traces", String.valueOf(vectors),
                "by_hand", "true"));
    }

    @Test
    @DisplayName("a run by hand cancelled while queued, during its failed publish, gives the caller an error")
    void runByHandCancelledDuringAFailedPublish() {
        when(store.dropUnclaimed(workspaceId, projectId, runId)).thenReturn(Mono.just(false));
        when(store.isClaimed(workspaceId, projectId, runId)).thenReturn(Mono.just(false));

        assertThatThrownBy(() -> planner.runByHand(workspaceId, projectId, night, true).block())
                .isInstanceOf(ServiceUnavailableException.class);
    }

    @Test
    @DisplayName("a run by hand whose row cannot be dropped after a failed publish gives the caller an error")
    void runByHandStoreErrorAfterAFailedPublish() {
        when(store.dropUnclaimed(workspaceId, projectId, runId))
                .thenReturn(Mono.error(new IllegalStateException(RandomStringUtils.secure().nextAlphanumeric(16))));

        assertThatThrownBy(() -> planner.runByHand(workspaceId, projectId, night, true).block())
                .isInstanceOf(ServiceUnavailableException.class);
    }
}
