package com.comet.opik.domain.cost;

import com.comet.opik.domain.token_usage.SpanUsageFactory;
import com.comet.opik.domain.token_usage.model.SpanUsage;
import com.fasterxml.jackson.databind.JsonNode;
import io.opentelemetry.api.GlobalOpenTelemetry;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.metrics.LongCounter;
import lombok.Builder;
import lombok.NonNull;
import lombok.extern.slf4j.Slf4j;

import javax.annotation.Nullable;

import java.math.BigDecimal;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

@Slf4j
public class CostService {
    // Usage priced although it contradicts its provider's format: shapes no format reads yet, or numbers that disagree.
    private static final LongCounter USAGE_WARNINGS = GlobalOpenTelemetry.get().getMeter(PriceLookupMetrics.METER)
            .counterBuilder("opik.cost.usage.warnings")
            .setDescription("Span usage priced despite not matching its provider's usage format (tagged by type)")
            .build();
    private static final AttributeKey<String> WARNING_TYPE_KEY = AttributeKey.stringKey("type");
    private static final PriceLookupMetrics PRICE_LOOKUPS = new PriceLookupMetrics(
            GlobalOpenTelemetry.get().getMeter(PriceLookupMetrics.METER));
    private static final ModelPrice DEFAULT_COST = ModelPrice.empty();

    // The span metadata keys pricing reads. A batch update reads only these from a stored span's metadata
    // (SpanDAO.PRICING_METADATA_COLUMNS), so a key pricing starts reading goes here too.
    public static final String METADATA_MODEL_KEY = "model";
    public static final String METADATA_COST_KEY = "cost";
    public static final Set<String> PRICING_METADATA_KEYS = Set.of(METADATA_MODEL_KEY, METADATA_COST_KEY);

    @Builder(toBuilder = true)
    private record Estimate(@NonNull BigDecimal cost, boolean fromOrganization, boolean pricedOnlyByFullName) {
    }

    /** Prices the usage as its provider's format reads it; the usage itself isn't changed. */
    public static BigDecimal calculateCost(@Nullable String modelName, @Nullable String provider,
            @Nullable Map<String, Integer> usage, @Nullable JsonNode metadata) {
        return price(modelName, provider, usage, metadata, PriceLayers.BUILT_IN_ONLY, PriceLookupCaller.SPAN).cost();
    }

    /**
     * Like {@link #calculateCost}, with the organization's prices layered over the built-in ones. A cost the
     * organization's rows decide for a span with usage is kept even at 0, as 0 is how they make a model free. A span
     * with no usage gives the rows nothing to price, so it keeps its metadata cost.
     */
    public static PricedCost price(@Nullable String modelName, @Nullable String provider,
            @Nullable Map<String, Integer> usage, @Nullable JsonNode metadata, @NonNull PriceLayers layers,
            @NonNull PriceLookupCaller caller) {
        return batchPricer(layers, caller).price(modelName, provider, usage, metadata);
    }

    /** Prices the spans of one batch, resolving each model and provider once for the batch. */
    public static BatchPricer batchPricer(@NonNull PriceLayers layers, @NonNull PriceLookupCaller caller) {
        return new BatchPricer(layers, caller);
    }

    static PricedCost price(@Nullable String modelName, @Nullable String provider,
            @Nullable Map<String, Integer> usage, @Nullable JsonNode metadata, @NonNull BatchPricer pricer) {
        Estimate estimate = estimateCost(modelName, provider, usage, pricer);
        if (estimate.fromOrganization() && hasUsage(usage)) {
            return PricedCost.builder().cost(estimate.cost()).source(CostSource.ORGANIZATION).build();
        }
        BigDecimal metadataCost = getCostFromMetadata(metadata);
        // A price that only the full name has just fills an empty cost, so the cost the client sent in the metadata stays.
        boolean metadataCostStays = estimate.pricedOnlyByFullName() && metadataCost.signum() != 0;
        if (estimate.cost().compareTo(BigDecimal.ZERO) > 0 && !metadataCostStays) {
            return PricedCost.builder().cost(estimate.cost()).source(CostSource.BUILT_IN).build();
        }
        return PricedCost.builder()
                .cost(metadataCost)
                .source(metadataCost.signum() == 0 ? CostSource.NONE : CostSource.METADATA)
                .build();
    }

    /**
     * The name to log an LLM call under when the provider answered as another model than the one requested. The
     * requested name, as that is the one the organization prices, unless only the reported name has a price: a router
     * such as {@code openrouter/auto} or a proxy's own alias has none, and would lose the cost of the model it led to.
     */
    public static String pricedModelName(@NonNull String requestedModel, @NonNull String reportedModel,
            @Nullable String provider, @NonNull PriceLayers layers) {
        return !hasPrice(requestedModel, provider, layers) && hasPrice(reportedModel, provider, layers)
                ? reportedModel
                : requestedModel;
    }

    private static boolean hasPrice(String modelName, @Nullable String provider, PriceLayers layers) {
        return ModelPriceResolver.resolve(modelName, provider, layers)
                .filter(match -> match.customRow() != null || match.price().hasTokenPrices())
                .isPresent();
    }

    static boolean hasUsage(@Nullable Map<String, Integer> usage) {
        return usage != null && usage.values().stream().anyMatch(count -> count != null && count > 0);
    }

    // Pricing runs while spans are ingested, so it never fails the caller: an error while pricing gives no estimate.
    private static Estimate estimateCost(@Nullable String modelName, @Nullable String provider,
            @Nullable Map<String, Integer> usage, BatchPricer pricer) {
        try {
            Optional<String> resolvedProvider = pricer.resolveProvider(provider, modelName);
            Optional<ModelPriceResolver.PriceMatch> match = PRICE_LOOKUPS.resolveForProvider(modelName,
                    resolvedProvider, pricer.layers(), pricer.caller(), pricer.matches())
                    .filter(found -> pricer.allowsFullNamePrices() || !found.pricedOnlyByFullName());
            ModelPrice modelPrice = match.map(ModelPriceResolver.PriceMatch::price).orElse(DEFAULT_COST);
            SpanUsage spanUsage = SpanUsageFactory.create(resolvedProvider.orElse(null), usage);
            spanUsage.warnings().forEach(warning -> USAGE_WARNINGS.add(1,
                    Attributes.of(WARNING_TYPE_KEY, warning.type().name())));
            boolean fromOrganization = match.map(ModelPriceResolver.PriceMatch::customRow).isPresent();
            return Estimate.builder()
                    .cost(modelPrice.calculator().apply(modelPrice, spanUsage)
                            .add(SpanCostCalculator.unitRatesCost(modelPrice, spanUsage)))
                    .fromOrganization(fromOrganization)
                    .pricedOnlyByFullName(match.map(ModelPriceResolver.PriceMatch::pricedOnlyByFullName).orElse(false))
                    .build();
        } catch (RuntimeException exception) {
            log.warn("Failed to estimate the cost of model '{}', provider '{}'", modelName, provider, exception);
            return Estimate.builder().cost(BigDecimal.ZERO).build();
        }
    }

    public static BigDecimal getCostFromMetadata(JsonNode metadata) {
        return Optional.ofNullable(metadata)
                .map(md -> md.get(METADATA_COST_KEY))
                .map(cost -> Optional.ofNullable(cost.get("currency"))
                        .map(JsonNode::asText)
                        .filter("USD"::equals)
                        .flatMap(currency -> Optional.ofNullable(cost.get("total_cost")))
                        .map(JsonNode::decimalValue)
                        .orElse(BigDecimal.ZERO))
                .orElse(BigDecimal.ZERO);
    }
}
