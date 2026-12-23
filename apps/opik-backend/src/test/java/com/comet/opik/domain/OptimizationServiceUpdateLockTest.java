package com.comet.opik.domain;

import com.comet.opik.api.Optimization;
import com.comet.opik.api.OptimizationStatus;
import com.comet.opik.api.OptimizationUpdate;
import com.comet.opik.domain.attachment.PreSignerService;
import com.comet.opik.domain.optimization.OptimizationLogSyncService;
import com.comet.opik.infrastructure.OpikConfiguration;
import com.comet.opik.infrastructure.auth.RequestContext;
import com.comet.opik.infrastructure.bi.AnalyticsService;
import com.comet.opik.infrastructure.lock.LockService;
import com.comet.opik.infrastructure.queues.QueueProducer;
import com.comet.opik.podam.PodamFactoryUtils;
import com.google.common.eventbus.EventBus;
import org.apache.commons.lang3.RandomStringUtils;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Named;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.ArgumentMatchers;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.redisson.api.RedissonReactiveClient;
import org.redisson.client.RedisException;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;
import uk.co.jemos.podam.api.PodamFactory;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Guards the OPIK-7159/OPIK-7029 review decision for {@code update()}: every per-id state change is
 * serialized under the distributed lock so a rename can't race a status write (or the worker race the
 * reaper) into a lost update that strands a finished run non-terminal. The lock deliberately protects every
 * write rather than falling back to a lock-free path on a Redis outage — the stalled-run reaper is the
 * backstop for a run left non-terminal, so the write surfaces the error instead of risking a lost update.
 */
@ExtendWith(MockitoExtension.class)
class OptimizationServiceUpdateLockTest {

    private static final String WORKSPACE_ID = UUID.randomUUID().toString();
    private static final IdGenerator ID_GENERATOR = TestIdGeneratorFactory.create();

    private final PodamFactory factory = PodamFactoryUtils.newPodamFactory();

    @Mock
    private OptimizationDAO optimizationDAO;
    @Mock
    private DatasetService datasetService;
    @Mock
    private ProjectService projectService;
    @Mock
    private IdGenerator idGenerator;
    @Mock
    private NameGenerator nameGenerator;
    @Mock
    private EventBus eventBus;
    @Mock
    private PreSignerService preSignerService;
    @Mock
    private QueueProducer queueProducer;
    @Mock
    private WorkspaceNameService workspaceNameService;
    @Mock
    private OptimizationLogSyncService logSyncService;
    @Mock
    private RedissonReactiveClient redisClient;
    @Mock
    private AnalyticsService analyticsService;
    @Mock
    private LockService lockService;
    @Mock
    private OptimizationJobCredentialEncryptor jobCredentialEncryptor;

    private OptimizationServiceImpl optimizationService;

    @BeforeEach
    void setUp() {
        optimizationService = new OptimizationServiceImpl(optimizationDAO, datasetService, projectService,
                idGenerator, nameGenerator, eventBus, preSignerService, queueProducer, workspaceNameService,
                new OpikConfiguration(), logSyncService, redisClient, analyticsService, lockService,
                jobCredentialEncryptor);
    }

    private Mono<Long> update(UUID id, OptimizationUpdate update) {
        return optimizationService.update(id, update)
                .contextWrite(ctx -> ctx.put(RequestContext.WORKSPACE_ID, WORKSPACE_ID));
    }

    private Optimization existing(UUID id) {
        return factory.manufacturePojo(Optimization.class).toBuilder()
                .id(id)
                .status(OptimizationStatus.INITIALIZED)
                .metadata(null)
                .numTrials(null)
                .baselineObjectiveScore(null)
                .bestObjectiveScore(null)
                .build();
    }

    private void stubHappyPath(UUID id) {
        stubHappyPath(existing(id));
    }

    private void stubHappyPath(Optimization row) {
        var id = row.id();
        when(optimizationDAO.getRowById(id)).thenReturn(Mono.just(row));
        // An ordinary update never clears error_info — only a worker report superseding a
        // platform-detected failure does, so assert the false explicitly rather than matching any().
        when(optimizationDAO.update(eq(id), any(), eq(false))).thenReturn(Mono.just(1L));
        // Pass the guarded action through so the update completes under the (mocked) lock.
        when(lockService.executeWithLock(any(LockService.Lock.class), ArgumentMatchers.<Mono<Long>>any()))
                .thenAnswer(invocation -> invocation.getArgument(1));
    }

    @Test
    @DisplayName("a status update is serialized under the distributed lock")
    void updateWhenStatusOnlyAcquiresLock() {
        var id = UUID.randomUUID();
        stubHappyPath(id);

        var update = OptimizationUpdate.builder().status(OptimizationStatus.RUNNING).build();

        StepVerifier.create(update(id, update)).expectNext(1L).verifyComplete();

        verify(lockService).executeWithLock(any(LockService.Lock.class), ArgumentMatchers.<Mono<Long>>any());
        verify(optimizationDAO).update(eq(id), any(), eq(false));
        verify(optimizationDAO, never()).getById(id);
    }

    @Test
    @DisplayName("a name-only update is serialized under the distributed lock")
    void updateWhenNameOnlyAcquiresLock() {
        var id = UUID.randomUUID();
        stubHappyPath(id);

        var update = OptimizationUpdate.builder().name("renamed-optimization").build();

        StepVerifier.create(update(id, update)).expectNext(1L).verifyComplete();

        verify(lockService).executeWithLock(any(LockService.Lock.class), ArgumentMatchers.<Mono<Long>>any());
        verify(optimizationDAO).update(eq(id), any(), eq(false));
    }

    @Test
    @DisplayName("a lock-acquisition failure surfaces the error instead of writing lock-free")
    void updateWhenRedisUnavailableSurfacesError() {
        var id = UUID.randomUUID();
        // Lock acquisition fails as it would during a Redis outage.
        when(lockService.executeWithLock(any(LockService.Lock.class), ArgumentMatchers.<Mono<Long>>any()))
                .thenReturn(Mono.error(new RedisException("redis unavailable")));

        var update = OptimizationUpdate.builder().status(OptimizationStatus.RUNNING).build();

        // The write must NOT bypass the lock: surface the error rather than risk a lock-free lost update.
        StepVerifier.create(update(id, update)).expectError(RedisException.class).verify();

        verify(optimizationDAO, never()).update(any(), any(), anyBoolean());
    }

    static Stream<Arguments> updateWhenFirstTerminalStatusTracksCompletionEvent() {
        var aggregates = PodamFactoryUtils.newPodamFactory().manufacturePojo(Optimization.class);
        Function<Optimization, Mono<Optimization>> withAggregates = row -> Mono.just(row.toBuilder()
                .numTrials(aggregates.numTrials())
                .baselineObjectiveScore(aggregates.baselineObjectiveScore())
                .bestObjectiveScore(aggregates.bestObjectiveScore())
                .build());
        Function<Optimization, Mono<Optimization>> empty = row -> Mono.empty();
        Function<Optimization, Mono<Optimization>> failing = row -> Mono
                .error(new IllegalStateException(RandomStringUtils.secure().nextAlphanumeric(32)));
        return Stream.of(
                Arguments.of(Named.of("aggregates", withAggregates),
                        String.valueOf(aggregates.numTrials()),
                        String.valueOf(aggregates.baselineObjectiveScore()),
                        String.valueOf(aggregates.bestObjectiveScore())),
                Arguments.of(Named.of("empty read", empty), "null", "null", "null"),
                Arguments.of(Named.of("failing read", failing), "null", "null", "null"));
    }

    @ParameterizedTest
    @MethodSource
    @DisplayName("the first terminal status writes the row and reports the aggregates the full read gives")
    void updateWhenFirstTerminalStatusTracksCompletionEvent(Function<Optimization, Mono<Optimization>> fullRead,
            String expectedNumTrials, String expectedBaselineObjectiveScore, String expectedBestObjectiveScore) {
        var id = ID_GENERATOR.generateId();
        var row = existing(id);
        stubHappyPath(row);
        when(optimizationDAO.getById(id)).thenReturn(fullRead.apply(row));
        when(logSyncService.finalizeLogsOnCompletion(WORKSPACE_ID, id)).thenReturn(Mono.empty());

        var update = OptimizationUpdate.builder().status(OptimizationStatus.COMPLETED).build();

        StepVerifier.create(update(id, update)).expectNext(1L).verifyComplete();

        var expectedProperties = Map.of(
                "optimization_id", id.toString(),
                "status", OptimizationStatus.COMPLETED.getValue(),
                "workspace_id", WORKSPACE_ID,
                "num_trials", expectedNumTrials,
                "baseline_objective_score", expectedBaselineObjectiveScore,
                "best_objective_score", expectedBestObjectiveScore);
        verify(analyticsService, timeout(5000)).trackEvent("opik_optimization_completed", expectedProperties, null);
    }

    @Test
    @DisplayName("a full read that never ends blocks neither the terminal status write nor the lock")
    void updateWhenFullReadHangsStillWritesAndReleasesLock() {
        var id = ID_GENERATOR.generateId();
        var update = OptimizationUpdate.builder().status(OptimizationStatus.COMPLETED).build();
        var lockReleased = new AtomicBoolean();
        when(optimizationDAO.getRowById(id)).thenReturn(Mono.just(existing(id)));
        when(optimizationDAO.update(id, update, false)).thenReturn(Mono.just(1L));
        when(lockService.executeWithLock(any(LockService.Lock.class), ArgumentMatchers.<Mono<Long>>any()))
                .thenAnswer(invocation -> invocation.<Mono<?>>getArgument(1)
                        .doFinally(signal -> lockReleased.set(true)));
        when(optimizationDAO.getById(id)).thenReturn(Mono.never());
        when(logSyncService.finalizeLogsOnCompletion(WORKSPACE_ID, id)).thenReturn(Mono.empty());

        var subscription = update(id, update).subscribe();

        var inOrder = inOrder(optimizationDAO);
        inOrder.verify(optimizationDAO).update(id, update, false);
        inOrder.verify(optimizationDAO).getById(id);
        assertThat(lockReleased).isTrue();
        subscription.dispose();
    }

    @Test
    @DisplayName("a terminal write without a row count stays empty and still reports the completion")
    void updateWhenNoRowCountStillTracksCompletionEvent() {
        var id = ID_GENERATOR.generateId();
        var row = existing(id);
        stubHappyPath(row);
        when(optimizationDAO.getById(id)).thenReturn(Mono.just(row));
        when(logSyncService.finalizeLogsOnCompletion(WORKSPACE_ID, id)).thenReturn(Mono.empty());

        var update = OptimizationUpdate.builder().status(OptimizationStatus.COMPLETED).build();
        when(optimizationDAO.update(id, update, false)).thenReturn(Mono.empty());

        StepVerifier.create(update(id, update)).verifyComplete();

        var expectedProperties = Map.of(
                "optimization_id", id.toString(),
                "status", OptimizationStatus.COMPLETED.getValue(),
                "workspace_id", WORKSPACE_ID,
                "num_trials", "null",
                "baseline_objective_score", "null",
                "best_objective_score", "null");
        verify(analyticsService, timeout(5000)).trackEvent("opik_optimization_completed", expectedProperties, null);
    }

    @Test
    @DisplayName("a repeated terminal status runs no full read")
    void updateWhenAlreadyTerminalSkipsFullRead() {
        var id = ID_GENERATOR.generateId();
        stubHappyPath(existing(id).toBuilder().status(OptimizationStatus.COMPLETED).build());
        when(logSyncService.finalizeLogsOnCompletion(WORKSPACE_ID, id)).thenReturn(Mono.empty());

        var update = OptimizationUpdate.builder().status(OptimizationStatus.COMPLETED).build();

        StepVerifier.create(update(id, update)).expectNext(1L).verifyComplete();

        verify(optimizationDAO, never()).getById(id);
    }
}
