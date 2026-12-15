package com.comet.opik.domain.cost;

import lombok.Builder;
import lombok.NonNull;

import javax.annotation.Nullable;

import java.util.UUID;

// A created row has no before, a deleted row no after. Public only because JDBI's @BindMethods reads nothing from a
// class that isn't: a package-private record binds no parameters and the insert fails. rowId is the field's id for a
// field entry.
@Builder(toBuilder = true)
public record ModelPriceHistoryEntry(@NonNull UUID id, @NonNull UUID rowId, @NonNull ModelPriceHistoryAction action,
        @NonNull ModelPriceHistoryEntity entity, @Nullable String beforeRow, @Nullable String afterRow) {

    // For @BindMethods, which binds by method name.
    public String entityValue() {
        return entity.getValue();
    }
}
