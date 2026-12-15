package com.comet.opik.domain.topics;

import com.comet.opik.TestConfigUtils;
import com.comet.opik.api.resources.utils.LogCaptureUtils;
import com.comet.opik.domain.topics.TopicProject.RunError;
import com.comet.opik.infrastructure.TopicsConfig;
import com.comet.opik.infrastructure.bi.AnalyticsService;
import com.comet.opik.infrastructure.inference.InferenceJson;
import com.comet.opik.utils.JsonUtils;
import org.apache.commons.lang3.RandomStringUtils;
import org.apache.commons.lang3.RandomUtils;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.redisson.api.RedissonReactiveClient;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;
import reactor.core.scheduler.Schedulers;

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The run subscriber on mocked collaborators, in the faults no entry point can produce: an error under the stream's
 * {@code onErrorContinue}, the CPU threads held busy during a run, and its pod stopping mid-run. The store's moves
 * behind them (a requeue that keeps the run id and counts nothing, a heartbeat after the save) are pinned against MySQL
 * in {@link TopicsDaoStorageTest}.
 */
@DisplayName("topics run subscriber")
class TopicsRunSubscriberTest {

    private final TopicsConfig config = TestConfigUtils.loadConfigTest().getTopics();
    private final TopicRunStore store = mock(TopicRunStore.class);
    private final TopicsRunService runService = mock(TopicsRunService.class);
    private final TopicWindowLabelService labelService = mock(TopicWindowLabelService.class);
    private final TopicsRunPlanner planner = mock(TopicsRunPlanner.class);
    private final TopicsRunPublisher publisher = mock(TopicsRunPublisher.class);
    private final AnalyticsService analyticsService = mock(AnalyticsService.class);
    private final String workspaceId = RandomStringUtils.secure().nextAlphanumeric(32);
    private final TopicsMetrics.Workspace workspace = new TopicsMetrics.Workspace(workspaceId,
            RandomStringUtils.secure().nextAlphanumeric(16));

    private TopicsRunSubscriber subscriber;

    @BeforeEach
    void setUp() {
        config.getRuns().setHeartbeatInterval(TestConfigUtils.duration("50ms"));
        config.getRuns().setAbandonGrace(TestConfigUtils.duration("500ms"));
        subscriber = new TopicsRunSubscriber(config, mock(RedissonReactiveClient.class), store, runService,
                labelService, planner, publisher, new TopicsAnalytics(analyticsService));
        when(store.claim(any(), any())).thenReturn(Mono.just(true));
        when(store.resolveWorkspace(workspaceId)).thenReturn(Mono.just(workspace));
        when(store.heartbeat(any())).thenReturn(Mono.just(true));
        when(store.endCancelled(any(), any(), any())).thenReturn(Mono.empty());
        when(planner.planAfterRun()).thenReturn(Mono.empty());
    }

    @Test
    @DisplayName("an error thrown in a map of the run, under the stream's onErrorContinue, fails the row internal at "
            + "once and logs no error message")
    void errorInARunFailsItAtOnce() {
        var message = message(TopicProject.RunMode.LABELS);
        var secret = "SECRET-" + RandomStringUtils.secure().nextAlphanumeric(32);
        when(store.fail(message.runId(), workspace, message.projectId(), RunError.INTERNAL))
                .thenReturn(Mono.just(true));
        when(labelService.labelWindow(eq(message.projectId()), any(), eq(LabelTrigger.RESUME)))
                .thenReturn(Mono.just(LabelPassOutcome.COMPLETE).map(outcome -> {
                    throw new IllegalStateException(secret);
                }));
        var dropped = new ArrayList<Object>();

        // As BaseRedisSubscriber runs it: in a flatMap, under onErrorContinue.
        var logs = LogCaptureUtils.logEventsOf(() -> Flux.just(message)
                .flatMap(subscriber::processEvent)
                .onErrorContinue((error, element) -> dropped.add(element))
                .blockLast());

        verify(store).fail(message.runId(), workspace, message.projectId(), RunError.INTERNAL);
        verify(planner).planAfterRun();
        assertThat(dropped).isEmpty();
        assertThat(logs).noneMatch(line -> line.contains(secret));
        assertThat(logs).anyMatch(line -> line.startsWith("Topics run '%s' failed, project '%s', mode 'labels', "
                .formatted(message.runId(), message.projectId()) + "code 'internal', marked 'true', errors "
                + "'[java.lang.IllegalStateException]'"));
    }

    @Test
    @DisplayName("a run whose CPU steps wait behind busy parallel() threads for twice topics.runs.abandonGrace keeps "
            + "its heartbeat, is not stopped, and ends once the threads are free")
    void heartbeatWhileTheCpuThreadsAreBusy() throws InterruptedException {
        var message = message(TopicProject.RunMode.DISCOVERY);
        var outcome = Sinks.<TopicRunOutcome>one();
        when(runService.discover(message.runId(), message.projectId(), message.night(), message.windowTraces()))
                .thenReturn(outcome.asMono());
        var release = new CountDownLatch(1);
        // One task per parallel() thread: the scheduler hands its tasks to its threads in turn.
        var held = new CountDownLatch(Schedulers.DEFAULT_POOL_SIZE);
        for (int i = 0; i < Schedulers.DEFAULT_POOL_SIZE; i++) {
            Schedulers.parallel().schedule(() -> {
                held.countDown();
                try {
                    release.await();
                } catch (InterruptedException exception) {
                    Thread.currentThread().interrupt();
                }
            });
        }
        var ended = new CountDownLatch(1);
        try {
            assertThat(held.await(10, TimeUnit.SECONDS)).isTrue();
            subscriber.processEvent(message).doFinally(signal -> ended.countDown()).subscribe();

            // Twice abandonGrace of beats, all while every parallel() thread is held.
            var beats = (int) (2 * config.getRuns().getAbandonGrace().toMilliseconds()
                    / config.getRuns().getHeartbeatInterval().toMilliseconds());
            verify(store, timeout(10_000).atLeast(beats)).heartbeat(message);
            assertThat(ended.getCount()).isOne();
        } finally {
            release.countDown();
        }
        outcome.tryEmitValue(new TopicRunOutcome(message.runId(), TopicProject.RunStatus.FAILED,
                RunError.LLM_ERROR.getValue(), InferenceJson.MAPPER.createObjectNode()));

        assertThat(ended.await(10, TimeUnit.SECONDS)).isTrue();
        verify(store, never()).write(any());
        verify(store, never()).requeue(any());
    }

    @ParameterizedTest(name = "requeued {0}")
    @ValueSource(booleans = {true, false})
    @DisplayName("a pod that stops mid-run puts the run back to queued and publishes it again, so another pod runs "
            + "it without waiting for republishAfter; a run no longer running is not published again")
    void stopMidRunRequeues(boolean requeued) {
        var message = message(TopicProject.RunMode.DISCOVERY);
        when(runService.discover(message.runId(), message.projectId(), message.night(), message.windowTraces()))
                .thenReturn(Mono.never());
        when(store.requeue(message)).thenReturn(Mono.just(requeued));
        when(publisher.publish(message)).thenReturn(Mono.empty());
        var run = subscriber.processEvent(message).subscribe();
        verify(runService, timeout(10_000)).discover(message.runId(), message.projectId(), message.night(),
                message.windowTraces());

        // The pod's stop disposes the stream's subscription, and with it the run's.
        run.dispose();

        verify(store).requeue(message);
        verify(publisher, times(requeued ? 1 : 0)).publish(message);
        verify(store, never()).write(any());
    }

    @Test
    @DisplayName("a nightly update that ends saved sends its analytics event: ids, counts and the retired topics "
            + "summed over their reasons, and no field of trace text")
    void nightlyUpdateSendsRunFinished() {
        var message = message(TopicProject.RunMode.UPDATE);
        when(store.claimUpdate(eq(message), any())).thenReturn(Mono.just(NightClaim.CLAIMED));
        when(store.projectExists(message.projectId())).thenReturn(Mono.just(false));
        var stats = JsonUtils.createObjectNode().put("topics", 7).put("born", 2).put("other_share", 0.25)
                .put("topic_name", "SECRET");
        stats.putObject("retired").put("faded", 1).put("merged", 2);
        when(runService.nightlyUpdate(message.runId(), message.projectId(), message.night(),
                message.windowTraces())).thenReturn(Mono.just(
                        TopicRunOutcome.builder().runId(message.runId())
                                .status(TopicProject.RunStatus.SAVED).stats(stats).build()));

        subscriber.processEvent(message).block();

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, String>> properties = ArgumentCaptor.forClass(Map.class);
        verify(analyticsService).trackEvent(eq(TopicsAnalytics.RUN_FINISHED), properties.capture());
        assertThat(properties.getValue())
                .containsEntry("workspace_id", workspaceId)
                .containsEntry("project_id", message.projectId().toString())
                .containsEntry("run_id", message.runId().toString())
                .containsEntry("mode", "update")
                .containsEntry("status", "saved")
                .containsEntry("window_traces", String.valueOf(message.windowTraces()))
                .containsEntry("topics", "7")
                .containsEntry("born", "2")
                .containsEntry("other_share", "0.25")
                .containsEntry("retired", "3")
                .containsKey("duration_ms")
                .doesNotContainKeys("error_code", "topic_name");
    }

    private TopicsRunMessage message(TopicProject.RunMode mode) {
        return TopicsRunMessage.builder().runId(TopicsTestData.newId()).workspaceId(workspaceId)
                .projectId(TopicsTestData.newId()).mode(mode)
                .night(mode == TopicProject.RunMode.LABELS ? null : LocalDate.now(ZoneOffset.UTC).plusDays(1))
                .windowTraces(mode == TopicProject.RunMode.LABELS ? 0 : RandomUtils.secure().randomLong(1, 1_000))
                .build();
    }
}
