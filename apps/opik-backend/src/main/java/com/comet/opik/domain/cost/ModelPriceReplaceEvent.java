package com.comet.opik.domain.cost;

import lombok.Builder;

@Builder(toBuilder = true)
public record ModelPriceReplaceEvent(String workspaceId, String userName, ModelPriceEventClient client, int rowCount,
        boolean dryRun) {
}
