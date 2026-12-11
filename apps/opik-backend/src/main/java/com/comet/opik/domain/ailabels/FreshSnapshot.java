package com.comet.opik.domain.ailabels;

import lombok.NonNull;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;

/**
 * The latest value behind a per-pod gauge, exported only while fresh: taken within two refresh intervals, so one late
 * or missed refresh is tolerated and a second means this pod stopped doing the work. ai-labels runs on whichever pod
 * holds the leader lock and the leader moves, so without this a former leader keeps exporting its last value beside
 * the new leader's, and sums and maxima across pods read it as current.
 */
final class FreshSnapshot<T> {

    private record Taken<T>(T value, Instant at) {
    }

    private final Clock clock;
    private final Supplier<Duration> interval;
    private final AtomicReference<Taken<T>> latest = new AtomicReference<>();

    /** {@code interval} is read on every check, so it follows the config it comes from. */
    FreshSnapshot(@NonNull Clock clock, @NonNull Supplier<Duration> interval) {
        this.clock = clock;
        this.interval = interval;
    }

    void set(@NonNull T value) {
        latest.set(new Taken<>(value, clock.instant()));
    }

    /** Replaces the latest value with {@code update} of it, or of {@code initial} before the first, taken now. */
    void update(@NonNull T initial, @NonNull UnaryOperator<T> update) {
        // The time is read in the update, so a concurrent update that lands later can't install an older one.
        latest.updateAndGet(
                taken -> new Taken<>(update.apply(taken == null ? initial : taken.value()), clock.instant()));
    }

    /** The latest value whatever its age, or null before the first. */
    T latest() {
        var taken = latest.get();
        return taken == null ? null : taken.value();
    }

    /** The latest value while fresh; empty before the first and once stale. */
    Optional<T> fresh() {
        var taken = latest.get();
        if (taken == null || clock.instant().isAfter(taken.at().plus(interval.get().multipliedBy(2)))) {
            return Optional.empty();
        }
        return Optional.of(taken.value());
    }
}
