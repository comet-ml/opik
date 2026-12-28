package com.comet.opik.api;

import com.fasterxml.jackson.annotation.JsonUnwrapped;
import com.fasterxml.jackson.annotation.JsonView;
import lombok.Builder;
import lombok.NonNull;

@Builder(toBuilder = true)
@JsonView(DatasetItem.View.Public.class)
public record PairItemsPage(
        @NonNull @JsonUnwrapped DatasetItem.DatasetItemPage items,
        @NonNull PairCounts counts) {
}
