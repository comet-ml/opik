package com.comet.opik.api.resources.v1.events;

import com.comet.opik.api.DatasetVersion;
import com.comet.opik.api.EvaluatorItem;
import com.comet.opik.api.LlmProvider;
import com.comet.opik.api.PromptType;
import com.comet.opik.api.ProviderApiKey;
import com.comet.opik.api.TestSuiteMetadataKeys;
import com.comet.opik.api.Trace;
import com.comet.opik.api.Visibility;
import com.comet.opik.api.evaluators.AutomationRuleEvaluatorType;
import com.comet.opik.api.evaluators.LlmAsJudgeOutputSchemaType;
import com.comet.opik.api.events.TestSuiteEvaluation;
import com.comet.opik.api.events.TestSuiteTrial;
import com.comet.opik.api.events.TraceToScoreLlmAsJudge;
import com.comet.opik.api.events.TracesCreated;
import com.comet.opik.api.resources.v1.events.TestSuiteEvaluatorMapper.PreparedEvaluator;
import com.comet.opik.domain.DatasetItemService;
import com.comet.opik.domain.DatasetVersionService;
import com.comet.opik.domain.IdGenerator;
import com.comet.opik.domain.LlmProviderApiKeyService;
import com.comet.opik.domain.TestSuiteAssertionCounterService;
import com.comet.opik.domain.evaluators.OnlineScorePublisher;
import com.comet.opik.infrastructure.TestSuiteConfig;
import com.comet.opik.infrastructure.auth.RequestContext;
import com.fasterxml.jackson.databind.JsonNode;
import com.google.common.eventbus.Subscribe;
import jakarta.inject.Inject;
import lombok.NonNull;
import lombok.extern.slf4j.Slf4j;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;
import reactor.util.context.Context;
import ru.vyarus.dropwizard.guice.module.installer.feature.eager.EagerSingleton;
import ru.vyarus.dropwizard.guice.module.yaml.bind.Config;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Listens for TracesCreated events and checks if traces contain test suite metadata.
 * When found, reads evaluators from the dataset item (per-item evaluators) and/or
 * dataset version (default evaluators), then enqueues them for LLM-as-judge evaluation
 * via the same Redis pipeline used by online scoring.
 *
 * Evaluator resolution:
 * - Dataset version evaluators apply to all items
 * - Each dataset item can have additional evaluators
 * - Both are concatenated for the final evaluator set
 */
@EagerSingleton
@Slf4j
public class TestSuiteAssertionSampler {

    public static final String SUITE_ASSERTION_CATEGORY = "suite_assertion";

    private final DatasetItemService datasetItemService;
    private final DatasetVersionService datasetVersionService;
    private final OnlineScorePublisher onlineScorePublisher;
    private final IdGenerator idGenerator;
    private final TestSuiteConfig testSuiteConfig;
    private final TestSuiteEvaluatorMapper evaluatorMapper;
    private final LlmProviderApiKeyService llmProviderApiKeyService;
    private final TestSuiteAssertionCounterService testSuiteAssertionCounterService;

    @Inject
    public TestSuiteAssertionSampler(
            @NonNull DatasetItemService datasetItemService,
            @NonNull DatasetVersionService datasetVersionService,
            @NonNull OnlineScorePublisher onlineScorePublisher,
            @NonNull IdGenerator idGenerator,
            @NonNull @Config("testSuite") TestSuiteConfig testSuiteConfig,
            @NonNull TestSuiteEvaluatorMapper evaluatorMapper,
            @NonNull LlmProviderApiKeyService llmProviderApiKeyService,
            @NonNull TestSuiteAssertionCounterService testSuiteAssertionCounterService) {
        this.datasetItemService = datasetItemService;
        this.datasetVersionService = datasetVersionService;
        this.onlineScorePublisher = onlineScorePublisher;
        this.idGenerator = idGenerator;
        this.testSuiteConfig = testSuiteConfig;
        this.evaluatorMapper = evaluatorMapper;
        this.llmProviderApiKeyService = llmProviderApiKeyService;
        this.testSuiteAssertionCounterService = testSuiteAssertionCounterService;
    }

    // TracesCreated fires only on insert; updates (e.g. endTime null→set) fire TracesUpdated,
    // so a given trace ID appears here exactly once — safe to partition and decrement without double-counting.
    @Subscribe
    public void onTracesCreated(TracesCreated tracesBatch) {
        var completeTraces = tracesBatch.traces().stream()
                .filter(trace -> trace.endTime() != null)
                .toList();

        var reactiveContext = Context.of(
                RequestContext.WORKSPACE_ID, tracesBatch.workspaceId(),
                RequestContext.USER_NAME, tracesBatch.userName(),
                RequestContext.VISIBILITY, Visibility.PRIVATE);

        Duration fetchTimeout = Duration.ofSeconds(testSuiteConfig.getFetchTimeoutSeconds());

        var decrementIncomplete = Flux.fromIterable(tracesBatch.traces())
                .filter(trace -> trace.endTime() == null)
                .flatMap(trace -> decrementAssertionCounterForTrace(trace,
                        tracesBatch.workspaceId()))
                .then();

        if (completeTraces.isEmpty()) {
            decrementAssertionCounters(decrementIncomplete, completeTraces, tracesBatch.workspaceId(),
                    reactiveContext);
            return;
        }

        // The judge model, and so the workspace's providers, matter only for traces of a test suite dataset. With
        // none in the batch, every path below only decrements the counter of each trace's experiment.
        if (completeTraces.stream()
                .noneMatch(trace -> getMetadataString(trace, TestSuiteMetadataKeys.DATASET_ID).isPresent())) {
            decrementAssertionCounters(decrementIncomplete, completeTraces, tracesBatch.workspaceId(),
                    reactiveContext);
            return;
        }

        var connectedProviders = getConnectedProviders(tracesBatch.workspaceId());
        var judgeModels = SupportedJudgeProvider.resolveModels(connectedProviders);
        String modelName = judgeModels.stream().findFirst()
                .or(() -> getMetadataString(completeTraces.getFirst(), TestSuiteMetadataKeys.MODEL))
                .orElse(null);
        var judgeFallbackModels = judgeModels.stream().skip(1).toList();

        if (modelName == null) {
            log.warn("No LLM model resolved for test suite batch in workspace '{}' — "
                    + "no supported provider connected and no test_suite_model in trace metadata",
                    tracesBatch.workspaceId());
            decrementAssertionCounters(decrementIncomplete, completeTraces, tracesBatch.workspaceId(),
                    reactiveContext);
            return;
        }

        Map<String, Mono<DatasetEvaluatorsResult>> datasetEvaluatorsCache = new HashMap<>();

        decrementIncomplete
                .thenMany(Flux.fromIterable(completeTraces)
                        .concatMap(trace -> processTrace(trace, tracesBatch,
                                datasetEvaluatorsCache, modelName, judgeFallbackModels, fetchTimeout)))
                .flatMapIterable(list -> list)
                .collectList()
                .flatMap(messages -> {
                    if (messages.isEmpty()) {
                        return Mono.empty();
                    }
                    log.info("Enqueuing '{}' test suite assertion messages", messages.size());
                    return tracesBatch.organizationId().singleOptional()
                            .flatMap(organizationId -> onlineScorePublisher.enqueueMessage(messages,
                                    AutomationRuleEvaluatorType.LLM_AS_JUDGE, organizationId.orElse(null)))
                            .onErrorResume(error -> {
                                log.error("Error enqueueing '{}' test suite assertion messages into redis",
                                        messages.size(), error);
                                return Mono.empty();
                            });
                })
                .contextWrite(reactiveContext)
                .block();
    }

    private Mono<List<TraceToScoreLlmAsJudge>> processTrace(
            Trace trace, TracesCreated tracesBatch,
            Map<String, Mono<DatasetEvaluatorsResult>> datasetEvaluatorsCache,
            String modelName, List<String> judgeFallbackModels, Duration fetchTimeout) {

        var experimentId = getMetadataString(trace, TestSuiteMetadataKeys.EXPERIMENT_ID)
                .flatMap(id -> parseUUID(id, trace.id()))
                .orElse(null);
        // Mirror the rule used by OnlineScoringLlmAsJudgeScorer: when tools won't be bound,
        // we must also strip the tool-teaching addendum from the system prompt, otherwise
        // the LLM tries to call tools the request doesn't declare.
        boolean useTools = LlmAsJudgeToolsMode.shouldUseTools(experimentId);

        var testSuiteDatasetId = getMetadataString(trace, TestSuiteMetadataKeys.DATASET_ID);
        if (testSuiteDatasetId.isEmpty()) {
            return decrementAssertionCounter(experimentId, tracesBatch.workspaceId())
                    .then(Mono.empty());
        }

        UUID datasetId;
        try {
            datasetId = UUID.fromString(testSuiteDatasetId.get());
        } catch (IllegalArgumentException e) {
            log.warn("Invalid test_suite_dataset_id '{}' in trace metadata",
                    testSuiteDatasetId.get());
            return decrementAssertionCounter(experimentId, tracesBatch.workspaceId())
                    .then(Mono.empty());
        }

        var versionHash = getMetadataString(trace, TestSuiteMetadataKeys.DATASET_VERSION_HASH)
                .orElse(null);

        var cacheKey = datasetEvaluatorsCacheKey(datasetId, versionHash);
        var datasetEvaluatorsMono = datasetEvaluatorsCache.computeIfAbsent(cacheKey, k -> {
            log.debug("Fetching test suite evaluators for dataset '{}', version hash '{}'",
                    datasetId, versionHash != null ? versionHash : "latest");
            return fetchDatasetEvaluators(datasetId, versionHash)
                    .timeout(fetchTimeout)
                    .cache();
        });

        var datasetItemId = getMetadataString(trace, TestSuiteMetadataKeys.DATASET_ITEM_ID);
        if (datasetItemId.isEmpty()) {
            log.debug("Skipping trace '{}' — no test_suite_dataset_item_id in metadata",
                    trace.id());
            return decrementAssertionCounter(experimentId, tracesBatch.workspaceId())
                    .then(Mono.empty());
        }

        var itemIdOpt = parseUUID(datasetItemId.get(), trace.id());
        if (itemIdOpt.isEmpty()) {
            return decrementAssertionCounter(experimentId, tracesBatch.workspaceId())
                    .then(Mono.empty());
        }
        var itemId = itemIdOpt.get();

        return datasetEvaluatorsMono
                .flatMap(result -> datasetItemService.get(itemId, result.versionId())
                        .timeout(Duration.ofSeconds(testSuiteConfig.getFetchTimeoutSeconds()))
                        .flatMap(item -> {
                            var itemEvaluators = Optional.ofNullable(item.evaluators()).orElse(List.of());
                            var allEvaluators = new ArrayList<>(
                                    evaluatorMapper.prepareEvaluators(result.evaluators(), modelName, useTools));
                            allEvaluators
                                    .addAll(evaluatorMapper.prepareEvaluators(itemEvaluators, modelName, useTools));
                            var trial = tracesBatch.testSuiteTrial();
                            var expected = expectedAssertions(trial, experimentId, itemId, result.versionId(),
                                    result.evaluators().size() + itemEvaluators.size(), allEvaluators);
                            return enqueueAssertions(trace, tracesBatch, experimentId, judgeFallbackModels,
                                    allEvaluators, expected);
                        }))
                .onErrorResume(e -> {
                    log.error("Failed to fetch evaluators for trace '{}', decrementing counter and skipping scoring",
                            trace.id(), e);
                    return decrementAssertionCounter(experimentId, tracesBatch.workspaceId())
                            .then(Mono.empty());
                });
    }

    private Mono<List<TraceToScoreLlmAsJudge>> enqueueAssertions(Trace trace, TracesCreated tracesBatch,
            UUID experimentId, List<String> judgeFallbackModels, List<PreparedEvaluator> allEvaluators,
            TestSuiteEvaluation expected) {
        if (allEvaluators.isEmpty()) {
            log.debug("No evaluators found for trace '{}', dataset item '{}'",
                    trace.id(), getMetadataString(trace, TestSuiteMetadataKeys.DATASET_ITEM_ID).orElse(null));
            return decrementAssertionCounter(experimentId,
                    tracesBatch.workspaceId())
                    .then(Mono.empty());
        }

        Mono<Void> adjustCounter = allEvaluators.size() > 1
                ? adjustAssertionCounter(experimentId,
                        tracesBatch.workspaceId(), allEvaluators.size() - 1)
                : Mono.empty();

        return adjustCounter.thenReturn(
                allEvaluators.stream()
                        .map(prepared -> TraceToScoreLlmAsJudge.builder()
                                .trace(trace)
                                .ruleId(idGenerator.generateId())
                                .ruleName(prepared.name())
                                .llmAsJudgeCode(prepared.code())
                                .workspaceId(tracesBatch.workspaceId())
                                .userName(tracesBatch.userName())
                                .categoryName(SUITE_ASSERTION_CATEGORY)
                                .scoreNameMapping(prepared.scoreNameMapping())
                                .promptType(PromptType.PYTHON)
                                .experimentId(experimentId)
                                .judgeFallbackModels(judgeFallbackModels)
                                .evaluation(expected)
                                .build())
                        .toList());
    }

    private TestSuiteEvaluation expectedAssertions(TestSuiteTrial trial, UUID experimentId, UUID itemId,
            UUID versionId, int configuredCount, List<PreparedEvaluator> evaluators) {
        if (trial == null || !trial.versionId().equals(versionId) || !trial.experimentId().equals(experimentId)
                || !trial.datasetItemId().equals(itemId) || evaluators.size() != configuredCount
                || evaluators.stream().anyMatch(e -> e.code().schema() == null || e.code().schema().isEmpty()
                        || e.code().schema().stream().anyMatch(s -> s.type() != LlmAsJudgeOutputSchemaType.BOOLEAN))) {
            return null;
        }
        var names = evaluators.stream().flatMap(e -> e.scoreNameMapping().values().stream()).sorted().toList();
        if (names.isEmpty() || names.stream().anyMatch(String::isBlank)
                || names.stream().distinct().count() != names.size()) {
            return null;
        }
        return TestSuiteEvaluation.builder()
                .trial(trial)
                .versionId(versionId)
                .expectedAssertions(names)
                .build();
    }

    private Mono<DatasetEvaluatorsResult> fetchDatasetEvaluators(UUID datasetId, String versionHash) {
        return Mono.deferContextual(ctx -> {
            String workspaceId = ctx.get(RequestContext.WORKSPACE_ID);
            return Mono.fromCallable(() -> {
                Optional<DatasetVersion> version;
                if (versionHash != null) {
                    var versionId = datasetVersionService.resolveVersionId(workspaceId, datasetId, versionHash);
                    version = Optional.of(datasetVersionService.getVersionById(workspaceId, datasetId, versionId));
                } else {
                    version = datasetVersionService.getLatestVersion(datasetId, workspaceId);
                }

                return version
                        .map(v -> DatasetEvaluatorsResult.builder()
                                .versionId(v.id())
                                .evaluators(v.evaluators() != null ? v.evaluators() : List.of())
                                .build())
                        .orElse(DatasetEvaluatorsResult.builder().evaluators(List.of()).build());
            }).subscribeOn(Schedulers.boundedElastic());
        });
    }

    @lombok.Builder(toBuilder = true)
    private record DatasetEvaluatorsResult(UUID versionId, @NonNull List<EvaluatorItem> evaluators) {
    }

    private Optional<String> getMetadataString(Trace trace, String key) {
        return Optional.ofNullable(trace.metadata())
                .map(metadata -> metadata.get(key))
                .filter(JsonNode::isTextual)
                .map(JsonNode::asText)
                .filter(s -> !s.isEmpty());
    }

    private static String datasetEvaluatorsCacheKey(UUID datasetId, String versionHash) {
        return datasetId + ":" + (versionHash != null ? versionHash : "");
    }

    private Optional<UUID> parseUUID(String id, UUID traceId) {
        try {
            return Optional.of(UUID.fromString(id));
        } catch (IllegalArgumentException e) {
            log.warn("Invalid UUID for test_suite_dataset_item_id '{}' in trace '{}'", id, traceId);
            return Optional.empty();
        }
    }

    /**
     * The early exits: decrements the counter of each incomplete trace's experiment, then of each complete one's, and
     * scores nothing.
     */
    private void decrementAssertionCounters(Mono<Void> decrementIncomplete, List<Trace> completeTraces,
            String workspaceId, Context reactiveContext) {
        decrementIncomplete
                .then(Flux.fromIterable(completeTraces)
                        .flatMap(trace -> decrementAssertionCounterForTrace(trace, workspaceId))
                        .then())
                .contextWrite(reactiveContext)
                .block();
    }

    private Mono<Void> decrementAssertionCounterForTrace(Trace trace, String workspaceId) {
        return Mono.justOrEmpty(
                getMetadataString(trace, TestSuiteMetadataKeys.EXPERIMENT_ID)
                        .flatMap(id -> parseUUID(id, trace.id())))
                .flatMap(experimentId -> decrementAssertionCounter(experimentId, workspaceId));
    }

    private Mono<Void> decrementAssertionCounter(UUID experimentId, String workspaceId) {
        if (experimentId == null) {
            return Mono.empty();
        }
        return testSuiteAssertionCounterService.decrementAndFinishIfComplete(workspaceId, experimentId)
                .onErrorResume(e -> {
                    log.error("Failed to decrement assertion counter for experiment '{}'",
                            experimentId, e);
                    return Mono.empty();
                });
    }

    private Mono<Void> adjustAssertionCounter(UUID experimentId, String workspaceId,
            long additionalMessages) {
        if (experimentId == null) {
            return Mono.empty();
        }
        return testSuiteAssertionCounterService.adjust(workspaceId, experimentId, additionalMessages)
                .then()
                .onErrorResume(e -> {
                    log.error("Failed to adjust assertion counter for experiment '{}'",
                            experimentId, e);
                    return Mono.empty();
                });
    }

    private Set<LlmProvider> getConnectedProviders(String workspaceId) {
        try {
            return llmProviderApiKeyService.find(workspaceId)
                    .content().stream()
                    .map(ProviderApiKey::provider)
                    .collect(Collectors.toSet());
        } catch (RuntimeException e) {
            log.error("Failed to fetch connected providers for workspace '{}'", workspaceId, e);
            return Set.of();
        }
    }

}
