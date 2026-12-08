package com.comet.opik.domain.topics;

import com.comet.opik.TestConfigUtils;
import com.comet.opik.domain.topics.TopicsBackfillGate.State;
import com.comet.opik.infrastructure.TopicsConfig;
import io.dropwizard.util.Duration;
import org.apache.commons.lang3.RandomStringUtils;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.stream.Stream;

import static com.comet.opik.domain.topics.TopicsTestData.newId;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * The discovery run's gate. The test sets the three values the gate reads: a workspace is fresh for 2 days (twice a
 * longWindowInterval of 1 day), the longest backfill wait is 72 hours, and a timed-out backfill opens with 99% of its
 * traces done.
 */
@DisplayName("topics discovery gate")
class TopicsBackfillGateTest {

    private static final Instant NOW = TopicsTestClock.randomInstant();
    private static final TopicsBackfillGate GATE = new TopicsBackfillGate(config());

    private static TopicsConfig config() {
        var config = TestConfigUtils.loadConfigTest().getTopics();
        config.getVectors().setLongWindowInterval(Duration.days(1));
        config.getDiscovery().setBackfillMaxWait(Duration.hours(72));
        config.getDiscovery().setTimedOutShare(0.99);
        return config;
    }

    private static ListlessProject.ListlessProjectBuilder project() {
        return ListlessProject.builder().workspaceId(RandomStringUtils.secure().nextAlphanumeric(10))
                .projectId(newId());
    }

    private static Instant ago(long hours) {
        return NOW.minus(hours, ChronoUnit.HOURS);
    }

    static Stream<Arguments> gates() {
        return Stream.of(
                Arguments.of("no backfill, fresh workspace", project().vectorsCheckedAt(ago(47)), State.OPEN),
                Arguments.of("no backfill, stale workspace", project().vectorsCheckedAt(ago(49)),
                        State.TIMED_OUT_WAITING),
                Arguments.of("no backfill, never checked", project(), State.WAITING),
                Arguments.of("drained, fresh workspace", project().vectorsCheckedAt(ago(1)).backfillStartedAt(ago(5))
                        .backfillDrainedAt(ago(2)), State.OPEN),
                Arguments.of("drained, stale workspace", project().vectorsCheckedAt(ago(49))
                        .backfillStartedAt(ago(60)).backfillDrainedAt(ago(50)), State.TIMED_OUT_WAITING),
                Arguments.of("past the longest wait with enough vectors, stale workspace", project()
                        .vectorsCheckedAt(ago(49)).backfillStartedAt(ago(73)).backfillTracesTotal(1000)
                        .backfillTracesDone(995), State.TIMED_OUT_WAITING),
                Arguments.of("not drained within the longest wait", project().vectorsCheckedAt(ago(1))
                        .backfillStartedAt(ago(72)).backfillTracesTotal(100).backfillTracesDone(100), State.WAITING),
                Arguments.of("past the longest wait, enough vectors", project().vectorsCheckedAt(ago(1))
                        .backfillStartedAt(ago(73)).backfillTracesTotal(1000).backfillTracesDone(995),
                        State.TIMED_OUT_OPEN),
                Arguments.of("past the longest wait, too few vectors", project().vectorsCheckedAt(ago(1))
                        .backfillStartedAt(ago(73)).backfillTracesTotal(1000).backfillTracesDone(985),
                        State.TIMED_OUT_WAITING),
                Arguments.of("past the longest wait, nothing counted", project().vectorsCheckedAt(ago(1))
                        .backfillStartedAt(ago(73)), State.TIMED_OUT_WAITING));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("gates")
    @DisplayName("a project's gate state from its backfill and its workspace's last check")
    void gate(String name, ListlessProject.ListlessProjectBuilder project, State expected) {
        assertThat(GATE.discoveryGate(project.build(), NOW)).isEqualTo(expected);
    }

    @Test
    @DisplayName("the wait counts from the backfill start, or from the workspace's last check without a backfill")
    void waited() {
        assertThat(TopicsBackfillGate.waited(project().vectorsCheckedAt(ago(1)).backfillStartedAt(ago(73)).build(),
                NOW)).isEqualTo(Duration.hours(73).toJavaDuration());
        assertThat(TopicsBackfillGate.waited(project().vectorsCheckedAt(ago(49)).build(), NOW))
                .isEqualTo(Duration.hours(49).toJavaDuration());
        assertThat(TopicsBackfillGate.waited(project().build(), NOW)).isZero();
    }
}
