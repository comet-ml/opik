package com.comet.opik.domain.cost;

import lombok.NonNull;

/** A usage key the engine already prices for built-in models, which a row can rate without defining a field. */
public record BuiltInPricedField(@NonNull String fieldKey, @NonNull String label, @NonNull PricedFieldCategory category,
        @NonNull PricedFieldUnit unit, long ratePer) {

    /**
     * Whether its rate replaces a token slice (audio or reasoning tokens) the text calculator splits out of the prompt
     * or completion. That calculator splits a slice out only at a rate above 0, so 0 would bill the slice as text.
     */
    public boolean splitsTokens() {
        return unit == PricedFieldUnit.TOKEN;
    }
}
