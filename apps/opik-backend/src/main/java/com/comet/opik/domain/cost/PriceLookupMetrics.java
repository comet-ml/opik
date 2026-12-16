package com.comet.opik.domain.cost;

import com.comet.opik.domain.cost.ModelPriceResolver.NameForm;
import com.comet.opik.domain.cost.ModelPriceResolver.PriceMatch;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.metrics.DoubleHistogram;
import io.opentelemetry.api.metrics.LongCounter;
import io.opentelemetry.api.metrics.Meter;
import lombok.Builder;
import lombok.NonNull;
import org.apache.commons.lang3.StringUtils;

import javax.annotation.Nullable;

import java.util.EnumMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.function.BooleanSupplier;

// Attributes carry only the caller, the source and the matched name form, never a model or organization, so the
// counter has at most 45 series per pod.
class PriceLookupMetrics {

    static final String METER = "opik.cost";
    static final String DURATION = "opik.cost.price_lookup.duration";
    static final String LOOKUPS = "opik.cost.price_lookups";
    static final String BUILT_IN_ROWS = "opik.cost.model_prices.built_in.rows";
    static final String ENABLED = "opik.cost.model_prices.enabled";
    static final AttributeKey<String> CALLER = AttributeKey.stringKey("caller");
    static final AttributeKey<String> SOURCE = AttributeKey.stringKey("source");
    static final AttributeKey<String> NAME_FORM = AttributeKey.stringKey("name_form");
    static final String ORGANIZATION = "organization";
    static final String BUILT_IN = "built_in";
    static final String NONE = "none";

    private final DoubleHistogram duration;
    private final LongCounter lookups;
    private final Map<PriceLookupCaller, CallerAttributes> callerAttributes = new EnumMap<>(PriceLookupCaller.class);

    PriceLookupMetrics(@NonNull Meter meter) {
        // No explicit bucket advice: advice wins over the exponential aggregation the backend exports (see
        // opik-otel-views.yaml), and exponential buckets already resolve lookups that take microseconds.
        this.duration = meter.histogramBuilder(DURATION)
                .setUnit("s")
                .setDescription("""
                        Time to find a model's price, by caller (span, spend_limit or resolve) and source \
                        (organization, built_in or none)""")
                .build();
        this.lookups = meter.counterBuilder(LOOKUPS)
                .setDescription("""
                        Price lookups by caller (span, spend_limit or resolve), source (organization, built_in or \
                        none) and the name form that matched: exact, lower_cased, normalized, date_stripped, \
                        version_stripped or a mix""")
                .build();
        for (PriceLookupCaller caller : PriceLookupCaller.values()) {
            callerAttributes.put(caller, CallerAttributes.of(caller));
        }
    }

    Optional<PriceMatch> resolveForProvider(@Nullable String modelName, @NonNull Optional<String> resolvedProvider,
            @NonNull PriceLayers layers, @NonNull PriceLookupCaller caller) {
        // Most spans name no model: counting them as lookups would bury the real misses under source none.
        if (StringUtils.isBlank(modelName)) {
            return Optional.empty();
        }
        long start = System.nanoTime();
        Optional<PriceMatch> match = ModelPriceResolver.resolveForProvider(modelName, resolvedProvider, layers);
        double seconds = (System.nanoTime() - start) / 1e9;
        CallerAttributes attributes = callerAttributes.get(caller);
        if (match.isEmpty()) {
            duration.record(seconds, attributes.noPriceSource());
            lookups.add(1, attributes.noPrice());
        } else if (match.get().customRow() != null) {
            duration.record(seconds, attributes.organizationSource());
            lookups.add(1, attributes.organizationMatches().get(match.get().nameForm()));
        } else {
            duration.record(seconds, attributes.builtInSource());
            lookups.add(1, attributes.builtInMatches().get(match.get().nameForm()));
        }
        return match;
    }

    static void publishGauges(@NonNull Meter meter, @NonNull BooleanSupplier modelPricesEnabled) {
        meter.gaugeBuilder(BUILT_IN_ROWS)
                .ofLongs()
                .setDescription("Rows in the built-in model price table, loaded once at start-up")
                .buildWithCallback(measurement -> measurement.record(ModelPriceTable.builtInPrices().size()));
        // The toggle is read from config, so this is how a dashboard marks when it went on.
        meter.gaugeBuilder(ENABLED)
                .ofLongs()
                .setDescription("1 while custom model prices (serviceToggles.modelPricesEnabled) are on, else 0")
                .buildWithCallback(measurement -> measurement.record(modelPricesEnabled.getAsBoolean() ? 1 : 0));
    }

    // Built once per caller at start-up, so a lookup allocates nothing for its metrics.
    @Builder
    private record CallerAttributes(
            @NonNull Attributes organizationSource,
            @NonNull Attributes builtInSource,
            @NonNull Attributes noPriceSource,
            @NonNull Attributes noPrice,
            @NonNull Map<NameForm, Attributes> organizationMatches,
            @NonNull Map<NameForm, Attributes> builtInMatches) {

        static CallerAttributes of(PriceLookupCaller caller) {
            String callerValue = caller.getValue();
            Map<NameForm, Attributes> organizationMatches = new EnumMap<>(NameForm.class);
            Map<NameForm, Attributes> builtInMatches = new EnumMap<>(NameForm.class);
            for (NameForm form : NameForm.values()) {
                String formName = form.name().toLowerCase(Locale.ROOT);
                organizationMatches.put(form,
                        Attributes.of(CALLER, callerValue, SOURCE, ORGANIZATION, NAME_FORM, formName));
                builtInMatches.put(form, Attributes.of(CALLER, callerValue, SOURCE, BUILT_IN, NAME_FORM, formName));
            }
            return CallerAttributes.builder()
                    .organizationSource(Attributes.of(CALLER, callerValue, SOURCE, ORGANIZATION))
                    .builtInSource(Attributes.of(CALLER, callerValue, SOURCE, BUILT_IN))
                    .noPriceSource(Attributes.of(CALLER, callerValue, SOURCE, NONE))
                    .noPrice(Attributes.of(CALLER, callerValue, SOURCE, NONE, NAME_FORM, NONE))
                    .organizationMatches(organizationMatches)
                    .builtInMatches(builtInMatches)
                    .build();
        }
    }
}
