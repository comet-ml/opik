package com.comet.opik.domain.cost;

import lombok.Builder;
import lombok.NonNull;

import javax.annotation.Nullable;

/**
 * A row as sent. {@code customRatesOmitted} marks one sent without {@code custom_rates} (absent or null): it keeps the
 * saved rates of the row with the same model and provider, so a client that doesn't know custom rates can't wipe them.
 */
@Builder(toBuilder = true)
public record ModelPriceDraft(@NonNull CustomModelPrice price, @Nullable String note, boolean customRatesOmitted) {
}
