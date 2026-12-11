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

    /**
     * Takes the latest value again now, if it is still fresh: for work this pod is still doing that didn't produce a
     * new value this time. A stale value stays stale, so a pod that becomes leader again doesn't revive an old one.
     */
    void keepFresh() {
        var now = clock.instant();
        latest.updateAndGet(taken -> taken == null || isStale(taken, now) ? taken : new Taken<>(taken.value(), now));
    }

    /** The latest value whatever its age, or null before the first. */
    T latest() {
        var taken = latest.get();
        return taken == null ? null : taken.value();
    }

    /** The latest value while fresh; empty before the first and once stale. */
    Optional<T> fresh() {
        var taken = latest.get();
        if (taken == null || isStale(taken, clock.instant())) {
            return Optional.empty();
        }
        return Optional.of(taken.value());
    }

    private boolean isStale(Taken<T> taken, Instant now) {
        return now.isAfter(taken.at().plus(interval.get().multipliedBy(2)));
    }
}
