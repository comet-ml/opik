package com.comet.opik.domain.cost;

import com.comet.opik.utils.JsonUtils;
import com.fasterxml.jackson.core.type.TypeReference;
import lombok.experimental.UtilityClass;

import javax.annotation.Nullable;

import java.util.List;
import java.util.Map;

/** {@code model_prices.custom_rates}: a JSON list of {"field_key", "rate"}, rates as decimal strings; NULL for none. */
@UtilityClass
class CustomRatesColumn {

    private static final TypeReference<List<ModelPriceHistorySnapshot.Rate>> RATES = new TypeReference<>() {
    };

    @Nullable String toJson(List<CustomRate> rates) {
        if (rates.isEmpty()) {
            return null;
        }
        // Strings, like the list API: a rate can carry more digits than a JSON number reader keeps.
        return JsonUtils.valueToTree(rates.stream()
                .map(rate -> Map.of("field_key", rate.fieldKey(),
                        "rate", rate.rate().stripTrailingZeros().toPlainString()))
                .toList()).toString();
    }

    List<CustomRate> fromJson(@Nullable String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        return JsonUtils.readValue(json, RATES).stream()
                .map(rate -> CustomRate.builder().fieldKey(rate.fieldKey()).rate(rate.rate()).build())
                .toList();
    }
}
