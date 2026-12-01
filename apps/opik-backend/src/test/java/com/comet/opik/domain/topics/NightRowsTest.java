package com.comet.opik.domain.topics;

import com.comet.opik.utils.JsonUtils;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.apache.commons.lang3.RandomStringUtils;
import org.apache.commons.lang3.RandomUtils;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.IntStream;

import static com.comet.opik.domain.topics.TopicsTestData.newId;
import static com.comet.opik.domain.topics.TopicsTestData.unit;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("night rows")
class NightRowsTest {

    private static final int OTHER = TopicAlgorithm.OTHER;

    private final LocalDate night = LocalDate.now(ZoneOffset.UTC).minusDays(RandomUtils.secure().randomInt(1, 365));
    private final TopicRun run = TopicRun.of(newId(), RandomStringUtils.secure().nextAlphanumeric(10),
            RandomStringUtils.secure().nextAlphanumeric(10), newId(), night, 30);
    private final List<WindowTrace> traces = IntStream.range(0, 4)
            .mapToObj(i -> new WindowTrace(newId(), run.from().plusSeconds(i)))
            .toList();
    private final NightTopic kept = topic(night.minusDays(9), 0).lowNights(RandomUtils.secure().randomInt(1, 3))
            .size(2).build();
    private final NightTopic retired = topic(night.minusDays(9), 1)
            .retiredReason(NightState.RetiredReason.LOW_SHARE).build();
    private final NightTopic born = topic(night, 2).size(1).build();
    private final UUID listRunId = newId();
    private final int stat = RandomUtils.secure().randomInt();

    @Test
    @DisplayName("a stored live topic is updated, a topic born tonight inserted and a stored retired one deleted; the "
            + "stats count the births, the retired by reason, the live topics, the Other share and the churn")
    void rows() {
        var list = new NightList(state(List.of(kept, retired, born)), listRunId, Set.of(kept.getId(), retired.getId()));
        int[] before = {0, 0, OTHER, 0};
        int[] labels = {0, 2, OTHER, 0};

        var rows = NightRows.of(run, traces, list, 2, update(before, labels));

        var churn = TopicChurn.of(before, labels);
        var expected = NightRows.builder()
                .list(list)
                .save(NightSave.builder()
                        .keep(true)
                        .inserted(List.of(stored(born)))
                        .updated(List.of(stored(kept)))
                        .retired(List.of(retired.getId()))
                        .otherVectors(new PrototypeVectors(List.of(unit(5))))
                        .build())
                .retired(List.of(retired))
                .born(1)
                .live(2)
                .otherShare(0.25)
                .churn(churn)
                .stats(stats(1, 2, 2, 0.25, 1, churn))
                .build();
        assertRows(rows, expected);
    }

    @Test
    @DisplayName("a night that leaves no live topic clears the list: no Other vectors")
    void noLiveTopicClearsTheList() {
        var lowShare = kept.toBuilder().retiredReason(NightState.RetiredReason.LOW_SHARE).build();
        var list = new NightList(state(List.of(lowShare, retired)), listRunId,
                Set.of(kept.getId(), retired.getId()));
        int[] before = {0, 0, 0, 0};
        int[] labels = {OTHER, OTHER, OTHER, OTHER};

        var rows = NightRows.of(run, traces, list, 2, update(before, labels));

        var churn = TopicChurn.of(before, labels);
        var expected = NightRows.builder()
                .list(list)
                .save(NightSave.builder()
                        .keep(false)
                        .inserted(List.of())
                        .updated(List.of())
                        .retired(List.of(kept.getId(), retired.getId()))
                        .otherVectors(null)
                        .build())
                .retired(List.of(lowShare, retired))
                .born(0)
                .live(0)
                .otherShare(1.0)
                .churn(churn)
                .stats(stats(0, 0, 2, 1.0, 2, churn))
                .build();
        assertRows(rows, expected);
    }

    @Test
    @DisplayName("labels for another number of traces than the window has cannot be mapped")
    void labelsMustMatchTheWindow() {
        var list = new NightList(state(List.of(kept, retired, born)), listRunId,
                Set.of(kept.getId(), retired.getId()));

        assertThatThrownBy(() -> NightRows.of(run, traces, list, 2, update(new int[]{0}, new int[]{0})))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private static void assertRows(NightRows actual, NightRows expected) {
        assertThat(actual).usingRecursiveComparison()
                .withEqualsForType(Objects::equals, ObjectNode.class)
                .isEqualTo(expected);
    }

    private static NightTopic.NightTopicBuilder topic(LocalDate born, int axis) {
        return NightTopic.builder()
                .id(newId())
                .name(RandomStringUtils.secure().nextAlphanumeric(10))
                .definition(RandomStringUtils.secure().nextAlphanumeric(20))
                .born(born)
                .prototypes(List.of(unit(axis)));
    }

    private NightState state(List<NightTopic> topics) {
        return NightState.builder().topics(topics).otherPrototypes(List.of(unit(5))).rebuilds(1).night(night)
                .ids(() -> {
                    throw new AssertionError("no id is made");
                }).build();
    }

    /** The topic row a live night topic saves. */
    private Topic stored(NightTopic topic) {
        return Topic.builder()
                .id(topic.getId())
                .workspaceId(run.workspaceId())
                .projectId(run.projectId())
                .name(topic.getName())
                .definition(topic.getDefinition())
                .born(topic.getBorn())
                .lowNights(topic.getLowNights())
                .size(topic.getSize())
                .vectors(new PrototypeVectors(topic.getPrototypes()))
                .build();
    }

    private TopicUpdate update(int[] before, int[] labels) {
        var stats = JsonUtils.createObjectNode();
        stats.put("algorithm_stat", stat);
        return new TopicUpdate(before, labels, stats);
    }

    private ObjectNode stats(int born, int topics, int topicsBefore, double otherShare, int lowShare,
            TopicChurn.Churn churn) {
        var stats = JsonUtils.createObjectNode();
        stats.put("algorithm_stat", stat);
        stats.put("saved_runs_before", 1);
        stats.put("topics_before", topicsBefore);
        stats.set("retired", JsonUtils.createObjectNode().put("low_share", lowShare));
        stats.put("born", born);
        stats.put("topics", topics);
        stats.put("other_share", otherShare);
        stats.put("other_prototypes", 1);
        stats.put("churn", churn.churn());
        stats.put("churn_any", churn.churnAny());
        return stats;
    }
}
