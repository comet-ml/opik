package com.comet.opik.domain;

import com.comet.opik.api.SpanUpdate;
import com.comet.opik.domain.cost.CostService;
import com.comet.opik.domain.cost.PriceLayers;
import com.comet.opik.domain.cost.PriceLookupCaller;
import org.apache.commons.lang3.RandomStringUtils;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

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
    void costToWritePricesTheUpdateAsASpanLookup() {
        var update = usageUpdate("gpt-4o", USAGE);

        try (var costService = Mockito.mockStatic(CostService.class, Mockito.CALLS_REAL_METHODS)) {
            SpanDAO.costToWrite(update, false, PriceLayers.NO_ORGANIZATION);

            costService.verify(() -> CostService.price("gpt-4o", "openai", USAGE, null, PriceLayers.NO_ORGANIZATION,
                    PriceLookupCaller.SPAN));
        }
    }

    @Test
    void costToWriteWhenTheLoadFailedAndNothingPricesItMarksTheSpanWithoutACost() {
        assertThat(SpanDAO.costToWrite(usageUpdate(unpricedModel(), USAGE), false, PriceLayers.LOAD_FAILED))
                .contains(new SpanDAO.SpanCost(null, "1.1;fb"));
    }

    @Test
    void costToWriteWhenTheLoadFailedMarksABuiltInCost() {
        // 1M*2.5e-6 + 100k*1e-5
        assertThat(SpanDAO.costToWrite(usageUpdate("gpt-4o", USAGE), false, PriceLayers.LOAD_FAILED))
                .hasValueSatisfying(cost -> {
                    assertThat(cost.cost()).isEqualByComparingTo(new BigDecimal("3.5"));
                    assertThat(cost.version()).isEqualTo("1.1;fb");
                });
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
}
