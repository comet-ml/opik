package com.comet.opik.domain.cost;

import lombok.Builder;
import lombok.NonNull;

import java.util.List;

/**
 * An organization's saved rows and priced fields, and the list version they make up; cached, so it holds plain data
 * only.
 */
@Builder(toBuilder = true)
public record ModelPriceList(@NonNull String organizationId, long version, @NonNull List<CustomModelPrice> rows,
        List<ModelPriceField> fields) {

    public ModelPriceList {
        fields = fields == null ? List.of() : List.copyOf(fields);
    }

    public PriceLayers toLayers() {
        return PriceLayers.of(organizationId, version, rows, fields);
    }
}
