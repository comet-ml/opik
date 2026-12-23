package com.comet.opik.domain.topics;

import org.apache.commons.lang3.RandomUtils;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.TemporalAdjusters;
import java.util.Optional;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("topics night")
class TopicsNightTest {

    /**
     * Each case at a random Monday and fire hour, so a Friday-only schedule fired on neither it nor the day before:
     * after the fire the night is the fire's date and starts at it; before it, yesterday's; an hourly schedule starts
     * the night at midnight; a schedule that fired on neither day gives none.
     */
    static Stream<Arguments> current() {
        var date = LocalDate.now(ZoneOffset.UTC).minusDays(RandomUtils.secure().randomInt(0, 3_650))
                .with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
        int hour = RandomUtils.secure().randomInt(1, 12);
        var schedule = "0 0 %d * * ?".formatted(hour);
        var fire = TopicsNight.windowTo(date).plus(Duration.ofHours(hour));
        var after = fire.plusSeconds(RandomUtils.secure().randomInt(0, 3_600));
        var before = fire.minusSeconds(RandomUtils.secure().randomInt(1, 3_600));
        return Stream.of(
                Arguments.of("after the fire", schedule, after,
                        Optional.of(TopicsNight.builder().date(date).start(fire).build())),
                Arguments.of("before the fire", schedule, before,
                        Optional.of(TopicsNight.builder().date(date.minusDays(1))
                                .start(fire.minus(Duration.ofDays(1))).build())),
                Arguments.of("hourly", "0 0 * * * ?", after,
                        Optional.of(TopicsNight.builder().date(date).start(TopicsNight.windowTo(date)).build())),
                Arguments.of("no fire", "0 0 %d ? * FRI".formatted(hour), after, Optional.empty()));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource
    @DisplayName("the night is the UTC date of the schedule's latest fire, today or yesterday, from its first fire "
            + "that day; none when it fired on neither day")
    void current(String name, String schedule, Instant now, Optional<TopicsNight> expected) {
        assertThat(TopicsNight.current(schedule, now)).isEqualTo(expected);
    }
}
