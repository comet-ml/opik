package com.comet.opik.domain;

import com.comet.opik.api.Project;
import com.comet.opik.api.SpanBatch;
import com.comet.opik.api.TraceBatch;
import com.comet.opik.domain.mapping.OpenTelemetryEventsMapper;
import com.comet.opik.domain.mapping.otel.GenAIMappingRules;
import com.comet.opik.infrastructure.JacksonConfig;
import com.comet.opik.infrastructure.OpenTelemetryConfig;
import com.comet.opik.infrastructure.auth.RequestContext;
import com.comet.opik.podam.PodamFactoryUtils;
import com.comet.opik.utils.JsonUtils;
import com.google.protobuf.ByteString;
import io.opentelemetry.proto.collector.trace.v1.ExportTraceServiceRequest;
import io.opentelemetry.proto.common.v1.AnyValue;
import io.opentelemetry.proto.common.v1.InstrumentationScope;
import io.opentelemetry.proto.common.v1.KeyValue;
import io.opentelemetry.proto.resource.v1.Resource;
import io.opentelemetry.proto.trace.v1.ResourceSpans;
import io.opentelemetry.proto.trace.v1.ScopeSpans;
import io.opentelemetry.proto.trace.v1.Span;
import org.apache.commons.codec.binary.Hex;
import org.apache.commons.lang3.RandomStringUtils;
import org.apache.commons.lang3.RandomUtils;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.redisson.api.BatchOptions;
import org.redisson.api.BatchResult;
import org.redisson.api.RBatch;
import org.redisson.api.RBucketAsync;
import org.redisson.api.RedissonClient;
import org.redisson.api.RedissonReactiveClient;
import org.redisson.client.RedisConnectionException;
import org.redisson.misc.CompletableFutureWrapper;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;
import uk.co.jemos.podam.api.PodamFactory;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Redis failure paths of {@link OpenTelemetryServiceImpl}, which a shared Redis container cannot produce without
 * breaking every other Redis user in the app. The happy path, including the trace-id mapping carried across two
 * batches, is covered by {@code OpenTelemetryResourceTest}.
 */
@ExtendWith(MockitoExtension.class)
class OpenTelemetryServiceUnitTest {

    private static final Duration TTL = Duration.ofMinutes(5);
    private static final long MAX_DOCUMENT_LENGTH = 1_048_576;

    private final PodamFactory podamFactory = PodamFactoryUtils.newPodamFactory();
    private final IdGenerator idGenerator = TestIdGeneratorFactory.create();

    @Mock
    private TraceService traceService;
    @Mock
    private SpanService spanService;
    @Mock
    private ProjectService projectService;
    @Mock
    private FeedbackScoreService feedbackScoreService;
    @Mock
    private RedissonReactiveClient redisson;
    @Mock
    private RedissonClient redissonClient;
    @Mock
    private RBatch lookupBatch;
    @Mock
    private RBatch storeBatch;
    @Mock
    private RBucketAsync<Object> lookupBucket;
    @Mock
    private RBucketAsync<Object> storeBucket;

    private OpenTelemetryServiceImpl service;
    private String projectName;
    private UUID projectId;
    private String workspaceId;
    private byte[] otelTraceId;
    private String redisKey;

    @BeforeEach
    void setUp() {
        projectName = RandomStringUtils.randomAlphanumeric(10);
        projectId = idGenerator.generateId();
        workspaceId = idGenerator.generateId().toString();
        otelTraceId = UUID.randomUUID().toString().getBytes();
        redisKey = "otelTraceId:%s:%s:%s".formatted(workspaceId, projectId,
                Base64.getEncoder().encodeToString(otelTraceId));

        var config = OpenTelemetryConfig.builder()
                .ttl(io.dropwizard.util.Duration.minutes(5))
                .insertRetries(3)
                .insertBackoff(io.dropwizard.util.Duration.milliseconds(10))
                .build();
        var jacksonConfig = JacksonConfig.builder().maxDocumentLength(MAX_DOCUMENT_LENGTH).build();
        service = new OpenTelemetryServiceImpl(config, jacksonConfig, traceService, spanService, projectService,
                feedbackScoreService, redisson, redissonClient);

        when(projectService.getOrCreate(projectName)).thenReturn(Mono.just(podamFactory.manufacturePojo(Project.class)
                .toBuilder().id(projectId).name(projectName).build()));
        when(redissonClient.createBatch(any(BatchOptions.class))).thenReturn(lookupBatch, storeBatch);
        doReturn(lookupBucket).when(lookupBatch).getBucket(redisKey);
        lenient().doReturn(storeBucket).when(storeBatch).getBucket(redisKey);
        lenient().when(traceService.getProjectIdsByTraceIds(any())).thenReturn(Mono.just(Map.of()));
        lenient().when(traceService.create(any(TraceBatch.class), any(ProjectIdName.class), anyMap()))
                .thenAnswer(invocation -> Mono.just((long) invocation.<TraceBatch>getArgument(0).traces().size()));
        lenient().when(spanService.create(any(SpanBatch.class), any(ProjectIdName.class)))
                .thenAnswer(invocation -> Mono.just((long) invocation.<SpanBatch>getArgument(0).spans().size()));
    }

    @Test
    void storesTheBatchWhenTheRedisLookupFails() {
        doReturn(new CompletableFutureWrapper<>(new RedisConnectionException("stale pool"))).when(lookupBatch)
                .executeAsync();
        var startMillis = System.currentTimeMillis() - 1_000;

        var traceId = assertBatchStoredWithAFreshTraceId(startMillis);

        verify(lookupBucket).getAndExpireAsync(TTL);
        // the mapping may still exist in Redis; overwriting it would split every later batch of the trace
        verify(storeBucket, never()).setAsync(any(), any(Duration.class));
        assertThat(traceId).isEqualTo(expectedOpikTraceIdAsUuid(startMillis));
    }

    @Test
    void storesTheBatchWhenTheRedisStoreFails() {
        doReturn(new CompletableFutureWrapper<>((BatchResult<?>) lookupMissed())).when(lookupBatch).executeAsync();
        doReturn(new CompletableFutureWrapper<>(new RedisConnectionException("stale pool"))).when(storeBatch)
                .executeAsync();
        var startMillis = System.currentTimeMillis() - 1_000;

        var traceId = assertBatchStoredWithAFreshTraceId(startMillis);

        // the lookup succeeded and found nothing, so the store is attempted and its failure swallowed
        verify(storeBucket).setAsync(expectedOpikTraceId(startMillis), TTL);
        assertThat(traceId).isEqualTo(expectedOpikTraceIdAsUuid(startMillis));
    }

    @Test
    void retriesTraceAndSpanBatchInsertsThatTimeOut() {
        doReturn(new CompletableFutureWrapper<>((BatchResult<?>) lookupMissed())).when(lookupBatch).executeAsync();
        doReturn(new CompletableFutureWrapper<>((BatchResult<?>) new BatchResult<>(List.of(), 0))).when(storeBatch)
                .executeAsync();
        var traceAttempts = new AtomicInteger();
        var spanAttempts = new AtomicInteger();
        when(traceService.create(any(TraceBatch.class), any(ProjectIdName.class), anyMap()))
                .thenAnswer(invocation -> timesOutOnce(traceAttempts,
                        (long) invocation.<TraceBatch>getArgument(0).traces().size()));
        when(spanService.create(any(SpanBatch.class), any(ProjectIdName.class)))
                .thenAnswer(invocation -> timesOutOnce(spanAttempts,
                        (long) invocation.<SpanBatch>getArgument(0).spans().size()));

        StepVerifier.create(parseAndStore(System.currentTimeMillis() - 1_000))
                .expectNext(2L)
                .verifyComplete();

        assertThat(traceAttempts).hasValue(2);
        assertThat(spanAttempts).hasValue(2);
    }

    @Test
    void storesTheUsageAsSentWhenTheStoredSpansLookupFails() {
        doReturn(new CompletableFutureWrapper<>((BatchResult<?>) lookupMissed())).when(lookupBatch).executeAsync();
        doReturn(new CompletableFutureWrapper<>((BatchResult<?>) new BatchResult<>(List.of(), 0))).when(storeBatch)
                .executeAsync();
        var startMillis = System.currentTimeMillis() - 1_000;
        when(spanService.getUsageNodesByTraceIds(Set.of(expectedOpikTraceIdAsUuid(startMillis)), projectId))
                .thenReturn(Mono.error(new IllegalStateException(RandomStringUtils.secure().nextAlphanumeric(32))));
        var inputTokens = RandomUtils.secure().randomInt(1, 1_000);
        var agentRun = Span.newBuilder()
                .setName(RandomStringUtils.secure().nextAlphanumeric(32))
                .setTraceId(ByteString.copyFrom(otelTraceId))
                .setSpanId(ByteString.copyFrom(UUID.randomUUID().toString().getBytes()))
                .setStartTimeUnixNano(startMillis * 1_000_000L)
                .setEndTimeUnixNano((startMillis + 1) * 1_000_000L)
                .addAttributes(KeyValue.newBuilder().setKey("gen_ai.operation.name")
                        .setValue(AnyValue.newBuilder().setStringValue("invoke_agent")))
                .addAttributes(KeyValue.newBuilder().setKey("gen_ai.usage.input_tokens")
                        .setValue(AnyValue.newBuilder().setIntValue(inputTokens)))
                .build();
        var request = ExportTraceServiceRequest.newBuilder()
                .addResourceSpans(ResourceSpans.newBuilder().addScopeSpans(ScopeSpans.newBuilder().addSpans(agentRun)))
                .build();

        StepVerifier.create(service.parseAndStoreSpans(request, projectName, true)
                .contextWrite(ctx -> ctx.put(RequestContext.WORKSPACE_ID, workspaceId)))
                .expectNext(1L)
                .verifyComplete();

        var stored = ArgumentCaptor.forClass(SpanBatch.class);
        verify(spanService).create(stored.capture(), any(ProjectIdName.class));
        assertThat(stored.getValue().spans().getFirst().usage()).containsEntry("prompt_tokens", inputTokens);
    }

    @Test
    void retriesScoreInsertsThatTimeOut() {
        doReturn(new CompletableFutureWrapper<>((BatchResult<?>) lookupMissed())).when(lookupBatch).executeAsync();
        doReturn(new CompletableFutureWrapper<>((BatchResult<?>) new BatchResult<>(List.of(), 0))).when(storeBatch)
                .executeAsync();
        var traceScoreAttempts = new AtomicInteger();
        var spanScoreAttempts = new AtomicInteger();
        when(feedbackScoreService.scoreBatchOfProject(eq(EntityType.TRACE), eq(projectId), any()))
                .thenAnswer(__ -> scoreTimesOutOnce(traceScoreAttempts));
        when(feedbackScoreService.scoreBatchOfProject(eq(EntityType.SPAN), eq(projectId), any()))
                .thenAnswer(__ -> scoreTimesOutOnce(spanScoreAttempts));
        var evaluation = evaluationEvent();

        StepVerifier.create(parseAndStore(System.currentTimeMillis() - 1_000, List.of(evaluation)))
                .expectNext(2L)
                .verifyComplete();

        assertThat(traceScoreAttempts).hasValue(2);
        assertThat(spanScoreAttempts).hasValue(2);
    }

    @Test
    void completesTheTraceWriteWhenTheSpanWriteFails() {
        doReturn(new CompletableFutureWrapper<>((BatchResult<?>) lookupMissed())).when(lookupBatch).executeAsync();
        doReturn(new CompletableFutureWrapper<>((BatchResult<?>) new BatchResult<>(List.of(), 0))).when(storeBatch)
                .executeAsync();
        var traceWriteCompleted = new AtomicBoolean();
        when(traceService.create(any(TraceBatch.class), any(ProjectIdName.class), anyMap()))
                .thenAnswer(invocation -> Mono.delay(Duration.ofMillis(100))
                        .thenReturn((long) invocation.<TraceBatch>getArgument(0).traces().size())
                        .doOnSuccess(__ -> traceWriteCompleted.set(true)));
        when(spanService.create(any(SpanBatch.class), any(ProjectIdName.class)))
                .thenReturn(Mono.error(new IllegalStateException("span write failed")));

        StepVerifier.create(parseAndStore(System.currentTimeMillis() - 1_000))
                .verifyError(IllegalStateException.class);

        assertThat(traceWriteCompleted).isTrue();
    }

    @Test
    void propagatesNonRedisErrors() {
        doReturn(new CompletableFutureWrapper<>(new IllegalStateException("bug"))).when(lookupBatch).executeAsync();

        StepVerifier.create(parseAndStore(System.currentTimeMillis()))
                .verifyError(IllegalStateException.class);

        verify(spanService, never()).create(any(SpanBatch.class), any(ProjectIdName.class));
    }

    @Test
    void skipsResourceAttributeCopiesBeyondTheJsonDocumentLimit() {
        doReturn(new CompletableFutureWrapper<>((BatchResult<?>) lookupMissed())).when(lookupBatch).executeAsync();
        doReturn(new CompletableFutureWrapper<>((BatchResult<?>) new BatchResult<>(List.of(), 0))).when(storeBatch)
                .executeAsync();
        var startNanos = (System.currentTimeMillis() - 1_000) * 1_000_000L;
        var smallService = RandomStringUtils.randomAlphanumeric(10);
        var largeService = RandomStringUtils.randomAlphanumeric(10);
        // four copies of this attribute exceed the limit, one copy of the small resource doesn't
        var commandLine = RandomStringUtils.randomAlphanumeric((int) (MAX_DOCUMENT_LENGTH / 3));

        var smallResourceSpan = span(startNanos, null);
        var route = RandomStringUtils.randomAlphanumeric(10);
        var largeResourceRoot = span(startNanos, null).toBuilder()
                .addAttributes(stringAttribute("route", route))
                .build();
        var largeResourceSpans = List.of(largeResourceRoot, span(startNanos, largeResourceRoot),
                span(startNanos, largeResourceRoot), span(startNanos, largeResourceRoot));
        var request = ExportTraceServiceRequest.newBuilder()
                .addResourceSpans(ResourceSpans.newBuilder()
                        .setResource(Resource.newBuilder().addAttributes(stringAttribute("service.name", smallService)))
                        .addScopeSpans(ScopeSpans.newBuilder().addSpans(smallResourceSpan)))
                .addResourceSpans(ResourceSpans.newBuilder()
                        .setResource(Resource.newBuilder()
                                .addAttributes(stringAttribute("service.name", largeService))
                                .addAttributes(stringAttribute("process.command_line", commandLine)))
                        .addScopeSpans(ScopeSpans.newBuilder()
                                .setScope(InstrumentationScope.newBuilder().setName("agentgateway"))
                                .addAllSpans(largeResourceSpans)))
                .build();

        StepVerifier.create(service.parseAndStoreSpans(request, projectName, true)
                .contextWrite(ctx -> ctx.put(RequestContext.WORKSPACE_ID, workspaceId)))
                .expectNext(5L)
                .verifyComplete();

        // The small resource's attribute is kept; the large resource's spans keep only their scope, which still
        // sends the unmapped attributes of agentgateway spans to metadata
        var opikTraceId = OpenTelemetryMapper.convertOtelIdToUUIDv7(otelTraceId,
                Duration.ofNanos(startNanos).toMillis());
        var expectedSpans = Stream.concat(
                Stream.of(OpenTelemetryMapper
                        .toOpikSpan(smallResourceSpan, OpenTelemetryMapper.extractOpikIdAttributes(smallResourceSpan),
                                opikTraceId, null)
                        .toBuilder()
                        .projectName(projectName)
                        .metadata(JsonUtils.createObjectNode()
                                .put("service.name", smallService)
                                .put("otel.trace_id", Hex.encodeHexString(otelTraceId))
                                .put("otel.span_id", Hex.encodeHexString(smallResourceSpan.getSpanId().toByteArray())))
                        .build()),
                largeResourceSpans.stream()
                        .map(largeResourceSpan -> {
                            var expectedMetadata = JsonUtils.createObjectNode().put("otel.scope.name", "agentgateway");
                            if (largeResourceSpan == largeResourceRoot) {
                                expectedMetadata.put("route", route);
                            }
                            expectedMetadata.put("otel.trace_id", Hex.encodeHexString(otelTraceId));
                            expectedMetadata.put("otel.span_id",
                                    Hex.encodeHexString(largeResourceSpan.getSpanId().toByteArray()));
                            return OpenTelemetryMapper
                                    .toOpikSpan(largeResourceSpan,
                                            OpenTelemetryMapper.extractOpikIdAttributes(largeResourceSpan), opikTraceId,
                                            null)
                                    .toBuilder()
                                    .projectName(projectName)
                                    .input(null)
                                    .metadata(expectedMetadata)
                                    .build();
                        }))
                .toList();

        var batchCaptor = ArgumentCaptor.forClass(SpanBatch.class);
        verify(spanService).create(batchCaptor.capture(), any(ProjectIdName.class));
        assertThat(batchCaptor.getValue().spans()).containsExactlyInAnyOrderElementsOf(expectedSpans);
    }

    private Span span(long startNanos, Span parent) {
        var builder = Span.newBuilder()
                .setName(RandomStringUtils.randomAlphanumeric(10))
                .setTraceId(ByteString.copyFrom(otelTraceId))
                .setSpanId(ByteString.copyFrom(UUID.randomUUID().toString().getBytes()))
                .setStartTimeUnixNano(startNanos)
                .setEndTimeUnixNano(startNanos + 1_000_000L);
        if (parent != null) {
            builder.setParentSpanId(parent.getSpanId());
        }
        return builder.build();
    }

    private KeyValue stringAttribute(String key, String value) {
        return KeyValue.newBuilder().setKey(key).setValue(AnyValue.newBuilder().setStringValue(value)).build();
    }

    /**
     * Both Redis failures have the same observable outcome: the batch is stored whole, under a trace id derived from
     * the earliest span start exactly as on a cache miss. Returns that id so each test can assert what differs.
     */
    private UUID assertBatchStoredWithAFreshTraceId(long startMillis) {
        StepVerifier.create(parseAndStore(startMillis))
                .expectNext(2L)
                .verifyComplete();

        var traceBatchCaptor = ArgumentCaptor.forClass(TraceBatch.class);
        verify(traceService).create(traceBatchCaptor.capture(), any(ProjectIdName.class), anyMap());
        assertThat(traceBatchCaptor.getValue().traces()).hasSize(1);
        var traceId = traceBatchCaptor.getValue().traces().getFirst().id();
        assertThat(traceId.version()).isEqualTo(7);
        assertThat(traceId.getMostSignificantBits() >>> 16).isEqualTo(startMillis);

        var batchCaptor = ArgumentCaptor.forClass(SpanBatch.class);
        verify(spanService).create(batchCaptor.capture(), any(ProjectIdName.class));
        assertThat(batchCaptor.getValue().spans())
                .hasSize(2)
                .allSatisfy(span -> assertThat(span.traceId()).isEqualTo(traceId));

        return traceId;
    }

    /** The id the service derives for an unmapped otel trace id, which is what it stores and what it reports. */
    private UUID expectedOpikTraceIdAsUuid(long startMillis) {
        return OpenTelemetryMapper.convertOtelIdToUUIDv7(otelTraceId, startMillis);
    }

    private String expectedOpikTraceId(long startMillis) {
        return expectedOpikTraceIdAsUuid(startMillis).toString();
    }

    private Mono<Long> parseAndStore(long startMillis) {
        return parseAndStore(startMillis, List.of());
    }

    /** Stores a root and its child, both carrying {@code events}. */
    private Mono<Long> parseAndStore(long startMillis, List<Span.Event> events) {
        var startNanos = startMillis * 1_000_000L;
        var root = Span.newBuilder()
                .setName(RandomStringUtils.randomAlphanumeric(10))
                .setTraceId(ByteString.copyFrom(otelTraceId))
                .setSpanId(ByteString.copyFrom(UUID.randomUUID().toString().getBytes()))
                .setStartTimeUnixNano(startNanos)
                .setEndTimeUnixNano(startNanos + 1_000_000L)
                .addAllEvents(events)
                .build();
        var child = root.toBuilder()
                .setName(RandomStringUtils.randomAlphanumeric(10))
                .setParentSpanId(root.getSpanId())
                .setSpanId(ByteString.copyFrom(UUID.randomUUID().toString().getBytes()))
                .build();
        var request = ExportTraceServiceRequest.newBuilder()
                .addResourceSpans(ResourceSpans.newBuilder()
                        .addScopeSpans(ScopeSpans.newBuilder().addSpans(root).addSpans(child)))
                .build();

        return service.parseAndStoreSpans(request, projectName, true)
                .contextWrite(ctx -> ctx.put(RequestContext.WORKSPACE_ID, workspaceId));
    }

    /** An insert that times out on its first subscription and stores {@code inserted} rows on the next. */
    private static Mono<Long> timesOutOnce(AtomicInteger attempts, long inserted) {
        return Mono.defer(() -> attempts.incrementAndGet() == 1
                ? Mono.error(new TimeoutException("insert timed out"))
                : Mono.just(inserted));
    }

    /** A score insert that times out on its first subscription and stores the scores on the next. */
    private static Mono<Void> scoreTimesOutOnce(AtomicInteger attempts) {
        return Mono.defer(() -> attempts.incrementAndGet() == 1
                ? Mono.error(new TimeoutException("insert timed out"))
                : Mono.empty());
    }

    private static Span.Event evaluationEvent() {
        return Span.Event.newBuilder()
                .setName(OpenTelemetryEventsMapper.EVALUATION_RESULT_EVENT)
                .addAttributes(KeyValue.newBuilder().setKey(GenAIMappingRules.EVALUATION_NAME_ATTR)
                        .setValue(AnyValue.newBuilder().setStringValue(RandomStringUtils.randomAlphanumeric(10))))
                .addAttributes(KeyValue.newBuilder().setKey(GenAIMappingRules.EVALUATION_SCORE_VALUE_ATTR)
                        .setValue(AnyValue.newBuilder().setDoubleValue(0.5)))
                .build();
    }

    /** The lookup batch's result when Redis holds no mapping for the request's one trace. */
    private static BatchResult<?> lookupMissed() {
        var responses = new ArrayList<>();
        responses.add(null);
        return new BatchResult<>(responses, 0);
    }

}
