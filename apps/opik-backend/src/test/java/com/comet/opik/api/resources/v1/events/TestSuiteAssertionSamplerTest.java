package com.comet.opik.api.resources.v1.events;

import com.comet.opik.api.DatasetItem;
import com.comet.opik.api.DatasetVersion;
import com.comet.opik.api.EvaluatorItem;
import com.comet.opik.api.EvaluatorType;
import com.comet.opik.api.LlmProvider;
import com.comet.opik.api.ProviderApiKey;
import com.comet.opik.api.Trace;
import com.comet.opik.api.evaluators.AutomationRuleEvaluatorLlmAsJudge.LlmAsJudgeCode;
import com.comet.opik.api.evaluators.AutomationRuleEvaluatorType;
import com.comet.opik.api.evaluators.LlmAsJudgeMessage;
import com.comet.opik.api.evaluators.LlmAsJudgeModelParameters;
import com.comet.opik.api.evaluators.LlmAsJudgeOutputSchema;
import com.comet.opik.api.evaluators.LlmAsJudgeOutputSchemaType;
import com.comet.opik.api.events.TraceToScoreLlmAsJudge;
import com.comet.opik.api.events.TracesCreated;
import com.comet.opik.domain.DatasetItemService;
import com.comet.opik.domain.DatasetVersionService;
import com.comet.opik.domain.IdGenerator;
import com.comet.opik.domain.LlmProviderApiKeyService;
import com.comet.opik.domain.TestSuiteAssertionCounterService;
import com.comet.opik.domain.evaluators.OnlineScorePublisher;
import com.comet.opik.infrastructure.TestSuiteConfig;
import com.comet.opik.infrastructure.auth.FixedOrganizationResolver;
import com.comet.opik.infrastructure.llm.antropic.AnthropicModelName;
import com.comet.opik.infrastructure.llm.gemini.GeminiModelName;
import com.comet.opik.infrastructure.llm.openai.OpenaiModelName;
import com.comet.opik.utils.JsonUtils;
import com.fasterxml.uuid.Generators;
import dev.langchain4j.data.message.ChatMessageType;
import org.apache.commons.lang3.RandomStringUtils;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import reactor.core.publisher.Mono;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@DisplayName("TestSuiteAssertionSampler Test")
class TestSuiteAssertionSamplerTest {

    @Nested
    @DisplayName("onTracesCreated integration")
    @ExtendWith(MockitoExtension.class)
    class OnTracesCreated {

        @Mock
        DatasetItemService datasetItemService;

        @Mock
        DatasetVersionService datasetVersionService;

        @Mock
        OnlineScorePublisher onlineScorePublisher;

        @Mock
        IdGenerator idGenerator;

        @Mock
        LlmProviderApiKeyService llmProviderApiKeyService;

        @Mock
        TestSuiteAssertionCounterService testSuiteAssertionCounterService;

        private TestSuiteAssertionSampler sampler;

        @org.junit.jupiter.api.BeforeEach
        void setUp() {
            var testSuiteConfig = new TestSuiteConfig();
            var evaluatorMapper = new TestSuiteEvaluatorMapper(testSuiteConfig);
            var openAiKey = ProviderApiKey.builder()
                    .provider(LlmProvider.OPEN_AI)
                    .build();
            lenient().when(llmProviderApiKeyService.find(any(String.class)))
                    .thenReturn(new ProviderApiKey.ProviderApiKeyPage(1, 1, 1, List.of(openAiKey), List.of()));
            sampler = new TestSuiteAssertionSampler(
                    datasetItemService, datasetVersionService, onlineScorePublisher, idGenerator,
                    testSuiteConfig, evaluatorMapper, llmProviderApiKeyService, testSuiteAssertionCounterService);

            // enqueueMessage is reactive now; the sampler composes it into the scoring chain.
            lenient().when(onlineScorePublisher.enqueueMessage(any(), any(), any())).thenReturn(Mono.empty());
        }

        @Test
        @DisplayName("calls resolveVersionId when version hash is present in trace metadata")
        void callsResolveVersionId() {
            UUID datasetId = Generators.timeBasedEpochGenerator().generate();
            UUID versionId = Generators.timeBasedEpochGenerator().generate();
            String workspaceId = "test-workspace";
            String userName = "test-user";
            String versionHash = "abc123";

            var datasetVersion = DatasetVersion.builder()
                    .id(versionId)
                    .datasetId(datasetId)
                    .versionHash(versionHash)
                    .evaluators(List.of())
                    .build();

            when(datasetVersionService.resolveVersionId(workspaceId, datasetId, versionHash))
                    .thenReturn(versionId);
            when(datasetVersionService.getVersionById(workspaceId, datasetId, versionId))
                    .thenReturn(datasetVersion);
            when(datasetItemService.get(any(UUID.class), eq(versionId)))
                    .thenReturn(Mono.just(DatasetItem.builder().id(UUID.randomUUID()).build()));

            var datasetItemId = Generators.timeBasedEpochGenerator().generate();
            var metadata = JsonUtils.getJsonNodeFromString(
                    "{\"test_suite_dataset_id\": \"%s\", \"test_suite_dataset_version_hash\": \"%s\", \"test_suite_dataset_item_id\": \"%s\"}"
                            .formatted(datasetId, versionHash, datasetItemId));

            var trace = Trace.builder()
                    .id(Generators.timeBasedEpochGenerator().generate())
                    .projectId(Generators.timeBasedEpochGenerator().generate())
                    .name("test-trace")
                    .startTime(Instant.now())
                    .endTime(Instant.now())
                    .input(JsonUtils.getJsonNodeFromString("{\"messages\": [\"hello\"]}"))
                    .output(JsonUtils.getJsonNodeFromString("{\"output\": \"world\"}"))
                    .metadata(metadata)
                    .build();

            var event = new TracesCreated(List.of(trace), workspaceId, userName);
            sampler.onTracesCreated(event);

            verify(datasetVersionService).resolveVersionId(workspaceId, datasetId, versionHash);
        }

        private Trace traceWithOneItemEvaluator(String workspaceId) {
            UUID datasetId = Generators.timeBasedEpochGenerator().generate();
            UUID versionId = Generators.timeBasedEpochGenerator().generate();
            UUID datasetItemId = Generators.timeBasedEpochGenerator().generate();
            UUID ruleId = Generators.timeBasedEpochGenerator().generate();
            String versionHash = "abc123";

            var evaluatorConfig = new LlmAsJudgeCode(
                    LlmAsJudgeModelParameters.builder().name("gpt-4o-mini").build(),
                    List.of(LlmAsJudgeMessage.builder()
                            .role(ChatMessageType.USER)
                            .content("Evaluate {input}")
                            .build()),
                    Map.of("input", "input"),
                    List.of(LlmAsJudgeOutputSchema.builder()
                            .name("check")
                            .type(LlmAsJudgeOutputSchemaType.BOOLEAN)
                            .description("Is it correct?")
                            .build()));

            var itemEvaluator = EvaluatorItem.builder()
                    .name("item-evaluator")
                    .type(EvaluatorType.LLM_JUDGE)
                    .config(JsonUtils.getJsonNodeFromString(JsonUtils.writeValueAsString(evaluatorConfig)))
                    .build();

            var datasetVersion = DatasetVersion.builder()
                    .id(versionId)
                    .datasetId(datasetId)
                    .versionHash(versionHash)
                    .evaluators(List.of())
                    .build();

            when(datasetVersionService.resolveVersionId(workspaceId, datasetId, versionHash))
                    .thenReturn(versionId);
            when(datasetVersionService.getVersionById(workspaceId, datasetId, versionId))
                    .thenReturn(datasetVersion);
            when(datasetItemService.get(datasetItemId, versionId))
                    .thenReturn(Mono.just(DatasetItem.builder()
                            .id(datasetItemId)
                            .evaluators(List.of(itemEvaluator))
                            .build()));
            when(idGenerator.generateId()).thenReturn(ruleId);

            var metadata = JsonUtils.getJsonNodeFromString(
                    "{\"test_suite_dataset_id\": \"%s\", \"test_suite_dataset_version_hash\": \"%s\", \"test_suite_dataset_item_id\": \"%s\"}"
                            .formatted(datasetId, versionHash, datasetItemId));

            var trace = Trace.builder()
                    .id(Generators.timeBasedEpochGenerator().generate())
                    .projectId(Generators.timeBasedEpochGenerator().generate())
                    .name("test-trace")
                    .startTime(Instant.now())
                    .endTime(Instant.now())
                    .input(JsonUtils.getJsonNodeFromString("{\"messages\": [\"hello\"]}"))
                    .output(JsonUtils.getJsonNodeFromString("{\"output\": \"world\"}"))
                    .metadata(metadata)
                    .build();
            return trace;
        }

        @Test
        @DisplayName("includes item-level evaluators in scoring messages")
        void includesItemLevelEvaluators() {
            String workspaceId = "test-workspace";
            String userName = "test-user";
            var trace = traceWithOneItemEvaluator(workspaceId);

            var event = new TracesCreated(List.of(trace), workspaceId, userName);
            sampler.onTracesCreated(event);

            @SuppressWarnings("unchecked")
            ArgumentCaptor<List<TraceToScoreLlmAsJudge>> captor = ArgumentCaptor.forClass(List.class);
            verify(onlineScorePublisher).enqueueMessage(captor.capture(), eq(AutomationRuleEvaluatorType.LLM_AS_JUDGE),
                    isNull());

            List<TraceToScoreLlmAsJudge> messages = captor.getValue();
            assertThat(messages).hasSize(1);

            var message = messages.getFirst();
            assertThat(message.categoryName()).isEqualTo("suite_assertion");
            assertThat(message.trace().id()).isEqualTo(trace.id());
            assertThat(message.ruleName()).isEqualTo("item-evaluator");
            assertThat(message.llmAsJudgeCode().model().name()).isEqualTo("gpt-6-luna");
            assertThat(message.llmAsJudgeCode().schema()).hasSize(1);
            // Schema names are renamed to stable assertion_N keys
            assertThat(message.llmAsJudgeCode().schema().getFirst().name()).isEqualTo("assertion_1");
            // Original name becomes the description for scoreNameMapping
            assertThat(message.llmAsJudgeCode().schema().getFirst().description()).isEqualTo("check");

            // Verify assertions variable was injected with renamed schema
            assertThat(message.llmAsJudgeCode().variables()).containsKey("assertions");
            String assertionsValue = message.llmAsJudgeCode().variables().get("assertions").toString();
            assertThat(assertionsValue).contains("assertion_1");
            assertThat(assertionsValue).contains("check");

            // Verify score name mapping: assertion_1 → original name ("check")
            assertThat(message.scoreNameMapping()).containsEntry("assertion_1", "check");
        }

        @Test
        @DisplayName("judge messages are enqueued with the organization of the traces' event")
        void judgeMessagesCarryTheEventsOrganization() {
            var workspaceId = UUID.randomUUID().toString();
            var userName = RandomStringUtils.secure().nextAlphanumeric(10);
            var organizationId = UUID.randomUUID().toString();
            var resolver = FixedOrganizationResolver.of(organizationId);
            var trace = traceWithOneItemEvaluator(workspaceId);
            var event = TracesCreated.builder().traces(List.of(trace)).workspaceId(workspaceId).userName(userName);

            sampler.onTracesCreated(event.build());
            sampler.onTracesCreated(event.organizationId(resolver.organizationId()).build());

            @SuppressWarnings("unchecked")
            ArgumentCaptor<List<TraceToScoreLlmAsJudge>> messages = ArgumentCaptor.forClass(List.class);
            ArgumentCaptor<String> organizationIds = ArgumentCaptor.forClass(String.class);
            verify(onlineScorePublisher, times(2)).enqueueMessage(messages.capture(),
                    eq(AutomationRuleEvaluatorType.LLM_AS_JUDGE), organizationIds.capture());
            assertThat(messages.getAllValues().getLast()).isEqualTo(messages.getAllValues().getFirst());
            assertThat(organizationIds.getAllValues()).containsExactly(null, organizationId);
            assertThat(resolver.lookups()).isOne();
        }

        @Test
        @DisplayName("looks the organization up only when there is a judge message to enqueue")
        void noLookupWithoutAJudgeMessage() {
            var workspaceId = UUID.randomUUID().toString();
            var resolver = FixedOrganizationResolver.of(UUID.randomUUID().toString());
            var trace = Trace.builder()
                    .id(Generators.timeBasedEpochGenerator().generate())
                    .projectId(Generators.timeBasedEpochGenerator().generate())
                    .name(RandomStringUtils.secure().nextAlphanumeric(10))
                    .startTime(Instant.now())
                    .endTime(Instant.now())
                    .build();

            sampler.onTracesCreated(TracesCreated.builder()
                    .traces(List.of(trace))
                    .workspaceId(workspaceId)
                    .userName(RandomStringUtils.secure().nextAlphanumeric(10))
                    .organizationId(resolver.organizationId())
                    .build());

            verify(onlineScorePublisher, never()).enqueueMessage(any(), any(), any());
            assertThat(resolver.lookups()).isZero();
        }

        @Test
        @DisplayName("combines dataset-level and item-level evaluators")
        void combinesDatasetAndItemEvaluators() {
            UUID datasetId = Generators.timeBasedEpochGenerator().generate();
            UUID versionId = Generators.timeBasedEpochGenerator().generate();
            UUID datasetItemId = Generators.timeBasedEpochGenerator().generate();
            UUID ruleId = Generators.timeBasedEpochGenerator().generate();
            String workspaceId = "test-workspace";
            String userName = "test-user";
            String versionHash = "abc123";

            var evaluatorConfig = new LlmAsJudgeCode(
                    LlmAsJudgeModelParameters.builder().name("gpt-4o-mini").build(),
                    List.of(LlmAsJudgeMessage.builder()
                            .role(ChatMessageType.USER)
                            .content("Evaluate {input}")
                            .build()),
                    Map.of("input", "input"),
                    List.of(LlmAsJudgeOutputSchema.builder()
                            .name("check")
                            .type(LlmAsJudgeOutputSchemaType.BOOLEAN)
                            .description("Is it correct?")
                            .build()));

            var datasetEvaluator = EvaluatorItem.builder()
                    .name("dataset-evaluator")
                    .type(EvaluatorType.LLM_JUDGE)
                    .config(JsonUtils.getJsonNodeFromString(JsonUtils.writeValueAsString(evaluatorConfig)))
                    .build();

            var itemEvaluator = EvaluatorItem.builder()
                    .name("item-evaluator")
                    .type(EvaluatorType.LLM_JUDGE)
                    .config(JsonUtils.getJsonNodeFromString(JsonUtils.writeValueAsString(evaluatorConfig)))
                    .build();

            var datasetVersion = DatasetVersion.builder()
                    .id(versionId)
                    .datasetId(datasetId)
                    .versionHash(versionHash)
                    .evaluators(List.of(datasetEvaluator))
                    .build();

            when(datasetVersionService.resolveVersionId(workspaceId, datasetId, versionHash))
                    .thenReturn(versionId);
            when(datasetVersionService.getVersionById(workspaceId, datasetId, versionId))
                    .thenReturn(datasetVersion);
            when(datasetItemService.get(datasetItemId, versionId))
                    .thenReturn(Mono.just(DatasetItem.builder()
                            .id(datasetItemId)
                            .evaluators(List.of(itemEvaluator))
                            .build()));
            when(idGenerator.generateId()).thenReturn(ruleId);

            var metadata = JsonUtils.getJsonNodeFromString(
                    "{\"test_suite_dataset_id\": \"%s\", \"test_suite_dataset_version_hash\": \"%s\", \"test_suite_dataset_item_id\": \"%s\"}"
                            .formatted(datasetId, versionHash, datasetItemId));

            var trace = Trace.builder()
                    .id(Generators.timeBasedEpochGenerator().generate())
                    .projectId(Generators.timeBasedEpochGenerator().generate())
                    .name("test-trace")
                    .startTime(Instant.now())
                    .endTime(Instant.now())
                    .input(JsonUtils.getJsonNodeFromString("{\"messages\": [\"hello\"]}"))
                    .output(JsonUtils.getJsonNodeFromString("{\"output\": \"world\"}"))
                    .metadata(metadata)
                    .build();

            var event = new TracesCreated(List.of(trace), workspaceId, userName);
            sampler.onTracesCreated(event);

            @SuppressWarnings("unchecked")
            ArgumentCaptor<List<TraceToScoreLlmAsJudge>> captor = ArgumentCaptor.forClass(List.class);
            verify(onlineScorePublisher).enqueueMessage(captor.capture(), eq(AutomationRuleEvaluatorType.LLM_AS_JUDGE),
                    isNull());

            List<TraceToScoreLlmAsJudge> messages = captor.getValue();
            assertThat(messages).hasSize(2);
        }

        @Test
        @DisplayName("decrements counter when test_suite_dataset_id is missing from metadata")
        void decrementsCounterWhenDatasetIdMissing() {
            UUID experimentId = Generators.timeBasedEpochGenerator().generate();
            String workspaceId = "test-workspace";
            String userName = "test-user";

            when(testSuiteAssertionCounterService.decrementAndFinishIfComplete(any(), any()))
                    .thenReturn(Mono.empty());

            var metadata = JsonUtils.getJsonNodeFromString(
                    "{\"test_suite_experiment_id\": \"%s\"}".formatted(experimentId));

            var trace = Trace.builder()
                    .id(Generators.timeBasedEpochGenerator().generate())
                    .projectId(Generators.timeBasedEpochGenerator().generate())
                    .name("test-trace")
                    .startTime(Instant.now())
                    .endTime(Instant.now())
                    .input(JsonUtils.getJsonNodeFromString("{\"messages\": [\"hello\"]}"))
                    .output(JsonUtils.getJsonNodeFromString("{\"output\": \"world\"}"))
                    .metadata(metadata)
                    .build();

            var event = new TracesCreated(List.of(trace), workspaceId, userName);
            sampler.onTracesCreated(event);

            verify(testSuiteAssertionCounterService).decrementAndFinishIfComplete(workspaceId, experimentId);
            verify(onlineScorePublisher, never()).enqueueMessage(any(), any(), any());
        }

        @Test
        @DisplayName("skips trace when test_suite_dataset_item_id is missing from metadata")
        void skipsTraceWhenDatasetItemIdMissing() {
            UUID datasetId = Generators.timeBasedEpochGenerator().generate();
            UUID versionId = Generators.timeBasedEpochGenerator().generate();
            String workspaceId = "test-workspace";
            String userName = "test-user";
            String versionHash = "abc123";

            // Version has evaluators — if the skip check is removed, messages would be
            // enqueued and the never() assertion below would catch the regression.
            var evaluatorConfig = new LlmAsJudgeCode(
                    LlmAsJudgeModelParameters.builder().name("gpt-4o-mini").build(),
                    List.of(LlmAsJudgeMessage.builder()
                            .role(ChatMessageType.USER)
                            .content("Evaluate {input}")
                            .build()),
                    Map.of("input", "input"),
                    List.of(LlmAsJudgeOutputSchema.builder()
                            .name("check")
                            .type(LlmAsJudgeOutputSchemaType.BOOLEAN)
                            .description("Is it correct?")
                            .build()));

            var datasetEvaluator = EvaluatorItem.builder()
                    .name("version-evaluator")
                    .type(EvaluatorType.LLM_JUDGE)
                    .config(JsonUtils.getJsonNodeFromString(JsonUtils.writeValueAsString(evaluatorConfig)))
                    .build();

            var datasetVersion = DatasetVersion.builder()
                    .id(versionId)
                    .datasetId(datasetId)
                    .versionHash(versionHash)
                    .evaluators(List.of(datasetEvaluator))
                    .build();

            var metadata = JsonUtils.getJsonNodeFromString(
                    "{\"test_suite_dataset_id\": \"%s\", \"test_suite_dataset_version_hash\": \"%s\"}"
                            .formatted(datasetId, versionHash));

            var trace = Trace.builder()
                    .id(Generators.timeBasedEpochGenerator().generate())
                    .projectId(Generators.timeBasedEpochGenerator().generate())
                    .name("test-trace")
                    .startTime(Instant.now())
                    .endTime(Instant.now())
                    .input(JsonUtils.getJsonNodeFromString("{\"messages\": [\"hello\"]}"))
                    .output(JsonUtils.getJsonNodeFromString("{\"output\": \"world\"}"))
                    .metadata(metadata)
                    .build();

            var event = new TracesCreated(List.of(trace), workspaceId, userName);
            sampler.onTracesCreated(event);

            verify(onlineScorePublisher, never()).enqueueMessage(any(), any(), any());
            verify(datasetItemService, never()).get(any(UUID.class), any());
        }

        @Test
        @DisplayName("each trace gets only its own item-level assertions, no leakage between items")
        void assertionsDoNotLeakBetweenItems() {
            UUID datasetId = Generators.timeBasedEpochGenerator().generate();
            UUID versionId = Generators.timeBasedEpochGenerator().generate();
            UUID itemId1 = Generators.timeBasedEpochGenerator().generate();
            UUID itemId2 = Generators.timeBasedEpochGenerator().generate();
            UUID ruleId = Generators.timeBasedEpochGenerator().generate();
            String workspaceId = "test-workspace";
            String userName = "test-user";
            String versionHash = "abc123";

            // Item 1 evaluator: 2 assertions (grammar, spelling)
            var item1EvalConfig = new LlmAsJudgeCode(
                    LlmAsJudgeModelParameters.builder().name("gpt-4o-mini").build(),
                    List.of(LlmAsJudgeMessage.builder()
                            .role(ChatMessageType.USER)
                            .content("Evaluate: {assertions}")
                            .build()),
                    Map.of(),
                    List.of(
                            LlmAsJudgeOutputSchema.builder()
                                    .name("grammar_ok")
                                    .type(LlmAsJudgeOutputSchemaType.BOOLEAN)
                                    .description("Grammar is correct")
                                    .build(),
                            LlmAsJudgeOutputSchema.builder()
                                    .name("spelling_ok")
                                    .type(LlmAsJudgeOutputSchemaType.BOOLEAN)
                                    .description("Spelling is correct")
                                    .build()));

            // Item 2 evaluator: 3 different assertions (tone, length, clarity)
            var item2EvalConfig = new LlmAsJudgeCode(
                    LlmAsJudgeModelParameters.builder().name("gpt-4o-mini").build(),
                    List.of(LlmAsJudgeMessage.builder()
                            .role(ChatMessageType.USER)
                            .content("Evaluate: {assertions}")
                            .build()),
                    Map.of(),
                    List.of(
                            LlmAsJudgeOutputSchema.builder()
                                    .name("tone_ok")
                                    .type(LlmAsJudgeOutputSchemaType.BOOLEAN)
                                    .description("Tone is appropriate")
                                    .build(),
                            LlmAsJudgeOutputSchema.builder()
                                    .name("length_ok")
                                    .type(LlmAsJudgeOutputSchemaType.BOOLEAN)
                                    .description("Length is within bounds")
                                    .build(),
                            LlmAsJudgeOutputSchema.builder()
                                    .name("clarity_ok")
                                    .type(LlmAsJudgeOutputSchemaType.BOOLEAN)
                                    .description("Text is clear")
                                    .build()));

            // No dataset-level evaluators — only item-level
            var datasetVersion = DatasetVersion.builder()
                    .id(versionId)
                    .datasetId(datasetId)
                    .versionHash(versionHash)
                    .evaluators(List.of())
                    .build();

            when(datasetVersionService.resolveVersionId(workspaceId, datasetId, versionHash))
                    .thenReturn(versionId);
            when(datasetVersionService.getVersionById(workspaceId, datasetId, versionId))
                    .thenReturn(datasetVersion);
            when(datasetItemService.get(itemId1, versionId))
                    .thenReturn(Mono.just(DatasetItem.builder()
                            .id(itemId1)
                            .evaluators(List.of(EvaluatorItem.builder()
                                    .name("item1-eval")
                                    .type(EvaluatorType.LLM_JUDGE)
                                    .config(JsonUtils.getJsonNodeFromString(
                                            JsonUtils.writeValueAsString(item1EvalConfig)))
                                    .build()))
                            .build()));
            when(datasetItemService.get(itemId2, versionId))
                    .thenReturn(Mono.just(DatasetItem.builder()
                            .id(itemId2)
                            .evaluators(List.of(EvaluatorItem.builder()
                                    .name("item2-eval")
                                    .type(EvaluatorType.LLM_JUDGE)
                                    .config(JsonUtils.getJsonNodeFromString(
                                            JsonUtils.writeValueAsString(item2EvalConfig)))
                                    .build()))
                            .build()));
            when(idGenerator.generateId()).thenReturn(ruleId);

            var trace1 = buildTrace(datasetId, versionHash, itemId1);
            var trace2 = buildTrace(datasetId, versionHash, itemId2);

            var event = new TracesCreated(List.of(trace1, trace2), workspaceId, userName);
            sampler.onTracesCreated(event);

            @SuppressWarnings("unchecked")
            ArgumentCaptor<List<TraceToScoreLlmAsJudge>> captor = ArgumentCaptor.forClass(List.class);
            verify(onlineScorePublisher).enqueueMessage(captor.capture(),
                    eq(AutomationRuleEvaluatorType.LLM_AS_JUDGE), isNull());

            List<TraceToScoreLlmAsJudge> messages = captor.getValue();
            assertThat(messages).hasSize(2);

            // Find message for each trace
            var msg1 = messages.stream()
                    .filter(m -> m.trace().id().equals(trace1.id()))
                    .findFirst().orElseThrow();
            var msg2 = messages.stream()
                    .filter(m -> m.trace().id().equals(trace2.id()))
                    .findFirst().orElseThrow();

            // Item 1: should have exactly 2 schema fields renamed to assertion_1, assertion_2
            assertThat(msg1.llmAsJudgeCode().schema()).hasSize(2);
            assertThat(msg1.scoreNameMapping()).hasSize(2);
            // scoreNameMapping maps assertion_N → original schema name
            assertThat(msg1.scoreNameMapping()).containsEntry("assertion_1", "grammar_ok");
            assertThat(msg1.scoreNameMapping()).containsEntry("assertion_2", "spelling_ok");

            // Item 1: assertions variable should contain only its 2 assertions
            String assertions1 = msg1.llmAsJudgeCode().variables().get("assertions");
            assertThat(assertions1).contains("assertion_1");
            assertThat(assertions1).contains("assertion_2");
            assertThat(assertions1).contains("grammar_ok");
            assertThat(assertions1).contains("spelling_ok");
            // Must not contain item 2's assertion descriptions
            assertThat(assertions1).doesNotContain("tone_ok");
            assertThat(assertions1).doesNotContain("length_ok");
            assertThat(assertions1).doesNotContain("clarity_ok");

            // Item 2: should have exactly 3 schema fields renamed to assertion_1..3
            assertThat(msg2.llmAsJudgeCode().schema()).hasSize(3);
            assertThat(msg2.scoreNameMapping()).hasSize(3);
            assertThat(msg2.scoreNameMapping()).containsEntry("assertion_1", "tone_ok");
            assertThat(msg2.scoreNameMapping()).containsEntry("assertion_2", "length_ok");
            assertThat(msg2.scoreNameMapping()).containsEntry("assertion_3", "clarity_ok");

            // Item 2: assertions variable should contain only its 3 assertions
            String assertions2 = msg2.llmAsJudgeCode().variables().get("assertions");
            assertThat(assertions2).contains("assertion_1");
            assertThat(assertions2).contains("assertion_2");
            assertThat(assertions2).contains("assertion_3");
            assertThat(assertions2).contains("tone_ok");
            // Must not contain item 1's assertion descriptions
            assertThat(assertions2).doesNotContain("grammar_ok");
            assertThat(assertions2).doesNotContain("spelling_ok");
        }

        @Test
        @DisplayName("dataset-level evaluator assertions are consistent across all traces")
        void datasetLevelAssertionsConsistentAcrossTraces() {
            UUID datasetId = Generators.timeBasedEpochGenerator().generate();
            UUID versionId = Generators.timeBasedEpochGenerator().generate();
            UUID itemId1 = Generators.timeBasedEpochGenerator().generate();
            UUID itemId2 = Generators.timeBasedEpochGenerator().generate();
            UUID ruleId = Generators.timeBasedEpochGenerator().generate();
            String workspaceId = "test-workspace";
            String userName = "test-user";
            String versionHash = "abc123";

            // Dataset-level evaluator with 2 assertions
            var datasetEvalConfig = new LlmAsJudgeCode(
                    LlmAsJudgeModelParameters.builder().name("gpt-4o-mini").build(),
                    List.of(LlmAsJudgeMessage.builder()
                            .role(ChatMessageType.USER)
                            .content("Evaluate: {assertions}")
                            .build()),
                    Map.of(),
                    List.of(
                            LlmAsJudgeOutputSchema.builder()
                                    .name("relevance")
                                    .type(LlmAsJudgeOutputSchemaType.BOOLEAN)
                                    .description("Response is relevant")
                                    .build(),
                            LlmAsJudgeOutputSchema.builder()
                                    .name("accuracy")
                                    .type(LlmAsJudgeOutputSchemaType.BOOLEAN)
                                    .description("Response is accurate")
                                    .build()));

            var datasetVersion = DatasetVersion.builder()
                    .id(versionId)
                    .datasetId(datasetId)
                    .versionHash(versionHash)
                    .evaluators(List.of(EvaluatorItem.builder()
                            .name("dataset-eval")
                            .type(EvaluatorType.LLM_JUDGE)
                            .config(JsonUtils.getJsonNodeFromString(
                                    JsonUtils.writeValueAsString(datasetEvalConfig)))
                            .build()))
                    .build();

            when(datasetVersionService.resolveVersionId(workspaceId, datasetId, versionHash))
                    .thenReturn(versionId);
            when(datasetVersionService.getVersionById(workspaceId, datasetId, versionId))
                    .thenReturn(datasetVersion);
            // Items with no evaluators
            when(datasetItemService.get(itemId1, versionId))
                    .thenReturn(Mono.just(DatasetItem.builder().id(itemId1).build()));
            when(datasetItemService.get(itemId2, versionId))
                    .thenReturn(Mono.just(DatasetItem.builder().id(itemId2).build()));
            when(idGenerator.generateId()).thenReturn(ruleId);

            var trace1 = buildTrace(datasetId, versionHash, itemId1);
            var trace2 = buildTrace(datasetId, versionHash, itemId2);

            var event = new TracesCreated(List.of(trace1, trace2), workspaceId, userName);
            sampler.onTracesCreated(event);

            @SuppressWarnings("unchecked")
            ArgumentCaptor<List<TraceToScoreLlmAsJudge>> captor = ArgumentCaptor.forClass(List.class);
            verify(onlineScorePublisher).enqueueMessage(captor.capture(),
                    eq(AutomationRuleEvaluatorType.LLM_AS_JUDGE), isNull());

            List<TraceToScoreLlmAsJudge> messages = captor.getValue();
            assertThat(messages).hasSize(2);

            // Both traces should have exactly 2 assertions renamed to assertion_1, assertion_2
            for (var msg : messages) {
                assertThat(msg.llmAsJudgeCode().schema()).hasSize(2);
                assertThat(msg.scoreNameMapping()).hasSize(2);
                assertThat(msg.scoreNameMapping()).containsEntry("assertion_1", "relevance");
                assertThat(msg.scoreNameMapping()).containsEntry("assertion_2", "accuracy");

                String assertions = msg.llmAsJudgeCode().variables().get("assertions");
                assertThat(assertions).contains("assertion_1");
                assertThat(assertions).contains("assertion_2");
                assertThat(assertions).contains("relevance");
                assertThat(assertions).contains("accuracy");
            }
        }

        @Test
        @DisplayName("fetches item evaluators from requested version, not latest")
        void fetchesItemEvaluatorsFromRequestedVersionNotLatest() {
            UUID datasetId = Generators.timeBasedEpochGenerator().generate();
            UUID v2VersionId = Generators.timeBasedEpochGenerator().generate();
            UUID datasetItemId = Generators.timeBasedEpochGenerator().generate();
            UUID ruleId = Generators.timeBasedEpochGenerator().generate();
            String workspaceId = "test-workspace";
            String userName = "test-user";
            String v2VersionHash = "version2hash";

            var evaluatorConfig = new LlmAsJudgeCode(
                    LlmAsJudgeModelParameters.builder().name("gpt-4o-mini").build(),
                    List.of(LlmAsJudgeMessage.builder()
                            .role(ChatMessageType.USER)
                            .content("Evaluate {input}")
                            .build()),
                    Map.of("input", "input"),
                    List.of(LlmAsJudgeOutputSchema.builder()
                            .name("v2_check")
                            .type(LlmAsJudgeOutputSchemaType.BOOLEAN)
                            .description("V2 assertion")
                            .build()));

            var v2Evaluator = EvaluatorItem.builder()
                    .name("v2-evaluator")
                    .type(EvaluatorType.LLM_JUDGE)
                    .config(JsonUtils.getJsonNodeFromString(JsonUtils.writeValueAsString(evaluatorConfig)))
                    .build();

            var v2Version = DatasetVersion.builder()
                    .id(v2VersionId)
                    .datasetId(datasetId)
                    .versionHash(v2VersionHash)
                    .evaluators(List.of())
                    .build();

            when(datasetVersionService.resolveVersionId(workspaceId, datasetId, v2VersionHash))
                    .thenReturn(v2VersionId);
            when(datasetVersionService.getVersionById(workspaceId, datasetId, v2VersionId))
                    .thenReturn(v2Version);

            // Mock only the two-arg call with v2VersionId — if the code calls
            // the single-arg get() or passes the wrong versionId, the mock won't
            // match and the test will fail (Mono.empty → no messages enqueued).
            when(datasetItemService.get(datasetItemId, v2VersionId))
                    .thenReturn(Mono.just(DatasetItem.builder()
                            .id(datasetItemId)
                            .evaluators(List.of(v2Evaluator))
                            .build()));
            when(idGenerator.generateId()).thenReturn(ruleId);

            var metadata = JsonUtils.getJsonNodeFromString(
                    "{\"test_suite_dataset_id\": \"%s\", \"test_suite_dataset_version_hash\": \"%s\", \"test_suite_dataset_item_id\": \"%s\"}"
                            .formatted(datasetId, v2VersionHash, datasetItemId));

            var trace = Trace.builder()
                    .id(Generators.timeBasedEpochGenerator().generate())
                    .projectId(Generators.timeBasedEpochGenerator().generate())
                    .name("test-trace")
                    .startTime(Instant.now())
                    .endTime(Instant.now())
                    .input(JsonUtils.getJsonNodeFromString("{\"messages\": [\"hello\"]}"))
                    .output(JsonUtils.getJsonNodeFromString("{\"output\": \"world\"}"))
                    .metadata(metadata)
                    .build();

            var event = new TracesCreated(List.of(trace), workspaceId, userName);
            sampler.onTracesCreated(event);

            // Verify the version-aware get was called with the correct versionId
            verify(datasetItemService).get(datasetItemId, v2VersionId);
            verify(datasetItemService, never()).get(any(UUID.class));

            @SuppressWarnings("unchecked")
            ArgumentCaptor<List<TraceToScoreLlmAsJudge>> captor = ArgumentCaptor.forClass(List.class);
            verify(onlineScorePublisher).enqueueMessage(captor.capture(),
                    eq(AutomationRuleEvaluatorType.LLM_AS_JUDGE), isNull());

            List<TraceToScoreLlmAsJudge> messages = captor.getValue();
            assertThat(messages).hasSize(1);
            assertThat(messages.getFirst().ruleName()).isEqualTo("v2-evaluator");
            assertThat(messages.getFirst().scoreNameMapping()).containsEntry("assertion_1", "v2_check");
        }

        private Trace buildTrace(UUID datasetId, String versionHash, UUID datasetItemId) {
            var metadata = JsonUtils.getJsonNodeFromString(
                    "{\"test_suite_dataset_id\": \"%s\", \"test_suite_dataset_version_hash\": \"%s\", \"test_suite_dataset_item_id\": \"%s\"}"
                            .formatted(datasetId, versionHash, datasetItemId));
            return Trace.builder()
                    .id(Generators.timeBasedEpochGenerator().generate())
                    .projectId(Generators.timeBasedEpochGenerator().generate())
                    .name("test-trace")
                    .startTime(Instant.now())
                    .endTime(Instant.now())
                    .input(JsonUtils.getJsonNodeFromString("{\"messages\": [\"hello\"]}"))
                    .output(JsonUtils.getJsonNodeFromString("{\"output\": \"world\"}"))
                    .metadata(metadata)
                    .build();
        }

        @Test
        @DisplayName("incomplete trace decrements counter immediately, complete trace proceeds to scoring")
        void incompleteTraceDecrementsCounterCompleteProceedsToScoring() {
            UUID datasetId = Generators.timeBasedEpochGenerator().generate();
            UUID versionId = Generators.timeBasedEpochGenerator().generate();
            UUID datasetItemId = Generators.timeBasedEpochGenerator().generate();
            UUID experimentId = Generators.timeBasedEpochGenerator().generate();
            UUID ruleId = Generators.timeBasedEpochGenerator().generate();
            String workspaceId = "test-workspace";
            String userName = "test-user";
            String versionHash = "abc123";

            var evaluatorConfig = new LlmAsJudgeCode(
                    LlmAsJudgeModelParameters.builder().name("gpt-4o-mini").build(),
                    List.of(LlmAsJudgeMessage.builder()
                            .role(ChatMessageType.USER)
                            .content("Evaluate {input}")
                            .build()),
                    Map.of("input", "input"),
                    List.of(LlmAsJudgeOutputSchema.builder()
                            .name("check")
                            .type(LlmAsJudgeOutputSchemaType.BOOLEAN)
                            .description("Is it correct?")
                            .build()));

            var datasetVersion = DatasetVersion.builder()
                    .id(versionId)
                    .datasetId(datasetId)
                    .versionHash(versionHash)
                    .evaluators(List.of(EvaluatorItem.builder()
                            .name("test-evaluator")
                            .type(EvaluatorType.LLM_JUDGE)
                            .config(JsonUtils.getJsonNodeFromString(JsonUtils.writeValueAsString(evaluatorConfig)))
                            .build()))
                    .build();

            when(datasetVersionService.resolveVersionId(workspaceId, datasetId, versionHash))
                    .thenReturn(versionId);
            when(datasetVersionService.getVersionById(workspaceId, datasetId, versionId))
                    .thenReturn(datasetVersion);
            when(datasetItemService.get(datasetItemId, versionId))
                    .thenReturn(Mono.just(DatasetItem.builder().id(datasetItemId).build()));
            when(idGenerator.generateId()).thenReturn(ruleId);
            when(testSuiteAssertionCounterService.decrementAndFinishIfComplete(any(), any()))
                    .thenReturn(Mono.empty());

            var metadataWithExperiment = JsonUtils.getJsonNodeFromString(
                    "{\"test_suite_dataset_id\": \"%s\", \"test_suite_dataset_version_hash\": \"%s\", \"test_suite_dataset_item_id\": \"%s\", \"test_suite_experiment_id\": \"%s\"}"
                            .formatted(datasetId, versionHash, datasetItemId, experimentId));

            var incompleteTrace = Trace.builder()
                    .id(Generators.timeBasedEpochGenerator().generate())
                    .projectId(Generators.timeBasedEpochGenerator().generate())
                    .name("incomplete-trace")
                    .startTime(Instant.now())
                    .endTime(null)
                    .input(JsonUtils.getJsonNodeFromString("{\"messages\": [\"hello\"]}"))
                    .output(JsonUtils.getJsonNodeFromString("{\"output\": \"world\"}"))
                    .metadata(metadataWithExperiment)
                    .build();

            var completeTrace = Trace.builder()
                    .id(Generators.timeBasedEpochGenerator().generate())
                    .projectId(Generators.timeBasedEpochGenerator().generate())
                    .name("complete-trace")
                    .startTime(Instant.now())
                    .endTime(Instant.now())
                    .input(JsonUtils.getJsonNodeFromString("{\"messages\": [\"hello\"]}"))
                    .output(JsonUtils.getJsonNodeFromString("{\"output\": \"world\"}"))
                    .metadata(metadataWithExperiment)
                    .build();

            var event = new TracesCreated(List.of(incompleteTrace, completeTrace), workspaceId, userName);
            sampler.onTracesCreated(event);

            // Incomplete trace should trigger immediate counter decrement
            verify(testSuiteAssertionCounterService).decrementAndFinishIfComplete(workspaceId, experimentId);

            // Complete trace should proceed to scoring
            @SuppressWarnings("unchecked")
            ArgumentCaptor<List<TraceToScoreLlmAsJudge>> captor = ArgumentCaptor.forClass(List.class);
            verify(onlineScorePublisher).enqueueMessage(captor.capture(),
                    eq(AutomationRuleEvaluatorType.LLM_AS_JUDGE), isNull());

            List<TraceToScoreLlmAsJudge> messages = captor.getValue();
            assertThat(messages).hasSize(1);
            assertThat(messages.getFirst().trace().id()).isEqualTo(completeTrace.id());
        }

        @Test
        @DisplayName("TracesCreated fires only on insert so a trace is processed exactly once — no double-decrement")
        void traceProcessedExactlyOncePerEvent() {
            UUID datasetId = Generators.timeBasedEpochGenerator().generate();
            UUID versionId = Generators.timeBasedEpochGenerator().generate();
            UUID datasetItemId = Generators.timeBasedEpochGenerator().generate();
            UUID experimentId = Generators.timeBasedEpochGenerator().generate();
            UUID traceId = Generators.timeBasedEpochGenerator().generate();
            UUID projectId = Generators.timeBasedEpochGenerator().generate();
            UUID ruleId = Generators.timeBasedEpochGenerator().generate();
            String workspaceId = "test-workspace";
            String userName = "test-user";
            String versionHash = "abc123";

            var evaluatorConfig = new LlmAsJudgeCode(
                    LlmAsJudgeModelParameters.builder().name("gpt-4o-mini").build(),
                    List.of(LlmAsJudgeMessage.builder()
                            .role(ChatMessageType.USER)
                            .content("Evaluate {input}")
                            .build()),
                    Map.of("input", "input"),
                    List.of(LlmAsJudgeOutputSchema.builder()
                            .name("check")
                            .type(LlmAsJudgeOutputSchemaType.BOOLEAN)
                            .description("Is it correct?")
                            .build()));

            var datasetVersion = DatasetVersion.builder()
                    .id(versionId)
                    .datasetId(datasetId)
                    .versionHash(versionHash)
                    .evaluators(List.of(EvaluatorItem.builder()
                            .name("test-evaluator")
                            .type(EvaluatorType.LLM_JUDGE)
                            .config(JsonUtils.getJsonNodeFromString(JsonUtils.writeValueAsString(evaluatorConfig)))
                            .build()))
                    .build();

            when(datasetVersionService.resolveVersionId(workspaceId, datasetId, versionHash))
                    .thenReturn(versionId);
            when(datasetVersionService.getVersionById(workspaceId, datasetId, versionId))
                    .thenReturn(datasetVersion);
            when(datasetItemService.get(datasetItemId, versionId))
                    .thenReturn(Mono.just(DatasetItem.builder().id(datasetItemId).build()));
            when(idGenerator.generateId()).thenReturn(ruleId);
            when(testSuiteAssertionCounterService.decrementAndFinishIfComplete(any(), any()))
                    .thenReturn(Mono.empty());

            var metadata = JsonUtils.getJsonNodeFromString(
                    "{\"test_suite_dataset_id\": \"%s\", \"test_suite_dataset_version_hash\": \"%s\", \"test_suite_dataset_item_id\": \"%s\", \"test_suite_experiment_id\": \"%s\"}"
                            .formatted(datasetId, versionHash, datasetItemId, experimentId));

            // In production, TracesCreated fires only on insert (updates fire TracesUpdated),
            // so a trace appears here exactly once. This test verifies the partition logic:
            // incomplete traces decrement immediately, complete traces proceed to scoring.
            var incompleteTrace = Trace.builder()
                    .id(traceId)
                    .projectId(projectId)
                    .name("test-trace")
                    .startTime(Instant.now())
                    .endTime(null)
                    .input(JsonUtils.getJsonNodeFromString("{\"messages\": [\"hello\"]}"))
                    .output(JsonUtils.getJsonNodeFromString("{\"output\": \"world\"}"))
                    .metadata(metadata)
                    .build();

            sampler.onTracesCreated(new TracesCreated(List.of(incompleteTrace), workspaceId, userName));

            verify(testSuiteAssertionCounterService).decrementAndFinishIfComplete(workspaceId, experimentId);
            verify(onlineScorePublisher, never()).enqueueMessage(any(), any(), any());

            // Same trace arriving complete in a separate event — verifies scoring path
            var completeTrace = incompleteTrace.toBuilder()
                    .endTime(Instant.now())
                    .build();

            sampler.onTracesCreated(new TracesCreated(List.of(completeTrace), workspaceId, userName));
            @SuppressWarnings("unchecked")
            ArgumentCaptor<List<TraceToScoreLlmAsJudge>> captor = ArgumentCaptor.forClass(List.class);
            verify(onlineScorePublisher).enqueueMessage(captor.capture(),
                    eq(AutomationRuleEvaluatorType.LLM_AS_JUDGE), isNull());
            assertThat(captor.getValue()).hasSize(1);
            assertThat(captor.getValue().getFirst().trace().id()).isEqualTo(traceId);
        }

        @Test
        @DisplayName("falls back to latest version when test_suite_dataset_version_hash is missing")
        void fallsBackToLatestVersionWhenVersionHashMissing() {
            UUID datasetId = Generators.timeBasedEpochGenerator().generate();
            UUID versionId = Generators.timeBasedEpochGenerator().generate();
            UUID datasetItemId = Generators.timeBasedEpochGenerator().generate();
            UUID ruleId = Generators.timeBasedEpochGenerator().generate();
            String workspaceId = "test-workspace";
            String userName = "test-user";

            var evaluatorConfig = new LlmAsJudgeCode(
                    LlmAsJudgeModelParameters.builder().name("gpt-4o-mini").build(),
                    List.of(LlmAsJudgeMessage.builder()
                            .role(ChatMessageType.USER)
                            .content("Evaluate {input}")
                            .build()),
                    Map.of("input", "input"),
                    List.of(LlmAsJudgeOutputSchema.builder()
                            .name("check")
                            .type(LlmAsJudgeOutputSchemaType.BOOLEAN)
                            .description("Is it correct?")
                            .build()));

            var datasetEvaluator = EvaluatorItem.builder()
                    .name("version-evaluator")
                    .type(EvaluatorType.LLM_JUDGE)
                    .config(JsonUtils.getJsonNodeFromString(JsonUtils.writeValueAsString(evaluatorConfig)))
                    .build();

            var datasetVersion = DatasetVersion.builder()
                    .id(versionId)
                    .datasetId(datasetId)
                    .evaluators(List.of(datasetEvaluator))
                    .build();

            when(datasetVersionService.getLatestVersion(datasetId, workspaceId))
                    .thenReturn(Optional.of(datasetVersion));
            when(datasetItemService.get(datasetItemId, versionId))
                    .thenReturn(Mono.just(DatasetItem.builder().id(datasetItemId).build()));
            when(idGenerator.generateId()).thenReturn(ruleId);

            var metadata = JsonUtils.getJsonNodeFromString(
                    "{\"test_suite_dataset_id\": \"%s\", \"test_suite_dataset_item_id\": \"%s\"}"
                            .formatted(datasetId, datasetItemId));

            var trace = Trace.builder()
                    .id(Generators.timeBasedEpochGenerator().generate())
                    .projectId(Generators.timeBasedEpochGenerator().generate())
                    .name("test-trace")
                    .startTime(Instant.now())
                    .endTime(Instant.now())
                    .input(JsonUtils.getJsonNodeFromString("{\"messages\": [\"hello\"]}"))
                    .output(JsonUtils.getJsonNodeFromString("{\"output\": \"world\"}"))
                    .metadata(metadata)
                    .build();

            var event = new TracesCreated(List.of(trace), workspaceId, userName);
            sampler.onTracesCreated(event);

            verify(datasetVersionService).getLatestVersion(datasetId, workspaceId);
            verify(datasetVersionService, never()).resolveVersionId(any(), any(), any());

            @SuppressWarnings("unchecked")
            ArgumentCaptor<List<TraceToScoreLlmAsJudge>> captor = ArgumentCaptor.forClass(List.class);
            verify(onlineScorePublisher).enqueueMessage(captor.capture(), eq(AutomationRuleEvaluatorType.LLM_AS_JUDGE),
                    isNull());

            List<TraceToScoreLlmAsJudge> messages = captor.getValue();
            assertThat(messages).hasSize(1);
            assertThat(messages.getFirst().ruleName()).isEqualTo("version-evaluator");
        }

        @Test
        @DisplayName("falls back to test_suite_model from trace metadata when no provider is connected")
        void fallsBackToTraceMetadataModel() {
            UUID datasetId = Generators.timeBasedEpochGenerator().generate();
            UUID versionId = Generators.timeBasedEpochGenerator().generate();
            UUID datasetItemId = Generators.timeBasedEpochGenerator().generate();
            UUID ruleId = Generators.timeBasedEpochGenerator().generate();
            String workspaceId = "test-workspace";
            String userName = "test-user";
            String versionHash = "abc123";
            String traceModel = "custom-model-from-trace";

            // No connected providers
            when(llmProviderApiKeyService.find(workspaceId))
                    .thenReturn(new ProviderApiKey.ProviderApiKeyPage(0, 0, 0, List.of(), List.of()));

            var evaluatorConfig = new LlmAsJudgeCode(
                    LlmAsJudgeModelParameters.builder().name("placeholder").build(),
                    List.of(LlmAsJudgeMessage.builder()
                            .role(ChatMessageType.USER)
                            .content("Evaluate {input}")
                            .build()),
                    Map.of("input", "input"),
                    List.of(LlmAsJudgeOutputSchema.builder()
                            .name("check")
                            .type(LlmAsJudgeOutputSchemaType.BOOLEAN)
                            .description("Is it correct?")
                            .build()));

            var datasetVersion = DatasetVersion.builder()
                    .id(versionId)
                    .datasetId(datasetId)
                    .versionHash(versionHash)
                    .evaluators(List.of(EvaluatorItem.builder()
                            .name("test-evaluator")
                            .type(EvaluatorType.LLM_JUDGE)
                            .config(JsonUtils.getJsonNodeFromString(JsonUtils.writeValueAsString(evaluatorConfig)))
                            .build()))
                    .build();

            when(datasetVersionService.resolveVersionId(workspaceId, datasetId, versionHash))
                    .thenReturn(versionId);
            when(datasetVersionService.getVersionById(workspaceId, datasetId, versionId))
                    .thenReturn(datasetVersion);
            when(datasetItemService.get(datasetItemId, versionId))
                    .thenReturn(Mono.just(DatasetItem.builder().id(datasetItemId).build()));
            when(idGenerator.generateId()).thenReturn(ruleId);

            var metadata = JsonUtils.getJsonNodeFromString(
                    "{\"test_suite_dataset_id\": \"%s\", \"test_suite_dataset_version_hash\": \"%s\", \"test_suite_dataset_item_id\": \"%s\", \"test_suite_model\": \"%s\"}"
                            .formatted(datasetId, versionHash, datasetItemId, traceModel));

            var trace = Trace.builder()
                    .id(Generators.timeBasedEpochGenerator().generate())
                    .projectId(Generators.timeBasedEpochGenerator().generate())
                    .name("test-trace")
                    .startTime(Instant.now())
                    .endTime(Instant.now())
                    .input(JsonUtils.getJsonNodeFromString("{\"messages\": [\"hello\"]}"))
                    .output(JsonUtils.getJsonNodeFromString("{\"output\": \"world\"}"))
                    .metadata(metadata)
                    .build();

            var event = new TracesCreated(List.of(trace), workspaceId, userName);
            sampler.onTracesCreated(event);

            @SuppressWarnings("unchecked")
            ArgumentCaptor<List<TraceToScoreLlmAsJudge>> captor = ArgumentCaptor.forClass(List.class);
            verify(onlineScorePublisher).enqueueMessage(captor.capture(), eq(AutomationRuleEvaluatorType.LLM_AS_JUDGE),
                    isNull());

            List<TraceToScoreLlmAsJudge> messages = captor.getValue();
            assertThat(messages).hasSize(1);
            assertThat(messages.getFirst().llmAsJudgeCode().model().name()).isEqualTo(traceModel);
            assertThat(messages.getFirst().judgeFallbackModels()).isEmpty();
        }

        @Test
        @DisplayName("judges with the highest-priority provider and keeps the other connected ones as fallbacks")
        void carriesOtherConnectedProvidersAsFallbacks() {
            UUID datasetId = Generators.timeBasedEpochGenerator().generate();
            UUID versionId = Generators.timeBasedEpochGenerator().generate();
            UUID datasetItemId = Generators.timeBasedEpochGenerator().generate();
            String workspaceId = "test-workspace";
            String versionHash = "abc123";

            when(llmProviderApiKeyService.find(workspaceId))
                    .thenReturn(new ProviderApiKey.ProviderApiKeyPage(1, 3, 3, List.of(
                            ProviderApiKey.builder().provider(LlmProvider.GEMINI).build(),
                            ProviderApiKey.builder().provider(LlmProvider.OPEN_AI).build(),
                            ProviderApiKey.builder().provider(LlmProvider.ANTHROPIC).build()),
                            List.of()));

            var evaluatorConfig = new LlmAsJudgeCode(
                    LlmAsJudgeModelParameters.builder().build(),
                    List.of(LlmAsJudgeMessage.builder()
                            .role(ChatMessageType.USER)
                            .content("Evaluate {input}")
                            .build()),
                    Map.of("input", "input"),
                    List.of(LlmAsJudgeOutputSchema.builder()
                            .name("check")
                            .type(LlmAsJudgeOutputSchemaType.BOOLEAN)
                            .description("Is it correct?")
                            .build()));

            var datasetVersion = DatasetVersion.builder()
                    .id(versionId)
                    .datasetId(datasetId)
                    .versionHash(versionHash)
                    .evaluators(List.of(EvaluatorItem.builder()
                            .name("test-evaluator")
                            .type(EvaluatorType.LLM_JUDGE)
                            .config(JsonUtils.getJsonNodeFromString(JsonUtils.writeValueAsString(evaluatorConfig)))
                            .build()))
                    .build();

            when(datasetVersionService.resolveVersionId(workspaceId, datasetId, versionHash))
                    .thenReturn(versionId);
            when(datasetVersionService.getVersionById(workspaceId, datasetId, versionId))
                    .thenReturn(datasetVersion);
            when(datasetItemService.get(datasetItemId, versionId))
                    .thenReturn(Mono.just(DatasetItem.builder().id(datasetItemId).build()));
            when(idGenerator.generateId()).thenReturn(Generators.timeBasedEpochGenerator().generate());

            var metadata = JsonUtils.getJsonNodeFromString(
                    "{\"test_suite_dataset_id\": \"%s\", \"test_suite_dataset_version_hash\": \"%s\", \"test_suite_dataset_item_id\": \"%s\"}"
                            .formatted(datasetId, versionHash, datasetItemId));

            var trace = Trace.builder()
                    .id(Generators.timeBasedEpochGenerator().generate())
                    .projectId(Generators.timeBasedEpochGenerator().generate())
                    .name("test-trace")
                    .startTime(Instant.now())
                    .endTime(Instant.now())
                    .input(JsonUtils.getJsonNodeFromString("{\"messages\": [\"hello\"]}"))
                    .output(JsonUtils.getJsonNodeFromString("{\"output\": \"world\"}"))
                    .metadata(metadata)
                    .build();

            sampler.onTracesCreated(new TracesCreated(List.of(trace), workspaceId, "test-user"));

            @SuppressWarnings("unchecked")
            ArgumentCaptor<List<TraceToScoreLlmAsJudge>> captor = ArgumentCaptor.forClass(List.class);
            verify(onlineScorePublisher).enqueueMessage(captor.capture(), eq(AutomationRuleEvaluatorType.LLM_AS_JUDGE),
                    isNull());

            var message = captor.getValue().getFirst();
            assertThat(message.llmAsJudgeCode().model().name())
                    .isEqualTo(AnthropicModelName.CLAUDE_HAIKU_4_5.toString());
            assertThat(message.judgeFallbackModels()).containsExactly(
                    OpenaiModelName.GPT_6_LUNA.toString(),
                    GeminiModelName.GEMINI_3_5_FLASH_LITE.toString());
        }

        @Test
        @DisplayName("skips evaluation when no provider connected and no test_suite_model in metadata")
        void skipsEvaluationWhenNoModelResolved() {
            UUID datasetId = Generators.timeBasedEpochGenerator().generate();
            String workspaceId = "test-workspace";
            String userName = "test-user";

            // No connected providers
            when(llmProviderApiKeyService.find(workspaceId))
                    .thenReturn(new ProviderApiKey.ProviderApiKeyPage(0, 0, 0, List.of(), List.of()));

            // Metadata has dataset info but no test_suite_model
            var metadata = JsonUtils.getJsonNodeFromString(
                    "{\"test_suite_dataset_id\": \"%s\", \"test_suite_dataset_version_hash\": \"abc123\", \"test_suite_dataset_item_id\": \"%s\"}"
                            .formatted(datasetId, Generators.timeBasedEpochGenerator().generate()));

            var trace = Trace.builder()
                    .id(Generators.timeBasedEpochGenerator().generate())
                    .projectId(Generators.timeBasedEpochGenerator().generate())
                    .name("test-trace")
                    .startTime(Instant.now())
                    .endTime(Instant.now())
                    .input(JsonUtils.getJsonNodeFromString("{\"messages\": [\"hello\"]}"))
                    .output(JsonUtils.getJsonNodeFromString("{\"output\": \"world\"}"))
                    .metadata(metadata)
                    .build();

            var event = new TracesCreated(List.of(trace), workspaceId, userName);
            sampler.onTracesCreated(event);

            verify(onlineScorePublisher, never()).enqueueMessage(any(), any(), any());
            verify(datasetVersionService, never()).resolveVersionId(any(), any(), any());
        }
    }

}
