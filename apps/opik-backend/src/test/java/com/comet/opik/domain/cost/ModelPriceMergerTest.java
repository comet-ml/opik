package com.comet.opik.domain.cost;

import com.comet.opik.domain.token_usage.SpanUsageFactory;
import org.apache.commons.lang3.RandomStringUtils;
import org.apache.commons.lang3.RandomUtils;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class ModelPriceMergerTest {

    private static BigDecimal randomPerMillion() {
        return BigDecimal.valueOf(RandomUtils.secure().randomLong(1, 100_000), 2);
    }

    private static BigDecimal perToken(BigDecimal perMillion) {
        return perMillion.movePointLeft(6);
    }

    private static BigDecimal randomRate() {
        return perToken(randomPerMillion());
    }

    private static BigDecimal randomRatio() {
        return BigDecimal.valueOf(RandomUtils.secure().randomLong(1, 1_000), 2);
    }

    private static ModelPrice randomTextPrice() {
        return ModelPrice.defaultBuilder()
                .inputPrice(randomRate())
                .outputPrice(randomRate())
                .cacheReadInputTokenPrice(randomRate())
                .calculator(SpanCostCalculator::textGenerationCost)
                .build();
    }

    private static CustomModelPrice.CustomModelPriceBuilder fixedRow() {
        return CustomModelPrice.builder()
                .modelName(RandomStringUtils.secure().nextAlphanumeric(10))
                .provider(RandomStringUtils.secure().nextAlphanumeric(10))
                .kind(CustomModelPrice.Kind.FIXED);
    }

    @Test
    void mergeReplacesEachRateTheRowSetsAndKeepsTheOthers() {
        var base = randomTextPrice();
        var inputPerMillion = randomPerMillion();
        var outputPerMillion = randomPerMillion();
        var row = fixedRow().inputPerMillion(inputPerMillion).outputPerMillion(outputPerMillion).build();

        ModelPrice merged = ModelPriceMerger.merge(base, row);

        assertThat(merged.inputPrice()).isEqualByComparingTo(perToken(inputPerMillion));
        assertThat(merged.outputPrice()).isEqualByComparingTo(perToken(outputPerMillion));
        assertThat(merged.cacheReadInputTokenPrice()).isEqualByComparingTo(base.cacheReadInputTokenPrice());
        assertThat(merged.calculator()).isSameAs(base.calculator());
    }

    @Test
    void mergeZeroesTheRateTheRowSetsInEveryTier() {
        var tier = ModelPrice.PromptTier.builder()
                .threshold(RandomUtils.secure().randomInt(32_000, 512_000))
                .inputPrice(randomRate())
                .outputPrice(randomRate())
                .cacheCreationInputTokenPrice(BigDecimal.ZERO)
                .cacheReadInputTokenPrice(randomRate())
                .build();
        var base = randomTextPrice().toBuilder().promptTiers(List.of(tier)).build();
        var inputPerMillion = randomPerMillion();
        var row = fixedRow().inputPerMillion(inputPerMillion).build();
        int promptAboveTier = tier.threshold() + 1;

        ModelPrice merged = ModelPriceMerger.merge(base, row);

        assertThat(merged.effectiveInputPrice(promptAboveTier)).isEqualByComparingTo(perToken(inputPerMillion));
        assertThat(merged.effectiveOutputPrice(promptAboveTier)).isEqualByComparingTo(tier.outputPrice());
        assertThat(merged.effectiveCacheReadInputTokenPrice(promptAboveTier))
                .isEqualByComparingTo(tier.cacheReadInputTokenPrice());
    }

    @Test
    void mergeKeepsTheBaseRatioOfRatesTheRowHasNoFieldFor() {
        var baseInput = randomRate();
        var baseOutput = randomRate();
        var baseCacheWrite = randomRate();
        var baseCacheRead = randomRate();
        var inputAudioRatio = randomRatio();
        var inputImageRatio = randomRatio();
        var outputImageRatio = randomRatio();
        var cacheReadAudioRatio = randomRatio();
        var cacheReadImageRatio = randomRatio();
        var outputReasoningRatio = randomRatio();
        var outputAudioRatio = randomRatio();
        var oneHourWriteRatio = randomRatio();
        var base = ModelPrice.defaultBuilder()
                .inputPrice(baseInput)
                .inputAudioTokenPrice(baseInput.multiply(inputAudioRatio))
                .inputImageTokenPrice(baseInput.multiply(inputImageRatio))
                .outputPrice(baseOutput)
                .outputImageTokenPrice(baseOutput.multiply(outputImageRatio))
                .cacheReadInputTokenPrice(baseCacheRead)
                .cacheReadInputAudioTokenPrice(baseCacheRead.multiply(cacheReadAudioRatio))
                .cacheReadInputImageTokenPrice(baseCacheRead.multiply(cacheReadImageRatio))
                .outputReasoningTokenPrice(baseOutput.multiply(outputReasoningRatio))
                .outputAudioTokenPrice(baseOutput.multiply(outputAudioRatio))
                .cacheCreationInputTokenPrice(baseCacheWrite)
                .cacheCreationInputTokenPriceAbove1hr(baseCacheWrite.multiply(oneHourWriteRatio))
                .calculator(SpanCostCalculator::textGenerationCost)
                .build();
        var inputPerMillion = randomPerMillion();
        var outputPerMillion = randomPerMillion();
        var cacheWritePerMillion = randomPerMillion();
        var cacheReadPerMillion = randomPerMillion();
        var row = fixedRow()
                .cacheReadPerMillion(cacheReadPerMillion)
                .inputPerMillion(inputPerMillion)
                .outputPerMillion(outputPerMillion)
                .cacheWritePerMillion(cacheWritePerMillion)
                .build();
        var input = perToken(inputPerMillion);
        var output = perToken(outputPerMillion);
        var cacheWrite = perToken(cacheWritePerMillion);
        var cacheRead = perToken(cacheReadPerMillion);

        var expected = base.toBuilder()
                .inputPrice(input)
                .inputAudioTokenPrice(input.multiply(inputAudioRatio))
                .inputImageTokenPrice(input.multiply(inputImageRatio))
                .outputPrice(output)
                .outputReasoningTokenPrice(output.multiply(outputReasoningRatio))
                .outputAudioTokenPrice(output.multiply(outputAudioRatio))
                .outputImageTokenPrice(output.multiply(outputImageRatio))
                .cacheReadInputTokenPrice(cacheRead)
                .cacheReadInputAudioTokenPrice(cacheRead.multiply(cacheReadAudioRatio))
                .cacheReadInputImageTokenPrice(cacheRead.multiply(cacheReadImageRatio))
                .cacheCreationInputTokenPrice(cacheWrite)
                .cacheCreationInputTokenPriceAbove1hr(cacheWrite.multiply(oneHourWriteRatio))
                .build();

        ModelPrice merged = ModelPriceMerger.merge(base, row);

        assertThat(merged)
                .usingRecursiveComparison()
                .withComparatorForType(BigDecimal::compareTo, BigDecimal.class)
                .isEqualTo(expected);
    }

    @Test
    void mergeWithAFreeOutputRateMakesReasoningFree() {
        var base = randomTextPrice().toBuilder().outputReasoningTokenPrice(randomRate()).build();
        var row = fixedRow().outputPerMillion(BigDecimal.ZERO).build();

        ModelPrice merged = ModelPriceMerger.merge(base, row);

        assertThat(merged.outputReasoningTokenPrice()).isEqualByComparingTo("0");
    }

    @Test
    void mergeWithAFreeInputRateMakesCachedInputFree() {
        var base = randomTextPrice().toBuilder()
                .cacheCreationInputTokenPrice(randomRate())
                .cacheCreationInputTokenPriceAbove1hr(randomRate())
                .build();
        var row = fixedRow().inputPerMillion(BigDecimal.ZERO).outputPerMillion(BigDecimal.ZERO).build();
        int promptTokens = RandomUtils.secure().randomInt(2, 100_000);
        var usage = SpanUsageFactory.create("openai", Map.of("prompt_tokens", promptTokens,
                "completion_tokens", RandomUtils.secure().randomInt(1, 100_000),
                "prompt_tokens_details.cached_tokens", promptTokens / 2));

        ModelPrice merged = ModelPriceMerger.merge(base, row);

        assertThat(merged.calculator().apply(merged, usage)).isEqualByComparingTo("0");
        assertThat(merged).usingRecursiveComparison()
                .withComparatorForType(BigDecimal::compareTo, BigDecimal.class)
                .isEqualTo(base.toBuilder()
                        .inputPrice(BigDecimal.ZERO)
                        .outputPrice(BigDecimal.ZERO)
                        .cacheReadInputTokenPrice(BigDecimal.ZERO)
                        .cacheCreationInputTokenPrice(BigDecimal.ZERO)
                        .cacheCreationInputTokenPriceAbove1hr(BigDecimal.ZERO)
                        .build());
    }

    @Test
    void mergeWithAFreeInputRateKeepsTheCacheRateTheRowSets() {
        var base = randomTextPrice().toBuilder()
                .cacheCreationInputTokenPrice(randomRate())
                .cacheCreationInputTokenPriceAbove1hr(randomRate())
                .build();
        var cacheReadPerMillion = randomPerMillion();
        var row = fixedRow().inputPerMillion(BigDecimal.ZERO).cacheReadPerMillion(cacheReadPerMillion).build();

        ModelPrice merged = ModelPriceMerger.merge(base, row);

        assertThat(merged).usingRecursiveComparison()
                .withComparatorForType(BigDecimal::compareTo, BigDecimal.class)
                .isEqualTo(base.toBuilder()
                        .inputPrice(BigDecimal.ZERO)
                        .cacheReadInputTokenPrice(perToken(cacheReadPerMillion))
                        .cacheCreationInputTokenPrice(BigDecimal.ZERO)
                        .cacheCreationInputTokenPriceAbove1hr(BigDecimal.ZERO)
                        .build());
    }

    @Test
    void mergeOverAnEmptyBasePricesTheTokens() {
        var inputPerMillion = randomPerMillion();
        var outputPerMillion = randomPerMillion();
        var row = fixedRow().provider(CustomModelPrice.ANY_PROVIDER)
                .inputPerMillion(inputPerMillion).outputPerMillion(outputPerMillion).build();
        int promptTokens = RandomUtils.secure().randomInt(1, 100_000);
        int completionTokens = RandomUtils.secure().randomInt(1, 100_000);
        var usage = SpanUsageFactory.create(null,
                Map.of("prompt_tokens", promptTokens, "completion_tokens", completionTokens));
        var expected = perToken(inputPerMillion).multiply(BigDecimal.valueOf(promptTokens))
                .add(perToken(outputPerMillion).multiply(BigDecimal.valueOf(completionTokens)));

        ModelPrice merged = ModelPriceMerger.merge(ModelPrice.empty(), row);

        assertThat(merged.calculator().apply(merged, usage)).isEqualByComparingTo(expected);
    }

    @Test
    void audioAndReasoningRatesOverAnEmptyBaseAreBilled() {
        var row = fixedRow().customRates(List.of(
                CustomRate.builder().fieldKey("audio_input_tokens").rate(new BigDecimal("40")).build(),
                CustomRate.builder().fieldKey("reasoning_tokens").rate(new BigDecimal("8")).build()))
                .build();
        var usage = SpanUsageFactory.create("openai", Map.of("prompt_tokens", 1_000, "completion_tokens", 500,
                "prompt_tokens_details.audio_tokens", 600, "completion_tokens_details.reasoning_tokens", 200));

        ModelPrice merged = ModelPriceMerger.merge(ModelPrice.empty(), row, PriceLayers.BUILT_IN_ONLY);

        // 600 × $40/1M + 200 × $8/1M; the text tokens have no price.
        assertThat(merged.calculator().apply(merged, usage)).isEqualByComparingTo("0.0256");
    }

    @Test
    void rateOnAFieldSavedOnABilledTokenKeyPricesNothing() {
        var imageTokens = pricedField("image.output_tokens", PricedFieldUnit.TOKEN);
        var webSearches = pricedField("web_search_requests", PricedFieldUnit.REQUEST);
        var imageRate = CustomRate.builder().fieldKey(imageTokens.fieldKey()).rate(randomPerMillion()).build();
        var webSearchRate = CustomRate.builder().fieldKey(webSearches.fieldKey()).rate(randomPerMillion()).build();
        var row = fixedRow().customRates(List.of(imageRate, webSearchRate)).build();
        var layers = PriceLayers.of(RandomStringUtils.secure().nextAlphanumeric(10), 1, List.of(row),
                List.of(imageTokens, webSearches));

        ModelPrice merged = ModelPriceMerger.merge(ModelPrice.empty(), row, layers);

        // Opik bills image tokens itself, so a field saved on them before that would bill them twice
        assertThat(merged.unitRates()).containsExactly(webSearches.unitRate(webSearchRate));
    }

    private static ModelPriceField pricedField(String fieldKey, PricedFieldUnit unit) {
        return ModelPriceField.builder()
                .fieldKey(fieldKey)
                .label(RandomStringUtils.secure().nextAlphanumeric(10))
                .category(PricedFieldCategory.OTHER)
                .unit(unit)
                .ratePer(1)
                .build();
    }

    @Test
    void customAudioRateIsFlatAboveAPromptTier() {
        var tier = ModelPrice.PromptTier.builder()
                .threshold(200_000)
                .inputPrice(new BigDecimal("0.000005"))
                .outputPrice(BigDecimal.ZERO)
                .cacheCreationInputTokenPrice(BigDecimal.ZERO)
                .cacheReadInputTokenPrice(BigDecimal.ZERO)
                .build();
        var base = ModelPrice.defaultBuilder()
                .inputPrice(new BigDecimal("0.0000025"))
                .inputAudioTokenPrice(new BigDecimal("0.00004"))
                .calculator(SpanCostCalculator::textGenerationCost)
                .promptTiers(List.of(tier))
                .build();
        var row = fixedRow().customRates(List.of(
                CustomRate.builder().fieldKey("audio_input_tokens").rate(new BigDecimal("20")).build()))
                .build();
        var usage = SpanUsageFactory.create("openai", Map.of("prompt_tokens", 300_000, "completion_tokens", 0,
                "prompt_tokens_details.audio_tokens", 100_000));

        ModelPrice merged = ModelPriceMerger.merge(base, row, PriceLayers.BUILT_IN_ONLY);

        // Text 200K × $5/1M above the tier. The custom audio rate stays $20/1M; the built-in $40/1M doubles with it.
        assertThat(merged.calculator().apply(merged, usage)).isEqualByComparingTo("3");
        assertThat(base.calculator().apply(base, usage)).isEqualByComparingTo("9");
    }

    @Test
    void mergeKeepsAPerUnitCalculator() {
        var speech = ModelPrice.defaultBuilder()
                .audioInputCharacterPrice(randomRate())
                .calculator(SpanCostCalculator::audioSpeechCost)
                .build();
        var row = fixedRow().inputPerMillion(randomPerMillion()).build();

        assertThat(ModelPriceMerger.merge(speech, row).calculator()).isSameAs(speech.calculator());
    }

    @Test
    void mergeWithNoRateSetReturnsTheBasePrice() {
        var base = randomTextPrice();

        assertThat(ModelPriceMerger.merge(base, fixedRow().build())).isEqualTo(base);
    }
}
