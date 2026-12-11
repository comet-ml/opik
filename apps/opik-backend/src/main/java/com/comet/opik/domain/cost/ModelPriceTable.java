package com.comet.opik.domain.cost;

import com.comet.opik.api.ModelCostData;
import com.comet.opik.domain.token_usage.model.SpanUsage;
import com.comet.opik.utils.JsonUtils;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.BiFunction;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * The model prices loaded from LiteLLM's price file, the OpenRouter price file and Opik's overrides, keyed by {@code <model>/<provider>}.
 */
@Slf4j
public class ModelPriceTable {
    private static final char MODEL_PROVIDER_SEPARATOR = '/';
    private static final Map<String, BuiltInModelPrice> modelProviderPrices;
    private static final Set<String> pricedProviders;
    private static final String pricesFingerprint;
    private static final Map<String, Map<String, List<String>>> prefixedModelNames;
    private static final Map<String, Set<String>> providersByModelName;
    public static final String MODEL_PRICES_FILE = "model_prices_and_context_window.json";
    public static final String MODEL_PRICES_OVERRIDES_FILE = "model_prices_overrides.json";
    /**
     * OpenRouter's models in the format of {@link #MODEL_PRICES_FILE}, generated daily from OpenRouter's model list by
     * {@code scripts/update_openrouter_model_prices.py}, as LiteLLM's price file no longer lists them.
     */
    public static final String MODEL_PRICES_OPENROUTER_FILE = "model_prices_openrouter.json";
    /** The rows of a price file, keyed by model name. */
    public static final TypeReference<Map<String, ModelCostData>> MODEL_COSTS_TYPE_REFERENCE = new TypeReference<>() {
    };
    private static final TypeReference<Map<String, JsonNode>> PRICE_ROWS_TYPE_REFERENCE = new TypeReference<>() {
    };
    private static final String BEDROCK_PROVIDER = "bedrock";
    // The price file's sample_spec entry documents its fields instead of pricing a model.
    private static final String SAMPLE_SPEC_ENTRY = "sample_spec";
    // A token rate of one prompt-size tier, e.g. cache_creation_input_token_cost_above_1hr_above_200k_tokens. The name
    // ends at "_tokens": service-tier variants (*_above_272k_tokens_priority) aren't billed. The threshold is parsed
    // while the class loads, so it's capped at six digits: a malformed key can't overflow an int or stop the prices
    // from loading, and PriceFileTest reports it instead.
    static final Pattern PROMPT_TIER_RATE = Pattern.compile("(input_cost_per_token|output_cost_per_token"
            + "|cache_creation_input_token_cost_above_1hr|cache_creation_input_token_cost|cache_read_input_token_cost)"
            + "_above_(\\d{1,6})(k?)_tokens");

    static {
        modelProviderPrices = Collections.unmodifiableMap(parseModelPrices());
        pricedProviders = modelProviderPrices.keySet().stream()
                .map(ModelPriceTable::providerOf)
                .collect(Collectors.toUnmodifiableSet());
        pricesFingerprint = fingerprint(MODEL_PRICES_FILE, MODEL_PRICES_OPENROUTER_FILE, MODEL_PRICES_OVERRIDES_FILE);
        prefixedModelNames = indexPrefixedModelNames(modelProviderPrices.keySet());
        providersByModelName = modelProviderPrices.keySet().stream()
                .collect(Collectors.collectingAndThen(Collectors.groupingBy(
                        ModelPriceTable::modelNameOf,
                        Collectors.mapping(ModelPriceTable::providerOf, Collectors.toUnmodifiableSet())),
                        Collections::unmodifiableMap));
    }

    static BuiltInModelPrice get(String modelName, String provider) {
        return modelProviderPrices.get(createModelProviderKey(modelName, provider));
    }

    static Collection<BuiltInModelPrice> builtInPrices() {
        return modelProviderPrices.values();
    }

    static boolean isPricedProvider(@NonNull String provider) {
        return pricedProviders.contains(provider);
    }

    static Set<String> pricedProviders() {
        return pricedProviders;
    }

    // The bundled files hold no date, so their content names the built-in prices a span was priced with.
    static String pricesFingerprint() {
        return pricesFingerprint;
    }

    private static String fingerprint(String... files) {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            for (String file : files) {
                try (InputStream inputStream = ModelPriceTable.class.getClassLoader().getResourceAsStream(file)) {
                    if (inputStream != null) {
                        digest.update(file.getBytes(StandardCharsets.UTF_8));
                        new DigestInputStream(inputStream, digest).transferTo(OutputStream.nullOutputStream());
                    }
                }
            }
            return HexFormat.of().formatHex(digest.digest(), 0, 4);
        } catch (IOException exception) {
            throw new UncheckedIOException("Failed to read the model prices files", exception);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }

    /** The providers with a built-in price filed under exactly this model name. */
    static Set<String> providersOf(@NonNull String modelName) {
        return providersByModelName.getOrDefault(modelName, Set.of());
    }

    /**
     * The model names filed under {@code provider} with a vendor prefix whose name without it is {@code modelName},
     * such as OpenRouter's {@code openai/gpt-4o-mini} for {@code gpt-4o-mini}, sorted.
     */
    static List<String> prefixedModelNames(@NonNull String modelName, @NonNull String provider) {
        return prefixedModelNames.getOrDefault(provider, Map.of()).getOrDefault(modelName, List.of());
    }

    private static Map<String, Map<String, List<String>>> indexPrefixedModelNames(Set<String> keys) {
        Map<String, Map<String, List<String>>> index = new HashMap<>();
        for (String key : keys) {
            String modelName = modelNameOf(key);
            if (modelName.indexOf(MODEL_PROVIDER_SEPARATOR) <= 0) {
                continue;
            }
            index.computeIfAbsent(providerOf(key), unused -> new HashMap<>())
                    .computeIfAbsent(rowModelName(modelName), unused -> new ArrayList<>())
                    .add(modelName);
        }
        index.replaceAll((provider, byName) -> byName.entrySet().stream()
                .collect(Collectors.toUnmodifiableMap(Map.Entry::getKey,
                        entry -> entry.getValue().stream().sorted().toList())));
        return Collections.unmodifiableMap(index);
    }

    private static Map<String, BuiltInModelPrice> parseModelPrices() {
        Map<String, ModelCostData> modelCosts = readModelCosts();

        Map<String, BuiltInModelPrice> parsedModelPrices = new HashMap<>();
        modelCosts.forEach((modelName, modelCost) -> {
            String runtimeKey = buildRuntimeKey(modelName, modelCost);
            if (runtimeKey == null) {
                return;
            }
            ModelPrice price = buildModelPrice(modelName, modelCost);
            if (price != null) {
                // Per-image rows such as 1024-x-1024/gpt-image-1.5 share their model's key: a row that prices no token
                // never replaces one that does.
                parsedModelPrices.merge(runtimeKey, builtInPrice(modelName, modelCost, price),
                        (kept, row) -> kept.price().hasTokenPrices() && !row.price().hasTokenPrices() ? kept : row);
            }
        });

        // Apply Opik-owned overrides that survive the daily LiteLLM sync workflow.
        // Three flavors are supported in the overrides file: aliases (`alias_of` pointing at an
        // upstream key), brand-new models, and price overrides for existing keys.
        Map<String, ModelCostData> overrides = readOverrides();
        applyOverrides(parsedModelPrices, modelCosts, overrides);
        return parsedModelPrices;
    }

    /**
     * The rows of {@link #MODEL_PRICES_FILE} and {@link #MODEL_PRICES_OPENROUTER_FILE}, keyed by model name, without
     * the {@code sample_spec} entry. Opik's overrides are not applied.
     */
    public static Map<String, ModelCostData> readModelCosts() {
        Map<String, ModelCostData> modelCosts = new LinkedHashMap<>(readPriceFile(MODEL_PRICES_FILE));
        modelCosts.remove(SAMPLE_SPEC_ENTRY);
        modelCosts.putAll(readPriceFile(MODEL_PRICES_OPENROUTER_FILE));
        return modelCosts;
    }

    /** Both files are bundled, so one that can't be read or holds no model is a broken build, not a state to run in. */
    private static Map<String, ModelCostData> readPriceFile(String file) {
        try {
            var modelCosts = toModelCosts(file, JsonUtils.readJsonFile(file, PRICE_ROWS_TYPE_REFERENCE));
            if (modelCosts.isEmpty()) {
                throw new IllegalStateException("No entries found in model prices file '%s'".formatted(file));
            }
            return modelCosts;
        } catch (IOException exception) {
            throw new UncheckedIOException("Failed to read model prices file '%s'".formatted(file), exception);
        }
    }

    /**
     * Loads {@link #MODEL_PRICES_OVERRIDES_FILE} if present. Missing or malformed overrides files
     * are tolerated with a log message.
     */
    private static Map<String, ModelCostData> readOverrides() {
        try {
            return toModelCosts(MODEL_PRICES_OVERRIDES_FILE,
                    JsonUtils.readJsonFile(MODEL_PRICES_OVERRIDES_FILE, PRICE_ROWS_TYPE_REFERENCE));
        } catch (IOException | NullPointerException e) {
            log.warn("No model price overrides loaded ('{}'): '{}'", MODEL_PRICES_OVERRIDES_FILE, e.getMessage());
            return Map.of();
        }
    }

    /**
     * The prices load with this class, which span ingestion uses, so a row that doesn't read as a price skips its own
     * model only instead of every price, or every span.
     */
    static Map<String, ModelCostData> toModelCosts(String file, Map<String, JsonNode> rows) {
        var modelCosts = new LinkedHashMap<String, ModelCostData>();
        rows.forEach((modelName, row) -> {
            // A null row reads as a null price instead of failing to read.
            if (!row.isObject()) {
                log.warn("Skipping model '{}' of '{}', whose row isn't an object: '{}'", modelName, file, row);
                return;
            }
            try {
                modelCosts.put(modelName, JsonUtils.treeToValue(row, ModelCostData.class));
            } catch (UncheckedIOException exception) {
                log.warn("Skipping model '{}' of '{}', which doesn't read as a price", modelName, file, exception);
            }
        });
        return modelCosts;
    }

    /**
     * Merges the overrides' entries into the given price map.
     */
    private static void applyOverrides(Map<String, BuiltInModelPrice> prices, Map<String, ModelCostData> upstream,
            Map<String, ModelCostData> overrides) {
        // Apply direct overrides first, then aliases. Aliases resolve their target against `upstream`
        // (they exist to reuse an upstream LiteLLM row under a different name), but their *price* is
        // read from the merged `prices` map — so a direct override that re-prices an upstream key
        // must already be in place when its aliases are resolved. Order in the JSON file is irrelevant.
        List<Map.Entry<String, ModelCostData>> aliasEntries = new ArrayList<>();
        overrides.forEach((modelName, override) -> {
            if (StringUtils.isNotBlank(override.aliasOf())) {
                aliasEntries.add(Map.entry(modelName, override));
            } else {
                applyDirectOverride(prices, modelName, override);
            }
        });
        aliasEntries.forEach(entry -> applyAlias(prices, upstream, entry.getKey(), entry.getValue()));
    }

    private static void applyAlias(Map<String, BuiltInModelPrice> prices, Map<String, ModelCostData> upstream,
            String aliasName, ModelCostData override) {
        String targetName = override.aliasOf();
        ModelCostData target = upstream.get(targetName);
        if (target == null) {
            log.warn("Override alias '{}' points to unknown upstream model '{}'; skipping", aliasName, targetName);
            return;
        }
        if (StringUtils.isNotBlank(target.aliasOf())) {
            log.warn("Override alias '{}' points to another alias '{}'; alias-of-alias is not supported, skipping",
                    aliasName, targetName);
            return;
        }
        String targetKey = buildRuntimeKey(targetName, target);
        if (targetKey == null) {
            log.warn("Override alias '{}' target '{}' has no loadable provider; skipping", aliasName, targetName);
            return;
        }
        BuiltInModelPrice targetPrice = prices.get(targetKey);
        if (targetPrice == null) {
            log.warn("Override alias '{}' target '{}' (key '{}') has no loaded price; skipping",
                    aliasName, targetName, targetKey);
            return;
        }
        // Aliases inherit the target's litellm_provider so the alias and target share a provider in the runtime key.
        String aliasKey = buildRuntimeKey(aliasName, target);
        if (aliasKey == null) {
            return;
        }
        prices.put(aliasKey, targetPrice.toBuilder().modelName(aliasName).build());
    }

    private static void applyDirectOverride(Map<String, BuiltInModelPrice> prices, String modelName,
            ModelCostData override) {
        String runtimeKey = buildRuntimeKey(modelName, override);
        if (runtimeKey == null) {
            log.warn("Override entry '{}' has a blank provider or a legacy Bedrock name (provider '{}'); skipping",
                    modelName, override.litellmProvider());
            return;
        }
        ModelPrice price = buildModelPrice(modelName, override);
        if (price != null) {
            prices.put(runtimeKey, builtInPrice(modelName, override, price));
        }
    }

    private static BuiltInModelPrice builtInPrice(String modelName, ModelCostData modelCost, ModelPrice price) {
        return BuiltInModelPrice.builder()
                .modelName(modelName)
                .provider(modelCost.litellmProvider())
                .mode(modelCost.mode())
                .price(price)
                .build();
    }

    /**
     * Computes the runtime key {@code <parsedModel>/<litellmProvider>} for a price-map entry.
     * Returns null if the provider is blank or the entry is invalid for the provider
     * (e.g. legacy Bedrock paths).
     */
    private static String buildRuntimeKey(String modelName, ModelCostData modelCost) {
        String provider = Optional.ofNullable(modelCost.litellmProvider()).orElse("");
        if (provider.isBlank() || !isValidModelProvider(modelName, provider)) {
            return null;
        }
        return createModelProviderKey(parseModelName(modelName), provider);
    }

    // A rate that isn't a number skips its model only, for the reason toModelCosts skips a row.
    static ModelPrice buildModelPrice(String modelName, ModelCostData modelCost) {
        try {
            return buildModelPrice(modelCost);
        } catch (NumberFormatException exception) {
            log.warn("Skipping model '{}', a rate of which isn't a number", modelName, exception);
            return null;
        }
    }

    private static ModelPrice buildModelPrice(ModelCostData modelCost) {
        String provider = Optional.ofNullable(modelCost.litellmProvider()).orElse("");
        if (provider.isBlank()) {
            return null;
        }

        BigDecimal inputPrice = Optional.ofNullable(modelCost.inputCostPerToken()).map(BigDecimal::new)
                .orElse(BigDecimal.ZERO);
        BigDecimal outputPrice = Optional.ofNullable(modelCost.outputCostPerToken()).map(BigDecimal::new)
                .orElse(BigDecimal.ZERO);
        BigDecimal cacheCreationInputTokenPrice = Optional.ofNullable(modelCost.cacheCreationInputTokenCost())
                .map(BigDecimal::new)
                .orElse(BigDecimal.ZERO);
        BigDecimal cacheReadInputTokenPrice = Optional.ofNullable(modelCost.cacheReadInputTokenCost())
                .map(BigDecimal::new)
                .orElse(BigDecimal.ZERO);
        BigDecimal videoOutputPrice = Optional.ofNullable(modelCost.outputCostPerVideoPerSecond())
                .map(BigDecimal::new)
                .orElse(BigDecimal.ZERO);
        BigDecimal audioInputCharacterPrice = Optional.ofNullable(modelCost.inputCostPerCharacter())
                .map(BigDecimal::new)
                .orElse(BigDecimal.ZERO);
        BigDecimal inputAudioTokenPrice = Optional.ofNullable(modelCost.inputCostPerAudioToken())
                .map(BigDecimal::new)
                .orElse(BigDecimal.ZERO);
        BigDecimal outputAudioTokenPrice = Optional.ofNullable(modelCost.outputCostPerAudioToken())
                .map(BigDecimal::new)
                .orElse(BigDecimal.ZERO);
        BigDecimal inputImageTokenPrice = Optional.ofNullable(modelCost.inputCostPerImageToken())
                .map(BigDecimal::new)
                .orElse(BigDecimal.ZERO);
        BigDecimal outputImageTokenPrice = Optional.ofNullable(modelCost.outputCostPerImageToken())
                .map(BigDecimal::new)
                .orElse(BigDecimal.ZERO);
        BigDecimal cacheReadInputAudioTokenPrice = Optional.ofNullable(modelCost.cacheReadInputAudioTokenCost())
                .map(BigDecimal::new)
                .orElse(BigDecimal.ZERO);
        BigDecimal cacheReadInputImageTokenPrice = Optional.ofNullable(modelCost.cacheReadInputImageTokenCost())
                .map(BigDecimal::new)
                .orElse(BigDecimal.ZERO);
        BigDecimal outputReasoningTokenPrice = Optional.ofNullable(modelCost.outputCostPerReasoningToken())
                .map(BigDecimal::new)
                .orElse(BigDecimal.ZERO);
        List<ModelPrice.PromptTier> promptTiers = promptTiers(modelCost.otherFields());

        ModelMode mode = ModelMode.fromValue(modelCost.mode());

        BiFunction<ModelPrice, SpanUsage, BigDecimal> calculator = resolveCalculator(mode, inputPrice, outputPrice,
                cacheCreationInputTokenPrice, cacheReadInputTokenPrice, videoOutputPrice, audioInputCharacterPrice);

        return ModelPrice.builder()
                .inputPrice(inputPrice)
                .outputPrice(outputPrice)
                .cacheCreationInputTokenPrice(cacheCreationInputTokenPrice)
                .cacheReadInputTokenPrice(cacheReadInputTokenPrice)
                .cacheCreationInputTokenPriceAbove1hr(
                        Optional.ofNullable(modelCost.cacheCreationInputTokenCostAbove1hr())
                                .map(BigDecimal::new)
                                .orElse(BigDecimal.ZERO))
                .videoOutputPrice(videoOutputPrice)
                .audioInputCharacterPrice(audioInputCharacterPrice)
                .inputAudioTokenPrice(inputAudioTokenPrice)
                .outputAudioTokenPrice(outputAudioTokenPrice)
                .inputImageTokenPrice(inputImageTokenPrice)
                .outputImageTokenPrice(outputImageTokenPrice)
                .cacheReadInputAudioTokenPrice(cacheReadInputAudioTokenPrice)
                .cacheReadInputImageTokenPrice(cacheReadInputImageTokenPrice)
                .outputReasoningTokenPrice(outputReasoningTokenPrice)
                .calculator(calculator)
                .promptTiers(promptTiers)
                .build();
    }

    /**
     * Whole-prompt tiers: LiteLLM's {@code <rate>_above_<N>k_tokens} rates replace the base rate wholesale once the
     * prompt strictly exceeds the threshold, at whatever thresholds the price file uses. A tier is kept when one of
     * its rates is positive, and the list is sorted DESCENDING so the effective helpers on ModelPrice pick the highest
     * applicable tier. A rate the matched tier doesn't publish falls back to the next lower tier that does, then to the
     * base rate ({@link ModelPrice}'s rule), while LiteLLM takes the tier from the input rates alone and falls back to
     * the base rate. The two agree on every model of today's price files; PriceFileTest follows LiteLLM's rule, so a
     * model where they'd differ fails it, and the rule is chosen then.
     */
    private static List<ModelPrice.PromptTier> promptTiers(Map<String, JsonNode> fields) {
        var ratesByThreshold = new TreeMap<Integer, Map<String, BigDecimal>>(Comparator.reverseOrder());
        fields.forEach((name, value) -> {
            var matcher = PROMPT_TIER_RATE.matcher(name);
            // A rate written as a string reads like a base rate, and one that isn't a number skips the model the same
            // way.
            if (!matcher.matches() || !(value.isNumber() || value.isTextual())) {
                return;
            }
            BigDecimal rate = value.isNumber() ? value.decimalValue() : new BigDecimal(value.textValue());
            if (rate.signum() > 0) {
                int threshold = Integer.parseInt(matcher.group(2)) * (matcher.group(3).isEmpty() ? 1 : 1000);
                ratesByThreshold.computeIfAbsent(threshold, unused -> new HashMap<>()).put(matcher.group(1), rate);
            }
        });
        return ratesByThreshold.entrySet().stream()
                .map(tier -> ModelPrice.PromptTier.builder()
                        .threshold(tier.getKey())
                        .inputPrice(tier.getValue().getOrDefault("input_cost_per_token", BigDecimal.ZERO))
                        .outputPrice(tier.getValue().getOrDefault("output_cost_per_token", BigDecimal.ZERO))
                        .cacheCreationInputTokenPrice(
                                tier.getValue().getOrDefault("cache_creation_input_token_cost", BigDecimal.ZERO))
                        .cacheReadInputTokenPrice(
                                tier.getValue().getOrDefault("cache_read_input_token_cost", BigDecimal.ZERO))
                        .cacheCreationInputTokenPriceAbove1hr(tier.getValue()
                                .getOrDefault("cache_creation_input_token_cost_above_1hr", BigDecimal.ZERO))
                        .build())
                .toList();
    }

    static String parseModelName(String modelName) {
        int prefixIndex = modelName.indexOf('/');
        return prefixIndex == -1 ? modelName : modelName.substring(prefixIndex + 1);
    }

    // The key a row is matched by, always derived from the name as typed and never stored: it drops everything up to
    // the first '/', so applying it to its own result would drop one more segment. prefixedModelNames is keyed by it
    // too, so the two always agree.
    static String rowModelName(@NonNull String modelName) {
        return parseModelName(modelName).trim().toLowerCase(Locale.ROOT);
    }

    private static String createModelProviderKey(String modelName, String provider) {
        return modelName + MODEL_PROVIDER_SEPARATOR + provider;
    }

    private static String modelNameOf(String modelProviderKey) {
        return modelProviderKey.substring(0, modelProviderKey.lastIndexOf(MODEL_PROVIDER_SEPARATOR));
    }

    private static String providerOf(String modelProviderKey) {
        return modelProviderKey.substring(modelProviderKey.lastIndexOf(MODEL_PROVIDER_SEPARATOR) + 1);
    }

    private static boolean isValidModelProvider(String modelName, String provider) {
        if (BEDROCK_PROVIDER.equals(provider) && modelName.contains("/")) {
            // Bedrock models with / in the name are not supported as considered old
            return false;
        }

        return true;
    }

    private static BiFunction<ModelPrice, SpanUsage, BigDecimal> resolveCalculator(
            ModelMode mode,
            BigDecimal inputPrice,
            BigDecimal outputPrice,
            BigDecimal cacheCreationInputTokenPrice,
            BigDecimal cacheReadInputTokenPrice,
            BigDecimal videoOutputPrice,
            BigDecimal audioInputCharacterPrice) {

        if (mode.isVideoGeneration() && isPositive(videoOutputPrice)) {
            return SpanCostCalculator.VIDEO_GENERATION_CALCULATOR;
        }

        if (mode.isAudioSpeech() && isPositive(audioInputCharacterPrice)) {
            return SpanCostCalculator.AUDIO_SPEECH_CALCULATOR;
        }

        if (isPositive(inputPrice) || isPositive(outputPrice) || isPositive(cacheCreationInputTokenPrice)
                || isPositive(cacheReadInputTokenPrice)) {
            return SpanCostCalculator::textGenerationCost;
        }

        return SpanCostCalculator.DEFAULT_COST_CALCULATOR;
    }

    private static boolean isPositive(BigDecimal value) {
        return Optional.ofNullable(value).map(v -> v.compareTo(BigDecimal.ZERO) > 0).orElse(false);
    }

    @RequiredArgsConstructor
    private enum ModelMode {
        TEXT_GENERATION("text_generation"),
        CHAT("chat"),
        EMBEDDING("embedding"),
        COMPLETION("completion"),
        IMAGE_GENERATION("image_generation"),
        AUDIO_TRANSCRIPTION("audio_transcription"),
        AUDIO_SPEECH("audio_speech"),
        MODERATION("moderation"),
        RERANK("rerank"),
        SEARCH("search"),
        VIDEO_GENERATION("video_generation");

        private static final ModelMode DEFAULT = TEXT_GENERATION;
        private final String value;

        static ModelMode fromValue(String rawValue) {
            if (StringUtils.isBlank(rawValue)) {
                return DEFAULT;
            }

            for (ModelMode mode : values()) {
                if (mode.value.equalsIgnoreCase(rawValue)) {
                    return mode;
                }
            }

            return DEFAULT;
        }

        boolean isVideoGeneration() {
            return this == VIDEO_GENERATION;
        }

        boolean isAudioSpeech() {
            return this == AUDIO_SPEECH;
        }
    }
}
