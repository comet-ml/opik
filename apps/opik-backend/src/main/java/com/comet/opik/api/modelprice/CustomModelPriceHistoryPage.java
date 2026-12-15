package com.comet.opik.api.modelprice;

import com.comet.opik.api.Page;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import lombok.Builder;
import lombok.NonNull;

import java.util.List;

@Builder(toBuilder = true)
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record CustomModelPriceHistoryPage(int page, int size, long total,
        @NonNull List<CustomModelPriceHistoryEntry> content) implements Page<CustomModelPriceHistoryEntry> {

    public static CustomModelPriceHistoryPage empty(int page, int size) {
        return CustomModelPriceHistoryPage.builder().page(page).size(size).total(0).content(List.of()).build();
    }
}
