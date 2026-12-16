package com.comet.opik.api;

import com.fasterxml.jackson.annotation.JsonView;
import lombok.Builder;

@Builder(toBuilder = true)
@JsonView(DatasetItem.View.Public.class)
public record PairCounts(long newFailures, long comparable, long excluded) {
}
