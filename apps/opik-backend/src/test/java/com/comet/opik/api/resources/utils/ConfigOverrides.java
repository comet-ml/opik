package com.comet.opik.api.resources.utils;

import lombok.NonNull;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Shared state a test changes, put back after it: a config value of the running app, or a hook such as a log appender.
 * The test class calls {@link #restoreAll} in an {@code @AfterEach}, so a failed test leaves nothing behind for the
 * next one.
 */
public final class ConfigOverrides {

    private final Deque<Runnable> restores = new ArrayDeque<>();

    /** Sets {@code value} with {@code setter}, first recording what {@code getter} reads, which restoreAll sets back. */
    public <T> void set(@NonNull Supplier<T> getter, @NonNull Consumer<T> setter, T value) {
        var original = getter.get();
        restores.push(() -> setter.accept(original));
        setter.accept(value);
    }

    /** Runs {@code restore} in restoreAll, after the changes made after it are put back. */
    public void onRestore(@NonNull Runnable restore) {
        restores.push(restore);
    }

    /**
     * Puts back every change, the last one first, so a value set twice ends at its original. Runs them all even when
     * one throws, then throws the first error.
     */
    public void restoreAll() {
        RuntimeException failure = null;
        while (!restores.isEmpty()) {
            try {
                restores.pop().run();
            } catch (RuntimeException exception) {
                if (failure == null) {
                    failure = exception;
                } else {
                    failure.addSuppressed(exception);
                }
            }
        }
        if (failure != null) {
            throw failure;
        }
    }
}
