package com.comet.opik.domain.cost;

import com.comet.opik.domain.IdGenerator;
import com.comet.opik.domain.TestIdGeneratorFactory;
import com.comet.opik.domain.cost.CustomModelPriceValidator.Code;
import com.comet.opik.domain.cost.CustomModelPriceValidator.Problem;
import com.comet.opik.utils.JsonUtils;
import com.fasterxml.jackson.databind.JsonNode;
import org.apache.commons.lang3.RandomStringUtils;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

class PricedFieldChecksTest {

    private static final String MODEL = "team-"
            + RandomStringUtils.secure().nextAlphanumeric(10).toLowerCase(Locale.ROOT);

    private static JsonNode node(Object... keysAndValues) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i < keysAndValues.length; i += 2) {
            map.put((String) keysAndValues[i], keysAndValues[i + 1]);
        }
        return JsonUtils.getMapper().valueToTree(map);
    }

    private static JsonNode rate(String fieldKey, Object rate) {
        return node("field_key", fieldKey, "rate", rate);
    }

    private static JsonNode fixedRow(Object customRates) {
        return node("model", MODEL, "provider", "openai", "kind", "fixed", "custom_rates", customRates);
    }

    private static JsonNode field(String fieldKey, String unit) {
        return node("field_key", fieldKey, "label", "Label of " + fieldKey, "unit", unit);
    }

    private static List<Code> errorCodes(CustomModelPriceValidator.Result result) {
        return result.errors().stream().map(Problem::code).toList();
    }

    @Nested
    class Fields {

        @Test
        void validFieldIsSavedWithItsDefaults() {
            var result = CustomModelPriceValidator.validate(List.of(),
                    List.of(node("field_key", "original_usage.web_search_requests", "label", " Web searches ",
                            "unit", "Request", "rate_per", 1000)),
                    true);

            assertThat(result.errors()).isEmpty();
            assertThat(result.fields()).containsExactly(ModelPriceField.builder()
                    .fieldKey("web_search_requests")
                    .label("Web searches")
                    .category(PricedFieldCategory.OTHER)
                    .unit(PricedFieldUnit.REQUEST)
                    .ratePer(1000)
                    .build());
        }

        @Test
        void absentFieldsLeaveTheSavedOnes() {
            var result = CustomModelPriceValidator.validate(List.of(), null, true);

            assertThat(result.errors()).isEmpty();
            assertThat(result.fields()).isNull();
        }

        @ParameterizedTest
        @ValueSource(strings = {"input_tokens", "promptTokens", "gen_ai.usage.input_tokens",
                "llm.token_count.completion_tokens", "promptTokensDetails.cachedTokens",
                "completion_tokens_details.reasoning_tokens", "audio_input_tokens", "video_duration_seconds",
                "cache_creation.ephemeral_1h_input_tokens", "cacheCreation.ephemeral_5m_input_tokens",
                "cache_creation_token_details.ephemeral_1h_input_tokens",
                "prompt_tokens_details.cache_creation_token_details.ephemeral_5m_input_tokens",
                "cache_details.1h.input_tokens", "cache_details.5m.input_tokens", "iterations",
                "iterations.0.input_tokens", "iterations.3.cache_creation_input_tokens", "prompt", "completion",
                "total"})
        void keyAlreadyBilledIsReserved(String key) {
            var result = CustomModelPriceValidator.validate(List.of(), List.of(field(key, "token")), true);

            assertThat(errorCodes(result)).containsExactly(Code.RESERVED_KEY);
            assertThat(result.fields()).isNull();
        }

        @ParameterizedTest
        @ValueSource(strings = {"", "web searches", "a..b", ".a", "a.", "web/search", "émoji"})
        void malformedKeyIsRejected(String key) {
            var result = CustomModelPriceValidator.validate(List.of(), List.of(field(key, "request")), true);

            assertThat(errorCodes(result)).containsExactly(Code.INVALID_FIELD_KEY);
        }

        @Test
        void partOfIsRefusedLikeAnyUnknownProperty() {
            var result = CustomModelPriceValidator.validate(List.of(),
                    List.of(node("field_key", "image_input_tokens", "label", "Images", "unit", "token", "part_of",
                            "input")),
                    true);

            assertThat(result.errors()).containsExactly(Problem.builder()
                    .field("fields[0].part_of")
                    .code(Code.UNKNOWN_FIELD)
                    .message("Unknown field 'fields[0].part_of'")
                    .build());
            assertThat(result.fields()).isNull();
        }

        @Test
        void eachProblemOfAFieldIsReported() {
            var result = CustomModelPriceValidator.validate(List.of(),
                    List.of(node("field_key", "frames", "category", "sound", "unit", "litre", "rate_per", 0,
                            "colour", "red")),
                    true);

            assertThat(errorCodes(result)).containsExactlyInAnyOrder(Code.UNKNOWN_FIELD, Code.MISSING_LABEL,
                    Code.UNKNOWN_CATEGORY, Code.UNKNOWN_UNIT, Code.INVALID_RATE_PER);
        }

        @Test
        void nestedOriginalUsagePrefixesAreAllDropped() {
            var result = CustomModelPriceValidator.validate(List.of(),
                    List.of(field("original_usage.original_usage.web_search_requests", "request")),
                    true);

            assertThat(result.errors()).isEmpty();
            assertThat(result.fields()).extracting(ModelPriceField::fieldKey)
                    .containsExactly("web_search_requests");
        }

        @Test
        void sameKeyTwiceIsADuplicate() {
            var result = CustomModelPriceValidator.validate(List.of(),
                    List.of(field("web_search_requests", "request"),
                            field("original_usage.web_search_requests", "request")),
                    true);

            assertThat(result.errors()).extracting(Problem::field, Problem::code)
                    .containsExactly(org.assertj.core.groups.Tuple.tuple("fields[1].field_key",
                            Code.DUPLICATE_FIELD));
        }

        @Test
        void keysThatDifferOnlyByCaseAreADuplicate() {
            var result = CustomModelPriceValidator.validate(List.of(),
                    List.of(field("web_search_requests", "request"), field("Web_Search_Requests", "request")),
                    true);

            assertThat(result.errors()).extracting(Problem::field, Problem::code, Problem::message)
                    .containsExactly(org.assertj.core.groups.Tuple.tuple("fields[1].field_key",
                            Code.DUPLICATE_FIELD, "Another field already reads 'web_search_requests'"));
        }

        @ParameterizedTest
        @ValueSource(strings = {"gatewayRequests", "GatewayRequests", "GATEWAY_REQUESTS",
                "gen_ai.usage.gateway_requests"})
        void keysThatNormalizeToOneNameAreADuplicate(String otherSpelling) {
            var result = CustomModelPriceValidator.validate(List.of(),
                    List.of(field("gateway_requests", "request"), field(otherSpelling, "request")),
                    true);

            assertThat(result.errors()).extracting(Problem::field, Problem::code, Problem::message)
                    .containsExactly(org.assertj.core.groups.Tuple.tuple("fields[1].field_key",
                            Code.DUPLICATE_FIELD, "Another field already reads 'gateway_requests'"));
            assertThat(result.fields()).isNull();
        }

        @Test
        void keysThatNormalizeToDifferentNamesAreBothSaved() {
            var result = CustomModelPriceValidator.validate(List.of(),
                    List.of(field("gateway_requests", "request"), field("gateway_request", "request")),
                    true);

            assertThat(result.errors()).isEmpty();
            assertThat(result.fields()).extracting(ModelPriceField::fieldKey)
                    .containsExactly("gateway_requests", "gateway_request");
        }

        @Test
        void moreThanTheLimitIsRejectedWithoutCheckingEach() {
            var fields = IntStream.rangeClosed(0, PricedFieldChecks.MAX_FIELDS)
                    .mapToObj(i -> field("field_" + i, "unit"))
                    .toList();

            var result = CustomModelPriceValidator.validate(List.of(), fields, true);

            assertThat(errorCodes(result)).containsExactly(Code.TOO_MANY_FIELDS);
        }

        @Test
        void fieldsAreRejectedWhileCustomRatesAreOff() {
            var result = CustomModelPriceValidator.validate(List.of(), List.of(field("frames", "frame")), false);

            assertThat(errorCodes(result)).containsExactly(Code.CUSTOM_RATES_DISABLED);
        }
    }

    @Nested
    class RowRates {

        @Test
        void fixedRowWithOnlyCustomRatesIsSaved() {
            var result = CustomModelPriceValidator.validate(
                    List.of(fixedRow(List.of(rate("original_usage.video_duration_seconds", "0.35"),
                            rate("audio_input_tokens", 40)))),
                    null, true);

            assertThat(result.errors()).isEmpty();
            var draft = result.rows().getFirst();
            assertThat(draft.customRatesOmitted()).isFalse();
            assertThat(draft.price().customRates()).usingRecursiveFieldByFieldElementComparator()
                    .containsExactly(
                            CustomRate.builder().fieldKey("audio_input_tokens").rate(new BigDecimal("40")).build(),
                            CustomRate.builder().fieldKey("video_duration_seconds").rate(new BigDecimal("0.35"))
                                    .build());
        }

        @Test
        void rowWithoutCustomRatesIsMarkedOmitted() {
            var result = CustomModelPriceValidator.validate(
                    List.of(node("model", MODEL, "provider", "openai", "kind", "fixed", "input_price", "1")), null,
                    true);

            assertThat(result.rows().getFirst().customRatesOmitted()).isTrue();
        }

        @Test
        void rowSentWithoutRatesOrAPriceIsLeftForTheSavedRatesCheck() {
            var omitted = node("model", MODEL, "provider", "openai", "kind", "fixed");
            var emptyWhileOff = node("model", MODEL, "provider", "openai", "kind", "fixed", "custom_rates", List.of());

            assertThat(CustomModelPriceValidator.validate(List.of(omitted), null, true).errors()).isEmpty();
            assertThat(CustomModelPriceValidator.validate(List.of(omitted), null, false).errors()).isEmpty();
            assertThat(CustomModelPriceValidator.validate(List.of(emptyWhileOff), null, false).errors()).isEmpty();
            assertThat(errorCodes(CustomModelPriceValidator.validate(List.of(emptyWhileOff), null, true)))
                    .containsExactly(Code.NO_PRICE);
        }

        @ParameterizedTest
        @CsvSource({
                "anthropic, reasoning_tokens, reasoning tokens",
                "bedrock, audio_input_tokens, audio input tokens",
                "gemini, audio_output_tokens, audio output tokens"})
        void aRateOnASliceTheProviderNeverReportsIsWarned(String provider, String key, String words) {
            var result = CustomModelPriceValidator.validate(
                    List.of(node("model", MODEL, "provider", provider, "kind", "fixed", "input_price", "1",
                            "custom_rates", List.of(rate(key, "5")))),
                    null, true);

            assertThat(result.errors()).isEmpty();
            assertThat(result.warnings()).filteredOn(problem -> problem.code() == Code.RATE_NEVER_BILLS)
                    .extracting(Problem::message)
                    .containsExactly("'%s' usage doesn't report %s on their own, so this rate bills nothing"
                            .formatted(provider, words));
        }

        @ParameterizedTest
        @CsvSource({"openai, audio_input_tokens", "gemini, reasoning_tokens", "'', reasoning_tokens"})
        void aRateOnASliceTheProviderReportsIsNotWarned(String provider, String key) {
            var result = CustomModelPriceValidator.validate(
                    List.of(node("model", MODEL, "provider", provider, "kind", "fixed", "input_price", "1",
                            "custom_rates", List.of(rate(key, "5")))),
                    null, true);

            assertThat(result.warnings()).extracting(Problem::code).doesNotContain(Code.RATE_NEVER_BILLS);
        }

        @Test
        void emptyCustomRatesClearsThem() {
            var result = CustomModelPriceValidator.validate(
                    List.of(node("model", MODEL, "provider", "openai", "kind", "fixed", "input_price", "1",
                            "custom_rates", List.of())),
                    null, true);

            assertThat(result.rows().getFirst().customRatesOmitted()).isFalse();
            assertThat(result.rows().getFirst().price().customRates()).isEmpty();
        }

        @Test
        void eachBadRateIsReported() {
            var result = CustomModelPriceValidator.validate(
                    List.of(fixedRow(List.of(rate("frames", "-1"), rate("frames_b", "0.12345678901"),
                            rate("frames_c", "abc"), rate("frames_d", "0.1"), rate("frames_d", "0.2")))),
                    null, true);

            assertThat(errorCodes(result)).containsExactly(Code.NEGATIVE_PRICE, Code.TOO_MANY_DECIMALS,
                    Code.NOT_A_NUMBER, Code.DUPLICATE_FIELD);
        }

        @Test
        void zeroRateOnAudioOrReasoningTokensIsRejectedBeforeTheSavedRowsAreRead() {
            var result = CustomModelPriceValidator.validate(
                    List.of(fixedRow(List.of(rate("audio_input_tokens", "0"), rate("reasoning_tokens", 0),
                            rate("video_duration_seconds", "0"), rate("web_search_requests", "0")))),
                    null, true);

            var message = "%s must be above 0 for '%s'. Leave the rate out to keep the built-in price";
            assertThat(result.errors()).containsExactly(
                    Problem.builder()
                            .row(0)
                            .field("custom_rates[0].rate")
                            .code(Code.RATE_NOT_POSITIVE)
                            .message(message.formatted("custom_rates[0].rate", "audio_input_tokens"))
                            .build(),
                    Problem.builder()
                            .row(0)
                            .field("custom_rates[1].rate")
                            .code(Code.RATE_NOT_POSITIVE)
                            .message(message.formatted("custom_rates[1].rate", "reasoning_tokens"))
                            .build());
        }

        @Test
        void moreRatesThanTheLimitAreRejected() {
            var rates = IntStream.rangeClosed(0, PricedFieldChecks.MAX_RATES_PER_ROW)
                    .mapToObj(i -> rate("field_" + i, 1))
                    .toList();

            var result = CustomModelPriceValidator.validate(List.of(fixedRow(rates)), null, true);

            assertThat(errorCodes(result)).containsExactly(Code.TOO_MANY_RATES);
        }

        @Test
        void aliasRowCantSetRates() {
            var result = CustomModelPriceValidator.validate(
                    List.of(node("model", MODEL, "provider", "openai", "kind", "alias", "alias_of",
                            Map.of("model", "gpt-5-mini"), "custom_rates", List.of(rate("frames", 1)))),
                    null, true);

            assertThat(errorCodes(result)).containsExactly(Code.FIELD_NOT_FOR_KIND);
        }

        @Test
        void ratesAreRejectedWhileCustomRatesAreOff() {
            var result = CustomModelPriceValidator.validate(List.of(fixedRow(List.of(rate("frames", 1)))), null,
                    false);

            assertThat(errorCodes(result)).contains(Code.CUSTOM_RATES_DISABLED);
        }

        @Test
        void emptyRatesKeepTheSavedOnesWhileCustomRatesAreOff() {
            var result = CustomModelPriceValidator.validate(
                    List.of(node("model", MODEL, "provider", "openai", "kind", "fixed", "input_price", "1",
                            "custom_rates", List.of())),
                    null, false);

            assertThat(result.errors()).isEmpty();
            assertThat(result.rows().getFirst().customRatesOmitted()).isTrue();
        }

        @Test
        void rowOnAPerUnitModelThatOnlySetsRatesGetsNoPerUnitWarning() {
            var result = CustomModelPriceValidator.validate(
                    List.of(node("model", "sora-2", "provider", "openai", "kind", "fixed", "custom_rates",
                            List.of(rate("video_duration_seconds", "0.35")))),
                    null, true);

            assertThat(result.errors()).isEmpty();
            assertThat(result.warnings()).extracting(Problem::code).doesNotContain(Code.PRICED_PER_UNIT);
        }
    }

    @Nested
    class SavedRowsUnderTheLock {

        private static ModelPriceField pricedField(String key) {
            return ModelPriceField.builder()
                    .fieldKey(key)
                    .label(key)
                    .category(PricedFieldCategory.OTHER)
                    .unit(PricedFieldUnit.REQUEST)
                    .ratePer(1)
                    .build();
        }

        private static ModelPriceDraft draft(String model, String... keys) {
            return ModelPriceDraft.builder()
                    .price(CustomModelPrice.builder()
                            .modelName(model)
                            .provider("openai")
                            .kind(CustomModelPrice.Kind.FIXED)
                            .inputPerMillion(BigDecimal.ONE)
                            .customRates(java.util.Arrays.stream(keys)
                                    .map(key -> CustomRate.builder().fieldKey(key).rate(BigDecimal.ONE).build())
                                    .toList())
                            .build())
                    .build();
        }

        @Test
        void builtInAndRemainingFieldsPass() {
            var problems = CustomModelPriceValidator.checkSavedRows(
                    List.of(draft("a", "audio_input_tokens", "web_search_requests")),
                    List.of(pricedField("web_search_requests")), List.of());

            assertThat(problems).isEmpty();
        }

        @Test
        void fieldThisSaveRemovesIsReportedOnceWithItsRows() {
            var problems = CustomModelPriceValidator.checkSavedRows(
                    List.of(draft("b-model", "web_search_requests"), draft("a-model"),
                            draft("a-model-2", "web_search_requests")),
                    List.of(), List.of(pricedField("web_search_requests")));

            assertThat(problems).containsExactly(Problem.builder()
                    .field("fields")
                    .code(Code.RATE_FIELD_IN_USE)
                    .message("'web_search_requests' is still rated on rows 1, 3 (a-model-2, b-model): remove those"
                            + " rates in the same save")
                    .build());
        }

        @Test
        void unknownKeyIsReportedOnItsRow() {
            var problems = CustomModelPriceValidator.checkSavedRows(
                    List.of(draft("a"), draft("b", "frames")), null, List.of());

            assertThat(problems).containsExactly(Problem.builder()
                    .row(1)
                    .field("custom_rates")
                    .code(Code.UNKNOWN_RATE_FIELD)
                    .message("No field reads 'frames': add it to fields, or remove this rate")
                    .build());
        }

        @Test
        void fixedRowLeftWithNeitherPriceNorRateIsRefused() {
            var unpriced = ModelPriceDraft.builder()
                    .price(CustomModelPrice.builder()
                            .modelName("a")
                            .provider("openai")
                            .kind(CustomModelPrice.Kind.FIXED)
                            .build())
                    .build();
            var rateOnly = draft("b", "audio_input_tokens");
            rateOnly = rateOnly.toBuilder().price(rateOnly.price().toBuilder().inputPerMillion(null).build()).build();

            var problems = CustomModelPriceValidator.checkSavedRows(List.of(unpriced, rateOnly), null, List.of());

            assertThat(problems).containsExactly(Problem.builder()
                    .row(0)
                    .code(Code.NO_PRICE)
                    .message("A fixed row needs at least one price or custom rate")
                    .build());
        }

        @ParameterizedTest
        @MethodSource
        void changingHowARatedFieldPricesIsRefused(ModelPriceField changed, String properties) {
            var stored = pricedField("web_search_requests");

            var problems = CustomModelPriceValidator.checkSavedRows(
                    List.of(draft("b-model", "web_search_requests"), draft("a-model"),
                            draft("a-model-2", "web_search_requests")),
                    List.of(pricedField("frames"), changed), List.of(stored, pricedField("frames")));

            assertThat(problems).containsExactly(Problem.builder()
                    .field("fields[1]")
                    .code(Code.RATED_FIELD_CHANGED)
                    .message("'web_search_requests' is rated on rows 1, 3 (a-model-2, b-model), so changing its %s"
                            .formatted(properties)
                            + " would reprice them: remove those rates in the same save, or add a new field")
                    .build());
        }

        static Stream<Arguments> changingHowARatedFieldPricesIsRefused() {
            var stored = pricedField("web_search_requests");
            return Stream.of(
                    Arguments.of(stored.toBuilder().ratePer(1000).build(), "rate_per"),
                    Arguments.of(stored.toBuilder().unit(PricedFieldUnit.TOKEN).build(), "unit"),
                    Arguments.of(stored.toBuilder().unit(PricedFieldUnit.TOKEN).ratePer(1_000_000).build(),
                            "rate_per, unit"));
        }

        @Test
        void describingARatedFieldOrRequotingAnUnratedOnePasses() {
            var rated = pricedField("web_search_requests");
            var unrated = pricedField("frames");

            var problems = CustomModelPriceValidator.checkSavedRows(
                    List.of(draft("a", "web_search_requests")),
                    List.of(rated.toBuilder().label("Searches").category(PricedFieldCategory.REQUEST)
                            .note("Per call").build(), unrated.toBuilder().ratePer(1000).build()),
                    List.of(rated, unrated));

            assertThat(problems).isEmpty();
        }
    }

    @Nested
    class NewZeroRates {

        private static final IdGenerator ID_GENERATOR = TestIdGeneratorFactory.create();

        private static ModelPriceRow saved(String model, String provider, String fieldKey, String rate) {
            return ModelPriceRow.builder()
                    .id(ID_GENERATOR.generateId())
                    .price(CustomModelPrice.builder()
                            .modelName(model)
                            .provider(provider)
                            .kind(CustomModelPrice.Kind.FIXED)
                            .inputPerMillion(BigDecimal.ONE)
                            .customRates(List.of(CustomRate.builder().fieldKey(fieldKey).rate(new BigDecimal(rate))
                                    .build()))
                            .build())
                    .createdAt(Instant.now())
                    .createdBy(RandomStringUtils.secure().nextAlphanumeric(10))
                    .lastUpdatedAt(Instant.now())
                    .lastUpdatedBy(RandomStringUtils.secure().nextAlphanumeric(10))
                    .build();
        }

        private static JsonNode row(String model, String provider, Object customRates) {
            var row = new LinkedHashMap<String, Object>();
            row.put("model", model);
            row.put("provider", provider);
            row.put("kind", "fixed");
            row.put("input_price", "1");
            if (customRates != null) {
                row.put("custom_rates", customRates);
            }
            return JsonUtils.getMapper().valueToTree(row);
        }

        // As the store runs it: the sent rows validated, then their omitted rates restored from the saved rows.
        private static List<Problem> check(List<JsonNode> sentRows, List<ModelPriceRow> stored) {
            var result = CustomModelPriceValidator.validate(sentRows, null, true);
            assertThat(result.errors()).isEmpty();
            var complete = ModelPriceDiff.keepOmittedRates(stored, result.rows());
            return CustomModelPriceValidator.checkNewZeroRates(sentRows, complete, stored);
        }

        private static Problem zeroRate(int row, int position, String fieldKey) {
            String path = "custom_rates[%d].rate".formatted(position);
            return Problem.builder()
                    .row(row)
                    .field(path)
                    .code(Code.RATE_NOT_POSITIVE)
                    .message("%s must be above 0 for '%s'. Leave the rate out if this model doesn't charge for it"
                            .formatted(path, fieldKey))
                    .build();
        }

        @Test
        void newZeroRateIsRefusedAtItsPlaceAsSent() {
            var problems = check(List.of(row(MODEL, "openai", List.of(rate("web_search_requests", "1"),
                    rate("video_duration_seconds", "0"), rate("frames", 0)))), List.of());

            assertThat(problems).containsExactly(zeroRate(0, 1, "video_duration_seconds"), zeroRate(0, 2, "frames"));
        }

        @Test
        void zeroRateTheRowAlreadySavedIsKept() {
            var problems = check(List.of(row(MODEL, "openai", List.of(rate("frames", "0.0")))),
                    List.of(saved(MODEL, "openai", "frames", "0")));

            assertThat(problems).isEmpty();
        }

        @Test
        void rowSentWithoutRatesKeepsItsSavedZeroRate() {
            var problems = check(List.of(row(MODEL, "openai", null)),
                    List.of(saved(MODEL, "openai", "frames", "0")));

            assertThat(problems).isEmpty();
        }

        @Test
        void zeroRateSavedOnAnotherRowOrFieldIsStillNew() {
            var other = MODEL + "-other";

            var problems = check(List.of(
                    row(MODEL, "openai", List.of(rate("web_search_requests", "0"))),
                    row(MODEL, "azure", List.of(rate("frames", "0"))),
                    row(other, "openai", List.of(rate("frames", "0")))),
                    List.of(saved(MODEL, "openai", "frames", "0"), saved(other, "openai", "frames", "2")));

            assertThat(problems).containsExactly(zeroRate(0, 0, "web_search_requests"), zeroRate(1, 0, "frames"),
                    zeroRate(2, 0, "frames"));
        }
    }
}
