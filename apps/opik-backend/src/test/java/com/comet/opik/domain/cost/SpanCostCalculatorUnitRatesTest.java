package com.comet.opik.domain.cost;

import com.comet.opik.domain.token_usage.SpanUsageFactory;
import com.comet.opik.domain.token_usage.model.SpanUsage;
import org.assertj.core.api.recursive.comparison.RecursiveComparisonConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;

import java.math.BigDecimal;
import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;

import static com.comet.opik.domain.token_usage.UsageCases.usage;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SpanCostCalculatorUnitRatesTest {

    // BigDecimals compare by value, so 0.020 equals 0.02.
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
            .build();

    private static final UnitRate WEB_SEARCHES = UnitRate.builder()
            .fieldKey("web_search_requests")
            .rate(new BigDecimal("10"))
            .ratePer(1_000)
            .build();

    private static final UnitRate GATEWAY_REQUESTS = UnitRate.builder()
            .fieldKey("gateway_requests")
            .rate(new BigDecimal("0.001"))
            .ratePer(1)
            .build();

    private static SpanUsage spanUsage(String provider, Object... keysAndValues) {
        return SpanUsageFactory.create(provider, usage(keysAndValues));
    }

    private static BigDecimal total(ModelPrice price, SpanUsage usage) {
        return price.calculator().apply(price, usage).add(SpanCostCalculator.unitRatesCost(price, usage));
    }

    private static ModelPrice withRates(ModelPrice price, UnitRate... rates) {
        return price.toBuilder().unitRates(List.of(rates)).build();
    }

    // 10,000 × $2.50/1M for the prompt, plus 4,000 × $5/1M for the image tokens counted inside it: $0.025 + $0.020,
    // whichever format the usage came in.
    @ParameterizedTest(name = "{0}")
    @MethodSource
    void aTokenRateBillsOnTopOfTheTokensThatCountIt(String description, SpanUsage usage) {
        assertThat(total(withRates(GPT_4O_LIKE, IMAGE_TOKENS), usage)).isEqualByComparingTo("0.045");
    }

    static Stream<Arguments> aTokenRateBillsOnTopOfTheTokensThatCountIt() {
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
    void eachRateAddsAmountTimesRateOverRatePer() {
        // $0.045 for the prompt and images, plus 3 searches × $10/1K = $0.03.
        ModelPrice price = withRates(GPT_4O_LIKE, WEB_SEARCHES, IMAGE_TOKENS);
        SpanUsage usage = spanUsage("openai", "prompt_tokens", 10_000, "completion_tokens", 0,
                "image_input_tokens", 4_000, "web_search_requests", 3);

        assertThat(SpanCostCalculator.unitCharges(price, usage))
                .usingRecursiveFieldByFieldElementComparator(BY_VALUE)
                .containsExactly(
                        UnitCharge.builder().rate(IMAGE_TOKENS).amount(4_000).cost(new BigDecimal("0.02")).build(),
                        UnitCharge.builder().rate(WEB_SEARCHES).amount(3).cost(new BigDecimal("0.03")).build());
        assertThat(total(price, usage)).isEqualByComparingTo("0.075");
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
                .build();
        SpanUsage usage = spanUsage(null, "audio_seconds", 1);

        assertThat(SpanCostCalculator.unitRatesCost(withRates(ModelPrice.empty(), perMinute), usage))
                .isEqualByComparingTo("0.001666666666666666666666666666666667");
        assertThat(SpanCostCalculator.unitRatesCost(withRates(ModelPrice.empty(), perMinute),
                spanUsage(null, "audio_seconds", 90))).isEqualByComparingTo("0.15");
    }

    @Test
    void aKeyMatchesBareOrUnderOriginalUsage() {
        ModelPrice price = withRates(ModelPrice.empty(), WEB_SEARCHES);

        assertThat(SpanCostCalculator.unitRatesCost(price, spanUsage("openai", "prompt_tokens", 10,
                "original_usage.prompt_tokens", 10, "original_usage.web_search_requests", 3)))
                .isEqualByComparingTo("0.03");
        assertThat(SpanCostCalculator.unitRatesCost(price, spanUsage("openai", "web_search_requests", 3)))
                .isEqualByComparingTo("0.03");
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource
    void aKeyMatchesInAnySpelling(String description, SpanUsage usage, String expectedCost) {
        ModelPrice price = withRates(ModelPrice.empty(), WEB_SEARCHES);

        assertThat(SpanCostCalculator.unitRatesCost(price, usage)).isEqualByComparingTo(expectedCost);
    }

    static Stream<Arguments> aKeyMatchesInAnySpelling() {
        return Stream.of(
                Arguments.of("another case", spanUsage("openai", "Web_Search_Requests", 3), "0.03"),
                Arguments.of("another case under original_usage", spanUsage("openai", "prompt_tokens", 10,
                        "original_usage.prompt_tokens", 10, "original_usage.WEB_SEARCH_REQUESTS", 4), "0.04"),
                Arguments.of("camelCase", spanUsage("openai", "webSearchRequests", 3), "0.03"),
                Arguments.of("dashes", spanUsage("openai", "web-search-requests", 3), "0.03"),
                Arguments.of("the exact key wins", spanUsage("openai", "WEB_SEARCH_REQUESTS", 5,
                        "web_search_requests", 3), "0.03"),
                Arguments.of("the exact key next to original_usage wins", spanUsage("openai", "prompt_tokens", 10,
                        "web_search_requests", 3, "original_usage.prompt_tokens", 10,
                        "original_usage.Web_Search_Requests", 4), "0.03"),
                Arguments.of("several spellings: the first in sorted order, not their sum", spanUsage("openai",
                        "Web_Search_Requests", 7, "WEB_SEARCH_REQUESTS", 5, "webSearchRequests", 9), "0.05"),
                Arguments.of("no word boundary: another name, as for token keys",
                        spanUsage("openai", "websearchrequests", 3), "0"));
    }

    // 1,000 × $2/1M in + 100 × $8/1M out = $0.0028, plus 2 requests × $0.001.
    @ParameterizedTest(name = "{0}")
    @MethodSource
    void aRequestRateBillsTheKeyHoweverItIsSpelled(String description, SpanUsage usage, String expectedCost) {
        ModelPrice price = ModelPrice.defaultBuilder()
                .inputPrice(new BigDecimal("0.000002"))
                .outputPrice(new BigDecimal("0.000008"))
                .calculator(SpanCostCalculator::textGenerationCost)
                .unitRates(List.of(GATEWAY_REQUESTS))
                .build();

        assertThat(total(price, usage)).isEqualByComparingTo(expectedCost);
    }

    static Stream<Arguments> aRequestRateBillsTheKeyHoweverItIsSpelled() {
        return Stream.of(
                Arguments.of("gateway_requests", requestUsage("gateway_requests"), "0.0048"),
                Arguments.of("Gateway_Requests", requestUsage("Gateway_Requests"), "0.0048"),
                Arguments.of("original_usage.gateway_requests", spanUsage("openai", "prompt_tokens", 1_000,
                        "completion_tokens", 100, "original_usage.prompt_tokens", 1_000,
                        "original_usage.completion_tokens", 100, "original_usage.gateway_requests", 2), "0.0048"),
                Arguments.of("gateway-requests", requestUsage("gateway-requests"), "0.0048"),
                Arguments.of("gatewayRequests", requestUsage("gatewayRequests"), "0.0048"),
                Arguments.of("GATEWAY-REQUESTS", requestUsage("GATEWAY-REQUESTS"), "0.0048"),
                Arguments.of("another key", requestUsage("gateway_request"), "0.0028"),
                Arguments.of("no key", spanUsage("openai", "prompt_tokens", 1_000, "completion_tokens", 100),
                        "0.0028"));
    }

    private static SpanUsage requestUsage(String requestsKey) {
        return spanUsage("openai", "prompt_tokens", 1_000, "completion_tokens", 100, requestsKey, 2);
    }

    @Test
    void twoRatesWhoseKeysNormalizeToOneNameBillItOnce() {
        UnitRate camelCase = GATEWAY_REQUESTS.toBuilder().fieldKey("gatewayRequests").rate(new BigDecimal("0.005"))
                .build();
        ModelPrice price = withRates(ModelPrice.empty(), GATEWAY_REQUESTS, camelCase);

        assertThat(SpanCostCalculator.unitCharges(price, spanUsage("openai", "gateway_requests", 2)))
                .extracting(charge -> charge.rate().fieldKey())
                .containsExactly("gatewayRequests");
    }

    @ParameterizedTest
    @CsvSource({"Video_Duration_Seconds, Input_Characters", "videoDurationSeconds, inputCharacters",
            "video-duration-seconds, input-characters"})
    void aBuiltInPerUnitKeyMatchesInAnySpelling(String durationKey, String charactersKey) {
        ModelPrice video = ModelPrice.defaultBuilder()
                .videoOutputPrice(new BigDecimal("0.10"))
                .calculator(SpanCostCalculator.VIDEO_GENERATION_CALCULATOR)
                .build();
        ModelPrice speech = ModelPrice.defaultBuilder()
                .audioInputCharacterPrice(new BigDecimal("0.000015"))
                .calculator(SpanCostCalculator.AUDIO_SPEECH_CALCULATOR)
                .build();

        assertThat(total(video, spanUsage("openai", durationKey, 8))).isEqualByComparingTo("0.8");
        assertThat(total(speech, spanUsage("openai", charactersKey, 1_000))).isEqualByComparingTo("0.015");
    }

    @Test
    void aKeyTheSpanDoesNotCarryAddsNoCharge() {
        ModelPrice price = withRates(GPT_4O_LIKE, WEB_SEARCHES, IMAGE_TOKENS);
        SpanUsage usage = spanUsage("openai", "prompt_tokens", 1_000, "completion_tokens", 100);

        assertThat(SpanCostCalculator.unitCharges(price, usage)).isEmpty();
        assertThat(total(price, usage)).isEqualByComparingTo(SpanCostCalculator.textGenerationCost(GPT_4O_LIKE, usage));
    }

    @Test
    void aRateOfZeroAddsNothing() {
        ModelPrice price = withRates(GPT_4O_LIKE, IMAGE_TOKENS.toBuilder().rate(BigDecimal.ZERO).build());
        SpanUsage usage = spanUsage("openai", "prompt_tokens", 10_000, "completion_tokens", 0,
                "image_input_tokens", 4_000);

        assertThat(total(price, usage)).isEqualByComparingTo("0.025");
    }

    @Test
    void aPriceWithoutUnitRatesAddsNothing() {
        SpanUsage usage = spanUsage("openai", "prompt_tokens", 1_000, "web_search_requests", 3);

        assertThat(SpanCostCalculator.unitCharges(GPT_4O_LIKE, usage)).isEmpty();
        assertThat(SpanCostCalculator.unitRatesCost(GPT_4O_LIKE, usage)).isZero();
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
        // Both would bill: 3 searches would cost $0.06.
        UnitRate otherSearchRate = WEB_SEARCHES.toBuilder().rate(new BigDecimal("5")).build();

        assertThatThrownBy(() -> withRates(GPT_4O_LIKE, WEB_SEARCHES, otherSearchRate))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("Two unit rates bill the same usage key: 'web_search_requests'");
    }

    // An organization's row is merged over the built-in price and keeps every rate it doesn't set, so a built-in unit
    // rate would still bill under a row that makes the model free.
    @Test
    void noBuiltInPriceCarriesAUnitRate() {
        List<ModelPrice> builtInPrices = ModelPriceTable.readModelCosts().entrySet().stream()
                .map(entry -> ModelPriceTable.buildModelPrice(entry.getKey(), entry.getValue()))
                .filter(Objects::nonNull)
                .toList();

        assertThat(builtInPrices).isNotEmpty().noneMatch(ModelPrice::hasUnitRates);
    }
}
