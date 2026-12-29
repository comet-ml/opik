package com.comet.opik.infrastructure.llm;

import com.comet.opik.api.LlmProvider;
import com.comet.opik.api.ModelParams;
import com.comet.opik.api.ProviderApiKey;
import com.comet.opik.api.evaluators.LlmAsJudgeModelParameters;
import com.comet.opik.domain.LlmProviderApiKeyService;
import com.comet.opik.domain.llm.LlmProviderFactory;
import com.comet.opik.domain.llm.LlmProviderService;
import com.comet.opik.domain.llm.structuredoutput.InstructionStrategy;
import com.comet.opik.domain.llm.structuredoutput.StructuredOutputStrategy;
import com.comet.opik.domain.llm.structuredoutput.ToolCallingStrategy;
import com.comet.opik.infrastructure.OpikConfiguration;
import com.comet.opik.infrastructure.llm.antropic.AnthropicModelName;
import com.comet.opik.infrastructure.llm.customllm.CustomLlmModelNameChecker;
import com.comet.opik.infrastructure.llm.customllm.ProviderBaseUrlGuard;
import com.comet.opik.infrastructure.llm.gemini.GeminiModelName;
import com.comet.opik.infrastructure.llm.openai.OpenaiModelName;
import com.comet.opik.infrastructure.llm.openrouter.OpenRouterDecisionModel;
import com.comet.opik.infrastructure.llm.openrouter.OpenRouterModelName;
import com.comet.opik.infrastructure.llm.vertexai.VertexAIModelName;
import dev.langchain4j.model.chat.ChatModel;
import jakarta.inject.Inject;
import jakarta.ws.rs.BadRequestException;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.EnumUtils;
import org.apache.commons.lang3.ObjectUtils;
import org.apache.commons.lang3.StringUtils;

import java.util.Arrays;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.stream.Collectors;

import static com.comet.opik.infrastructure.EncryptionUtils.decrypt;
import static com.comet.opik.infrastructure.EncryptionUtils.encrypt;
import static com.comet.opik.infrastructure.FreeModelConfig.FREE_MODEL;
import static com.comet.opik.infrastructure.FreeModelConfig.FREE_MODEL_PROVIDER_ID;

@Slf4j
@RequiredArgsConstructor(onConstructor_ = @Inject)
class LlmProviderFactoryImpl implements LlmProviderFactory {

    private final @NonNull LlmProviderApiKeyService llmProviderApiKeyService;
    private final @NonNull OpikConfiguration configuration;
    private final @NonNull LlmModelRegistryService registryService;
    private final @NonNull ProviderBaseUrlGuard providerBaseUrlGuard;
    private final Map<LlmProvider, LlmServiceProvider> services = new EnumMap<>(LlmProvider.class);

    public void register(LlmProvider llmProvider, LlmServiceProvider service) {
        services.put(llmProvider, service);
    }

    public LlmProviderService getService(@NonNull String workspaceId, @NonNull String model) {
        var llmProvider = getLlmProvider(model);
        var providerConfig = getProviderApiKey(workspaceId, llmProvider, model);
        var config = buildConfig(providerConfig, workspaceId);

        return Optional.ofNullable(services.get(llmProvider))
                .map(provider -> provider.getService(config))
                .orElseThrow(() -> new LlmProviderUnsupportedException(
                        "LLM provider not supported: %s".formatted(llmProvider)));
    }

    public LlmProviderClientApiConfig getClientApiConfig(@NonNull String workspaceId, @NonNull String model) {
        var llmProvider = getLlmProvider(model);
        return buildConfig(getProviderApiKey(workspaceId, llmProvider, model), workspaceId);
    }

    private static final Set<LlmProvider> NAMED_PROVIDERS = Arrays.stream(LlmProvider.values())
            .filter(LlmProvider::supportsProviderName)
            .collect(Collectors.toUnmodifiableSet());

    // Not Anthropic: ModelCapabilities applies the Claude rules, which read a param the catalog leaves out as refused.
    private static final Set<LlmProvider> CATALOG_PARAMS_PROVIDERS = EnumSet.of(LlmProvider.OPEN_AI,
            LlmProvider.GEMINI, LlmProvider.VERTEX_AI);

    /**
     * OPIK_FREE's URL is operator-configured; the others always build their client through
     * CustomLlmClientGenerator, which checks every request URL itself.
     */
    private static final Set<LlmProvider> BASE_URL_GUARD_EXEMPT_PROVIDERS = Set.of(
            LlmProvider.OPIK_FREE, LlmProvider.CUSTOM_LLM, LlmProvider.BEDROCK, LlmProvider.OLLAMA);

    private LlmProviderClientApiConfig buildConfig(ProviderApiKey providerConfig, String workspaceId) {
        if (!BASE_URL_GUARD_EXEMPT_PROVIDERS.contains(providerConfig.provider())) {
            providerBaseUrlGuard.validate(providerConfig.baseUrl());
        }

        var configuration = Optional.ofNullable(providerConfig.configuration()).orElse(Map.of());

        // For providers that support naming, add provider_name to configuration if present
        if (providerConfig.provider().supportsProviderName()
                && StringUtils.isNotBlank(providerConfig.providerName())) {
            configuration = new HashMap<>(configuration);
            configuration.put("provider_name", providerConfig.providerName());
        }

        return LlmProviderClientApiConfig.builder()
                .apiKey(providerConfig.apiKey() != null ? decrypt(providerConfig.apiKey()) : null)
                .headers(Optional.ofNullable(providerConfig.headers()).orElse(Map.of()))
                .baseUrl(providerConfig.baseUrl())
                .configuration(configuration)
                .providerId(providerConfig.id())
                .workspaceId(workspaceId)
                .authConfig(providerConfig.authConfig())
                .provider(providerConfig.provider())
                .build();
    }

    public ChatModel getLanguageModel(@NonNull String workspaceId,
            @NonNull LlmAsJudgeModelParameters modelParameters) {
        return judgeModel(workspaceId, modelParameters,
                (provider, config) -> provider.getLanguageModel(config, modelParameters));
    }

    public ChatModel getToolCallingLanguageModel(@NonNull String workspaceId,
            @NonNull LlmAsJudgeModelParameters modelParameters) {
        return judgeModel(workspaceId, modelParameters,
                (provider, config) -> provider.getToolCallingLanguageModel(config, modelParameters,
                        toolsOf(modelParameters.name())));
    }

    private ChatModel judgeModel(String workspaceId, LlmAsJudgeModelParameters modelParameters,
            BiFunction<LlmServiceProvider, LlmProviderClientApiConfig, ChatModel> newModel) {
        var llmProvider = getLlmProvider(modelParameters.name());
        var providerConfig = getProviderApiKey(workspaceId, llmProvider, modelParameters.name());
        var config = buildConfig(providerConfig, workspaceId);

        return Optional.ofNullable(services.get(llmProvider))
                .map(provider -> newModel.apply(provider, config))
                .orElseThrow(() -> new BadRequestException(
                        String.format(ERROR_MODEL_NOT_SUPPORTED, modelParameters.name())));
    }

    private ModelParams.ToolsParam toolsOf(String model) {
        return registryService.findModel(model)
                .map(this::catalogParams)
                .map(ModelParams::tools)
                .orElse(null);
    }

    private ModelParams catalogParams(LlmModelRegistryService.ModelLookupResult result) {
        return ObjectUtils.getIfNull(result.model().params(),
                () -> registryService.paramsOf(result.provider().getValue(), result.model().id()));
    }

    /**
     * The agreed requirement is to resolve the LLM provider and its API key based on the model.
     */
    public LlmProvider getLlmProvider(@NonNull String model) {
        // Check YAML registry first — models added here are routable without enum changes
        var registryResult = registryService.findModel(model);
        if (registryResult.isPresent()) {
            return registryResult.get().provider();
        }

        return getLlmProviderFromEnums(model);
    }

    @Override
    public StructuredOutputStrategy getStructuredOutputStrategy(@NonNull String model) {
        var registryResult = registryService.findModel(model);
        if (registryResult.isPresent()) {
            return registryResult.get().model().structuredOutput()
                    ? new ToolCallingStrategy()
                    : InstructionStrategy.forProvider(registryResult.get().provider());
        }

        var provider = getLlmProviderFromEnums(model);
        return StructuredOutputStrategy.getStrategy(provider, model);
    }

    @Override
    public Optional<ModelParams> catalogParams(@NonNull String model) {
        if (isEnabledFreeModel(model)) {
            // Only OpenAI's rows describe the settings of OpenAI's API, which the free model's endpoint speaks.
            return registryService.findModel(configuration.getFreeModel().getActualModel())
                    .filter(result -> result.provider() == LlmProvider.OPEN_AI)
                    .map(this::catalogParams);
        }
        return registryService.findModel(model)
                .filter(result -> CATALOG_PARAMS_PROVIDERS.contains(result.provider()))
                .map(this::catalogParams);
    }

    private LlmProvider getLlmProviderFromEnums(@NonNull String model) {
        if (isEnabledFreeModel(model)) {
            return LlmProvider.OPIK_FREE;
        }

        if (isModelBelongToProvider(model, OpenaiModelName.class, OpenaiModelName::toString)) {
            return LlmProvider.OPEN_AI;
        }
        if (isModelBelongToProvider(model, AnthropicModelName.class, AnthropicModelName::toString)) {
            return LlmProvider.ANTHROPIC;
        }
        if (isModelBelongToProvider(model, GeminiModelName.class, GeminiModelName::toString)) {
            return LlmProvider.GEMINI;
        }
        if (model.startsWith("openrouter/")
                || isModelBelongToProvider(model, OpenRouterModelName.class, OpenRouterModelName::toString)
                || OpenRouterDecisionModel.isDecisionModel(model)) {
            return LlmProvider.OPEN_ROUTER;
        }

        if (isModelBelongToProvider(model, VertexAIModelName.class, VertexAIModelName::qualifiedName)) {
            return LlmProvider.VERTEX_AI;
        }

        if (CustomLlmModelNameChecker.isCustomLlmModel(model)) {
            return LlmProvider.CUSTOM_LLM;
        }

        throw new BadRequestException(ERROR_MODEL_NOT_SUPPORTED.formatted(model));
    }

    private boolean isEnabledFreeModel(String model) {
        return FREE_MODEL.equals(model) && configuration.getFreeModel().isEnabled();
    }

    /**
     * Finding API keys isn't paginated at the moment.
     * Even in the future, the number of supported LLM providers per workspace is going to be very low.
     *
     * For custom LLM providers, this method matches the model against configured models to find the correct provider.
     * This is necessary because model names can contain slashes (e.g., "mistralai/Mistral-7B-Instruct-v0.3"),
     * making it impossible to reliably extract the provider name from the model string alone.
     */
    private ProviderApiKey getProviderApiKey(String workspaceId, LlmProvider llmProvider, String model) {
        // Handle the free model provider - return virtual config
        if (llmProvider == LlmProvider.OPIK_FREE) {
            var freeModelConfig = configuration.getFreeModel();
            return ProviderApiKey.builder()
                    .id(FREE_MODEL_PROVIDER_ID)
                    .provider(LlmProvider.OPIK_FREE)
                    .apiKey(encrypt(freeModelConfig.getApiKey()))
                    .baseUrl(freeModelConfig.getBaseUrl())
                    .configuration(Map.of(
                            "models", freeModelConfig.getModel(),
                            "actual_model", freeModelConfig.getActualModel(),
                            "span_provider", freeModelConfig.getSpanProvider()))
                    .build();
        }

        // Provider-type filtering happens in SQL so this per-request read never loads — and the
        // row mapper never decrypts — the auth_config of providers that can't match. Named
        // providers share the "custom-llm/" model prefix, so they're fetched as one family and
        // matched by model in memory (the models list lives inside the configuration JSON).
        Set<LlmProvider> candidates = llmProvider.supportsProviderName()
                ? NAMED_PROVIDERS
                : Set.of(llmProvider);

        return llmProviderApiKeyService.findByProviders(workspaceId, candidates).stream()
                .filter(providerApiKey -> !llmProvider.supportsProviderName()
                        || isModelConfiguredForProvider(model, providerApiKey))
                .findFirst()
                .orElseThrow(() -> new LlmProviderKeyNotConfiguredException(
                        "API key not configured for LLM. provider='%s', model='%s'".formatted(
                                llmProvider.getValue(), model)));
    }

    /**
     * Checks if a model is configured for a specific custom LLM provider.
     * Uses direct string comparison between the requested model and configured models.
     *
     * The database stores models in the same format as they are requested:
     *   - Legacy format: "custom-llm/model-name" (e.g., "custom-llm/mistralai/Mistral-7B-Instruct-v0.3")
     *   - Named provider format: "custom-llm/provider-name/model-name" (e.g., "custom-llm/ollama/llama-3.2")
     *
     * @param model The full model identifier from the request
     * @param providerApiKey The provider configuration from the database
     * @return true if the model is in the provider's configured model list
     */
    private boolean isModelConfiguredForProvider(String model, ProviderApiKey providerApiKey) {
        var configuredModels = Optional.ofNullable(providerApiKey.configuration())
                .map(config -> config.get("models"))
                .map(Object::toString)
                .orElse("");

        if (configuredModels.isEmpty()) {
            return false;
        }

        if (!CustomLlmModelNameChecker.isCustomLlmModel(model)) {
            return false;
        }

        return Arrays.stream(configuredModels.split(","))
                .map(String::trim)
                .anyMatch(configuredModel -> model.equals(configuredModel));
    }

    private static <E extends Enum<E>> boolean isModelBelongToProvider(
            String model, Class<E> enumClass, Function<E, String> valueGetter) {
        return EnumUtils.getEnumList(enumClass).stream()
                .map(valueGetter)
                .anyMatch(model::equals);
    }

    @Override
    public ResolvedModelInfo getResolvedModelInfo(@NonNull String model) {
        var llmProvider = getLlmProvider(model);

        if (llmProvider == LlmProvider.OPIK_FREE) {
            var freeModelConfig = configuration.getFreeModel();
            return new ResolvedModelInfo(
                    freeModelConfig.getActualModel(),
                    freeModelConfig.getSpanProvider());
        }

        // For other providers, return the original model and provider type
        return new ResolvedModelInfo(model, llmProvider.getValue());
    }
}
