package com.comet.opik.infrastructure.llm.gemini;

import com.comet.opik.infrastructure.llm.GeminiMaxOutputTokens;
import dev.langchain4j.http.client.HttpClientBuilder;
import dev.langchain4j.model.googleai.GoogleAiGeminiChatModel;
import dev.langchain4j.model.googleai.GoogleAiGeminiStreamingChatModel;
import dev.langchain4j.model.openai.internal.chat.ChatCompletionRequest;
import lombok.NonNull;
import org.mapstruct.AfterMapping;
import org.mapstruct.BeanMapping;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.MappingTarget;
import org.mapstruct.NullValuePropertyMappingStrategy;
import org.mapstruct.ReportingPolicy;
import org.mapstruct.factory.Mappers;

import java.time.Duration;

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
        applyCustomParameters(AiStudioCustomParameters.from(request.customParameters()), builder);
    }

    @AfterMapping
    default void applyCustomParameters(ChatCompletionRequest request,
            @MappingTarget GoogleAiGeminiStreamingChatModel.GoogleAiGeminiStreamingChatModelBuilder builder) {
        applyCustomParameters(AiStudioCustomParameters.from(request.customParameters()), builder);
    }

    // Generated rather than written out twice: the two builders share their setters through a parent langchain4j
    // keeps package-private, so no hand-written method can take both. A setting without a setter fails the build.
    @BeanMapping(nullValuePropertyMappingStrategy = NullValuePropertyMappingStrategy.IGNORE, unmappedTargetPolicy = ReportingPolicy.IGNORE, unmappedSourcePolicy = ReportingPolicy.ERROR)
    void applyCustomParameters(AiStudioCustomParameters customParameters,
            @MappingTarget GoogleAiGeminiChatModel.GoogleAiGeminiChatModelBuilder builder);

    @BeanMapping(nullValuePropertyMappingStrategy = NullValuePropertyMappingStrategy.IGNORE, unmappedTargetPolicy = ReportingPolicy.IGNORE, unmappedSourcePolicy = ReportingPolicy.ERROR)
    void applyCustomParameters(AiStudioCustomParameters customParameters,
            @MappingTarget GoogleAiGeminiStreamingChatModel.GoogleAiGeminiStreamingChatModelBuilder builder);
}
