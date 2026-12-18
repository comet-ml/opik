package com.comet.opik.domain.cost;

import com.comet.opik.domain.token_usage.BilledUsageKeys;
import com.comet.opik.domain.token_usage.model.AnthropicNativeUsage;
import com.comet.opik.domain.token_usage.model.BedrockConverseNativeUsage;
import com.comet.opik.domain.token_usage.model.GeminiNativeUsage;
import com.comet.opik.domain.token_usage.model.OpenAiLikeUsage;
import com.comet.opik.domain.token_usage.model.OpenAiNativeUsage;
import com.comet.opik.domain.token_usage.model.OriginalUsage;
import com.comet.opik.domain.token_usage.model.SpanUsage;
import lombok.Builder;
import lombok.NonNull;
import lombok.experimental.UtilityClass;

import javax.annotation.Nullable;

import java.math.BigDecimal;
import java.math.MathContext;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.BiFunction;

@UtilityClass
class SpanCostCalculator {
    private static final String VIDEO_DURATION_KEY = "video_duration_seconds";
    private static final String INPUT_CHARACTERS_KEY = "input_characters";
    // Shared instances, so a price can be told apart by its calculator: each method reference is a new object.
    static final BiFunction<ModelPrice, SpanUsage, BigDecimal> DEFAULT_COST_CALCULATOR = SpanCostCalculator::defaultCost;
    static final BiFunction<ModelPrice, SpanUsage, BigDecimal> AUDIO_SPEECH_CALCULATOR = SpanCostCalculator::audioSpeechCost;
    static final BiFunction<ModelPrice, SpanUsage, BigDecimal> VIDEO_GENERATION_CALCULATOR = SpanCostCalculator::videoGenerationCost;

    /**
     * Prices the provider's own usage record, so every token bucket gets its own rate whatever client logged it. Usage
     * no format could read is priced from its totals.
     */
    public static BigDecimal textGenerationCost(@NonNull ModelPrice modelPrice, @NonNull SpanUsage usage) {
        return tokenBuckets(modelPrice, usage).stream()
                .map(bucket -> cost(bucket.price(), bucket.tokens()))
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    /**
     * What each custom rate on a built-in token slice (audio or reasoning tokens) billed, from the tokens the text cost
     * splits out of the prompt or completion. Unlike {@link #unitCharges}, they are part of the token cost, not on top.
     */
    public static List<UnitCharge> customSliceCharges(@NonNull ModelPrice modelPrice, @NonNull SpanUsage usage) {
        if (modelPrice.calculator() == DEFAULT_COST_CALCULATOR || modelPrice.isPricedPerUnit()) {
            return List.of();
        }
        return tokenBuckets(modelPrice, usage).stream()
                .filter(bucket -> bucket.sliceKey() != null && bucket.tokens() > 0
                        && modelPrice.customBuiltInRates().contains(bucket.sliceKey()))
                .map(SpanCostCalculator::sliceCharge)
                .toList();
    }

    private static UnitCharge sliceCharge(TokenBucket bucket) {
        long ratePer = ModelPriceField.builtIn(bucket.sliceKey()).orElseThrow().ratePer();
        var rate = UnitRate.builder()
                .fieldKey(bucket.sliceKey())
                .rate(bucket.price().multiply(BigDecimal.valueOf(ratePer)))
                .ratePer(ratePer)
                .build();
        return UnitCharge.builder()
                .rate(rate)
                .amount(bucket.tokens())
                .cost(cost(bucket.price(), bucket.tokens()))
                .build();
    }

    private static List<TokenBucket> tokenBuckets(ModelPrice modelPrice, SpanUsage usage) {
        return switch (usage.nativeUsage()) {
            case AnthropicNativeUsage anthropic -> anthropicBuckets(modelPrice, anthropic);
            case BedrockConverseNativeUsage bedrock -> bedrockBuckets(modelPrice, bedrock);
            case GeminiNativeUsage gemini -> geminiBuckets(modelPrice, gemini);
            case OpenAiNativeUsage openAi -> openAiBuckets(modelPrice, openAi);
            case null -> totalsBuckets(modelPrice, usage.openAiLike());
        };
    }

    private static List<TokenBucket> anthropicBuckets(ModelPrice modelPrice, AnthropicNativeUsage usage) {
        int tierBasis = tierBasis(usage.toOpenAiLike().promptTokens());
        BigDecimal inputPrice = modelPrice.effectiveInputPrice(tierBasis);
        BigDecimal fiveMinuteWritePrice = orInputPrice(
                modelPrice.effectiveCacheCreationInputTokenPrice(tierBasis), inputPrice);
        BigDecimal oneHourWritePrice = oneHourWritePrice(modelPrice, tierBasis, fiveMinuteWritePrice);
        return List.of(
                bucket(inputPrice, usage.inputTokens()),
                bucket(orInputPrice(modelPrice.effectiveCacheReadInputTokenPrice(tierBasis), inputPrice),
                        usage.cacheReadInputTokens()),
                bucket(fiveMinuteWritePrice, usage.cacheCreation5mInputTokens()),
                bucket(oneHourWritePrice, usage.cacheCreation1hInputTokens()),
                bucket(modelPrice.effectiveOutputPrice(tierBasis), usage.outputTokens()));
    }

    private static List<TokenBucket> bedrockBuckets(ModelPrice modelPrice, BedrockConverseNativeUsage usage) {
        int tierBasis = tierBasis(usage.toOpenAiLike().promptTokens());
        BigDecimal inputPrice = modelPrice.effectiveInputPrice(tierBasis);
        BigDecimal outputPrice = modelPrice.effectiveOutputPrice(tierBasis);
        BigDecimal fiveMinuteWritePrice = orInputPrice(
                modelPrice.effectiveCacheCreationInputTokenPrice(tierBasis), inputPrice);
        long audioInputTokens = partAtOwnRate(modelPrice.inputAudioTokenPrice(), usage.audioInputTokens(),
                usage.inputTokens());
        long imageInputTokens = partAtOwnRate(modelPrice.inputImageTokenPrice(), usage.imageInputTokens(),
                usage.inputTokens() - audioInputTokens);
        long audioOutputTokens = partAtOwnRate(modelPrice.outputAudioTokenPrice(), usage.audioOutputTokens(),
                usage.outputTokens());
        return List.of(
                bucket(inputPrice, usage.inputTokens() - audioInputTokens - imageInputTokens),
                slice(BuiltInPricedField.AUDIO_INPUT_TOKENS,
                        sliceRate(modelPrice, BuiltInPricedField.AUDIO_INPUT_TOKENS, modelPrice.inputAudioTokenPrice(),
                                modelPrice.inputPrice(), inputPrice),
                        audioInputTokens),
                bucket(scaledToTier(modelPrice.inputImageTokenPrice(), modelPrice.inputPrice(), inputPrice),
                        imageInputTokens),
                bucket(orInputPrice(modelPrice.effectiveCacheReadInputTokenPrice(tierBasis), inputPrice),
                        usage.cacheReadInputTokens()),
                bucket(fiveMinuteWritePrice, usage.cacheWriteInputTokens() - usage.cacheWrite1hInputTokens()),
                bucket(oneHourWritePrice(modelPrice, tierBasis, fiveMinuteWritePrice),
                        usage.cacheWrite1hInputTokens()),
                bucket(outputPrice, usage.outputTokens() - audioOutputTokens),
                slice(BuiltInPricedField.AUDIO_OUTPUT_TOKENS,
                        sliceRate(modelPrice, BuiltInPricedField.AUDIO_OUTPUT_TOKENS,
                                modelPrice.outputAudioTokenPrice(), modelPrice.outputPrice(), outputPrice),
                        audioOutputTokens));
    }

    private static List<TokenBucket> geminiBuckets(ModelPrice modelPrice, GeminiNativeUsage usage) {
        long promptTokens = usage.toOpenAiLike().promptTokens();
        int tierBasis = tierBasis(promptTokens);
        BigDecimal inputPrice = modelPrice.effectiveInputPrice(tierBasis);
        BigDecimal outputPrice = modelPrice.effectiveOutputPrice(tierBasis);
        BigDecimal cacheReadPrice = modelPrice.effectiveCacheReadInputTokenPrice(tierBasis);
        long cachedTokens = Math.min(usage.cachedContentTokenCount(), promptTokens);
        // Without a modality cache-read rate, cached modality tokens bill at the cache-read rate, as LiteLLM does.
        long cachedAudioTokens = partAtOwnRate(modelPrice.cacheReadInputAudioTokenPrice(),
                usage.cachedAudioTokenCount(), cachedTokens);
        long cachedImageTokens = partAtOwnRate(modelPrice.cacheReadInputImageTokenPrice(),
                usage.cachedImageTokenCount(), cachedTokens - cachedAudioTokens);
        long uncachedTokens = promptTokens - cachedTokens;
        long audioPromptTokens = partAtOwnRate(modelPrice.inputAudioTokenPrice(),
                uncached(usage.audioPromptTokenCount(), usage.cachedAudioTokenCount()), uncachedTokens);
        long imagePromptTokens = partAtOwnRate(modelPrice.inputImageTokenPrice(),
                uncached(usage.imagePromptTokenCount(), usage.cachedImageTokenCount()),
                uncachedTokens - audioPromptTokens);
        long audioCandidatesTokens = partAtOwnRate(modelPrice.outputAudioTokenPrice(),
                usage.audioCandidatesTokenCount(), usage.candidatesTokenCount());
        long imageCandidatesTokens = partAtOwnRate(modelPrice.outputImageTokenPrice(),
                usage.imageCandidatesTokenCount(), usage.candidatesTokenCount() - audioCandidatesTokens);
        BigDecimal reasoningPrice = sliceRate(modelPrice, BuiltInPricedField.REASONING_TOKENS,
                modelPrice.outputReasoningTokenPrice(), modelPrice.outputPrice(), outputPrice);
        return List.of(
                bucket(inputPrice, uncachedTokens - audioPromptTokens - imagePromptTokens),
                slice(BuiltInPricedField.AUDIO_INPUT_TOKENS,
                        sliceRate(modelPrice, BuiltInPricedField.AUDIO_INPUT_TOKENS, modelPrice.inputAudioTokenPrice(),
                                modelPrice.inputPrice(), inputPrice),
                        audioPromptTokens),
                bucket(scaledToTier(modelPrice.inputImageTokenPrice(), modelPrice.inputPrice(), inputPrice),
                        imagePromptTokens),
                bucket(orInputPrice(cacheReadPrice, inputPrice), cachedTokens - cachedAudioTokens - cachedImageTokens),
                bucket(scaledToTier(modelPrice.cacheReadInputAudioTokenPrice(), modelPrice.cacheReadInputTokenPrice(),
                        cacheReadPrice), cachedAudioTokens),
                bucket(scaledToTier(modelPrice.cacheReadInputImageTokenPrice(), modelPrice.cacheReadInputTokenPrice(),
                        cacheReadPrice), cachedImageTokens),
                bucket(outputPrice, usage.candidatesTokenCount() - audioCandidatesTokens - imageCandidatesTokens),
                slice(BuiltInPricedField.AUDIO_OUTPUT_TOKENS,
                        sliceRate(modelPrice, BuiltInPricedField.AUDIO_OUTPUT_TOKENS,
                                modelPrice.outputAudioTokenPrice(), modelPrice.outputPrice(), outputPrice),
                        audioCandidatesTokens),
                bucket(scaledToTier(modelPrice.outputImageTokenPrice(), modelPrice.outputPrice(), outputPrice),
                        imageCandidatesTokens),
                isPositive(reasoningPrice)
                        ? slice(BuiltInPricedField.REASONING_TOKENS, reasoningPrice, usage.thoughtsTokenCount())
                        : bucket(outputPrice, usage.thoughtsTokenCount()));
    }

    private static List<TokenBucket> openAiBuckets(ModelPrice modelPrice, OpenAiNativeUsage usage) {
        int tierBasis = tierBasis(usage.promptTokens());
        BigDecimal inputPrice = modelPrice.effectiveInputPrice(tierBasis);
        BigDecimal outputPrice = modelPrice.effectiveOutputPrice(tierBasis);

        // Audio, image and reasoning are subsets of the prompt and completion, split out only when they have a rate of
        // their own; otherwise they bill as text. The cached part of each modality comes out of the cache the same way.
        BigDecimal cacheReadPrice = modelPrice.effectiveCacheReadInputTokenPrice(tierBasis);
        // Without a modality cache-read rate, cached modality tokens bill at the cache-read rate, as LiteLLM does.
        long cachedAudioTokens = partAtOwnRate(modelPrice.cacheReadInputAudioTokenPrice(), usage.cachedAudioTokens(),
                usage.cachedTokens());
        long cachedImageTokens = partAtOwnRate(modelPrice.cacheReadInputImageTokenPrice(), usage.cachedImageTokens(),
                usage.cachedTokens() - cachedAudioTokens);
        long uncachedTokens = usage.promptTokens() - usage.cachedTokens() - usage.cacheWriteTokens();
        long audioPromptTokens = partAtOwnRate(modelPrice.inputAudioTokenPrice(),
                uncached(usage.audioPromptTokens(), usage.cachedAudioTokens()), uncachedTokens);
        long imagePromptTokens = partAtOwnRate(modelPrice.inputImageTokenPrice(),
                uncached(usage.imagePromptTokens(), usage.cachedImageTokens()), uncachedTokens - audioPromptTokens);
        // A reported text count is used as sent, capped at what cache, audio and image leave, and never negative.
        long remainingPromptTokens = uncachedTokens - audioPromptTokens - imagePromptTokens;
        long textPromptTokens = Math.max(0, Optional.ofNullable(usage.textPromptTokens())
                .map(reported -> Math.min(reported, remainingPromptTokens))
                .orElse(remainingPromptTokens));
        long audioCompletionTokens = isPositive(modelPrice.outputAudioTokenPrice())
                ? usage.audioCompletionTokens()
                : 0;
        long imageCompletionTokens = partAtOwnRate(modelPrice.outputImageTokenPrice(),
                usage.imageCompletionTokens(), usage.completionTokens() - audioCompletionTokens);
        long textCompletionTokens = Math.max(0, Optional.ofNullable(usage.textCompletionTokens())
                .orElse(usage.completionTokens() - audioCompletionTokens - imageCompletionTokens));
        long reasoningTokens = isPositive(modelPrice.outputReasoningTokenPrice())
                ? Math.clamp(usage.reasoningTokens(), 0, textCompletionTokens)
                : 0;

        BigDecimal fiveMinuteWritePrice = orInputPrice(
                modelPrice.effectiveCacheCreationInputTokenPrice(tierBasis), inputPrice);
        return List.of(
                bucket(inputPrice, textPromptTokens),
                slice(BuiltInPricedField.AUDIO_INPUT_TOKENS,
                        sliceRate(modelPrice, BuiltInPricedField.AUDIO_INPUT_TOKENS, modelPrice.inputAudioTokenPrice(),
                                modelPrice.inputPrice(), inputPrice),
                        audioPromptTokens),
                bucket(scaledToTier(modelPrice.inputImageTokenPrice(), modelPrice.inputPrice(), inputPrice),
                        imagePromptTokens),
                bucket(orInputPrice(cacheReadPrice, inputPrice),
                        usage.cachedTokens() - cachedAudioTokens - cachedImageTokens),
                bucket(scaledToTier(modelPrice.cacheReadInputAudioTokenPrice(), modelPrice.cacheReadInputTokenPrice(),
                        cacheReadPrice), cachedAudioTokens),
                bucket(scaledToTier(modelPrice.cacheReadInputImageTokenPrice(), modelPrice.cacheReadInputTokenPrice(),
                        cacheReadPrice), cachedImageTokens),
                bucket(fiveMinuteWritePrice, usage.cacheWriteTokens() - usage.cacheWrite1hTokens()),
                bucket(oneHourWritePrice(modelPrice, tierBasis, fiveMinuteWritePrice), usage.cacheWrite1hTokens()),
                bucket(outputPrice, textCompletionTokens - reasoningTokens),
                slice(BuiltInPricedField.AUDIO_OUTPUT_TOKENS,
                        sliceRate(modelPrice, BuiltInPricedField.AUDIO_OUTPUT_TOKENS,
                                modelPrice.outputAudioTokenPrice(), modelPrice.outputPrice(), outputPrice),
                        audioCompletionTokens),
                bucket(scaledToTier(modelPrice.outputImageTokenPrice(), modelPrice.outputPrice(), outputPrice),
                        imageCompletionTokens),
                slice(BuiltInPricedField.REASONING_TOKENS,
                        sliceRate(modelPrice, BuiltInPricedField.REASONING_TOKENS,
                                modelPrice.outputReasoningTokenPrice(), modelPrice.outputPrice(), outputPrice),
                        reasoningTokens));
    }

    // A custom rate is flat. A built-in one keeps its ratio to the text rate it's part of, whose tier may change it.
    private static BigDecimal sliceRate(ModelPrice modelPrice, String key, BigDecimal rate, BigDecimal baseTextRate,
            BigDecimal tierTextRate) {
        return modelPrice.customBuiltInRates().contains(key) ? rate : scaledToTier(rate, baseTextRate, tierTextRate);
    }

    private static List<TokenBucket> totalsBuckets(ModelPrice modelPrice, OpenAiLikeUsage usage) {
        long promptTokens = Optional.ofNullable(usage.promptTokens()).orElse(0L);
        int tierBasis = tierBasis(promptTokens);
        return List.of(
                bucket(modelPrice.effectiveInputPrice(tierBasis), promptTokens),
                bucket(modelPrice.effectiveOutputPrice(tierBasis),
                        Optional.ofNullable(usage.completionTokens()).orElse(0L)));
    }

    private static TokenBucket bucket(BigDecimal price, long tokens) {
        return TokenBucket.builder().price(price).tokens(tokens).build();
    }

    private static TokenBucket slice(String key, BigDecimal price, long tokens) {
        return TokenBucket.builder().price(price).tokens(tokens).sliceKey(key).build();
    }

    public static BigDecimal defaultCost(@NonNull ModelPrice modelPrice, @NonNull SpanUsage usage) {
        return BigDecimal.ZERO;
    }

    public static BigDecimal audioSpeechCost(@NonNull ModelPrice modelPrice, @NonNull SpanUsage usage) {
        long inputCharacters = originalCount(usage, INPUT_CHARACTERS_KEY);
        BigDecimal characterPrice = modelPrice.audioInputCharacterPrice();
        if (inputCharacters <= 0 || !isPositive(characterPrice)) {
            return BigDecimal.ZERO;
        }
        return cost(characterPrice, inputCharacters);
    }

    public static BigDecimal videoGenerationCost(@NonNull ModelPrice modelPrice, @NonNull SpanUsage usage) {
        long durationSeconds = originalCount(usage, VIDEO_DURATION_KEY);
        BigDecimal videoPrice = modelPrice.videoOutputPrice();
        if (durationSeconds <= 0 || !isPositive(videoPrice)) {
            return BigDecimal.ZERO;
        }
        return cost(videoPrice, durationSeconds);
    }

    // A rate bills on top of the calculator's cost, even for tokens the prompt or completion already counts: unlike the
    // built-in audio and reasoning slices, nothing is taken out of the text.
    public static List<UnitCharge> unitCharges(@NonNull ModelPrice modelPrice, @NonNull SpanUsage usage) {
        var charges = new ArrayList<UnitCharge>();
        var billedNames = new HashSet<String>();
        for (UnitRate rate : modelPrice.unitRates().stream()
                .sorted(Comparator.comparing(UnitRate::fieldKey))
                .toList()) {
            long amount = originalCount(usage, rate.fieldKey());
            // Fields saved before keys were matched by normalized name can still collapse to one (gatewayRequests and
            // gateway_requests): only the first bills, so one count is never charged twice.
            if (amount > 0 && billedNames.add(BilledUsageKeys.normalize(rate.fieldKey()))) {
                charges.add(UnitCharge.builder().rate(rate).amount(amount).cost(rateCost(rate, amount)).build());
            }
        }
        return List.copyOf(charges);
    }

    /**
     * The custom rate a model priced per second or per character bills its own unit at. It replaces the built-in rate
     * inside the calculator's cost, which is then this charge alone, so no token line can show it.
     */
    public static List<UnitCharge> customPerUnitCharges(@NonNull ModelPrice modelPrice, @NonNull SpanUsage usage) {
        if (modelPrice.calculator() == VIDEO_GENERATION_CALCULATOR) {
            return customPerUnitCharge(modelPrice, BuiltInPricedField.VIDEO_DURATION_SECONDS,
                    modelPrice.videoOutputPrice(), originalCount(usage, VIDEO_DURATION_KEY));
        }
        if (modelPrice.calculator() == AUDIO_SPEECH_CALCULATOR) {
            return customPerUnitCharge(modelPrice, BuiltInPricedField.INPUT_CHARACTERS,
                    modelPrice.audioInputCharacterPrice(), originalCount(usage, INPUT_CHARACTERS_KEY));
        }
        return List.of();
    }

    private static List<UnitCharge> customPerUnitCharge(ModelPrice modelPrice, String fieldKey, BigDecimal perUnit,
            long amount) {
        if (amount <= 0 || !modelPrice.customBuiltInRates().contains(fieldKey)) {
            return List.of();
        }
        long ratePer = ModelPriceField.builtIn(fieldKey).orElseThrow().ratePer();
        var rate = UnitRate.builder()
                .fieldKey(fieldKey)
                .rate(perUnit.multiply(BigDecimal.valueOf(ratePer)))
                .ratePer(ratePer)
                .build();
        return List.of(UnitCharge.builder().rate(rate).amount(amount).cost(cost(perUnit, amount)).build());
    }

    /** The prompt size a price's tiers are chosen by, as the calculator reads it from the span's usage. */
    static int tierBasis(@NonNull SpanUsage usage) {
        return tierBasis(switch (usage.nativeUsage()) {
            case AnthropicNativeUsage anthropic -> anthropic.toOpenAiLike().promptTokens();
            case BedrockConverseNativeUsage bedrock -> bedrock.toOpenAiLike().promptTokens();
            case GeminiNativeUsage gemini -> gemini.toOpenAiLike().promptTokens();
            case OpenAiNativeUsage openAi -> openAi.promptTokens();
            case null -> Optional.ofNullable(usage.openAiLike().promptTokens()).orElse(0L);
        });
    }

    public static BigDecimal unitRatesCost(@NonNull ModelPrice modelPrice, @NonNull SpanUsage usage) {
        return unitCharges(modelPrice, usage).stream()
                .map(UnitCharge::cost)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    // The division is the only inexact step (a rate per 60 seconds), so it is done last and rounded to 34 digits rather
    // than throwing, which would price the whole span at 0.
    private static BigDecimal rateCost(UnitRate rate, long amount) {
        BigDecimal total = rate.rate().multiply(BigDecimal.valueOf(amount));
        return rate.ratePer() == 1
                ? total
                : total.divide(BigDecimal.valueOf(rate.ratePer()), MathContext.DECIMAL128);
    }

    // Another spelling counts too (gatewayRequests, gateway-requests), normalized as token keys are, since the priced
    // fields refuse two keys that normalize to one name. Several spellings aren't summed: the original keys are
    // sorted, so the first one is picked the same way every time.
    private static long originalCount(SpanUsage usage, String name) {
        OriginalUsage original = usage.original();
        String normalized = BilledUsageKeys.normalize(name);
        return Optional.ofNullable(original.keys().get(name))
                .or(() -> Optional.ofNullable(original.outerKeys().get(name)))
                .or(() -> countByNormalizedName(original.keys(), normalized))
                .or(() -> countByNormalizedName(original.outerKeys(), normalized))
                .orElse(0);
    }

    private static Optional<Integer> countByNormalizedName(Map<String, Integer> keys, String normalized) {
        return keys.entrySet().stream()
                .filter(entry -> BilledUsageKeys.normalize(entry.getKey()).equals(normalized))
                .map(Map.Entry::getValue)
                .findFirst();
    }

    // Claude bills 1-hour cache writes at their own rate, never below a 5-minute write.
    private static BigDecimal oneHourWritePrice(ModelPrice modelPrice, int tierBasis, BigDecimal fiveMinuteWritePrice) {
        return modelPrice.applicableTier(tierBasis, ModelPrice.PromptTier::cacheCreationInputTokenPriceAbove1hr)
                .orElse(scaledToTier(modelPrice.cacheCreationInputTokenPriceAbove1hr(),
                        modelPrice.cacheCreationInputTokenPrice(), fiveMinuteWritePrice))
                .max(fiveMinuteWritePrice);
    }

    // A rate no tier publishes keeps its base ratio to the rate the matched tier changes: a 1-hour cache write to the
    // 5-minute one, as Claude's own tiers do, and reasoning and audio tokens to the text rate they're part of, as
    // Gemini Pro's do. LiteLLM keeps the base rate there.
    static BigDecimal scaledToTier(BigDecimal baseRate, BigDecimal baseTextRate, BigDecimal tierTextRate) {
        return isPositive(baseTextRate) && tierTextRate.compareTo(baseTextRate) != 0
                ? baseRate.multiply(tierTextRate).divide(baseTextRate, MathContext.DECIMAL64)
                : baseRate;
    }

    // A modality's part of a bucket bills at the modality's rate only when it has one, and never beyond the bucket.
    private static long partAtOwnRate(BigDecimal rate, long part, long bucket) {
        return isPositive(rate) ? Math.clamp(part, 0, Math.max(0, bucket)) : 0;
    }

    // A modality's input count includes its cache reads, which bill as cache.
    private static long uncached(long input, long cacheRead) {
        return input - Math.clamp(cacheRead, 0, Math.max(0, input));
    }

    // A provider that publishes no cache rate bills its cached tokens as plain input.
    private static BigDecimal orInputPrice(BigDecimal price, BigDecimal fallbackPrice) {
        return isPositive(price) ? price : fallbackPrice;
    }

    // The whole prompt, cache included, decides which above_NNNk tier applies.
    private static int tierBasis(long promptTokens) {
        return (int) Math.min(promptTokens, Integer.MAX_VALUE);
    }

    private static BigDecimal cost(BigDecimal price, long tokens) {
        return price.multiply(BigDecimal.valueOf(tokens));
    }

    private static boolean isPositive(BigDecimal value) {
        return value != null && value.compareTo(BigDecimal.ZERO) > 0;
    }

    @Builder(toBuilder = true)
    private record TokenBucket(long tokens, @NonNull BigDecimal price, @Nullable String sliceKey) {
    }
}
