package com.comet.opik.api.modelprice;

import lombok.Builder;
import lombok.NonNull;

import java.util.List;

@Builder(toBuilder = true)
public record CustomModelPriceResolutions(@NonNull List<CustomModelPriceResolution> items) {
}
