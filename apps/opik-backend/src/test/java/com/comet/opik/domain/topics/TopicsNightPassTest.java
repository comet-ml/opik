package com.comet.opik.domain.topics;

import com.comet.opik.TestConfigUtils;
import com.comet.opik.api.Project;
import com.comet.opik.api.error.ConflictException;
import com.comet.opik.domain.ProjectService;
import com.comet.opik.domain.WorkspaceNameService;
import com.comet.opik.infrastructure.TopicsConfig;
import com.comet.opik.infrastructure.TopicsStage;
import com.comet.opik.infrastructure.lock.LockService;
import io.dropwizard.jersey.errors.ErrorMessage;
import io.opentelemetry.sdk.testing.exporter.InMemoryMetricReader;
import org.apache.commons.lang3.RandomStringUtils;
import org.apache.commons.lang3.RandomUtils;
import org.jdbi.v3.core.Handle;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;
import ru.vyarus.guicey.jdbi3.tx.TransactionTemplate;
import ru.vyarus.guicey.jdbi3.tx.TxAction;
import ru.vyarus.guicey.jdbi3.tx.TxConfig;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static com.comet.opik.domain.topics.TopicsMetricsReader.sum;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The night pass's decisions and faults, with its stores mocked: which projects a plan decides, skips and queues, in
 * what order and up to how many slots, which workspaces it counts, the budget's end, the night by hand's refusals, and
 * a failed or slow count, read, write or night count. The mocked {@code findNightDue} returns what its query does: a
 * saved list, not looked at on the night, no run in flight. The night end to end, through the discovery job, is in
 * {@code TopicsDiscoveryJobTest.nightlyUpdate}.
 */
@DisplayName("topics night pass")
class TopicsNightPassTest {

    private static final Duration PLAN_BUDGET = Duration.ofMinutes(2);
    /** Read only: no test changes it, so one load serves every test. */
    private static final TopicsConfig CONFIG = TestConfigUtils.loadConfigTest().getTopics();

    /** A random day; the test config's schedule fires at 02:00 UTC. */
    private final LocalDate night = LocalDate.now(ZoneOffset.UTC).minusDays(RandomUtils.secure().randomInt(1, 3_650));
    private final Instant start = night.atStartOfDay(ZoneOffset.UTC).toInstant().plus(Duration.ofHours(2));
    private final Instant nightStart = night.atStartOfDay(ZoneOffset.UTC).toInstant();
    private final Instant inBudget = start.plusSeconds(RandomUtils.secure().randomInt(1, 3_600));
    private final String workspaceId = TopicsTestData.newId().toString();

    /** Each project's row; its window count in {@link #vectors}, or a failed count when absent. */
    private final Map<UUID, TopicProject> rows = new HashMap<>();
    private final Set<UUID> deleted = new HashSet<>();
    private final Map<UUID, Long> vectors = new HashMap<>();
    private final List<PlannedRun> queued = new ArrayList<>();
    private final List<String> counted = new ArrayList<>();
    private final Function<PlannedRun, Mono<UUID>> queue = planned -> {
        queued.add(planned);
        return Mono.just(TopicsTestData.newId());
    };

    private InMemoryMetricReader reader;
    private TopicProjectDAO projectDAO;
    private TopicWorkspaceService workspaceService;
    private ProjectService projectService;
    private TopicsDiscoveryCandidates candidates;
    private LockService lockService;
    private TopicsNightPass pass;

    @BeforeEach
    void setUp() {
        reader = InMemoryMetricReader.create();
        projectDAO = mock(TopicProjectDAO.class);
        var handle = mock(Handle.class);
        when(handle.attach(TopicProjectDAO.class)).thenReturn(projectDAO);
        var template = mock(TransactionTemplate.class);
        when(template.inTransaction(any(TxConfig.class), any()))
                .thenAnswer(invocation -> invocation.<TxAction<?>>getArgument(1).execute(handle));

        when(projectDAO.findNightDue(anyCollection(), eq(night), eq(start))).thenAnswer(invocation -> rows
                .values().stream()
                .filter(row -> invocation.<Collection<String>>getArgument(0).contains(row.workspaceId()))
                .filter(row -> row.listRunId() != null)
                .filter(row -> row.lastNight() == null || row.lastNight().isBefore(night))
                .filter(row -> row.runStatus() == null || !row.runStatus().inFlight())
                .map(row -> new TopicProjectDAO.NightDue(row, deleted.contains(row.projectId())))
                .toList());
        projectService = mock(ProjectService.class);
        candidates = mock(TopicsDiscoveryCandidates.class);
        workspaceService = mock(TopicWorkspaceService.class);
        enable(List.of(workspaceId));
        var workspaceNames = mock(WorkspaceNameService.class);
        when(workspaceNames.nameOrId(anyString())).thenAnswer(invocation -> invocation.getArgument(0));
        lockService = mock(LockService.class);
        pass = new TopicsNightPass(CONFIG, template, workspaceService, candidates,
                TopicsMetricsReader.metrics(reader), workspaceNames, projectService, lockService);
    }

    /** Opts {@code workspaces} in at stage nightly, each with its own workspace-scoped store reads. */
    private void enable(List<String> workspaces) {
        doAnswer(invocation -> workspaces).when(workspaceService).enabledWorkspaceIds(TopicsStage.NIGHTLY);
        workspaces.forEach(this::stubReads);
    }

    /**
     * The stores' reads of {@code workspace}, as their queries bind it: they answer only for that workspace and only
     * with its projects. A count leaves out a project with no count in {@link #vectors}, as its own failed count does.
     */
    private void stubReads(String workspace) {
        doAnswer(invocation -> invocation.<Collection<UUID>>getArgument(1).stream().filter(id -> inWorkspace(id,
                workspace)).map(rows::get).toList()).when(projectDAO).findProjects(eq(workspace), any());
        doAnswer(invocation -> invocation.<Set<UUID>>getArgument(1).stream()
                .filter(id -> inWorkspace(id, workspace) && !deleted.contains(id))
                .map(id -> Project.builder().id(id).name(RandomStringUtils.secure().nextAlphanumeric(10)).build())
                .toList()).when(projectService).findByIds(eq(workspace), any());
        doAnswer(invocation -> {
            counted.add(workspace);
            return Mono.just(invocation.<Collection<UUID>>getArgument(1).stream()
                    .filter(id -> inWorkspace(id, workspace) && vectors.containsKey(id))
                    .collect(Collectors.toMap(id -> id, vectors::get)));
        }).when(candidates).windowVectors(eq(workspace), anyCollection(), eq(night));
        doAnswer(invocation -> Mono.justOrEmpty(inWorkspace(invocation.getArgument(1), workspace)
                ? vectors.get(invocation.<UUID>getArgument(1))
                : null)).when(candidates).windowVectors(eq(workspace), any(UUID.class), eq(night));
    }

    private boolean inWorkspace(UUID projectId, String workspace) {
        return rows.containsKey(projectId) && workspace.equals(rows.get(projectId).workspaceId());
    }

    /** A project of the workspace with a list saved for the night before, and its window count. */
    private UUID listed(long count) {
        return listed(workspaceId, count, 1);
    }

    /** As {@link #listed(long)}, in {@code workspace}, its list saved {@code nightsAgo} nights before. */
    private UUID listed(String workspace, long count, int nightsAgo) {
        var projectId = TopicsTestData.newId();
        rows.put(projectId, row(workspace, projectId).windowUntil(nightStart.minus(Duration.ofDays(nightsAgo)))
                .build());
        vectors.put(projectId, count);
        return projectId;
    }

    /** A project of the workspace whose list already covers the night. */
    private UUID savedForTheNight() {
        var projectId = listed(big());
        rows.put(projectId, rows.get(projectId).toBuilder().windowUntil(nightStart).build());
        return projectId;
    }

    /** A project of the workspace paused by its failures: the last of them just before the night. */
    private UUID paused() {
        var projectId = listed(big());
        rows.put(projectId, rows.get(projectId).toBuilder().failedRuns(CONFIG.getNightly().getPauseFailures())
                .lastFailedAt(nightStart.minusSeconds(60)).runStatus(TopicProject.RunStatus.FAILED).build());
        return projectId;
    }

    private static TopicProject.TopicProjectBuilder row(String workspace, UUID projectId) {
        return TopicProject.builder().workspaceId(workspace).projectId(projectId)
                .listRunId(TopicsTestData.newId());
    }

    private long big() {
        return RandomUtils.secure().randomLong(CONFIG.getRun().getMinVectors(), 10L * CONFIG.getRun().getMinVectors());
    }

    private long small() {
        return RandomUtils.secure().randomLong(0, CONFIG.getRun().getMinVectors());
    }

    private int plan(Instant now, int free) {
        return pass.plan(now, PlanDeadline.after(PLAN_BUDGET), free, queue).block();
    }

    private PlannedRun update(UUID projectId) {
        return PlannedRun.builder().workspaceId(rows.get(projectId).workspaceId()).projectId(projectId)
                .mode(TopicProject.RunMode.UPDATE).night(night).windowTraces(vectors.get(projectId)).build();
    }

    /** The workspace's decisions, by {@code decision} or {@code decision:reason}. */
    private Map<String, Double> decisions(String workspace) {
        return TopicsMetricsReader.points(reader, "topics.nightly.decisions").stream()
                .filter(point -> workspace.equals(point.get("workspace_id")) && point.value() > 0)
                .collect(Collectors.toMap(point -> point.get("reason") == null
                        ? point.get("decision")
                        : "%s:%s".formatted(point.get("decision"), point.get("reason")),
                        TopicsMetricsReader.Point::value,
                        Double::sum));
    }

    @Test
    @DisplayName("within the budget each project is decided once: a deleted project, a list that covers the night and "
            + "a project paused by its failures are skipped, a small window too, and the rest is queued with its "
            + "count; each decision is written to the project and counted by reason")
    void plan() {
        var gone = listed(big());
        deleted.add(gone);
        var saved = savedForTheNight();
        var paused = paused();
        var small = listed(small());
        var built = listed(big());

        assertThat(plan(inBudget, 10)).isEqualTo(1);

        assertThat(queued).containsExactly(update(built));
        assertThat(decisions(workspaceId)).isEqualTo(Map.of("skip:deleted", 1.0, "skip:already_saved", 1.0,
                "skip:paused", 1.0, "skip:small", 1.0, "update", 1.0));
        for (var projectId : List.of(gone, saved, paused, small, built)) {
            verify(projectDAO).markLooked(workspaceId, Set.of(projectId), night);
        }
    }

    @Test
    @DisplayName("with no free slot the skips that need no count are still written and nothing is counted or queued; "
            + "with one slot the stalest window is queued and the other not decided")
    void planWhenSlotsAreFewQueuesUpToThem() {
        var gone = listed(big());
        deleted.add(gone);
        var older = listed(workspaceId, big(), 3);
        var newer = listed(big());

        assertThat(plan(inBudget, 0)).isZero();

        assertThat(queued).isEmpty();
        assertThat(counted).isEmpty();
        assertThat(decisions(workspaceId)).isEqualTo(Map.of("skip:deleted", 1.0));

        assertThat(plan(inBudget, 1)).isEqualTo(1);

        assertThat(queued).containsExactly(update(older));
        verify(projectDAO, never()).markLooked(workspaceId, Set.of(newer), night);
    }

    @Test
    @DisplayName("the night queues one workspace at a time in turn, stalest first within each: a workspace with three "
            + "stale projects does not take both free slots from one with a fresher project")
    void planWhenWorkspacesShareTheSlotsTakesThemInTurn() {
        var other = TopicsTestData.newId().toString();
        enable(List.of(workspaceId, other));
        var stalest = listed(workspaceId, big(), 5);
        listed(workspaceId, big(), 4);
        listed(workspaceId, big(), 3);
        var fresher = listed(other, big(), 1);

        assertThat(plan(inBudget, 2)).isEqualTo(2);

        assertThat(queued).containsExactly(update(stalest), update(fresher));
        assertThat(decisions(workspaceId)).isEqualTo(Map.of("update", 1.0));
        assertThat(decisions(other)).isEqualTo(Map.of("update", 1.0));
    }

    @Test
    @DisplayName("the night counts a workspace only when its turn comes: with five workspaces of two projects and two "
            + "free slots it counts two workspaces, queues one project in each, and decides nothing else")
    void planWhenSlotsFillCountsNoOtherWorkspace() {
        var workspaces = IntStream.range(0, 5).mapToObj(i -> TopicsTestData.newId().toString()).toList();
        enable(workspaces);
        workspaces.forEach(workspace -> {
            listed(workspace, big(), 1);
            listed(workspace, big(), 1);
        });

        assertThat(plan(inBudget, 2)).isEqualTo(2);

        var queuedWorkspaces = queued.stream().map(PlannedRun::workspaceId).toList();
        assertThat(counted).containsExactlyElementsOf(queuedWorkspaces).doesNotHaveDuplicates();
        workspaces.forEach(workspace -> assertThat(decisions(workspace)).as(workspace)
                .isEqualTo(queuedWorkspaces.contains(workspace) ? Map.of("update", 1.0) : Map.of()));
    }

    @Test
    @DisplayName("the night records a workspace's small projects skipped as small and its projects whose count fails "
            + "as count_failed, and queues none of them")
    void planWhenCountsFailRecordsThemCountFailed() {
        var small = Set.of(listed(small()), listed(small()), listed(small()));
        var failed = Set.of(listed(big()), listed(big()));
        failed.forEach(vectors::remove);

        assertThat(plan(inBudget, 10)).isZero();

        assertThat(queued).isEmpty();
        assertThat(decisions(workspaceId)).isEqualTo(Map.of("skip:small", 3.0, "count_failed", 2.0));
        verify(projectDAO).markLooked(workspaceId, small, night);
        verify(projectDAO).markLooked(workspaceId, failed, night);
    }

    @Test
    @DisplayName("a count slower than the plan's deadline is cut: the plan ends at its deadline and queues and decides "
            + "nothing")
    void planWhenTheCountIsSlowEndsAtThePlanDeadline() {
        listed(big());
        doAnswer(invocation -> Mono.delay(Duration.ofSeconds(30)).thenReturn(Map.<UUID, Long>of()))
                .when(candidates).windowVectors(eq(workspaceId), anyCollection(), eq(night));
        long started = System.nanoTime();

        assertThat(pass.plan(inBudget, PlanDeadline.after(Duration.ofMillis(200)), 10, queue).block()).isZero();

        assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(2));
        assertThat(queued).isEmpty();
        assertThat(decisions(workspaceId)).isEmpty();
    }

    @Test
    @DisplayName("a project that got a run between the night's read and its queue is not decided: a later plan "
            + "decides it")
    void planWhenTheProjectGotARunDecidesNothing() {
        var projectId = listed(big());

        assertThat(pass.plan(inBudget, PlanDeadline.after(PLAN_BUDGET), 2, planned -> Mono.empty()).block())
                .isZero();

        verify(projectDAO, never()).markLooked(workspaceId, Set.of(projectId), night);
        assertThat(decisions(workspaceId)).isEmpty();
    }

    @Test
    @DisplayName("a pass whose read fails is counted as a failed night and queues nothing; with no workspace at stage "
            + "nightly nothing is read")
    void planWhenTheReadFailsCountsAFailedNight() {
        listed(big());
        doThrow(new IllegalStateException(RandomStringUtils.secure().nextAlphanumeric(20))).when(projectDAO)
                .findNightDue(List.of(workspaceId), night, start);

        assertThat(plan(inBudget, 2)).isZero();
        assertThat(sum(reader, "topics.nightly.nights", "outcome", "failed")).isEqualTo(1);

        enable(List.of());
        assertThat(plan(inBudget, 2)).isZero();
        verify(projectDAO, times(1)).findNightDue(List.of(workspaceId), night, start);
        assertThat(queued).isEmpty();
    }

    @Test
    @DisplayName("a window count that ends after the budget queues nothing and decides nothing: the night's end "
            + "records the project not reached")
    void planWhenTheCountEndsAfterTheBudgetDecidesNothing() {
        listed(big());
        doAnswer(invocation -> Mono.delay(Duration.ofMillis(300)).map(__ -> invocation
                .<Collection<UUID>>getArgument(1).stream().collect(Collectors.toMap(id -> id, vectors::get))))
                .when(candidates).windowVectors(eq(workspaceId), anyCollection(), eq(night));
        var budgetEnd = start.plus(CONFIG.getNightly().getBudget().toJavaDuration());

        assertThat(plan(budgetEnd.minusMillis(100), 2)).isZero();

        assertThat(queued).isEmpty();
        verify(projectDAO, never()).markLooked(anyString(), any(), any());
        assertThat(decisions(workspaceId)).isEmpty();
    }

    @Test
    @DisplayName("a decision whose write fails is not counted; the next plan decides the project again and counts it "
            + "once written")
    void planWhenTheWriteFailsCountsNothing() {
        var small = listed(small());
        when(projectDAO.markLooked(workspaceId, Set.of(small), night))
                .thenThrow(new IllegalStateException(RandomStringUtils.secure().nextAlphanumeric(20)))
                .thenReturn(1);

        plan(inBudget, 2);
        assertThat(decisions(workspaceId)).isEmpty();

        plan(inBudget, 2);
        assertThat(decisions(workspaceId)).isEqualTo(Map.of("skip:small", 1.0));
    }

    @Test
    @DisplayName("after the budget no project is queued: the ones the night did not look at are recorded not reached, "
            + "and the plan that takes the night's end key counts the night finished, once")
    void planAfterTheBudgetEndsTheNightOnce() {
        var notReached = listed(big());
        var afterBudget = start.plus(CONFIG.getNightly().getBudget().toJavaDuration()).plusSeconds(60);
        var key = new TopicProjectKey(workspaceId, notReached);
        when(projectDAO.findNotReached(List.of(workspaceId), night, start)).thenReturn(List.of(key))
                .thenReturn(List.of());
        when(projectDAO.countNight(List.of(workspaceId), night, start))
                .thenReturn(new TopicProjectDAO.NightCounts(0, 1));
        when(lockService.lockUsingToken(eq(new LockService.Lock("topics:nightly:end:%s".formatted(night))), any()))
                .thenReturn(Mono.just(true)).thenReturn(Mono.just(false));

        assertThat(plan(afterBudget, 2)).isZero();
        assertThat(plan(afterBudget, 2)).isZero();

        assertThat(queued).isEmpty();
        verify(projectDAO, times(1)).markNotReached(workspaceId, Set.of(notReached), night);
        assertThat(decisions(workspaceId)).isEqualTo(Map.of("not_reached", 1.0));
        assertThat(sum(reader, "topics.nightly.nights", "outcome", "finished")).isEqualTo(1);
    }

    @Test
    @DisplayName("after the budget, a failed count of the night leaves its end key for the next plan, which ends the "
            + "night once")
    void planWhenTheNightCountFailsKeepsTheEndKey() {
        var afterBudget = start.plus(CONFIG.getNightly().getBudget().toJavaDuration()).plusSeconds(60);
        when(projectDAO.findNotReached(List.of(workspaceId), night, start)).thenReturn(List.of());
        when(projectDAO.countNight(List.of(workspaceId), night, start))
                .thenThrow(new IllegalStateException(RandomStringUtils.secure().nextAlphanumeric(20)))
                .thenReturn(new TopicProjectDAO.NightCounts(1, 0));
        when(lockService.lockUsingToken(any(), any())).thenReturn(Mono.just(true));

        plan(afterBudget, 2);
        verify(lockService, never()).lockUsingToken(any(), any());

        plan(afterBudget, 2);
        assertThat(sum(reader, "topics.nightly.nights", "outcome", "finished")).isEqualTo(1);
    }

    @Test
    @DisplayName("a night by hand queues the project's nightly update with its count, a paused project included, and "
            + "writes no night field; it is refused with the night's skip reason for no list, a deleted project, a "
            + "list that covers the night and a small window, and while a run is in flight")
    void byHand() {
        var paused = paused();
        var listless = TopicsTestData.newId();
        rows.put(listless, row(workspaceId, listless).listRunId(null).build());
        var gone = listed(big());
        deleted.add(gone);
        var saved = savedForTheNight();
        var small = listed(small());

        pass.byHand(workspaceId, paused, night, queue).block();

        assertThat(queued).containsExactly(update(paused));
        verify(projectDAO, never()).markLooked(anyString(), any(), any());
        assertRefused(listless, skipped(listless, "no_list"));
        assertRefused(gone, skipped(gone, "deleted"));
        assertRefused(saved, skipped(saved, "already_saved"));
        assertRefused(small,
                "Project is skipped for the night, project '%s', night '%s', reason 'small', vectors '%d', minimum '%d'"
                        .formatted(small, night, vectors.get(small), CONFIG.getRun().getMinVectors()));
        assertThatThrownBy(() -> pass.byHand(workspaceId, paused, night, planned -> Mono.empty()).block())
                .isInstanceOfSatisfying(ConflictException.class, error -> assertThat(message(error))
                        .isEqualTo("Project has a topics run in flight, project '%s'".formatted(paused)));
    }

    private void assertRefused(UUID projectId, String expected) {
        assertThatThrownBy(() -> pass.byHand(workspaceId, projectId, night, queue).block())
                .isInstanceOfSatisfying(ConflictException.class, error -> assertThat(message(error))
                        .isEqualTo(expected));
    }

    private static String message(ConflictException error) {
        return ((ErrorMessage) error.getResponse().getEntity()).getMessage();
    }

    private String skipped(UUID projectId, String reason) {
        return "Project is skipped for the night, project '%s', night '%s', reason '%s'".formatted(projectId, night,
                reason);
    }
}
