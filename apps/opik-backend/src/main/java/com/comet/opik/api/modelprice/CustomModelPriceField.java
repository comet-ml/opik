package com.comet.opik.api.modelprice;

import com.comet.opik.domain.cost.PricedFieldCategory;
import com.comet.opik.domain.cost.PricedFieldUnit;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Builder;
import lombok.NonNull;

import javax.annotation.Nullable;

import java.time.Instant;
import java.util.UUID;

@Builder(toBuilder = true)
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
@Schema(description = "A usage key the organization prices, in the shape the replace endpoint accepts back")
public record CustomModelPriceField(
        @Schema(accessMode = Schema.AccessMode.READ_ONLY) @Nullable UUID id,
        @Schema(description = "The usage key spans carry, as sent; original_usage. is dropped", example = "web_search_requests") @NonNull String fieldKey,
        @NonNull String label,
        @NonNull PricedFieldCategory category,
        @NonNull PricedFieldUnit unit,
        @Schema(description = "The rates on rows are quoted per this many units", example = "1000") long ratePer,
        @Schema(description = "input or output: the units are tokens already counted there, billed at the rate instead") @NonNull String partOf,
        @Nullable String note,
        @Schema(accessMode = Schema.AccessMode.READ_ONLY, description = "True for a field every organization has; it can be rated but not edited") boolean builtIn,
        @Schema(accessMode = Schema.AccessMode.READ_ONLY) @Nullable Instant createdAt,
        @Schema(accessMode = Schema.AccessMode.READ_ONLY) @Nullable String createdBy,
        @Schema(accessMode = Schema.AccessMode.READ_ONLY) @Nullable Instant lastUpdatedAt,
        @Schema(accessMode = Schema.AccessMode.READ_ONLY) @Nullable String lastUpdatedBy) {
}
