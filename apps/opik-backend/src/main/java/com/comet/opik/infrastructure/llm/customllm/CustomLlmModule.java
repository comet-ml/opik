package com.comet.opik.infrastructure.llm.customllm;

import com.comet.opik.domain.llm.LlmProviderFactory;
import com.comet.opik.infrastructure.LlmProviderClientConfig;
import com.comet.opik.infrastructure.http.OneShotRequestBodies;
import com.comet.opik.infrastructure.llm.LlmModelRegistryService;
import com.comet.opik.infrastructure.llm.LlmServiceProvider;
import com.comet.opik.infrastructure.llm.antropic.AnthropicClientGenerator;
import com.comet.opik.infrastructure.net.DestinationGuard;
import com.comet.opik.infrastructure.net.DestinationGuardDns;
import com.google.common.util.concurrent.ThreadFactoryBuilder;
import com.google.inject.AbstractModule;
import com.google.inject.Provides;
import com.google.inject.Singleton;
import jakarta.inject.Named;
import lombok.NonNull;
import okhttp3.Dispatcher;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import ru.vyarus.dropwizard.guice.module.yaml.bind.Config;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

public class CustomLlmModule extends AbstractModule {

    @Provides
    @Singleton
    public ProviderBaseUrlGuard providerBaseUrlGuard(
            @NonNull @Config("llmProviderClient") LlmProviderClientConfig config) {
        return ProviderBaseUrlGuard.builder()
                .mode(config.getDestinationGuard())
                .scheme(config.getDestinationScheme())
                .allowedCidrs(config.getDestinationGuardAllowedCidrs())
                .build();
    }

    /**
     * Shared by every langchain4j model, each connection going only to addresses the destination guard approves.
     * HTTP/1.1 only, as vLLM and other FastAPI servers speak only that.
     */
    @Provides
    @Singleton
    @Named("llmHttpClient")
    public OkHttpClient llmHttpClient(@NonNull @Config("llmProviderClient") LlmProviderClientConfig config,
            @NonNull ProviderBaseUrlGuard providerBaseUrlGuard) {
        return llmHttpClient(config, providerBaseUrlGuard.destinationGuard());
    }

    /** As {@link #llmHttpClient(LlmProviderClientConfig, ProviderBaseUrlGuard)}, resolving through {@code guard}. */
    static OkHttpClient llmHttpClient(@NonNull LlmProviderClientConfig config, @NonNull DestinationGuard guard) {
        return newLlmHttpClient(config, DestinationGuardDns.clientBuilder(guard).protocols(List.of(Protocol.HTTP_1_1)));
    }

    /** The HTTP client builder every langchain4j model is given, over the shared client. */
    @Provides
    @Singleton
    public LlmHttpClientBuilders llmHttpClientBuilders(
            @NonNull @Config("llmProviderClient") LlmProviderClientConfig config,
            @NonNull @Named("llmHttpClient") OkHttpClient client) {
        return new LlmHttpClientBuilders(client,
                Math.toIntExact(config.getProviderErrorBodyMaxSize().toBytes()),
                Duration.ofMillis(config.getStreamReadTimeout().toMilliseconds()));
    }

    @Provides
    @Singleton
    @Named("customLlmGenerator")
    public CustomLlmClientGenerator clientGenerator(
            @NonNull @Config("llmProviderClient") LlmProviderClientConfig config,
            @NonNull ProviderBaseUrlGuard providerBaseUrlGuard,
            @NonNull AuthTokenProvider authTokenProvider,
            @NonNull LlmHttpClientBuilders httpClientBuilders) {
        return new CustomLlmClientGenerator(config, providerBaseUrlGuard, authTokenProvider, httpClientBuilders);
    }

    /**
     * The rest keeps what the JDK client did: no redirects, no request sent twice, which could repeat a model call, and
     * daemon threads. Unlike it, a host's next address is tried when connecting to one fails, see
     * {@link OneShotRequestBodies}. Each model's client derives from this one, so all of them share its connection
     * pool and dispatcher.
     *
     * <p>The dispatcher runs at most the configured number of asynchronous calls, overall and per host, and queues the
     * rest itself. It hands a call to the executor only while under that limit, and there are at least as many threads
     * as the limit, so a call never waits for a thread: the executor's queue only holds a call promoted by a thread
     * that is still finishing the previous one. The queue is unbounded so the executor never rejects a call, which
     * OkHttp would report as an interrupted call.
     */
    private static OkHttpClient newLlmHttpClient(LlmProviderClientConfig config, OkHttpClient.Builder builder) {
        var executor = new ThreadPoolExecutor(config.getHttpClientMaxThreads(), config.getHttpClientMaxThreads(),
                config.getHttpClientThreadKeepAlive().toMilliseconds(), TimeUnit.MILLISECONDS,
                new LinkedBlockingQueue<>(),
                new ThreadFactoryBuilder()
                        .setNameFormat("llm-http-%d")
                        .setDaemon(true)
                        .build());
        // threads are started as calls need them and end once idle, so an idle client holds none
        executor.allowCoreThreadTimeOut(true);
        var dispatcher = new Dispatcher(executor);
        dispatcher.setMaxRequests(config.getHttpClientMaxRequests());
        dispatcher.setMaxRequestsPerHost(config.getHttpClientMaxRequestsPerHost());
        return OneShotRequestBodies.failOverWithoutResending(builder)
                .followRedirects(false)
                .followSslRedirects(false)
                .dispatcher(dispatcher)
                .build();
    }

    @Provides
    @Singleton
    @Named("openAICompatible")
    public LlmServiceProvider llmServiceProvider(@NonNull LlmProviderFactory llmProviderFactory,
            @NonNull @Named("customLlmGenerator") CustomLlmClientGenerator clientGenerator,
            @NonNull AnthropicClientGenerator anthropicClientGenerator,
            @NonNull LlmModelRegistryService registryService) {
        return new OpenAICompatibleServiceProvider(clientGenerator, anthropicClientGenerator, registryService,
                llmProviderFactory);
    }
}
