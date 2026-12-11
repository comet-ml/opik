package com.comet.opik.domain.cost;

import lombok.NonNull;
import lombok.experimental.UtilityClass;

import javax.annotation.Nullable;

import java.math.BigDecimal;
import java.util.List;
import java.util.function.UnaryOperator;

@UtilityClass
class ModelPriceMerger {

    /**
     * The base price with each rate the row sets replaced. That rate is also zeroed in every prompt tier, as a zero tier
     * rate falls back to the base rate: the row's price then applies at every prompt length. Rates the row has no field
     * for (audio, image, reasoning, one-hour cache writes) keep their base ratio to the rate they belong to, the way
     * {@link SpanCostCalculator#scaledToTier} keeps them in step with a tier.
     */
    ModelPrice merge(@NonNull ModelPrice base, @NonNull CustomModelPrice row) {
        var merged = base.toBuilder();
        List<ModelPrice.PromptTier> tiers = base.promptTiers();
        if (row.inputPerMillion() != null) {
            BigDecimal input = perMillionToPerToken(row.inputPerMillion());
            merged.inputPrice(input)
                    .inputAudioTokenPrice(
                            SpanCostCalculator.scaledToTier(base.inputAudioTokenPrice(), base.inputPrice(), input))
                    .inputImageTokenPrice(
                            SpanCostCalculator.scaledToTier(base.inputImageTokenPrice(), base.inputPrice(), input));
            tiers = withEachTier(tiers, tier -> tier.toBuilder().inputPrice(BigDecimal.ZERO).build());
        }
        if (row.outputPerMillion() != null) {
            BigDecimal output = perMillionToPerToken(row.outputPerMillion());
            merged.outputPrice(output)
                    .outputAudioTokenPrice(
                            SpanCostCalculator.scaledToTier(base.outputAudioTokenPrice(), base.outputPrice(), output))
                    .outputImageTokenPrice(
                            SpanCostCalculator.scaledToTier(base.outputImageTokenPrice(), base.outputPrice(), output))
                    .outputReasoningTokenPrice(SpanCostCalculator.scaledToTier(base.outputReasoningTokenPrice(),
                            base.outputPrice(), output));
            tiers = withEachTier(tiers, tier -> tier.toBuilder().outputPrice(BigDecimal.ZERO).build());
        }
        BigDecimal cacheReadPerMillion = cacheReadPerMillion(row);
        if (cacheReadPerMillion != null) {
            BigDecimal cacheRead = perMillionToPerToken(cacheReadPerMillion);
            merged.cacheReadInputTokenPrice(cacheRead)
                    .cacheReadInputAudioTokenPrice(SpanCostCalculator.scaledToTier(
                            base.cacheReadInputAudioTokenPrice(), base.cacheReadInputTokenPrice(), cacheRead))
                    .cacheReadInputImageTokenPrice(SpanCostCalculator.scaledToTier(
                            base.cacheReadInputImageTokenPrice(), base.cacheReadInputTokenPrice(), cacheRead));
            tiers = withEachTier(tiers, tier -> tier.toBuilder().cacheReadInputTokenPrice(BigDecimal.ZERO).build());
        }
        BigDecimal cacheWritePerMillion = cacheWritePerMillion(row);
        if (cacheWritePerMillion != null) {
            BigDecimal write = perMillionToPerToken(cacheWritePerMillion);
            merged.cacheCreationInputTokenPrice(write)
                    .cacheCreationInputTokenPriceAbove1hr(
                            SpanCostCalculator.scaledToTier(base.cacheCreationInputTokenPriceAbove1hr(),
                                    base.cacheCreationInputTokenPrice(), write));
            tiers = withEachTier(tiers, tier -> tier.toBuilder()
                    .cacheCreationInputTokenPrice(BigDecimal.ZERO)
                    .cacheCreationInputTokenPriceAbove1hr(BigDecimal.ZERO)
                    .build());
        }
        ModelPrice price = merged.promptTiers(tiers).build();
        return base.calculator() == SpanCostCalculator.DEFAULT_COST_CALCULATOR && price.hasTokenPrices()
                ? price.toBuilder().calculator(SpanCostCalculator::textGenerationCost).build()
                : price;
    }

    @Nullable BigDecimal cacheReadPerMillion(@NonNull CustomModelPrice row) {
        return row.cacheReadPerMillion() != null ? row.cacheReadPerMillion() : cacheRateOfAFreeInput(row);
    }

    @Nullable BigDecimal cacheWritePerMillion(@NonNull CustomModelPrice row) {
        return row.cacheWritePerMillion() != null ? row.cacheWritePerMillion() : cacheRateOfAFreeInput(row);
    }

    // A cache rate left out inherits the built-in one, except on a row with a free input: cached tokens are input
    // tokens, so billing them at the built-in cache rate would make a free model cost money.
    private @Nullable BigDecimal cacheRateOfAFreeInput(CustomModelPrice row) {
        return row.inputPerMillion() != null && row.inputPerMillion().signum() == 0 ? BigDecimal.ZERO : null;
    }

    private BigDecimal perMillionToPerToken(BigDecimal perMillion) {
        return perMillion.movePointLeft(6);
    }

    private List<ModelPrice.PromptTier> withEachTier(List<ModelPrice.PromptTier> tiers,
            UnaryOperator<ModelPrice.PromptTier> change) {
        return tiers.isEmpty() ? tiers : tiers.stream().map(change).toList();
    }
}
