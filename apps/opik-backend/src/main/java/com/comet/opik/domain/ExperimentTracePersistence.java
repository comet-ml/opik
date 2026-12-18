package com.comet.opik.domain;

import com.comet.opik.api.ErrorInfo;
import com.comet.opik.api.ExperimentExecutionRequest;
import com.comet.opik.api.ExperimentItem;
import com.comet.opik.api.OpikPromptEntry;
import com.comet.opik.api.Source;
import com.comet.opik.api.Span;
import com.comet.opik.api.TestSuiteMetadataKeys;
import com.comet.opik.api.Trace;
import com.comet.opik.domain.llm.LlmProviderFactory;
import com.comet.opik.domain.token_usage.model.OriginalUsage;
import com.comet.opik.utils.JsonUtils;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.langchain4j.model.openai.internal.chat.ChatCompletionResponse;
import dev.langchain4j.model.openai.internal.shared.Usage;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import org.apache.commons.collections4.CollectionUtils;
import org.apache.commons.collections4.MapUtils;
import reactor.core.publisher.Mono;

import java.time.Instant;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

@Singleton
@RequiredArgsConstructor(onConstructor_ = @Inject)
class ExperimentTracePersistence {

    private static final String TRACE_SPAN_NAME = "chat_completion_create";
    private static final String OPIK_PROMPTS_METADATA_KEY = "opik_prompts";
    private static final String SELECTED_RULE_IDS_METADATA_KEY = "selected_rule_ids";
    private static final String DATASET_ITEM_DATA_METADATA_KEY = "dataset_item_data";

    private final @NonNull TraceService traceService;
    private final @NonNull SpanService spanService;
    private final @NonNull ExperimentItemService experimentItemService;
    private final @NonNull LlmProviderFactory llmProviderFactory;
    private final @NonNull IdGenerator idGenerator;

    @lombok.Builder
    record PersistenceContext(
            @NonNull UUID traceId,
            @NonNull String projectName,
            @NonNull ExperimentExecutionRequest.PromptVariant prompt,
            @NonNull List<ExperimentExecutionRequest.PromptVariant.Message> renderedMessages,
            ChatCompletionResponse llmResponse,
            String errorType,
            String errorMessage,
            @NonNull Instant startTime,
            @NonNull Instant endTime,
            @NonNull UUID experimentId,
            @NonNull UUID datasetId,
            String versionHash,
            @NonNull UUID datasetItemId,
            Map<String, JsonNode> datasetItemData,
            List<OpikPromptEntry> opikPrompts,
            boolean testSuite,
            List<UUID> selectedRuleIds) {
    }

    Mono<Void> persistTraceSpanAndItem(@NonNull PersistenceContext ctx) {

        ObjectNode input = buildMessagesInput(ctx.renderedMessages());
        ObjectNode output = buildLlmOutput(ctx.llmResponse(), ctx.errorType(), ctx.errorMessage());

        return Mono.when(createTrace(ctx, input, output), createSpan(ctx, input, output))
                .then(createExperimentItem(ctx.experimentId(), ctx.datasetItemId(), ctx.traceId(),
                        ctx.projectName()));
    }

    private Mono<Void> createTrace(PersistenceContext ctx, ObjectNode input, ObjectNode output) {

        ObjectNode metadata = JsonUtils.createObjectNode();
        metadata.put("created_from", "playground");

        if (ctx.testSuite()) {
            metadata.put(TestSuiteMetadataKeys.DATASET_ID, ctx.datasetId().toString());
            if (ctx.versionHash() != null) {
                metadata.put(TestSuiteMetadataKeys.DATASET_VERSION_HASH, ctx.versionHash());
            }
            metadata.put(TestSuiteMetadataKeys.DATASET_ITEM_ID, ctx.datasetItemId().toString());
            metadata.put(TestSuiteMetadataKeys.MODEL, ctx.prompt().model());
            metadata.put(TestSuiteMetadataKeys.EXPERIMENT_ID, ctx.experimentId().toString());
        }

        if (CollectionUtils.isNotEmpty(ctx.selectedRuleIds())) {
            metadata.set(SELECTED_RULE_IDS_METADATA_KEY, JsonUtils.getMapper().valueToTree(ctx.selectedRuleIds()));
        }

        if (MapUtils.isNotEmpty(ctx.datasetItemData())) {
            metadata.set(DATASET_ITEM_DATA_METADATA_KEY, JsonUtils.getMapper().valueToTree(ctx.datasetItemData()));
        }

        if (ctx.opikPrompts() != null && !ctx.opikPrompts().isEmpty()) {
            metadata.set(OPIK_PROMPTS_METADATA_KEY, JsonUtils.getMapper().valueToTree(ctx.opikPrompts()));
        }

        var traceBuilder = Trace.builder()
                .id(ctx.traceId())
                .projectName(ctx.projectName())
                .name(TRACE_SPAN_NAME)
                .startTime(ctx.startTime())
                .endTime(ctx.endTime())
                .input(input)
                .output(output)
                .metadata(metadata)
                .source(Source.EXPERIMENT);

        if (ctx.errorMessage() != null) {
            traceBuilder.errorInfo(ErrorInfo.builder()
                    .exceptionType(ctx.errorType())
                    .message(ctx.errorMessage())
                    .traceback(ctx.errorMessage())
                    .build());
        }

        return traceService.create(traceBuilder.build())
                .then();
    }

    private Mono<Void> createSpan(PersistenceContext ctx, ObjectNode input, ObjectNode output) {

        Map<String, Integer> usage = ctx.llmResponse() != null && ctx.llmResponse().usage() != null
                ? spanUsageOf(ctx.llmResponse().usage())
                : null;

        var resolvedModelInfo = llmProviderFactory.getResolvedModelInfo(ctx.prompt().model());

        var spanBuilder = Span.builder()
                .id(idGenerator.generateId())
                .traceId(ctx.traceId())
                .projectName(ctx.projectName())
                .type(SpanType.llm)
                .name(TRACE_SPAN_NAME)
                .startTime(ctx.startTime())
                .endTime(ctx.endTime())
                .input(input)
                .output(output)
                .model(resolvedModelInfo.actualModel())
                .provider(resolvedModelInfo.provider())
                .usage(usage)
                .source(Source.EXPERIMENT);

        if (ctx.errorMessage() != null) {
            spanBuilder.errorInfo(ErrorInfo.builder()
                    .exceptionType(ctx.errorType())
                    .message(ctx.errorMessage())
                    .traceback(ctx.errorMessage())
                    .build());
        }

        var span = spanBuilder.build();

        return spanService.create(span)
                .then();
    }

    private Mono<Void> createExperimentItem(UUID experimentId, UUID datasetItemId, UUID traceId,
            String projectName) {

        var item = ExperimentItem.builder()
                .id(idGenerator.generateId())
                .experimentId(experimentId)
                .datasetItemId(datasetItemId)
                .traceId(traceId)
                .projectName(projectName)
                .build();

        return experimentItemService.create(Set.of(item))
                .then();
    }

    private ObjectNode buildMessagesInput(
            List<ExperimentExecutionRequest.PromptVariant.Message> renderedMessages) {
        ObjectNode input = JsonUtils.createObjectNode();
        var messagesArray = JsonUtils.createArrayNode();
        for (var msg : renderedMessages) {
            var msgNode = JsonUtils.createObjectNode();
            msgNode.put("role", msg.role());
            msgNode.set("content", msg.content());
            messagesArray.add(msgNode);
        }
        input.set("messages", messagesArray);
        return input;
    }

    /**
     * Logged as the SDK logs a provider's usage, the totals next to every count under original_usage, so the cost
     * bills the cached and reasoning tokens as it does on an SDK span.
     */
    private static Map<String, Integer> spanUsageOf(Usage usage) {
        var providerUsage = new LinkedHashMap<String, Integer>();
        putIfPresent(providerUsage, "prompt_tokens", usage.promptTokens());
        putIfPresent(providerUsage, "completion_tokens", usage.completionTokens());
        putIfPresent(providerUsage, "total_tokens", usage.totalTokens());
        Optional.ofNullable(usage.promptTokensDetails()).ifPresent(details -> {
            putIfPresent(providerUsage, "prompt_tokens_details.cached_tokens", details.cachedTokens());
            putIfPresent(providerUsage, "prompt_tokens_details.cache_write_tokens", details.cacheWriteTokens());
        });
        Optional.ofNullable(usage.completionTokensDetails()).ifPresent(details -> putIfPresent(providerUsage,
                "completion_tokens_details.reasoning_tokens", details.reasoningTokens()));
        var spanUsage = new HashMap<String, Integer>();
        putIfPresent(spanUsage, "prompt_tokens", usage.promptTokens());
        putIfPresent(spanUsage, "completion_tokens", usage.completionTokens());
        putIfPresent(spanUsage, "total_tokens", usage.totalTokens());
        providerUsage.forEach((key, count) -> spanUsage.put(OriginalUsage.ORIGINAL_USAGE_PREFIX + key, count));
        return spanUsage;
    }

    private static void putIfPresent(Map<String, Integer> usage, String key, Integer count) {
        if (count != null) {
            usage.put(key, count);
        }
    }

    private ObjectNode buildLlmOutput(ChatCompletionResponse llmResponse, String errorType, String errorMessage) {
        ObjectNode output = JsonUtils.createObjectNode();
        if (llmResponse != null && llmResponse.choices() != null && !llmResponse.choices().isEmpty()) {
            var choice = llmResponse.choices().getFirst();
            if (choice.message() != null && choice.message().content() != null) {
                output.put("output", choice.message().content());
            }
        }
        // When the agent LLM call failed, surface the error inside the persisted output so the
        // assertion judge (which reads trace.output) can recognise the fault state instead of
        // fabricating verdicts against an empty `{}`. The structured ErrorInfo on the trace itself
        // is set separately in createTrace; the assertion path doesn't consume that field today.
        if (errorMessage != null) {
            ObjectNode errorNode = JsonUtils.createObjectNode();
            if (errorType != null) {
                errorNode.put("type", errorType);
            }
            errorNode.put("message", errorMessage);
            output.set("error", errorNode);
        }
        return output;
    }
}
