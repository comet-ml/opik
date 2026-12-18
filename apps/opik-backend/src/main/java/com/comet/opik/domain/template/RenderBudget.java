package com.comet.opik.domain.template;

import java.util.HashSet;
import java.util.Set;

/**
 * Counts everything one request renders against {@link RenderLimit}, so a request can't add up many renders that
 * each fit the limit. A media value is free the first time it is used, since it is stored data sent once; every
 * repeat counts in full. Not thread-safe: one request renders sequentially.
 */
public final class RenderBudget {

    private final Set<String> usedMediaValues = new HashSet<>();
    private long chars;

    public String text(String rendered) {
        charge(rendered.length());
        return rendered;
    }

    public String media(String value) {
        if (!usedMediaValues.add(value)) {
            charge(value.length());
        }
        return value;
    }

    public void charge(long count) {
        chars += count;
        RenderLimit.require(chars);
    }
}
