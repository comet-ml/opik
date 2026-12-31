package com.comet.opik.domain.cost;

import com.fasterxml.jackson.databind.JsonNode;
import lombok.experimental.UtilityClass;

import javax.annotation.Nullable;

import java.math.BigDecimal;
import java.util.Optional;

@UtilityClass
class OpenRouterReportedCost {

    static Optional<BigDecimal> of(@Nullable JsonNode metadata) {
        if (metadata == null) {
            return Optional.empty();
        }
        JsonNode usage = metadata.path(CostService.METADATA_USAGE_KEY);
        Optional<BigDecimal> charged = amountOf(usage.path("cost"));
        if (!usage.path("is_byok").asBoolean()) {
            return charged;
        }
        // On a call with the customer's own provider key, cost is only OpenRouter's fee: the provider bills the rest.
        // Without the provider's part the total is unknown, and the fee alone would be far too low.
        return charged.flatMap(fee -> amountOf(usage.path("cost_details").path("upstream_inference_cost"))
                .filter(upstream -> upstream.signum() > 0)
                .map(fee::add));
    }

    private static Optional<BigDecimal> amountOf(JsonNode node) {
        return Optional.of(node)
                .filter(JsonNode::isNumber)
                .map(JsonNode::decimalValue)
                .filter(amount -> amount.signum() >= 0);
    }
}
