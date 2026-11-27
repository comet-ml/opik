package com.comet.opik.domain.cost;

import lombok.Builder;
import lombok.NonNull;

import javax.annotation.Nullable;

@Builder(toBuilder = true)
public record ModelPriceDraft(@NonNull CustomModelPrice price, @Nullable String note) {
}
