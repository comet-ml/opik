package com.comet.opik.domain.cost;

import com.comet.opik.api.modelprice.CustomModelPriceCatalog;
import com.comet.opik.api.modelprice.CustomModelPriceCatalogEntry;
import com.comet.opik.api.modelprice.CustomModelPriceCatalogType;
import com.comet.opik.api.modelprice.CustomModelPriceRate;
import com.comet.opik.api.modelprice.CustomModelPriceRates;
import com.comet.opik.api.modelprice.CustomModelPriceResolveRequest;
import com.comet.opik.api.modelprice.CustomModelPriceRow;
import com.comet.opik.api.modelprice.CustomModelPriceUnitLine;
import com.comet.opik.domain.IdGenerator;
import com.comet.opik.domain.TestIdGeneratorFactory;
import com.comet.opik.utils.JsonUtils;
import org.apache.commons.lang3.RandomStringUtils;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class ModelPriceCustomRatesTest {

    private static final IdGenerator ID_GENERATOR = TestIdGeneratorFactory.create();
    private static final String ORGANIZATION_ID = RandomStringUtils.secure().nextAlphanumeric(10);
    private static final Instant NOW = Instant.now();

    private static final ModelPriceField WEB_SEARCHES = ModelPriceField.builder()
            .fieldKey("web_search_requests")
            .label("Web searches")
            .category(PricedFieldCategory.REQUEST)
            .unit(PricedFieldUnit.REQUEST)
            .ratePer(1000)
            .build();

    private static CustomRate rate(String key, String rate) {
        return CustomRate.builder().fieldKey(key).rate(new BigDecimal(rate)).build();
    }

    private static CustomModelPrice fixed(String model, String input, CustomRate... rates) {
        return CustomModelPrice.builder()
                .modelName(model)
                .provider("openai")
                .kind(CustomModelPrice.Kind.FIXED)
                .inputPerMillion(input == null ? null : new BigDecimal(input))
                .customRates(List.of(rates))
                .build();
    }

    private static ModelPriceRow stored(CustomModelPrice price) {
        return ModelPriceRow.builder()
                .id(ID_GENERATOR.generateId())
                .price(price)
                .createdAt(NOW)
                .createdBy("admin")
                .lastUpdatedAt(NOW)
                .lastUpdatedBy("admin")
                .build();
    }

    private static ModelPriceFieldRow storedField(ModelPriceField field) {
        return ModelPriceFieldRow.builder()
                .id(ID_GENERATOR.generateId())
                .field(field)
                .createdAt(NOW)
                .createdBy("admin")
                .lastUpdatedAt(NOW)
                .lastUpdatedBy("admin")
                .build();
    }

    private static CustomModelPriceCatalogEntry rowEntryOf(CustomModelPriceCatalog catalog, String model) {
        return catalog.entries().stream()
                .filter(entry -> entry.model().equals(model) && entry.row() != null)
                .findFirst()
                .orElseThrow();
    }

    @Test
    void rowSentWithoutRatesKeepsTheSavedOnesAndANewRowGetsNone() {
        var saved = stored(fixed("gpt-5-mini", "1", rate("web_search_requests", "10")));
        var omittedSame = ModelPriceDraft.builder().price(fixed("GPT-5-MINI", "2")).customRatesOmitted(true).build();
        var omittedNew = ModelPriceDraft.builder().price(fixed("gpt-5", "2")).customRatesOmitted(true).build();
        var cleared = ModelPriceDraft.builder().price(fixed("gpt-5-mini", "2")).build();

        var kept = ModelPriceDiff.keepOmittedRates(List.of(saved), List.of(omittedSame, omittedNew));
        var notKept = ModelPriceDiff.keepOmittedRates(List.of(saved), List.of(cleared));

        assertThat(kept.get(0).price().customRates()).isEqualTo(saved.price().customRates());
        assertThat(kept.get(0).customRatesOmitted()).isFalse();
        assertThat(kept.get(1).price().customRates()).isEmpty();
        assertThat(notKept.get(0).price().customRates()).isEmpty();
    }

    @Test
    void rowSentWithoutRatesKeepsTheRatesOfTheStoredRowItUpdates() {
        var spelledAsRequested = stored(fixed("gpt-5-mini", "1", rate("web_search_requests", "10")));
        var withPrefix = stored(fixed("openai/gpt-5-mini", "1", rate("web_search_requests", "20")));
        var omitted = ModelPriceDraft.builder().price(fixed("gpt-5-mini", "2")).customRatesOmitted(true).build();

        var kept = ModelPriceDiff.keepOmittedRates(List.of(spelledAsRequested, withPrefix), List.of(omitted));
        var diff = ModelPriceDiff.of(List.of(spelledAsRequested, withPrefix), kept);

        assertThat(kept.getFirst().price().customRates()).isEqualTo(spelledAsRequested.price().customRates());
        assertThat(diff.updated().getFirst().before()).isEqualTo(spelledAsRequested);
    }

    @Test
    void rateChangeIsAnUpdateButTheSameRateWithMoreDigitsIsNot() {
        var saved = stored(fixed("gpt-5-mini", "1", rate("web_search_requests", "10.0000000000")));

        var same = ModelPriceDiff.of(List.of(saved), List.of(ModelPriceDraft.builder()
                .price(fixed("gpt-5-mini", "1", rate("web_search_requests", "10"))).build()));
        var changed = ModelPriceDiff.of(List.of(saved), List.of(ModelPriceDraft.builder()
                .price(fixed("gpt-5-mini", "1", rate("web_search_requests", "12"))).build()));

        assertThat(same.isEmpty()).isTrue();
        assertThat(changed.updated()).hasSize(1);
    }

    @Test
    void fieldDiffMatchesFieldsByKey() {
        var unchanged = storedField(WEB_SEARCHES);
        var relabelled = storedField(WEB_SEARCHES.toBuilder().fieldKey("frames").label("Frames").build());
        var dropped = storedField(WEB_SEARCHES.toBuilder().fieldKey("images").build());
        var relabel = relabelled.field().toBuilder().label("Video frames").build();
        var created = WEB_SEARCHES.toBuilder().fieldKey("minutes").unit(PricedFieldUnit.MINUTE).build();

        var diff = ModelPriceFieldDiff.of(List.of(unchanged, relabelled, dropped),
                List.of(WEB_SEARCHES, relabel, created));

        assertThat(diff).isEqualTo(ModelPriceFieldDiff.builder()
                .created(List.of(created))
                .updated(List.of(PricedFieldChange.builder().before(relabelled).after(relabel).build()))
                .deleted(List.of(dropped))
                .unchanged(List.of(unchanged))
                .build());
    }

    @Test
    void layersWithCustomRatesOffLeaveOutRatesAndFields() {
        var list = ModelPriceList.builder()
                .organizationId(ORGANIZATION_ID)
                .version(3)
                .rows(List.of(fixed("gpt-5-mini", "1", rate("web_search_requests", "10"))))
                .fields(List.of(WEB_SEARCHES))
                .build();

        var on = list.toLayers(true);
        var off = list.toLayers(false);

        assertThat(on.field("web_search_requests")).isEqualTo(WEB_SEARCHES);
        assertThat(off.field("web_search_requests")).isNull();
        Map<String, Integer> usage = Map.of("prompt_tokens", 1_000_000, "web_search_requests", 2_000);
        BigDecimal withRates = CostService.price("gpt-5-mini", "openai", usage, null, on, PriceLookupCaller.SPAN)
                .cost();
        BigDecimal withoutRates = CostService.price("gpt-5-mini", "openai", usage, null, off, PriceLookupCaller.SPAN)
                .cost();
        // 1M input tokens at $1 per 1M, plus 2,000 searches at $10 per 1,000 when custom rates are on
        assertThat(withoutRates).isEqualByComparingTo("1");
        assertThat(withRates).isEqualByComparingTo("21");
    }

    @Test
    void rowThatOnlySetRatesIsLeftOutWithCustomRatesOff() {
        var list = ModelPriceList.builder()
                .organizationId(ORGANIZATION_ID)
                .version(3)
                .rows(List.of(fixed("gpt-4o", null, rate("web_search_requests", "10"))))
                .fields(List.of(WEB_SEARCHES))
                .build();
        Map<String, Integer> usage = Map.of("web_search_requests", 3);
        var metadata = JsonUtils.createObjectNode();
        metadata.putObject("cost").put("currency", "USD").put("total_cost", 0.5);

        PricedCost priced = CostService.price("gpt-4o", "openai", usage, metadata, list.toLayers(false),
                PriceLookupCaller.SPAN);

        assertThat(list.toLayers(false).find("gpt-4o", "openai")).isNull();
        assertThat(priced.source()).isEqualTo(CostSource.METADATA);
        assertThat(priced.cost()).isEqualByComparingTo("0.5");
    }

    @Test
    void catalogListsARowTheToggleSetsAsideAsTheDefaultItsSpansPay() {
        var ratesOnly = stored(fixed("gpt-4o", null, rate("web_search_requests", "10")));
        var rows = ModelPriceRows.builder()
                .version(3)
                .rows(List.of(ratesOnly))
                .fields(List.of(storedField(WEB_SEARCHES)))
                .build();
        var gpt4oRates = CustomModelPriceRates.builder()
                .inputPrice("2.5")
                .outputPrice("10")
                .cacheReadPrice("1.25")
                .build();
        var listedRow = CustomModelPriceRow.builder()
                .id(ratesOnly.id())
                .model("gpt-4o")
                .provider("openai")
                .kind(CustomModelPrice.Kind.FIXED)
                .customRates(List.of(CustomModelPriceRate.builder().fieldKey("web_search_requests").rate("10").build()))
                .createdAt(NOW)
                .createdBy("admin")
                .lastUpdatedAt(NOW)
                .lastUpdatedBy("admin")
                .build();
        var override = CustomModelPriceCatalogEntry.builder()
                .model("gpt-4o")
                .provider("openai")
                .type(CustomModelPriceCatalogType.OVERRIDE)
                .mode("chat")
                .builtIn(gpt4oRates)
                .prices(gpt4oRates)
                .row(listedRow)
                .build();

        var on = rowEntryOf(ModelPriceCatalog.of(ORGANIZATION_ID, rows, true), "gpt-4o");
        var off = rowEntryOf(ModelPriceCatalog.of(ORGANIZATION_ID, rows, false), "gpt-4o");

        assertThat(on).isEqualTo(override);
        assertThat(off).isEqualTo(override.toBuilder()
                .type(CustomModelPriceCatalogType.DEFAULT)
                .row(listedRow.toBuilder().customRates(null).build())
                .build());
    }

    @Test
    void explanationListsWhatEachRateAdded() {
        var layers = PriceLayers.of(ORGANIZATION_ID, 3,
                List.of(fixed("gpt-5-mini", "1", rate("web_search_requests", "10"))), List.of(WEB_SEARCHES));
        var request = CustomModelPriceResolveRequest.builder()
                .model("gpt-5-mini")
                .provider("openai")
                .usage(Map.of("prompt_tokens", 1_000_000, "web_search_requests", 2_500))
                .build();

        var resolution = ModelPriceExplainer.explain(request, layers);

        assertThat(resolution.cost()).isEqualTo("26");
        assertThat(resolution.unitLines()).containsExactly(CustomModelPriceUnitLine.builder()
                .fieldKey("web_search_requests")
                .label("Web searches")
                .unit("request")
                .rate("10")
                .ratePer(1000)
                .amount(2_500)
                .cost("25")
                .build());
    }

    @Test
    void explanationListsTheOrganizationsAudioRateButNotOpiksOne() {
        // Audio input has a custom rate, audio output keeps Opik's $80/1M: both stay inside the token cost, and only
        // the organization's own rate gets a line.
        var layers = PriceLayers.of(ORGANIZATION_ID, 3,
                List.of(fixed("gpt-4o-audio-preview-2024-12-17", null, rate("audio_input_tokens", "20"),
                        rate("web_search_requests", "10"))),
                List.of(WEB_SEARCHES));
        var request = CustomModelPriceResolveRequest.builder()
                .model("gpt-4o-audio-preview-2024-12-17")
                .provider("openai")
                .usage(Map.of("prompt_tokens", 1000, "completion_tokens", 500,
                        "prompt_tokens_details.audio_tokens", 600, "completion_tokens_details.audio_tokens", 200,
                        "web_search_requests", 3))
                .build();

        var resolution = ModelPriceExplainer.explain(request, layers);

        var searchesLine = CustomModelPriceUnitLine.builder()
                .fieldKey("web_search_requests")
                .label("Web searches")
                .unit("request")
                .rate("10")
                .ratePer(1000)
                .amount(3)
                .cost("0.03")
                .build();
        var audioInputLine = CustomModelPriceUnitLine.builder()
                .fieldKey("audio_input_tokens")
                .label("Audio input tokens")
                .unit("token")
                .rate("20")
                .ratePer(1_000_000)
                .amount(600)
                .cost("0.012")
                .build();
        assertThat(resolution.unitLines()).containsExactly(audioInputLine, searchesLine);
        // The token cost is 400 × $2.50 + 600 × $20 + 300 × $10 + 200 × $80, per 1M: $0.032.
        assertThat(new BigDecimal(resolution.cost()))
                .isEqualByComparingTo(new BigDecimal("0.032").add(new BigDecimal(searchesLine.cost())));
    }

    @Test
    void videoSecondsOnAModelThatBillsTokensGetALineAsTheyBillOnTop() {
        var layers = PriceLayers.of(ORGANIZATION_ID, 3,
                List.of(fixed("gpt-5-mini", "1", rate("video_duration_seconds", "0.05"))), List.of());
        var request = CustomModelPriceResolveRequest.builder()
                .model("gpt-5-mini")
                .provider("openai")
                .usage(Map.of("prompt_tokens", 1_000_000, "video_duration_seconds", 8))
                .build();

        var resolution = ModelPriceExplainer.explain(request, layers);

        // 1M input tokens at $1 per 1M, plus 8 seconds at $0.05.
        assertThat(resolution.cost()).isEqualTo("1.4");
        assertThat(resolution.unitLines()).containsExactly(CustomModelPriceUnitLine.builder()
                .fieldKey("video_duration_seconds")
                .label("Video seconds")
                .unit("second")
                .rate("0.05")
                .ratePer(1)
                .amount(8)
                .cost("0.4")
                .build());
    }

    @Test
    void videoSecondsOnAVideoModelGetALineSoTheCardAddsUp() {
        var sora = CustomModelPrice.builder()
                .modelName("sora-2")
                .provider("openai")
                .kind(CustomModelPrice.Kind.FIXED)
                .customRates(List.of(rate("video_duration_seconds", "0.20")))
                .build();
        var request = CustomModelPriceResolveRequest.builder()
                .model("sora-2")
                .provider("openai")
                .usage(Map.of("video_duration_seconds", 8))
                .build();

        var resolution = ModelPriceExplainer.explain(request, PriceLayers.of(ORGANIZATION_ID, 3, List.of(sora),
                List.of()));

        // 8 seconds at $0.20 instead of the built-in $0.10, and no token cost.
        assertThat(resolution.cost()).isEqualTo("1.6");
        assertThat(resolution.unitLines()).containsExactly(CustomModelPriceUnitLine.builder()
                .fieldKey("video_duration_seconds")
                .label("Video seconds")
                .unit("second")
                .rate("0.2")
                .ratePer(1)
                .amount(8)
                .cost("1.6")
                .build());
        assertThat(resolution.match().type()).isEqualTo(CustomModelPriceCatalogType.OVERRIDE);
    }

    @Test
    void inputCharactersOnASpeechModelGetALineQuotedPerMillion() {
        var tts = CustomModelPrice.builder()
                .modelName("tts-1")
                .provider("openai")
                .kind(CustomModelPrice.Kind.FIXED)
                .customRates(List.of(rate("input_characters", "20"), rate("web_search_requests", "10")))
                .build();
        var request = CustomModelPriceResolveRequest.builder()
                .model("tts-1")
                .provider("openai")
                .usage(Map.of("input_characters", 1_000, "web_search_requests", 3))
                .build();

        var resolution = ModelPriceExplainer.explain(request,
                PriceLayers.of(ORGANIZATION_ID, 3, List.of(tts), List.of(WEB_SEARCHES)));

        // 1,000 characters at $20 per 1M, plus 3 searches at $10 per 1K.
        assertThat(resolution.cost()).isEqualTo("0.05");
        assertThat(resolution.unitLines()).containsExactly(
                CustomModelPriceUnitLine.builder()
                        .fieldKey("input_characters")
                        .label("Input characters")
                        .unit("character")
                        .rate("20")
                        .ratePer(1_000_000)
                        .amount(1_000)
                        .cost("0.02")
                        .build(),
                CustomModelPriceUnitLine.builder()
                        .fieldKey("web_search_requests")
                        .label("Web searches")
                        .unit("request")
                        .rate("10")
                        .ratePer(1000)
                        .amount(3)
                        .cost("0.03")
                        .build());
    }

    @Test
    void videoModelAtItsBuiltInRateGetsNoLine() {
        var sora = CustomModelPrice.builder()
                .modelName("sora-2")
                .provider("openai")
                .kind(CustomModelPrice.Kind.FIXED)
                .customRates(List.of(rate("web_search_requests", "10")))
                .build();
        var request = CustomModelPriceResolveRequest.builder()
                .model("sora-2")
                .provider("openai")
                .usage(Map.of("video_duration_seconds", 8))
                .build();

        var resolution = ModelPriceExplainer.explain(request,
                PriceLayers.of(ORGANIZATION_ID, 3, List.of(sora), List.of(WEB_SEARCHES)));

        assertThat(resolution.cost()).isEqualTo("0.8");
        assertThat(resolution.unitLines()).isNull();
    }

    @Test
    void customModelRowIsCustomAndAnAliasIsAnAlias() {
        var custom = fixed("acme-chat", "1", rate("web_search_requests", "10"));
        var alias = CustomModelPrice.builder()
                .modelName("acme-alias")
                .provider("openai")
                .kind(CustomModelPrice.Kind.ALIAS)
                .aliasModelName("acme-chat")
                .aliasProvider("openai")
                .build();
        var layers = PriceLayers.of(ORGANIZATION_ID, 3, List.of(custom, alias), List.of(WEB_SEARCHES));

        var customMatch = ModelPriceExplainer.explain(
                CustomModelPriceResolveRequest.builder().model("acme-chat").provider("openai").build(), layers)
                .match();
        var aliasMatch = ModelPriceExplainer.explain(
                CustomModelPriceResolveRequest.builder().model("acme-alias").provider("openai").build(), layers)
                .match();
        var builtInMatch = ModelPriceExplainer.explain(
                CustomModelPriceResolveRequest.builder().model("gpt-5-mini").provider("openai").build(), layers)
                .match();

        assertThat(customMatch.type()).isEqualTo(CustomModelPriceCatalogType.CUSTOM);
        assertThat(aliasMatch.type()).isEqualTo(CustomModelPriceCatalogType.ALIAS);
        assertThat(builtInMatch.row()).isNull();
        assertThat(builtInMatch.type()).isNull();
    }

    @Test
    void explanationQuotesTheTierRatesALongPromptBillsAt() {
        var gemini = CustomModelPrice.builder()
                .modelName("gemini-2.5-pro")
                .provider("gemini")
                .kind(CustomModelPrice.Kind.FIXED)
                .customRates(List.of(rate("reasoning_tokens", "5")))
                .build();
        var layers = PriceLayers.of(ORGANIZATION_ID, 3, List.of(gemini), List.of());
        var request = CustomModelPriceResolveRequest.builder()
                .model("gemini-2.5-pro")
                .provider("gemini")
                .usage(Map.of("original_usage.promptTokenCount", 250_000, "original_usage.candidatesTokenCount", 1000,
                        "original_usage.thoughtsTokenCount", 2000))
                .build();

        var resolution = ModelPriceExplainer.explain(request, layers);

        // 250K × $2.50 + 1K × $15 + 2K × $5, per 1M: the rates above 200K prompt tokens.
        assertThat(resolution.cost()).isEqualTo("0.65");
        assertThat(resolution.lines())
                .extracting(line -> line.name() + "=" + line.ratePerMillion())
                .contains("input=2.5", "output=15");
    }

    @Test
    void historySnapshotKeepsRatesAndFields() {
        var draft = ModelPriceDraft.builder()
                .price(fixed("gpt-5-mini", "1", rate("audio_input_tokens", "40"), rate("web_search_requests", "10")))
                .build();

        var readBack = ModelPriceHistorySnapshot.draftOf(ModelPriceHistorySnapshot.jsonOf(draft.price(), draft.note()));
        var fieldBack = ModelPriceHistorySnapshot.fieldOf(ModelPriceHistorySnapshot.fieldJsonOf(WEB_SEARCHES));

        assertThat(readBack.price().customRates())
                .extracting(CustomRate::fieldKey, saved -> saved.rate().stripTrailingZeros().toPlainString())
                .containsExactly(org.assertj.core.groups.Tuple.tuple("audio_input_tokens", "40"),
                        org.assertj.core.groups.Tuple.tuple("web_search_requests", "10"));
        assertThat(fieldBack).isEqualTo(WEB_SEARCHES);
    }
}
