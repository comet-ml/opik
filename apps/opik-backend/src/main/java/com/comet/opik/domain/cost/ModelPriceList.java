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

    /**
     * With custom rates off for the organization, its saved fields and rates stay stored but price nothing: the rows
     * are layered without their rates, so spans are priced as before custom rates. A fixed row that only set rates is
     * left out, or its spans would be stamped as priced by the organization and lose their metadata cost.
     */
    public PriceLayers toLayers(boolean customRatesEnabled) {
        if (customRatesEnabled) {
            return PriceLayers.of(organizationId, version, rows, fields);
        }
        return PriceLayers.of(organizationId, version, rows.stream()
                .filter(row -> isLayered(row, false))
                .map(row -> row.hasCustomRates() ? row.toBuilder().customRates(List.of()).build() : row)
                .toList(), List.of());
    }

    static boolean isLayered(@NonNull CustomModelPrice row, boolean customRatesEnabled) {
        return customRatesEnabled || row.kind() != CustomModelPrice.Kind.FIXED || row.hasTokenPrices();
    }
}
