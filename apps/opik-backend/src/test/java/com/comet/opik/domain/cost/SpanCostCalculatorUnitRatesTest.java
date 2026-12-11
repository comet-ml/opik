package com.comet.opik.domain.cost;

import com.comet.opik.domain.token_usage.SpanUsageFactory;
import com.comet.opik.domain.token_usage.UsageCases;
import com.comet.opik.domain.token_usage.model.SpanUsage;
import org.assertj.core.api.recursive.comparison.RecursiveComparisonConfiguration;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Stream;

import static com.comet.opik.domain.token_usage.UsageCases.usage;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SpanCostCalculatorUnitRatesTest {

    // BigDecimals compare by value, so 0.00175 equals 0.0017500.
    private static final RecursiveComparisonConfiguration BY_VALUE = RecursiveComparisonConfiguration.builder()
            .withComparatorForType(BigDecimal::compareTo, BigDecimal.class)
            .build();

    private static final ModelPrice GPT_4O_LIKE = ModelPrice.defaultBuilder()
            .inputPrice(new BigDecimal("0.0000025"))
            .outputPrice(new BigDecimal("0.00001"))
            .cacheReadInputTokenPrice(new BigDecimal("0.00000125"))
            .calculator(SpanCostCalculator::textGenerationCost)
            .build();

    private static final UnitRate IMAGE_TOKENS = UnitRate.builder()
            .fieldKey("image_input_tokens")
            .rate(new BigDecimal("5"))
            .ratePer(1_000_000)
            .partOf(UnitRatePartOf.INPUT)
            .build();

    private static final UnitRate IMAGE_OUTPUT_TOKENS = UnitRate.builder()
            .fieldKey("image_output_tokens")
            .rate(new BigDecimal("20"))
            .ratePer(1_000_000)
            .partOf(UnitRatePartOf.OUTPUT)
            .build();

    private static final UnitRate WEB_SEARCHES = UnitRate.builder()
            .fieldKey("web_search_requests")
            .rate(new BigDecimal("10"))
            .ratePer(1_000)
            .partOf(UnitRatePartOf.NONE)
            .build();

    private static SpanUsage spanUsage(String provider, Object... keysAndValues) {
        return SpanUsageFactory.create(provider, usage(keysAndValues));
    }

    private static BigDecimal total(ModelPrice price, SpanUsage usage) {
        return price.calculator().apply(price, usage).add(SpanCostCalculator.netUnitCost(price, usage));
    }

    private static ModelPrice withRates(ModelPrice price, UnitRate... rates) {
        return price.toBuilder().unitRates(List.of(rates)).build();
    }

    @Nested
    class CarveOuts {

        // 6,000 × $2.50/1M + 4,000 × $5/1M = $0.015 + $0.020 = $0.035, whichever format the usage came in.
        @ParameterizedTest(name = "{0}")
        @MethodSource
        void imageTokensCountedInsideInputBillAtTheirOwnRate(String description, SpanUsage usage) {
            assertThat(total(withRates(GPT_4O_LIKE, IMAGE_TOKENS), usage)).isEqualByComparingTo("0.035");
        }

        static Stream<Arguments> imageTokensCountedInsideInputBillAtTheirOwnRate() {
            return Stream.of(
                    Arguments.of("OpenAI", spanUsage("openai", "prompt_tokens", 10_000, "completion_tokens", 0,
                            "image_input_tokens", 4_000)),
                    Arguments.of("OpenAI, logged by the SDK", spanUsage("openai", "prompt_tokens", 10_000,
                            "completion_tokens", 0, "original_usage.prompt_tokens", 10_000,
                            "original_usage.completion_tokens", 0, "original_usage.image_input_tokens", 4_000)),
                    Arguments.of("Anthropic", spanUsage("anthropic", "input_tokens", 10_000, "output_tokens", 0,
                            "image_input_tokens", 4_000)),
                    Arguments.of("Bedrock", spanUsage("bedrock_converse", "inputTokens", 10_000, "outputTokens", 0,
                            "image_input_tokens", 4_000)),
                    Arguments.of("Gemini", spanUsage("gemini", "original_usage.prompt_token_count", 10_000,
                            "original_usage.candidates_token_count", 0, "image_input_tokens", 4_000)),
                    Arguments.of("totals only", spanUsage(null, "prompt_tokens", 10_000, "completion_tokens", 0,
                            "image_input_tokens", 4_000)));
        }

        @Test
        void carveOutsAreTakenFromTheTextRemainderAndCappedAtIt() {
            // 10,000 prompt tokens, 8,000 of them cached: only 2,000 bill as text, so only 2,000 image tokens can come
            // out of them. Cached 8,000 × $1.25/1M = $0.01, image 2,000 × $5/1M = $0.01, text 0.
            ModelPrice price = withRates(GPT_4O_LIKE, IMAGE_TOKENS);
            SpanUsage usage = spanUsage("openai", "prompt_tokens", 10_000, "completion_tokens", 0,
                    "prompt_tokens_details.cached_tokens", 8_000, "image_input_tokens", 4_000);

            assertThat(total(price, usage)).isEqualByComparingTo("0.02");
            // The 2,000 carved tokens are credited at the $2.50/1M input rate.
            assertThat(SpanCostCalculator.unitCharges(price, usage))
                    .usingRecursiveFieldByFieldElementComparator(BY_VALUE)
                    .containsExactly(UnitCharge.builder().rate(IMAGE_TOKENS).amount(4_000).billed(2_000).carved(2_000)
                            .capped(true).cost(new BigDecimal("0.01")).textCredit(new BigDecimal("0.005")).build());
        }

        @Test
        void imageTokensInsideAFullyCachedPromptBillAtTheCacheRateOnly() {
            // The 4,000 image tokens are among the 10,000 cached ones, which already bill at the cache rate:
            // 10,000 × $1.25/1M, and nothing on top.
            ModelPrice price = withRates(GPT_4O_LIKE, IMAGE_TOKENS);
            SpanUsage usage = spanUsage("openai", "prompt_tokens", 10_000, "completion_tokens", 0,
                    "prompt_tokens_details.cached_tokens", 10_000, "image_input_tokens", 4_000);

            assertThat(total(price, usage)).isEqualByComparingTo("0.0125");
            assertThat(SpanCostCalculator.unitCharges(price, usage))
                    .usingRecursiveFieldByFieldElementComparator(BY_VALUE)
                    .containsExactly(UnitCharge.builder().rate(IMAGE_TOKENS).amount(4_000).billed(0).carved(0)
                            .capped(true).cost(BigDecimal.ZERO).textCredit(BigDecimal.ZERO).build());
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource
        void tokensPastTheWholeSideBillAtTheRate(String description, SpanUsage usage, String expectedCost) {
            ModelPrice price = withRates(GPT_4O_LIKE, IMAGE_TOKENS, IMAGE_OUTPUT_TOKENS);

            assertThat(total(price, usage)).isEqualByComparingTo(expectedCost);
        }

        static Stream<Arguments> tokensPastTheWholeSideBillAtTheRate() {
            return Stream.of(
                    // 100 × $10/1M + 4,000 × $5/1M: no prompt count holds the image tokens, so none of them was billed.
                    Arguments.of("no prompt count", spanUsage("openai", "completion_tokens", 100,
                            "image_input_tokens", 4_000), "0.021"),
                    // Cached 8,000 × $1.25/1M + images (2,000 carved from the text + 2,000 past the prompt) × $5/1M.
                    // The other 8,000 image tokens are among the cached ones.
                    Arguments.of("more image tokens than the prompt", spanUsage("openai", "prompt_tokens", 10_000,
                            "completion_tokens", 0, "prompt_tokens_details.cached_tokens", 8_000,
                            "image_input_tokens", 12_000), "0.03"),
                    // Thoughts 200 × $10/1M + 700 × $20/1M: the 500 candidates hold 500 of the generated image tokens.
                    Arguments.of("more generated image tokens than candidates", spanUsage("gemini",
                            "original_usage.prompt_token_count", 0, "original_usage.candidates_token_count", 500,
                            "original_usage.thoughts_token_count", 200, "image_output_tokens", 700), "0.016"));
        }

        @Test
        void aReportedTextCountIsLeftAsItIsAndTheAmountBillsOnTop() {
            // The provider says 6,000 of the prompt are text, so the 4,000 image tokens were never in that count.
            ModelPrice price = withRates(GPT_4O_LIKE, IMAGE_TOKENS);
            SpanUsage usage = spanUsage("openai", "prompt_tokens", 10_000, "completion_tokens", 0,
                    "prompt_tokens_details.text_tokens", 6_000, "image_input_tokens", 4_000);

            assertThat(total(price, usage)).isEqualByComparingTo("0.035");
            assertThat(SpanCostCalculator.unitCharges(price, usage))
                    .usingRecursiveFieldByFieldElementComparator(BY_VALUE)
                    .containsExactly(UnitCharge.builder().rate(IMAGE_TOKENS).amount(4_000).billed(4_000).carved(0)
                            .capped(false).cost(new BigDecimal("0.02")).textCredit(BigDecimal.ZERO).build());
        }

        @Test
        void imageTokensAReportedTextCountAlsoHoldsComeOutOfIt() {
            // The text and image counts add up to 14,000 of a 10,000 prompt, so the text count holds the 4,000 image
            // tokens too: 6,000 × $2.50/1M + 4,000 × $5/1M.
            ModelPrice price = withRates(GPT_4O_LIKE, IMAGE_TOKENS);
            SpanUsage usage = spanUsage("openai", "prompt_tokens", 10_000, "completion_tokens", 0,
                    "prompt_tokens_details.text_tokens", 10_000, "image_input_tokens", 4_000);

            assertThat(total(price, usage)).isEqualByComparingTo("0.035");
            assertThat(SpanCostCalculator.unitCharges(price, usage))
                    .usingRecursiveFieldByFieldElementComparator(BY_VALUE)
                    .containsExactly(UnitCharge.builder().rate(IMAGE_TOKENS).amount(4_000).billed(4_000)
                            .carved(4_000).capped(false).cost(new BigDecimal("0.02"))
                            .textCredit(new BigDecimal("0.01")).build());
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource
        void onlyWhatOverflowsTheReportedPartsComesOutOfTheText(String description, SpanUsage usage,
                String expectedCost) {
            ModelPrice price = withRates(GPT_4O_LIKE.toBuilder()
                    .inputAudioTokenPrice(new BigDecimal("0.00004"))
                    .build(), IMAGE_TOKENS, IMAGE_OUTPUT_TOKENS);

            assertThat(total(price, usage)).isEqualByComparingTo(expectedCost);
        }

        static Stream<Arguments> onlyWhatOverflowsTheReportedPartsComesOutOfTheText() {
            return Stream.of(
                    // 2,000 image tokens fit beside the 8,000 text tokens and 2,000 overflow into them:
                    // 6,000 × $2.50/1M + 4,000 × $5/1M.
                    Arguments.of("the text count holds some image tokens", spanUsage("openai", "prompt_tokens",
                            10_000, "completion_tokens", 0, "prompt_tokens_details.text_tokens", 8_000,
                            "image_input_tokens", 4_000), "0.035"),
                    // The 6,000 text and 4,000 audio tokens fill the prompt, so the image tokens overflow into the
                    // text: 4,000 × $2.50/1M + 4,000 × $40/1M + 2,000 × $5/1M.
                    Arguments.of("text and audio fill the prompt", spanUsage("openai", "prompt_tokens", 10_000,
                            "completion_tokens", 0, "prompt_tokens_details.text_tokens", 6_000,
                            "prompt_tokens_details.audio_tokens", 4_000, "image_input_tokens", 2_000), "0.18"),
                    // 600 × $10/1M + 400 × $20/1M: the completion's text count holds the generated image tokens.
                    Arguments.of("the completion text holds the generated images", spanUsage("openai",
                            "prompt_tokens", 0, "completion_tokens", 1_000, "completion_tokens_details.text_tokens",
                            1_000, "image_output_tokens", 400), "0.014"));
        }

        @Test
        void carveOutsComeAfterTheBuiltInSlices() {
            // Audio has its own rate, so its 3,000 tokens are split out first, leaving 7,000 text tokens: 4,000 image
            // tokens carve from those. 3,000 × $40/1M + 3,000 × $2.50/1M + 4,000 × $5/1M = 0.12 + 0.0075 + 0.02.
            ModelPrice price = withRates(GPT_4O_LIKE.toBuilder()
                    .inputAudioTokenPrice(new BigDecimal("0.00004"))
                    .build(), IMAGE_TOKENS);
            SpanUsage usage = spanUsage("openai", "prompt_tokens", 10_000, "completion_tokens", 0,
                    "prompt_tokens_details.audio_tokens", 3_000, "image_input_tokens", 4_000);

            assertThat(total(price, usage)).isEqualByComparingTo("0.1475");
        }

        @Test
        void aCarveOutTakesNothingWhenCachedAudioLeavesNoText() {
            // Realtime counts cached audio inside the audio tokens, so 8,000 cached and 9,000 audio of a 10,000 prompt
            // leave no text: the image tokens carve and bill nothing, and the cost never drops below the other buckets.
            // 8,000 × $1.25/1M + 9,000 × $40/1M = 0.01 + 0.36.
            ModelPrice price = withRates(GPT_4O_LIKE.toBuilder()
                    .inputAudioTokenPrice(new BigDecimal("0.00004"))
                    .build(), IMAGE_TOKENS);
            SpanUsage usage = spanUsage("openai", "prompt_tokens", 10_000, "completion_tokens", 0,
                    "prompt_tokens_details.cached_tokens", 8_000, "prompt_tokens_details.audio_tokens", 9_000,
                    "image_input_tokens", 500);

            assertThat(SpanCostCalculator.unitCharges(price, usage))
                    .usingRecursiveFieldByFieldElementComparator(BY_VALUE)
                    .containsExactly(UnitCharge.builder().rate(IMAGE_TOKENS).amount(500).billed(0).carved(0)
                            .capped(true).cost(BigDecimal.ZERO).textCredit(BigDecimal.ZERO).build());
            assertThat(total(price, usage)).isEqualByComparingTo("0.37");
        }

        @Test
        void geminiThoughtsStayBilledOnTopOfTheCarvedOutput() {
            // Output carve-outs come from the 500 candidates; the 200 thoughts are billed on top of them.
            // Candidates (500 - 100) × $10/1M + thoughts 200 × $10/1M + 100 × $20/1M = 0.004 + 0.002 + 0.002.
            ModelPrice price = withRates(GPT_4O_LIKE, IMAGE_OUTPUT_TOKENS);
            SpanUsage usage = spanUsage("gemini", "original_usage.prompt_token_count", 0,
                    "original_usage.candidates_token_count", 500, "original_usage.thoughts_token_count", 200,
                    "image_output_tokens", 100);

            assertThat(total(price, usage)).isEqualByComparingTo("0.008");
        }

        @Test
        void carveOutsShareTheirSideInKeyOrder() {
            // 1,000 text tokens: audio_clip_tokens (first by key) takes 700, image_input_tokens the 300 left. Its other
            // 300 tokens are past the prompt, which no count holds, so they bill at the rate too.
            UnitRate audioClips = IMAGE_TOKENS.toBuilder().fieldKey("audio_clip_tokens").rate(new BigDecimal("1"))
                    .build();
            ModelPrice price = withRates(GPT_4O_LIKE, IMAGE_TOKENS, audioClips);
            SpanUsage usage = spanUsage("openai", "prompt_tokens", 1_000, "completion_tokens", 0,
                    "audio_clip_tokens", 700, "image_input_tokens", 600);

            List<UnitCharge> charges = SpanCostCalculator.unitCharges(price, usage);

            // Text credits are the carved tokens at the $2.50/1M input rate.
            assertThat(charges)
                    .usingRecursiveFieldByFieldElementComparator(BY_VALUE)
                    .containsExactly(
                            UnitCharge.builder().rate(audioClips).amount(700).billed(700).carved(700).capped(false)
                                    .cost(new BigDecimal("0.0007")).textCredit(new BigDecimal("0.00175")).build(),
                            UnitCharge.builder().rate(IMAGE_TOKENS).amount(600).billed(600).carved(300).capped(false)
                                    .cost(new BigDecimal("0.003")).textCredit(new BigDecimal("0.00075")).build());
            // 700 × $1/1M + 600 × $5/1M, no text left.
            assertThat(total(price, usage)).isEqualByComparingTo("0.0037");
        }

        @Test
        void theRateIsFlatAboveAPromptTierWhileTheTextIsCreditedAtTheTierRate() {
            // Above 200K the text rate doubles to $5/1M. 300K prompt, 100K images at a flat $8/1M:
            // 200K × $5/1M + 100K × $8/1M = 1.0 + 0.8.
            ModelPrice tiered = GPT_4O_LIKE.toBuilder()
                    .promptTiers(List.of(ModelPrice.PromptTier.builder()
                            .threshold(ModelPrice.TIER_THRESHOLD_200K)
                            .inputPrice(new BigDecimal("0.000005"))
                            .outputPrice(new BigDecimal("0.00002"))
                            .cacheCreationInputTokenPrice(BigDecimal.ZERO)
                            .cacheReadInputTokenPrice(BigDecimal.ZERO)
                            .build()))
                    .build();
            ModelPrice price = withRates(tiered, IMAGE_TOKENS.toBuilder().rate(new BigDecimal("8")).build());
            SpanUsage usage = spanUsage("openai", "prompt_tokens", 300_000, "completion_tokens", 0,
                    "image_input_tokens", 100_000);

            assertThat(total(price, usage)).isEqualByComparingTo("1.8");
        }

        @Test
        void aRateOfZeroCarvesAndBillsNothing() {
            ModelPrice price = withRates(GPT_4O_LIKE, IMAGE_TOKENS.toBuilder().rate(BigDecimal.ZERO).build());
            SpanUsage usage = spanUsage("openai", "prompt_tokens", 10_000, "completion_tokens", 0,
                    "image_input_tokens", 4_000);

            assertThat(total(price, usage)).isEqualByComparingTo("0.015");
        }

        @Test
        void aPriceThatBillsNoTokensBillsTheWholeAmount() {
            // A video model's calculator bills seconds, not tokens, so there's no text to take the tokens out of.
            ModelPrice video = ModelPrice.defaultBuilder()
                    .videoOutputPrice(new BigDecimal("0.10"))
                    .calculator(SpanCostCalculator.VIDEO_GENERATION_CALCULATOR)
                    .build();
            SpanUsage usage = spanUsage("openai", "prompt_tokens", 1_000, "video_duration_seconds", 8,
                    "image_input_tokens", 4_000);

            // 8 × $0.10 + 4,000 × $5/1M
            assertThat(total(withRates(video, IMAGE_TOKENS), usage)).isEqualByComparingTo("0.82");
        }
    }

    @Nested
    class PlainRates {

        @Test
        void aRateOnTopOfTokensAddsAmountTimesRateOverRatePer() {
            // $0.035 for text and images, plus 3 searches × $10/1K = $0.03.
            ModelPrice price = withRates(GPT_4O_LIKE, IMAGE_TOKENS, WEB_SEARCHES);
            SpanUsage usage = spanUsage("openai", "prompt_tokens", 10_000, "completion_tokens", 0,
                    "image_input_tokens", 4_000, "web_search_requests", 3);

            assertThat(total(price, usage)).isEqualByComparingTo("0.065");
        }

        @Test
        void aRateAddsToTheBuiltInVideoCalculator() {
            ModelPrice video = ModelPrice.defaultBuilder()
                    .videoOutputPrice(new BigDecimal("0.10"))
                    .calculator(SpanCostCalculator.VIDEO_GENERATION_CALCULATOR)
                    .build();
            SpanUsage usage = spanUsage("openai", "video_duration_seconds", 8, "web_search_requests", 3);

            assertThat(total(withRates(video, WEB_SEARCHES), usage)).isEqualByComparingTo("0.83");
        }

        @Test
        void aRatePerMinuteDoesNotThrowOnARepeatingDecimal() {
            // $0.10 per 60 seconds × 1 second = 0.001666…, rounded to 34 digits rather than failing the whole span.
            UnitRate perMinute = UnitRate.builder()
                    .fieldKey("audio_seconds")
                    .rate(new BigDecimal("0.10"))
                    .ratePer(60)
                    .partOf(UnitRatePartOf.NONE)
                    .build();
            SpanUsage usage = spanUsage(null, "audio_seconds", 1);

            assertThat(SpanCostCalculator.netUnitCost(withRates(ModelPrice.empty(), perMinute), usage))
                    .isEqualByComparingTo("0.001666666666666666666666666666666667");
            assertThat(SpanCostCalculator.netUnitCost(withRates(ModelPrice.empty(), perMinute),
                    spanUsage(null, "audio_seconds", 90))).isEqualByComparingTo("0.15");
        }

        @Test
        void aKeyMatchesBareOrUnderOriginalUsage() {
            ModelPrice price = withRates(ModelPrice.empty(), WEB_SEARCHES);

            assertThat(SpanCostCalculator.netUnitCost(price, spanUsage("openai", "prompt_tokens", 10,
                    "original_usage.prompt_tokens", 10, "original_usage.web_search_requests", 3)))
                    .isEqualByComparingTo("0.03");
            assertThat(SpanCostCalculator.netUnitCost(price, spanUsage("openai", "web_search_requests", 3)))
                    .isEqualByComparingTo("0.03");
        }

        @Test
        void aKeyTheSpanDoesNotCarryAddsNoCharge() {
            ModelPrice price = withRates(GPT_4O_LIKE, WEB_SEARCHES, IMAGE_TOKENS);
            SpanUsage usage = spanUsage("openai", "prompt_tokens", 1_000, "completion_tokens", 100);

            assertThat(SpanCostCalculator.unitCharges(price, usage)).isEmpty();
            assertThat(total(price, usage)).isEqualByComparingTo(textCost(GPT_4O_LIKE, usage));
        }

        @Test
        void aPriceWithoutUnitRatesAddsNothing() {
            SpanUsage usage = spanUsage("openai", "prompt_tokens", 1_000, "web_search_requests", 3);

            assertThat(SpanCostCalculator.unitCharges(GPT_4O_LIKE, usage)).isEmpty();
            assertThat(SpanCostCalculator.netUnitCost(GPT_4O_LIKE, usage)).isZero();
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource
        void anInvalidRateIsRejected(String description, UnitRate.UnitRateBuilder rate, String message) {
            assertThatThrownBy(rate::build)
                    .isExactlyInstanceOf(IllegalArgumentException.class)
                    .hasMessage(message);
        }

        static Stream<Arguments> anInvalidRateIsRejected() {
            return Stream.of(
                    Arguments.of("rate per 0", WEB_SEARCHES.toBuilder().ratePer(0),
                            "A unit rate is quoted per one or more units: 'web_search_requests'"),
                    Arguments.of("negative rate", WEB_SEARCHES.toBuilder().rate(new BigDecimal("-1")),
                            "A unit rate can't be negative: 'web_search_requests'"),
                    Arguments.of("blank key", WEB_SEARCHES.toBuilder().fieldKey(" "),
                            "A unit rate needs a usage key"));
        }

        @Test
        void twoRatesOnOneKeyAreRejected() {
            // Both would bill: 3 searches would cost $0.06, and a carve-out would take its tokens twice.
            UnitRate otherSearchRate = WEB_SEARCHES.toBuilder().rate(new BigDecimal("5")).build();

            assertThatThrownBy(() -> withRates(GPT_4O_LIKE, WEB_SEARCHES, otherSearchRate))
                    .isExactlyInstanceOf(IllegalArgumentException.class)
                    .hasMessage("Two unit rates bill the same usage key: 'web_search_requests'");
        }

        private static BigDecimal textCost(ModelPrice price, SpanUsage usage) {
            return SpanCostCalculator.textGenerationCost(price, usage);
        }
    }

    /**
     * Every model of the shipped price files, under every usage variant the formats read: carving every text token out
     * at a rate of 0 must leave a cost between 0 and the cost without the carve-out. A carve-out side larger than what
     * the format bills at the text rate would push the cost below what the other buckets cost, and fail here.
     */
    @Nested
    class EveryPriceFileModel {

        private static final int EVERYTHING = 1_000_000_000;

        private static List<ModelPrice> builtInPrices() {
            return ModelPriceTable.readModelCosts().entrySet().stream()
                    .map(entry -> ModelPriceTable.buildModelPrice(entry.getKey(), entry.getValue()))
                    .filter(Objects::nonNull)
                    .toList();
        }

        // An organization's row is merged over the built-in price and keeps every rate it doesn't set, so a built-in
        // unit rate would still bill under a row that makes the model free.
        @Test
        void noneCarriesAUnitRate() {
            assertThat(builtInPrices()).isNotEmpty().noneMatch(ModelPrice::hasUnitRates);
        }

        @Test
        void carvingEveryTextTokenOutForFreeNeverGoesNegative() {
            UnitRate allInput = UnitRate.builder().fieldKey("carve_all_input").rate(BigDecimal.ZERO).ratePer(1)
                    .partOf(UnitRatePartOf.INPUT).build();
            UnitRate allOutput = allInput.toBuilder().fieldKey("carve_all_output").partOf(UnitRatePartOf.OUTPUT)
                    .build();
            List<ModelPrice> prices = builtInPrices();
            List<UsageCases.UsageCase> cases = UsageCases.all().toList();
            var failures = new ArrayList<String>();
            int checked = 0;
            for (ModelPrice price : prices) {
                ModelPrice carved = withRates(price, allInput, allOutput);
                for (UsageCases.UsageCase usageCase : cases) {
                    var usage = new HashMap<>(usageCase.usage());
                    usage.put("carve_all_input", EVERYTHING);
                    usage.put("carve_all_output", EVERYTHING);
                    SpanUsage spanUsage = SpanUsageFactory.create(usageCase.provider(), Map.copyOf(usage));
                    BigDecimal before = price.calculator().apply(price, spanUsage);
                    BigDecimal after = total(carved, spanUsage);
                    checked++;
                    if (after.signum() < 0 || after.compareTo(before) > 0) {
                        failures.add(usageCase.description() + ": " + before + " -> " + after);
                    }
                }
            }
            assertThat(checked).isGreaterThan(1_000);
            assertThat(failures).isEmpty();
        }
    }
}
