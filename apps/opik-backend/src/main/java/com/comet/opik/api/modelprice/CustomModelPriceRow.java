package com.comet.opik.api.modelprice;

import com.comet.opik.domain.cost.CustomModelPrice;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Builder;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Builder(toBuilder = true)
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
@Schema(description = "One of the organization's price rows, in the shape the replace endpoint accepts back")
public record CustomModelPriceRow(
        @Schema(accessMode = Schema.AccessMode.READ_ONLY) UUID id,
        String model,
        @Schema(description = "Empty means any provider") String provider,
        CustomModelPrice.Kind kind,
        @Schema(description = "USD per 1M input tokens; absent means the built-in rate", example = "1.25") String inputPrice,
        @Schema(description = "USD per 1M output tokens; absent means the built-in rate", example = "10") String outputPrice,
        @Schema(description = "USD per 1M cached input tokens read; absent means the built-in rate") String cacheReadPrice,
        @Schema(description = "USD per 1M input tokens written to the cache; absent means the built-in rate") String cacheWritePrice,
        CustomModelPriceAliasOf aliasOf,
        String note,
        @Schema(description = "Rates for priced fields; absent when custom rates are off. Left out of a replace, the saved rates stay") List<CustomModelPriceRate> customRates,
        @Schema(accessMode = Schema.AccessMode.READ_ONLY) Instant createdAt,
        @Schema(accessMode = Schema.AccessMode.READ_ONLY) String createdBy,
        @Schema(accessMode = Schema.AccessMode.READ_ONLY) Instant lastUpdatedAt,
        @Schema(accessMode = Schema.AccessMode.READ_ONLY) String lastUpdatedBy) {
}
