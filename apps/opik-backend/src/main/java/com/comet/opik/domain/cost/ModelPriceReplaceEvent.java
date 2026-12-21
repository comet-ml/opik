package com.comet.opik.domain.cost;

import lombok.Builder;
import lombok.NonNull;

@Builder
public record ModelPriceReplaceEvent(@NonNull String workspaceId, String userName,
        @NonNull ModelPriceEventClient client, int rowCount, boolean dryRun) {
}
