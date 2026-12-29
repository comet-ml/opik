package com.comet.opik.domain.cost;

import com.comet.opik.api.modelprice.CustomModelPriceAliasOf;
import com.comet.opik.api.modelprice.CustomModelPriceCatalogType;
import com.comet.opik.api.modelprice.CustomModelPriceLine;
import com.comet.opik.api.modelprice.CustomModelPriceMatch;
import com.comet.opik.api.modelprice.CustomModelPriceResolution;
import com.comet.opik.api.modelprice.CustomModelPriceResolveRequest;
import com.comet.opik.api.modelprice.CustomModelPriceRow;
import com.comet.opik.api.modelprice.CustomModelPriceUnitLine;
import com.comet.opik.domain.token_usage.SpanUsageFactory;
import org.apache.commons.lang3.RandomStringUtils;
import org.apache.commons.lang3.RandomUtils;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;

class ModelPriceExplainerTest {

    private static final String GATEWAY_HOST = "llm-gateway.example.com";
    private static final String ORGANIZATION_ID = RandomStringUtils.secure().nextAlphanumeric(10);
    private static final long LIST_VERSION = RandomUtils.secure().randomLong(1, 1_000);
    private static final String ORGANIZATION_VERSION = "1.1;o" + LIST_VERSION;

    private static CustomModelPrice fixed(String modelName, String provider, String inputPerMillion,
            String outputPerMillion) {
        return CustomModelPrice.builder()
                .modelName(modelName)
                .provider(provider)
                .kind(CustomModelPrice.Kind.FIXED)
                .inputPerMillion(new BigDecimal(inputPerMillion))
                .outputPerMillion(new BigDecimal(outputPerMillion))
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
        return PriceLayers.of(ORGANIZATION_ID, LIST_VERSION, List.of(rows));
    }

    private static CustomModelPriceResolveRequest request(String model, String provider, int promptTokens,
            int cachedTokens, int completionTokens) {
        return CustomModelPriceResolveRequest.builder()
                .model(model)
                .provider(provider)
                .usage(Map.of(
                        "prompt_tokens", promptTokens,
                        "prompt_tokens_details.cached_tokens", cachedTokens,
                        "completion_tokens", completionTokens))
                .build();
    }

    @Test
    void explainShowsTheRowForTheFullNameThatPricedTheSpan() {
        var builtIn = ModelPriceTable.get("qwen/qwen3.8-27b", "groq");

        var resolution = ModelPriceExplainer.explain(request("qwen/qwen3.8-27b", "groq", 1_000_000, 0, 0),
                PriceLayers.NO_ORGANIZATION);

        assertThat(resolution.costSource()).isEqualTo(CostSource.BUILT_IN);
        assertThat(resolution.match().provider()).isEqualTo("groq");
        assertThat(new BigDecimal(resolution.cost()))
                .isEqualByComparingTo(builtIn.price().inputPrice().movePointRight(6));
        assertThat(resolution.lines()).extracting(CustomModelPriceLine::source).contains(CostSource.BUILT_IN);
    }

    private static CustomModelPriceUnitLine sliceLine(String fieldKey, String label, String rate, long amount,
            String cost) {
        return CustomModelPriceUnitLine.builder()
                .fieldKey(fieldKey)
                .label(label)
                .unit("token")
                .rate(rate)
                .ratePer(1_000_000)
                .amount(amount)
                .cost(cost)
                .build();
    }

    private static CustomModelPriceLine line(String name, String ratePerMillion, CostSource source) {
        return CustomModelPriceLine.builder().name(name).ratePerMillion(ratePerMillion).source(source)
                .build();
    }

    @Test
    void fixedRowNamesItselfAndTheRatesItSets() {
        var row = fixed("gpt-5-mini", "openai", "1.00", "10.00");

        var resolution = ModelPriceExplainer.explain(request("gpt-5-mini", "openai", 1_000_000, 500_000, 100_000),
                layers(row));

        // 500k*1e-6 + 500k*2.5e-8 (built-in cache read) + 100k*1e-5
        assertThat(resolution).isEqualTo(CustomModelPriceResolution.builder()
                .model("gpt-5-mini")
                .provider("openai")
                .cost("1.5125")
                .costSource(CostSource.ORGANIZATION)
                .listVersion(LIST_VERSION)
                .costVersion(ORGANIZATION_VERSION)
                .match(CustomModelPriceMatch.builder()
                        .provider("openai")
                        .nameForm("exact")
                        .row(CustomModelPriceRow.builder()
                                .model("gpt-5-mini")
                                .provider("openai")
                                .kind(CustomModelPrice.Kind.FIXED)
                                .inputPrice("1")
                                .outputPrice("10")
                                .build())
                        .type(CustomModelPriceCatalogType.OVERRIDE)
                        .build())
                .lines(List.of(
                        line("input", "1", CostSource.ORGANIZATION),
                        line("output", "10", CostSource.ORGANIZATION),
                        line("cache_read", "0.025", CostSource.BUILT_IN),
                        line("cache_write", "0", CostSource.NONE)))
                .build());
    }

    @Test
    void aliasNamesTheOrganizationRowItLedTo() {
        var aliasRow = alias("aide-gpt-5-mini", "azure", "gpt-5-mini", "azure");
        var targetRow = fixed("gpt-5-mini", "azure", "1.00", "4.00");

        var resolution = ModelPriceExplainer.explain(request("aide-gpt-5-mini", "azure", 1000, 0, 500),
                layers(aliasRow, targetRow));

        // 1000*1e-6 + 500*4e-6
        assertThat(resolution).isEqualTo(CustomModelPriceResolution.builder()
                .model("aide-gpt-5-mini")
                .provider("azure")
                .cost("0.003")
                .costSource(CostSource.ORGANIZATION)
                .listVersion(LIST_VERSION)
                .costVersion(ORGANIZATION_VERSION)
                .match(CustomModelPriceMatch.builder()
                        .provider("azure")
                        .nameForm("exact")
                        .row(CustomModelPriceRow.builder()
                                .model("aide-gpt-5-mini")
                                .provider("azure")
                                .kind(CustomModelPrice.Kind.ALIAS)
                                .aliasOf(CustomModelPriceAliasOf.builder()
                                        .model("gpt-5-mini")
                                        .provider("azure")
                                        .build())
                                .build())
                        .targetRow(CustomModelPriceRow.builder()
                                .model("gpt-5-mini")
                                .provider("azure")
                                .kind(CustomModelPrice.Kind.FIXED)
                                .inputPrice("1")
                                .outputPrice("4")
                                .build())
                        .type(CustomModelPriceCatalogType.ALIAS)
                        .build())
                .lines(List.of(
                        line("input", "1", CostSource.ORGANIZATION),
                        line("output", "4", CostSource.ORGANIZATION),
                        line("cache_read", "0.025", CostSource.BUILT_IN),
                        line("cache_write", "0", CostSource.NONE)))
                .build());
    }

    @Test
    void aliasToABuiltInPriceTakesEveryRateFromIt() {
        var aliasRow = alias("gpt-5-mini", GATEWAY_HOST, "gpt-5-mini", "azure");

        var resolution = ModelPriceExplainer.explain(request("gpt-5-mini", GATEWAY_HOST, 1000, 0, 500),
                layers(aliasRow));

        // 1000*2.5e-7 + 500*2e-6, azure's gpt-5-mini
        assertThat(resolution).isEqualTo(CustomModelPriceResolution.builder()
                .model("gpt-5-mini")
                .provider(GATEWAY_HOST)
                .cost("0.00125")
                .costSource(CostSource.ORGANIZATION)
                .listVersion(LIST_VERSION)
                .costVersion(ORGANIZATION_VERSION)
                .match(CustomModelPriceMatch.builder()
                        .provider(GATEWAY_HOST)
                        .nameForm("exact")
                        .row(ModelPriceMapper.INSTANCE.toRow(aliasRow))
                        .type(CustomModelPriceCatalogType.ALIAS)
                        .build())
                .lines(List.of(
                        line("input", "0.25", CostSource.BUILT_IN),
                        line("output", "2", CostSource.BUILT_IN),
                        line("cache_read", "0.025", CostSource.BUILT_IN),
                        line("cache_write", "0", CostSource.NONE)))
                .build());
    }

    @Test
    void builtInPriceHasNoOrganizationRow() {
        var resolution = ModelPriceExplainer.explain(request("gpt-5-mini", "openai", 1000, 0, 500),
                PriceLayers.BUILT_IN_ONLY);

        // 1000*2.5e-7 + 500*2e-6
        assertThat(resolution).isEqualTo(CustomModelPriceResolution.builder()
                .model("gpt-5-mini")
                .provider("openai")
                .cost("0.00125")
                .costSource(CostSource.BUILT_IN)
                .listVersion(0)
                .costVersion(CostVersion.ESTIMATED)
                .match(CustomModelPriceMatch.builder().provider("openai").nameForm("exact").build())
                .lines(List.of(
                        line("input", "0.25", CostSource.BUILT_IN),
                        line("output", "2", CostSource.BUILT_IN),
                        line("cache_read", "0.025", CostSource.BUILT_IN),
                        line("cache_write", "0", CostSource.NONE)))
                .build());
    }

    @Test
    void fixedRowWithAFreeInputMakesTheCacheRatesItLeavesOutFree() {
        var row = fixed("gpt-5-mini", "openai", "0", "0");

        var resolution = ModelPriceExplainer.explain(request("gpt-5-mini", "openai", 1_000_000, 500_000, 100_000),
                layers(row));

        assertThat(resolution).isEqualTo(CustomModelPriceResolution.builder()
                .model("gpt-5-mini")
                .provider("openai")
                .cost("0")
                .costSource(CostSource.ORGANIZATION)
                .listVersion(LIST_VERSION)
                .costVersion(ORGANIZATION_VERSION)
                .match(CustomModelPriceMatch.builder()
                        .provider("openai")
                        .nameForm("exact")
                        .row(ModelPriceMapper.INSTANCE.toRow(row))
                        .type(CustomModelPriceCatalogType.OVERRIDE)
                        .build())
                .lines(List.of(
                        line("input", "0", CostSource.ORGANIZATION),
                        line("output", "0", CostSource.ORGANIZATION),
                        line("cache_read", "0", CostSource.ORGANIZATION),
                        line("cache_write", "0", CostSource.ORGANIZATION)))
                .build());
    }

    @Test
    void unpricedModelHasNoMatchAndNoLines() {
        var resolution = ModelPriceExplainer.explain(request("aide-gpt-5-mini", "azure", 1000, 0, 500),
                PriceLayers.BUILT_IN_ONLY);

        assertThat(resolution).isEqualTo(CustomModelPriceResolution.builder()
                .model("aide-gpt-5-mini")
                .provider("azure")
                .cost("0")
                .costSource(CostSource.NONE)
                .listVersion(0)
                .costVersion("")
                .lines(List.of())
                .build());
    }

    @Test
    void withoutUsageTheRatesStillShowAndNothingIsCharged() {
        var row = fixed("gpt-5-mini", "openai", "1.00", "10.00");

        var resolution = ModelPriceExplainer.explain(
                CustomModelPriceResolveRequest.builder().model("gpt-5-mini").provider("openai").build(),
                layers(row));

        assertThat(resolution).isEqualTo(CustomModelPriceResolution.builder()
                .model("gpt-5-mini")
                .provider("openai")
                .cost("0")
                .costSource(CostSource.NONE)
                .listVersion(LIST_VERSION)
                .costVersion("")
                .match(CustomModelPriceMatch.builder()
                        .provider("openai")
                        .nameForm("exact")
                        .row(ModelPriceMapper.INSTANCE.toRow(row))
                        .type(CustomModelPriceCatalogType.OVERRIDE)
                        .build())
                .lines(List.of(
                        line("input", "1", CostSource.ORGANIZATION),
                        line("output", "10", CostSource.ORGANIZATION),
                        line("cache_read", "0.025", CostSource.BUILT_IN),
                        line("cache_write", "0", CostSource.NONE)))
                .build());
    }

    @Test
    void breakdownThatFailsLeavesTheCostWithoutLines() {
        var row = fixed("gpt-5-mini", "openai", "1.00", "10.00");

        try (var spanUsageFactory = Mockito.mockStatic(SpanUsageFactory.class)) {
            spanUsageFactory.when(() -> SpanUsageFactory.create(any(), any()))
                    .thenThrow(new IllegalStateException("unreadable usage"));

            var resolution = ModelPriceExplainer.explain(request("gpt-5-mini", "openai", 1_000, 0, 500),
                    layers(row));

            assertThat(resolution).isEqualTo(CustomModelPriceResolution.builder()
                    .model("gpt-5-mini")
                    .provider("openai")
                    .cost("0")
                    .costSource(CostSource.NONE)
                    .listVersion(LIST_VERSION)
                    .costVersion("")
                    .lines(List.of())
                    .build());
        }
    }

    @Test
    void builtInPriceUnderAnOrganizationIsStampedWithThePriceFiles() {
        var resolution = ModelPriceExplainer.explain(request("gpt-5-mini", "openai", 1000, 0, 500),
                layers(fixed("other-model", "openai", "1.00", "2.00")));

        assertThat(resolution.costSource()).isEqualTo(CostSource.BUILT_IN);
        assertThat(resolution.costVersion()).isEqualTo(BuiltInPricesVersion.VERSION);
    }

    @Test
    void customAudioAndReasoningRatesGetALineForTheTokensTheyBill() {
        var row = fixed("gpt-5-mini", "openai", "2.50", "10.00").toBuilder()
                .customRates(List.of(
                        CustomRate.builder().fieldKey(BuiltInPricedField.AUDIO_INPUT_TOKENS).rate(new BigDecimal("40"))
                                .build(),
                        CustomRate.builder().fieldKey(BuiltInPricedField.AUDIO_OUTPUT_TOKENS).rate(new BigDecimal("80"))
                                .build(),
                        CustomRate.builder().fieldKey(BuiltInPricedField.REASONING_TOKENS).rate(new BigDecimal("30"))
                                .build()))
                .build();
        var request = CustomModelPriceResolveRequest.builder()
                .model("gpt-5-mini")
                .provider("openai")
                .usage(Map.of("prompt_tokens", 2000, "completion_tokens", 1000,
                        BuiltInPricedField.AUDIO_INPUT_TOKENS, 500, BuiltInPricedField.AUDIO_OUTPUT_TOKENS, 200,
                        BuiltInPricedField.REASONING_TOKENS, 300))
                .build();

        var resolution = ModelPriceExplainer.explain(request, layers(row));

        // 1,500 text input at $2.50 and 500 text output at $10, per 1M, are what the input and output lines leave
        assertThat(resolution.cost()).isEqualTo("0.05375");
        assertThat(resolution.lines()).containsExactly(
                line("input", "2.5", CostSource.ORGANIZATION),
                line("output", "10", CostSource.ORGANIZATION),
                line("cache_read", "0.025", CostSource.BUILT_IN),
                line("cache_write", "0", CostSource.NONE));
        assertThat(resolution.unitLines()).containsExactly(
                sliceLine(BuiltInPricedField.AUDIO_INPUT_TOKENS, "Audio input tokens", "40", 500, "0.02"),
                sliceLine(BuiltInPricedField.AUDIO_OUTPUT_TOKENS, "Audio output tokens", "80", 200, "0.016"),
                sliceLine(BuiltInPricedField.REASONING_TOKENS, "Reasoning tokens", "30", 300, "0.009"));
    }

    @Test
    void customAudioRateGetsNoLineWhenNoTokensBillAtIt() {
        var row = fixed("gpt-5-mini", "openai", "2.50", "10.00").toBuilder()
                .customRates(List.of(CustomRate.builder().fieldKey(BuiltInPricedField.AUDIO_INPUT_TOKENS)
                        .rate(new BigDecimal("40")).build()))
                .build();

        var resolution = ModelPriceExplainer.explain(request("gpt-5-mini", "openai", 2000, 0, 1000), layers(row));

        assertThat(resolution.unitLines()).isNull();
    }

    @Test
    void builtInAudioRateGetsNoLine() {
        var request = CustomModelPriceResolveRequest.builder()
                .model("gpt-audio")
                .provider("openai")
                .usage(Map.of("prompt_tokens", 2000, "completion_tokens", 1000,
                        "prompt_tokens_details.audio_tokens", 500, "completion_tokens_details.audio_tokens", 200))
                .build();

        var resolution = ModelPriceExplainer.explain(request, layers(fixed("other-model", "openai", "1", "2")));

        assertThat(resolution.costSource()).isEqualTo(CostSource.BUILT_IN);
        assertThat(resolution.unitLines()).isNull();
    }

    @Test
    void modelWithNoProviderNamesTheProvidersOfTheRowsItMisses() {
        var resolution = ModelPriceExplainer.explain(request("gpt-4o-mini-2024-07-18", null, 1000, 0, 500),
                layers(fixed("gpt-4o-mini", "openai", "0.12", "0.48"), fixed("gpt-4o-mini", "azure", "0.1", "0.4"),
                        fixed("gpt-4o", "anthropic", "1.00", "2.00")));

        assertThat(resolution.costSource()).isEqualTo(CostSource.NONE);
        assertThat(resolution.match()).isNull();
        assertThat(resolution.rowProviders()).containsExactly("azure", "openai");
    }

    @Test
    void modelWithNoProviderPricedByAnAnyProviderRowNamesNoProviders() {
        var resolution = ModelPriceExplainer.explain(request("gpt-4o-mini", null, 1000, 0, 500),
                layers(fixed("gpt-4o-mini", "openai", "0.12", "0.48"),
                        fixed("gpt-4o-mini", CustomModelPrice.ANY_PROVIDER, "0.1", "0.4")));

        assertThat(resolution.costSource()).isEqualTo(CostSource.ORGANIZATION);
        assertThat(resolution.rowProviders()).isNull();
    }

    @Test
    void modelWithAProviderNamesNoOtherProviders() {
        var resolution = ModelPriceExplainer.explain(request("acme-model", "acme", 1000, 0, 500),
                layers(fixed("acme-model", "openai", "1.00", "2.00")));

        assertThat(resolution.costSource()).isEqualTo(CostSource.NONE);
        assertThat(resolution.rowProviders()).isNull();
    }
}
