package com.comet.opik.infrastructure.llm.openrouter.decisions;

import com.comet.opik.api.resources.utils.TestHttpClientUtils;
import com.comet.opik.api.resources.utils.WireMockUtils;
import com.comet.opik.infrastructure.LlmProviderClientConfig;
import com.comet.opik.infrastructure.RetriableHttpClient;
import com.comet.opik.infrastructure.llm.LlmProviderClientApiConfig;
import com.comet.opik.infrastructure.llm.customllm.ProviderRequestRefusedException;
import com.comet.opik.infrastructure.llm.decisions.DecisionsQuestion;
import com.comet.opik.infrastructure.llm.decisions.DecisionsRequest;
import com.comet.opik.utils.RetryUtils;
import com.github.tomakehurst.wiremock.stubbing.Scenario;
import io.dropwizard.util.Duration;
import jakarta.ws.rs.ClientErrorException;
import jakarta.ws.rs.ServerErrorException;
import jakarta.ws.rs.WebApplicationException;
import org.apache.commons.lang3.RandomStringUtils;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.stream.Stream;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.params.provider.Arguments.arguments;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class OpenRouterDecisionsClientTest {

    private static final String PATH = "/api/alpha/decisions";
    private static final int MAX_ATTEMPTS = 2;

    // Real response and error bodies captured from the OpenRouter Decisions API.
    private static final String SUCCESS_BODY = """
            {"model":"typesafe/jev-1.13-20260917","answers":{"answer_relevant":{"type":"noul","noul":0.99},
            "answer_correct":{"type":"noul","noul":1}},"usage":{"input_tokens":340,"output_tokens":40,
            "cost":0.00001428},"id":"gen-dec-1790253060-8A0giztGJbuzG2EKEzSF","provider":"TypeSafe"}
            """;
    private static final String ERROR_BODY = """
            {"error":{"message":"At least one question is required","code":400},"user_id":"org_1"}
            """;

    private WireMockUtils.WireMockRuntime wireMock;
    private OpenRouterDecisionsClient decisionsClient;
    private String apiKey;

    @BeforeAll
    void setUpAll() {
        wireMock = WireMockUtils.startWireMock();
        var config = new LlmProviderClientConfig();
        config.setOpenRouterDecisionsUrl(wireMock.runtimeInfo().getHttpBaseUrl() + PATH);
        config.setMaxAttempts(MAX_ATTEMPTS);
        config.setDelayMillis(1);
        config.setConnectTimeout(Duration.seconds(5));
        config.setReadTimeout(Duration.seconds(5));
        decisionsClient = new OpenRouterDecisionsClient(new RetriableHttpClient(TestHttpClientUtils.client()),
                config);
    }

    @AfterAll
    void tearDownAll() {
        wireMock.server().stop();
    }

    @BeforeEach
    void setUp() {
        wireMock.server().resetAll();
        apiKey = RandomStringUtils.secure().nextAlphanumeric(32);
    }

    @Test
    void sendsRequestWithApiKeyAndParsesAnswers() {
        wireMock.server().stubFor(post(urlEqualTo(PATH))
                .willReturn(aResponse().withStatus(200).withHeader("Content-Type", "application/json")
                        .withBody(SUCCESS_BODY)));
        var questions = new LinkedHashMap<String, DecisionsQuestion>();
        questions.put("answer_relevant", DecisionsQuestion.noul("Does the answer respond to the question?"));
        questions.put("answer_correct", DecisionsQuestion.noul("Is the answer correct?"));
        var request = DecisionsRequest.builder()
                .model("~typesafe/jev-latest")
                .state("Question: What is the capital of France?\nAnswer: Paris")
                .questions(questions)
                .build();

        var response = decisionsClient.decide(request, apiConfig(Map.of("X-Custom", "value"))).block();

        wireMock.server().verify(postRequestedFor(urlEqualTo(PATH))
                .withHeader("Authorization", equalTo("Bearer " + apiKey))
                .withHeader("X-Custom", equalTo("value"))
                .withRequestBody(equalToJson("""
                        {"model":"~typesafe/jev-latest",
                         "state":"Question: What is the capital of France?\\nAnswer: Paris",
                         "questions":{
                           "answer_relevant":{"type":"noul","instructions":"Does the answer respond to the question?"},
                           "answer_correct":{"type":"noul","instructions":"Is the answer correct?"}}}
                        """)));
        assertThat(response.model()).isEqualTo("typesafe/jev-1.13-20260917");
        assertThat(response.answers().get("answer_relevant").noul()).isEqualTo(0.99);
        // Whole-number probabilities arrive as integers.
        assertThat(response.answers().get("answer_correct").noul()).isEqualTo(1.0);
        assertThat(response.usage().inputTokens()).isEqualTo(340);
        assertThat(response.usage().cost()).isEqualByComparingTo("0.00001428");
    }

    @Test
    void sendsChoiceQuestionWithCriteriaAndParsesThePick() {
        // Shape from OpenRouter's Decisions API reference, not a captured body.
        wireMock.server().stubFor(post(urlEqualTo(PATH))
                .willReturn(aResponse().withStatus(200).withHeader("Content-Type", "application/json")
                        .withBody("""
                                {"model":"typesafe/jev-1.13-20260917","answers":{"q0":{"type":"choice",
                                "choice":"billing","probabilities":{"billing":0.9821,"other":0.0179},
                                "confidence":0.9821}}}
                                """)));
        var criteria = new LinkedHashMap<String, String>();
        criteria.put("billing", "Invoices, charges, refunds");
        criteria.put("other", "other");
        var request = DecisionsRequest.builder()
                .model("~typesafe/jev-latest")
                .state("I was charged twice")
                .questions(Map.of("q0", DecisionsQuestion.choice("What is the topic?", criteria)))
                .build();

        var response = decisionsClient.decide(request, apiConfig(Map.of())).block();

        wireMock.server().verify(postRequestedFor(urlEqualTo(PATH))
                .withRequestBody(equalToJson("""
                        {"model":"~typesafe/jev-latest","state":"I was charged twice",
                         "questions":{"q0":{"type":"choice","instructions":"What is the topic?",
                           "criteria":{"billing":"Invoices, charges, refunds","other":"other"}}}}
                        """)));
        assertThat(response.answers().get("q0").choice()).isEqualTo("billing");
        assertThat(response.answers().get("q0").probabilities())
                .containsExactlyInAnyOrderEntriesOf(Map.of("billing", 0.9821, "other", 0.0179));
    }

    @ParameterizedTest
    @ValueSource(ints = {400, 401, 402})
    void clientErrorCarriesStatusAndUpstreamMessageWithoutRetry(int status) {
        wireMock.server().stubFor(post(urlEqualTo(PATH))
                .willReturn(aResponse().withStatus(status).withHeader("Content-Type", "application/json")
                        .withBody(ERROR_BODY)));

        assertThatThrownBy(() -> decisionsClient.decide(request(), apiConfig(Map.of())).block())
                .isInstanceOfSatisfying(ClientErrorException.class,
                        error -> assertThat(error.getResponse().getStatus()).isEqualTo(status))
                .hasMessageContaining("At least one question is required");
        wireMock.server().verify(1, postRequestedFor(urlEqualTo(PATH)));
    }

    @Test
    void serverErrorCarriesStatus() {
        wireMock.server().stubFor(post(urlEqualTo(PATH))
                .willReturn(aResponse().withStatus(500).withBody("boom")));

        assertThatThrownBy(() -> decisionsClient.decide(request(), apiConfig(Map.of())).block())
                .isInstanceOfSatisfying(ServerErrorException.class,
                        error -> assertThat(error.getResponse().getStatus()).isEqualTo(500))
                .hasMessageContaining("boom");
    }

    @Test
    void timeoutIsNotRetriedInProcess() {
        wireMock.server().stubFor(post(urlEqualTo(PATH))
                .willReturn(aResponse().withStatus(524).withBody("timeout")));

        // The timed-out call may have been billed: fail once and leave any retry to the consumer's redelivery.
        assertThatThrownBy(() -> decisionsClient.decide(request(), apiConfig(Map.of())).block())
                .isInstanceOfSatisfying(ServerErrorException.class,
                        error -> assertThat(error.getResponse().getStatus()).isEqualTo(524));
        wireMock.server().verify(1, postRequestedFor(urlEqualTo(PATH)));
    }

    @Test
    void redirectCarriesStatus() {
        wireMock.server().stubFor(post(urlEqualTo(PATH))
                .willReturn(aResponse().withStatus(308).withHeader("Location", "https://example.com")));

        assertThatThrownBy(() -> decisionsClient.decide(request(), apiConfig(Map.of())).block())
                .isInstanceOfSatisfying(WebApplicationException.class,
                        error -> assertThat(error.getResponse().getStatus()).isEqualTo(308))
                .hasMessageContaining("status '308'");
    }

    @ParameterizedTest
    @ValueSource(ints = {429, 502, 503, 529})
    void transientErrorIsRetriedInProcess(int status) {
        wireMock.server().stubFor(post(urlEqualTo(PATH))
                .willReturn(aResponse().withStatus(status).withBody("busy")));

        assertThatThrownBy(() -> decisionsClient.decide(request(), apiConfig(Map.of())).block())
                .isInstanceOf(RetryUtils.RetryableHttpException.class);
        wireMock.server().verify(MAX_ATTEMPTS + 1, postRequestedFor(urlEqualTo(PATH)));
    }

    @Test
    void transientErrorThenSuccessReturnsTheResponse() {
        wireMock.server().stubFor(post(urlEqualTo(PATH)).inScenario("retry")
                .whenScenarioStateIs(Scenario.STARTED)
                .willReturn(aResponse().withStatus(429))
                .willSetStateTo("recovered"));
        wireMock.server().stubFor(post(urlEqualTo(PATH)).inScenario("retry")
                .whenScenarioStateIs("recovered")
                .willReturn(aResponse().withStatus(200).withHeader("Content-Type", "application/json")
                        .withBody(SUCCESS_BODY)));

        var response = decisionsClient.decide(request(), apiConfig(Map.of())).block();

        assertThat(response.answers()).containsKeys("answer_relevant", "answer_correct");
    }

    @Nested
    class RegionRefusal {

        private static final String GLOBAL_DECISIONS_URL = "https://openrouter.ai/api/alpha/decisions";
        private static final String EU_DECISIONS_URL = "https://eu.openrouter.ai/api/alpha/decisions";
        private static final String US_DECISIONS_URL = "https://us.openrouter.ai/api/alpha/decisions";
        private static final String GLOBAL_URL = "https://openrouter.ai/api/v1";
        private static final String EU_URL = "https://eu.openrouter.ai/api/v1";
        private static final String US_URL = "https://us.openrouter.ai/api/v1";
        private static final String PROXY_DECISIONS_URL = "https://llm-proxy.example.com/api/alpha/decisions";

        static Stream<Arguments> refusedRegions() {
            return Stream.of(
                    arguments(EU_DECISIONS_URL, EU_URL, null, "EU"),
                    arguments(US_DECISIONS_URL, US_URL, null, "US"),
                    arguments(EU_DECISIONS_URL, GLOBAL_URL, null, "EU"),
                    // The decisions URL was left on openrouter.ai while the server's chat traffic stays in the EU.
                    arguments(GLOBAL_DECISIONS_URL, EU_URL, null, "EU"),
                    arguments(GLOBAL_DECISIONS_URL, GLOBAL_URL, EU_URL, "EU"),
                    arguments(PROXY_DECISIONS_URL, EU_URL, null, "EU"));
        }

        @ParameterizedTest(name = "decisions {0}, server {1}, workspace {2} -> {3}")
        @MethodSource("refusedRegions")
        void refusesJevOutsideItsRegionsWithoutCallingOpenRouter(String decisionsUrl, String serverUrl,
                String workspaceBaseUrl, String region) {
            var httpClient = mock(RetriableHttpClient.class);
            var client = new OpenRouterDecisionsClient(httpClient, config(decisionsUrl, serverUrl));

            assertThatThrownBy(() -> client.decide(request(), apiConfig(workspaceBaseUrl)).block())
                    .isExactlyInstanceOf(ProviderRequestRefusedException.class)
                    .hasMessageStartingWith(
                            "TypeSafe Jev is not available in OpenRouter's %s region".formatted(region));
            verifyNoInteractions(httpClient);
        }

        @Test
        void sendsJevWhenTheWorkspaceOverridesARegionalServerWithTheGlobalHost() {
            wireMock.server().stubFor(post(urlEqualTo(PATH))
                    .willReturn(aResponse().withStatus(200).withHeader("Content-Type", "application/json")
                            .withBody(SUCCESS_BODY)));
            var client = new OpenRouterDecisionsClient(new RetriableHttpClient(TestHttpClientUtils.client()),
                    config(wireMock.runtimeInfo().getHttpBaseUrl() + PATH, EU_URL));

            var response = client.decide(request(), apiConfig(GLOBAL_URL)).block();

            assertThat(response.answers()).containsKeys("answer_relevant", "answer_correct");
            wireMock.server().verify(1, postRequestedFor(urlEqualTo(PATH)));
        }

        private LlmProviderClientConfig config(String decisionsUrl, String serverUrl) {
            var config = new LlmProviderClientConfig();
            config.setOpenRouterDecisionsUrl(decisionsUrl);
            config.setOpenRouterUrl(serverUrl);
            config.setMaxAttempts(MAX_ATTEMPTS);
            config.setDelayMillis(1);
            return config;
        }

        private LlmProviderClientApiConfig apiConfig(String workspaceBaseUrl) {
            return LlmProviderClientApiConfig.builder()
                    .apiKey(apiKey)
                    .baseUrl(workspaceBaseUrl)
                    .build();
        }
    }

    private DecisionsRequest request() {
        return DecisionsRequest.builder()
                .model("~typesafe/jev-latest")
                .state("state")
                .questions(Map.of("answer_relevant", DecisionsQuestion.noul("Is it relevant?")))
                .build();
    }

    private LlmProviderClientApiConfig apiConfig(Map<String, String> headers) {
        return LlmProviderClientApiConfig.builder()
                .apiKey(apiKey)
                .headers(headers)
                .build();
    }
}
