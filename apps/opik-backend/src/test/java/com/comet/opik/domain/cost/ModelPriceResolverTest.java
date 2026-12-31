package com.comet.opik.domain.cost;

import com.comet.opik.domain.cost.ModelPriceResolver.NameForm;
import org.apache.commons.lang3.RandomStringUtils;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigDecimal;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

class ModelPriceResolverTest {

    private static Stream<Arguments> matchedNames() {
        return Stream.of(
                Arguments.of("gpt-5-mini-2025-08-07", "openai", "gpt-5-mini-2025-08-07", "openai", NameForm.EXACT),
                Arguments.of("GPT-5-MINI", "openai", "gpt-5-mini", "openai", NameForm.LOWER_CASED),
                Arguments.of("GPT-5.2", "openai", "gpt-5.2", "openai", NameForm.LOWER_CASED),
                Arguments.of("claude-sonnet-4.5", "anthropic", "claude-sonnet-4-5", "anthropic", NameForm.NORMALIZED),
                Arguments.of("gpt-5.2-2025-12-17", "openai", "gpt-5.2", "openai", NameForm.DATE_STRIPPED),
                Arguments.of("anthropic.claude-opus-4-6-v1:0", "bedrock", "anthropic.claude-opus-4-6-v1",
                        "bedrock_converse", NameForm.VERSION_STRIPPED),
                Arguments.of("perplexity/sonar", "openrouter", "sonar", "perplexity", NameForm.EXACT),
                Arguments.of("openai/gpt-5-mini", null, "gpt-5-mini", "openai", NameForm.EXACT));
    }

    @ParameterizedTest(name = "{0} on {1}")
    @MethodSource("matchedNames")
    void resolveReportsMatchedRowProviderAndNameForm(String modelName, String provider, String rowName,
            String rowProvider, NameForm nameForm) {
        var builtIn = ModelPriceTable.get(rowName, rowProvider);
        var expected = ModelPriceResolver.PriceMatch.builder()
                .price(builtIn.price())
                .provider(rowProvider)
                .nameForm(nameForm)
                .builtIn(builtIn)
                .build();

        assertThat(ModelPriceResolver.resolve(modelName, provider)).contains(expected);
    }

    private static Stream<Arguments> unmatchedNames() {
        return Stream.of(
                Arguments.of(null, "openai"),
                Arguments.of("", "openai"),
                Arguments.of("  ", "openai"),
                Arguments.of("gpt-5-mini", null),
                Arguments.of("gpt-5-mini", ""),
                Arguments.of("aide-gpt-5-mini", "azure"),
                Arguments.of("gpt-5-mini", "llm-gateway.example.com"));
    }

    @ParameterizedTest(name = "{0} on {1}")
    @MethodSource("unmatchedNames")
    void resolveWhenNothingMatchesReturnsEmpty(String modelName, String provider) {
        assertThat(ModelPriceResolver.resolve(modelName, provider)).isEmpty();
    }

    private static Optional<ModelPriceResolver.PriceMatch> resolveSpan(String modelName, String provider,
            PriceLayers layers) {
        return ModelPriceResolver.resolveForProvider(modelName, ProviderRegistry.resolve(provider, modelName), layers);
    }

    private static Stream<Arguments> namesOnlyTheirProviderFilesInFull() {
        return Stream.of(
                Arguments.of("meta-llama/llama-3.3-70b-instruct", "openrouter", "meta-llama/llama-3.3-70b-instruct",
                        "openrouter", NameForm.EXACT),
                Arguments.of("google/gemini-3.8-flash", "openrouter", "google/gemini-3.8-flash", "openrouter",
                        NameForm.EXACT),
                Arguments.of("deepseek/deepseek-v4.1-flash-1214", "openrouter", "deepseek/deepseek-v4.1-flash-1214",
                        "openrouter", NameForm.EXACT),
                Arguments.of("deepseek/deepseek-v4.1-flash-20261214", "openrouter", "deepseek/deepseek-v4.1-flash",
                        "openrouter", NameForm.DATE_STRIPPED),
                Arguments.of("qwen/qwen3.8-27b", "groq", "qwen/qwen3.8-27b", "groq", NameForm.EXACT),
                Arguments.of("Qwen/Qwen3.8-27B", "groq", "qwen/qwen3.8-27b", "groq", NameForm.LOWER_CASED),
                Arguments.of("accounts/fireworks/models/gpt-oss-120b", "fireworks_ai",
                        "accounts/fireworks/models/gpt-oss-120b", "fireworks_ai", NameForm.EXACT),
                Arguments.of("meta-llama/Llama-3.3-70B-Instruct-Turbo", "together",
                        "meta-llama/Llama-3.3-70B-Instruct-Turbo", "together_ai", NameForm.EXACT),
                Arguments.of("perplexity/glm-5.3", "perplexity", "perplexity/glm-5.3", "perplexity", NameForm.EXACT));
    }

    @ParameterizedTest(name = "{0} on {1}")
    @MethodSource("namesOnlyTheirProviderFilesInFull")
    void resolveForProviderPricesASpanNothingElsePricesFromItsProvidersRowForTheFullName(String modelName,
            String provider, String rowName, String rowProvider, NameForm nameForm) {
        var builtIn = ModelPriceTable.get(rowName, rowProvider);
        var expected = ModelPriceResolver.PriceMatch.builder()
                .price(builtIn.price())
                .provider(rowProvider)
                .nameForm(nameForm)
                .builtIn(builtIn)
                .pricedOnlyByFullName(true)
                .build();

        assertThat(resolveSpan(modelName, provider, PriceLayers.BUILT_IN_ONLY)).contains(expected);
        assertThat(ModelPriceResolver.resolve(modelName, provider)).isEmpty();
    }

    @Test
    void resolveForProviderOnlyFillsTheVendorPrefixedNamesTheOtherLookupsLeaveWithoutAPrice() {
        var vendorPrefixed = ModelPriceTable.builtInPrices().stream()
                .filter(builtIn -> ModelPriceTable.parseModelName(builtIn.modelName()).contains("/"))
                .toList();

        assertThat(vendorPrefixed).extracting(BuiltInModelPrice::provider)
                .contains("openrouter", "groq", "fireworks_ai", "together_ai");
        assertThat(vendorPrefixed).allSatisfy(builtIn -> {
            String name = ModelPriceTable.parseModelName(builtIn.modelName());
            var fullNameRow = ModelPriceTable.get(name, builtIn.provider());
            var priced = ModelPriceResolver.resolve(name, builtIn.provider());
            var span = resolveSpan(name, builtIn.provider(), PriceLayers.BUILT_IN_ONLY);
            if (priced.isPresent()) {
                assertThat(span).isEqualTo(priced);
            } else if (fullNameRow.price().hasTokenPrices() || fullNameRow.price().isPricedPerUnit()) {
                assertThat(span).map(ModelPriceResolver.PriceMatch::builtIn).contains(fullNameRow);
            } else {
                assertThat(span).isEmpty();
            }
        });
    }

    @ParameterizedTest(name = "{0} on {1}")
    @CsvSource({
            "meta-llama/llama-3.3-70b-instruct, groq",
            "meta-llama/llama-3.3-70b-instruct:free, openrouter",
            "meta-llama/llama-3.3-70b-instruct, llm-gateway.example.com"})
    void resolveForProviderIsEmptyWhenTheSpansProviderDoesNotListTheModel(String modelName, String provider) {
        assertThat(resolveSpan(modelName, provider, PriceLayers.BUILT_IN_ONLY)).isEmpty();
    }

    @Test
    void resolveForProviderKeepsAnOrganizationRowAsItIsOverTheRowForTheFullName() {
        var row = fixed("qwen/qwen3.8-27b", "groq", "1.00");

        var match = resolveSpan("qwen/qwen3.8-27b", "groq", layers(row)).orElseThrow();

        assertThat(match.customRow()).isEqualTo(row);
        assertThat(match.builtIn()).isNull();
        assertThat(match.price().inputPrice()).isEqualByComparingTo("0.000001");
        assertThat(match.price().outputPrice()).isEqualByComparingTo("0");
    }

    @ParameterizedTest(name = "{0} on {1}")
    @CsvSource({
            "openai/gpt-oss-120b, groq, openai/gpt-oss-120b, EXACT",
            "OpenAI/GPT-OSS-120B, groq, openai/gpt-oss-120b, LOWER_CASED",
            "openai/gpt-oss-120b-2025-08-05, groq, openai/gpt-oss-120b, DATE_STRIPPED",
            "openai/gpt-oss-20b, wandb, openai/gpt-oss-20b, EXACT"})
    void resolvePricesAGatewaysModelAtTheGatewaysOwnPriceOverItsVendors(String modelName, String provider,
            String rowName, NameForm nameForm) {
        var builtIn = ModelPriceTable.get(rowName, provider);
        var expected = ModelPriceResolver.PriceMatch.builder()
                .price(builtIn.price())
                .provider(provider)
                .nameForm(nameForm)
                .builtIn(builtIn)
                .build();

        assertThat(ModelPriceResolver.resolve(modelName, provider)).contains(expected);
        assertThat(resolveSpan(modelName, provider, PriceLayers.BUILT_IN_ONLY)).contains(expected);
    }

    private static Stream<Arguments> gatewayModelsPricedByTheirVendor() {
        return Stream.of(
                Arguments.of("the gateway files no price", "openai/gpt-4o", "custom-llm", "gpt-4o", "openai"),
                Arguments.of("OpenRouter lists one of its providers' prices", "z-ai/glm-5.3", "openrouter", "glm-5.3",
                        "zai"),
                Arguments.of("only the vendor prices the dated name", "openai/gpt-4o-2024-05-13", "replicate",
                        "gpt-4o-2024-05-13", "openai"),
                Arguments.of("the vendor bills per character", "minimax/speech-02-hd", "replicate", "speech-02-hd",
                        "minimax"));
    }

    @ParameterizedTest(name = "{0}: {1} on {2}")
    @MethodSource("gatewayModelsPricedByTheirVendor")
    void resolveKeepsTheVendorsPriceOfAGatewaysModel(String reason, String modelName, String provider,
            String rowName, String rowProvider) {
        var match = ModelPriceResolver.resolve(modelName, provider);

        assertThat(match).map(ModelPriceResolver.PriceMatch::builtIn)
                .contains(ModelPriceTable.get(rowName, rowProvider));
    }

    private static final ModelPrice VENDOR_PRICE = ModelPrice.defaultBuilder()
            .inputPrice(new BigDecimal("0.000002"))
            .outputPrice(new BigDecimal("0.000008"))
            .cacheReadInputTokenPrice(new BigDecimal("0.0000005"))
            .promptTiers(List.of(tier("0.000001")))
            .build();

    private static ModelPrice.PromptTier tier(String cacheRead) {
        return ModelPrice.PromptTier.builder()
                .threshold(200_000)
                .inputPrice(new BigDecimal("0.000004"))
                .outputPrice(new BigDecimal("0.000012"))
                .cacheCreationInputTokenPrice(BigDecimal.ZERO)
                .cacheReadInputTokenPrice(new BigDecimal(cacheRead))
                .build();
    }

    private static ModelPriceResolver.PriceMatch match(String provider, NameForm nameForm, ModelPrice price) {
        return ModelPriceResolver.PriceMatch.builder().price(price).provider(provider).nameForm(nameForm).build();
    }

    private static Stream<Arguments> gatewayPrices() {
        var otherInput = VENDOR_PRICE.toBuilder().inputPrice(new BigDecimal("0.000003")).build();
        var otherOutput = VENDOR_PRICE.toBuilder().outputPrice(new BigDecimal("0.000009")).build();
        var otherCacheRead = VENDOR_PRICE.toBuilder().cacheReadInputTokenPrice(new BigDecimal("0.0000002")).build();
        var extraRate = VENDOR_PRICE.toBuilder().cacheCreationInputTokenPrice(new BigDecimal("0.0000025")).build();
        var noCacheRead = VENDOR_PRICE.toBuilder().cacheReadInputTokenPrice(BigDecimal.ZERO).build();
        var noTier = VENDOR_PRICE.toBuilder().promptTiers(List.of()).build();
        var noTierCacheRead = VENDOR_PRICE.toBuilder().promptTiers(List.of(tier("0"))).build();
        var perCharacter = VENDOR_PRICE.toBuilder().calculator(SpanCostCalculator.AUDIO_SPEECH_CALCULATOR).build();
        return Stream.of(
                Arguments.of("another input rate", match("groq", NameForm.EXACT, otherInput), true),
                Arguments.of("another output rate", match("groq", NameForm.EXACT, otherOutput), true),
                Arguments.of("another cache rate", match("groq", NameForm.EXACT, otherCacheRead), true),
                Arguments.of("a rate the vendor lacks", match("groq", NameForm.EXACT, extraRate), true),
                Arguments.of("another input rate without a cache rate",
                        match("groq", NameForm.EXACT,
                                noCacheRead.toBuilder().inputPrice(otherInput.inputPrice()).build()),
                        true),
                Arguments.of("another output rate without a cache rate",
                        match("groq", NameForm.EXACT,
                                noCacheRead.toBuilder().outputPrice(otherOutput.outputPrice()).build()),
                        true),
                Arguments.of("the same rates without the cache rate", match("groq", NameForm.EXACT, noCacheRead),
                        false),
                Arguments.of("the same rates without the prompt tier", match("groq", NameForm.EXACT, noTier), false),
                Arguments.of("the same rates without the tier's cache rate",
                        match("groq", NameForm.EXACT, noTierCacheRead), false),
                Arguments.of("a looser name", match("groq", NameForm.DATE_STRIPPED, otherInput), false),
                Arguments.of("another billing unit", match("groq", NameForm.EXACT, perCharacter), false),
                Arguments.of("OpenRouter's rates", match("openrouter", NameForm.EXACT, otherInput), false),
                Arguments.of("OpenRouter's cache rate", match("openrouter", NameForm.EXACT, otherCacheRead), false));
    }

    @ParameterizedTest(name = "{0}: {2}")
    @MethodSource("gatewayPrices")
    void replacesVendorPriceUnlessTheGatewaysPriceIsLessExact(String reason, ModelPriceResolver.PriceMatch gateway,
            boolean expected) {
        var vendor = match("openai", NameForm.EXACT, VENDOR_PRICE);

        assertThat(ModelPriceResolver.replacesVendorPrice(gateway, vendor)).isEqualTo(expected);
    }

    @Test
    void resolveTakesTheRatesAnOrganizationRowLeavesBlankFromTheGatewaysOwnPrice() {
        var row = fixed("openai/gpt-oss-120b", "groq", "0.50");
        var gatewayEntry = ModelPriceTable.get("openai/gpt-oss-120b", "groq");

        var match = ModelPriceResolver.resolve("openai/gpt-oss-120b", "groq", layers(row)).orElseThrow();

        assertThat(match.customRow()).isEqualTo(row);
        assertThat(match.builtIn()).isEqualTo(gatewayEntry);
        assertThat(match.price().inputPrice()).isEqualByComparingTo("0.0000005");
        assertThat(match.price().outputPrice()).isEqualByComparingTo("7.1E-7");
    }

    private static final String GATEWAY_HOST = "llm-gateway.example.com";

    private static CustomModelPrice fixed(String modelName, String provider, String inputPerMillion) {
        return CustomModelPrice.builder()
                .modelName(modelName)
                .provider(provider)
                .kind(CustomModelPrice.Kind.FIXED)
                .inputPerMillion(new BigDecimal(inputPerMillion))
                .build();
    }

    private static CustomModelPrice alias(String modelName, String provider, String targetModel,
            String targetProvider) {
        return CustomModelPrice.builder()
                .modelName(modelName)
                .provider(provider)
                .kind(CustomModelPrice.Kind.ALIAS)
                .aliasModelName(targetModel)
                .aliasProvider(targetProvider)
                .build();
    }

    private static PriceLayers layers(CustomModelPrice... rows) {
        return PriceLayers.of("org-1", 12, List.of(rows));
    }

    @Test
    void resolveTriesEveryOrganizationSpellingBeforeTheBuiltInList() {
        var row = fixed("gpt-5-mini", "openai", "1.00");

        var match = ModelPriceResolver.resolve("gpt-5-mini-2025-08-07", "openai", layers(row)).orElseThrow();

        assertThat(match.customRow()).isEqualTo(row);
        assertThat(match.nameForm()).isEqualTo(NameForm.DATE_STRIPPED);
        assertThat(match.price().inputPrice()).isEqualByComparingTo("0.000001");
        assertThat(match.price().cacheReadInputTokenPrice()).isEqualByComparingTo("2.5E-8");
    }

    @Test
    void resolvePrefersAProviderRowOverAnAnyProviderRow() {
        var providerRow = fixed("gpt-5-mini", "openai", "1.00");
        var anyProviderRow = fixed("gpt-5-mini", CustomModelPrice.ANY_PROVIDER, "9.00");

        var match = ModelPriceResolver.resolve("gpt-5-mini", "openai", layers(anyProviderRow, providerRow));

        assertThat(match).map(ModelPriceResolver.PriceMatch::customRow).contains(providerRow);
    }

    @Test
    void resolveWithoutAProviderMatchesAnAnyProviderRow() {
        var row = fixed("aide-gpt-5-mini", CustomModelPrice.ANY_PROVIDER, "1.10");

        var match = ModelPriceResolver.resolve("aide-gpt-5-mini", null, layers(row));

        assertThat(match).map(ModelPriceResolver.PriceMatch::customRow).contains(row);
        assertThat(ModelPriceResolver.resolve("aide-gpt-5-mini", null)).isEmpty();
    }

    static Stream<Arguments> semconvProviderNames() {
        return Stream.of(
                Arguments.of("moonshot_ai", "moonshot"),
                Arguments.of("ibm.watsonx.ai", "watsonx"));
    }

    @ParameterizedTest(name = "a row saved under {0} prices a span stored as {1}")
    @MethodSource("semconvProviderNames")
    void resolveMatchesARowSavedUnderTheSemconvNameOfTheSpansProvider(String savedProvider, String spanProvider) {
        var modelName = RandomStringUtils.secure().nextAlphanumeric(12).toLowerCase(Locale.ROOT);
        var row = fixed(modelName, savedProvider, "1.00");

        var match = ModelPriceResolver.resolve(modelName, spanProvider, layers(row));

        assertThat(match).map(ModelPriceResolver.PriceMatch::customRow).contains(row);
    }

    @ParameterizedTest(name = "rows saved under {0} and {1}, in either order, price a {1} span with the {1} row")
    @MethodSource("semconvProviderNames")
    void resolveKeepsTheRowSavedUnderTheCanonicalNameWhenAnAliasedRowCollides(String aliasProvider,
            String canonicalProvider) {
        var modelName = RandomStringUtils.secure().nextAlphanumeric(12).toLowerCase(Locale.ROOT);
        var aliasRow = fixed(modelName, aliasProvider, "1.00");
        var canonicalRow = fixed(modelName, canonicalProvider, "2.00");

        var aliasFirst = ModelPriceResolver.resolve(modelName, canonicalProvider, layers(aliasRow, canonicalRow));
        var canonicalFirst = ModelPriceResolver.resolve(modelName, canonicalProvider,
                layers(canonicalRow, aliasRow));

        assertThat(aliasFirst).map(ModelPriceResolver.PriceMatch::customRow).contains(canonicalRow);
        assertThat(canonicalFirst).map(ModelPriceResolver.PriceMatch::customRow).contains(canonicalRow);
    }

    @ParameterizedTest(name = "a providerless alias reaches its target saved under both {0} and {1}")
    @MethodSource("semconvProviderNames")
    void resolvePricesAProviderlessAliasWhoseTargetIsSavedUnderTwoSpellingsOfOneProvider(String aliasProvider,
            String canonicalProvider) {
        var aliasName = RandomStringUtils.secure().nextAlphanumeric(12).toLowerCase(Locale.ROOT);
        var targetName = RandomStringUtils.secure().nextAlphanumeric(12).toLowerCase(Locale.ROOT);
        var aliasRow = alias(aliasName, CustomModelPrice.ANY_PROVIDER, targetName, null);
        var legacyRow = fixed(targetName, aliasProvider, "1.00");
        var canonicalRow = fixed(targetName, canonicalProvider, "2.00");

        var match = ModelPriceResolver.resolve(aliasName, null, layers(aliasRow, legacyRow, canonicalRow))
                .orElseThrow();

        assertThat(match.customRow()).isEqualTo(aliasRow);
        // The canonical row's 2.00 per million
        assertThat(match.price().inputPrice()).isEqualByComparingTo("0.000002");
    }

    @Test
    void resolveMatchesOrganizationRowsIgnoringLetterCase() {
        var row = fixed("gpt-5-mini", "openai", "1.00");

        var match = ModelPriceResolver.resolve("GPT-5-MINI", "OpenAI", layers(row));

        assertThat(match).map(ModelPriceResolver.PriceMatch::customRow).contains(row);
    }

    @Test
    void resolveMatchesARowTypedWithAPrefixAndCapitalsByItsNameAfterThePrefix() {
        var row = fixed("OpenAI/GPT-5-Mini", "openai", "1.00");

        var match = ModelPriceResolver.resolve("gpt-5-mini", "openai", layers(row));

        assertThat(match).map(ModelPriceResolver.PriceMatch::customRow).contains(row);
    }

    @Test
    void resolveMatchesARowWithTwoSlashesOnlyBySpansWithTheSameNameAfterTheirFirstSlash() {
        String model = "aide-" + RandomStringUtils.secure().nextAlphanumeric(16).toLowerCase(Locale.ROOT);
        var row = fixed("custom-llm/local/" + model, "ollama:local", "1.00");

        assertThat(ModelPriceResolver.resolve("custom-llm/local/" + model, "ollama:local", layers(row)))
                .map(ModelPriceResolver.PriceMatch::customRow).contains(row);
        assertThat(ModelPriceResolver.resolve("other/Local/" + model, "ollama:local", layers(row)))
                .map(ModelPriceResolver.PriceMatch::customRow).contains(row);
        assertThat(ModelPriceResolver.resolve("local/" + model, "ollama:local", layers(row))).isEmpty();
    }

    @Test
    void resolveMatchesARowNamedLikeTheGatewaysBuiltInEntryBySpansNamedAsTheGatewaySendsThem() {
        var row = fixed("openrouter/openai/gpt-4o-mini", "openrouter", "0.50");

        var match = ModelPriceResolver.resolve("openai/gpt-4o-mini", "openrouter", layers(row)).orElseThrow();
        var dated = ModelPriceResolver.resolve("openai/gpt-4o-mini-2024-07-18", "openrouter", layers(row))
                .orElseThrow();

        assertThat(match.customRow()).isEqualTo(row);
        assertThat(match.nameForm()).isEqualTo(NameForm.EXACT);
        assertThat(match.price().inputPrice()).isEqualByComparingTo("0.0000005");
        assertThat(match.price().outputPrice()).isEqualByComparingTo("6E-7");
        assertThat(dated.customRow()).isEqualTo(row);
        assertThat(dated.nameForm()).isEqualTo(NameForm.DATE_STRIPPED);
        assertThat(ModelPriceResolver.matchingCustomRow("openai/gpt-4o-mini", "openrouter", layers(row)))
                .contains(row);
    }

    @Test
    void resolveMatchesAGatewayNamedRowOnlyForItsOwnVendorAndGateway() {
        String model = "aide-%s".formatted(RandomStringUtils.secure().nextAlphanumeric(16).toLowerCase(Locale.ROOT));
        var row = fixed("openrouter/acme/%s".formatted(model), "openrouter", "1.00");

        assertThat(ModelPriceResolver.resolve("acme/%s".formatted(model), "openrouter", layers(row)))
                .map(ModelPriceResolver.PriceMatch::customRow).contains(row);
        assertThat(ModelPriceResolver.resolve("other/%s".formatted(model), "openrouter", layers(row))).isEmpty();
        assertThat(ModelPriceResolver.resolve(model, "openrouter", layers(row))).isEmpty();
        assertThat(ModelPriceResolver.resolve("acme/%s".formatted(model), "together_ai", layers(row))).isEmpty();
    }

    @Test
    void resolvePrefersARowTypedAsTheSpanIsNamedOverAGatewayNamedRow() {
        var gatewayNamed = fixed("openrouter/openai/gpt-4o-mini", "openrouter", "0.50");
        var typedAsSent = fixed("openai/gpt-4o-mini", "openrouter", "0.70");

        var match = ModelPriceResolver.resolve("openai/gpt-4o-mini", "openrouter", layers(gatewayNamed, typedAsSent));

        assertThat(match).map(ModelPriceResolver.PriceMatch::customRow).contains(typedAsSent);
    }

    @Test
    void resolveTakesTheRatesAGatewayNamedRowLeavesBlankFromTheGatewaysOwnEntry() {
        var row = fixed("openrouter/openai/gpt-4.1-nano", "openrouter", "0.50");
        var gatewayEntry = ModelPriceTable.get("openai/gpt-4.1-nano", "openrouter");

        var match = ModelPriceResolver.resolve("openai/gpt-4.1-nano", "openrouter", layers(row)).orElseThrow();

        assertThat(match.customRow()).isEqualTo(row);
        assertThat(match.builtIn()).isEqualTo(gatewayEntry);
        assertThat(match.price().inputPrice()).isEqualByComparingTo("0.0000005");
        assertThat(match.price().cacheReadInputTokenPrice())
                .isEqualByComparingTo(gatewayEntry.price().cacheReadInputTokenPrice());
    }

    @Test
    void resolveTriesEverySpellingWithoutTheVendorFirstSoARowThatAlreadyPricedASpanKeepsIt() {
        var undated = fixed("gpt-4o-mini", "openrouter", "0.50");
        var gatewayNamedDated = fixed("openrouter/openai/gpt-4o-mini-2024-07-18", "openrouter", "0.70");

        var match = ModelPriceResolver.resolve("openai/gpt-4o-mini-2024-07-18", "openrouter",
                layers(gatewayNamedDated, undated));

        assertThat(match).map(ModelPriceResolver.PriceMatch::customRow).contains(undated);
    }

    @Test
    void resolvePrefersAGatewayNamedRowOverAnAnyProviderRow() {
        var gatewayNamed = fixed("openrouter/openai/gpt-4o-mini", "openrouter", "0.50");
        var anyProvider = fixed("gpt-4o-mini", CustomModelPrice.ANY_PROVIDER, "9.00");

        var match = ModelPriceResolver.resolve("openai/gpt-4o-mini", "openrouter", layers(anyProvider, gatewayNamed));

        assertThat(match).map(ModelPriceResolver.PriceMatch::customRow).contains(gatewayNamed);
    }

    @Test
    void resolveAliasFiledUnderAGatewayHostPricesLikeItsTarget() {
        var row = alias("gpt-5-mini", GATEWAY_HOST, "gpt-5-mini", "azure");

        var match = ModelPriceResolver.resolve("gpt-5-mini", GATEWAY_HOST, layers(row)).orElseThrow();

        assertThat(match.price().inputPrice()).isEqualByComparingTo("2.5E-7");
        assertThat(match.price().outputPrice()).isEqualByComparingTo("0.000002");
        assertThat(match.price().cacheReadInputTokenPrice()).isEqualByComparingTo("2.5E-8");
        assertThat(match.provider()).isEqualTo(GATEWAY_HOST);
        assertThat(match.customRow()).isEqualTo(row);
    }

    @Test
    void resolveAliasSeesTheOrganizationsPriceForItsTarget() {
        var aliasRow = alias("aide-gpt-5-mini", "azure", "gpt-5-mini", "azure");
        var targetRow = fixed("gpt-5-mini", "azure", "1.00");

        var match = ModelPriceResolver.resolve("aide-gpt-5-mini", "azure", layers(aliasRow, targetRow))
                .orElseThrow();

        assertThat(match.customRow()).isEqualTo(aliasRow);
        assertThat(match.price().inputPrice()).isEqualByComparingTo("0.000001");
    }

    @Test
    void resolveAliasNeverFollowsASecondAlias() {
        var first = alias("aide-a", "openai", "aide-b", "openai");
        var second = alias("aide-b", "openai", "gpt-5-mini", "openai");

        assertThat(ModelPriceResolver.resolve("aide-a", "openai", layers(first, second))).isEmpty();
    }

    @Test
    void resolveAliasWithAnUnpricedTargetFallsBackToTheBuiltInRow() {
        var row = alias("gpt-5-mini", "openai", "no-such-model", "openai");

        var match = ModelPriceResolver.resolve("gpt-5-mini", "openai", layers(row)).orElseThrow();

        assertThat(match.customRow()).isNull();
        assertThat(match.price()).isSameAs(ModelPriceTable.get("gpt-5-mini", "openai").price());
    }

    @Test
    void resolveAliasToARowThatPricesNothingFallsBackToTheBuiltInRow() {
        var aliasRow = alias("gpt-5-mini", "openai", "aide-unlisted", "openai");
        var targetRow = CustomModelPrice.builder()
                .modelName("aide-unlisted")
                .provider("openai")
                .kind(CustomModelPrice.Kind.FIXED)
                .build();

        var match = ModelPriceResolver.resolve("gpt-5-mini", "openai", layers(aliasRow, targetRow)).orElseThrow();

        assertThat(match.customRow()).isNull();
        assertThat(match.price()).isSameAs(ModelPriceTable.get("gpt-5-mini", "openai").price());
    }

    private static String randomName() {
        return "aide-%s".formatted(RandomStringUtils.secure().nextAlphanumeric(16).toLowerCase(Locale.ROOT));
    }

    @ParameterizedTest(name = "span provider {0}")
    @NullSource
    @ValueSource(strings = {"anthropic", GATEWAY_HOST})
    void resolveAnyProviderAliasPricesASpanWhoseProviderMissesTheTargetThroughItsOnlyProvider(String spanProvider) {
        String aliasName = randomName();
        var row = alias(aliasName, CustomModelPrice.ANY_PROVIDER, "gpt-4o", CustomModelPrice.SPAN_PROVIDER);

        var match = ModelPriceResolver.resolve(aliasName, spanProvider, layers(row)).orElseThrow();

        assertThat(match.customRow()).isEqualTo(row);
        assertThat(match.builtIn()).isEqualTo(ModelPriceTable.get("gpt-4o", "openai"));
        assertThat(match.price()).isSameAs(ModelPriceTable.get("gpt-4o", "openai").price());
    }

    private static Stream<Arguments> targetsOneProviderFilesUnderThatExactName() {
        return Stream.of(
                Arguments.of("GPT-4o", ModelPriceTable.get("gpt-4o", "openai")),
                Arguments.of("azure/gpt-4o", ModelPriceTable.get("gpt-4o", "azure")));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("targetsOneProviderFilesUnderThatExactName")
    void resolveAnyProviderAliasPricesASpanWithoutAProviderLikeTheOnlyProviderFilingItsTargetsExactName(
            String targetModel, BuiltInModelPrice builtIn) {
        String aliasName = randomName();
        var row = alias(aliasName, CustomModelPrice.ANY_PROVIDER, targetModel, CustomModelPrice.SPAN_PROVIDER);
        var expected = ModelPriceResolver.PriceMatch.builder()
                .price(builtIn.price())
                .provider(CustomModelPrice.ANY_PROVIDER)
                .nameForm(NameForm.EXACT)
                .customRow(row)
                .builtIn(builtIn)
                .build();

        assertThat(ModelPriceResolver.resolve(aliasName, null, layers(row))).contains(expected);
    }

    @Test
    void resolveAnyProviderAliasKeepsTheSpansProviderWhenItPricesTheTarget() {
        String aliasName = randomName();
        var row = alias(aliasName, CustomModelPrice.ANY_PROVIDER, "gpt-5-mini", CustomModelPrice.SPAN_PROVIDER);

        var match = ModelPriceResolver.resolve(aliasName, "azure", layers(row)).orElseThrow();

        assertThat(match.customRow()).isEqualTo(row);
        assertThat(match.builtIn()).isEqualTo(ModelPriceTable.get("gpt-5-mini", "azure"));
    }

    @Test
    void resolveAnyProviderAliasSeesTheOrganizationsPriceOnTheTargetsOnlyProvider() {
        String aliasName = randomName();
        var aliasRow = alias(aliasName, CustomModelPrice.ANY_PROVIDER, "gpt-4o", CustomModelPrice.SPAN_PROVIDER);
        var targetRow = fixed("gpt-4o", "openai", "2.00");

        var match = ModelPriceResolver.resolve(aliasName, null, layers(aliasRow, targetRow)).orElseThrow();

        assertThat(match.customRow()).isEqualTo(aliasRow);
        assertThat(match.targetRow()).isEqualTo(targetRow);
        assertThat(match.price().inputPrice()).isEqualByComparingTo("0.000002");
        assertThat(match.price().outputPrice())
                .isEqualByComparingTo(ModelPriceTable.get("gpt-4o", "openai").price().outputPrice());
    }

    @Test
    void resolveAnyProviderAliasToAnOrganizationRowWithAProviderPricesSpansWithoutOne() {
        String aliasName = randomName();
        String targetName = randomName();
        var aliasRow = alias(aliasName, CustomModelPrice.ANY_PROVIDER, targetName, CustomModelPrice.SPAN_PROVIDER);
        var targetRow = fixed(targetName, GATEWAY_HOST, "1.00");

        var match = ModelPriceResolver.resolve(aliasName, null, layers(aliasRow, targetRow)).orElseThrow();

        assertThat(match.customRow()).isEqualTo(aliasRow);
        assertThat(match.targetRow()).isEqualTo(targetRow);
        assertThat(match.price().inputPrice()).isEqualByComparingTo("0.000001");
    }

    @Test
    void resolveAnyProviderAliasDoesNotCountAnAnyProviderTargetRowAsAProvider() {
        String aliasName = randomName();
        String targetName = randomName();
        var aliasRow = alias(aliasName, CustomModelPrice.ANY_PROVIDER, targetName, CustomModelPrice.SPAN_PROVIDER);
        var vllm = fixed(targetName, "vllm", "1.00");
        // With a rate of its own, the any-provider row would price the target before the providers are counted.
        var anyProviderWithoutRates = CustomModelPrice.builder()
                .modelName(targetName)
                .provider(CustomModelPrice.ANY_PROVIDER)
                .kind(CustomModelPrice.Kind.FIXED)
                .build();

        var match = ModelPriceResolver.resolve(aliasName, null, layers(aliasRow, vllm, anyProviderWithoutRates))
                .orElseThrow();

        assertThat(match.customRow()).isEqualTo(aliasRow);
        assertThat(match.targetRow()).isEqualTo(vllm);
        assertThat(match.price().inputPrice()).isEqualByComparingTo("0.000001");
    }

    @Test
    void resolveAnyProviderAliasToATargetSeveralProvidersPriceIsEmptyWithoutAProvider() {
        String aliasName = randomName();
        String targetName = randomName();
        var aliasRow = alias(aliasName, CustomModelPrice.ANY_PROVIDER, targetName, CustomModelPrice.SPAN_PROVIDER);
        var vllm = fixed(targetName, "vllm", "1.00");
        var gateway = fixed(targetName, GATEWAY_HOST, "3.00");
        var rows = layers(aliasRow, vllm, gateway);

        assertThat(ModelPriceResolver.resolve(aliasName, null, rows)).isEmpty();
        assertThat(ModelPriceResolver.resolve(aliasName, "vllm", rows))
                .map(ModelPriceResolver.PriceMatch::targetRow)
                .contains(vllm);
    }

    @Test
    void resolveAnyProviderAliasToATargetABuiltInAndAnOrganizationProviderPriceIsEmptyWithoutAProvider() {
        String aliasName = randomName();
        var aliasRow = alias(aliasName, CustomModelPrice.ANY_PROVIDER, "gpt-4o", CustomModelPrice.SPAN_PROVIDER);

        assertThat(ModelPriceResolver.resolve(aliasName, null, layers(aliasRow, fixed("gpt-4o", "vllm", "1.00"))))
                .isEmpty();
    }

    @Test
    void resolveAnyProviderAliasToATargetNoProviderPricesIsEmpty() {
        String aliasName = randomName();
        var aliasRow = alias(aliasName, CustomModelPrice.ANY_PROVIDER, randomName(), CustomModelPrice.SPAN_PROVIDER);

        assertThat(ModelPriceResolver.resolve(aliasName, null, layers(aliasRow))).isEmpty();
    }
}
