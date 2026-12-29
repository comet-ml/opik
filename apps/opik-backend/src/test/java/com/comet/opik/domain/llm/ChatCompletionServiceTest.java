package com.comet.opik.domain.llm;

import com.comet.opik.api.ModelParams;
import com.comet.opik.api.evaluators.LlmAsJudgeModelParameters;
import com.comet.opik.infrastructure.FreeModelConfig;
import com.comet.opik.infrastructure.LlmProviderClientConfig;
import com.comet.opik.infrastructure.llm.customllm.AuthTokenException;
import com.comet.opik.infrastructure.llm.customllm.ProviderRequestRefusedException;
import com.comet.opik.infrastructure.llm.freemodel.FreeModelLimiter;
import com.comet.opik.infrastructure.llm.openrouter.OpenRouterDecisionModel;
import com.comet.opik.infrastructure.llm.vertexai.LlmProviderVertexAI.CutOffBeforeAnsweringException;
import com.comet.opik.infrastructure.net.RefusedHostException;
import com.comet.opik.podam.PodamFactoryUtils;
import com.comet.opik.utils.ChunkedOutputHandlers;
import com.google.api.client.http.HttpHeaders;
import com.google.api.client.http.HttpResponseException;
import com.google.genai.errors.ApiException;
import com.google.genai.errors.ClientException;
import com.google.genai.errors.GenAiIOException;
import com.google.genai.errors.ServerException;
import com.openai.errors.OpenAIServiceException;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.exception.AuthenticationException;
import dev.langchain4j.exception.HttpException;
import dev.langchain4j.exception.InternalServerException;
import dev.langchain4j.exception.InvalidRequestException;
import dev.langchain4j.exception.NonRetriableException;
import dev.langchain4j.exception.RateLimitException;
import dev.langchain4j.exception.TimeoutException;
import dev.langchain4j.exception.UnsupportedFeatureException;
import dev.langchain4j.internal.ExceptionMapper;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.openai.internal.chat.ChatCompletionRequest;
import dev.langchain4j.model.openai.internal.chat.ChatCompletionResponse;
import io.dropwizard.jersey.errors.ErrorMessage;
import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.ClientErrorException;
import jakarta.ws.rs.InternalServerErrorException;
import jakarta.ws.rs.ServerErrorException;
import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.core.Response;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import uk.co.jemos.podam.api.PodamFactory;

import java.io.InterruptedIOException;
import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.net.http.HttpTimeoutException;
import java.nio.channels.ClosedChannelException;
import java.nio.channels.UnresolvedAddressException;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.stream.Stream;

import static com.comet.opik.domain.llm.ChatCompletionService.UNEXPECTED_ERROR_CALLING_LLM_PROVIDER;
import static com.comet.opik.infrastructure.llm.LlmModelRegistryTestUtils.bundledRegistry;
import static jakarta.ws.rs.core.Response.Status.Family.familyOf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.junit.jupiter.params.provider.Arguments.arguments;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@DisplayName("Chat Completion Service Test")
class ChatCompletionServiceTest {

    private final PodamFactory podamFactory = PodamFactoryUtils.newPodamFactory();

    @Mock
    private LlmProviderClientConfig llmProviderClientConfig;

    @Mock
    private LlmProviderFactory llmProviderFactory;

    @Mock
    private LlmProviderService llmProviderService;

    @Mock
    private ChatModel chatModel;

    @Mock
    private FreeModelLimiter freeModelLimiter;

    private static final int PROVIDER_ERROR_MESSAGE_MAX_LENGTH = 300;
    private static final String OPIK_FAILURE = "token fetch failed: %s".formatted(UUID.randomUUID());
    private static final String VERTEX_AI_CUT_OFF = """
            Vertex AI used up the max output tokens limit (1024) before writing any answer. Thinking tokens count \
            toward this limit, so raise Max output tokens and run again""";

    private ProviderErrorMessageValidator providerErrorMessageValidator;

    private ChatCompletionService chatCompletionService;

    @BeforeEach
    void setUp() {
        // Setup default config values to disable retries for tests
        when(llmProviderClientConfig.getMaxAttempts()).thenReturn(1);
        when(llmProviderClientConfig.getDelayMillis()).thenReturn(100);
        when(llmProviderClientConfig.getJitterScale()).thenReturn(null);
        when(llmProviderClientConfig.getBackoffExp()).thenReturn(null);

        when(llmProviderClientConfig.getProviderErrorMessageMaxLength()).thenReturn(PROVIDER_ERROR_MESSAGE_MAX_LENGTH);
        providerErrorMessageValidator = new ProviderErrorMessageValidator(llmProviderClientConfig);

        chatCompletionService = new ChatCompletionService(llmProviderClientConfig, llmProviderFactory,
                new ParamResolver(llmProviderFactory, bundledRegistry()), providerErrorMessageValidator,
                freeModelLimiter);
    }

    @Nested
    @DisplayName("Decisions models:")
    class DecisionModels {

        @ParameterizedTest
        @EnumSource(OpenRouterDecisionModel.class)
        @DisplayName("create: when the model is a decisions model, then reject it without calling the provider")
        void create__whenDecisionModel__thenBadRequest(OpenRouterDecisionModel model) {
            var request = ChatCompletionRequest.builder()
                    .from(podamFactory.manufacturePojo(ChatCompletionRequest.class))
                    .model(model.toString())
                    .build();

            assertThatThrownBy(() -> chatCompletionService.create(request, "test-workspace-id"))
                    .isExactlyInstanceOf(BadRequestException.class)
                    .hasMessageContaining("Decisions models can't be used for chat completions");
            verify(llmProviderFactory, never()).getService(anyString(), anyString());
        }

        @ParameterizedTest
        @EnumSource(OpenRouterDecisionModel.class)
        @DisplayName("stream: when the model is a decisions model, then reject it without calling the provider")
        void createAndStreamResponse__whenDecisionModel__thenBadRequest(OpenRouterDecisionModel model) {
            var request = ChatCompletionRequest.builder()
                    .from(podamFactory.manufacturePojo(ChatCompletionRequest.class))
                    .model(model.toString())
                    .build();

            assertThatThrownBy(() -> chatCompletionService.createAndStreamResponse(request, "test-workspace-id",
                    mock(ChunkedOutputHandlers.class)))
                    .isExactlyInstanceOf(BadRequestException.class)
                    .hasMessageContaining("Decisions models can't be used for chat completions");
            verify(llmProviderFactory, never()).getService(anyString(), anyString());
        }
    }

    @Nested
    class FreeModelLimits {

        private static final ProviderRequestRefusedException REFUSED = new ProviderRequestRefusedException(
                ProviderRequestRefusedException.Reason.FREE_MODEL_DAILY_LIMIT);

        private final String workspaceId = UUID.randomUUID().toString();

        @Test
        void create__whenOverALimit__thenBadRequestWithoutCallingTheProvider() {
            var request = freeModelRequest();
            when(llmProviderFactory.getService(workspaceId, FreeModelConfig.FREE_MODEL)).thenReturn(llmProviderService);
            doThrow(REFUSED).when(freeModelLimiter).acquire(any(ChatCompletionRequest.class), eq(workspaceId));

            assertThatThrownBy(() -> chatCompletionService.create(request, workspaceId))
                    .isExactlyInstanceOf(BadRequestException.class)
                    .hasMessage(REFUSED.getMessage());
            verify(llmProviderService, never()).generate(any(), anyString());
        }

        @Test
        void createAndStreamResponse__whenOverALimit__thenErrorInTheStreamWithoutCallingTheProvider() {
            var handlers = mock(ChunkedOutputHandlers.class);
            when(llmProviderFactory.getService(workspaceId, FreeModelConfig.FREE_MODEL)).thenReturn(llmProviderService);
            doThrow(REFUSED).when(freeModelLimiter).acquire(any(ChatCompletionRequest.class), eq(workspaceId));

            chatCompletionService.createAndStreamResponse(freeModelRequest(), workspaceId, handlers);

            verify(handlers).handleError(new ErrorMessage(400, REFUSED.getMessage()));
            verify(llmProviderService, never()).generateStream(any(), anyString(), any(), any(), any());
        }

        @Test
        void scoreTrace__whenOverALimit__thenBadRequestWithoutCallingTheProvider() {
            var parameters = LlmAsJudgeModelParameters.builder().name(FreeModelConfig.FREE_MODEL).build();
            var request = ChatRequest.builder().messages(UserMessage.from("Score the answer")).build();
            when(llmProviderFactory.getLanguageModel(workspaceId, parameters)).thenReturn(chatModel);
            doThrow(REFUSED).when(freeModelLimiter).acquire(FreeModelConfig.FREE_MODEL, request, workspaceId);

            assertThatThrownBy(() -> chatCompletionService.scoreTrace(request, parameters, workspaceId))
                    .isExactlyInstanceOf(BadRequestException.class)
                    .hasMessage(REFUSED.getMessage());
            verify(chatModel, never()).chat(any(ChatRequest.class));
        }

        private ChatCompletionRequest freeModelRequest() {
            return ChatCompletionRequest.builder()
                    .model(FreeModelConfig.FREE_MODEL)
                    .addUserMessage("Say hello")
                    .build();
        }
    }

    @Nested
    @DisplayName("Create Method Error Handling:")
    class CreateMethodErrorHandling {

        private static Stream<Arguments> connectionExceptionProvider() {
            return Stream.of(
                    Arguments.of(
                            "ConnectException with 'Connection refused'",
                            new ConnectException("Connection refused"),
                            "Service is unreachable"),
                    Arguments.of(
                            "ConnectException with custom message",
                            new ConnectException("Connection to host:8080 failed"),
                            "Service is unreachable"),
                    Arguments.of(
                            "ClosedChannelException",
                            new ClosedChannelException(),
                            "Service is unreachable"));
        }

        @ParameterizedTest(name = "when {0}, then throw a 502 with user-friendly message")
        @MethodSource("connectionExceptionProvider")
        @DisplayName("Connection exceptions should produce user-friendly error messages")
        void create__whenConnectionException__thenThrowWithUserFriendlyMessage(
                String testName, Exception causeException, String expectedMessagePart) {
            // Given
            var request = podamFactory.manufacturePojo(ChatCompletionRequest.class);
            var workspaceId = "test-workspace-id";
            var runtimeException = new RuntimeException("Connection error", causeException);

            when(llmProviderFactory.getService(anyString(), anyString())).thenReturn(llmProviderService);
            when(llmProviderService.generate(any(), anyString())).thenThrow(runtimeException);
            when(llmProviderService.getLlmProviderError(any())).thenReturn(Optional.empty());

            // When & Then
            assertThatThrownBy(() -> chatCompletionService.create(request, workspaceId))
                    .isExactlyInstanceOf(ServerErrorException.class)
                    .hasMessageContaining("Unexpected error calling LLM provider")
                    .hasMessageContaining(expectedMessagePart)
                    .hasCauseInstanceOf(RuntimeException.class)
                    .satisfies(thrown -> assertThat(((WebApplicationException) thrown).getResponse().getStatus())
                            .isEqualTo(502));
        }

        @Test
        @DisplayName("when generic RuntimeException occurs, then throw InternalServerErrorException without its message")
        void create__whenGenericRuntimeException__thenThrowWithoutExceptionMessage() {
            // Given
            var request = podamFactory.manufacturePojo(ChatCompletionRequest.class);
            var workspaceId = "test-workspace-id";
            var errorMessage = "Custom error message from provider";
            var runtimeException = new RuntimeException(errorMessage);

            when(llmProviderFactory.getService(anyString(), anyString())).thenReturn(llmProviderService);
            when(llmProviderService.generate(any(), anyString())).thenThrow(runtimeException);
            when(llmProviderService.getLlmProviderError(any())).thenReturn(Optional.empty());

            // When & Then
            assertThatThrownBy(() -> chatCompletionService.create(request, workspaceId))
                    .isExactlyInstanceOf(InternalServerErrorException.class)
                    .hasMessage(UNEXPECTED_ERROR_CALLING_LLM_PROVIDER)
                    .hasCauseInstanceOf(RuntimeException.class);
        }

        @Test
        @DisplayName("when RuntimeException with no message occurs, then throw InternalServerErrorException with the generic message")
        void create__whenRuntimeExceptionWithNoMessage__thenThrowWithGenericMessage() {
            // Given
            var request = podamFactory.manufacturePojo(ChatCompletionRequest.class);
            var workspaceId = "test-workspace-id";
            var runtimeException = new RuntimeException((String) null);

            when(llmProviderFactory.getService(anyString(), anyString())).thenReturn(llmProviderService);
            when(llmProviderService.generate(any(), anyString())).thenThrow(runtimeException);
            when(llmProviderService.getLlmProviderError(any())).thenReturn(Optional.empty());

            // When & Then
            assertThatThrownBy(() -> chatCompletionService.create(request, workspaceId))
                    .isExactlyInstanceOf(InternalServerErrorException.class)
                    .hasMessage(UNEXPECTED_ERROR_CALLING_LLM_PROVIDER)
                    .hasCauseInstanceOf(RuntimeException.class);
        }

        @Test
        @DisplayName("when nested exception occurs, then its root cause message is not passed on")
        void create__whenNestedException__thenRootCauseMessageIsNotPassedOn() {
            // Given
            var request = podamFactory.manufacturePojo(ChatCompletionRequest.class);
            var workspaceId = "test-workspace-id";
            var rootCauseMessage = "Root cause error message";
            var rootCause = new IllegalStateException(rootCauseMessage);
            var middleException = new RuntimeException("Middle exception", rootCause);
            var topException = new RuntimeException("Top exception", middleException);

            when(llmProviderFactory.getService(anyString(), anyString())).thenReturn(llmProviderService);
            when(llmProviderService.generate(any(), anyString())).thenThrow(topException);
            when(llmProviderService.getLlmProviderError(any())).thenReturn(Optional.empty());

            // When & Then
            assertThatThrownBy(() -> chatCompletionService.create(request, workspaceId))
                    .isExactlyInstanceOf(InternalServerErrorException.class)
                    .hasMessage(UNEXPECTED_ERROR_CALLING_LLM_PROVIDER)
                    .hasCauseInstanceOf(RuntimeException.class);
        }

        @Test
        @DisplayName("when provider returns error message, then propagate provider error")
        void create__whenProviderReturnsError__thenPropagateProviderError() {
            // Given
            var request = podamFactory.manufacturePojo(ChatCompletionRequest.class);
            var workspaceId = "test-workspace-id";
            var providerErrorMessage = "Invalid API key";
            var providerError = new ErrorMessage(401, providerErrorMessage);
            var runtimeException = new RuntimeException("Provider error");

            when(llmProviderFactory.getService(anyString(), anyString())).thenReturn(llmProviderService);
            when(llmProviderService.generate(any(), anyString())).thenThrow(runtimeException);
            when(llmProviderService.getLlmProviderError(any())).thenReturn(Optional.of(providerError));

            // When & Then
            assertThatThrownBy(() -> chatCompletionService.create(request, workspaceId))
                    .hasMessageContaining(providerErrorMessage);
        }

        @Test
        @DisplayName("when successful, then return chat completion response")
        void create__whenSuccessful__thenReturnResponse() {
            // Given
            var request = podamFactory.manufacturePojo(ChatCompletionRequest.class);
            var workspaceId = "test-workspace-id";
            var expectedResponse = podamFactory.manufacturePojo(ChatCompletionResponse.class);

            when(llmProviderFactory.getService(anyString(), anyString())).thenReturn(llmProviderService);
            when(llmProviderService.generate(any(), anyString())).thenReturn(expectedResponse);

            // When
            var actualResponse = chatCompletionService.create(request, workspaceId);

            // Then
            assertThat(actualResponse).isEqualTo(expectedResponse);
        }
    }

    @Nested
    @DisplayName("Unsupported Feature Handling:")
    class UnsupportedFeatureHandling {

        private static final String UNSUPPORTED_FEATURE_MESSAGE = "ToolChoice.REQUIRED is not supported yet by this model provider";

        private static Stream<Arguments> unsupportedFeatureExceptionCases() {
            return Stream.of(
                    Arguments.of(
                            "thrown directly",
                            new UnsupportedFeatureException(UNSUPPORTED_FEATURE_MESSAGE)),
                    Arguments.of(
                            "wrapped in a RuntimeException",
                            new RuntimeException("Retry wrapper",
                                    new UnsupportedFeatureException(UNSUPPORTED_FEATURE_MESSAGE))));
        }

        @ParameterizedTest(name = "when UnsupportedFeatureException is {0}, then throw BadRequestException")
        @MethodSource("unsupportedFeatureExceptionCases")
        @DisplayName("create should map unsupported features to 400, not 500")
        void create__whenUnsupportedFeatureException__thenThrowBadRequest(
                String testName, RuntimeException runtimeException) {
            // Given
            var request = podamFactory.manufacturePojo(ChatCompletionRequest.class);
            var workspaceId = "test-workspace-id";

            when(llmProviderFactory.getService(anyString(), anyString())).thenReturn(llmProviderService);
            when(llmProviderService.generate(any(), anyString())).thenThrow(runtimeException);

            // When
            var thrown = catchThrowable(() -> chatCompletionService.create(request, workspaceId));

            // Then
            assertThat(thrown)
                    .isExactlyInstanceOf(BadRequestException.class)
                    .hasMessageContaining("Unsupported feature for the selected LLM provider")
                    .hasMessageContaining(UNSUPPORTED_FEATURE_MESSAGE);
            assertThat(((BadRequestException) thrown).getResponse().getStatus()).isEqualTo(400);
        }

        @ParameterizedTest(name = "when UnsupportedFeatureException is {0}, then throw BadRequestException")
        @MethodSource("unsupportedFeatureExceptionCases")
        @DisplayName("scoreTrace should map unsupported features to 400, not 500")
        void scoreTrace__whenUnsupportedFeatureException__thenThrowBadRequest(
                String testName, RuntimeException runtimeException) {
            // Given
            var chatRequest = ChatRequest.builder().messages(UserMessage.from("score this")).build();
            var modelParameters = LlmAsJudgeModelParameters.builder()
                    .name("vertex_ai/gemini-3.1-flash-lite")
                    .temperature(0.0)
                    .build();
            var workspaceId = "test-workspace-id";

            when(llmProviderFactory.getLanguageModel(anyString(), any())).thenReturn(chatModel);
            when(chatModel.chat(any(ChatRequest.class))).thenThrow(runtimeException);

            // When
            var thrown = catchThrowable(
                    () -> chatCompletionService.scoreTrace(chatRequest, modelParameters, workspaceId));

            // Then
            assertThat(thrown)
                    .isExactlyInstanceOf(BadRequestException.class)
                    .hasMessageContaining("Unsupported feature for the selected LLM provider")
                    .hasMessageContaining(UNSUPPORTED_FEATURE_MESSAGE);
            assertThat(((BadRequestException) thrown).getResponse().getStatus()).isEqualTo(400);
        }

        @Test
        @DisplayName("scoreTrace maps a refusal raised while building the client to a 400")
        void scoreTrace__whenClientRefusesRequest__thenThrowBadRequest() {
            var chatRequest = ChatRequest.builder().messages(UserMessage.from("score this")).build();
            var modelParameters = LlmAsJudgeModelParameters.builder()
                    .name("vertex_ai/gemini-3.1-flash-lite")
                    .temperature(0.0)
                    .build();
            when(llmProviderFactory.getLanguageModel(anyString(), any())).thenThrow(
                    new ProviderRequestRefusedException(ProviderRequestRefusedException.Reason.VERTEX_AI_LOCATION));

            var thrown = catchThrowable(
                    () -> chatCompletionService.scoreTrace(chatRequest, modelParameters, "test-workspace-id"));

            assertThat(thrown)
                    .isExactlyInstanceOf(BadRequestException.class)
                    .hasMessage("Vertex AI location is not a valid region");
            assertThat(((BadRequestException) thrown).getResponse().getStatus()).isEqualTo(400);
        }

        @Test
        @DisplayName("scoreTrace should not consult the provider error mapper for unsupported features")
        void scoreTrace__whenUnsupportedFeatureException__thenSkipProviderErrorLookup() {
            // Given
            var chatRequest = ChatRequest.builder().messages(UserMessage.from("score this")).build();
            var modelParameters = LlmAsJudgeModelParameters.builder()
                    .name("vertex_ai/gemini-3.1-flash-lite")
                    .temperature(0.0)
                    .build();
            var workspaceId = "test-workspace-id";

            when(llmProviderFactory.getLanguageModel(anyString(), any())).thenReturn(chatModel);
            when(chatModel.chat(any(ChatRequest.class)))
                    .thenThrow(new UnsupportedFeatureException(UNSUPPORTED_FEATURE_MESSAGE));

            // When & Then
            assertThatThrownBy(() -> chatCompletionService.scoreTrace(chatRequest, modelParameters, workspaceId))
                    .isExactlyInstanceOf(BadRequestException.class);

            // The provider was never reached, so there is no provider error to map.
            verify(llmProviderFactory, never()).getService(anyString(), anyString());
            verify(llmProviderService, never()).getLlmProviderError(any());
        }

        @Test
        @DisplayName("the 400 response body carries the unsupported-feature message")
        void create__whenUnsupportedFeatureException__thenResponseBodyCarriesMessage() {
            // Given
            var request = podamFactory.manufacturePojo(ChatCompletionRequest.class);
            var workspaceId = "test-workspace-id";

            when(llmProviderFactory.getService(anyString(), anyString())).thenReturn(llmProviderService);
            when(llmProviderService.generate(any(), anyString()))
                    .thenThrow(new UnsupportedFeatureException(UNSUPPORTED_FEATURE_MESSAGE));

            // When
            var thrown = (BadRequestException) catchThrowable(
                    () -> chatCompletionService.create(request, workspaceId));

            // Then — Jersey renders the Response, so the entity is what the caller actually receives
            var response = thrown.getResponse();
            assertThat(response.getStatus()).isEqualTo(400);
            assertThat(response.getEntity()).isInstanceOf(ErrorMessage.class);

            var errorMessage = (ErrorMessage) response.getEntity();
            assertThat(errorMessage.getCode()).isEqualTo(400);
            assertThat(errorMessage.getMessage())
                    .isEqualTo("Unsupported feature for the selected LLM provider: " + UNSUPPORTED_FEATURE_MESSAGE);
        }

        @Test
        @DisplayName("only the unsupported-feature message is exposed, not deeper causes")
        void create__whenUnsupportedFeatureWrapsAnotherCause__thenDeeperDetailNotExposed() {
            // Given — a deeper root cause that must not reach the client
            var request = podamFactory.manufacturePojo(ChatCompletionRequest.class);
            var workspaceId = "test-workspace-id";
            var wrapped = new RuntimeException("internal wiring detail",
                    new UnsupportedFeatureException(UNSUPPORTED_FEATURE_MESSAGE));

            when(llmProviderFactory.getService(anyString(), anyString())).thenReturn(llmProviderService);
            when(llmProviderService.generate(any(), anyString())).thenThrow(wrapped);

            // When
            var thrown = (BadRequestException) catchThrowable(
                    () -> chatCompletionService.create(request, workspaceId));

            // Then
            var errorMessage = (ErrorMessage) thrown.getResponse().getEntity();
            assertThat(errorMessage.getMessage())
                    .isEqualTo("Unsupported feature for the selected LLM provider: " + UNSUPPORTED_FEATURE_MESSAGE)
                    .doesNotContain("internal wiring detail");
        }

        @Test
        @DisplayName("unsupported features must not consume the provider retry budget")
        void create__whenUnsupportedFeatureException__thenNotRetried() {
            // Given — a policy that would retry, unlike the single-attempt default used by the other tests
            var request = podamFactory.manufacturePojo(ChatCompletionRequest.class);
            var workspaceId = "test-workspace-id";

            when(llmProviderClientConfig.getMaxAttempts()).thenReturn(3);
            var retryingService = new ChatCompletionService(llmProviderClientConfig, llmProviderFactory,
                    new ParamResolver(llmProviderFactory, bundledRegistry()), providerErrorMessageValidator,
                    mock(FreeModelLimiter.class));

            when(llmProviderFactory.getService(anyString(), anyString())).thenReturn(llmProviderService);
            when(llmProviderService.generate(any(), anyString()))
                    .thenThrow(new UnsupportedFeatureException(UNSUPPORTED_FEATURE_MESSAGE));

            // When & Then
            assertThatThrownBy(() -> retryingService.create(request, workspaceId))
                    .isExactlyInstanceOf(BadRequestException.class);

            // UnsupportedFeatureException extends LangChain4jException, not NonRetriableException, so without the
            // fail-fast wrapper langchain4j's RetryPolicy would retry a call that can never succeed.
            verify(llmProviderService, times(1)).generate(any(), anyString());
        }

        @Test
        @DisplayName("transport failures must still be retried")
        void create__whenTransportFailure__thenStillRetried() {
            // Given
            var request = podamFactory.manufacturePojo(ChatCompletionRequest.class);
            var workspaceId = "test-workspace-id";

            when(llmProviderClientConfig.getMaxAttempts()).thenReturn(3);
            var retryingService = new ChatCompletionService(llmProviderClientConfig, llmProviderFactory,
                    new ParamResolver(llmProviderFactory, bundledRegistry()), providerErrorMessageValidator,
                    mock(FreeModelLimiter.class));

            when(llmProviderFactory.getService(anyString(), anyString())).thenReturn(llmProviderService);
            when(llmProviderService.generate(any(), anyString()))
                    .thenThrow(new RuntimeException(new SocketException("Connection reset")));
            when(llmProviderService.getLlmProviderError(any())).thenReturn(Optional.empty());

            // When & Then
            assertThatThrownBy(() -> retryingService.create(request, workspaceId))
                    .isExactlyInstanceOf(InternalServerErrorException.class);

            verify(llmProviderService, atLeast(2)).generate(any(), anyString());
        }

        @Test
        @DisplayName("streaming gives unsupported features precedence over a provider error envelope")
        void createAndStreamResponse__whenUnsupportedFeatureAndProviderError__thenReportBadRequest() {
            // Given — the provider mapper would happily classify this throwable, but the capability failure wins
            var request = podamFactory.manufacturePojo(ChatCompletionRequest.class);
            var workspaceId = "test-workspace-id";
            var handlers = mock(ChunkedOutputHandlers.class);
            var unsupported = new UnsupportedFeatureException(UNSUPPORTED_FEATURE_MESSAGE);

            when(llmProviderFactory.getService(anyString(), anyString())).thenReturn(llmProviderService);
            lenient().when(llmProviderService.getLlmProviderError(any()))
                    .thenReturn(Optional.of(new ErrorMessage(503, "provider says unavailable")));
            doAnswer(invocation -> {
                Consumer<Throwable> errorHandler = invocation.getArgument(4);
                errorHandler.accept(unsupported);
                return null;
            }).when(llmProviderService).generateStream(any(), anyString(), any(), any(), any());

            // When
            chatCompletionService.createAndStreamResponse(request, workspaceId, handlers);

            // Then
            var errorCaptor = ArgumentCaptor.forClass(ErrorMessage.class);
            verify(handlers).handleError(errorCaptor.capture());
            assertThat(errorCaptor.getValue().getCode()).isEqualTo(400);
            assertThat(errorCaptor.getValue().getMessage())
                    .contains("Unsupported feature for the selected LLM provider")
                    .contains(UNSUPPORTED_FEATURE_MESSAGE);
        }

        @Test
        @DisplayName("a synchronous BadRequestException still escapes as a real HTTP status")
        void createAndStreamResponse__whenGenerateStreamThrowsBadRequest__thenPropagates() {
            // Given — LlmProviderAnthropic.generateStream calls validateRequest inline and throws this before any
            // provider I/O. Nothing upstream validates messages: ChatCompletionsResource only checks the model, and
            // ChatCompletionRequest is langchain4j's class, so @Valid contributes no constraints. Swallowing it into
            // the stream would turn a malformed request into an HTTP 200 for callers branching on status.
            var request = podamFactory.manufacturePojo(ChatCompletionRequest.class);
            var workspaceId = "test-workspace-id";
            var handlers = mock(ChunkedOutputHandlers.class);

            when(llmProviderFactory.getService(anyString(), anyString())).thenReturn(llmProviderService);
            doThrow(new BadRequestException(ChatCompletionService.ERROR_EMPTY_MESSAGES))
                    .when(llmProviderService).generateStream(any(), anyString(), any(), any(), any());

            // When & Then — createAndStreamResponse runs before Response.ok() is built, so nothing is committed yet
            // and this surfaces as a genuine 400
            assertThatThrownBy(() -> chatCompletionService.createAndStreamResponse(request, workspaceId, handlers))
                    .isExactlyInstanceOf(BadRequestException.class)
                    .hasMessageContaining(ChatCompletionService.ERROR_EMPTY_MESSAGES);

            verify(handlers, never()).handleError(any());
        }

        @Test
        @DisplayName("a synchronously thrown UnsupportedFeatureException is delivered in-stream as a code-400 ErrorMessage, leaving the HTTP response 200")
        void createAndStreamResponse__whenGenerateStreamThrowsUnsupportedFeature__thenErrorStreamed() {
            // Given — OpenAiResponses and friends run inline, so this escapes generateStream instead of reaching the
            // error callback the way VertexAI and Gemini do
            var request = podamFactory.manufacturePojo(ChatCompletionRequest.class);
            var workspaceId = "test-workspace-id";
            var handlers = mock(ChunkedOutputHandlers.class);

            when(llmProviderFactory.getService(anyString(), anyString())).thenReturn(llmProviderService);
            doThrow(new UnsupportedFeatureException(UNSUPPORTED_FEATURE_MESSAGE))
                    .when(llmProviderService).generateStream(any(), anyString(), any(), any(), any());

            // When — must not escape, so the resource still returns 200 with the stream
            chatCompletionService.createAndStreamResponse(request, workspaceId, handlers);

            // Then
            var errorCaptor = ArgumentCaptor.forClass(ErrorMessage.class);
            verify(handlers).handleError(errorCaptor.capture());
            assertThat(errorCaptor.getValue().getCode()).isEqualTo(400);
            assertThat(errorCaptor.getValue().getMessage())
                    .isEqualTo("Unsupported feature for the selected LLM provider: " + UNSUPPORTED_FEATURE_MESSAGE);
        }

        @Test
        @DisplayName("unrelated synchronous failures still propagate to the resource layer")
        void createAndStreamResponse__whenGenerateStreamThrowsUnrelated__thenPropagates() {
            // Given
            var request = podamFactory.manufacturePojo(ChatCompletionRequest.class);
            var workspaceId = "test-workspace-id";
            var handlers = mock(ChunkedOutputHandlers.class);

            when(llmProviderFactory.getService(anyString(), anyString())).thenReturn(llmProviderService);
            doThrow(new IllegalStateException("connection pool exhausted"))
                    .when(llmProviderService).generateStream(any(), anyString(), any(), any(), any());

            // When & Then — not a client error, so it keeps its existing behaviour rather than becoming a 200
            assertThatThrownBy(() -> chatCompletionService.createAndStreamResponse(request, workspaceId, handlers))
                    .isExactlyInstanceOf(IllegalStateException.class)
                    .hasMessage("connection pool exhausted");

            verify(handlers, never()).handleError(any());
        }

        @Test
        @DisplayName("unrelated runtime exceptions should still produce a 500")
        void create__whenUnrelatedException__thenStillThrowInternalServerError() {
            // Given
            var request = podamFactory.manufacturePojo(ChatCompletionRequest.class);
            var workspaceId = "test-workspace-id";

            when(llmProviderFactory.getService(anyString(), anyString())).thenReturn(llmProviderService);
            when(llmProviderService.generate(any(), anyString())).thenThrow(new RuntimeException("boom"));
            when(llmProviderService.getLlmProviderError(any())).thenReturn(Optional.empty());

            // When & Then
            assertThatThrownBy(() -> chatCompletionService.create(request, workspaceId))
                    .isExactlyInstanceOf(InternalServerErrorException.class)
                    .hasMessageContaining("Unexpected error calling LLM provider");
        }
    }

    @Nested
    @DisplayName("Provider Reported Status Fallback:")
    class ProviderReportedStatusFallback {

        /**
         * Shapes taken from production: 163 upstream-proxy 503s, 72 Anthropic billing rejections and 53 Cloudflare
         * 1015s were all reported as 500s because {@code getLlmProviderError} could not parse them — the two
         * plain-text bodies carry no JSON envelope, and the Anthropic typed exception arrives nested rather than bare.
         * The last two rows are the invariants that keep the fallback honest: an {@code HttpException} anywhere in the
         * chain outranks the typed exception wrapping it (otherwise langchain4j's
         * {@code InternalServerException(HttpException(503))} would flatten to 500), and a failure that never reached
         * HTTP carries no status to recover, so it is reported the way a gateway would: 502 when the provider couldn't
         * be reached, 504 when it didn't answer in time.
         *
         * <p>The same rows drive {@code create}, {@code scoreTrace} and the streaming handler, because the three paths
         * are only worth having if they agree on the status.
         */
        private static Stream<Arguments> providerStatusProvider() {
            return Stream.of(
                    Arguments.of(
                            "upstream proxy 503 with a plain-text body",
                            new RuntimeException(new HttpException(503, "[PROXY] service temporarily unavailable")),
                            503,
                            UNEXPECTED_ERROR_CALLING_LLM_PROVIDER),
                    Arguments.of(
                            "Anthropic billing rejection nested under a retry wrapper",
                            new NonRetriableException(new InvalidRequestException(
                                    "{\"type\":\"error\",\"error\":{\"type\":\"invalid_request_error\",\"message\":\"Your credit balance is too low to access the Anthropic API.\"}}")),
                            400,
                            UNEXPECTED_ERROR_CALLING_LLM_PROVIDER),
                    Arguments.of(
                            "Vertex AI reply cut off before writing any text",
                            new CutOffBeforeAnsweringException(VERTEX_AI_CUT_OFF),
                            400,
                            UNEXPECTED_ERROR_CALLING_LLM_PROVIDER + ": " + VERTEX_AI_CUT_OFF),
                    Arguments.of(
                            "Cloudflare rate limit with a plain-text body",
                            new RuntimeException(new HttpException(429, "error code: 1015")),
                            429,
                            UNEXPECTED_ERROR_CALLING_LLM_PROVIDER),
                    Arguments.of(
                            "bare RateLimitException with no HttpException in the chain",
                            new RateLimitException("slow down"),
                            429,
                            UNEXPECTED_ERROR_CALLING_LLM_PROVIDER),
                    Arguments.of(
                            "bare AuthenticationException",
                            new AuthenticationException("bad key"),
                            401,
                            UNEXPECTED_ERROR_CALLING_LLM_PROVIDER),
                    Arguments.of(
                            "bare TimeoutException",
                            new TimeoutException("provider timed out"),
                            504,
                            UNEXPECTED_ERROR_CALLING_LLM_PROVIDER),
                    Arguments.of(
                            "typed exception wrapping an HttpException",
                            new InternalServerException(new HttpException(503, "upstream is down")),
                            503,
                            UNEXPECTED_ERROR_CALLING_LLM_PROVIDER),
                    Arguments.of(
                            "failure that never reached HTTP",
                            new RuntimeException("Connection error", new ConnectException("Connection refused")),
                            502,
                            "%s: Service is unreachable. Please check the provider URL."
                                    .formatted(UNEXPECTED_ERROR_CALLING_LLM_PROVIDER)),
                    Arguments.of(
                            "Opik failure over a network cause, whose message stays server-side",
                            new AuthTokenException(OPIK_FAILURE,
                                    new SocketTimeoutException("Read timed out from 10.0.0.1")),
                            504,
                            "%s: %s".formatted(UNEXPECTED_ERROR_CALLING_LLM_PROVIDER, OPIK_FAILURE)),
                    Arguments.of(
                            "Opik failure over a refused connection keeps the message Opik wrote",
                            new AuthTokenException(OPIK_FAILURE, new ConnectException("Connection refused")),
                            502,
                            "%s: %s".formatted(UNEXPECTED_ERROR_CALLING_LLM_PROVIDER, OPIK_FAILURE)),
                    Arguments.of(
                            "Opik failure with a blank message adds nothing to the generic one",
                            new AuthTokenException(" ", new ConnectException("Connection refused")),
                            502,
                            UNEXPECTED_ERROR_CALLING_LLM_PROVIDER),
                    Arguments.of(
                            "status outside the error families",
                            new RuntimeException(new HttpException(302, "moved")),
                            500,
                            UNEXPECTED_ERROR_CALLING_LLM_PROVIDER),
                    Arguments.of(
                            "status outside the valid HTTP range",
                            new RuntimeException(new HttpException(0, "no response")),
                            500,
                            UNEXPECTED_ERROR_CALLING_LLM_PROVIDER));
        }

        @ParameterizedTest(name = "create: when {0}, then report status {2}")
        @MethodSource("providerStatusProvider")
        @DisplayName("An unparsed provider error keeps the status langchain4j determined")
        void create__whenProviderErrorUnparsed__thenReportProviderStatus(
                String testName, RuntimeException providerFailure, int expectedStatus, String expectedMessagePart) {
            // Given
            var request = podamFactory.manufacturePojo(ChatCompletionRequest.class);
            var workspaceId = "test-workspace-id";

            when(llmProviderFactory.getService(anyString(), anyString())).thenReturn(llmProviderService);
            when(llmProviderService.generate(any(), anyString())).thenThrow(providerFailure);
            when(llmProviderService.getLlmProviderError(any())).thenReturn(Optional.empty());

            // When
            var thrown = catchThrowable(() -> chatCompletionService.create(request, workspaceId));

            // Then
            assertThat(thrown)
                    .isInstanceOf(WebApplicationException.class)
                    .hasMessage(expectedMessagePart);
            assertThat(((WebApplicationException) thrown).getResponse().getStatus()).isEqualTo(expectedStatus);
        }

        /**
         * The statuses the subscriber must retire, spelled out as a literal and used both to partition the
         * shared rows below and to assert every retryability outcome. Deliberately NOT
         * {@link com.comet.opik.utils.HttpStatusRetryability#isPermanent}: a test that derives its
         * expectation from the predicate under test agrees with that predicate even when it is wrong, so
         * production and tests would regress together silently. That predicate's own mapping is pinned
         * against its own literals by {@code HttpStatusRetryabilityTest}, which lives beside it because it
         * is now the contract between this service and {@code BaseRedisSubscriber}.
         */
        private static final Set<Integer> PERMANENT_STATUSES = Set.of(400, 401, 402, 403, 404, 413, 422, 499);

        /** The shared rows whose status is permanent, so their scoreTrace case needs no branch. */
        private static Stream<Arguments> permanentProviderErrorCases() {
            return providerStatusProvider().filter(row -> PERMANENT_STATUSES.contains(row.get()[2]));
        }

        /** The complement, kept separate for the same reason. */
        private static Stream<Arguments> transientProviderErrorCases() {
            return providerStatusProvider().filter(row -> !PERMANENT_STATUSES.contains(row.get()[2]));
        }

        /**
         * OPIK-8240. The redaction-limit incident: Uber's gateway rejects an oversized scoring request with
         * a plain-text 400 that getLlmProviderError cannot parse (no JSON envelope, so no '{' for
         * extractErrorJson to find). scoreTrace used to answer every unparsed provider error with a blanket
         * 500, which lands outside BaseRedisSubscriber.NON_RETRYABLE_EXCEPTIONS - so a request that could
         * never succeed was replayed maxRetries times, once per pendingMessageDuration, before being
         * dropped.
         *
         * <p>The status now comes off the HttpException in the cause chain (findProviderHttpStatus) rather
         * than the unparseable body, and a permanent 4xx becomes a ClientErrorException so the subscriber
         * retires it on the first delivery.
         */
        @ParameterizedTest(name = "scoreTrace: permanent {0} -> non-retryable ClientErrorException")
        @CsvSource({
                "400, Bad Request",
                "401, Unauthorized",
                // 402 is what OpenAiCompatStatusCodes maps insufficient_quota to, so it is the permanent
                // status most likely to actually arrive; 499 is nginx's client-closed-request, which the
                // predicate classifies permanent because nothing marks it transient.
                "402, Payment Required",
                "403, Forbidden",
                "404, Not Found",
                "413, Payload Too Large",
                "422, Unprocessable Entity",
                "499, Client Closed Request",
        })
        @DisplayName("A permanent provider 4xx becomes non-retryable, so the evaluation is dropped not replayed")
        void scoreTrace__whenPermanentClientError__thenNonRetryable(int status, String label) {
            // Plain-text body, exactly like the real gateway rejection - unparseable, so the status has to
            // come from the HttpException itself.
            var providerFailure = new InvalidRequestException(
                    "error, status code: %d, status: , message: %s".formatted(status, label),
                    new HttpException(status, label));

            var thrown = whenScoreTraceFails(providerFailure, Optional.empty());

            assertNonRetryable(thrown, status);
        }

        /**
         * The other half of the split, and the reason family-level classification was not enough: 408, 425
         * and 429 are client-error-family by numbering but transient in meaning. Dropping them on the first
         * failure - which any blanket "4xx is non-retryable" rule would do - would discard an evaluation
         * over a rate limit that clears in seconds.
         */
        @ParameterizedTest(name = "scoreTrace: transient {0} -> stays retryable")
        @CsvSource({
                "408, Request Timeout",
                "425, Too Early",
                "429, Too Many Requests",
                "500, Internal Server Error",
                "502, Bad Gateway",
                "503, Service Unavailable",
        })
        @DisplayName("A transient status stays retryable, so maxRetries is still honoured")
        void scoreTrace__whenTransientStatus__thenStaysRetryable(int status, String label) {
            var thrown = whenScoreTraceFails(new RuntimeException(new HttpException(status, label)),
                    Optional.empty());

            assertRetryable(thrown, status);
        }

        /**
         * Review finding on #8162: with no status on the wire, the mapper's code must NOT decide
         * retryability -- in either direction.
         *
         * <p>An earlier revision fell back to {@code providerError.getCode()} when
         * {@code findProviderHttpStatus} came up empty. But the mappers synthesize a code when they cannot
         * parse the body ({@code CustomLlmErrorMessage} defaults to 400, {@code OpenAiErrorMessage} to
         * 500), and nothing downstream can tell a genuinely parsed 400 from that default. So any
         * unparseable failure of a CustomLlm provider -- a connection reset, a proxy hiccup, a truncated
         * body -- was classified permanent and dropped on its first delivery. Silent loss of an evaluation
         * that a retry might well have completed.
         *
         * <p>The asymmetry settles it: needlessly retrying a genuinely permanent error wastes at most
         * {@code maxRetries} attempts, whereas dropping an unknown failure loses it forever. So <b>every</b>
         * mapper-only status is now retryable, 400 included. The permanent classification requires a real
         * wire status, which the cases above and below supply via {@code HttpException}.
         */
        @ParameterizedTest(name = "scoreTrace: mapper-only {0}, no wire status -> stays retryable")
        @CsvSource({"400", "401", "403", "408", "429", "500", "503"})
        @DisplayName("Without a wire status the mapper's code never makes a failure permanent")
        void scoreTrace__whenNoWireStatus__thenStaysRetryableWhateverTheMapperSays(int mappedStatus) {
            var thrown = whenScoreTraceFails(new RuntimeException("no HTTP status in this chain"),
                    Optional.of(new ErrorMessage(mappedStatus, "provider body says " + mappedStatus)));

            assertRetryable(thrown);
        }

        static Stream<Arguments> unansweredCalls() {
            return Stream.of(
                    Arguments.of("connection refused", new ConnectException("Connection refused"), 502),
                    Arguments.of("unknown host", new UnknownHostException("provider.invalid"), 502),
                    Arguments.of("unresolved address", new UnresolvedAddressException(), 502),
                    Arguments.of("no route to host", new NoRouteToHostException("No route to host"), 502),
                    Arguments.of("closed channel", new ClosedChannelException(), 502),
                    Arguments.of("read timeout", new SocketTimeoutException("Read timed out"), 504),
                    Arguments.of("call timeout", new InterruptedIOException("timeout"), 504),
                    Arguments.of("http timeout", new HttpTimeoutException("request timed out"), 504),
                    Arguments.of("host refused by the destination guard",
                            new RefusedHostException("refused"), 500),
                    Arguments.of("anything else", new IllegalStateException("unexpected"), 500));
        }

        @ParameterizedTest(name = "scoreTrace: {0} -> {2}")
        @MethodSource("unansweredCalls")
        @DisplayName("A provider that couldn't be reached or didn't answer is reported the way a gateway would")
        void scoreTrace__whenTheProviderDoesNotAnswer__thenReportsTheGatewayStatus(String description,
                Throwable cause, int expectedStatus) {
            var thrown = whenScoreTraceFails(new RuntimeException("provider call failed", cause), Optional.empty());

            assertRetryable(thrown, expectedStatus);
        }

        /**
         * Review finding from baz on this PR: {@code scoreTrace} reads only the wire status, while
         * {@code create()} and the streaming handler prefer {@code getLlmProviderError}, so one failure can
         * be reported with two different statuses. The divergence is real and deliberate, and it is pinned
         * here rather than left to be rediscovered.
         *
         * <p>Unifying on the mapper is precisely what the classification PR removed. The mappers synthesize
         * a status when they cannot parse a body ({@code CustomLlmErrorMessage} defaults to 400,
         * {@code OpenAiErrorMessage} to 500) and nothing downstream can tell that from a genuinely parsed
         * 400, so every unparseable CustomLlm failure would be retired on its first delivery and the
         * evaluation lost. Unifying the other way — making {@code create()} ignore a body it did parse —
         * would change the status HTTP callers already depend on, and buy this path nothing.
         *
         * <p>They diverge because they answer different questions. {@code create()} reports to a caller who
         * reads the response, so the most specific reading of the body should win. {@code scoreTrace}
         * decides whether a queued evaluation is redelivered or discarded, and only what the provider
         * literally put on the wire is trustworthy enough to discard work.
         */
        @Test
        @DisplayName("A mapper status disagreeing with the wire binds create(), never scoreTrace")
        void whenMapperStatusDisagreesWithWire__thenCreateFollowsMapperAndScoreTraceFollowsWire() {
            // The body parses to a permanent 401; the exception chain says transient 429.
            var mapperReports401 = Optional.of(new ErrorMessage(401, "mapper parsed an auth failure"));

            // create(): the parsed body wins, so the HTTP caller is told 401.
            var request = podamFactory.manufacturePojo(ChatCompletionRequest.class);
            when(llmProviderFactory.getService(anyString(), anyString())).thenReturn(llmProviderService);
            when(llmProviderService.generate(any(), anyString())).thenThrow(new RateLimitException("slow down"));
            when(llmProviderService.getLlmProviderError(any())).thenReturn(mapperReports401);

            var fromCreate = catchThrowable(() -> chatCompletionService.create(request, "test-workspace-id"));

            assertThat(fromCreate).isExactlyInstanceOf(ClientErrorException.class);
            assertThat(((WebApplicationException) fromCreate).getResponse().getStatus())
                    .as("create() answers a caller who reads the body, so the parsed status wins")
                    .isEqualTo(401);

            // scoreTrace: same failure, same mapper verdict, and the wire status still decides.
            var fromScoreTrace = whenScoreTraceFails(new RateLimitException("slow down"), mapperReports401);

            assertRetryable(fromScoreTrace, 429);
        }

        /**
         * The out-of-credits path, which is the one 429 that reaches here carrying no wire status at all.
         * {@code QuotaAwareHttpClient} rethrows {@link NonRetriableException} with the response body as its
         * <b>message and deliberately no cause</b>, so langchain4j's {@code ExceptionMapper.findRoot()}
         * cannot unwrap to the {@code HttpException} and re-map the 429 back to a retryable
         * {@code RateLimitException}. {@code findProviderHttpStatus} pays the same price: no
         * {@code HttpException} anywhere in the chain, and a bare {@code NonRetriableException} has no
         * canonical status either, so the classification falls through to retryable.
         *
         * <p>Asserted as the deliberate contract, not as an oversight. It follows the asymmetry the cases
         * above pin -- an absent status stays retryable, because needlessly retrying costs at most
         * {@code maxRetries} attempts whereas dropping an unknown failure loses the evaluation for good --
         * and the waste is bounded: {@code NonRetriableException} already stops langchain4j's inner retry
         * and Opik's outer {@code withRetry} on the first attempt, so an exhausted key costs one provider
         * call per redelivery rather than an error storm.
         *
         * <p>Retiring it on the first delivery instead would mean carrying the status on a dedicated
         * exception type that {@code canonicalStatusOf} recognises, since the mapper's 402 must keep being
         * ignored here. That is a production change on the OpenAI client, out of scope for this PR.
         */
        @Test
        @DisplayName("An out-of-credits 429 carries no wire status, so it stays retryable by design")
        void scoreTrace__whenInsufficientQuotaCarriesNoWireStatus__thenStaysRetryable() {
            // Byte-for-byte the exception QuotaAwareHttpClient raises: body as message, no cause.
            var providerFailure = new NonRetriableException(
                    "{\"error\":{\"message\":\"You exceeded your current quota\",\"type\":\"insufficient_quota\"}}");

            // The mapper's 402 is supplied precisely to prove it is not consulted on this path.
            var thrown = whenScoreTraceFails(providerFailure,
                    Optional.of(new ErrorMessage(402, "insufficient_quota")));

            assertRetryable(thrown);
            assertThat(thrown)
                    .as("the provider failure is kept as the cause, redacted, and its body is neither")
                    .hasMessage(UNEXPECTED_ERROR_CALLING_LLM_PROVIDER)
                    .cause()
                    .hasMessage(NonRetriableException.class.getName())
                    .hasNoCause();
        }

        /**
         * Regression for the precedence bug caught in review of OPIK-8240.
         *
         * <p>The provider mappers synthesize a status when they cannot read one off the body:
         * {@code CustomLlmErrorMessage} defaults to 400, {@code OpenAiErrorMessage} to 500. If a synthetic
         * value outranks the code the provider actually put on the wire, retryability is decided from a
         * number nobody sent. This is the damaging direction: a transient provider outage hidden behind
         * CustomLlm's synthetic 400 would be classified permanent and dropped on its first delivery.
         */
        @ParameterizedTest(name = "transient wire {0} behind synthetic {1} -> stays retryable")
        @CsvSource({
                "503, 400",
                "429, 400",
        })
        @DisplayName("A transient status on the wire outranks a synthetic permanent mapper fallback")
        void scoreTrace__whenTransientWireStatusBehindSyntheticPermanent__thenStaysRetryable(
                int wireStatus, int syntheticStatus) {
            var providerFailure = new RuntimeException(new HttpException(wireStatus, "upstream said " + wireStatus));

            var thrown = whenScoreTraceFails(providerFailure,
                    Optional.of(new ErrorMessage(syntheticStatus, "synthetic mapper fallback")));

            assertRetryable(thrown, wireStatus);
        }

        /** The harmless direction of the same precedence rule, kept so the rule is pinned both ways. */
        @ParameterizedTest(name = "permanent wire {0} behind synthetic {1} -> stays non-retryable")
        @CsvSource({
                "400, 500",
                "403, 500",
        })
        @DisplayName("A permanent status on the wire outranks a synthetic transient mapper fallback")
        void scoreTrace__whenPermanentWireStatusBehindSyntheticTransient__thenStaysNonRetryable(
                int wireStatus, int syntheticStatus) {
            var providerFailure = new RuntimeException(new HttpException(wireStatus, "upstream said " + wireStatus));

            var thrown = whenScoreTraceFails(providerFailure,
                    Optional.of(new ErrorMessage(syntheticStatus, "synthetic mapper fallback")));

            assertNonRetryable(thrown, wireStatus);
        }

        /**
         * The shared production-shaped rows, run through scoreTrace. Split into a permanent and a transient
         * case rather than one case that branches: scoreTrace has no JAX-RS caller, so the thrown TYPE is
         * read for retryability rather than as an HTTP status, and each category deserves an assertion that
         * says which one it belongs to. Before OPIK-8240 this path answered every failure with a blanket
         * 500, which kept transient 408/429 retryable (correct) but also replayed permanent 400/401
         * failures that could never succeed (the redaction-limit incident).
         */
        @ParameterizedTest(name = "scoreTrace: when {0}, then non-retryable {2}")
        @MethodSource("permanentProviderErrorCases")
        @DisplayName("Online scoring drops a permanent provider status instead of replaying it")
        void scoreTrace__whenPermanentProviderErrorUnparsed__thenNonRetryable(
                String testName, RuntimeException providerFailure, int expectedStatus, String expectedMessagePart) {
            var thrown = whenScoreTraceFails(providerFailure, Optional.empty());

            assertThat(thrown).hasMessage(expectedMessagePart);
            assertNonRetryable(thrown, expectedStatus);
        }

        @ParameterizedTest(name = "scoreTrace: when {0}, then retryable as {2}")
        @MethodSource("transientProviderErrorCases")
        @DisplayName("Online scoring keeps a transient provider status retryable, honouring maxRetries")
        void scoreTrace__whenTransientProviderErrorUnparsed__thenRetryable(
                String testName, RuntimeException providerFailure, int expectedStatus, String expectedMessagePart) {
            var thrown = whenScoreTraceFails(providerFailure, Optional.empty());

            assertThat(thrown).hasMessage(expectedMessagePart);
            assertRetryable(thrown, expectedStatus);
        }

        /**
         * Review finding: these hard-coded {@code maxAttempts} to 3, so they only ever exercised four
         * executions and never the boundaries. They are now parameterised over the budget itself, because the
         * relationship being asserted is langchain4j's {@code maxRetries + 1} contract — and {@code 0} is
         * where an off-by-one would show, since a zero-retry budget must still make the initial call.
         *
         * <p>Both drive a raw {@code HttpException}, which is NOT a {@code NonRetriableException}, so only
         * the status classification can stop the retry — an {@code InvalidRequestException} would be stopped
         * by langchain4j regardless and would not exercise this path at all.
         *
         * <p>Status coverage is not duplicated here; which statuses are permanent is pinned by
         * {@code scoreTrace__whenPermanentClientError__thenNonRetryable} and its transient counterpart. These
         * use one representative of each and vary only the budget.
         */
        @ParameterizedTest(name = "maxRetries={0}: a permanent status is attempted once")
        @ValueSource(ints = {0, 1, 2, 3})
        @DisplayName("A permanent wire status is attempted exactly once, whatever the retry budget")
        void scoreTrace__whenPermanentStatus__thenAttemptedOnceWhateverTheBudget(int maxRetries) {
            var thrown = scoreTraceWithBudget(maxRetries,
                    new RuntimeException(new HttpException(400, "Bad Request")));

            assertNonRetryable(thrown, 400);
            verify(chatModel, times(1)).chat(any(ChatRequest.class));
        }

        @ParameterizedTest(name = "maxRetries={0}: a transient status is attempted {1} times")
        @CsvSource({"0, 1", "1, 2", "2, 3"})
        @DisplayName("A transient wire status consumes the whole budget: maxRetries + 1 attempts")
        void scoreTrace__whenTransientStatus__thenConsumesTheWholeBudget(int maxRetries, int expectedAttempts) {
            var thrown = scoreTraceWithBudget(maxRetries,
                    new RuntimeException(new HttpException(429, "Too Many Requests")));

            assertRetryable(thrown);
            verify(chatModel, times(expectedAttempts)).chat(any(ChatRequest.class));
        }

        private static Stream<Arguments> wrappedNonRetriableFailures() {
            return Stream.of(
                    arguments("behind a transport failure", new RuntimeException(new NonRetriableException(
                            UUID.randomUUID().toString(), new SocketException(UUID.randomUUID().toString())))),
                    arguments("behind a transient wire status", new RuntimeException(new NonRetriableException(
                            UUID.randomUUID().toString(), new HttpException(503, UUID.randomUUID().toString())))));
        }

        /**
         * No provider path wraps a {@code NonRetriableException} today, so this drives the shape directly: the
         * classification walks the chain, so a wrapper can't hide it behind a retriable signal deeper down.
         */
        @ParameterizedTest(name = "a wrapped NonRetriableException {0} is attempted once")
        @MethodSource("wrappedNonRetriableFailures")
        @DisplayName("A wrapped NonRetriableException does not consume the in-process retry budget")
        void scoreTrace__whenWrappedNonRetriable__thenAttemptedOnce(String label, RuntimeException providerFailure) {
            scoreTraceWithBudget(2, providerFailure);

            verify(chatModel, times(1)).chat(any(ChatRequest.class));
        }

        /**
         * Drives scoreTrace against a service built with the given retry budget. Shared so the three budget
         * cases do not each repeat the construction, which is what let them drift to a single hard-coded value.
         */
        private Throwable scoreTraceWithBudget(int maxRetries, RuntimeException providerFailure) {
            when(llmProviderClientConfig.getMaxAttempts()).thenReturn(maxRetries);
            var retryingService = new ChatCompletionService(llmProviderClientConfig, llmProviderFactory,
                    new ParamResolver(llmProviderFactory, bundledRegistry()), providerErrorMessageValidator,
                    mock(FreeModelLimiter.class));
            var chatRequest = ChatRequest.builder().messages(UserMessage.from("score this")).build();
            var modelParameters = podamFactory.manufacturePojo(LlmAsJudgeModelParameters.class);

            when(llmProviderFactory.getLanguageModel(anyString(), any())).thenReturn(chatModel);
            when(chatModel.chat(any(ChatRequest.class))).thenThrow(providerFailure);
            lenient().when(llmProviderFactory.getService(anyString(), anyString()))
                    .thenReturn(llmProviderService);
            lenient().when(llmProviderService.getLlmProviderError(any())).thenReturn(Optional.empty());

            return catchThrowable(() -> retryingService.scoreTrace(chatRequest, modelParameters, "workspace"));
        }

        /**
         * The Vertex AI SDK raises its own {@code ApiException} carrying the status it was sent, which langchain4j
         * wraps in the typed exception for that status. The wrapper alone would collapse every 5xx into a flat 500,
         * so the status is read from the SDK's exception, as from an {@code HttpException}.
         */
        @ParameterizedTest(name = "Vertex AI {0} -> non-retryable")
        @CsvSource({"400", "401", "403", "404", "422"})
        @DisplayName("A permanent Vertex AI failure is retired on the first delivery")
        void scoreTrace__whenPermanentVertexAiStatus__thenNonRetryable(int status) {
            var thrown = whenScoreTraceFails(vertexAiFailure(status), Optional.empty());

            assertNonRetryable(thrown, status);
        }

        @ParameterizedTest(name = "Vertex AI {0} -> retryable, status preserved")
        @CsvSource({"408", "429", "500", "503", "504"})
        @DisplayName("A transient Vertex AI failure keeps its status and stays retryable")
        void scoreTrace__whenTransientVertexAiStatus__thenRetryable(int status) {
            var thrown = whenScoreTraceFails(vertexAiFailure(status), Optional.empty());

            assertRetryable(thrown, status);
        }

        @Test
        @DisplayName("A permanent Vertex AI failure does not consume the in-process retry budget")
        void scoreTrace__whenPermanentVertexAiStatus__thenNotRetriedInProcess() {
            var thrown = scoreTraceWithBudget(2, vertexAiFailure(400));

            assertNonRetryable(thrown, 400);
            verify(chatModel, times(1)).chat(any(ChatRequest.class));
        }

        /**
         * Google's token endpoint refusing the service-account key surfaces from the Vertex AI SDK as an I/O failure
         * wrapping google-auth's {@code GoogleAuthException}, whose constructors are package-private, around the
         * endpoint's {@code HttpResponseException}. Its status is what classifies it, not the I/O failure around it.
         */
        @Test
        @DisplayName("A Vertex AI key the token endpoint rejects is neither retried in-process nor redelivered")
        void scoreTrace__whenVertexAiKeyRejected__thenNonRetryable() {
            var rejection = new HttpResponseException.Builder(400, "Bad Request", new HttpHeaders())
                    .setContent("{\"error\": \"invalid_grant\"}")
                    .build();

            var thrown = scoreTraceWithBudget(2, new GenAiIOException("Failed to refresh the credentials", rejection));

            assertNonRetryable(thrown, 400);
            verify(chatModel, times(1)).chat(any(ChatRequest.class));
        }

        @ParameterizedTest(name = "token endpoint {0} -> retryable, retried in-process")
        @CsvSource({"408", "429", "500", "503", "504"})
        @DisplayName("A transient Vertex AI token-endpoint failure keeps its status and is retried")
        void scoreTrace__whenVertexAiTokenEndpointTransient__thenRetried(int status) {
            var failure = new HttpResponseException.Builder(status, "STATUS", new HttpHeaders()).build();

            var thrown = scoreTraceWithBudget(2, new GenAiIOException("Failed to refresh the credentials", failure));

            assertRetryable(thrown, status);
            verify(chatModel, times(3)).chat(any(ChatRequest.class));
        }

        @Test
        @DisplayName("A transient Vertex AI failure is still retried in-process")
        void scoreTrace__whenTransientVertexAiStatus__thenStillRetriedInProcess() {
            var thrown = scoreTraceWithBudget(2, vertexAiFailure(503));

            assertRetryable(thrown);
            verify(chatModel, times(3)).chat(any(ChatRequest.class));
        }

        /**
         * Review finding, and my earlier refutation of it was wrong. I checked
         * {@code OpenAILlmServiceProvider.getLanguageModel} — which unconditionally calls
         * {@code newOpenAiChatLanguageModel} — and concluded the Responses SDK was unreachable from
         * scoreTrace. It isn't: that generator method itself switches on the pipeline mode and returns
         * {@code OpenAiOfficialResponsesChatModel} for {@code RESPONSES_API}, which is backed by openai-java
         * and raises {@code OpenAIServiceException}. That carries a real wire status but is neither an
         * {@code HttpException} nor a langchain4j typed exception, so a permanent 400 was falling through to
         * the retryable 500 and being replayed to exhaustion.
         */
        @ParameterizedTest(name = "Responses SDK {0} -> non-retryable")
        @CsvSource({"400", "403", "404", "422"})
        @DisplayName("A permanent OpenAI Responses failure is retired on the first delivery")
        void scoreTrace__whenPermanentResponsesSdkStatus__thenNonRetryable(int status) {
            var thrown = whenScoreTraceFails(new RuntimeException(responsesException(status)), Optional.empty());

            assertNonRetryable(thrown, status);
        }

        @ParameterizedTest(name = "Responses SDK {0} -> retryable, status preserved")
        @CsvSource({"408", "429", "500", "503"})
        @DisplayName("A transient OpenAI Responses failure keeps its status and stays retryable")
        void scoreTrace__whenTransientResponsesSdkStatus__thenRetryable(int status) {
            var thrown = whenScoreTraceFails(new RuntimeException(responsesException(status)), Optional.empty());

            assertRetryable(thrown, status);
        }

        /**
         * Review finding. {@code findProviderHttpStatus} filtered to error statuses only once, on the winner,
         * so a non-error {@code HttpException} anywhere in the chain satisfied {@code findFirst}, suppressed
         * the typed fallback, and was then discarded — leaving no status at all. For the OpenAI Responses SDK
         * that fallback is the only source of status, so a permanent 400 silently became a retryable 500 and
         * was replayed to exhaustion. The filter now runs at each stage.
         */
        @Test
        @DisplayName("A non-error status in the chain must not mask an OpenAI Responses status")
        void scoreTrace__whenNonErrorHttpExceptionPrecedesResponsesStatus__thenRealStatusWins() {
            var responses = responsesException(400, new HttpException(302, "not an error"));

            var thrown = whenScoreTraceFails(new RuntimeException(responses), Optional.empty());

            assertNonRetryable(thrown, 400);
        }

        /** Minimal stand-in for the openai-java SDK's exception: only {@code statusCode()} is consulted. */
        private static OpenAIServiceException responsesException(int status) {
            return responsesException(status, null);
        }

        private static OpenAIServiceException responsesException(int status, Throwable cause) {
            return new OpenAIServiceException("responses api failed with " + status, cause) {
                @Override
                public int statusCode() {
                    return status;
                }

                @Override
                public com.openai.core.http.Headers headers() {
                    return com.openai.core.http.Headers.builder().build();
                }

                @Override
                public com.openai.core.JsonValue body() {
                    return com.openai.core.JsonValue.from(null);
                }

                @Override
                public Optional<String> code() {
                    return Optional.empty();
                }

                @Override
                public Optional<String> param() {
                    return Optional.empty();
                }

                @Override
                public Optional<String> type() {
                    return Optional.empty();
                }
            };
        }

        /** What the Vertex AI chat model throws for {@code status}: the SDK's exception, mapped by langchain4j. */
        private static RuntimeException vertexAiFailure(int status) {
            var apiException = status >= 500
                    ? new ServerException(status, "STATUS", "vertex ai failed with " + status)
                    : new ClientException(status, "STATUS", "vertex ai failed with " + status);
            return VertexAiExceptionMapper.INSTANCE.map(apiException);
        }

        /** The mapping langchain4j-google-genai applies, whose own mapper is package-private. */
        private static final class VertexAiExceptionMapper extends ExceptionMapper.DefaultExceptionMapper {
            private static final VertexAiExceptionMapper INSTANCE = new VertexAiExceptionMapper();

            RuntimeException map(ApiException apiException) {
                return mapHttpStatusCode(apiException, apiException.code());
            }
        }

        /** Drives scoreTrace to failure and returns what it threw. */
        private Throwable whenScoreTraceFails(RuntimeException providerFailure,
                Optional<ErrorMessage> mappedProviderError) {
            var chatRequest = ChatRequest.builder()
                    .messages(UserMessage.from(podamFactory.manufacturePojo(String.class)))
                    .build();
            var modelParameters = podamFactory.manufacturePojo(LlmAsJudgeModelParameters.class);
            var workspaceId = podamFactory.manufacturePojo(String.class);

            when(llmProviderFactory.getLanguageModel(anyString(), any())).thenReturn(chatModel);
            when(chatModel.chat(any(ChatRequest.class))).thenThrow(providerFailure);
            // scoreTrace no longer consults the provider mapper -- retryability comes from the wire status
            // alone. Kept lenient rather than deleted so these stay regression guards: if the mapper is ever
            // wired back in, the precedence cases below fail instead of silently passing.
            lenient().when(llmProviderFactory.getService(anyString(), anyString()))
                    .thenReturn(llmProviderService);
            lenient().when(llmProviderService.getLlmProviderError(any())).thenReturn(mappedProviderError);

            return catchThrowable(
                    () -> chatCompletionService.scoreTrace(chatRequest, modelParameters, workspaceId));
        }

        private void assertNonRetryable(Throwable thrown, int expectedStatus) {
            assertThat(PERMANENT_STATUSES)
                    .as("test-case error: %d is not one of the statuses this assertion is for", expectedStatus)
                    .contains(expectedStatus);
            assertThat(thrown)
                    .as("a permanent status must arrive as ClientErrorException, which the subscriber retires")
                    .isExactlyInstanceOf(ClientErrorException.class);
            assertThat(((WebApplicationException) thrown).getResponse().getStatus()).isEqualTo(expectedStatus);
        }

        /**
         * For a failure that carried a real wire status: the status must be reported verbatim, not
         * flattened. Without this, reintroducing the blanket-500 workaround would pass every retryability
         * assertion — a 500 is retryable too, so "not permanent" alone cannot see the lie.
         */
        private void assertRetryable(Throwable thrown, int expectedStatus) {
            assertRetryable(thrown);
            assertThat(((WebApplicationException) thrown).getResponse().getStatus())
                    .as("a transient provider status must reach the subscriber verbatim, not as a blanket 500")
                    .isEqualTo(expectedStatus);
        }

        /**
         * Retryable is asserted against the literal permanent set, not the production predicate, so a
         * regression in {@code HttpStatusRetryability} cannot make these tests agree with broken behaviour.
         */
        private void assertRetryable(Throwable thrown) {
            assertThat(thrown).isInstanceOf(WebApplicationException.class);
            var status = ((WebApplicationException) thrown).getResponse().getStatus();
            // Exact, not just assignable: scoreTrace raises only these two, and asserting
            // ServerErrorException exactly is what fails if the blanket InternalServerErrorException(500)
            // workaround is ever reintroduced -- it is a subclass, so isInstanceOf would still pass.
            assertThat(thrown)
                    .as("status %d must arrive as the type its family implies", status)
                    .isExactlyInstanceOf(familyOf(status) == Response.Status.Family.CLIENT_ERROR
                            ? ClientErrorException.class
                            : ServerErrorException.class);
            assertThat(PERMANENT_STATUSES)
                    .as("status %d must stay retryable so the subscriber redelivers it", status)
                    .doesNotContain(status);
        }

        @ParameterizedTest(name = "streaming: when {0}, then stream status {2}")
        @MethodSource("providerStatusProvider")
        @DisplayName("Streaming delivers the provider status in-stream instead of a code-500 ErrorMessage")
        void createAndStreamResponse__whenProviderErrorUnparsed__thenStreamProviderStatus(
                String testName, RuntimeException providerFailure, int expectedStatus, String expectedMessagePart) {
            // Given
            var request = podamFactory.manufacturePojo(ChatCompletionRequest.class);
            var workspaceId = "test-workspace-id";
            var handlers = mock(ChunkedOutputHandlers.class);

            when(llmProviderFactory.getService(anyString(), anyString())).thenReturn(llmProviderService);
            when(llmProviderService.getLlmProviderError(any())).thenReturn(Optional.empty());
            doAnswer(invocation -> {
                Consumer<Throwable> errorHandler = invocation.getArgument(4);
                errorHandler.accept(providerFailure);
                return null;
            }).when(llmProviderService).generateStream(any(), anyString(), any(), any(), any());

            // When — the streaming contract is HTTP 200 with the error delivered in-stream, so recovering the status
            // must change the ErrorMessage code only: nothing may escape here, or the playground would get an HTTP
            // status where it expects a stream
            assertThatCode(() -> chatCompletionService.createAndStreamResponse(request, workspaceId, handlers))
                    .doesNotThrowAnyException();

            // Then
            var errorCaptor = ArgumentCaptor.forClass(ErrorMessage.class);
            verify(handlers).handleError(errorCaptor.capture());
            var actualError = errorCaptor.getValue();
            assertThat(actualError.getCode()).isEqualTo(expectedStatus);
            assertThat(actualError.getMessage()).isEqualTo(expectedMessagePart);
        }

        @Test
        @DisplayName("a parsed provider envelope still wins, so existing classification is untouched")
        void create__whenProviderErrorParsed__thenEnvelopeStatusWins() {
            // Given — the envelope says 401 while the chain would yield 429; the parsed envelope is the more specific
            // provider verdict and must not be second-guessed by the fallback
            var request = podamFactory.manufacturePojo(ChatCompletionRequest.class);
            var workspaceId = "test-workspace-id";

            when(llmProviderFactory.getService(anyString(), anyString())).thenReturn(llmProviderService);
            when(llmProviderService.generate(any(), anyString())).thenThrow(new RateLimitException("slow down"));
            when(llmProviderService.getLlmProviderError(any()))
                    .thenReturn(Optional.of(new ErrorMessage(401, "Invalid API key")));

            // When
            var thrown = catchThrowable(() -> chatCompletionService.create(request, workspaceId));

            // Then
            assertThat(thrown).hasMessageContaining("Invalid API key");
            assertThat(((WebApplicationException) thrown).getResponse().getStatus()).isEqualTo(401);
        }
    }

    @Nested
    @DisplayName("Error Message Construction:")
    class ErrorMessageConstruction {

        private static Stream<Arguments> exactErrorMessageProvider() {
            return Stream.of(
                    Arguments.of(
                            "ConnectException with 'Connection refused'",
                            new ConnectException("Connection refused"),
                            "Unexpected error calling LLM provider: Service is unreachable. Please check the provider URL."),
                    Arguments.of(
                            "ClosedChannelException",
                            new ClosedChannelException(),
                            "Unexpected error calling LLM provider: Service is unreachable. Please check the provider URL."));
        }

        @ParameterizedTest(name = "when {0}, then return exact error message")
        @MethodSource("exactErrorMessageProvider")
        @DisplayName("Specific exceptions should produce exact error messages")
        void buildDetailedErrorMessage__whenSpecificException__thenReturnExactMessage(
                String testName, Exception causeException, String expectedMessage) {
            // Given
            var request = podamFactory.manufacturePojo(ChatCompletionRequest.class);
            var workspaceId = "test-workspace-id";
            var runtimeException = new RuntimeException("Error", causeException);

            when(llmProviderFactory.getService(anyString(), anyString())).thenReturn(llmProviderService);
            when(llmProviderService.generate(any(), anyString())).thenThrow(runtimeException);
            when(llmProviderService.getLlmProviderError(any())).thenReturn(Optional.empty());

            // When & Then
            // Every row is a provider that couldn't be reached, which a gateway reports as a 502
            assertThatThrownBy(() -> chatCompletionService.create(request, workspaceId))
                    .isExactlyInstanceOf(ServerErrorException.class)
                    .hasMessage(expectedMessage)
                    .satisfies(thrown -> assertThat(((WebApplicationException) thrown).getResponse().getStatus())
                            .isEqualTo(502));
        }

        @Test
        @DisplayName("when ConnectException with a custom message, then return the fixed message without it")
        void buildDetailedErrorMessage__whenConnectExceptionWithCustomMessage__thenOmitCustomMessage() {
            // Given
            var request = podamFactory.manufacturePojo(ChatCompletionRequest.class);
            var workspaceId = "test-workspace-id";
            var customMessage = "Connection to host:8080 failed";
            var connectException = new ConnectException(customMessage);
            var runtimeException = new RuntimeException("Connection error", connectException);

            when(llmProviderFactory.getService(anyString(), anyString())).thenReturn(llmProviderService);
            when(llmProviderService.generate(any(), anyString())).thenThrow(runtimeException);
            when(llmProviderService.getLlmProviderError(any())).thenReturn(Optional.empty());

            // When & Then
            assertThatThrownBy(() -> chatCompletionService.create(request, workspaceId))
                    .isExactlyInstanceOf(ServerErrorException.class)
                    .hasMessage("%s: Service is unreachable. Please check the provider URL."
                            .formatted(UNEXPECTED_ERROR_CALLING_LLM_PROVIDER));
        }
    }

    @Nested
    @DisplayName("OpenAI reasoning models:")
    class OpenAiReasoningModels {

        private static final String WORKSPACE_ID = "test-workspace-id";

        private ChatCompletionRequest requestWithSamplingParams(String model) {
            return ChatCompletionRequest.builder()
                    .model(model)
                    .addUserMessage("ping")
                    .temperature(0.7)
                    .topP(0.9)
                    .frequencyPenalty(0.5)
                    .presencePenalty(0.4)
                    .maxCompletionTokens(100)
                    .seed(7)
                    .build();
        }

        private static Optional<ModelParams> openAiParams(boolean reasoning) {
            if (!reasoning) {
                return Optional.of(ModelParams.builder().build());
            }
            var refused = new ModelParams.NumberParam(false, null, null, null);
            return Optional.of(ModelParams.builder()
                    .temperature(refused).topP(refused).frequencyPenalty(refused).presencePenalty(refused).build());
        }

        private ChatCompletionRequest requestSentByCreate(String model, boolean reasoning) {
            when(llmProviderFactory.catalogParams(model)).thenReturn(openAiParams(reasoning));
            when(llmProviderFactory.getService(WORKSPACE_ID, model)).thenReturn(llmProviderService);
            var captor = ArgumentCaptor.forClass(ChatCompletionRequest.class);
            when(llmProviderService.generate(captor.capture(), anyString()))
                    .thenReturn(podamFactory.manufacturePojo(ChatCompletionResponse.class));

            chatCompletionService.create(requestWithSamplingParams(model), WORKSPACE_ID);

            return captor.getValue();
        }

        @Test
        @DisplayName("create: a reasoning model reaches the provider without sampling params or penalties")
        void create__whenReasoningModel__thenDropSamplingParamsAndPenalties() {
            var sent = requestSentByCreate("gpt-5-mini", true);

            assertThat(sent.temperature()).isNull();
            assertThat(sent.topP()).isNull();
            assertThat(sent.frequencyPenalty()).isNull();
            assertThat(sent.presencePenalty()).isNull();
            assertThat(sent.maxCompletionTokens()).isEqualTo(100);
            assertThat(sent.seed()).isEqualTo(7);
        }

        @Test
        @DisplayName("create: any other model keeps every param")
        void create__whenNotReasoningModel__thenKeepParams() {
            var sent = requestSentByCreate("gpt-4o", false);

            assertThat(sent.temperature()).isEqualTo(0.7);
            assertThat(sent.topP()).isEqualTo(0.9);
            assertThat(sent.frequencyPenalty()).isEqualTo(0.5);
            assertThat(sent.presencePenalty()).isEqualTo(0.4);
        }

        @Test
        @DisplayName("createAndStreamResponse: a reasoning model reaches the provider without sampling params or penalties")
        void stream__whenReasoningModel__thenDropSamplingParamsAndPenalties() {
            var model = "o3";
            when(llmProviderFactory.catalogParams(model)).thenReturn(openAiParams(true));
            when(llmProviderFactory.getService(WORKSPACE_ID, model)).thenReturn(llmProviderService);
            var captor = ArgumentCaptor.forClass(ChatCompletionRequest.class);

            chatCompletionService.createAndStreamResponse(requestWithSamplingParams(model), WORKSPACE_ID,
                    mock(ChunkedOutputHandlers.class));

            verify(llmProviderService).generateStream(captor.capture(), anyString(), any(), any(), any());
            var sent = captor.getValue();
            assertThat(sent.temperature()).isNull();
            assertThat(sent.topP()).isNull();
            assertThat(sent.frequencyPenalty()).isNull();
            assertThat(sent.presencePenalty()).isNull();
        }

        private LlmAsJudgeModelParameters judgeParametersSentByScoreTrace(String model, boolean reasoning) {
            when(llmProviderFactory.catalogParams(model)).thenReturn(openAiParams(reasoning));
            var captor = ArgumentCaptor.forClass(LlmAsJudgeModelParameters.class);
            when(llmProviderFactory.getLanguageModel(anyString(), captor.capture())).thenReturn(chatModel);
            when(chatModel.chat(any(ChatRequest.class))).thenReturn(mock(ChatResponse.class));
            var modelParameters = LlmAsJudgeModelParameters.builder().name(model).temperature(0.0).seed(3).build();

            chatCompletionService.scoreTrace(ChatRequest.builder().messages(UserMessage.from("score this")).build(),
                    modelParameters, WORKSPACE_ID);

            return captor.getValue();
        }

        @Test
        @DisplayName("scoreTrace: a judge rule saved with a temperature does not send it to a reasoning model")
        void scoreTrace__whenReasoningModel__thenDropTemperature() {
            var sent = judgeParametersSentByScoreTrace("gpt-5-nano", true);

            assertThat(sent.temperature()).isNull();
            assertThat(sent.seed()).isEqualTo(3);
            assertThat(sent.name()).isEqualTo("gpt-5-nano");
        }

        @Test
        @DisplayName("scoreTrace: any other model keeps the rule's temperature")
        void scoreTrace__whenNotReasoningModel__thenKeepTemperature() {
            var sent = judgeParametersSentByScoreTrace("gpt-4o-mini", false);

            assertThat(sent.temperature()).isEqualTo(0.0);
        }
    }

    @Nested
    @DisplayName("OpenAI Responses route:")
    class OpenAiResponsesRoute {

        private static final String WORKSPACE_ID = UUID.randomUUID().toString();
        private static final String MODEL = "gpt-4.1";

        private final ChatCompletionRequest requestWithEverySetting = ChatCompletionRequest.builder()
                .from(podamFactory.manufacturePojo(ChatCompletionRequest.class))
                .model(MODEL)
                .temperature(0.7)
                .topP(0.9)
                .frequencyPenalty(0.5)
                .presencePenalty(0.4)
                .stop(List.of("END"))
                .seed(7)
                .build();

        private void givenTheShippedCatalogAnd(String route) {
            when(llmProviderFactory.catalogParams(MODEL))
                    .thenReturn(Optional.ofNullable(bundledRegistry().paramsOf("openai", MODEL)));
            when(llmProviderFactory.getService(WORKSPACE_ID, MODEL)).thenReturn(llmProviderService);
            when(llmProviderService.paramsRoute()).thenReturn(route);
        }

        private ChatCompletionRequest requestSentByCreate(String route) {
            givenTheShippedCatalogAnd(route);
            var captor = ArgumentCaptor.forClass(ChatCompletionRequest.class);
            when(llmProviderService.generate(captor.capture(), anyString()))
                    .thenReturn(podamFactory.manufacturePojo(ChatCompletionResponse.class));

            chatCompletionService.create(requestWithEverySetting, WORKSPACE_ID);

            return captor.getValue();
        }

        private ChatCompletionRequest withoutWhatTheResponsesRouteRefuses() {
            return ChatCompletionRequest.builder()
                    .from(requestWithEverySetting)
                    .frequencyPenalty(null)
                    .presencePenalty(null)
                    .stop(List.of())
                    .seed(null)
                    .build();
        }

        @Test
        @DisplayName("create: a Responses key sends no penalties, stop or seed, and keeps the rest")
        void create__whenResponsesRoute__thenDropWhatTheRouteRefuses() {
            assertThat(requestSentByCreate(ModelParams.RESPONSES_API_ROUTE))
                    .isEqualTo(withoutWhatTheResponsesRouteRefuses());
        }

        @Test
        @DisplayName("create: a Chat Completions key sends every setting the model takes")
        void create__whenNoRoute__thenKeepEverySetting() {
            assertThat(requestSentByCreate(null)).isEqualTo(requestWithEverySetting);
        }

        @Test
        @DisplayName("createAndStreamResponse: a Responses key sends no penalties, stop or seed")
        void stream__whenResponsesRoute__thenDropWhatTheRouteRefuses() {
            givenTheShippedCatalogAnd(ModelParams.RESPONSES_API_ROUTE);
            var captor = ArgumentCaptor.forClass(ChatCompletionRequest.class);

            chatCompletionService.createAndStreamResponse(requestWithEverySetting, WORKSPACE_ID,
                    mock(ChunkedOutputHandlers.class));

            verify(llmProviderService).generateStream(captor.capture(), anyString(), any(), any(), any());
            assertThat(captor.getValue()).isEqualTo(withoutWhatTheResponsesRouteRefuses());
        }
    }

    @Nested
    @DisplayName("Tool-calling judges:")
    class ToolCallingJudges {

        private static final ToolSpecification READ_TOOL = ToolSpecification.builder()
                .name("read")
                .description("Read the trace")
                .build();
        private static final ToolExecutionRequest READ_CALL = ToolExecutionRequest.builder()
                .id("call-1")
                .name("read")
                .arguments("{}")
                .build();

        private static final UserMessage QUESTION = UserMessage.from("score this");
        private static final LlmAsJudgeModelParameters JUDGE = LlmAsJudgeModelParameters.builder()
                .name("gpt-6-luna")
                .build();

        private static Stream<Arguments> toolLoopRounds() {
            return Stream.of(
                    arguments("a call carrying tool specs",
                            ChatRequest.builder().messages(QUESTION).toolSpecifications(READ_TOOL).build()),
                    arguments("the wrap-up replaying the tool calls without specs",
                            ChatRequest.builder()
                                    .messages(QUESTION, AiMessage.from(READ_CALL),
                                            ToolExecutionResultMessage.from(READ_CALL, "{}"),
                                            UserMessage.from("respond with the JSON"))
                                    .build()));
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("toolLoopRounds")
        @DisplayName("scoreTrace builds the tool-calling model for every round of a tool loop")
        void scoreTrace__picksTheToolCallingModelForAToolLoop(String name, ChatRequest request) {
            when(llmProviderFactory.getToolCallingLanguageModel(anyString(), any())).thenReturn(chatModel);
            when(chatModel.chat(any(ChatRequest.class))).thenReturn(ChatResponse.builder()
                    .aiMessage(AiMessage.from("{}"))
                    .build());

            chatCompletionService.scoreTrace(request, JUDGE, "test-workspace-id");

            verify(chatModel).chat(request);
            verify(llmProviderFactory, never()).getLanguageModel(anyString(), any());
        }

        @Test
        @DisplayName("scoreTrace keeps the plain model for a judge call without tools")
        void scoreTrace__keepsThePlainModelWithoutTools() {
            var request = ChatRequest.builder().messages(QUESTION).build();
            when(llmProviderFactory.getLanguageModel(anyString(), any())).thenReturn(chatModel);
            when(chatModel.chat(any(ChatRequest.class))).thenReturn(ChatResponse.builder()
                    .aiMessage(AiMessage.from("{}"))
                    .build());

            chatCompletionService.scoreTrace(request, JUDGE, "test-workspace-id");

            verify(chatModel).chat(request);
            verify(llmProviderFactory, never()).getToolCallingLanguageModel(anyString(), any());
        }

        @Test
        @DisplayName("scoreTrace maps a refusal raised while building the tool-calling client to a 400")
        void scoreTrace__whenToolCallingClientRefusesRequest__thenThrowBadRequest() {
            var request = ChatRequest.builder().messages(QUESTION).toolSpecifications(READ_TOOL).build();
            var judge = LlmAsJudgeModelParameters.builder()
                    .name("vertex_ai/gemini-3.1-flash-lite")
                    .build();
            when(llmProviderFactory.getToolCallingLanguageModel(anyString(), any())).thenThrow(
                    new ProviderRequestRefusedException(ProviderRequestRefusedException.Reason.VERTEX_AI_LOCATION));

            var thrown = catchThrowable(() -> chatCompletionService.scoreTrace(request, judge, "test-workspace-id"));

            assertThat(thrown)
                    .isExactlyInstanceOf(BadRequestException.class)
                    .hasMessage("Vertex AI location is not a valid region");
            assertThat(((BadRequestException) thrown).getResponse().getStatus()).isEqualTo(400);
        }
    }
}
