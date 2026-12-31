package com.comet.opik.api.resources.v1.jobs;

import com.comet.opik.api.Alert;
import com.comet.opik.api.AlertEventType;
import com.comet.opik.api.resources.utils.RedisContainerUtils;
import com.comet.opik.domain.AlertService;
import com.comet.opik.domain.TestIdGeneratorFactory;
import com.comet.opik.domain.alerts.AlertBucketService;
import com.comet.opik.domain.alerts.AlertWebhookSender;
import com.comet.opik.infrastructure.WebhookConfig;
import com.comet.opik.infrastructure.redis.LockServiceTestUtils;
import com.comet.opik.utils.JsonUtils;
import com.redis.testcontainers.RedisContainer;
import io.dropwizard.util.Duration;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.redisson.Redisson;
import org.redisson.api.RedissonClient;
import org.redisson.codec.JsonJacksonCodec;
import org.redisson.config.Config;
import reactor.core.publisher.Mono;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@DisplayName("AlertJob Tests")
class AlertJobTest {

    private static final RedisContainer REDIS = RedisContainerUtils.newRedisContainer();
    private static final String INDEX_KEY = "opik:alert_events_index";

    private static final String WORKSPACE_ID = "workspace-id";
    private static final String WORKSPACE_NAME = "workspace-name";
    private static final Duration WINDOW_SIZE = Duration.milliseconds(200);

    private record Sent(List<String> eventIds, String triggerKey) {
    }

    private static RedissonClient redisson;

    private final UUID alertId = TestIdGeneratorFactory.create().generateId();
    private final List<Sent> sent = new CopyOnWriteArrayList<>();
    private AlertBucketService bucketService;
    private AlertJob alertJob;
    private Function<Sent, Mono<Void>> send;

    @BeforeAll
    static void setUpAll() {
        REDIS.start();
        var config = new Config();
        config.useSingleServer().setAddress(REDIS.getRedisURI());
        config.setCodec(new JsonJacksonCodec(JsonUtils.getMapper())); // Same as RedisConfig
        redisson = Redisson.create(config);
    }

    @AfterAll
    static void tearDownAll() {
        redisson.shutdown();
        REDIS.stop();
    }

    @BeforeEach
    void setUp() {
        redisson.getKeys().flushall();

        var debouncing = new WebhookConfig.DebouncingConfig();
        debouncing.setWindowSize(WINDOW_SIZE);
        debouncing.setBucketTtl(Duration.minutes(1));
        var webhookConfig = new WebhookConfig();
        webhookConfig.setDebouncing(debouncing);
        bucketService = new AlertBucketService(redisson.reactive(), webhookConfig);

        var alert = mock(Alert.class);
        var alertService = mock(AlertService.class);
        when(alertService.getByIdAndWorkspace(alertId, WORKSPACE_ID)).thenReturn(alert);
        var sender = mock(AlertWebhookSender.class);
        // The events and the time differ per webhook, so the answer checks them
        when(sender.createAndSendWebhook(eq(alert), eq(WORKSPACE_ID), eq(WORKSPACE_NAME),
                eq(AlertEventType.TRACE_ERRORS), anyList(), anyList(), anyList(), anyString(), any(Instant.class)))
                .thenAnswer(invocation -> {
                    List<String> eventIds = List.copyOf(invocation.<List<String>>getArgument(4));
                    Instant triggeredAt = invocation.getArgument(8);
                    assertThat(invocation.<List<String>>getArgument(5))
                            .isEqualTo(eventIds.stream().map("payload-%s"::formatted).toList());
                    assertThat(invocation.<List<String>>getArgument(6))
                            .isEqualTo(eventIds.stream().map("user-%s"::formatted).toList());
                    assertThat(invocation.<String>getArgument(7)).isEqualTo("%s:%s:%d".formatted(alertId,
                            AlertEventType.TRACE_ERRORS.getValue(),
                            triggeredAt.toEpochMilli() - WINDOW_SIZE.toMilliseconds()));

                    var webhook = new Sent(eventIds, invocation.getArgument(7));
                    return send.apply(webhook).then(Mono.fromRunnable(() -> sent.add(webhook)));
                });
        alertJob = new AlertJob(bucketService, alertService, webhookConfig,
                LockServiceTestUtils.newLockService(redisson), sender);
    }

    @Test
    @DisplayName("When an event arrives while the bucket is sent, then should send it in the next webhook")
    void whenEventArrivesDuringSend__shouldSendItNext() {
        send = webhook -> webhook.eventIds().contains("event-1") ? add("event-2") : Mono.empty();
        add("event-1").block();

        runUntilIndexIsEmpty();

        assertThat(sent).extracting(Sent::eventIds).containsExactly(List.of("event-1"), List.of("event-2"));
        assertThat(sent).extracting(Sent::triggerKey).doesNotHaveDuplicates();
    }

    @Test
    @DisplayName("When sending fails, then should send all events again with the same trigger key")
    void whenSendFails__shouldRetryAllEvents() {
        var attempts = new CopyOnWriteArrayList<Sent>();
        send = webhook -> {
            attempts.add(webhook);
            return attempts.size() == 1
                    ? add("event-2").then(Mono.error(new IllegalStateException("send failed")))
                    : Mono.empty();
        };
        add("event-1").block();

        runUntilIndexIsEmpty();

        assertThat(sent).extracting(Sent::eventIds).containsExactly(List.of("event-1", "event-2"));
        assertThat(attempts).extracting(Sent::triggerKey).hasSize(2).containsOnly(sent.getFirst().triggerKey());
    }

    @Test
    @DisplayName("When a bucket expired, then should remove it from the index")
    void whenBucketExpired__shouldRemoveItFromIndex() {
        add("event-1").block();
        redisson.getKeys().deleteByPattern("opik:alert_events:*");

        runUntilIndexIsEmpty();

        assertThat(sent).isEmpty();
    }

    private Mono<Void> add(String eventId) {
        return bucketService.addEventToBucket(alertId, WORKSPACE_ID, WORKSPACE_NAME, AlertEventType.TRACE_ERRORS,
                eventId, "payload-" + eventId, "user-" + eventId);
    }

    private void runUntilIndexIsEmpty() {
        Awaitility.await().pollInterval(java.time.Duration.ofMillis(100)).untilAsserted(() -> {
            alertJob.doJob(null);
            assertThat(redisson.getScoredSortedSet(INDEX_KEY).isEmpty()).isTrue();
        });
    }
}
