package com.comet.opik.api.resources.v1.events;

import com.comet.opik.api.PromptType;
import com.comet.opik.api.Source;
import com.comet.opik.api.Trace;
import com.comet.opik.api.TraceUpdate;
import com.comet.opik.api.evaluators.AutomationRuleEvaluator;
import com.comet.opik.api.evaluators.AutomationRuleEvaluatorLlmAsJudge;
import com.comet.opik.api.evaluators.AutomationRuleEvaluatorLlmAsJudge.LlmAsJudgeCode;
import com.comet.opik.api.evaluators.AutomationRuleEvaluatorTraceThreadLlmAsJudge;
import com.comet.opik.api.evaluators.AutomationRuleEvaluatorTraceThreadUserDefinedMetricPython;
import com.comet.opik.api.evaluators.AutomationRuleEvaluatorType;
import com.comet.opik.api.evaluators.AutomationRuleEvaluatorUserDefinedMetricPython;
import com.comet.opik.api.evaluators.EvalTriggerScope;
import com.comet.opik.api.evaluators.OnlineScoringStatus;
import com.comet.opik.api.events.TraceToScoreLlmAsJudge;
import com.comet.opik.api.events.TraceToScoreUserDefinedMetricPython;
import com.comet.opik.api.events.TracesCreated;
import com.comet.opik.api.events.TracesUpdated;
import com.comet.opik.api.filter.Operator;
import com.comet.opik.api.filter.TraceField;
import com.comet.opik.api.filter.TraceFilter;
import com.comet.opik.domain.ProjectService;
import com.comet.opik.domain.TraceService;
import com.comet.opik.domain.evaluators.AutomationRuleEvaluatorService;
import com.comet.opik.domain.evaluators.OnlineScorePublisher;
import com.comet.opik.domain.evaluators.OnlineScoringStatusService;
import com.comet.opik.domain.evaluators.TraceFilterEvaluationService;
import com.comet.opik.infrastructure.ServiceTogglesConfig;
import com.comet.opik.infrastructure.auth.FixedOrganizationResolver;
import com.comet.opik.infrastructure.log.UserFacingLoggingFactory;
import com.comet.opik.podam.PodamFactoryUtils;
import com.comet.opik.utils.JsonUtils;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.apache.commons.lang3.RandomStringUtils;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.NullSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.Logger;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import uk.co.jemos.podam.api.PodamFactory;

import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static com.comet.opik.api.resources.utils.AutomationRuleEvaluatorTestUtils.toProjects;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class OnlineScoringSamplerTest {

    private final PodamFactory podamFactory = PodamFactoryUtils.newPodamFactory();

    @Mock
    private ServiceTogglesConfig serviceTogglesConfig;

    @Mock
    private AutomationRuleEvaluatorService ruleEvaluatorService;

    @Mock
    private OnlineScorePublisher onlineScorePublisher;

    @Mock
    private TraceService traceService;

    @Mock
    private ProjectService projectService;

    private OnlineScoringSampler onlineScoringSampler;
    @Mock
    private OnlineScoringStatusService scoringStatusService;
    private MockedStatic<UserFacingLoggingFactory> mockedFactory;
    private Logger userFacingLogger;

    private UUID projectId;
    private String workspaceId;
    private String userName;

    @BeforeEach
    void setUp() throws NoSuchAlgorithmException {
        mockedFactory = mockStatic(UserFacingLoggingFactory.class);
        userFacingLogger = mock(Logger.class);
        mockedFactory.when(() -> UserFacingLoggingFactory.getLogger(any(Class.class)))
                .thenReturn(userFacingLogger);

        onlineScoringSampler = new OnlineScoringSampler(
                serviceTogglesConfig,
                ruleEvaluatorService,
                new TraceFilterEvaluationService(),
                onlineScorePublisher,
                traceService,
                projectService,
                scoringStatusService);

        // enqueueMessage is reactive now; the sampler chains .contextWrite(...).subscribe() on the result.
        lenient().when(onlineScorePublisher.enqueueMessage(any(), any(), any())).thenReturn(Mono.empty());
        lenient().when(scoringStatusService.recordSkipped(any(), any(), any(), anyBoolean(), any()))
                .thenReturn(Mono.empty());

        projectId = UUID.randomUUID();
        workspaceId = UUID.randomUUID().toString();
        userName = "user-" + RandomStringUtils.secure().nextAlphanumeric(32);
    }

    @AfterEach
    void tearDown() {
        if (mockedFactory != null) {
            mockedFactory.close();
        }
    }

    @Nested
    class ServiceToggleTests {

        @Test
        void processesPythonEvaluatorWhenToggleEnabled() {
            var trace = createTrace(Source.SDK);
            var evaluator = createPythonEvaluator(1.0f);
            when(serviceTogglesConfig.isPythonEvaluatorAllowed(evaluator.getLastUpdatedBy())).thenReturn(true);
            whenFindAllPythonEvaluators(evaluator);

            onlineScoringSampler.onTracesCreated(new TracesCreated(List.of(trace), workspaceId, userName));

            verify(onlineScorePublisher).enqueueMessage(List.of(toPythonMessage(evaluator, trace)),
                    AutomationRuleEvaluatorType.USER_DEFINED_METRIC_PYTHON, null);
        }

        @Test
        void skipsPythonEvaluatorWhenToggleDisabled() {
            var trace = createTrace(Source.SDK);
            var evaluator = createPythonEvaluator(1.0f);
            when(serviceTogglesConfig.isPythonEvaluatorAllowed(evaluator.getLastUpdatedBy())).thenReturn(false);
            whenFindAllPythonEvaluators(evaluator);

            onlineScoringSampler.onTracesCreated(new TracesCreated(List.of(trace), workspaceId, userName));

            verify(onlineScorePublisher, never()).enqueueMessage(any(), any(), any());
            verify(userFacingLogger)
                    .warn("Rule not run: Python evaluators are not enabled for the user who last saved it");
        }

        @Test
        void recordsRefusedStatusForExperimentTraceWhenRuleAuthorNotAllowed() {
            var trace = createTrace(Source.EXPERIMENT);
            var evaluator = createPythonEvaluator(1.0f);
            when(serviceTogglesConfig.isPythonEvaluatorAllowed(evaluator.getLastUpdatedBy())).thenReturn(false);
            whenFindAllPythonEvaluators(evaluator);

            onlineScoringSampler.onTracesCreated(new TracesCreated(List.of(trace), workspaceId, userName));

            verify(onlineScorePublisher, never()).enqueueMessage(any(), any(), any());
            verify(scoringStatusService).recordSkipped(trace, workspaceId, evaluator.getId(), false,
                    OnlineScoringStatus.Reason.REFUSED);
        }

        @Test
        void keepsTheDisabledReasonWhenADisabledRuleAuthorIsNotAllowed() {
            var trace = createTrace(Source.SDK);
            var evaluator = createPythonEvaluator(1.0f).toBuilder().enabled(false).build();
            when(serviceTogglesConfig.isPythonEvaluatorAllowed(evaluator.getLastUpdatedBy())).thenReturn(false);
            whenFindAllPythonEvaluators(evaluator);

            onlineScoringSampler.onTracesCreated(new TracesCreated(List.of(trace), workspaceId, userName));

            verify(userFacingLogger, never())
                    .warn("Rule not run: Python evaluators are not enabled for the user who last saved it");
            verifyNoInteractions(scoringStatusService);
        }
    }

    @Nested
    class SourceFilteringTests {

        @ParameterizedTest
        @EnumSource(value = Source.class, names = {"SDK"})
        @NullSource
        void scoresTracesWithSdkOrNullSource(Source source) {
            var trace = createTrace(source);
            var evaluator = createLlmEvaluator(true, 1.0f, List.of());
            whenFindAllLlmEvaluators(evaluator);

            onlineScoringSampler.onTracesCreated(new TracesCreated(List.of(trace), workspaceId, userName));

            verify(onlineScorePublisher).enqueueMessage(List.of(toLlmMessage(evaluator, trace)),
                    AutomationRuleEvaluatorType.LLM_AS_JUDGE, null);
        }

        @ParameterizedTest
        @EnumSource(value = Source.class, mode = EnumSource.Mode.EXCLUDE, names = {"SDK", "EXPERIMENT"})
        void skipsTracesFromNonScorableSources(Source source) {
            var trace = createTrace(source);

            onlineScoringSampler.onTracesCreated(new TracesCreated(List.of(trace), workspaceId, userName));

            verifyNoInteractions(ruleEvaluatorService);
            verify(onlineScorePublisher, never()).enqueueMessage(any(), any(), any());
        }

        @Test
        void skipsEvaluatorSourceMonitoringTraces() {
            // The engine's own monitoring traces (OPIK-6994) carry Source.EVALUATOR, which is neither
            // an experiment nor production traffic, so the sampler never scores them — the engine
            // cannot evaluate its own output.
            var trace = createTrace(Source.EVALUATOR);

            onlineScoringSampler.onTracesCreated(new TracesCreated(List.of(trace), workspaceId, userName));

            verifyNoInteractions(ruleEvaluatorService);
            verifyNoInteractions(onlineScorePublisher);
        }
    }

    @Nested
    class TriggerScopeTests {

        @Test
        void productionScopeScoresOnlySdkTraces() {
            var sdkTrace = createTrace(Source.SDK);
            var expTrace = createTrace(Source.EXPERIMENT);
            var evaluator = createLlmEvaluator(true, 1.0f, List.of(), EvalTriggerScope.PRODUCTION);
            whenFindAllLlmEvaluators(evaluator);

            onlineScoringSampler
                    .onTracesCreated(new TracesCreated(List.of(sdkTrace, expTrace), workspaceId, userName));

            verify(onlineScorePublisher).enqueueMessage(List.of(toLlmMessage(evaluator, sdkTrace)),
                    AutomationRuleEvaluatorType.LLM_AS_JUDGE, null);
        }

        @Test
        void experimentScopeScoresOnlyExperimentTraces() {
            var sdkTrace = createTrace(Source.SDK);
            var expTrace = createTrace(Source.EXPERIMENT);
            var evaluator = createLlmEvaluator(true, 1.0f, List.of(), EvalTriggerScope.EXPERIMENT);
            whenFindAllLlmEvaluators(evaluator);

            onlineScoringSampler
                    .onTracesCreated(new TracesCreated(List.of(sdkTrace, expTrace), workspaceId, userName));

            verify(onlineScorePublisher).enqueueMessage(List.of(toLlmMessage(evaluator, expTrace)),
                    AutomationRuleEvaluatorType.LLM_AS_JUDGE, null);
        }

        @Test
        void bothScopeScoresAllTraces() {
            var sdkTrace = createTrace(Source.SDK);
            var expTrace = createTrace(Source.EXPERIMENT);
            var evaluator = createLlmEvaluator(true, 1.0f, List.of(), EvalTriggerScope.BOTH);
            whenFindAllLlmEvaluators(evaluator);

            onlineScoringSampler
                    .onTracesCreated(new TracesCreated(List.of(sdkTrace, expTrace), workspaceId, userName));

            verify(onlineScorePublisher).enqueueMessage(
                    List.of(toLlmMessage(evaluator, sdkTrace), toLlmMessage(evaluator, expTrace)),
                    AutomationRuleEvaluatorType.LLM_AS_JUDGE, null);
        }

    }

    @Nested
    class SelectedRuleIdsTests {

        @Test
        void scoresPickedRuleOnExperimentTracesWhateverItsTriggerScope() {
            var evaluator = createLlmEvaluator(true, 1.0f, List.of(), EvalTriggerScope.PRODUCTION);
            var trace = createTrace(Source.EXPERIMENT).toBuilder()
                    .metadata(metadataWithRuleIds(evaluator.getId()))
                    .build();
            whenFindAllLlmEvaluators(evaluator);

            onlineScoringSampler.onTracesCreated(new TracesCreated(List.of(trace), workspaceId, userName));

            verify(onlineScorePublisher).enqueueMessage(List.of(toLlmMessage(evaluator, trace)),
                    AutomationRuleEvaluatorType.LLM_AS_JUDGE, null);
        }

        @Test
        void scoresPickedRuleThoughItIsDisabledFilteredAndSampledOut() {
            var filter = TraceFilter.builder()
                    .field(TraceField.NAME)
                    .operator(Operator.EQUAL)
                    .value("expected-name")
                    .build();
            var evaluator = createLlmEvaluator(false, 0.0f, List.of(filter), EvalTriggerScope.PRODUCTION);
            var trace = createTrace(Source.EXPERIMENT).toBuilder()
                    .name("no-match")
                    .metadata(metadataWithRuleIds(evaluator.getId()))
                    .build();
            whenFindAllLlmEvaluators(evaluator);

            onlineScoringSampler.onTracesCreated(new TracesCreated(List.of(trace), workspaceId, userName));

            verify(onlineScorePublisher).enqueueMessage(List.of(toLlmMessage(evaluator, trace)),
                    AutomationRuleEvaluatorType.LLM_AS_JUDGE, null);
        }

        @Test
        void scoresPickedPythonRuleOnExperimentTracesWhenToggleIsEnabled() {
            var evaluator = createPythonEvaluator(0.0f, EvalTriggerScope.PRODUCTION);
            when(serviceTogglesConfig.isPythonEvaluatorAllowed(evaluator.getLastUpdatedBy())).thenReturn(true);
            var trace = createTrace(Source.EXPERIMENT).toBuilder()
                    .metadata(metadataWithRuleIds(evaluator.getId()))
                    .build();
            whenFindAllPythonEvaluators(evaluator);

            onlineScoringSampler.onTracesCreated(new TracesCreated(List.of(trace), workspaceId, userName));

            verify(onlineScorePublisher).enqueueMessage(List.of(toPythonMessage(evaluator, trace)),
                    AutomationRuleEvaluatorType.USER_DEFINED_METRIC_PYTHON, null);
        }

        @Test
        void skipsPickedPythonRuleOnExperimentTracesWhenToggleIsDisabled() {
            var evaluator = createPythonEvaluator(0.0f, EvalTriggerScope.PRODUCTION);
            when(serviceTogglesConfig.isPythonEvaluatorAllowed(evaluator.getLastUpdatedBy())).thenReturn(false);
            var trace = createTrace(Source.EXPERIMENT).toBuilder()
                    .metadata(metadataWithRuleIds(evaluator.getId()))
                    .build();
            whenFindAllPythonEvaluators(evaluator);

            onlineScoringSampler.onTracesCreated(new TracesCreated(List.of(trace), workspaceId, userName));

            verify(onlineScorePublisher, never()).enqueueMessage(any(), any(), any());
        }

        @Test
        void skipsUnpickedProductionScopedRuleOnExperimentTraces() {
            var picked = createLlmEvaluator(true, 1.0f, List.of(), EvalTriggerScope.PRODUCTION);
            var unpicked = createLlmEvaluator(true, 1.0f, List.of(), EvalTriggerScope.PRODUCTION);
            var trace = createTrace(Source.EXPERIMENT).toBuilder()
                    .metadata(metadataWithRuleIds(picked.getId()))
                    .build();
            whenFindAllLlmEvaluators(picked, unpicked);

            onlineScoringSampler.onTracesCreated(new TracesCreated(List.of(trace), workspaceId, userName));

            verify(onlineScorePublisher).enqueueMessage(List.of(toLlmMessage(picked, trace)),
                    AutomationRuleEvaluatorType.LLM_AS_JUDGE, null);
            verify(onlineScorePublisher, times(1)).enqueueMessage(any(), any(), any());
        }

        @Test
        void scoresUnpickedExperimentScopedRuleAlongsideThePickedOne() {
            var picked = createLlmEvaluator(true, 1.0f, List.of(), EvalTriggerScope.PRODUCTION);
            var experimentScoped = createLlmEvaluator(true, 1.0f, List.of(), EvalTriggerScope.EXPERIMENT);
            var trace = createTrace(Source.EXPERIMENT).toBuilder()
                    .metadata(metadataWithRuleIds(picked.getId()))
                    .build();
            whenFindAllLlmEvaluators(picked, experimentScoped);

            onlineScoringSampler.onTracesCreated(new TracesCreated(List.of(trace), workspaceId, userName));

            ArgumentCaptor<List<TraceToScoreLlmAsJudge>> captor = ArgumentCaptor.forClass(List.class);
            verify(onlineScorePublisher, times(2)).enqueueMessage(captor.capture(),
                    eq(AutomationRuleEvaluatorType.LLM_AS_JUDGE), isNull());

            assertThat(captor.getAllValues()).containsExactlyInAnyOrder(
                    List.of(toLlmMessage(picked, trace)),
                    List.of(toLlmMessage(experimentScoped, trace)));
        }

        @Test
        void scoresARuleQualifyingOnBothPathsOnlyOnce() {
            var evaluator = createLlmEvaluator(true, 1.0f, List.of(), EvalTriggerScope.BOTH);
            var trace = createTrace(Source.EXPERIMENT).toBuilder()
                    .metadata(metadataWithRuleIds(evaluator.getId()))
                    .build();
            whenFindAllLlmEvaluators(evaluator);

            onlineScoringSampler.onTracesCreated(new TracesCreated(List.of(trace), workspaceId, userName));

            verify(onlineScorePublisher).enqueueMessage(List.of(toLlmMessage(evaluator, trace)),
                    AutomationRuleEvaluatorType.LLM_AS_JUDGE, null);
            verify(onlineScorePublisher, times(1)).enqueueMessage(any(), any(), any());
        }

        @Test
        void scoresEachExperimentTraceOnlyByItsOwnSelectedRuleIds() {
            var evalA = createLlmEvaluator(true, 1.0f, List.of(), EvalTriggerScope.PRODUCTION);
            var evalB = createLlmEvaluator(true, 1.0f, List.of(), EvalTriggerScope.PRODUCTION);
            var unrelated = createLlmEvaluator(true, 1.0f, List.of(), EvalTriggerScope.PRODUCTION);

            var traceA = createTrace(Source.EXPERIMENT).toBuilder()
                    .metadata(metadataWithRuleIds(evalA.getId()))
                    .build();
            var traceB = createTrace(Source.EXPERIMENT).toBuilder()
                    .metadata(metadataWithRuleIds(evalB.getId()))
                    .build();

            whenFindAllLlmEvaluators(evalA, evalB, unrelated);

            onlineScoringSampler.onTracesCreated(new TracesCreated(List.of(traceA, traceB), workspaceId, userName));

            // evalA enqueues traceA only; evalB enqueues traceB only; unrelated never enqueues.
            ArgumentCaptor<List<TraceToScoreLlmAsJudge>> captor = ArgumentCaptor.forClass(List.class);
            verify(onlineScorePublisher, times(2)).enqueueMessage(captor.capture(),
                    eq(AutomationRuleEvaluatorType.LLM_AS_JUDGE), isNull());

            assertThat(captor.getAllValues()).containsExactlyInAnyOrder(
                    List.of(toLlmMessage(evalA, traceA)),
                    List.of(toLlmMessage(evalB, traceB)));
        }

        @ParameterizedTest
        @EnumSource(value = Source.class, names = {"SDK"})
        @NullSource
        void ignoresSelectedRuleIdsOnProductionTraffic(Source source) {
            var picked = createLlmEvaluator(true, 1.0f, List.of(), EvalTriggerScope.PRODUCTION);
            var unpicked = createLlmEvaluator(true, 1.0f, List.of(), EvalTriggerScope.PRODUCTION);
            var trace = createTrace(source).toBuilder()
                    .metadata(metadataWithRuleIds(picked.getId()))
                    .build();
            whenFindAllLlmEvaluators(picked, unpicked);

            onlineScoringSampler.onTracesCreated(new TracesCreated(List.of(trace), workspaceId, userName));

            verify(onlineScorePublisher).enqueueMessage(List.of(toLlmMessage(picked, trace)),
                    AutomationRuleEvaluatorType.LLM_AS_JUDGE, null);
            verify(onlineScorePublisher).enqueueMessage(List.of(toLlmMessage(unpicked, trace)),
                    AutomationRuleEvaluatorType.LLM_AS_JUDGE, null);
        }

        @Test
        void skipsMalformedUuidsButKeepsValidOnesInSelectedRuleIds() {
            var evaluator = createLlmEvaluator(true, 1.0f, List.of(), EvalTriggerScope.PRODUCTION);
            var metadata = JsonUtils.createObjectNode();
            metadata.putArray("selected_rule_ids")
                    .add(evaluator.getId().toString())
                    .add("not-a-uuid");
            var trace = createTrace(Source.EXPERIMENT).toBuilder().metadata(metadata).build();
            whenFindAllLlmEvaluators(evaluator);

            onlineScoringSampler.onTracesCreated(new TracesCreated(List.of(trace), workspaceId, userName));

            verify(onlineScorePublisher).enqueueMessage(List.of(toLlmMessage(evaluator, trace)),
                    AutomationRuleEvaluatorType.LLM_AS_JUDGE, null);
        }

        @Test
        void treatsNonArraySelectedRuleIdsAsAbsent() {
            var evaluator = createLlmEvaluator(true, 1.0f, List.of(), EvalTriggerScope.PRODUCTION);
            var metadata = JsonUtils.createObjectNode();
            metadata.put("selected_rule_ids", "not-an-array");
            var trace = createTrace(Source.EXPERIMENT).toBuilder().metadata(metadata).build();
            whenFindAllLlmEvaluators(evaluator);

            onlineScoringSampler.onTracesCreated(new TracesCreated(List.of(trace), workspaceId, userName));

            verify(onlineScorePublisher, never()).enqueueMessage(any(), any(), any());
        }

        @Test
        void treatsMissingSelectedRuleIdsKeyAsAbsent() {
            var evaluator = createLlmEvaluator(true, 1.0f, List.of(), EvalTriggerScope.PRODUCTION);
            var metadata = JsonUtils.createObjectNode();
            metadata.put("other_field", "value");
            var trace = createTrace(Source.EXPERIMENT).toBuilder().metadata(metadata).build();
            whenFindAllLlmEvaluators(evaluator);

            onlineScoringSampler.onTracesCreated(new TracesCreated(List.of(trace), workspaceId, userName));

            verify(onlineScorePublisher, never()).enqueueMessage(any(), any(), any());
        }

        @Test
        void skipsNonTextualEntriesInSelectedRuleIdsArray() {
            var evaluator = createLlmEvaluator(true, 1.0f, List.of(), EvalTriggerScope.PRODUCTION);
            var metadata = JsonUtils.createObjectNode();
            metadata.putArray("selected_rule_ids")
                    .add(evaluator.getId().toString())
                    .add(123);
            var trace = createTrace(Source.EXPERIMENT).toBuilder().metadata(metadata).build();
            whenFindAllLlmEvaluators(evaluator);

            onlineScoringSampler.onTracesCreated(new TracesCreated(List.of(trace), workspaceId, userName));

            verify(onlineScorePublisher).enqueueMessage(List.of(toLlmMessage(evaluator, trace)),
                    AutomationRuleEvaluatorType.LLM_AS_JUDGE, null);
        }
    }

    @Nested
    class RuleFilteringTests {

        @Test
        void skipsDisabledEvaluators() {
            var trace = createTrace(Source.SDK);
            var evaluator = createLlmEvaluator(false, 1.0f, List.of());
            whenFindAllLlmEvaluators(evaluator);

            onlineScoringSampler.onTracesCreated(new TracesCreated(List.of(trace), workspaceId, userName));

            verify(onlineScorePublisher, never()).enqueueMessage(any(), any(), any());
        }

        @Test
        void skipsTracesThatDontMatchEvaluatorFilters() {
            var trace = createTrace(Source.SDK);
            var nonMatchingFilter = TraceFilter.builder()
                    .field(TraceField.NAME)
                    .operator(Operator.EQUAL)
                    .value("definitely-not-the-name-" + UUID.randomUUID())
                    .build();
            var evaluator = createLlmEvaluator(true, 1.0f, List.of(nonMatchingFilter));
            whenFindAllLlmEvaluators(evaluator);

            onlineScoringSampler.onTracesCreated(new TracesCreated(List.of(trace), workspaceId, userName));

            verify(onlineScorePublisher, never()).enqueueMessage(any(), any(), any());
        }

        @Test
        void processesTracesThatMatchEvaluatorFilters() {
            var trace = createTrace(Source.SDK);
            var matchingFilter = TraceFilter.builder()
                    .field(TraceField.NAME)
                    .operator(Operator.EQUAL)
                    .value(trace.name())
                    .build();
            var evaluator = createLlmEvaluator(true, 1.0f, List.of(matchingFilter));
            whenFindAllLlmEvaluators(evaluator);

            onlineScoringSampler.onTracesCreated(new TracesCreated(List.of(trace), workspaceId, userName));

            verify(onlineScorePublisher).enqueueMessage(List.of(toLlmMessage(evaluator, trace)),
                    AutomationRuleEvaluatorType.LLM_AS_JUDGE, null);
        }
    }

    @Nested
    class SamplingRateTests {

        @Test
        void doesNotEnqueueLlmJudgeWhenSamplingRateIsZero() {
            var trace = createTrace(Source.SDK);
            var evaluator = createLlmEvaluator(true, 0.0f, List.of());
            whenFindAllLlmEvaluators(evaluator);

            onlineScoringSampler.onTracesCreated(new TracesCreated(List.of(trace), workspaceId, userName));

            verify(onlineScorePublisher, never()).enqueueMessage(any(), any(), any());
        }

        @Test
        void doesNotEnqueuePythonEvaluatorWhenSamplingRateIsZero() {
            var trace = createTrace(Source.SDK);
            var evaluator = createPythonEvaluator(0.0f);
            when(serviceTogglesConfig.isPythonEvaluatorAllowed(evaluator.getLastUpdatedBy())).thenReturn(true);
            whenFindAllPythonEvaluators(evaluator);

            onlineScoringSampler.onTracesCreated(new TracesCreated(List.of(trace), workspaceId, userName));

            verify(onlineScorePublisher, never()).enqueueMessage(any(), any(), any());
        }

        @Test
        void samplesAllTracesWhenSamplingRateIsOne() {
            var trace1 = createTrace(Source.SDK);
            var trace2 = createTrace(Source.SDK);
            var evaluator = createLlmEvaluator(true, 1.0f, List.of());
            whenFindAllLlmEvaluators(evaluator);

            onlineScoringSampler.onTracesCreated(new TracesCreated(List.of(trace1, trace2), workspaceId, userName));

            verify(onlineScorePublisher).enqueueMessage(
                    List.of(toLlmMessage(evaluator, trace1), toLlmMessage(evaluator, trace2)),
                    AutomationRuleEvaluatorType.LLM_AS_JUDGE, null);
        }

        @Test
        void scoresExperimentTracesWhenSamplingRateIsZero() {
            var trace = createTrace(Source.EXPERIMENT);
            var evaluator = createLlmEvaluator(true, 0.0f, List.of());
            whenFindAllLlmEvaluators(evaluator);

            onlineScoringSampler.onTracesCreated(new TracesCreated(List.of(trace), workspaceId, userName));

            verify(onlineScorePublisher).enqueueMessage(List.of(toLlmMessage(evaluator, trace)),
                    AutomationRuleEvaluatorType.LLM_AS_JUDGE, null);
        }

        @Test
        void scoresExperimentTracesButSkipsProductionTracesWhenSamplingRateIsZero() {
            var sdkTrace = createTrace(Source.SDK);
            var experimentTrace = createTrace(Source.EXPERIMENT);
            var evaluator = createLlmEvaluator(true, 0.0f, List.of());
            whenFindAllLlmEvaluators(evaluator);

            onlineScoringSampler
                    .onTracesCreated(new TracesCreated(List.of(sdkTrace, experimentTrace), workspaceId, userName));

            verify(onlineScorePublisher).enqueueMessage(List.of(toLlmMessage(evaluator, experimentTrace)),
                    AutomationRuleEvaluatorType.LLM_AS_JUDGE, null);
        }

        @Test
        void scoresPickedRuleTracesWhenSamplingRateIsZero() {
            var evaluator = createLlmEvaluator(true, 0.0f, List.of(), EvalTriggerScope.PRODUCTION);
            var trace = createTrace(Source.EXPERIMENT).toBuilder()
                    .metadata(metadataWithRuleIds(evaluator.getId()))
                    .build();
            whenFindAllLlmEvaluators(evaluator);

            onlineScoringSampler.onTracesCreated(new TracesCreated(List.of(trace), workspaceId, userName));

            verify(onlineScorePublisher).enqueueMessage(List.of(toLlmMessage(evaluator, trace)),
                    AutomationRuleEvaluatorType.LLM_AS_JUDGE, null);
        }

        @Test
        void scoresExperimentTracesWhenSamplingRateIsZeroForPythonEvaluator() {
            var trace = createTrace(Source.EXPERIMENT);
            var evaluator = createPythonEvaluator(0.0f);
            when(serviceTogglesConfig.isPythonEvaluatorAllowed(evaluator.getLastUpdatedBy())).thenReturn(true);
            whenFindAllPythonEvaluators(evaluator);

            onlineScoringSampler.onTracesCreated(new TracesCreated(List.of(trace), workspaceId, userName));

            verify(onlineScorePublisher).enqueueMessage(List.of(toPythonMessage(evaluator, trace)),
                    AutomationRuleEvaluatorType.USER_DEFINED_METRIC_PYTHON, null);
        }

        @Test
        void ignoresFiltersOnExperimentTraces() {
            var trace = createTrace(Source.EXPERIMENT).toBuilder().name("no-match").build();
            var filter = TraceFilter.builder()
                    .field(TraceField.NAME)
                    .operator(Operator.EQUAL)
                    .value("expected-name")
                    .build();
            var evaluator = createLlmEvaluator(true, 0.0f, List.of(filter));
            whenFindAllLlmEvaluators(evaluator);

            onlineScoringSampler.onTracesCreated(new TracesCreated(List.of(trace), workspaceId, userName));

            verify(onlineScorePublisher).enqueueMessage(List.of(toLlmMessage(evaluator, trace)),
                    AutomationRuleEvaluatorType.LLM_AS_JUDGE, null);
        }

        @Test
        void stillHonoursDisabledRuleOnExperimentTraces() {
            var trace = createTrace(Source.EXPERIMENT);
            var evaluator = createLlmEvaluator(false, 0.0f, List.of());
            whenFindAllLlmEvaluators(evaluator);

            onlineScoringSampler.onTracesCreated(new TracesCreated(List.of(trace), workspaceId, userName));

            verify(onlineScorePublisher, never()).enqueueMessage(any(), any(), any());
        }
    }

    @Nested
    class MultipleProjectsTests {

        @Test
        void processesTracesFromMultipleProjectsIndependently() {
            var trace1 = createTrace(Source.SDK);
            var otherProjectId = UUID.randomUUID();
            var trace2 = createTrace(Source.SDK).toBuilder().projectId(otherProjectId).build();
            var evaluator1 = createLlmEvaluator(true, 1.0f, List.of());
            var evaluator2 = createLlmEvaluator(true, 1.0f, List.of());

            when(ruleEvaluatorService
                    .<LlmAsJudgeCode, TraceFilter, AutomationRuleEvaluatorLlmAsJudge>findAll(projectId, workspaceId))
                    .thenReturn(List.of(evaluator1));
            when(ruleEvaluatorService
                    .<LlmAsJudgeCode, TraceFilter, AutomationRuleEvaluatorLlmAsJudge>findAll(otherProjectId,
                            workspaceId))
                    .thenReturn(List.of(evaluator2));

            onlineScoringSampler.onTracesCreated(new TracesCreated(List.of(trace1, trace2), workspaceId, userName));

            verify(onlineScorePublisher).enqueueMessage(List.of(toLlmMessage(evaluator1, trace1)),
                    AutomationRuleEvaluatorType.LLM_AS_JUDGE, null);
            verify(onlineScorePublisher).enqueueMessage(List.of(toLlmMessage(evaluator2, trace2)),
                    AutomationRuleEvaluatorType.LLM_AS_JUDGE, null);
        }
    }

    @Nested
    class EmptyCasesTests {

        @Test
        void handlesEmptyTracesList() {
            onlineScoringSampler.onTracesCreated(new TracesCreated(List.of(), workspaceId, userName));

            verifyNoInteractions(ruleEvaluatorService);
            verify(onlineScorePublisher, never()).enqueueMessage(any(), any(), any());
        }

        @Test
        void filtersOutPartialTracesWithoutEndTime() {
            var partialTrace = createTrace(Source.SDK).toBuilder().endTime(null).build();
            var completeTrace = createTrace(Source.SDK);
            var evaluator = createLlmEvaluator(true, 1.0f, List.of());
            whenFindAllLlmEvaluators(evaluator);

            onlineScoringSampler.onTracesCreated(
                    new TracesCreated(List.of(partialTrace, completeTrace), workspaceId, userName));

            verify(onlineScorePublisher).enqueueMessage(List.of(toLlmMessage(evaluator, completeTrace)),
                    AutomationRuleEvaluatorType.LLM_AS_JUDGE, null);
        }

        @Test
        void handlesNoEvaluatorsFound() {
            var trace = createTrace(Source.SDK);
            whenFindAllLlmEvaluators();

            onlineScoringSampler.onTracesCreated(new TracesCreated(List.of(trace), workspaceId, userName));

            verify(onlineScorePublisher, never()).enqueueMessage(any(), any(), any());
        }
    }

    @Nested
    class OrganizationTests {

        private final String organizationId = UUID.randomUUID().toString();
        private final FixedOrganizationResolver resolver = FixedOrganizationResolver.of(organizationId);

        @Test
        void judgeMessageCarriesTheOrganizationOfTheCreatedTraces() {
            var trace = createTrace(Source.EXPERIMENT);
            var evaluator = createLlmEvaluator(true, 1.0f, List.of());
            whenFindAllLlmEvaluators(evaluator);

            onlineScoringSampler.onTracesCreated(tracesCreated(trace));

            verify(onlineScorePublisher).enqueueMessage(
                    List.of(toLlmMessage(evaluator, trace)), AutomationRuleEvaluatorType.LLM_AS_JUDGE, organizationId);
            assertThat(resolver.lookups()).isOne();
        }

        @Test
        void judgeMessageCarriesTheOrganizationOfTheUpdatedTraces() {
            var trace = createTrace(Source.SDK);
            var event = TracesUpdated.builder()
                    .projectIds(Set.of(projectId))
                    .traceIds(Set.of(trace.id()))
                    .workspaceId(workspaceId)
                    .userName(userName)
                    .traceUpdate(TraceUpdate.builder().endTime(Instant.now()).build())
                    .organizationId(resolver.organizationId())
                    .build();
            var evaluator = createLlmEvaluator(true, 1.0f, List.of());
            when(traceService.getByIds(List.of(trace.id()))).thenReturn(Flux.just(trace));
            whenFindAllLlmEvaluators(evaluator);

            onlineScoringSampler.onTracesUpdated(event);

            verify(onlineScorePublisher).enqueueMessage(
                    List.of(toLlmMessage(evaluator, trace)), AutomationRuleEvaluatorType.LLM_AS_JUDGE, organizationId);
            assertThat(resolver.lookups()).isOne();
        }

        @Test
        void noLookupWhenTheProjectHasNoRules() {
            whenFindAllLlmEvaluators();

            onlineScoringSampler.onTracesCreated(tracesCreated(createTrace(Source.SDK)));

            verify(onlineScorePublisher, never()).enqueueMessage(any(), any(), any());
            assertThat(resolver.lookups()).isZero();
        }

        @Test
        void noLookupWhenNoTraceIsSampled() {
            whenFindAllLlmEvaluators(createLlmEvaluator(false, 1.0f, List.of()));

            onlineScoringSampler.onTracesCreated(tracesCreated(createTrace(Source.SDK)));

            verify(onlineScorePublisher, never()).enqueueMessage(any(), any(), any());
            assertThat(resolver.lookups()).isZero();
        }

        @Test
        void noLookupForPythonMetricMessages() {
            var trace = createTrace(Source.SDK);
            var evaluator = createPythonEvaluator(1.0f);
            when(serviceTogglesConfig.isPythonEvaluatorAllowed(evaluator.getLastUpdatedBy())).thenReturn(true);
            whenFindAllPythonEvaluators(evaluator);

            onlineScoringSampler.onTracesCreated(tracesCreated(trace));

            verify(onlineScorePublisher).enqueueMessage(List.of(toPythonMessage(evaluator, trace)),
                    AutomationRuleEvaluatorType.USER_DEFINED_METRIC_PYTHON, null);
            assertThat(resolver.lookups()).isZero();
        }

        @Test
        void threadJudgeRuleLooksTheOrganizationUpForCreatedThreadTraces() {
            whenFindAllReturns(createThreadLlmEvaluator(true));

            onlineScoringSampler.onTracesCreated(tracesCreated(createThreadTrace()));

            verify(onlineScorePublisher, never()).enqueueMessage(any(), any(), any());
            assertThat(resolver.lookups()).isOne();
        }

        @Test
        void threadJudgeRuleLooksTheOrganizationUpForUpdatedThreadTraces() {
            var trace = createThreadTrace();
            var event = TracesUpdated.builder()
                    .projectIds(Set.of(projectId))
                    .traceIds(Set.of(trace.id()))
                    .workspaceId(workspaceId)
                    .userName(userName)
                    .traceUpdate(TraceUpdate.builder().endTime(Instant.now()).build())
                    .organizationId(resolver.organizationId())
                    .build();
            when(traceService.getByIds(List.of(trace.id()))).thenReturn(Flux.just(trace));
            whenFindAllReturns(createThreadLlmEvaluator(true));

            onlineScoringSampler.onTracesUpdated(event);

            assertThat(resolver.lookups()).isOne();
        }

        @Test
        void traceAndThreadJudgesShareOneLookup() {
            var trace = createThreadTrace();
            var evaluator = createLlmEvaluator(true, 1.0f, List.of());
            whenFindAllReturns(evaluator, createThreadLlmEvaluator(true));

            onlineScoringSampler.onTracesCreated(tracesCreated(trace).toBuilder()
                    .organizationId(resolver.organizationId().cache())
                    .build());

            verify(onlineScorePublisher).enqueueMessage(
                    List.of(toLlmMessage(evaluator, trace)), AutomationRuleEvaluatorType.LLM_AS_JUDGE, organizationId);
            assertThat(resolver.lookups()).isOne();
        }

        @Test
        void noLookupWhenTheThreadJudgeRuleIsDisabled() {
            whenFindAllReturns(createThreadLlmEvaluator(false));

            onlineScoringSampler.onTracesCreated(tracesCreated(createThreadTrace()));

            assertThat(resolver.lookups()).isZero();
        }

        @Test
        void noLookupForThreadPythonMetricRules() {
            whenFindAllReturns(podamFactory.manufacturePojo(
                    AutomationRuleEvaluatorTraceThreadUserDefinedMetricPython.class).toBuilder()
                    .projects(toProjects(Set.of(projectId)))
                    .enabled(true)
                    .build());

            onlineScoringSampler.onTracesCreated(tracesCreated(createThreadTrace()));

            assertThat(resolver.lookups()).isZero();
        }

        @Test
        void noLookupForTracesOutsideAThread() {
            whenFindAllReturns(createThreadLlmEvaluator(true));

            onlineScoringSampler.onTracesCreated(tracesCreated(createThreadTrace().toBuilder()
                    .threadId(null)
                    .build()));

            assertThat(resolver.lookups()).isZero();
        }

        private TracesCreated tracesCreated(Trace trace) {
            return TracesCreated.builder()
                    .traces(List.of(trace))
                    .workspaceId(workspaceId)
                    .userName(userName)
                    .organizationId(resolver.organizationId())
                    .build();
        }

        private Trace createThreadTrace() {
            return createTrace(Source.SDK).toBuilder()
                    .threadId("thread-" + RandomStringUtils.secure().nextAlphanumeric(32))
                    .build();
        }

        private AutomationRuleEvaluatorTraceThreadLlmAsJudge createThreadLlmEvaluator(boolean enabled) {
            return podamFactory.manufacturePojo(AutomationRuleEvaluatorTraceThreadLlmAsJudge.class).toBuilder()
                    .projects(toProjects(Set.of(projectId)))
                    .enabled(enabled)
                    .build();
        }

        private void whenFindAllReturns(AutomationRuleEvaluator<?, ?>... evaluators) {
            doReturn(List.of(evaluators)).when(ruleEvaluatorService).findAll(projectId, workspaceId);
        }
    }

    @Nested
    class TracesUpdatedTests {

        @ParameterizedTest
        @EnumSource(value = Source.class, names = {"SDK", "EXPERIMENT"})
        @NullSource
        void processesOnTracesUpdatedWithEndTimeForScorableSource(Source source) {
            var trace = createTrace(source);
            var traceUpdate = TraceUpdate.builder().endTime(Instant.now()).build();
            var event = new TracesUpdated(Set.of(projectId), Set.of(trace.id()),
                    workspaceId, userName, traceUpdate);
            var evaluator = createLlmEvaluator(true, 1.0f, List.of());

            when(traceService.getByIds(List.of(trace.id()))).thenReturn(Flux.just(trace));
            whenFindAllLlmEvaluators(evaluator);

            onlineScoringSampler.onTracesUpdated(event);

            verify(onlineScorePublisher).enqueueMessage(List.of(toLlmMessage(evaluator, trace)),
                    AutomationRuleEvaluatorType.LLM_AS_JUDGE, null);
        }

        @Test
        void skipsOnTracesUpdatedWhenEndTimeIsNull() {
            var traceUpdate = TraceUpdate.builder().build();
            var event = new TracesUpdated(Set.of(projectId), Set.of(UUID.randomUUID()),
                    workspaceId, userName, traceUpdate);

            onlineScoringSampler.onTracesUpdated(event);

            verifyNoInteractions(traceService);
            verifyNoInteractions(ruleEvaluatorService);
            verify(onlineScorePublisher, never()).enqueueMessage(any(), any(), any());
        }

        @Test
        void filtersOutPartialTracesReturnedByTraceService() {
            var partialTrace = createTrace(Source.SDK).toBuilder().endTime(null).build();
            var traceUpdate = TraceUpdate.builder().endTime(Instant.now()).build();
            var event = new TracesUpdated(Set.of(projectId), Set.of(partialTrace.id()),
                    workspaceId, userName, traceUpdate);

            when(traceService.getByIds(List.of(partialTrace.id()))).thenReturn(Flux.just(partialTrace));

            onlineScoringSampler.onTracesUpdated(event);

            verifyNoInteractions(ruleEvaluatorService);
            verify(onlineScorePublisher, never()).enqueueMessage(any(), any(), any());
        }

        @ParameterizedTest
        @EnumSource(value = Source.class, mode = EnumSource.Mode.EXCLUDE, names = {"SDK", "EXPERIMENT"})
        void skipsNonScorableTracesViaTracesUpdatedPath(Source source) {
            var trace = createTrace(source);
            var traceUpdate = TraceUpdate.builder().endTime(Instant.now()).build();
            var event = new TracesUpdated(Set.of(projectId), Set.of(trace.id()),
                    workspaceId, userName, traceUpdate);

            when(traceService.getByIds(List.of(trace.id()))).thenReturn(Flux.just(trace));

            onlineScoringSampler.onTracesUpdated(event);

            verifyNoInteractions(ruleEvaluatorService);
            verify(onlineScorePublisher, never()).enqueueMessage(any(), any(), any());
        }
    }

    @Nested
    class ProjectNameEnrichmentTests {

        @Test
        void enrichesProjectNameOnUpdatedTracesMissingIt() {
            var trace = createTrace(Source.SDK).toBuilder().projectName(null).build();
            var traceUpdate = TraceUpdate.builder().endTime(Instant.now()).build();
            var event = new TracesUpdated(Set.of(projectId), Set.of(trace.id()),
                    workspaceId, userName, traceUpdate);
            var evaluator = createLlmEvaluator(true, 1.0f, List.of());

            when(traceService.getByIds(List.of(trace.id()))).thenReturn(Flux.just(trace));
            when(projectService.findIdToNameByIds(eq(workspaceId), eq(Set.of(projectId))))
                    .thenReturn(Map.of(projectId, "resolved-project-name"));
            whenFindAllLlmEvaluators(evaluator);

            onlineScoringSampler.onTracesUpdated(event);

            @SuppressWarnings("unchecked")
            var captor = (ArgumentCaptor<List<TraceToScoreLlmAsJudge>>) (ArgumentCaptor<?>) ArgumentCaptor
                    .forClass(List.class);
            verify(onlineScorePublisher).enqueueMessage(captor.capture(),
                    eq(AutomationRuleEvaluatorType.LLM_AS_JUDGE), isNull());
            assertThat(captor.getValue()).hasSize(1);
            assertThat(captor.getValue().get(0).trace().projectName()).isEqualTo("resolved-project-name");
        }

        @Test
        void leavesProjectNameNullAndStillPublishesWhenLookupMisses() {
            var trace = createTrace(Source.SDK).toBuilder().projectName(null).build();
            var traceUpdate = TraceUpdate.builder().endTime(Instant.now()).build();
            var event = new TracesUpdated(Set.of(projectId), Set.of(trace.id()),
                    workspaceId, userName, traceUpdate);
            var evaluator = createLlmEvaluator(true, 1.0f, List.of());

            when(traceService.getByIds(List.of(trace.id()))).thenReturn(Flux.just(trace));
            when(projectService.findIdToNameByIds(eq(workspaceId), eq(Set.of(projectId))))
                    .thenReturn(Map.of()); // lookup miss
            whenFindAllLlmEvaluators(evaluator);

            onlineScoringSampler.onTracesUpdated(event);

            @SuppressWarnings("unchecked")
            var captor = (ArgumentCaptor<List<TraceToScoreLlmAsJudge>>) (ArgumentCaptor<?>) ArgumentCaptor
                    .forClass(List.class);
            verify(onlineScorePublisher).enqueueMessage(captor.capture(),
                    eq(AutomationRuleEvaluatorType.LLM_AS_JUDGE), isNull());
            assertThat(captor.getValue()).hasSize(1);
            assertThat(captor.getValue().get(0).trace().projectName()).isNull();
        }

        @Test
        void skipsProjectServiceLookupWhenAllTracesAlreadyHaveProjectName() {
            // The TracesCreated path already sets projectName upstream; verify we
            // don't pay an unnecessary MySQL round-trip in that case.
            var trace = createTrace(Source.SDK); // projectName populated by podam
            var evaluator = createLlmEvaluator(true, 1.0f, List.of());
            whenFindAllLlmEvaluators(evaluator);

            onlineScoringSampler.onTracesCreated(new TracesCreated(List.of(trace), workspaceId, userName));

            verifyNoInteractions(projectService);
        }
    }

    private Trace createTrace(Source source) {
        return podamFactory.manufacturePojo(Trace.class).toBuilder()
                .projectId(projectId)
                .endTime(Instant.now())
                .source(source)
                .build();
    }

    private AutomationRuleEvaluatorLlmAsJudge createLlmEvaluator(
            boolean enabled, float samplingRate, List<TraceFilter> filters) {
        return createLlmEvaluator(enabled, samplingRate, filters, EvalTriggerScope.BOTH);
    }

    private AutomationRuleEvaluatorLlmAsJudge createLlmEvaluator(
            boolean enabled, float samplingRate, List<TraceFilter> filters, EvalTriggerScope triggerScope) {
        return podamFactory.manufacturePojo(AutomationRuleEvaluatorLlmAsJudge.class).toBuilder()
                .projects(toProjects(Set.of(projectId)))
                .samplingRate(samplingRate)
                .enabled(enabled)
                .triggerScope(triggerScope)
                .filters(filters)
                .build();
    }

    private AutomationRuleEvaluatorUserDefinedMetricPython createPythonEvaluator(float samplingRate) {
        return createPythonEvaluator(samplingRate, EvalTriggerScope.BOTH);
    }

    private AutomationRuleEvaluatorUserDefinedMetricPython createPythonEvaluator(float samplingRate,
            EvalTriggerScope triggerScope) {
        return podamFactory.manufacturePojo(AutomationRuleEvaluatorUserDefinedMetricPython.class).toBuilder()
                .projects(toProjects(Set.of(projectId)))
                .samplingRate(samplingRate)
                .enabled(true)
                .triggerScope(triggerScope)
                .filters(List.of())
                .build();
    }

    private void whenFindAllLlmEvaluators(AutomationRuleEvaluatorLlmAsJudge... evaluators) {
        when(ruleEvaluatorService.<LlmAsJudgeCode, TraceFilter, AutomationRuleEvaluatorLlmAsJudge>findAll(
                projectId, workspaceId))
                .thenReturn(List.of(evaluators));
    }

    private void whenFindAllPythonEvaluators(AutomationRuleEvaluatorUserDefinedMetricPython... evaluators) {
        when(ruleEvaluatorService.<AutomationRuleEvaluatorUserDefinedMetricPython.UserDefinedMetricPythonCode, TraceFilter, AutomationRuleEvaluatorUserDefinedMetricPython>findAll(
                projectId, workspaceId))
                .thenReturn(List.of(evaluators));
    }

    private TraceToScoreLlmAsJudge toLlmMessage(AutomationRuleEvaluatorLlmAsJudge evaluator, Trace trace) {
        return TraceToScoreLlmAsJudge.builder()
                .trace(trace)
                .ruleId(evaluator.getId())
                .ruleName(evaluator.getName())
                .llmAsJudgeCode(evaluator.getCode())
                .ruleVersion(evaluator.getVersion())
                .workspaceId(workspaceId)
                .userName(userName)
                .scoreNameMapping(Map.of())
                .promptType(PromptType.MUSTACHE)
                .build();
    }

    private TraceToScoreUserDefinedMetricPython toPythonMessage(
            AutomationRuleEvaluatorUserDefinedMetricPython evaluator, Trace trace) {
        return TraceToScoreUserDefinedMetricPython.builder()
                .trace(trace)
                .ruleId(evaluator.getId())
                .ruleName(evaluator.getName())
                .code(evaluator.getCode())
                .workspaceId(workspaceId)
                .userName(userName)
                .ruleLastUpdatedBy(evaluator.getLastUpdatedBy())
                .build();
    }

    private ObjectNode metadataWithRuleIds(UUID... ruleIds) {
        var metadata = JsonUtils.createObjectNode();
        var array = metadata.putArray("selected_rule_ids");
        for (var id : ruleIds) {
            array.add(id.toString());
        }
        return metadata;
    }
}
