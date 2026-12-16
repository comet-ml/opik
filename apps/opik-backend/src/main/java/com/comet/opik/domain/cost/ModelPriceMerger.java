package com.comet.opik.domain.cost;

import com.comet.opik.domain.token_usage.BilledUsageKeys;
import lombok.NonNull;
import lombok.experimental.UtilityClass;

import javax.annotation.Nullable;

import java.math.BigDecimal;
import java.math.MathContext;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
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

    /**
     * {@link #merge(ModelPrice, CustomModelPrice)} plus the row's custom rates. On a model priced per second or per
     * character the token rates still don't apply, but the custom rates do. A rate on a built-in key replaces that
     * built-in rate; a rate for a field the organization no longer has, or for a field on a key Opik already bills as
     * tokens, prices nothing.
     */
    ModelPrice merge(@NonNull ModelPrice base, @NonNull CustomModelPrice row, @NonNull PriceLayers layers) {
        ModelPrice price = base.isPricedPerUnit() ? base : merge(base, row);
        return withCustomRates(price, row.customRates(), layers);
    }

    ModelPrice withCustomRates(@NonNull ModelPrice price, @NonNull List<CustomRate> rates,
            @NonNull PriceLayers layers) {
        if (rates.isEmpty()) {
            return price;
        }
        var merged = price.toBuilder();
        var unitRates = new ArrayList<>(price.unitRates());
        var customBuiltInRates = new HashSet<>(price.customBuiltInRates());
        boolean ratesTokenSlice = false;
        for (CustomRate rate : rates) {
            Optional<BuiltInPricedField> builtIn = ModelPriceField.builtIn(rate.fieldKey());
            if (builtIn.isPresent()) {
                replaceBuiltInRate(price, merged, unitRates, customBuiltInRates, builtIn.get(), rate);
                ratesTokenSlice |= builtIn.get().splitsTokens();
                continue;
            }
            ModelPriceField field = layers.field(rate.fieldKey());
            // A field saved before Opik billed its key as tokens would bill them twice, so its rate prices nothing.
            if (field != null && !BilledUsageKeys.isBilled(field.fieldKey())) {
                unitRates.add(field.unitRate(rate));
            }
        }
        ModelPrice withRates = merged.unitRates(unitRates).customBuiltInRates(customBuiltInRates).build();
        // A model with no built-in price has a calculator that bills nothing, which would drop an audio or reasoning
        // rate. The text calculator reads those rates; its text rates are 0 unless the row set them.
        return ratesTokenSlice && withRates.calculator() == SpanCostCalculator.DEFAULT_COST_CALCULATOR
                ? withRates.toBuilder().calculator(SpanCostCalculator::textGenerationCost).build()
                : withRates;
    }

    // Video seconds and TTS characters replace the built-in rate on a model whose calculator reads them; on any other
    // model no calculator reads those keys, so they bill on top as plain unit rates and nothing is counted twice.
    private void replaceBuiltInRate(ModelPrice price, ModelPrice.ModelPriceBuilder merged, List<UnitRate> unitRates,
            Set<String> customBuiltInRates, BuiltInPricedField builtIn, CustomRate rate) {
        BigDecimal perUnit = rate.rate().divide(BigDecimal.valueOf(builtIn.ratePer()), MathContext.DECIMAL128);
        boolean replaced = switch (builtIn.fieldKey()) {
            case BuiltInPricedField.AUDIO_INPUT_TOKENS -> {
                merged.inputAudioTokenPrice(perUnit);
                yield true;
            }
            case BuiltInPricedField.AUDIO_OUTPUT_TOKENS -> {
                merged.outputAudioTokenPrice(perUnit);
                yield true;
            }
            case BuiltInPricedField.REASONING_TOKENS -> {
                merged.outputReasoningTokenPrice(perUnit);
                yield true;
            }
            case BuiltInPricedField.VIDEO_DURATION_SECONDS -> {
                if (price.calculator() == SpanCostCalculator.VIDEO_GENERATION_CALCULATOR) {
                    merged.videoOutputPrice(perUnit);
                    yield true;
                }
                yield false;
            }
            case BuiltInPricedField.INPUT_CHARACTERS -> {
                if (price.calculator() == SpanCostCalculator.AUDIO_SPEECH_CALCULATOR) {
                    merged.audioInputCharacterPrice(perUnit);
                    yield true;
                }
                yield false;
            }
            default -> throw new IllegalStateException("No built-in rate for " + builtIn.fieldKey());
        };
        if (replaced) {
            customBuiltInRates.add(builtIn.fieldKey());
        } else {
            unitRates.add(plainUnitRate(builtIn, rate));
        }
    }

    private UnitRate plainUnitRate(BuiltInPricedField builtIn, CustomRate rate) {
        return UnitRate.builder()
                .fieldKey(builtIn.fieldKey())
                .rate(rate.rate())
                .ratePer(builtIn.ratePer())
                .build();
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
