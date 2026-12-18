package com.comet.opik.infrastructure.otlp;

import com.comet.opik.api.FeedbackScore;
import com.comet.opik.api.ReactServiceErrorResponse;
import com.comet.opik.api.ScoreSource;
import com.comet.opik.api.Source;
import com.comet.opik.api.Trace;
import com.comet.opik.api.VisibilityMode;
import com.comet.opik.api.resources.utils.AuthTestUtils;
import com.comet.opik.api.resources.utils.ClickHouseContainerUtils;
import com.comet.opik.api.resources.utils.ClientSupportUtils;
import com.comet.opik.api.resources.utils.DurationUtils;
import com.comet.opik.api.resources.utils.MigrationUtils;
import com.comet.opik.api.resources.utils.MySQLContainerUtils;
import com.comet.opik.api.resources.utils.RedisContainerUtils;
import com.comet.opik.api.resources.utils.TestDropwizardAppExtensionUtils;
import com.comet.opik.api.resources.utils.TestDropwizardAppExtensionUtils.AppContextConfig;
import com.comet.opik.api.resources.utils.TestDropwizardAppExtensionUtils.CustomConfig;
import com.comet.opik.api.resources.utils.TestUtils;
import com.comet.opik.api.resources.utils.WireMockUtils;
import com.comet.opik.api.resources.utils.resources.SpanResourceClient;
import com.comet.opik.api.resources.utils.resources.TraceResourceClient;
import com.comet.opik.api.resources.utils.spans.SpanAssertions;
import com.comet.opik.api.resources.utils.traces.TraceAssertions;
import com.comet.opik.domain.OpenTelemetryMapper;
import com.comet.opik.domain.SpanType;
import com.comet.opik.extensions.DropwizardAppExtensionProvider;
import com.comet.opik.extensions.RegisterApp;
import com.comet.opik.infrastructure.auth.RequestContext;
import com.comet.opik.infrastructure.auth.WorkspaceUserPermission;
import com.comet.opik.utils.JsonUtils;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.github.tomakehurst.wiremock.client.WireMock;
import com.google.protobuf.ByteString;
import com.redis.testcontainers.RedisContainer;
import io.grpc.CallOptions;
import io.grpc.ClientCall;
import io.grpc.Grpc;
import io.grpc.InsecureChannelCredentials;
import io.grpc.ManagedChannel;
import io.grpc.Metadata;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.stub.MetadataUtils;
import io.opentelemetry.proto.collector.trace.v1.ExportTraceServiceRequest;
import io.opentelemetry.proto.collector.trace.v1.ExportTraceServiceResponse;
import io.opentelemetry.proto.collector.trace.v1.TraceServiceGrpc;
import io.opentelemetry.proto.common.v1.AnyValue;
import io.opentelemetry.proto.common.v1.KeyValue;
import io.opentelemetry.proto.trace.v1.ResourceSpans;
import io.opentelemetry.proto.trace.v1.ScopeSpans;
import io.opentelemetry.proto.trace.v1.Span;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import org.apache.commons.lang3.RandomStringUtils;
import org.apache.commons.lang3.RandomUtils;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.testcontainers.clickhouse.ClickHouseContainer;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.lifecycle.Startables;
import org.testcontainers.mysql.MySQLContainer;
import ru.vyarus.dropwizard.guice.test.ClientSupport;
import ru.vyarus.dropwizard.guice.test.jupiter.ext.TestDropwizardAppExtension;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.net.ServerSocket;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;

import static com.comet.opik.api.ReactServiceErrorResponse.NOT_ALLOWED_TO_ACCESS_WORKSPACE;
import static com.comet.opik.api.resources.utils.ClickHouseContainerUtils.DATABASE_NAME;
import static com.comet.opik.api.resources.utils.TestHttpClientUtils.FAKE_API_KEY_MESSAGE;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.matchingJsonPath;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

@ExtendWith(DropwizardAppExtensionProvider.class)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@DisplayName("OTLP over gRPC trace ingestion")
class OpenTelemetryGrpcResourceTest {

    private static final String USER = UUID.randomUUID().toString();
    private static final String WORKSPACE_ID = UUID.randomUUID().toString();
    private static final Metadata.Key<String> AUTHORIZATION = Metadata.Key.of(HttpHeaders.AUTHORIZATION,
            Metadata.ASCII_STRING_MARSHALLER);
    private static final Metadata.Key<String> WORKSPACE = Metadata.Key.of(RequestContext.WORKSPACE_HEADER,
            Metadata.ASCII_STRING_MARSHALLER);
    private static final Metadata.Key<String> PROJECT_NAME = Metadata.Key.of(RequestContext.PROJECT_NAME,
            Metadata.ASCII_STRING_MARSHALLER);

    private final RedisContainer redis = RedisContainerUtils.newRedisContainer();
    private final MySQLContainer mysql = MySQLContainerUtils.newMySQLContainer();
    private final GenericContainer<?> zookeeper = ClickHouseContainerUtils.newZookeeperContainer();
    private final ClickHouseContainer clickHouse = ClickHouseContainerUtils.newClickHouseContainer(zookeeper);
    private final WireMockUtils.WireMockRuntime wireMock;
    private final int grpcPort = freePort();

    @RegisterApp
    private final TestDropwizardAppExtension app;

    {
        Startables.deepStart(redis, mysql, clickHouse, zookeeper).join();

        wireMock = WireMockUtils.startWireMock();

        var databaseAnalyticsFactory = ClickHouseContainerUtils.newDatabaseAnalyticsFactory(clickHouse,
                DATABASE_NAME);

        MigrationUtils.runMysqlDbMigration(mysql);
        MigrationUtils.runClickhouseDbMigration(clickHouse);

        app = TestDropwizardAppExtensionUtils.newTestDropwizardAppExtension(AppContextConfig.builder()
                .jdbcUrl(mysql.getJdbcUrl())
                .databaseAnalyticsFactory(databaseAnalyticsFactory)
                .runtimeInfo(wireMock.runtimeInfo())
                .redisUrl(redis.getRedisURI())
                .customConfigs(List.of(
                        CustomConfig.builder().key("otlpGrpc.enabled").value("true").build(),
                        CustomConfig.builder().key("otlpGrpc.port").value(String.valueOf(grpcPort)).build(),
                        // One permit, so a single held call fills the server; the tests run one at a time
                        CustomConfig.builder().key("otlpGrpc.maxConcurrentExports").value("1").build(),
                        // A short age, so a stalled call is cut off within a test; the grace outlasts any export here
                        CustomConfig.builder().key("otlpGrpc.maxConnectionAge").value("2s").build(),
                        CustomConfig.builder().key("otlpGrpc.maxConnectionAgeGrace").value("5s").build(),
                        // A document cap below the request cap, so a message between the two must still be refused
                        CustomConfig.builder().key("jacksonConfig.maxStringLength").value("1048576").build(),
                        CustomConfig.builder().key("jacksonConfig.maxDocumentLength").value("2097152").build(),
                        CustomConfig.builder().key("jacksonConfig.maxRequestSizeBytes").value("4194304").build()))
                .build());
    }

    private ManagedChannel channel;
    private TraceResourceClient traceResourceClient;
    private SpanResourceClient spanResourceClient;

    @BeforeAll
    void setUpAll(ClientSupport client) {
        var baseUri = TestUtils.getBaseUrl(client);
        ClientSupportUtils.config(client);
        traceResourceClient = new TraceResourceClient(client, baseUri);
        spanResourceClient = new SpanResourceClient(client, baseUri);
        channel = Grpc.newChannelBuilderForAddress("localhost", grpcPort, InsecureChannelCredentials.create())
                .build();
    }

    @AfterAll
    void tearDownAll() throws InterruptedException {
        channel.shutdownNow().awaitTermination(5, TimeUnit.SECONDS);
        wireMock.server().stop();
    }

    @Test
    @DisplayName("stores the exported spans and their trace, in the project of the projectName metadata")
    void exportStoresSpansAndTrace() {
        var apiKey = UUID.randomUUID().toString();
        var workspaceName = UUID.randomUUID().toString();
        AuthTestUtils.mockTargetWorkspace(wireMock.server(), apiKey, workspaceName, WORKSPACE_ID, USER);
        var projectName = "project-%s".formatted(RandomStringUtils.secure().nextAlphanumeric(20));

        var startTime = Instant.ofEpochMilli(System.currentTimeMillis() - 1_000);
        var root = Span.newBuilder()
                .setName(RandomStringUtils.secure().nextAlphanumeric(10))
                .setTraceId(ByteString.copyFrom(RandomUtils.insecure().randomBytes(16)))
                .setSpanId(ByteString.copyFrom(RandomUtils.insecure().randomBytes(8)))
                .setStartTimeUnixNano(startTime.toEpochMilli() * 1_000_000L)
                .setEndTimeUnixNano(startTime.plusMillis(500).toEpochMilli() * 1_000_000L)
                .build();
        var child = root.toBuilder()
                .setName(RandomStringUtils.secure().nextAlphanumeric(10))
                .setParentSpanId(root.getSpanId())
                .setSpanId(ByteString.copyFrom(RandomUtils.insecure().randomBytes(8)))
                .setStartTimeUnixNano(root.getStartTimeUnixNano() + 100_000_000L)
                .build();

        var response = stub(apiKey, workspaceName, projectName).export(request(List.of(root, child)));

        assertThat(response).isEqualTo(ExportTraceServiceResponse.getDefaultInstance());

        var opikTraceId = OpenTelemetryMapper.convertOtelIdToUUIDv7(root.getTraceId().toByteArray(),
                Duration.ofNanos(root.getStartTimeUnixNano()).toMillis());
        var rootStartMillis = Duration.ofNanos(root.getStartTimeUnixNano()).toMillis();
        var expectedRoot = expectedSpan(root, opikTraceId, rootStartMillis);
        var expectedChild = expectedSpan(child, opikTraceId, rootStartMillis).toBuilder()
                .parentSpanId(expectedRoot.id())
                .build();
        assertThat(spanResourceClient.getByTraceIdAndProject(opikTraceId, projectName, workspaceName, apiKey)
                .content())
                .usingRecursiveComparison()
                .ignoringFields(SpanAssertions.IGNORED_FIELDS)
                .ignoringCollectionOrder()
                .isEqualTo(List.of(expectedRoot, expectedChild));

        var expectedTrace = Trace.builder()
                .id(opikTraceId)
                .name(expectedRoot.name())
                .startTime(expectedRoot.startTime())
                .endTime(expectedRoot.endTime())
                .input(expectedRoot.input())
                .output(expectedRoot.output())
                .metadata(otelTraceIdMetadata(root))
                .source(expectedRoot.source())
                .environment("")
                .visibilityMode(VisibilityMode.DEFAULT)
                .build();
        assertThat(traceResourceClient.getById(opikTraceId, workspaceName, apiKey))
                .usingRecursiveComparison()
                .ignoringFields(TraceAssertions.IGNORED_FIELDS_TRACES)
                .isEqualTo(expectedTrace);
    }

    @ParameterizedTest(name = "may annotate: {0}")
    @ValueSource(booleans = {true, false})
    @DisplayName("stores the GenAI evaluation scores only for a caller that may annotate, and the spans either way")
    void exportStoresScoresOnlyForCallerThatMayAnnotate(boolean mayAnnotate) {
        var apiKey = UUID.randomUUID().toString();
        var workspaceName = UUID.randomUUID().toString();
        AuthTestUtils.mockTargetWorkspace(wireMock.server(), apiKey, workspaceName, WORKSPACE_ID, USER);
        if (!mayAnnotate) {
            AuthTestUtils.mockTargetWorkspaceDenyPermission(wireMock.server(), apiKey, workspaceName,
                    WorkspaceUserPermission.TRACE_SPAN_THREAD_ANNOTATE.getValue());
        }
        var projectName = "project-%s".formatted(RandomStringUtils.secure().nextAlphanumeric(20));

        var root = span();
        var scoreName = RandomStringUtils.secure().nextAlphanumeric(10);
        var scoreValue = RandomUtils.secure().randomInt(0, 1_000) / 1_000.0;
        var evaluation = Span.Event.newBuilder()
                .setName("gen_ai.evaluation.result")
                .setTimeUnixNano(root.getEndTimeUnixNano())
                .addAttributes(KeyValue.newBuilder().setKey("gen_ai.evaluation.name")
                        .setValue(AnyValue.newBuilder().setStringValue(scoreName)))
                .addAttributes(KeyValue.newBuilder().setKey("gen_ai.evaluation.score.value")
                        .setValue(AnyValue.newBuilder().setDoubleValue(scoreValue)))
                .build();
        var child = root.toBuilder()
                .setName(RandomStringUtils.secure().nextAlphanumeric(10))
                .setParentSpanId(root.getSpanId())
                .setSpanId(ByteString.copyFrom(RandomUtils.insecure().randomBytes(8)))
                .addEvents(evaluation)
                .build();

        var beforeExport = Instant.now();
        stub(apiKey, workspaceName, projectName).export(request(List.of(root, child)));

        var rootStartMillis = Duration.ofNanos(root.getStartTimeUnixNano()).toMillis();
        var opikTraceId = OpenTelemetryMapper.convertOtelIdToUUIDv7(root.getTraceId().toByteArray(),
                rootStartMillis);
        var expectedRoot = withAssertionTimes(expectedSpan(root, opikTraceId, rootStartMillis), beforeExport)
                .build();
        var expectedChild = withAssertionTimes(expectedSpan(child, opikTraceId, rootStartMillis), beforeExport)
                .parentSpanId(expectedRoot.id())
                .metadata(otelTraceIdMetadata(child)
                        .put("otel.span_id", HexFormat.of().formatHex(child.getSpanId().toByteArray()))
                        .set("opentelemetry.events", JsonUtils.valueToTree(List.of(Map.of(
                                "name", evaluation.getName(),
                                "time_unix_nano", evaluation.getTimeUnixNano(),
                                "attributes", Map.of(
                                        "gen_ai.evaluation.name", scoreName,
                                        "gen_ai.evaluation.score.value", scoreValue))))))
                .feedbackScores(mayAnnotate
                        ? List.of(FeedbackScore.builder()
                                .name(scoreName)
                                .value(BigDecimal.valueOf(scoreValue))
                                .source(ScoreSource.SDK)
                                .build())
                        : null)
                .build();
        var actualSpans = spanResourceClient.getByTraceIdAndProject(opikTraceId, projectName, workspaceName, apiKey)
                .content();
        // The endpoint returns the highest id first
        var expectedSpans = Stream.of(expectedRoot, expectedChild)
                .sorted(Comparator.comparing(com.comet.opik.api.Span::id).reversed())
                .toList();
        SpanAssertions.assertSpan(actualSpans, expectedSpans, USER);
    }

    @Test
    @DisplayName("answers UNAUTHENTICATED with the auth error when the API key is rejected")
    void exportWithRejectedApiKeyIsUnauthenticated() {
        var apiKey = UUID.randomUUID().toString();
        var workspaceName = UUID.randomUUID().toString();
        wireMock.server().stubFor(post(urlPathEqualTo("/opik/auth"))
                .withHeader(HttpHeaders.AUTHORIZATION, equalTo(apiKey))
                .withRequestBody(matchingJsonPath("$.workspaceName", equalTo(workspaceName)))
                .willReturn(WireMock.unauthorized()
                        .withHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON)
                        .withJsonBody(JsonUtils.readTree(new ReactServiceErrorResponse(FAKE_API_KEY_MESSAGE, 401)))));

        var actual = exportExpectingFailure(apiKey, workspaceName);

        assertThat(actual.getStatus().getCode()).isEqualTo(Status.Code.UNAUTHENTICATED);
        assertThat(actual.getStatus().getDescription()).isEqualTo(FAKE_API_KEY_MESSAGE);
    }

    @Test
    @DisplayName("answers PERMISSION_DENIED when the API key does not belong to the workspace")
    void exportToUnknownWorkspaceIsPermissionDenied() {
        var apiKey = UUID.randomUUID().toString();
        var workspaceName = UUID.randomUUID().toString();
        wireMock.server().stubFor(post(urlPathEqualTo("/opik/auth"))
                .withHeader(HttpHeaders.AUTHORIZATION, equalTo(apiKey))
                .withRequestBody(matchingJsonPath("$.workspaceName", equalTo(workspaceName)))
                .willReturn(WireMock.forbidden()));

        var actual = exportExpectingFailure(apiKey, workspaceName);

        assertThat(actual.getStatus().getCode()).isEqualTo(Status.Code.PERMISSION_DENIED);
        assertThat(actual.getStatus().getDescription()).isEqualTo(NOT_ALLOWED_TO_ACCESS_WORKSPACE);
    }

    @Test
    @DisplayName("answers RESOURCE_EXHAUSTED to a message over maxDocumentLength, even under maxRequestSizeBytes")
    void exportOverMaxDocumentLengthIsResourceExhausted() {
        var apiKey = UUID.randomUUID().toString();
        var workspaceName = UUID.randomUUID().toString();
        AuthTestUtils.mockTargetWorkspace(wireMock.server(), apiKey, workspaceName, WORKSPACE_ID, USER);
        var span = Span.newBuilder()
                .setName(RandomStringUtils.secure().nextAlphanumeric(10))
                .setTraceId(ByteString.copyFrom(RandomUtils.insecure().randomBytes(16)))
                .setSpanId(ByteString.copyFrom(RandomUtils.insecure().randomBytes(8)))
                .setStartTimeUnixNano((System.currentTimeMillis() - 1_000) * 1_000_000L)
                .setEndTimeUnixNano(System.currentTimeMillis() * 1_000_000L)
                .addAttributes(KeyValue.newBuilder()
                        .setKey("input")
                        .setValue(AnyValue.newBuilder()
                                .setStringValue(RandomStringUtils.secure().nextAlphanumeric(3 * 1024 * 1024))))
                .build();
        var stub = stub(apiKey, workspaceName, RandomStringUtils.secure().nextAlphanumeric(20));

        var actual = catchThrowableOfType(StatusRuntimeException.class, () -> stub.export(request(List.of(span))));

        assertThat(actual.getStatus().getCode()).isEqualTo(Status.Code.RESOURCE_EXHAUSTED);
    }

    @Test
    @DisplayName("answers UNAVAILABLE to a call over the concurrent exports limit, and admits calls once it frees")
    void exportOverConcurrencyLimitIsUnavailable() {
        var apiKey = UUID.randomUUID().toString();
        var workspaceName = UUID.randomUUID().toString();
        AuthTestUtils.mockTargetWorkspace(wireMock.server(), apiKey, workspaceName, WORKSPACE_ID, USER);
        var projectName = "project-%s".formatted(RandomStringUtils.secure().nextAlphanumeric(20));
        var span = Span.newBuilder()
                .setName(RandomStringUtils.secure().nextAlphanumeric(10))
                .setTraceId(ByteString.copyFrom(RandomUtils.insecure().randomBytes(16)))
                .setSpanId(ByteString.copyFrom(RandomUtils.insecure().randomBytes(8)))
                .setStartTimeUnixNano((System.currentTimeMillis() - 1_000) * 1_000_000L)
                .setEndTimeUnixNano(System.currentTimeMillis() * 1_000_000L)
                .build();

        // Sends the message but never half-closes, so the server keeps the call, and its only permit, until it is
        // cancelled; sending the message flushes the call to the server
        var heldCall = holdCall(apiKey, workspaceName, projectName, new AtomicReference<>());
        heldCall.sendMessage(request(List.of(span)));

        try {
            Awaitility.await().atMost(10, TimeUnit.SECONDS).untilAsserted(() -> {
                var actual = catchThrowableOfType(StatusRuntimeException.class,
                        () -> stub(apiKey, workspaceName, projectName).export(request(List.of(span))));
                assertThat(actual).isNotNull();
                assertThat(actual.getStatus().getCode()).isEqualTo(Status.Code.UNAVAILABLE);
            });
        } finally {
            heldCall.cancel("test done", null);
        }

        Awaitility.await().atMost(10, TimeUnit.SECONDS).untilAsserted(() -> assertThat(
                stub(apiKey, workspaceName, projectName).export(request(List.of(span))))
                .isEqualTo(ExportTraceServiceResponse.getDefaultInstance()));
    }

    @Test
    @DisplayName("rejects a call with a rejected API key from its headers, so it gives its permit back without a message")
    void callWithRejectedApiKeyReleasesPermitBeforeItsMessage() {
        var rejectedApiKey = UUID.randomUUID().toString();
        var workspaceName = UUID.randomUUID().toString();
        wireMock.server().stubFor(post(urlPathEqualTo("/opik/auth"))
                .withHeader(HttpHeaders.AUTHORIZATION, equalTo(rejectedApiKey))
                .willReturn(WireMock.unauthorized()
                        .withHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON)
                        .withJsonBody(JsonUtils.readTree(new ReactServiceErrorResponse(FAKE_API_KEY_MESSAGE, 401)))));
        var apiKey = UUID.randomUUID().toString();
        AuthTestUtils.mockTargetWorkspace(wireMock.server(), apiKey, workspaceName, WORKSPACE_ID, USER);
        var projectName = "project-%s".formatted(RandomStringUtils.secure().nextAlphanumeric(20));

        // Headers only: the call never sends its message, so only a rejection from the headers closes it
        var closeStatus = new AtomicReference<Status>();
        var heldCall = holdCall(rejectedApiKey, workspaceName, projectName, closeStatus);
        try {
            Awaitility.await().atMost(10, TimeUnit.SECONDS)
                    .untilAsserted(() -> assertThat(closeStatus.get()).isNotNull());
            assertThat(closeStatus.get().getCode()).isEqualTo(Status.Code.UNAUTHENTICATED);
            assertThat(closeStatus.get().getDescription()).isEqualTo(FAKE_API_KEY_MESSAGE);

            assertThat(stub(apiKey, workspaceName, projectName).export(request(List.of(span()))))
                    .isEqualTo(ExportTraceServiceResponse.getDefaultInstance());
        } finally {
            heldCall.cancel("test done", null);
        }
    }

    @Test
    @DisplayName("closes a stalled authenticated call once its connection ages out, and gives its permit back")
    void stalledCallIsClosedOnceItsConnectionAgesOut() {
        var apiKey = UUID.randomUUID().toString();
        var workspaceName = UUID.randomUUID().toString();
        AuthTestUtils.mockTargetWorkspace(wireMock.server(), apiKey, workspaceName, WORKSPACE_ID, USER);
        var projectName = "project-%s".formatted(RandomStringUtils.secure().nextAlphanumeric(20));

        // Authenticated, then never sends its message: it holds the only permit until the server cuts it off
        var closeStatus = new AtomicReference<Status>();
        var heldCall = holdCall(apiKey, workspaceName, projectName, closeStatus);
        try {
            Awaitility.await().atMost(30, TimeUnit.SECONDS)
                    .untilAsserted(() -> assertThat(closeStatus.get()).isNotNull());
            assertThat(closeStatus.get().getCode()).isEqualTo(Status.Code.UNAVAILABLE);

            assertThat(stub(apiKey, workspaceName, projectName).export(request(List.of(span()))))
                    .isEqualTo(ExportTraceServiceResponse.getDefaultInstance());
        } finally {
            heldCall.cancel("test done", null);
        }
    }

    // Starts a call with the given metadata and sends no message; closeStatus gets the status the server closes it with
    private ClientCall<ExportTraceServiceRequest, ExportTraceServiceResponse> holdCall(String apiKey,
            String workspaceName, String projectName, AtomicReference<Status> closeStatus) {
        var metadata = new Metadata();
        metadata.put(AUTHORIZATION, apiKey);
        metadata.put(WORKSPACE, workspaceName);
        metadata.put(PROJECT_NAME, projectName);
        var call = channel.newCall(TraceServiceGrpc.getExportMethod(), CallOptions.DEFAULT);
        call.start(new ClientCall.Listener<>() {
            @Override
            public void onClose(Status status, Metadata trailers) {
                closeStatus.set(status);
            }
        }, metadata);
        call.request(1);
        return call;
    }

    private static Span span() {
        return Span.newBuilder()
                .setName(RandomStringUtils.secure().nextAlphanumeric(10))
                .setTraceId(ByteString.copyFrom(RandomUtils.insecure().randomBytes(16)))
                .setSpanId(ByteString.copyFrom(RandomUtils.insecure().randomBytes(8)))
                .setStartTimeUnixNano((System.currentTimeMillis() - 1_000) * 1_000_000L)
                .setEndTimeUnixNano(System.currentTimeMillis() * 1_000_000L)
                .build();
    }

    private StatusRuntimeException exportExpectingFailure(String apiKey, String workspaceName) {
        var span = Span.newBuilder()
                .setName(RandomStringUtils.secure().nextAlphanumeric(10))
                .setTraceId(ByteString.copyFrom(RandomUtils.insecure().randomBytes(16)))
                .setSpanId(ByteString.copyFrom(RandomUtils.insecure().randomBytes(8)))
                .setStartTimeUnixNano((System.currentTimeMillis() - 1_000) * 1_000_000L)
                .setEndTimeUnixNano(System.currentTimeMillis() * 1_000_000L)
                .build();
        var stub = stub(apiKey, workspaceName, RandomStringUtils.secure().nextAlphanumeric(20));
        return catchThrowableOfType(StatusRuntimeException.class, () -> stub.export(request(List.of(span))));
    }

    private TraceServiceGrpc.TraceServiceBlockingStub stub(String apiKey, String workspaceName, String projectName) {
        var metadata = new Metadata();
        metadata.put(AUTHORIZATION, apiKey);
        metadata.put(WORKSPACE, workspaceName);
        metadata.put(PROJECT_NAME, projectName);
        return TraceServiceGrpc.newBlockingStub(channel)
                .withInterceptors(MetadataUtils.newAttachHeadersInterceptor(metadata))
                .withDeadlineAfter(30, TimeUnit.SECONDS);
    }

    private static ExportTraceServiceRequest request(List<Span> spans) {
        return ExportTraceServiceRequest.newBuilder()
                .addResourceSpans(ResourceSpans.newBuilder()
                        .addScopeSpans(ScopeSpans.newBuilder().addAllSpans(spans)))
                .build();
    }

    // Every span id of a trace takes the trace's earliest start time
    private static com.comet.opik.api.Span expectedSpan(Span otelSpan, UUID opikTraceId, long traceStartMillis) {
        var startTime = Instant.ofEpochMilli(Duration.ofNanos(otelSpan.getStartTimeUnixNano()).toMillis());
        return com.comet.opik.api.Span.builder()
                .id(OpenTelemetryMapper.convertOtelIdToUUIDv7(otelSpan.getSpanId().toByteArray(), traceStartMillis))
                .traceId(opikTraceId)
                .name(otelSpan.getName())
                .type(SpanType.general)
                .source(Source.SDK)
                .startTime(startTime)
                .endTime(Instant.ofEpochMilli(Duration.ofNanos(otelSpan.getEndTimeUnixNano()).toMillis()))
                .metadata(otelTraceIdMetadata(otelSpan)
                        .put("otel.span_id", HexFormat.of().formatHex(otelSpan.getSpanId().toByteArray())))
                .environment("")
                .build();
    }

    private static com.comet.opik.api.Span.SpanBuilder withAssertionTimes(com.comet.opik.api.Span span,
            Instant beforeExport) {
        return span.toBuilder()
                .createdAt(beforeExport)
                .lastUpdatedAt(beforeExport)
                .duration(DurationUtils.getDurationInMillisWithSubMilliPrecision(span.startTime(), span.endTime()));
    }

    private static ObjectNode otelTraceIdMetadata(Span otelSpan) {
        return JsonUtils.createObjectNode()
                .put("otel.trace_id", HexFormat.of().formatHex(otelSpan.getTraceId().toByteArray()));
    }

    private static int freePort() {
        try (var socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }
}
