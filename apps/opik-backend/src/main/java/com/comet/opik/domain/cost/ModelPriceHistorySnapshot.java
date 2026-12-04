package com.comet.opik.domain.cost;

import com.comet.opik.utils.JsonUtils;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import lombok.Builder;
import lombok.NonNull;

import javax.annotation.Nullable;

import java.math.BigDecimal;

@Builder(toBuilder = true)
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
@JsonIgnoreProperties(ignoreUnknown = true)
record ModelPriceHistorySnapshot(@NonNull String model, @NonNull String provider, @NonNull CustomModelPrice.Kind kind,
        @Nullable BigDecimal inputPrice, @Nullable BigDecimal outputPrice, @Nullable BigDecimal cacheReadPrice,
        @Nullable BigDecimal cacheWritePrice, @Nullable String aliasModel, @Nullable String aliasProvider,
        @Nullable String note) {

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
                .build();
        return ModelPriceDraft.builder().price(price).note(snapshot.note()).build();
    }
}
