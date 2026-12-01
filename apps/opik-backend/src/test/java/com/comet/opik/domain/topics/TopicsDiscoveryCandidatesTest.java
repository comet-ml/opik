package com.comet.opik.domain.topics;

import org.apache.commons.lang3.RandomStringUtils;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.stream.Stream;

import static com.comet.opik.domain.topics.TopicsTestData.newId;
import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("topics discovery candidates")
class TopicsDiscoveryCandidatesTest {

    private static final Instant NOW = TopicsTestClock.randomInstant();
    private static final List<Duration> RETRY_DELAYS = List.of(Duration.ofHours(1), Duration.ofHours(6),
            Duration.ofDays(1));

    static Stream<Arguments> roundRobin() {
        return Stream.of(
                // The candidates: one project of each workspace in turn.
                Arguments.of(List.of(List.of("a1", "a2", "a3"), List.of("b1"), List.of("c1", "c2")),
                        List.of("a1", "b1", "c1", "a2", "c2", "a3")),
                // The planner: one labelling pass, then one discovery run, and the longer list goes on alone.
                Arguments.of(List.of(List.of("l1"), List.of("d1", "d2", "d3")), List.of("l1", "d1", "d2", "d3")),
                Arguments.of(List.of(List.of("l1", "l2"), List.of()), List.of("l1", "l2")),
                Arguments.of(List.of(), List.of()));
    }

    @ParameterizedTest
    @MethodSource
    @DisplayName("round robin takes one item of each list in turn, in the lists' order")
    void roundRobin(List<List<String>> lists, List<String> expected) {
        assertThat(TopicsDiscoveryCandidates.roundRobin(lists)).isEqualTo(expected);
    }

    static Stream<Arguments> retryDue() {
        return Stream.of(
                Arguments.of("never failed", project(), true),
                Arguments.of("one failure, under 1h ago", project().failedRuns(1).runFinishedAt(NOW.minusSeconds(3599)),
                        false),
                Arguments.of("one failure, 1h ago", project().failedRuns(1).runFinishedAt(hoursAgo(1)), true),
                Arguments.of("two failures, 5h ago", project().failedRuns(2).runFinishedAt(hoursAgo(5)), false),
                Arguments.of("two failures, 6h ago", project().failedRuns(2).runFinishedAt(hoursAgo(6)), true),
                Arguments.of("five failures, 23h ago", project().failedRuns(5).runFinishedAt(hoursAgo(23)), false),
                Arguments.of("five failures, 1d ago", project().failedRuns(5).runFinishedAt(hoursAgo(24)), true));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource
    @DisplayName("a failed discovery run waits each retry delay in turn, the last one for every later failure")
    void retryDue(String name, ListlessProject.ListlessProjectBuilder project, boolean due) {
        assertThat(TopicsDiscoveryCandidates.retryDue(RETRY_DELAYS, project.build(), NOW)).isEqualTo(due);
    }

    private static ListlessProject.ListlessProjectBuilder project() {
        return ListlessProject.builder().workspaceId(RandomStringUtils.secure().nextAlphanumeric(10))
                .projectId(newId());
    }

    private static Instant hoursAgo(long hours) {
        return NOW.minus(Duration.ofHours(hours));
    }
}
