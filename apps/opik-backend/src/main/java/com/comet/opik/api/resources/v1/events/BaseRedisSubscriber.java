package com.comet.opik.api.resources.v1.events;

import com.comet.opik.api.events.RedisSubscriberMessage;
import com.comet.opik.domain.llm.ProviderFailures;
import com.comet.opik.infrastructure.StreamConfiguration;
import com.comet.opik.infrastructure.auth.RequestContext;
import com.comet.opik.infrastructure.metrics.ErrorMetricsResolver;
import com.comet.opik.infrastructure.redis.UndecodablePayloadException;
import com.comet.opik.infrastructure.redis.UndecodableStreamMessage;
import com.comet.opik.utils.HttpStatusRetryability;
import io.dropwizard.lifecycle.Managed;
import io.opentelemetry.api.GlobalOpenTelemetry;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.metrics.DoubleGauge;
import io.opentelemetry.api.metrics.LongCounter;
import io.opentelemetry.api.metrics.LongHistogram;
import io.opentelemetry.api.metrics.Meter;
import jakarta.ws.rs.ClientErrorException;
import lombok.Builder;
import lombok.Getter;
import lombok.NonNull;
import org.apache.commons.collections4.CollectionUtils;
import org.apache.commons.lang3.StringUtils;
import org.redisson.api.RStreamReactive;
import org.redisson.api.RedissonReactiveClient;
import org.redisson.api.options.PlainOptions;
import org.redisson.api.stream.AutoClaimResult;
import org.redisson.api.stream.PendingEntry;
import org.redisson.api.stream.StreamCreateGroupArgs;
import org.redisson.api.stream.StreamMessageId;
import org.redisson.api.stream.StreamPendingRangeArgs;
import org.redisson.api.stream.StreamReadGroupArgs;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import reactor.core.Disposable;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Scheduler;
import reactor.core.scheduler.Schedulers;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Stream;

/**
 * This is the Base Redis Subscriber, for all particular implementations to extend. It listens to a Redis stream.
 * Extending classes must provide a particular implementation for the processEvent method.
 * This class implements the Managed interface to be able to start and stop the stream connected to the
 * application lifecycle.
 */
public abstract class BaseRedisSubscriber<M> implements Managed {

    private static final String BUSYGROUP = "BUSYGROUP";
    private static final String NOGROUP = "NOGROUP";

    /**
     * Exception types that mean the code has a bug, so retrying would just rerun the bug. Checked via
     * {@code instanceof} in {@link #isRetryableException(Throwable)}, so subclasses are covered too.
     *
     * <p>{@code ClientErrorException} used to be listed here and no longer is. It is a transport type, not a
     * bug signal, and matching it by class made the whole 4xx family permanent — including 408, 425 and 429,
     * which are transient by definition. It is now classified by the status it carries; see
     * {@link #isRetryableException(Throwable)}.
     */
    private static final Set<Class<? extends RuntimeException>> NON_RETRYABLE_EXCEPTIONS = Set.of(
            ArithmeticException.class,
            ClassCastException.class,
            IllegalArgumentException.class,
            IllegalStateException.class,
            IndexOutOfBoundsException.class,
            NullPointerException.class,
            UnsupportedOperationException.class);

    /**
     * Enough for 2-3 concurrent Redis operations (read, ack, remove etc.) per subscriber
     */
    private static final int CONSUMER_SCHEDULER_THREAD_CAP_SIZE = 4;

    /**
     * Small queue, backpressure handled upstream
     */
    private static final int CONSUMER_SCHEDULER_QUEUED_TASK_CAP = 100;

    /**
     * Same TTL as Reactor bounded elastic scheduler default, but inner constant is not exposed.
     */
    private static final int BOUNDED_ELASTIC_SCHEDULER_TTL_SECONDS = 60;

    /**
     * Logger for the actual subclass, in order to have the correct class name in the logs.
     */
    private final Logger log = LoggerFactory.getLogger(getClass());

    private final AtomicLong readCount = new AtomicLong();

    private final StreamConfiguration config;
    private final RedissonReactiveClient redisson;

    private final String payloadField;

    @Getter
    private final String consumerId;

    /**
     * Stream key this subscriber consumes. Exposed so the orphaned-consumer reaper job can enumerate the
     * streams to clean without a keyspace scan; it then discovers each stream's groups via {@code XINFO GROUPS}.
     */
    @Getter
    private final String streamName;

    protected final Meter meter;
    private final LongHistogram messageProcessingTime;
    private final LongHistogram messageQueueDelay;
    private final LongCounter messageProcessingErrors;
    private final LongCounter undecodableMessages;
    private final LongCounter backpressureDropCounter;
    private final LongCounter claimErrors;
    private final LongHistogram claimTime;
    private final DoubleGauge claimSize;
    private final LongCounter readErrors;
    private final LongHistogram readTime;
    private final DoubleGauge readSize;
    private final LongCounter ackAndRemoveErrors;
    private final LongHistogram ackAndRemoveProcessingTime;
    private final LongCounter listPendingErrors;
    private final LongHistogram listPendingTime;
    private final LongCounter unexpectedErrors;

    /**
     * Resume point for the next {@code XAUTOCLAIM} scan.
     *
     * <p>Redis caps each {@code XAUTOCLAIM} at {@code COUNT * 10} PEL entries <em>examined</em> (not
     * claimed), so with the default {@code consumerBatchSize} of 10 a single call only ever inspects the
     * first 100 entries of the pending list. Restarting every scan at {@link StreamMessageId#MIN} —
     * which this class used to do, discarding the cursor Redis hands back — means anything past that
     * first window is never examined at all: a backlog above ~100 entries develops a permanently
     * unreachable tail, whatever the retry or decode behaviour further down. Carrying the returned
     * cursor forward walks the whole PEL instead, a window at a time.
     *
     * <p>Redis returns {@code 0-0} once a pass has covered the entire pending list; that resets this
     * back to {@link StreamMessageId#MIN} so the next pass starts over from the oldest entry, keeping
     * the oldest-first bias the original code intended.
     *
     * <p>Volatile rather than synchronized: {@code concatMap} in {@link #setupStreamListener()} already
     * serializes claim calls, so this is only ever written by one claim at a time; volatile just
     * publishes that write to whichever scheduler thread runs the next one.
     */
    private volatile StreamMessageId claimCursor = StreamMessageId.MIN;

    private volatile RStreamReactive<String, M> stream;
    private volatile Disposable streamSubscription;
    private volatile Scheduler timerScheduler;
    private volatile Scheduler consumerScheduler;
    private volatile Scheduler workersScheduler;

    protected BaseRedisSubscriber(
            @NonNull StreamConfiguration config,
            @NonNull RedissonReactiveClient redisson,
            @NonNull String payloadField,
            @NonNull String metricNamespace,
            @NonNull String metricsBaseName) {
        this.config = config;
        this.redisson = redisson;

        this.payloadField = payloadField;
        this.streamName = config.getStreamName();

        this.consumerId = "consumer-%s-%s".formatted(this.config.getConsumerGroupName(), UUID.randomUUID());

        this.meter = GlobalOpenTelemetry.getMeter(metricNamespace);
        this.messageProcessingTime = meter
                .histogramBuilder("%s_%s_processing_time".formatted(metricNamespace, metricsBaseName))
                .setDescription("Time taken to process a message")
                .setUnit("ms")
                .ofLongs()
                .build();
        this.messageQueueDelay = meter
                .histogramBuilder("%s_%s_queue_delay".formatted(metricNamespace, metricsBaseName))
                .setDescription("Delay between message insertion in Redis and processing end")
                .setUnit("ms")
                .ofLongs()
                .build();
        this.messageProcessingErrors = meter
                .counterBuilder("%s_%s_processing_errors".formatted(metricNamespace, metricsBaseName))
                .setDescription("Errors when processing messages")
                .build();
        this.undecodableMessages = meter
                .counterBuilder("%s_%s_undecodable_messages_total".formatted(metricNamespace, metricsBaseName))
                .setDescription("Stream entries whose payload could not be decoded, counted at detection. "
                        + "Deliberately not a drop count: the failure is retryable, so one entry is counted once "
                        + "per delivery until maxRetries retires it, and a pod that decodes it on a later claim "
                        + "never contributes a drop at all. Alert on a sustained increase, which means entries are "
                        + "cycling; the removal itself is logged by handleMaxRetriesReached.")
                .build();
        this.backpressureDropCounter = meter
                .counterBuilder("%s_%s_backpressure_drops_total".formatted(metricNamespace, metricsBaseName))
                .setDescription("Total number of events dropped due to backpressure")
                .build();
        this.claimErrors = meter
                .counterBuilder("%s_%s_claim_errors".formatted(metricNamespace, metricsBaseName))
                .setDescription("Errors when auto claiming from Redis stream")
                .build();
        this.claimTime = meter
                .histogramBuilder("%s_%s_claim_time".formatted(metricNamespace, metricsBaseName))
                .setDescription("Time taken for Redis auto claim call")
                .setUnit("ms")
                .ofLongs()
                .build();
        this.claimSize = meter
                .gaugeBuilder("%s_%s_claim_size".formatted(metricNamespace, metricsBaseName))
                .setDescription("Number of pending messages claimed by Redis auto claim call")
                .build();
        this.readErrors = meter
                .counterBuilder("%s_%s_read_errors".formatted(metricNamespace, metricsBaseName))
                .setDescription("Errors when reading from Redis stream")
                .build();
        this.readTime = meter
                .histogramBuilder("%s_%s_read_time".formatted(metricNamespace, metricsBaseName))
                .setDescription("Time taken for Redis read group calls")
                .setUnit("ms")
                .ofLongs()
                .build();
        this.readSize = meter
                .gaugeBuilder("%s_%s_read_size".formatted(metricNamespace, metricsBaseName))
                .setDescription("Number of messages returned by Redis group read calls")
                .build();
        this.ackAndRemoveErrors = meter
                .counterBuilder("%s_%s_ack_and_remove_errors".formatted(metricNamespace, metricsBaseName))
                .setDescription("Errors when acknowledging and removing from Redis stream")
                .build();
        this.ackAndRemoveProcessingTime = meter
                .histogramBuilder("%s_%s_ack_and_remove_time".formatted(metricNamespace, metricsBaseName))
                .setDescription("Time taken for Redis ack and remove calls")
                .setUnit("ms")
                .ofLongs()
                .build();
        this.listPendingErrors = meter
                .counterBuilder("%s_%s_list_pending_errors".formatted(metricNamespace, metricsBaseName))
                .setDescription("Errors when listing pending messages from Redis stream")
                .build();
        this.listPendingTime = meter
                .histogramBuilder("%s_%s_list_pending_time".formatted(metricNamespace, metricsBaseName))
                .setDescription("Time taken for Redis list pending calls")
                .setUnit("ms")
                .ofLongs()
                .build();
        this.unexpectedErrors = meter
                .counterBuilder("%s_%s_unexpected_errors".formatted(metricNamespace, metricsBaseName))
                .setDescription("Unexpected errors caught")
                .build();
    }

    @Override
    public void start() {
        if (consumerScheduler == null) {
            consumerScheduler = Schedulers.newBoundedElastic(
                    CONSUMER_SCHEDULER_THREAD_CAP_SIZE,
                    CONSUMER_SCHEDULER_QUEUED_TASK_CAP,
                    "redis-subscriber-consumer-scheduler-%s-%s".formatted(
                            config.getConsumerGroupName(), config.getStreamName()),
                    BOUNDED_ELASTIC_SCHEDULER_TTL_SECONDS,
                    true);
        }
        if (stream == null) {
            // This particular subscriber implementation only consumes the respective Redis stream
            var plainOptions = PlainOptions.name(config.getStreamName())
                    // TODO investigate timeout, retryAttempts and retryDelay configuration here or at Redisson client level
                    .codec(config.getCodec());
            stream = redisson.getStream(plainOptions);
            enforceConsumerGroup();
        }
        if (timerScheduler == null) {
            timerScheduler = Schedulers.newSingle(
                    "redis-subscriber-timer-scheduler-%s-%s".formatted(
                            config.getConsumerGroupName(), config.getStreamName()),
                    true);
        }
        if (workersScheduler == null) {
            workersScheduler = Schedulers.newBoundedElastic(
                    config.getConsumerBatchSize() * 2, // Double the expected parallelism
                    config.getConsumerBatchSize() * 100, // Enqueue up to 100 tasks per expected parallelism
                    "redis-subscriber-workers-scheduler-%s-%s".formatted(
                            config.getConsumerGroupName(), config.getStreamName()),
                    BOUNDED_ELASTIC_SCHEDULER_TTL_SECONDS,
                    true);
        }
        if (streamSubscription == null) {
            streamSubscription = setupStreamListener();
        }
        log.info(
                "Consumer started successfully with configuration: streamName='{}', consumerGroupName='{}', consumerBatchSize='{}', poolingInterval='{}', longPollingDuration='{}', claimIntervalRatio='{}', pendingMessageDuration='{}', maxRetries='{}'",
                config.getStreamName(),
                config.getConsumerGroupName(),
                config.getConsumerBatchSize(),
                config.getPoolingInterval().toJavaDuration(),
                config.getLongPollingDuration().toJavaDuration(),
                config.getClaimIntervalRatio(),
                config.getPendingMessageDuration().toJavaDuration(),
                config.getMaxRetries());
    }

    @Override
    public void stop() {
        if (streamSubscription != null && !streamSubscription.isDisposed()) {
            streamSubscription.dispose();
        }
        if (timerScheduler != null && !timerScheduler.isDisposed()) {
            timerScheduler.dispose();
        }
        if (workersScheduler != null && !workersScheduler.isDisposed()) {
            workersScheduler.dispose();
        }
        if (stream != null && consumerScheduler != null && !consumerScheduler.isDisposed()) {
            removeConsumer();
            log.info(
                    "Consumer stopped successfully, streamName='{}', consumerGroupName='{}'",
                    config.getStreamName(),
                    config.getConsumerGroupName());
        }
        if (consumerScheduler != null && !consumerScheduler.isDisposed()) {
            consumerScheduler.dispose();
        }
    }

    /**
     * Removes the consumer from the Redis consumer group during stop and does not propagate errors.
     */
    private void removeConsumer() {
        try {
            stream.removeConsumer(config.getConsumerGroupName(), consumerId)
                    .subscribeOn(consumerScheduler)
                    .doOnSuccess(pendingMessages -> {
                        pendingMessages = Objects.requireNonNullElse(pendingMessages, 0L);
                        log.info("Removed consumer '{}', from group '{}', pendingMessages '{}'",
                                consumerId, config.getConsumerGroupName(), pendingMessages);
                    })
                    .onErrorResume(throwable -> {
                        log.warn("Failed to remove consumer '{}', group '{}'",
                                consumerId, config.getConsumerGroupName(), throwable);
                        return Mono.empty();
                    })
                    .block(config.getLongPollingDuration().toJavaDuration());
        } catch (RuntimeException exception) {
            log.warn("Exception while removing consumer '{}' from group '{}'",
                    consumerId, config.getConsumerGroupName(), exception);
        }
    }

    /**
     * Ensures the stream and consumer group exist.
     * Propagates errors except BUSYGROUP and makes start fail in that case.
     */
    private void enforceConsumerGroup() {
        createConsumerGroup()
                .block(config.getLongPollingDuration().toJavaDuration());
    }

    private Mono<Void> createConsumerGroup() {
        var streamCreateGroupArgs = StreamCreateGroupArgs
                .name(config.getConsumerGroupName())
                .makeStream();
        return stream.createGroup(streamCreateGroupArgs)
                .subscribeOn(consumerScheduler)
                .onErrorResume(throwable -> {
                    if (Objects.toString(throwable.getMessage(), "").contains(BUSYGROUP)) {
                        log.info("Consumer group already exists, name '{}', stream '{}'",
                                config.getConsumerGroupName(), config.getStreamName());
                        return Mono.empty();
                    }
                    log.error("Failed to create consumer group '{}' for stream '{}'",
                            config.getConsumerGroupName(), config.getStreamName(), throwable);
                    return Mono.error(throwable);
                });
    }

    private Disposable setupStreamListener() {
        // The timerScheduler isolates interval
        return Flux.interval(config.getPoolingInterval().toJavaDuration(), timerScheduler)
                .onBackpressureDrop(i -> {
                    backpressureDropCounter.add(1);
                    // Backpressure should be a common thing due to long polling, better to log at debug level
                    log.debug(
                            "Backpressure drop detected: Unable to keep up with polling intervals. Polling interval tick dropped (sequence number: '{}').",
                            i);
                })
                // ConcatMap ensures one readGroup/autoClaim at a time
                .concatMap(i -> {
                    // Using our own counter to track real reads as ticks (i) might be dropped on backpressure
                    if (readCount.incrementAndGet() % config.getClaimIntervalRatio() == 0) {
                        return claimPendingMessages();
                    } else {
                        return readMessages();
                    }
                })
                .flatMapIterable(Map::entrySet)
                // Concurrency for processing messages
                .flatMap(this::processMessage, config.getConsumerBatchSize())
                // batch by time/size, then split outcomes
                .bufferTimeout(config.getConsumerBatchSize(), config.getPoolingInterval().toJavaDuration().dividedBy(3))
                .filter(CollectionUtils::isNotEmpty)
                .flatMap(this::postProcessSuccessMessages)
                .flatMap(this::postProcessFailureMessages)
                // Unexpected errors handling: interval is dropped, but processing continues
                .onErrorContinue((throwable, object) -> {
                    unexpectedErrors.add(1, Attributes.of(
                            ErrorMetricsResolver.ERROR_TYPE_KEY, ErrorMetricsResolver.errorType(throwable)));
                    log.error("Unexpected error processing message from Redis stream '{}'", object, throwable);
                })
                .name("redis-subscriber")
                .tag("stream", config.getStreamName())
                .tag("consumer-group", config.getConsumerGroupName())
                .subscribe();
    }

    private Mono<Map<StreamMessageId, Map<String, M>>> claimPendingMessages() {
        var startMillis = System.currentTimeMillis();
        return stream.autoClaim(config.getConsumerGroupName(),
                consumerId,
                config.getPendingMessageDuration().toJavaDuration().toMillis(),
                TimeUnit.MILLISECONDS,
                claimCursor, // Resume where the previous scan stopped; see claimCursor
                config.getConsumerBatchSize())
                .subscribeOn(consumerScheduler)
                .filter(Objects::nonNull)
                .map(this::advanceCursorAndExtractMessages)
                .filter(Objects::nonNull)
                .doOnSuccess(claimedMessages -> {
                    claimedMessages = Objects.requireNonNullElse(claimedMessages, Map.of());
                    claimSize.set(claimedMessages.size());
                    log.debug("Successfully auto claimed from stream, size '{}'", claimedMessages.size());
                })
                .onErrorResume(throwable -> {
                    claimErrors.add(1);
                    log.error("Error claiming pending messages", throwable);
                    // A failed scan leaves the cursor where it was, so the next attempt retries the same
                    // window rather than skipping it. The NOGROUP case is different, but recoverFromNoGroup
                    // resets the cursor itself so both it and the read path get the same treatment.
                    if (isNoGroupError(throwable)) {
                        return recoverFromNoGroup();
                    }
                    return Mono.just(Map.of());
                })
                .doFinally(signalType -> claimTime.record(System.currentTimeMillis() - startMillis));
    }

    /**
     * Advances {@link #claimCursor} to where Redis says the next scan should resume, then returns the
     * batch this scan actually claimed.
     *
     * <p>A {@code null} or {@code 0-0} next-id means the pass reached the end of the pending list, so the
     * cursor goes back to {@link StreamMessageId#MIN} and the following pass starts from the oldest entry
     * again.
     */
    private Map<StreamMessageId, Map<String, M>> advanceCursorAndExtractMessages(AutoClaimResult<String, M> result) {
        claimCursor = nextCursor(result.getNextId());
        return result.getMessages();
    }

    /**
     * The cursor to use for the next scan, given the next-id Redis returned.
     *
     * <p>Compared numerically rather than against {@link StreamMessageId#MIN} / {@link StreamMessageId#ALL}:
     * those are wire sentinels that serialize to {@code -} and {@code 0}, and neither is
     * {@code equals()} to the {@code StreamMessageId(0, 0)} that Redisson parses Redis's literal
     * {@code 0-0} end-of-pass reply into. Matching on the constants would therefore never fire, and the
     * scan would run off the end of the PEL and stay there instead of wrapping.
     */
    private static StreamMessageId nextCursor(StreamMessageId nextId) {
        if (nextId == null || (nextId.getId0() == 0 && nextId.getId1() == 0)) {
            return StreamMessageId.MIN;
        }
        return nextId;
    }

    private Mono<Map<StreamMessageId, Map<String, M>>> readMessages() {
        var startMillis = System.currentTimeMillis();
        var streamReadGroupArgs = StreamReadGroupArgs.neverDelivered()
                .count(config.getConsumerBatchSize())
                .timeout(config.getLongPollingDuration().toJavaDuration());
        return stream.readGroup(config.getConsumerGroupName(), consumerId, streamReadGroupArgs)
                .subscribeOn(consumerScheduler) // Isolates the Redis call
                .filter(Objects::nonNull)
                // doOnSuccess fires with null for empty Monos (e.g. long-poll timeout).
                // Defaulting to empty map to avoid NullPointerException, and for the gauge to reset to 0
                .doOnSuccess(messages -> {
                    messages = Objects.requireNonNullElse(messages, Map.of());
                    readSize.set(messages.size());
                    log.debug("Successfully read from stream, size '{}'", messages.size());
                })
                .onErrorResume(throwable -> {
                    readErrors.add(1);
                    log.error("Error reading from Redis stream", throwable);
                    if (isNoGroupError(throwable)) {
                        return recoverFromNoGroup();
                    }
                    return Mono.just(Map.of());
                })
                .doFinally(signalType -> readTime.record(System.currentTimeMillis() - startMillis));
    }

    private boolean isNoGroupError(Throwable throwable) {
        return Objects.toString(throwable.getMessage(), "").contains(NOGROUP);
    }

    private Mono<Map<StreamMessageId, Map<String, M>>> recoverFromNoGroup() {
        log.warn("Recreating not found consumer group '{}' for stream '{}'",
                config.getConsumerGroupName(), config.getStreamName());
        // The cursor indexes the OLD group's pending list, so it means nothing once the group is
        // recreated. Reset here rather than at the call sites: NOGROUP surfaces from both readMessages
        // and claimPendingMessages, and the read path is the likelier of the two to notice it first
        // (reads run on every tick that is not a claim tick).
        //
        // Leaving it stale is not self-correcting on a busy stream. A scan starting above the recreated
        // PEL's entries only wraps once it exhausts the list, and entries arriving after the stale
        // position keep giving it work at the high end -- so the wrap can be deferred indefinitely while
        // the oldest entries, the ones this scan exists to reach, are never examined.
        claimCursor = StreamMessageId.MIN;
        return createConsumerGroup()
                .onErrorResume(throwable -> {
                    log.error("Failed to recreate consumer group '{}' for stream '{}'",
                            config.getConsumerGroupName(), config.getStreamName(), throwable);
                    return Mono.empty();
                })
                .thenReturn(Map.of());
    }

    private Mono<ProcessingResult> processMessage(Map.Entry<StreamMessageId, Map<String, M>> entry) {
        var messageId = entry.getKey();
        log.info("Message received with messageId '{}'", messageId);
        M message;
        try {
            message = Optional.ofNullable(entry.getValue())
                    .map(valueMap -> valueMap.get(payloadField))
                    .orElse(null);
        } catch (ClassCastException classCastException) {
            // Fix for OPIK-5647: received Collections.emptyList() as the entry value for empty/malformed stream
            // entries, which the generic Map<String, M> type erasure hides at compile time.
            // ClassCastException is already in NON_RETRYABLE_EXCEPTIONS,
            // so the failure path will ack and remove the message without retry.
            // Not logging here — postProcessFailureMessages logs non-retryable errors with full context.
            return Mono.just(ProcessingResult.builder()
                    .messageId(messageId)
                    .status(MessageStatus.FAILURE)
                    .error(classCastException)
                    .context(MessageContext.UNKNOWN)
                    .build());
        }
        // A payload the codec could not decode. It arrives as a sentinel rather than an exception
        // precisely so this point is reachable at all -- the throw used to happen inside Redisson, below
        // here and before any messageId existed, which is why such an entry could never be acked or
        // removed and wedged the stream permanently (OPIK-8164). Healthy entries claimed in the same
        // batch are no longer stranded by it. Retire it through maxRetries rather than deleting it now:
        // see UndecodablePayloadException for why first-delivery deletion would discard recoverable data.
        if (message instanceof UndecodableStreamMessage undecodable) {
            recordUndecodable(messageId, undecodable.cause(), null);
            // Warn, not error: on its own this is one delivery of one entry, and the retryable path may
            // still decode it on another pod. handleMaxRetriesReached logs at error when it is finally
            // removed, which is the event worth waking someone for.
            log.warn("Undecodable message: messageId '{}', stream '{}', encodedBytes '{}'",
                    messageId, config.getStreamName(), undecodable.encodedBytes(), undecodable.cause());
            return Mono.just(ProcessingResult.builder()
                    .messageId(messageId)
                    .status(MessageStatus.FAILURE)
                    // Retryable on purpose: "this pod cannot decode it" is not "nobody can". maxRetries
                    // bounds the cycling, so it still terminates. See UndecodablePayloadException.
                    .error(new UndecodablePayloadException(
                            "Undecodable stream field of %d encoded bytes".formatted(undecodable.encodedBytes()),
                            undecodable.cause()))
                    .context(MessageContext.UNKNOWN)
                    .build());
        }
        // Nothing under the expected field. Two different causes hide behind the same symptom, and they
        // deserve opposite treatment, so tell them apart by looking for a sentinel among the KEYS:
        //   - the field name itself failed to decode (LZ4/Kryo on this codec), so the lookup missed. That
        //     can be version skew between pods, so it is retryable -- and the key sentinel carries the
        //     cause, which would otherwise be lost entirely since nothing else inspects key objects.
        //   - the entry genuinely carries no such field. No pod can invent it, so retrying only delays
        //     the inevitable; keep the pre-existing non-retryable, remove-on-first-delivery behaviour
        //     (it used to arrive as a NullPointerException out of processEvent).
        if (message == null) {
            var keyFailure = undecodableKeyCause(entry.getValue());
            if (keyFailure != null) {
                recordUndecodable(messageId, keyFailure, "undecodable_field_name");
                log.warn("Message field name could not be decoded, payload unreachable: messageId '{}', "
                        + "stream '{}'", messageId, config.getStreamName(), keyFailure);
                return Mono.just(ProcessingResult.builder()
                        .messageId(messageId)
                        .status(MessageStatus.FAILURE)
                        .error(new UndecodablePayloadException(
                                "Field name could not be decoded, no payload under '%s'"
                                        .formatted(payloadField),
                                keyFailure))
                        .context(MessageContext.UNKNOWN)
                        .build());
            }
            // Deliberately NOT on *_undecodable_messages_total: nothing failed to decode here, and
            // mixing a deterministic malformed entry into that counter would make a decoder alert fire
            // on it. messageProcessingErrors already counts it via postProcessFailureMessages.
            recordQueueDelay(messageId);
            log.warn("Message has no payload under field '{}': messageId '{}', stream '{}'",
                    payloadField, messageId, config.getStreamName());
            return Mono.just(ProcessingResult.builder()
                    .messageId(messageId)
                    .status(MessageStatus.FAILURE)
                    // IllegalStateException is non-retryable: removed on first delivery, as before.
                    .error(new IllegalStateException(
                            "No payload under field '%s'".formatted(payloadField)))
                    .context(MessageContext.UNKNOWN)
                    .build());
        }
        var startMillis = System.currentTimeMillis();
        // Resolve the workspace/user once: the processing-time histogram is tagged with it for every
        // message that reaches processEvent (success or failure), and the failure path reuses it for
        // error attribution. The undecodable and no-payload branches above return before this -- they
        // have no decoded message to attribute -- and record queue delay themselves.
        var context = messageContext(message);
        var workspaceAttributes = Attributes.of(
                ErrorMetricsResolver.WORKSPACE_ID_KEY, context.workspaceId(),
                ErrorMetricsResolver.WORKSPACE_NAME_KEY, context.workspaceName());
        // Deferring as processEvent is out of our control, it might not return a cold Mono
        return Mono.defer(() -> processEvent(message, messageId))
                .subscribeOn(workersScheduler)
                .thenReturn(ProcessingResult.builder()
                        .messageId(messageId)
                        .status(MessageStatus.SUCCESS)
                        .build())
                .doOnSuccess(r -> log.info("Successfully processed message messageId '{}'", entry.getKey()))
                .onErrorResume(throwable -> Mono.just(ProcessingResult.builder()
                        .messageId(messageId)
                        .status(MessageStatus.FAILURE)
                        .error(throwable)
                        .context(context)
                        .message(message)
                        .build()))
                .doFinally(signalType -> {
                    messageProcessingTime.record(System.currentTimeMillis() - startMillis, workspaceAttributes);
                    recordQueueDelay(messageId);
                });
    }

    /**
     * Counts an entry that could not be decoded and keeps it visible in the queue-delay histogram.
     * <p>
     * The histogram matters more here than on the success path: a retryable undecodable entry is
     * delivered up to {@code maxRetries} times, and its growing age is the signal that shows an entry
     * cycling in a growing PEL. Returning early without recording it would hide exactly the entries
     * worth noticing.
     *
     * @param cause     the decode failure, or {@code null} when there was simply no payload field
     * @param errorType overrides the {@code error_type} label; {@code null} derives it from {@code cause}
     */
    private void recordUndecodable(StreamMessageId messageId, Throwable cause, String errorType) {
        undecodableMessages.add(1, Attributes.of(
                ErrorMetricsResolver.ERROR_TYPE_KEY,
                errorType != null ? errorType : ErrorMetricsResolver.errorType(cause),
                ErrorMetricsResolver.STREAM_KEY, config.getStreamName()));
        recordQueueDelay(messageId);
    }

    /**
     * Keeps an entry that returns early visible in the queue-delay histogram. Its growing age is the
     * signal that shows an entry cycling in a growing PEL, so the paths most worth noticing must not be
     * the ones that skip it.
     */
    private void recordQueueDelay(StreamMessageId messageId) {
        extractTimeFromMessageId(messageId)
                .ifPresent(messageMillis -> messageQueueDelay.record(System.currentTimeMillis() - messageMillis));
    }

    /**
     * The decode failure behind an entry's field name, if the map-key decoder produced a sentinel.
     * <p>
     * Reached by inspecting the key objects, which nothing else does: a sentinel key cannot match
     * {@code payloadField}, so without this the cause would be discarded and a field-name failure would
     * be indistinguishable from an entry that never carried the field.
     */
    private static Throwable undecodableKeyCause(Map<?, ?> valueMap) {
        if (valueMap == null) {
            return null;
        }
        return valueMap.keySet().stream()
                .filter(UndecodableStreamMessage.class::isInstance)
                .map(key -> ((UndecodableStreamMessage) key).cause())
                .findFirst()
                .orElse(null);
    }

    private Mono<List<ProcessingResult>> postProcessSuccessMessages(List<ProcessingResult> processingResults) {
        var successIds = processingResults.stream()
                .filter(processingResult -> processingResult.status() == MessageStatus.SUCCESS)
                .map(ProcessingResult::messageId)
                .toList();
        return ackAndRemoveMessages(successIds)
                // Make sure to always propagate downstream the original processing results
                .thenReturn(processingResults);
    }

    private Mono<List<ProcessingResult>> postProcessFailureMessages(List<ProcessingResult> processingResults) {
        var failures = processingResults.stream()
                .filter(processingResult -> processingResult.status() == MessageStatus.FAILURE)
                .toList();
        if (failures.isEmpty()) {
            return Mono.just(processingResults);
        }

        failures.forEach(failure -> {
            var failureContext = failure.context() != null ? failure.context() : MessageContext.UNKNOWN;
            messageProcessingErrors.add(1, Attributes.builder()
                    .put(ErrorMetricsResolver.ERROR_TYPE_KEY, ErrorMetricsResolver.errorType(failure.error()))
                    .put(ErrorMetricsResolver.WORKSPACE_ID_KEY,
                            StringUtils.defaultIfBlank(failureContext.workspaceId(), ErrorMetricsResolver.UNKNOWN))
                    .put(ErrorMetricsResolver.WORKSPACE_NAME_KEY,
                            StringUtils.defaultIfBlank(failureContext.workspaceName(), ErrorMetricsResolver.UNKNOWN))
                    .put(ErrorMetricsResolver.USER_NAME_KEY,
                            StringUtils.defaultIfBlank(failureContext.userName(), ErrorMetricsResolver.UNKNOWN))
                    .build());
        });

        // Separate non-retryable failures first as no need to query delivery count, ack and remove all
        var nonRetryable = failures.stream()
                .filter(failure -> !isRetryableException(failure.error()))
                .map(failure -> {
                    ProviderFailures.refusalMessage(failure.error()).ifPresentOrElse(
                            // Opik's own answer, so its stack trace says nothing
                            reason -> log.warn("Refused messageId '{}', removing from stream, reason '{}'",
                                    failure.messageId(), reason),
                            () -> log.warn("Non-retryable error for messageId '{}', removing from stream",
                                    failure.messageId(), failure.error()));
                    return failure;
                })
                .toList();

        // Separate retryable, query delivery count, ack and remove all that reached max retries, retry if max not reached
        return Flux.fromIterable(failures)
                .filter(failure -> isRetryableException(failure.error()))
                .flatMap(failure -> getDeliveryCount(failure.messageId())
                        .map(deliveryCount -> failure.toBuilder()
                                .deliveryCount(deliveryCount)
                                .build())
                        // Left un-acked, but not reported as retrying, as the delivery count is unknown. Either the
                        // entry is no longer pending, retired by an overlapping delivery whose outcome a report would
                        // overwrite, or listing it failed, and then it's still pending and redelivered unreported.
                        .switchIfEmpty(Mono.fromRunnable(() -> log.warn(
                                "Not reporting a failed delivery as retrying, as its entry is no longer pending or listing it failed, messageId '{}'",
                                failure.messageId(), failure.error()))),
                        CONSUMER_SCHEDULER_THREAD_CAP_SIZE) // Parallelism for delivery count Redis queries
                .flatMap(failure -> maxRetriesReached(failure)
                        ? Mono.just(failure)
                        : notifyRetrying(failure).then(Mono.<ProcessingResult>empty()))
                .map(this::handleMaxRetriesReached)
                .collectList() // Emits an empty list if the sequence is empty
                .flatMap(maxRetries -> {
                    // Delete all non-retryable combined with max retries reached
                    var retired = Stream.concat(nonRetryable.stream(), maxRetries.stream()).toList();
                    return notifyRetired(retired)
                            .then(ackAndRemoveMessages(retired.stream().map(ProcessingResult::messageId).toList()));
                })
                .thenReturn(processingResults);
    }

    @SuppressWarnings("unchecked")
    private Mono<Void> notifyRetired(List<ProcessingResult> retired) {
        return Flux.fromIterable(retired)
                .filter(failure -> failure.message() != null)
                .flatMap(failure -> Mono.defer(
                        () -> onRetired((M) failure.message(), failure.messageId(), failure.error()))
                        .subscribeOn(workersScheduler)
                        .onErrorResume(throwable -> {
                            log.error("Failed to handle retired messageId '{}'", failure.messageId(), throwable);
                            return Mono.empty();
                        }))
                .then();
    }

    @SuppressWarnings("unchecked")
    private Mono<Void> notifyRetrying(ProcessingResult failure) {
        if (failure.message() == null) {
            return Mono.empty();
        }
        return Mono.defer(() -> onRetrying((M) failure.message(), failure.error(),
                Math.toIntExact(failure.deliveryCount()), config.getMaxRetries()))
                .subscribeOn(workersScheduler)
                .onErrorResume(throwable -> {
                    log.error("Failed to handle retrying messageId '{}'", failure.messageId(), throwable);
                    return Mono.empty();
                });
    }

    /**
     * Runs after each failed delivery the stream will retry, so a subclass can show the failure before the retries
     * run out. Best effort: an error here is logged and the message is retried anyway.
     */
    protected Mono<Void> onRetrying(M message, Throwable error, int deliveryCount, int maxDeliveries) {
        return Mono.empty();
    }

    // Runs once, just before a message the stream gives up on is acked and removed, so a subclass can record
    // a terminal outcome for it. Best effort: an error here is logged and the message is removed anyway.
    protected Mono<Void> onRetired(M message, Throwable error) {
        return Mono.empty();
    }

    /**
     * The same, for a subscriber that keys what it records on the stream entry, as
     * {@link #processEvent(Object, StreamMessageId)} does.
     */
    protected Mono<Void> onRetired(M message, StreamMessageId messageId, Throwable error) {
        return onRetired(message, error);
    }

    private boolean maxRetriesReached(ProcessingResult failure) {
        // Filter out if max limit not reached, these are claimed and retried, so no ack and remove
        if (failure.deliveryCount() < config.getMaxRetries()) {
            log.warn("Retryable error for messageId '{}', deliveryCount '{}', will retry",
                    failure.messageId(), failure.deliveryCount(), failure.error());
            return false;
        }
        // Max retries reached, will ack and remove
        return true;
    }

    private ProcessingResult handleMaxRetriesReached(ProcessingResult maxRetriesFailure) {
        // TODO: Send to the dead letter queue (DLQ) for further analysis
        log.error("Max retries reached, removing from stream, messageId '{}'",
                maxRetriesFailure.messageId(), maxRetriesFailure.error());
        return maxRetriesFailure;
    }

    private Mono<Long> ackAndRemoveMessages(List<StreamMessageId> messageIds) {
        if (CollectionUtils.isEmpty(messageIds)) {
            return Mono.just(0L);
        }
        var idsArray = messageIds.toArray(StreamMessageId[]::new);
        var startMillis = System.currentTimeMillis();
        return stream.ack(config.getConsumerGroupName(), idsArray)
                .subscribeOn(consumerScheduler)
                // Only attempt to remove if ack was successful
                .then(stream.remove(idsArray)
                        .subscribeOn(consumerScheduler))
                .doOnSuccess(size -> {
                    size = Objects.requireNonNullElse(size, 0L);
                    log.debug("Successfully ack and remove from stream, size '{}'", size);
                })
                .onErrorResume(throwable -> {
                    // If ack and or remove fails, message will be automatically claimed and retried
                    ackAndRemoveErrors.add(1);
                    log.error("Error acknowledging or removing from Redis stream, size '{}'",
                            idsArray.length, throwable);
                    return Mono.just(0L);
                })
                .doFinally(sig -> ackAndRemoveProcessingTime.record(System.currentTimeMillis() - startMillis));
    }

    /**
     * Provide a particular implementation for processing the event.
     * <p>
     * Exception handling: see {@link #isRetryableException(Throwable)} for the full non-retryable classification.
     * Non-retryable exceptions are immediately removed from the stream.
     * All other exceptions are retried up to {@code maxRetries} times before being removed.
     * <p>
     * {@code message} is never {@code null}. An entry with nothing under the configured payload field,
     * or one whose field name itself failed to decode, is retired in {@link #processMessage} before
     * this method is ever called (OPIK-8192) — implementations do not need to guard against it, and
     * previously did not consistently: {@link com.comet.opik.api.resources.v1.events.OnlineScoringBaseScorer}
     * dereferences {@code message} unconditionally on the first line of its own {@code processEvent},
     * which a null used to reach as a live NullPointerException on {@code main}.
     * <p>
     * Deliberately <em>not</em> annotated {@code @NonNull}. Lombok injects its check at the start of a
     * method body, and an abstract method has none, so the annotation would generate nothing here;
     * parameter annotations are not inherited either, so it would give the implementations nothing.
     * The invariant is established at exactly one place — the guards in {@link #processMessage} — and
     * this contract is where it is recorded. Annotating the overrides instead would only add a check
     * for a condition the caller already excludes.
     *
     * @param message a Redis message, guaranteed non-null by {@link #processMessage}
     */
    protected abstract Mono<Void> processEvent(M message);

    /**
     * The same, for a subscriber that has to know which stream entry it is handling. The entry id is the only
     * thing that stays the same when Redis delivers an unacknowledged message again, so it is what a subscriber
     * keys on to make handling a message twice do no more than handling it once.
     *
     * @param messageId the stream entry id, identical across every delivery of the same message
     */
    protected Mono<Void> processEvent(M message, StreamMessageId messageId) {
        return processEvent(message);
    }

    /**
     * Redis Streams messageId are in the format <millisecondsTime>-<sequenceNumber>
     *
     * @param messageId a Redis Stream messageId
     * @return a timestamp extracted from the messageId
     */
    private Optional<Long> extractTimeFromMessageId(StreamMessageId messageId) {
        try {
            var millisStr = messageId.toString().replaceAll("-\\d+", "");
            return Optional.of(Long.parseLong(millisStr));
        } catch (RuntimeException exception) {
            log.warn("Failed to parse timestamp from message ID: '{}'", messageId, exception);
        }
        return Optional.empty();
    }

    /**
     * Whether the entry is worth redelivering. A {@link ClientErrorException} is decided from the status it
     * carries, so a 408/425/429 is retried and the rest of the 4xx family is retired on first delivery;
     * everything else is matched by class against {@link #NON_RETRYABLE_EXCEPTIONS}, whose members all mean
     * the code has a bug. Anything unrecognised is retryable, so an unknown failure is never silently lost.
     *
     * <p>Classifying by class alone is what forced {@code ChatCompletionService.scoreTrace} to report every
     * provider failure as a blanket 500: a truthful 429 would have been dropped here. With the status
     * consulted, that workaround is gone and the provider's real status is reported.
     */
    private boolean isRetryableException(Throwable exception) {
        if (exception instanceof ClientErrorException clientError) {
            return !HttpStatusRetryability.isPermanent(clientError.getResponse().getStatus());
        }
        return NON_RETRYABLE_EXCEPTIONS.stream()
                .noneMatch(nonRetryable -> nonRetryable.isInstance(exception));
    }

    /**
     * The delivery count indicates how many times a message has been delivered to consumers.
     * Uses {@link PendingEntry#getDeliveryCount()} which returns number of times that a given message was delivered.
     *
     * @param messageId the message ID to query
     * @return Mono with the delivery count, empty if the entry is not pending or the lookup failed
     */
    private Mono<Long> getDeliveryCount(StreamMessageId messageId) {
        return listPending(messageId)
                .map(PendingEntry::getDeliveryCount);
    }

    /**
     * Not a batch operation as only range queries are supported by the pending Redis API.
     * The number of messages in between the range can't be predicted, so the mandatory count arg can't be set in advance.
     * The alternative is iterating in batches, but could lead to very long waits if many messages are found within the range.
     * With all that in mind, queries per single message ID are a better approach.
     */
    private Mono<PendingEntry> listPending(StreamMessageId messageId) {
        var startMillis = System.currentTimeMillis();
        var streamPendingRangeArgs = StreamPendingRangeArgs.groupName(config.getConsumerGroupName())
                .startId(messageId)
                .endId(messageId)
                .count(1); // Supporting only listing by single message ID
        return stream.listPending(streamPendingRangeArgs)
                .subscribeOn(consumerScheduler)
                .filter(CollectionUtils::isNotEmpty)
                .map(List::getFirst) // Count is 1, so there would be only the first one
                .doOnNext(pendingEntry -> log.debug("Successfully list pending messageId '{}'", messageId))
                .onErrorResume(throwable -> {
                    listPendingErrors.add(1);
                    log.warn("Error listing pending messageId '{}'", messageId, throwable);
                    return Mono.empty();
                })
                .doFinally(signalType -> listPendingTime.record(System.currentTimeMillis() - startMillis));
    }

    @Builder(toBuilder = true)
    private record ProcessingResult(
            StreamMessageId messageId, MessageStatus status, Throwable error, long deliveryCount,
            MessageContext context, Object message) {
    }

    /**
     * Workspace/user a message belongs to, used to attribute error metrics. Mirrors the context
     * subclasses set into the Reactor context inside {@link #processEvent(Object)}.
     */
    @Builder
    protected record MessageContext(String workspaceId, String workspaceName, String userName) {
        static final MessageContext UNKNOWN = new MessageContext(ErrorMetricsResolver.UNKNOWN,
                ErrorMetricsResolver.UNKNOWN,
                ErrorMetricsResolver.UNKNOWN);
    }

    /**
     * Workspace/user a message belongs to, used to attribute the per-message metrics (the
     * {@code *_processing_time} histogram and {@code *_processing_errors_total}). Messages that implement
     * {@link RedisSubscriberMessage} (all production subscribers do) are attributed automatically, so a
     * subscriber rarely needs its own override; anything else (including {@code null}) falls back to
     * {@link MessageContext#UNKNOWN}. Blank values fall back to {@link ErrorMetricsResolver#UNKNOWN}
     * (id/user) or to the workspace id (name).
     */
    protected MessageContext messageContext(M message) {
        if (message instanceof RedisSubscriberMessage scoped) {
            // Normalize the id once so the name falls back to the same value (never blank/unknown mismatch).
            var workspaceId = StringUtils.defaultIfBlank(scoped.workspaceId(), ErrorMetricsResolver.UNKNOWN);
            return MessageContext.builder()
                    .workspaceId(workspaceId)
                    .workspaceName(StringUtils.defaultIfBlank(scoped.workspaceName(), workspaceId))
                    // System-initiated streams carry no user; attribute them to the system user here so the
                    // api-layer message marker needn't depend on the auth layer.
                    .userName(StringUtils.defaultIfBlank(scoped.userName(), RequestContext.SYSTEM_USER))
                    .build();
        }
        return MessageContext.UNKNOWN;
    }

    private enum MessageStatus {
        SUCCESS,
        FAILURE,
    }
}
