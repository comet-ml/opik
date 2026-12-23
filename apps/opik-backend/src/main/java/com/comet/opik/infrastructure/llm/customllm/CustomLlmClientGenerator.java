package com.comet.opik.infrastructure.llm.customllm;

import com.comet.opik.api.evaluators.LlmAsJudgeModelParameters;
import com.comet.opik.domain.llm.langchain4j.OpikOpenAiChatModel;
import com.comet.opik.infrastructure.LlmProviderClientConfig;
import com.comet.opik.infrastructure.llm.LlmProviderClientApiConfig;
import com.comet.opik.infrastructure.llm.LlmProviderClientGenerator;
import com.comet.opik.infrastructure.llm.ProviderHeadersHttpClient;
import dev.langchain4j.http.client.HttpClient;
import dev.langchain4j.http.client.HttpClientBuilder;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.openai.internal.OpenAiClient;
import io.dropwizard.util.Duration;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;

import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;

import static dev.langchain4j.model.openai.internal.OpenAiUtils.DEFAULT_USER_AGENT;

@RequiredArgsConstructor
@Slf4j
public class CustomLlmClientGenerator implements LlmProviderClientGenerator<OpenAiClient> {

    private final @NonNull LlmProviderClientConfig llmProviderClientConfig;
    private final @NonNull ProviderBaseUrlGuard providerBaseUrlGuard;
    private final @NonNull AuthTokenProvider authTokenProvider;
    private final @NonNull LlmHttpClientBuilders httpClientBuilders;

    public OpenAiClient newCustomLlmClient(@NonNull LlmProviderClientApiConfig config) {
        var baseUrl = Optional.ofNullable(config.baseUrl())
                .filter(StringUtils::isNotBlank)
                .orElseThrow(() -> new IllegalArgumentException(
                        "custom provider client not configured properly, missing url"));

        var openAiClientBuilder = OpenAiClient.builder()
                .baseUrl(baseUrl)
                .httpClientBuilder(newHttpClientBuilder(config))
                .logRequests(llmProviderClientConfig.getLogRequests())
                .logResponses(llmProviderClientConfig.getLogResponses());

        Optional.ofNullable(llmProviderClientConfig.getConnectTimeout())
                .ifPresent(connectTimeout -> openAiClientBuilder.connectTimeout(connectTimeout.toJavaDuration()));
        Optional.ofNullable(llmProviderClientConfig.getReadTimeout())
                .ifPresent(readTimeout -> openAiClientBuilder.readTimeout(readTimeout.toJavaDuration()));

        return openAiClientBuilder
                .apiKey(clientApiKey(config))
                .build();
    }

    public ChatModel newCustomProviderChatLanguageModel(
            @NonNull LlmProviderClientApiConfig config, @NonNull LlmAsJudgeModelParameters modelParameters) {
        var baseUrl = Optional.ofNullable(config.baseUrl())
                .filter(StringUtils::isNotBlank)
                .orElseThrow(() -> new IllegalArgumentException(
                        "custom provider client not configured properly, missing url"));

        // Extract provider_name from configuration (null for legacy providers)
        String providerName = Optional.ofNullable(config.configuration())
                .map(configuration -> configuration.get("provider_name"))
                .orElse(null);

        // Extract the actual model name using the provider name
        String actualModelName = CustomLlmModelNameChecker.extractModelName(modelParameters.name(), providerName);

        log.debug("Cleaned model name from '{}' to '{}' (providerName='{}') for ChatModel",
                modelParameters.name(), actualModelName, providerName);

        var maxRetries = llmProviderClientConfig.getJudgeMaxRetries();
        var connectTimeout = Optional.ofNullable(llmProviderClientConfig.getConnectTimeout())
                .map(Duration::toJavaDuration);
        var readTimeout = Optional.ofNullable(llmProviderClientConfig.getReadTimeout())
                .map(Duration::toJavaDuration);
        var builder = OpikOpenAiChatModel.builder()
                .baseUrl(baseUrl)
                .maxRetries(maxRetries)
                .httpClientBuilder(newHttpClientBuilder(config))
                .modelName(actualModelName)
                .apiKey(clientApiKey(config))
                .logRequests(llmProviderClientConfig.getLogRequests())
                .logResponses(llmProviderClientConfig.getLogResponses());

        // Applies only to the parent's own client, as both its connect and read timeout; doChat calls the client below.
        readTimeout.ifPresent(builder::timeout);

        // The parent builds its own client from the builder above but keeps it private, so the judge's client is built
        // here with the configured connect/read timeouts and the parent's user agent.
        var clientBuilder = OpenAiClient.builder()
                .baseUrl(baseUrl)
                .httpClientBuilder(newHttpClientBuilder(config))
                .apiKey(clientApiKey(config))
                .logRequests(llmProviderClientConfig.getLogRequests())
                .logResponses(llmProviderClientConfig.getLogResponses())
                .userAgent(DEFAULT_USER_AGENT);
        connectTimeout.ifPresent(clientBuilder::connectTimeout);
        readTimeout.ifPresent(clientBuilder::readTimeout);

        Optional.ofNullable(modelParameters.temperature()).ifPresent(builder::temperature);
        Optional.ofNullable(modelParameters.seed()).ifPresent(builder::seed);

        // Pass custom parameters directly to constructor since builder inheritance
        // doesn't allow us to chain our custom methods cleanly
        return new OpikOpenAiChatModel(builder, modelParameters.customParameters(), clientBuilder.build(),
                maxRetries);
    }

    /**
     * The key the OpenAI client sends as {@code Authorization: Bearer <key>} whenever it isn't null. A token-auth
     * provider stores a blank one, and InterceptingHttpClient supplies the fetched token instead, so the client gets
     * none rather than sending an empty bearer that would then have to be dropped.
     */
    private static String clientApiKey(LlmProviderClientApiConfig config) {
        return config.authConfig() != null ? null : config.apiKey();
    }

    HttpClient newHttpClient(@NonNull LlmProviderClientApiConfig config) {
        var builder = newHttpClientBuilder(config);
        Optional.ofNullable(llmProviderClientConfig.getConnectTimeout())
                .ifPresent(connectTimeout -> builder.connectTimeout(connectTimeout.toJavaDuration()));
        Optional.ofNullable(llmProviderClientConfig.getReadTimeout())
                .ifPresent(readTimeout -> builder.readTimeout(readTimeout.toJavaDuration()));
        return builder.build();
    }

    @Override
    public OpenAiClient generate(@NonNull LlmProviderClientApiConfig config, Object... params) {
        return newCustomLlmClient(config);
    }

    @Override
    public ChatModel generateChat(@NonNull LlmProviderClientApiConfig config,
            @NonNull LlmAsJudgeModelParameters modelParameters) {
        return newCustomProviderChatLanguageModel(config, modelParameters);
    }

    /**
     * Builds the HTTP client builder passed to LangChain4j: the shared HTTP/1.1 client, which checks each address
     * connected to, behind a check of the final request URL. Only the {@link InterceptingHttpClientBuilder} wrapper is
     * conditional, applied when the provider needs request mutation (its configuration keys, a {@code {model}}
     * placeholder or token auth).
     */
    HttpClientBuilder newHttpClientBuilder(LlmProviderClientApiConfig config) {
        // innermost, so it sees the URL after InterceptingHttpClient's mutations
        var guardedBuilder = new DestinationGuardHttpClientBuilder(httpClientBuilders.builder(), providerBaseUrlGuard);

        // outermost, so the provider's headers are on the request before InterceptingHttpClient's mutations
        if (!requiresInterceptingBuilder(config)) {
            return ProviderHeadersHttpClient.builder(guardedBuilder, config.headers());
        }
        return ProviderHeadersHttpClient.builder(new InterceptingHttpClientBuilder(guardedBuilder,
                config.configuration(), config.apiKey(), bearerSupplier(config), tokenInvalidator(config)),
                config.headers());
    }

    /**
     * Per-request bearer source for token-auth providers. The supplier form matters: clients are
     * rebuilt per call but requests are what carry auth, so the interceptor asks the shared cache
     * on every request and refresh/rotation need no client rebuild.
     */
    private Supplier<String> bearerSupplier(LlmProviderClientApiConfig config) {
        if (config.authConfig() == null) {
            return null;
        }
        return () -> authTokenProvider.bearer(config.workspaceId(), config.providerId(), config.authConfig());
    }

    private Runnable tokenInvalidator(LlmProviderClientApiConfig config) {
        if (config.authConfig() == null) {
            return null;
        }
        return () -> authTokenProvider.invalidateAfterGatewayRejection(config.workspaceId(), config.providerId(),
                config.authConfig());
    }

    /**
     * True when the request needs mutation by {@link InterceptingHttpClient}:
     * the provider either declares one of the OPIK-4551 configuration keys or
     * uses a {@code {model}} placeholder in its base URL.
     */
    private static boolean requiresInterceptingBuilder(LlmProviderClientApiConfig config) {
        Map<String, String> configuration = config.configuration();
        boolean hasNewConfigKeys = configuration != null
                && (StringUtils.isNotBlank(configuration.get(InterceptingHttpClient.URL_QUERY_PARAMS_CONFIG_KEY))
                        || StringUtils.isNotBlank(configuration.get(InterceptingHttpClient.AUTH_HEADER_NAME_CONFIG_KEY))
                        || Boolean.TRUE.toString().equalsIgnoreCase(
                                StringUtils.trimToNull(
                                        configuration.get(InterceptingHttpClient.SUPPRESS_DEFAULT_AUTH_CONFIG_KEY))));
        boolean hasModelPlaceholder = config.baseUrl() != null
                && config.baseUrl().contains(InterceptingHttpClient.MODEL_PLACEHOLDER);
        return hasNewConfigKeys || hasModelPlaceholder || config.authConfig() != null;
    }
}
