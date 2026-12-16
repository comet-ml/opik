package com.comet.opik.domain.topics;

import com.clickhouse.client.ClickHouseException;
import com.comet.opik.domain.IdGenerator;
import com.comet.opik.domain.TestIdGeneratorFactory;
import com.comet.opik.domain.ailabels.AiLabelTask;
import com.comet.opik.domain.ailabels.AiLabelTaskRegistry;
import com.comet.opik.domain.topics.TopicVectorWriter.ChunkWrite;
import com.comet.opik.domain.topics.TopicVectorsDAO.BackfillProject;
import com.comet.opik.domain.topics.TopicVectorsDAO.Candidate;
import com.comet.opik.domain.topics.TopicVectorsDAO.Slice;
import com.comet.opik.domain.topics.TopicVectorsMetrics.DiscoveryOutcome;
import com.comet.opik.infrastructure.AiLabelsConfig;
import com.comet.opik.infrastructure.TopicsConfig;
import com.comet.opik.infrastructure.lock.LockService;
import io.dropwizard.util.Duration;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.redisson.api.RBucketsReactive;
import org.redisson.api.RedissonReactiveClient;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@DisplayName("topic vectors backfiller")
class TopicVectorBackfillerTest {

    private static final IdGenerator ID_GENERATOR = TestIdGeneratorFactory.create();
    private static final int MAX_EXCLUDED_PROJECTS = 20;
    private static final int MAX_DISCOVERIES_PER_TICK = 3;

    private final Instant now = TopicsTestClock.randomInstant();

    @Test
    @DisplayName("projects that drain in one read go first, smallest first, then the large ones, the most recently "
            + "active first among equals")
    void order() {
        int cap = 100;
        var small = backfill(10, now);
        var smallerOlder = backfill(5, now.minusSeconds(60));
        var largeRecent = backfill(500, now);
        var largeOlder = backfill(10_000, now.minusSeconds(60));
        var sameAsSmallOlder = backfill(10, now.minusSeconds(60));

        var ordered = List.of(largeOlder, small, sameAsSmallOlder, largeRecent, smallerOlder).stream()
                .sorted(TopicVectorBackfiller.order(cap)).toList();

        assertThat(ordered).containsExactly(smallerOlder, small, sameAsSmallOlder, largeRecent, largeOlder);
    }

    @Test
    @DisplayName("a discovery the budget cuts short between slices writes nothing and counts as cut; the next tick "
            + "starts it again from the first slice, gives each read the seconds left, and writes it as its own")
    void discoveryCutStartsAgain() {
        var setup = new Setup();
        var slices = setup.slices(2);
        // Every read takes 6s of the tick.
        setup.readsTake(java.time.Duration.ofSeconds(6));
        var lowerBound = now.minus(7, ChronoUnit.DAYS);

        // A read starts with half the budget (11s) plus 1s left and ends by the half: 22s fit two reads, of 11s and 5s.
        discover(setup.discovery, List.of(setup.workspaceId), lowerBound, now, setup.budget(22));

        verify(setup.dao).findBackfillProjects(setup.workspaceId, TopicEmbedding.SUMMARY_TASK, lowerBound,
                slices.getFirst(), 11);
        verify(setup.dao).findBackfillProjects(setup.workspaceId, TopicEmbedding.SUMMARY_TASK, lowerBound,
                slices.getLast(), 5);
        verify(setup.dao, never()).countTracesWithVectorsByProject(any(), any(), any(), any(), anyLong());
        verify(setup.backfills, never()).discovered(any(), any(), any(), any());
        verify(setup.metrics).discovery(TopicVectorsMetrics.Workspace.unnamed(setup.workspaceId),
                DiscoveryOutcome.CUT);

        // 50s: half is 25s, so all four reads fit, from 25s down to 7s.
        var second = setup.budget(50);
        discover(setup.discovery, List.of(setup.workspaceId), lowerBound, now, second);

        verify(setup.dao).findBackfillProjects(setup.workspaceId, TopicEmbedding.SUMMARY_TASK, lowerBound,
                slices.getFirst(), 25);
        verify(setup.dao, times(2)).countTracesWithVectorsByProject(any(), any(), any(), any(), anyLong());
        verify(setup.backfills).discovered(eq(setup.workspaceId), any(), eq(second.start()),
                eq(second.start().minus(2, ChronoUnit.DAYS)));
        verify(setup.metrics).discovery(TopicVectorsMetrics.Workspace.unnamed(setup.workspaceId),
                DiscoveryOutcome.COMPLETE);
    }

    @Test
    @DisplayName("a discovery whose read fails writes nothing and counts as failed; the workspace is due next tick, "
            + "from the first slice")
    void discoveryFails() {
        var setup = new Setup();
        var slices = setup.slices(1);
        when(setup.dao.findBackfillProjects(any(), any(), any(), any(), anyLong()))
                .thenReturn(Flux.error(new IllegalStateException("clickhouse")))
                .thenReturn(Flux.just(new BackfillProject(ID_GENERATOR.generateId(), 1, now)));

        discover(setup.discovery, List.of(setup.workspaceId), now, now, setup.budget(50));

        verify(setup.backfills, never()).discovered(any(), any(), any(), any());
        var workspace = TopicVectorsMetrics.Workspace.unnamed(setup.workspaceId);
        verify(setup.metrics).discovery(workspace, DiscoveryOutcome.FAILED);

        discover(setup.discovery, List.of(setup.workspaceId), now, now, setup.budget(50));

        verify(setup.dao, times(2)).findBackfillProjects(eq(setup.workspaceId), any(), any(), eq(slices.getFirst()),
                anyLong());
        verify(setup.backfills).discovered(eq(setup.workspaceId), any(), any(), any());
        verify(setup.metrics).discovery(workspace, DiscoveryOutcome.COMPLETE);
    }

    @Test
    @DisplayName("discovery starts a slice only while half of the tick budget is left, so the fresh and backfill "
            + "phases keep the other half")
    void discoveryLeavesHalfTheBudget() {
        var setup = new Setup();
        setup.slices(4);
        setup.readsTake(java.time.Duration.ofSeconds(5));

        // 20s: a read starts with half (10s) plus 1s left, and is cut to end at the half: reads start at 20s and 15s
        // left, given 10s and 5s; at 10s left none starts.
        discover(setup.discovery, List.of(setup.workspaceId), now, now, setup.budget(20));

        verify(setup.dao).findBackfillProjects(any(), any(), any(), any(), eq(10L));
        verify(setup.dao).findBackfillProjects(any(), any(), any(), any(), eq(5L));
        verify(setup.dao, times(2)).findBackfillProjects(any(), any(), any(), any(), anyLong());
        verify(setup.backfills, never()).discovered(any(), any(), any(), any());
    }

    @Test
    @DisplayName("after a fresh phase that used all it could, discovery still gets discoveryMinShare of the budget")
    void discoveryGetsItsShareAfterABusyFreshPhase() {
        var setup = new Setup();
        setup.config.getVectors().setDiscoveryMinShare(0.5);
        setup.slices(2);
        setup.readsTake(java.time.Duration.ofSeconds(5));
        var budget = setup.budget(50);
        // The fresh phase used its 25s.
        setup.clock.advance(java.time.Duration.ofSeconds(25));

        // 25s left, all of it the discovery's but one read's reserve (2s): its four reads of 5s fit.
        discover(setup.discovery, List.of(setup.workspaceId), now, now, budget);

        verify(setup.backfills).discovered(eq(setup.workspaceId), any(), eq(budget.start()), any());
    }

    @Test
    @DisplayName("the vector count reads maxExcludedProjects project ids at a time and adds up the chunks")
    void vectorCountInChunks() {
        var setup = new Setup();
        setup.slices(1);
        var projects = IntStream.range(0, 2 * MAX_EXCLUDED_PROJECTS + 5)
                .mapToObj(i -> new BackfillProject(ID_GENERATOR.generateId(), 3, now)).toList();
        when(setup.dao.findBackfillProjects(any(), any(), any(), any(), anyLong()))
                .thenReturn(Flux.fromIterable(projects));
        var chunks = new ArrayList<List<UUID>>();
        when(setup.dao.countTracesWithVectorsByProject(any(), any(), any(), any(), anyLong()))
                .thenAnswer(invocation -> {
                    List<UUID> ids = List.copyOf(invocation.getArgument(3));
                    chunks.add(ids);
                    return Mono.just(ids.stream().collect(Collectors.toMap(id -> id, id -> 2L)));
                });
        var budget = setup.budget(50);

        discover(setup.discovery, List.of(setup.workspaceId), now, now, budget);

        assertThat(chunks).hasSize(3).allSatisfy(chunk -> assertThat(chunk).hasSizeLessThanOrEqualTo(
                MAX_EXCLUDED_PROJECTS));
        assertThat(chunks.stream().flatMap(List::stream).toList())
                .containsExactlyInAnyOrderElementsOf(projects.stream().map(BackfillProject::projectId).toList());
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<TopicBackfill>> rows = ArgumentCaptor.forClass(List.class);
        verify(setup.backfills).discovered(eq(setup.workspaceId), rows.capture(), any(), any());
        assertThat(rows.getValue()).containsExactlyInAnyOrderElementsOf(projects.stream()
                .map(project -> TopicBackfill.builder().workspaceId(setup.workspaceId).projectId(project.projectId())
                        .backfillStartedAt(budget.start()).backfillLastDoneAt(now).backfillTracesTotal(3)
                        .backfillTracesDone(2).build())
                .toList());
    }

    @Test
    @DisplayName("each vector count read starts only with time left for it: with three chunks and time for one, the "
            + "discovery reads one, writes nothing and counts as cut")
    void vectorCountChunksStopAtTheBudget() {
        var setup = new Setup();
        setup.slices(1);
        var projects = IntStream.range(0, 2 * MAX_EXCLUDED_PROJECTS + 5)
                .mapToObj(i -> new BackfillProject(ID_GENERATOR.generateId(), 3, now)).toList();
        // 20s: a read starts with half the budget (10s) plus 1s left. The projects' read takes 4s (16s left) and the
        // first count 6s (10s left), so the second count does not start.
        when(setup.dao.findBackfillProjects(any(), any(), any(), any(), anyLong())).thenAnswer(invocation -> {
            setup.clock.advance(java.time.Duration.ofSeconds(4));
            return Flux.fromIterable(projects);
        });
        when(setup.dao.countTracesWithVectorsByProject(any(), any(), any(), any(), anyLong()))
                .thenAnswer(invocation -> {
                    setup.clock.advance(java.time.Duration.ofSeconds(6));
                    return Mono.just(Map.<UUID, Long>of());
                });

        discover(setup.discovery, List.of(setup.workspaceId), now, now, setup.budget(20));

        verify(setup.dao, times(1)).countTracesWithVectorsByProject(any(), any(), any(), any(), anyLong());
        verify(setup.backfills, never()).discovered(any(), any(), any(), any());
        verify(setup.metrics).discovery(TopicVectorsMetrics.Workspace.unnamed(setup.workspaceId),
                DiscoveryOutcome.CUT);
    }

    @Test
    @DisplayName("a tick reads new traces before any discovery read; with a workspace due for discovery its fresh "
            + "read leaves discoveryMinShare of the budget, without one it may use the whole budget")
    void freshPhaseBeforeDiscovery() {
        var setup = new Setup();
        setup.slices(1);
        var tick = tickOnMocks(setup);
        var start = Instant.now();

        tick.tick(start).block();

        var order = inOrder(setup.dao);
        order.verify(setup.dao).findUnvectored(argThat(find -> find.projectId() == null
                && find.maxExecutionSeconds() <= 24));
        order.verify(setup.dao).findBackfillProjects(eq(setup.workspaceId), any(), any(), any(), anyLong());

        // Discovered: not due on the next tick, whose fresh read may use the whole budget (the 30s read cap).
        tick.tick(Instant.now()).block();

        verify(setup.dao).findUnvectored(argThat(find -> find.projectId() == null
                && find.maxExecutionSeconds() == 30));
        verify(setup.dao).findBackfillProjects(any(), any(), any(), any(), anyLong());
    }

    @Test
    @DisplayName("a discovered workspace is not due again before longWindowInterval, and is due after it")
    void discoveryDue() {
        var setup = new Setup();
        setup.slices(1);

        discover(setup.discovery, List.of(setup.workspaceId), now, now, setup.budget(50));
        setup.clock.advance(java.time.Duration.ofHours(23));
        discover(setup.discovery, List.of(setup.workspaceId), now, now, setup.budget(50));

        verify(setup.backfills, times(1)).discovered(any(), any(), any(), any());

        setup.clock.advance(java.time.Duration.ofHours(1));
        discover(setup.discovery, List.of(setup.workspaceId), now, now, setup.budget(50));

        verify(setup.backfills, times(2)).discovered(any(), any(), any(), any());
    }

    @Test
    @DisplayName("a workspace one pod discovered is not due on a new pod before longWindowInterval: the mark is the "
            + "store's, not the pod's")
    void discoveryDueAcrossPods() {
        var setup = new Setup();
        setup.slices(1);
        discover(setup.discovery, List.of(setup.workspaceId), now, now, setup.budget(50));
        setup.clock.advance(java.time.Duration.ofHours(23));

        discover(new TopicVectorDiscovery(setup.config, setup.dao, setup.backfills, setup.metrics),
                List.of(setup.workspaceId), now, now, setup.budget(50));

        verify(setup.backfills, times(1)).discovered(any(), any(), any(), any());
    }

    @Test
    @DisplayName("when the discovery marks cannot be read, every workspace is due, up to maxDiscoveriesPerTick, as on "
            + "a pod that never ran")
    void discoveryMarksUnreadable() {
        var setup = new Setup();
        setup.slices(1);
        var workspaces = IntStream.range(0, MAX_DISCOVERIES_PER_TICK + 1)
                .mapToObj(i -> ID_GENERATOR.generateId().toString()).toList();
        discover(setup.discovery, workspaces, now, now, setup.budget(50));
        discover(setup.discovery, List.of(workspaces.getLast()), now, now, setup.budget(50));
        verify(setup.backfills, times(workspaces.size())).discovered(any(), any(), any(), any());
        when(setup.backfills.findChecked(any())).thenThrow(new IllegalStateException("mysql"));

        discover(setup.discovery, workspaces, now, now, setup.budget(50));

        verify(setup.backfills, times(workspaces.size() + MAX_DISCOVERIES_PER_TICK))
                .discovered(any(), any(), any(), any());
    }

    @Test
    @DisplayName("a tick discovers at most maxDiscoveriesPerTick workspaces, the longest not discovered first: never "
            + "discovered, then the oldest mark")
    void discoveriesPerTick() {
        var setup = new Setup();
        setup.slices(1);
        var discoveredBefore = ID_GENERATOR.generateId().toString();
        discover(setup.discovery, List.of(discoveredBefore), now, now, setup.budget(50));
        setup.clock.advance(java.time.Duration.ofDays(1));
        var neverDiscovered = IntStream.range(0, MAX_DISCOVERIES_PER_TICK)
                .mapToObj(i -> ID_GENERATOR.generateId().toString()).toList();
        var workspaces = new ArrayList<>(List.of(discoveredBefore));
        workspaces.addAll(neverDiscovered);

        discover(setup.discovery, workspaces, now, now, setup.budget(50));

        var discovered = ArgumentCaptor.forClass(String.class);
        verify(setup.backfills, times(1 + MAX_DISCOVERIES_PER_TICK))
                .discovered(discovered.capture(), any(), any(), any());
        assertThat(discovered.getAllValues())
                .isEqualTo(Stream.concat(Stream.of(discoveredBefore), neverDiscovered.stream())
                        .toList());

        discover(setup.discovery, workspaces, now, now, setup.budget(50));

        verify(setup.backfills, times(2)).discovered(eq(discoveredBefore), any(), any(), any());
    }

    @Test
    @DisplayName("a workspace disabled and enabled again is due only by its discovery mark")
    void reenabledWorkspaceDueByMark() {
        var setup = new Setup();
        setup.slices(1);
        discover(setup.discovery, List.of(setup.workspaceId), now, now, setup.budget(50));

        discover(setup.discovery, List.of(), now, now, setup.budget(50));
        discover(setup.discovery, List.of(setup.workspaceId), now, now, setup.budget(50));
        verify(setup.backfills, times(1)).discovered(eq(setup.workspaceId), any(), any(), any());
        setup.clock.advance(java.time.Duration.ofDays(1));
        discover(setup.discovery, List.of(setup.workspaceId), now, now, setup.budget(50));

        verify(setup.backfills, times(2)).discovered(eq(setup.workspaceId), any(), any(), any());
    }

    @Test
    @DisplayName("a workspace with more projects in backfill than maxExcludedProjects is not read; at the limit the "
            + "read leaves out the projects' ids again")
    void overExcludedProjects() {
        var setup = new Setup();
        var undrained = IntStream.range(0, MAX_EXCLUDED_PROJECTS + 1)
                .mapToObj(i -> backfill(1, now)).toList();

        assertThat(setup.backfiller.readableWithout(setup.workspaceId, undrained)).isEmpty();

        var atLimit = undrained.subList(0, MAX_EXCLUDED_PROJECTS);
        assertThat(setup.backfiller.readableWithout(setup.workspaceId, atLimit))
                .contains(atLimit.stream().map(TopicBackfill::projectId).toList());
    }

    @Test
    @DisplayName("a workspace's backfill takes the projects in order, one turn each; a project whose read stops at the "
            + "cap takes the next turn too; each turn gets the arrival steps the turn before left, and the progress of "
            + "every turn is recorded once, in turn order")
    void turnOrder() {
        var setup = new Setup();
        var small = backfill(1, now).toBuilder().workspaceId(setup.workspaceId).build();
        var smallest = backfill(2, now).toBuilder().workspaceId(setup.workspaceId).build();
        var largeRecent = backfill(100, now).toBuilder().workspaceId(setup.workspaceId).build();
        var largeOlder = backfill(100, now.minus(1, ChronoUnit.DAYS)).toBuilder().workspaceId(setup.workspaceId)
                .build();
        // Rows each read of a project returns: the large recent project's first read stops at the cap (10).
        var reads = Map.of(small.projectId(), new ArrayDeque<>(List.of(1)),
                smallest.projectId(), new ArrayDeque<>(List.of(2)),
                largeRecent.projectId(), new ArrayDeque<>(List.of(10, 3)),
                largeOlder.projectId(), new ArrayDeque<>(List.of(3)));
        when(setup.dao.findUnvectored(any())).thenAnswer(invocation -> {
            TopicVectorsFind find = invocation.getArgument(0);
            return Flux.fromStream(IntStream.range(0, reads.get(find.projectId()).poll())
                    .mapToObj(i -> candidate(setup.workspaceId, find.projectId())));
        });
        var turns = new AtomicInteger();
        when(setup.writer.embedAndWrite(any(), any(), any(), any(), any())).thenAnswer(invocation -> {
            List<Candidate> candidates = invocation.getArgument(1);
            return Mono.just(new ChunkWrite(TickResult.written(candidates.size()),
                    candidates.stream().map(VectorKey::of).collect(Collectors.toSet()),
                    ArrivalSteps.OFF.toBuilder().spent(java.time.Duration.ofSeconds(turns.incrementAndGet())).build()));
        });

        var result = setup.backfiller.backfill(List.of(setup.workspaceBackfill(setup.workspaceId,
                List.of(largeOlder, largeRecent, smallest, small))), setup.budget(50)).block();

        assertThat(result).isEqualTo(TickResult.written(19));
        var finds = ArgumentCaptor.forClass(TopicVectorsFind.class);
        verify(setup.dao, times(5)).findUnvectored(finds.capture());
        assertThat(finds.getAllValues()).isEqualTo(Stream.of(small, smallest, largeRecent, largeRecent, largeOlder)
                .map(project -> setup.window(10).toBuilder().projectId(project.projectId()).limit(10)
                        .maxExecutionSeconds(30).build())
                .toList());
        var arrivals = ArgumentCaptor.forClass(ArrivalSteps.class);
        verify(setup.writer, times(5)).embedAndWrite(any(), any(), any(), any(), arrivals.capture());
        assertThat(arrivals.getAllValues()).isEqualTo(IntStream.range(0, 5)
                .mapToObj(spent -> spent == 0
                        ? ArrivalSteps.OFF
                        : ArrivalSteps.OFF.toBuilder().spent(java.time.Duration.ofSeconds(spent)).build())
                .toList());
        verify(setup.backfills).record(List.of(
                progress(setup.workspaceId, small, now, 1),
                progress(setup.workspaceId, smallest, now, 2),
                progress(setup.workspaceId, largeRecent, null, 10),
                progress(setup.workspaceId, largeRecent, now, 3),
                progress(setup.workspaceId, largeOlder, now, 3)));
    }

    @Test
    @DisplayName("with embedConcurrency 1, the workspaces take their backfill turns in rounds, one turn each, so one "
            + "with a large backlog does not take the whole phase")
    void turnsAlternateAcrossWorkspaces() {
        var setup = new Setup();
        var first = ID_GENERATOR.generateId().toString();
        var second = ID_GENERATOR.generateId().toString();
        var firstProject = backfill(1_000, now).toBuilder().workspaceId(first).build();
        var secondProject = backfill(1_000, now).toBuilder().workspaceId(second).build();
        // Every read stops at the cap (10), so each project always has more.
        when(setup.dao.findUnvectored(any())).thenAnswer(invocation -> {
            TopicVectorsFind find = invocation.getArgument(0);
            return Flux.fromStream(IntStream.range(0, 10)
                    .mapToObj(i -> candidate(find.workspaceId(), find.projectId())));
        });
        // Each turn takes 5s of the tick: 50s fit ten turns, each started with an embed call's reserve left.
        when(setup.writer.embedAndWrite(any(), any(), any(), any(), any())).thenAnswer(invocation -> {
            setup.clock.advance(java.time.Duration.ofSeconds(5));
            List<Candidate> candidates = invocation.getArgument(1);
            return Mono.just(new ChunkWrite(TickResult.written(candidates.size()),
                    candidates.stream().map(VectorKey::of).collect(Collectors.toSet()), ArrivalSteps.OFF));
        });

        setup.backfiller.backfill(List.of(setup.workspaceBackfill(first, List.of(firstProject)),
                setup.workspaceBackfill(second, List.of(secondProject))), setup.budget(50)).block();

        var finds = ArgumentCaptor.forClass(TopicVectorsFind.class);
        verify(setup.dao, times(10)).findUnvectored(finds.capture());
        // Each read gets the seconds left less the embed call's reserve, at most the 30s cap.
        assertThat(finds.getAllValues()).isEqualTo(IntStream.range(0, 10)
                .mapToObj(turn -> {
                    var project = turn % 2 == 0 ? firstProject : secondProject;
                    return setup.window(10).toBuilder().workspaceId(project.workspaceId())
                            .projectId(project.projectId()).maxExecutionSeconds(Math.min(30, 50 - 5 * turn - 1))
                            .build();
                })
                .toList());
    }

    @Test
    @DisplayName("a workspace whose backfill ends in a round has its progress recorded then: a phase cancelled during "
            + "a later turn of another workspace keeps it")
    void endedWorkspaceRecordedBeforeThePhaseEnds() {
        var setup = new Setup();
        var drains = ID_GENERATOR.generateId().toString();
        var busy = ID_GENERATOR.generateId().toString();
        var small = backfill(1, now).toBuilder().workspaceId(drains).build();
        var large = backfill(1_000, now).toBuilder().workspaceId(busy).build();
        // The small project's one read drains it; the large one's reads always stop at the cap (10).
        when(setup.dao.findUnvectored(any())).thenAnswer(invocation -> {
            TopicVectorsFind find = invocation.getArgument(0);
            int rows = find.projectId().equals(small.projectId()) ? 1 : 10;
            return Flux.fromStream(IntStream.range(0, rows)
                    .mapToObj(i -> candidate(find.workspaceId(), find.projectId())));
        });
        var busyTurns = new AtomicInteger();
        when(setup.writer.embedAndWrite(any(), any(), any(), any(), any())).thenAnswer(invocation -> {
            List<Candidate> candidates = invocation.getArgument(1);
            var write = Mono.just(new ChunkWrite(TickResult.written(candidates.size()),
                    candidates.stream().map(VectorKey::of).collect(Collectors.toSet()), ArrivalSteps.OFF));
            // The busy workspace's second turn never ends, as in a tick cancelled during it.
            return candidates.getFirst().workspaceId().equals(busy) && busyTurns.incrementAndGet() == 2
                    ? Mono.never()
                    : write;
        });

        var phase = setup.backfiller.backfill(List.of(setup.workspaceBackfill(drains, List.of(small)),
                setup.workspaceBackfill(busy, List.of(large))), setup.budget(50)).subscribe();
        try {
            verify(setup.backfills, timeout(5_000)).record(List.of(progress(drains, small, now, 1)));
        } finally {
            phase.dispose();
        }
        verify(setup.backfills, times(1)).record(any());
    }

    private static TopicBackfillProgress progress(String workspaceId, TopicBackfill project, Instant drainedAt,
            int written) {
        return TopicBackfillProgress.builder().workspaceId(workspaceId).projectId(project.projectId())
                .drainedAt(drainedAt).written(written).build();
    }

    @Test
    @DisplayName("a progress write that fails still returns the run's result, so the tick counts the vectors it wrote")
    void progressWriteFails() {
        var setup = new Setup();
        var project = backfill(2, now).toBuilder().workspaceId(setup.workspaceId).build();
        var candidates = IntStream.range(0, 2).mapToObj(i -> candidate(setup.workspaceId, project.projectId()))
                .toList();
        when(setup.dao.findUnvectored(any())).thenReturn(Flux.fromIterable(candidates));
        when(setup.writer.embedAndWrite(any(), any(), any(), any(), any())).thenReturn(Mono.just(new ChunkWrite(
                TickResult.written(2), candidates.stream().map(VectorKey::of).collect(Collectors.toSet()),
                ArrivalSteps.OFF)));
        doThrow(new IllegalStateException("mysql")).when(setup.backfills).record(any());

        var result = setup.backfiller.backfill(List.of(setup.workspaceBackfill(setup.workspaceId, List.of(project))),
                setup.budget(50)).block();

        assertThat(result.written()).isEqualTo(2);
        verify(setup.backfills).record(List.of(TopicBackfillProgress.builder().workspaceId(setup.workspaceId)
                .projectId(project.projectId()).drainedAt(now).written(2).build()));
    }

    @Test
    @DisplayName("a workspace over maxExcludedProjects and due for its long read is not read by the workspace read")
    void overExcludedWorkspaceDueForItsLongRead() {
        var setup = new Setup();
        var start = Instant.now();
        var undrained = IntStream.range(0, MAX_EXCLUDED_PROJECTS + 1)
                .mapToObj(i -> backfill(1, start).toBuilder().workspaceId(setup.workspaceId).build()).toList();
        setup.slices(1);
        var tick = tickOnMocks(setup);
        when(setup.backfills.findUndrained(any())).thenReturn(Map.of(setup.workspaceId, undrained));
        // A watermark row without a complete long read: due.
        when(setup.workspaces.vectorsWatermarks(any())).thenReturn(Map.of(setup.workspaceId, start));

        tick.tick(start).block();

        verify(setup.dao, never()).findUnvectored(argThat(find -> find.projectId() == null));
        verify(setup.metrics).workspaceNotRead(argThat(workspace -> workspace.id().equals(setup.workspaceId)),
                eq(TopicVectorsMetrics.NotRead.OVER_EXCLUDED));
    }

    @Test
    @DisplayName("when the daily pass marks cannot be read, a workspace due for its long read gets its fresh read")
    void longWindowReadsFail() {
        var setup = new Setup();
        var start = Instant.now();
        var tick = tickOnMocks(setup);
        when(setup.workspaces.vectorsWatermarks(any())).thenReturn(Map.of(setup.workspaceId, start));
        when(setup.workspaces.vectorsLongWindowReads(any())).thenThrow(new IllegalStateException("mysql"));

        tick.tick(start).block();

        // The fresh read starts at the watermark less watermarkOverlap; a long read would start a week back.
        verify(setup.dao).findUnvectored(argThat(find -> find.projectId() == null
                && find.lowerBound().equals(start.minus(15, ChronoUnit.MINUTES))));
    }

    @Test
    @DisplayName("when the long-read retry keys cannot be read, a workspace due for its long read gets its fresh read")
    void longReadRetryKeysFail() {
        var setup = new Setup();
        var start = Instant.now();
        var tick = tickOnMocks(setup);
        when(setup.workspaces.vectorsWatermarks(any())).thenReturn(Map.of(setup.workspaceId, start));
        when(setup.buckets.get(any(String[].class))).thenReturn(Mono.error(new IllegalStateException("redis")));

        tick.tick(start).block();

        verify(setup.dao).findUnvectored(argThat(find -> find.projectId() == null
                && find.lowerBound().equals(start.minus(15, ChronoUnit.MINUTES))));
    }

    @Test
    @DisplayName("a workspace read the budget cuts short after the turn's own budget check reads nothing and leaves "
            + "the watermark as it is, so the next tick reads from the window's start")
    void budgetEndsBeforeTheRead() {
        var setup = new Setup();
        var tick = tickOnMocks(setup);
        // The tick service reads the system clock, so this runs in real time. 2.8s with a 1s embed timeout: the turn
        // starts with 0.8s more than a read's 2s; the 0.9s name lookup after it always leaves less than 2s, so the
        // read does not start.
        setup.config.getVectors().setTickBudget(Duration.milliseconds(2_800));
        doAnswer(invocation -> Mono.delay(java.time.Duration.ofMillis(900))
                .thenReturn(TopicVectorsMetrics.Workspace.unnamed(setup.workspaceId)))
                .when(setup.metrics).workspace(setup.workspaceId);

        tick.tick(Instant.now()).block();

        // The name lookup ran: the turn's own budget check let it start, so the read was cut by the later check.
        verify(setup.metrics).workspace(setup.workspaceId);
        verify(setup.dao, never()).findUnvectored(argThat(find -> find.projectId() == null));
        verify(setup.workspaces, never()).setVectorsWatermark(any(), any(), any());

        setup.config.getVectors().setTickBudget(Duration.seconds(50));
        doAnswer(invocation -> Mono.just(TopicVectorsMetrics.Workspace.unnamed(setup.workspaceId)))
                .when(setup.metrics).workspace(setup.workspaceId);
        var start = Instant.now();
        tick.tick(start).block();

        verify(setup.dao).findUnvectored(argThat(find -> find.projectId() == null
                && find.lowerBound().equals(start.minus(1, ChronoUnit.DAYS))));
    }

    @Test
    @DisplayName("a fresh read over its memory guard is read again over the first half of its status span, until one "
            + "fits; each narrowing is counted and the watermark moves to the bound that was read")
    void freshReadOverItsGuardNarrows() {
        var setup = new Setup();
        var tick = tickOnMocks(setup);
        setup.config.getVectors().getFind().setMinNarrowedSpan(Duration.minutes(1));
        // As a memory guard trips on a workspace with many statuses: a read whose status span is over 6 hours fails.
        var spans = new ArrayList<java.time.Duration>();
        doAnswer(invocation -> {
            TopicVectorsFind find = invocation.getArgument(0);
            var span = java.time.Duration.between(find.lowerBound(), find.upperBound());
            spans.add(span);
            return span.compareTo(java.time.Duration.ofHours(6)) > 0
                    ? Flux.error(new RuntimeException(new ClickHouseException(241, "Memory limit exceeded", null)))
                    : Flux.empty();
        }).when(setup.dao).findUnvectored(argThat(find -> find.projectId() == null));
        var start = Instant.now();

        tick.tick(start).block();

        assertThat(spans).containsExactly(java.time.Duration.ofHours(24), java.time.Duration.ofHours(12),
                java.time.Duration.ofHours(6));
        verify(setup.metrics, times(2)).readNarrowed(TopicVectorsMetrics.Workspace.unnamed(setup.workspaceId));
        verify(setup.workspaces).setVectorsWatermark(setup.workspaceId,
                start.minus(1, ChronoUnit.DAYS).plus(6, ChronoUnit.HOURS), start);
    }

    /**
     * A tick on the setup's mocks, on the system clock as in production: one enabled workspace, its fresh read and the
     * backfill finding nothing unless a test says otherwise, no long read unless a test says otherwise.
     */
    private static TopicVectorsTickService tickOnMocks(Setup setup) {
        var vectors = setup.config.getVectors();
        vectors.setTickInterval(Duration.minutes(1));
        vectors.setTickBudget(Duration.seconds(50));
        vectors.setWindow(Duration.days(1));
        vectors.setWatermarkOverlap(Duration.minutes(15));
        vectors.setLongWindow(Duration.days(7));
        vectors.setBackfillWindow(Duration.days(0));
        vectors.setEmbedConcurrency(1);
        vectors.setDiscoveryMinShare(0.5);
        vectors.getFind().setCreatedAtSlack(Duration.days(1));
        vectors.getFind().setSliceSize(Duration.days(1));
        when(setup.dao.findUnvectored(any())).thenReturn(Flux.empty());
        when(setup.writer.embedAndWrite(any(), any(), any(), any(), any()))
                .thenReturn(Mono.just(new ChunkWrite(TickResult.EMPTY, Set.of(), ArrivalSteps.OFF)));
        var workspaces = setup.workspaces;
        when(workspaces.enabledWorkspaceIds()).thenReturn(List.of(setup.workspaceId));
        when(workspaces.vectorsWatermarks(any())).thenReturn(Map.of());
        when(workspaces.vectorsLongWindowReads(any())).thenReturn(Map.of());
        var registry = mock(AiLabelTaskRegistry.class);
        var task = mock(AiLabelTask.class);
        when(task.versions()).thenReturn(List.of(new AiLabelTask.Version(1, Instant.now().minus(30,
                ChronoUnit.DAYS))));
        when(registry.find(TopicEmbedding.SUMMARY_TASK)).thenReturn(Optional.of(task));
        return new TopicVectorsTickService(setup.config, new AiLabelsConfig(), workspaces, setup.dao, registry,
                setup.writer, setup.discovery, setup.backfiller, setup.metrics,
                new LongReadRetry(setup.config, setup.lockService, setup.redis));
    }

    /** A backfiller on mocks and a test clock, with a 30s read cap, a 1s embed timeout and a 1d interval. */
    private final class Setup {

        private final TopicVectorsDAO dao = mock(TopicVectorsDAO.class);
        private final TopicVectorBackfillService backfills = mock(TopicVectorBackfillService.class);
        private final TopicVectorWriter writer = mock(TopicVectorWriter.class);
        private final TopicVectorsMetrics metrics = mock(TopicVectorsMetrics.class);
        private final TopicWorkspaceService workspaces = mock(TopicWorkspaceService.class);
        private final LockService lockService = mock(LockService.class);
        private final RedissonReactiveClient redis = mock(RedissonReactiveClient.class);
        private final RBucketsReactive buckets = mock(RBucketsReactive.class);
        private final TopicsTestClock clock = new TopicsTestClock(now);
        private final String workspaceId = ID_GENERATOR.generateId().toString();
        private final TopicsConfig config = new TopicsConfig();
        private final TopicVectorBackfiller backfiller;
        private final TopicVectorDiscovery discovery;
        private java.time.Duration readTime = java.time.Duration.ZERO;
        /** The store's discovery marks, which every pod reads. */
        private final Map<String, Instant> checked = new ConcurrentHashMap<>();

        private Setup() {
            var find = new TopicsConfig.FindConfig();
            find.setMaxExecutionTime(Duration.seconds(30));
            var vectors = new TopicsConfig.VectorsConfig();
            vectors.setFind(find);
            vectors.setEmbedTimeout(Duration.seconds(1));
            vectors.setLongWindowInterval(Duration.days(1));
            vectors.setMaxTracesPerTick(10);
            vectors.setEmbedConcurrency(1);
            vectors.setMaxExcludedProjects(MAX_EXCLUDED_PROJECTS);
            vectors.setMaxDiscoveriesPerTick(MAX_DISCOVERIES_PER_TICK);
            vectors.setOneSliceMaxTraces(250_000);
            config.setVectors(vectors);
            backfiller = new TopicVectorBackfiller(config, dao, backfills, writer, metrics);
            when(backfills.findUndrained(any())).thenReturn(Map.of());
            when(redis.getBuckets()).thenReturn(buckets);
            when(buckets.get(any(String[].class))).thenReturn(Mono.just(Map.of()));
            when(lockService.lockUsingToken(any(), any())).thenReturn(Mono.just(true));
            when(metrics.workspace(any())).thenAnswer(
                    invocation -> Mono.just(TopicVectorsMetrics.Workspace.unnamed(invocation.getArgument(0))));
            discovery = new TopicVectorDiscovery(config, dao, backfills, metrics);
            when(backfills.discovered(any(), any(), any(), any())).thenAnswer(invocation -> {
                checked.put(invocation.getArgument(0), invocation.getArgument(2));
                return 0;
            });
            when(backfills.findChecked(any())).thenAnswer(invocation -> Map.copyOf(checked));
            when(dao.findBackfillProjects(any(), any(), any(), any(), anyLong())).thenAnswer(invocation -> {
                clock.advance(readTime);
                return Flux.just(new BackfillProject(ID_GENERATOR.generateId(), 1, now));
            });
            when(dao.countTracesWithVectorsByProject(any(), any(), any(), any(), anyLong())).thenAnswer(invocation -> {
                clock.advance(readTime);
                return Mono.just(Map.of());
            });
        }

        private List<Slice> slices(int count) {
            var slices = IntStream.range(0, count)
                    .mapToObj(i -> new Slice(now.minus(i + 1, ChronoUnit.DAYS),
                            i == 0 ? null : now.minus(i, ChronoUnit.DAYS)))
                    .toList();
            when(dao.slices(any())).thenReturn(slices);
            return slices;
        }

        private void readsTake(java.time.Duration duration) {
            readTime = duration;
        }

        private TopicVectorsFind window(int limit) {
            return TopicVectorsFind.builder().workspaceId(workspaceId).task(TopicEmbedding.SUMMARY_TASK)
                    .lowerBound(now.minus(7, ChronoUnit.DAYS)).upperBound(now)
                    .createdAfter(now.minus(7, ChronoUnit.DAYS)).limit(limit).build();
        }

        private TopicVectorBackfiller.WorkspaceBackfill workspaceBackfill(String workspaceId,
                List<TopicBackfill> projects) {
            return TopicVectorBackfiller.WorkspaceBackfill.builder()
                    .workspace(TopicVectorsMetrics.Workspace.unnamed(workspaceId))
                    .projects(projects)
                    .window(window(10).toBuilder().workspaceId(workspaceId).build())
                    .arrival(ArrivalSteps.OFF)
                    .build();
        }

        private TickBudget budget(int seconds) {
            return TickBudget.of(clock.instant(), java.time.Duration.ofSeconds(seconds), clock);
        }
    }

    /** One tick's discovery: the workspaces due at the budget's start, then their discoveries. */
    private static void discover(TopicVectorDiscovery discovery, List<String> workspaceIds, Instant lowerBound,
            Instant createdAfter, TickBudget budget) {
        discovery.due(workspaceIds, budget.start())
                .flatMap(due -> discovery.discover(due, lowerBound, createdAfter, budget))
                .block();
    }

    private Candidate candidate(String workspaceId, UUID projectId) {
        return Candidate.builder().workspaceId(workspaceId).projectId(projectId).traceId(ID_GENERATOR.generateId())
                .traceCreatedAt(now).taskVersion(1).statusUpdatedAt(now).summary("summary").build();
    }

    private static TopicBackfill backfill(long remaining, Instant lastDoneAt) {
        return TopicBackfill.builder()
                .workspaceId(ID_GENERATOR.generateId().toString())
                .projectId(ID_GENERATOR.generateId())
                .backfillStartedAt(lastDoneAt)
                .backfillLastDoneAt(lastDoneAt)
                .backfillTracesTotal(remaining)
                .build();
    }
}
