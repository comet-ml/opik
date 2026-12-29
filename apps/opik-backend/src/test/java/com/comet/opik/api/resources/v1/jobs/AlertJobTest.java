package com.comet.opik.api.resources.v1.jobs;

import com.comet.opik.api.Alert;
import com.comet.opik.api.AlertEventType;
import com.comet.opik.api.resources.utils.RedisContainerUtils;
import com.comet.opik.domain.AlertService;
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

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@DisplayName("AlertJob Tests")
class AlertJobTest {

    private static final RedisContainer REDIS = RedisContainerUtils.newRedisContainer();
    private static final String INDEX_KEY = "opik:alert_events_index";

    private record Sent(List<String> eventIds, String triggerKey) {
    }

    private static RedissonClient redisson;

    private final UUID alertId = UUID.randomUUID();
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
        debouncing.setWindowSize(Duration.milliseconds(200));
        debouncing.setBucketTtl(Duration.minutes(1));
        var webhookConfig = new WebhookConfig();
        webhookConfig.setDebouncing(debouncing);
        bucketService = new AlertBucketService(redisson.reactive(), webhookConfig);

        var alertService = mock(AlertService.class);
        when(alertService.getByIdAndWorkspace(any(), any())).thenReturn(mock(Alert.class));
        var sender = mock(AlertWebhookSender.class);
        when(sender.createAndSendWebhook(any(), any(), any(), any(), any(), any(), any(), any(), any()))
                .thenAnswer(invocation -> {
                    var webhook = new Sent(new ArrayList<>(invocation.<List<String>>getArgument(4)),
                            invocation.getArgument(7));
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
        return bucketService.addEventToBucket(alertId, "workspace-id", "workspace-name", AlertEventType.TRACE_ERRORS,
                eventId, eventId, eventId);
    }

    private void runUntilIndexIsEmpty() {
        Awaitility.await().pollInterval(java.time.Duration.ofMillis(100)).untilAsserted(() -> {
            alertJob.doJob(null);
            assertThat(redisson.getScoredSortedSet(INDEX_KEY).isEmpty()).isTrue();
        });
    }
}
