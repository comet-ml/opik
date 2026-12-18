package com.comet.opik.domain.template;

import com.google.common.base.Preconditions;
import lombok.NonNull;

import java.util.HashSet;
import java.util.Set;

/**
 * Counts everything one request renders, so a request can't add up many renders that each look small. A media value
 * is free the first time it is used, since it is stored data sent once, and counts in full on every repeat. Not
 * thread-safe: one request renders sequentially.
 */
public final class RenderBudget {

    private final int maxChars;
    private final Set<String> usedMediaValues = new HashSet<>();
    private long chars;
    private boolean exceeded;

    public RenderBudget(int maxChars) {
        Preconditions.checkArgument(maxChars > 0, "maxChars must be positive, got '%s'", maxChars);
        this.maxChars = maxChars;
    }

    public void charge(long count) {
        Preconditions.checkArgument(count >= 0, "count must not be negative, got '%s'", count);
        if (count > maxChars - chars) {
            exceeded = true;
            throw exceededException();
        }
        chars += count;
    }

    public String media(@NonNull String value) {
        if (!usedMediaValues.add(value)) {
            charge(value.length());
        }
        return value;
    }

    boolean isExceeded() {
        return exceeded;
    }

    IllegalArgumentException exceededException() {
        return new IllegalArgumentException("Rendered template exceeds max characters '%d'".formatted(maxChars));
    }
}
