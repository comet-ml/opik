package com.comet.opik.infrastructure.llm.gemini;

import com.comet.opik.infrastructure.llm.GeminiCustomParameters;
import com.comet.opik.infrastructure.llm.GeminiCustomSafetySetting;
import com.comet.opik.infrastructure.llm.GeminiMaxOutputTokens;
import dev.langchain4j.http.client.HttpClientBuilder;
import dev.langchain4j.model.googleai.GeminiHarmBlockThreshold;
import dev.langchain4j.model.googleai.GeminiHarmCategory;
import dev.langchain4j.model.googleai.GeminiMediaResolutionLevel;
import dev.langchain4j.model.googleai.GeminiSafetySetting;
import dev.langchain4j.model.googleai.GoogleAiGeminiChatModel;
import dev.langchain4j.model.googleai.GoogleAiGeminiStreamingChatModel;
import dev.langchain4j.model.openai.internal.chat.ChatCompletionRequest;
import jakarta.ws.rs.BadRequestException;
import lombok.NonNull;
import org.apache.commons.lang3.EnumUtils;
import org.mapstruct.AfterMapping;
import org.mapstruct.BeanMapping;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.MappingTarget;
import org.mapstruct.Named;
import org.mapstruct.NullValuePropertyMappingStrategy;
import org.mapstruct.ReportingPolicy;
import org.mapstruct.factory.Mappers;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.stream.IntStream;

@Mapper(imports = GeminiMaxOutputTokens.class)
interface GeminiChatModelMapper {

    GeminiChatModelMapper INSTANCE = Mappers.getMapper(GeminiChatModelMapper.class);

    // Gemma 4 always returns `thought=true` Parts from the Google AI Studio API,
    // regardless of `thinkingConfig.includeThoughts`. With `returnThinking=null`
    // (LangChain4j's default), those parts get concatenated into the response
    // text, surfacing the reasoning trace to end users. Forcing `false` drops
    // them — matching how Gemini 2.5/3 already behaves (Gemini suppresses
    // thought parts API-side unless the client explicitly opts in).
    @Mapping(expression = "java(request.model())", target = "modelName")
    @Mapping(expression = "java(GeminiMaxOutputTokens.firstPositive(request).orElse(null))", target = "maxOutputTokens")
    @Mapping(expression = "java(request.stop())", target = "stopSequences")
    @Mapping(expression = "java(request.temperature())", target = "temperature")
    @Mapping(expression = "java(request.topP())", target = "topP")
    @Mapping(expression = "java(Boolean.FALSE)", target = "returnThinking")
    @Mapping(expression = "java(GeminiThinkingConfigMapper.fromCustomParameters(request.model(), request.customParameters()))", target = "thinkingConfig")
    GoogleAiGeminiChatModel toGeminiChatModel(
            @NonNull String apiKey, @NonNull ChatCompletionRequest request, @NonNull Duration timeout, int maxRetries,
            boolean logRequests, boolean logResponses, HttpClientBuilder httpClientBuilder);

    @Mapping(expression = "java(request.model())", target = "modelName")
    @Mapping(expression = "java(GeminiMaxOutputTokens.firstPositive(request).orElse(null))", target = "maxOutputTokens")
    @Mapping(expression = "java(request.stop())", target = "stopSequences")
    @Mapping(expression = "java(request.temperature())", target = "temperature")
    @Mapping(expression = "java(request.topP())", target = "topP")
    @Mapping(expression = "java(Boolean.FALSE)", target = "returnThinking")
    @Mapping(expression = "java(GeminiThinkingConfigMapper.fromCustomParameters(request.model(), request.customParameters()))", target = "thinkingConfig")
    GoogleAiGeminiStreamingChatModel toGeminiStreamingChatModel(
            @NonNull String apiKey, @NonNull ChatCompletionRequest request, @NonNull Duration timeout, int maxRetries,
            boolean logRequests, boolean logResponses, HttpClientBuilder httpClientBuilder);

    @AfterMapping
    default void applyCustomParameters(ChatCompletionRequest request,
            @MappingTarget GoogleAiGeminiChatModel.GoogleAiGeminiChatModelBuilder builder) {
        applyCustomParameters(GeminiCustomParameters.parse(request.customParameters()), builder);
    }

    @AfterMapping
    default void applyCustomParameters(ChatCompletionRequest request,
            @MappingTarget GoogleAiGeminiStreamingChatModel.GoogleAiGeminiStreamingChatModelBuilder builder) {
        applyCustomParameters(GeminiCustomParameters.parse(request.customParameters()), builder);
    }

    /**
     * The chat and streaming builders share these setters through a package-private langchain4j parent, so each is
     * generated. A setting without a setter fails the build.
     */
    @BeanMapping(nullValuePropertyMappingStrategy = NullValuePropertyMappingStrategy.IGNORE, unmappedTargetPolicy = ReportingPolicy.IGNORE, unmappedSourcePolicy = ReportingPolicy.ERROR)
    @Mapping(target = "mediaResolution", qualifiedByName = "aiStudioMediaResolution")
    @Mapping(target = "safetySettings", qualifiedByName = "aiStudioSafetySettings")
    void applyCustomParameters(GeminiCustomParameters customParameters,
            @MappingTarget GoogleAiGeminiChatModel.GoogleAiGeminiChatModelBuilder builder);

    @BeanMapping(nullValuePropertyMappingStrategy = NullValuePropertyMappingStrategy.IGNORE, unmappedTargetPolicy = ReportingPolicy.IGNORE, unmappedSourcePolicy = ReportingPolicy.ERROR)
    @Mapping(target = "mediaResolution", qualifiedByName = "aiStudioMediaResolution")
    @Mapping(target = "safetySettings", qualifiedByName = "aiStudioSafetySettings")
    void applyCustomParameters(GeminiCustomParameters customParameters,
            @MappingTarget GoogleAiGeminiStreamingChatModel.GoogleAiGeminiStreamingChatModelBuilder builder);

    @Named("aiStudioMediaResolution")
    default GeminiMediaResolutionLevel toAiStudioMediaResolution(String mediaResolution) {
        return aiStudioValue(GeminiMediaResolutionLevel.class, "mediaResolution", mediaResolution);
    }

    @Named("aiStudioSafetySettings")
    default List<GeminiSafetySetting> toAiStudioSafetySettings(
            List<GeminiCustomSafetySetting> safetySettings) {
        if (safetySettings == null) {
            return null;
        }
        return IntStream.range(0, safetySettings.size())
                .mapToObj(index -> new GeminiSafetySetting(
                        aiStudioValue(GeminiHarmCategory.class, "safetySettings[%d].category".formatted(index),
                                safetySettings.get(index).category()),
                        aiStudioValue(GeminiHarmBlockThreshold.class, "safetySettings[%d].threshold".formatted(index),
                                safetySettings.get(index).threshold())))
                .toList();
    }

    // langchain4j's enums are narrower than Google's, e.g. no OFF threshold, so a value Vertex AI takes can be refused.
    private static <E extends Enum<E>> E aiStudioValue(Class<E> type, String key, String value) {
        return Optional.ofNullable(EnumUtils.getEnum(type, value))
                .orElseThrow(() -> new BadRequestException(
                        "Gemini setting value in custom_parameters can't be sent to Google AI Studio, key '%s', value '%s'"
                                .formatted(key, value)));
    }
}
