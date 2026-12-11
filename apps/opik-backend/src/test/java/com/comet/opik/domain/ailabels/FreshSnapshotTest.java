package com.comet.opik.domain.ailabels;

import com.comet.opik.domain.topics.TopicsTestClock;
import org.apache.commons.lang3.RandomStringUtils;
import org.apache.commons.lang3.RandomUtils;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

class FreshSnapshotTest {

    private final Instant start = Instant.ofEpochSecond(RandomUtils.secure().randomLong(0, 4_000_000_000L));
    private final Duration interval = Duration.ofSeconds(RandomUtils.secure().randomLong(1, 3_600));
    private final TopicsTestClock clock = new TopicsTestClock(start);
    private final FreshSnapshot<String> snapshot = new FreshSnapshot<>(clock, () -> interval);

    @Test
    void freshReportsNothingBeforeTheFirstValue() {
        assertThat(snapshot.fresh()).isEmpty();
        assertThat(snapshot.latest()).isNull();
    }

    @Test
    void freshReportsTheValueForTwoIntervalsThenNothing() {
        var value = RandomStringUtils.secure().nextAlphanumeric(32);
        snapshot.set(value);

        clock.set(start.plus(interval.multipliedBy(2)));
        var actualAtTheEdge = snapshot.fresh();
        clock.set(start.plus(interval.multipliedBy(2)).plusMillis(1));
        var actualPastIt = snapshot.fresh();

        assertThat(actualAtTheEdge).isEqualTo(Optional.of(value));
        assertThat(actualPastIt).isEmpty();
        assertThat(snapshot.latest()).isEqualTo(value);
    }

    @Test
    void setMakesAStaleSnapshotFreshAgain() {
        snapshot.set(RandomStringUtils.secure().nextAlphanumeric(32));
        var later = start.plus(interval.multipliedBy(3));
        clock.set(later);
        var value = RandomStringUtils.secure().nextAlphanumeric(32);

        snapshot.set(value);
        clock.set(later.plus(interval));

        assertThat(snapshot.fresh()).isEqualTo(Optional.of(value));
    }

    @Test
    void updateStartsFromTheInitialValueAndIsTakenNow() {
        var initial = RandomStringUtils.secure().nextAlphanumeric(32);
        var suffix = RandomStringUtils.secure().nextAlphanumeric(32);
        snapshot.update(initial, value -> value + suffix);
        var later = start.plus(interval.multipliedBy(2)).plusMillis(1);
        clock.set(later);

        snapshot.update(initial, value -> value + suffix);

        assertThat(snapshot.fresh()).isEqualTo(Optional.of(initial + suffix + suffix));
        clock.set(later.plus(interval.multipliedBy(2)).plusMillis(1));
        assertThat(snapshot.fresh()).isEmpty();
    }

    @Test
    void keepFreshExtendsAFreshValue() {
        var value = RandomStringUtils.secure().nextAlphanumeric(32);
        snapshot.set(value);
        var kept = start.plus(interval.multipliedBy(2));
        clock.set(kept);

        snapshot.keepFresh();
        clock.set(kept.plus(interval.multipliedBy(2)));

        assertThat(snapshot.fresh()).isEqualTo(Optional.of(value));
    }

    @Test
    void keepFreshDoesNotReviveAStaleValue() {
        snapshot.set(RandomStringUtils.secure().nextAlphanumeric(32));
        clock.set(start.plus(interval.multipliedBy(2)).plusMillis(1));

        snapshot.keepFresh();

        assertThat(snapshot.fresh()).isEmpty();
    }

    @Test
    void keepFreshBeforeTheFirstValueReportsNothing() {
        snapshot.keepFresh();

        assertThat(snapshot.fresh()).isEmpty();
    }
}
