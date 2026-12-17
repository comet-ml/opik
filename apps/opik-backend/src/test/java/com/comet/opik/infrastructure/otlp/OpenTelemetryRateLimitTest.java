package com.comet.opik.infrastructure.otlp;

import com.comet.opik.api.resources.utils.AuthTestUtils;
import com.comet.opik.api.resources.utils.ClickHouseContainerUtils;
import com.comet.opik.api.resources.utils.ClientSupportUtils;
import com.comet.opik.api.resources.utils.MigrationUtils;
import com.comet.opik.api.resources.utils.MySQLContainerUtils;
import com.comet.opik.api.resources.utils.RedisContainerUtils;
import com.comet.opik.api.resources.utils.TestDropwizardAppExtensionUtils;
import com.comet.opik.api.resources.utils.TestDropwizardAppExtensionUtils.AppContextConfig;
import com.comet.opik.api.resources.utils.TestDropwizardAppExtensionUtils.CustomConfig;
import com.comet.opik.api.resources.utils.TestUtils;
import com.comet.opik.api.resources.utils.WireMockUtils;
import com.comet.opik.api.resources.utils.resources.SpanResourceClient;
import com.comet.opik.api.validation.MaxSpans;
import com.comet.opik.domain.IdGenerator;
import com.comet.opik.domain.TestIdGeneratorFactory;
import com.comet.opik.extensions.DropwizardAppExtensionProvider;
import com.comet.opik.extensions.RegisterApp;
import com.comet.opik.infrastructure.auth.RequestContext;
import com.comet.opik.utils.JsonUtils;
import com.google.protobuf.Any;
import com.google.protobuf.ByteString;
import com.google.protobuf.InvalidProtocolBufferException;
import com.google.protobuf.util.JsonFormat;
import com.google.rpc.RetryInfo;
import com.redis.testcontainers.RedisContainer;
import io.dropwizard.jersey.errors.ErrorMessage;
import io.dropwizard.jersey.validation.ValidationErrorMessage;
import io.grpc.Grpc;
import io.grpc.InsecureChannelCredentials;
import io.grpc.ManagedChannel;
import io.grpc.Metadata;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.protobuf.StatusProto;
import io.grpc.stub.MetadataUtils;
import io.opentelemetry.proto.collector.trace.v1.ExportTraceServiceRequest;
import io.opentelemetry.proto.collector.trace.v1.TraceServiceGrpc;
import io.opentelemetry.proto.trace.v1.ResourceSpans;
import io.opentelemetry.proto.trace.v1.ScopeSpans;
import io.opentelemetry.proto.trace.v1.Span;
import jakarta.ws.rs.client.Entity;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.Response;
import org.apache.commons.lang3.RandomStringUtils;
import org.apache.commons.lang3.RandomUtils;
import org.apache.hc.core5.http.HttpStatus;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.extension.ExtendWith;
import org.testcontainers.clickhouse.ClickHouseContainer;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.lifecycle.Startables;
import org.testcontainers.mysql.MySQLContainer;
import ru.vyarus.dropwizard.guice.test.ClientSupport;
import ru.vyarus.dropwizard.guice.test.jupiter.ext.TestDropwizardAppExtension;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.ServerSocket;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;

import static com.comet.opik.api.resources.utils.ClickHouseContainerUtils.DATABASE_NAME;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

@ExtendWith(DropwizardAppExtensionProvider.class)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@DisplayName("OpenTelemetry ingestion rate limit")
class OpenTelemetryRateLimitTest {

    private static final String USER = UUID.randomUUID().toString();
    private static final long WORKSPACE_LIMIT = 10;
    private static final String WORKSPACE_LIMIT_MESSAGE = "Too Many Requests: You have exceeded the rate limit for "
            + "workspace events. Please try again later.";
    private static final Metadata.Key<String> AUTHORIZATION = Metadata.Key.of(HttpHeaders.AUTHORIZATION,
            Metadata.ASCII_STRING_MARSHALLER);
    private static final Metadata.Key<String> WORKSPACE = Metadata.Key.of(RequestContext.WORKSPACE_HEADER,
            Metadata.ASCII_STRING_MARSHALLER);

    private final RedisContainer redis = RedisContainerUtils.newRedisContainer();
    private final MySQLContainer mysql = MySQLContainerUtils.newMySQLContainer();
    private final GenericContainer<?> zookeeper = ClickHouseContainerUtils.newZookeeperContainer();
    private final ClickHouseContainer clickHouse = ClickHouseContainerUtils.newClickHouseContainer(zookeeper);
    private final WireMockUtils.WireMockRuntime wireMock;
    private final int grpcPort = freePort();
    private final IdGenerator idGenerator = TestIdGeneratorFactory.create();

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
                .rateLimitEnabled(true)
                // Above the workspace limit, so the workspace bucket is the one that rejects
                .limit(1_000L)
                .workspaceLimit(WORKSPACE_LIMIT)
                .limitDurationInSeconds(60L)
                .customConfigs(List.of(
                        CustomConfig.builder().key("otlpGrpc.enabled").value("true").build(),
                        CustomConfig.builder().key("otlpGrpc.port").value(String.valueOf(grpcPort)).build()))
                .build());
    }

    private String baseUri;
    private ClientSupport client;
    private SpanResourceClient spanResourceClient;
    private ManagedChannel channel;

    @BeforeAll
    void setUpAll(ClientSupport client) {
        this.client = client;
        this.baseUri = TestUtils.getBaseUrl(client);
        ClientSupportUtils.config(client);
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
    @DisplayName("HTTP: OTel spans share the workspace bucket with SDK spans, charge one event per span and get 429 with RateLimit-Reset over it")
    void httpExportOverSharedWorkspaceLimitIsTooManyRequests() {
        var apiKey = UUID.randomUUID().toString();
        var workspaceName = UUID.randomUUID().toString();
        AuthTestUtils.mockTargetWorkspace(wireMock.server(), apiKey, workspaceName, UUID.randomUUID().toString(),
                USER);
        spanResourceClient.batchCreateSpans(sdkSpans(WORKSPACE_LIMIT - 2), apiKey, workspaceName);

        try (var accepted = postOtel(request(1), apiKey, workspaceName)) {
            assertThat(accepted.getStatus()).isEqualTo(HttpStatus.SC_OK);
        }

        // One event left: a request would fit, two spans don't
        try (var actual = postOtel(request(2), apiKey, workspaceName)) {
            assertThat(actual.getStatus()).isEqualTo(HttpStatus.SC_TOO_MANY_REQUESTS);
            assertThat(actual.readEntity(ErrorMessage.class))
                    .isEqualTo(new ErrorMessage(HttpStatus.SC_TOO_MANY_REQUESTS, WORKSPACE_LIMIT_MESSAGE));
            assertThat(Long.parseLong(actual.getHeaderString(RequestContext.RATE_LIMIT_RESET))).isBetween(1L, 60L);
        }
    }

    @Test
    @DisplayName("gRPC: OTel spans share the workspace bucket with SDK spans and get UNAVAILABLE with RetryInfo over it")
    void grpcExportOverSharedWorkspaceLimitIsUnavailableWithRetryInfo() {
        var apiKey = UUID.randomUUID().toString();
        var workspaceName = UUID.randomUUID().toString();
        AuthTestUtils.mockTargetWorkspace(wireMock.server(), apiKey, workspaceName, UUID.randomUUID().toString(),
                USER);
        spanResourceClient.batchCreateSpans(sdkSpans(WORKSPACE_LIMIT - 1), apiKey, workspaceName);
        stub(apiKey, workspaceName).export(request(1));

        var actual = catchThrowableOfType(StatusRuntimeException.class,
                () -> stub(apiKey, workspaceName).export(request(1)));

        assertThat(actual.getStatus().getCode()).isEqualTo(Status.Code.UNAVAILABLE);
        assertThat(actual.getStatus().getDescription()).isEqualTo(WORKSPACE_LIMIT_MESSAGE);
        var details = StatusProto.fromThrowable(actual).getDetailsList();
        assertThat(details).hasSize(1);
        assertThat(details.getFirst().is(RetryInfo.class)).isTrue();
        assertThat(unpackRetryInfo(details.getFirst()).getRetryDelay().getSeconds()).isBetween(1L, 60L);
    }

    @Test
    @DisplayName("HTTP: an export over the spans a batch accepts is unprocessable, before it reaches the rate limit")
    void httpExportOverMaxSpansIsUnprocessable() {
        var apiKey = UUID.randomUUID().toString();
        var workspaceName = UUID.randomUUID().toString();
        AuthTestUtils.mockTargetWorkspace(wireMock.server(), apiKey, workspaceName, UUID.randomUUID().toString(),
                USER);

        try (var actual = postOtel(request(MaxSpans.MAX + 1), apiKey, workspaceName)) {
            assertThat(actual.getStatus()).isEqualTo(HttpStatus.SC_UNPROCESSABLE_CONTENT);
            // The OTel endpoint answers a JSON validation error as application/octet-stream
            assertThat(JsonUtils.readValue(actual.readEntity(String.class), ValidationErrorMessage.class))
                    .usingRecursiveComparison()
                    .isEqualTo(new ValidationErrorMessage(List.of("The request body " + MaxSpans.MESSAGE)));
        }
    }

    @Test
    @DisplayName("gRPC: an export over the spans a batch accepts is INVALID_ARGUMENT, before it reaches the rate limit")
    void grpcExportOverMaxSpansIsInvalidArgument() {
        var apiKey = UUID.randomUUID().toString();
        var workspaceName = UUID.randomUUID().toString();
        AuthTestUtils.mockTargetWorkspace(wireMock.server(), apiKey, workspaceName, UUID.randomUUID().toString(),
                USER);

        var actual = catchThrowableOfType(StatusRuntimeException.class,
                () -> stub(apiKey, workspaceName).export(request(MaxSpans.MAX + 1)));

        assertThat(actual.getStatus().getCode()).isEqualTo(Status.Code.INVALID_ARGUMENT);
        assertThat(actual.getStatus().getDescription()).isEqualTo("The request body " + MaxSpans.MESSAGE);
    }

    private static RetryInfo unpackRetryInfo(Any detail) {
        try {
            return detail.unpack(RetryInfo.class);
        } catch (InvalidProtocolBufferException exception) {
            throw new IllegalStateException(exception);
        }
    }

    private Response postOtel(ExportTraceServiceRequest request, String apiKey,
            String workspaceName) {
        return client.target("%s/v1/private/otel/v1/traces".formatted(baseUri))
                .request()
                .header(HttpHeaders.AUTHORIZATION, apiKey)
                .header(RequestContext.WORKSPACE_HEADER, workspaceName)
                .post(Entity.json(toJson(request)));
    }

    private static String toJson(ExportTraceServiceRequest request) {
        try {
            return JsonFormat.printer().print(request);
        } catch (InvalidProtocolBufferException exception) {
            throw new IllegalStateException(exception);
        }
    }

    private List<com.comet.opik.api.Span> sdkSpans(long count) {
        var projectName = "project-%s".formatted(RandomStringUtils.secure().nextAlphanumeric(20));
        return IntStream.range(0, (int) count)
                .mapToObj(i -> com.comet.opik.api.Span.builder()
                        .projectName(projectName)
                        .traceId(idGenerator.generateId())
                        .startTime(Instant.now())
                        .build())
                .toList();
    }

    private TraceServiceGrpc.TraceServiceBlockingStub stub(String apiKey, String workspaceName) {
        var metadata = new Metadata();
        metadata.put(AUTHORIZATION, apiKey);
        metadata.put(WORKSPACE, workspaceName);
        return TraceServiceGrpc.newBlockingStub(channel)
                .withInterceptors(MetadataUtils.newAttachHeadersInterceptor(metadata))
                .withDeadlineAfter(30, TimeUnit.SECONDS);
    }

    private static ExportTraceServiceRequest request(int spans) {
        var traceId = ByteString.copyFrom(RandomUtils.insecure().randomBytes(16));
        var scopeSpans = ScopeSpans.newBuilder();
        IntStream.range(0, spans).forEach(i -> scopeSpans.addSpans(Span.newBuilder()
                .setName(RandomStringUtils.secure().nextAlphanumeric(10))
                .setTraceId(traceId)
                .setSpanId(ByteString.copyFrom(RandomUtils.insecure().randomBytes(8)))
                .setStartTimeUnixNano((System.currentTimeMillis() - 1_000) * 1_000_000L)
                .setEndTimeUnixNano(System.currentTimeMillis() * 1_000_000L)));
        return ExportTraceServiceRequest.newBuilder()
                .addResourceSpans(ResourceSpans.newBuilder().addScopeSpans(scopeSpans))
                .build();
    }

    private static int freePort() {
        try (var socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }
}
