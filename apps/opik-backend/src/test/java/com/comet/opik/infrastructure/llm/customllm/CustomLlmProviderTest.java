package com.comet.opik.infrastructure.llm.customllm;

import com.comet.opik.api.EncryptedAuthConfig;
import com.comet.opik.api.LlmProvider;
import com.comet.opik.api.ProviderAuthConfig;
import com.comet.opik.api.evaluators.LlmAsJudgeModelParameters;
import com.comet.opik.api.resources.utils.LogCaptureUtils;
import com.comet.opik.infrastructure.LlmProviderClientConfig;
import com.comet.opik.infrastructure.llm.LlmProviderClientApiConfig;
import com.comet.opik.infrastructure.llm.LlmTestClients;
import com.comet.opik.infrastructure.llm.MediaContentUtils;
import com.comet.opik.infrastructure.net.AllowedCidrs;
import com.comet.opik.infrastructure.net.DestinationGuard;
import com.comet.opik.utils.JsonUtils;
import com.fasterxml.jackson.databind.JsonNode;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.TextContent;
import dev.langchain4j.exception.TimeoutException;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.openai.internal.chat.ChatCompletionRequest;
import dev.langchain4j.model.openai.internal.chat.UserMessage;
import io.dropwizard.util.Duration;
import jakarta.ws.rs.BadRequestException;
import org.apache.commons.lang3.RandomStringUtils;
import org.apache.commons.lang3.StringUtils;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.net.SocketTimeoutException;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.params.provider.Arguments.arguments;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class CustomLlmProviderTest {

    private static final String PROVIDER_NAME = "local";
    private static final String MODEL = "llama3.2";
    private static final String COMPLETIONS_PATH = "/v1/chat/completions";
    private static final String COMPLETION = """
            {"id": "chatcmpl-1", "object": "chat.completion", "created": 0, "model": "llama3.2",
             "choices": [{"index": 0, "message": {"role": "assistant", "content": "hi"}, "finish_reason": "stop"}],
             "usage": {"prompt_tokens": 1, "completion_tokens": 1, "total_tokens": 2}}
            """;
    private static final String COMPLETION_TEMPLATE = """
            {"id": "chatcmpl-1", "object": "chat.completion", "created": 0, "model": "llama3.2",
             "choices": [{"index": 0, "message": {"role": "assistant", "content": "%s"}, "finish_reason": "stop"}],
             "usage": {"prompt_tokens": 1, "completion_tokens": 1, "total_tokens": 2}}
            """;
    private static final ProviderBaseUrlGuard RELAXED_GUARD = ProviderBaseUrlGuard.builder()
            .mode(DestinationGuard.Mode.RELAXED)
            .scheme(DestinationGuard.Scheme.PLAINTEXT_OR_TLS)
            .allowedCidrs(AllowedCidrs.NONE)
            .build();
    private static final String COMPLETION_STREAM = """
            data: {"id": "chatcmpl-1", "object": "chat.completion.chunk", "created": 0, "model": "llama3.2", \
            "choices": [{"index": 0, "delta": {"role": "assistant", "content": "hi"}, "finish_reason": "stop"}]}

            data: [DONE]

            """;

    private WireMockServer wireMock;
    private final AuthTokenProvider authTokenProvider = mock(AuthTokenProvider.class);
    private CustomLlmClientGenerator clientGenerator;

    @BeforeAll
    void setUpAll() {
        wireMock = new WireMockServer(WireMockConfiguration.options().dynamicPort());
        wireMock.start();

        var clientConfig = new LlmProviderClientConfig();
        clientConfig.setJudgeMaxRetries(0);
        clientConfig.setLogRequests(false);
        clientConfig.setLogResponses(false);
        clientGenerator = new CustomLlmClientGenerator(clientConfig, RELAXED_GUARD, authTokenProvider,
                LlmTestClients.LLM_HTTP_CLIENT_BUILDERS);
    }

    @AfterAll
    void tearDownAll() {
        wireMock.stop();
    }

    @BeforeEach
    void setUp() {
        wireMock.resetAll();
        wireMock.stubFor(post(urlEqualTo(COMPLETIONS_PATH)).willReturn(okJson(COMPLETION)));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("tokenLimitCases")
    void generateSendsTheTokenLimitTheProviderReads(
            String name, LlmProvider provider, Integer maxCompletionTokens, Integer maxTokens,
            Integer expectedMaxTokens, Integer expectedMaxCompletionTokens) {
        newProvider(provider).generate(request(maxCompletionTokens, maxTokens), "workspace-id");

        assertTokenLimit(name, sentBody(), expectedMaxTokens, expectedMaxCompletionTokens);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("tokenLimitCases")
    void generateStreamSendsTheTokenLimitTheProviderReads(
            String name, LlmProvider provider, Integer maxCompletionTokens, Integer maxTokens,
            Integer expectedMaxTokens, Integer expectedMaxCompletionTokens) throws Exception {
        wireMock.stubFor(post(urlEqualTo(COMPLETIONS_PATH)).willReturn(aResponse()
                .withHeader("Content-Type", "text/event-stream")
                .withBody(COMPLETION_STREAM)));
        var done = new CompletableFuture<Void>();

        newProvider(provider).generateStream(request(maxCompletionTokens, maxTokens), "workspace-id",
                response -> {
                }, () -> done.complete(null), done::completeExceptionally);
        done.get(10, TimeUnit.SECONDS);

        assertTokenLimit(name, sentBody(), expectedMaxTokens, expectedMaxCompletionTokens);
    }

    @Test
    void generateKeepsTheRestOfTheRequestForOllama() {
        var request = ChatCompletionRequest.builder()
                .from(request(4000, null))
                .temperature(0.3)
                .topP(0.9)
                .seed(7)
                .customParameters(Map.of("keep_alive", "5m"))
                .build();

        newProvider(LlmProvider.OLLAMA).generate(request, "workspace-id");

        var body = sentBody();
        assertThat(body.get("model").asText()).isEqualTo(MODEL);
        assertThat(body.get("temperature").asDouble()).isEqualTo(0.3);
        assertThat(body.get("top_p").asDouble()).isEqualTo(0.9);
        assertThat(body.get("seed").asInt()).isEqualTo(7);
        assertThat(body.get("keep_alive").asText()).isEqualTo("5m");
        assertThat(body.get("max_tokens").asInt()).isEqualTo(4000);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("penaltyCases")
    void generateSendsOnlyThePenaltiesTheProviderNeeds(
            String name, LlmProvider provider, Double penalty, Double expectedPenalty) {
        newProvider(provider).generate(penaltyRequest(penalty), "workspace-id");

        assertPenalties(name, sentBody(), expectedPenalty);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("penaltyCases")
    void generateStreamSendsOnlyThePenaltiesTheProviderNeeds(
            String name, LlmProvider provider, Double penalty, Double expectedPenalty) throws Exception {
        wireMock.stubFor(post(urlEqualTo(COMPLETIONS_PATH)).willReturn(aResponse()
                .withHeader("Content-Type", "text/event-stream")
                .withBody(COMPLETION_STREAM)));
        var done = new CompletableFuture<Void>();

        newProvider(provider).generateStream(penaltyRequest(penalty), "workspace-id",
                response -> {
                }, () -> done.complete(null), done::completeExceptionally);
        done.get(10, TimeUnit.SECONDS);

        assertPenalties(name, sentBody(), expectedPenalty);
    }

    @ParameterizedTest
    @EnumSource(value = LlmProvider.class, names = {"CUSTOM_LLM", "OLLAMA", "BEDROCK"})
    void generateSendsAnExtraBodyKeyOnceWithTheExtraBodyValue(LlmProvider provider) {
        var request = ChatCompletionRequest.builder()
                .from(request(66, null))
                .temperature(0.25)
                .customParameters(Map.of("temperature", 0.95, "top_k", 7))
                .build();

        newProvider(provider).generate(request, "workspace-id");

        var rawBody = sentRawBody();
        var body = JsonUtils.getJsonNodeFromString(rawBody);
        assertThat(StringUtils.countMatches(rawBody, "\"temperature\"")).isEqualTo(1);
        assertThat(body.get("temperature").asDouble()).isEqualTo(0.95);
        assertThat(body.get("top_k").asInt()).isEqualTo(7);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("extraBodyTokenLimitCases")
    void generateSendsTheExtraBodyTokenLimitOnceUnderTheNameTheProviderReads(
            String name, LlmProvider provider, Map<String, Object> customParameters,
            Integer expectedMaxTokens, Integer expectedMaxCompletionTokens) {
        newProvider(provider).generate(extraBodyLimitRequest(customParameters), "workspace-id");

        assertExtraBodyTokenLimit(name, sentRawBody(), expectedMaxTokens, expectedMaxCompletionTokens);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("extraBodyTokenLimitCases")
    void generateStreamSendsTheExtraBodyTokenLimitOnceUnderTheNameTheProviderReads(
            String name, LlmProvider provider, Map<String, Object> customParameters,
            Integer expectedMaxTokens, Integer expectedMaxCompletionTokens) throws Exception {
        wireMock.stubFor(post(urlEqualTo(COMPLETIONS_PATH)).willReturn(aResponse()
                .withHeader("Content-Type", "text/event-stream")
                .withBody(COMPLETION_STREAM)));
        var done = new CompletableFuture<Void>();

        newProvider(provider).generateStream(extraBodyLimitRequest(customParameters), "workspace-id",
                response -> {
                }, () -> done.complete(null), done::completeExceptionally);
        done.get(10, TimeUnit.SECONDS);

        assertExtraBodyTokenLimit(name, sentRawBody(), expectedMaxTokens, expectedMaxCompletionTokens);
    }

    @Test
    void judgeSendsEachRepeatedExtraBodyKeyOnceWithTheExtraBodyValue() {
        var config = LlmProviderClientApiConfig.builder()
                .apiKey("test-key")
                .baseUrl(wireMock.baseUrl() + "/v1")
                .configuration(Map.of("provider_name", PROVIDER_NAME))
                .build();
        var parameters = LlmAsJudgeModelParameters.builder()
                .name("custom-llm/" + PROVIDER_NAME + "/" + MODEL)
                .temperature(0.25)
                .seed(7)
                .customParameters(JsonUtils.getJsonNodeFromString("""
                        {"temperature": 0.95, "seed": 42}
                        """))
                .build();

        clientGenerator.generateChat(config, parameters).chat("hello");

        var rawBody = sentRawBody();
        var body = JsonUtils.getJsonNodeFromString(rawBody);
        assertThat(StringUtils.countMatches(rawBody, "\"temperature\"")).isEqualTo(1);
        assertThat(body.get("temperature").asDouble()).isEqualTo(0.95);
        assertThat(StringUtils.countMatches(rawBody, "\"seed\"")).isEqualTo(1);
        assertThat(body.get("seed").asInt()).isEqualTo(42);
    }

    /** The judge builds its own client, so it must call the way the model's own client would. */
    @Test
    void judgeCallsWithTheKeyAndTheUserAgentOfTheModelsOwnClient() {
        var config = LlmProviderClientApiConfig.builder()
                .apiKey("test-key")
                .baseUrl(wireMock.baseUrl() + "/v1")
                .configuration(Map.of("provider_name", PROVIDER_NAME))
                .build();

        clientGenerator.generateChat(config,
                LlmAsJudgeModelParameters.builder().name("custom-llm/" + PROVIDER_NAME + "/" + MODEL).build())
                .chat("hello");

        var request = wireMock.findAll(postRequestedFor(urlEqualTo(COMPLETIONS_PATH))).getFirst();
        assertThat(request.getHeader("Authorization")).isEqualTo("Bearer test-key");
        assertThat(request.getHeader("User-Agent")).isEqualTo("langchain4j-openai");
    }

    @ParameterizedTest(name = "{0} rejects custom_parameters.{1}")
    @MethodSource("opikManagedKeyCases")
    void rejectsAnExtraBodyKeyOpikSetsFromTheRequestBeforeSending(LlmProvider provider, String key) {
        var request = ChatCompletionRequest.builder()
                .from(request(66, null))
                .customParameters(Map.of(key, "other"))
                .build();
        var customLlmProvider = newProvider(provider);

        assertThatThrownBy(() -> customLlmProvider.validateRequest(request))
                .isInstanceOf(BadRequestException.class)
                .hasMessage(opikManagedKeyMessage(key));
        assertThatThrownBy(() -> customLlmProvider.generate(request, "workspace-id"))
                .isInstanceOf(BadRequestException.class)
                .hasMessage(opikManagedKeyMessage(key));
        assertThatThrownBy(() -> customLlmProvider.generateStream(request, "workspace-id", response -> {
        }, () -> {
        }, error -> {
        }))
                .isInstanceOf(BadRequestException.class)
                .hasMessage(opikManagedKeyMessage(key));
        assertThat(wireMock.findAll(postRequestedFor(urlEqualTo(COMPLETIONS_PATH)))).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"model", "messages", "stream", "stream_options"})
    void judgeRejectsAnExtraBodyKeyOpikSetsFromTheRequestBeforeSending(String key) {
        var config = LlmProviderClientApiConfig.builder()
                .apiKey("test-key")
                .baseUrl(wireMock.baseUrl() + "/v1")
                .configuration(Map.of("provider_name", PROVIDER_NAME))
                .build();
        var parameters = LlmAsJudgeModelParameters.builder()
                .name("custom-llm/" + PROVIDER_NAME + "/" + MODEL)
                .customParameters(JsonUtils.getMapper().valueToTree(Map.of(key, "other")))
                .build();

        assertThatThrownBy(() -> clientGenerator.generateChat(config, parameters))
                .isInstanceOf(BadRequestException.class)
                .hasMessage(opikManagedKeyMessage(key));
        assertThat(wireMock.findAll(postRequestedFor(urlEqualTo(COMPLETIONS_PATH)))).isEmpty();
    }

    private static Stream<Arguments> opikManagedKeyCases() {
        return Stream.of(LlmProvider.CUSTOM_LLM, LlmProvider.OLLAMA, LlmProvider.BEDROCK)
                .flatMap(provider -> Stream.of("model", "messages", "stream", "stream_options")
                        .map(key -> arguments(provider, key)));
    }

    private static String opikManagedKeyMessage(String key) {
        return "custom_parameters.%s is set by Opik from the request and cannot be replaced".formatted(key);
    }

    private static Stream<Arguments> extraBodyTokenLimitCases() {
        return Stream.of(
                arguments("Ollama gets an extra body max_completion_tokens as max_tokens", LlmProvider.OLLAMA,
                        Map.of("max_completion_tokens", 12), 12, null),
                arguments("Ollama gets an extra body max_tokens as is", LlmProvider.OLLAMA,
                        Map.of("max_tokens", 12), 12, null),
                arguments("Ollama keeps the extra body max_tokens when both names are there", LlmProvider.OLLAMA,
                        Map.of("max_tokens", 12, "max_completion_tokens", 30), 12, null),
                arguments("Bedrock gets an extra body max_tokens as max_completion_tokens", LlmProvider.BEDROCK,
                        Map.of("max_tokens", 40), null, 40),
                arguments("Bedrock gets an extra body max_completion_tokens as is", LlmProvider.BEDROCK,
                        Map.of("max_completion_tokens", 40), null, 40),
                arguments("A custom provider gets an extra body max_tokens as typed", LlmProvider.CUSTOM_LLM,
                        Map.of("max_tokens", 12), 12, null),
                arguments("A custom provider gets an extra body max_completion_tokens as typed",
                        LlmProvider.CUSTOM_LLM, Map.of("max_completion_tokens", 12), null, 12));
    }

    private static Stream<Arguments> penaltyCases() {
        return Stream.of(
                arguments("Bedrock gets no penalty of 0", LlmProvider.BEDROCK, 0.0, null),
                arguments("Bedrock keeps a penalty the user set", LlmProvider.BEDROCK, 0.5, 0.5),
                arguments("Bedrock gets no penalty when none is set", LlmProvider.BEDROCK, null, null),
                arguments("Ollama keeps a penalty of 0", LlmProvider.OLLAMA, 0.0, 0.0),
                arguments("A custom provider keeps a penalty of 0", LlmProvider.CUSTOM_LLM, 0.0, 0.0));
    }

    private static Stream<Arguments> tokenLimitCases() {
        return Stream.of(
                arguments("Ollama gets the limit as max_tokens", LlmProvider.OLLAMA, 4000, null, 4000, null),
                arguments("Ollama keeps a max_tokens sent on its own", LlmProvider.OLLAMA, null, 300, 300, null),
                arguments("Ollama prefers max_completion_tokens when both are sent", LlmProvider.OLLAMA, 4000,
                        300, 4000, null),
                arguments("Ollama gets no limit for 0", LlmProvider.OLLAMA, 0, null, null, null),
                arguments("Ollama falls back to max_tokens when max_completion_tokens is 0", LlmProvider.OLLAMA,
                        0, 300, 300, null),
                arguments("Ollama gets no limit when none is set", LlmProvider.OLLAMA, null, null, null, null),
                arguments("Bedrock keeps max_completion_tokens", LlmProvider.BEDROCK, 4000, null, null, 4000),
                arguments("Bedrock gets a max_tokens sent on its own as max_completion_tokens", LlmProvider.BEDROCK,
                        null, 300, null, 300),
                arguments("Bedrock prefers max_completion_tokens when both are sent", LlmProvider.BEDROCK, 4000,
                        300, null, 4000),
                arguments("Bedrock gets no limit for 0", LlmProvider.BEDROCK, 0, null, null, null),
                arguments("Bedrock gets no limit for a max_tokens of 0", LlmProvider.BEDROCK, null, 0, null, null),
                arguments("Bedrock falls back to max_tokens when max_completion_tokens is 0", LlmProvider.BEDROCK,
                        0, 300, null, 300),
                arguments("Bedrock drops a max_tokens of 0 sent next to max_completion_tokens",
                        LlmProvider.BEDROCK, 4000, 0, null, 4000),
                arguments("Bedrock gets no limit when none is set", LlmProvider.BEDROCK, null, null, null, null),
                arguments("A custom provider keeps max_completion_tokens", LlmProvider.CUSTOM_LLM, 4000, null,
                        null, 4000),
                arguments("A custom provider keeps a 0 as sent", LlmProvider.CUSTOM_LLM, 0, null, null, 0),
                arguments("A custom provider keeps max_tokens as sent", LlmProvider.CUSTOM_LLM, null, 300, 300,
                        null),
                arguments("A provider of unknown type is left as sent", null, 4000, null, null, 4000));
    }

    @Test
    void judgeSendsBase64MediaAsTheDataUrisItWasGiven() {
        var base64Data = "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg==";
        var imageUri = "data:image/png;base64," + base64Data;
        var videoUri = "data:video/mp4;base64," + base64Data;
        var audioUri = "data:audio/wav;base64," + base64Data;
        var judge = clientGenerator.newCustomProviderChatLanguageModel(config(LlmProvider.CUSTOM_LLM),
                LlmAsJudgeModelParameters.builder().name("custom-llm/" + PROVIDER_NAME + "/" + MODEL).build());

        judge.chat(dev.langchain4j.data.message.UserMessage.from(
                TextContent.from("Describe these"),
                MediaContentUtils.toImageContent(imageUri),
                MediaContentUtils.toVideoContent(videoUri),
                MediaContentUtils.toAudioContent(audioUri)));

        var parts = sentBody().get("messages").get(0).get("content");
        assertThat(List.of(
                parts.get(1).get("image_url").get("url").asText(),
                parts.get(2).get("video_url").get("url").asText(),
                parts.get(3).get("audio_url").get("url").asText()))
                .containsExactly(imageUri, videoUri, audioUri);
    }

    @Test
    void tokenAuthSendsOnlyTheFetchedTokenWithoutDroppingAHeader() {
        // a token-auth provider stores a blank static key
        var config = config(LlmProvider.CUSTOM_LLM).toBuilder()
                .apiKey("")
                .workspaceId("workspace-id")
                .providerId(UUID.randomUUID())
                .authConfig(EncryptedAuthConfig.of(ProviderAuthConfig.builder()
                        .tokenUrl("https://auth.example.com/token")
                        .credentials(List.of(ProviderAuthConfig.Credential.builder()
                                .key("password").value("secret").secret(true).build()))
                        .build()))
                .build();
        when(authTokenProvider.bearer(any(), any(), any())).thenReturn("fetched-token");
        var judge = clientGenerator.newCustomProviderChatLanguageModel(config,
                LlmAsJudgeModelParameters.builder().name("custom-llm/" + PROVIDER_NAME + "/" + MODEL).build());

        var events = LogCaptureUtils.logEventsOf(() -> {
            new CustomLlmProvider(clientGenerator.newCustomLlmClient(config), config.configuration(),
                    LlmProvider.CUSTOM_LLM).generate(request(null, null), "workspace-id");
            judge.chat(dev.langchain4j.data.message.UserMessage.from("hello"));
        });

        assertThat(wireMock.findAll(postRequestedFor(urlEqualTo(COMPLETIONS_PATH))))
                .extracting(sent -> sent.getHeaders().getHeader("Authorization").values())
                .containsExactly(List.of("Bearer fetched-token"), List.of("Bearer fetched-token"));
        assertThat(events).noneMatch(event -> event.contains("Dropping pre-configured"));
    }

    @Test
    void judgeUsesReadTimeoutInsteadOfConnectTimeout() {
        var expectedContent = "answer-%s".formatted(RandomStringUtils.secure().nextAlphanumeric(32));
        var prompt = "prompt-%s".formatted(RandomStringUtils.secure().nextAlphanumeric(32));
        stubDelayedCompletion(expectedContent, 400);

        var model = buildJudgeModel(Duration.milliseconds(150), Duration.seconds(3));
        var expectedMessage = AiMessage.from(expectedContent);

        var actualResponse = model.chat(
                ChatRequest.builder().messages(dev.langchain4j.data.message.UserMessage.from(prompt)).build());

        assertThat(actualResponse.aiMessage()).isEqualTo(expectedMessage);
    }

    @Test
    void judgeEnforcesReadTimeout() {
        var content = "answer-%s".formatted(RandomStringUtils.secure().nextAlphanumeric(32));
        var prompt = "prompt-%s".formatted(RandomStringUtils.secure().nextAlphanumeric(32));
        stubDelayedCompletion(content, 400);

        var model = buildJudgeModel(Duration.seconds(3), Duration.milliseconds(150));

        assertThatThrownBy(() -> model.chat(
                ChatRequest.builder().messages(dev.langchain4j.data.message.UserMessage.from(prompt)).build()))
                .isExactlyInstanceOf(TimeoutException.class)
                .hasCauseInstanceOf(SocketTimeoutException.class)
                .hasMessageContaining("timeout");
    }

    private ChatModel buildJudgeModel(Duration connectTimeout, Duration readTimeout) {
        var clientConfig = LlmProviderClientConfig.builder()
                .judgeMaxRetries(0)
                .connectTimeout(connectTimeout)
                .readTimeout(readTimeout)
                .build();

        var generator = new CustomLlmClientGenerator(clientConfig, RELAXED_GUARD,
                mock(AuthTokenProvider.class), LlmTestClients.LLM_HTTP_CLIENT_BUILDERS);
        var config = LlmProviderClientApiConfig.builder()
                .apiKey("key-%s".formatted(RandomStringUtils.secure().nextAlphanumeric(32)))
                .baseUrl(wireMock.baseUrl() + "/v1")
                .build();
        var parameters = LlmAsJudgeModelParameters.builder()
                .name("custom-llm/model-%s".formatted(RandomStringUtils.secure().nextAlphanumeric(32)))
                .build();

        return generator.generateChat(config, parameters);
    }

    private void stubDelayedCompletion(String content, int delayMs) {
        wireMock.stubFor(post(urlEqualTo(COMPLETIONS_PATH))
                .willReturn(aResponse()
                        .withStatus(200)
                        .withHeader("Content-Type", "application/json")
                        .withFixedDelay(delayMs)
                        .withBody(COMPLETION_TEMPLATE.formatted(content))));
    }

    private CustomLlmProvider newProvider(LlmProvider provider) {
        var config = config(provider);
        return new CustomLlmProvider(clientGenerator.newCustomLlmClient(config), config.configuration(), provider);
    }

    private LlmProviderClientApiConfig config(LlmProvider provider) {
        return LlmProviderClientApiConfig.builder()
                .apiKey("test-key")
                .baseUrl(wireMock.baseUrl() + "/v1")
                .configuration(Map.of("provider_name", PROVIDER_NAME))
                .provider(provider)
                .build();
    }

    private ChatCompletionRequest request(Integer maxCompletionTokens, Integer maxTokens) {
        return ChatCompletionRequest.builder()
                .model("custom-llm/" + PROVIDER_NAME + "/" + MODEL)
                .messages(List.of(UserMessage.builder().content("hello").build()))
                .maxCompletionTokens(maxCompletionTokens)
                .maxTokens(maxTokens)
                .build();
    }

    private ChatCompletionRequest extraBodyLimitRequest(Map<String, Object> customParameters) {
        return ChatCompletionRequest.builder()
                .from(request(66, null))
                .customParameters(customParameters)
                .build();
    }

    private ChatCompletionRequest penaltyRequest(Double penalty) {
        return ChatCompletionRequest.builder()
                .from(request(4000, null))
                .frequencyPenalty(penalty)
                .presencePenalty(penalty)
                .build();
    }

    private JsonNode sentBody() {
        return JsonUtils.getJsonNodeFromString(sentRawBody());
    }

    private String sentRawBody() {
        var requests = wireMock.findAll(postRequestedFor(urlEqualTo(COMPLETIONS_PATH)));
        assertThat(requests).hasSize(1);
        return requests.getFirst().getBodyAsString();
    }

    private void assertPenalties(String name, JsonNode body, Double expectedPenalty) {
        assertThat(body.has("frequency_penalty") ? body.get("frequency_penalty").asDouble() : null)
                .as("[%s] frequency_penalty", name)
                .isEqualTo(expectedPenalty);
        assertThat(body.has("presence_penalty") ? body.get("presence_penalty").asDouble() : null)
                .as("[%s] presence_penalty", name)
                .isEqualTo(expectedPenalty);
    }

    private void assertExtraBodyTokenLimit(
            String name, String rawBody, Integer expectedMaxTokens, Integer expectedMaxCompletionTokens) {
        assertThat(StringUtils.countMatches(rawBody, "\"max_tokens\""))
                .as("[%s] max_tokens keys", name)
                .isEqualTo(expectedMaxTokens == null ? 0 : 1);
        assertThat(StringUtils.countMatches(rawBody, "\"max_completion_tokens\""))
                .as("[%s] max_completion_tokens keys", name)
                .isEqualTo(expectedMaxCompletionTokens == null ? 0 : 1);
        assertTokenLimit(name, JsonUtils.getJsonNodeFromString(rawBody), expectedMaxTokens,
                expectedMaxCompletionTokens);
    }

    private void assertTokenLimit(
            String name, JsonNode body, Integer expectedMaxTokens, Integer expectedMaxCompletionTokens) {
        assertThat(body.has("max_tokens") ? body.get("max_tokens").asInt() : null)
                .as("[%s] max_tokens", name)
                .isEqualTo(expectedMaxTokens);
        assertThat(body.has("max_completion_tokens") ? body.get("max_completion_tokens").asInt() : null)
                .as("[%s] max_completion_tokens", name)
                .isEqualTo(expectedMaxCompletionTokens);
    }
}
