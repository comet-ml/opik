package com.comet.opik.domain.cost;

import com.comet.opik.utils.JsonUtils;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import lombok.Builder;
import org.apache.commons.lang3.StringUtils;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.math.MathContext;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Every price of the shipped price file, as the backend bills it. The file is replaced by an automated LiteLLM sync,
 * so these checks also guard every sync: a price field the backend ignores, or a rate it bills wrong, fails here.
 * Each failing check takes its own fix:
 * <ul>
 * <li>{@link Coverage#everyPriceIsBilledOrListedAsNotPriced}: bill the field, or list it with the reason in
 * {@link #NOT_PRICED}, or in {@link #NOT_PRICED_IN_FORMAT} when only one provider's usage format has no count for it.</li>
 * <li>{@link Coverage#anOverrideSetsEveryRateTheUpstreamRowItReplacesBills}: set the rate in the override, or remove
 * the override when upstream now prices the model right.</li>
 * <li>{@link Rates} and {@link Invariants}: fix the cost calculation. Listing a field as not priced never fixes a rate
 * billed wrong.</li>
 * </ul>
 * <p>
 * These tests guard what every span is billed: add a check for each cost path and each bug found, and never remove one.
 * When a fix shows a check expected the wrong cost, correct that check in the same change and say why.
 */
class PriceFileTest {

    // Prices of other modes, which the backend reads only for models of that mode.
    private static final Map<String, String> PRICED_IN_MODE = Map.of(
            "output_cost_per_video_per_second", "video_generation",
            "input_cost_per_character", "audio_speech");

    // Prices the backend doesn't bill, with the reason. A price a sync adds fails the coverage check until it's billed or
    // listed here.
    private static final Map<Pattern, String> NOT_PRICED = Map.of(
            Pattern.compile(".+_(batches|flex|priority|ultrafast|balanced|decisions)(_above_\\d+k?_tokens)?"),
            "service-tier and processing-mode prices: span usage doesn't say which one served the request",
            Pattern.compile("input_cost_per_token_cache_hit"),
            "DeepSeek's cache-hit price, which its entries also publish as cache_read_input_token_cost",
            Pattern.compile("explicit_cache_read_input_token_cost"),
            "Qwen's explicit-cache read price: no usage format tells explicit-cache reads from implicit ones, so they "
                    + "bill at cache_read_input_token_cost",
            Pattern.compile("(input|output)_dbu_cost_per_token"),
            "Databricks DBU units; the entries also publish dollar prices",
            Pattern.compile("(input|output)_cost_per_video_token|cache_creation_input_audio_token_cost"
                    + "|citation_cost_per_token"),
            "video tokens, audio cache writes and Perplexity's citations: no usage format reads those counts, so "
                    + "they bill at the text rates",
            Pattern.compile("(input_|output_)?cost_per_(image|pixel|second|character)(_[\\w.]+)?"
                    + "|input_cost_per_(video|audio)_per_second(_\\w+)?|output_cost_per_(video(_clip)?|billable_unit)"),
            "per-image, per-pixel, per-second, per-character, per-video, per-clip and per-unit prices: spans report "
                    + "tokens, and video and speech models are billed by their own calculators",
            Pattern.compile("search_context_cost_per_query|google_maps_grounding_cost_per_query|input_cost_per_query"
                    + "|input_cost_per_request|code_interpreter_cost_per_session|guardrail_cost_per_unit"
                    + "|annotation_cost_per_page|ocr_(add_on_|query_fields_)?cost_per_page|ocr_cost_per_credit"
                    + "|input_cost_per_text_message|cost_per_additional_result"),
            "per-request, per-message and per-tool prices: spans carry no count of searches, search results, tool "
                    + "sessions, pages, messages or requests");

    // Token rates a provider's usage format has no count for, with the reason.
    private static final Map<Format, Map<Pattern, String>> NOT_PRICED_IN_FORMAT = Map.of(
            Format.GEMINI, Map.of(
                    Pattern.compile("cache_creation_input_token_cost(_above_\\d+k?_tokens)?"),
                    "Gemini's usage has no cache-write count: explicit caches are created by a separate call",
                    Pattern.compile("(input|output)_cost_per_audio_token_above_\\d+k?_tokens"),
                    "audio rates of a prompt tier: above a tier, audio keeps its base ratio to the tier's text rate"),
            Format.OPENAI, Map.of(
                    Pattern.compile("cache_creation_input_token_cost_above_12hr(_above_\\d+k?_tokens)?"),
                    "OpenAI's 12-hour cache writes: no usage format reads OpenAI's split of cache writes by retention "
                            + "yet, so they bill like its other cache writes"));

    private static final List<PricedEntry> ENTRIES = pricedEntries();

    /** An entry of the price file as CostService prices it: the last one under its lookup key, or Opik's override. */
    record PricedEntry(String name, String provider, Map<String, JsonNode> fields) {

        BigDecimal price(String field) {
            var value = fields.get(field);
            return value != null && (value.isNumber() || value.isTextual())
                    ? new BigDecimal(value.asText())
                    : BigDecimal.ZERO;
        }

        boolean pricedByTokens() {
            String mode = Optional.ofNullable(fields.get("mode")).map(JsonNode::asText).orElse("");
            if (PRICED_IN_MODE.entrySet().stream()
                    .anyMatch(price -> mode.equals(price.getValue()) && price(price.getKey()).signum() > 0)) {
                return false;
            }
            return Stream.of("input_cost_per_token", "output_cost_per_token", "cache_creation_input_token_cost",
                    "cache_read_input_token_cost").anyMatch(field -> price(field).signum() > 0);
        }

        /** The prompt-size tiers LiteLLM detects, from the input rates: threshold to the label in the field names. */
        TreeMap<Integer, String> tiers() {
            var tiers = new TreeMap<Integer, String>();
            fields.keySet().forEach(field -> {
                Matcher matcher = ModelPriceTable.PROMPT_TIER_RATE.matcher(field);
                if (matcher.matches() && matcher.group(1).equals("input_cost_per_token")
                        && price(field).signum() > 0) {
                    tiers.put(Integer.parseInt(matcher.group(2)) * (matcher.group(3).isEmpty() ? 1 : 1000),
                            matcher.group(2) + matcher.group(3));
                }
            });
            return tiers;
        }
    }

    private static List<PricedEntry> pricedEntries() {
        var entriesByKey = upstreamEntries();
        directOverrides().forEach((name, fields) -> key(name, fields)
                .ifPresent(key -> entriesByKey.put(key, new PricedEntry(name, provider(fields), fields))));
        return List.copyOf(entriesByKey.values());
    }

    /** The upstream rows by the key ModelPriceTable prices them under, before Opik's overrides replace some. */
    private static Map<String, PricedEntry> upstreamEntries() {
        var entriesByKey = new LinkedHashMap<String, PricedEntry>();
        // ModelPriceTable merges OpenRouter's file into LiteLLM's by model name before keying the prices.
        var upstream = readEntries(ModelPriceTable.MODEL_PRICES_FILE);
        upstream.putAll(readEntries(ModelPriceTable.MODEL_PRICES_OPENROUTER_FILE));
        // A per-image row such as 1024-x-1024/gpt-image-1.5 shares its model's key, and never replaces its token rates.
        upstream.forEach((name, fields) -> key(name, fields).ifPresent(key -> entriesByKey.merge(key,
                new PricedEntry(name, provider(fields), fields),
                (kept, entry) -> kept.pricedByTokens() && !entry.pricedByTokens() ? kept : entry)));
        return entriesByKey;
    }

    // An alias_of override prices like its target, so it adds nothing to check.
    private static Map<String, Map<String, JsonNode>> directOverrides() {
        var overrides = readEntries(ModelPriceTable.MODEL_PRICES_OVERRIDES_FILE);
        overrides.values().removeIf(fields -> fields.containsKey("alias_of"));
        return overrides;
    }

    private static Map<String, Map<String, JsonNode>> readEntries(String file) {
        try {
            Map<String, Map<String, JsonNode>> entries = new LinkedHashMap<>(JsonUtils.readJsonFile(file,
                    new TypeReference<Map<String, Map<String, JsonNode>>>() {
                    }));
            entries.remove("sample_spec");
            return entries;
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }

    // ModelPriceTable keys a price by the name after its first "/" and the provider, and skips Bedrock's legacy paths.
    private static Optional<String> key(String name, Map<String, JsonNode> fields) {
        String provider = provider(fields);
        if (provider.isBlank() || (provider.equals("bedrock") && name.contains("/"))) {
            return Optional.empty();
        }
        return Optional.of((name.contains("/") ? StringUtils.substringAfter(name, "/") : name) + "/" + provider);
    }

    private static String provider(Map<String, JsonNode> fields) {
        return Optional.ofNullable(fields.get("litellm_provider")).map(JsonNode::asText).orElse("");
    }

    static Stream<String> providers() {
        return ENTRIES.stream().filter(PricedEntry::pricedByTokens).map(PricedEntry::provider).distinct().sorted();
    }

    static Stream<String> providersWithOneHourWrites() {
        return providers().filter(provider -> Format.of(provider).billedRates()
                .contains("cache_creation_input_token_cost_above_1hr"));
    }

    private static Stream<PricedEntry> entriesPricedByTokens(String provider) {
        return ENTRIES.stream().filter(entry -> entry.provider().equals(provider) && entry.pricedByTokens());
    }

    // A small prompt, and each tier threshold: exactly at it, which stays below it, and just above it.
    private static Stream<Integer> promptSizes(PricedEntry entry) {
        return Stream.concat(Stream.of(2_000),
                entry.tiers().keySet().stream().flatMap(threshold -> Stream.of(threshold, threshold + 1_000)));
    }

    private static BigDecimal billed(PricedEntry entry, Tokens tokens) {
        return CostService.calculateCost(entry.name(), entry.provider(),
                tokens.usage(Format.of(entry.provider())), null);
    }

    @Nested
    class Coverage {

        @Test
        void everyPriceIsBilledOrListedAsNotPriced() {
            var unaccounted = new TreeMap<String, TreeSet<String>>();
            Stream.of(ModelPriceTable.MODEL_PRICES_FILE, ModelPriceTable.MODEL_PRICES_OPENROUTER_FILE,
                    ModelPriceTable.MODEL_PRICES_OVERRIDES_FILE)
                    .flatMap(file -> readEntries(file).values().stream())
                    .forEach(fields -> {
                        String provider = Optional.ofNullable(fields.get("litellm_provider")).map(JsonNode::asText)
                                .orElse("");
                        var format = Format.of(provider);
                        fields.forEach((field, value) -> {
                            if (field.contains("cost") && isPrice(value) && !accountedFor(field, fields, format)) {
                                unaccounted.computeIfAbsent("%s in the %s format".formatted(field, format),
                                        unused -> new TreeSet<>()).add(provider);
                            }
                        });
                    });

            assertThat(unaccounted)
                    .as("price fields their provider's usage format doesn't bill and NOT_PRICED doesn't list, "
                            + "with the providers")
                    .isEmpty();
        }

        /**
         * A direct override replaces its model's whole upstream row, so a rate upstream bills that it leaves out is lost.
         */
        @Test
        void anOverrideSetsEveryRateTheUpstreamRowItReplacesBills() {
            var upstream = upstreamEntries();
            var dropped = new TreeSet<String>();
            directOverrides().forEach((name, override) -> key(name, override).map(upstream::get)
                    .ifPresent(replaced -> replaced.fields().forEach((field, value) -> {
                        if (isPrice(value) && billed(field, replaced.fields(), Format.of(replaced.provider()))
                                && !override.containsKey(field)) {
                            dropped.add("%s: %s".formatted(name, field));
                        }
                    })));

            assertThat(dropped)
                    .as("upstream rates the overrides drop: set them in the override, or remove an override upstream "
                            + "now prices right")
                    .isEmpty();
        }

        // A rate written as a string is billed like a number, so it's checked like one. Text that isn't a decimal number
        // (such as "0x1") skips its model, so it isn't a price.
        private static boolean isPrice(JsonNode value) {
            if (value.isObject()) {
                return true;
            }
            if (!value.isNumber() && !value.isTextual()) {
                return false;
            }
            try {
                return new BigDecimal(value.asText()).signum() > 0;
            } catch (NumberFormatException exception) {
                return false;
            }
        }

        private static boolean accountedFor(String field, Map<String, JsonNode> fields, Format format) {
            return billed(field, fields, format)
                    || Stream.of(NOT_PRICED, NOT_PRICED_IN_FORMAT.getOrDefault(format, Map.of()))
                            .flatMap(notPriced -> notPriced.keySet().stream())
                            .anyMatch(pattern -> pattern.matcher(field).matches());
        }

        private static boolean billed(String field, Map<String, JsonNode> fields, Format format) {
            String mode = Optional.ofNullable(fields.get("mode")).map(JsonNode::asText).orElse("");
            Matcher tierRate = ModelPriceTable.PROMPT_TIER_RATE.matcher(field);
            String rate = tierRate.matches() ? tierRate.group(1) : field;
            return format.billedRates().contains(rate) || mode.equals(PRICED_IN_MODE.get(field));
        }
    }

    @Nested
    class Rates {

        @ParameterizedTest(name = "{0}")
        @MethodSource("com.comet.opik.domain.cost.PriceFileTest#providers")
        void billsEveryTokenRateOfEveryModelAsThePriceFileSays(String provider) {
            var mismatches = entriesPricedByTokens(provider)
                    .flatMap(entry -> promptSizes(entry).map(promptSize -> {
                        var tokens = Tokens.forPrompt(Format.of(provider), promptSize);
                        BigDecimal expected = expectedCost(entry, tokens);
                        BigDecimal actual = billed(entry, tokens);
                        return expected.compareTo(actual) == 0
                                ? null
                                : "%s with a %,d-token prompt: expected %s, billed %s".formatted(entry.name(),
                                        promptSize, expected.toPlainString(), actual.toPlainString());
                    }))
                    .filter(mismatch -> mismatch != null)
                    .toList();

            assertThat(mismatches).as("models of '%s' billed differently from the price file", provider).isEmpty();
        }

        /**
         * The cost from the price file's own fields: the highest tier the whole prompt exceeds, and each rate of that
         * tier, or the base rate when the tier doesn't publish it (LiteLLM's rule). A cache rate that isn't published
         * bills as input. A one-hour write never bills below a five-minute one. Above a tier, a rate it doesn't publish
         * keeps its base ratio to the rate it changes: a one-hour write to the five-minute one, reasoning and audio to
         * their text rate.
         */
        private static BigDecimal expectedCost(PricedEntry entry, Tokens tokens) {
            var tier = Optional.ofNullable(entry.tiers().lowerEntry(Math.toIntExact(tokens.prompt())))
                    .map(Map.Entry::getValue);
            UnaryOperator<String> tiered = field -> tier
                    .map(label -> field + "_above_" + label + "_tokens")
                    .filter(tierField -> entry.price(tierField).signum() > 0)
                    .orElse(field);
            BigDecimal input = entry.price(tiered.apply("input_cost_per_token"));
            BigDecimal output = entry.price(tiered.apply("output_cost_per_token"));
            BigDecimal cacheRead = orElse(entry.price(tiered.apply("cache_read_input_token_cost")), input);
            BigDecimal fiveMinuteWrite = orElse(entry.price(tiered.apply("cache_creation_input_token_cost")), input);
            String oneHourRate = tiered.apply("cache_creation_input_token_cost_above_1hr");
            BigDecimal oneHourWrite = (!oneHourRate.equals("cache_creation_input_token_cost_above_1hr")
                    ? entry.price(oneHourRate)
                    : scaled(entry.price("cache_creation_input_token_cost_above_1hr"),
                            entry.price("cache_creation_input_token_cost"), fiveMinuteWrite))
                    .max(fiveMinuteWrite);
            BigDecimal baseInput = entry.price("input_cost_per_token");
            BigDecimal baseOutput = entry.price("output_cost_per_token");
            BigDecimal reasoning = scaled(entry.price("output_cost_per_reasoning_token"), baseOutput, output);
            BigDecimal audioInput = scaled(entry.price("input_cost_per_audio_token"), baseInput, input);
            BigDecimal audioOutput = scaled(entry.price("output_cost_per_audio_token"), baseOutput, output);
            BigDecimal imageInput = scaled(entry.price("input_cost_per_image_token"), baseInput, input);
            BigDecimal imageOutput = scaled(entry.price("output_cost_per_image_token"), baseOutput, output);
            BigDecimal baseCacheRead = entry.price("cache_read_input_token_cost");
            BigDecimal tierCacheRead = entry.price(tiered.apply("cache_read_input_token_cost"));
            BigDecimal audioCacheRead = scaled(entry.price("cache_read_input_audio_token_cost"), baseCacheRead,
                    tierCacheRead);
            BigDecimal imageCacheRead = scaled(entry.price("cache_read_input_image_token_cost"), baseCacheRead,
                    tierCacheRead);
            // A modality bills as text unless the model has a rate for it.
            long audioIn = audioInput.signum() > 0 ? tokens.audioInput() : 0;
            long imageIn = imageInput.signum() > 0 ? tokens.imageInput() : 0;
            long audioCached = audioCacheRead.signum() > 0 ? tokens.audioCacheRead() : 0;
            long imageCached = imageCacheRead.signum() > 0 ? tokens.imageCacheRead() : 0;
            long audioOut = audioOutput.signum() > 0 ? tokens.audioOutput() : 0;
            long imageOut = imageOutput.signum() > 0 ? tokens.imageOutput() : 0;
            BigDecimal modalities = cost(input, tokens.input() + tokens.audioInput() - audioIn + tokens.imageInput()
                    - imageIn)
                    .add(cost(audioInput, audioIn))
                    .add(cost(imageInput, imageIn))
                    .add(cost(cacheRead, tokens.cacheRead() + tokens.audioCacheRead() - audioCached
                            + tokens.imageCacheRead() - imageCached))
                    .add(cost(audioCacheRead, audioCached))
                    .add(cost(imageCacheRead, imageCached))
                    .add(cost(audioOutput, audioOut))
                    .add(cost(imageOutput, imageOut));
            long modalityOutputAsText = tokens.audioOutput() - audioOut + tokens.imageOutput() - imageOut;

            return switch (Format.of(entry.provider())) {
                case ANTHROPIC, BEDROCK_CONVERSE -> modalities
                        .add(cost(fiveMinuteWrite, tokens.fiveMinuteWrite()))
                        .add(cost(oneHourWrite, tokens.oneHourWrite()))
                        .add(cost(output, tokens.output() + modalityOutputAsText));
                case GEMINI -> modalities
                        .add(cost(output, tokens.output() + modalityOutputAsText))
                        .add(cost(orElse(reasoning, output), tokens.reasoning()));
                // Reasoning bills as output unless the model has a rate for it.
                case OPENAI -> {
                    long reasoningTokens = reasoning.signum() > 0 ? tokens.reasoning() : 0;
                    yield modalities
                            .add(cost(fiveMinuteWrite, tokens.fiveMinuteWrite()))
                            .add(cost(oneHourWrite, tokens.oneHourWrite()))
                            .add(cost(output, tokens.output() + tokens.reasoning() - reasoningTokens
                                    + modalityOutputAsText))
                            .add(cost(reasoning, reasoningTokens));
                }
            };
        }

        private static BigDecimal orElse(BigDecimal price, BigDecimal fallback) {
            return price.signum() > 0 ? price : fallback;
        }

        private static BigDecimal scaled(BigDecimal baseRate, BigDecimal baseTextRate, BigDecimal tierTextRate) {
            return baseTextRate.signum() > 0 && tierTextRate.compareTo(baseTextRate) != 0
                    ? baseRate.multiply(tierTextRate).divide(baseTextRate, MathContext.DECIMAL64)
                    : baseRate;
        }

        private static BigDecimal cost(BigDecimal price, long tokens) {
            return price.multiply(BigDecimal.valueOf(tokens));
        }
    }

    @Nested
    class Invariants {

        @ParameterizedTest(name = "{0}")
        @MethodSource("com.comet.opik.domain.cost.PriceFileTest#providersWithOneHourWrites")
        void aOneHourCacheWriteNeverBillsBelowAFiveMinuteOne(String provider) {
            var violations = entriesPricedByTokens(provider)
                    .flatMap(entry -> promptSizes(entry).filter(promptSize -> {
                        int writes = promptSize / 2;
                        var fiveMinute = Tokens.builder().input(promptSize - writes).fiveMinuteWrite(writes)
                                .output(100).build();
                        var oneHour = Tokens.builder().input(promptSize - writes).oneHourWrite(writes).output(100)
                                .build();
                        return billed(entry, oneHour).compareTo(billed(entry, fiveMinute)) < 0;
                    }).map(promptSize -> "%s with a %,d-token prompt".formatted(entry.name(), promptSize)))
                    .toList();

            assertThat(violations).as("one-hour writes billed below five-minute ones").isEmpty();
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("com.comet.opik.domain.cost.PriceFileTest#providers")
        void moreTokensNeverCostLess(String provider) {
            var format = Format.of(provider);
            var violations = entriesPricedByTokens(provider)
                    .flatMap(entry -> promptSizes(entry).flatMap(promptSize -> {
                        var tokens = Tokens.forPrompt(format, promptSize);
                        BigDecimal cost = billed(entry, tokens);
                        // One more token moves a prompt at a tier threshold above it.
                        return Stream.concat(Stream.of(tokens.withMoreInput(1)), tokens.withEachBucketGrown(format))
                                .filter(more -> billed(entry, more).compareTo(cost) < 0)
                                .map(more -> "%s: %s cost less than %s".formatted(entry.name(), more, tokens));
                    }))
                    .toList();

            assertThat(violations).as("usage billed below smaller usage").isEmpty();
        }
    }

    /** The usage format UsageFormats picks for the provider. */
    enum Format {
        ANTHROPIC,
        BEDROCK_CONVERSE,
        GEMINI,
        OPENAI;

        static Format of(String provider) {
            return switch (provider) {
                case "anthropic", "vertex_ai-anthropic_models" -> ANTHROPIC;
                case "bedrock", "bedrock_converse" -> BEDROCK_CONVERSE;
                case "gemini", "vertex_ai-language-models", "vertex_ai" -> GEMINI;
                default -> OPENAI;
            };
        }

        /** The token rates the format's usage has a count for, besides their prompt-size tiers. */
        Set<String> billedRates() {
            return switch (this) {
                case ANTHROPIC -> Set.of("input_cost_per_token", "output_cost_per_token",
                        "cache_read_input_token_cost", "cache_creation_input_token_cost",
                        "cache_creation_input_token_cost_above_1hr");
                case BEDROCK_CONVERSE -> Set.of("input_cost_per_token", "output_cost_per_token",
                        "cache_read_input_token_cost", "cache_creation_input_token_cost",
                        "cache_creation_input_token_cost_above_1hr", "input_cost_per_audio_token",
                        "input_cost_per_image_token", "output_cost_per_audio_token");
                case GEMINI -> Set.of("input_cost_per_token", "output_cost_per_token", "cache_read_input_token_cost",
                        "output_cost_per_reasoning_token", "input_cost_per_audio_token", "input_cost_per_image_token",
                        "cache_read_input_audio_token_cost", "cache_read_input_image_token_cost",
                        "output_cost_per_audio_token", "output_cost_per_image_token");
                case OPENAI -> Set.of("input_cost_per_token", "output_cost_per_token", "cache_read_input_token_cost",
                        "cache_creation_input_token_cost", "cache_creation_input_token_cost_above_1hr",
                        "output_cost_per_reasoning_token", "input_cost_per_audio_token", "output_cost_per_audio_token",
                        "input_cost_per_image_token", "output_cost_per_image_token",
                        "cache_read_input_audio_token_cost", "cache_read_input_image_token_cost");
            };
        }
    }

    /**
     * A call's tokens by what they bill as. The prompt is the uncached text input, the text cache, the cache writes and
     * each modality's uncached input and cache reads; the completion is the output, the reasoning and each modality's
     * output. Each format reports the modalities it has a rate for.
     */
    @Builder(toBuilder = true)
    record Tokens(long input, long cacheRead, long fiveMinuteWrite, long oneHourWrite, long output, long reasoning,
            long audioInput, long audioCacheRead, long imageInput, long imageCacheRead, long audioOutput,
            long imageOutput) {

        /** A prompt of the given size, split over every bucket the format reports. */
        static Tokens forPrompt(Format format, int prompt) {
            boolean cacheInside = format == Format.OPENAI || format == Format.GEMINI;
            var tokens = Tokens.builder()
                    .cacheRead(prompt / 5)
                    .fiveMinuteWrite(format == Format.GEMINI ? 0 : prompt / 10)
                    .oneHourWrite(format == Format.GEMINI ? 0 : prompt / 20)
                    .output(700)
                    .reasoning(cacheInside ? 300 : 0)
                    .audioInput(format == Format.ANTHROPIC ? 0 : 40)
                    .imageInput(format == Format.ANTHROPIC ? 0 : 30)
                    .audioOutput(format == Format.ANTHROPIC ? 0 : 20)
                    .audioCacheRead(cacheInside ? 10 : 0)
                    .imageCacheRead(cacheInside ? 10 : 0)
                    .imageOutput(cacheInside ? 15 : 0)
                    .build();
            return tokens.toBuilder().input(prompt - tokens.prompt()).build();
        }

        long prompt() {
            return input + cacheRead + fiveMinuteWrite + oneHourWrite + audioInput + audioCacheRead + imageInput
                    + imageCacheRead;
        }

        Tokens withMoreInput(long more) {
            return toBuilder().input(input + more).build();
        }

        Stream<Tokens> withEachBucketGrown(Format format) {
            var forPrompt = forPrompt(format, 2_000);
            return Stream.of(
                    withMoreInput(100),
                    forPrompt.cacheRead == 0 ? null : toBuilder().cacheRead(cacheRead + 100).build(),
                    forPrompt.fiveMinuteWrite == 0 ? null : toBuilder().fiveMinuteWrite(fiveMinuteWrite + 100).build(),
                    forPrompt.oneHourWrite == 0 ? null : toBuilder().oneHourWrite(oneHourWrite + 100).build(),
                    toBuilder().output(output + 100).build(),
                    forPrompt.reasoning == 0 ? null : toBuilder().reasoning(reasoning + 100).build(),
                    forPrompt.audioInput == 0 ? null : toBuilder().audioInput(audioInput + 100).build(),
                    forPrompt.audioCacheRead == 0 ? null : toBuilder().audioCacheRead(audioCacheRead + 100).build(),
                    forPrompt.imageInput == 0 ? null : toBuilder().imageInput(imageInput + 100).build(),
                    forPrompt.imageCacheRead == 0 ? null : toBuilder().imageCacheRead(imageCacheRead + 100).build(),
                    forPrompt.audioOutput == 0 ? null : toBuilder().audioOutput(audioOutput + 100).build(),
                    forPrompt.imageOutput == 0 ? null : toBuilder().imageOutput(imageOutput + 100).build())
                    .filter(tokens -> tokens != null);
        }

        /**
         * The usage as the format's provider reports it, with the semconv per-modality counts next to it. Those count
         * the cache reads inside each modality's input, as the semantic conventions define them.
         */
        Map<String, Integer> usage(Format format) {
            var usage = new HashMap<String, Long>();
            switch (format) {
                case ANTHROPIC -> usage.putAll(Map.of("input_tokens", input, "output_tokens", output,
                        "cache_read_input_tokens", cacheRead,
                        "cache_creation_input_tokens", fiveMinuteWrite + oneHourWrite,
                        "cache_creation.ephemeral_5m_input_tokens", fiveMinuteWrite,
                        "cache_creation.ephemeral_1h_input_tokens", oneHourWrite));
                // The SDK logs Converse's cacheDetails keyed by TTL. Converse's input and output include the
                // modalities.
                case BEDROCK_CONVERSE -> usage.putAll(Map.of("inputTokens", input + audioInput + imageInput,
                        "outputTokens", output + audioOutput, "cacheReadInputTokens", cacheRead,
                        "cacheWriteInputTokens", fiveMinuteWrite + oneHourWrite,
                        "cacheDetails.5m.inputTokens", fiveMinuteWrite, "cacheDetails.1h.inputTokens", oneHourWrite));
                case GEMINI -> usage.putAll(Map.of("prompt_token_count", prompt(),
                        "candidates_token_count", output + audioOutput + imageOutput,
                        "cached_content_token_count", cacheRead + audioCacheRead + imageCacheRead,
                        "thoughts_token_count", reasoning));
                case OPENAI -> usage.putAll(Map.of("prompt_tokens", prompt(),
                        "completion_tokens", output + reasoning + audioOutput + imageOutput,
                        "prompt_tokens_details.cached_tokens", cacheRead + audioCacheRead + imageCacheRead,
                        "prompt_tokens_details.cache_write_tokens", fiveMinuteWrite + oneHourWrite,
                        "prompt_tokens_details.cache_creation_token_details.ephemeral_1h_input_tokens", oneHourWrite,
                        "prompt_tokens_details.audio_tokens", audioInput + audioCacheRead,
                        "completion_tokens_details.reasoning_tokens", reasoning,
                        "completion_tokens_details.audio_tokens", audioOutput));
            }
            if (format != Format.ANTHROPIC) {
                usage.putAll(Map.of("audio.input_tokens", audioInput + audioCacheRead,
                        "audio.cache_read.input_tokens", audioCacheRead, "image.input_tokens",
                        imageInput + imageCacheRead,
                        "image.cache_read.input_tokens", imageCacheRead, "audio.output_tokens", audioOutput,
                        "image.output_tokens", imageOutput));
            }
            return usage.entrySet().stream()
                    .collect(Collectors.toMap(Map.Entry::getKey, count -> Math.toIntExact(count.getValue())));
        }
    }
}
