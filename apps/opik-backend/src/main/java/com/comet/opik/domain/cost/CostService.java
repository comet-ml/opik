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
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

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

    @Builder(toBuilder = true)
    private record Estimate(@NonNull BigDecimal cost, boolean fromOrganization) {
    }

    /** Prices the usage as its provider's format reads it; the usage itself isn't changed. */
    public static BigDecimal calculateCost(@Nullable String modelName, @Nullable String provider,
            @Nullable Map<String, Integer> usage, @Nullable JsonNode metadata) {
        return price(modelName, provider, usage, metadata, PriceLayers.BUILT_IN_ONLY).cost();
    }

    /**
     * Like {@link #calculateCost}, with the organization's prices layered over the built-in ones. A cost the
     * organization's rows decide for a span with usage is kept even at 0, as 0 is how they make a model free. A span
     * with no usage gives the rows nothing to price, so it keeps its metadata cost.
     */
    public static PricedCost price(@Nullable String modelName, @Nullable String provider,
            @Nullable Map<String, Integer> usage, @Nullable JsonNode metadata, @NonNull PriceLayers layers) {
        return price(modelName, provider, usage, metadata, layers, null);
    }

    /** Prices the spans of one batch, resolving each model and provider once for the batch. */
    public static BatchPricer batchPricer(@NonNull PriceLayers layers) {
        return new BatchPricer(layers);
    }

    /**
     * {@link #price} for the spans of one batch. A batch repeats a few models, and a model's provider and price
     * depend only on the model, the provider and the batch's price layers, so each pair is resolved once. Used by
     * one thread: the rows of a batch are mapped one after another.
     */
    public static final class BatchPricer {
        private final PriceLayers layers;
        private final Map<List<String>, Optional<String>> providers = new HashMap<>();
        private final Map<List<Object>, Optional<ModelPriceResolver.PriceMatch>> matches = new HashMap<>();

        private BatchPricer(PriceLayers layers) {
            this.layers = layers;
        }

        public PriceLayers layers() {
            return layers;
        }

        public PricedCost price(@Nullable String modelName, @Nullable String provider,
                @Nullable Map<String, Integer> usage, @Nullable JsonNode metadata) {
            return CostService.price(modelName, provider, usage, metadata, layers, this);
        }

        private Optional<String> resolveProvider(@Nullable String provider, @Nullable String modelName) {
            return providers.computeIfAbsent(Arrays.asList(provider, modelName),
                    __ -> ProviderRegistry.resolve(provider, modelName));
        }
    }

    private static PricedCost price(@Nullable String modelName, @Nullable String provider,
            @Nullable Map<String, Integer> usage, @Nullable JsonNode metadata, PriceLayers layers,
            @Nullable BatchPricer batch) {
        Estimate estimate = estimateCost(modelName, provider, usage, layers, batch);
        if (estimate.fromOrganization() && hasUsage(usage)) {
            return PricedCost.builder().cost(estimate.cost()).source(CostSource.ORGANIZATION).build();
        }
        if (estimate.cost().compareTo(BigDecimal.ZERO) > 0) {
            return PricedCost.builder().cost(estimate.cost()).source(CostSource.BUILT_IN).build();
        }
        BigDecimal metadataCost = getCostFromMetadata(metadata);
        return PricedCost.builder()
                .cost(metadataCost)
                .source(metadataCost.signum() == 0 ? CostSource.NONE : CostSource.METADATA)
                .build();
    }

    static boolean hasUsage(@Nullable Map<String, Integer> usage) {
        return usage != null && usage.values().stream().anyMatch(count -> count != null && count > 0);
    }

    // Pricing runs while spans are ingested, so it never fails the caller: an error while pricing gives no estimate.
    private static Estimate estimateCost(@Nullable String modelName, @Nullable String provider,
            @Nullable Map<String, Integer> usage, PriceLayers layers, @Nullable BatchPricer batch) {
        try {
            Optional<String> resolvedProvider = batch == null
                    ? ProviderRegistry.resolve(provider, modelName)
                    : batch.resolveProvider(provider, modelName);
            Optional<ModelPriceResolver.PriceMatch> match = PRICE_LOOKUPS.resolveForProvider(modelName,
                    resolvedProvider, layers, batch == null ? null : batch.matches);
            ModelPrice modelPrice = match.map(ModelPriceResolver.PriceMatch::price).orElse(DEFAULT_COST);
            SpanUsage spanUsage = SpanUsageFactory.create(resolvedProvider.orElse(null), usage);
            spanUsage.warnings().forEach(warning -> USAGE_WARNINGS.add(1,
                    Attributes.of(WARNING_TYPE_KEY, warning.type().name())));
            boolean fromOrganization = match.map(ModelPriceResolver.PriceMatch::customRow).isPresent();
            return Estimate.builder()
                    .cost(modelPrice.calculator().apply(modelPrice, spanUsage)
                            .add(SpanCostCalculator.unitRatesCost(modelPrice, spanUsage)))
                    .fromOrganization(fromOrganization)
                    .build();
        } catch (RuntimeException exception) {
            log.warn("Failed to estimate the cost of model '{}', provider '{}'", modelName, provider, exception);
            return Estimate.builder().cost(BigDecimal.ZERO).build();
        }
    }

    public static BigDecimal getCostFromMetadata(JsonNode metadata) {
        return Optional.ofNullable(metadata)
                .map(md -> md.get("cost"))
                .map(cost -> Optional.ofNullable(cost.get("currency"))
                        .map(JsonNode::asText)
                        .filter("USD"::equals)
                        .flatMap(currency -> Optional.ofNullable(cost.get("total_cost")))
                        .map(JsonNode::decimalValue)
                        .orElse(BigDecimal.ZERO))
                .orElse(BigDecimal.ZERO);
    }
}
