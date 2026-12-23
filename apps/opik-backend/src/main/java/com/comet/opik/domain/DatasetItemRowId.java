package com.comet.opik.domain;

import lombok.Builder;
import lombok.NonNull;

import java.util.UUID;

/**
 * The row a dataset item has in a version: its stable id and the id of the row that holds it.
 */
@Builder(toBuilder = true)
public record DatasetItemRowId(@NonNull UUID datasetItemId, @NonNull UUID rowId) {
}
