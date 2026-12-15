package com.comet.opik.domain.topics;

import com.comet.opik.api.ProjectTopics;
import com.comet.opik.api.ProjectTopics.DayCount;
import com.comet.opik.api.ProjectTopics.OtherStats;
import com.comet.opik.api.ProjectTopics.TopicStats;
import com.comet.opik.domain.topics.TraceTopicsDAO.TopicDayCount;
import org.apache.commons.lang3.RandomStringUtils;
import org.apache.commons.lang3.RandomUtils;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;

import static com.comet.opik.domain.topics.TopicsTestData.newId;
import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("topics read API fold")
class TopicsCountsTest {

    private static final int WINDOW_DAYS = 30;
    /** Not read by the fold; a topic only needs some. */
    private static final PrototypeVectors VECTORS = new PrototypeVectors(
            List.of(new float[TopicEmbedding.DIMENSIONS]));

    private final LocalDate today = LocalDate.now(ZoneOffset.UTC).minusDays(RandomUtils.secure().randomInt(0, 365));
    private final LocalDate discovery = today.minusDays(20);
    private final String workspaceId = RandomStringUtils.secure().nextAlphanumeric(10);
    private final UUID projectId = newId();
    private final Instant lastRun = today.atTime(RandomUtils.secure().randomInt(0, 24), 40).toInstant(ZoneOffset.UTC);
    private final TopicProject state = TopicProject.builder()
            .projectId(projectId)
            .workspaceId(workspaceId)
            .savedRuns(3)
            .firstBuiltAt(discovery.atTime(2, 0).toInstant(ZoneOffset.UTC))
            .lastSuccessAt(lastRun)
            .windowUntil(today.atStartOfDay().toInstant(ZoneOffset.UTC))
            .labelsComplete(true)
            .build();

    @Test
    @DisplayName("ready body: the window, the last run and the total; a series of 30 days, oldest first, today last, "
            + "missing days as 0")
    void series() {
        var topic = topic(discovery);
        var body = fold(List.of(topic), List.of(
                row(topic, today.minusDays(29), 2),
                row(topic, today.minusDays(10), 5),
                row(topic, today, 1)));

        assertThat(body).isEqualTo(ready(8L, today.minusDays(29), WINDOW_DAYS, Map.of())
                .topics(List.of(stats(topic, 1, 8, 1.0, false,
                        days(WINDOW_DAYS, Map.of(today.minusDays(29), 2L, today.minusDays(10), 5L, today, 1L)))))
                .build());
    }

    @Test
    @DisplayName("a 14-day window: series of 14 days for the topics and Other, the window starts at today - 13")
    void shorterWindow() {
        var topic = topic(discovery);
        var body = TopicsCounts.ready(today, 14, List.of(topic), state, List.of(
                row(topic, today.minusDays(13), 4),
                TopicDayCount.builder().topicId(TraceTopic.OTHER).day(today).traces(1).build()));

        assertThat(body).isEqualTo(ready(5L, today.minusDays(13), 14, Map.of(today, 1L))
                .topics(List.of(stats(topic, 1, 4, 4.0 / 5, false, days(14, Map.of(today.minusDays(13), 4L)))))
                .build());
    }

    @Test
    @DisplayName("rank: by count, most first; ties by born, then id")
    void rank() {
        var big = topic(discovery);
        var biggest = topic(discovery);
        var tieOlder = topic(discovery);
        var tieYounger = topic(discovery.plusDays(2));
        // Same count and born: the id as text decides.
        var sameBorn = Stream.of(topic(discovery.plusDays(5)), topic(discovery.plusDays(5)))
                .sorted(Comparator.comparing(topic -> topic.id().toString()))
                .toList();
        var lowId = sameBorn.get(0);
        var highId = sameBorn.get(1);
        var body = fold(List.of(highId, tieYounger, biggest, lowId, tieOlder, big), List.of(
                row(big, today, 50),
                row(biggest, today, 90),
                row(tieOlder, today, 10),
                row(tieYounger, today, 10),
                row(lowId, today, 4),
                row(highId, today, 4)));

        long total = 168;
        assertThat(body).isEqualTo(ready(total, today, WINDOW_DAYS, Map.of())
                .topics(List.of(
                        todayStats(biggest, 1, 90, total),
                        todayStats(big, 2, 50, total),
                        todayStats(tieOlder, 3, 10, total),
                        todayStats(tieYounger, 4, 10, total),
                        todayStats(lowId, 5, 4, total),
                        todayStats(highId, 6, 4, total)))
                .build());
    }

    @Test
    @DisplayName("share: count over total traces, Other included; 0 with no rows")
    void share() {
        var first = topic(discovery);
        var second = topic(discovery);
        var body = fold(List.of(first, second), List.of(
                row(first, today, 3),
                row(second, today.minusDays(4), 2),
                TopicDayCount.builder().topicId(TraceTopic.OTHER).day(today).traces(2).build()));

        assertThat(body).isEqualTo(ready(7L, today.minusDays(4), WINDOW_DAYS, Map.of(today, 2L))
                .topics(List.of(
                        stats(first, 1, 3, 3.0 / 7, false, days(WINDOW_DAYS, Map.of(today, 3L))),
                        stats(second, 2, 2, 2.0 / 7, false, days(WINDOW_DAYS, Map.of(today.minusDays(4), 2L)))))
                .build());

        assertThat(fold(List.of(first), List.of())).isEqualTo(ready(0L, null, WINDOW_DAYS, Map.of())
                .topics(List.of(stats(first, 1, 0, 0.0, false, days(WINDOW_DAYS, Map.of()))))
                .build());
    }

    @Test
    @DisplayName("is_new: never a discovery run's topic; a later topic born today - 6 is New, born today - 7 is not")
    void isNew() {
        var discovered = topic(discovery);
        var sixDays = topic(today.minusDays(6));
        var sevenDays = topic(today.minusDays(7));
        var body = fold(List.of(discovered, sixDays, sevenDays), List.of());

        // No rows: ranked by born.
        assertThat(body).isEqualTo(ready(0L, null, WINDOW_DAYS, Map.of())
                .topics(List.of(
                        stats(discovered, 1, 0, 0.0, false, days(WINDOW_DAYS, Map.of())),
                        stats(sevenDays, 2, 0, 0.0, false, days(WINDOW_DAYS, Map.of())),
                        stats(sixDays, 3, 0, 0.0, true, days(WINDOW_DAYS, Map.of()))))
                .build());

        var freshBuild = state.toBuilder().firstBuiltAt(today.minusDays(2).atTime(2, 0).toInstant(ZoneOffset.UTC))
                .build();
        var builtTwoDaysAgo = topic(today.minusDays(2));
        assertThat(TopicsCounts.ready(today, WINDOW_DAYS, List.of(builtTwoDaysAgo), freshBuild, List.of()))
                .isEqualTo(ready(0L, null, WINDOW_DAYS, Map.of())
                        .topics(List.of(stats(builtTwoDaysAgo, 1, 0, 0.0, false, days(WINDOW_DAYS, Map.of()))))
                        .build());
    }

    @Test
    @DisplayName("Other: rows of ids that are not live count as Other, with Other's own rows")
    void notLiveIdsCountAsOther() {
        var live = topic(discovery);
        var retiredId = newId();
        var body = fold(List.of(live), List.of(
                row(live, today, 5),
                TopicDayCount.builder().topicId(retiredId).day(today.minusDays(1)).traces(3).build(),
                TopicDayCount.builder().topicId(retiredId).day(today).traces(1).build(),
                TopicDayCount.builder().topicId(TraceTopic.OTHER).day(today).traces(2).build()));

        assertThat(body).isEqualTo(ready(11L, today.minusDays(1), WINDOW_DAYS,
                Map.of(today.minusDays(1), 3L, today, 3L))
                .topics(List.of(stats(live, 1, 5, 5.0 / 11, false, days(WINDOW_DAYS, Map.of(today, 5L)))))
                .build());
    }

    @Test
    @DisplayName("a live topic with no rows is listed with 30 zero days")
    void topicWithoutRows() {
        var quiet = topic(discovery);
        var busy = topic(discovery);
        var body = fold(List.of(quiet, busy), List.of(row(busy, today, 1)));

        assertThat(body).isEqualTo(ready(1L, today, WINDOW_DAYS, Map.of())
                .topics(List.of(
                        stats(busy, 1, 1, 1.0, false, days(WINDOW_DAYS, Map.of(today, 1L))),
                        stats(quiet, 2, 0, 0.0, false, days(WINDOW_DAYS, Map.of()))))
                .build());
    }

    @Test
    @DisplayName("labelled_from: the first day with any row, Other included; days before it are 0")
    void labelledFrom() {
        var topic = topic(discovery);
        var body = fold(List.of(topic), List.of(
                TopicDayCount.builder().topicId(newId()).day(today.minusDays(4)).traces(1).build(),
                row(topic, today.minusDays(3), 6),
                row(topic, today, 2)));

        assertThat(body).isEqualTo(ready(9L, today.minusDays(4), WINDOW_DAYS, Map.of(today.minusDays(4), 1L))
                .topics(List.of(stats(topic, 1, 8, 8.0 / 9, false,
                        days(WINDOW_DAYS, Map.of(today.minusDays(3), 6L, today, 2L)))))
                .build());
    }

    @Test
    @DisplayName("attempt: running and failed runs show; a saved run or no run shows none")
    void attempt() {
        assertThat(TopicsCounts.attempt(run(TopicProject.RunStatus.RUNNING))).isEqualTo(
                ProjectTopics.Attempt.builder().status(ProjectTopics.Attempt.Status.RUNNING).build());
        assertThat(TopicsCounts.attempt(run(TopicProject.RunStatus.FAILED))).isEqualTo(
                ProjectTopics.Attempt.builder().status(ProjectTopics.Attempt.Status.FAILED).build());
        assertThat(TopicsCounts.attempt(run(TopicProject.RunStatus.SAVED))).isNull();
        assertThat(TopicsCounts.attempt(state)).isNull();
        assertThat(TopicsCounts.attempt(null)).isNull();
    }

    private ProjectTopics fold(List<Topic> live, List<TopicDayCount> rows) {
        return TopicsCounts.ready(today, WINDOW_DAYS, live, state, rows);
    }

    /** The ready body of a {@code windowDays} window, with no topics yet and Other's {@code other} counts. */
    private ProjectTopics.ProjectTopicsBuilder ready(long totalTraces, LocalDate labelledFrom, int windowDays,
            Map<LocalDate, Long> other) {
        return ProjectTopics.builder()
                .status(ProjectTopics.Status.READY)
                .today(today)
                .windowFrom(today.minusDays(windowDays - 1L))
                .lastRunAt(lastRun)
                .totalTraces(totalTraces)
                .labelledFrom(labelledFrom)
                .other(OtherStats.builder().series(days(windowDays, other)).build());
    }

    private TopicProject run(TopicProject.RunStatus status) {
        return state.toBuilder()
                .runId(newId())
                .runMode(TopicProject.RunMode.UPDATE)
                .runStatus(status)
                .runStartedAt(lastRun)
                .build();
    }

    private TopicStats todayStats(Topic topic, int rank, long count, long total) {
        return stats(topic, rank, count, (double) count / total, false, days(WINDOW_DAYS, Map.of(today, count)));
    }

    private static TopicStats stats(Topic topic, int rank, long count, double share, boolean isNew,
            List<DayCount> series) {
        return TopicStats.builder()
                .id(topic.id())
                .name(topic.name())
                .definition(topic.definition())
                .born(topic.born())
                .isNew(isNew)
                .count(count)
                .share(share)
                .rank(rank)
                .series(series)
                .build();
    }

    /** The window's {@code windowDays} days, oldest first, with {@code counts} and 0 for the other days. */
    private List<DayCount> days(int windowDays, Map<LocalDate, Long> counts) {
        return today.minusDays(windowDays - 1L).datesUntil(today.plusDays(1))
                .map(day -> DayCount.builder().day(day).count(counts.getOrDefault(day, 0L)).build())
                .toList();
    }

    private static TopicDayCount row(Topic topic, LocalDate day, long traces) {
        return TopicDayCount.builder().topicId(topic.id()).day(day).traces(traces).build();
    }

    private Topic topic(LocalDate born) {
        return Topic.builder()
                .id(newId())
                .workspaceId(workspaceId)
                .projectId(projectId)
                .name(RandomStringUtils.secure().nextAlphanumeric(10))
                .definition(RandomStringUtils.secure().nextAlphanumeric(20))
                .born(born)
                .vectors(VECTORS)
                .build();
    }
}
