package com.comet.opik.domain.cost;

import com.comet.opik.utils.JsonUtils;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import lombok.Builder;
import lombok.NonNull;

import javax.annotation.Nullable;

import java.math.BigDecimal;
import java.util.List;

@Builder(toBuilder = true)
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
@JsonIgnoreProperties(ignoreUnknown = true)
record ModelPriceHistorySnapshot(@NonNull String model, @NonNull String provider, @NonNull CustomModelPrice.Kind kind,
        @Nullable BigDecimal inputPrice, @Nullable BigDecimal outputPrice, @Nullable BigDecimal cacheReadPrice,
        @Nullable BigDecimal cacheWritePrice, @Nullable String aliasModel, @Nullable String aliasProvider,
        @Nullable String note, @Nullable List<Rate> customRates) {

    @Builder(toBuilder = true)
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    @JsonIgnoreProperties(ignoreUnknown = true)
    record Rate(@NonNull String fieldKey, @NonNull BigDecimal rate) {
    }

    @Builder(toBuilder = true)
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    @JsonIgnoreProperties(ignoreUnknown = true)
    record Field(@NonNull String fieldKey, @NonNull String label, @NonNull ModelPriceField.Category category,
            @NonNull ModelPriceField.Unit unit, long ratePer, @NonNull String partOf, @Nullable String note) {
    }

    static String jsonOf(@NonNull CustomModelPrice price, @Nullable String note) {
        var snapshot = ModelPriceHistorySnapshot.builder()
                .model(price.modelName())
                .provider(price.provider())
                .kind(price.kind())
                .inputPrice(price.inputPerMillion())
                .outputPrice(price.outputPerMillion())
                .cacheReadPrice(price.cacheReadPerMillion())
                .cacheWritePrice(price.cacheWritePerMillion())
                .aliasModel(price.aliasModelName())
                .aliasProvider(price.aliasProvider())
                .note(note)
                .customRates(price.hasCustomRates()
                        ? price.customRates().stream()
                                .map(rate -> Rate.builder().fieldKey(rate.fieldKey()).rate(rate.rate()).build())
                                .toList()
                        : null)
                .build();
        return JsonUtils.valueToTree(snapshot).toString();
    }

    static @Nullable ModelPriceDraft draftOf(@Nullable String json) {
        if (json == null) {
            return null;
        }
        var snapshot = JsonUtils.readValue(json, ModelPriceHistorySnapshot.class);
        var price = CustomModelPrice.builder()
                .modelName(snapshot.model())
                .provider(snapshot.provider())
                .kind(snapshot.kind())
                .inputPerMillion(snapshot.inputPrice())
                .outputPerMillion(snapshot.outputPrice())
                .cacheReadPerMillion(snapshot.cacheReadPrice())
                .cacheWritePerMillion(snapshot.cacheWritePrice())
                .aliasModelName(snapshot.aliasModel())
                .aliasProvider(snapshot.aliasProvider())
                .customRates(snapshot.customRates() == null
                        ? List.of()
                        : snapshot.customRates().stream()
                                .map(rate -> CustomRate.builder().fieldKey(rate.fieldKey()).rate(rate.rate()).build())
                                .toList())
                .build();
        return ModelPriceDraft.builder().price(price).note(snapshot.note()).build();
    }

    static String fieldJsonOf(@NonNull ModelPriceField field) {
        var snapshot = Field.builder()
                .fieldKey(field.fieldKey())
                .label(field.label())
                .category(field.category())
                .unit(field.unit())
                .ratePer(field.ratePer())
                .partOf(field.partOfValue())
                .note(field.note())
                .build();
        return JsonUtils.valueToTree(snapshot).toString();
    }

    static @Nullable ModelPriceField fieldOf(@Nullable String json) {
        if (json == null) {
            return null;
        }
        var snapshot = JsonUtils.readValue(json, Field.class);
        return ModelPriceField.builder()
                .fieldKey(snapshot.fieldKey())
                .label(snapshot.label())
                .category(snapshot.category())
                .unit(snapshot.unit())
                .ratePer(snapshot.ratePer())
                .partOf(ModelPriceField.partOfFromString(snapshot.partOf()))
                .note(snapshot.note())
                .build();
    }
}
