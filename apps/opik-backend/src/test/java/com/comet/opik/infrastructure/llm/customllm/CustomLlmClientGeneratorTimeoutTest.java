package com.comet.opik.infrastructure.llm.customllm;

import com.comet.opik.api.evaluators.LlmAsJudgeModelParameters;
import com.comet.opik.infrastructure.LlmProviderClientConfig;
import com.comet.opik.infrastructure.llm.LlmProviderClientApiConfig;
import com.comet.opik.infrastructure.llm.LlmTestClients;
import com.comet.opik.infrastructure.net.DestinationGuard;
import com.github.tomakehurst.wiremock.WireMockServer;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.exception.TimeoutException;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import io.dropwizard.util.Duration;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;

import java.net.SocketTimeoutException;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

@DisplayName("Custom LLM judge path — connect and read timeouts")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class CustomLlmClientGeneratorTimeoutTest {

    private static final String CHAT_COMPLETIONS_PATH = "/v1/chat/completions";
    private static final String RESPONSE_BODY = """
            {
              "id": "chatcmpl-test",
              "object": "chat.completion",
              "created": 1700000000,
              "model": "qwen3:8b",
              "choices": [
                {
                  "index": 0,
                  "message": {
                    "role": "assistant",
                    "content": "ok"
                  },
                  "finish_reason": "stop"
                }
              ],
              "usage": {
                "prompt_tokens": 5,
                "completion_tokens": 1,
                "total_tokens": 6
              }
            }
            """;

    private static final ProviderBaseUrlGuard RELAXED_GUARD = ProviderBaseUrlGuard.builder()
            .mode(DestinationGuard.Mode.RELAXED)
            .scheme(DestinationGuard.Scheme.PLAINTEXT_OR_TLS)
            .build();

    private WireMockServer wireMock;

    @BeforeAll
    void setUpAll() {
        wireMock = LlmTestClients.newLoopbackWireMock();
        wireMock.start();
    }

    @AfterAll
    void tearDownAll() {
        wireMock.stop();
    }

    @BeforeEach
    void setUp() {
        wireMock.resetAll();
    }

    private ChatModel buildJudgeModel(Duration connectTimeout, Duration readTimeout) {
        var clientConfig = new LlmProviderClientConfig();
        clientConfig.setJudgeMaxRetries(0);
        clientConfig.setConnectTimeout(connectTimeout);
        clientConfig.setReadTimeout(readTimeout);

        var generator = new CustomLlmClientGenerator(clientConfig, RELAXED_GUARD,
                mock(AuthTokenProvider.class), LlmTestClients.LLM_HTTP_CLIENT_BUILDERS);
        var config = LlmProviderClientApiConfig.builder()
                .apiKey("test-key")
                .baseUrl(LlmTestClients.baseUrlOf(wireMock) + "/v1")
                .build();
        var parameters = LlmAsJudgeModelParameters.builder()
                .name("custom-llm/qwen3:8b")
                .build();

        return generator.generateChat(config, parameters);
    }

    @Test
    void usesReadTimeoutInsteadOfConnectTimeoutForJudgeCalls() {
        wireMock.stubFor(post(urlEqualTo(CHAT_COMPLETIONS_PATH))
                .willReturn(aResponse()
                        .withStatus(200)
                        .withHeader("Content-Type", "application/json")
                        .withFixedDelay(400)
                        .withBody(RESPONSE_BODY)));

        var model = buildJudgeModel(Duration.milliseconds(150), Duration.seconds(3));
        var response = model.chat(ChatRequest.builder().messages(UserMessage.from("hi")).build());

        assertThat(response.aiMessage().text()).isEqualTo("ok");
    }

    @Test
    void enforcesReadTimeoutForJudgeCalls() {
        wireMock.stubFor(post(urlEqualTo(CHAT_COMPLETIONS_PATH))
                .willReturn(aResponse()
                        .withStatus(200)
                        .withHeader("Content-Type", "application/json")
                        .withFixedDelay(400)
                        .withBody(RESPONSE_BODY)));

        var model = buildJudgeModel(Duration.seconds(3), Duration.milliseconds(150));

        assertThatThrownBy(() -> model.chat(ChatRequest.builder().messages(UserMessage.from("hi")).build()))
                .isExactlyInstanceOf(TimeoutException.class)
                .hasCauseInstanceOf(SocketTimeoutException.class)
                .hasMessageContaining("timeout");
    }
}
