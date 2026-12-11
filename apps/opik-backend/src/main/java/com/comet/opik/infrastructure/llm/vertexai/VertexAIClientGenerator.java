package com.comet.opik.infrastructure.llm.vertexai;

import com.comet.opik.api.LlmProvider;
import com.comet.opik.api.evaluators.LlmAsJudgeModelParameters;
import com.comet.opik.infrastructure.LlmProviderClientConfig;
import com.comet.opik.infrastructure.http.OneShotRequestBodies;
import com.comet.opik.infrastructure.llm.GeminiCustomParameters;
import com.comet.opik.infrastructure.llm.GeminiMaxOutputTokens;
import com.comet.opik.infrastructure.llm.GeminiThinkingParams;
import com.comet.opik.infrastructure.llm.LlmModelRegistryService;
import com.comet.opik.infrastructure.llm.LlmProviderClientApiConfig;
import com.comet.opik.infrastructure.llm.LlmProviderClientGenerator;
import com.comet.opik.infrastructure.llm.LlmProviderLangChainMapper;
import com.comet.opik.infrastructure.llm.RemoteMediaInliner;
import com.comet.opik.infrastructure.llm.SharedTokenCache;
import com.comet.opik.infrastructure.llm.VideoMimeTypeUtils;
import com.comet.opik.infrastructure.llm.customllm.ProviderRequestRefusedException;
import com.comet.opik.utils.JsonUtils;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.google.auth.oauth2.ServiceAccountCredentials;
import com.google.common.base.Preconditions;
import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import com.google.common.hash.Hashing;
import com.google.genai.Client;
import com.google.genai.types.ClientOptions;
import com.google.genai.types.HttpOptions;
import com.google.genai.types.HttpRetryOptions;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.google.genai.GoogleGenAiChatModel;
import dev.langchain4j.model.google.genai.GoogleGenAiStreamingChatModel;
import dev.langchain4j.model.openai.internal.chat.ChatCompletionRequest;
import jakarta.annotation.Nullable;
import lombok.NonNull;
import lombok.extern.slf4j.Slf4j;
import okhttp3.OkHttpClient;
import org.apache.commons.lang3.StringUtils;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

@Slf4j
public class VertexAIClientGenerator implements LlmProviderClientGenerator<ChatModel> {

    private static final Pattern LOCATION = Pattern.compile("[a-z0-9-]+");

    private final @NonNull LlmProviderClientConfig clientConfig;
    private final @NonNull LlmModelRegistryService registryService;
    private final @NonNull RemoteMediaInliner remoteMediaInliner;
    private final @NonNull VideoMimeTypeUtils videoMimeTypeUtils;

    /**
     * The connection pool and dispatcher every Vertex AI call runs on, set up as the SDK sets up its own client: no
     * connect, read or write timeout. A host's next address is tried when connecting to one fails, but OkHttp never
     * sends a request twice, see {@link OneShotRequestBodies}. Each call derives its own client from it, sharing both.
     */
    private final OkHttpClient baseHttpClient = OneShotRequestBodies
            .failOverWithoutResending(new OkHttpClient.Builder())
            .connectTimeout(Duration.ZERO)
            .readTimeout(Duration.ZERO)
            .writeTimeout(Duration.ZERO)
            .build();

    private static final String TOKEN_CACHE_KEY_FORMAT = "vertex_ai_token:%s";

    /**
     * Scoped credentials per service-account key, keyed by the SHA-256 of the scope and the key file. They hold the
     * OAuth token between refreshes, and refresh it through the token cache every pod shares. Two workspaces share an
     * entry only by holding the same private key, which is what the token stands for anyway.
     */
    private final Cache<String, SharedTokenServiceAccountCredentials> scopedCredentialsByKeyHash;
    private final SharedTokenCache tokenCache;

    public VertexAIClientGenerator(@NonNull LlmProviderClientConfig clientConfig,
            @NonNull LlmModelRegistryService registryService,
            @NonNull RemoteMediaInliner remoteMediaInliner,
            @NonNull VideoMimeTypeUtils videoMimeTypeUtils,
            @NonNull SharedTokenCache tokenCache) {
        this.clientConfig = clientConfig;
        this.registryService = registryService;
        this.remoteMediaInliner = remoteMediaInliner;
        this.videoMimeTypeUtils = videoMimeTypeUtils;
        this.tokenCache = tokenCache;
        this.scopedCredentialsByKeyHash = CacheBuilder.newBuilder()
                .expireAfterAccess(
                        clientConfig.getVertexAIClient().credentialsCacheExpireAfterAccess().toJavaDuration())
                .build();
    }

    List<ChatMessage> mapMessages(@NonNull ChatCompletionRequest request) {
        return LlmProviderLangChainMapper.INSTANCE.mapMessages(request, videoMimeTypeUtils);
    }

    VertexAiChatModel newVertexAIClient(LlmProviderClientApiConfig apiKey, ChatCompletionRequest request) {
        return newVertexAIClient(apiKey, request, null, true);
    }

    // maxRetries null keeps the model's own default; sdkRetries false makes the SDK try each call once.
    private VertexAiChatModel newVertexAIClient(LlmProviderClientApiConfig apiKey, ChatCompletionRequest request,
            @Nullable Integer maxRetries, boolean sdkRetries) {
        var mergeCustomParameters = GeminiCustomParameters.merger(request.customParameters());
        return buildPerCallModel(apiKey, request, sdkRetries, (client, calls, model) -> {
            var builder = GoogleGenAiChatModel.builder()
                    .client(client)
                    .modelName(model);
            Optional.ofNullable(maxRetries).ifPresent(builder::maxRetries);

            Optional.ofNullable(request.temperature()).ifPresent(builder::temperature);
            Optional.ofNullable(request.topP()).ifPresent(builder::topP);
            Optional.ofNullable(request.stop()).ifPresent(builder::stopSequences);
            Optional.ofNullable(request.presencePenalty()).ifPresent(builder::presencePenalty);
            Optional.ofNullable(request.frequencyPenalty()).ifPresent(builder::frequencyPenalty);
            GeminiMaxOutputTokens.firstPositive(request).ifPresent(builder::maxOutputTokens);
            Optional.ofNullable(request.seed()).ifPresent(builder::seed);
            builder.labels(labels());

            applyThinking(builder::thinkingLevel, builder::thinkingBudget, model, request.customParameters());
            mergeCustomParameters.ifPresent(builder::generateContentConfigCustomizer);

            return new VertexAiChatModel(builder.build(), client, remoteMediaInliner);
        });
    }

    VertexAiStreamingChatModel newVertexAIStreamingClient(@NonNull LlmProviderClientApiConfig apiKey,
            @NonNull ChatCompletionRequest request) {
        var mergeCustomParameters = GeminiCustomParameters.merger(request.customParameters());
        return buildPerCallModel(apiKey, request, true, (client, calls, model) -> {
            var builder = GoogleGenAiStreamingChatModel.builder()
                    .client(client)
                    .modelName(model);

            Optional.ofNullable(request.temperature()).ifPresent(builder::temperature);
            Optional.ofNullable(request.topP()).ifPresent(builder::topP);
            Optional.ofNullable(request.stop()).ifPresent(builder::stopSequences);
            Optional.ofNullable(request.presencePenalty()).ifPresent(builder::presencePenalty);
            Optional.ofNullable(request.frequencyPenalty()).ifPresent(builder::frequencyPenalty);
            GeminiMaxOutputTokens.firstPositive(request).ifPresent(builder::maxOutputTokens);
            Optional.ofNullable(request.seed()).ifPresent(builder::seed);
            builder.labels(labels());

            applyThinking(builder::thinkingLevel, builder::thinkingBudget, model, request.customParameters());
            mergeCustomParameters.ifPresent(builder::generateContentConfigCustomizer);

            return new VertexAiStreamingChatModel(builder.build(), client, calls, remoteMediaInliner);
        });
    }

    /**
     * The configured labels that carry a value, which Google Cloud shows next to the call's cost in the billing export.
     * Null when there are none, as the model builders take it: they send the field only when it is set.
     */
    private @Nullable Map<String, String> labels() {
        var labels = Optional.ofNullable(clientConfig.getVertexAIClient().labels()).orElse(Map.of())
                .entrySet().stream()
                .filter(label -> StringUtils.isNotBlank(label.getValue()))
                .collect(Collectors.toUnmodifiableMap(Map.Entry::getKey, Map.Entry::getValue));
        return labels.isEmpty() ? null : labels;
    }

    /**
     * Takes the setters rather than a builder because the chat and streaming builders share these methods but no
     * supertype. At most one of level and budget is ever present — the SDK throws if both are set.
     * <p>
     * {@code include_thoughts} is deliberately not forwarded: the module drops thought parts unless
     * {@code returnThinking} is set, so asking for them would bill thinking tokens and surface nothing.
     */
    private static void applyThinking(Consumer<String> level, Consumer<Integer> budget, String model,
            Map<String, Object> customParameters) {
        var params = GeminiThinkingParams.from(customParameters);

        params.wireLevelFor(model).ifPresent(level);
        params.wireBudgetFor(model).ifPresent(budget);
    }

    // A model on its own Client per call, on the shared transport, so that the call's own calls can be cancelled. The
    // Client is built here rather than by the model builder, which keeps its client private.
    private <T> T buildPerCallModel(LlmProviderClientApiConfig apiKey, ChatCompletionRequest request,
            boolean sdkRetries, PerCallModelFactory<T> factory) {
        // The enum fallback mirrors LlmProviderFactoryImpl's routing, so every model it sends here can be built here.
        var modelId = registryService.findModel(request.model())
                .filter(result -> result.provider() == LlmProvider.VERTEX_AI)
                .map(result -> result.model().id())
                .or(() -> VertexAIModelName.byQualifiedName(request.model()).map(VertexAIModelName::toString))
                .orElseThrow(() -> new IllegalArgumentException("Unsupported model: %s".formatted(request.model())));

        var calls = new CancellableCalls();
        return factory.create(buildClient(apiKey, newHttpClient(calls), sdkRetries), calls, modelId);
    }

    @FunctionalInterface
    private interface PerCallModelFactory<T> {
        T create(Client client, CancellableCalls calls, String model);
    }

    /**
     * The call's HTTP client, given to the SDK: on the shared pool and dispatcher, with the call timeout as the
     * whole-call bound, as the SDK sets it, and {@code calls} keeping this call's own calls only, so that they alone can
     * be cancelled.
     */
    private OkHttpClient newHttpClient(CancellableCalls calls) {
        var builder = baseHttpClient.newBuilder()
                .addInterceptor(calls);
        // The SDK takes milliseconds as an int, and the configuration is only bounded below, so it is clamped alike.
        Optional.ofNullable(clientConfig.getCallTimeout())
                .map(timeout -> Duration.ofMillis(Math.min(timeout.toMilliseconds(), Integer.MAX_VALUE)))
                .ifPresent(builder::callTimeout);
        return builder.build();
    }

    /**
     * The location is free-text in the configuration but reaches both the {@code locations/%s} resource path and the
     * endpoint lookup, both the configured overrides, keyed in this same lower-case form, and the SDK's own, which only
     * recognises the lower-case {@code eu} and {@code us} as multi-regions.
     */
    private static String canonicalLocation(String location) {
        var canonical = location.strip().toLowerCase(Locale.ROOT);
        // the SDK formats the location into the endpoint host, so anything else could send the request elsewhere
        if (!LOCATION.matcher(canonical).matches()) {
            throw new ProviderRequestRefusedException(ProviderRequestRefusedException.Reason.VERTEX_AI_LOCATION);
        }
        return canonical;
    }

    private Optional<String> apiEndpointFor(String canonicalLocation) {
        return Optional.ofNullable(clientConfig.getVertexAIClient().multiRegionApiEndpoints())
                .map(endpoints -> endpoints.get(canonicalLocation))
                .filter(StringUtils::isNotBlank)
                .map(VertexAIClientGenerator::withScheme);
    }

    /**
     * The SDK concatenates the endpoint into a URL and re-parses it, so a bare host would land in the path and
     * misroute the request silently. The configuration still accepts one, so default the scheme here instead.
     */
    private static String withScheme(String endpoint) {
        return endpoint.startsWith("http://") || endpoint.startsWith("https://") ? endpoint : "https://" + endpoint;
    }

    private Client buildClient(LlmProviderClientApiConfig config, OkHttpClient httpClient, boolean sdkRetries) {
        var location = Optional.ofNullable(config.configuration().get("location"))
                .filter(StringUtils::isNotBlank)
                .map(VertexAIClientGenerator::canonicalLocation);

        var credentials = credentialsFor(config.apiKey());
        var builder = Client.builder()
                .vertexAI(true)
                .project(credentials.projectId())
                .credentials(credentials);

        location.ifPresent(builder::location);

        // Only a location with a configured override is remapped; the rest keep the SDK-derived endpoint.
        // Must go through httpOptions: Client.Builder#baseUrl is ignored once project/location is set.
        var httpOptions = HttpOptions.builder();
        location.flatMap(this::apiEndpointFor).ifPresent(httpOptions::baseUrl);

        // The SDK disables its HTTP client's timeouts, so without this a request can hang indefinitely.
        // The SDK takes milliseconds as an int, and the configuration is only bounded below, so clamp rather
        // than let a value over ~24.8 days wrap into a negative timeout.
        Optional.ofNullable(clientConfig.getCallTimeout())
                .map(timeout -> (int) Math.min(timeout.toMilliseconds(), Integer.MAX_VALUE))
                .ifPresent(httpOptions::timeout);

        // The SDK retries on its own, even on a client of ours: by default up to 5 attempts on 408, 429 and 5xx.
        if (!sdkRetries) {
            httpOptions.retryOptions(HttpRetryOptions.builder().attempts(1).build());
        }

        return builder.httpOptions(httpOptions.build())
                .clientOptions(ClientOptions.builder().customHttpClient(httpClient).build())
                .build();
    }

    private SharedTokenServiceAccountCredentials credentialsFor(String apiKey) {
        var keyHash = Hashing.sha256()
                .hashString(clientConfig.getVertexAIClient().scope() + "\n" + apiKey, StandardCharsets.UTF_8)
                .toString();
        return scopedCredentialsByKeyHash.asMap().computeIfAbsent(keyHash, hash -> loadCredentials(apiKey, hash));
    }

    private SharedTokenServiceAccountCredentials loadCredentials(String apiKey, String keyHash) {
        ServiceAccountCredentials credentials;
        try {
            credentials = ServiceAccountCredentials.fromStream(
                    new ByteArrayInputStream(apiKey.getBytes(StandardCharsets.UTF_8)));
        } catch (IOException exception) {
            // No attempt can read it, and the parser can quote the key file back, so the refusal carries none of it
            throw new ProviderRequestRefusedException(ProviderRequestRefusedException.Reason.VERTEX_AI_KEY_UNREADABLE);
        }

        // the credentials refresh by posting to token_uri, which comes from the user-supplied key file
        if (!clientConfig.getVertexAIClient().tokenUris().contains(credentials.getTokenServerUri())) {
            throw new ProviderRequestRefusedException(ProviderRequestRefusedException.Reason.VERTEX_AI_TOKEN_URI);
        }

        // createScoped on service-account credentials returns service-account credentials
        var scoped = (ServiceAccountCredentials) credentials.createScoped(clientConfig.getVertexAIClient().scope());
        return new SharedTokenServiceAccountCredentials(scoped, tokenCache, TOKEN_CACHE_KEY_FORMAT.formatted(keyHash),
                clientConfig.getVertexAIClient());
    }

    @Override
    public ChatModel generate(@NonNull LlmProviderClientApiConfig config, Object... params) {
        Preconditions.checkArgument(params.length >= 1, "Expected at least 1 parameter, got %s", params.length);
        ChatCompletionRequest request = (ChatCompletionRequest) Objects.requireNonNull(params[0],
                "ChatCompletionRequest is required");

        return newVertexAIClient(config, request);
    }

    @Override
    public ChatModel generateChat(@NonNull LlmProviderClientApiConfig apiKey,
            @NonNull LlmAsJudgeModelParameters modelParameters) {
        var requestBuilder = ChatCompletionRequest.builder()
                .model(modelParameters.name());

        Optional.ofNullable(modelParameters.temperature()).ifPresent(requestBuilder::temperature);
        Optional.ofNullable(modelParameters.seed()).ifPresent(requestBuilder::seed);

        // Round-tripped through the request so the generation config is derived in one place for both paths.
        // Only an object converts to a Map: custom_parameters is unvalidated free-form JSON, and Jackson throws
        // IllegalArgumentException on an array or scalar, which would fail the whole run rather than be ignored.
        // A judge takes only the thinking level: a saved rule may hold keys Google doesn't take, and they would fail
        // every score.
        Optional.ofNullable(modelParameters.customParameters())
                .filter(JsonNode::isObject)
                .map(customParameters -> JsonUtils.getMapper()
                        .convertValue(customParameters, new TypeReference<Map<String, Object>>() {
                        }))
                .flatMap(GeminiCustomParameters::thinkingOnly)
                .ifPresent(requestBuilder::customParameters);

        // The SDK's retries sit under the model's, so they would multiply; the judge's retries are the model's alone.
        return newVertexAIClient(apiKey, requestBuilder.build(), clientConfig.getJudgeMaxRetries(), false);
    }
}
