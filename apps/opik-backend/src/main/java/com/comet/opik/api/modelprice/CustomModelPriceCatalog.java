package com.comet.opik.api.modelprice;

import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Builder;
import lombok.NonNull;

import java.util.List;

@Builder(toBuilder = true)
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record CustomModelPriceCatalog(
        @Schema(description = "The list's version, as the list returns it; send it back as expected_version") long version,
        @Schema(description = "The organization's rows in their saved order, then the built-in prices no row replaces, by provider and model") @NonNull List<CustomModelPriceCatalogEntry> entries) {
}
