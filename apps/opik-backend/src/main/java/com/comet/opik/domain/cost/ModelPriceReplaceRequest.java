package com.comet.opik.domain.cost;

import com.fasterxml.jackson.databind.JsonNode;
import lombok.Builder;
import lombok.NonNull;

import javax.annotation.Nullable;

import java.util.List;

@Builder(toBuilder = true)
public record ModelPriceReplaceRequest(@NonNull List<JsonNode> rows, @Nullable Long expectedVersion) {
}
