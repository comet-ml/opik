package com.comet.opik.api.resources.v1.events;

import com.comet.opik.api.Source;
import com.comet.opik.api.Span;
import com.comet.opik.api.evaluators.AutomationRuleEvaluator;
import com.comet.opik.api.evaluators.AutomationRuleEvaluatorLlmAsJudge;
import com.comet.opik.api.evaluators.AutomationRuleEvaluatorSpanLlmAsJudge;
import com.comet.opik.api.evaluators.AutomationRuleEvaluatorSpanUserDefinedMetricPython;
import com.comet.opik.api.evaluators.AutomationRuleEvaluatorTraceThreadLlmAsJudge;
import com.comet.opik.api.evaluators.AutomationRuleEvaluatorTraceThreadUserDefinedMetricPython;
import com.comet.opik.api.evaluators.AutomationRuleEvaluatorType;
import com.comet.opik.api.evaluators.AutomationRuleEvaluatorUserDefinedMetricPython;
import com.comet.opik.api.events.SpanToScoreLlmAsJudge;
import com.comet.opik.api.events.SpanToScoreUserDefinedMetricPython;
import com.comet.opik.api.events.SpansCreated;
import com.comet.opik.api.events.SpansUpdated;
import com.comet.opik.api.filter.SpanFilter;
import com.comet.opik.domain.ProjectService;
import com.comet.opik.domain.SpanService;
import com.comet.opik.domain.evaluators.AutomationRuleEvaluatorService;
import com.comet.opik.domain.evaluators.OnlineScorePublisher;
import com.comet.opik.domain.evaluators.SpanFilterEvaluationService;
import com.comet.opik.domain.evaluators.UserLog;
import com.comet.opik.infrastructure.ServiceTogglesConfig;
import com.comet.opik.infrastructure.auth.RequestContext;
import com.comet.opik.infrastructure.log.LogContextAware;
import com.comet.opik.infrastructure.log.UserFacingLoggingFactory;
import com.fasterxml.jackson.databind.JsonNode;
import com.google.common.eventbus.Subscribe;
import jakarta.inject.Inject;
import lombok.NonNull;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.collections4.CollectionUtils;
import org.slf4j.Logger;
import ru.vyarus.dropwizard.guice.module.installer.feature.eager.EagerSingleton;
import ru.vyarus.dropwizard.guice.module.yaml.bind.Config;

import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

import static com.comet.opik.infrastructure.log.LogContextAware.wrapWithMdc;

/**
 * This service listens for Spans creation server in-memory event (via EventBus). When it happens, it fetches
 * Automation Rules for the span's project and samples the span batch for the proper scoring. The span and code
 * (which can be a LLM-as-Judge or new integrations we add) are enqueued in a Redis stream dedicated
 * to that evaluator type.
 */
@EagerSingleton
@Slf4j
public class OnlineScoringSpanSampler {

    private final AutomationRuleEvaluatorService ruleEvaluatorService;
    private final SpanFilterEvaluationService filterEvaluationService;
    private final SecureRandom secureRandom;
    private final Logger userFacingLogger;
    private final ServiceTogglesConfig serviceTogglesConfig;
    private final OnlineScorePublisher onlineScorePublisher;
    private final SpanService spanService;
    private final ProjectService projectService;

    @Inject
    public OnlineScoringSpanSampler(@NonNull @Config("serviceToggles") ServiceTogglesConfig serviceTogglesConfig,
            @NonNull AutomationRuleEvaluatorService ruleEvaluatorService,
            @NonNull SpanFilterEvaluationService filterEvaluationService,
            @NonNull OnlineScorePublisher onlineScorePublisher,
            @NonNull SpanService spanService,
            @NonNull ProjectService projectService) throws NoSuchAlgorithmException {
        this.ruleEvaluatorService = ruleEvaluatorService;
        this.filterEvaluationService = filterEvaluationService;
        this.onlineScorePublisher = onlineScorePublisher;
        this.spanService = spanService;
        this.projectService = projectService;
        this.serviceTogglesConfig = serviceTogglesConfig;
        secureRandom = SecureRandom.getInstanceStrong();
        userFacingLogger = UserFacingLoggingFactory.getLogger(OnlineScoringSpanSampler.class);
    }

    /**
     * Listen for span batches to check for existent Automation Rules to score them. It samples the span batch and
     * enqueues the sample into Redis Stream.
     *
     * @param spansBatch a spans batch with workspaceId and userName
     */
    @Subscribe
    public void onSpansCreated(SpansCreated spansBatch) {
        // A span with neither end_time nor output was only sent because it started. It's scored once it ends, from its
        // second creation event or from onSpansUpdated.
        var spansWithContent = spansBatch.spans().stream()
                .filter(span -> span.endTime() != null || hasContent(span.output()))
                .toList();

        log.info("Received SpansCreated, with content '{}', total '{}', workspace '{}'",
                spansWithContent.size(), spansBatch.spans().size(), spansBatch.workspaceId());

        sampleAndScore(spansWithContent, spansBatch.workspaceId(), spansBatch.userName(), spansBatch.workspaceName());
    }

    /**
     * Listen for span updates that set end_time, which is how the SDKs finish a span they created when it started
     * (e.g. {@code span.end()}). The creation event only had the unfinished span.
     */
    @Subscribe
    public void onSpansUpdated(SpansUpdated event) {
        if (event.spanUpdate().endTime() == null) {
            log.debug("SpansUpdated event without endTime -> unfinished span, won't score.");
            return;
        }
        // Most projects have no span rule: check it before reading the spans, when the project is known
        if (event.projectId() != null && findSpanEvaluators(event.projectId(), event.workspaceId()).isEmpty()) {
            return;
        }

        log.info("Received SpansUpdated with end_time, spanIds '{}', workspace '{}'",
                event.spanIds().size(), event.workspaceId());

        var spans = spanService.getByIds(event.spanIds(), true)
                .filter(span -> span.endTime() != null)
                // The Python SDK batches the creations, so the update can arrive first. With neither input nor output,
                // the span is still partial, and judging it could overwrite the score of its creation.
                .filter(span -> hasContent(span.input()) || hasContent(span.output()))
                .collectList()
                .contextWrite(ctx -> ctx.put(RequestContext.WORKSPACE_ID, event.workspaceId())
                        .put(RequestContext.USER_NAME, event.userName()))
                .block();

        sampleAndScore(withProjectNames(spans, event.workspaceId()), event.workspaceId(), event.userName(),
                event.workspaceName());
    }

    private boolean hasContent(JsonNode node) {
        return node != null && !node.isNull();
    }

    private void sampleAndScore(List<Span> spansToScore, String workspaceId, String userName, String workspaceName) {
        var spansByProject = spansToScore.stream().collect(Collectors.groupingBy(Span::projectId));

        // fetch automation rules per project
        spansByProject.forEach((projectId, spans) -> {
            // Only score spans from SDK logging source. Non-SDK spans (playground, experiment,
            // optimization, and the engine's own evaluator monitoring spans) are skipped from online
            // evaluation.
            var scorableSpans = spans.stream().filter(span -> Source.isLoggingSource(span.source())).toList();
            if (scorableSpans.isEmpty()) {
                log.info("No scorable spans: source is not SDK, projectId '{}', workspaceId '{}'",
                        projectId, workspaceId);
                return;
            }

            log.info("Fetching evaluators for '{}' spans, project '{}' on workspace '{}'",
                    scorableSpans.size(), projectId, workspaceId);

            var evaluators = findSpanEvaluators(projectId, workspaceId);
            if (evaluators.isEmpty()) {
                log.debug("No span-level evaluators found for project '{}' on workspace '{}'",
                        projectId, workspaceId);
                return;
            }

            //When using the MDC with multiple threads, we must ensure that the context is propagated. For this reason, we must use the wrapWithMdc method.
            evaluators.parallelStream().forEach(evaluator -> {
                switch (evaluator) {
                    case AutomationRuleEvaluatorSpanLlmAsJudge rule -> {
                        // Toggle is already checked before fetching evaluators, so this should not happen
                        // but keeping as a safety check
                        if (!serviceTogglesConfig.isSpanLlmAsJudgeEnabled()) {
                            log.warn(
                                    "Span LLM as Judge evaluator is disabled. This should not happen as evaluators are filtered before fetching.");
                            return;
                        }
                        // samples spans for this rule
                        var samples = scorableSpans.stream()
                                .filter(span -> shouldSampleSpan(rule, workspaceId, span))
                                .toList();

                        var messages = samples.stream()
                                .map(span -> toLlmAsJudgeMessage(workspaceId, userName, workspaceName, rule, span))
                                .toList();
                        logSampledSpan(evaluator, messages, scorableSpans.size());
                        if (!messages.isEmpty()) {
                            OnlineScoringSamplerSupport.publishSampled(onlineScorePublisher, log, messages,
                                    AutomationRuleEvaluatorType.SPAN_LLM_AS_JUDGE, workspaceId,
                                    workspaceName);
                        }
                    }
                    case AutomationRuleEvaluatorLlmAsJudge rule -> logUnsupportedEvaluatorType(rule);
                    case AutomationRuleEvaluatorUserDefinedMetricPython rule -> logUnsupportedEvaluatorType(rule);
                    case AutomationRuleEvaluatorTraceThreadLlmAsJudge rule -> logUnsupportedEvaluatorType(rule);
                    case AutomationRuleEvaluatorTraceThreadUserDefinedMetricPython rule ->
                        logUnsupportedEvaluatorType(rule);
                    case AutomationRuleEvaluatorSpanUserDefinedMetricPython rule -> {
                        var samples = scorableSpans.stream()
                                .filter(span -> shouldSampleSpan(rule, workspaceId, span))
                                .toList();
                        // After the usual checks, so a disabled or unmatched rule keeps its own skip reason.
                        if (!serviceTogglesConfig.isPythonEvaluatorAllowed(rule.getLastUpdatedBy())) {
                            if (!samples.isEmpty()) {
                                UserLog.logPythonEvaluatorNotAllowed(userFacingLogger, log, workspaceId,
                                        rule.getId());
                            }
                            return;
                        }
                        var messages = samples.stream()
                                .map(span -> toUserDefinedMetricPythonMessage(workspaceId, userName, workspaceName,
                                        rule, span))
                                .toList();
                        logSampledSpan(evaluator, messages, scorableSpans.size());
                        if (!messages.isEmpty()) {
                            OnlineScoringSamplerSupport.publishSampled(onlineScorePublisher, log, messages,
                                    AutomationRuleEvaluatorType.SPAN_USER_DEFINED_METRIC_PYTHON,
                                    workspaceId, workspaceName);
                        }
                    }
                }
            });
        });
    }

    private List<AutomationRuleEvaluator<?, ?>> findSpanEvaluators(UUID projectId, String workspaceId) {
        // Fetch all span-level evaluators by filtering at database level
        // Only fetch evaluators if their respective feature toggles are enabled
        List<AutomationRuleEvaluator<?, ?>> evaluators = new ArrayList<>();
        if (serviceTogglesConfig.isSpanLlmAsJudgeEnabled()) {
            evaluators.addAll(ruleEvaluatorService.findAll(
                    projectId, workspaceId, AutomationRuleEvaluatorType.SPAN_LLM_AS_JUDGE));
        }
        if (serviceTogglesConfig.isPythonEvaluatorEnabled()) {
            evaluators.addAll(ruleEvaluatorService.findAll(
                    projectId, workspaceId, AutomationRuleEvaluatorType.SPAN_USER_DEFINED_METRIC_PYTHON));
        }
        return evaluators;
    }

    /**
     * The spans table has no project name, and a score without one is stored in the Default Project.
     */
    private List<Span> withProjectNames(List<Span> spans, String workspaceId) {
        if (CollectionUtils.isEmpty(spans)) {
            return List.of();
        }
        var projectIds = spans.stream().map(Span::projectId).collect(Collectors.toSet());
        var projectNamesById = projectService.findIdToNameByIds(workspaceId, projectIds);
        var unresolvedProjectIds = projectIds.stream()
                .filter(projectId -> projectNamesById.get(projectId) == null)
                .toList();
        if (!unresolvedProjectIds.isEmpty()) {
            log.warn("Could not resolve the project names of updated spans, projectIds '{}', workspace '{}'",
                    unresolvedProjectIds, workspaceId);
        }
        return spans.stream()
                .map(span -> span.toBuilder().projectName(projectNamesById.get(span.projectId())).build())
                .toList();
    }

    private void logUnsupportedEvaluatorType(AutomationRuleEvaluator<?, ?> evaluator) {
        log.warn("Received unsupported evaluator type '{}' in span sampler. This should not happen.",
                evaluator.getType());
    }

    private boolean shouldSampleSpan(AutomationRuleEvaluator<?, SpanFilter> evaluator,
            String workspaceId, Span span) {
        // Check if rule is enabled first
        if (!evaluator.isEnabled()) {
            // Important to set the workspaceId for logging purposes
            try (var logContext = createSpanLoggingContext(workspaceId, evaluator, span)) {
                userFacingLogger.info(
                        "The spanId '{}' was skipped for rule: '{}' as the rule is disabled",
                        span.id(), evaluator.getName());
            }
            return false;
        }

        if (!filterEvaluationService.matchesAllFilters(evaluator.getFilters(), span)) {
            // Important to set the workspaceId for logging purposes
            try (var logContext = createSpanLoggingContext(workspaceId, evaluator, span)) {
                userFacingLogger.info(
                        "The spanId '{}' was skipped for rule: '{}' as it does not match the configured filters",
                        span.id(), evaluator.getName());
            }
            return false;
        }

        var shouldBeSampled = secureRandom.nextFloat() < evaluator.getSamplingRate();

        if (!shouldBeSampled) {
            // Important to set the workspaceId for logging purposes
            try (var logContext = createSpanLoggingContext(workspaceId, evaluator, span)) {
                userFacingLogger.info(
                        "The spanId '{}' was skipped for rule: '{}' and per the sampling rate '{}'",
                        span.id(), evaluator.getName(), evaluator.getSamplingRate());
            }
        }

        return shouldBeSampled;
    }

    private SpanToScoreLlmAsJudge toLlmAsJudgeMessage(String workspaceId, String userName, String workspaceName,
            AutomationRuleEvaluatorSpanLlmAsJudge evaluator,
            Span span) {
        return SpanToScoreLlmAsJudge.builder()
                .span(span)
                .ruleId(evaluator.getId())
                .ruleName(evaluator.getName())
                .llmAsJudgeCode(evaluator.getCode())
                .workspaceId(workspaceId)
                .userName(userName)
                .workspaceName(workspaceName)
                .build();
    }

    private SpanToScoreUserDefinedMetricPython toUserDefinedMetricPythonMessage(String workspaceId, String userName,
            String workspaceName,
            AutomationRuleEvaluatorSpanUserDefinedMetricPython evaluator,
            Span span) {
        return SpanToScoreUserDefinedMetricPython.builder()
                .span(span)
                .ruleId(evaluator.getId())
                .ruleName(evaluator.getName())
                .code(evaluator.getCode())
                .workspaceId(workspaceId)
                .userName(userName)
                .workspaceName(workspaceName)
                .ruleLastUpdatedBy(evaluator.getLastUpdatedBy())
                .build();
    }

    private void logSampledSpan(AutomationRuleEvaluator<?, ?> evaluator, List<?> messages, int totalSpans) {
        log.info("[AutomationRule '{}', type '{}'] Sampled '{}/{}' from span batch (expected rate: '{}')",
                evaluator.getName(),
                evaluator.getType(),
                messages.size(),
                totalSpans,
                evaluator.getSamplingRate());
    }

    private LogContextAware.Closable createSpanLoggingContext(String workspaceId,
            AutomationRuleEvaluator<?, ?> evaluator,
            Span span) {
        return wrapWithMdc(Map.of(
                UserLog.MARKER, UserLog.AUTOMATION_RULE_EVALUATOR.name(),
                UserLog.WORKSPACE_ID, workspaceId,
                UserLog.RULE_ID, evaluator.getId().toString(),
                UserLog.SPAN_ID, span.id().toString()));
    }
}
