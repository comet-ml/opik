package com.comet.opik.domain.cost;

import com.comet.opik.api.modelprice.CustomModelPriceAliasOf;
import com.comet.opik.api.modelprice.CustomModelPriceRow;
import org.apache.commons.lang3.RandomStringUtils;
import org.junit.jupiter.api.Named;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.math.BigDecimal;
import java.util.Locale;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

class ModelPriceHistorySnapshotTest {

    private static final String MODEL = RandomStringUtils.secure().nextAlphanumeric(10).toLowerCase(Locale.ROOT);
    private static final String TARGET = RandomStringUtils.secure().nextAlphanumeric(10).toLowerCase(Locale.ROOT);
    private static final String NOTE = RandomStringUtils.secure().nextAlphanumeric(20);

    private static CustomModelPrice.CustomModelPriceBuilder saved(String provider, CustomModelPrice.Kind kind) {
        return CustomModelPrice.builder().modelName(MODEL).provider(provider).kind(kind);
    }

    private static ModelPriceDraft draft(CustomModelPrice.CustomModelPriceBuilder price) {
        return ModelPriceDraft.builder().price(price.build()).build();
    }

    private static CustomModelPriceRow.CustomModelPriceRowBuilder listed(String provider,
            CustomModelPrice.Kind kind) {
        return CustomModelPriceRow.builder().model(MODEL).provider(provider).kind(kind);
    }

    private static CustomModelPriceAliasOf aliasOf(String model, String provider) {
        return CustomModelPriceAliasOf.builder().model(model).provider(provider).build();
    }

    private static CustomModelPriceRow listedFrom(String snapshot) {
        return ModelPriceMapper.INSTANCE.toRow(ModelPriceHistorySnapshot.draftOf(snapshot));
    }

    static Stream<Arguments> savedRows() {
        return Stream.of(
                Arguments.of(Named.of("fixed with every price, the tiny one kept in full",
                        draft(saved("openai", CustomModelPrice.Kind.FIXED)
                                .inputPerMillion(new BigDecimal("0.0000000001"))
                                .outputPerMillion(new BigDecimal("8.000"))
                                .cacheReadPerMillion(new BigDecimal("1.25"))
                                .cacheWritePerMillion(new BigDecimal("100000")))
                                .toBuilder()
                                .note(NOTE)
                                .build()),
                        listed("openai", CustomModelPrice.Kind.FIXED)
                                .inputPrice("0.0000000001")
                                .outputPrice("8")
                                .cacheReadPrice("1.25")
                                .cacheWritePrice("100000")
                                .note(NOTE)
                                .build()),
                Arguments.of(Named.of("prices left out stay absent",
                        draft(saved("openai", CustomModelPrice.Kind.FIXED).outputPerMillion(new BigDecimal("0.6")))),
                        listed("openai", CustomModelPrice.Kind.FIXED).outputPrice("0.6").build()),
                Arguments.of(Named.of("any provider",
                        draft(saved(CustomModelPrice.ANY_PROVIDER, CustomModelPrice.Kind.FIXED)
                                .inputPerMillion(BigDecimal.ZERO))),
                        listed("", CustomModelPrice.Kind.FIXED).inputPrice("0").build()),
                Arguments.of(Named.of("alias with its target's provider",
                        draft(saved("bifrost", CustomModelPrice.Kind.ALIAS)
                                .aliasModelName(TARGET)
                                .aliasProvider("openai"))),
                        listed("bifrost", CustomModelPrice.Kind.ALIAS).aliasOf(aliasOf(TARGET, "openai")).build()),
                Arguments.of(Named.of("alias on the span's own provider",
                        draft(saved(CustomModelPrice.ANY_PROVIDER, CustomModelPrice.Kind.ALIAS)
                                .aliasModelName(TARGET)
                                .aliasProvider(CustomModelPrice.SPAN_PROVIDER))),
                        listed("", CustomModelPrice.Kind.ALIAS).aliasOf(aliasOf(TARGET, "")).build()));
    }

    @ParameterizedTest
    @MethodSource("savedRows")
    void readBackReturnsTheSavedRowInTheListedShape(ModelPriceDraft saved, CustomModelPriceRow expected) {
        var snapshot = ModelPriceHistorySnapshot.jsonOf(saved.price(), saved.note());

        assertThat(listedFrom(snapshot)).isEqualTo(expected);
    }

    @Test
    void readBackTakesPricesStoredAsNumbersOrStringsAndIgnoresUnknownFields() {
        var snapshot = """
                {"model": "%s", "provider": "openai", "kind": "fixed", "input_price": 0.6, "output_price": "8.50",
                 "dropped_field": true}
                """.formatted(MODEL);

        assertThat(listedFrom(snapshot))
                .isEqualTo(listed("openai", CustomModelPrice.Kind.FIXED).inputPrice("0.6").outputPrice("8.5").build());
    }

    @Test
    void draftOfIsNullWithoutSnapshot() {
        assertThat(ModelPriceHistorySnapshot.draftOf(null)).isNull();
    }
}
