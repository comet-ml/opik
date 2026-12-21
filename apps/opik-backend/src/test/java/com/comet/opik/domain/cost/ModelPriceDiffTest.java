package com.comet.opik.domain.cost;

import com.comet.opik.domain.IdGenerator;
import com.comet.opik.domain.TestIdGeneratorFactory;
import org.apache.commons.lang3.RandomStringUtils;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Locale;

import static org.assertj.core.api.Assertions.assertThat;

class ModelPriceDiffTest {

    private static final IdGenerator ID_GENERATOR = TestIdGeneratorFactory.create();
    private static final Instant CREATED_AT = Instant.now().truncatedTo(ChronoUnit.MICROS);
    private static final String CREATED_BY = RandomStringUtils.secure().nextAlphanumeric(10);
    private static final String PROVIDER = randomName();

    private static String randomName() {
        return RandomStringUtils.secure().nextAlphanumeric(10).toLowerCase(Locale.ROOT);
    }

    private static ModelPriceDraft requested(String modelName, String inputPerMillion) {
        return ModelPriceDraft.builder()
                .price(CustomModelPrice.builder()
                        .modelName(modelName)
                        .provider(PROVIDER)
                        .kind(CustomModelPrice.Kind.FIXED)
                        .inputPerMillion(new BigDecimal(inputPerMillion))
                        .build())
                .build();
    }

    private static ModelPriceRow stored(String modelName, String inputPerMillion) {
        return ModelPriceRow.builder()
                .id(ID_GENERATOR.generateId())
                .price(requested(modelName, inputPerMillion).price())
                .createdAt(CREATED_AT)
                .createdBy(CREATED_BY)
                .lastUpdatedAt(CREATED_AT)
                .lastUpdatedBy(CREATED_BY)
                .build();
    }

    @Test
    void ofSortsRequestedRowsIntoCreatedUpdatedDeletedAndUnchanged() {
        var same = stored(randomName(), "1.0000000000");
        var changed = stored(randomName(), "2.00");
        var dropped = stored(randomName(), "3.00");
        var changedTo = requested(changed.price().modelName(), "2.50");
        var created = requested(randomName(), "4.00");

        var diff = ModelPriceDiff.of(List.of(same, changed, dropped),
                List.of(requested(same.price().modelName(), "1.00"), changedTo, created));

        assertThat(diff).isEqualTo(ModelPriceDiff.builder()
                .created(List.of(created))
                .updated(List.of(ModelPriceChange.builder().before(changed).after(changedTo).build()))
                .deleted(List.of(dropped))
                .unchanged(List.of(same))
                .build());
    }

    @Test
    void ofTheStoredRowsAgainIsEmpty() {
        var row = stored(randomName(), "1.00");

        var diff = ModelPriceDiff.of(List.of(row), List.of(requested(row.price().modelName(), "1.00")));

        assertThat(diff.isEmpty()).isTrue();
        assertThat(diff.unchanged()).containsExactly(row);
    }

    @Test
    void ofAChangedNoteIsAnUpdate() {
        var row = stored(randomName(), "1.00");
        var withNote = requested(row.price().modelName(), "1.00").toBuilder()
                .note(RandomStringUtils.secure().nextAlphanumeric(20))
                .build();

        var diff = ModelPriceDiff.of(List.of(row), List.of(withNote));

        assertThat(diff.updated()).containsExactly(ModelPriceChange.builder().before(row).after(withNote).build());
    }

    @Test
    void ofAnEmptyRequestDeletesEveryStoredRow() {
        var first = stored(randomName(), "1.00");
        var second = stored(randomName(), "2.00");

        var diff = ModelPriceDiff.of(List.of(first, second), List.of());

        assertThat(diff.deleted()).containsExactly(first, second);
    }

    @Test
    void ofARowRetypedWithAPrefixUpdatesTheStoredRow() {
        var row = stored(randomName(), "1.00");
        var retyped = randomName() + "/" + row.price().modelName();

        var diff = ModelPriceDiff.of(List.of(row), List.of(requested(retyped, "1.00")));

        assertThat(diff).isEqualTo(ModelPriceDiff.builder()
                .created(List.of())
                .updated(List.of(ModelPriceChange.builder()
                        .before(row)
                        .after(requested(retyped, "1.00"))
                        .build()))
                .deleted(List.of())
                .unchanged(List.of())
                .build());
    }

    @Test
    void ofARowRetypedInAnotherCaseUpdatesTheStoredRow() {
        var row = stored("model-" + randomName(), "1.00");
        var retyped = row.price().modelName().toUpperCase(Locale.ROOT);

        var diff = ModelPriceDiff.of(List.of(row), List.of(requested(retyped, "1.00")));

        assertThat(diff).isEqualTo(ModelPriceDiff.builder()
                .created(List.of())
                .updated(List.of(ModelPriceChange.builder()
                        .before(row)
                        .after(requested(retyped, "1.00"))
                        .build()))
                .deleted(List.of())
                .unchanged(List.of())
                .build());
    }

    @Test
    void ofTwoStoredRowsWithOneLookupKeyKeepsTheOneSpelledAsRequested() {
        var name = randomName();
        var spelledAsRequested = stored(name, "1.00");
        var withPrefix = stored(randomName() + "/" + name, "2.00");

        var diff = ModelPriceDiff.of(List.of(withPrefix, spelledAsRequested), List.of(requested(name, "1.00")));

        assertThat(diff).isEqualTo(ModelPriceDiff.builder()
                .created(List.of())
                .updated(List.of())
                .deleted(List.of(withPrefix))
                .unchanged(List.of(spelledAsRequested))
                .build());
    }

    // OTel ingestion stored these semconv names as span providers, so rows may have been saved under them
    @ParameterizedTest(name = "a row stored under {0} matches its draft resolved to {1}")
    @CsvSource({"moonshot_ai, moonshot", "ibm.watsonx.ai, watsonx"})
    void ofARowStoredUnderAProviderAliasMatchesItsResolvedDraft(String alias, String provider) {
        var draft = requested("model-" + randomName(), "1.00");
        var row = stored(draft.price().modelName(), "1.00").toBuilder()
                .price(draft.price().toBuilder().provider(alias).build())
                .build();

        var diff = ModelPriceDiff.of(List.of(row), List.of(draft.toBuilder()
                .price(draft.price().toBuilder().provider(provider).build())
                .build()));

        assertThat(diff).isEqualTo(ModelPriceDiff.builder()
                .created(List.of())
                .updated(List.of())
                .deleted(List.of())
                .unchanged(List.of(row))
                .build());
    }

    @ParameterizedTest(name = "a row stored under {0} keeps its custom rates when a draft under {1} omits them")
    @CsvSource({"moonshot_ai, moonshot", "ibm.watsonx.ai, watsonx"})
    void keepOmittedRatesFillsThemFromARowStoredUnderAProviderAlias(String alias, String provider) {
        var rate = CustomRate.builder().fieldKey("audio_input_tokens").rate(new BigDecimal("40")).build();
        var draft = requested("model-" + randomName(), "1.00");
        var row = stored(draft.price().modelName(), "1.00").toBuilder()
                .price(draft.price().toBuilder().provider(alias).customRates(List.of(rate)).build())
                .build();
        var omitted = draft.toBuilder()
                .price(draft.price().toBuilder().provider(provider).build())
                .customRatesOmitted(true)
                .build();

        var complete = ModelPriceDiff.keepOmittedRates(List.of(row), List.of(omitted));

        assertThat(complete).containsExactly(omitted.toBuilder()
                .price(omitted.price().toBuilder().customRates(List.of(rate)).build())
                .customRatesOmitted(false)
                .build());
    }

    @Test
    void ofARowStoredUnderTheRequestedProviderWinsOverOneUnderItsAlias() {
        var draft = requested("model-" + randomName(), "1.00");
        var canonicalPrice = draft.price().toBuilder().provider("moonshot").build();
        var alias = stored(draft.price().modelName(), "1.00").toBuilder()
                .price(canonicalPrice.toBuilder().provider("moonshot_ai").build())
                .build();
        var canonical = stored(draft.price().modelName(), "1.00").toBuilder().price(canonicalPrice).build();

        var diff = ModelPriceDiff.of(List.of(alias, canonical),
                List.of(draft.toBuilder().price(canonicalPrice).build()));

        assertThat(diff).isEqualTo(ModelPriceDiff.builder()
                .created(List.of())
                .updated(List.of())
                .deleted(List.of(alias))
                .unchanged(List.of(canonical))
                .build());
    }

    @Test
    void keepOmittedRatesTakesThemFromTheRowUnderTheRequestedProviderOverItsAlias() {
        var aliasRate = CustomRate.builder().fieldKey("audio_input_tokens").rate(new BigDecimal("40")).build();
        var canonicalRate = CustomRate.builder().fieldKey("audio_input_tokens").rate(new BigDecimal("20")).build();
        var draft = requested("model-" + randomName(), "1.00");
        var canonicalPrice = draft.price().toBuilder().provider("moonshot").build();
        var alias = stored(draft.price().modelName(), "1.00").toBuilder()
                .price(canonicalPrice.toBuilder().provider("moonshot_ai").customRates(List.of(aliasRate)).build())
                .build();
        var canonical = stored(draft.price().modelName(), "1.00").toBuilder()
                .price(canonicalPrice.toBuilder().customRates(List.of(canonicalRate)).build())
                .build();
        var omitted = draft.toBuilder().price(canonicalPrice).customRatesOmitted(true).build();

        var complete = ModelPriceDiff.keepOmittedRates(List.of(alias, canonical), List.of(omitted));

        assertThat(complete).containsExactly(omitted.toBuilder()
                .price(canonicalPrice.toBuilder().customRates(List.of(canonicalRate)).build())
                .customRatesOmitted(false)
                .build());
    }
}
