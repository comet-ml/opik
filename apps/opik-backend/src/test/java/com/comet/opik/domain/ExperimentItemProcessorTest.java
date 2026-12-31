package com.comet.opik.domain;

import com.comet.opik.TestConfigUtils;
import com.comet.opik.api.DatasetItem;
import com.comet.opik.api.ErrorInfo;
import com.comet.opik.api.ExperimentExecutionRequest;
import com.comet.opik.api.ExperimentItem;
import com.comet.opik.api.OpikPromptEntry;
import com.comet.opik.api.Source;
import com.comet.opik.api.Span;
import com.comet.opik.api.TemplateStructure;
import com.comet.opik.api.Trace;
import com.comet.opik.api.events.ExperimentItemToProcess;
import com.comet.opik.domain.cost.CostService;
import com.comet.opik.domain.cost.CustomModelPrice;
import com.comet.opik.domain.cost.PriceLayers;
import com.comet.opik.domain.cost.PriceLookupCaller;
import com.comet.opik.domain.llm.ChatCompletionService;
import com.comet.opik.domain.llm.LlmProviderFactory;
import com.comet.opik.domain.template.MustacheParser;
import com.comet.opik.infrastructure.llm.ChatCompletionUsage;
import com.comet.opik.utils.JsonUtils;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.IntNode;
import com.fasterxml.jackson.databind.node.TextNode;
import dev.langchain4j.model.googleai.GoogleAiGeminiTokenUsage;
import dev.langchain4j.model.openai.internal.chat.AssistantMessage;
import dev.langchain4j.model.openai.internal.chat.ChatCompletionChoice;
import dev.langchain4j.model.openai.internal.chat.ChatCompletionRequest;
import dev.langchain4j.model.openai.internal.chat.ChatCompletionResponse;
import dev.langchain4j.model.openai.internal.chat.SystemMessage;
import dev.langchain4j.model.openai.internal.shared.CompletionTokensDetails;
import dev.langchain4j.model.openai.internal.shared.PromptTokensDetails;
import dev.langchain4j.model.openai.internal.shared.Usage;
import org.apache.commons.lang3.RandomStringUtils;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import reactor.core.publisher.Mono;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@DisplayName("ExperimentItemProcessor Test")
class ExperimentItemProcessorTest {

    private static final String WORKSPACE_ID = "test-workspace-id";
    private static final String USER_NAME = "test-user";
    private static final String PROJECT_NAME = "test-project";

    @Mock
    private ChatCompletionService chatCompletionService;

    @Mock
    private LlmProviderFactory llmProviderFactory;

    @Mock
    private TraceService traceService;

    @Mock
    private SpanService spanService;

    @Mock
    private ExperimentItemService experimentItemService;

    @Mock
    private DatasetItemService datasetItemService;

    @Mock
    private IdGenerator idGenerator;

    @Mock
    private MustacheParser mustacheParser;

    private ExperimentItemProcessor processor;

    @BeforeEach
    void setUp() {
        var messageRenderer = new ExperimentMessageRenderer(mustacheParser, llmProviderFactory,
                TestConfigUtils.loadConfigTest().getTemplates());
        var tracePersistence = new ExperimentTracePersistence(
                traceService, spanService, experimentItemService, llmProviderFactory, idGenerator);
        processor = new ExperimentItemProcessor(
                chatCompletionService, messageRenderer, tracePersistence, datasetItemService, idGenerator);
    }

    private ExperimentExecutionRequest.PromptVariant buildPrompt(String model, String role, String content) {
        return ExperimentExecutionRequest.PromptVariant.builder()
                .model(model)
                .messages(List.of(
                        ExperimentExecutionRequest.PromptVariant.Message.builder()
                                .role(role)
                                .content(new TextNode(content))
                                .build()))
                .build();
    }

    private DatasetItem buildDatasetItem(UUID id, Map<String, JsonNode> data) {
        return DatasetItem.builder()
                .id(id)
                .data(data)
                .build();
    }

    private ChatCompletionResponse buildLlmResponse(String content) {
        return ChatCompletionResponse.builder()
                .choices(List.of(ChatCompletionChoice.builder()
                        .message(AssistantMessage.builder().content(content).build())
                        .build()))
                .usage(Usage.builder()
                        .promptTokens(10)
                        .completionTokens(20)
                        .totalTokens(30)
                        .build())
                .build();
    }

    private void stubCommonMocks() {
        stubPersistenceMocks();
        when(mustacheParser.render(any(), any(), any())).thenAnswer(invocation -> invocation.getArgument(0));
    }

    private void stubPersistenceMocks() {
        when(idGenerator.generateId()).thenReturn(UUID.randomUUID(), UUID.randomUUID());
        when(llmProviderFactory.getResolvedModelInfo("gpt-4"))
                .thenReturn(new LlmProviderFactory.ResolvedModelInfo("gpt-4", "openai"));
        when(traceService.create(any(Trace.class))).thenReturn(Mono.just(UUID.randomUUID()));
        when(spanService.create(any(Span.class))).thenReturn(Mono.just(UUID.randomUUID()));
        when(experimentItemService.create(any())).thenReturn(Mono.empty());
    }

    private ExperimentItemToProcess buildMessage(
            ExperimentExecutionRequest.PromptVariant prompt,
            DatasetItem datasetItem,
            UUID experimentId,
            UUID datasetId,
            String versionHash,
            String projectName,
            String workspaceId,
            String userName) {
        return buildMessage(prompt, datasetItem, experimentId, datasetId, versionHash, projectName, workspaceId,
                userName, null);
    }

    private ExperimentItemToProcess buildMessage(
            ExperimentExecutionRequest.PromptVariant prompt,
            DatasetItem datasetItem,
            UUID experimentId,
            UUID datasetId,
            String versionHash,
            String projectName,
            String workspaceId,
            String userName,
            List<OpikPromptEntry> opikPrompts) {
        when(datasetItemService.get(datasetItem.id())).thenReturn(Mono.just(datasetItem));
        return ExperimentItemToProcess.builder()
                .batchId(UUID.randomUUID())
                .prompt(prompt)
                .datasetItemId(datasetItem.id())
                .experimentId(experimentId)
                .datasetId(datasetId)
                .versionHash(versionHash)
                .projectName(projectName)
                .workspaceId(workspaceId)
                .userName(userName)
                .allExperimentIds(List.of(experimentId))
                .opikPrompts(opikPrompts)
                .build();
    }

    @Nested
    @DisplayName("Template rendering")
    class TemplateRendering {

        @Test
        void processCallsRenderWithTemplateAndContext() {
            var prompt = buildPrompt("gpt-4", "user", "Hello {{name}}, how is {{city}}?");
            var datasetItem = buildDatasetItem(UUID.randomUUID(),
                    Map.of("name", new TextNode("Alice"), "city", new TextNode("London")));
            var experimentId = UUID.randomUUID();
            var datasetId = UUID.randomUUID();

            stubCommonMocks();
            when(mustacheParser.render(eq("Hello {{name}}, how is {{city}}?"), any(), any()))
                    .thenReturn("Hello Alice, how is London?");
            when(chatCompletionService.create(any(ChatCompletionRequest.class), eq(WORKSPACE_ID)))
                    .thenReturn(buildLlmResponse("Hi Alice!"));

            processor.process(buildMessage(prompt, datasetItem, experimentId, datasetId, null,
                    PROJECT_NAME, WORKSPACE_ID, USER_NAME)).block();

            @SuppressWarnings("unchecked")
            var contextCaptor = ArgumentCaptor.forClass(Map.class);
            verify(mustacheParser).render(eq("Hello {{name}}, how is {{city}}?"), contextCaptor.capture(), any());

            var context = contextCaptor.getValue();
            assertThat(context).containsEntry("name", "Alice");
            assertThat(context).containsEntry("city", "London");
        }

        @Test
        void processUsesRenderedContentInChatRequest() {
            var prompt = buildPrompt("gpt-4", "user", "{{content}}");
            var datasetItem = buildDatasetItem(UUID.randomUUID(),
                    Map.of("content", new TextNode("<b>bold</b> & 'quoted'")));
            var experimentId = UUID.randomUUID();
            var datasetId = UUID.randomUUID();

            stubCommonMocks();
            when(mustacheParser.render(eq("{{content}}"), any(), any()))
                    .thenReturn("<b>bold</b> & 'quoted'");
            when(chatCompletionService.create(any(ChatCompletionRequest.class), eq(WORKSPACE_ID)))
                    .thenReturn(buildLlmResponse("response"));

            processor.process(buildMessage(prompt, datasetItem, experimentId, datasetId, null,
                    PROJECT_NAME, WORKSPACE_ID, USER_NAME)).block();

            var traceCaptor = ArgumentCaptor.forClass(Trace.class);
            verify(traceService).create(traceCaptor.capture());

            var traceInput = traceCaptor.getValue().input();
            var messagesNode = traceInput.get("messages");
            var contentNode = messagesNode.get(0).get("content");
            assertThat(contentNode.asText()).contains("<b>bold</b>");
            assertThat(contentNode.asText()).contains("&");
        }
    }

    @Nested
    @DisplayName("Trace creation")
    class TraceCreation {

        @Test
        void processCreatesTraceWithTestSuiteMetadata() {
            var prompt = buildPrompt("gpt-4", "user", "Hello");
            var datasetItemId = UUID.randomUUID();
            var datasetItem = buildDatasetItem(datasetItemId, Map.of("input", new TextNode("test")));
            var experimentId = UUID.randomUUID();
            var datasetId = UUID.randomUUID();
            var versionHash = "hash123";

            stubCommonMocks();
            when(chatCompletionService.create(any(ChatCompletionRequest.class), eq(WORKSPACE_ID)))
                    .thenReturn(buildLlmResponse("response"));

            processor.process(buildMessage(prompt, datasetItem, experimentId, datasetId, versionHash,
                    PROJECT_NAME, WORKSPACE_ID, USER_NAME)).block();

            var captor = ArgumentCaptor.forClass(Trace.class);
            verify(traceService).create(captor.capture());

            var trace = captor.getValue();
            var metadata = trace.metadata();

            assertThat(metadata.get("created_from").asText()).isEqualTo("playground");
            assertThat(metadata.get("test_suite_dataset_id").asText()).isEqualTo(datasetId.toString());
            assertThat(metadata.get("test_suite_dataset_version_hash").asText()).isEqualTo(versionHash);
            assertThat(metadata.get("test_suite_dataset_item_id").asText()).isEqualTo(datasetItemId.toString());
        }

        @Test
        void processCreatesTraceWithExperimentSource() {
            var prompt = buildPrompt("gpt-4", "user", "Hello");
            var datasetItem = buildDatasetItem(UUID.randomUUID(), Map.of());
            var experimentId = UUID.randomUUID();
            var datasetId = UUID.randomUUID();

            stubCommonMocks();
            when(chatCompletionService.create(any(ChatCompletionRequest.class), eq(WORKSPACE_ID)))
                    .thenReturn(buildLlmResponse("response"));

            processor.process(buildMessage(prompt, datasetItem, experimentId, datasetId, null,
                    PROJECT_NAME, WORKSPACE_ID, USER_NAME)).block();

            var captor = ArgumentCaptor.forClass(Trace.class);
            verify(traceService).create(captor.capture());

            assertThat(captor.getValue().source()).isEqualTo(Source.EXPERIMENT);
        }

        @Test
        void processCreatesTraceWithCorrectName() {
            var prompt = buildPrompt("gpt-4", "user", "Hello");
            var datasetItem = buildDatasetItem(UUID.randomUUID(), Map.of());
            var experimentId = UUID.randomUUID();
            var datasetId = UUID.randomUUID();

            stubCommonMocks();
            when(chatCompletionService.create(any(ChatCompletionRequest.class), eq(WORKSPACE_ID)))
                    .thenReturn(buildLlmResponse("response"));

            processor.process(buildMessage(prompt, datasetItem, experimentId, datasetId, null,
                    PROJECT_NAME, WORKSPACE_ID, USER_NAME)).block();

            var captor = ArgumentCaptor.forClass(Trace.class);
            verify(traceService).create(captor.capture());

            assertThat(captor.getValue().name()).isEqualTo("chat_completion_create");
        }

        @Test
        void processCreatesTraceWithLlmOutput() {
            var prompt = buildPrompt("gpt-4", "user", "Hello");
            var datasetItem = buildDatasetItem(UUID.randomUUID(), Map.of());
            var experimentId = UUID.randomUUID();
            var datasetId = UUID.randomUUID();

            stubCommonMocks();
            when(chatCompletionService.create(any(ChatCompletionRequest.class), eq(WORKSPACE_ID)))
                    .thenReturn(buildLlmResponse("The answer is 42"));

            processor.process(buildMessage(prompt, datasetItem, experimentId, datasetId, null,
                    PROJECT_NAME, WORKSPACE_ID, USER_NAME)).block();

            var captor = ArgumentCaptor.forClass(Trace.class);
            verify(traceService).create(captor.capture());

            var output = captor.getValue().output();
            assertThat(output.get("output").asText()).isEqualTo("The answer is 42");
        }
    }

    @Nested
    @DisplayName("Span creation")
    class SpanCreation {

        @Test
        void processCreatesLlmSpanWithResolvedModelAndProvider() {
            var prompt = buildPrompt("gpt-4", "user", "Hello");
            var datasetItem = buildDatasetItem(UUID.randomUUID(), Map.of());
            var experimentId = UUID.randomUUID();
            var datasetId = UUID.randomUUID();

            stubCommonMocks();
            when(chatCompletionService.create(any(ChatCompletionRequest.class), eq(WORKSPACE_ID)))
                    .thenReturn(buildLlmResponse("response"));

            processor.process(buildMessage(prompt, datasetItem, experimentId, datasetId, null,
                    PROJECT_NAME, WORKSPACE_ID, USER_NAME)).block();

            var captor = ArgumentCaptor.forClass(Span.class);
            verify(spanService).create(captor.capture());

            var span = captor.getValue();
            assertThat(span.type()).isEqualTo(SpanType.llm);
            assertThat(span.model()).isEqualTo("gpt-4");
            assertThat(span.provider()).isEqualTo("openai");
            assertThat(span.name()).isEqualTo("chat_completion_create");
        }

        @Test
        void processCreatesSpanWithUsageData() {
            var prompt = buildPrompt("gpt-4", "user", "Hello");
            var datasetItem = buildDatasetItem(UUID.randomUUID(), Map.of());
            var experimentId = UUID.randomUUID();
            var datasetId = UUID.randomUUID();

            stubCommonMocks();
            when(chatCompletionService.create(any(ChatCompletionRequest.class), eq(WORKSPACE_ID)))
                    .thenReturn(buildLlmResponse("response"));

            processor.process(buildMessage(prompt, datasetItem, experimentId, datasetId, null,
                    PROJECT_NAME, WORKSPACE_ID, USER_NAME)).block();

            var captor = ArgumentCaptor.forClass(Span.class);
            verify(spanService).create(captor.capture());

            var usage = captor.getValue().usage();
            assertThat(usage).containsEntry("prompt_tokens", 10);
            assertThat(usage).containsEntry("completion_tokens", 20);
            assertThat(usage).containsEntry("total_tokens", 30);
        }

        @Test
        void processKeepsTheProvidersUsageDetailsOnTheSpanAsTheSdkLogsThem() {
            var prompt = buildPrompt("gpt-4", "user", "Hello");
            var datasetItem = buildDatasetItem(UUID.randomUUID(), Map.of());
            var response = ChatCompletionResponse.builder()
                    .choices(List.of(ChatCompletionChoice.builder()
                            .message(AssistantMessage.builder().content("response").build())
                            .build()))
                    .usage(Usage.builder()
                            .promptTokens(1000)
                            .completionTokens(100)
                            .totalTokens(1100)
                            .promptTokensDetails(PromptTokensDetails.builder()
                                    .cachedTokens(200)
                                    .cacheWriteTokens(50)
                                    .build())
                            .completionTokensDetails(CompletionTokensDetails.builder()
                                    .reasoningTokens(40)
                                    .build())
                            .build())
                    .build();

            stubCommonMocks();
            when(chatCompletionService.create(any(ChatCompletionRequest.class), eq(WORKSPACE_ID)))
                    .thenReturn(response);

            processor.process(buildMessage(prompt, datasetItem, UUID.randomUUID(), UUID.randomUUID(), null,
                    PROJECT_NAME, WORKSPACE_ID, USER_NAME)).block();

            var captor = ArgumentCaptor.forClass(Span.class);
            verify(spanService).create(captor.capture());

            assertThat(captor.getValue().usage()).isEqualTo(Map.of(
                    "prompt_tokens", 1000,
                    "completion_tokens", 100,
                    "total_tokens", 1100,
                    "original_usage.prompt_tokens", 1000,
                    "original_usage.completion_tokens", 100,
                    "original_usage.total_tokens", 1100,
                    "original_usage.prompt_tokens_details.cached_tokens", 200,
                    "original_usage.prompt_tokens_details.cache_write_tokens", 50,
                    "original_usage.completion_tokens_details.reasoning_tokens", 40));
        }

        @Test
        void processBillsGeminisThinkingTokensAsOutput() {
            var model = RandomStringUtils.secure().nextAlphanumeric(32);
            var prompt = buildPrompt("gpt-4", "user", "Hello");
            var datasetItem = buildDatasetItem(UUID.randomUUID(), Map.of());
            var response = ChatCompletionResponse.builder()
                    .choices(List.of(ChatCompletionChoice.builder()
                            .message(AssistantMessage.builder().content("response").build())
                            .build()))
                    .usage(ChatCompletionUsage.of(GoogleAiGeminiTokenUsage.builder()
                            .inputTokenCount(8)
                            .outputTokenCount(1)
                            .thoughtsTokenCount(122)
                            .totalTokenCount(131)
                            .build()))
                    .build();
            var priceLayers = PriceLayers.of(RandomStringUtils.secure().nextAlphanumeric(10), 1,
                    List.of(CustomModelPrice.builder()
                            .modelName(model)
                            .provider("gemini")
                            .kind(CustomModelPrice.Kind.FIXED)
                            .inputPerMillion(new BigDecimal("2.22"))
                            .outputPerMillion(new BigDecimal("22.2"))
                            .build()));

            stubCommonMocks();
            when(chatCompletionService.create(any(ChatCompletionRequest.class), eq(WORKSPACE_ID)))
                    .thenReturn(response);

            processor.process(buildMessage(prompt, datasetItem, UUID.randomUUID(), UUID.randomUUID(), null,
                    PROJECT_NAME, WORKSPACE_ID, USER_NAME)).block();

            var captor = ArgumentCaptor.forClass(Span.class);
            verify(spanService).create(captor.capture());
            var actualUsage = captor.getValue().usage();
            var actualCost = CostService.price(model, "gemini", actualUsage, null, priceLayers,
                    PriceLookupCaller.SPAN).cost();

            assertThat(actualUsage).isEqualTo(Map.of(
                    "prompt_tokens", 8,
                    "completion_tokens", 123,
                    "total_tokens", 131,
                    "original_usage.prompt_tokens", 8,
                    "original_usage.completion_tokens", 123,
                    "original_usage.total_tokens", 131,
                    "original_usage.completion_tokens_details.reasoning_tokens", 122));
            assertThat(actualCost).isEqualByComparingTo("0.00274836");
        }

        @Test
        void processCreatesSpanLinkedToTrace() {
            var traceId = UUID.randomUUID();
            var spanId = UUID.randomUUID();
            var prompt = buildPrompt("gpt-4", "user", "Hello");
            var datasetItem = buildDatasetItem(UUID.randomUUID(), Map.of());
            var experimentId = UUID.randomUUID();
            var datasetId = UUID.randomUUID();

            when(idGenerator.generateId()).thenReturn(traceId, spanId);
            when(llmProviderFactory.getResolvedModelInfo("gpt-4"))
                    .thenReturn(new LlmProviderFactory.ResolvedModelInfo("gpt-4", "openai"));
            when(traceService.create(any(Trace.class))).thenReturn(Mono.just(traceId));
            when(spanService.create(any(Span.class))).thenReturn(Mono.just(spanId));
            when(experimentItemService.create(any())).thenReturn(Mono.empty());
            when(mustacheParser.render(any(), any(), any())).thenAnswer(invocation -> invocation.getArgument(0));
            when(chatCompletionService.create(any(ChatCompletionRequest.class), eq(WORKSPACE_ID)))
                    .thenReturn(buildLlmResponse("response"));

            processor.process(buildMessage(prompt, datasetItem, experimentId, datasetId, null,
                    PROJECT_NAME, WORKSPACE_ID, USER_NAME)).block();

            var captor = ArgumentCaptor.forClass(Span.class);
            verify(spanService).create(captor.capture());

            assertThat(captor.getValue().traceId()).isEqualTo(traceId);
        }
    }

    @Nested
    @DisplayName("Experiment item creation")
    class ExperimentItemCreation {

        @Test
        @SuppressWarnings("unchecked")
        void processCreatesExperimentItemLinkingExperimentDatasetItemAndTrace() {
            var traceId = UUID.randomUUID();
            var spanId = UUID.randomUUID();
            var experimentItemId = UUID.randomUUID();
            var datasetItemId = UUID.randomUUID();
            var experimentId = UUID.randomUUID();
            var datasetId = UUID.randomUUID();

            var prompt = buildPrompt("gpt-4", "user", "Hello");
            var datasetItem = buildDatasetItem(datasetItemId, Map.of());

            when(idGenerator.generateId()).thenReturn(traceId, spanId, experimentItemId);
            when(llmProviderFactory.getResolvedModelInfo("gpt-4"))
                    .thenReturn(new LlmProviderFactory.ResolvedModelInfo("gpt-4", "openai"));
            when(traceService.create(any(Trace.class))).thenReturn(Mono.just(traceId));
            when(spanService.create(any(Span.class))).thenReturn(Mono.just(spanId));
            when(experimentItemService.create(any())).thenReturn(Mono.empty());
            when(mustacheParser.render(any(), any(), any())).thenAnswer(invocation -> invocation.getArgument(0));
            when(chatCompletionService.create(any(ChatCompletionRequest.class), eq(WORKSPACE_ID)))
                    .thenReturn(buildLlmResponse("response"));

            processor.process(buildMessage(prompt, datasetItem, experimentId, datasetId, null,
                    PROJECT_NAME, WORKSPACE_ID, USER_NAME)).block();

            var captor = ArgumentCaptor.forClass(Set.class);
            verify(experimentItemService).create(captor.capture());

            var items = captor.getValue();
            assertThat(items).hasSize(1);
            var item = (ExperimentItem) items.iterator().next();
            assertThat(item.experimentId()).isEqualTo(experimentId);
            assertThat(item.datasetItemId()).isEqualTo(datasetItemId);
            assertThat(item.traceId()).isEqualTo(traceId);
        }
    }

    @Nested
    @DisplayName("LLM failure handling")
    class LlmFailureHandling {

        @Test
        void processStillCreatesTraceWhenLlmCallFails() {
            var prompt = buildPrompt("gpt-4", "user", "Hello");
            var datasetItem = buildDatasetItem(UUID.randomUUID(), Map.of());
            var experimentId = UUID.randomUUID();
            var datasetId = UUID.randomUUID();

            stubCommonMocks();
            when(chatCompletionService.create(any(ChatCompletionRequest.class), eq(WORKSPACE_ID)))
                    .thenThrow(new RuntimeException("LLM service unavailable"));

            processor.process(buildMessage(prompt, datasetItem, experimentId, datasetId, null,
                    PROJECT_NAME, WORKSPACE_ID, USER_NAME)).block();

            verify(traceService).create(any(Trace.class));
            verify(spanService).create(any(Span.class));
            verify(experimentItemService).create(any());
        }

        @Test
        void processCreatesTraceWithErrorInfoWhenRenderingFails() {
            var template = "Hello {{%s}}".formatted(RandomStringUtils.secure().nextAlphabetic(8));
            var prompt = buildPrompt("gpt-4", "user", template);
            var datasetItem = buildDatasetItem(UUID.randomUUID(), Map.of());
            var renderFailure = new IllegalArgumentException("Rendered template exceeds max characters '10'");

            stubPersistenceMocks();
            doThrow(renderFailure).when(mustacheParser).render(any(), any(), any());

            processor.process(buildMessage(prompt, datasetItem, UUID.randomUUID(), UUID.randomUUID(), null,
                    PROJECT_NAME, WORKSPACE_ID, USER_NAME)).block();

            var captor = ArgumentCaptor.forClass(Trace.class);
            verify(traceService).create(captor.capture());
            var expectedErrorInfo = ErrorInfo.builder()
                    .exceptionType("IllegalArgumentException")
                    .message(renderFailure.getMessage())
                    .traceback(renderFailure.getMessage())
                    .build();
            var expectedInput = JsonUtils.createObjectNode();
            expectedInput.set("messages", JsonUtils.createArrayNode()
                    .add(JsonUtils.createObjectNode().put("role", "user").put("content", template)));
            assertThat(captor.getValue().errorInfo()).isEqualTo(expectedErrorInfo);
            assertThat(captor.getValue().input()).isEqualTo(expectedInput);
            verify(experimentItemService).create(any());
            verify(chatCompletionService, never()).create(any(ChatCompletionRequest.class), any());
        }

        @Test
        void processCreatesTraceWithoutLlmOutputOnLlmFailure() {
            var prompt = buildPrompt("gpt-4", "user", "Hello");
            var datasetItem = buildDatasetItem(UUID.randomUUID(), Map.of());
            var experimentId = UUID.randomUUID();
            var datasetId = UUID.randomUUID();

            stubCommonMocks();
            when(chatCompletionService.create(any(ChatCompletionRequest.class), eq(WORKSPACE_ID)))
                    .thenThrow(new RuntimeException("timeout"));

            processor.process(buildMessage(prompt, datasetItem, experimentId, datasetId, null,
                    PROJECT_NAME, WORKSPACE_ID, USER_NAME)).block();

            var captor = ArgumentCaptor.forClass(Trace.class);
            verify(traceService).create(captor.capture());

            var output = captor.getValue().output();
            assertThat(output.has("output")).isFalse();
        }

        @Test
        void processSurfacesAgentErrorInTraceOutputOnLlmFailure() {
            var prompt = buildPrompt("gpt-4", "user", "Hello");
            var datasetItem = buildDatasetItem(UUID.randomUUID(), Map.of());
            var experimentId = UUID.randomUUID();
            var datasetId = UUID.randomUUID();

            stubCommonMocks();
            when(chatCompletionService.create(any(ChatCompletionRequest.class), eq(WORKSPACE_ID)))
                    .thenThrow(new RuntimeException("rate limit exceeded"));

            processor.process(buildMessage(prompt, datasetItem, experimentId, datasetId, null,
                    PROJECT_NAME, WORKSPACE_ID, USER_NAME)).block();

            var traceCaptor = ArgumentCaptor.forClass(Trace.class);
            verify(traceService).create(traceCaptor.capture());

            var output = traceCaptor.getValue().output();
            assertThat(output.has("error")).isTrue();
            assertThat(output.get("error").get("type").asText()).isEqualTo("RuntimeException");
            assertThat(output.get("error").get("message").asText()).isEqualTo("rate limit exceeded");

            var spanCaptor = ArgumentCaptor.forClass(Span.class);
            verify(spanService).create(spanCaptor.capture());
            var spanOutput = spanCaptor.getValue().output();
            assertThat(spanOutput.has("error")).isTrue();
            assertThat(spanOutput.get("error").get("message").asText()).isEqualTo("rate limit exceeded");
        }
    }

    @Nested
    @DisplayName("Message role mapping")
    class MessageRoleMapping {

        @Test
        void processMapSystemRoleToSystemMessage() {
            var prompt = buildPrompt("gpt-4", "system", "You are a helpful assistant");
            var datasetItem = buildDatasetItem(UUID.randomUUID(), Map.of());
            var experimentId = UUID.randomUUID();
            var datasetId = UUID.randomUUID();

            stubCommonMocks();
            when(chatCompletionService.create(any(ChatCompletionRequest.class), eq(WORKSPACE_ID)))
                    .thenReturn(buildLlmResponse("response"));

            processor.process(buildMessage(prompt, datasetItem, experimentId, datasetId, null,
                    PROJECT_NAME, WORKSPACE_ID, USER_NAME)).block();

            var captor = ArgumentCaptor.forClass(ChatCompletionRequest.class);
            verify(chatCompletionService).create(captor.capture(), eq(WORKSPACE_ID));

            assertThat(captor.getValue().messages().getFirst()).isInstanceOf(SystemMessage.class);
        }

        @Test
        void processMapAssistantRoleToAssistantMessage() {
            var prompt = buildPrompt("gpt-4", "assistant", "I can help");
            var datasetItem = buildDatasetItem(UUID.randomUUID(), Map.of());
            var experimentId = UUID.randomUUID();
            var datasetId = UUID.randomUUID();

            stubCommonMocks();
            when(chatCompletionService.create(any(ChatCompletionRequest.class), eq(WORKSPACE_ID)))
                    .thenReturn(buildLlmResponse("response"));

            processor.process(buildMessage(prompt, datasetItem, experimentId, datasetId, null,
                    PROJECT_NAME, WORKSPACE_ID, USER_NAME)).block();

            var captor = ArgumentCaptor.forClass(ChatCompletionRequest.class);
            verify(chatCompletionService).create(captor.capture(), eq(WORKSPACE_ID));

            assertThat(captor.getValue().messages().getFirst()).isInstanceOf(AssistantMessage.class);
        }
    }

    @Nested
    @DisplayName("Config application")
    class ConfigApplication {

        @Test
        void processAppliesTemperatureAndMaxTokensConfigs() {
            var configs = Map.<String, JsonNode>of(
                    "temperature", new com.fasterxml.jackson.databind.node.DoubleNode(0.7),
                    "maxCompletionTokens", new IntNode(500),
                    "topP", new com.fasterxml.jackson.databind.node.DoubleNode(0.9),
                    "frequencyPenalty", new com.fasterxml.jackson.databind.node.DoubleNode(0.5),
                    "presencePenalty", new com.fasterxml.jackson.databind.node.DoubleNode(0.3));

            var prompt = ExperimentExecutionRequest.PromptVariant.builder()
                    .model("gpt-4")
                    .messages(List.of(
                            ExperimentExecutionRequest.PromptVariant.Message.builder()
                                    .role("user")
                                    .content(new TextNode("Hello"))
                                    .build()))
                    .configs(configs)
                    .build();

            var datasetItem = buildDatasetItem(UUID.randomUUID(), Map.of());
            var experimentId = UUID.randomUUID();
            var datasetId = UUID.randomUUID();

            stubCommonMocks();
            when(chatCompletionService.create(any(ChatCompletionRequest.class), eq(WORKSPACE_ID)))
                    .thenReturn(buildLlmResponse("response"));

            processor.process(buildMessage(prompt, datasetItem, experimentId, datasetId, null,
                    PROJECT_NAME, WORKSPACE_ID, USER_NAME)).block();

            var captor = ArgumentCaptor.forClass(ChatCompletionRequest.class);
            verify(chatCompletionService).create(captor.capture(), eq(WORKSPACE_ID));

            var request = captor.getValue();
            assertThat(request.temperature()).isEqualTo(0.7);
            assertThat(request.maxCompletionTokens()).isEqualTo(500);
            assertThat(request.topP()).isEqualTo(0.9);
            assertThat(request.frequencyPenalty()).isEqualTo(0.5);
            assertThat(request.presencePenalty()).isEqualTo(0.3);
        }

        @Test
        void processDoesNotSetStreamMode() {
            var prompt = buildPrompt("gpt-4", "user", "Hello");
            var datasetItem = buildDatasetItem(UUID.randomUUID(), Map.of());
            var experimentId = UUID.randomUUID();
            var datasetId = UUID.randomUUID();

            stubCommonMocks();
            when(chatCompletionService.create(any(ChatCompletionRequest.class), eq(WORKSPACE_ID)))
                    .thenReturn(buildLlmResponse("response"));

            processor.process(buildMessage(prompt, datasetItem, experimentId, datasetId, null,
                    PROJECT_NAME, WORKSPACE_ID, USER_NAME)).block();

            var captor = ArgumentCaptor.forClass(ChatCompletionRequest.class);
            verify(chatCompletionService).create(captor.capture(), eq(WORKSPACE_ID));

            assertThat(captor.getValue().stream()).isFalse();
        }
    }

    @Nested
    @DisplayName("opik_prompts metadata")
    class OpikPromptsMetadata {

        @Test
        void processWritesOpikPromptsMetadataWhenProvidedInMessage() {
            var prompt = buildPrompt("gpt-4", "user", "Hello");
            var datasetItem = buildDatasetItem(UUID.randomUUID(), Map.of());
            var experimentId = UUID.randomUUID();
            var datasetId = UUID.randomUUID();

            var promptId = UUID.randomUUID();
            var versionId = UUID.randomUUID();
            var name = RandomStringUtils.randomAlphanumeric(10);
            var commit = RandomStringUtils.randomAlphanumeric(8);
            var versionNumber = "v" + RandomStringUtils.randomNumeric(2);
            var template = RandomStringUtils.randomAlphanumeric(20);
            var entry = OpikPromptEntry.builder()
                    .id(promptId)
                    .name(name)
                    .templateStructure(TemplateStructure.TEXT)
                    .version(OpikPromptEntry.Version.builder()
                            .id(versionId)
                            .template(new TextNode(template))
                            .commit(commit)
                            .versionNumber(versionNumber)
                            .build())
                    .build();

            stubCommonMocks();
            when(chatCompletionService.create(any(ChatCompletionRequest.class), eq(WORKSPACE_ID)))
                    .thenReturn(buildLlmResponse("response"));

            processor.process(buildMessage(prompt, datasetItem, experimentId, datasetId, null,
                    PROJECT_NAME, WORKSPACE_ID, USER_NAME, List.of(entry))).block();

            var captor = ArgumentCaptor.forClass(Trace.class);
            verify(traceService).create(captor.capture());

            var metadata = captor.getValue().metadata();
            assertThat(metadata.has("opik_prompts")).isTrue();
            var actual = metadata.get("opik_prompts");
            assertThat(actual.isArray()).isTrue();
            assertThat(actual).hasSize(1);
            assertThat(actual.get(0).get("id").asText()).isEqualTo(promptId.toString());
            assertThat(actual.get(0).get("name").asText()).isEqualTo(name);
            assertThat(actual.get(0).get("template_structure").asText()).isEqualTo("text");
            assertThat(actual.get(0).get("version").get("id").asText()).isEqualTo(versionId.toString());
            assertThat(actual.get(0).get("version").get("commit").asText()).isEqualTo(commit);
            assertThat(actual.get(0).get("version").get("version_number").asText()).isEqualTo(versionNumber);
            assertThat(actual.get(0).get("version").get("template").asText()).isEqualTo(template);
        }

        @Test
        void processOmitsOpikPromptsMetadataWhenMessageHasNone() {
            var prompt = buildPrompt("gpt-4", "user", "Hello");
            var datasetItem = buildDatasetItem(UUID.randomUUID(), Map.of());
            var experimentId = UUID.randomUUID();
            var datasetId = UUID.randomUUID();

            stubCommonMocks();
            when(chatCompletionService.create(any(ChatCompletionRequest.class), eq(WORKSPACE_ID)))
                    .thenReturn(buildLlmResponse("response"));

            processor.process(buildMessage(prompt, datasetItem, experimentId, datasetId, null,
                    PROJECT_NAME, WORKSPACE_ID, USER_NAME)).block();

            var captor = ArgumentCaptor.forClass(Trace.class);
            verify(traceService).create(captor.capture());
            assertThat(captor.getValue().metadata().has("opik_prompts")).isFalse();
        }

        @Test
        void processOmitsOpikPromptsMetadataWhenListIsEmpty() {
            var prompt = buildPrompt("gpt-4", "user", "Hello");
            var datasetItem = buildDatasetItem(UUID.randomUUID(), Map.of());
            var experimentId = UUID.randomUUID();
            var datasetId = UUID.randomUUID();

            stubCommonMocks();
            when(chatCompletionService.create(any(ChatCompletionRequest.class), eq(WORKSPACE_ID)))
                    .thenReturn(buildLlmResponse("response"));

            processor.process(buildMessage(prompt, datasetItem, experimentId, datasetId, null,
                    PROJECT_NAME, WORKSPACE_ID, USER_NAME, List.of())).block();

            var captor = ArgumentCaptor.forClass(Trace.class);
            verify(traceService).create(captor.capture());
            assertThat(captor.getValue().metadata().has("opik_prompts")).isFalse();
        }
    }

    @Nested
    @DisplayName("Online scoring metadata")
    class OnlineScoringMetadata {

        @Test
        void processWritesSelectedRuleIdsAndDatasetItemDataOnTheTrace() {
            var prompt = buildPrompt("gpt-4", "user", "Hello {{input}}");
            var datasetItem = buildDatasetItem(UUID.randomUUID(), Map.of("input", new TextNode("hi")));
            var ruleIds = List.of(UUID.randomUUID(), UUID.randomUUID());

            stubCommonMocks();
            when(chatCompletionService.create(any(ChatCompletionRequest.class), eq(WORKSPACE_ID)))
                    .thenReturn(buildLlmResponse("response"));

            var message = buildMessage(prompt, datasetItem, UUID.randomUUID(), UUID.randomUUID(), null,
                    PROJECT_NAME, WORKSPACE_ID, USER_NAME).toBuilder().selectedRuleIds(ruleIds).build();
            processor.process(message).block();

            var captor = ArgumentCaptor.forClass(Trace.class);
            verify(traceService).create(captor.capture());

            var metadata = captor.getValue().metadata();
            assertThat(metadata.get("selected_rule_ids").isArray()).isTrue();
            assertThat(metadata.get("selected_rule_ids")).hasSize(2);
            assertThat(metadata.get("selected_rule_ids").get(0).asText()).isEqualTo(ruleIds.getFirst().toString());
            assertThat(metadata.get("dataset_item_data").get("input").asText()).isEqualTo("hi");
        }

        @Test
        void processOmitsSelectedRuleIdsWhenNoneWerePicked() {
            var prompt = buildPrompt("gpt-4", "user", "Hello");
            var datasetItem = buildDatasetItem(UUID.randomUUID(), Map.of());

            stubCommonMocks();
            when(chatCompletionService.create(any(ChatCompletionRequest.class), eq(WORKSPACE_ID)))
                    .thenReturn(buildLlmResponse("response"));

            processor.process(buildMessage(prompt, datasetItem, UUID.randomUUID(), UUID.randomUUID(), null,
                    PROJECT_NAME, WORKSPACE_ID, USER_NAME)).block();

            var captor = ArgumentCaptor.forClass(Trace.class);
            verify(traceService).create(captor.capture());

            var metadata = captor.getValue().metadata();
            assertThat(metadata.has("selected_rule_ids")).isFalse();
            assertThat(metadata.has("dataset_item_data")).isFalse();
        }
    }

    @Nested
    @DisplayName("Trace metadata for a regular dataset")
    class TraceMetadataRegularDataset {

        @Test
        void processOmitsTestSuiteMetadataWhenTheRunIsNotATestSuite() {
            var prompt = buildPrompt("gpt-4", "user", "Hello");
            var datasetItem = buildDatasetItem(UUID.randomUUID(), Map.of());
            var experimentId = UUID.randomUUID();
            var datasetId = UUID.randomUUID();

            stubCommonMocks();
            when(chatCompletionService.create(any(ChatCompletionRequest.class), eq(WORKSPACE_ID)))
                    .thenReturn(buildLlmResponse("response"));

            var message = buildMessage(prompt, datasetItem, experimentId, datasetId, "hash",
                    PROJECT_NAME, WORKSPACE_ID, USER_NAME).toBuilder().testSuite(false).build();
            processor.process(message).block();

            var captor = ArgumentCaptor.forClass(Trace.class);
            verify(traceService).create(captor.capture());

            var metadata = captor.getValue().metadata();
            assertThat(metadata.get("created_from").asText()).isEqualTo("playground");
            assertThat(metadata.has("test_suite_dataset_id")).isFalse();
            assertThat(metadata.has("test_suite_dataset_version_hash")).isFalse();
            assertThat(metadata.has("test_suite_dataset_item_id")).isFalse();
            assertThat(metadata.has("test_suite_model")).isFalse();
            assertThat(metadata.has("test_suite_experiment_id")).isFalse();
        }
    }

    @Nested
    @DisplayName("Trace metadata without version hash")
    class TraceMetadataNoVersionHash {

        @Test
        void processOmitsVersionHashFromMetadataWhenNull() {
            var prompt = buildPrompt("gpt-4", "user", "Hello");
            var datasetItem = buildDatasetItem(UUID.randomUUID(), Map.of());
            var experimentId = UUID.randomUUID();
            var datasetId = UUID.randomUUID();

            stubCommonMocks();
            when(chatCompletionService.create(any(ChatCompletionRequest.class), eq(WORKSPACE_ID)))
                    .thenReturn(buildLlmResponse("response"));

            processor.process(buildMessage(prompt, datasetItem, experimentId, datasetId, null,
                    PROJECT_NAME, WORKSPACE_ID, USER_NAME)).block();

            var captor = ArgumentCaptor.forClass(Trace.class);
            verify(traceService).create(captor.capture());

            var metadata = captor.getValue().metadata();
            assertThat(metadata.has("test_suite_dataset_version_hash")).isFalse();
        }
    }
}
