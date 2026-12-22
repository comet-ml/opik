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
import java.util.HashMap;
import java.util.List;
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
        return resolveForProvider(modelName, resolvedProvider, layers, caller, new HashMap<>());
    }

    /**
     * Like {@link #resolveForProvider(String, Optional, PriceLayers, PriceLookupCaller)}, answering from
     * {@code matches} when it already holds the model and provider. Every lookup is counted, a cached one included, so
     * the counter keeps counting spans; only a lookup that runs the resolver is timed, so the duration keeps measuring
     * the resolver.
     */
    Optional<PriceMatch> resolveForProvider(@Nullable String modelName, @NonNull Optional<String> resolvedProvider,
            @NonNull PriceLayers layers, @NonNull PriceLookupCaller caller,
            @NonNull Map<List<Object>, Optional<PriceMatch>> matches) {
        // Most spans name no model: counting them as lookups would bury the real misses under source none.
        if (StringUtils.isBlank(modelName)) {
            return Optional.empty();
        }
        CallerAttributes attributes = callerAttributes.get(caller);
        List<Object> key = List.of(modelName, resolvedProvider);
        Optional<PriceMatch> match = matches.get(key);
        if (match == null) {
            long start = System.nanoTime();
            match = ModelPriceResolver.resolveForProvider(modelName, resolvedProvider, layers);
            duration.record((System.nanoTime() - start) / 1e9, attributesOf(match, attributes).source());
            matches.put(key, match);
        }
        lookups.add(1, attributesOf(match, attributes).lookup());
        return match;
    }

    /** The source a match came from, decided once: the duration's attributes and the counter's, with the name form. */
    private MatchAttributes attributesOf(Optional<PriceMatch> match, CallerAttributes attributes) {
        if (match.isEmpty()) {
            return MatchAttributes.builder().source(attributes.noPriceSource()).lookup(attributes.noPrice()).build();
        }
        var nameForm = match.get().nameForm();
        return match.get().customRow() != null
                ? MatchAttributes.builder()
                        .source(attributes.organizationSource())
                        .lookup(attributes.organizationMatches().get(nameForm))
                        .build()
                : MatchAttributes.builder()
                        .source(attributes.builtInSource())
                        .lookup(attributes.builtInMatches().get(nameForm))
                        .build();
    }

    /** A match's attributes: {@code source} for the duration histogram, {@code lookup} for the counter. */
    @Builder(toBuilder = true)
    private record MatchAttributes(@NonNull Attributes source, @NonNull Attributes lookup) {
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

    // Built once per caller at start-up, so a lookup builds no attribute sets.
    @Builder(toBuilder = true)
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
