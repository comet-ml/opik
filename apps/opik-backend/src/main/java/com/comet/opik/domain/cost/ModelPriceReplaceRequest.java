package com.comet.opik.domain.cost;

import com.fasterxml.jackson.databind.JsonNode;
import lombok.Builder;
import lombok.NonNull;

import javax.annotation.Nullable;

import java.util.List;

/** {@code fields} null keeps the saved priced fields; a list, even empty, replaces them. */
@Builder(toBuilder = true)
public record ModelPriceReplaceRequest(@NonNull List<JsonNode> rows, @Nullable List<JsonNode> fields,
        @Nullable Long expectedVersion) {
}
