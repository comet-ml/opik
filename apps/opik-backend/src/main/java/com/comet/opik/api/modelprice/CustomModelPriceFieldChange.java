package com.comet.opik.api.modelprice;

import lombok.Builder;
import lombok.NonNull;

@Builder(toBuilder = true)
public record CustomModelPriceFieldChange(@NonNull CustomModelPriceField before,
        @NonNull CustomModelPriceField after) {
}
