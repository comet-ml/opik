package com.comet.opik.infrastructure.llm;

import com.comet.opik.utils.JsonUtils;
import com.fasterxml.jackson.databind.JsonMappingException;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import com.fasterxml.jackson.databind.exc.UnrecognizedPropertyException;
import com.google.genai.types.GenerateContentConfig;
import jakarta.annotation.Nullable;
import jakarta.ws.rs.BadRequestException;
import lombok.Builder;
import org.apache.commons.collections4.MapUtils;
import org.apache.commons.lang3.StringUtils;

import java.io.UncheckedIOException;
import java.lang.reflect.RecordComponent;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/**
 * The custom parameters Gemini takes on Google AI Studio and Vertex AI: the sampling settings, under the names of
 * Google's {@link GenerateContentConfig}, so the same JSON means the same on both, e.g. {@code {"topK": 40, "seed": 7}}.
 * Any other key is refused rather than dropped, so a misspelt one, or one that would change the call or the shape of
 * the reply, never goes unnoticed.
 */
@Builder(toBuilder = true)
@JsonNaming(PropertyNamingStrategies.LowerCamelCaseStrategy.class)
public record GeminiCustomParameters(
        Double temperature,
        Double topP,
        Integer topK,
        Integer seed,
        Double frequencyPenalty,
        Double presencePenalty,
        Integer maxOutputTokens,
        List<String> stopSequences,
        Boolean responseLogprobs,
        Integer logprobs,
        String mediaResolution,
        List<SafetySetting> safetySettings) {

    public static final GeminiCustomParameters NONE = GeminiCustomParameters.builder().build();

    @Builder(toBuilder = true)
    @JsonNaming(PropertyNamingStrategies.LowerCamelCaseStrategy.class)
    public record SafetySetting(String category, String threshold) {
    }

    /** Throws a 400 naming the first key that isn't one of these settings, or whose value doesn't fit it. */
    public static GeminiCustomParameters parse(@Nullable Map<String, Object> customParameters) {
        var forGoogle = forGoogle(customParameters);
        if (forGoogle.isEmpty()) {
            return NONE;
        }
        GeminiCustomParameters parsed;
        try {
            parsed = JsonUtils.readValueStrictly(JsonUtils.valueToTree(forGoogle), GeminiCustomParameters.class);
        } catch (UncheckedIOException exception) {
            throw toBadRequest(exception.getCause());
        }
        requireCompleteSafetySettings(parsed.safetySettings());
        requirePositiveMaxOutputTokens(parsed.maxOutputTokens());
        return parsed;
    }

    /**
     * Sets the custom parameters over a config already built from the request, so a custom key wins. Throws as
     * {@link #parse} does, when called rather than when the config is built.
     */
    public static Optional<Consumer<GenerateContentConfig.Builder>> merger(
            @Nullable Map<String, Object> customParameters) {
        var parsed = parse(customParameters);
        if (NONE.equals(parsed)) {
            return Optional.empty();
        }
        var settings = JsonUtils.valueToTree(parsed);
        return Optional.of(builder -> JsonUtils.readForUpdatingStrictly(settings, builder));
    }

    public static Optional<Map<String, Object>> thinkingOnly(@Nullable Map<String, Object> customParameters) {
        return Optional.ofNullable(customParameters)
                .map(parameters -> parameters.get(GeminiThinkingParams.THINKING))
                .map(thinking -> Map.of(GeminiThinkingParams.THINKING, thinking));
    }

    /** All but Opik's own thinking level, which {@link GeminiThinkingParams} reads and never sends as it is. */
    private static Map<String, Object> forGoogle(@Nullable Map<String, Object> customParameters) {
        if (MapUtils.isEmpty(customParameters)) {
            return Map.of();
        }
        var forGoogle = new LinkedHashMap<>(customParameters);
        forGoogle.remove(GeminiThinkingParams.THINKING);
        return forGoogle;
    }

    private static BadRequestException toBadRequest(Throwable cause) {
        if (cause instanceof UnrecognizedPropertyException unrecognized) {
            var supported = Arrays.stream(unrecognized.getReferringClass().getRecordComponents())
                    .map(RecordComponent::getName)
                    .toList();
            return new BadRequestException("Unsupported Gemini setting in custom_parameters, key '%s', supported '%s'"
                    .formatted(pathOf(unrecognized), supported));
        }
        if (cause instanceof JsonMappingException mapping) {
            return new BadRequestException("Gemini setting in custom_parameters has a value of the wrong type, key '%s'"
                    .formatted(pathOf(mapping)));
        }
        return new BadRequestException("custom_parameters can't be read as Gemini settings");
    }

    private static String pathOf(JsonMappingException exception) {
        var path = exception.getPath().stream()
                .map(reference -> reference.getFieldName() != null
                        ? "." + reference.getFieldName()
                        : "[%d]".formatted(reference.getIndex()))
                .collect(Collectors.joining());
        return StringUtils.removeStart(path, ".");
    }

    // A cap of 0 or less could only ever produce an empty answer, as with the typed limit, which is never sent then.
    private static void requirePositiveMaxOutputTokens(@Nullable Integer maxOutputTokens) {
        if (maxOutputTokens != null && maxOutputTokens <= 0) {
            throw new BadRequestException(
                    "Gemini setting in custom_parameters must be above 0, key 'maxOutputTokens', value '%s'"
                            .formatted(maxOutputTokens));
        }
    }

    private static void requireCompleteSafetySettings(@Nullable List<SafetySetting> safetySettings) {
        if (safetySettings == null) {
            return;
        }
        IntStream.range(0, safetySettings.size())
                .filter(index -> safetySettings.get(index) == null
                        || safetySettings.get(index).category() == null
                        || safetySettings.get(index).threshold() == null)
                .findFirst()
                .ifPresent(index -> {
                    throw new BadRequestException(
                            "Gemini safety setting in custom_parameters needs a category and a threshold, key 'safetySettings[%d]'"
                                    .formatted(index));
                });
    }
}
