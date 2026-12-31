package com.comet.opik.domain.cost;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.lang.reflect.RecordComponent;
import java.math.BigDecimal;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

class ModelPriceTest {

    private static final ModelPrice WITHOUT_RATES = ModelPrice.defaultBuilder().promptTiers(List.of(tier())).build();

    private static ModelPrice.PromptTier tier() {
        return ModelPrice.PromptTier.builder()
                .threshold(200_000)
                .inputPrice(BigDecimal.ZERO)
                .outputPrice(BigDecimal.ZERO)
                .cacheCreationInputTokenPrice(BigDecimal.ZERO)
                .cacheReadInputTokenPrice(BigDecimal.ZERO)
                .build();
    }

    private static Stream<Arguments> pricesWithOneRate() {
        return Stream.concat(
                rateNames(ModelPrice.class).map(name -> Arguments.of(name, withRate(WITHOUT_RATES, name))),
                rateNames(ModelPrice.PromptTier.class).map(name -> Arguments.of("tier " + name,
                        WITHOUT_RATES.toBuilder().promptTiers(List.of(withRate(tier(), name))).build())));
    }

    // Read from the record, so a rate added later without hasEveryRateOf knowing it fails here.
    private static Stream<String> rateNames(Class<? extends Record> type) {
        return Arrays.stream(type.getRecordComponents())
                .filter(component -> component.getType() == BigDecimal.class)
                .map(RecordComponent::getName);
    }

    private static <T extends Record> T withRate(T price, String name) {
        try {
            var components = price.getClass().getRecordComponents();
            var values = new Object[components.length];
            for (int i = 0; i < components.length; i++) {
                values[i] = components[i].getName().equals(name)
                        ? BigDecimal.ONE
                        : components[i].getAccessor().invoke(price);
            }
            var types = Arrays.stream(components).map(RecordComponent::getType).toArray(Class[]::new);
            @SuppressWarnings("unchecked")
            var copy = (T) price.getClass().getDeclaredConstructor(types).newInstance(values);
            return copy;
        } catch (ReflectiveOperationException exception) {
            throw new IllegalStateException(exception);
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("pricesWithOneRate")
    void hasEveryRateOfComparesEachRate(String name, ModelPrice price) {
        assertThat(WITHOUT_RATES.hasEveryRateOf(price)).isFalse();
        assertThat(price.hasEveryRateOf(price)).isTrue();
        assertThat(price.hasEveryRateOf(WITHOUT_RATES)).isTrue();
    }
}
