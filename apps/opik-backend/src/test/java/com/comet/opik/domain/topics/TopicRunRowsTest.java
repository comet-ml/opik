package com.comet.opik.domain.topics;

import com.comet.opik.utils.JsonUtils;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.apache.commons.lang3.RandomStringUtils;
import org.apache.commons.lang3.RandomUtils;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static com.comet.opik.domain.topics.TopicsTestData.newId;
import static com.comet.opik.domain.topics.TopicsTestData.unit;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("topic run rows")
class TopicRunRowsTest {

    private final TopicRun run = TopicRun.of(newId(), RandomStringUtils.secure().nextAlphanumeric(10),
            RandomStringUtils.secure().nextAlphanumeric(10), newId(),
            LocalDate.now(ZoneOffset.UTC).minusDays(RandomUtils.secure().randomInt(1, 365)), 30);
    private final List<WindowTrace> traces = IntStream.range(0, 4)
            .mapToObj(i -> new WindowTrace(newId(), run.from().plusSeconds(i)))
            .toList();
    private final List<NewTopic> newTopics = Stream.of(0, 1)
            .map(axis -> NewTopic.builder()
                    .name(RandomStringUtils.secure().nextAlphanumeric(10))
                    .definition(RandomStringUtils.secure().nextAlphanumeric(20))
                    .prototypes(List.of(unit(axis)))
                    .build())
            .toList();
    private final List<UUID> topicIds = List.of(newId(), newId());
    private final int stat = RandomUtils.secure().randomInt();

    @Test
    @DisplayName("each topic gets an id, its size and its vectors; each trace a row with its topic or Other; the stats "
            + "count the topics, the Other share and the prototypes")
    void rows() {
        var rows = TopicRunRows.of(run, traces, built(new int[]{0, 1, 0, TopicAlgorithm.OTHER}, List.of(unit(2))),
                ids());

        var expected = TopicRunRows.builder()
                .topics(List.of(topic(0, 2), topic(1, 1)))
                .otherVectors(new PrototypeVectors(List.of(unit(2))))
                .traceTopics(List.of(row(0, topicIds.get(0)), row(1, topicIds.get(1)), row(2, topicIds.get(0)),
                        row(3, TraceTopic.OTHER)))
                .otherShare(0.25)
                .stats(stats(2, 0.25, 3))
                .build();
        assertRows(rows, expected);
    }

    @Test
    @DisplayName("no known-Other prototype saves no Other vectors, and a discarded run keeps no trace rows")
    void noOtherVectorsAndDiscarded() {
        var rows = TopicRunRows.of(run, traces, built(new int[]{0, 0, 1, 1}, List.of()), ids());

        var expected = TopicRunRows.builder()
                .topics(List.of(topic(0, 2), topic(1, 2)))
                .otherVectors(null)
                .traceTopics(List.of(row(0, topicIds.get(0)), row(1, topicIds.get(0)), row(2, topicIds.get(1)),
                        row(3, topicIds.get(1))))
                .otherShare(0)
                .stats(stats(2, 0, 2))
                .build();
        assertRows(rows, expected);
        assertRows(rows.discarded(), expected.toBuilder().traceTopics(List.of()).build());
    }

    @Test
    @DisplayName("a list that labels another number of traces than the window has cannot be mapped")
    void labelsMustMatchTheWindow() {
        assertThatThrownBy(() -> TopicRunRows.of(run, traces, built(new int[]{0, 1}, List.of()), ids()))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private static void assertRows(TopicRunRows actual, TopicRunRows expected) {
        assertThat(actual).usingRecursiveComparison()
                .withEqualsForType(Objects::equals, ObjectNode.class)
                .isEqualTo(expected);
    }

    private DiscoveredTopics built(int[] labels, List<float[]> otherPrototypes) {
        var stats = JsonUtils.createObjectNode();
        stats.put("algorithm_stat", stat);
        return DiscoveredTopics.builder()
                .topics(newTopics)
                .labels(labels)
                .otherPrototypes(new ArrayList<>(otherPrototypes))
                .stats(stats)
                .build();
    }

    /** Hands out {@link #topicIds} in order, as the run's id generator would. */
    private Supplier<UUID> ids() {
        Iterator<UUID> next = topicIds.iterator();
        return next::next;
    }

    private Topic topic(int index, int size) {
        var topic = newTopics.get(index);
        return Topic.builder()
                .id(topicIds.get(index))
                .workspaceId(run.workspaceId())
                .projectId(run.projectId())
                .name(topic.name())
                .definition(topic.definition())
                .born(run.born())
                .size(size)
                .vectors(new PrototypeVectors(topic.prototypes()))
                .build();
    }

    private TraceTopic row(int trace, UUID topicId) {
        return TraceTopic.builder()
                .workspaceId(run.workspaceId())
                .projectId(run.projectId())
                .traceId(traces.get(trace).traceId())
                .traceCreatedAt(traces.get(trace).traceCreatedAt())
                .topicId(topicId)
                .source(TraceTopic.Source.RUN)
                .runId(run.runId())
                .build();
    }

    private ObjectNode stats(int topics, double otherShare, int prototypes) {
        var stats = JsonUtils.createObjectNode();
        stats.put("algorithm_stat", stat);
        stats.put("topics", topics);
        stats.put("other_share", otherShare);
        stats.put("prototypes", prototypes);
        return stats;
    }
}
