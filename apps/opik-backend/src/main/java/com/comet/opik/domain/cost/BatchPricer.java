package com.comet.opik.domain.cost;

import com.fasterxml.jackson.databind.JsonNode;
import lombok.NonNull;

import javax.annotation.Nullable;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * {@link CostService#price} for the spans of one batch. A batch repeats a few models, and a model's provider and price
 * depend only on the model, the provider and the batch's price layers, so each pair is resolved once. Used by one
 * thread: the rows of a batch are mapped one after another. Created by
 * {@link CostService#batchPricer(PriceLayers, PriceLookupCaller)}.
 */
public final class BatchPricer {

    private final PriceLayers layers;
    private final PriceLookupCaller caller;
    private final Map<ProviderKey, Optional<String>> providers = new HashMap<>();
    private final Map<List<Object>, Optional<ModelPriceResolver.PriceMatch>> matches = new HashMap<>();

    BatchPricer(@NonNull PriceLayers layers, @NonNull PriceLookupCaller caller) {
        this.layers = layers;
        this.caller = caller;
    }

    public PriceLayers layers() {
        return layers;
    }

    public PricedCost price(@Nullable String modelName, @Nullable String provider,
            @Nullable Map<String, Integer> usage, @Nullable JsonNode metadata) {
        return CostService.price(modelName, provider, usage, metadata, this);
    }

    PriceLookupCaller caller() {
        return caller;
    }

    Optional<String> resolveProvider(@Nullable String provider, @Nullable String modelName) {
        return providers.computeIfAbsent(new ProviderKey(provider, modelName),
                __ -> ProviderRegistry.resolve(provider, modelName));
    }

    Map<List<Object>, Optional<ModelPriceResolver.PriceMatch>> matches() {
        return matches;
    }

    /** Either may be null: a span may name no provider or no model. */
    private record ProviderKey(@Nullable String provider, @Nullable String modelName) {
    }
}
