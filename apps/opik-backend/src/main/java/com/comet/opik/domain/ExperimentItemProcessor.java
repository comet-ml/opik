package com.comet.opik.domain;

import com.comet.opik.api.DatasetItem;
import com.comet.opik.api.ExperimentExecutionRequest;
import com.comet.opik.api.events.ExperimentItemToProcess;
import com.comet.opik.domain.ExperimentTracePersistence.PersistenceContext;
import com.comet.opik.domain.llm.ChatCompletionService;
import com.comet.opik.domain.llm.ProviderFailures;
import com.comet.opik.utils.Offload;
import dev.langchain4j.model.openai.internal.chat.ChatCompletionResponse;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import reactor.core.publisher.Mono;

import java.time.Instant;
import java.util.List;

@Singleton
@Slf4j
@RequiredArgsConstructor(onConstructor_ = @Inject)
public class ExperimentItemProcessor {

    private final @NonNull ChatCompletionService chatCompletionService;
    private final @NonNull ExperimentMessageRenderer messageRenderer;
    private final @NonNull ExperimentTracePersistence tracePersistence;
    private final @NonNull DatasetItemService datasetItemService;
    private final @NonNull IdGenerator idGenerator;

    private record LlmCallResult(
            ChatCompletionResponse response,
            String errorType,
            String errorMessage,
            Instant startTime,
            Instant endTime) {
    }

    public Mono<Void> process(@NonNull ExperimentItemToProcess message) {
        return datasetItemService.get(message.datasetItemId())
                // Rendering grows with the dataset item
                .flatMap(datasetItem -> Offload.cpu(() -> messageRenderer.renderMessages(message.prompt().messages(),
                        messageRenderer.buildTemplateContext(datasetItem)))
                        .flatMap(renderedMessages -> callAndPersist(message, datasetItem, renderedMessages)));
    }

    private Mono<Void> callAndPersist(ExperimentItemToProcess message, DatasetItem datasetItem,
            List<ExperimentExecutionRequest.PromptVariant.Message> renderedMessages) {
        var prompt = message.prompt();
        return Offload.blocking(() -> {
            Instant startTime = Instant.now();
            try {
                var chatRequest = messageRenderer.buildChatCompletionRequest(prompt, renderedMessages);
                var response = chatCompletionService.create(chatRequest, message.workspaceId());
                return new LlmCallResult(response, null, null, startTime, Instant.now());
            } catch (Exception e) {
                // Do not include e.getMessage() in the log: provider exceptions can echo
                // request/response bodies (tokens, API keys, raw user input). The full
                // message is still persisted to the trace's errorInfo for in-product
                // debugging where workspace ACLs apply.
                log.error(
                        "LLM call failed for experiment '{}', dataset item '{}' (exception '{}'); persisting trace with error info",
                        message.experimentId(), datasetItem.id(), e.getClass().getName(),
                        ProviderFailures.redacted(e));
                return new LlmCallResult(null, e.getClass().getSimpleName(), e.getMessage(),
                        startTime, Instant.now());
            }
        })
                .flatMap(result -> tracePersistence.persistTraceSpanAndItem(
                        PersistenceContext.builder()
                                .traceId(idGenerator.generateId())
                                .projectName(message.projectName())
                                .prompt(prompt)
                                .renderedMessages(renderedMessages)
                                .llmResponse(result.response())
                                .errorType(result.errorType())
                                .errorMessage(result.errorMessage())
                                .startTime(result.startTime())
                                .endTime(result.endTime())
                                .experimentId(message.experimentId())
                                .datasetId(message.datasetId())
                                .versionHash(message.versionHash())
                                .datasetItemId(datasetItem.id())
                                .datasetItemData(datasetItem.data())
                                .opikPrompts(message.opikPrompts())
                                .testSuite(message.isTestSuite())
                                .selectedRuleIds(message.selectedRuleIds())
                                .build()));
    }
}
