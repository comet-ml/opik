package com.comet.opik.domain.cost;

import lombok.Builder;
import lombok.NonNull;

import java.util.List;

@Builder(toBuilder = true)
public record ModelPriceHistoryPage(int page, long total, @NonNull List<ModelPriceHistoryRow> rows) {
}
