package com.comet.opik.domain.cost;

import lombok.Builder;
import lombok.NonNull;

import java.util.List;

// Not ModelPriceList: that one is what spans are priced with and is cached, so it leaves out ids and audit fields.
@Builder(toBuilder = true)
public record ModelPriceRows(long version, @NonNull List<ModelPriceRow> rows, List<ModelPriceFieldRow> fields) {

    public ModelPriceRows {
        fields = fields == null ? List.of() : List.copyOf(fields);
    }
}
