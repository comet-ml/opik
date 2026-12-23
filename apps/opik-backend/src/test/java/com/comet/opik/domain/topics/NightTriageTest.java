package com.comet.opik.domain.topics;

import org.apache.commons.lang3.RandomStringUtils;
import org.apache.commons.lang3.RandomUtils;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static com.comet.opik.domain.topics.TopicsTestData.newId;
import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("night triage")
class NightTriageTest {

    private final String workspaceId = RandomStringUtils.secure().nextAlphanumeric(10);
    private final LocalDate date = LocalDate.now(ZoneOffset.UTC).minusDays(RandomUtils.secure().randomInt(1, 365));
    private final TopicsNight night = TopicsNight.builder().date(date)
            .start(date.atStartOfDay(ZoneOffset.UTC).toInstant().plus(Duration.ofHours(2))).build();
    private final Instant dayBefore = night.windowTo().minus(Duration.ofDays(1));
    private final int pauseFailures = RandomUtils.secure().randomInt(2, 6);
    private final int pauseNights = RandomUtils.secure().randomInt(2, 10);

    @Test
    @DisplayName("a deleted project, a list that covers the night and a project paused by its failures are skipped "
            + "with their reason; a paused project whose last failure is older than pauseNights, or with fewer "
            + "failures, is counted")
    void skips() {
        var gone = row(newId()).build();
        var saved = row(newId()).windowUntil(night.windowTo()).build();
        var paused = row(newId()).failedRuns(pauseFailures).lastFailedAt(dayBefore).build();
        var pausedLongAgo = row(newId()).failedRuns(pauseFailures)
                .lastFailedAt(night.windowTo().minus(Duration.ofDays(pauseNights + 1))).build();
        var fewFailures = row(newId()).failedRuns(pauseFailures - 1).lastFailedAt(dayBefore).build();
        var listed = row(newId()).build();
        var rows = List.of(gone, saved, paused, pausedLongAgo, fewFailures, listed);

        var due = NightTriage.triage(rows, keys(saved, paused, pausedLongAgo, fewFailures, listed), night,
                pauseFailures, pauseNights);

        // Same window: the queue order falls back to the project id.
        var candidates = Stream.of(pausedLongAgo, fewFailures, listed)
                .sorted(Comparator.comparing(TopicProject::projectId))
                .map(this::candidate)
                .toList();
        assertThat(due).isEqualTo(new NightTriage.NightDue(candidates, Map.of(
                NightSkipReason.DELETED, List.of(key(gone)),
                NightSkipReason.ALREADY_SAVED, List.of(key(saved)),
                NightSkipReason.PAUSED, List.of(key(paused)))));
    }

    @Test
    @DisplayName("the candidates go stalest first: no window first, then the oldest window, then by project id")
    void queueOrder() {
        var olderIds = Stream.of(newId(), newId()).sorted().toList();
        var newer = row(newId()).windowUntil(dayBefore).build();
        var olderHigh = row(olderIds.get(1)).windowUntil(dayBefore.minus(Duration.ofDays(2))).build();
        var olderLow = row(olderIds.get(0)).windowUntil(dayBefore.minus(Duration.ofDays(2))).build();
        var never = row(newId()).windowUntil(null).build();
        var rows = List.of(newer, olderHigh, olderLow, never);

        var due = NightTriage.triage(rows, keys(newer, olderHigh, olderLow, never), night, pauseFailures,
                pauseNights);

        assertThat(due).isEqualTo(new NightTriage.NightDue(
                Stream.of(never, olderLow, olderHigh, newer).map(this::candidate).toList(), Map.of()));
    }

    private TopicProject.TopicProjectBuilder row(UUID projectId) {
        return TopicProject.builder().workspaceId(workspaceId).projectId(projectId).listRunId(newId())
                .windowUntil(dayBefore);
    }

    private NightTriage.NightCandidate candidate(TopicProject row) {
        return NightTriage.NightCandidate.builder()
                .workspaceId(row.workspaceId())
                .projectId(row.projectId())
                .windowUntil(row.windowUntil())
                .build();
    }

    private static TopicProjectKey key(TopicProject row) {
        return new TopicProjectKey(row.workspaceId(), row.projectId());
    }

    private static Set<TopicProjectKey> keys(TopicProject... rows) {
        return Stream.of(rows).map(NightTriageTest::key).collect(Collectors.toSet());
    }
}
