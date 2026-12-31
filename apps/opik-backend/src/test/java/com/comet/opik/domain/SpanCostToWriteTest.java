package com.comet.opik.domain;

import com.comet.opik.api.SpanUpdate;
import com.comet.opik.domain.cost.CostService;
import com.comet.opik.domain.cost.PriceLayers;
import com.comet.opik.domain.cost.PriceLookupCaller;
import com.comet.opik.utils.JsonUtils;
import org.apache.commons.lang3.RandomStringUtils;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigDecimal;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class SpanCostToWriteTest {

    private static final Map<String, Integer> USAGE = Map.of("prompt_tokens", 1_000_000, "completion_tokens",
            100_000);

    private static SpanUpdate usageUpdate(String model, Map<String, Integer> usage) {
        return SpanUpdate.builder().model(model).provider("openai").usage(usage).build();
    }

    private static String unpricedModel() {
        return RandomStringUtils.secure().nextAlphanumeric(12);
    }

    @Test
    void costToWriteWhenTheLoadFailedAndNothingPricesItMarksTheSpanWithoutACost() {
        assertThat(SpanDAO.costToWrite(usageUpdate(unpricedModel(), USAGE), false, PriceLayers.LOAD_FAILED))
                .contains(new SpanDAO.SpanCost(null, "1.1;fb"));
    }

    @Test
    void costToWriteWhenTheLoadFailedMarksABuiltInCost() {
        var update = usageUpdate("gpt-4o", USAGE);
        var builtInCost = CostService.price(update.model(), update.provider(), update.usage(), null,
                PriceLayers.BUILT_IN_ONLY, PriceLookupCaller.SPAN).cost();
        assertThat(builtInCost).isPositive();

        assertThat(SpanDAO.costToWrite(update, false, PriceLayers.LOAD_FAILED))
                .get()
                .usingRecursiveComparison()
                .withComparatorForType(BigDecimal::compareTo, BigDecimal.class)
                .isEqualTo(new SpanDAO.SpanCost(builtInCost, "1.1;fb"));
    }

    @Test
    void costToWriteWhenTheLoadFailedAndTheUpdateHasNoUsageWritesNothing() {
        assertThat(SpanDAO.costToWrite(usageUpdate(unpricedModel(), null), false, PriceLayers.LOAD_FAILED))
                .isEmpty();
    }

    @Test
    void costToWriteWhenNothingPricesTheModelWritesNothing() {
        assertThat(SpanDAO.costToWrite(usageUpdate(unpricedModel(), USAGE), false, PriceLayers.NO_ORGANIZATION))
                .isEmpty();
    }

    @Test
    void costToWriteWhenOpenRouterReportsAFreeCallWritesZero() {
        var update = usageUpdate("openai/gpt-4o", USAGE).toBuilder()
                .provider("openrouter")
                .metadata(JsonUtils.getJsonNodeFromString("{\"usage\": {\"cost\": 0}}"))
                .build();

        assertThat(SpanDAO.costToWrite(update, false, PriceLayers.NO_ORGANIZATION))
                .contains(new SpanDAO.SpanCost(BigDecimal.ZERO, ""));
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "-1"})
    void costToWriteWhenTheMetadataCostIsNotPositiveWritesNothing(String totalCost) {
        var update = usageUpdate(unpricedModel(), USAGE).toBuilder()
                .metadata(JsonUtils.getJsonNodeFromString(
                        "{\"cost\": {\"currency\": \"USD\", \"total_cost\": %s}}".formatted(totalCost)))
                .build();

        assertThat(SpanDAO.costToWrite(update, false, PriceLayers.NO_ORGANIZATION)).isEmpty();
    }
}
