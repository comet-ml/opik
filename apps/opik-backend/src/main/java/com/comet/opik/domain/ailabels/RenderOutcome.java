package com.comet.opik.domain.ailabels;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.annotation.Nullable;
import lombok.Builder;
import lombok.NonNull;

/**
 * The renderer's result for one trace and one kind of task: a budget-fitted state, a trace that stays over budget
 * after every step and is never submitted, or a trace skipped because it has nothing to label. {@link #withHistory()} says which tasks it is for: those whose prompt has
 * {@code {{history}}}, or the rest.
 */
public sealed interface RenderOutcome {

    TraceRef trace();

    boolean withHistory();

    /** {@code history} is the fitted earlier turns, oldest first, and null for the tasks without them. */
    record Rendered(@NonNull TraceRef trace, @NonNull JsonNode state, @Nullable JsonNode history, int bytes,
            @NonNull String compactionLevel) implements RenderOutcome {

        @Override
        public boolean withHistory() {
            return history != null;
        }
    }

    record OverBudget(@NonNull TraceRef trace, boolean withHistory, int bytes) implements RenderOutcome {
    }

    /** A trace that is never submitted because a label of it would say nothing about it. */
    @Builder(toBuilder = true)
    record Skipped(@NonNull TraceRef trace, boolean withHistory, @NonNull AiLabelSkipReason reason)
            implements
                RenderOutcome {
    }
}
