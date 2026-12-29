package com.comet.opik.infrastructure.llm;

import com.comet.opik.TestConfigUtils;
import com.comet.opik.api.evaluators.LlmAsJudgeModelParameters;
import com.comet.opik.domain.LlmProviderApiKeyService;
import com.comet.opik.domain.llm.ChatCompletionService;
import com.comet.opik.domain.llm.ParamResolver;
import com.comet.opik.domain.llm.ProviderErrorMessageValidator;
import com.comet.opik.infrastructure.EncryptionUtils;
import com.comet.opik.infrastructure.FreeModelConfig;
import com.comet.opik.infrastructure.OpikConfiguration;
import com.comet.opik.infrastructure.llm.customllm.CustomLlmModule;
import com.comet.opik.infrastructure.llm.freemodel.FreeModelLimiter;
import com.comet.opik.infrastructure.llm.freemodel.FreeModelServiceProvider;
import com.comet.opik.infrastructure.llm.openai.OpenAIClientGenerator;
import com.comet.opik.utils.JsonUtils;
import com.fasterxml.jackson.databind.JsonNode;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.openai.internal.chat.ChatCompletionRequest;
import jakarta.ws.rs.client.Client;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** The settings the free model's requests carry to the provider, per actual model, with the shipped model catalog. */
class FreeModelRequestSettingsTest {

    private static final String COMPLETIONS_PATH = "/chat/completions";
    private static final String COMPLETION = """
            {"id": "chatcmpl-1", "object": "chat.completion", "created": 0, "model": "gpt",
             "choices": [{"index": 0, "message": {"role": "assistant", "content": "{}"}, "finish_reason": "stop"}],
             "usage": {"prompt_tokens": 1, "completion_tokens": 1, "total_tokens": 2}}
            """;
    private static final List<String> SETTINGS = List.of("reasoning_effort", "temperature", "top_p",
            "frequency_penalty", "presence_penalty");
    private static final String WORKSPACE_ID = "workspace-id";
    private static final String UNLISTED_MODEL = "model-the-catalog-does-not-list";
    // Its catalog row lists levels and refuses the sampling settings, but for Gemini's own API.
    private static final String GEMINI_MODEL = "gemini-3.1-flash-lite";
    private static final Map<String, Object> UNCHANGED_CHAT_SETTINGS = Map.of("reasoning_effort", "minimal",
            "temperature", 0.0, "top_p", 0.9, "frequency_penalty", 0.5, "presence_penalty", 0.4);

    private WireMockServer wireMock;

    @BeforeEach
    void setUp() {
        wireMock = new WireMockServer(WireMockConfiguration.options().dynamicPort());
        wireMock.start();
        wireMock.stubFor(post(urlEqualTo(COMPLETIONS_PATH)).willReturn(okJson(COMPLETION)));
    }

    @AfterEach
    void tearDown() {
        wireMock.stop();
    }

    private static Stream<Arguments> reasoningModels() {
        return Stream.of(
                arguments("gpt-6-luna", Map.of("reasoning_effort", "none")),
                arguments("gpt-6.1-sol", Map.of("reasoning_effort", "low")),
                arguments("gpt-5-nano", Map.of("reasoning_effort", "minimal")));
    }

    static Stream<Arguments> judgeSendsTheSettingsItsModelTakes() {
        return Stream.concat(reasoningModels(), Stream.of(
                arguments(GEMINI_MODEL, Map.of("temperature", 0.0)),
                arguments("gpt-4o-mini", Map.of("temperature", 0.0)),
                arguments(UNLISTED_MODEL, Map.of("temperature", 0.0))));
    }

    @ParameterizedTest(name = "{0} -> {1}")
    @MethodSource
    void judgeSendsTheSettingsItsModelTakes(String actualModel, Map<String, Object> expectedSettings) {
        var modelParameters = LlmAsJudgeModelParameters.builder()
                .name(FreeModelConfig.FREE_MODEL)
                .temperature(0.0)
                .build();

        chatCompletionService(actualModel).scoreTrace(
                ChatRequest.builder().messages(UserMessage.from("Score the answer")).build(), modelParameters,
                WORKSPACE_ID);

        assertSent(actualModel, expectedSettings);
    }

    static Stream<Arguments> chatSendsTheSettingsItsModelTakes() {
        return Stream.concat(reasoningModels(), Stream.of(
                arguments(GEMINI_MODEL, UNCHANGED_CHAT_SETTINGS),
                arguments(UNLISTED_MODEL, UNCHANGED_CHAT_SETTINGS)));
    }

    @ParameterizedTest(name = "{0} -> {1}")
    @MethodSource
    void chatSendsTheSettingsItsModelTakes(String actualModel, Map<String, Object> expectedSettings) {
        var request = ChatCompletionRequest.builder()
                .model(FreeModelConfig.FREE_MODEL)
                .addUserMessage("Score the answer")
                .temperature(0.0)
                .topP(0.9)
                .frequencyPenalty(0.5)
                .presencePenalty(0.4)
                .build();

        chatCompletionService(actualModel).create(request, WORKSPACE_ID);

        assertSent(actualModel, expectedSettings);
    }

    private ChatCompletionService chatCompletionService(String actualModel) {
        var config = TestConfigUtils.loadConfigTest();
        EncryptionUtils.setConfig(config);
        var freeModelConfig = new FreeModelConfig();
        freeModelConfig.setEnabled(true);
        freeModelConfig.setActualModel(actualModel);
        freeModelConfig.setSpanProvider("openai");
        freeModelConfig.setBaseUrl(wireMock.baseUrl());
        freeModelConfig.setApiKey("test-key");
        var opikConfiguration = mock(OpikConfiguration.class);
        when(opikConfiguration.getFreeModel()).thenReturn(freeModelConfig);

        var clientConfig = config.getLlmProviderClient();
        var registryService = new LlmModelRegistryService(config, mock(Client.class));
        var llmProviderFactory = new LlmProviderFactoryImpl(mock(LlmProviderApiKeyService.class), opikConfiguration,
                registryService, new CustomLlmModule().providerBaseUrlGuard(clientConfig));
        // The constructor registers the provider in the factory.
        new FreeModelServiceProvider(
                new OpenAIClientGenerator(clientConfig, LlmTestClients.RESPONSES_API_HTTP_CLIENT,
                        LlmTestClients.LLM_HTTP_CLIENT_BUILDERS),
                llmProviderFactory, freeModelConfig, clientConfig, LlmTestClients.LLM_HTTP_CLIENT_BUILDERS);

        return new ChatCompletionService(clientConfig, llmProviderFactory,
                new ParamResolver(llmProviderFactory, registryService),
                new ProviderErrorMessageValidator(clientConfig), mock(FreeModelLimiter.class));
    }

    private void assertSent(String actualModel, Map<String, Object> expectedSettings) {
        var requests = wireMock.findAll(postRequestedFor(urlEqualTo(COMPLETIONS_PATH)));
        assertThat(requests).hasSize(1);
        JsonNode body = JsonUtils.getJsonNodeFromString(requests.getFirst().getBodyAsString());
        var actualSettings = new LinkedHashMap<String, Object>();
        SETTINGS.stream()
                .filter(body::hasNonNull)
                .forEach(
                        setting -> actualSettings.put(setting, JsonUtils.treeToValue(body.get(setting), Object.class)));

        assertThat(body.get("model").asText()).isEqualTo(actualModel);
        assertThat(actualSettings).isEqualTo(expectedSettings);
    }
}
