package com.comet.opik.domain.cost;

import com.comet.opik.api.modelprice.CustomModelPriceResolveRequest;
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

/** Storage-side pieces of custom rates: keeping omitted rates, the field diff, the cache shape and the explanation. */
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
            .partOf(UnitRatePartOf.NONE)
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
        BigDecimal withRates = CostService.price("gpt-5-mini", "openai", usage, null, on).cost();
        BigDecimal withoutRates = CostService.price("gpt-5-mini", "openai", usage, null, off).cost();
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

        PricedCost priced = CostService.price("gpt-4o", "openai", usage, metadata, list.toLayers(false));

        assertThat(list.toLayers(false).find("gpt-4o", "openai")).isNull();
        assertThat(priced.source()).isEqualTo(CostSource.METADATA);
        assertThat(priced.cost()).isEqualByComparingTo("0.5");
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
                .partOf("none")
                .amount(2_500)
                .billed(2_500)
                .cost("25")
                .textCredit("0")
                .capped(false)
                .build());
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
