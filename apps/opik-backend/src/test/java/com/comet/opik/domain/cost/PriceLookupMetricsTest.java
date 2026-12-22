package com.comet.opik.domain.cost;

import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.metrics.Meter;
import io.opentelemetry.sdk.metrics.SdkMeterProvider;
import io.opentelemetry.sdk.metrics.data.HistogramPointData;
import io.opentelemetry.sdk.metrics.data.LongPointData;
import io.opentelemetry.sdk.metrics.data.MetricData;
import io.opentelemetry.sdk.testing.exporter.InMemoryMetricReader;
import org.apache.commons.lang3.RandomStringUtils;
import org.apache.commons.lang3.RandomUtils;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

class PriceLookupMetricsTest {

    private static final AttributeKey<String> CALLER = AttributeKey.stringKey("caller");
    private static final AttributeKey<String> SOURCE = AttributeKey.stringKey("source");
    private static final AttributeKey<String> NAME_FORM = AttributeKey.stringKey("name_form");

    private final InMemoryMetricReader reader = InMemoryMetricReader.create();
    private final Meter meter = SdkMeterProvider.builder().registerMetricReader(reader).build().get("opik.cost");
    private final PriceLookupMetrics metrics = new PriceLookupMetrics(meter);
    private final PriceLookupCaller caller = PriceLookupCaller.values()[RandomUtils.secure().randomInt(0,
            PriceLookupCaller.values().length)];

    private static Stream<Arguments> builtInMatches() {
        return Stream.of(
                Arguments.of("gpt-5-mini-2025-08-07", "openai", "exact"),
                Arguments.of("GPT-5-MINI", "openai", "lower_cased"),
                Arguments.of("claude-sonnet-4.5", "anthropic", "normalized"),
                Arguments.of("gpt-5.2-2025-12-17", "openai", "date_stripped"),
                Arguments.of("anthropic.claude-opus-4-6-v1:0", "bedrock", "version_stripped"));
    }

    @ParameterizedTest(name = "{0} on {1}")
    @MethodSource("builtInMatches")
    void resolveForProviderCountsABuiltInMatchByTheNameFormItMatched(String modelName, String provider,
            String nameForm) {
        var actualMatch = metrics.resolveForProvider(modelName, ProviderRegistry.resolve(provider, modelName),
                PriceLayers.BUILT_IN_ONLY, caller, new HashMap<>());

        assertThat(actualMatch).isPresent();
        assertThat(lookups()).isEqualTo(Map.of(
                Attributes.of(CALLER, caller.getValue(), SOURCE, "built_in", NAME_FORM, nameForm), 1L));
        assertThat(durations()).isEqualTo(Map.of(Attributes.of(CALLER, caller.getValue(), SOURCE, "built_in"), 1L));
    }

    @Test
    void resolveForProviderCountsAnOrganizationRowAsSourceOrganization() {
        var modelName = RandomStringUtils.secure().nextAlphanumeric(32);
        var row = CustomModelPrice.builder()
                .modelName(modelName)
                .provider("openai")
                .kind(CustomModelPrice.Kind.FIXED)
                .inputPerMillion(BigDecimal.valueOf(RandomUtils.secure().randomInt(1, 100)))
                .build();
        var layers = PriceLayers.of(RandomStringUtils.secure().nextAlphanumeric(32), 1, List.of(row));

        var actualMatch = metrics.resolveForProvider(modelName, ProviderRegistry.resolve("openai", modelName), layers,
                caller, new HashMap<>());

        assertThat(actualMatch).hasValueSatisfying(match -> assertThat(match.customRow()).isEqualTo(row));
        assertThat(lookups()).isEqualTo(Map.of(
                Attributes.of(CALLER, caller.getValue(), SOURCE, "organization", NAME_FORM, "exact"), 1L));
        assertThat(durations()).isEqualTo(Map.of(
                Attributes.of(CALLER, caller.getValue(), SOURCE, "organization"), 1L));
    }

    @Test
    void resolveForProviderCountsAModelWithNoPriceAsSourceNone() {
        var modelName = RandomStringUtils.secure().nextAlphanumeric(32);

        var actualMatch = metrics.resolveForProvider(modelName, ProviderRegistry.resolve("openai", modelName),
                PriceLayers.BUILT_IN_ONLY, caller, new HashMap<>());

        assertThat(actualMatch).isEmpty();
        assertThat(lookups()).isEqualTo(Map.of(
                Attributes.of(CALLER, caller.getValue(), SOURCE, "none", NAME_FORM, "none"), 1L));
        assertThat(durations()).isEqualTo(Map.of(Attributes.of(CALLER, caller.getValue(), SOURCE, "none"), 1L));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "  "})
    void resolveForProviderRecordsNothingForASpanWithNoModel(String modelName) {
        var actualMatch = metrics.resolveForProvider(modelName, ProviderRegistry.resolve("openai", modelName),
                PriceLayers.BUILT_IN_ONLY, caller, new HashMap<>());

        assertThat(actualMatch).isEmpty();
        assertThat(reader.collectAllMetrics()).isEmpty();
    }

    @Test
    void resolveForProviderAddsRepeatedLookupsToOneSeries() {
        int lookupCount = RandomUtils.secure().randomInt(2, 20);

        for (int i = 0; i < lookupCount; i++) {
            metrics.resolveForProvider("GPT-5-MINI", ProviderRegistry.resolve("openai", "GPT-5-MINI"),
                    PriceLayers.BUILT_IN_ONLY, caller, new HashMap<>());
        }

        assertThat(lookups()).isEqualTo(Map.of(
                Attributes.of(CALLER, caller.getValue(), SOURCE, "built_in", NAME_FORM, "lower_cased"),
                (long) lookupCount));
    }

    @Test
    void resolveForProviderKeepsEachCallerInItsOwnSeries() {
        for (PriceLookupCaller lookupCaller : PriceLookupCaller.values()) {
            metrics.resolveForProvider("GPT-5-MINI", ProviderRegistry.resolve("openai", "GPT-5-MINI"),
                    PriceLayers.BUILT_IN_ONLY, lookupCaller, new HashMap<>());
        }

        assertThat(lookups()).isEqualTo(Map.of(
                Attributes.of(CALLER, "span", SOURCE, "built_in", NAME_FORM, "lower_cased"), 1L,
                Attributes.of(CALLER, "spend_limit", SOURCE, "built_in", NAME_FORM, "lower_cased"), 1L,
                Attributes.of(CALLER, "resolve", SOURCE, "built_in", NAME_FORM, "lower_cased"), 1L));
        assertThat(durations()).isEqualTo(Map.of(
                Attributes.of(CALLER, "span", SOURCE, "built_in"), 1L,
                Attributes.of(CALLER, "spend_limit", SOURCE, "built_in"), 1L,
                Attributes.of(CALLER, "resolve", SOURCE, "built_in"), 1L));
    }

    @Test
    void publishGaugesReportsTheBuiltInRowsAndTheToggle() {
        var enabled = new AtomicBoolean(false);
        PriceLookupMetrics.publishGauges(meter, enabled::get);

        assertThat(gauge("opik.cost.model_prices.built_in.rows"))
                .isEqualTo(ModelPriceTable.builtInPrices().size())
                .isPositive();
        assertThat(gauge("opik.cost.model_prices.enabled")).isZero();

        enabled.set(true);

        assertThat(gauge("opik.cost.model_prices.enabled")).isEqualTo(1);
    }

    @Test
    void aCachedLookupIsCountedButNotTimed() {
        var modelName = "gpt-5-mini-2025-08-07";
        Map<List<Object>, Optional<ModelPriceResolver.PriceMatch>> matches = new HashMap<>();
        int spans = RandomUtils.secure().randomInt(2, 10);

        for (int i = 0; i < spans; i++) {
            metrics.resolveForProvider(modelName, ProviderRegistry.resolve("openai", modelName),
                    PriceLayers.BUILT_IN_ONLY, caller, matches);
        }

        assertThat(lookups()).isEqualTo(Map.of(
                Attributes.of(CALLER, caller.getValue(), SOURCE, "built_in", NAME_FORM, "exact"), (long) spans));
        assertThat(durations()).isEqualTo(Map.of(Attributes.of(CALLER, caller.getValue(), SOURCE, "built_in"), 1L));
    }

    private Map<Attributes, Long> lookups() {
        return metric("opik.cost.price_lookups")
                .flatMap(data -> data.getLongSumData().getPoints().stream())
                .collect(Collectors.toMap(LongPointData::getAttributes, LongPointData::getValue));
    }

    private Map<Attributes, Long> durations() {
        var durations = metric("opik.cost.price_lookup.duration").toList();
        assertThat(durations).allSatisfy(data -> assertThat(data.getUnit()).isEqualTo("s"));
        return durations.stream()
                .flatMap(data -> data.getHistogramData().getPoints().stream())
                .collect(Collectors.toMap(HistogramPointData::getAttributes, HistogramPointData::getCount));
    }

    private long gauge(String name) {
        return metric(name)
                .flatMap(data -> data.getLongGaugeData().getPoints().stream())
                .map(LongPointData::getValue)
                .collect(Collectors.collectingAndThen(Collectors.toList(), values -> {
                    assertThat(values).hasSize(1);
                    return values.getFirst();
                }));
    }

    private Stream<MetricData> metric(String name) {
        return reader.collectAllMetrics().stream().filter(data -> data.getName().equals(name));
    }
}
