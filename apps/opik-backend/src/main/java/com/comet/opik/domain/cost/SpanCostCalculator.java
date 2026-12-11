package com.comet.opik.domain.cost;

import com.comet.opik.domain.token_usage.model.AnthropicNativeUsage;
import com.comet.opik.domain.token_usage.model.BedrockConverseNativeUsage;
import com.comet.opik.domain.token_usage.model.GeminiNativeUsage;
import com.comet.opik.domain.token_usage.model.OpenAiLikeUsage;
import com.comet.opik.domain.token_usage.model.OpenAiNativeUsage;
import com.comet.opik.domain.token_usage.model.SpanUsage;
import lombok.Builder;
import lombok.NonNull;
import lombok.experimental.UtilityClass;

import javax.annotation.Nullable;

import java.math.BigDecimal;
import java.math.MathContext;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.Set;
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
        return switch (usage.nativeUsage()) {
            case AnthropicNativeUsage anthropic -> anthropicCost(modelPrice, anthropic);
            case BedrockConverseNativeUsage bedrock -> bedrockCost(modelPrice, bedrock);
            case GeminiNativeUsage gemini -> geminiCost(modelPrice, gemini);
            case OpenAiNativeUsage openAi -> openAiCost(modelPrice, openAi);
            case null -> totalsCost(modelPrice, usage.openAiLike());
        };
    }

    private static BigDecimal anthropicCost(ModelPrice modelPrice, AnthropicNativeUsage usage) {
        int tierBasis = tierBasis(usage.toOpenAiLike().promptTokens());
        BigDecimal inputPrice = modelPrice.effectiveInputPrice(tierBasis);
        BigDecimal fiveMinuteWritePrice = orInputPrice(
                modelPrice.effectiveCacheCreationInputTokenPrice(tierBasis), inputPrice);
        BigDecimal oneHourWritePrice = oneHourWritePrice(modelPrice, tierBasis, fiveMinuteWritePrice);
        return cost(inputPrice, usage.inputTokens())
                .add(cost(orInputPrice(modelPrice.effectiveCacheReadInputTokenPrice(tierBasis), inputPrice),
                        usage.cacheReadInputTokens()))
                .add(cost(fiveMinuteWritePrice, usage.cacheCreation5mInputTokens()))
                .add(cost(oneHourWritePrice, usage.cacheCreation1hInputTokens()))
                .add(cost(modelPrice.effectiveOutputPrice(tierBasis), usage.outputTokens()));
    }

    private static BigDecimal bedrockCost(ModelPrice modelPrice, BedrockConverseNativeUsage usage) {
        int tierBasis = tierBasis(usage.toOpenAiLike().promptTokens());
        BigDecimal inputPrice = modelPrice.effectiveInputPrice(tierBasis);
        BigDecimal fiveMinuteWritePrice = orInputPrice(
                modelPrice.effectiveCacheCreationInputTokenPrice(tierBasis), inputPrice);
        return cost(inputPrice, usage.inputTokens())
                .add(cost(orInputPrice(modelPrice.effectiveCacheReadInputTokenPrice(tierBasis), inputPrice),
                        usage.cacheReadInputTokens()))
                .add(cost(fiveMinuteWritePrice, usage.cacheWriteInputTokens() - usage.cacheWrite1hInputTokens()))
                .add(cost(oneHourWritePrice(modelPrice, tierBasis, fiveMinuteWritePrice),
                        usage.cacheWrite1hInputTokens()))
                .add(cost(modelPrice.effectiveOutputPrice(tierBasis), usage.outputTokens()));
    }

    private static BigDecimal geminiCost(ModelPrice modelPrice, GeminiNativeUsage usage) {
        long promptTokens = usage.toOpenAiLike().promptTokens();
        int tierBasis = tierBasis(promptTokens);
        BigDecimal inputPrice = modelPrice.effectiveInputPrice(tierBasis);
        BigDecimal outputPrice = modelPrice.effectiveOutputPrice(tierBasis);
        long cachedTokens = Math.min(usage.cachedContentTokenCount(), promptTokens);
        return cost(inputPrice, promptTokens - cachedTokens)
                .add(cost(orInputPrice(modelPrice.effectiveCacheReadInputTokenPrice(tierBasis), inputPrice),
                        cachedTokens))
                .add(cost(outputPrice, usage.candidatesTokenCount()))
                .add(cost(orInputPrice(sliceRate(modelPrice, BuiltInPricedField.REASONING_TOKENS,
                        modelPrice.outputReasoningTokenPrice(), modelPrice.outputPrice(), outputPrice), outputPrice),
                        usage.thoughtsTokenCount()));
    }

    private static BigDecimal openAiCost(ModelPrice modelPrice, OpenAiNativeUsage usage) {
        int tierBasis = tierBasis(usage.promptTokens());
        BigDecimal inputPrice = modelPrice.effectiveInputPrice(tierBasis);
        BigDecimal outputPrice = modelPrice.effectiveOutputPrice(tierBasis);
        OpenAiBuckets buckets = OpenAiBuckets.of(modelPrice, usage);

        BigDecimal fiveMinuteWritePrice = orInputPrice(
                modelPrice.effectiveCacheCreationInputTokenPrice(tierBasis), inputPrice);
        return cost(inputPrice, buckets.textPromptTokens())
                .add(cost(sliceRate(modelPrice, BuiltInPricedField.AUDIO_INPUT_TOKENS,
                        modelPrice.inputAudioTokenPrice(), modelPrice.inputPrice(), inputPrice),
                        buckets.audioPromptTokens()))
                .add(cost(orInputPrice(modelPrice.effectiveCacheReadInputTokenPrice(tierBasis), inputPrice),
                        usage.cachedTokens()))
                .add(cost(fiveMinuteWritePrice, usage.cacheWriteTokens() - usage.cacheWrite1hTokens()))
                .add(cost(oneHourWritePrice(modelPrice, tierBasis, fiveMinuteWritePrice), usage.cacheWrite1hTokens()))
                .add(cost(outputPrice, buckets.standardCompletionTokens()))
                .add(cost(sliceRate(modelPrice, BuiltInPricedField.AUDIO_OUTPUT_TOKENS,
                        modelPrice.outputAudioTokenPrice(), modelPrice.outputPrice(), outputPrice),
                        buckets.audioCompletionTokens()))
                .add(cost(sliceRate(modelPrice, BuiltInPricedField.REASONING_TOKENS,
                        modelPrice.outputReasoningTokenPrice(), modelPrice.outputPrice(), outputPrice),
                        buckets.reasoningTokens()));
    }

    // A custom rate is flat. A built-in one keeps its ratio to the text rate it's part of, whose tier may change it.
    private static BigDecimal sliceRate(ModelPrice modelPrice, String key, BigDecimal rate, BigDecimal baseTextRate,
            BigDecimal tierTextRate) {
        return modelPrice.customBuiltInRates().contains(key) ? rate : scaledToTier(rate, baseTextRate, tierTextRate);
    }

    // Audio and reasoning are subsets of the prompt and completion, split out only when they have a rate of their own;
    // otherwise they bill as text.
    @Builder(toBuilder = true)
    private record OpenAiBuckets(long textPromptTokens, long audioPromptTokens, long standardCompletionTokens,
            long audioCompletionTokens, long reasoningTokens) {

        static OpenAiBuckets of(ModelPrice modelPrice, OpenAiNativeUsage usage) {
            // Audio isn't capped at the uncached prompt: Realtime counts cached audio inside audio_tokens too.
            long audioPromptTokens = isPositive(modelPrice.inputAudioTokenPrice()) ? usage.audioPromptTokens() : 0;
            // A reported text count is used as sent, so a negative one (corrupt input) is clamped like a derived one.
            long textPromptTokens = Math.max(0, Optional.ofNullable(usage.textPromptTokens())
                    .orElse(usage.promptTokens() - usage.cachedTokens() - usage.cacheWriteTokens()
                            - audioPromptTokens));
            long audioCompletionTokens = isPositive(modelPrice.outputAudioTokenPrice())
                    ? usage.audioCompletionTokens()
                    : 0;
            long textCompletionTokens = Math.max(0, Optional.ofNullable(usage.textCompletionTokens())
                    .orElse(usage.completionTokens() - audioCompletionTokens));
            long reasoningTokens = isPositive(modelPrice.outputReasoningTokenPrice())
                    ? Math.clamp(usage.reasoningTokens(), 0, textCompletionTokens)
                    : 0;
            return OpenAiBuckets.builder()
                    .textPromptTokens(textPromptTokens)
                    .audioPromptTokens(audioPromptTokens)
                    .standardCompletionTokens(textCompletionTokens - reasoningTokens)
                    .audioCompletionTokens(audioCompletionTokens)
                    .reasoningTokens(reasoningTokens)
                    .build();
        }
    }

    private static BigDecimal totalsCost(ModelPrice modelPrice, OpenAiLikeUsage usage) {
        long promptTokens = Optional.ofNullable(usage.promptTokens()).orElse(0L);
        int tierBasis = tierBasis(promptTokens);
        return cost(modelPrice.effectiveInputPrice(tierBasis), promptTokens)
                .add(cost(modelPrice.effectiveOutputPrice(tierBasis),
                        Optional.ofNullable(usage.completionTokens()).orElse(0L)));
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

    /**
     * A carve-out takes its tokens out of what its side bills at the text rate, after the built-in audio and reasoning
     * slices, and bills them at its own rate instead:
     * <ul>
     * <li>The side is the text remainder the usage format already bills at the text rate: OpenAI's prompt less cache and
     * audio, and completion less audio and reasoning; Anthropic's and Bedrock's uncached input and output; Gemini's prompt
     * less cache, and candidates (thoughts bill on top of candidates, so they're never carved); the totals otherwise.</li>
     * <li>Past the text, a carve-out's tokens are taken to be in the side's other buckets (cache, audio, reasoning),
     * which already bill them, so they don't bill again. Tokens past the side's whole count were in no bucket, so they
     * bill at the rate. Carve-outs share a side in key order.</li>
     * <li>When the provider reports the text count (OpenAI's {@code text_tokens}), its split counts images and audio
     * outside the text, so a carve-out bills in full and first fills what the reported counts leave of the side. Only
     * the part that overflows that was counted in the text too, and comes out of it.</li>
     * <li>The rate is flat: it doesn't follow prompt tiers. The text it replaces is credited at the side's tier rate,
     * the rate it was billed at.</li>
     * <li>A price whose calculator bills no tokens (video, speech, none) has nothing to carve from, so a carve-out bills
     * the amount at its rate.</li>
     * </ul>
     */
    public static List<UnitCharge> unitCharges(@NonNull ModelPrice modelPrice, @NonNull SpanUsage usage) {
        if (!modelPrice.hasUnitRates()) {
            return List.of();
        }
        TextSides sides = modelPrice.billsTokens() ? textSides(modelPrice, usage) : TextSides.NONE;
        TextSide input = sides.input();
        TextSide output = sides.output();
        var charges = new ArrayList<UnitCharge>();
        for (UnitRate rate : modelPrice.unitRates().stream()
                .sorted(Comparator.comparing(UnitRate::fieldKey))
                .toList()) {
            long amount = originalCount(usage, rate.fieldKey());
            if (amount <= 0) {
                continue;
            }
            TextSide side = switch (rate.partOf()) {
                case NONE -> TextSide.NONE;
                case INPUT -> input;
                case OUTPUT -> output;
            };
            Carve carve = side.carve(amount);
            if (rate.partOf() == UnitRatePartOf.INPUT) {
                input = carve.rest();
            } else if (rate.partOf() == UnitRatePartOf.OUTPUT) {
                output = carve.rest();
            }
            charges.add(UnitCharge.builder()
                    .rate(rate)
                    .amount(amount)
                    .billed(carve.billed())
                    .carved(carve.carved())
                    .capped(carve.billed() < amount)
                    .cost(rateCost(rate, carve.billed()))
                    .textCredit(cost(side.rate(), carve.carved()))
                    .build());
        }
        return List.copyOf(charges);
    }

    /**
     * The built-in slices the calculator billed at a rate of their own, each as the charge it already is inside the
     * calculator's cost, so a breakdown can show it like a unit rate: the ones a custom rate set, and the ones still at
     * Opik's built-in rate. A token slice comes out of the text count it's part of, so its text credit is what it would
     * have cost at the text rate; a count the provider reports as text only never held it. Video and speech show only
     * when a custom rate set them, as their built-in rate is the whole price.
     */
    public static List<UnitCharge> builtInSliceCharges(@NonNull ModelPrice modelPrice, @NonNull SpanUsage usage) {
        Set<String> keys = modelPrice.customBuiltInRates();
        var charges = new ArrayList<UnitCharge>();
        if (modelPrice.calculator() == VIDEO_GENERATION_CALCULATOR
                && keys.contains(BuiltInPricedField.VIDEO_DURATION_SECONDS)) {
            long seconds = originalCount(usage, VIDEO_DURATION_KEY);
            sliceCharge(BuiltInPricedField.VIDEO_DURATION_SECONDS, UnitRatePartOf.NONE,
                    modelPrice.videoOutputPrice(), seconds, seconds, null).ifPresent(charges::add);
        }
        if (modelPrice.calculator() == AUDIO_SPEECH_CALCULATOR && keys.contains(BuiltInPricedField.INPUT_CHARACTERS)) {
            long characters = originalCount(usage, INPUT_CHARACTERS_KEY);
            sliceCharge(BuiltInPricedField.INPUT_CHARACTERS, UnitRatePartOf.NONE,
                    modelPrice.audioInputCharacterPrice(), characters, characters, null).ifPresent(charges::add);
        }
        if (!modelPrice.billsTokens()) {
            return List.copyOf(charges);
        }
        switch (usage.nativeUsage()) {
            case OpenAiNativeUsage openAi -> {
                int tierBasis = tierBasis(openAi.promptTokens());
                BigDecimal inputPrice = modelPrice.effectiveInputPrice(tierBasis);
                BigDecimal outputPrice = modelPrice.effectiveOutputPrice(tierBasis);
                OpenAiBuckets buckets = OpenAiBuckets.of(modelPrice, openAi);
                sliceCharge(BuiltInPricedField.AUDIO_INPUT_TOKENS, UnitRatePartOf.INPUT,
                        sliceRate(modelPrice, BuiltInPricedField.AUDIO_INPUT_TOKENS,
                                modelPrice.inputAudioTokenPrice(), modelPrice.inputPrice(), inputPrice),
                        openAi.audioPromptTokens(), buckets.audioPromptTokens(),
                        openAi.textPromptTokens() == null ? inputPrice : null).ifPresent(charges::add);
                sliceCharge(BuiltInPricedField.AUDIO_OUTPUT_TOKENS, UnitRatePartOf.OUTPUT,
                        sliceRate(modelPrice, BuiltInPricedField.AUDIO_OUTPUT_TOKENS,
                                modelPrice.outputAudioTokenPrice(), modelPrice.outputPrice(), outputPrice),
                        openAi.audioCompletionTokens(), buckets.audioCompletionTokens(),
                        openAi.textCompletionTokens() == null ? outputPrice : null).ifPresent(charges::add);
                // Reasoning is inside the text completion even when the provider reports that count.
                sliceCharge(BuiltInPricedField.REASONING_TOKENS, UnitRatePartOf.OUTPUT,
                        sliceRate(modelPrice, BuiltInPricedField.REASONING_TOKENS,
                                modelPrice.outputReasoningTokenPrice(), modelPrice.outputPrice(), outputPrice),
                        openAi.reasoningTokens(), buckets.reasoningTokens(), outputPrice).ifPresent(charges::add);
            }
            case GeminiNativeUsage gemini -> {
                if (isPositive(modelPrice.outputReasoningTokenPrice())) {
                    BigDecimal outputPrice = modelPrice.effectiveOutputPrice(
                            tierBasis(gemini.toOpenAiLike().promptTokens()));
                    sliceCharge(BuiltInPricedField.REASONING_TOKENS, UnitRatePartOf.OUTPUT,
                            sliceRate(modelPrice, BuiltInPricedField.REASONING_TOKENS,
                                    modelPrice.outputReasoningTokenPrice(), modelPrice.outputPrice(), outputPrice),
                            gemini.thoughtsTokenCount(), gemini.thoughtsTokenCount(), outputPrice)
                            .ifPresent(charges::add);
                }
            }
            // The other formats bill no audio or reasoning slice.
            case AnthropicNativeUsage _ -> {
            }
            case BedrockConverseNativeUsage _ -> {
            }
            case null -> {
            }
        }
        return List.copyOf(charges);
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

    private static Optional<UnitCharge> sliceCharge(String key, UnitRatePartOf partOf, BigDecimal perUnit,
            long amount, long billed, @Nullable BigDecimal textRate) {
        if (billed <= 0) {
            return Optional.empty();
        }
        long ratePer = ModelPriceField.builtIn(key).orElseThrow().ratePer();
        long carved = textRate == null ? 0 : billed;
        return Optional.of(UnitCharge.builder()
                .rate(UnitRate.builder()
                        .fieldKey(key)
                        .rate(perUnit.multiply(BigDecimal.valueOf(ratePer)))
                        .ratePer(ratePer)
                        .partOf(partOf)
                        .build())
                .amount(amount)
                .billed(billed)
                .carved(carved)
                .capped(amount > billed)
                .cost(cost(perUnit, billed))
                .textCredit(textRate == null ? BigDecimal.ZERO : cost(textRate, carved))
                .build());
    }

    public static BigDecimal netUnitCost(@NonNull ModelPrice modelPrice, @NonNull SpanUsage usage) {
        if (!modelPrice.hasUnitRates()) {
            return BigDecimal.ZERO;
        }
        return unitCharges(modelPrice, usage).stream()
                .map(UnitCharge::netCost)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    // The division is the only inexact step (a rate per 60 seconds), so it is done last and rounded to 34 digits rather
    // than throwing, which would price the whole span at 0.
    private static BigDecimal rateCost(UnitRate rate, long billed) {
        BigDecimal total = rate.rate().multiply(BigDecimal.valueOf(billed));
        return rate.ratePer() == 1
                ? total
                : total.divide(BigDecimal.valueOf(rate.ratePer()), MathContext.DECIMAL128);
    }

    // A carve-out fills the side in this order: what no reported count holds, the text, then the other buckets.
    @Builder(toBuilder = true)
    private record TextSide(long unreported, long text, long otherBuckets, @NonNull BigDecimal rate) {
        static final TextSide NONE = TextSide.builder().rate(BigDecimal.ZERO).build();

        static TextSide derived(long text, long whole, BigDecimal rate) {
            long textTokens = Math.max(0, text);
            return TextSide.builder().text(textTokens).otherBuckets(Math.max(0, whole - textTokens)).rate(rate).build();
        }

        static TextSide reported(long text, long unreported, BigDecimal rate) {
            return TextSide.builder().unreported(Math.max(0, unreported)).text(Math.max(0, text)).rate(rate).build();
        }

        Carve carve(long amount) {
            long fromUnreported = Math.min(amount, unreported);
            long carved = Math.min(amount - fromUnreported, text);
            long fromOtherBuckets = Math.min(amount - fromUnreported - carved, otherBuckets);
            return new Carve(carved, amount - fromOtherBuckets, toBuilder()
                    .unreported(unreported - fromUnreported)
                    .text(text - carved)
                    .otherBuckets(otherBuckets - fromOtherBuckets)
                    .build());
        }
    }

    private record Carve(long carved, long billed, @NonNull TextSide rest) {
    }

    @Builder(toBuilder = true)
    private record TextSides(@NonNull TextSide input, @NonNull TextSide output) {
        static final TextSides NONE = TextSides.builder().input(TextSide.NONE).output(TextSide.NONE).build();
    }

    // Mirrors the format methods above: each side is the count they bill at the plain input or output rate.
    private static TextSides textSides(ModelPrice modelPrice, SpanUsage usage) {
        return switch (usage.nativeUsage()) {
            case AnthropicNativeUsage anthropic -> textSides(modelPrice, anthropic.toOpenAiLike().promptTokens(),
                    anthropic.inputTokens(), anthropic.outputTokens());
            case BedrockConverseNativeUsage bedrock -> textSides(modelPrice, bedrock.toOpenAiLike().promptTokens(),
                    bedrock.inputTokens(), bedrock.outputTokens());
            case GeminiNativeUsage gemini -> {
                long promptTokens = gemini.toOpenAiLike().promptTokens();
                long cachedTokens = Math.min(gemini.cachedContentTokenCount(), promptTokens);
                yield textSides(modelPrice, promptTokens, promptTokens - cachedTokens, gemini.candidatesTokenCount());
            }
            case OpenAiNativeUsage openAi -> {
                int tierBasis = tierBasis(openAi.promptTokens());
                BigDecimal inputPrice = modelPrice.effectiveInputPrice(tierBasis);
                BigDecimal outputPrice = modelPrice.effectiveOutputPrice(tierBasis);
                OpenAiBuckets buckets = OpenAiBuckets.of(modelPrice, openAi);
                yield TextSides.builder()
                        .input(openAi.textPromptTokens() == null
                                ? TextSide.derived(buckets.textPromptTokens(), openAi.promptTokens(), inputPrice)
                                : TextSide.reported(buckets.textPromptTokens(), openAi.promptTokens()
                                        - buckets.textPromptTokens() - openAi.audioPromptTokens(), inputPrice))
                        .output(openAi.textCompletionTokens() == null
                                ? TextSide.derived(buckets.standardCompletionTokens(), openAi.completionTokens(),
                                        outputPrice)
                                : TextSide.reported(buckets.standardCompletionTokens(), openAi.completionTokens()
                                        - Math.max(0, openAi.textCompletionTokens())
                                        - openAi.audioCompletionTokens(), outputPrice))
                        .build();
            }
            case null -> {
                OpenAiLikeUsage totals = usage.openAiLike();
                long promptTokens = Optional.ofNullable(totals.promptTokens()).orElse(0L);
                yield textSides(modelPrice, promptTokens, promptTokens,
                        Optional.ofNullable(totals.completionTokens()).orElse(0L));
            }
        };
    }

    private static TextSides textSides(ModelPrice modelPrice, long promptTokens, long inputTokens, long outputTokens) {
        int tierBasis = tierBasis(promptTokens);
        return TextSides.builder()
                .input(TextSide.derived(inputTokens, promptTokens, modelPrice.effectiveInputPrice(tierBasis)))
                .output(TextSide.derived(outputTokens, outputTokens, modelPrice.effectiveOutputPrice(tierBasis)))
                .build();
    }

    private static long originalCount(SpanUsage usage, String name) {
        return Optional.ofNullable(usage.original().keys().get(name))
                .or(() -> Optional.ofNullable(usage.original().outerKeys().get(name)))
                .orElse(0);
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
}
