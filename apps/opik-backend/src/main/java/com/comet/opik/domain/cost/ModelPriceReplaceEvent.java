package com.comet.opik.domain.cost;

import lombok.Builder;
import lombok.NonNull;

@Builder(toBuilder = true)
public record ModelPriceReplaceEvent(@NonNull String workspaceId, @NonNull String userName,
        @NonNull ModelPriceEventClient client, int rowCount, boolean dryRun) {
}
