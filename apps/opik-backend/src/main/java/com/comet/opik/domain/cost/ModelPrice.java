package com.comet.opik.domain.cost;

import com.comet.opik.domain.token_usage.model.SpanUsage;
import lombok.Builder;
import lombok.NonNull;

import java.math.BigDecimal;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.function.Function;

@Builder(toBuilder = true)
public record ModelPrice(
        @NonNull BigDecimal inputPrice,
        @NonNull BigDecimal outputPrice,
        @NonNull BigDecimal cacheCreationInputTokenPrice,
        @NonNull BigDecimal cacheReadInputTokenPrice,
        @NonNull BigDecimal cacheCreationInputTokenPriceAbove1hr,
        @NonNull BigDecimal videoOutputPrice,
        @NonNull BigDecimal audioInputCharacterPrice,
        @NonNull BigDecimal inputAudioTokenPrice,
        @NonNull BigDecimal outputAudioTokenPrice,
        @NonNull BigDecimal inputImageTokenPrice,
        @NonNull BigDecimal outputImageTokenPrice,
        @NonNull BigDecimal cacheReadInputAudioTokenPrice,
        @NonNull BigDecimal cacheReadInputImageTokenPrice,
        @NonNull BigDecimal outputReasoningTokenPrice,
        @NonNull BiFunction<ModelPrice, SpanUsage, BigDecimal> calculator,
        @NonNull List<PromptTier> promptTiers,
        @NonNull List<UnitRate> unitRates,
        Set<String> customBuiltInRates) {

    private static final List<Function<ModelPrice, BigDecimal>> RATES = List.of(
            ModelPrice::inputPrice,
            ModelPrice::outputPrice,
            ModelPrice::cacheCreationInputTokenPrice,
            ModelPrice::cacheReadInputTokenPrice,
            ModelPrice::cacheCreationInputTokenPriceAbove1hr,
            ModelPrice::videoOutputPrice,
            ModelPrice::audioInputCharacterPrice,
            ModelPrice::inputAudioTokenPrice,
            ModelPrice::outputAudioTokenPrice,
            ModelPrice::inputImageTokenPrice,
            ModelPrice::outputImageTokenPrice,
            ModelPrice::cacheReadInputAudioTokenPrice,
            ModelPrice::cacheReadInputImageTokenPrice,
            ModelPrice::outputReasoningTokenPrice);
    private static final List<Function<PromptTier, BigDecimal>> TIER_RATES = List.of(
            PromptTier::inputPrice,
            PromptTier::outputPrice,
            PromptTier::cacheCreationInputTokenPrice,
            PromptTier::cacheReadInputTokenPrice,
            PromptTier::cacheCreationInputTokenPriceAbove1hr);

    /**
     * {@code customBuiltInRates} holds the built-in keys ({@link BuiltInPricedField}) whose rate an organization's
     * custom rate set. Such a rate is flat: unlike the built-in audio and reasoning rates, it doesn't follow prompt tiers.
     */
    public ModelPrice {
        unitRates = List.copyOf(unitRates);
        var fieldKeys = new HashSet<String>();
        for (UnitRate rate : unitRates) {
            if (!fieldKeys.add(rate.fieldKey())) {
                throw new IllegalArgumentException(
                        "Two unit rates bill the same usage key: '%s'".formatted(rate.fieldKey()));
            }
        }
        customBuiltInRates = customBuiltInRates == null ? Set.of() : Set.copyOf(customBuiltInRates);
    }

    /**
     * A whole-prompt tier threshold of the {@code *_above_NNNk_tokens} rates published by LiteLLM. When the total
     * prompt strictly exceeds a threshold the tier's rate replaces the base rate wholesale (matches LiteLLM's
     * {@code _get_token_base_cost}). The price file's own thresholds are used, from 32K to 512K today.
     */
    public static final int TIER_THRESHOLD_200K = 200_000;

    /**
     * One prompt-size tier for a model: the threshold plus each rate the tier overrides, as most tiers publish only some
     * of them. A rate left at {@link BigDecimal#ZERO} isn't overridden, and what replaces it depends on the rate. The
     * input, output, cache-read and five-minute write rates fall through to a lower tier that publishes them, then to
     * the base rate. The one-hour write rate falls through to a lower tier too, but without one it's the base one-hour
     * rate scaled like the five-minute rate, and never below that five-minute rate. The reasoning and modality rates, which
     * no tier publishes, scale with the text rates the same way ({@link SpanCostCalculator#scaledToTier}).
     */
    @Builder(toBuilder = true)
    public record PromptTier(
            int threshold,
            @NonNull BigDecimal inputPrice,
            @NonNull BigDecimal outputPrice,
            @NonNull BigDecimal cacheCreationInputTokenPrice,
            @NonNull BigDecimal cacheReadInputTokenPrice,
            BigDecimal cacheCreationInputTokenPriceAbove1hr) {

        public PromptTier {
            cacheCreationInputTokenPriceAbove1hr = Objects.requireNonNullElse(cacheCreationInputTokenPriceAbove1hr,
                    BigDecimal.ZERO);
        }
    }

    /**
     * Returns a builder pre-populated with zero rates, the no-op {@code defaultCost} calculator,
     * and an empty tier list. Callers only override the fields they care about, which keeps test
     * fixtures and the empty placeholder concise without re-introducing overloaded constructors.
     */
    public static ModelPriceBuilder defaultBuilder() {
        return builder()
                .inputPrice(BigDecimal.ZERO)
                .outputPrice(BigDecimal.ZERO)
                .cacheCreationInputTokenPrice(BigDecimal.ZERO)
                .cacheReadInputTokenPrice(BigDecimal.ZERO)
                .cacheCreationInputTokenPriceAbove1hr(BigDecimal.ZERO)
                .videoOutputPrice(BigDecimal.ZERO)
                .audioInputCharacterPrice(BigDecimal.ZERO)
                .inputAudioTokenPrice(BigDecimal.ZERO)
                .outputAudioTokenPrice(BigDecimal.ZERO)
                .inputImageTokenPrice(BigDecimal.ZERO)
                .outputImageTokenPrice(BigDecimal.ZERO)
                .cacheReadInputAudioTokenPrice(BigDecimal.ZERO)
                .cacheReadInputImageTokenPrice(BigDecimal.ZERO)
                .outputReasoningTokenPrice(BigDecimal.ZERO)
                .calculator(SpanCostCalculator.DEFAULT_COST_CALCULATOR)
                .promptTiers(List.of())
                .unitRates(List.of())
                .customBuiltInRates(Set.of());
    }

    public static ModelPrice empty() {
        return defaultBuilder().build();
    }

    public BigDecimal effectiveInputPrice(int totalPromptTokens) {
        return applicableTier(totalPromptTokens, PromptTier::inputPrice).orElse(inputPrice);
    }

    public BigDecimal effectiveOutputPrice(int totalPromptTokens) {
        return applicableTier(totalPromptTokens, PromptTier::outputPrice).orElse(outputPrice);
    }

    public BigDecimal effectiveCacheCreationInputTokenPrice(int totalPromptTokens) {
        return applicableTier(totalPromptTokens, PromptTier::cacheCreationInputTokenPrice)
                .orElse(cacheCreationInputTokenPrice);
    }

    public boolean isPricedPerUnit() {
        return calculator == SpanCostCalculator.AUDIO_SPEECH_CALCULATOR
                || calculator == SpanCostCalculator.VIDEO_GENERATION_CALCULATOR;
    }

    public boolean hasUnitRates() {
        return !unitRates.isEmpty();
    }

    public boolean hasTokenPrices() {
        return inputPrice.signum() > 0 || outputPrice.signum() > 0 || cacheCreationInputTokenPrice.signum() > 0
                || cacheReadInputTokenPrice.signum() > 0;
    }

    /** Whether this price sets each rate {@code other} sets, at any amount, in every prompt-size tier too. */
    boolean hasEveryRateOf(@NonNull ModelPrice other) {
        return setsEach(RATES, this, other)
                && other.promptTiers.stream().allMatch(tier -> promptTiers.stream()
                        .anyMatch(own -> own.threshold() == tier.threshold() && setsEach(TIER_RATES, own, tier)));
    }

    private static <T> boolean setsEach(List<Function<T, BigDecimal>> rates, T price, T other) {
        return rates.stream().allMatch(rate -> rate.apply(price).signum() > 0 || rate.apply(other).signum() == 0);
    }

    public BigDecimal effectiveCacheReadInputTokenPrice(int totalPromptTokens) {
        return applicableTier(totalPromptTokens, PromptTier::cacheReadInputTokenPrice)
                .orElse(cacheReadInputTokenPrice);
    }

    /**
     * Walk {@code promptTiers} — which callers store sorted DESCENDING by threshold — and return
     * the first tier whose threshold is strictly exceeded by {@code totalPromptTokens} AND whose
     * requested rate is greater than zero. Highest applicable tier wins; zero-valued rates never
     * suppress a lower tier's rate or the base rate.
     */
    Optional<BigDecimal> applicableTier(int totalPromptTokens, Function<PromptTier, BigDecimal> rate) {
        return promptTiers.stream()
                .filter(tier -> totalPromptTokens > tier.threshold())
                .map(rate)
                .filter(price -> price.compareTo(BigDecimal.ZERO) > 0)
                .findFirst();
    }
}
