package com.comet.opik.domain.topics;

import com.comet.opik.TestConfigUtils;
import com.comet.opik.infrastructure.TopicsConfig;
import com.comet.opik.infrastructure.TopicsStage;
import com.comet.opik.infrastructure.lock.LockService;
import jakarta.ws.rs.ServiceUnavailableException;
import org.apache.commons.lang3.RandomStringUtils;
import org.apache.commons.lang3.RandomUtils;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;
import ru.vyarus.guicey.jdbi3.tx.TransactionTemplate;

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The planner's run by hand when its publish fails, on mocked collaborators: what the caller gets depends only on
 * what the store answers after the failure. The store's compare-and-sets behind those answers are pinned against MySQL
 * in {@link TopicsDaoStorageTest#publishFailureMovesAreCompareAndSet}.
 */
@DisplayName("topics run planner")
class TopicsRunPlannerTest {

    private final TopicsConfig config = TestConfigUtils.loadConfigTest().getTopics();
    private final TopicWorkspaceService workspaceService = mock(TopicWorkspaceService.class);
    private final TopicRunStore store = mock(TopicRunStore.class);
    private final TopicsDiscoveryCandidates candidates = mock(TopicsDiscoveryCandidates.class);
    private final TopicsRunPublisher publisher = mock(TopicsRunPublisher.class);
    private final TopicsRunPlanner planner = new TopicsRunPlanner(config, mock(TransactionTemplate.class),
            workspaceService, store, mock(TopicsRunReconciler.class), candidates, publisher,
            new TopicsBackfillGate(config), mock(TopicsNightPass.class), mock(LockService.class));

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
    @DisplayName("a run by hand whose publish fails before any pod saw it is dropped, and the caller gets an error")
    void runByHandUnpublishedIsDropped() {
        when(store.dropUnclaimed(workspaceId, projectId, runId)).thenReturn(Mono.just(true));

        assertThatThrownBy(() -> planner.runByHand(workspaceId, projectId, night, true).block())
                .isInstanceOf(ServiceUnavailableException.class);

        verify(store, never()).isClaimed(workspaceId, projectId, runId);
    }

    @Test
    @DisplayName("a run by hand whose publish fails after a pod claimed it, requeued since or not, is reported as "
            + "started: the stream took it")
    void runByHandClaimedDuringAFailedPublish() {
        when(store.dropUnclaimed(workspaceId, projectId, runId)).thenReturn(Mono.just(false));
        when(store.isClaimed(workspaceId, projectId, runId)).thenReturn(Mono.just(true));

        assertThat(planner.runByHand(workspaceId, projectId, night, true).block()).isEqualTo(runId);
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
