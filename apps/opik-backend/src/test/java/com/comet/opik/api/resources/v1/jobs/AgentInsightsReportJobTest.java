package com.comet.opik.api.resources.v1.jobs;

import com.comet.opik.api.AgentInsightsJob.EnabledJob;
import com.comet.opik.domain.AgentInsightsJobService;
import com.comet.opik.domain.AgentInsightsReportPublisher;
import com.comet.opik.domain.CipxSkillFlagsDAO;
import com.comet.opik.domain.FlaggedWorkspaceProject;
import com.comet.opik.domain.TraceService;
import com.comet.opik.infrastructure.AgentInsightsReportConfig;
import com.comet.opik.infrastructure.OpikConfiguration;
import com.comet.opik.infrastructure.ServiceTogglesConfig;
import com.comet.opik.infrastructure.lock.LockService;
import org.apache.commons.lang3.RandomStringUtils;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;

import static org.junit.jupiter.params.provider.Arguments.arguments;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Unit test of the daily sweep with mocked collaborators. Calls {@code runSweep} directly (bypassing the
 * distributed lock) to assert: jobs are grouped by workspace with a single trace query per workspace, only
 * jobs whose project had traces are enqueued, and one failing workspace doesn't abort the rest.
 */
@ExtendWith(MockitoExtension.class)
class AgentInsightsReportJobTest {

    private static final Instant PERIOD_START = Instant.parse("2026-06-13T00:00:00Z");
    private static final Instant PERIOD_END = Instant.parse("2026-06-14T00:00:00Z");

    @Mock
    private AgentInsightsJobService agentInsightsJobService;
    @Mock
    private TraceService traceService;
    @Mock
    private AgentInsightsReportPublisher reportPublisher;
    @Mock
    private CipxSkillFlagsDAO skillFlagsDAO;
    @Mock
    private LockService lockService;
    @Mock
    private OpikConfiguration config;

    /** The most projects per workspace, set apart from the shipped default. */
    private static final int MAX_PROJECTS = 7;

    private AgentInsightsReportJob job() {
        var reportConfig = new AgentInsightsReportConfig();
        reportConfig.setSkillReviewsMaxProjectsPerWorkspace(MAX_PROJECTS);
        lenient().when(config.getAgentInsightsReport()).thenReturn(reportConfig);
        return new AgentInsightsReportJob(agentInsightsJobService, traceService, reportPublisher, skillFlagsDAO,
                lockService,
                config);
    }

    private static EnabledJob enabledJob(String workspaceId) {
        return EnabledJob.builder()
                .id(UUID.randomUUID())
                .workspaceId(workspaceId)
                .projectId(UUID.randomUUID())
                .build();
    }

    @Test
    @DisplayName("Enqueues only enabled jobs whose project had traces in the period")
    void runSweep__enqueuesOnlyJobsWithTraces() {
        String workspaceId = UUID.randomUUID().toString();
        var withTraces = enabledJob(workspaceId);
        var withoutTraces = enabledJob(workspaceId);
        when(agentInsightsJobService.findAllEnabled()).thenReturn(List.of(withTraces, withoutTraces));
        when(traceService.getProjectsWithTracesInRange(any(), any(), any()))
                .thenReturn(Mono.just(Set.of(withTraces.projectId())));
        when(reportPublisher.enqueue(any(), any(), any(), any(), any())).thenReturn(Mono.just("report-id"));

        job().runSweep(PERIOD_START, PERIOD_END).block();

        verify(reportPublisher).enqueue(withTraces.projectId(), workspaceId, PERIOD_START, PERIOD_END, "scheduled");
        verify(reportPublisher, never()).enqueue(eq(withoutTraces.projectId()), any(), any(), any(), any());
    }

    @Test
    @DisplayName("Runs a single trace query for all enabled jobs across workspaces (no per-workspace loop)")
    void runSweep__singleTraceQueryForAllJobs() {
        String workspaceA = UUID.randomUUID().toString();
        String workspaceB = UUID.randomUUID().toString();
        var jobA = enabledJob(workspaceA);
        var jobB = enabledJob(workspaceB);
        when(agentInsightsJobService.findAllEnabled()).thenReturn(List.of(jobA, jobB));
        when(traceService.getProjectsWithTracesInRange(any(), any(), any()))
                .thenReturn(Mono.just(Set.of(jobA.projectId(), jobB.projectId())));
        when(reportPublisher.enqueue(any(), any(), any(), any(), any())).thenReturn(Mono.just("report-id"));

        job().runSweep(PERIOD_START, PERIOD_END).block();

        // Exactly one trace query for the whole enabled set (no per-workspace loop).
        verify(traceService).getProjectsWithTracesInRange(any(), eq(PERIOD_START), eq(PERIOD_END));
        verify(reportPublisher).enqueue(jobA.projectId(), workspaceA, PERIOD_START, PERIOD_END, "scheduled");
        verify(reportPublisher).enqueue(jobB.projectId(), workspaceB, PERIOD_START, PERIOD_END, "scheduled");
    }

    @Test
    @DisplayName("A failed enqueue does not skip the remaining jobs")
    void runSweep__perJobEnqueueFailureIsolated() {
        String workspaceId = UUID.randomUUID().toString();
        var jobA = enabledJob(workspaceId);
        var jobB = enabledJob(workspaceId);
        when(agentInsightsJobService.findAllEnabled()).thenReturn(List.of(jobA, jobB));
        when(traceService.getProjectsWithTracesInRange(any(), any(), any()))
                .thenReturn(Mono.just(Set.of(jobA.projectId(), jobB.projectId())));
        when(reportPublisher.enqueue(eq(jobA.projectId()), any(), any(), any(), any()))
                .thenReturn(Mono.error(new RuntimeException("redis down")));
        when(reportPublisher.enqueue(eq(jobB.projectId()), any(), any(), any(), any()))
                .thenReturn(Mono.just("report-id"));

        job().runSweep(PERIOD_START, PERIOD_END).block();

        verify(reportPublisher).enqueue(jobB.projectId(), workspaceId, PERIOD_START, PERIOD_END, "scheduled");
    }

    @Test
    @DisplayName("Skill sweep enqueues one skill reviews run per flagged (workspace, project), scheduled")
    void runSkillReviewsSweep__enqueuesEachFlaggedProject() {
        var a = FlaggedWorkspaceProject.builder().workspaceId("ws-a").projectId(UUID.randomUUID()).build();
        var b = FlaggedWorkspaceProject.builder().workspaceId("ws-b").projectId(UUID.randomUUID()).build();
        when(skillFlagsDAO.findFlaggedWorkspaceProjects(PERIOD_START, PERIOD_END, MAX_PROJECTS))
                .thenReturn(Flux.just(a, b));
        when(reportPublisher.enqueueSkillReviews(any(), any(), any(), any())).thenReturn(Mono.just("id"));

        job().runSkillReviewsSweep(PERIOD_START, PERIOD_END).block();

        verify(skillFlagsDAO).findFlaggedWorkspaceProjects(PERIOD_START, PERIOD_END, MAX_PROJECTS);
        verify(reportPublisher).enqueueSkillReviews(a.projectId(), "ws-a", PERIOD_START, PERIOD_END);
        verify(reportPublisher).enqueueSkillReviews(b.projectId(), "ws-b", PERIOD_START, PERIOD_END);
        verifyNoInteractions(agentInsightsJobService);
    }

    @Test
    @DisplayName("A failed skill enqueue does not skip the remaining projects")
    void runSkillReviewsSweep__perItemFailureIsolated() {
        var a = FlaggedWorkspaceProject.builder().workspaceId("ws-a").projectId(UUID.randomUUID()).build();
        var b = FlaggedWorkspaceProject.builder().workspaceId("ws-b").projectId(UUID.randomUUID()).build();
        when(skillFlagsDAO.findFlaggedWorkspaceProjects(PERIOD_START, PERIOD_END, MAX_PROJECTS))
                .thenReturn(Flux.just(a, b));
        when(reportPublisher.enqueueSkillReviews(eq(a.projectId()), any(), any(), any()))
                .thenReturn(Mono.error(new RuntimeException("redis down")));
        when(reportPublisher.enqueueSkillReviews(eq(b.projectId()), any(), any(), any()))
                .thenReturn(Mono.just("id"));

        job().runSkillReviewsSweep(PERIOD_START, PERIOD_END).block();

        verify(reportPublisher).enqueueSkillReviews(b.projectId(), "ws-b", PERIOD_START, PERIOD_END);
    }

    @Test
    @DisplayName("A failed flags read fails the sweep, so it is not mistaken for a day without flags")
    void runSkillReviewsSweep__flagsReadFails__fails() {
        var failure = new IllegalStateException(RandomStringUtils.secure().nextAlphanumeric(32));
        when(skillFlagsDAO.findFlaggedWorkspaceProjects(PERIOD_START, PERIOD_END, MAX_PROJECTS))
                .thenReturn(Flux.error(failure));

        StepVerifier.create(job().runSkillReviewsSweep(PERIOD_START, PERIOD_END))
                .verifyErrorMatches(error -> error == failure);

        verifyNoInteractions(reportPublisher);
    }

    static Stream<Arguments> doJob__runsOnlyTheEnabledSweeps() {
        return Stream.of(
                arguments(true, false),
                arguments(false, true),
                arguments(true, true));
    }

    @ParameterizedTest(name = "agentInsights={0}, skillReviews={1}")
    @MethodSource
    @DisplayName("The job runs only the sweeps whose feature is on")
    void doJob__runsOnlyTheEnabledSweeps(boolean agentInsights, boolean skillReviews) {
        givenJobRuns(agentInsights, skillReviews);
        lenient().when(agentInsightsJobService.findAllEnabled()).thenReturn(List.of());
        lenient().when(skillFlagsDAO.findFlaggedWorkspaceProjects(any(), any(), anyInt()))
                .thenReturn(Flux.empty());

        job().doJob(null);

        verify(agentInsightsJobService, times(agentInsights ? 1 : 0)).findAllEnabled();
        verify(skillFlagsDAO, times(skillReviews ? 1 : 0))
                .findFlaggedWorkspaceProjects(any(), any(), eq(MAX_PROJECTS));
    }

    @Test
    @DisplayName("A failed Diagnostics sweep does not skip the skill reviews one")
    void doJob__diagnosticsFails__skillReviewsStillRun() {
        givenJobRuns(true, true);
        when(agentInsightsJobService.findAllEnabled())
                .thenThrow(new IllegalStateException(RandomStringUtils.secure().nextAlphanumeric(32)));
        var flagged = FlaggedWorkspaceProject.builder().workspaceId("ws-a").projectId(UUID.randomUUID()).build();
        when(skillFlagsDAO.findFlaggedWorkspaceProjects(any(), any(), eq(MAX_PROJECTS)))
                .thenReturn(Flux.just(flagged));
        when(reportPublisher.enqueueSkillReviews(eq(flagged.projectId()), eq("ws-a"), any(), any()))
                .thenReturn(Mono.just("id"));

        job().doJob(null);

        verify(reportPublisher).enqueueSkillReviews(eq(flagged.projectId()), eq("ws-a"), any(), any());
    }

    private void givenJobRuns(boolean agentInsights, boolean skillReviews) {
        var toggles = new ServiceTogglesConfig();
        toggles.setOllieEnabled(true);
        toggles.setAgentInsightsEnabled(agentInsights);
        toggles.setSkillReviewsEnabled(skillReviews);
        when(config.getServiceToggles()).thenReturn(toggles);
        when(lockService.bestEffortLock(any(), any(), any(), any(), any(), eq(true)))
                .thenAnswer(invocation -> {
                    // Runs the action to its end here, so what it did not call is known when doJob returns.
                    invocation.<Mono<?>>getArgument(1).onErrorComplete().block();
                    return Mono.empty();
                });
    }
}
