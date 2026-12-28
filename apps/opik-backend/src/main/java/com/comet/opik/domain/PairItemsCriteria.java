package com.comet.opik.domain;

import com.comet.opik.api.PairItemsView;
import lombok.Builder;
import lombok.NonNull;

@Builder(toBuilder = true)
public record PairItemsCriteria(
        @NonNull ExperimentPair pair,
        @NonNull PairItemsView view,
        @NonNull DatasetItemSearchCriteria table,
        int page,
        int size) {
}
