package com.comet.opik.domain.cost;

import lombok.Builder;
import lombok.NonNull;

@Builder(toBuilder = true)
public record ModelPriceReplaceEvent(
        @NonNull String workspaceId,
        // Not @NonNull: a preview never needed a user name, so a missing one must not fail it. AnalyticsService falls
        // back to the installation id.
        String userName,
        @NonNull ModelPriceEventClient client,
        int rowCount,
        boolean dryRun) {
}
