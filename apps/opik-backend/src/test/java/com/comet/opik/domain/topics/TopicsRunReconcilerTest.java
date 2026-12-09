package com.comet.opik.domain.topics;

import com.comet.opik.TestConfigUtils;
import com.comet.opik.infrastructure.TopicsConfig;
import org.apache.commons.lang3.RandomStringUtils;
import org.apache.commons.lang3.RandomUtils;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Locale;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** The reconciler's handling of a stale queued nightly update, on mocked collaborators and a fixed clock. */
@DisplayName("topics run reconciler")
class TopicsRunReconcilerTest {

    private final TopicsConfig config = TestConfigUtils.loadConfigTest().getTopics();
    private final TopicRunStore store = mock(TopicRunStore.class);
    private final TopicsRunPublisher publisher = mock(TopicsRunPublisher.class);
    private final TopicsRunReconciler reconciler = new TopicsRunReconciler(config, store, publisher,
            mock(TopicsDiscoveryCandidates.class));

    @Test
    @DisplayName("a stale queued nightly update on a day the schedule did not fire is dropped as deadline, not "
            + "published again")
    void reconcileDropsStaleNightlyUpdateWithNoCurrentNight() {
        var now = Instant.now().truncatedTo(ChronoUnit.HOURS);
        var today = LocalDate.ofInstant(now, ZoneOffset.UTC);
        // Only the weekday after tomorrow: neither today nor yesterday is a night.
        config.getNightly().setSchedule("0 0 2 ? * " + today.plusDays(2).getDayOfWeek().name()
                .substring(0, 3).toUpperCase(Locale.ROOT));
        var workspaceId = RandomStringUtils.secure().nextAlphanumeric(32);
        var run = InFlightRun.builder().workspaceId(workspaceId).projectId(TopicsTestData.newId())
                .runId(TopicsTestData.newId()).runMode(TopicProject.RunMode.UPDATE)
                .runStatus(TopicProject.RunStatus.QUEUED)
                .runQueuedAt(now.minus(config.getRuns().getRepublishAfter().toJavaDuration())
                        .minusSeconds(RandomUtils.secure().randomLong(1, 3_600)))
                .build();
        when(store.dropQueued(workspaceId, run.projectId(), run.runId(), TopicProject.CancelReason.DEADLINE))
                .thenReturn(Mono.just(true));

        var inFlight = reconciler.reconcile(List.of(run), List.of(workspaceId), today.plusDays(1), now).block();

        assertThat(inFlight).isEmpty();
        verify(publisher, never()).publish(any());
    }
}
